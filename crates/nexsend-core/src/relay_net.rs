//! Self-Hostable Zero-Knowledge End-to-End Encrypted Relay & Wormhole Engine.
//!
//! All control metadata (`WormholeJoin`, `PresenceRegister`, `PresenceConnect`) is sealed inside
//! `RelayEnvelope` (`ChaCha20-Poly1305` + `BLAKE3` KDF), and matched data streams are blindly
//! spliced via `tokio::io::copy_bidirectional` while `EncryptedPeerChannel` (`X25519` + `Ed25519` +
//! `ChaCha20-Poly1305` + `BLAKE3`) runs end-to-end between the peers. The relay server never sees
//! plaintext bytes, filenames, device identities, or cryptographic keys.

use crate::crypto::compute_blake3_hex;
use crate::discovery::DiscoveryMethod;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::scan_paths_for_transfer;
use crate::identity::{derive_device_id, verify_peer_signature, DeviceProfile, LocalDeviceIdentity};
use crate::net_transport::{
    receive_stream_with_transport, send_files_over_stream, CompletedLanTransfer, OutgoingFileSpec,
};
use crate::rooms_and_relay::RelayEnvelope;
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, watch, OwnedSemaphorePermit, Semaphore};
use tokio::task::JoinHandle;

/// Default TCP port for the self-hostable NexSend E2EE Relay Server.
pub const DEFAULT_RELAY_PORT: u16 = 53325;

const MAX_RELAY_CONTROL_BYTES: usize = 64 * 1024;
const RELAY_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);
const RELAY_ROOM_IDLE_TTL: Duration = Duration::from_secs(300);
const DIRECT_CANDIDATE_RACE_TIMEOUT: Duration = Duration::from_millis(800);
const MAX_TOTAL_RELAY_CONNECTIONS: usize = 256;
const MAX_PER_IP_CONNECTIONS: usize = 24;
const MAX_PER_IP_RATE_PER_MIN: u32 = 120;

const SPLICE_MODE_RELAY: &[u8; 4] = b"NXRL";
const SPLICE_MODE_DIRECT: &[u8; 4] = b"NXDR";

/// Wire control messages sent from a NexSend client to `RelayServer`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub enum RelayClientControl {
    WormholeJoin {
        channel_hash_hex: String,
        role_is_sender: bool,
        candidate_lan_addrs: Vec<SocketAddr>,
        sealed_hello: RelayEnvelope,
    },
    PresenceRegister {
        rendezvous_id: String,
        sealed_presence: RelayEnvelope,
    },
    PresencePoll {
        target_rendezvous_ids: Vec<String>,
    },
    PresenceConnect {
        target_rendezvous_id: String,
        requester_rendezvous_id: String,
        sealed_hello: RelayEnvelope,
    },
    PresenceAccept {
        session_token: String,
    },
}

/// Wire control messages sent from `RelayServer` to a NexSend client.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum RelayServerControl {
    WormholeMatched {
        peer_observed_addr: SocketAddr,
        peer_candidate_addrs: Vec<SocketAddr>,
        peer_sealed_hello: RelayEnvelope,
    },
    PresenceRegistered,
    PresenceSnapshot {
        online: Vec<(String, RelayEnvelope)>,
    },
    IncomingChannelRequest {
        session_token: String,
        requester_rendezvous_id: String,
        sealed_hello: RelayEnvelope,
    },
    ChannelSpliced,
    Error {
        message: String,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct WormholeHelloPlaintext {
    device_id: String,
    direct_listen_addrs: Vec<SocketAddr>,
    timestamp_unix_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct PresencePlaintext {
    profile: DeviceProfile,
    timestamp_unix_ms: u64,
    signature_hex: String,
}

impl PresencePlaintext {
    fn new_signed(identity: &LocalDeviceIdentity, now_ms: u64) -> Self {
        let msg = Self::signing_bytes(&identity.profile, now_ms);
        let sig = identity.sign(&msg);
        Self {
            profile: identity.profile.clone(),
            timestamp_unix_ms: now_ms,
            signature_hex: hex::encode(sig),
        }
    }

    fn verify(&self) -> bool {
        let Ok(pub_vec) = hex::decode(&self.profile.public_key_hex) else {
            return false;
        };
        let Ok(pub_arr): Result<[u8; 32], _> = pub_vec.try_into() else {
            return false;
        };
        if derive_device_id(&pub_arr) != self.profile.device_id {
            return false;
        }
        let Ok(sig_bytes) = hex::decode(&self.signature_hex) else {
            return false;
        };
        let msg = Self::signing_bytes(&self.profile, self.timestamp_unix_ms);
        verify_peer_signature(&self.profile.public_key_hex, &msg, &sig_bytes)
    }

    fn signing_bytes(profile: &DeviceProfile, ts: u64) -> Vec<u8> {
        format!(
            "NEXSEND-RELAY-PRESENCE-SIG-V1:{}:{}:{}:{:?}:{:?}:{}:{ts}",
            profile.device_id,
            profile.display_name,
            profile.avatar_icon,
            profile.form_factor,
            profile.platform,
            profile.public_key_hex,
        )
        .into_bytes()
    }
}

/// Computes the blind wormhole channel hash seen by `RelayServer`:
/// `blake3("NEXSEND-WORMHOLE-CH-V1:" + normalized_wormhole_code)`.
pub fn derive_wormhole_channel_hash(wormhole_code: &str) -> String {
    let norm = wormhole_code.trim().to_uppercase();
    compute_blake3_hex(format!("NEXSEND-WORMHOLE-CH-V1:{norm}").as_bytes())
}

fn derive_wormhole_envelope_secret(wormhole_code: &str) -> [u8; 32] {
    let norm = wormhole_code.trim().to_uppercase();
    blake3::derive_key("NEXSEND-WORMHOLE-ENV-SECRET-V1", norm.as_bytes())
}

/// Computes the blind presence rendezvous identifier for `device_id`:
/// `blake3("NEXSEND-MYDEV-PRESENCE-V1:" + device_id)`.
pub fn derive_presence_rendezvous_id(device_id: &str) -> String {
    let norm = device_id.trim().to_uppercase();
    compute_blake3_hex(format!("NEXSEND-MYDEV-PRESENCE-V1:{norm}").as_bytes())
}

fn derive_presence_envelope_secret(device_id: &str, public_key_hex: &str) -> [u8; 32] {
    let mat = format!(
        "{}:{}",
        device_id.trim().to_uppercase(),
        public_key_hex.trim().to_ascii_lowercase()
    );
    blake3::derive_key("NEXSEND-MYDEV-PRESENCE-SECRET-V1", mat.as_bytes())
}

/// Parses a configured relay server address (`"host:port"`, `"relay://host:port"`, `"127.0.0.1"`, etc.).
pub fn parse_relay_server_addr(raw: &str) -> CoreResult<SocketAddr> {
    let mut s = raw.trim();
    if s.is_empty() {
        return Err(CoreError::InvalidConfiguration {
            reason: "Relay server URL is empty. Configure a Relay Server in Settings first."
                .to_string(),
        });
    }
    for prefix in [
        "relay://", "RELAY://", "tcp://", "TCP://", "http://", "HTTP://", "https://", "HTTPS://",
    ] {
        if let Some(rest) = s.strip_prefix(prefix) {
            s = rest;
            break;
        }
    }
    s = s.split('/').next().unwrap_or(s).trim();
    if let Ok(sock) = s.parse::<SocketAddr>() {
        if sock.port() == 0 {
            return Err(CoreError::InvalidConfiguration {
                reason: "Relay server port must be non-zero.".to_string(),
            });
        }
        return Ok(sock);
    }
    if let Some(port_str) = s
        .strip_prefix("localhost:")
        .or_else(|| s.strip_prefix("LOCALHOST:"))
    {
        let port: u16 = port_str
            .parse()
            .ok()
            .filter(|&p| p > 0)
            .ok_or_else(|| CoreError::InvalidConfiguration {
                reason: format!("Invalid relay port in '{raw}'."),
            })?;
        return Ok(SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), port));
    }
    if s.eq_ignore_ascii_case("localhost") {
        return Ok(SocketAddr::new(
            IpAddr::V4(Ipv4Addr::LOCALHOST),
            DEFAULT_RELAY_PORT,
        ));
    }
    if let Ok(ip) = s.trim_start_matches('[').trim_end_matches(']').parse::<IpAddr>() {
        return Ok(SocketAddr::new(ip, DEFAULT_RELAY_PORT));
    }
    Err(CoreError::InvalidConfiguration {
        reason: format!("Invalid relay server address '{raw}' (expected HOST:PORT)."),
    })
}

struct WaitingWormholePeer {
    stream: TcpStream,
    peer_addr: SocketAddr,
    role_is_sender: bool,
    candidate_lan_addrs: Vec<SocketAddr>,
    sealed_hello: RelayEnvelope,
    created_at: Instant,
    _permit: OwnedSemaphorePermit,
}

struct RegisteredPresenceEntry {
    sealed_presence: RelayEnvelope,
    notify_tx: mpsc::Sender<RelayServerControl>,
    last_seen: Instant,
}

struct PendingPresenceConnect {
    initiator_stream: TcpStream,
    created_at: Instant,
    _permit: OwnedSemaphorePermit,
}

struct RelayState {
    wormhole_rooms: HashMap<String, WaitingWormholePeer>,
    presence_entries: HashMap<String, RegisteredPresenceEntry>,
    pending_connects: HashMap<String, PendingPresenceConnect>,
    ip_active_counts: HashMap<IpAddr, usize>,
    ip_rate_window: HashMap<IpAddr, (u32, Instant)>,
}

impl RelayState {
    fn new() -> Self {
        Self {
            wormhole_rooms: HashMap::new(),
            presence_entries: HashMap::new(),
            pending_connects: HashMap::new(),
            ip_active_counts: HashMap::new(),
            ip_rate_window: HashMap::new(),
        }
    }

    fn sweep_expired(&mut self, now: Instant) {
        self.wormhole_rooms
            .retain(|_, w| now.duration_since(w.created_at) < RELAY_ROOM_IDLE_TTL);
        self.presence_entries.retain(|_, p| {
            now.duration_since(p.last_seen) < RELAY_ROOM_IDLE_TTL && !p.notify_tx.is_closed()
        });
        self.pending_connects
            .retain(|_, c| now.duration_since(c.created_at) < Duration::from_secs(30));
        self.ip_rate_window
            .retain(|_, (_, win)| now.duration_since(*win) < Duration::from_secs(60));
    }
}

struct RelayIpGuard {
    ip: IpAddr,
    state: Arc<Mutex<RelayState>>,
}

impl RelayIpGuard {
    fn try_acquire(ip: IpAddr, state: Arc<Mutex<RelayState>>) -> Result<Self, &'static str> {
        let now = Instant::now();
        let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
        let is_loopback = ip.is_loopback();
        let max_concurrent = if is_loopback {
            MAX_TOTAL_RELAY_CONNECTIONS
        } else {
            MAX_PER_IP_CONNECTIONS
        };
        let max_rate = if is_loopback {
            2_000
        } else {
            MAX_PER_IP_RATE_PER_MIN
        };

        let entry = guard.ip_rate_window.entry(ip).or_insert((0, now));
        if now.duration_since(entry.1) >= Duration::from_secs(60) {
            *entry = (1, now);
        } else if entry.0 >= max_rate {
            return Err("Per-IP relay connection rate limit exceeded");
        } else {
            entry.0 += 1;
        }

        let active = guard.ip_active_counts.get(&ip).copied().unwrap_or(0);
        if active >= max_concurrent {
            return Err("Too many concurrent relay connections from this IP");
        }
        guard.ip_active_counts.insert(ip, active + 1);
        Ok(Self {
            ip,
            state: state.clone(),
        })
    }
}

impl Drop for RelayIpGuard {
    fn drop(&mut self) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let remove = match guard.ip_active_counts.get_mut(&self.ip) {
            Some(c) => {
                *c = c.saturating_sub(1);
                *c == 0
            }
            None => false,
        };
        if remove {
            guard.ip_active_counts.remove(&self.ip);
        }
    }
}

/// Self-hostable zero-knowledge TCP Relay & Rendezvous server.
pub struct RelayServer {
    listener: TcpListener,
    local_addr: SocketAddr,
}

/// Handle to a backgrounded `RelayServer` task.
pub struct RelayServerHandle {
    pub local_addr: SocketAddr,
    shutdown_tx: watch::Sender<bool>,
    join_handle: JoinHandle<()>,
}

impl RelayServerHandle {
    /// Cleanly stops the background `RelayServer` accept and TTL sweep loops.
    pub async fn shutdown(self) {
        let _ = self.shutdown_tx.send(true);
        let _ = tokio::time::timeout(Duration::from_secs(2), self.join_handle).await;
    }
}

impl RelayServer {
    /// Binds a new zero-knowledge `RelayServer` on `bind_addr`.
    pub async fn bind(bind_addr: SocketAddr) -> CoreResult<Self> {
        let listener = TcpListener::bind(bind_addr).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to bind RelayServer on {bind_addr}: {e}"),
                }
            }
        })?;
        let local_addr = listener.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        Ok(Self {
            listener,
            local_addr,
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    /// Spawns the `RelayServer` onto the active Tokio runtime and returns a `RelayServerHandle`.
    pub fn spawn(self) -> RelayServerHandle {
        let local_addr = self.local_addr;
        let (shutdown_tx, shutdown_rx) = watch::channel(false);
        let join_handle = tokio::spawn(async move {
            let _ = self.run_until_shutdown(shutdown_rx).await;
        });
        RelayServerHandle {
            local_addr,
            shutdown_tx,
            join_handle,
        }
    }

    /// Runs the `RelayServer` until `shutdown_rx` signals `true`.
    pub async fn run_until_shutdown(
        self,
        mut shutdown_rx: watch::Receiver<bool>,
    ) -> CoreResult<()> {
        let state = Arc::new(Mutex::new(RelayState::new()));
        let conn_sem = Arc::new(Semaphore::new(MAX_TOTAL_RELAY_CONNECTIONS));
        let mut sweep_ticker = tokio::time::interval(Duration::from_secs(30));
        sweep_ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

        loop {
            tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() {
                        break;
                    }
                }
                _ = sweep_ticker.tick() => {
                    let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                    guard.sweep_expired(Instant::now());
                }
                acc = self.listener.accept() => {
                    let Ok((mut stream, peer_addr)) = acc else {
                        continue;
                    };
                    let Ok(permit) = conn_sem.clone().try_acquire_owned() else {
                        let _ = write_json_packet(
                            &mut stream,
                            &RelayServerControl::Error {
                                message: "Relay server at capacity".to_string(),
                            },
                            Duration::from_secs(2),
                        ).await;
                        continue;
                    };
                    let ip_guard = match RelayIpGuard::try_acquire(peer_addr.ip(), state.clone()) {
                        Ok(g) => g,
                        Err(msg) => {
                            let _ = write_json_packet(
                                &mut stream,
                                &RelayServerControl::Error {
                                    message: msg.to_string(),
                                },
                                Duration::from_secs(2),
                            ).await;
                            continue;
                        }
                    };
                    let st = state.clone();
                    let rx_shut = shutdown_rx.clone();
                    tokio::spawn(async move {
                        let _ip_guard = ip_guard;
                        let _ = handle_relay_client(stream, peer_addr, st, permit, rx_shut).await;
                    });
                }
            }
        }
        Ok(())
    }
}

async fn handle_relay_client(
    mut stream: TcpStream,
    peer_addr: SocketAddr,
    state: Arc<Mutex<RelayState>>,
    permit: OwnedSemaphorePermit,
    mut shutdown_rx: watch::Receiver<bool>,
) -> CoreResult<()> {
    let ctrl: RelayClientControl =
        read_json_packet(&mut stream, RELAY_HANDSHAKE_TIMEOUT).await?;

    match ctrl {
        RelayClientControl::WormholeJoin {
            channel_hash_hex,
            role_is_sender,
            candidate_lan_addrs,
            sealed_hello,
        } => {
            let norm_hash = channel_hash_hex.trim().to_ascii_lowercase();
            if norm_hash.len() < 16 || norm_hash.len() > 128 {
                let _ = write_json_packet(
                    &mut stream,
                    &RelayServerControl::Error {
                        message: "Invalid wormhole channel hash".to_string(),
                    },
                    RELAY_HANDSHAKE_TIMEOUT,
                )
                .await;
                return Ok(());
            }

            let maybe_matched = {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                guard.sweep_expired(Instant::now());
                match guard.wormhole_rooms.get(&norm_hash) {
                    Some(existing) if existing.role_is_sender != role_is_sender => {
                        guard.wormhole_rooms.remove(&norm_hash)
                    }
                    _ => {
                        if guard.wormhole_rooms.len() >= 1024 {
                            return Ok(());
                        }
                        guard.wormhole_rooms.insert(
                            norm_hash,
                            WaitingWormholePeer {
                                stream,
                                peer_addr,
                                role_is_sender,
                                candidate_lan_addrs,
                                sealed_hello,
                                created_at: Instant::now(),
                                _permit: permit,
                            },
                        );
                        return Ok(());
                    }
                }
            };

            if let Some(mut first) = maybe_matched {
                let msg_to_first = RelayServerControl::WormholeMatched {
                    peer_observed_addr: peer_addr,
                    peer_candidate_addrs: candidate_lan_addrs.clone(),
                    peer_sealed_hello: sealed_hello.clone(),
                };
                let msg_to_second = RelayServerControl::WormholeMatched {
                    peer_observed_addr: first.peer_addr,
                    peer_candidate_addrs: first.candidate_lan_addrs.clone(),
                    peer_sealed_hello: first.sealed_hello.clone(),
                };

                if write_json_packet(&mut first.stream, &msg_to_first, RELAY_HANDSHAKE_TIMEOUT)
                    .await
                    .is_err()
                {
                    // First peer dropped while waiting; park second peer as the active waiter.
                    let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                    guard.wormhole_rooms.insert(
                        channel_hash_hex.trim().to_ascii_lowercase(),
                        WaitingWormholePeer {
                            stream,
                            peer_addr,
                            role_is_sender,
                            candidate_lan_addrs,
                            sealed_hello,
                            created_at: Instant::now(),
                            _permit: permit,
                        },
                    );
                    return Ok(());
                }

                write_json_packet(&mut stream, &msg_to_second, RELAY_HANDSHAKE_TIMEOUT).await?;
                // Blind zero-knowledge TCP splice: relay never decrypts or inspects payload bytes.
                let _ = tokio::io::copy_bidirectional(&mut first.stream, &mut stream).await;
            }
            Ok(())
        }

        RelayClientControl::PresenceRegister {
            rendezvous_id,
            sealed_presence,
        } => {
            let norm_id = rendezvous_id.trim().to_ascii_lowercase();
            if norm_id.len() < 16 || norm_id.len() > 128 {
                return Ok(());
            }
            let (notify_tx, mut notify_rx) = mpsc::channel::<RelayServerControl>(32);
            {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                guard.sweep_expired(Instant::now());
                if guard.presence_entries.len() >= 2048 && !guard.presence_entries.contains_key(&norm_id)
                {
                    return Ok(());
                }
                guard.presence_entries.insert(
                    norm_id.clone(),
                    RegisteredPresenceEntry {
                        sealed_presence,
                        notify_tx,
                        last_seen: Instant::now(),
                    },
                );
            }

            write_json_packet(
                &mut stream,
                &RelayServerControl::PresenceRegistered,
                RELAY_HANDSHAKE_TIMEOUT,
            )
            .await?;

            loop {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    Some(push_msg) = notify_rx.recv() => {
                        if write_json_packet(&mut stream, &push_msg, RELAY_HANDSHAKE_TIMEOUT).await.is_err() {
                            break;
                        }
                    }
                    poll_res = read_json_packet::<RelayClientControl>(&mut stream, RELAY_ROOM_IDLE_TTL) => {
                        let Ok(cmd) = poll_res else {
                            break;
                        };
                        match cmd {
                            RelayClientControl::PresencePoll { target_rendezvous_ids } => {
                                let online = {
                                    let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                                    let now = Instant::now();
                                    if let Some(me) = guard.presence_entries.get_mut(&norm_id) {
                                        me.last_seen = now;
                                    }
                                    let mut list = Vec::new();
                                    for tid in target_rendezvous_ids.into_iter().take(256) {
                                        let key = tid.trim().to_ascii_lowercase();
                                        if let Some(entry) = guard.presence_entries.get(&key) {
                                            if now.duration_since(entry.last_seen) < RELAY_ROOM_IDLE_TTL {
                                                list.push((key, entry.sealed_presence.clone()));
                                            }
                                        }
                                    }
                                    list
                                };
                                if write_json_packet(
                                    &mut stream,
                                    &RelayServerControl::PresenceSnapshot { online },
                                    RELAY_HANDSHAKE_TIMEOUT,
                                ).await.is_err() {
                                    break;
                                }
                            }
                            RelayClientControl::PresenceRegister { sealed_presence: updated, .. } => {
                                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                                if let Some(me) = guard.presence_entries.get_mut(&norm_id) {
                                    me.sealed_presence = updated;
                                    me.last_seen = Instant::now();
                                }
                            }
                            _ => {}
                        }
                    }
                }
            }

            let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
            guard.presence_entries.remove(&norm_id);
            Ok(())
        }

        RelayClientControl::PresencePoll {
            target_rendezvous_ids,
        } => {
            let online = {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                let now = Instant::now();
                guard.sweep_expired(now);
                target_rendezvous_ids
                    .into_iter()
                    .take(256)
                    .filter_map(|tid| {
                        let key = tid.trim().to_ascii_lowercase();
                        guard.presence_entries.get(&key).map(|e| (key, e.sealed_presence.clone()))
                    })
                    .collect()
            };
            write_json_packet(
                &mut stream,
                &RelayServerControl::PresenceSnapshot { online },
                RELAY_HANDSHAKE_TIMEOUT,
            )
            .await
        }

        RelayClientControl::PresenceConnect {
            target_rendezvous_id,
            requester_rendezvous_id,
            sealed_hello,
        } => {
            let target_key = target_rendezvous_id.trim().to_ascii_lowercase();
            let mut token_bytes = [0u8; 16];
            rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut token_bytes);
            let session_token = hex::encode(token_bytes);

            let maybe_tx = {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                guard.sweep_expired(Instant::now());
                let tx = guard
                    .presence_entries
                    .get(&target_key)
                    .map(|e| e.notify_tx.clone());
                if tx.is_some() {
                    guard.pending_connects.insert(
                        session_token.clone(),
                        PendingPresenceConnect {
                            initiator_stream: stream,
                            created_at: Instant::now(),
                            _permit: permit,
                        },
                    );
                }
                tx
            };

            if let Some(tx) = maybe_tx {
                let _ = tx
                    .send(RelayServerControl::IncomingChannelRequest {
                        session_token,
                        requester_rendezvous_id,
                        sealed_hello,
                    })
                    .await;
            }
            Ok(())
        }

        RelayClientControl::PresenceAccept { session_token } => {
            let pending = {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                guard.pending_connects.remove(session_token.trim())
            };
            if let Some(mut conn) = pending {
                if write_json_packet(
                    &mut conn.initiator_stream,
                    &RelayServerControl::ChannelSpliced,
                    RELAY_HANDSHAKE_TIMEOUT,
                )
                .await
                .is_ok()
                    && write_json_packet(
                        &mut stream,
                        &RelayServerControl::ChannelSpliced,
                        RELAY_HANDSHAKE_TIMEOUT,
                    )
                    .await
                    .is_ok()
                {
                    let _ =
                        tokio::io::copy_bidirectional(&mut conn.initiator_stream, &mut stream)
                            .await;
                }
            }
            Ok(())
        }
    }
}

/// Options controlling direct candidate racing before falling back to spliced relay transport.
#[derive(Debug, Clone, Copy)]
pub struct WormholeOptions {
    pub allow_direct_lan_race: bool,
    pub match_timeout: Duration,
}

impl Default for WormholeOptions {
    fn default() -> Self {
        Self {
            allow_direct_lan_race: true,
            match_timeout: Duration::from_secs(120),
        }
    }
}

/// Sends files/folders across arbitrary networks via a `RelayServer` using a shared `wormhole_code`.
pub async fn send_via_wormhole(
    sender_core: &NexSendCore,
    relay_addr: SocketAddr,
    wormhole_code: &str,
    transfer_id: impl Into<String>,
    paths: &[PathBuf],
) -> CoreResult<CompletedLanTransfer> {
    let snap = sender_core.state_snapshot(now_unix_ms());
    let opts = WormholeOptions {
        allow_direct_lan_race: snap.settings.enable_lan_wifi,
        ..WormholeOptions::default()
    };
    send_via_wormhole_with_options(sender_core, relay_addr, wormhole_code, transfer_id, paths, opts)
        .await
}

/// Sends files/folders via `RelayServer` with explicit `WormholeOptions` (useful for testing pure relay splice vs direct race).
pub async fn send_via_wormhole_with_options(
    sender_core: &NexSendCore,
    relay_addr: SocketAddr,
    wormhole_code: &str,
    transfer_id: impl Into<String>,
    paths: &[PathBuf],
    options: WormholeOptions,
) -> CoreResult<CompletedLanTransfer> {
    let norm_code = wormhole_code.trim().to_uppercase();
    if norm_code.len() < 4 {
        return Err(CoreError::InvalidPairingCode);
    }
    let tid = transfer_id.into();
    let scanned = scan_paths_for_transfer(paths, TransportKind::Relay.recommended_chunk_bytes())
        .await?;
    if scanned.is_empty() {
        return Err(CoreError::ActionUnavailable {
            message: "No transferable files or folders found for wormhole send.".to_string(),
        });
    }
    let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();

    let local_id = sender_core.local_identity();
    let env_secret = derive_wormhole_envelope_secret(&norm_code);
    let hello_pt = WormholeHelloPlaintext {
        device_id: local_id.profile.device_id.clone(),
        direct_listen_addrs: Vec::new(),
        timestamp_unix_ms: now_unix_ms(),
    };
    let sealed_hello = RelayEnvelope::seal(
        &norm_code,
        &env_secret,
        1,
        &serde_json::to_vec(&hello_pt).unwrap_or_default(),
    )?;

    let mut relay_stream = tokio::time::timeout(RELAY_HANDSHAKE_TIMEOUT, TcpStream::connect(relay_addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Failed to reach relay server {relay_addr}: {e}"),
        })?;

    write_json_packet(
        &mut relay_stream,
        &RelayClientControl::WormholeJoin {
            channel_hash_hex: derive_wormhole_channel_hash(&norm_code),
            role_is_sender: true,
            candidate_lan_addrs: Vec::new(),
            sealed_hello,
        },
        RELAY_HANDSHAKE_TIMEOUT,
    )
    .await?;

    let matched: RelayServerControl =
        read_json_packet(&mut relay_stream, options.match_timeout).await?;
    let RelayServerControl::WormholeMatched {
        peer_sealed_hello,
        peer_candidate_addrs,
        ..
    } = matched
    else {
        return Err(CoreError::ConnectionFailed {
            detail: format!("Relay wormhole match failed: {matched:?}"),
        });
    };

    let peer_hello_bytes = peer_sealed_hello.open(&env_secret)?;
    let peer_hello: WormholeHelloPlaintext =
        serde_json::from_slice(&peer_hello_bytes).map_err(|_| CoreError::InvalidPairingCode)?;

    let mut candidates = peer_hello.direct_listen_addrs;
    for c in peer_candidate_addrs {
        if !candidates.contains(&c) {
            candidates.push(c);
        }
    }

    // Fast 800ms direct candidate endpoint race when allowed and candidates exist; otherwise splice over Relay!
    if options.allow_direct_lan_race && !candidates.is_empty() {
        if let Some(direct_stream) =
            try_race_direct_candidates(&norm_code, &env_secret, &candidates).await
        {
            let _ = relay_stream.write_all(SPLICE_MODE_DIRECT).await;
            let _ = relay_stream.flush().await;
            drop(relay_stream);
            return send_files_over_stream(
                sender_core,
                direct_stream,
                TransportKind::Lan,
                tid,
                &specs,
                0,
            )
            .await;
        }
    }

    relay_stream
        .write_all(SPLICE_MODE_RELAY)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    relay_stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    send_files_over_stream(
        sender_core,
        relay_stream,
        TransportKind::Relay,
        tid,
        &specs,
        0,
    )
    .await
}

/// Receives an incoming wormhole transfer across networks via `RelayServer`.
pub async fn receive_via_wormhole(
    receiver_core: &NexSendCore,
    relay_addr: SocketAddr,
    wormhole_code: &str,
    save_dir: &Path,
) -> CoreResult<CompletedLanTransfer> {
    let snap = receiver_core.state_snapshot(now_unix_ms());
    let opts = WormholeOptions {
        allow_direct_lan_race: snap.settings.enable_lan_wifi,
        ..WormholeOptions::default()
    };
    receive_via_wormhole_with_options(receiver_core, relay_addr, wormhole_code, save_dir, opts)
        .await
}

/// Receives an incoming wormhole transfer via `RelayServer` with explicit `WormholeOptions`.
pub async fn receive_via_wormhole_with_options(
    receiver_core: &NexSendCore,
    relay_addr: SocketAddr,
    wormhole_code: &str,
    save_dir: &Path,
    options: WormholeOptions,
) -> CoreResult<CompletedLanTransfer> {
    let norm_code = wormhole_code.trim().to_uppercase();
    if norm_code.len() < 4 {
        return Err(CoreError::InvalidPairingCode);
    }

    let snap = receiver_core.state_snapshot(now_unix_ms());
    let (direct_listener, direct_addrs) = if options.allow_direct_lan_race {
        match TcpListener::bind("0.0.0.0:0").await {
            Ok(l) => {
                let port = l.local_addr().map(|a| a.port()).unwrap_or(0);
                let mut addrs = Vec::new();
                if port > 0 {
                    for raw_ip in &snap.local_ips {
                        if let Ok(ip) = raw_ip.parse::<IpAddr>() {
                            if !ip.is_unspecified() {
                                addrs.push(SocketAddr::new(ip, port));
                            }
                        }
                    }
                }
                (Some(l), addrs)
            }
            Err(_) => (None, Vec::new()),
        }
    } else {
        (None, Vec::new())
    };

    let local_id = receiver_core.local_identity();
    let env_secret = derive_wormhole_envelope_secret(&norm_code);
    let hello_pt = WormholeHelloPlaintext {
        device_id: local_id.profile.device_id,
        direct_listen_addrs: direct_addrs.clone(),
        timestamp_unix_ms: now_unix_ms(),
    };
    let sealed_hello = RelayEnvelope::seal(
        &norm_code,
        &env_secret,
        1,
        &serde_json::to_vec(&hello_pt).unwrap_or_default(),
    )?;

    let mut relay_stream = tokio::time::timeout(RELAY_HANDSHAKE_TIMEOUT, TcpStream::connect(relay_addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Failed to reach relay server {relay_addr}: {e}"),
        })?;

    write_json_packet(
        &mut relay_stream,
        &RelayClientControl::WormholeJoin {
            channel_hash_hex: derive_wormhole_channel_hash(&norm_code),
            role_is_sender: false,
            candidate_lan_addrs: direct_addrs,
            sealed_hello,
        },
        RELAY_HANDSHAKE_TIMEOUT,
    )
    .await?;

    let matched: RelayServerControl =
        read_json_packet(&mut relay_stream, options.match_timeout).await?;
    let RelayServerControl::WormholeMatched {
        peer_sealed_hello, ..
    } = matched
    else {
        return Err(CoreError::ConnectionFailed {
            detail: format!("Relay wormhole match failed: {matched:?}"),
        });
    };
    let _ = peer_sealed_hello.open(&env_secret)?;

    let (chosen_stream, chosen_transport) = match direct_listener {
        Some(listener) => {
            accept_direct_or_spliced_relay(listener, relay_stream, &norm_code, &env_secret).await?
        }
        None => {
            let mut mode_buf = [0u8; 4];
            tokio::time::timeout(RELAY_HANDSHAKE_TIMEOUT, relay_stream.read_exact(&mut mode_buf))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
            (relay_stream, TransportKind::Relay)
        }
    };

    receive_stream_with_transport(
        receiver_core,
        chosen_stream,
        chosen_transport,
        save_dir,
        BTreeMap::new(),
    )
    .await?
    .ok_or_else(|| CoreError::IoError {
        message: "Incoming wormhole transfer was declined or cancelled".to_string(),
    })
}

async fn try_race_direct_candidates(
    norm_code: &str,
    env_secret: &[u8; 32],
    candidates: &[SocketAddr],
) -> Option<TcpStream> {
    let deadline = tokio::time::Instant::now() + DIRECT_CANDIDATE_RACE_TIMEOUT;
    for &cand in candidates.iter().take(6) {
        let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
        if rem.is_zero() {
            break;
        }
        let Ok(Ok(mut stream)) = tokio::time::timeout(rem, TcpStream::connect(cand)).await else {
            continue;
        };
        let Ok(ping_env) = RelayEnvelope::seal(norm_code, env_secret, 2, b"DIRECT-RACE-V1") else {
            continue;
        };
        if write_json_packet(&mut stream, &ping_env, Duration::from_millis(400))
            .await
            .is_err()
        {
            continue;
        }
        let mut ack = [0u8; 4];
        if tokio::time::timeout(Duration::from_millis(400), stream.read_exact(&mut ack))
            .await
            .is_ok_and(|r| r.is_ok() && &ack == SPLICE_MODE_DIRECT)
        {
            return Some(stream);
        }
    }
    None
}

async fn accept_direct_or_spliced_relay(
    direct_listener: TcpListener,
    mut relay_stream: TcpStream,
    _norm_code: &str,
    env_secret: &[u8; 32],
) -> CoreResult<(TcpStream, TransportKind)> {
    let mut mode_buf = [0u8; 4];
    loop {
        tokio::select! {
            acc = direct_listener.accept() => {
                if let Ok((mut dstream, _)) = acc {
                    if let Ok(env) = read_json_packet::<RelayEnvelope>(&mut dstream, Duration::from_millis(500)).await {
                        if env.open(env_secret).is_ok_and(|pt| pt == b"DIRECT-RACE-V1")
                            && dstream.write_all(SPLICE_MODE_DIRECT).await.is_ok()
                            && dstream.flush().await.is_ok()
                        {
                            return Ok((dstream, TransportKind::Lan));
                        }
                    }
                }
            }
            res = tokio::time::timeout(RELAY_HANDSHAKE_TIMEOUT, relay_stream.read_exact(&mut mode_buf)) => {
                let io_res = res.map_err(|_| CoreError::ConnectionTimedOut)?;
                io_res.map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
                if &mode_buf == SPLICE_MODE_RELAY {
                    return Ok((relay_stream, TransportKind::Relay));
                }
                // Sender signaled SPLICE_MODE_DIRECT; finish accepting if still queued on direct_listener
                let (mut dstream, _) = tokio::time::timeout(Duration::from_secs(2), direct_listener.accept())
                    .await
                    .map_err(|_| CoreError::ConnectionTimedOut)?
                    .map_err(|e| CoreError::IoError { message: e.to_string() })?;
                let env: RelayEnvelope = read_json_packet(&mut dstream, Duration::from_secs(2)).await?;
                let pt = env.open(env_secret)?;
                if pt != b"DIRECT-RACE-V1" {
                    return Err(CoreError::AuthenticationFailed);
                }
                dstream.write_all(SPLICE_MODE_DIRECT).await.map_err(|e| CoreError::IoError { message: e.to_string() })?;
                dstream.flush().await.map_err(|e| CoreError::IoError { message: e.to_string() })?;
                return Ok((dstream, TransportKind::Lan));
            }
        }
    }
}

/// Opens an on-demand spliced relay `TcpStream` to an online paired `MyDevice` / `Trusted` peer.
pub async fn connect_peer_via_relay(
    relay_addr: SocketAddr,
    local_core: &NexSendCore,
    target_device_id: &str,
) -> CoreResult<TcpStream> {
    let local_id = local_core.local_identity();
    let requester_rv = derive_presence_rendezvous_id(&local_id.profile.device_id);
    let target_rv = derive_presence_rendezvous_id(target_device_id);
    let secret = derive_presence_envelope_secret(
        &local_id.profile.device_id,
        &local_id.profile.public_key_hex,
    );
    let sealed_hello = RelayEnvelope::seal(
        &target_rv[..16],
        &secret,
        1,
        local_id.profile.device_id.as_bytes(),
    )?;

    let mut stream = tokio::time::timeout(RELAY_HANDSHAKE_TIMEOUT, TcpStream::connect(relay_addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Failed to connect to relay {relay_addr}: {e}"),
        })?;

    write_json_packet(
        &mut stream,
        &RelayClientControl::PresenceConnect {
            target_rendezvous_id: target_rv,
            requester_rendezvous_id: requester_rv,
            sealed_hello,
        },
        RELAY_HANDSHAKE_TIMEOUT,
    )
    .await?;

    let resp: RelayServerControl = read_json_packet(&mut stream, RELAY_HANDSHAKE_TIMEOUT).await?;
    match resp {
        RelayServerControl::ChannelSpliced => Ok(stream),
        other => Err(CoreError::ConnectionFailed {
            detail: format!("Relay channel setup failed: {other:?}"),
        }),
    }
}

/// Spawns a background presence rendezvous client for `NexSendRuntime` when `enable_internet_relay_opt_in` is active.
/// Automatically discovers online `Trusted` / `MyDevice` peers across networks (`TransportKind::Relay`),
/// binds local loopback relay forwarders so any `SocketAddr`-based sender transparently traverses the relay,
/// and accepts incoming relay transfer/clipboard/sync channels!
pub(crate) fn spawn_runtime_relay_presence_loop(
    core: NexSendCore,
    mut shutdown_rx: watch::Receiver<bool>,
    mut reconfig_rx: watch::Receiver<u64>,
    default_save_dir: PathBuf,
    heartbeat_interval: Duration,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let mut peer_forwarders: HashMap<String, (SocketAddr, JoinHandle<()>)> = HashMap::new();

        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let active_relay_addr = if core.is_server_running()
                && snap.settings.enable_internet_relay_opt_in
                && !snap.settings.relay_server_url.trim().is_empty()
            {
                parse_relay_server_addr(&snap.settings.relay_server_url).ok()
            } else {
                None
            };

            let Some(relay_addr) = active_relay_addr else {
                for (_, (_, h)) in peer_forwarders.drain() {
                    h.abort();
                }
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    _ = reconfig_rx.changed() => continue,
                }
                continue;
            };

            let save_dir = {
                let cfg_dl = snap.settings.save_rules.default_download_dir.trim();
                if cfg_dl.is_empty() || cfg_dl == "Downloads/NexSend" {
                    default_save_dir.clone()
                } else {
                    PathBuf::from(cfg_dl)
                }
            };

            let session_res = run_single_presence_session(
                &core,
                relay_addr,
                &save_dir,
                heartbeat_interval,
                &mut peer_forwarders,
                &mut shutdown_rx,
                &mut reconfig_rx,
            )
            .await;

            if *shutdown_rx.borrow() {
                break;
            }
            if session_res.is_err() {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    _ = reconfig_rx.changed() => {}
                    _ = tokio::time::sleep(Duration::from_millis(500)) => {}
                }
            }
        }

        for (_, (_, h)) in peer_forwarders.drain() {
            h.abort();
        }
    })
}

async fn run_single_presence_session(
    core: &NexSendCore,
    relay_addr: SocketAddr,
    save_dir: &Path,
    heartbeat_interval: Duration,
    peer_forwarders: &mut HashMap<String, (SocketAddr, JoinHandle<()>)>,
    shutdown_rx: &mut watch::Receiver<bool>,
    reconfig_rx: &mut watch::Receiver<u64>,
) -> CoreResult<()> {
    let mut ctrl_stream =
        tokio::time::timeout(Duration::from_secs(5), TcpStream::connect(relay_addr))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::ConnectionFailed {
                detail: e.to_string(),
            })?;

    let local_id = core.local_identity();
    let local_rv = derive_presence_rendezvous_id(&local_id.profile.device_id);
    let local_secret = derive_presence_envelope_secret(
        &local_id.profile.device_id,
        &local_id.profile.public_key_hex,
    );
    let now = now_unix_ms();
    let pt = PresencePlaintext::new_signed(&local_id, now);
    let sealed_presence = RelayEnvelope::seal(
        &local_rv[..16],
        &local_secret,
        1,
        &serde_json::to_vec(&pt).unwrap_or_default(),
    )?;

    write_json_packet(
        &mut ctrl_stream,
        &RelayClientControl::PresenceRegister {
            rendezvous_id: local_rv,
            sealed_presence,
        },
        RELAY_HANDSHAKE_TIMEOUT,
    )
    .await?;

    let ack: RelayServerControl =
        read_json_packet(&mut ctrl_stream, RELAY_HANDSHAKE_TIMEOUT).await?;
    if !matches!(ack, RelayServerControl::PresenceRegistered) {
        return Err(CoreError::ConnectionFailed {
            detail: "Relay presence registration rejected".to_string(),
        });
    }

    let poll_every = heartbeat_interval.clamp(Duration::from_millis(250), Duration::from_secs(5));
    let mut ticker = tokio::time::interval(poll_every);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    return Ok(());
                }
            }
            _ = reconfig_rx.changed() => {
                let s = core.state_snapshot(now_unix_ms());
                let still_same = core.is_server_running()
                    && s.settings.enable_internet_relay_opt_in
                    && parse_relay_server_addr(&s.settings.relay_server_url).ok() == Some(relay_addr);
                if !still_same {
                    return Ok(());
                }
            }
            _ = ticker.tick() => {
                let trusted = core.state_snapshot(now_unix_ms()).trusted_devices;
                let target_ids: Vec<String> = trusted
                    .iter()
                    .filter(|r| {
                        matches!(
                            r.trust_level,
                            crate::crypto::TrustLevel::MyDevice | crate::crypto::TrustLevel::Trusted
                        )
                    })
                    .map(|r| derive_presence_rendezvous_id(&r.profile.device_id))
                    .collect();
                write_json_packet(
                    &mut ctrl_stream,
                    &RelayClientControl::PresencePoll {
                        target_rendezvous_ids: target_ids,
                    },
                    RELAY_HANDSHAKE_TIMEOUT,
                )
                .await?;
            }
            msg_res = read_json_packet::<RelayServerControl>(&mut ctrl_stream, RELAY_ROOM_IDLE_TTL) => {
                let msg = msg_res?;
                match msg {
                    RelayServerControl::PresenceSnapshot { online } => {
                        let snap = core.state_snapshot(now_unix_ms());
                        let by_rv: HashMap<String, crate::crypto::TrustRecord> = snap
                            .trusted_devices
                            .into_iter()
                            .filter(|r| {
                                matches!(
                                    r.trust_level,
                                    crate::crypto::TrustLevel::MyDevice | crate::crypto::TrustLevel::Trusted
                                )
                            })
                            .map(|r| (derive_presence_rendezvous_id(&r.profile.device_id), r))
                            .collect();

                        for (rv_id, env) in online {
                            let Some(rec) = by_rv.get(&rv_id) else {
                                continue;
                            };
                            let peer_secret = derive_presence_envelope_secret(
                                &rec.profile.device_id,
                                &rec.profile.public_key_hex,
                            );
                            let Ok(raw_pt) = env.open(&peer_secret) else {
                                continue;
                            };
                            let Ok(presence_pt) = serde_json::from_slice::<PresencePlaintext>(&raw_pt) else {
                                continue;
                            };
                            if presence_pt.profile.device_id != rec.profile.device_id
                                || presence_pt.profile.public_key_hex != rec.profile.public_key_hex
                                || !presence_pt.verify()
                            {
                                continue;
                            }

                            let forward_addr = if let Some((addr, handle)) =
                                peer_forwarders.get(&rec.profile.device_id)
                            {
                                if !handle.is_finished() {
                                    Some(*addr)
                                } else {
                                    None
                                }
                            } else {
                                None
                            };

                            let proxy_addr = match forward_addr {
                                Some(a) => a,
                                None => {
                                    let Ok(proxy_listener) = TcpListener::bind("127.0.0.1:0").await else {
                                        continue;
                                    };
                                    let Ok(bound) = proxy_listener.local_addr() else {
                                        continue;
                                    };
                                    let proxy_core = core.clone();
                                    let target_dev_id = rec.profile.device_id.clone();
                                    let h = tokio::spawn(async move {
                                        while let Ok((mut local_sock, _)) = proxy_listener.accept().await {
                                            let c = proxy_core.clone();
                                            let tid = target_dev_id.clone();
                                            tokio::spawn(async move {
                                                if let Ok(mut remote_sock) =
                                                    connect_peer_via_relay(relay_addr, &c, &tid).await
                                                {
                                                    let _ = tokio::io::copy_bidirectional(
                                                        &mut local_sock,
                                                        &mut remote_sock,
                                                    )
                                                    .await;
                                                }
                                            });
                                        }
                                    });
                                    peer_forwarders.insert(rec.profile.device_id.clone(), (bound, h));
                                    bound
                                }
                            };

                            core.notify_peer_discovered(
                                presence_pt.profile,
                                DiscoveryMethod::ManualCodeOrQr,
                                vec![TransportEndpoint {
                                    kind: TransportKind::Relay,
                                    address: proxy_addr.to_string(),
                                    rtt_ms: Some(35),
                                }],
                                now_unix_ms(),
                            );
                        }
                    }
                    RelayServerControl::IncomingChannelRequest { session_token, .. } => {
                        let accept_core = core.clone();
                        let accept_dir = save_dir.to_path_buf();
                        tokio::spawn(async move {
                            let Ok(Ok(mut data_stream)) = tokio::time::timeout(
                                RELAY_HANDSHAKE_TIMEOUT,
                                TcpStream::connect(relay_addr),
                            )
                            .await
                            else {
                                return;
                            };
                            if write_json_packet(
                                &mut data_stream,
                                &RelayClientControl::PresenceAccept { session_token },
                                RELAY_HANDSHAKE_TIMEOUT,
                            )
                            .await
                            .is_err()
                            {
                                return;
                            }
                            if let Ok(RelayServerControl::ChannelSpliced) =
                                read_json_packet::<RelayServerControl>(
                                    &mut data_stream,
                                    RELAY_HANDSHAKE_TIMEOUT,
                                )
                                .await
                            {
                                let _ = receive_stream_with_transport(
                                    &accept_core,
                                    data_stream,
                                    TransportKind::Relay,
                                    &accept_dir,
                                    BTreeMap::new(),
                                )
                                .await;
                            }
                        });
                    }
                    _ => {}
                }
            }
        }
    }
}

async fn write_json_packet<T: Serialize>(
    stream: &mut TcpStream,
    msg: &T,
    timeout: Duration,
) -> CoreResult<()> {
    let bytes = serde_json::to_vec(msg).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let len = u32::try_from(bytes.len()).map_err(|_| CoreError::IoError {
        message: "Relay control packet too large".to_string(),
    })?;
    tokio::time::timeout(timeout, async {
        stream.write_all(&len.to_be_bytes()).await?;
        stream.write_all(&bytes).await?;
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::ConnectionTimedOut)?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

async fn read_json_packet<T: for<'de> Deserialize<'de>>(
    stream: &mut TcpStream,
    timeout: Duration,
) -> CoreResult<T> {
    let mut len_buf = [0u8; 4];
    tokio::time::timeout(timeout, stream.read_exact(&mut len_buf))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;
    let len = u32::from_be_bytes(len_buf) as usize;
    if len == 0 || len > MAX_RELAY_CONTROL_BYTES {
        return Err(CoreError::IoError {
            message: format!("Invalid relay control frame length: {len}"),
        });
    }
    let mut payload = vec![0u8; len];
    tokio::time::timeout(timeout, stream.read_exact(&mut payload))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;
    serde_json::from_slice(&payload).map_err(|e| CoreError::IoError {
        message: format!("Malformed relay control JSON: {e}"),
    })
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
