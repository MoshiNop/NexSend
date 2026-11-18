//! Opt-In LocalSend v2.1 Interoperability Bridge.
//!
//! Implements the LocalSend v2 multicast announcement/discovery JSON schema on `224.0.0.167:53317`,
//! an HTTP/1.1 LocalSend v2 receiver (`/api/localsend/v2/info`, `/api/localsend/v2/register`,
//! `/api/localsend/v2/prepare-upload`, `/api/localsend/v2/upload`, `/api/localsend/v2/cancel`)
//! gated by NexSend's consent/`QuickSaveMode` rules and streaming directly to disk, plus an
//! outbound HTTP v2 client (`send_to_localsend_v2_peer`).

use crate::crypto::compute_blake3_hex;
use crate::discovery::{DiscoveryMethod, VisibilityMode};
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile};
use crate::net_transport::{
    ensure_no_symlink_within_root, reserve_unique_destination_file, OutgoingFileSpec,
};
use crate::protocol::ReceiverDecisionChoice;
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::settings::ConflictResolutionPolicy;
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, TransferContentKind, TransferItemManifest,
    TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::fs;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{watch, Semaphore};
use tokio::task::JoinHandle;

/// Default UDP multicast and HTTP TCP port used by LocalSend v2 (`53317`).
pub const LOCALSEND_DEFAULT_PORT: u16 = 53317;

/// Multicast group shared by LocalSend v2 (`224.0.0.167`).
pub const LOCALSEND_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 167);

const HTTP_HEADER_TIMEOUT: Duration = Duration::from_secs(30);
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(120);
const MAX_JSON_BODY_BYTES: usize = 512 * 1024;
const MAX_UPLOAD_BYTES: u64 = 8 * 1024 * 1024 * 1024;
const STREAM_BUF_BYTES: usize = 64 * 1024;
const SESSION_TTL: Duration = Duration::from_secs(1800);

fn default_localsend_port() -> u16 {
    LOCALSEND_DEFAULT_PORT
}

fn default_http_protocol() -> String {
    "http".to_string()
}

fn known_localsend_endpoints() -> &'static Mutex<HashSet<SocketAddr>> {
    static SET: OnceLock<Mutex<HashSet<SocketAddr>>> = OnceLock::new();
    SET.get_or_init(|| Mutex::new(HashSet::new()))
}

/// Records `addr` as a discovered LocalSend v2 HTTP endpoint.
pub fn register_localsend_endpoint(addr: SocketAddr) {
    let mut guard = known_localsend_endpoints()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    if guard.len() >= 1024 {
        guard.clear();
    }
    guard.insert(addr);
}

/// Returns `true` if `addr` was discovered via the LocalSend v2 compatibility bridge.
pub fn is_registered_localsend_peer(addr: SocketAddr) -> bool {
    known_localsend_endpoints()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .contains(&addr)
}

/// LocalSend v2.1 Multicast Announcement & Peer Info DTO.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPeerDto {
    pub alias: String,
    pub version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_model: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_type: Option<String>,
    pub fingerprint: String,
    #[serde(default = "default_localsend_port")]
    pub port: u16,
    #[serde(default = "default_http_protocol")]
    pub protocol: String,
    #[serde(default)]
    pub download: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub announce: Option<bool>,
}

impl LocalSendPeerDto {
    /// Builds a LocalSend v2.1 announcement/info payload representing a local `DeviceProfile`.
    pub fn from_nexsend_profile(
        profile: &DeviceProfile,
        port: u16,
        announce: Option<bool>,
    ) -> Self {
        let device_type = match profile.form_factor {
            DeviceFormFactor::Phone | DeviceFormFactor::Tablet => "mobile",
            DeviceFormFactor::Browser => "web",
            _ => "desktop",
        };
        let model = match profile.platform {
            DevicePlatform::Android => "NexSend Android",
            DevicePlatform::Windows => "NexSend Windows",
            DevicePlatform::Linux => "NexSend Linux",
            DevicePlatform::MacOs => "NexSend macOS",
            DevicePlatform::Ios => "NexSend iOS",
            DevicePlatform::Browser => "NexSend Web",
            DevicePlatform::ChromeOs => "NexSend ChromeOS",
        };
        Self {
            alias: profile.display_name.clone(),
            version: "2.1".to_string(),
            device_model: Some(model.to_string()),
            device_type: Some(device_type.to_string()),
            fingerprint: profile.device_id.clone(),
            port,
            protocol: "http".to_string(),
            download: false,
            announce,
        }
    }

    /// Converts a remote `LocalSendPeerDto` into a NexSend `DeviceProfile`.
    pub fn to_device_profile(&self) -> DeviceProfile {
        let fp_digest = Sha256::digest(format!("NEXSEND-LS-ID:{}", self.fingerprint).as_bytes());
        let device_id = hex::encode_upper(&fp_digest[..8]);
        let pk_hex = hex::encode(fp_digest);
        let form_factor = match self.device_type.as_deref().unwrap_or("desktop") {
            "mobile" => DeviceFormFactor::Phone,
            "web" => DeviceFormFactor::Browser,
            _ => DeviceFormFactor::Desktop,
        };
        let model_lower = self
            .device_model
            .as_deref()
            .unwrap_or("")
            .to_ascii_lowercase();
        let platform = if model_lower.contains("android") || form_factor == DeviceFormFactor::Phone {
            DevicePlatform::Android
        } else if model_lower.contains("win") {
            DevicePlatform::Windows
        } else if model_lower.contains("mac") {
            DevicePlatform::MacOs
        } else if model_lower.contains("ios") || model_lower.contains("iphone") {
            DevicePlatform::Ios
        } else {
            DevicePlatform::Linux
        };
        DeviceProfile {
            device_id,
            display_name: if self.alias.trim().is_empty() {
                "LocalSend Peer".to_string()
            } else {
                self.alias.clone()
            },
            avatar_icon: "localsend_compat".to_string(),
            form_factor,
            platform,
            public_key_hex: pk_hex,
        }
    }
}

/// File entry inside LocalSend v2 `POST /api/localsend/v2/prepare-upload`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendFileDto {
    pub id: String,
    pub file_name: String,
    pub size: u64,
    pub file_type: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sha256: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preview: Option<String>,
}

/// Request body for `POST /api/localsend/v2/prepare-upload`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPrepareUploadRequest {
    pub info: LocalSendPeerDto,
    pub files: BTreeMap<String, LocalSendFileDto>,
}

/// Response body returned by `POST /api/localsend/v2/prepare-upload`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPrepareUploadResponse {
    pub session_id: String,
    pub files: BTreeMap<String, String>,
}

/// Summary returned after `send_to_localsend_v2_peer` finishes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalSendTransferSummary {
    pub session_id: String,
    pub uploaded_files_count: usize,
    pub total_bytes: u64,
}

struct PendingLocalSendFile {
    dto: LocalSendFileDto,
    clean_rel_path: String,
    token: String,
    uploaded: bool,
}

struct ActiveLocalSendSession {
    sender_profile: DeviceProfile,
    files: BTreeMap<String, PendingLocalSendFile>,
    saved_paths: Vec<String>,
    created_at: Instant,
}

/// Embedded HTTP/1.1 server implementing LocalSend Protocol v2.1 endpoints.
pub struct LocalSendHttpServer {
    listener: TcpListener,
    local_addr: SocketAddr,
    save_dir: PathBuf,
    sessions: Arc<Mutex<HashMap<String, ActiveLocalSendSession>>>,
}

impl LocalSendHttpServer {
    /// Binds a LocalSend v2 HTTP receiver on `bind_addr` (`0.0.0.0:53317` or `127.0.0.1:0` in tests).
    pub async fn bind(bind_addr: SocketAddr, save_dir: PathBuf) -> CoreResult<Self> {
        let listener = TcpListener::bind(bind_addr).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to bind LocalSend v2 server on {bind_addr}: {e}"),
                }
            }
        })?;
        let local_addr = listener.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        Ok(Self {
            listener,
            local_addr,
            save_dir,
            sessions: Arc::new(Mutex::new(HashMap::new())),
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// Accepts a single incoming TCP connection and returns `(stream, peer_addr, save_dir, sessions)`.
    async fn accept_connection(
        &self,
    ) -> CoreResult<(
        TcpStream,
        SocketAddr,
        PathBuf,
        Arc<Mutex<HashMap<String, ActiveLocalSendSession>>>,
    )> {
        let (stream, peer_addr) = self.listener.accept().await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        Ok((
            stream,
            peer_addr,
            self.save_dir.clone(),
            self.sessions.clone(),
        ))
    }

    /// Accepts and serves one HTTP request against `core`.
    pub async fn accept_and_serve_once(&self, core: &NexSendCore) -> CoreResult<()> {
        let (mut stream, peer_addr, save_dir, sessions) = self.accept_connection().await?;
        handle_localsend_http(&mut stream, peer_addr, core, &save_dir, sessions).await
    }
}

async fn handle_localsend_http(
    stream: &mut TcpStream,
    peer_addr: SocketAddr,
    core: &NexSendCore,
    save_dir: &Path,
    sessions: Arc<Mutex<HashMap<String, ActiveLocalSendSession>>>,
) -> CoreResult<()> {
    let req = read_http_req_head(stream).await?;
    let now = now_unix_ms();
    let snap = core.state_snapshot(now);
    let local_port = if snap.settings.enable_localsend_compat {
        LOCALSEND_DEFAULT_PORT
    } else {
        snap.settings.transfer_port
    };

    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/api/localsend/v2/info") | ("GET", "/api/localsend/v1/info") => {
            let dto = LocalSendPeerDto::from_nexsend_profile(&snap.local_profile, local_port, None);
            let json = serde_json::to_vec(&dto).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json).await
        }

        ("POST", "/api/localsend/v2/register") | ("POST", "/api/localsend/v1/register") => {
            if req.content_length > MAX_JSON_BODY_BYTES as u64 {
                return write_simple_http(
                    stream,
                    413,
                    "Payload Too Large",
                    "application/json",
                    br#"{"error":"Register payload too large"}"#,
                )
                .await;
            }
            let body =
                read_exact_body(stream, &req.initial_body, req.content_length as usize).await?;
            if let Ok(peer_dto) = serde_json::from_slice::<LocalSendPeerDto>(&body) {
                if peer_dto.fingerprint != snap.local_profile.device_id && peer_dto.port > 0 {
                    let ep_sock = SocketAddr::new(peer_addr.ip(), peer_dto.port);
                    register_localsend_endpoint(ep_sock);
                    core.notify_peer_discovered(
                        peer_dto.to_device_profile(),
                        DiscoveryMethod::UdpBroadcast,
                        vec![TransportEndpoint {
                            kind: TransportKind::Lan,
                            address: ep_sock.to_string(),
                            rtt_ms: Some(3),
                        }],
                        now,
                    );
                }
            }
            let dto = LocalSendPeerDto::from_nexsend_profile(&snap.local_profile, local_port, None);
            let json = serde_json::to_vec(&dto).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json).await
        }

        ("POST", "/api/localsend/v2/prepare-upload") => {
            if req.content_length == 0 || req.content_length > MAX_JSON_BODY_BYTES as u64 {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Invalid prepare-upload Content-Length"}"#,
                )
                .await;
            }
            let body =
                read_exact_body(stream, &req.initial_body, req.content_length as usize).await?;
            let Ok(prep) = serde_json::from_slice::<LocalSendPrepareUploadRequest>(&body) else {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Malformed prepare-upload JSON"}"#,
                )
                .await;
            };
            if prep.files.is_empty() || prep.files.len() > 2048 {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Invalid file count"}"#,
                )
                .await;
            }

            let sender_profile = prep.info.to_device_profile();
            if core.is_peer_blocked(&sender_profile.device_id) {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Sender is blocked"}"#,
                )
                .await;
            }

            let mut total_bytes = 0u64;
            let mut manifests = Vec::with_capacity(prep.files.len());
            let mut pending_files = BTreeMap::new();
            let mut text_preview: Option<String> = None;

            for (fid, fdto) in &prep.files {
                if fdto.size > MAX_UPLOAD_BYTES {
                    return write_simple_http(
                        stream,
                        413,
                        "Payload Too Large",
                        "application/json",
                        br#"{"error":"File exceeds maximum size limit"}"#,
                    )
                    .await;
                }
                let Ok(clean_rel) = sanitize_relative_path(&fdto.file_name) else {
                    return write_simple_http(
                        stream,
                        400,
                        "Bad Request",
                        "application/json",
                        br#"{"error":"Unsafe file path rejected"}"#,
                    )
                    .await;
                };
                total_bytes = total_bytes.saturating_add(fdto.size);
                if text_preview.is_none() && fdto.file_type == "text/plain" {
                    if let Some(ref p) = fdto.preview {
                        if !p.trim().is_empty() {
                            text_preview = Some(p.clone());
                        }
                    }
                }
                let kind = if fdto.file_type == "text/plain" && fdto.preview.is_some() {
                    TransferContentKind::TextOrLink
                } else if fdto.file_type.starts_with("image/")
                    || fdto.file_type.starts_with("video/")
                {
                    TransferContentKind::PhotoOrVideo
                } else if clean_rel.contains('/') {
                    TransferContentKind::FolderItem
                } else {
                    TransferContentKind::File
                };
                manifests.push(TransferItemManifest {
                    file_id: fid.clone(),
                    relative_path: clean_rel.clone(),
                    size_bytes: fdto.size,
                    mime_type: fdto.file_type.clone(),
                    content_kind: kind,
                    total_chunks: 1,
                    full_file_blake3_hex: compute_blake3_hex(&[]),
                    thumbnail_base64: None,
                    is_executable_warning: is_executable_or_risky(&clean_rel),
                    modified_unix_ms: Some(now),
                });

                let mut tok_bytes = [0u8; 16];
                rand::rngs::OsRng.fill_bytes(&mut tok_bytes);
                pending_files.insert(
                    fid.clone(),
                    PendingLocalSendFile {
                        dto: fdto.clone(),
                        clean_rel_path: clean_rel,
                        token: hex::encode(tok_bytes),
                        uploaded: false,
                    },
                );
            }

            if core.verify_sufficient_storage(save_dir, total_bytes).is_err() {
                return write_simple_http(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"error":"Insufficient storage space"}"#,
                )
                .await;
            }

            let session_id = core.next_transfer_id("ls-rx", now);
            core.handle_incoming_transfer_offer_with_options(
                &session_id,
                sender_profile.clone(),
                manifests,
                text_preview,
                TransportKind::Lan,
                64 * 1024,
                b"localsend-v2-compat-session-0000",
                false,
                Some(save_dir),
                now,
            )?;

            let initial_status = core
                .state_snapshot(now)
                .active_transfers
                .into_iter()
                .find(|t| t.transfer_id == session_id)
                .map(|t| t.status)
                .unwrap_or(TransferStatus::AwaitingReceiverApproval);

            let decision = if initial_status == TransferStatus::InProgress {
                ReceiverDecisionChoice::Accept
            } else {
                core.wait_for_incoming_transfer_decision(&session_id).await
            };

            if decision == ReceiverDecisionChoice::Decline {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Declined by recipient"}"#,
                )
                .await;
            }

            let (_, accepted_subset) = core.incoming_transfer_consent_options(&session_id);
            if let Some(subset) = accepted_subset {
                let allowed: HashSet<&str> = subset.iter().map(String::as_str).collect();
                pending_files.retain(|fid, _| allowed.contains(fid.as_str()));
            }
            if pending_files.is_empty() {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"No files accepted"}"#,
                )
                .await;
            }

            let response_tokens: BTreeMap<String, String> = pending_files
                .iter()
                .map(|(fid, pf)| (fid.clone(), pf.token.clone()))
                .collect();

            {
                let mut guard = sessions.lock().unwrap_or_else(|e| e.into_inner());
                guard.retain(|_, s| s.created_at.elapsed() < SESSION_TTL);
                guard.insert(
                    session_id.clone(),
                    ActiveLocalSendSession {
                        sender_profile,
                        files: pending_files,
                        saved_paths: Vec::new(),
                        created_at: Instant::now(),
                    },
                );
            }

            let resp = LocalSendPrepareUploadResponse {
                session_id,
                files: response_tokens,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json).await
        }

        ("POST", "/api/localsend/v2/upload") => {
            let session_id = req.query.get("sessionId").cloned().unwrap_or_default();
            let file_id = req.query.get("fileId").cloned().unwrap_or_default();
            let token = req.query.get("token").cloned().unwrap_or_default();
            if session_id.is_empty() || file_id.is_empty() || token.is_empty() {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Missing sessionId, fileId, or token query parameter"}"#,
                )
                .await;
            }

            let lookup_res = {
                let guard = sessions.lock().unwrap_or_else(|e| e.into_inner());
                match guard.get(&session_id) {
                    None => Err((
                        400u16,
                        "Bad Request",
                        br#"{"error":"Unknown or expired sessionId"}"# as &[u8],
                    )),
                    Some(sess) => match sess.files.get(&file_id) {
                        None => Err((
                            400u16,
                            "Bad Request",
                            br#"{"error":"Unknown fileId"}"# as &[u8],
                        )),
                        Some(pf) if pf.uploaded || !ct_eq_str(&pf.token, &token) => Err((
                            403u16,
                            "Forbidden",
                            br#"{"error":"Invalid or already-used upload token"}"# as &[u8],
                        )),
                        Some(pf) => Ok((
                            sess.sender_profile.clone(),
                            pf.dto.clone(),
                            pf.clean_rel_path.clone(),
                        )),
                    },
                }
            };
            let (sender_profile, file_dto, clean_rel) = match lookup_res {
                Ok(v) => v,
                Err((code, status, body)) => {
                    return write_simple_http(stream, code, status, "application/json", body).await;
                }
            };

            if !req.has_content_length || req.content_length != file_dto.size {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Content-Length must match declared file size"}"#,
                )
                .await;
            }

            let (override_dir_opt, _) = core.incoming_transfer_consent_options(&session_id);
            let effective_base = match override_dir_opt {
                Some(ov) => ov,
                None => core.resolve_save_dir(save_dir, &file_dto.file_type, &sender_profile.display_name),
            };
            ensure_no_symlink_within_root(save_dir, &effective_base).await?;
            fs::create_dir_all(&effective_base)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

            let rel_path = Path::new(&clean_rel);
            let (parent_rel, desired_name) = match rel_path.parent() {
                Some(p) if !p.as_os_str().is_empty() => (
                    Some(p),
                    rel_path
                        .file_name()
                        .map(|n| n.to_string_lossy().to_string())
                        .unwrap_or_else(|| clean_rel.clone()),
                ),
                _ => (None, clean_rel.clone()),
            };
            let actual_parent = match parent_rel {
                Some(p) => effective_base.join(p),
                None => effective_base.clone(),
            };
            ensure_no_symlink_within_root(&effective_base, &actual_parent).await?;
            fs::create_dir_all(&actual_parent)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

            let part_path = actual_parent.join(format!(
                "{desired_name}.nexsend.ls.{}.part",
                rand::random::<u32>()
            ));
            let lim_core = core.clone();
            let dl_limiter = AsyncBandwidthLimiter::new(move || lim_core.max_download_bytes_per_sec());

            let stream_res = stream_localsend_body_to_part(
                stream,
                &req.initial_body,
                req.content_length,
                &part_path,
                &dl_limiter,
            )
            .await;

            let actual_sha256 = match stream_res {
                Ok(h) => h,
                Err(e) => {
                    let _ = fs::remove_file(&part_path).await;
                    core.fail_transfer(&session_id, e.to_string());
                    return Err(e);
                }
            };

            if let Some(exp_sha) = file_dto.sha256.as_ref().filter(|s| !s.trim().is_empty()) {
                if !actual_sha256.eq_ignore_ascii_case(exp_sha.trim()) {
                    let _ = fs::remove_file(&part_path).await;
                    core.fail_transfer(&session_id, "LocalSend SHA-256 verification failed");
                    return write_simple_http(
                        stream,
                        400,
                        "Bad Request",
                        "application/json",
                        br#"{"error":"SHA-256 integrity mismatch"}"#,
                    )
                    .await;
                }
            }

            let conflict_policy = core.conflict_resolution_policy();
            let final_path = if conflict_policy == ConflictResolutionPolicy::Overwrite {
                let c = actual_parent.join(&desired_name);
                ensure_no_symlink_within_root(&effective_base, &c).await?;
                c
            } else {
                let mut existing = BTreeSet::new();
                if let Ok(mut rd) = fs::read_dir(&actual_parent).await {
                    while let Ok(Some(ent)) = rd.next_entry().await {
                        existing.insert(ent.file_name().to_string_lossy().to_string());
                    }
                }
                reserve_unique_destination_file(
                    &effective_base,
                    &actual_parent,
                    &desired_name,
                    &mut existing,
                )
                .await?
            };

            if let Err(e) = fs::rename(&part_path, &final_path).await {
                let _ = fs::remove_file(&part_path).await;
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }

            let _ = core.ingest_transfer_chunk_preverified(&session_id, &file_id, 0, now_unix_ms());

            if file_dto.file_type == "text/plain" && file_dto.preview.is_some() && file_dto.size <= 1024 * 1024 {
                if let Ok(txt) = fs::read_to_string(&final_path).await {
                    core.notify_incoming_text_received(
                        sender_profile.display_name.clone(),
                        txt,
                        Some(final_path.display().to_string()),
                        now_unix_ms(),
                    );
                }
            }

            let maybe_completed_paths = {
                let mut guard = sessions.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(sess) = guard.get_mut(&session_id) {
                    if let Some(pf) = sess.files.get_mut(&file_id) {
                        pf.uploaded = true;
                    }
                    sess.saved_paths.push(final_path.display().to_string());
                    let all_done = sess.files.values().all(|f| f.uploaded);
                    if all_done {
                        let paths = sess.saved_paths.clone();
                        guard.remove(&session_id);
                        Some(paths)
                    } else {
                        None
                    }
                } else {
                    None
                }
            };

            if let Some(saved_paths) = maybe_completed_paths {
                core.finalize_received_transfer(&session_id, saved_paths, now_unix_ms());
            }

            write_simple_http(stream, 200, "OK", "application/json", b"{}").await
        }

        ("POST", "/api/localsend/v2/cancel") => {
            if let Some(session_id) = req.query.get("sessionId") {
                sessions
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .remove(session_id);
                core.fail_transfer(session_id, "Transfer cancelled by LocalSend sender.");
            }
            write_simple_http(stream, 200, "OK", "application/json", b"{}").await
        }

        _ => {
            write_simple_http(
                stream,
                404,
                "Not Found",
                "application/json",
                br#"{"error":"Not Found"}"#,
            )
            .await
        }
    }
}

/// Sends one or more files to a LocalSend v2 HTTP peer (`/api/localsend/v2/prepare-upload` + `/upload`).
pub async fn send_to_localsend_v2_peer(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
) -> CoreResult<LocalSendTransferSummary> {
    if files.is_empty() {
        return Err(CoreError::ActionUnavailable {
            message: "No files provided for LocalSend v2 upload.".to_string(),
        });
    }
    let tid = transfer_id.into();
    let local_profile = sender_core.local_identity().profile;
    let info_dto =
        LocalSendPeerDto::from_nexsend_profile(&local_profile, LOCALSEND_DEFAULT_PORT, None);

    let mut dto_map = BTreeMap::new();
    let mut manifests = Vec::new();
    let mut total_bytes = 0u64;

    for spec in files {
        if spec.content_kind == TransferContentKind::Directory {
            continue;
        }
        let clean_rel = sanitize_relative_path(&spec.relative_path)?;
        let (size, sha256_hex, blake3_hex) = compute_file_sha256_and_blake3(&spec.local_disk_path).await?;
        total_bytes = total_bytes.saturating_add(size);
        dto_map.insert(
            spec.file_id.clone(),
            LocalSendFileDto {
                id: spec.file_id.clone(),
                file_name: clean_rel.clone(),
                size,
                file_type: spec.mime_type.clone(),
                sha256: Some(sha256_hex),
                preview: None,
            },
        );
        manifests.push(TransferItemManifest {
            file_id: spec.file_id.clone(),
            relative_path: clean_rel.clone(),
            size_bytes: size,
            mime_type: spec.mime_type.clone(),
            content_kind: spec.content_kind,
            total_chunks: 1,
            full_file_blake3_hex: blake3_hex,
            thumbnail_base64: None,
            is_executable_warning: is_executable_or_risky(&clean_rel),
            modified_unix_ms: Some(now_unix_ms()),
        });
    }

    let remote_placeholder = DeviceProfile {
        device_id: format!("LS-{}", target_addr.ip()),
        display_name: format!("LocalSend ({target_addr})"),
        avatar_icon: "localsend_compat".to_string(),
        form_factor: DeviceFormFactor::Desktop,
        platform: DevicePlatform::Linux,
        public_key_hex: String::new(),
    };
    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &remote_placeholder,
        TransportKind::Lan,
        manifests,
        64 * 1024,
        now_unix_ms(),
    );

    let prep_req = LocalSendPrepareUploadRequest {
        info: info_dto,
        files: dto_map,
    };
    let prep_json = serde_json::to_vec(&prep_req).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let (prep_status, prep_body) =
        send_http_post_bytes(target_addr, "/api/localsend/v2/prepare-upload", "application/json", &prep_json)
            .await?;

    if prep_status == 204 {
        sender_core.complete_outgoing_transfer(&tid, now_unix_ms());
        return Ok(LocalSendTransferSummary {
            session_id: tid,
            uploaded_files_count: 0,
            total_bytes: 0,
        });
    }
    if prep_status != 200 {
        let msg = format!("LocalSend peer rejected prepare-upload (HTTP {prep_status})");
        sender_core.fail_transfer(&tid, &msg);
        return Err(CoreError::IoError { message: msg });
    }

    let prep_resp: LocalSendPrepareUploadResponse =
        serde_json::from_slice(&prep_body).map_err(|e| CoreError::IoError {
            message: format!("Invalid LocalSend prepare-upload response: {e}"),
        })?;

    let lim_core = sender_core.clone();
    let up_limiter = AsyncBandwidthLimiter::new(move || lim_core.max_upload_bytes_per_sec());
    let mut uploaded_count = 0usize;
    let mut sent_paths = Vec::new();

    for spec in files {
        let Some(token) = prep_resp.files.get(&spec.file_id) else {
            continue;
        };
        let path_with_q = format!(
            "/api/localsend/v2/upload?sessionId={}&fileId={}&token={}",
            percent_encode_query(&prep_resp.session_id),
            percent_encode_query(&spec.file_id),
            percent_encode_query(token),
        );
        let status = stream_file_http_post(
            target_addr,
            &path_with_q,
            &spec.local_disk_path,
            &up_limiter,
        )
        .await?;
        if !(200..300).contains(&status) {
            let msg = format!("LocalSend file upload failed with HTTP {status}");
            sender_core.fail_transfer(&tid, &msg);
            return Err(CoreError::IoError { message: msg });
        }
        let _ = sender_core.mark_outgoing_chunk_acked(&tid, &spec.file_id, 0, 0, now_unix_ms());
        uploaded_count += 1;
        sent_paths.push(spec.local_disk_path.to_string_lossy().to_string());
    }

    sender_core.complete_outgoing_transfer_with_paths(&tid, Some(sent_paths), now_unix_ms());

    Ok(LocalSendTransferSummary {
        session_id: prep_resp.session_id,
        uploaded_files_count: uploaded_count,
        total_bytes,
    })
}

/// Spawns the lifecycle-managed LocalSend v2 UDP multicast + HTTP v2 bridge inside `NexSendRuntime`.
/// Never fails NexSend startup even if LocalSend itself already occupies port `53317`.
pub(crate) fn spawn_runtime_localsend_loop(
    core: NexSendCore,
    base_bind_ip: IpAddr,
    default_save_dir: PathBuf,
    heartbeat_interval: Duration,
    mut shutdown_rx: watch::Receiver<bool>,
    mut reconfig_rx: watch::Receiver<u64>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let conn_sem = Arc::new(Semaphore::new(32));
        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let should_run = core.is_server_running() && snap.settings.enable_localsend_compat;
            if !should_run {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    _ = reconfig_rx.changed() => continue,
                }
                continue;
            }

            let save_dir = {
                let cfg_dl = snap.settings.save_rules.default_download_dir.trim();
                if cfg_dl.is_empty() || cfg_dl == "Downloads/NexSend" {
                    default_save_dir.clone()
                } else {
                    PathBuf::from(cfg_dl)
                }
            };

            // Try standard LocalSend port 53317 first; fall back cleanly to ephemeral port if occupied!
            let server = match LocalSendHttpServer::bind(
                SocketAddr::new(base_bind_ip, LOCALSEND_DEFAULT_PORT),
                save_dir.clone(),
            )
            .await
            {
                Ok(s) => s,
                Err(_) => match LocalSendHttpServer::bind(SocketAddr::new(base_bind_ip, 0), save_dir).await {
                    Ok(s) => s,
                    Err(err) => {
                        tracing::warn!(%err, "LocalSend compat HTTP bind skipped");
                        tokio::select! {
                            _ = shutdown_rx.changed() => break,
                            _ = reconfig_rx.changed() => continue,
                        }
                    }
                },
            };

            let http_port = server.local_addr().port();
            let udp_opt = if base_bind_ip.is_loopback() {
                None
            } else {
                bind_localsend_multicast_socket(&snap.local_ips).await
            };

            let mut udp_buf = [0u8; 4096];
            let mut ticker = tokio::time::interval(heartbeat_interval.max(Duration::from_secs(2)));
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
            let mcast_target =
                SocketAddr::new(IpAddr::V4(LOCALSEND_MULTICAST_IPV4), LOCALSEND_DEFAULT_PORT);

            loop {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        return;
                    }
                    _ = reconfig_rx.changed() => {
                        let s = core.state_snapshot(now_unix_ms());
                        if !core.is_server_running() || !s.settings.enable_localsend_compat {
                            break;
                        }
                    }
                    _ = ticker.tick() => {
                        if let Some(ref usock) = udp_opt {
                            let s = core.state_snapshot(now_unix_ms());
                            if s.effective_visibility != VisibilityMode::Hidden {
                                let ann = LocalSendPeerDto::from_nexsend_profile(
                                    &s.local_profile,
                                    http_port,
                                    Some(true),
                                );
                                if let Ok(bytes) = serde_json::to_vec(&ann) {
                                    let _ = usock.send_to(&bytes, mcast_target).await;
                                }
                            }
                        }
                    }
                    udp_res = async {
                        match udp_opt.as_ref() {
                            Some(usock) => usock.recv_from(&mut udp_buf).await.ok(),
                            None => std::future::pending().await,
                        }
                    } => {
                        if let Some((len, src_addr)) = udp_res {
                            if let Ok(dto) = serde_json::from_slice::<LocalSendPeerDto>(&udp_buf[..len]) {
                                let s = core.state_snapshot(now_unix_ms());
                                if dto.fingerprint != s.local_profile.device_id && dto.port > 0 {
                                    let ep_sock = SocketAddr::new(src_addr.ip(), dto.port);
                                    register_localsend_endpoint(ep_sock);
                                    core.notify_peer_discovered(
                                        dto.to_device_profile(),
                                        DiscoveryMethod::UdpBroadcast,
                                        vec![TransportEndpoint {
                                            kind: TransportKind::Lan,
                                            address: ep_sock.to_string(),
                                            rtt_ms: Some(3),
                                        }],
                                        now_unix_ms(),
                                    );
                                    if dto.announce == Some(true)
                                        && s.effective_visibility != VisibilityMode::Hidden
                                    {
                                        let reg = LocalSendPeerDto::from_nexsend_profile(
                                            &s.local_profile,
                                            http_port,
                                            Some(false),
                                        );
                                        if let Ok(reg_bytes) = serde_json::to_vec(&reg) {
                                            tokio::spawn(async move {
                                                let _ = send_http_post_bytes(
                                                    ep_sock,
                                                    "/api/localsend/v2/register",
                                                    "application/json",
                                                    &reg_bytes,
                                                )
                                                .await;
                                            });
                                        }
                                    }
                                }
                            }
                        }
                    }
                    acc = server.accept_connection() => {
                        if let Ok((mut stream, peer_addr, dir, sessions)) = acc {
                            let Ok(permit) = conn_sem.clone().try_acquire_owned() else {
                                continue;
                            };
                            let c = core.clone();
                            tokio::spawn(async move {
                                let _permit = permit;
                                let _ = handle_localsend_http(&mut stream, peer_addr, &c, &dir, sessions).await;
                            });
                        }
                    }
                }
            }
        }
    })
}

async fn bind_localsend_multicast_socket(local_ips: &[String]) -> Option<UdpSocket> {
    let bind_port = |port: u16| -> Option<UdpSocket> {
        let raw_sock = socket2::Socket::new(
            socket2::Domain::IPV4,
            socket2::Type::DGRAM,
            Some(socket2::Protocol::UDP),
        )
        .ok()?;
        let _ = raw_sock.set_reuse_address(true);
        #[cfg(any(
            target_os = "linux",
            target_os = "android",
            target_os = "macos",
            target_os = "ios",
            target_os = "freebsd",
            target_os = "netbsd",
            target_os = "openbsd"
        ))]
        {
            let _ = raw_sock.set_reuse_port(true);
        }
        raw_sock.set_nonblocking(true).ok()?;
        raw_sock
            .bind(&socket2::SockAddr::from(SocketAddr::from((
                [0, 0, 0, 0],
                port,
            ))))
            .ok()?;
        let std_sock: std::net::UdpSocket = raw_sock.into();
        UdpSocket::from_std(std_sock).ok()
    };

    let sock = bind_port(LOCALSEND_DEFAULT_PORT).or_else(|| bind_port(0))?;
    let _ = sock.set_multicast_loop_v4(false);
    let _ = sock.join_multicast_v4(LOCALSEND_MULTICAST_IPV4, Ipv4Addr::UNSPECIFIED);
    for raw in local_ips {
        if let Ok(ip) = raw.parse::<Ipv4Addr>() {
            if !ip.is_loopback() && !ip.is_unspecified() {
                let _ = sock.join_multicast_v4(LOCALSEND_MULTICAST_IPV4, ip);
            }
        }
    }
    Some(sock)
}

struct SimpleHttpHead {
    method: String,
    path: String,
    query: HashMap<String, String>,
    content_length: u64,
    has_content_length: bool,
    initial_body: Vec<u8>,
}

async fn read_http_req_head(stream: &mut TcpStream) -> CoreResult<SimpleHttpHead> {
    let mut buf = Vec::with_capacity(4096);
    let mut tmp = [0u8; 4096];
    let deadline = tokio::time::Instant::now() + HTTP_HEADER_TIMEOUT;
    let hdr_end = loop {
        let n = tokio::time::timeout_at(deadline, stream.read(&mut tmp))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Client closed HTTP connection".to_string(),
            });
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos;
        }
        if buf.len() > 64 * 1024 {
            return Err(CoreError::InvalidConfiguration {
                reason: "HTTP headers exceed 64 KiB".to_string(),
            });
        }
    };

    let hdr_str = String::from_utf8_lossy(&buf[..hdr_end]).to_string();
    let mut lines = hdr_str.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_ascii_uppercase();
    let raw_target = parts.next().unwrap_or("/");
    let (path, query_str) = match raw_target.split_once('?') {
        Some((p, q)) => (p.to_string(), Some(q)),
        None => (raw_target.to_string(), None),
    };
    let mut query = HashMap::new();
    if let Some(qs) = query_str {
        for pair in qs.split('&') {
            if let Some((k, v)) = pair.split_once('=') {
                query.insert(percent_decode(k), percent_decode(v));
            }
        }
    }

    let mut content_length = 0u64;
    let mut has_content_length = false;
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            if k.trim().eq_ignore_ascii_case("content-length") {
                content_length = v.trim().parse::<u64>().map_err(|_| {
                    CoreError::InvalidConfiguration {
                        reason: "Invalid Content-Length".to_string(),
                    }
                })?;
                has_content_length = true;
            }
        }
    }

    let body_start = hdr_end + 4;
    let initial_body = if buf.len() > body_start {
        buf[body_start..].to_vec()
    } else {
        Vec::new()
    };

    Ok(SimpleHttpHead {
        method,
        path,
        query,
        content_length,
        has_content_length,
        initial_body,
    })
}

async fn read_exact_body(
    stream: &mut TcpStream,
    initial: &[u8],
    expected: usize,
) -> CoreResult<Vec<u8>> {
    let mut out = Vec::with_capacity(expected);
    let take = initial.len().min(expected);
    out.extend_from_slice(&initial[..take]);
    let mut tmp = [0u8; 8192];
    while out.len() < expected {
        let rem = (expected - out.len()).min(tmp.len());
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp[..rem]))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Unexpected EOF reading LocalSend JSON body".to_string(),
            });
        }
        out.extend_from_slice(&tmp[..n]);
    }
    Ok(out)
}

async fn stream_localsend_body_to_part(
    stream: &mut TcpStream,
    initial: &[u8],
    content_length: u64,
    part_path: &Path,
    limiter: &AsyncBandwidthLimiter,
) -> CoreResult<String> {
    let mut file = fs::File::create(part_path)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let mut sha = Sha256::new();
    let mut rem = content_length;

    if !initial.is_empty() && rem > 0 {
        let take = (initial.len() as u64).min(rem) as usize;
        limiter.consume(take as u64).await;
        file.write_all(&initial[..take])
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        sha.update(&initial[..take]);
        rem -= take as u64;
    }

    let mut buf = vec![0u8; STREAM_BUF_BYTES];
    while rem > 0 {
        let want = (buf.len() as u64).min(rem) as usize;
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut buf[..want]))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Unexpected EOF streaming LocalSend file upload".to_string(),
            });
        }
        limiter.consume(n as u64).await;
        file.write_all(&buf[..n])
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        sha.update(&buf[..n]);
        rem -= n as u64;
    }

    file.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    Ok(hex::encode(sha.finalize()))
}

async fn write_simple_http(
    stream: &mut TcpStream,
    code: u16,
    reason: &str,
    content_type: &str,
    body: &[u8],
) -> CoreResult<()> {
    let hdr = format!(
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    tokio::time::timeout(HTTP_IO_TIMEOUT, async {
        stream.write_all(hdr.as_bytes()).await?;
        stream.write_all(body).await?;
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::ConnectionTimedOut)?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

async fn send_http_post_bytes(
    addr: SocketAddr,
    path: &str,
    content_type: &str,
    body: &[u8],
) -> CoreResult<(u16, Vec<u8>)> {
    let mut stream = tokio::time::timeout(Duration::from_secs(10), TcpStream::connect(addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;
    let hdr = format!(
        "POST {path} HTTP/1.1\r\nHost: {addr}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(hdr.as_bytes()).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    stream.write_all(body).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    read_http_client_response(&mut stream).await
}

async fn stream_file_http_post(
    addr: SocketAddr,
    path_and_query: &str,
    file_path: &Path,
    limiter: &AsyncBandwidthLimiter,
) -> CoreResult<u16> {
    let meta = fs::metadata(file_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let total_len = meta.len();
    let mut file = fs::File::open(file_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let mut stream = tokio::time::timeout(Duration::from_secs(10), TcpStream::connect(addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;
    let hdr = format!(
        "POST {path_and_query} HTTP/1.1\r\nHost: {addr}\r\nContent-Type: application/octet-stream\r\nContent-Length: {total_len}\r\nConnection: close\r\n\r\n"
    );
    stream.write_all(hdr.as_bytes()).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let mut buf = vec![0u8; STREAM_BUF_BYTES];
    let mut remaining = total_len;
    while remaining > 0 {
        let want = (buf.len() as u64).min(remaining) as usize;
        let n = file.read(&mut buf[..want]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        limiter.consume(n as u64).await;
        stream.write_all(&buf[..n]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        remaining -= n as u64;
    }
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let (status, _) = read_http_client_response(&mut stream).await?;
    Ok(status)
}

async fn read_http_client_response(stream: &mut TcpStream) -> CoreResult<(u16, Vec<u8>)> {
    let mut raw = Vec::new();
    tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read_to_end(&mut raw))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let Some(split_pos) = raw.windows(4).position(|w| w == b"\r\n\r\n") else {
        return Err(CoreError::IoError {
            message: "Malformed HTTP response from LocalSend peer".to_string(),
        });
    };
    let head_str = String::from_utf8_lossy(&raw[..split_pos]);
    let status = head_str
        .lines()
        .next()
        .and_then(|l| l.split_whitespace().nth(1))
        .and_then(|s| s.parse::<u16>().ok())
        .ok_or_else(|| CoreError::IoError {
            message: "Invalid HTTP status line from LocalSend peer".to_string(),
        })?;
    Ok((status, raw[split_pos + 4..].to_vec()))
}

async fn compute_file_sha256_and_blake3(path: &Path) -> CoreResult<(u64, String, String)> {
    let mut file = fs::File::open(path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let mut sha = Sha256::new();
    let mut b3 = blake3::Hasher::new();
    let mut buf = vec![0u8; STREAM_BUF_BYTES];
    let mut size = 0u64;
    loop {
        let n = file.read(&mut buf).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        sha.update(&buf[..n]);
        b3.update(&buf[..n]);
        size += n as u64;
    }
    Ok((
        size,
        hex::encode(sha.finalize()),
        b3.finalize().to_hex().to_string(),
    ))
}

fn ct_eq_str(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    let max_len = ab.len().max(bb.len());
    let mut diff = (ab.len() ^ bb.len()) as u8;
    for i in 0..max_len {
        diff |= ab.get(i).copied().unwrap_or(0) ^ bb.get(i).copied().unwrap_or(0);
    }
    diff == 0
}

fn percent_encode_query(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for &b in raw.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn percent_decode(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(val) = u8::from_str_radix(&String::from_utf8_lossy(&bytes[i + 1..i + 3]), 16)
            {
                out.push(val);
                i += 3;
                continue;
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
