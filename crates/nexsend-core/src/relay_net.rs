//! Self-Hostable Zero-Knowledge End-to-End Encrypted Relay for paired devices.
//!
//! All control metadata (`PresenceRegister`, `PresenceConnect`) is sealed inside
//! `RelayEnvelope` (`ChaCha20-Poly1305` + `BLAKE3` KDF), and matched data streams are blindly
//! spliced via `tokio::io::copy_bidirectional` while `EncryptedPeerChannel` (`X25519` + `Ed25519` +
//! `ChaCha20-Poly1305` + `BLAKE3`) runs end-to-end between the peers. The relay server never sees
//! plaintext bytes, filenames, device identities, or cryptographic keys.

use crate::boundary::RelayConnectionPhase;
use crate::crypto::compute_blake3_hex;
use crate::discovery::DiscoveryMethod;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{derive_device_id, verify_peer_signature, DeviceProfile, LocalDeviceIdentity};
use crate::net_transport::receive_stream_with_transport;
use crate::rooms_and_relay::RelayEnvelope;
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::net::{IpAddr, SocketAddr};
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
const RELAY_LOOKUP_TIMEOUT: Duration = Duration::from_secs(5);
/// The relay answers every poll, and polls go out every few seconds. Silence for this long means
/// the connection is dead even though the operating system has not noticed.
const RELAY_CLIENT_SILENCE_LIMIT: Duration = Duration::from_secs(30);
const RELAY_RETRY_MIN: Duration = Duration::from_millis(500);
const RELAY_RETRY_MAX: Duration = Duration::from_secs(15);
const MAX_TOTAL_RELAY_CONNECTIONS: usize = 256;
const MAX_PER_IP_CONNECTIONS: usize = 24;
const MAX_PER_IP_RATE_PER_MIN: u32 = 120;

/// Wire control messages sent from a NexSend client to `RelayServer`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
pub enum RelayClientControl {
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

/// A relay server address as the user typed it, checked but not looked up yet.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RelayServerAddress {
    host: String,
    port: u16,
}

impl RelayServerAddress {
    /// Accepts a DNS name, an IPv4 address or an IPv6 address, each with an optional port
    /// (`relay.example.com:53325`, `192.168.1.4`, `[::1]:53325`) and an optional `relay://` or
    /// similar prefix.
    pub fn parse(raw: &str) -> CoreResult<Self> {
        let invalid = |reason: String| CoreError::InvalidConfiguration { reason };
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            return Err(invalid("Enter the address of a relay server.".to_string()));
        }
        let without_scheme = match trimmed.split_once("://") {
            Some((scheme, rest))
                if ["relay", "tcp", "http", "https"]
                    .iter()
                    .any(|known| scheme.eq_ignore_ascii_case(known)) =>
            {
                rest
            }
            Some((scheme, _)) => {
                return Err(invalid(format!(
                    "Relay server addresses cannot start with '{scheme}://'."
                )))
            }
            None => trimmed,
        };
        let authority = without_scheme.split('/').next().unwrap_or("").trim();

        // An IPv6 address without a port contains colons itself.
        if let Ok(ip) = authority
            .trim_start_matches('[')
            .trim_end_matches(']')
            .parse::<IpAddr>()
        {
            return Ok(Self { host: ip.to_string(), port: DEFAULT_RELAY_PORT });
        }
        let (host, port) = match authority.rsplit_once(':') {
            Some((host, port)) => {
                let port = port.parse::<u16>().ok().filter(|p| *p > 0).ok_or_else(|| {
                    invalid(format!(
                        "'{port}' is not a valid port. Use a number from 1 to 65535."
                    ))
                })?;
                (host, port)
            }
            None => (authority, DEFAULT_RELAY_PORT),
        };
        let bare = host.trim_start_matches('[').trim_end_matches(']');
        if bare.parse::<IpAddr>().is_ok() || is_dns_name(host) {
            return Ok(Self { host: bare.to_ascii_lowercase(), port });
        }
        Err(invalid(format!(
            "'{trimmed}' is not a valid relay server address. Use a form like relay.example.com:{DEFAULT_RELAY_PORT}."
        )))
    }

    /// Looks the host up. Runs outside the async worker threads and gives up after a few seconds.
    pub async fn resolve(&self) -> CoreResult<Vec<SocketAddr>> {
        if let Ok(ip) = self.host.parse::<IpAddr>() {
            return Ok(vec![SocketAddr::new(ip, self.port)]);
        }
        let not_found = || CoreError::ConnectionFailed {
            detail: format!("The relay server '{}' was not found.", self.host),
        };
        let found = tokio::time::timeout(
            RELAY_LOOKUP_TIMEOUT,
            tokio::net::lookup_host((self.host.as_str(), self.port)),
        )
        .await
        .map_err(|_| not_found())?
        .map_err(|_| not_found())?;
        let mut addrs: Vec<SocketAddr> = found.collect();
        // Many home networks have no IPv6 route, so IPv4 is tried first.
        addrs.sort_by_key(SocketAddr::is_ipv6);
        addrs.dedup();
        addrs.truncate(4);
        if addrs.is_empty() {
            return Err(not_found());
        }
        Ok(addrs)
    }
}

impl std::fmt::Display for RelayServerAddress {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        if self.host.contains(':') {
            write!(f, "[{}]:{}", self.host, self.port)
        } else {
            write!(f, "{}:{}", self.host, self.port)
        }
    }
}

fn is_dns_name(host: &str) -> bool {
    let name = host.strip_suffix('.').unwrap_or(host);
    let labels_ok = !name.is_empty()
        && name.len() <= 253
        && name.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && !label.starts_with('-')
                && !label.ends_with('-')
                && label
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        });
    // A name that ends in a number is a mistyped IP address, such as `192.168.1` or `10.0.0.300`.
    let ends_in_number = name
        .rsplit('.')
        .next()
        .is_some_and(|label| label.bytes().all(|b| b.is_ascii_digit()));
    labels_ok && !ends_in_number
}

struct RegisteredPresenceEntry {
    /// The connection this entry belongs to. A device that reconnects gets a new entry, and its
    /// old connection must not touch that one.
    connection_id: u64,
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
    next_connection_id: u64,
    presence_entries: HashMap<String, RegisteredPresenceEntry>,
    pending_connects: HashMap<String, PendingPresenceConnect>,
    ip_active_counts: HashMap<IpAddr, usize>,
    ip_rate_window: HashMap<IpAddr, (u32, Instant)>,
}

impl RelayState {
    fn new() -> Self {
        Self {
            next_connection_id: 0,
            presence_entries: HashMap::new(),
            pending_connects: HashMap::new(),
            ip_active_counts: HashMap::new(),
            ip_rate_window: HashMap::new(),
        }
    }

    fn sweep_expired(&mut self, now: Instant) {
        self.presence_entries.retain(|_, p| {
            now.duration_since(p.last_seen) < RELAY_ROOM_IDLE_TTL && !p.notify_tx.is_closed()
        });
        self.pending_connects
            .retain(|_, c| now.duration_since(c.created_at) < Duration::from_secs(30));
        self.ip_rate_window
            .retain(|_, (_, win)| now.duration_since(*win) < Duration::from_secs(60));
    }
}

/// Owns one presence registration and takes it back when the connection ends for any reason.
struct PresenceRegistration {
    state: Arc<Mutex<RelayState>>,
    rendezvous_id: String,
    connection_id: u64,
}

impl PresenceRegistration {
    /// Runs `update` on the entry, unless a newer connection has replaced it.
    fn update_own_entry(&self, update: impl FnOnce(&mut RegisteredPresenceEntry)) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(entry) = guard
            .presence_entries
            .get_mut(&self.rendezvous_id)
            .filter(|entry| entry.connection_id == self.connection_id)
        {
            update(entry);
        }
    }
}

impl Drop for PresenceRegistration {
    fn drop(&mut self) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let still_ours = guard
            .presence_entries
            .get(&self.rendezvous_id)
            .is_some_and(|entry| entry.connection_id == self.connection_id);
        if still_ours {
            guard.presence_entries.remove(&self.rendezvous_id);
        }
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
                        let _ = handle_relay_client(stream, st, permit, rx_shut).await;
                    });
                }
            }
        }
        Ok(())
    }
}

async fn handle_relay_client(
    mut stream: TcpStream,
    state: Arc<Mutex<RelayState>>,
    permit: OwnedSemaphorePermit,
    mut shutdown_rx: watch::Receiver<bool>,
) -> CoreResult<()> {
    let ctrl: RelayClientControl =
        read_json_packet(&mut stream, RELAY_HANDSHAKE_TIMEOUT).await?;

    match ctrl {
        RelayClientControl::PresenceRegister {
            rendezvous_id,
            sealed_presence,
        } => {
            let norm_id = rendezvous_id.trim().to_ascii_lowercase();
            if norm_id.len() < 16 || norm_id.len() > 128 {
                return Ok(());
            }
            let (notify_tx, mut notify_rx) = mpsc::channel::<RelayServerControl>(32);
            let registration = {
                let mut guard = state.lock().unwrap_or_else(|e| e.into_inner());
                guard.sweep_expired(Instant::now());
                if guard.presence_entries.len() >= 2048 && !guard.presence_entries.contains_key(&norm_id)
                {
                    return Ok(());
                }
                guard.next_connection_id += 1;
                let connection_id = guard.next_connection_id;
                guard.presence_entries.insert(
                    norm_id.clone(),
                    RegisteredPresenceEntry {
                        connection_id,
                        sealed_presence,
                        notify_tx,
                        last_seen: Instant::now(),
                    },
                );
                PresenceRegistration {
                    state: state.clone(),
                    rendezvous_id: norm_id,
                    connection_id,
                }
            };

            write_json_packet(
                &mut stream,
                &RelayServerControl::PresenceRegistered,
                RELAY_HANDSHAKE_TIMEOUT,
            )
            .await?;

            let mut packets = JsonPacketReader::default();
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
                    poll_res = packets.next::<RelayClientControl>(&mut stream, RELAY_ROOM_IDLE_TTL) => {
                        let Ok(cmd) = poll_res else {
                            break;
                        };
                        match cmd {
                            RelayClientControl::PresencePoll { target_rendezvous_ids } => {
                                let now = Instant::now();
                                registration.update_own_entry(|entry| entry.last_seen = now);
                                let online = {
                                    let guard = state.lock().unwrap_or_else(|e| e.into_inner());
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
                                registration.update_own_entry(|entry| {
                                    entry.sealed_presence = updated;
                                    entry.last_seen = Instant::now();
                                });
                            }
                            _ => {}
                        }
                    }
                }
            }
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

/// Decides whether a relay channel request may be answered.
///
/// The requester must be a `MyDevice` or `Trusted` record, found by its rendezvous id, and its
/// hello must open with that record's presence key and carry that record's device id.
///
/// This keeps strangers from making this device open relay connections. It does not prove who
/// is on the other end: the presence key is derived from values a paired device publishes, so
/// the end-to-end handshake that follows on the channel remains what authenticates the peer.
pub(crate) fn relay_channel_request_is_from_paired_device(
    trusted_devices: &[crate::crypto::TrustRecord],
    requester_rendezvous_id: &str,
    sealed_hello: &RelayEnvelope,
) -> bool {
    let wanted = requester_rendezvous_id.trim().to_ascii_lowercase();
    trusted_devices
        .iter()
        .filter(|record| {
            matches!(
                record.trust_level,
                crate::crypto::TrustLevel::MyDevice | crate::crypto::TrustLevel::Trusted
            )
        })
        .filter(|record| {
            derive_presence_rendezvous_id(&record.profile.device_id).eq_ignore_ascii_case(&wanted)
        })
        .any(|record| {
            let secret = derive_presence_envelope_secret(
                &record.profile.device_id,
                &record.profile.public_key_hex,
            );
            sealed_hello
                .open(&secret)
                .is_ok_and(|claimed| claimed == record.profile.device_id.as_bytes())
        })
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
        let mut retry_delay = RELAY_RETRY_MIN;

        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let relay_wanted =
                core.is_server_running() && snap.settings.enable_internet_relay_opt_in;
            let relay_url = snap.settings.relay_server_url.trim().to_string();
            let server = match relay_wanted.then(|| RelayServerAddress::parse(&relay_url)) {
                Some(Ok(server)) => server,
                unusable => {
                    match unusable {
                        Some(Err(e)) => core
                            .update_relay_status(RelayConnectionPhase::Failed, Some(plain_reason(&e))),
                        _ => core.update_relay_status(RelayConnectionPhase::Off, None),
                    }
                    retry_delay = RELAY_RETRY_MIN;
                    for (_, (_, h)) in peer_forwarders.drain() {
                        h.abort();
                    }
                    tokio::select! {
                        _ = shutdown_rx.changed() => {}
                        _ = reconfig_rx.changed() => {}
                    }
                    continue;
                }
            };

            let save_dir = {
                let cfg_dl = snap.settings.save_rules.default_download_dir.trim();
                if cfg_dl.is_empty() || cfg_dl == "Downloads/NexSend" {
                    default_save_dir.clone()
                } else {
                    PathBuf::from(cfg_dl)
                }
            };

            // A failure stays on screen until an attempt succeeds, instead of blinking.
            if retry_delay == RELAY_RETRY_MIN {
                core.update_relay_status(RelayConnectionPhase::Connecting, None);
            }
            let session_res = run_single_presence_session(
                &core,
                &server,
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
            let was_connected = core.state_snapshot(now_unix_ms()).relay_status.phase
                == RelayConnectionPhase::Connected;
            if was_connected {
                retry_delay = RELAY_RETRY_MIN;
            }
            // The next session may reach the relay on another address.
            for (_, (_, h)) in peer_forwarders.drain() {
                h.abort();
            }
            match session_res {
                Ok(()) => retry_delay = RELAY_RETRY_MIN,
                Err(e) => {
                    core.update_relay_status(RelayConnectionPhase::Failed, Some(plain_reason(&e)));
                    tokio::select! {
                        _ = shutdown_rx.changed() => {}
                        _ = reconfig_rx.changed() => retry_delay = RELAY_RETRY_MIN,
                        _ = tokio::time::sleep(retry_delay) => {
                            retry_delay = (retry_delay * 2).min(RELAY_RETRY_MAX);
                        }
                    }
                }
            }
        }

        core.update_relay_status(RelayConnectionPhase::Off, None);
        for (_, (_, h)) in peer_forwarders.drain() {
            h.abort();
        }
    })
}

/// The part of an error that is worth showing next to the relay address.
fn plain_reason(error: &CoreError) -> String {
    match error {
        CoreError::ConnectionTimedOut => "The relay server did not answer.".to_string(),
        CoreError::ConnectionFailed { detail } => detail.clone(),
        CoreError::InvalidConfiguration { reason } => reason.clone(),
        CoreError::IoError { .. } => "The connection to the relay server was lost.".to_string(),
        other => other.user_message(),
    }
}

/// Looks the relay up and connects to the first of its addresses that answers.
async fn connect_relay(server: &RelayServerAddress) -> CoreResult<(TcpStream, SocketAddr)> {
    let mut last_error = CoreError::ConnectionTimedOut;
    for addr in server.resolve().await? {
        last_error =
            match tokio::time::timeout(Duration::from_secs(5), TcpStream::connect(addr)).await {
                Ok(Ok(stream)) => return Ok((stream, addr)),
                Ok(Err(e)) if e.kind() == std::io::ErrorKind::ConnectionRefused => {
                    CoreError::ConnectionFailed {
                        detail: format!("No relay server is running at {server}."),
                    }
                }
                Ok(Err(_)) => CoreError::ConnectionFailed {
                    detail: format!("The relay server at {server} could not be reached."),
                },
                Err(_) => CoreError::ConnectionTimedOut,
            };
    }
    Err(last_error)
}

async fn run_single_presence_session(
    core: &NexSendCore,
    server: &RelayServerAddress,
    save_dir: &Path,
    heartbeat_interval: Duration,
    peer_forwarders: &mut HashMap<String, (SocketAddr, JoinHandle<()>)>,
    shutdown_rx: &mut watch::Receiver<bool>,
    reconfig_rx: &mut watch::Receiver<u64>,
) -> CoreResult<()> {
    let network_at_start = core.state_snapshot(now_unix_ms()).local_ips;
    let (mut ctrl_stream, relay_addr) = connect_relay(server).await?;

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
    match ack {
        RelayServerControl::PresenceRegistered => {}
        RelayServerControl::Error { message } => {
            return Err(CoreError::ConnectionFailed {
                detail: format!("The relay server refused the connection: {message}"),
            })
        }
        _ => {
            return Err(CoreError::ConnectionFailed {
                detail: "The relay server refused the connection.".to_string(),
            })
        }
    }
    core.update_relay_status(RelayConnectionPhase::Connected, None);

    let poll_every = heartbeat_interval.clamp(Duration::from_millis(250), Duration::from_secs(5));
    let mut ticker = tokio::time::interval(poll_every);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    let mut packets = JsonPacketReader::default();
    let mut last_heard = Instant::now();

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
                    && s.local_ips == network_at_start
                    && RelayServerAddress::parse(&s.settings.relay_server_url)
                        .is_ok_and(|wanted| wanted == *server);
                if !still_same {
                    return Ok(());
                }
            }
            _ = ticker.tick() => {
                if last_heard.elapsed() > RELAY_CLIENT_SILENCE_LIMIT {
                    return Err(CoreError::ConnectionTimedOut);
                }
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
            msg_res = packets.next::<RelayServerControl>(&mut ctrl_stream, RELAY_ROOM_IDLE_TTL) => {
                let msg = msg_res.map_err(|_| CoreError::ConnectionFailed {
                    detail: "The connection to the relay server was lost.".to_string(),
                })?;
                last_heard = Instant::now();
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
                    RelayServerControl::IncomingChannelRequest {
                        session_token,
                        requester_rendezvous_id,
                        sealed_hello,
                    } => {
                        // The relay forwards whatever a requester sent. Open a data channel only
                        // for a paired device whose hello opens with that device's presence key
                        // and names that device; anything else is dropped without an answer.
                        let trusted = core.state_snapshot(now_unix_ms()).trusted_devices;
                        if !relay_channel_request_is_from_paired_device(
                            &trusted,
                            &requester_rendezvous_id,
                            &sealed_hello,
                        ) {
                            continue;
                        }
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

/// Reads length-prefixed JSON packets and keeps a half-received one between calls.
///
/// `next` can be dropped at any point, as `tokio::select!` does when another branch is ready, and
/// the following call goes on where it stopped. Reading with `read_json_packet` in a `select!`
/// would lose the bytes read so far and take the rest of the packet for a new one.
#[derive(Default)]
struct JsonPacketReader {
    buffered: Vec<u8>,
}

impl JsonPacketReader {
    async fn next<T: for<'de> Deserialize<'de>>(
        &mut self,
        stream: &mut TcpStream,
        timeout: Duration,
    ) -> CoreResult<T> {
        let deadline = tokio::time::Instant::now() + timeout;
        loop {
            if let Some(packet) = self.take_packet()? {
                return serde_json::from_slice(&packet).map_err(|e| CoreError::IoError {
                    message: format!("Malformed relay control JSON: {e}"),
                });
            }
            let read = tokio::time::timeout_at(deadline, stream.read_buf(&mut self.buffered))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: e.to_string(),
                })?;
            if read == 0 {
                return Err(CoreError::ConnectionFailed {
                    detail: "The connection was closed.".to_string(),
                });
            }
        }
    }

    fn take_packet(&mut self) -> CoreResult<Option<Vec<u8>>> {
        let Some(header) = self.buffered.first_chunk::<4>() else {
            return Ok(None);
        };
        let len = u32::from_be_bytes(*header) as usize;
        if len == 0 || len > MAX_RELAY_CONTROL_BYTES {
            return Err(CoreError::IoError {
                message: format!("Invalid relay control frame length: {len}"),
            });
        }
        if self.buffered.len() < 4 + len {
            return Ok(None);
        }
        let packet = self.buffered[4..4 + len].to_vec();
        self.buffered.drain(..4 + len);
        Ok(Some(packet))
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

#[cfg(test)]
mod tests {
    use super::*;

    const LIMIT: Duration = Duration::from_secs(5);

    fn envelope(tag: &[u8]) -> RelayEnvelope {
        RelayEnvelope::seal("0123456789abcdef", &[7u8; 32], 1, tag).unwrap()
    }

    async fn start_relay() -> RelayServerHandle {
        RelayServer::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap()
            .spawn()
    }

    async fn send(stream: &mut TcpStream, msg: RelayClientControl) {
        write_json_packet(stream, &msg, LIMIT).await.unwrap();
    }

    async fn register(relay: SocketAddr, id: &str, tag: &[u8]) -> TcpStream {
        let mut stream = TcpStream::connect(relay).await.unwrap();
        send(
            &mut stream,
            RelayClientControl::PresenceRegister {
                rendezvous_id: id.to_string(),
                sealed_presence: envelope(tag),
            },
        )
        .await;
        let ack: RelayServerControl = read_json_packet(&mut stream, LIMIT).await.unwrap();
        assert!(matches!(ack, RelayServerControl::PresenceRegistered));
        stream
    }

    /// The presence the relay hands out for `id`, or `None` while that device is offline.
    async fn presence_of(relay: SocketAddr, id: &str) -> Option<Vec<u8>> {
        let mut stream = TcpStream::connect(relay).await.unwrap();
        send(
            &mut stream,
            RelayClientControl::PresencePoll {
                target_rendezvous_ids: vec![id.to_string()],
            },
        )
        .await;
        let RelayServerControl::PresenceSnapshot { online } =
            read_json_packet(&mut stream, LIMIT).await.unwrap()
        else {
            panic!("expected a snapshot");
        };
        online.first().map(|(_, env)| env.open(&[7u8; 32]).unwrap())
    }

    async fn wait_until_offline(relay: SocketAddr, id: &str) {
        tokio::time::timeout(LIMIT, async {
            while presence_of(relay, id).await.is_some() {
                tokio::time::sleep(Duration::from_millis(20)).await;
            }
        })
        .await
        .expect("the device is still listed after its connection ended");
    }

    #[tokio::test]
    async fn closing_the_old_connection_keeps_a_reconnected_device_online() {
        let relay = start_relay().await;
        let addr = relay.local_addr;
        let id = "a".repeat(32);
        let mut old = register(addr, &id, b"old").await;
        let new = register(addr, &id, b"new").await;

        // The old connection is still open and must not write over the new registration.
        send(
            &mut old,
            RelayClientControl::PresenceRegister {
                rendezvous_id: id.clone(),
                sealed_presence: envelope(b"old again"),
            },
        )
        .await;
        send(&mut old, RelayClientControl::PresencePoll { target_rendezvous_ids: vec![] }).await;
        let _: RelayServerControl = read_json_packet(&mut old, LIMIT).await.unwrap();
        assert_eq!(presence_of(addr, &id).await.as_deref(), Some(&b"new"[..]));

        // The relay closes its side once it has let go of the old connection.
        old.shutdown().await.unwrap();
        let mut rest = Vec::new();
        let _ = tokio::time::timeout(LIMIT, old.read_to_end(&mut rest)).await.unwrap();
        assert_eq!(presence_of(addr, &id).await.as_deref(), Some(&b"new"[..]));

        drop(new);
        wait_until_offline(addr, &id).await;
        relay.shutdown().await;
    }

    /// Something for the device arrives while half of its own message is still on the way.
    #[tokio::test]
    async fn a_push_in_the_middle_of_a_message_does_not_break_the_connection() {
        let relay = start_relay().await;
        let addr = relay.local_addr;
        let id = "b".repeat(32);
        let mut device = register(addr, &id, b"here").await;
        let body = serde_json::to_vec(&RelayClientControl::PresencePoll {
            target_rendezvous_ids: vec![id.clone()],
        })
        .unwrap();
        let mut packet = (body.len() as u32).to_be_bytes().to_vec();
        packet.extend_from_slice(&body);

        for cut in [2, 4, 14] {
            device.write_all(&packet[..cut]).await.unwrap();
            tokio::time::sleep(Duration::from_millis(100)).await;
            let mut caller = TcpStream::connect(addr).await.unwrap();
            send(
                &mut caller,
                RelayClientControl::PresenceConnect {
                    target_rendezvous_id: id.clone(),
                    requester_rendezvous_id: "c".repeat(32),
                    sealed_hello: envelope(b"hello"),
                },
            )
            .await;
            let push: RelayServerControl = read_json_packet(&mut device, LIMIT).await.unwrap();
            assert!(matches!(push, RelayServerControl::IncomingChannelRequest { .. }));

            device.write_all(&packet[cut..]).await.unwrap();
            let reply: RelayServerControl = read_json_packet(&mut device, LIMIT).await.unwrap();
            assert!(
                matches!(reply, RelayServerControl::PresenceSnapshot { online } if online.len() == 1),
                "cut after {cut} bytes"
            );
        }
        relay.shutdown().await;
    }

    #[test]
    fn relay_addresses_are_checked_before_they_are_used() {
        for (typed, understood) in [
            ("relay.example.com:53325", "relay.example.com:53325"),
            ("  Relay.Example.com ", "relay.example.com:53325"),
            ("relay://relay.example.com:4000/path", "relay.example.com:4000"),
            ("HTTPS://relay.example.com", "relay.example.com:53325"),
            ("localhost", "localhost:53325"),
            ("192.168.1.4", "192.168.1.4:53325"),
            ("192.168.1.4:9000", "192.168.1.4:9000"),
            ("::1", "[::1]:53325"),
            ("[::1]:9000", "[::1]:9000"),
        ] {
            assert_eq!(
                RelayServerAddress::parse(typed).map(|a| a.to_string()),
                Ok(understood.to_string()),
                "{typed:?}"
            );
        }
        for typed in [
            "", "   ", "relay.example.com:0", "relay.example.com:99999", "relay.example.com:port",
            "relay example.com", "-relay.example.com", "relay..example.com", "192.168.1",
            "10.0.0.300", "ftp://relay.example.com", ":53325", "relay.example.com:",
        ] {
            assert!(
                matches!(
                    RelayServerAddress::parse(typed),
                    Err(CoreError::InvalidConfiguration { .. })
                ),
                "{typed:?}"
            );
        }
    }

    #[tokio::test]
    async fn host_names_are_looked_up() {
        let found = RelayServerAddress::parse("localhost:4000")
            .unwrap()
            .resolve()
            .await
            .unwrap();
        assert_eq!(found[0], "127.0.0.1:4000".parse().unwrap());
        // `.invalid` never resolves (RFC 6761).
        let missing = RelayServerAddress::parse("relay.invalid").unwrap().resolve().await;
        assert!(matches!(missing, Err(CoreError::ConnectionFailed { .. })));
    }
}
