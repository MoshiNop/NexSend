//! Bidirectional PairDrop (v1.11.2+) Interoperability Bridge.
//!
//! Implements the complete PairDrop wire protocol:
//! - `GET <base>/config` discovery + `wss|ws://<signalingServer>/server` WebSocket client
//!   with PairDrop-compatible `User-Agent`, `1s` `ping`/`pong` keepalive, and reconnect backoff
//! - IP room (`join-ip-room`), persistent paired secret rooms (`room-secrets`, `pair-device-*`,
//!   `room-secret-regenerated`, `secret-room-deleted`), and 5-char public rooms (`*-public-room`)
//! - Real WebRTC DataChannel transport powered by `str0m` (ICE host + RFC 5389 STUN srflx
//!   candidates, trickle ICE `signal` relay, DTLS + SCTP ordered `"data-channel"`, and exact
//!   16-digit `cyrb53` DTLS SDP fingerprint verification code)
//! - `WSPeer` WebSocket relay fallback (`signal { connected }`, `ws-chunk` base64 framing)
//!   when the remote peer lacks WebRTC (`!rtcSupported`) and `wsConfig.wsFallback == true`
//! - Exact PairDrop transfer framing: `request`, `files-transfer-response`, `header`,
//!   `64,000`-byte binary / `ws-chunk` chunks, `1,000,000`-byte stop-and-wait `partition` /
//!   `partition-received`, `progress`, `file-transfer-complete`, `text` (base64 UTF-8),
//!   `message-transfer-complete`, and `display-name-changed`.

use crate::compat_io::{
    decode_http_chunked, finalize_incoming_part_file, prepare_incoming_part_file, StagedIncomingFile,
};
use crate::crypto::compute_blake3_hex;
use crate::discovery::{DiscoveryMethod, PeerProtocolKind};
use crate::engine::{NexSendCore, PairDropControlAction, SenderIdentityProof};
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile};
use crate::net_transport::{CompletedLanTransfer, OutgoingFileSpec};
use crate::protocol::ReceiverDecisionChoice;
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, TransferContentKind, TransferItemManifest,
    TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind};
use base64::Engine as _;
use futures_util::{SinkExt, StreamExt};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use str0m::change::SdpOffer;
use str0m::channel::ChannelId;
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event as RtcEvent, Input, Output, Rtc};
use tokio::fs::{self, File};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};
use tokio::sync::{mpsc, oneshot, watch};
use tokio::task::JoinHandle;
use tokio_rustls::TlsConnector;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::{Connector, MaybeTlsStream, WebSocketStream};

pub const PAIRDROP_ENDPOINT_PREFIX: &str = "pairdrop://";
pub const PAIRDROP_CHUNK_SIZE: usize = 64_000;
pub const PAIRDROP_PARTITION_SIZE: u64 = 1_000_000;
const PAIRDROP_PROGRESS_MIN_DELTA: f64 = 0.005;
const PAIRDROP_HTTP_TIMEOUT: Duration = Duration::from_secs(8);
const PAIRDROP_CONNECT_TIMEOUT: Duration = Duration::from_secs(12);
const PAIRDROP_CONTROL_TIMEOUT: Duration = Duration::from_secs(20);
/// How long an offer may stay without a working data channel before it is made again.
const RTC_OPEN_TIMEOUT: Duration = Duration::from_secs(20);
/// How long the side that is called waits for the first offer. Usually it comes within a second.
const RTC_FIRST_OFFER_TIMEOUT: Duration = Duration::from_secs(15);
/// The same while the user is waiting to send.
const RTC_FIRST_OFFER_TIMEOUT_SENDING: Duration = Duration::from_secs(5);
/// How long a connection may stay interrupted before it is given up and built again.
const RTC_LOST_AFTER: Duration = Duration::from_secs(4);
const RTC_RETRY_MAX: Duration = Duration::from_secs(60);
/// How long a send waits for the data channel, a lost connection being built again included.
const RTC_SEND_PATIENCE: Duration = Duration::from_secs(20);
/// How long to wait for the server to announce this device again before calling regardless.
const REJOIN_PATIENCE: Duration = Duration::from_secs(12);
/// Checks for lost connections before the rooms are joined again, so that connections which broke
/// together are repaired together.
const REJOIN_AFTER_CHECKS: u8 = 3;
/// Pause before the second signalling connection is tried again.
const SECOND_DOOR_RETRY: Duration = Duration::from_secs(60);
/// A device without a connection that has said nothing for this long is not shown any more. Longer
/// than two calls can be apart, which every device that is there answers.
const SILENT_AFTER: Duration = Duration::from_secs(120);
const PAIRDROP_TRANSFER_RESPONSE_TIMEOUT: Duration = Duration::from_secs(95);

/// Extracts raw PairDrop `peer_id` from a `"pairdrop://<uuid>"` endpoint address.
pub fn parse_pairdrop_endpoint(endpoint: &str) -> Option<&str> {
    endpoint
        .trim()
        .strip_prefix(PAIRDROP_ENDPOINT_PREFIX)
        .filter(|id| !id.trim().is_empty())
}

/// Returns `true` when `endpoint` targets a PairDrop peer.
pub fn is_pairdrop_endpoint(endpoint: &str) -> bool {
    parse_pairdrop_endpoint(endpoint).is_some()
}

fn pairdrop_device_id(peer_id: &str) -> String {
    let clean: String = peer_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .take(12)
        .collect();
    if clean.is_empty() {
        "PD-PEER".to_string()
    } else {
        format!("PD-{}", clean.to_ascii_uppercase())
    }
}

/// Exact emulation of PairDrop's JavaScript `cyrb53(str, seed)` hash using UTF-16 code units and
/// `Math.imul`-equivalent 32-bit wrapping multiplications, returning the 53-bit integer.
pub fn cyrb53(input: &str, seed: u32) -> u64 {
    let mut h1: u32 = 0xdead_beef ^ seed;
    let mut h2: u32 = 0x41c6_ce57 ^ seed;
    for ch in input.encode_utf16() {
        let code = ch as u32;
        h1 = (h1 ^ code).wrapping_mul(2_654_435_761);
        h2 = (h2 ^ code).wrapping_mul(1_597_334_677);
    }
    h1 = (h1 ^ (h1 >> 16)).wrapping_mul(2_246_822_507)
        ^ (h2 ^ (h2 >> 13)).wrapping_mul(3_266_489_909);
    h2 = (h2 ^ (h2 >> 16)).wrapping_mul(2_246_822_507)
        ^ (h1 ^ (h1 >> 13)).wrapping_mul(3_266_489_909);
    4_294_967_296u64 * ((2_097_151u32 & h2) as u64) + (h1 as u64)
}

fn extract_sdp_fingerprint(sdp: &str) -> Option<String> {
    for raw_line in sdp.lines() {
        let line = raw_line.trim_end_matches('\r');
        if let Some(fp) = line.strip_prefix("a=fingerprint:") {
            return Some(fp.to_string());
        }
    }
    None
}

/// Computes PairDrop's 16-digit zero-padded DTLS fingerprint verification hash.
pub fn pairdrop_connection_hash(is_caller: bool, local_sdp: &str, remote_sdp: &str) -> String {
    let local_fp = extract_sdp_fingerprint(local_sdp).unwrap_or_default();
    let remote_fp = extract_sdp_fingerprint(remote_sdp).unwrap_or_default();
    let combined = if is_caller {
        format!("{local_fp}{remote_fp}")
    } else {
        format!("{remote_fp}{local_fp}")
    };
    format!("{:016}", cyrb53(&combined, 0))
}

pub(crate) enum PairDropHubCommand {
    Control(PairDropControlAction),
    SendFiles {
        transfer_id: String,
        peer_id: String,
        files: Vec<OutgoingFileSpec>,
        reply_tx: oneshot::Sender<CoreResult<CompletedLanTransfer>>,
    },
    SendText {
        transfer_id: String,
        peer_id: String,
        text_content: String,
        reply_tx: oneshot::Sender<CoreResult<()>>,
    },
}

pub(crate) fn dispatch_pairdrop_control(core: &NexSendCore, action: PairDropControlAction) {
    if let Some(tx) = core.pairdrop_hub_tx() {
        let _ = tx.send(PairDropHubCommand::Control(action));
    }
}

/// Sends files to a discovered PairDrop peer via WebRTC DataChannel (or WSPeer ws-chunk fallback).
pub async fn send_files_to_pairdrop_peer(
    sender_core: &NexSendCore,
    peer_id: &str,
    transfer_id: &str,
    files: &[OutgoingFileSpec],
) -> CoreResult<CompletedLanTransfer> {
    if files.is_empty() {
        return Err(CoreError::ActionUnavailable {
            message: "No files selected to send.".to_string(),
        });
    }
    let tx = sender_core
        .pairdrop_hub_tx()
        .ok_or_else(|| CoreError::ActionUnavailable {
            message: "PairDrop bridge is not running. Enable PairDrop compatibility in Settings."
                .to_string(),
        })?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(PairDropHubCommand::SendFiles {
        transfer_id: transfer_id.to_string(),
        peer_id: peer_id.to_string(),
        files: files.to_vec(),
        reply_tx,
    })
    .map_err(|_| CoreError::ConnectionFailed {
        detail: "PairDrop signaling hub stopped".to_string(),
    })?;

    match reply_rx.await {
        Ok(res) => res,
        Err(_) => {
            let msg = "PairDrop transfer channel closed unexpectedly".to_string();
            sender_core.fail_transfer(transfer_id, &msg);
            Err(CoreError::ConnectionFailed { detail: msg })
        }
    }
}

/// Sends an instant text snippet to a discovered PairDrop peer.
pub async fn send_text_to_pairdrop_peer(
    sender_core: &NexSendCore,
    peer_id: &str,
    transfer_id: &str,
    text_content: &str,
) -> CoreResult<()> {
    let tx = sender_core
        .pairdrop_hub_tx()
        .ok_or_else(|| CoreError::ActionUnavailable {
            message: "PairDrop bridge is not running. Enable PairDrop compatibility in Settings."
                .to_string(),
        })?;
    let (reply_tx, reply_rx) = oneshot::channel();
    tx.send(PairDropHubCommand::SendText {
        transfer_id: transfer_id.to_string(),
        peer_id: peer_id.to_string(),
        text_content: text_content.to_string(),
        reply_tx,
    })
    .map_err(|_| CoreError::ConnectionFailed {
        detail: "PairDrop signaling hub stopped".to_string(),
    })?;

    match reply_rx.await {
        Ok(res) => res,
        Err(_) => {
            let msg = "PairDrop text channel closed".to_string();
            sender_core.fail_transfer(transfer_id, &msg);
            Err(CoreError::ConnectionFailed { detail: msg })
        }
    }
}

fn deserialize_optional_string_or_bool<'de, D>(deserializer: D) -> Result<Option<String>, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let val = Option::<serde_json::Value>::deserialize(deserializer)?;
    Ok(match val {
        Some(serde_json::Value::String(s)) if !s.trim().is_empty() => Some(s),
        _ => None,
    })
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropHttpConfig {
    #[serde(default, deserialize_with = "deserialize_optional_string_or_bool")]
    signaling_server: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropRtcIceServer {
    #[serde(default)]
    urls: Option<serde_json::Value>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropRtcConfig {
    #[serde(default)]
    ice_servers: Vec<PairDropRtcIceServer>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropWsConfig {
    #[serde(default)]
    rtc_config: PairDropRtcConfig,
    #[serde(default)]
    ws_fallback: bool,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropPeerName {
    #[serde(default)]
    model: Option<String>,
    #[serde(default)]
    os: Option<String>,
    #[serde(default, rename = "type")]
    device_type: Option<String>,
    #[serde(default)]
    device_name: String,
    #[serde(default)]
    display_name: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropWirePeer {
    id: String,
    name: PairDropPeerName,
    #[serde(default)]
    rtc_supported: bool,
}

impl PairDropWirePeer {
    fn to_device_profile(&self) -> DeviceProfile {
        let dev_id = pairdrop_device_id(&self.id);
        let os_lower = self.name.os.as_deref().unwrap_or("").to_ascii_lowercase();
        let type_lower = self
            .name
            .device_type
            .as_deref()
            .unwrap_or("")
            .to_ascii_lowercase();
        let model_lower = self
            .name
            .model
            .as_deref()
            .unwrap_or("")
            .to_ascii_lowercase();
        let dev_lower = self.name.device_name.to_ascii_lowercase();

        let platform = if os_lower.contains("ios")
            || model_lower.contains("iphone")
            || model_lower.contains("ipad")
        {
            DevicePlatform::Ios
        } else if os_lower.contains("android") || dev_lower.contains("android") {
            DevicePlatform::Android
        } else if os_lower.contains("windows") {
            DevicePlatform::Windows
        } else if os_lower.contains("mac") {
            DevicePlatform::MacOs
        } else if os_lower.contains("chromium") || os_lower.contains("chrome os") {
            DevicePlatform::ChromeOs
        } else {
            DevicePlatform::Linux
        };

        let form_factor = if type_lower == "tablet" || model_lower.contains("ipad") {
            DeviceFormFactor::Tablet
        } else if type_lower == "mobile" {
            DeviceFormFactor::Phone
        } else {
            DeviceFormFactor::Desktop
        };

        let disp = if !self.name.display_name.trim().is_empty() {
            if self.name.device_name.trim().is_empty()
                || self.name.display_name.contains(&self.name.device_name)
            {
                self.name.display_name.trim().to_string()
            } else {
                format!(
                    "{} ({})",
                    self.name.display_name.trim(),
                    self.name.device_name.trim()
                )
            }
        } else if !self.name.device_name.trim().is_empty() {
            self.name.device_name.trim().to_string()
        } else {
            "PairDrop Peer".to_string()
        };

        let pk_hex = hex::encode(Sha256::digest(format!("NEXSEND-PD-ID:{}", self.id).as_bytes()));
        DeviceProfile {
            device_id: dev_id,
            display_name: disp,
            avatar_icon: "pairdrop_compat".to_string(),
            form_factor,
            platform,
            public_key_hex: pk_hex,
        }
    }
}

/// Largest base64 text payload accepted from a PairDrop peer (1 MiB of text).
const PAIRDROP_MAX_TEXT_BASE64_BYTES: usize = 1_400_000;

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PairDropFileHeaderItem {
    name: String,
    #[serde(default)]
    mime: String,
    size: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropRequestMsg {
    header: Vec<PairDropFileHeaderItem>,
    total_size: u64,
    #[serde(default)]
    images_only: bool,
    #[serde(default)]
    thumbnail_data_url: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairDropFileHeaderMsg {
    name: String,
    #[serde(default)]
    mime: String,
    size: u64,
}

fn build_user_agent(platform: DevicePlatform) -> &'static str {
    match platform {
        DevicePlatform::Windows => {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        }
        DevicePlatform::MacOs => {
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        }
        DevicePlatform::Android => {
            "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
        }
        DevicePlatform::Ios => {
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
        }
        _ => {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
        }
    }
}

fn build_webpki_tls_client_config() -> Arc<rustls::ClientConfig> {
    let _ = rustls::crypto::ring::default_provider().install_default();
    let root_store = rustls::RootCertStore {
        roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
    };
    let mut cfg = rustls::ClientConfig::builder_with_provider(Arc::new(
        rustls::crypto::ring::default_provider(),
    ))
    .with_safe_default_protocol_versions()
    .expect("valid tls protocol versions")
    .with_root_certificates(root_store)
    .with_no_client_auth();
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Arc::new(cfg)
}

struct ParsedUrl {
    scheme: String,
    host: String,
    port: u16,
    base_path: String,
}

fn parse_pairdrop_base_url(raw: &str) -> CoreResult<ParsedUrl> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(CoreError::InvalidPairingCode);
    }
    let (scheme, rest) = if let Some(r) = trimmed.strip_prefix("https://") {
        ("https".to_string(), r)
    } else if let Some(r) = trimmed.strip_prefix("http://") {
        ("http".to_string(), r)
    } else if let Some(r) = trimmed.strip_prefix("wss://") {
        ("https".to_string(), r)
    } else if let Some(r) = trimmed.strip_prefix("ws://") {
        ("http".to_string(), r)
    } else {
        ("https".to_string(), trimmed)
    };
    let (authority, path_raw) = match rest.find('/') {
        Some(idx) => (&rest[..idx], &rest[idx..]),
        None => (rest, "/"),
    };
    let authority = authority.trim_end_matches('/');
    let (host, port) = if authority.starts_with('[') {
        if let Some(end_bracket) = authority.find(']') {
            let h = authority[..=end_bracket].to_string();
            let p = authority[end_bracket + 1..]
                .strip_prefix(':')
                .and_then(|s| s.parse::<u16>().ok())
                .unwrap_or(if scheme == "https" { 443 } else { 80 });
            (h, p)
        } else {
            return Err(CoreError::InvalidPairingCode);
        }
    } else if let Some((h, p_str)) = authority.rsplit_once(':') {
        let p = p_str.parse::<u16>().map_err(|_| CoreError::InvalidPairingCode)?;
        (h.to_string(), p)
    } else {
        (
            authority.to_string(),
            if scheme == "https" { 443 } else { 80 },
        )
    };

    let clean_path = path_raw.split('?').next().unwrap_or("/");
    let clean_path = clean_path.strip_suffix("/server").unwrap_or(clean_path);
    let mut base_path = if clean_path.is_empty() {
        "/".to_string()
    } else {
        clean_path.to_string()
    };
    if !base_path.ends_with('/') {
        base_path.push('/');
    }

    Ok(ParsedUrl {
        scheme,
        host,
        port,
        base_path,
    })
}

async fn fetch_pairdrop_config(
    parsed: &ParsedUrl,
    tls_cfg: Arc<rustls::ClientConfig>,
    user_agent: &str,
) -> Option<PairDropHttpConfig> {
    let connect_host = parsed.host.trim_start_matches('[').trim_end_matches(']');
    let addr_str = format!("{connect_host}:{}", parsed.port);
    let tcp = tokio::time::timeout(PAIRDROP_HTTP_TIMEOUT, TcpStream::connect(&addr_str))
        .await
        .ok()?
        .ok()?;
    let host_hdr = if (parsed.scheme == "https" && parsed.port == 443)
        || (parsed.scheme == "http" && parsed.port == 80)
    {
        parsed.host.clone()
    } else {
        format!("{}:{}", parsed.host, parsed.port)
    };
    let req_bytes = format!(
        "GET {}config HTTP/1.1\r\nHost: {host_hdr}\r\nUser-Agent: {user_agent}\r\nAccept: application/json\r\nConnection: close\r\n\r\n",
        parsed.base_path
    );

    let raw_resp = if parsed.scheme == "https" {
        let server_name =
            rustls::pki_types::ServerName::try_from(connect_host.to_string()).ok()?;
        let connector = TlsConnector::from(tls_cfg);
        let mut tls = tokio::time::timeout(PAIRDROP_HTTP_TIMEOUT, connector.connect(server_name, tcp))
            .await
            .ok()?
            .ok()?;
        tls.write_all(req_bytes.as_bytes()).await.ok()?;
        tls.flush().await.ok()?;
        let mut buf = Vec::new();
        let _ = tokio::time::timeout(PAIRDROP_HTTP_TIMEOUT, tls.read_to_end(&mut buf)).await;
        buf
    } else {
        let mut tcp = tcp;
        tcp.write_all(req_bytes.as_bytes()).await.ok()?;
        tcp.flush().await.ok()?;
        let mut buf = Vec::new();
        let _ = tokio::time::timeout(PAIRDROP_HTTP_TIMEOUT, tcp.read_to_end(&mut buf)).await;
        buf
    };

    let split = raw_resp.windows(4).position(|w| w == b"\r\n\r\n")?;
    let head_str = String::from_utf8_lossy(&raw_resp[..split]);
    if !head_str.starts_with("HTTP/1.") || !head_str.contains(" 200") {
        return None;
    }
    let body = &raw_resp[split + 4..];
    let decoded_body = if head_str.to_ascii_lowercase().contains("transfer-encoding: chunked") {
        decode_http_chunked(body)
    } else {
        body.to_vec()
    };
    serde_json::from_slice::<PairDropHttpConfig>(&decoded_body).ok()
}

fn build_ws_endpoint_url(
    parsed: &ParsedUrl,
    cfg: Option<&PairDropHttpConfig>,
) -> String {
    let ws_proto = if parsed.scheme == "https" {
        "wss"
    } else {
        "ws"
    };
    let host_port = if (parsed.scheme == "https" && parsed.port == 443)
        || (parsed.scheme == "http" && parsed.port == 80)
    {
        parsed.host.clone()
    } else {
        format!("{}:{}", parsed.host, parsed.port)
    };
    let domain_part = cfg
        .and_then(|c| c.signaling_server.as_deref())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| {
            if s.ends_with('/') {
                s.to_string()
            } else {
                format!("{s}/")
            }
        })
        .unwrap_or_else(|| format!("{host_port}{}", parsed.base_path));
    let clean_domain = domain_part
        .trim_start_matches("wss://")
        .trim_start_matches("ws://")
        .trim_start_matches("https://")
        .trim_start_matches("http://");
    // The server would give this connection an earlier id if asked, but it checks only one
    // connection per id. The earlier one, lost when the network changed, would then stay in its
    // room for good, as a device that nobody can reach.
    format!("{ws_proto}://{clean_domain}server?webrtc_supported=true")
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn parse_stun_server_urls(ice_servers: &[PairDropRtcIceServer]) -> Vec<String> {
    let mut out = Vec::new();
    for entry in ice_servers {
        let Some(ref val) = entry.urls else {
            continue;
        };
        let push_if_stun = |s: &str, vec: &mut Vec<String>| {
            let trimmed = s.trim();
            if let Some(rest) = trimmed.strip_prefix("stun:") {
                let host_port = if rest.contains(':') {
                    rest.to_string()
                } else {
                    format!("{rest}:3478")
                };
                if !vec.contains(&host_port) {
                    vec.push(host_port);
                }
            }
        };
        match val {
            serde_json::Value::String(s) => push_if_stun(s, &mut out),
            serde_json::Value::Array(arr) => {
                for item in arr {
                    if let Some(s) = item.as_str() {
                        push_if_stun(s, &mut out);
                    }
                }
            }
            _ => {}
        }
    }
    out
}

fn build_stun_binding_request(tx_id: [u8; 12]) -> [u8; 20] {
    let mut pkt = [0u8; 20];
    pkt[0..2].copy_from_slice(&0x0001u16.to_be_bytes());
    pkt[2..4].copy_from_slice(&0u16.to_be_bytes());
    pkt[4..8].copy_from_slice(&0x2112_A442u32.to_be_bytes());
    pkt[8..20].copy_from_slice(&tx_id);
    pkt
}

fn parse_stun_binding_response(buf: &[u8], expected_tx: &[u8; 12]) -> Option<SocketAddr> {
    if buf.len() < 20 || buf[0..2] != [0x01, 0x01] || buf[4..8] != 0x2112_A442u32.to_be_bytes() {
        return None;
    }
    if &buf[8..20] != expected_tx {
        return None;
    }
    let msg_len = u16::from_be_bytes([buf[2], buf[3]]) as usize;
    let end = (20 + msg_len).min(buf.len());
    let mut pos = 20usize;
    let mut mapped_fallback = None;
    while pos + 4 <= end {
        let attr_type = u16::from_be_bytes([buf[pos], buf[pos + 1]]);
        let attr_len = u16::from_be_bytes([buf[pos + 2], buf[pos + 3]]) as usize;
        pos += 4;
        if pos + attr_len > end {
            break;
        }
        let val = &buf[pos..pos + attr_len];
        if attr_type == 0x0020 && val.len() >= 8 {
            // XOR-MAPPED-ADDRESS
            let port = u16::from_be_bytes([val[2], val[3]]) ^ 0x2112;
            match val[1] {
                0x01 if val.len() >= 8 => {
                    let ip = Ipv4Addr::new(
                        val[4] ^ 0x21,
                        val[5] ^ 0x12,
                        val[6] ^ 0xA4,
                        val[7] ^ 0x42,
                    );
                    return Some(SocketAddr::new(IpAddr::V4(ip), port));
                }
                0x02 if val.len() >= 20 => {
                    let mut mask = [0u8; 16];
                    mask[0..4].copy_from_slice(&0x2112_A442u32.to_be_bytes());
                    mask[4..16].copy_from_slice(expected_tx);
                    let mut oct = [0u8; 16];
                    for i in 0..16 {
                        oct[i] = val[4 + i] ^ mask[i];
                    }
                    return Some(SocketAddr::new(
                        IpAddr::V6(std::net::Ipv6Addr::from(oct)),
                        port,
                    ));
                }
                _ => {}
            }
        } else if attr_type == 0x0001 && val.len() >= 8 && mapped_fallback.is_none() {
            let port = u16::from_be_bytes([val[2], val[3]]);
            if val[1] == 0x01 {
                mapped_fallback = Some(SocketAddr::new(
                    IpAddr::V4(Ipv4Addr::new(val[4], val[5], val[6], val[7])),
                    port,
                ));
            }
        }
        let padded = (attr_len + 3) & !3;
        pos += padded;
    }
    mapped_fallback
}

enum PeerTaskMsg {
    ServerSignal(serde_json::Value),
    /// The rooms were joined again: the device expects a new call.
    CallAgain,
    WsRelayedMessage(serde_json::Value, Option<Vec<u8>>),
    StartSendFiles {
        transfer_id: String,
        files: Vec<OutgoingFileSpec>,
        reply_tx: oneshot::Sender<CoreResult<CompletedLanTransfer>>,
    },
    StartSendText {
        transfer_id: String,
        text_content: String,
        reply_tx: oneshot::Sender<CoreResult<()>>,
    },
    ConsentResolved {
        session_id: String,
        accepted: bool,
        save_dir: PathBuf,
    },
    Shutdown,
}

const CALL_FINE: u8 = 0;
/// The device has not been reachable for a while. Worth a new call if that disturbs nobody.
const CALL_RETRY: u8 = 1;
/// A working connection broke.
const CALL_LOST: u8 = 2;
/// As [`CALL_LOST`], and the user is waiting to send.
const CALL_URGENT: u8 = 3;

/// What the connection to a device is doing, shared between its task and the signalling loop.
#[derive(Default)]
struct PeerLink {
    connected: AtomicBool,
    /// A transfer is under way or waits for an answer.
    busy: AtomicBool,
    /// The task has no session and waits for the rooms to be joined again.
    waiting_for_call: AtomicBool,
    /// How much a new call is wanted, one of the `CALL_` values.
    wants_call: AtomicU8,
}

#[allow(dead_code)]
#[derive(Clone)]
struct PeerRoomTracker {
    link: Arc<PeerLink>,
    /// Whether the app lists the device. The server also names devices that left without its
    /// noticing, so one that was there before this device is listed once it has said something.
    shown: bool,
    heard_at: Instant,
    handle_tx: mpsc::UnboundedSender<PeerTaskMsg>,
    room_ids: BTreeMap<String, String>,
    shared_room: Arc<Mutex<(String, String)>>,
    use_ws: bool,
    display_name: String,
    device_name: String,
    base_profile: DeviceProfile,
}

impl PeerRoomTracker {
    /// Notes that the device is there, and lists it if it is not yet.
    fn heard(&mut self, core: &NexSendCore, peer_id: &str) {
        self.heard_at = Instant::now();
        if std::mem::replace(&mut self.shown, true) {
            return;
        }
        core.notify_compat_peer_discovered(
            self.base_profile.clone(),
            DiscoveryMethod::PairDrop,
            vec![TransportEndpoint {
                kind: TransportKind::Relay,
                address: format!("{PAIRDROP_ENDPOINT_PREFIX}{peer_id}"),
                rtt_ms: Some(30),
            }],
            PeerProtocolKind::PairDrop,
            Some(if self.use_ws { "PairDrop WS" } else { "PairDrop WebRTC" }.to_string()),
            now_unix_ms(),
        );
    }

    fn primary_room(&self) -> Option<(String, String)> {
        if let Some(sec) = self.room_ids.get("secret") {
            return Some(("secret".to_string(), sec.clone()));
        }
        if let Some(pub_id) = self.room_ids.get("public-id") {
            return Some(("public-id".to_string(), pub_id.clone()));
        }
        self.room_ids
            .iter()
            .next()
            .map(|(k, v)| (k.clone(), v.clone()))
    }
}

struct OutgoingTransferJob {
    transfer_id: String,
    files: Vec<OutgoingFileSpec>,
    file_sizes: Vec<u64>,
    reply_tx: oneshot::Sender<CoreResult<CompletedLanTransfer>>,
    stage: OutgoingStage,
    sent_bytes_total: u64,
}

enum OutgoingStage {
    AwaitingResponse,
    Sending {
        file_idx: usize,
        file: Option<File>,
        file_offset: u64,
        file_size: u64,
        partition_sent: u64,
        awaiting_partition_ack: bool,
        awaiting_file_complete: bool,
        pending_buf: Option<Vec<u8>>,
    },
}

struct OutgoingTextJob {
    transfer_id: String,
    reply_tx: oneshot::Sender<CoreResult<()>>,
}

struct IncomingBatchPending {
    session_id: String,
    headers: VecDeque<PairDropFileHeaderItem>,
    total_size: u64,
    total_bytes_received: u64,
    saved_paths: Vec<String>,
    /// Number of files that have arrived, whether kept or not.
    received_files: usize,
    save_dir: Option<PathBuf>,
    accepted: bool,
    /// The files the user wants. PairDrop can only take or refuse all of them, so the others are
    /// received and thrown away. `None` means all.
    accepted_file_ids: Option<Vec<String>>,
    current_file: Option<IncomingActiveFile>,
}

struct IncomingActiveFile {
    file_id: String,
    expected_size: u64,
    received_bytes: u64,
    last_reported_progress: f64,
    staged: StagedIncomingFile,
    writer: File,
    mime: String,
}

#[derive(Clone)]
struct WsRelaySender {
    peer_id: String,
    room_shared: Arc<Mutex<(String, String)>>,
    ws_out_tx: mpsc::UnboundedSender<String>,
}

impl WsRelaySender {
    fn send_json(&self, mut msg: serde_json::Value) {
        let (rtype, rid) = self
            .room_shared
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone();
        if let Some(obj) = msg.as_object_mut() {
            obj.insert("to".to_string(), serde_json::json!(self.peer_id));
            obj.insert("roomType".to_string(), serde_json::json!(rtype));
            obj.insert("roomId".to_string(), serde_json::json!(rid));
        }
        let _ = self.ws_out_tx.send(msg.to_string());
    }
}

#[allow(clippy::too_many_arguments)]
fn spawn_peer_actor(
    core: NexSendCore,
    peer_id: String,
    peer_profile: DeviceProfile,
    is_caller: bool,
    use_ws: bool,
    room_shared: Arc<Mutex<(String, String)>>,
    ws_out_tx: mpsc::UnboundedSender<String>,
    ice_servers: Vec<PairDropRtcIceServer>,
    local_ips: Vec<String>,
    default_save_dir: PathBuf,
    loopback_mode: bool,
    link: Arc<PeerLink>,
) -> (mpsc::UnboundedSender<PeerTaskMsg>, JoinHandle<()>) {
    let (msg_tx, mut msg_rx) = mpsc::unbounded_channel::<PeerTaskMsg>();
    let self_tx = msg_tx.clone();
    let handle = tokio::spawn(async move {
        let relay = WsRelaySender {
            peer_id: peer_id.clone(),
            room_shared,
            ws_out_tx,
        };
        let local_display_name = core.state_snapshot(now_unix_ms()).local_profile.display_name;

        if use_ws {
            run_ws_peer_actor(
                core,
                peer_id,
                peer_profile,
                is_caller,
                relay,
                local_display_name,
                default_save_dir,
                link,
                self_tx,
                &mut msg_rx,
            )
            .await;
        } else {
            run_rtc_peer_actor(
                core,
                peer_id,
                peer_profile,
                is_caller,
                relay,
                ice_servers,
                local_ips,
                local_display_name,
                default_save_dir,
                loopback_mode,
                link,
                self_tx,
                &mut msg_rx,
            )
            .await;
        }
    });
    (msg_tx, handle)
}

#[allow(clippy::too_many_arguments)]
async fn run_ws_peer_actor(
    core: NexSendCore,
    peer_id: String,
    mut peer_profile: DeviceProfile,
    is_caller: bool,
    relay: WsRelaySender,
    local_display_name: String,
    default_save_dir: PathBuf,
    link: Arc<PeerLink>,
    self_tx: mpsc::UnboundedSender<PeerTaskMsg>,
    msg_rx: &mut mpsc::UnboundedReceiver<PeerTaskMsg>,
) {
    link.connected.store(true, Ordering::Relaxed);
    let mut connected = false;
    if is_caller {
        relay.send_json(serde_json::json!({
            "type": "signal",
            "connected": false,
        }));
    }

    let mut outgoing_file: Option<OutgoingTransferJob> = None;
    let mut outgoing_text: Option<OutgoingTextJob> = None;
    let mut incoming: Option<IncomingBatchPending> = None;

    while let Some(msg) = msg_rx.recv().await {
        match msg {
            PeerTaskMsg::Shutdown => {
                abort_peer_jobs(
                    &core,
                    &mut outgoing_file,
                    &mut outgoing_text,
                    &mut incoming,
                    "PairDrop peer disconnected",
                )
                .await;
                break;
            }
            PeerTaskMsg::ServerSignal(sig) => {
                let remote_connected = sig
                    .get("connected")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false);
                if !connected {
                    connected = true;
                    relay.send_json(serde_json::json!({
                        "type": "display-name-changed",
                        "displayName": local_display_name,
                    }));
                }
                if !remote_connected {
                    relay.send_json(serde_json::json!({
                        "type": "signal",
                        "connected": true,
                    }));
                }
            }
            PeerTaskMsg::CallAgain => {
                connected = false;
                relay.send_json(serde_json::json!({
                    "type": "signal",
                    "connected": false,
                }));
            }
            PeerTaskMsg::WsRelayedMessage(val, bin_chunk) => {
                handle_pairdrop_app_message(
                    &core,
                    &peer_id,
                    &mut peer_profile,
                    &default_save_dir,
                    &self_tx,
                    &mut outgoing_file,
                    &mut outgoing_text,
                    &mut incoming,
                    val,
                    bin_chunk,
                    &mut |kind| match kind {
                        OutboundTransportFrame::Json(v) => {
                            relay.send_json(v);
                            true
                        }
                        OutboundTransportFrame::Binary(bytes) => {
                            let b64 = base64::engine::general_purpose::STANDARD.encode(&bytes);
                            relay.send_json(serde_json::json!({
                                "type": "ws-chunk",
                                "chunk": b64,
                            }));
                            true
                        }
                    },
                )
                .await;
            }
            PeerTaskMsg::StartSendFiles {
                transfer_id,
                files,
                reply_tx,
            } => {
                start_outgoing_files(
                    &core,
                    &peer_profile,
                    transfer_id,
                    files,
                    reply_tx,
                    &mut outgoing_file,
                    &mut |v| {
                        relay.send_json(v);
                        true
                    },
                )
                .await;
            }
            PeerTaskMsg::StartSendText {
                transfer_id,
                text_content,
                reply_tx,
            } => {
                start_outgoing_text(
                    &core,
                    &peer_profile,
                    transfer_id,
                    text_content,
                    reply_tx,
                    &mut outgoing_text,
                    &mut |v| {
                        relay.send_json(v);
                        true
                    },
                );
            }
            PeerTaskMsg::ConsentResolved {
                session_id,
                accepted,
                save_dir,
            } => {
                handle_consent_resolved(
                    &core,
                    &session_id,
                    accepted,
                    save_dir,
                    &mut incoming,
                    &mut |v| {
                        relay.send_json(v);
                        true
                    },
                );
            }
        }
        // Nothing else wakes this loop until the other side has something to say, so send on until
        // its answer is needed.
        while pump_outgoing_file(
            &core,
            &peer_profile,
            &mut outgoing_file,
            &mut |frame| match frame {
                OutboundTransportFrame::Json(v) => {
                    relay.send_json(v);
                    true
                }
                OutboundTransportFrame::Binary(bytes) => {
                    let b64 = base64::engine::general_purpose::STANDARD.encode(&bytes);
                    relay.send_json(serde_json::json!({
                        "type": "ws-chunk",
                        "chunk": b64,
                    }));
                    true
                }
            },
        )
        .await
        .0
        {}
        let busy = outgoing_file.is_some() || outgoing_text.is_some() || incoming.is_some();
        link.busy.store(busy, Ordering::Relaxed);
    }
}

/// Sends that wait for a data channel. They outlive a single WebRTC session.
#[derive(Default)]
struct WaitingSends {
    queue: VecDeque<PeerTaskMsg>,
    since: Option<Instant>,
}

impl WaitingSends {
    fn push(&mut self, msg: PeerTaskMsg) {
        self.since.get_or_insert_with(Instant::now);
        self.queue.push_back(msg);
    }

    /// Reports the waiting sends as failed once the device has not answered in time.
    fn fail_overdue(&mut self, core: &NexSendCore) {
        if self.since.is_some_and(|since| since.elapsed() >= RTC_SEND_PATIENCE) {
            self.fail_all(
                core,
                "The PairDrop device does not answer. Keep its page open, or reload it.",
            );
        }
    }

    fn fail_all(&mut self, core: &NexSendCore, reason: &str) {
        self.since = None;
        for waiting in self.queue.drain(..) {
            match waiting {
                PeerTaskMsg::StartSendFiles { transfer_id, reply_tx, .. } => {
                    core.fail_transfer(&transfer_id, reason);
                    let _ = reply_tx.send(Err(CoreError::ConnectionTimedOut));
                }
                PeerTaskMsg::StartSendText { transfer_id, reply_tx, .. } => {
                    core.fail_transfer(&transfer_id, reason);
                    let _ = reply_tx.send(Err(CoreError::ConnectionTimedOut));
                }
                _ => {}
            }
        }
    }
}

/// Why a WebRTC session ended.
enum RtcSessionEnd {
    /// The device left the room, or PairDrop was turned off.
    Left,
    /// The connection broke or never came up. The device is still in the room.
    Lost { was_open: bool },
    /// The device started over and sent this offer.
    NewOffer(serde_json::Value),
    /// The rooms were joined again, so the device expects a new call.
    CallAgain,
}

/// The part of a session description that changes when the other side makes a new peer
/// connection: the session number and the certificate. An ICE restart keeps both.
fn sdp_connection_identity(sdp: &str) -> (Option<&str>, Option<String>) {
    let session = sdp
        .lines()
        .find_map(|line| line.strip_prefix("o="))
        .and_then(|origin| origin.split_whitespace().nth(1));
    (session, extract_sdp_fingerprint(sdp))
}

fn offer_text(signal: &serde_json::Value) -> Option<&str> {
    if signal.pointer("/sdp/type").and_then(|v| v.as_str()) != Some("offer") {
        return None;
    }
    signal.pointer("/sdp/sdp").and_then(|v| v.as_str())
}

/// Keeps a WebRTC connection to one device for as long as the device is in the room.
///
/// A page that loses the connection (its device slept, the network changed) stays in the room but
/// forgets this device, and then ignores its calls. Only when the server announces this device
/// again does the page take a call, so a lost connection asks for the rooms to be joined again.
#[allow(clippy::too_many_arguments)]
async fn run_rtc_peer_actor(
    core: NexSendCore,
    peer_id: String,
    mut peer_profile: DeviceProfile,
    is_caller: bool,
    relay: WsRelaySender,
    ice_servers: Vec<PairDropRtcIceServer>,
    local_ips: Vec<String>,
    local_display_name: String,
    default_save_dir: PathBuf,
    loopback_mode: bool,
    link: Arc<PeerLink>,
    self_tx: mpsc::UnboundedSender<PeerTaskMsg>,
    msg_rx: &mut mpsc::UnboundedReceiver<PeerTaskMsg>,
) {
    let mut waiting = WaitingSends::default();
    let mut call = is_caller;
    let mut first_offer = None;
    let mut retry_after = Duration::from_secs(1);
    loop {
        let end = run_rtc_session(
            &core,
            &peer_id,
            &mut peer_profile,
            call,
            first_offer.take(),
            &relay,
            &ice_servers,
            &local_ips,
            &local_display_name,
            &default_save_dir,
            loopback_mode,
            &link,
            &self_tx,
            msg_rx,
            &mut waiting,
        )
        .await;
        link.connected.store(false, Ordering::Relaxed);
        link.busy.store(false, Ordering::Relaxed);
        let was_open = match end {
            RtcSessionEnd::Left => break,
            RtcSessionEnd::NewOffer(offer) => {
                call = false;
                first_offer = Some(offer);
                continue;
            }
            RtcSessionEnd::CallAgain => {
                call = true;
                continue;
            }
            RtcSessionEnd::Lost { was_open } => was_open,
        };
        let pause = if was_open {
            retry_after = Duration::from_secs(1);
            Duration::ZERO
        } else {
            retry_after
        };
        retry_after = (retry_after * 2).min(RTC_RETRY_MAX);
        call = true;
        link.waiting_for_call.store(true, Ordering::Relaxed);
        let ask_at = tokio::time::Instant::now() + pause;
        let mut call_at = ask_at + REJOIN_PATIENCE;
        let mut asked = CALL_FINE;
        loop {
            let now = tokio::time::Instant::now();
            let wish = if !waiting.queue.is_empty() {
                CALL_URGENT
            } else if now < ask_at {
                CALL_FINE
            } else if was_open {
                CALL_LOST
            } else {
                CALL_RETRY
            };
            // Each wish is made once: the signalling loop takes it back when it acts on it.
            if wish > asked {
                asked = wish;
                call_at = now + REJOIN_PATIENCE;
                link.wants_call.store(wish, Ordering::Relaxed);
            }
            if now >= call_at {
                break;
            }
            tokio::select! {
                _ = tokio::time::sleep(Duration::from_millis(500)) => waiting.fail_overdue(&core),
                msg = msg_rx.recv() => match msg {
                    None | Some(PeerTaskMsg::Shutdown) => {
                        waiting.fail_all(&core, "The PairDrop device left.");
                        return;
                    }
                    Some(PeerTaskMsg::CallAgain) => break,
                    Some(PeerTaskMsg::ServerSignal(signal)) if offer_text(&signal).is_some() => {
                        call = false;
                        first_offer = Some(signal);
                        break;
                    }
                    Some(send @ (PeerTaskMsg::StartSendFiles { .. } | PeerTaskMsg::StartSendText { .. })) => {
                        waiting.push(send);
                    }
                    Some(_) => {}
                },
            }
        }
        link.waiting_for_call.store(false, Ordering::Relaxed);
        link.wants_call.store(CALL_FINE, Ordering::Relaxed);
    }
    waiting.fail_all(&core, "The PairDrop device left.");
}

#[allow(clippy::too_many_arguments)]
async fn run_rtc_session(
    core: &NexSendCore,
    peer_id: &str,
    peer_profile: &mut DeviceProfile,
    is_caller: bool,
    first_offer: Option<serde_json::Value>,
    relay: &WsRelaySender,
    ice_servers: &[PairDropRtcIceServer],
    local_ips: &[String],
    local_display_name: &str,
    default_save_dir: &Path,
    loopback_mode: bool,
    link: &PeerLink,
    self_tx: &mpsc::UnboundedSender<PeerTaskMsg>,
    msg_rx: &mut mpsc::UnboundedReceiver<PeerTaskMsg>,
    waiting: &mut WaitingSends,
) -> RtcSessionEnd {
    let bind_ip: IpAddr = if loopback_mode {
        IpAddr::V4(Ipv4Addr::LOCALHOST)
    } else {
        IpAddr::V4(Ipv4Addr::UNSPECIFIED)
    };
    let not_started = RtcSessionEnd::Lost { was_open: false };
    let Ok(udp_sock) = UdpSocket::bind(SocketAddr::new(bind_ip, 0)).await else {
        return not_started;
    };
    let Ok(local_udp_addr) = udp_sock.local_addr() else {
        return not_started;
    };
    let udp_port = local_udp_addr.port();

    let mut rtc = Rtc::builder().build(Instant::now());
    let mut primary_host_addr = None;
    let mut candidate_addrs = Vec::new();
    if loopback_mode {
        candidate_addrs.push(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), udp_port));
    } else {
        for ip_s in local_ips {
            if let Ok(ip) = ip_s.parse::<IpAddr>() {
                if ip.is_ipv4() && !ip.is_loopback() && !ip.is_unspecified() {
                    candidate_addrs.push(SocketAddr::new(ip, udp_port));
                }
            }
        }
        if candidate_addrs.is_empty() {
            if let Some((_, ip4)) =
                crate::net_discovery::enumerate_os_ipv4_interfaces_with_mask()
                    .into_iter()
                    .next()
            {
                candidate_addrs.push(SocketAddr::new(IpAddr::V4(ip4), udp_port));
            }
        }
    }
    for cand_addr in &candidate_addrs {
        if primary_host_addr.is_none() {
            primary_host_addr = Some(*cand_addr);
        }
        if let Ok(cand) = Candidate::host(*cand_addr, "udp") {
            let _ = rtc.add_local_candidate(cand);
        }
    }

    let mut stun_tx_ids: Vec<[u8; 12]> = Vec::new();
    if !loopback_mode {
        let stun_hosts = parse_stun_server_urls(ice_servers);
        for host_port in stun_hosts.into_iter().take(2) {
            if let Ok(addrs) = tokio::net::lookup_host(&host_port).await {
                if let Some(target) = addrs.into_iter().find(|a| a.is_ipv4()) {
                    let mut tx_id = [0u8; 12];
                    rand::rngs::OsRng.fill_bytes(&mut tx_id);
                    let pkt = build_stun_binding_request(tx_id);
                    if udp_sock.send_to(&pkt, target).await.is_ok() {
                        stun_tx_ids.push(tx_id);
                    }
                }
            }
        }
    }

    let mut local_sdp_str = String::new();
    let mut remote_sdp_str = String::new();
    let mut pending_offer = None;
    let mut open_channel_id: Option<ChannelId> = None;

    if is_caller {
        let mut changes = rtc.sdp_api();
        changes.add_channel("data-channel".to_string());
        if let Some((offer, pending)) = changes.apply() {
            let sdp_str = offer.to_sdp_string();
            local_sdp_str = sdp_str.clone();
            pending_offer = Some(pending);
            relay.send_json(serde_json::json!({
                "type": "signal",
                "sdp": {
                    "type": "offer",
                    "sdp": sdp_str,
                }
            }));
            for cand_addr in &candidate_addrs {
                if let Ok(cand) = Candidate::host(*cand_addr, "udp") {
                    relay.send_json(serde_json::json!({
                        "type": "signal",
                        "ice": {
                            "candidate": cand.to_sdp_string(),
                            "sdpMid": "0",
                            "sdpMLineIndex": 0
                        }
                    }));
                }
            }
        }
    }

    let mut udp_buf = vec![0u8; 65535];
    let mut outgoing_file: Option<OutgoingTransferJob> = None;
    let mut outgoing_text: Option<OutgoingTextJob> = None;
    let mut incoming: Option<IncomingBatchPending> = None;
    let mut sctp_backpressure = false;
    let mut closed = false;
    let mut end = None;
    let mut first_signal = first_offer.map(PeerTaskMsg::ServerSignal);
    let started = Instant::now();
    let mut was_open = false;
    let mut interrupted_since: Option<Instant> = None;

    while !closed && end.is_none() && rtc.is_alive() {
        let busy = outgoing_file.is_some() || outgoing_text.is_some() || incoming.is_some();
        link.busy.store(busy, Ordering::Relaxed);
        let next_timeout = loop {
            match rtc.poll_output() {
                Ok(Output::Timeout(t)) => break t,
                Ok(Output::Transmit(tx_pkt)) => {
                    let _ = udp_sock.send_to(&tx_pkt.contents, tx_pkt.destination).await;
                }
                Ok(Output::Event(ev)) => match ev {
                    RtcEvent::ChannelOpen(cid, _label) => {
                        open_channel_id = Some(cid);
                        was_open = true;
                        link.connected.store(true, Ordering::Relaxed);
                        if let Some(mut ch) = rtc.channel(cid) {
                            ch.set_buffered_amount_low_threshold(65_536);
                            let dn = serde_json::json!({
                                "type": "display-name-changed",
                                "displayName": local_display_name,
                            })
                            .to_string();
                            let _ = ch.write(false, dn.as_bytes());
                        }
                        if !local_sdp_str.is_empty() && !remote_sdp_str.is_empty() {
                            let hash = pairdrop_connection_hash(
                                is_caller,
                                &local_sdp_str,
                                &remote_sdp_str,
                            );
                            let mut prof = peer_profile.clone();
                            if prof.display_name.trim().is_empty() {
                                prof.display_name = format!("PairDrop ({})", &hash[..4]);
                            }
                            core.notify_compat_peer_discovered(
                                prof,
                                DiscoveryMethod::PairDrop,
                                vec![TransportEndpoint {
                                    kind: TransportKind::Relay,
                                    address: format!("{PAIRDROP_ENDPOINT_PREFIX}{peer_id}"),
                                    rtt_ms: Some(15),
                                }],
                                PeerProtocolKind::PairDrop,
                                Some(format!("PairDrop RTC • {}", &hash[..6])),
                                now_unix_ms(),
                            );
                        }
                        waiting.since = None;
                        while let Some(queued) = waiting.queue.pop_front() {
                            let _ = self_tx.send(queued);
                        }
                    }
                    RtcEvent::ChannelBufferedAmountLow(_cid) => {
                        sctp_backpressure = false;
                    }
                    RtcEvent::ChannelClose(_) => {
                        open_channel_id = None;
                        end = Some(RtcSessionEnd::Lost { was_open });
                    }
                    RtcEvent::IceConnectionStateChange(state) => {
                        if state.is_disconnected() {
                            interrupted_since.get_or_insert_with(Instant::now);
                        } else {
                            interrupted_since = None;
                        }
                    }
                    RtcEvent::ChannelData(cdata) => {
                        if !cdata.binary {
                            if let Ok(val) = serde_json::from_slice::<serde_json::Value>(&cdata.data)
                            {
                                handle_pairdrop_app_message(
                                    core,
                                    peer_id,
                                    peer_profile,
                                    default_save_dir,
                                    self_tx,
                                    &mut outgoing_file,
                                    &mut outgoing_text,
                                    &mut incoming,
                                    val,
                                    None,
                                    &mut |frame| write_rtc_frame(&mut rtc, open_channel_id, frame),
                                )
                                .await;
                            }
                        } else {
                            handle_pairdrop_app_message(
                                core,
                                peer_id,
                                peer_profile,
                                default_save_dir,
                                self_tx,
                                &mut outgoing_file,
                                &mut outgoing_text,
                                &mut incoming,
                                serde_json::Value::Null,
                                Some(cdata.data),
                                &mut |frame| write_rtc_frame(&mut rtc, open_channel_id, frame),
                            )
                            .await;
                        }
                    }
                    _ => {}
                },
                Err(_) => {
                    end = Some(RtcSessionEnd::Lost { was_open });
                    break Instant::now() + Duration::from_secs(1);
                }
            }
        };

        if open_channel_id.is_none() {
            waiting.fail_overdue(core);
            let patience = if is_caller || !remote_sdp_str.is_empty() {
                RTC_OPEN_TIMEOUT
            } else if waiting.since.is_some() {
                RTC_FIRST_OFFER_TIMEOUT_SENDING
            } else {
                RTC_FIRST_OFFER_TIMEOUT
            };
            if started.elapsed() >= patience {
                end = Some(RtcSessionEnd::Lost { was_open });
            }
        }
        if interrupted_since.is_some_and(|since| since.elapsed() >= RTC_LOST_AFTER) {
            end = Some(RtcSessionEnd::Lost { was_open });
        }
        if let Some(ref job) = outgoing_file {
            if core.is_transfer_stopped(&job.transfer_id) {
                if let Some(j) = outgoing_file.take() {
                    let msg = "Cancelled by sender".to_string();
                    core.fail_transfer(&j.transfer_id, &msg);
                    let _ = j.reply_tx.send(Err(CoreError::IoError { message: msg }));
                }
            }
        }
        if !sctp_backpressure && open_channel_id.is_some() {
            let (wrote_any, bp) = pump_outgoing_file(
                core,
                peer_profile,
                &mut outgoing_file,
                &mut |frame| write_rtc_frame(&mut rtc, open_channel_id, frame),
            )
            .await;
            if bp {
                sctp_backpressure = true;
            }
            if wrote_any {
                // Drain newly queued SCTP packets before sleeping in select!.
                continue;
            }
        }

        if closed || end.is_some() {
            break;
        }
        let now = Instant::now();
        let wait_dur = if sctp_backpressure {
            Duration::from_millis(2).min(next_timeout.saturating_duration_since(now))
        } else {
            next_timeout
                .saturating_duration_since(now)
                .clamp(Duration::from_millis(1), Duration::from_millis(500))
        };

        tokio::select! {
            _ = tokio::time::sleep(wait_dur) => {
                if sctp_backpressure {
                    sctp_backpressure = false;
                }
                let _ = rtc.handle_input(Input::Timeout(Instant::now()));
            }
            recv_res = udp_sock.recv_from(&mut udp_buf) => {
                if let Ok((n, src)) = recv_res {
                    let pkt = &udp_buf[..n];
                    let mut handled_stun = false;
                    for tx_id in &stun_tx_ids {
                        if let Some(srflx) = parse_stun_binding_response(pkt, tx_id) {
                            handled_stun = true;
                            let base = primary_host_addr.unwrap_or_else(|| {
                                SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), udp_port)
                            });
                            if let Ok(cand) = Candidate::server_reflexive(srflx, base, "udp") {
                                let _ = rtc.add_local_candidate(cand.clone());
                                relay.send_json(serde_json::json!({
                                    "type": "signal",
                                    "ice": {
                                        "candidate": cand.to_sdp_string(),
                                        "sdpMid": "0",
                                        "sdpMLineIndex": 0
                                    }
                                }));
                            }
                            break;
                        }
                    }
                    if !handled_stun {
                        let dest = primary_host_addr.unwrap_or(local_udp_addr);
                        if let Ok(contents) = pkt.try_into() {
                            let _ = rtc.handle_input(Input::Receive(
                                Instant::now(),
                                Receive {
                                    proto: Protocol::Udp,
                                    source: src,
                                    destination: dest,
                                    contents,
                                },
                            ));
                        }
                    }
                }
            }
            maybe_msg = async {
                match first_signal.take() {
                    Some(first) => Some(first),
                    None => msg_rx.recv().await,
                }
            } => {
                let Some(msg) = maybe_msg else {
                    closed = true;
                    continue;
                };
                match msg {
                    PeerTaskMsg::Shutdown => {
                        closed = true;
                        rtc.disconnect();
                    }
                    PeerTaskMsg::ServerSignal(sig)
                        if offer_text(&sig).is_some_and(|offer| {
                            pending_offer.is_some()
                                || (!remote_sdp_str.is_empty()
                                    && sdp_connection_identity(offer)
                                        != sdp_connection_identity(&remote_sdp_str))
                        }) =>
                    {
                        end = Some(RtcSessionEnd::NewOffer(sig));
                    }
                    PeerTaskMsg::CallAgain => end = Some(RtcSessionEnd::CallAgain),
                    PeerTaskMsg::ServerSignal(sig) => {
                        if let Some(sdp_obj) = sig.get("sdp").and_then(|v| v.as_object()) {
                            let stype = sdp_obj.get("type").and_then(|v| v.as_str()).unwrap_or("");
                            let sdp_txt = sdp_obj.get("sdp").and_then(|v| v.as_str()).unwrap_or("");
                            if stype == "offer" {
                                if let Ok(offer) = SdpOffer::from_sdp_string(sdp_txt) {
                                    remote_sdp_str = sdp_txt.to_string();
                                    if let Ok(answer) = rtc.sdp_api().accept_offer(offer) {
                                        let ans_str = answer.to_sdp_string();
                                        local_sdp_str = ans_str.clone();
                                        relay.send_json(serde_json::json!({
                                            "type": "signal",
                                            "sdp": {
                                                "type": "answer",
                                                "sdp": ans_str,
                                            }
                                        }));
                                        for cand_addr in &candidate_addrs {
                                            if let Ok(cand) = Candidate::host(*cand_addr, "udp") {
                                                relay.send_json(serde_json::json!({
                                                    "type": "signal",
                                                    "ice": {
                                                        "candidate": cand.to_sdp_string(),
                                                        "sdpMid": "0",
                                                        "sdpMLineIndex": 0
                                                    }
                                                }));
                                            }
                                        }
                                    }
                                }
                            } else if stype == "answer" {
                                if let (Some(pending), Ok(answer)) =
                                    (pending_offer.take(), str0m::change::SdpAnswer::from_sdp_string(sdp_txt))
                                {
                                    remote_sdp_str = sdp_txt.to_string();
                                    let _ = rtc.sdp_api().accept_answer(pending, answer);
                                }
                            }
                        } else if let Some(ice_obj) = sig.get("ice").and_then(|v| v.as_object()) {
                            if let Some(cand_str) = ice_obj.get("candidate").and_then(|v| v.as_str()) {
                                let clean = cand_str.strip_prefix("a=").unwrap_or(cand_str).trim();
                                if !clean.is_empty() {
                                    if let Ok(cand) = Candidate::from_sdp_string(clean) {
                                        rtc.add_remote_candidate(cand);
                                    }
                                }
                            }
                        }
                    }
                    PeerTaskMsg::WsRelayedMessage(val, bin) => {
                        handle_pairdrop_app_message(
                            core,
                            peer_id,
                            peer_profile,
                            default_save_dir,
                            self_tx,
                            &mut outgoing_file,
                            &mut outgoing_text,
                            &mut incoming,
                            val,
                            bin,
                            &mut |frame| write_rtc_frame(&mut rtc, open_channel_id, frame),
                        )
                        .await;
                    }
                    PeerTaskMsg::StartSendFiles { .. } | PeerTaskMsg::StartSendText { .. }
                        if open_channel_id.is_none() =>
                    {
                        waiting.push(msg);
                    }
                    PeerTaskMsg::StartSendFiles { transfer_id, files, reply_tx } => {
                        start_outgoing_files(
                            core,
                            peer_profile,
                            transfer_id,
                            files,
                            reply_tx,
                            &mut outgoing_file,
                            &mut |v| write_rtc_frame(&mut rtc, open_channel_id, OutboundTransportFrame::Json(v)),
                        )
                        .await;
                    }
                    PeerTaskMsg::StartSendText { transfer_id, text_content, reply_tx } => {
                        start_outgoing_text(
                            core,
                            peer_profile,
                            transfer_id,
                            text_content,
                            reply_tx,
                            &mut outgoing_text,
                            &mut |v| write_rtc_frame(&mut rtc, open_channel_id, OutboundTransportFrame::Json(v)),
                        );
                    }
                    PeerTaskMsg::ConsentResolved { session_id, accepted, save_dir } => {
                        handle_consent_resolved(
                            core,
                            &session_id,
                            accepted,
                            save_dir,
                            &mut incoming,
                            &mut |v| write_rtc_frame(&mut rtc, open_channel_id, OutboundTransportFrame::Json(v)),
                        );
                    }
                }
            }
        }
    }

    abort_peer_jobs(
        core,
        &mut outgoing_file,
        &mut outgoing_text,
        &mut incoming,
        "The connection to the PairDrop device was lost.",
    )
    .await;
    if closed {
        RtcSessionEnd::Left
    } else {
        end.unwrap_or(RtcSessionEnd::Lost { was_open })
    }
}

enum OutboundTransportFrame {
    Json(serde_json::Value),
    Binary(Vec<u8>),
}

fn write_rtc_frame(
    rtc: &mut Rtc,
    channel_id: Option<ChannelId>,
    frame: OutboundTransportFrame,
) -> bool {
    let Some(cid) = channel_id else {
        return false;
    };
    let Some(mut ch) = rtc.channel(cid) else {
        return false;
    };
    match frame {
        OutboundTransportFrame::Json(v) => ch.write(false, v.to_string().as_bytes()).unwrap_or(false),
        OutboundTransportFrame::Binary(b) => ch.write(true, &b).unwrap_or(false),
    }
}

async fn abort_peer_jobs(
    core: &NexSendCore,
    outgoing_file: &mut Option<OutgoingTransferJob>,
    outgoing_text: &mut Option<OutgoingTextJob>,
    incoming: &mut Option<IncomingBatchPending>,
    reason: &str,
) {
    if let Some(job) = outgoing_file.take() {
        core.fail_transfer(&job.transfer_id, reason);
        let _ = job.reply_tx.send(Err(CoreError::ConnectionFailed {
            detail: reason.to_string(),
        }));
    }
    if let Some(job) = outgoing_text.take() {
        core.fail_transfer(&job.transfer_id, reason);
        let _ = job.reply_tx.send(Err(CoreError::ConnectionFailed {
            detail: reason.to_string(),
        }));
    }
    if let Some(mut inc) = incoming.take() {
        if let Some(cur) = inc.current_file.take() {
            drop(cur.writer);
            let _ = fs::remove_file(&cur.staged.part_path).await;
        }
        core.fail_transfer(&inc.session_id, reason);
    }
}

async fn start_outgoing_files(
    core: &NexSendCore,
    peer_profile: &DeviceProfile,
    transfer_id: String,
    files: Vec<OutgoingFileSpec>,
    reply_tx: oneshot::Sender<CoreResult<CompletedLanTransfer>>,
    slot: &mut Option<OutgoingTransferJob>,
    send_json: &mut (dyn FnMut(serde_json::Value) -> bool + Send),
) {
    if slot.is_some() {
        let msg = "Another PairDrop transfer is already active with this peer".to_string();
        core.fail_transfer(&transfer_id, &msg);
        let _ = reply_tx.send(Err(CoreError::ActionUnavailable { message: msg }));
        return;
    }

    let now = now_unix_ms();
    let empty_hash = compute_blake3_hex(&[]);
    let mut manifests = Vec::with_capacity(files.len());
    let mut header = Vec::with_capacity(files.len());
    let mut file_sizes = Vec::with_capacity(files.len());
    let mut total_size = 0u64;
    let mut images_only = true;
    for f in &files {
        if !f.mime_type.starts_with("image/") {
            images_only = false;
        }
        let sz = fs::metadata(&f.local_disk_path)
            .await
            .map(|m| m.len())
            .unwrap_or(0);
        file_sizes.push(sz);
        total_size = total_size.saturating_add(sz);
        let file_name = Path::new(&f.relative_path)
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or(&f.relative_path)
            .to_string();
        manifests.push(TransferItemManifest {
            file_id: f.file_id.clone(),
            relative_path: f.relative_path.clone(),
            size_bytes: sz,
            mime_type: f.mime_type.clone(),
            content_kind: f.content_kind,
            total_chunks: 1,
            full_file_blake3_hex: empty_hash.clone(),
            thumbnail_base64: core.staged_thumbnail_for_item(&f.file_id, &f.relative_path),
            is_executable_warning: is_executable_or_risky(&f.relative_path),
            modified_unix_ms: Some(now),
        });
        header.push(PairDropFileHeaderItem {
            name: file_name,
            mime: f.mime_type.clone(),
            size: sz,
        });
    }

    if !core
        .state_snapshot(now)
        .active_transfers
        .iter()
        .any(|t| t.transfer_id == transfer_id)
    {
        core.register_queued_outgoing_transfer(
            &transfer_id,
            &peer_profile.device_id,
            &peer_profile.display_name,
            TransportKind::Relay,
            manifests,
            now,
        );
    }

    let thumb_url = files
        .first()
        .filter(|f| f.mime_type.starts_with("image/"))
        .and_then(|f| core.staged_thumbnail_for_item(&f.file_id, &f.relative_path))
        .map(|b64| {
            if b64.starts_with("data:") {
                b64
            } else {
                format!("data:image/jpeg;base64,{b64}")
            }
        })
        .unwrap_or_default();

    let req_msg = serde_json::json!({
        "type": "request",
        "header": header,
        "totalSize": total_size,
        "imagesOnly": images_only,
        "thumbnailDataUrl": thumb_url,
    });
    if !send_json(req_msg) {
        let msg = "PairDrop peer transport channel is not open".to_string();
        core.fail_transfer(&transfer_id, &msg);
        let _ = reply_tx.send(Err(CoreError::ConnectionFailed { detail: msg }));
        return;
    }

    *slot = Some(OutgoingTransferJob {
        transfer_id,
        files,
        file_sizes,
        reply_tx,
        stage: OutgoingStage::AwaitingResponse,
        sent_bytes_total: 0,
    });
}

fn start_outgoing_text(
    core: &NexSendCore,
    peer_profile: &DeviceProfile,
    transfer_id: String,
    text_content: String,
    reply_tx: oneshot::Sender<CoreResult<()>>,
    slot: &mut Option<OutgoingTextJob>,
    send_json: &mut (dyn FnMut(serde_json::Value) -> bool + Send),
) {
    if slot.is_some() {
        let msg = "Another PairDrop message is already awaiting delivery".to_string();
        core.fail_transfer(&transfer_id, &msg);
        let _ = reply_tx.send(Err(CoreError::ActionUnavailable { message: msg }));
        return;
    }
    let now = now_unix_ms();
    if !core
        .state_snapshot(now)
        .active_transfers
        .iter()
        .any(|t| t.transfer_id == transfer_id)
    {
        let raw_bytes = text_content.as_bytes();
        let manifest = TransferItemManifest {
            file_id: format!("txt-{now}"),
            relative_path: format!("Received_Note_{now}.txt"),
            size_bytes: raw_bytes.len() as u64,
            mime_type: "text/plain".to_string(),
            content_kind: TransferContentKind::TextOrLink,
            total_chunks: 1,
            full_file_blake3_hex: compute_blake3_hex(raw_bytes),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: Some(now),
        };
        core.register_queued_outgoing_transfer(
            &transfer_id,
            &peer_profile.device_id,
            &peer_profile.display_name,
            TransportKind::Relay,
            vec![manifest],
            now,
        );
    }
    let encoded = base64::engine::general_purpose::STANDARD.encode(text_content.as_bytes());
    if !send_json(serde_json::json!({
        "type": "text",
        "text": encoded,
    })) {
        let msg = "PairDrop peer transport channel is not open".to_string();
        core.fail_transfer(&transfer_id, &msg);
        let _ = reply_tx.send(Err(CoreError::ConnectionFailed { detail: msg }));
        return;
    }
    *slot = Some(OutgoingTextJob {
        transfer_id,
        reply_tx,
    });
}

fn handle_consent_resolved(
    core: &NexSendCore,
    session_id: &str,
    accepted: bool,
    save_dir: PathBuf,
    incoming: &mut Option<IncomingBatchPending>,
    send_json: &mut (dyn FnMut(serde_json::Value) -> bool + Send),
) {
    let Some(inc) = incoming.as_mut() else {
        return;
    };
    if inc.session_id != session_id {
        return;
    }
    let _ = send_json(serde_json::json!({
        "type": "files-transfer-response",
        "accepted": accepted,
    }));
    if accepted {
        let (chosen_dir, accepted_file_ids) = core.incoming_transfer_consent_options(session_id);
        inc.accepted = true;
        inc.save_dir = Some(chosen_dir.unwrap_or(save_dir));
        inc.accepted_file_ids = accepted_file_ids;
    } else {
        *incoming = None;
    }
}

async fn open_next_outgoing_file(
    core: &NexSendCore,
    job: &mut OutgoingTransferJob,
    idx: usize,
    send_frame: &mut (dyn FnMut(OutboundTransportFrame) -> bool + Send),
) -> Result<(), String> {
    let spec = &job.files[idx];
    let file = File::open(&spec.local_disk_path)
        .await
        .map_err(|e| format!("Failed opening {}: {e}", spec.relative_path))?;
    let meta = file
        .metadata()
        .await
        .map_err(|e| format!("Failed reading metadata: {e}"))?;
    let file_size = meta.len();
    let file_name = Path::new(&spec.relative_path)
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or(&spec.relative_path)
        .to_string();
    if !send_frame(OutboundTransportFrame::Json(serde_json::json!({
        "type": "header",
        "size": file_size,
        "name": file_name,
        "mime": spec.mime_type,
    }))) {
        return Err("Failed sending PairDrop file header".to_string());
    }
    core.set_transfer_live_bytes(&job.transfer_id, &spec.file_id, 0, now_unix_ms());
    job.stage = OutgoingStage::Sending {
        file_idx: idx,
        file: Some(file),
        file_offset: 0,
        file_size,
        partition_sent: 0,
        awaiting_partition_ack: false,
        awaiting_file_complete: file_size == 0,
        pending_buf: None,
    };
    Ok(())
}

/// Pumps outgoing 64,000-byte chunks up to the 1MB partition boundary.
/// Returns `(wrote_any, sctp_backpressure)`.
async fn pump_outgoing_file(
    core: &NexSendCore,
    peer_profile: &DeviceProfile,
    slot: &mut Option<OutgoingTransferJob>,
    send_frame: &mut (dyn FnMut(OutboundTransportFrame) -> bool + Send),
) -> (bool, bool) {
    let Some(mut job) = slot.take() else {
        return (false, false);
    };

    if core.is_transfer_stopped(&job.transfer_id) {
        let msg = "Cancelled by sender".to_string();
        core.fail_transfer(&job.transfer_id, &msg);
        let _ = job.reply_tx.send(Err(CoreError::IoError { message: msg }));
        return (false, false);
    }

    let finish_err = |j: OutgoingTransferJob, msg: String| {
        core.fail_transfer(&j.transfer_id, &msg);
        let _ = j.reply_tx.send(Err(CoreError::IoError { message: msg }));
    };

    let mut wrote_any = false;
    for _ in 0..8 {
        match &mut job.stage {
            OutgoingStage::AwaitingResponse => {
                *slot = Some(job);
                return (wrote_any, false);
            }
            OutgoingStage::Sending {
                file_idx,
                file,
                file_offset,
                file_size,
                partition_sent,
                awaiting_partition_ack,
                awaiting_file_complete,
                pending_buf,
            } => {
                if *awaiting_partition_ack || *awaiting_file_complete {
                    *slot = Some(job);
                    return (wrote_any, false);
                }
                let file_id = job.files[*file_idx].file_id.clone();

                if let Some(buf) = pending_buf.take() {
                    let len = buf.len() as u64;
                    if !send_frame(OutboundTransportFrame::Binary(buf.clone())) {
                        *pending_buf = Some(buf);
                        *slot = Some(job);
                        return (wrote_any, true);
                    }
                    wrote_any = true;
                    *file_offset += len;
                    *partition_sent += len;
                    job.sent_bytes_total += len;
                    core.set_transfer_live_bytes(
                        &job.transfer_id,
                        &file_id,
                        *file_offset,
                        now_unix_ms(),
                    );
                } else {
                    let Some(ref mut f) = file else {
                        *awaiting_file_complete = true;
                        *slot = Some(job);
                        return (wrote_any, false);
                    };
                    let mut buf = vec![0u8; PAIRDROP_CHUNK_SIZE];
                    match f.read(&mut buf).await {
                        Ok(0) => {
                            *awaiting_file_complete = true;
                            *slot = Some(job);
                            return (wrote_any, false);
                        }
                        Ok(n) => {
                            buf.truncate(n);
                            if !send_frame(OutboundTransportFrame::Binary(buf.clone())) {
                                *pending_buf = Some(buf);
                                *slot = Some(job);
                                return (wrote_any, true);
                            }
                            wrote_any = true;
                            *file_offset += n as u64;
                            *partition_sent += n as u64;
                            job.sent_bytes_total += n as u64;
                            core.set_transfer_live_bytes(
                                &job.transfer_id,
                                &file_id,
                                *file_offset,
                                now_unix_ms(),
                            );
                        }
                        Err(e) => {
                            finish_err(job, format!("Read error: {e}"));
                            return (wrote_any, false);
                        }
                    }
                }

                if *file_offset >= *file_size {
                    *awaiting_file_complete = true;
                    *slot = Some(job);
                    return (wrote_any, false);
                }
                if *partition_sent >= PAIRDROP_PARTITION_SIZE {
                    *awaiting_partition_ack = true;
                    let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                        "type": "partition",
                        "offset": *file_offset,
                    })));
                    wrote_any = true;
                    *slot = Some(job);
                    return (wrote_any, false);
                }
            }
        }
    }

    let _ = peer_profile;
    *slot = Some(job);
    (wrote_any, false)
}

#[allow(clippy::too_many_arguments)]
async fn handle_pairdrop_app_message(
    core: &NexSendCore,
    peer_id: &str,
    peer_profile: &mut DeviceProfile,
    default_save_dir: &Path,
    self_tx: &mpsc::UnboundedSender<PeerTaskMsg>,
    outgoing_file: &mut Option<OutgoingTransferJob>,
    outgoing_text: &mut Option<OutgoingTextJob>,
    incoming: &mut Option<IncomingBatchPending>,
    val: serde_json::Value,
    bin_chunk: Option<Vec<u8>>,
    send_frame: &mut (dyn FnMut(OutboundTransportFrame) -> bool + Send),
) {
    if let Some(chunk) = bin_chunk {
        if let Some(ref mut inc) = incoming {
            if core.is_transfer_stopped(&inc.session_id) {
                let mut stopped_inc = incoming.take().unwrap();
                if let Some(cur) = stopped_inc.current_file.take() {
                    drop(cur.writer);
                    let _ = fs::remove_file(&cur.staged.part_path).await;
                }
                return;
            }
            if let Some(ref mut cur) = inc.current_file {
                // Never write more than the size the user consented to.
                let within_declared_size = cur
                    .received_bytes
                    .checked_add(chunk.len() as u64)
                    .is_some_and(|total| total <= cur.expected_size);
                if !within_declared_size {
                    let part = cur.staged.part_path.clone();
                    let sid = inc.session_id.clone();
                    *incoming = None;
                    let _ = fs::remove_file(&part).await;
                    core.fail_transfer(&sid, "PairDrop peer sent more data than it declared.");
                    return;
                }
                if cur.writer.write_all(&chunk).await.is_err() {
                    let part = cur.staged.part_path.clone();
                    let sid = inc.session_id.clone();
                    *incoming = None;
                    let _ = fs::remove_file(&part).await;
                    core.fail_transfer(&sid, "Disk write error receiving PairDrop file");
                    return;
                }
                cur.received_bytes += chunk.len() as u64;
                core.set_transfer_live_bytes(
                    &inc.session_id,
                    &cur.file_id,
                    cur.received_bytes,
                    now_unix_ms(),
                );
                let prog = if inc.total_size > 0 {
                    ((inc.total_bytes_received + cur.received_bytes) as f64
                        / inc.total_size as f64)
                        .min(1.0)
                } else {
                    1.0
                };
                if prog - cur.last_reported_progress >= PAIRDROP_PROGRESS_MIN_DELTA
                    || cur.received_bytes >= cur.expected_size
                {
                    cur.last_reported_progress = prog;
                    let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                        "type": "progress",
                        "progress": prog,
                    })));
                }
                if cur.received_bytes >= cur.expected_size {
                    let finished = inc.current_file.take().unwrap();
                    let ok = finalize_incoming_pairdrop_file(
                        core,
                        &peer_profile.display_name,
                        inc,
                        finished,
                        send_frame,
                    )
                    .await;
                    if !ok {
                        *incoming = None;
                        return;
                    }
                    if inc.headers.is_empty() && inc.current_file.is_none() {
                        let completed = incoming.take().unwrap();
                        core.finalize_received_transfer(
                            &completed.session_id,
                            completed.saved_paths,
                            now_unix_ms(),
                        );
                    }
                }
            }
        }
        return;
    }

    let msg_type = val.get("type").and_then(|v| v.as_str()).unwrap_or("");
    match msg_type {
        "display-name-changed" => {
            if let Some(dn) = val.get("displayName").and_then(|v| v.as_str()) {
                let clean = dn.trim();
                if !clean.is_empty() {
                    peer_profile.display_name = clean.to_string();
                    core.notify_compat_peer_discovered(
                        peer_profile.clone(),
                        DiscoveryMethod::PairDrop,
                        vec![TransportEndpoint {
                            kind: TransportKind::Relay,
                            address: format!("{PAIRDROP_ENDPOINT_PREFIX}{peer_id}"),
                            rtt_ms: Some(25),
                        }],
                        PeerProtocolKind::PairDrop,
                        Some("PairDrop".to_string()),
                        now_unix_ms(),
                    );
                }
            }
        }
        "request" => {
            let Ok(req) = serde_json::from_value::<PairDropRequestMsg>(val.clone()) else {
                let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                    "type": "files-transfer-response",
                    "accepted": false,
                })));
                return;
            };
            if incoming.is_some() || req.header.is_empty() {
                let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                    "type": "files-transfer-response",
                    "accepted": false,
                })));
                return;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let cfg_dl = snap.settings.save_rules.default_download_dir.trim();
            let effective_save_dir = if cfg_dl.is_empty() || cfg_dl == "Downloads/NexSend" {
                default_save_dir.to_path_buf()
            } else {
                PathBuf::from(cfg_dl)
            };
            if core
                .verify_sufficient_storage(&effective_save_dir, req.total_size)
                .is_err()
            {
                let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                    "type": "files-transfer-response",
                    "accepted": false,
                })));
                return;
            }

            let now = now_unix_ms();
            let mut manifests = Vec::with_capacity(req.header.len());
            let empty_hash = compute_blake3_hex(&[]);
            for (i, item) in req.header.iter().enumerate() {
                let clean_rel = sanitize_relative_path(&item.name)
                    .unwrap_or_else(|_| format!("pairdrop_file_{i}.bin"));
                let kind = if item.mime.starts_with("image/") || item.mime.starts_with("video/") {
                    TransferContentKind::PhotoOrVideo
                } else {
                    TransferContentKind::File
                };
                let thumb = if i == 0 {
                    req.thumbnail_data_url
                        .strip_prefix("data:image/jpeg;base64,")
                        .or_else(|| req.thumbnail_data_url.strip_prefix("data:image/png;base64,"))
                        .map(ToString::to_string)
                } else {
                    None
                };
                manifests.push(TransferItemManifest {
                    file_id: format!("pd-{i}"),
                    relative_path: clean_rel.clone(),
                    size_bytes: item.size,
                    mime_type: if item.mime.trim().is_empty() {
                        "application/octet-stream".to_string()
                    } else {
                        item.mime.clone()
                    },
                    content_kind: kind,
                    total_chunks: 1,
                    full_file_blake3_hex: empty_hash.clone(),
                    thumbnail_base64: thumb,
                    is_executable_warning: is_executable_or_risky(&clean_rel),
                    modified_unix_ms: Some(now),
                });
            }

            let session_id = core.next_transfer_id("pd-rx", now);
            if core
                // A PairDrop peer is named by the signaling server, not by a key it proved.
                .handle_incoming_transfer_offer_checked(
                    &session_id,
                    peer_profile.clone(),
                    SenderIdentityProof::Unverified,
                    manifests,
                    None,
                    TransportKind::Relay,
                    PAIRDROP_CHUNK_SIZE as u32,
                    b"",
                    false,
                    Some(&effective_save_dir),
                    now,
                )
                .is_err()
            {
                let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                    "type": "files-transfer-response",
                    "accepted": false,
                })));
                return;
            }

            let initial_status = core
                .state_snapshot(now)
                .active_transfers
                .into_iter()
                .find(|t| t.transfer_id == session_id)
                .map(|t| t.status)
                .unwrap_or(TransferStatus::AwaitingReceiverApproval);

            let auto_accepted = initial_status == TransferStatus::InProgress;
            let batch = IncomingBatchPending {
                session_id: session_id.clone(),
                headers: req.header.into_iter().collect(),
                total_size: req.total_size,
                total_bytes_received: 0,
                saved_paths: Vec::new(),
                received_files: 0,
                accepted_file_ids: None,
                save_dir: auto_accepted.then_some(effective_save_dir.clone()),
                accepted: auto_accepted,
                current_file: None,
            };

            if auto_accepted {
                let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                    "type": "files-transfer-response",
                    "accepted": true,
                })));
            } else {
                let c = core.clone();
                let sid = session_id.clone();
                let tx = self_tx.clone();
                let sd = effective_save_dir.clone();
                tokio::spawn(async move {
                    let choice = c.wait_for_incoming_transfer_decision(&sid).await;
                    let _ = tx.send(PeerTaskMsg::ConsentResolved {
                        session_id: sid,
                        accepted: choice != ReceiverDecisionChoice::Decline,
                        save_dir: sd,
                    });
                });
            }
            *incoming = Some(batch);
        }
        "files-transfer-response" => {
            let accepted = val
                .get("accepted")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let Some(mut job) = outgoing_file.take() else {
                return;
            };
            if !accepted {
                let reason = val
                    .get("reason")
                    .and_then(|v| v.as_str())
                    .unwrap_or("Declined by PairDrop peer");
                core.fail_transfer(&job.transfer_id, reason);
                let _ = job.reply_tx.send(Err(CoreError::ActionUnavailable {
                    message: format!("{} declined the transfer.", peer_profile.display_name),
                }));
                return;
            }
            if let Err(err) = open_next_outgoing_file(core, &mut job, 0, send_frame).await {
                core.fail_transfer(&job.transfer_id, &err);
                let _ = job.reply_tx.send(Err(CoreError::IoError { message: err }));
                return;
            }
            *outgoing_file = Some(job);
        }
        "header" => {
            let Some(ref mut inc) = incoming else {
                return;
            };
            if !inc.accepted {
                return;
            }
            let Ok(hdr) = serde_json::from_value::<PairDropFileHeaderMsg>(val) else {
                return;
            };
            // The user consented to the files listed in the `request`. Each `header` must
            // announce the next of those files, unchanged, and only once the previous file is
            // complete; otherwise a peer could swap the name or size after consent or leave
            // orphaned partial files behind.
            let matches_consent = inc.current_file.is_none()
                && inc
                    .headers
                    .front()
                    .is_some_and(|consented| consented.name == hdr.name && consented.size == hdr.size);
            if !matches_consent {
                let mut rejected = incoming.take().unwrap();
                if let Some(cur) = rejected.current_file.take() {
                    drop(cur.writer);
                    let _ = fs::remove_file(&cur.staged.part_path).await;
                }
                core.fail_transfer(
                    &rejected.session_id,
                    "PairDrop file header did not match the accepted request.",
                );
                return;
            }
            let idx = inc.received_files;
            let file_id = format!("pd-{idx}");
            let base_dir = inc
                .save_dir
                .clone()
                .unwrap_or_else(|| default_save_dir.to_path_buf());
            let Ok(staged) = prepare_incoming_part_file(
                core,
                &base_dir,
                Some(base_dir.clone()),
                &peer_profile.display_name,
                &hdr.mime,
                &hdr.name,
                "pd",
            )
            .await
            else {
                let sid = inc.session_id.clone();
                *incoming = None;
                core.fail_transfer(&sid, "Invalid incoming file path in PairDrop header");
                return;
            };
            let Ok(writer) = File::create(&staged.part_path).await else {
                let sid = inc.session_id.clone();
                *incoming = None;
                core.fail_transfer(&sid, "Cannot create destination file for PairDrop transfer");
                return;
            };
            let active = IncomingActiveFile {
                file_id,
                expected_size: hdr.size,
                received_bytes: 0,
                last_reported_progress: 0.0,
                staged,
                writer,
                mime: hdr.mime,
            };
            if hdr.size == 0 {
                let ok = finalize_incoming_pairdrop_file(
                    core,
                    &peer_profile.display_name,
                    inc,
                    active,
                    send_frame,
                )
                .await;
                if !ok {
                    *incoming = None;
                    return;
                }
                if inc.headers.is_empty() && inc.current_file.is_none() {
                    let completed = incoming.take().unwrap();
                    core.finalize_received_transfer(
                        &completed.session_id,
                        completed.saved_paths,
                        now_unix_ms(),
                    );
                }
            } else {
                inc.current_file = Some(active);
            }
        }
        "partition" => {
            let offset = val
                .get("offset")
                .cloned()
                .unwrap_or(serde_json::json!(0));
            let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                "type": "partition-received",
                "offset": offset,
            })));
        }
        "partition-received" => {
            if let Some(ref mut job) = outgoing_file {
                if let OutgoingStage::Sending {
                    ref mut partition_sent,
                    ref mut awaiting_partition_ack,
                    ..
                } = job.stage
                {
                    *partition_sent = 0;
                    *awaiting_partition_ack = false;
                }
            }
        }
        "progress" => {
            if let Some(ref mut job) = outgoing_file {
                if let OutgoingStage::Sending {
                    file_idx,
                    file_size,
                    ..
                } = job.stage
                {
                    if let Some(p) = val.get("progress").and_then(|v| v.as_f64()) {
                        let total_all: u64 = job.file_sizes.iter().sum();
                        let prev_done: u64 = job.file_sizes[..file_idx].iter().sum();
                        let reported_cur =
                            ((total_all as f64) * p.clamp(0.0, 1.0)) as u64;
                        let approx_file =
                            reported_cur.saturating_sub(prev_done).min(file_size);
                        core.set_transfer_live_bytes(
                            &job.transfer_id,
                            &job.files[file_idx].file_id,
                            approx_file,
                            now_unix_ms(),
                        );
                    }
                }
            }
        }
        "file-transfer-complete" => {
            let Some(mut job) = outgoing_file.take() else {
                return;
            };
            let next_idx = match &job.stage {
                OutgoingStage::Sending { file_idx, .. } => {
                    let fid = job.files[*file_idx].file_id.clone();
                    let _ = core.ingest_transfer_chunk_preverified(
                        &job.transfer_id,
                        &fid,
                        0,
                        now_unix_ms(),
                    );
                    *file_idx + 1
                }
                _ => job.files.len(),
            };
            if next_idx < job.files.len() {
                if let Err(err) = open_next_outgoing_file(core, &mut job, next_idx, send_frame).await
                {
                    core.fail_transfer(&job.transfer_id, &err);
                    let _ = job.reply_tx.send(Err(CoreError::IoError { message: err }));
                    return;
                }
                *outgoing_file = Some(job);
            } else {
                let total_bytes: u64 = job.file_sizes.iter().sum();
                let sas = crate::identity::derive_sas_verification(
                    &core.local_identity().profile.public_key_hex,
                    &peer_profile.public_key_hex,
                    job.transfer_id.as_bytes(),
                );
                core.complete_outgoing_transfer(&job.transfer_id, now_unix_ms());
                let _ = job.reply_tx.send(Ok(CompletedLanTransfer {
                    transfer_id: job.transfer_id,
                    peer_profile: peer_profile.clone(),
                    sas,
                    saved_files: job.files.iter().map(|f| f.local_disk_path.clone()).collect(),
                    total_bytes,
                }));
            }
        }
        "text" => {
            // PairDrop delivers text without a consent step. Keep that bounded: nothing from a
            // blocked device, and nothing larger than the text limit used everywhere else.
            if core.is_peer_blocked(&peer_profile.device_id) {
                return;
            }
            if let Some(encoded) = val
                .get("text")
                .and_then(|v| v.as_str())
                .filter(|encoded| encoded.len() <= PAIRDROP_MAX_TEXT_BASE64_BYTES)
            {
                if let Ok(bytes) = base64::engine::general_purpose::STANDARD.decode(encoded.trim()) {
                    if let Ok(txt) = String::from_utf8(bytes) {
                        core.notify_incoming_text_received(
                            peer_profile.display_name.clone(),
                            txt,
                            None,
                            now_unix_ms(),
                        );
                        let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
                            "type": "message-transfer-complete"
                        })));
                    }
                }
            }
        }
        "message-transfer-complete" => {
            if let Some(job) = outgoing_text.take() {
                core.complete_outgoing_transfer(&job.transfer_id, now_unix_ms());
                let _ = job.reply_tx.send(Ok(()));
            }
        }
        _ => {}
    }
}

async fn finalize_incoming_pairdrop_file(
    core: &NexSendCore,
    sender_display_name: &str,
    inc: &mut IncomingBatchPending,
    mut file: IncomingActiveFile,
    send_frame: &mut (dyn FnMut(OutboundTransportFrame) -> bool + Send),
) -> bool {
    let _ = file.writer.flush().await;
    drop(file.writer);

    let accepted_header = inc.headers.pop_front();
    inc.total_bytes_received = inc.total_bytes_received.saturating_add(file.received_bytes);

    let size_ok = file.received_bytes == file.expected_size
        && accepted_header
            .as_ref()
            .is_none_or(|h| h.size == file.received_bytes);
    if !size_ok {
        let _ = fs::remove_file(&file.staged.part_path).await;
        core.fail_transfer(
            &inc.session_id,
            "Received file size differed from PairDrop header declaration.",
        );
        return false;
    }

    inc.received_files += 1;
    let is_wanted =
        inc.accepted_file_ids.as_ref().is_none_or(|wanted| wanted.contains(&file.file_id));
    if !is_wanted {
        let _ = fs::remove_file(&file.staged.part_path).await;
        let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
            "type": "file-transfer-complete"
        })));
        return true;
    }

    let Ok(final_path) =
        finalize_incoming_part_file(core, &file.staged, file.received_bytes, None).await
    else {
        core.fail_transfer(&inc.session_id, "Failed to finalize PairDrop incoming file.");
        return false;
    };

    let _ = core.ingest_transfer_chunk_preverified(&inc.session_id, &file.file_id, 0, now_unix_ms());
    if file.mime.starts_with("text/") && file.received_bytes <= 1024 * 1024 {
        if let Ok(txt) = fs::read_to_string(&final_path).await {
            let sender_lbl = if sender_display_name.trim().is_empty() {
                "PairDrop Peer".to_string()
            } else {
                sender_display_name.to_string()
            };
            core.notify_incoming_text_received(
                sender_lbl,
                txt,
                Some(final_path.display().to_string()),
                now_unix_ms(),
            );
        }
    }
    inc.saved_paths.push(final_path.display().to_string());
    let _ = send_frame(OutboundTransportFrame::Json(serde_json::json!({
        "type": "file-transfer-complete"
    })));
    true
}

/// Spawns the persistent background PairDrop signaling + WebRTC/WSPeer runtime loop.
pub(crate) fn spawn_runtime_pairdrop_loop(
    core: NexSendCore,
    base_bind_ip: IpAddr,
    default_save_dir: PathBuf,
    mut shutdown_rx: watch::Receiver<bool>,
    mut reconfig_rx: watch::Receiver<u64>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let (hub_tx, mut hub_rx) = mpsc::unbounded_channel::<PairDropHubCommand>();
        core.set_pairdrop_hub_tx(Some(hub_tx));

        let tls_cfg = build_webpki_tls_client_config();
        let mut last_server_url = String::new();
        let mut backoff_secs: u64 = 4;

        let fail_offline_send = |hub_cmd: PairDropHubCommand, reason: &str| match hub_cmd {
            PairDropHubCommand::SendFiles {
                transfer_id,
                reply_tx,
                ..
            } => {
                core.fail_transfer(&transfer_id, reason);
                let _ = reply_tx.send(Err(CoreError::ActionUnavailable {
                    message: reason.to_string(),
                }));
            }
            PairDropHubCommand::SendText {
                transfer_id,
                reply_tx,
                ..
            } => {
                core.fail_transfer(&transfer_id, reason);
                let _ = reply_tx.send(Err(CoreError::ActionUnavailable {
                    message: reason.to_string(),
                }));
            }
            PairDropHubCommand::Control(_) => {}
        };

        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let should_run = core.is_server_running() && snap.settings.enable_pairdrop_compat;
            if !should_run {
                backoff_secs = 4;
                core.remove_peers_by_protocol(PeerProtocolKind::PairDrop);
                core.patch_pairdrop_status(|st| {
                    st.enabled = snap.settings.enable_pairdrop_compat;
                    st.connected = false;
                    st.active_pair_key = None;
                    st.public_room_id = None;
                    st.paired_room_count = snap.settings.pairdrop_room_secrets.len();
                    st.last_error = None;
                });
                // Drain pending commands cleanly while stopped
                while let Ok(cmd) = hub_rx.try_recv() {
                    fail_offline_send(cmd, "PairDrop compatibility is disabled.");
                }
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() { break; }
                    }
                    _ = reconfig_rx.changed() => continue,
                    maybe_cmd = hub_rx.recv() => {
                        if let Some(cmd) = maybe_cmd {
                            fail_offline_send(cmd, "PairDrop compatibility is disabled.");
                        }
                    }
                }
                continue;
            }

            if snap.settings.pairdrop_server_url != last_server_url {
                last_server_url = snap.settings.pairdrop_server_url.clone();
                backoff_secs = 4;
            }

            let parsed = match parse_pairdrop_base_url(&snap.settings.pairdrop_server_url) {
                Ok(p) => p,
                Err(_) => {
                    core.patch_pairdrop_status(|st| {
                        st.enabled = true;
                        st.connected = false;
                        st.last_error = Some("Invalid PairDrop server URL".to_string());
                    });
                    tokio::select! {
                        _ = shutdown_rx.changed() => break,
                        _ = reconfig_rx.changed() => continue,
                        _ = tokio::time::sleep(Duration::from_secs(5)) => continue,
                    }
                }
            };

            let loopback_mode = parsed.host == "127.0.0.1"
                || parsed.host.eq_ignore_ascii_case("localhost")
                || parsed.host == "::1";

            // In loopback test/sandbox runtimes, do not dial external internet PairDrop servers
            // when enabled by default unless explicitly reconfigured to a loopback URL.
            if base_bind_ip.is_loopback() && !loopback_mode {
                core.patch_pairdrop_status(|st| {
                    st.enabled = true;
                    st.connected = false;
                    st.server_url = snap.settings.pairdrop_server_url.clone();
                    st.last_error = None;
                });
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() { break; }
                    }
                    _ = reconfig_rx.changed() => {
                        backoff_secs = 4;
                        continue;
                    }
                    maybe_cmd = hub_rx.recv() => {
                        if let Some(cmd) = maybe_cmd {
                            fail_offline_send(cmd, "PairDrop signaling skipped on loopback interface.");
                        }
                    }
                }
                continue;
            }

            let ua = build_user_agent(snap.local_profile.platform);
            let http_cfg = tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() { break; }
                    continue;
                }
                _ = reconfig_rx.changed() => {
                    backoff_secs = 4;
                    continue;
                }
                cfg = fetch_pairdrop_config(&parsed, tls_cfg.clone(), ua) => cfg,
            };
            let ws_url = build_ws_endpoint_url(&parsed, http_cfg.as_ref());

            let origin = if (parsed.scheme == "https" && parsed.port == 443)
                || (parsed.scheme == "http" && parsed.port == 80)
            {
                format!("{}://{}", parsed.scheme, parsed.host)
            } else {
                format!("{}://{}:{}", parsed.scheme, parsed.host, parsed.port)
            };
            let address = SignallingAddress {
                url: ws_url,
                user_agent: ua,
                origin,
                tls: tls_cfg.clone(),
            };
            let Some(req) = address.request() else {
                tokio::select! {
                    _ = shutdown_rx.changed() => break,
                    _ = reconfig_rx.changed() => {
                        backoff_secs = 4;
                        continue;
                    }
                    _ = tokio::time::sleep(Duration::from_secs(3)) => continue,
                }
            };

            let ws_res = tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() { break; }
                    continue;
                }
                _ = reconfig_rx.changed() => {
                    backoff_secs = 4;
                    continue;
                }
                res = tokio::time::timeout(
                    PAIRDROP_CONNECT_TIMEOUT,
                    tokio_tungstenite::connect_async_tls_with_config(
                        req,
                        None,
                        false,
                        Some(Connector::Rustls(tls_cfg.clone())),
                    ),
                ) => res,
            };

            let (ws_stream, _) = match ws_res {
                Ok(Ok(conn)) => {
                    backoff_secs = 4;
                    conn
                }
                Ok(Err(err)) => {
                    core.patch_pairdrop_status(|st| {
                        st.enabled = true;
                        st.connected = false;
                        st.server_url = snap.settings.pairdrop_server_url.clone();
                        st.last_error = Some(format!("PairDrop signaling error: {err}"));
                    });
                    let wait = backoff_secs;
                    backoff_secs = (backoff_secs.saturating_mul(2)).min(60);
                    let deadline = tokio::time::Instant::now() + Duration::from_secs(wait);
                    loop {
                        tokio::select! {
                            _ = shutdown_rx.changed() => {
                                if *shutdown_rx.borrow() { return; }
                            }
                            _ = reconfig_rx.changed() => {
                                backoff_secs = 4;
                                break;
                            }
                            maybe_cmd = hub_rx.recv() => {
                                match maybe_cmd {
                                    Some(PairDropHubCommand::Control(PairDropControlAction::RefreshRooms)) => {
                                        backoff_secs = 4;
                                        break;
                                    }
                                    Some(other) => {
                                        fail_offline_send(other, "PairDrop signaling is reconnecting.");
                                    }
                                    None => break,
                                }
                            }
                            _ = tokio::time::sleep_until(deadline) => break,
                        }
                    }
                    continue;
                }
                Err(_) => {
                    core.patch_pairdrop_status(|st| {
                        st.enabled = true;
                        st.connected = false;
                        st.last_error = Some("PairDrop signaling connection timed out".to_string());
                    });
                    let wait = backoff_secs;
                    backoff_secs = (backoff_secs.saturating_mul(2)).min(60);
                    let deadline = tokio::time::Instant::now() + Duration::from_secs(wait);
                    loop {
                        tokio::select! {
                            _ = shutdown_rx.changed() => {
                                if *shutdown_rx.borrow() { return; }
                            }
                            _ = reconfig_rx.changed() => {
                                backoff_secs = 4;
                                break;
                            }
                            maybe_cmd = hub_rx.recv() => {
                                match maybe_cmd {
                                    Some(PairDropHubCommand::Control(PairDropControlAction::RefreshRooms)) => {
                                        backoff_secs = 4;
                                        break;
                                    }
                                    Some(other) => {
                                        fail_offline_send(other, "PairDrop signaling connection timed out.");
                                    }
                                    None => break,
                                }
                            }
                            _ = tokio::time::sleep_until(deadline) => break,
                        }
                    }
                    continue;
                }
            };

            let server_address = remote_address(&ws_stream);
            let (mut ws_sink, mut ws_read) = ws_stream.split();
            let (ws_out_tx, mut ws_out_rx) = mpsc::unbounded_channel::<String>();
            let mut door = RoomDoor::new(ws_out_tx.clone());
            let bound_local_ips = snap.local_ips.clone();
            let place = DevicePlace {
                local_ips: &snap.local_ips,
                default_save_dir: &default_save_dir,
                loopback_mode,
            };
            // Opened once the first connection is in its room, see `RoomDoor`.
            let (second_tx, second_rx) = mpsc::unbounded_channel::<String>();
            let mut second_rx = Some(second_rx);
            let mut second_door = Some(RoomDoor::new(second_tx));
            // Stays known after that door is given up: the server may still be announcing it.
            let mut second_id: Option<String> = None;
            let (event_tx, mut second_events) = mpsc::unbounded_channel();
            let mut link_check = tokio::time::interval(Duration::from_secs(1));
            link_check.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

            core.patch_pairdrop_status(|st| {
                st.enabled = true;
                st.connected = true;
                st.server_url = snap.settings.pairdrop_server_url.clone();
                st.last_error = None;
            });

            loop {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            let _ = ws_sink.send(WsMessage::Text(r#"{"type":"disconnect"}"#.into())).await;
                            break;
                        }
                    }
                    _ = reconfig_rx.changed() => {
                        let cur = core.state_snapshot(now_unix_ms());
                        if !core.is_server_running()
                            || !cur.settings.enable_pairdrop_compat
                            || cur.settings.pairdrop_server_url != snap.settings.pairdrop_server_url
                            || cur.local_ips != bound_local_ips
                        {
                            let _ = ws_sink.send(WsMessage::Text(r#"{"type":"disconnect"}"#.into())).await;
                            break;
                        }
                    }
                    Some(out_txt) = ws_out_rx.recv() => {
                        if ws_sink.send(WsMessage::Text(out_txt.into())).await.is_err() {
                            break;
                        }
                    }
                    _ = link_check.tick() => {
                        door.repair_lost_connections();
                        if let Some(second) = second_door.as_mut() {
                            second.repair_lost_connections();
                        }
                        let now = Instant::now();
                        let mut silent = door.hide_silent(now);
                        if let Some(second) = second_door.as_mut() {
                            silent.extend(second.hide_silent(now));
                        }
                        for id in silent {
                            if !door.shows(&id) && !second_door.as_ref().is_some_and(|second| second.shows(&id)) {
                                core.notify_peer_lost(&pairdrop_device_id(&id));
                            }
                        }
                    }
                    Some(event) = second_events.recv() => {
                        let Some(second) = second_door.as_mut() else { continue };
                        let gone = match event {
                            SecondDoorEvent::Closed => second.close(),
                            SecondDoorEvent::Message(message) => {
                                let kind = message.get("type").and_then(|v| v.as_str()).unwrap_or("");
                                if kind == "display-name" {
                                    second_id = message
                                        .get("peerId")
                                        .and_then(|v| v.as_str())
                                        .map(ToString::to_string);
                                    second.own_id = second_id.clone();
                                    let _ = second.out_tx.send(r#"{"type":"join-ip-room"}"#.to_string());
                                    continue;
                                }
                                let same_room = kind == "peers"
                                    && message["peers"].as_array().is_some_and(|peers| {
                                        peers.iter().any(|peer| peer["id"].as_str() == door.own_id.as_deref())
                                    });
                                if same_room {
                                    // Both connections come from the same address. Through the
                                    // second one others would only see this device twice.
                                    second_door = None;
                                    continue;
                                }
                                second
                                    .handle(&core, message, door.own_id.as_deref(), &place)
                                    .into_iter()
                                    .collect()
                            }
                        };
                        for id in gone.iter().filter(|id| !door.shows(id)) {
                            core.notify_peer_lost(&pairdrop_device_id(id));
                        }
                    }
                    Some(cmd) = hub_rx.recv() => {
                        match cmd {
                            PairDropHubCommand::Control(action) => match action {
                                PairDropControlAction::InitiatePair => {
                                    let _ = ws_out_tx.send(r#"{"type":"pair-device-initiate"}"#.to_string());
                                }
                                PairDropControlAction::JoinPairKey(pair_key) => {
                                    let msg = serde_json::json!({
                                        "type": "pair-device-join",
                                        "pairKey": pair_key,
                                    }).to_string();
                                    let _ = ws_out_tx.send(msg);
                                }
                                PairDropControlAction::CancelPair => {
                                    let _ = ws_out_tx.send(r#"{"type":"pair-device-cancel"}"#.to_string());
                                }
                                PairDropControlAction::JoinPublicRoom(maybe_id) => {
                                    match maybe_id {
                                        Some(room_id) => {
                                            let msg = serde_json::json!({
                                                "type": "join-public-room",
                                                "publicRoomId": room_id,
                                                "createIfInvalid": false,
                                            }).to_string();
                                            let _ = ws_out_tx.send(msg);
                                        }
                                        None => {
                                            let _ = ws_out_tx.send(r#"{"type":"create-public-room"}"#.to_string());
                                        }
                                    }
                                }
                                PairDropControlAction::LeavePublicRoom => {
                                    let _ = ws_out_tx.send(r#"{"type":"leave-public-room"}"#.to_string());
                                    core.patch_pairdrop_status(|st| st.public_room_id = None);
                                }
                                PairDropControlAction::UnpairSecret(secret) => {
                                    let msg = serde_json::json!({
                                        "type": "room-secrets-deleted",
                                        "roomSecrets": [secret],
                                    }).to_string();
                                    let _ = ws_out_tx.send(msg);
                                }
                                PairDropControlAction::RefreshRooms => {
                                    if let Some(second) = second_door.as_ref() {
                                        if second.own_id.is_some() && second.can_refresh() {
                                            let _ = second.out_tx.send(r#"{"type":"join-ip-room"}"#.to_string());
                                        }
                                    }
                                    if !door.can_refresh() {
                                        continue;
                                    }
                                    let cur = core.state_snapshot(now_unix_ms());
                                    let _ = ws_out_tx.send(r#"{"type":"join-ip-room"}"#.to_string());
                                    if !cur.settings.pairdrop_room_secrets.is_empty() {
                                        let msg = serde_json::json!({
                                            "type": "room-secrets",
                                            "roomSecrets": cur.settings.pairdrop_room_secrets,
                                        }).to_string();
                                        let _ = ws_out_tx.send(msg);
                                    }
                                }
                            },
                            PairDropHubCommand::SendFiles { transfer_id, peer_id, files, reply_tx } => {
                                if let Some(tracker) = tracker_of(&peer_id, &door, second_door.as_ref()) {
                                    let _ = tracker.handle_tx.send(PeerTaskMsg::StartSendFiles {
                                        transfer_id,
                                        files,
                                        reply_tx,
                                    });
                                } else {
                                    let msg = "PairDrop peer is offline or no longer in room".to_string();
                                    core.fail_transfer(&transfer_id, &msg);
                                    let _ = reply_tx.send(Err(CoreError::ConnectionFailed { detail: msg }));
                                }
                            }
                            PairDropHubCommand::SendText { transfer_id, peer_id, text_content, reply_tx } => {
                                if let Some(tracker) = tracker_of(&peer_id, &door, second_door.as_ref()) {
                                    let _ = tracker.handle_tx.send(PeerTaskMsg::StartSendText {
                                        transfer_id,
                                        text_content,
                                        reply_tx,
                                    });
                                } else {
                                    let msg = "PairDrop peer is offline".to_string();
                                    core.fail_transfer(&transfer_id, &msg);
                                    let _ = reply_tx.send(Err(CoreError::ConnectionFailed { detail: msg }));
                                }
                            }
                        }
                    }
                    maybe_ws = ws_read.next() => {
                        let Some(Ok(ws_msg)) = maybe_ws else {
                            break;
                        };
                        let text_payload = match ws_msg {
                            WsMessage::Text(t) => t.to_string(),
                            WsMessage::Binary(b) => String::from_utf8_lossy(&b).to_string(),
                            WsMessage::Close(_) => break,
                            WsMessage::Ping(p) => {
                                let _ = ws_sink.send(WsMessage::Pong(p)).await;
                                continue;
                            }
                            _ => continue,
                        };
                        let Ok(val) = serde_json::from_str::<serde_json::Value>(&text_payload) else {
                            continue;
                        };
                        let mtype = val.get("type").and_then(|v| v.as_str()).unwrap_or("");
                        match mtype {
                            "ping" => {
                                let _ = ws_out_tx.send(r#"{"type":"pong"}"#.to_string());
                            }
                            "ws-config" => {
                                if let Ok(cfg) = serde_json::from_value::<PairDropWsConfig>(val["wsConfig"].clone()) {
                                    let fallback = cfg.ws_fallback;
                                    door.config = cfg;
                                    core.patch_pairdrop_status(|st| st.ws_fallback = fallback);
                                }
                            }
                            "display-name" => {
                                let pid = val.get("peerId").and_then(|v| v.as_str()).map(ToString::to_string);
                                let dname = val.get("displayName").and_then(|v| v.as_str()).map(ToString::to_string);
                                let devname = val.get("deviceName").and_then(|v| v.as_str()).map(ToString::to_string);
                                door.own_id = pid.clone();
                                core.patch_pairdrop_status(|st| {
                                    st.connected = true;
                                    st.peer_id = pid;
                                    st.display_name = dname;
                                    st.device_name = devname;
                                });
                                let cur = core.state_snapshot(now_unix_ms());
                                let _ = ws_out_tx.send(r#"{"type":"join-ip-room"}"#.to_string());
                                if !cur.settings.pairdrop_room_secrets.is_empty() {
                                    let msg = serde_json::json!({
                                        "type": "room-secrets",
                                        "roomSecrets": cur.settings.pairdrop_room_secrets,
                                    }).to_string();
                                    let _ = ws_out_tx.send(msg);
                                }
                            }
                            "peers" => {
                                door.handle(&core, val, second_id.as_deref(), &place);
                                if let (Some(first), Some(out_rx)) = (server_address, second_rx.take()) {
                                    tokio::spawn(run_second_door(
                                        address.clone(),
                                        first,
                                        out_rx,
                                        event_tx.clone(),
                                    ));
                                }
                            }
                            "pair-device-initiated" => {
                                let pair_key = val.get("pairKey").and_then(|v| v.as_str()).map(ToString::to_string);
                                if let Some(sec) = val.get("roomSecret").and_then(|v| v.as_str()) {
                                    core.add_pairdrop_room_secret(sec.to_string());
                                }
                                core.patch_pairdrop_status(|st| {
                                    st.active_pair_key = pair_key;
                                    st.last_error = None;
                                });
                            }
                            "pair-device-joined" => {
                                if let Some(sec) = val.get("roomSecret").and_then(|v| v.as_str()) {
                                    core.add_pairdrop_room_secret(sec.to_string());
                                }
                                core.patch_pairdrop_status(|st| {
                                    st.active_pair_key = None;
                                    st.last_error = None;
                                });
                            }
                            "pair-device-canceled" => {
                                core.patch_pairdrop_status(|st| {
                                    st.active_pair_key = None;
                                });
                            }
                            "pair-device-join-key-invalid" => {
                                core.patch_pairdrop_status(|st| {
                                    st.last_error = Some("PairDrop pairing key is invalid or expired.".to_string());
                                });
                            }
                            "join-key-rate-limit" => {
                                core.patch_pairdrop_status(|st| {
                                    st.last_error = Some("PairDrop rate limit reached. Wait 10 seconds.".to_string());
                                });
                            }
                            "room-secret-regenerated" => {
                                if let (Some(old_s), Some(new_s)) = (
                                    val.get("oldRoomSecret").and_then(|v| v.as_str()),
                                    val.get("newRoomSecret").and_then(|v| v.as_str()),
                                ) {
                                    core.replace_pairdrop_room_secret(old_s, new_s.to_string());
                                    let msg = serde_json::json!({
                                        "type": "room-secrets",
                                        "roomSecrets": [new_s],
                                    }).to_string();
                                    let _ = ws_out_tx.send(msg);
                                }
                            }
                            "secret-room-deleted" => {
                                if let Some(sec) = val.get("roomSecret").and_then(|v| v.as_str()) {
                                    core.remove_pairdrop_room_secret(sec);
                                }
                            }
                            "public-room-created" => {
                                let rid = val.get("roomId").and_then(|v| v.as_str()).map(ToString::to_string);
                                core.patch_pairdrop_status(|st| {
                                    st.public_room_id = rid;
                                    st.last_error = None;
                                });
                            }
                            "public-room-id-invalid" => {
                                core.patch_pairdrop_status(|st| {
                                    st.public_room_id = None;
                                    st.last_error = Some("PairDrop public room code not found.".to_string());
                                });
                            }
                            "public-room-left" => {
                                core.patch_pairdrop_status(|st| st.public_room_id = None);
                            }
                            _ => {
                                let gone = door.handle(&core, val, second_id.as_deref(), &place);
                                let elsewhere = |id: &String| {
                                    second_door.as_ref().is_some_and(|second| second.shows(id))
                                };
                                if let Some(id) = gone.filter(|id| !elsewhere(id)) {
                                    core.notify_peer_lost(&pairdrop_device_id(&id));
                                }
                            }
                        }
                    }
                }
            }

            let mut gone = door.close();
            if let Some(mut second) = second_door.take() {
                gone.extend(second.close());
            }
            for id in gone {
                core.notify_peer_lost(&pairdrop_device_id(&id));
            }
            core.patch_pairdrop_status(|st| {
                st.connected = false;
                st.active_pair_key = None;
            });

            if *shutdown_rx.borrow() {
                break;
            }
            tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() { break; }
                }
                _ = tokio::time::sleep(Duration::from_millis(800)) => {}
            }
        }

        core.set_pairdrop_hub_tx(None);
    })
}

fn tracker_of<'a>(
    peer_id: &str,
    door: &'a RoomDoor,
    second_door: Option<&'a RoomDoor>,
) -> Option<&'a PeerRoomTracker> {
    let through = |door: &'a RoomDoor| door.peers.get(peer_id);
    let (first, second) = (through(door), second_door.and_then(through));
    let connected = |peer: &&PeerRoomTracker| peer.link.connected.load(Ordering::Relaxed);
    first.filter(connected).or(second.filter(connected)).or(first).or(second)
}

/// Where this device is and where it keeps what it receives.
struct DevicePlace<'a> {
    local_ips: &'a [String],
    default_save_dir: &'a Path,
    loopback_mode: bool,
}

/// One connection to the signalling server, with the devices the server shows through it.
///
/// PairDrop puts devices together that reach its server from the same public address. A network
/// can give IPv4 and IPv6 connections different ones, mobile data often does, and then a browser
/// that took the other kind is never shown. So there is a second door over the other address
/// family, which only joins the room of the address.
struct RoomDoor {
    out_tx: mpsc::UnboundedSender<String>,
    config: PairDropWsConfig,
    peers: HashMap<String, PeerRoomTracker>,
    /// The id the server gave this connection.
    own_id: Option<String>,
    checks_with_loss: u8,
}

impl RoomDoor {
    fn new(out_tx: mpsc::UnboundedSender<String>) -> Self {
        Self {
            out_tx,
            config: PairDropWsConfig::default(),
            peers: HashMap::new(),
            own_id: None,
            checks_with_loss: 0,
        }
    }

    /// Handles what the server says about devices, and what they say through it. `our_other_id`
    /// is this device's id at the other door. Returns a device that is no longer here.
    fn handle(
        &mut self,
        core: &NexSendCore,
        message: serde_json::Value,
        our_other_id: Option<&str>,
        place: &DevicePlace<'_>,
    ) -> Option<String> {
        let kind = message.get("type").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let room_type = message.get("roomType").and_then(|v| v.as_str());
        let room_id = message.get("roomId").and_then(|v| v.as_str()).unwrap_or("");
        match kind.as_str() {
            "ws-config" => {
                if let Ok(config) = serde_json::from_value(message["wsConfig"].clone()) {
                    self.config = config;
                }
            }
            "peers" | "peer-joined" => {
                let found: Vec<PairDropWirePeer> = if kind == "peers" {
                    serde_json::from_value(message["peers"].clone()).unwrap_or_default()
                } else {
                    serde_json::from_value(message["peer"].clone()).into_iter().collect()
                };
                for peer in found.into_iter().filter(|peer| Some(peer.id.as_str()) != our_other_id) {
                    register_or_update_pairdrop_peer(
                        core,
                        &mut self.peers,
                        peer,
                        kind == "peers",
                        room_type.unwrap_or("ip"),
                        room_id,
                        &self.config,
                        &self.out_tx,
                        place,
                    );
                }
            }
            "peer-left" => {
                let id = message.get("peerId").and_then(|v| v.as_str()).unwrap_or("");
                let tracker = self.peers.get_mut(id)?;
                tracker.room_ids.remove(room_type.unwrap_or(""));
                if let Some(next_primary) = tracker.primary_room() {
                    if let Ok(mut room) = tracker.shared_room.lock() {
                        *room = next_primary;
                    }
                } else {
                    let removed = self.peers.remove(id)?;
                    let _ = removed.handle_tx.send(PeerTaskMsg::Shutdown);
                    return Some(id.to_string());
                }
            }
            "signal" => {
                if let Some(tracker) = self.sender_of(core, &message) {
                    let _ = tracker.handle_tx.send(PeerTaskMsg::ServerSignal(message));
                }
            }
            "request"
            | "header"
            | "partition"
            | "partition-received"
            | "progress"
            | "files-transfer-response"
            | "file-transfer-complete"
            | "message-transfer-complete"
            | "text"
            | "display-name-changed"
            | "ws-chunk"
                if self.config.ws_fallback =>
            {
                let tracker = self.sender_of(core, &message)?;
                if kind == "ws-chunk" {
                    let chunk = message.get("chunk").and_then(|v| v.as_str())?;
                    let raw = base64::engine::general_purpose::STANDARD.decode(chunk).ok()?;
                    let _ = tracker
                        .handle_tx
                        .send(PeerTaskMsg::WsRelayedMessage(serde_json::Value::Null, Some(raw)));
                } else {
                    let _ = tracker.handle_tx.send(PeerTaskMsg::WsRelayedMessage(message, None));
                }
            }
            _ => {}
        }
        None
    }

    /// The device that sent `message`, which is there without doubt.
    fn sender_of(
        &mut self,
        core: &NexSendCore,
        message: &serde_json::Value,
    ) -> Option<&PeerRoomTracker> {
        let id = message.pointer("/sender/id").and_then(|v| v.as_str())?;
        let tracker = self.peers.get_mut(id)?;
        tracker.heard(core, id);
        Some(tracker)
    }

    fn shows(&self, peer_id: &str) -> bool {
        self.peers.get(peer_id).is_some_and(|peer| peer.shown)
    }

    /// Stops listing devices that lost their connection and have not answered since. They are
    /// still called, and are listed again when they answer. Returns their ids.
    fn hide_silent(&mut self, now: Instant) -> Vec<String> {
        let mut silent = Vec::new();
        for (id, peer) in self.peers.iter_mut().filter(|(_, peer)| peer.shown) {
            if peer.link.connected.load(Ordering::Relaxed) {
                peer.heard_at = now;
            } else if now.saturating_duration_since(peer.heard_at) >= SILENT_AFTER {
                peer.shown = false;
                silent.push(id.clone());
            }
        }
        silent
    }

    fn is_busy(&self) -> bool {
        self.peers.values().any(|peer| peer.link.busy.load(Ordering::Relaxed))
    }

    /// Joins rooms again once a second-by-second check has found lost connections. The others in
    /// the room lose their connection for a moment by that, so never during a transfer, and only
    /// for a connection that worked, or when nobody else is connected.
    fn repair_lost_connections(&mut self) {
        let wish = |peer: &PeerRoomTracker| peer.link.wants_call.load(Ordering::Relaxed);
        let mut most_wanted = self.peers.values().map(wish).max().unwrap_or(CALL_FINE);
        if most_wanted == CALL_RETRY
            && self.peers.values().any(|peer| peer.link.connected.load(Ordering::Relaxed))
        {
            most_wanted = CALL_FINE;
        }
        if most_wanted == CALL_FINE {
            self.checks_with_loss = 0;
            return;
        }
        self.checks_with_loss = self.checks_with_loss.saturating_add(1);
        if self.is_busy()
            || (most_wanted < CALL_URGENT && self.checks_with_loss < REJOIN_AFTER_CHECKS)
        {
            return;
        }
        self.checks_with_loss = 0;
        let lost: Vec<&PeerRoomTracker> =
            self.peers.values().filter(|peer| wish(peer) != CALL_FINE).collect();
        let rooms: BTreeSet<(String, String)> = lost
            .iter()
            .flat_map(|peer| peer.room_ids.iter().map(|(kind, id)| (kind.clone(), id.clone())))
            .collect();
        for peer in lost {
            peer.link.wants_call.store(CALL_FINE, Ordering::Relaxed);
        }
        for (kind, id) in rooms {
            let join = match kind.as_str() {
                "ip" => serde_json::json!({ "type": "join-ip-room" }),
                "secret" => serde_json::json!({ "type": "room-secrets", "roomSecrets": [id] }),
                "public-id" => serde_json::json!({
                    "type": "join-public-room",
                    "publicRoomId": id,
                    "createIfInvalid": false,
                }),
                _ => continue,
            };
            let _ = self.out_tx.send(join.to_string());
        }
    }

    /// Whether joining the rooms again, as the user can ask for, would cut off a device.
    fn can_refresh(&self) -> bool {
        !self.is_busy()
            && (self.peers.is_empty()
                || self.peers.values().any(|peer| !peer.link.connected.load(Ordering::Relaxed)))
    }

    /// Ends the connections to all devices and returns their ids.
    fn close(&mut self) -> Vec<String> {
        self.own_id = None;
        self.peers
            .drain()
            .map(|(id, tracker)| {
                let _ = tracker.handle_tx.send(PeerTaskMsg::Shutdown);
                id
            })
            .collect()
    }
}

type SignallingStream = WebSocketStream<MaybeTlsStream<TcpStream>>;

/// How to open a signalling connection.
#[derive(Clone)]
struct SignallingAddress {
    url: String,
    user_agent: &'static str,
    origin: String,
    tls: Arc<rustls::ClientConfig>,
}

impl SignallingAddress {
    fn request(&self) -> Option<tokio_tungstenite::tungstenite::handshake::client::Request> {
        use tokio_tungstenite::tungstenite::http::header::{ORIGIN, USER_AGENT};
        let mut request = self.url.as_str().into_client_request().ok()?;
        if let Ok(value) = self.user_agent.parse() {
            request.headers_mut().insert(USER_AGENT, value);
        }
        if let Ok(value) = self.origin.parse() {
            request.headers_mut().insert(ORIGIN, value);
        }
        Some(request)
    }

    /// Connects to an address of the server that is of the other family than `first`. `None`
    /// when the server has no such address.
    async fn connect_other_family(&self, first: SocketAddr) -> Option<Option<SignallingStream>> {
        let request = self.request()?;
        let host = request.uri().host()?.trim_matches(['[', ']']).to_string();
        let port = request
            .uri()
            .port_u16()
            .unwrap_or(if request.uri().scheme_str() == Some("wss") { 443 } else { 80 });
        let other = tokio::net::lookup_host((host.as_str(), port))
            .await
            .ok()?
            .find(|address| address.is_ipv4() != first.is_ipv4())?;
        let connect = async {
            let tcp = TcpStream::connect(other).await.ok()?;
            let connector = Some(Connector::Rustls(self.tls.clone()));
            tokio_tungstenite::client_async_tls_with_config(request, tcp, None, connector)
                .await
                .ok()
                .map(|(stream, _)| stream)
        };
        Some(tokio::time::timeout(PAIRDROP_CONNECT_TIMEOUT, connect).await.ok().flatten())
    }
}

fn remote_address(stream: &SignallingStream) -> Option<SocketAddr> {
    match stream.get_ref() {
        MaybeTlsStream::Plain(tcp) => tcp.peer_addr().ok(),
        MaybeTlsStream::Rustls(tls) => tls.get_ref().0.peer_addr().ok(),
        _ => None,
    }
}

enum SecondDoorEvent {
    Message(serde_json::Value),
    Closed,
}

/// Keeps the second signalling connection open and passes on what it says. Ends by itself when
/// the server cannot be reached over the other address family.
async fn run_second_door(
    address: SignallingAddress,
    first: SocketAddr,
    mut out_rx: mpsc::UnboundedReceiver<String>,
    events: mpsc::UnboundedSender<SecondDoorEvent>,
) {
    while let Some(connected) = address.connect_other_family(first).await {
        if let Some(stream) = connected {
            let (mut sink, mut read) = stream.split();
            // Whatever was meant for an earlier connection.
            while out_rx.try_recv().is_ok() {}
            loop {
                tokio::select! {
                    out = out_rx.recv() => {
                        let Some(out) = out else {
                            let _ = sink.send(WsMessage::Text(r#"{"type":"disconnect"}"#.into())).await;
                            return;
                        };
                        if sink.send(WsMessage::Text(out.into())).await.is_err() {
                            break;
                        }
                    }
                    message = read.next() => {
                        let text = match message {
                            Some(Ok(WsMessage::Text(text))) => text,
                            None | Some(Err(_)) | Some(Ok(WsMessage::Close(_))) => break,
                            Some(Ok(_)) => continue,
                        };
                        let Ok(value) = serde_json::from_str::<serde_json::Value>(&text) else {
                            continue;
                        };
                        if value["type"] == "ping" {
                            let pong = WsMessage::Text(r#"{"type":"pong"}"#.into());
                            if sink.send(pong).await.is_err() {
                                break;
                            }
                        } else if events.send(SecondDoorEvent::Message(value)).is_err() {
                            return;
                        }
                    }
                }
            }
            if events.send(SecondDoorEvent::Closed).is_err() {
                return;
            }
        }
        tokio::time::sleep(SECOND_DOOR_RETRY).await;
        if events.is_closed() {
            return;
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn register_or_update_pairdrop_peer(
    core: &NexSendCore,
    peers: &mut HashMap<String, PeerRoomTracker>,
    peer: PairDropWirePeer,
    is_caller: bool,
    room_type: &str,
    room_id: &str,
    ws_config: &PairDropWsConfig,
    ws_out_tx: &mpsc::UnboundedSender<String>,
    place: &DevicePlace<'_>,
) {
    let profile = peer.to_device_profile();
    let use_ws = !peer.rtc_supported && ws_config.ws_fallback;
    if !peer.rtc_supported && !ws_config.ws_fallback {
        return;
    }

    if let Some(existing) = peers.get_mut(&peer.id) {
        if !is_caller {
            existing.heard(core, &peer.id);
        }
        let had_room = existing
            .room_ids
            .insert(room_type.to_string(), room_id.to_string())
            .is_some();
        // Joining a room again makes the server take this device out and announce it anew. A page
        // that shares only this room has dropped the connection and waits for a new call.
        if is_caller
            && (existing.link.waiting_for_call.load(Ordering::Relaxed)
                || (had_room && existing.room_ids.len() == 1))
        {
            let _ = existing.handle_tx.send(PeerTaskMsg::CallAgain);
        }
        if let Some(primary) = existing.primary_room() {
            if let Ok(mut g) = existing.shared_room.lock() {
                *g = primary;
            }
        }
        return;
    }

    let mut room_ids = BTreeMap::new();
    room_ids.insert(room_type.to_string(), room_id.to_string());
    let shared_room = Arc::new(Mutex::new((room_type.to_string(), room_id.to_string())));

    let link = Arc::new(PeerLink::default());
    let (handle_tx, _jh) = spawn_peer_actor(
        core.clone(),
        peer.id.clone(),
        profile.clone(),
        is_caller,
        use_ws,
        shared_room.clone(),
        ws_out_tx.clone(),
        ws_config.rtc_config.ice_servers.clone(),
        place.local_ips.to_vec(),
        place.default_save_dir.to_path_buf(),
        place.loopback_mode,
        link.clone(),
    );

    let mut tracker = PeerRoomTracker {
        link,
        shown: false,
        heard_at: Instant::now(),
        handle_tx,
        room_ids,
        shared_room,
        use_ws,
        display_name: peer.name.display_name,
        device_name: peer.name.device_name,
        base_profile: profile,
    };
    // Coming in is a sign of life. One that was there first is called now and has to answer.
    if !is_caller {
        tracker.heard(core, &peer.id);
    }
    peers.insert(peer.id, tracker);
}

#[allow(dead_code)]
fn _unused_const_guard() {
    let _ = PAIRDROP_CONTROL_TIMEOUT;
    let _ = PAIRDROP_TRANSFER_RESPONSE_TIMEOUT;
}

#[cfg(test)]
mod ws_peer_tests {
    use super::*;
    use crate::boundary::{CoreCommand, CoreEvent};
    use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
    use crate::settings::AppSettings;

    struct Peer {
        core: NexSendCore,
        dir: PathBuf,
        tasks: mpsc::UnboundedSender<PeerTaskMsg>,
        sent: mpsc::UnboundedReceiver<String>,
    }

    fn start_peer() -> Peer {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let dir = std::env::temp_dir().join(format!("nexsend_ws_peer_{}", rand::random::<u32>()));
        std::fs::create_dir_all(dir.join("default")).unwrap();
        let (tasks, mut task_rx) = mpsc::unbounded_channel();
        let (ws_out_tx, sent) = mpsc::unbounded_channel();
        let relay = WsRelaySender {
            peer_id: "peer".to_string(),
            room_shared: Arc::new(Mutex::new(("ip".to_string(), "room".to_string()))),
            ws_out_tx,
        };
        let profile = LocalDeviceIdentity::generate(
            "Browser",
            "laptop",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        )
        .profile;
        let (actor_core, self_tx, save_dir) = (core.clone(), tasks.clone(), dir.join("default"));
        tokio::spawn(async move {
            let id = "peer".to_string();
            let name = "Desk".to_string();
            run_ws_peer_actor(
                actor_core, id, profile, false, relay, name, save_dir, Arc::default(), self_tx,
                &mut task_rx,
            )
            .await;
        });
        Peer { core, dir, tasks, sent }
    }

    impl Peer {
        fn say(&self, message: serde_json::Value) {
            let _ = self.tasks.send(PeerTaskMsg::WsRelayedMessage(message, None));
        }

        async fn next(&mut self, kind: &str) -> serde_json::Value {
            loop {
                let text = tokio::time::timeout(Duration::from_secs(5), self.sent.recv())
                    .await
                    .unwrap_or_else(|_| panic!("no {kind} arrived"))
                    .unwrap();
                let message: serde_json::Value = serde_json::from_str(&text).unwrap();
                if message["type"] == kind {
                    return message;
                }
            }
        }
    }

    /// A device can also vanish later without the server noticing.
    #[tokio::test]
    async fn a_silent_device_is_hidden_until_it_answers() {
        let core = start_peer().core;
        let shown = || !core.state_snapshot(now_unix_ms()).nearby_devices.is_empty();
        let place = DevicePlace {
            local_ips: &[],
            default_save_dir: Path::new("."),
            loopback_mode: true,
        };
        let mut door = RoomDoor::new(mpsc::unbounded_channel().0);
        let joined = serde_json::json!({
            "type": "peer-joined", "roomType": "ip", "roomId": "room",
            "peer": { "id": "p1", "name": { "displayName": "Blue Fox" }, "rtcSupported": true },
        });
        door.handle(&core, joined, None, &place);
        assert!(shown());

        let later = Instant::now() + SILENT_AFTER + Duration::from_secs(1);
        door.peers["p1"].link.connected.store(true, Ordering::Relaxed);
        assert!(door.hide_silent(later).is_empty(), "a connected device may be silent");
        door.peers["p1"].link.connected.store(false, Ordering::Relaxed);
        assert!(door.hide_silent(later).is_empty(), "the time runs from the lost connection");
        assert_eq!(door.hide_silent(later + SILENT_AFTER), ["p1"]);
        core.notify_peer_lost(&pairdrop_device_id("p1"));
        assert!(!shown() && !door.shows("p1"));

        let signal = serde_json::json!({ "type": "signal", "sender": { "id": "p1" } });
        door.handle(&core, signal, None, &place);
        assert!(shown());
    }

    #[tokio::test]
    async fn a_partition_is_sent_without_waiting_for_the_other_side() {
        let mut peer = start_peer();
        let path = peer.dir.join("large.bin");
        std::fs::write(&path, vec![7u8; 2_500_000]).unwrap();
        let (reply_tx, _reply_rx) = oneshot::channel();
        let file = OutgoingFileSpec {
            file_id: "f1".to_string(),
            relative_path: "large.bin".to_string(),
            local_disk_path: path,
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        };
        let start = PeerTaskMsg::StartSendFiles {
            transfer_id: "t1".to_string(),
            files: vec![file],
            reply_tx,
        };
        assert!(peer.tasks.send(start).is_ok());
        peer.say(serde_json::json!({ "type": "files-transfer-response", "accepted": true }));
        for _ in 0..2 {
            let partition = peer.next("partition").await;
            peer.say(serde_json::json!({
                "type": "partition-received",
                "offset": partition["offset"],
            }));
        }
        std::fs::remove_dir_all(&peer.dir).unwrap_or_default();
    }

    #[tokio::test]
    async fn only_the_chosen_files_are_kept_in_the_chosen_folder() {
        let mut peer = start_peer();
        let mut events = peer.core.subscribe_events();
        let headers = ["first.bin", "second.bin"].map(|name| {
            serde_json::json!({ "name": name, "mime": "application/octet-stream", "size": 4 })
        });
        peer.say(serde_json::json!({
            "type": "request", "header": headers, "totalSize": 8, "imagesOnly": false,
        }));
        let transfer_id = loop {
            if let CoreEvent::IncomingTransferRequest { transfer_id, .. } =
                tokio::time::timeout(Duration::from_secs(5), events.recv()).await.unwrap().unwrap()
            {
                break transfer_id;
            }
        };
        let chosen = peer.dir.join("chosen");
        peer.core
            .dispatch(
                CoreCommand::RespondToIncomingTransferWithOptions {
                    transfer_id,
                    decision: ReceiverDecisionChoice::Accept,
                    override_save_dir: Some(chosen.display().to_string()),
                    accepted_file_ids: Some(vec!["pd-1".to_string()]),
                },
                now_unix_ms(),
            )
            .unwrap();
        assert_eq!(peer.next("files-transfer-response").await["accepted"], true);
        for header in headers {
            let mut message = header.clone();
            message["type"] = "header".into();
            peer.say(message);
            let bytes = Some(b"data".to_vec());
            let chunk = serde_json::json!({ "type": "ws-chunk" });
            let _ = peer.tasks.send(PeerTaskMsg::WsRelayedMessage(chunk, bytes));
            peer.next("file-transfer-complete").await;
        }
        let names = |dir: PathBuf| -> Vec<String> {
            let entries = std::fs::read_dir(dir).unwrap();
            entries.map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect()
        };
        assert_eq!(names(chosen), ["second.bin"]);
        assert!(names(peer.dir.join("default")).is_empty());
        std::fs::remove_dir_all(&peer.dir).unwrap_or_default();
    }
}
