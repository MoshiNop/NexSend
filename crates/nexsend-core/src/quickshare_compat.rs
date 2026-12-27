//! Interoperability with Quick Share, the sharing function built into Android and available for
//! Windows (formerly Nearby Share).
//!
//! Implements:
//! - Discovery: DNS-SD over multicast DNS, and a QR code that makes a phone show itself
//! - The UKEY2 handshake (P-256, with a commitment that stops a device in the middle from choosing
//!   its key to match a PIN) and the four-digit PIN both devices show
//! - The encrypted connection: AES-256-CBC, HMAC-SHA256 and a number on every message
//! - Files, folders, texts and links in both directions
//!
//! It works between devices on the same network and only while this device is visible to
//! everyone: the other visibility modes of Quick Share need a Google account. The two devices
//! talk to each other directly, no server is involved, and every connection is encrypted.
//!
//! The protocol is not published by its makers. This follows public descriptions of it, and it
//! may change at any time. A device that behaves differently must only ever make a transfer
//! fail, never weaken a check. Everything that is decoded here comes from the network: lengths
//! are checked before use, unknown fields are skipped, and nothing panics.

use crate::boundary::CoreCommand;
use crate::compat_io::{finalize_incoming_part_file, prepare_incoming_part_file, StagedIncomingFile};
use crate::crypto::compute_blake3_hex;
use crate::discovery::{DiscoveryMethod, PeerProtocolKind, VisibilityMode};
use crate::engine::{NexSendCore, SenderIdentityProof};
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile, SasVerification};
use crate::net_discovery::{
    bind_mdns_socket, decode_dns_name, default_route_is_local_only,
    enumerate_os_ipv4_broadcast_targets, push_dns_name, push_dns_rr_header, MDNS_MULTICAST_IPV4,
    MDNS_PORT, parse_mdns_nexsend_hints};
use crate::net_transport::{CompletedLanTransfer, OutgoingFileSpec};
use crate::protocol::ReceiverDecisionChoice;
use crate::protocol_adapter::{PeerTransferTarget, ProtocolAdapterContext};
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, TransferContentKind, TransferItemManifest,
    TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind};
use aes::cipher::{block_padding::Pkcs7, BlockModeDecrypt, BlockModeEncrypt, KeyIvInit};
use aes_gcm::aead::{Aead, KeyInit, Payload};
use base64::Engine;
use bytes::{Buf, BytesMut};
use hmac::{Hmac, Mac};
use p256::ecdsa::signature::Signer;
use p256::elliptic_curve::sec1::ToSec1Point;
use rand::{Rng, RngCore};
use sha2_current::{Digest, Sha256, Sha512};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::tcp::{OwnedReadHalf, OwnedWriteHalf};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{mpsc, Semaphore, SemaphorePermit};
use tokio::task::JoinHandle;
use tokio::time::{Instant, MissedTickBehavior};
use zeroize::Zeroizing;

/// Tried first, so that a firewall can be opened for one fixed port.
pub const QUICKSHARE_DEFAULT_PORT: u16 = 53321;

const ENDPOINT_SCHEME: &str = "quickshare://";

/// Both sides send a sign of life this often.
const KEEP_ALIVE_INTERVAL: Duration = Duration::from_secs(10);
/// A connection on which nothing moves for this long is given up.
const SILENCE_LIMIT: Duration = Duration::from_secs(60);

const TICK: Duration = Duration::from_secs(1);
const ANNOUNCE_INTERVAL: Duration = Duration::from_secs(60);
const SEARCH_INTERVAL: Duration = Duration::from_secs(10);
const SEARCH_INTERVAL_BACKGROUND: Duration = Duration::from_secs(30);
/// While somebody holds a phone up to the QR code.
const SEARCH_INTERVAL_QR: Duration = Duration::from_secs(2);
/// A device that has not answered for this long is taken off the list.
pub(crate) const QUICKSHARE_STALE_TIMEOUT_MS: u64 = 75_000;
/// How long a QR code stays valid.
pub(crate) const QR_LIFETIME_MS: u64 = 10 * 60 * 1_000;

const MAX_CONNECTIONS: usize = 16;
const MAX_DIRECT_ANSWERS_PER_SECOND: u32 = 10;
const MAX_CONNECTIONS_PER_ADDRESS: usize = 4;
/// Every share is one connection, so nobody needs more than this in a minute.
const MAX_CONNECTIONS_PER_MINUTE: usize = 12;
/// Offers that wait for the user at the same time.
const MAX_UNDECIDED_OFFERS: usize = 4;

/// A QR code on the screen of this device, and the phones that scanned it.
#[derive(Debug)]
pub(crate) struct QrSession {
    key: QrKey,
    created_ms: u64,
    scanned_by: Mutex<HashSet<String>>,
}

impl QrSession {
    pub fn new(now_ms: u64) -> Self {
        Self { key: QrKey::generate(), created_ms: now_ms, scanned_by: Mutex::default() }
    }

    pub fn url(&self) -> String {
        self.key.url()
    }

    pub fn is_valid(&self, now_ms: u64) -> bool {
        now_ms.saturating_sub(self.created_ms) < QR_LIFETIME_MS
    }

    fn was_scanned_by(&self, endpoint: &str) -> bool {
        self.scanned_by.lock().unwrap_or_else(|e| e.into_inner()).contains(endpoint)
    }

    fn note_scan(&self, endpoint: &str) {
        self.scanned_by.lock().unwrap_or_else(|e| e.into_inner()).insert(endpoint.to_string());
    }
}

/// The address of a Quick Share device as kept in the device list.
pub(crate) fn format_endpoint(address: SocketAddr) -> String {
    format!("{ENDPOINT_SCHEME}{address}")
}

pub(crate) fn parse_endpoint(endpoint: &str) -> Option<SocketAddr> {
    endpoint.trim().strip_prefix(ENDPOINT_SCHEME)?.parse().ok()
}

/// Quick Share gives a device a new random identifier each time, so its name is the only thing
/// that stays the same. It proves nothing, but it makes "block" and "favorite" stick.
fn device_id_for_name(name: &str) -> String {
    let digest = Sha256::digest(format!("quickshare:{name}").as_bytes());
    format!("QS-{}", hex::encode(&digest[..6]))
}

/// A name for the screen: no control characters, not empty, not endless.
fn readable_name(raw: &str) -> String {
    let is_invisible = |c: char| {
        c.is_control() || matches!(c, '\u{200B}'..='\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}')
    };
    let name: String = raw.chars().filter(|c| !is_invisible(*c)).take(64).collect();
    let name = name.trim();
    if name.is_empty() {
        "Quick Share device".to_string()
    } else {
        name.to_string()
    }
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Announces this device, looks for others and takes connections while the setting is on.
pub(crate) fn spawn_service(mut ctx: ProtocolAdapterContext) -> JoinHandle<()> {
    tokio::spawn(async move {
        loop {
            if *ctx.shutdown_rx.borrow() || ctx.shutdown_rx.has_changed().is_err() {
                return;
            }
            ctx.reconfig_rx.borrow_and_update();
            let is_wanted = ctx.core.is_server_running() && is_enabled(&ctx.core);
            if is_wanted {
                match bind_listener(ctx.base_bind_ip).await {
                    Ok(listener) => {
                        Service::new(&ctx.core, listener, ctx.download_dir.clone())
                            .await
                            .run(&mut ctx)
                            .await;
                        ctx.core.remove_peers_by_protocol(PeerProtocolKind::QuickShare);
                        continue;
                    }
                    Err(err) => tracing::warn!(%err, "Quick Share could not open a port"),
                }
            }
            tokio::select! {
                changed = ctx.shutdown_rx.changed() => if changed.is_err() {
                    return;
                },
                changed = ctx.reconfig_rx.changed() => if changed.is_err() {
                    return;
                },
            }
        }
    })
}

fn is_receiving(core: &NexSendCore) -> bool {
    core.is_server_running() && is_enabled(core)
}

fn is_enabled(core: &NexSendCore) -> bool {
    core.current_settings().enable_quickshare_compat
}

async fn bind_listener(ip: IpAddr) -> std::io::Result<TcpListener> {
    if !ip.is_loopback() {
        if let Ok(listener) = TcpListener::bind((ip, QUICKSHARE_DEFAULT_PORT)).await {
            return Ok(listener);
        }
    }
    TcpListener::bind((ip, 0)).await
}

/// Which device entry belongs to a found endpoint.
struct Listed {
    device_id: String,
    endpoint: String,
}

struct Service {
    core: NexSendCore,
    listener: TcpListener,
    port: u16,
    download_dir: PathBuf,
    is_loopback: bool,
    socket: Option<UdpSocket>,
    local_ips: Vec<String>,
    /// Set while others can see this device.
    announcement: Option<(Announcement, String)>,
    announcements_sent: u32,
    last_announced: Option<Instant>,
    last_answered: Option<Instant>,
    /// Answers to single devices since the given moment, counted for one second.
    direct_answers: (Instant, u32),
    searches_sent: u32,
    last_searched: Option<Instant>,
    browser: Browser,
    listed: HashMap<EndpointId, Listed>,
    /// Which address a device ID was first given to on this network.
    owners: HashMap<String, IpAddr>,
    connections: Arc<Semaphore>,
    connections_by_address: Arc<Mutex<HashMap<IpAddr, AddressUse>>>,
    undecided: Arc<Semaphore>,
}

impl Service {
    async fn new(core: &NexSendCore, listener: TcpListener, download_dir: PathBuf) -> Self {
        let address = listener.local_addr().ok();
        let is_loopback = address.is_some_and(|a| a.ip().is_loopback());
        let local_ips = core.local_ips();
        Self {
            core: core.clone(),
            port: address.map_or(0, |a| a.port()),
            listener,
            download_dir,
            is_loopback,
            socket: if is_loopback { None } else { bind_mdns_socket(&local_ips).await },
            local_ips,
            announcement: None,
            announcements_sent: 0,
            last_announced: None,
            last_answered: None,
            direct_answers: (Instant::now(), 0),
            searches_sent: 0,
            last_searched: None,
            browser: Browser::default(),
            listed: HashMap::new(),
            owners: HashMap::new(),
            connections: Arc::new(Semaphore::new(MAX_CONNECTIONS)),
            connections_by_address: Arc::default(),
            undecided: Arc::new(Semaphore::new(MAX_UNDECIDED_OFFERS)),
        }
    }

    /// Runs until the setting or the server is switched off, or the app ends.
    async fn run(&mut self, ctx: &mut ProtocolAdapterContext) {
        let mut attention = self.core.subscribe_attention();
        let mut ticker = tokio::time::interval(TICK);
        ticker.set_missed_tick_behavior(MissedTickBehavior::Delay);
        let mut buf = vec![0u8; 9_000];
        loop {
            tokio::select! {
                changed = ctx.shutdown_rx.changed() => {
                    if changed.is_err() || *ctx.shutdown_rx.borrow() {
                        break;
                    }
                }
                changed = ctx.reconfig_rx.changed() => {
                    if changed.is_err() || !self.core.is_server_running() || !is_enabled(&self.core) {
                        break;
                    }
                    self.follow_network_change().await;
                    self.update_visibility().await;
                    self.last_searched = None;
                }
                // Somebody opened the app or pressed "search".
                _ = attention.changed() => self.last_searched = None,
                changed = ctx.scan_rx.changed() => match changed {
                    Ok(()) => {
                        self.last_searched = None;
                        self.search().await;
                    }
                    Err(_) => break,
                },
                _ = ticker.tick() => self.tick().await,
                accepted = self.listener.accept() => match accepted {
                    Ok((stream, source)) => self.take_connection(stream, source.ip()),
                    Err(err) => {
                        tracing::debug!(%err, "Quick Share connection could not be accepted");
                        tokio::time::sleep(Duration::from_millis(100)).await;
                    }
                },
                received = async {
                    match self.socket.as_ref() {
                        Some(socket) => socket.recv_from(&mut buf).await,
                        None => std::future::pending().await,
                    }
                } => match received {
                    Ok((len, source)) => {
                        // The search for NexSend devices uses the same port, and the system hands
                        // an answer sent to this device alone to only one of the two.
                        if !parse_mdns_nexsend_hints(&buf[..len]).is_empty() {
                            self.core.pass_on_mdns_answer(&buf[..len], source);
                        }
                        if let Some(packet) = Packet::parse(&buf[..len]) {
                            self.handle_packet(&packet, source).await;
                        }
                    }
                    // Windows reports answers to earlier packets here. It must not spin.
                    Err(_) => tokio::time::sleep(Duration::from_millis(50)).await,
                },
            }
        }
        self.stop_announcing().await;
    }

    async fn tick(&mut self) {
        let now_ms = now_unix_ms();
        self.update_visibility().await;
        if let Some(sent) = self.announcement.as_ref().map(|_| self.announcements_sent) {
            // Twice at first, because a packet can get lost, and then only as a reminder.
            let is_due = sent < 2
                || self.last_announced.is_none_or(|at| at.elapsed() >= ANNOUNCE_INTERVAL);
            if is_due {
                self.announce().await;
            }
        }
        for id in self.browser.forget_silent(QUICKSHARE_STALE_TIMEOUT_MS, now_ms) {
            self.unlist(id);
        }
        let questions = self.browser.open_questions(now_ms);
        if !questions.is_empty() && self.may_search() {
            self.send_everywhere(|_| build_query(&questions)).await;
        }
        let interval = if self.core.quickshare_qr().is_some() {
            SEARCH_INTERVAL_QR
        } else if self.searches_sent < 3 {
            TICK
        } else if self.core.is_app_in_background() {
            SEARCH_INTERVAL_BACKGROUND
        } else {
            SEARCH_INTERVAL
        };
        if self.last_searched.is_none_or(|at| at.elapsed() + TICK / 2 >= interval) {
            self.search().await;
        }
    }

    /// A hidden device stays silent, unless the user is showing a code to a phone right now.
    fn may_search(&self) -> bool {
        self.core.is_lan_discovery_enabled()
            && (self.core.effective_visibility(now_unix_ms()) != VisibilityMode::Hidden
                || self.core.quickshare_qr().is_some())
    }

    async fn search(&mut self) {
        self.last_searched = Some(Instant::now());
        if self.may_search() {
            self.searches_sent = self.searches_sent.saturating_add(1);
            self.send_everywhere(|_| browse_query()).await;
        }
    }

    async fn follow_network_change(&mut self) {
        let local_ips = self.core.local_ips();
        if self.is_loopback || local_ips == self.local_ips {
            return;
        }
        self.local_ips = local_ips;
        if let Some(socket) = bind_mdns_socket(&self.local_ips).await {
            self.socket = Some(socket);
        }
        // What was found on the old network is not there anymore.
        self.browser.clear();
        for id in self.listed.keys().copied().collect::<Vec<_>>() {
            self.unlist(id);
        }
        self.owners.clear();
        self.announcements_sent = 0;
        self.searches_sent = 0;
    }

    /// Starts or stops announcing according to the visibility the user chose.
    async fn update_visibility(&mut self) {
        let is_visible = self.core.is_lan_discovery_enabled()
            && self.core.effective_visibility(now_unix_ms()) == VisibilityMode::Everyone;
        let profile = self.core.local_identity().profile;
        let is_current = self
            .announcement
            .as_ref()
            .is_some_and(|(_, name)| is_visible && *name == profile.display_name);
        if is_current || (!is_visible && self.announcement.is_none()) {
            return;
        }
        self.stop_announcing().await;
        if is_visible {
            let info = EndpointInfo {
                kind: DeviceKind::of(profile.form_factor),
                name: Some(profile.display_name.clone()),
                qr_data: None,
            };
            let announcement = Announcement {
                endpoint_id: random_endpoint_id(),
                info: info.encode(),
                port: self.port,
            };
            self.announcement = Some((announcement, profile.display_name));
            self.announcements_sent = 0;
        }
    }

    async fn announce(&mut self) {
        self.announcements_sent = self.announcements_sent.saturating_add(1);
        self.last_announced = Some(Instant::now());
        if let Some((announcement, _)) = &self.announcement {
            self.send_everywhere(|ip| announcement.regular_packet(ip)).await;
        }
    }

    async fn stop_announcing(&mut self) {
        if let Some((announcement, _)) = self.announcement.take() {
            self.send_everywhere(|ip| announcement.goodbye_packet(ip)).await;
        }
    }

    /// Sends a packet to the group on every local network, with the own address on that network.
    async fn send_everywhere(&self, packet_for: impl Fn(Ipv4Addr) -> Vec<u8>) {
        let Some(socket) = &self.socket else {
            return;
        };
        let group = SocketAddr::from((MDNS_MULTICAST_IPV4, MDNS_PORT));
        let networks = enumerate_os_ipv4_broadcast_targets(true);
        for (own_ip, _) in &networks {
            let _ = socket2::SockRef::from(socket).set_multicast_if_v4(own_ip);
            let _ = socket.send_to(&packet_for(*own_ip), group).await;
        }
        if !networks.is_empty() {
            let _ = socket2::SockRef::from(socket).set_multicast_if_v4(&Ipv4Addr::UNSPECIFIED);
        } else if default_route_is_local_only() {
            if let Some(own_ip) = self.local_ips.iter().find_map(|ip| ip.parse().ok()) {
                let _ = socket.send_to(&packet_for(own_ip), group).await;
            }
        }
    }

    async fn handle_packet(&mut self, packet: &Packet, source: SocketAddr) {
        if packet.is_response {
            self.handle_answer(packet, source.ip());
            return;
        }
        let Some((announcement, _)) = &self.announcement else {
            return;
        };
        if !announcement.answers(packet) {
            return;
        }
        let wants_direct_answer =
            source.port() != MDNS_PORT || packet.questions.iter().any(|q| q.wants_unicast);
        // The source of a question can be forged, so an answer must not become a weapon.
        let may_answer_directly = is_local_source(source.ip()) && {
            if self.direct_answers.0.elapsed() >= Duration::from_secs(1) {
                self.direct_answers = (Instant::now(), 0);
            }
            self.direct_answers.1 += 1;
            self.direct_answers.1 <= MAX_DIRECT_ANSWERS_PER_SECOND
        };
        if wants_direct_answer && may_answer_directly {
            if let (Some(socket), Some(own_ip)) = (&self.socket, own_ip_towards(source).await) {
                let answer = if source.port() == MDNS_PORT {
                    announcement.regular_packet(own_ip)
                } else {
                    announcement.direct_answer(own_ip, packet)
                };
                let _ = socket.send_to(&answer, source).await;
            }
        }
        // One answer to the group serves everybody who asked in the last moment.
        if self.last_answered.is_none_or(|at| at.elapsed() >= Duration::from_millis(500)) {
            self.last_answered = Some(Instant::now());
            self.announce().await;
        }
    }

    fn handle_answer(&mut self, packet: &Packet, source: IpAddr) {
        let own_id = self.announcement.as_ref().map(|(a, _)| a.endpoint_id);
        let changes = self.browser.observe(packet, source, own_id, now_unix_ms());
        for id in changes.gone {
            self.unlist(id);
        }
        for found in changes.found {
            // It may have been replaced by an endpoint earlier in this list.
            if self.browser.knows(found.endpoint_id) {
                self.list(found);
            }
        }
    }

    fn list(&mut self, found: FoundEndpoint) {
        // Packets of this device can come back, for example from its previous identifier.
        if self.local_ips.iter().any(|ip| ip.parse() == Ok(found.address.ip()))
            && found.address.port() == self.port
        {
            return;
        }
        let endpoint = format_endpoint(found.address);
        let qr = self.core.quickshare_qr();
        let scanned_name = qr.as_ref().and_then(|qr| found.info.name_after_scanning(&qr.key));
        let has_scanned = scanned_name.is_some();
        // Without a name there is nothing to show: such a phone hides from strangers.
        let Some(name) = scanned_name.or_else(|| found.info.name.clone()) else {
            return;
        };
        if let Some(qr) = qr.filter(|_| has_scanned) {
            qr.note_scan(&endpoint);
        }
        let name = readable_name(&name);
        self.drop_replaced(&found, &name);
        let device_id = self.device_id_for(&found, &name);
        let previous = self
            .listed
            .insert(found.endpoint_id, Listed { device_id: device_id.clone(), endpoint: endpoint.clone() });
        if let Some(previous) = previous.filter(|p| p.device_id != device_id || p.endpoint != endpoint) {
            self.core.notify_peer_lost(&previous.device_id);
        }
        let profile = DeviceProfile {
            device_id,
            display_name: name,
            avatar_icon: "quickshare_compat".to_string(),
            form_factor: found.info.kind.form_factor(),
            platform: if found.info.kind == DeviceKind::Computer {
                DevicePlatform::Windows
            } else {
                DevicePlatform::Android
            },
            public_key_hex: String::new(),
        };
        self.core.notify_compat_peer_discovered(
            profile,
            if has_scanned { DiscoveryMethod::ManualCodeOrQr } else { DiscoveryMethod::Mdns },
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: endpoint,
                rtt_ms: None,
            }],
            PeerProtocolKind::QuickShare,
            Some("Quick Share".to_string()),
            now_unix_ms(),
        );
    }

    /// A phone uses a new identifier each time Quick Share is opened, without always taking back
    /// the previous one. The same name at the same address is the same phone.
    fn drop_replaced(&mut self, found: &FoundEndpoint, name: &str) {
        let device_id = device_id_for_name(name);
        let replaced: Vec<EndpointId> = self
            .listed
            .iter()
            .filter(|(id, listed)| {
                **id != found.endpoint_id
                    && listed.device_id.starts_with(&device_id)
                    && parse_endpoint(&listed.endpoint).map(|a| a.ip()) == Some(found.address.ip())
            })
            .map(|(id, _)| *id)
            .collect();
        for id in replaced {
            self.browser.forget(id);
            self.unlist(id);
        }
    }

    /// Two devices with the same name must stay two entries, or files could go to the wrong one.
    /// An ID also stays with its device after it left: the user may still have it selected.
    fn device_id_for(&mut self, found: &FoundEndpoint, name: &str) -> String {
        let id = device_id_for_name(name);
        let address = found.address.ip();
        let is_free = match self.owners.get(&id) {
            Some(owner) => *owner == address,
            None => self.owners.len() < MAX_KNOWN_INSTANCES,
        };
        if is_free {
            self.owners.insert(id.clone(), address);
            id
        } else {
            format!("{id}-{}", String::from_utf8_lossy(&found.endpoint_id))
        }
    }

    fn unlist(&mut self, id: EndpointId) {
        if let Some(listed) = self.listed.remove(&id) {
            self.core.notify_peer_lost(&listed.device_id);
        }
    }

    fn take_connection(&self, stream: tokio::net::TcpStream, source: IpAddr) {
        // Somebody who still remembers the address must not get through while hidden.
        if self.announcement.is_none() {
            return;
        }
        let Ok(permit) = self.connections.clone().try_acquire_owned() else {
            return;
        };
        let Some(slot) = AddressSlot::take(&self.connections_by_address, source) else {
            return;
        };
        let core = self.core.clone();
        let save_dir = self.save_dir();
        let undecided = self.undecided.clone();
        tokio::spawn(async move {
            serve(&core, stream, &save_dir, &undecided).await;
            drop((permit, slot));
        });
    }

    fn save_dir(&self) -> PathBuf {
        let settings = self.core.current_settings();
        let chosen = settings.save_rules.default_download_dir.trim();
        if chosen.is_empty() || chosen == "Downloads/NexSend" {
            self.download_dir.clone()
        } else {
            PathBuf::from(chosen)
        }
    }
}

/// Counts the open connections of one address, so that one device cannot use up all of them.
/// What one address does with the connections it may have.
#[derive(Default)]
struct AddressUse {
    open: usize,
    /// When its connections of the last minute began.
    recent: Vec<Instant>,
}

struct AddressSlot {
    counts: Arc<Mutex<HashMap<IpAddr, AddressUse>>>,
    address: IpAddr,
}

impl AddressSlot {
    fn take(counts: &Arc<Mutex<HashMap<IpAddr, AddressUse>>>, address: IpAddr) -> Option<Self> {
        let mut guard = counts.lock().unwrap_or_else(|e| e.into_inner());
        guard.retain(|_, used| {
            used.recent.retain(|began| began.elapsed() < Duration::from_secs(60));
            used.open > 0 || !used.recent.is_empty()
        });
        let used = guard.entry(address).or_default();
        if used.open >= MAX_CONNECTIONS_PER_ADDRESS || used.recent.len() >= MAX_CONNECTIONS_PER_MINUTE {
            return None;
        }
        used.open += 1;
        used.recent.push(Instant::now());
        Some(Self { counts: counts.clone(), address })
    }
}

impl Drop for AddressSlot {
    fn drop(&mut self) {
        let mut guard = self.counts.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(used) = guard.get_mut(&self.address) {
            used.open = used.open.saturating_sub(1);
        }
    }
}

/// Others still get the answer that goes to the whole network.
fn is_local_source(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(ip) => ip.is_private() || ip.is_link_local() || ip.is_loopback(),
        IpAddr::V6(_) => false,
    }
}

/// The address of this device on the network that leads to `other`.
async fn own_ip_towards(other: SocketAddr) -> Option<Ipv4Addr> {
    // Connecting a datagram socket sends nothing, it only makes the system pick a route.
    let socket = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).await.ok()?;
    socket.connect(other).await.ok()?;
    match socket.local_addr().ok()?.ip() {
        IpAddr::V4(ip) if !ip.is_unspecified() => Some(ip),
        _ => None,
    }
}

// ============================================================================
// Messages of the protocol
// ============================================================================

/// Decoding stops with this error at the first malformed byte.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Malformed;

type Decoded<T> = Result<T, Malformed>;

/// Appends fields to a message.
#[derive(Debug, Default)]
struct Writer {
    buf: Vec<u8>,
}

impl Writer {
    fn new() -> Self {
        Self::default()
    }

    fn varint(&mut self, mut value: u64) {
        while value >= 0x80 {
            self.buf.push((value as u8) | 0x80);
            value >>= 7;
        }
        self.buf.push(value as u8);
    }

    /// Any integer, enum or bool field. Negative numbers are sign-extended to 64 bits.
    fn int(mut self, field: u32, value: i64) -> Self {
        self.varint(u64::from(field) << 3);
        self.varint(value as u64);
        self
    }

    fn bytes(mut self, field: u32, value: &[u8]) -> Self {
        self.varint((u64::from(field) << 3) | 2);
        self.varint(value.len() as u64);
        self.buf.extend_from_slice(value);
        self
    }

    fn string(self, field: u32, value: &str) -> Self {
        self.bytes(field, value.as_bytes())
    }

    fn finish(self) -> Vec<u8> {
        self.buf
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Value<'a> {
    Int(u64),
    Bytes(&'a [u8]),
}

impl<'a> Value<'a> {
    fn int(self) -> Decoded<i64> {
        match self {
            Value::Int(v) => Ok(v as i64),
            Value::Bytes(_) => Err(Malformed),
        }
    }

    /// An `int32` or enum field. Like the reference implementation, keeps the low 32 bits.
    fn int32(self) -> Decoded<i32> {
        Ok(self.int()? as i32)
    }

    fn bytes(self) -> Decoded<&'a [u8]> {
        match self {
            Value::Bytes(v) => Ok(v),
            Value::Int(_) => Err(Malformed),
        }
    }

    fn string(self) -> Decoded<String> {
        Ok(String::from_utf8_lossy(self.bytes()?).into_owned())
    }
}

/// Walks over the fields of a message.
struct Reader<'a> {
    rest: &'a [u8],
}

impl<'a> Reader<'a> {
    fn new(message: &'a [u8]) -> Self {
        Self { rest: message }
    }

    fn varint(&mut self) -> Decoded<u64> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let (&byte, rest) = self.rest.split_first().ok_or(Malformed)?;
            self.rest = rest;
            value |= u64::from(byte & 0x7F) << shift;
            if byte & 0x80 == 0 {
                return Ok(value);
            }
        }
        Err(Malformed)
    }

    fn take(&mut self, len: usize) -> Decoded<&'a [u8]> {
        if len > self.rest.len() {
            return Err(Malformed);
        }
        let (head, rest) = self.rest.split_at(len);
        self.rest = rest;
        Ok(head)
    }

    /// The next field, or `None` at the end of the message.
    fn next(&mut self) -> Decoded<Option<(u32, Value<'a>)>> {
        if self.rest.is_empty() {
            return Ok(None);
        }
        let key = self.varint()?;
        let field = u32::try_from(key >> 3).map_err(|_| Malformed)?;
        if field == 0 {
            return Err(Malformed);
        }
        let value = match key & 7 {
            0 => Value::Int(self.varint()?),
            1 => Value::Bytes(self.take(8)?),
            2 => {
                let len = usize::try_from(self.varint()?).map_err(|_| Malformed)?;
                Value::Bytes(self.take(len)?)
            }
            5 => Value::Bytes(self.take(4)?),
            _ => return Err(Malformed),
        };
        Ok(Some((field, value)))
    }
}

fn for_each_field<'a>(
    message: &'a [u8],
    mut visit: impl FnMut(u32, Value<'a>) -> Decoded<()>,
) -> Decoded<()> {
    let mut reader = Reader::new(message);
    while let Some((field, value)) = reader.next()? {
        visit(field, value)?;
    }
    Ok(())
}

// ---------------------------------------------------------------------------------------------
// UKEY2 handshake
// ---------------------------------------------------------------------------------------------

mod ukey2_type {
    pub const ALERT: i32 = 1;
    pub const CLIENT_INIT: i32 = 2;
    pub const SERVER_INIT: i32 = 3;
    pub const CLIENT_FINISH: i32 = 4;
}

/// `P256_SHA512`, the only handshake cipher in use.
const HANDSHAKE_CIPHER_P256_SHA512: i32 = 100;

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct Ukey2Message {
    kind: i32,
    data: Vec<u8>,
}

impl Ukey2Message {
    fn encode(&self) -> Vec<u8> {
        Writer::new().int(1, self.kind.into()).bytes(2, &self.data).finish()
    }

    fn decode(raw: &[u8]) -> Decoded<Self> {
        let mut out = Self::default();
        for_each_field(raw, |field, value| {
            match field {
                1 => out.kind = value.int32()?,
                2 => out.data = value.bytes()?.to_vec(),
                _ => {}
            }
            Ok(())
        })?;
        Ok(out)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct ClientInit {
    version: i32,
    random: Vec<u8>,
    /// `(cipher, commitment)`
    commitments: Vec<(i32, Vec<u8>)>,
    next_protocol: String,
}

impl ClientInit {
    fn encode(&self) -> Vec<u8> {
        let mut w = Writer::new().int(1, self.version.into()).bytes(2, &self.random);
        for (cipher, commitment) in &self.commitments {
            let inner = Writer::new().int(1, (*cipher).into()).bytes(2, commitment).finish();
            w = w.bytes(3, &inner);
        }
        w.string(4, &self.next_protocol).finish()
    }

    fn decode(raw: &[u8]) -> Decoded<Self> {
        let mut out = Self::default();
        for_each_field(raw, |field, value| {
            match field {
                1 => out.version = value.int32()?,
                2 => out.random = value.bytes()?.to_vec(),
                3 => {
                    let mut cipher = 0;
                    let mut commitment = Vec::new();
                    for_each_field(value.bytes()?, |field, value| {
                        match field {
                            1 => cipher = value.int32()?,
                            2 => commitment = value.bytes()?.to_vec(),
                            _ => {}
                        }
                        Ok(())
                    })?;
                    out.commitments.push((cipher, commitment));
                }
                4 => out.next_protocol = value.string()?,
                _ => {}
            }
            Ok(())
        })?;
        Ok(out)
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct ServerInit {
    version: i32,
    random: Vec<u8>,
    cipher: i32,
    public_key: Vec<u8>,
}

impl ServerInit {
    fn encode(&self) -> Vec<u8> {
        Writer::new()
            .int(1, self.version.into())
            .bytes(2, &self.random)
            .int(3, self.cipher.into())
            .bytes(4, &self.public_key)
            .finish()
    }

    fn decode(raw: &[u8]) -> Decoded<Self> {
        let mut out = Self::default();
        for_each_field(raw, |field, value| {
            match field {
                1 => out.version = value.int32()?,
                2 => out.random = value.bytes()?.to_vec(),
                3 => out.cipher = value.int32()?,
                4 => out.public_key = value.bytes()?.to_vec(),
                _ => {}
            }
            Ok(())
        })?;
        Ok(out)
    }
}

fn encode_client_finished(public_key: &[u8]) -> Vec<u8> {
    Writer::new().bytes(1, public_key).finish()
}

fn decode_client_finished(raw: &[u8]) -> Decoded<Vec<u8>> {
    let mut key = Vec::new();
    for_each_field(raw, |field, value| {
        if field == 1 {
            key = value.bytes()?.to_vec();
        }
        Ok(())
    })?;
    Ok(key)
}

fn encode_ukey2_alert(code: i32) -> Vec<u8> {
    Writer::new().int(1, code.into()).finish()
}

/// `GenericPublicKey` holding a P-256 point.
fn encode_p256_public_key(x: &[u8], y: &[u8]) -> Vec<u8> {
    let point = Writer::new().bytes(1, x).bytes(2, y).finish();
    Writer::new().int(1, 1).bytes(2, &point).finish()
}

/// The coordinates as sent, which may carry a sign byte or lack leading zeros.
fn decode_p256_public_key(raw: &[u8]) -> Decoded<(Vec<u8>, Vec<u8>)> {
    let mut kind = 0;
    let mut point = None;
    for_each_field(raw, |field, value| {
        match field {
            1 => kind = value.int32()?,
            2 => {
                let mut x = Vec::new();
                let mut y = Vec::new();
                for_each_field(value.bytes()?, |field, value| {
                    match field {
                        1 => x = value.bytes()?.to_vec(),
                        2 => y = value.bytes()?.to_vec(),
                        _ => {}
                    }
                    Ok(())
                })?;
                point = Some((x, y));
            }
            _ => {}
        }
        Ok(())
    })?;
    if kind != 1 {
        return Err(Malformed);
    }
    point.ok_or(Malformed)
}

// ---------------------------------------------------------------------------------------------
// Encrypted envelope
// ---------------------------------------------------------------------------------------------

/// `SecureMessage`: the signed part and its signature.
fn encode_secure_message(header_and_body: &[u8], signature: &[u8]) -> Vec<u8> {
    Writer::new().bytes(1, header_and_body).bytes(2, signature).finish()
}

/// Returns `(header_and_body, signature)`.
fn decode_secure_message(raw: &[u8]) -> Decoded<(&[u8], &[u8])> {
    let mut signed = None;
    let mut signature = None;
    for_each_field(raw, |field, value| {
        match field {
            1 => signed = Some(value.bytes()?),
            2 => signature = Some(value.bytes()?),
            _ => {}
        }
        Ok(())
    })?;
    Ok((signed.ok_or(Malformed)?, signature.ok_or(Malformed)?))
}

const SIG_HMAC_SHA256: i32 = 1;
const ENC_AES_256_CBC: i32 = 2;

fn encode_header_and_body(iv: &[u8], ciphertext: &[u8]) -> Vec<u8> {
    // `GcmMetadata`: a device-to-device message, version 1.
    let metadata = Writer::new().int(1, 13).int(2, 1).finish();
    let header = Writer::new()
        .int(1, SIG_HMAC_SHA256.into())
        .int(2, ENC_AES_256_CBC.into())
        .bytes(5, iv)
        .bytes(6, &metadata)
        .finish();
    Writer::new().bytes(1, &header).bytes(2, ciphertext).finish()
}

/// Returns `(iv, ciphertext)` after checking that the expected algorithms are used.
fn decode_header_and_body(raw: &[u8]) -> Decoded<(&[u8], &[u8])> {
    let mut header = None;
    let mut body = None;
    for_each_field(raw, |field, value| {
        match field {
            1 => header = Some(value.bytes()?),
            2 => body = Some(value.bytes()?),
            _ => {}
        }
        Ok(())
    })?;
    let mut signature_scheme = 0;
    let mut encryption_scheme = 0;
    let mut iv = None;
    for_each_field(header.ok_or(Malformed)?, |field, value| {
        match field {
            1 => signature_scheme = value.int32()?,
            2 => encryption_scheme = value.int32()?,
            5 => iv = Some(value.bytes()?),
            _ => {}
        }
        Ok(())
    })?;
    if signature_scheme != SIG_HMAC_SHA256 || encryption_scheme != ENC_AES_256_CBC {
        return Err(Malformed);
    }
    Ok((iv.ok_or(Malformed)?, body.ok_or(Malformed)?))
}

fn encode_d2d_message(sequence_number: i32, message: &[u8]) -> Vec<u8> {
    Writer::new().bytes(1, message).int(2, sequence_number.into()).finish()
}

/// Returns `(sequence_number, message)`.
fn decode_d2d_message(raw: &[u8]) -> Decoded<(i32, &[u8])> {
    let mut message = None;
    let mut sequence_number = 0;
    for_each_field(raw, |field, value| {
        match field {
            1 => message = Some(value.bytes()?),
            2 => sequence_number = value.int32()?,
            _ => {}
        }
        Ok(())
    })?;
    Ok((sequence_number, message.ok_or(Malformed)?))
}

// ---------------------------------------------------------------------------------------------
// Connection layer ("offline frames")
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum PayloadKind {
    Bytes,
    File,
    Other,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct PayloadChunk {
    id: i64,
    kind: PayloadKind,
    total_size: i64,
    offset: i64,
    is_last: bool,
    body: Vec<u8>,
    /// Name and folder of a file, only written when sending.
    file_name: String,
    parent_folder: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum OfflineFrame {
    ConnectionRequest {
        endpoint_id: String,
        endpoint_name: String,
        endpoint_info: Vec<u8>,
    },
    ConnectionResponse {
        accepted: bool,
        /// Operating system number of the sending device.
        os: i32,
    },
    Payload(PayloadChunk),
    /// The other side gave up on one payload.
    PayloadStopped { id: i64, is_error: bool },
    KeepAlive { ack: bool },
    Disconnection,
    /// A frame NexSend has no use for, such as an offer to switch to another radio.
    Other,
}

const MEDIUM_WIFI_LAN: i64 = 5;
const FLAG_LAST_CHUNK: i32 = 1;

impl OfflineFrame {
    fn encode(&self) -> Vec<u8> {
        let v1 = match self {
            Self::ConnectionRequest { endpoint_id, endpoint_name, endpoint_info } => {
                let request = Writer::new()
                    .string(1, endpoint_id)
                    .string(2, endpoint_name)
                    .int(5, MEDIUM_WIFI_LAN)
                    .bytes(6, endpoint_info)
                    .finish();
                Writer::new().int(1, 1).bytes(2, &request)
            }
            Self::ConnectionResponse { accepted, os } => {
                let os_info = Writer::new().int(1, (*os).into()).finish();
                let response = Writer::new()
                    .int(1, 0)
                    .int(3, if *accepted { 1 } else { 2 })
                    .bytes(4, &os_info)
                    .finish();
                Writer::new().int(1, 2).bytes(3, &response)
            }
            Self::Payload(chunk) => {
                let mut header = Writer::new()
                    .int(1, chunk.id)
                    .int(
                        2,
                        match chunk.kind {
                            PayloadKind::Bytes => 1,
                            PayloadKind::File => 2,
                            PayloadKind::Other => 0,
                        },
                    )
                    .int(3, chunk.total_size)
                    .int(4, 0);
                // Quick Share for Windows saves the file under this name, or else under its number.
                if !chunk.file_name.is_empty() {
                    header = header.string(5, &chunk.file_name);
                }
                if !chunk.parent_folder.is_empty() {
                    header = header.string(6, &chunk.parent_folder);
                }
                // The other side checks that flags and offset are present, even when zero.
                let mut data = Writer::new()
                    .int(1, if chunk.is_last { FLAG_LAST_CHUNK.into() } else { 0 })
                    .int(2, chunk.offset);
                if !chunk.body.is_empty() {
                    data = data.bytes(3, &chunk.body);
                }
                let transfer = Writer::new()
                    .int(1, 1)
                    .bytes(2, &header.finish())
                    .bytes(3, &data.finish())
                    .finish();
                Writer::new().int(1, 3).bytes(4, &transfer)
            }
            Self::PayloadStopped { id, is_error } => {
                let header = Writer::new().int(1, *id).int(2, 2).finish();
                let event = if *is_error { 1 } else { 2 };
                let control = Writer::new().int(1, event).int(2, 0).finish();
                let transfer = Writer::new()
                    .int(1, 2)
                    .bytes(2, &header)
                    .bytes(4, &control)
                    .finish();
                Writer::new().int(1, 3).bytes(4, &transfer)
            }
            Self::KeepAlive { ack } => {
                let keep_alive = Writer::new().int(1, i64::from(*ack)).finish();
                Writer::new().int(1, 5).bytes(6, &keep_alive)
            }
            Self::Disconnection => Writer::new().int(1, 6).bytes(7, &[]),
            Self::Other => Writer::new().int(1, 0),
        };
        Writer::new().int(1, 1).bytes(2, &v1.finish()).finish()
    }

    fn decode(raw: &[u8]) -> Decoded<Self> {
        let mut v1: &[u8] = &[];
        for_each_field(raw, |field, value| {
            if field == 2 {
                v1 = value.bytes()?;
            }
            Ok(())
        })?;
        let mut kind = 0;
        let mut bodies: [Option<&[u8]>; 8] = [None; 8];
        for_each_field(v1, |field, value| {
            match field {
                1 => kind = value.int32()?,
                2..=7 => bodies[field as usize] = Some(value.bytes()?),
                _ => {}
            }
            Ok(())
        })?;
        match kind {
            1 => Self::decode_connection_request(bodies[2].ok_or(Malformed)?),
            2 => Self::decode_connection_response(bodies[3].ok_or(Malformed)?),
            3 => Self::decode_payload(bodies[4].ok_or(Malformed)?),
            5 => {
                let mut ack = false;
                for_each_field(bodies[6].unwrap_or_default(), |field, value| {
                    if field == 1 {
                        ack = value.int()? != 0;
                    }
                    Ok(())
                })?;
                Ok(Self::KeepAlive { ack })
            }
            6 => Ok(Self::Disconnection),
            _ => Ok(Self::Other),
        }
    }

    fn decode_connection_request(raw: &[u8]) -> Decoded<Self> {
        let mut endpoint_id = String::new();
        let mut endpoint_name = String::new();
        let mut endpoint_info = Vec::new();
        for_each_field(raw, |field, value| {
            match field {
                1 => endpoint_id = value.string()?,
                2 => endpoint_name = value.string()?,
                6 => endpoint_info = value.bytes()?.to_vec(),
                _ => {}
            }
            Ok(())
        })?;
        Ok(Self::ConnectionRequest { endpoint_id, endpoint_name, endpoint_info })
    }

    fn decode_connection_response(raw: &[u8]) -> Decoded<Self> {
        let mut status = 0;
        let mut response = None;
        let mut os = 0;
        for_each_field(raw, |field, value| {
            match field {
                1 => status = value.int32()?,
                3 => response = Some(value.int32()?),
                4 => for_each_field(value.bytes()?, |field, value| {
                    if field == 1 {
                        os = value.int32()?;
                    }
                    Ok(())
                })?,
                _ => {}
            }
            Ok(())
        })?;
        // Older versions only send the status number, where zero means success.
        let accepted = response.map_or(status == 0, |answer| answer == 1);
        Ok(Self::ConnectionResponse { accepted, os })
    }

    fn decode_payload(raw: &[u8]) -> Decoded<Self> {
        let mut packet_kind = 0;
        let mut header: &[u8] = &[];
        let mut chunk: &[u8] = &[];
        let mut control: &[u8] = &[];
        for_each_field(raw, |field, value| {
            match field {
                1 => packet_kind = value.int32()?,
                2 => header = value.bytes()?,
                3 => chunk = value.bytes()?,
                4 => control = value.bytes()?,
                _ => {}
            }
            Ok(())
        })?;
        let mut out = PayloadChunk {
            id: 0,
            kind: PayloadKind::Other,
            total_size: 0,
            offset: 0,
            is_last: false,
            body: Vec::new(),
            file_name: String::new(),
            parent_folder: String::new(),
        };
        for_each_field(header, |field, value| {
            match field {
                1 => out.id = value.int()?,
                2 => {
                    out.kind = match value.int32()? {
                        1 => PayloadKind::Bytes,
                        2 => PayloadKind::File,
                        _ => PayloadKind::Other,
                    }
                }
                3 => out.total_size = value.int()?,
                _ => {}
            }
            Ok(())
        })?;
        match packet_kind {
            1 => {
                for_each_field(chunk, |field, value| {
                    match field {
                        1 => out.is_last = value.int32()? & FLAG_LAST_CHUNK != 0,
                        2 => out.offset = value.int()?,
                        3 => out.body = value.bytes()?.to_vec(),
                        _ => {}
                    }
                    Ok(())
                })?;
                Ok(Self::Payload(out))
            }
            2 => {
                let mut event = 0;
                for_each_field(control, |field, value| {
                    if field == 1 {
                        event = value.int32()?;
                    }
                    Ok(())
                })?;
                // 1 = error, 2 = cancelled, 3 = received.
                if event == 1 || event == 2 {
                    Ok(Self::PayloadStopped { id: out.id, is_error: event == 1 })
                } else {
                    Ok(Self::Other)
                }
            }
            _ => Ok(Self::Other),
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Sharing layer
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct SharedFile {
    name: String,
    /// 0 unknown, 1 image, 2 video, 3 Android app, 4 audio, 5 document, 6 contact card.
    kind: i32,
    payload_id: i64,
    size: i64,
    mime_type: String,
    parent_folder: String,
    /// Tells the items of one offer apart. Quick Share for Windows cannot match a payload to its
    /// item without it, and then gives up although everything arrived.
    id: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct SharedText {
    title: String,
    /// 1 text, 2 link, 3 address, 4 phone number.
    kind: i32,
    payload_id: i64,
    size: i64,
    id: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
struct Introduction {
    files: Vec<SharedFile>,
    texts: Vec<SharedText>,
    /// Wi-Fi passwords and other things NexSend cannot take.
    unsupported_items: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ShareAnswer {
    Accept,
    Reject,
    NotEnoughSpace,
    UnsupportedType,
    TimedOut,
    Unknown,
}

impl ShareAnswer {
    fn number(self) -> i64 {
        match self {
            Self::Unknown => 0,
            Self::Accept => 1,
            Self::Reject => 2,
            Self::NotEnoughSpace => 3,
            Self::UnsupportedType => 4,
            Self::TimedOut => 5,
        }
    }

    fn from_number(number: i32) -> Self {
        match number {
            1 => Self::Accept,
            2 => Self::Reject,
            3 => Self::NotEnoughSpace,
            4 => Self::UnsupportedType,
            5 => Self::TimedOut,
            _ => Self::Unknown,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum ShareFrame {
    Introduction(Introduction),
    Response(ShareAnswer),
    PairedKeyEncryption {
        secret_id_hash: Vec<u8>,
        signed_data: Vec<u8>,
        /// Proves that this device showed the QR code the other one scanned.
        qr_signature: Option<Vec<u8>>,
    },
    /// NexSend has no Google account to compare, so it always answers "unable".
    PairedKeyResult,
    Cancel,
    Other,
}

const PAIRED_KEY_UNABLE: i64 = 3;

impl ShareFrame {
    fn encode(&self) -> Vec<u8> {
        let v1 = match self {
            Self::Introduction(intro) => {
                let mut w = Writer::new();
                for file in &intro.files {
                    let mut item = Writer::new()
                        .string(1, &file.name)
                        .int(2, file.kind.into())
                        .int(3, file.payload_id)
                        .int(4, file.size)
                        .string(5, &file.mime_type)
                        .int(6, file.id);
                    if !file.parent_folder.is_empty() {
                        item = item.string(7, &file.parent_folder);
                    }
                    w = w.bytes(1, &item.finish());
                }
                for text in &intro.texts {
                    let item = Writer::new()
                        .string(2, &text.title)
                        .int(3, text.kind.into())
                        .int(4, text.payload_id)
                        .int(5, text.size)
                        .int(6, text.id)
                        .finish();
                    w = w.bytes(2, &item);
                }
                Writer::new().int(1, 1).bytes(2, &w.finish())
            }
            Self::Response(answer) => {
                let response = Writer::new().int(1, answer.number()).finish();
                Writer::new().int(1, 2).bytes(3, &response)
            }
            Self::PairedKeyEncryption { secret_id_hash, signed_data, qr_signature } => {
                let mut w = Writer::new().bytes(1, signed_data).bytes(2, secret_id_hash);
                if let Some(signature) = qr_signature {
                    w = w.bytes(4, signature);
                }
                Writer::new().int(1, 3).bytes(4, &w.finish())
            }
            Self::PairedKeyResult => {
                let result = Writer::new().int(1, PAIRED_KEY_UNABLE).finish();
                Writer::new().int(1, 4).bytes(5, &result)
            }
            Self::Cancel => Writer::new().int(1, 6),
            Self::Other => Writer::new().int(1, 0),
        };
        Writer::new().int(1, 1).bytes(2, &v1.finish()).finish()
    }

    fn decode(raw: &[u8]) -> Decoded<Self> {
        let mut v1: &[u8] = &[];
        for_each_field(raw, |field, value| {
            if field == 2 {
                v1 = value.bytes()?;
            }
            Ok(())
        })?;
        let mut kind = 0;
        let mut bodies: [Option<&[u8]>; 6] = [None; 6];
        for_each_field(v1, |field, value| {
            match field {
                1 => kind = value.int32()?,
                2..=5 => bodies[field as usize] = Some(value.bytes()?),
                _ => {}
            }
            Ok(())
        })?;
        match kind {
            1 => decode_introduction(bodies[2].ok_or(Malformed)?).map(Self::Introduction),
            2 => {
                let mut answer = ShareAnswer::Unknown;
                for_each_field(bodies[3].unwrap_or_default(), |field, value| {
                    if field == 1 {
                        answer = ShareAnswer::from_number(value.int32()?);
                    }
                    Ok(())
                })?;
                Ok(Self::Response(answer))
            }
            3 => {
                let mut secret_id_hash = Vec::new();
                let mut signed_data = Vec::new();
                let mut qr_signature = None;
                for_each_field(bodies[4].unwrap_or_default(), |field, value| {
                    match field {
                        1 => signed_data = value.bytes()?.to_vec(),
                        2 => secret_id_hash = value.bytes()?.to_vec(),
                        4 => qr_signature = Some(value.bytes()?.to_vec()),
                        _ => {}
                    }
                    Ok(())
                })?;
                Ok(Self::PairedKeyEncryption { secret_id_hash, signed_data, qr_signature })
            }
            4 => Ok(Self::PairedKeyResult),
            6 => Ok(Self::Cancel),
            _ => Ok(Self::Other),
        }
    }
}

/// A list of tiny entries takes far more memory than the message it comes in.
fn check_item_count(introduction: &Introduction) -> Decoded<()> {
    if introduction.files.len() + introduction.texts.len() > MAX_ITEMS {
        return Err(Malformed);
    }
    Ok(())
}

fn decode_introduction(raw: &[u8]) -> Decoded<Introduction> {
    let mut out = Introduction::default();
    for_each_field(raw, |field, value| {
        match field {
            1 => {
                let mut file = SharedFile::default();
                for_each_field(value.bytes()?, |field, value| {
                    match field {
                        1 => file.name = value.string()?,
                        2 => file.kind = value.int32()?,
                        3 => file.payload_id = value.int()?,
                        4 => file.size = value.int()?,
                        5 => file.mime_type = value.string()?,
                        6 => file.id = value.int()?,
                        7 => file.parent_folder = value.string()?,
                        _ => {}
                    }
                    Ok(())
                })?;
                out.files.push(file);
                check_item_count(&out)?;
            }
            2 => {
                let mut text = SharedText::default();
                for_each_field(value.bytes()?, |field, value| {
                    match field {
                        2 => text.title = value.string()?,
                        3 => text.kind = value.int32()?,
                        4 => text.payload_id = value.int()?,
                        5 => text.size = value.int()?,
                        6 => text.id = value.int()?,
                        _ => {}
                    }
                    Ok(())
                })?;
                out.texts.push(text);
                check_item_count(&out)?;
            }
            4 | 7 => out.unsupported_items += 1,
            _ => {}
        }
        Ok(())
    })?;
    Ok(out)
}

// ============================================================================
// Keys and encryption
// ============================================================================

/// The only follow-up protocol in use, named in the first handshake message.
const NEXT_PROTOCOL: &str = "AES_256_CBC-HMAC_SHA256";

const BASE64: base64::engine::GeneralPurpose = base64::engine::general_purpose::URL_SAFE_NO_PAD;

/// Something on the other side does not follow the protocol or was tampered with.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct CryptoFailure;

type Key = Zeroizing<[u8; 32]>;

fn random_bytes<const N: usize>() -> [u8; N] {
    let mut out = [0u8; N];
    rand::rngs::OsRng.fill_bytes(&mut out);
    out
}

fn sha512(data: &[u8]) -> Vec<u8> {
    Sha512::digest(data).to_vec()
}

fn hkdf<const N: usize>(input: &[u8], salt: &[u8], info: &[u8]) -> Zeroizing<[u8; N]> {
    let mut out = Zeroizing::new([0u8; N]);
    hkdf::Hkdf::<Sha256>::new(Some(salt), input)
        .expand(info, out.as_mut_slice())
        .expect("every key here is far shorter than the HKDF limit");
    out
}

fn random_secret_key() -> p256::SecretKey {
    loop {
        // All but about one in 2^32 values are valid keys.
        let bytes = Zeroizing::new(random_bytes::<32>());
        if let Ok(key) = p256::SecretKey::from_slice(bytes.as_slice()) {
            return key;
        }
    }
}

/// Writes a coordinate as a signed number, the way the other implementations do.
fn signed_coordinate(coordinate: &[u8]) -> Vec<u8> {
    let start = coordinate.iter().position(|b| *b != 0).unwrap_or(coordinate.len());
    let digits = &coordinate[start..];
    let mut out = Vec::with_capacity(33);
    if digits.first().is_none_or(|b| b & 0x80 != 0) {
        out.push(0);
    }
    out.extend_from_slice(digits);
    out
}

/// Brings a received coordinate to 32 bytes: it may have a sign byte or lack leading zeros.
fn fixed_coordinate(raw: &[u8]) -> Result<[u8; 32], CryptoFailure> {
    let start = raw.iter().position(|b| *b != 0).unwrap_or(raw.len());
    let digits = &raw[start..];
    if digits.len() > 32 {
        return Err(CryptoFailure);
    }
    let mut out = [0u8; 32];
    out[32 - digits.len()..].copy_from_slice(digits);
    Ok(out)
}

/// One side's key pair for a single connection.
struct HandshakeKey {
    secret: p256::SecretKey,
}

impl HandshakeKey {
    fn generate() -> Self {
        Self { secret: random_secret_key() }
    }

    /// The public half as it goes into a handshake message.
    fn public_key_message(&self) -> Vec<u8> {
        let point = self.secret.public_key().to_sec1_point(false);
        let point = point.as_bytes();
        encode_p256_public_key(
            &signed_coordinate(&point[1..33]),
            &signed_coordinate(&point[33..65]),
        )
    }

    /// Combines this key with the other side's public key.
    fn agree(
        &self,
        other_public_key: &[u8],
        client_init: &[u8],
        server_init: &[u8],
    ) -> Result<SharedKeys, CryptoFailure> {
        let (x, y) = decode_p256_public_key(other_public_key).map_err(|_| CryptoFailure)?;
        let mut encoded = [0u8; 65];
        encoded[0] = 4;
        encoded[1..33].copy_from_slice(&fixed_coordinate(&x)?);
        encoded[33..].copy_from_slice(&fixed_coordinate(&y)?);
        // Refuses points that are not on the curve.
        let other = p256::PublicKey::from_sec1_bytes(&encoded).map_err(|_| CryptoFailure)?;
        let shared = self.secret.diffie_hellman(&other);
        let secret = Zeroizing::new(<[u8; 32]>::from(Sha256::digest(shared.raw_secret_bytes())));
        let transcript = [client_init, server_init].concat();
        Ok(SharedKeys {
            auth_string: *hkdf(secret.as_slice(), b"UKEY2 v1 auth", &transcript),
            next_secret: hkdf(secret.as_slice(), b"UKEY2 v1 next", &transcript),
        })
    }
}

/// What both devices know after the handshake.
struct SharedKeys {
    /// Differs between the two sides if somebody sits in the middle.
    auth_string: [u8; 32],
    next_secret: Key,
}

impl SharedKeys {
    /// The four digits both screens show.
    fn pin(&self) -> String {
        pin_of(&self.auth_string)
    }

    /// The keys for sending and receiving, in this order.
    fn channel(&self, is_client: bool) -> (Sealer, Opener) {
        let d2d_salt = Sha256::digest(b"D2D");
        let client: Key = hkdf(self.next_secret.as_slice(), &d2d_salt, b"client");
        let server: Key = hkdf(self.next_secret.as_slice(), &d2d_salt, b"server");
        let (own, other) = if is_client { (client, server) } else { (server, client) };
        let message_salt = Sha256::digest(b"SecureMessage");
        let encryption = |key: &Key| -> Key { hkdf(key.as_slice(), &message_salt, b"ENC:2") };
        let signing = |key: &Key| -> Key { hkdf(key.as_slice(), &message_salt, b"SIG:1") };
        (
            Sealer { encryption: encryption(&own), signing: signing(&own), sequence: 0 },
            Opener { encryption: encryption(&other), signing: signing(&other), sequence: 0 },
        )
    }
}

fn pin_of(auth_string: &[u8]) -> String {
    let mut hash = 0i32;
    let mut multiplier = 1i32;
    for byte in auth_string {
        // The bytes count as signed numbers here.
        hash = (hash + i32::from(*byte as i8) * multiplier) % 9973;
        multiplier = (multiplier * 31) % 9973;
    }
    format!("{:04}", hash.abs())
}

fn signature(key: &Key, data: &[u8]) -> Hmac<Sha256> {
    let mut mac = <Hmac<Sha256> as hmac::KeyInit>::new_from_slice(key.as_slice())
        .expect("HMAC takes keys of any length");
    mac.update(data);
    mac
}

/// Encrypts and signs outgoing messages.
struct Sealer {
    encryption: Key,
    signing: Key,
    sequence: i32,
}

impl Sealer {
    fn seal(&mut self, message: &[u8]) -> Result<Vec<u8>, CryptoFailure> {
        self.sequence = self.sequence.checked_add(1).ok_or(CryptoFailure)?;
        let plain = encode_d2d_message(self.sequence, message);
        let iv = random_bytes::<16>();
        let ciphertext = cbc::Encryptor::<aes::Aes256>::new_from_slices(&self.encryption[..], &iv)
            .map_err(|_| CryptoFailure)?
            .encrypt_padded_vec::<Pkcs7>(&plain);
        let signed = encode_header_and_body(&iv, &ciphertext);
        let tag = signature(&self.signing, &signed).finalize().into_bytes();
        Ok(encode_secure_message(&signed, &tag))
    }
}

/// Checks and decrypts incoming messages.
struct Opener {
    encryption: Key,
    signing: Key,
    sequence: i32,
}

impl Opener {
    fn open(&mut self, raw: &[u8]) -> Result<Vec<u8>, CryptoFailure> {
        let (signed, tag) = decode_secure_message(raw).map_err(|_| CryptoFailure)?;
        // The signature is checked before anything is decrypted, and in constant time.
        signature(&self.signing, signed).verify_slice(tag).map_err(|_| CryptoFailure)?;
        let (iv, ciphertext) = decode_header_and_body(signed).map_err(|_| CryptoFailure)?;
        let plain = cbc::Decryptor::<aes::Aes256>::new_from_slices(&self.encryption[..], iv)
            .map_err(|_| CryptoFailure)?
            .decrypt_padded_vec::<Pkcs7>(ciphertext)
            .map_err(|_| CryptoFailure)?;
        let (sequence, message) = decode_d2d_message(&plain).map_err(|_| CryptoFailure)?;
        // A repeated, dropped or reordered message has the wrong number.
        let expected = self.sequence.checked_add(1).ok_or(CryptoFailure)?;
        if sequence != expected {
            return Err(CryptoFailure);
        }
        self.sequence = expected;
        Ok(message.to_vec())
    }
}

/// The key behind a QR code that an Android phone scans to become visible to this device.
///
/// The phone derives a token from the scanned key and announces it. Only a device that saw the
/// code can do that, so the token tells which phone scanned it.
struct QrKey {
    secret: p256::SecretKey,
    key_bytes: Vec<u8>,
    advertising_token: [u8; 16],
    name_key: Zeroizing<[u8; 16]>,
}

impl QrKey {
    fn generate() -> Self {
        Self::from_secret(random_secret_key())
    }

    fn from_secret(secret: p256::SecretKey) -> Self {
        // Two bytes of version, then the compressed public key.
        let mut key_bytes = vec![0u8, 0];
        key_bytes.extend_from_slice(secret.public_key().to_sec1_point(true).as_bytes());
        Self {
            advertising_token: *hkdf(&key_bytes, b"", b"advertisingContext"),
            name_key: hkdf(&key_bytes, b"", b"encryptionKey"),
            secret,
            key_bytes,
        }
    }

    fn url(&self) -> String {
        format!("https://quickshare.google/qrcode#key={}", BASE64.encode(&self.key_bytes))
    }

    /// The name of a phone that hides it from everyone who has not shown the code.
    fn decrypt_name(&self, sealed: &[u8]) -> Option<String> {
        if sealed.len() <= 12 + 16 {
            return None;
        }
        let (nonce, ciphertext) = sealed.split_at(12);
        let nonce = <[u8; 12]>::try_from(nonce).ok()?;
        let name = aes_gcm::Aes128Gcm::new_from_slice(self.name_key.as_slice())
            .ok()?
            .decrypt(
                &nonce.into(),
                Payload { msg: ciphertext, aad: &self.advertising_token },
            )
            .ok()?;
        String::from_utf8(name).ok()
    }

    /// Proves to the phone, over an established connection, that this device showed the code.
    fn sign(&self, auth_string: &[u8]) -> Vec<u8> {
        let key = p256::ecdsa::SigningKey::from(&self.secret);
        let signature: p256::ecdsa::Signature = key.sign(auth_string);
        signature.to_bytes().to_vec()
    }

    #[cfg(test)]
    fn verifying_key(&self) -> p256::ecdsa::VerifyingKey {
        p256::ecdsa::VerifyingKey::from(&self.secret.public_key())
    }
}

impl std::fmt::Debug for QrKey {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("QrKey(..)")
    }
}

// ============================================================================
// Announcing and finding devices
// ============================================================================

/// The first six bytes of the SHA-256 hash of "NearbySharing", as a DNS-SD service.
const SERVICE: &str = "_FC9F5ED42C8A._tcp.local";

const RECORD_TTL_SECS: u32 = 120;
const MAX_NAME_BYTES: usize = 100;
/// Enough for any real network; keeps a flood of made-up records from filling the memory.
const MAX_KNOWN_INSTANCES: usize = 256;

const TYPE_A: u16 = 1;
const TYPE_PTR: u16 = 12;
const TYPE_TXT: u16 = 16;
const TYPE_SRV: u16 = 33;
const TYPE_ANY: u16 = 255;

/// The random identifier a device uses until it stops being visible.
type EndpointId = [u8; 4];

fn random_endpoint_id() -> EndpointId {
    let mut rng = rand::rngs::OsRng;
    std::array::from_fn(|_| rng.sample(rand::distributions::Alphanumeric))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum DeviceKind {
    Unknown,
    Phone,
    Tablet,
    Computer,
}

impl DeviceKind {
    fn of(form_factor: DeviceFormFactor) -> Self {
        match form_factor {
            DeviceFormFactor::Phone => Self::Phone,
            DeviceFormFactor::Tablet => Self::Tablet,
            DeviceFormFactor::Browser => Self::Unknown,
            _ => Self::Computer,
        }
    }

    fn form_factor(self) -> DeviceFormFactor {
        match self {
            Self::Unknown | Self::Phone => DeviceFormFactor::Phone,
            Self::Tablet => DeviceFormFactor::Tablet,
            Self::Computer => DeviceFormFactor::Laptop,
        }
    }
}

/// What a device says about itself, in its announcement and when it connects.
#[derive(Debug, Clone, PartialEq, Eq)]
struct EndpointInfo {
    kind: DeviceKind,
    /// `None` when the device hides its name.
    name: Option<String>,
    /// Set by a phone that scanned a QR code.
    qr_data: Option<Vec<u8>>,
}

const TLV_QR_CODE: u8 = 1;

impl EndpointInfo {
    fn encode(&self) -> Vec<u8> {
        let kind = match self.kind {
            DeviceKind::Unknown => 0u8,
            DeviceKind::Phone => 1,
            DeviceKind::Tablet => 2,
            DeviceKind::Computer => 3,
        };
        // From the top: three bits version (0), one bit "hidden", three bits type, one reserved.
        let mut out = vec![(u8::from(self.name.is_none()) << 4) | (kind << 1)];
        // Salt and encrypted key of a Google account. Without an account they are random.
        out.extend_from_slice(&random_bytes::<16>());
        if let Some(name) = &self.name {
            let name = shortened(name, MAX_NAME_BYTES);
            out.push(name.len() as u8);
            out.extend_from_slice(name.as_bytes());
        }
        if let Some(data) = self.qr_data.as_ref().filter(|d| d.len() <= 255) {
            out.push(TLV_QR_CODE);
            out.push(data.len() as u8);
            out.extend_from_slice(data);
        }
        out
    }

    fn decode(raw: &[u8]) -> Option<Self> {
        let first = *raw.first()?;
        let kind = match (first >> 1) & 7 {
            // A foldable is a phone.
            1 | 5 => DeviceKind::Phone,
            2 => DeviceKind::Tablet,
            3 => DeviceKind::Computer,
            _ => DeviceKind::Unknown,
        };
        let mut rest = raw.get(17..)?;
        let mut name = None;
        if first & 0x10 == 0 {
            let (len, tail) = rest.split_first()?;
            let len = usize::from(*len);
            name = Some(String::from_utf8_lossy(tail.get(..len)?).into_owned());
            rest = &tail[len..];
        }
        let mut qr_data = None;
        while let [tag, len, tail @ ..] = rest {
            let len = usize::from(*len);
            let Some(value) = tail.get(..len) else {
                break;
            };
            if *tag == TLV_QR_CODE {
                qr_data = Some(value.to_vec());
            }
            rest = &tail[len..];
        }
        Some(Self { kind, name, qr_data })
    }

    /// The name of the phone if it scanned the code behind `key`.
    fn name_after_scanning(&self, key: &QrKey) -> Option<String> {
        let data = self.qr_data.as_ref()?;
        match &self.name {
            Some(name) => (data.as_slice() == key.advertising_token).then(|| name.clone()),
            None => key.decrypt_name(data),
        }
    }
}

/// Cuts `text` to at most `max_bytes` without splitting a character.
fn shortened(text: &str, max_bytes: usize) -> &str {
    let mut end = text.len().min(max_bytes);
    while !text.is_char_boundary(end) {
        end -= 1;
    }
    &text[..end]
}

fn instance_name(endpoint_id: EndpointId) -> String {
    let mut raw = vec![0x23];
    raw.extend_from_slice(&endpoint_id);
    raw.extend_from_slice(&[0xFC, 0x9F, 0x5E, 0, 0]);
    BASE64.encode(raw)
}

fn decode_base64(text: &str) -> Option<Vec<u8>> {
    BASE64.decode(text.trim_end_matches('=')).ok()
}

/// The endpoint identifier in an instance name, if it is one of a Quick Share device.
fn endpoint_id_of(instance: &str) -> Option<EndpointId> {
    let raw = decode_base64(instance.split('.').next()?)?;
    let is_quick_share = raw.first() == Some(&0x23) && raw.get(5..8) == Some(&[0xFC, 0x9F, 0x5E]);
    let id: EndpointId = raw.get(1..5)?.try_into().ok()?;
    (is_quick_share && id.iter().all(u8::is_ascii_alphanumeric)).then_some(id)
}

/// What this device announces while it is visible.
#[derive(Debug, Clone)]
struct Announcement {
    endpoint_id: EndpointId,
    info: Vec<u8>,
    port: u16,
}

impl Announcement {
    fn instance_fqdn(&self) -> String {
        format!("{}.{SERVICE}", instance_name(self.endpoint_id))
    }

    fn host_fqdn(&self) -> String {
        format!("qs-{}.local", hex::encode(self.endpoint_id))
    }

    /// All records in one packet. `ttl` zero tells others that this device is gone.
    fn packet(&self, own_ip: Ipv4Addr, ttl: u32) -> Vec<u8> {
        self.build(own_ip, ttl, 0, None, true)
    }

    fn regular_packet(&self, own_ip: Ipv4Addr) -> Vec<u8> {
        self.packet(own_ip, RECORD_TTL_SECS)
    }

    fn goodbye_packet(&self, own_ip: Ipv4Addr) -> Vec<u8> {
        self.packet(own_ip, 0)
    }

    /// The answer to a simple resolver that does not listen to the multicast group: it wants its
    /// question and number back, and must not keep the records for long (RFC 6762, section 6.7).
    fn direct_answer(&self, own_ip: Ipv4Addr, query: &Packet) -> Vec<u8> {
        let question = query.questions.iter().find(|q| self.answers_question(q));
        self.build(own_ip, 10, query.id, question, false)
    }

    fn build(
        &self,
        own_ip: Ipv4Addr,
        ttl: u32,
        id: u16,
        question: Option<&Question>,
        is_multicast: bool,
    ) -> Vec<u8> {
        let instance = self.instance_fqdn();
        let host = self.host_fqdn();
        // Records only this device has replace older ones in the caches of others.
        let own = if is_multicast { 0x8001 } else { 0x0001 };
        let mut out = Vec::with_capacity(512);
        out.extend_from_slice(&id.to_be_bytes());
        out.extend_from_slice(&0x8400u16.to_be_bytes());
        out.extend_from_slice(&u16::from(question.is_some()).to_be_bytes());
        out.extend_from_slice(&4u16.to_be_bytes());
        out.extend_from_slice(&[0; 4]);
        if let Some(question) = question {
            push_dns_name(&mut out, &question.name);
            out.extend_from_slice(&question.kind.to_be_bytes());
            out.extend_from_slice(&1u16.to_be_bytes());
        }

        let mut pointer = Vec::new();
        push_dns_name(&mut pointer, &instance);
        push_dns_rr_header(&mut out, SERVICE, TYPE_PTR, 0x0001, ttl, &pointer);

        let mut location = vec![0, 0, 0, 0];
        location.extend_from_slice(&self.port.to_be_bytes());
        push_dns_name(&mut location, &host);
        push_dns_rr_header(&mut out, &instance, TYPE_SRV, own, ttl, &location);

        let entry = format!("n={}", BASE64.encode(&self.info));
        let mut text = vec![entry.len().min(255) as u8];
        text.extend_from_slice(&entry.as_bytes()[..entry.len().min(255)]);
        push_dns_rr_header(&mut out, &instance, TYPE_TXT, own, ttl, &text);

        push_dns_rr_header(&mut out, &host, TYPE_A, own, ttl, &own_ip.octets());
        out
    }

    /// Whether `query` asks for something this device announces.
    fn answers(&self, query: &Packet) -> bool {
        !query.is_response && query.questions.iter().any(|q| self.answers_question(q))
    }

    fn answers_question(&self, q: &Question) -> bool {
        let is = |name: &str, kinds: &[u16]| {
            q.name.eq_ignore_ascii_case(name) && (kinds.contains(&q.kind) || q.kind == TYPE_ANY)
        };
        is(SERVICE, &[TYPE_PTR])
            || is(&self.instance_fqdn(), &[TYPE_SRV, TYPE_TXT])
            || is(&self.host_fqdn(), &[TYPE_A])
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Question {
    name: String,
    kind: u16,
    wants_unicast: bool,
}

/// Asks for every Quick Share device, or for the records in `questions`.
fn build_query(questions: &[(String, u16)]) -> Vec<u8> {
    let mut out = vec![0; 4];
    out.extend_from_slice(&(questions.len() as u16).to_be_bytes());
    out.extend_from_slice(&[0; 6]);
    for (name, kind) in questions {
        push_dns_name(&mut out, name);
        out.extend_from_slice(&kind.to_be_bytes());
        // The answer goes to the whole group: a unicast answer to port 5353 may end up at
        // another program on this device that shares the port.
        out.extend_from_slice(&1u16.to_be_bytes());
    }
    out
}

fn browse_query() -> Vec<u8> {
    build_query(&[(SERVICE.to_string(), TYPE_PTR)])
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum Record {
    Pointer { instance: String },
    Location { instance: String, host: String, port: u16 },
    Info { instance: String, info: Vec<u8> },
    Address { host: String, ip: Ipv4Addr },
}

/// The parts of a DNS packet that matter here.
#[derive(Debug, Clone, Default)]
struct Packet {
    id: u16,
    is_response: bool,
    questions: Vec<Question>,
    /// Records with their time to live in seconds.
    records: Vec<(Record, u32)>,
}

impl Packet {
    fn parse(raw: &[u8]) -> Option<Self> {
        let number = |at: usize| Some(u16::from_be_bytes([*raw.get(at)?, *raw.get(at + 1)?]));
        let mut out = Self { id: number(0)?, is_response: number(2)? & 0x8000 != 0, ..Self::default() };
        let question_count = number(4)?;
        let record_count = usize::from(number(6)?) + usize::from(number(8)?) + usize::from(number(10)?);
        // More than any real packet has. Compressed names make counting cheap and reading dear.
        if question_count > 64 || record_count > 512 {
            return None;
        }
        let mut pos = 12;
        for _ in 0..question_count {
            let (name, next) = decode_dns_name(raw, pos)?;
            let kind = number(next)?;
            let class = number(next + 2)?;
            out.questions.push(Question { name, kind, wants_unicast: class & 0x8000 != 0 });
            pos = next + 4;
        }
        for _ in 0..record_count {
            // Keep what was readable if the packet was cut off.
            let Some((name, next)) = decode_dns_name(raw, pos) else {
                break;
            };
            let (Some(kind), Some(len), Some(ttl)) =
                (number(next), number(next + 8), raw.get(next + 4..next + 8))
            else {
                break;
            };
            let ttl = u32::from_be_bytes([ttl[0], ttl[1], ttl[2], ttl[3]]);
            let start = next + 10;
            let end = start + usize::from(len);
            let Some(data) = raw.get(start..end) else {
                break;
            };
            if let Some(record) = Self::parse_record(raw, name, kind, start, data) {
                out.records.push((record, ttl));
            }
            pos = end;
        }
        Some(out)
    }

    fn parse_record(raw: &[u8], name: String, kind: u16, start: usize, data: &[u8]) -> Option<Record> {
        let is_instance = |name: &str| {
            name.len() > SERVICE.len()
                && name
                    .get(name.len() - SERVICE.len()..)
                    .is_some_and(|tail| tail.eq_ignore_ascii_case(SERVICE))
        };
        match kind {
            TYPE_PTR if name.eq_ignore_ascii_case(SERVICE) => {
                let (instance, _) = decode_dns_name(raw, start)?;
                is_instance(&instance).then_some(Record::Pointer { instance })
            }
            TYPE_SRV if is_instance(&name) => {
                let port = u16::from_be_bytes([*data.get(4)?, *data.get(5)?]);
                let (host, _) = decode_dns_name(raw, start + 6)?;
                Some(Record::Location { instance: name, host: host.to_ascii_lowercase(), port })
            }
            TYPE_TXT if is_instance(&name) => {
                let mut rest = data;
                while let [len, tail @ ..] = rest {
                    let entry = tail.get(..usize::from(*len))?;
                    if let Some(value) = entry.strip_prefix(b"n=") {
                        let info = decode_base64(std::str::from_utf8(value).ok()?)?;
                        return Some(Record::Info { instance: name, info });
                    }
                    rest = &tail[usize::from(*len)..];
                }
                None
            }
            TYPE_A => {
                let ip = Ipv4Addr::from(<[u8; 4]>::try_from(data).ok()?);
                Some(Record::Address { host: name.to_ascii_lowercase(), ip })
            }
            _ => None,
        }
    }
}

#[derive(Debug, Default)]
struct Known {
    location: Option<(String, u16)>,
    info: Option<Vec<u8>>,
    /// Where its packets come from, used until its address record arrives.
    source: Option<Ipv4Addr>,
    seen_ms: u64,
    asked_ms: u64,
}

/// A device that can be connected to.
#[derive(Debug, Clone, PartialEq, Eq)]
struct FoundEndpoint {
    endpoint_id: EndpointId,
    address: SocketAddr,
    info: EndpointInfo,
}

/// Collects the records of nearby devices, which may arrive in several packets.
#[derive(Debug, Default)]
struct Browser {
    known: HashMap<EndpointId, Known>,
    /// Instance names as announced. Base64 is case-sensitive, so they are kept as they are.
    names: HashMap<EndpointId, String>,
    addresses: HashMap<String, (Ipv4Addr, u64)>,
}

/// What a packet changed.
#[derive(Debug, Default, PartialEq, Eq)]
struct Changes {
    found: Vec<FoundEndpoint>,
    gone: Vec<EndpointId>,
}

impl Browser {
    fn observe(&mut self, packet: &Packet, source: IpAddr, own: Option<EndpointId>, now_ms: u64) -> Changes {
        let mut changes = Changes::default();
        if !packet.is_response {
            return changes;
        }
        let source = match source {
            IpAddr::V4(ip) => Some(ip),
            IpAddr::V6(_) => None,
        };
        let mut touched: Vec<EndpointId> = Vec::new();
        let mut touched_hosts: Vec<&str> = Vec::new();
        for (record, ttl) in &packet.records {
            let instance = match record {
                Record::Pointer { instance }
                | Record::Location { instance, .. }
                | Record::Info { instance, .. } => instance,
                Record::Address { host, ip } => {
                    let has_room = self.addresses.len() < MAX_KNOWN_INSTANCES
                        || self.addresses.contains_key(host);
                    if *ttl > 0 && has_room && is_usable(*ip) {
                        self.addresses.insert(host.clone(), (*ip, now_ms));
                        touched_hosts.push(host);
                    }
                    continue;
                }
            };
            let Some(id) = endpoint_id_of(instance).filter(|id| Some(*id) != own) else {
                continue;
            };
            if *ttl == 0 {
                self.names.remove(&id);
                if self.known.remove(&id).is_some() {
                    changes.gone.push(id);
                }
                touched.retain(|t| *t != id);
                continue;
            }
            if self.known.len() >= MAX_KNOWN_INSTANCES && !self.known.contains_key(&id) {
                continue;
            }
            let entry = self.known.entry(id).or_default();
            entry.seen_ms = now_ms;
            entry.source = source.filter(|ip| is_usable(*ip)).or(entry.source);
            match record {
                Record::Location { host, port, .. } => entry.location = Some((host.clone(), *port)),
                Record::Info { info, .. } => entry.info = Some(info.clone()),
                Record::Pointer { .. } | Record::Address { .. } => {}
            }
            self.names.insert(id, instance.clone());
            if !touched.contains(&id) {
                touched.push(id);
            }
        }
        for (id, entry) in &self.known {
            let host_moved = entry
                .location
                .as_ref()
                .is_some_and(|(host, _)| touched_hosts.contains(&host.as_str()));
            if host_moved && !touched.contains(id) {
                touched.push(*id);
            }
        }
        changes.found = touched.into_iter().filter_map(|id| self.endpoint(id)).collect();
        changes
    }

    fn knows(&self, id: EndpointId) -> bool {
        self.known.contains_key(&id)
    }

    /// Drops an endpoint that another one has replaced.
    fn forget(&mut self, id: EndpointId) {
        self.known.remove(&id);
        self.names.remove(&id);
    }

    fn endpoint(&self, id: EndpointId) -> Option<FoundEndpoint> {
        let entry = self.known.get(&id)?;
        let (host, port) = entry.location.as_ref()?;
        let ip = self.addresses.get(host).map(|(ip, _)| *ip).or(entry.source)?;
        (*port != 0).then_some(())?;
        Some(FoundEndpoint {
            endpoint_id: id,
            address: SocketAddr::new(IpAddr::V4(ip), *port),
            info: EndpointInfo::decode(entry.info.as_ref()?)?,
        })
    }

    /// Questions about devices that have been named but not fully described yet.
    fn open_questions(&mut self, now_ms: u64) -> Vec<(String, u16)> {
        let mut out = Vec::new();
        for (id, entry) in &mut self.known {
            if (entry.location.is_some() && entry.info.is_some())
                || now_ms.saturating_sub(entry.asked_ms) < 1_000
            {
                continue;
            }
            if let Some(name) = self.names.get(id) {
                entry.asked_ms = now_ms;
                out.push((name.clone(), TYPE_SRV));
                out.push((name.clone(), TYPE_TXT));
            }
            if out.len() >= 16 {
                break;
            }
        }
        out
    }

    /// Forgets what has not been heard of for `limit_ms` and returns those devices.
    fn forget_silent(&mut self, limit_ms: u64, now_ms: u64) -> Vec<EndpointId> {
        let is_old = |seen: u64| now_ms.saturating_sub(seen) > limit_ms;
        let gone: Vec<EndpointId> =
            self.known.iter().filter(|(_, e)| is_old(e.seen_ms)).map(|(id, _)| *id).collect();
        for id in &gone {
            self.known.remove(id);
            self.names.remove(id);
        }
        self.addresses.retain(|_, (_, seen)| !is_old(*seen));
        gone
    }

    fn clear(&mut self) {
        *self = Self::default();
    }
}

fn is_usable(ip: Ipv4Addr) -> bool {
    !(ip.is_unspecified() || ip.is_loopback() || ip.is_multicast() || ip.is_broadcast())
}

// ============================================================================
// The encrypted connection
// ============================================================================

/// Nothing in the handshake comes near this size.
const MAX_HANDSHAKE_FRAME: usize = 64 * 1024;
/// Other implementations refuse anything from 5 MiB on, so nobody sends that much at once.
const MAX_FRAME: usize = 5 * 1024 * 1024;
/// Enough for a list of files. Larger messages are only taken once the user has agreed.
const MAX_FRAME_BEFORE_CONSENT: usize = 2 * 1024 * 1024;
const MAX_PENDING_PAYLOADS: usize = 16;

/// A control message must be taken by the network within this time.
const SEND_TIMEOUT: Duration = Duration::from_secs(20);
/// How long the client may take to answer before the server speaks first. Both orders exist.
const ANSWER_ORDER_WAIT: Duration = Duration::from_secs(3);

#[derive(Debug, thiserror::Error)]
enum LinkError {
    #[error("The connection was closed.")]
    Closed,
    #[error("The connection failed: {0}")]
    Io(#[from] std::io::Error),
    #[error("The other device did not answer in time.")]
    TimedOut,
    #[error("The other device refused the connection.")]
    Refused,
    #[error("The connection could not be secured: {0}")]
    Protocol(&'static str),
}

impl From<Malformed> for LinkError {
    fn from(_: Malformed) -> Self {
        Self::Protocol("a message could not be read")
    }
}

impl From<CryptoFailure> for LinkError {
    fn from(_: CryptoFailure) -> Self {
        Self::Protocol("a message was not encrypted as agreed")
    }
}

type Linked<T> = Result<T, LinkError>;

/// Splits the byte stream into frames. Every frame starts with its length in four bytes.
struct FrameReader {
    half: OwnedReadHalf,
    buf: BytesMut,
}

impl FrameReader {
    /// The next frame. May be dropped while waiting without losing data.
    async fn next(&mut self, max_len: usize) -> Linked<Vec<u8>> {
        loop {
            if self.buf.len() >= 4 {
                let len = u32::from_be_bytes([self.buf[0], self.buf[1], self.buf[2], self.buf[3]]);
                let len = usize::try_from(len).unwrap_or(usize::MAX);
                if len > max_len {
                    return Err(LinkError::Protocol("a message was too long"));
                }
                if self.buf.len() >= 4 + len {
                    self.buf.advance(4);
                    return Ok(self.buf.split_to(len).to_vec());
                }
                self.buf.reserve(4 + len - self.buf.len());
            }
            if self.half.read_buf(&mut self.buf).await? == 0 {
                return Err(LinkError::Closed);
            }
        }
    }
}

async fn write_frame(half: &mut OwnedWriteHalf, frame: &[u8]) -> Linked<()> {
    let mut out = Vec::with_capacity(4 + frame.len());
    out.extend_from_slice(&(frame.len() as u32).to_be_bytes());
    out.extend_from_slice(frame);
    half.write_all(&out).await?;
    Ok(())
}

/// How this device introduces itself when it connects.
struct Introducing {
    endpoint_id: String,
    endpoint_name: String,
    endpoint_info: Vec<u8>,
}

/// What an incoming connection says about its sender. Nothing proves it.
struct ClaimedSender {
    endpoint_name: String,
    endpoint_info: Vec<u8>,
}

/// An encrypted connection, split so that both directions can be used at the same time.
struct Link {
    reader: LinkReader,
    writer: LinkWriter,
    keys: SharedKeys,
}

fn own_os_number() -> i32 {
    if cfg!(target_os = "android") {
        1
    } else if cfg!(target_os = "windows") {
        3
    } else if cfg!(any(target_os = "macos", target_os = "ios")) {
        4
    } else {
        100
    }
}

async fn send_alert(half: &mut OwnedWriteHalf, code: i32) {
    let alert = Ukey2Message { kind: ukey2_type::ALERT, data: encode_ukey2_alert(code) };
    let _ = write_frame(half, &alert.encode()).await;
}

fn expect_handshake(raw: &[u8], kind: i32) -> Linked<Vec<u8>> {
    let message = Ukey2Message::decode(raw)?;
    if message.kind == ukey2_type::ALERT {
        return Err(LinkError::Protocol("the other device stopped the handshake"));
    }
    if message.kind != kind {
        return Err(LinkError::Protocol("an unexpected handshake message arrived"));
    }
    Ok(message.data)
}

impl Link {
    /// Takes an incoming connection up to the point where everything is encrypted.
    async fn accept(stream: TcpStream) -> Linked<(Self, ClaimedSender)> {
        let _ = stream.set_nodelay(true);
        let (half, mut writer) = stream.into_split();
        let mut frames = FrameReader { half, buf: BytesMut::new() };

        let first = frames.next(MAX_HANDSHAKE_FRAME).await?;
        let OfflineFrame::ConnectionRequest { endpoint_name, endpoint_info, .. } =
            OfflineFrame::decode(&first)?
        else {
            return Err(LinkError::Protocol("the connection did not start with a request"));
        };
        let sender = ClaimedSender { endpoint_name, endpoint_info };

        let client_init_raw = frames.next(MAX_HANDSHAKE_FRAME).await?;
        let commitment = match check_client_init(&client_init_raw) {
            Ok(commitment) => commitment,
            Err((code, reason)) => {
                send_alert(&mut writer, code).await;
                return Err(LinkError::Protocol(reason));
            }
        };

        let key = HandshakeKey::generate();
        let server_init = ServerInit {
            version: 1,
            random: random_bytes::<32>().to_vec(),
            cipher: HANDSHAKE_CIPHER_P256_SHA512,
            public_key: key.public_key_message(),
        };
        let server_init_raw =
            Ukey2Message { kind: ukey2_type::SERVER_INIT, data: server_init.encode() }.encode();
        write_frame(&mut writer, &server_init_raw).await?;

        let client_finish_raw = frames.next(MAX_HANDSHAKE_FRAME).await?;
        // The client promised this exact message before it knew our key.
        if sha512(&client_finish_raw) != commitment {
            return Err(LinkError::Protocol("the key does not match the one promised"));
        }
        let finished = expect_handshake(&client_finish_raw, ukey2_type::CLIENT_FINISH)?;
        let client_key = decode_client_finished(&finished)?;
        let keys = key.agree(&client_key, &client_init_raw, &server_init_raw)?;

        let accepted = OfflineFrame::ConnectionResponse { accepted: true, os: own_os_number() };
        let answer = match tokio::time::timeout(ANSWER_ORDER_WAIT, frames.next(MAX_HANDSHAKE_FRAME)).await {
            Ok(answer) => {
                let answer = answer?;
                write_frame(&mut writer, &accepted.encode()).await?;
                answer
            }
            Err(_) => {
                write_frame(&mut writer, &accepted.encode()).await?;
                frames.next(MAX_HANDSHAKE_FRAME).await?
            }
        };
        check_connection_answer(&answer)?;
        Ok((Self::secured(frames, writer, keys, false), sender))
    }

    /// Opens a connection to a device that waits for one.
    async fn connect(stream: TcpStream, own: &Introducing) -> Linked<Self> {
        let _ = stream.set_nodelay(true);
        let (half, mut writer) = stream.into_split();
        let mut frames = FrameReader { half, buf: BytesMut::new() };

        let request = OfflineFrame::ConnectionRequest {
            endpoint_id: own.endpoint_id.clone(),
            endpoint_name: own.endpoint_name.clone(),
            endpoint_info: own.endpoint_info.clone(),
        };
        write_frame(&mut writer, &request.encode()).await?;

        let key = HandshakeKey::generate();
        let client_finish_raw = Ukey2Message {
            kind: ukey2_type::CLIENT_FINISH,
            data: encode_client_finished(&key.public_key_message()),
        }
        .encode();
        let client_init = ClientInit {
            version: 1,
            random: random_bytes::<32>().to_vec(),
            commitments: vec![(HANDSHAKE_CIPHER_P256_SHA512, sha512(&client_finish_raw))],
            next_protocol: NEXT_PROTOCOL.to_string(),
        };
        let client_init_raw =
            Ukey2Message { kind: ukey2_type::CLIENT_INIT, data: client_init.encode() }.encode();
        write_frame(&mut writer, &client_init_raw).await?;

        let server_init_raw = frames.next(MAX_HANDSHAKE_FRAME).await?;
        let server_init =
            ServerInit::decode(&expect_handshake(&server_init_raw, ukey2_type::SERVER_INIT)?)?;
        if server_init.version != 1
            || server_init.random.len() != 32
            || server_init.cipher != HANDSHAKE_CIPHER_P256_SHA512
        {
            return Err(LinkError::Protocol("the other device chose unknown settings"));
        }
        let keys = key.agree(&server_init.public_key, &client_init_raw, &server_init_raw)?;
        write_frame(&mut writer, &client_finish_raw).await?;

        let accepted = OfflineFrame::ConnectionResponse { accepted: true, os: own_os_number() };
        write_frame(&mut writer, &accepted.encode()).await?;
        check_connection_answer(&frames.next(MAX_HANDSHAKE_FRAME).await?)?;
        Ok(Self::secured(frames, writer, keys, true))
    }

    fn secured(frames: FrameReader, half: OwnedWriteHalf, keys: SharedKeys, is_client: bool) -> Self {
        let (sealer, opener) = keys.channel(is_client);
        Self {
            reader: LinkReader { frames, opener, pending: HashMap::new(), max_message: MAX_FRAME_BEFORE_CONSENT },
            writer: LinkWriter { half, sealer },
            keys,
        }
    }
}

/// Returns the commitment, or the alert to send and the reason.
fn check_client_init(raw: &[u8]) -> Result<Vec<u8>, (i32, &'static str)> {
    let message = Ukey2Message::decode(raw).map_err(|_| (1, "the first message was unreadable"))?;
    if message.kind != ukey2_type::CLIENT_INIT {
        return Err((2, "an unexpected handshake message arrived"));
    }
    let init = ClientInit::decode(&message.data).map_err(|_| (4, "the first message was unreadable"))?;
    if init.version != 1 {
        return Err((100, "the other device uses an unknown version"));
    }
    if init.random.len() != 32 {
        return Err((101, "the first message was incomplete"));
    }
    let commitment = init
        .commitments
        .into_iter()
        .find(|(cipher, _)| *cipher == HANDSHAKE_CIPHER_P256_SHA512)
        .map(|(_, commitment)| commitment)
        .ok_or((102, "the other device offers no known encryption"))?;
    if init.next_protocol != NEXT_PROTOCOL {
        return Err((103, "the other device offers no known encryption"));
    }
    Ok(commitment)
}

fn check_connection_answer(raw: &[u8]) -> Linked<()> {
    match OfflineFrame::decode(raw)? {
        OfflineFrame::ConnectionResponse { accepted: true, .. } => Ok(()),
        OfflineFrame::ConnectionResponse { .. } | OfflineFrame::Disconnection => Err(LinkError::Refused),
        _ => Err(LinkError::Protocol("an unexpected answer arrived")),
    }
}

/// Something the other device sent.
#[derive(Debug)]
enum Received {
    /// A complete message or text.
    Bytes { id: i64, data: Vec<u8> },
    FileChunk(PayloadChunk),
    PayloadStopped { id: i64, is_error: bool },
    /// Wants a sign of life.
    Ping,
    Disconnected,
    Nothing,
}

struct LinkReader {
    frames: FrameReader,
    opener: Opener,
    pending: HashMap<i64, Vec<u8>>,
    max_message: usize,
}

impl LinkReader {
    fn allow_large_messages(&mut self) {
        self.max_message = MAX_FRAME;
    }

    /// The next message. May be dropped while waiting without losing data.
    async fn next(&mut self) -> Linked<Received> {
        let raw = self.frames.next(self.max_message).await?;
        // From here on nothing waits, so a message that was read is also handed out.
        let frame = OfflineFrame::decode(&self.opener.open(&raw)?)?;
        Ok(match frame {
            OfflineFrame::Payload(chunk) => match chunk.kind {
                PayloadKind::Bytes => self.collect(chunk)?,
                PayloadKind::File => Received::FileChunk(chunk),
                PayloadKind::Other => Received::Nothing,
            },
            OfflineFrame::PayloadStopped { id, is_error } => Received::PayloadStopped { id, is_error },
            OfflineFrame::KeepAlive { ack: false } => Received::Ping,
            OfflineFrame::Disconnection => Received::Disconnected,
            _ => Received::Nothing,
        })
    }

    fn collect(&mut self, chunk: PayloadChunk) -> Linked<Received> {
        if !self.pending.contains_key(&chunk.id) && self.pending.len() >= MAX_PENDING_PAYLOADS {
            return Err(LinkError::Protocol("too many unfinished messages"));
        }
        let held: usize = self.pending.values().map(Vec::len).sum();
        if held + chunk.body.len() > self.max_message {
            return Err(LinkError::Protocol("a message was too long"));
        }
        let data = self.pending.entry(chunk.id).or_default();
        if usize::try_from(chunk.offset) != Ok(data.len()) {
            return Err(LinkError::Protocol("a part of a message is missing"));
        }
        data.extend_from_slice(&chunk.body);
        if !chunk.is_last {
            return Ok(Received::Nothing);
        }
        let data = self.pending.remove(&chunk.id).unwrap_or_default();
        Ok(Received::Bytes { id: chunk.id, data })
    }
}

struct LinkWriter {
    half: OwnedWriteHalf,
    sealer: Sealer,
}

impl LinkWriter {
    /// Must run to its end: a frame that was cut off makes the connection useless.
    async fn send(&mut self, frame: &OfflineFrame) -> Linked<()> {
        let sealed = self.sealer.seal(&frame.encode())?;
        write_frame(&mut self.half, &sealed).await
    }

    async fn send_soon(&mut self, frame: &OfflineFrame) -> Linked<()> {
        tokio::time::timeout(SEND_TIMEOUT, self.send(frame)).await.map_err(|_| LinkError::TimedOut)?
    }

    async fn keep_alive(&mut self, ack: bool) -> Linked<()> {
        self.send_soon(&OfflineFrame::KeepAlive { ack }).await
    }

    async fn send_share(&mut self, frame: &ShareFrame) -> Linked<()> {
        self.send_bytes(rand::random(), &frame.encode()).await
    }

    /// Sends a message or text: the content, then an empty part that marks the end.
    async fn send_bytes(&mut self, id: i64, data: &[u8]) -> Linked<()> {
        let total_size = data.len() as i64;
        let part = |offset: i64, is_last: bool, body: Vec<u8>| {
            OfflineFrame::Payload(PayloadChunk {
                id,
                kind: PayloadKind::Bytes,
                total_size,
                offset,
                is_last,
                body,
                file_name: String::new(),
                parent_folder: String::new(),
            })
        };
        self.send_soon(&part(0, false, data.to_vec())).await?;
        self.send_soon(&part(total_size, true, Vec::new())).await
    }

    /// Says goodbye and closes this direction, so that everything sent before still arrives.
    async fn close(mut self) {
        self.say_goodbye().await;
    }

    /// Tells the other side that nothing more will come. It then closes the connection.
    async fn say_goodbye(&mut self) {
        let _ = self.send_soon(&OfflineFrame::Disconnection).await;
        let _ = tokio::time::timeout(SEND_TIMEOUT, self.half.shutdown()).await;
    }
}

/// Reads on until the other side has closed too. Closing a connection with unread data in it
/// would make the system throw away what the other side has not read yet.
async fn drain(mut reader: LinkReader, limit: Duration) {
    let _ = tokio::time::timeout(limit, async { while reader.next().await.is_ok() {} }).await;
}

// ============================================================================
// Receiving
// ============================================================================

/// From the first byte to the list of files.
const INTRODUCTION_LIMIT: Duration = Duration::from_secs(30);
const MAX_ITEMS: usize = 5_000;
const MAX_MIME_BYTES: usize = 255;
const PROGRESS_INTERVAL: Duration = Duration::from_millis(150);

/// Handles one incoming connection from start to end.
async fn serve(core: &NexSendCore, stream: TcpStream, save_dir: &Path, undecided: &Semaphore) {
    let opened = tokio::time::timeout(INTRODUCTION_LIMIT, async {
        let (link, sender) = Link::accept(stream).await?;
        let info = EndpointInfo::decode(&sender.endpoint_info);
        let name = info
            .as_ref()
            .and_then(|info| info.name.clone())
            .filter(|name| !name.trim().is_empty())
            .unwrap_or(sender.endpoint_name);
        let Link { mut reader, mut writer, keys } = link;
        let introduction = wait_for_introduction(&mut reader, &mut writer).await?;
        Ok::<_, LinkError>((
            reader,
            writer,
            keys.pin(),
            readable_name(&name),
            info.map_or(DeviceKind::Unknown, |info| info.kind),
            introduction,
        ))
    })
    .await;
    let (reader, mut writer, pin, name, kind, introduction) = match opened {
        Ok(Ok(opened)) => opened,
        Ok(Err(err)) => {
            tracing::debug!(%err, "Quick Share connection ended before an offer");
            return;
        }
        Err(_) => {
            tracing::debug!("Quick Share connection made no offer in time");
            return;
        }
    };
    let sender = DeviceProfile {
        device_id: device_id_for_name(&name),
        display_name: name,
        avatar_icon: "quickshare_compat".to_string(),
        form_factor: kind.form_factor(),
        platform: if kind == DeviceKind::Computer {
            DevicePlatform::Windows
        } else {
            DevicePlatform::Android
        },
        public_key_hex: String::new(),
    };

    // The user may have switched this off, or hidden the device, since the connection began.
    let is_wanted = is_receiving(core)
        && core.effective_visibility(now_unix_ms()) == VisibilityMode::Everyone;
    let prepared = match undecided.try_acquire() {
        Ok(waiting) if is_wanted => {
            Offer::prepare(core, introduction, save_dir).map(|offer| (offer, waiting))
        }
        _ => Err(ShareAnswer::Reject),
    };
    let (offer, waiting) = match prepared {
        Ok(prepared) => prepared,
        Err(answer) => {
            let _ = writer.send_share(&ShareFrame::Response(answer)).await;
            writer.close().await;
            drain(reader, Duration::from_secs(2)).await;
            return;
        }
    };
    offer.run(core, reader, writer, sender, pin, save_dir, waiting).await;
}

/// Exchanges the account check, which always ends with "unknown", and waits for the file list.
async fn wait_for_introduction(
    reader: &mut LinkReader,
    writer: &mut LinkWriter,
) -> Result<Introduction, LinkError> {
    writer
        .send_share(&ShareFrame::PairedKeyEncryption {
            secret_id_hash: random_bytes::<6>().to_vec(),
            signed_data: random_bytes::<72>().to_vec(),
            qr_signature: None,
        })
        .await?;
    loop {
        match reader.next().await? {
            Received::Bytes { data, .. } => match ShareFrame::decode(&data)? {
                ShareFrame::PairedKeyEncryption { .. } => {
                    writer.send_share(&ShareFrame::PairedKeyResult).await?;
                }
                ShareFrame::Introduction(introduction) => return Ok(introduction),
                ShareFrame::Cancel => return Err(LinkError::Closed),
                _ => {}
            },
            Received::Ping => writer.keep_alive(true).await?,
            Received::Disconnected => return Err(LinkError::Closed),
            _ => {}
        }
    }
}

struct OfferedFile {
    file_id: String,
    relative_path: String,
    mime_type: String,
    size: u64,
}

struct OfferedText {
    file_id: String,
    size: u64,
}

/// What the sender wants to send, checked and with names that are safe to use here.
struct Offer {
    files: HashMap<i64, OfferedFile>,
    texts: HashMap<i64, OfferedText>,
    manifests: Vec<TransferItemManifest>,
    text_preview: Option<String>,
}

impl Offer {
    fn prepare(
        core: &NexSendCore,
        introduction: Introduction,
        save_dir: &Path,
    ) -> Result<Self, ShareAnswer> {
        let item_count = introduction.files.len() + introduction.texts.len();
        if item_count == 0 {
            // For example the password of a Wi-Fi network.
            return Err(ShareAnswer::UnsupportedType);
        }
        let mut offer = Self {
            files: HashMap::new(),
            texts: HashMap::new(),
            manifests: Vec::with_capacity(item_count),
            text_preview: None,
        };
        let empty_hash = compute_blake3_hex(&[]);
        let mut total_file_bytes = 0u64;
        for (index, file) in introduction.files.into_iter().enumerate() {
            let size = u64::try_from(file.size).map_err(|_| ShareAnswer::Reject)?;
            total_file_bytes = total_file_bytes.checked_add(size).ok_or(ShareAnswer::Reject)?;
            let file_id = format!("qs-{index}");
            let relative_path = safe_relative_path(&file.parent_folder, &file.name, index);
            let is_usable = (1..=MAX_MIME_BYTES).contains(&file.mime_type.trim().len());
            let mime_type = if !is_usable {
                "application/octet-stream".to_string()
            } else {
                file.mime_type
            };
            let content_kind =
                if mime_type.starts_with("image/") || mime_type.starts_with("video/") {
                    TransferContentKind::PhotoOrVideo
                } else if relative_path.contains('/') {
                    TransferContentKind::FolderItem
                } else {
                    TransferContentKind::File
                };
            offer.manifests.push(TransferItemManifest {
                file_id: file_id.clone(),
                relative_path: relative_path.clone(),
                size_bytes: size,
                mime_type: mime_type.clone(),
                content_kind,
                total_chunks: 1,
                full_file_blake3_hex: empty_hash.clone(),
                thumbnail_base64: None,
                is_executable_warning: is_executable_or_risky(&relative_path),
                modified_unix_ms: None,
            });
            let previous = offer
                .files
                .insert(file.payload_id, OfferedFile { file_id, relative_path, mime_type, size });
            if previous.is_some() {
                return Err(ShareAnswer::Reject);
            }
        }
        for (index, text) in introduction.texts.into_iter().enumerate() {
            let size = u64::try_from(text.size).map_err(|_| ShareAnswer::Reject)?;
            let file_id = format!("qs-text-{index}");
            let label = if text.kind == 2 { "Link" } else { "Text" };
            offer.manifests.push(TransferItemManifest {
                file_id: file_id.clone(),
                relative_path: if index == 0 {
                    label.to_string()
                } else {
                    format!("{label} {}", index + 1)
                },
                size_bytes: size,
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::TextOrLink,
                total_chunks: 1,
                full_file_blake3_hex: empty_hash.clone(),
                thumbnail_base64: None,
                is_executable_warning: false,
                modified_unix_ms: None,
            });
            if offer.text_preview.is_none() && !text.title.trim().is_empty() {
                offer.text_preview = Some(text.title.chars().take(300).collect());
            }
            let taken = offer.files.contains_key(&text.payload_id)
                || offer.texts.insert(text.payload_id, OfferedText { file_id, size }).is_some();
            if taken {
                return Err(ShareAnswer::Reject);
            }
        }
        if core.verify_sufficient_storage(save_dir, total_file_bytes).is_err() {
            return Err(ShareAnswer::NotEnoughSpace);
        }
        Ok(offer)
    }

    #[allow(clippy::too_many_arguments)]
    async fn run(
        self,
        core: &NexSendCore,
        mut reader: LinkReader,
        mut writer: LinkWriter,
        sender: DeviceProfile,
        pin: String,
        save_dir: &Path,
        waiting: SemaphorePermit<'_>,
    ) {
        let now = now_unix_ms();
        let transfer_id = core.next_transfer_id("qs-rx", now);
        let registered = core.handle_incoming_transfer_offer_with_code(
            &transfer_id,
            sender.clone(),
            // The name is only what the other device says about itself.
            SenderIdentityProof::Unverified,
            self.manifests.clone(),
            self.text_preview.clone(),
            TransportKind::Lan,
            512 * 1024,
            Some(SasVerification { digits: pin, emojis: Default::default() }),
            Some(save_dir),
            now,
        );
        let decision = match registered {
            Ok(_) => wait_for_decision(core, &transfer_id, &mut reader, &mut writer).await,
            Err(err) => {
                tracing::debug!(%err, "Quick Share offer refused");
                Ok(false)
            }
        };
        match decision {
            Ok(true) => {}
            Ok(false) => {
                let _ = writer.send_share(&ShareFrame::Response(ShareAnswer::Reject)).await;
                writer.close().await;
                drain(reader, Duration::from_secs(2)).await;
                return;
            }
            Err(reason) => {
                core.fail_transfer(&transfer_id, reason);
                // Nothing was agreed and nothing arrived. Keeping every such offer would let a
                // stranger fill the memory with them.
                for command in [
                    CoreCommand::DismissTransfer { transfer_id: transfer_id.clone() },
                    CoreCommand::RemoveHistoryEntry { transfer_id: transfer_id.clone() },
                ] {
                    let _ = core.dispatch(command, now_unix_ms());
                }
                writer.close().await;
                return;
            }
        }
        drop(waiting);

        let mut receiving = Receiving::new(self, &sender.display_name, core, &transfer_id, save_dir);
        let outcome = receiving.run(&mut reader, &mut writer).await;
        match outcome {
            Ok(()) => {
                let saved = std::mem::take(&mut receiving.saved);
                core.finalize_received_transfer(&transfer_id, saved, now_unix_ms());
            }
            Err(err) => {
                receiving.discard_unfinished().await;
                // Changes nothing if the user cancelled.
                core.fail_transfer(&transfer_id, err.user_message());
                let _ = writer.send_share(&ShareFrame::Cancel).await;
            }
        }
        writer.close().await;
        drain(reader, Duration::from_secs(3)).await;
    }
}

const SENDER_CANCELLED: &str = "Cancelled by sender";

/// `Ok(true)` means accept. An error means that the sender is gone.
async fn wait_for_decision(
    core: &NexSendCore,
    transfer_id: &str,
    reader: &mut LinkReader,
    writer: &mut LinkWriter,
) -> Result<bool, &'static str> {
    let decision = core.wait_for_incoming_transfer_decision(transfer_id);
    tokio::pin!(decision);
    let mut keep_alive = keep_alive_timer();
    let mut state_check = tokio::time::interval(Duration::from_secs(1));
    state_check.set_missed_tick_behavior(MissedTickBehavior::Delay);
    loop {
        tokio::select! {
            _ = state_check.tick() => {
                if !is_receiving(core) {
                    return Err("Quick Share was turned off.");
                }
            }
            choice = &mut decision => return Ok(choice != ReceiverDecisionChoice::Decline),
            _ = keep_alive.tick() => {
                writer.keep_alive(false).await.map_err(|_| SENDER_CANCELLED)?;
            }
            received = reader.next() => match received {
                Ok(Received::Ping) => {
                    writer.keep_alive(true).await.map_err(|_| SENDER_CANCELLED)?;
                }
                Ok(Received::Bytes { data, .. }) => {
                    if matches!(ShareFrame::decode(&data), Ok(ShareFrame::Cancel)) {
                        return Err(SENDER_CANCELLED);
                    }
                }
                // Nothing may be sent before it was accepted.
                Ok(Received::FileChunk(_)) => return Err("The sender did not wait for an answer."),
                Ok(Received::Disconnected) | Err(_) => return Err(SENDER_CANCELLED),
                Ok(_) => {}
            },
        }
    }
}

fn keep_alive_timer() -> tokio::time::Interval {
    let mut timer =
        tokio::time::interval_at(Instant::now() + KEEP_ALIVE_INTERVAL, KEEP_ALIVE_INTERVAL);
    timer.set_missed_tick_behavior(MissedTickBehavior::Delay);
    timer
}

struct OpenFile {
    staged: StagedIncomingFile,
    writer: tokio::fs::File,
    hasher: Sha256,
    received: u64,
}

/// The state of a transfer the user has accepted.
struct Receiving<'a> {
    core: &'a NexSendCore,
    transfer_id: &'a str,
    sender_name: &'a str,
    save_dir: &'a Path,
    override_dir: Option<PathBuf>,
    /// Accepted files and texts that are not complete yet.
    files: HashMap<i64, OfferedFile>,
    texts: HashMap<i64, OfferedText>,
    open: HashMap<i64, OpenFile>,
    /// Complete files, whose last and empty part may still come.
    done: HashSet<i64>,
    saved: Vec<String>,
    last_progress: Instant,
}

/// Ends a transfer with a reason the user gets to read.
fn ends(message: impl Into<String>) -> CoreError {
    CoreError::ActionUnavailable { message: message.into() }
}

/// A file that could not be written. The user gets a general explanation.
fn io_error(err: std::io::Error) -> CoreError {
    CoreError::IoError { message: err.to_string() }
}

impl<'a> Receiving<'a> {
    fn new(
        offer: Offer,
        sender_name: &'a str,
        core: &'a NexSendCore,
        transfer_id: &'a str,
        save_dir: &'a Path,
    ) -> Self {
        let (override_dir, accepted) = core.incoming_transfer_consent_options(transfer_id);
        let accepted: Option<HashSet<String>> = accepted.map(|ids| ids.into_iter().collect());
        let is_wanted = |id: &str| accepted.as_ref().is_none_or(|ids| ids.contains(id));
        let Offer { mut files, mut texts, .. } = offer;
        files.retain(|_, file| is_wanted(&file.file_id));
        texts.retain(|_, text| is_wanted(&text.file_id));
        Self {
            core,
            transfer_id,
            sender_name,
            save_dir,
            override_dir,
            files,
            texts,
            open: HashMap::new(),
            done: HashSet::new(),
            saved: Vec::new(),
            last_progress: Instant::now(),
        }
    }

    fn is_complete(&self) -> bool {
        self.files.is_empty() && self.texts.is_empty()
    }

    async fn run(&mut self, reader: &mut LinkReader, writer: &mut LinkWriter) -> CoreResult<()> {
        let lost = |err: LinkError| ends(err.to_string());
        reader.allow_large_messages();
        writer.send_share(&ShareFrame::Response(ShareAnswer::Accept)).await.map_err(lost)?;
        let limiter_core = self.core.clone();
        let limiter = AsyncBandwidthLimiter::new(move || limiter_core.max_download_bytes_per_sec());
        let mut keep_alive = keep_alive_timer();
        let mut state_check = tokio::time::interval(Duration::from_millis(250));
        state_check.set_missed_tick_behavior(MissedTickBehavior::Delay);
        let mut last_heard = Instant::now();
        while !self.is_complete() {
            let is_paused = matches!(
                self.core.transfer_pause_state(self.transfer_id, None),
                Some((TransferStatus::Paused, _))
            );
            tokio::select! {
                _ = keep_alive.tick() => writer.keep_alive(false).await.map_err(lost)?,
                _ = state_check.tick() => {
                    if self.core.is_transfer_stopped(self.transfer_id) {
                        return Err(ends("Cancelled"));
                    }
                    if is_paused {
                        last_heard = Instant::now();
                    } else if last_heard.elapsed() > SILENCE_LIMIT {
                        return Err(ends("The other device stopped responding."));
                    }
                }
                // While paused nothing is read, which makes the sender wait.
                received = reader.next(), if !is_paused => {
                    last_heard = Instant::now();
                    match received {
                        Ok(Received::FileChunk(chunk)) => {
                            // A low speed limit must not look like a lost connection.
                            let waiting = limiter.consume(chunk.body.len() as u64);
                            tokio::pin!(waiting);
                            loop {
                                tokio::select! {
                                    biased;
                                    _ = &mut waiting => break,
                                    _ = until_stopped(self.core, self.transfer_id) => {
                                        return Err(ends("Cancelled"));
                                    }
                                    _ = keep_alive.tick() => {
                                        writer.keep_alive(false).await.map_err(lost)?;
                                    }
                                }
                            }
                            self.take_file_chunk(chunk).await?;
                            last_heard = Instant::now();
                        }
                        Ok(Received::Bytes { id, data }) => self.take_bytes(id, data)?,
                        Ok(Received::Ping) => writer.keep_alive(true).await.map_err(lost)?,
                        Ok(Received::PayloadStopped { .. }) => return Err(ends(SENDER_CANCELLED)),
                        Ok(Received::Disconnected) | Err(LinkError::Closed) => {
                            return self.finish_after_disconnect().await;
                        }
                        Ok(Received::Nothing) => {}
                        Err(err) => return Err(lost(err)),
                    }
                }
            }
        }
        Ok(())
    }

    async fn take_file_chunk(&mut self, chunk: PayloadChunk) -> CoreResult<()> {
        let Some(offered) = self.files.get(&chunk.id) else {
            // A file the user did not select, or the end mark of one that is already complete.
            return Ok(());
        };
        if !self.open.contains_key(&chunk.id) {
            let staged = prepare_incoming_part_file(
                self.core,
                self.save_dir,
                self.override_dir.clone(),
                self.sender_name,
                &offered.mime_type,
                &offered.relative_path,
                "qs",
            )
            .await?;
            let writer = tokio::fs::File::create(&staged.part_path)
                .await
                .map_err(io_error)?;
            self.open.insert(
                chunk.id,
                OpenFile { staged, writer, hasher: Sha256::new(), received: 0 },
            );
        }
        let open = self.open.get_mut(&chunk.id).expect("inserted above");
        if u64::try_from(chunk.offset) != Ok(open.received) {
            return Err(ends("Part of a file is missing."));
        }
        let received = open.received + chunk.body.len() as u64;
        // The user agreed to this size, and the free space was checked for it.
        if received > offered.size {
            return Err(ends("The sender sent more than announced."));
        }
        if !chunk.body.is_empty() {
            open.writer.write_all(&chunk.body).await.map_err(io_error)?;
            open.hasher.update(&chunk.body);
            open.received = received;
        }
        if self.last_progress.elapsed() >= PROGRESS_INTERVAL {
            self.last_progress = Instant::now();
            self.core.set_transfer_live_bytes(
                self.transfer_id,
                &offered.file_id,
                received,
                now_unix_ms(),
            );
        }
        if chunk.is_last {
            self.finish_file(chunk.id).await?;
        }
        Ok(())
    }

    async fn finish_file(&mut self, id: i64) -> CoreResult<()> {
        let Some(mut open) = self.open.remove(&id) else {
            return Ok(());
        };
        let Some(offered) = self.files.get(&id) else {
            return Ok(());
        };
        let is_whole = open.received == offered.size;
        let flushed = open.writer.flush().await;
        drop(open.writer);
        if !is_whole || flushed.is_err() {
            let _ = tokio::fs::remove_file(&open.staged.part_path).await;
            return Err(ends(if is_whole {
                "A file could not be saved."
            } else {
                "A file arrived incomplete."
            }));
        }
        let sha256 = hex::encode(open.hasher.finalize());
        let path =
            finalize_incoming_part_file(self.core, &open.staged, open.received, Some(&sha256)).await?;
        self.saved.push(path.display().to_string());
        self.core.ingest_transfer_chunk_preverified(
            self.transfer_id,
            &offered.file_id,
            0,
            now_unix_ms(),
        )?;
        self.files.remove(&id);
        self.done.insert(id);
        Ok(())
    }

    fn take_bytes(&mut self, id: i64, data: Vec<u8>) -> CoreResult<()> {
        let Some(text) = self.texts.remove(&id) else {
            return match ShareFrame::decode(&data) {
                Ok(ShareFrame::Cancel) => Err(ends(SENDER_CANCELLED)),
                _ => Ok(()),
            };
        };
        if data.len() as u64 != text.size {
            tracing::debug!("Quick Share text has another size than announced");
        }
        let content = String::from_utf8(data)
            .map_err(|_| ends("The text could not be read."))?;
        self.core.notify_incoming_text_received(
            self.sender_name.to_string(),
            content,
            None,
            now_unix_ms(),
        );
        self.core.ingest_transfer_chunk_preverified(
            self.transfer_id,
            &text.file_id,
            0,
            now_unix_ms(),
        )?;
        self.done.insert(id);
        Ok(())
    }

    /// The sender closed the connection. Files of which every byte is here count as received,
    /// and empty files are created even if the sender never mentioned them again.
    async fn finish_after_disconnect(&mut self) -> CoreResult<()> {
        let is_whole = |receiving: &Self, id: &i64, size: u64| match receiving.open.get(id) {
            Some(open) => open.received == size,
            None => size == 0,
        };
        let everything_here = self.texts.is_empty()
            && !self.saved_nothing_yet()
            && self.files.iter().all(|(id, file)| is_whole(self, id, file.size));
        if !everything_here {
            return Err(ends("The connection was closed before everything had arrived."));
        }
        let ids: Vec<i64> = self.files.keys().copied().collect();
        for id in ids {
            let empty_end = PayloadChunk {
                id,
                kind: PayloadKind::File,
                total_size: 0,
                offset: self.open.get(&id).map_or(0, |open| open.received as i64),
                is_last: true,
                body: Vec::new(),
                file_name: String::new(),
                parent_folder: String::new(),
            };
            self.take_file_chunk(empty_end).await?;
        }
        Ok(())
    }

    /// Whether the sender left without sending anything at all.
    fn saved_nothing_yet(&self) -> bool {
        self.done.is_empty() && self.open.is_empty()
    }

    async fn discard_unfinished(&mut self) {
        for (_, open) in self.open.drain() {
            drop(open.writer);
            let _ = tokio::fs::remove_file(&open.staged.part_path).await;
        }
    }
}

/// Turns the name and folder a sender chose into a path that is valid and safe on every system.
fn safe_relative_path(folder: &str, name: &str, index: usize) -> String {
    let name = safe_segment(name).unwrap_or_else(|| format!("file-{}", index + 1));
    if folder.trim().is_empty() {
        return name;
    }
    let folders: Option<Vec<String>> = folder
        .split(['/', '\\'])
        .filter(|part| !part.trim().is_empty() && *part != ".")
        .map(|part| if part == ".." { None } else { safe_segment(part) })
        .collect();
    folders
        .map(|parts| format!("{}/{name}", parts.join("/")))
        .and_then(|path| sanitize_relative_path(&path).ok())
        .unwrap_or(name)
}

fn safe_segment(raw: &str) -> Option<String> {
    const MAX_BYTES: usize = 180;
    let replaced: String = raw
        .chars()
        .map(|c| if c.is_control() || "<>:\"/\\|?*".contains(c) { '_' } else { c })
        .collect();
    let mut text = replaced.trim().to_string();
    if text.chars().all(|c| c == '.' || c.is_whitespace()) {
        return None;
    }
    if text.len() > MAX_BYTES {
        // Shorten the name but keep its extension.
        let extension = match text.rfind('.') {
            Some(at) if text.len() - at <= 16 => text.split_off(at),
            _ => String::new(),
        };
        let mut end = text.len().min(MAX_BYTES - extension.len());
        while !text.is_char_boundary(end) {
            end -= 1;
        }
        text.truncate(end);
        text.push_str(&extension);
    }
    // A name Windows reserves, such as "CON.txt", becomes "_CON.txt".
    sanitize_relative_path(&text).or_else(|_| sanitize_relative_path(&format!("_{text}"))).ok()
}

// ============================================================================
// Sending
// ============================================================================

const CONNECT_LIMIT: Duration = Duration::from_secs(10);
const HANDSHAKE_LIMIT: Duration = Duration::from_secs(20);
/// How long the person at the other device may think about it.
const ANSWER_LIMIT: Duration = Duration::from_secs(120);
/// How long the other device may take to hang up after it has received everything.
const FINISH_LIMIT: Duration = Duration::from_secs(if cfg!(test) { 2 } else { 60 });
/// How long a part that is on its way may take to finish after the user cancelled.
const CANCEL_LIMIT: Duration = Duration::from_secs(2);
/// The part size of the other implementations, and a smaller one while a speed limit is set.
const CHUNK_BYTES: usize = 512 * 1024;
const CHUNK_BYTES_LIMITED: usize = 64 * 1024;
/// A longer text is better sent as a file.
const MAX_TEXT_BYTES: usize = 1024 * 1024;

struct FileToSend {
    file_id: String,
    path: PathBuf,
    payload_id: i64,
    size: u64,
    name: String,
    folder: String,
}

enum Content<'a> {
    Files(Vec<FileToSend>),
    Text { payload_id: i64, text: &'a str },
}

/// Sends files; the returned error has already been reported on the transfer.
pub(crate) async fn send_files(
    core: &NexSendCore,
    target: &PeerTransferTarget,
    transfer_id: &str,
    files: &[OutgoingFileSpec],
) -> CoreResult<CompletedLanTransfer> {
    let outcome = async {
        let (to_send, manifests, introduction) = describe_files(files).await?;
        if to_send.is_empty() {
            return Err(CoreError::ActionUnavailable {
                message: "There are no files to send. Quick Share cannot send empty folders.".into(),
            });
        }
        let content = Content::Files(to_send);
        send(core, target, transfer_id, manifests, introduction, content).await
    }
    .await;
    report(core, transfer_id, outcome)
}

pub(crate) async fn send_text(
    core: &NexSendCore,
    target: &PeerTransferTarget,
    transfer_id: &str,
    text: &str,
) -> CoreResult<CompletedLanTransfer> {
    let outcome = async {
        if text.is_empty() || text.len() > MAX_TEXT_BYTES {
            return Err(CoreError::ActionUnavailable {
                message: "This text is empty or too long for Quick Share. Send it as a file.".into(),
            });
        }
        let payload_id = rand::random();
        let is_link = is_single_link(text);
        let introduction = Introduction {
            texts: vec![SharedText {
                title: text.chars().take(60).collect(),
                kind: if is_link { 2 } else { 1 },
                payload_id,
                size: text.len() as i64,
                id: random_item_id(),
            }],
            ..Introduction::default()
        };
        let manifest = TransferItemManifest {
            file_id: "text".into(),
            relative_path: if is_link { "Link" } else { "Text" }.into(),
            size_bytes: text.len() as u64,
            mime_type: "text/plain".into(),
            content_kind: TransferContentKind::TextOrLink,
            total_chunks: 1,
            full_file_blake3_hex: compute_blake3_hex(text.as_bytes()),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: None,
        };
        let content = Content::Text { payload_id, text };
        send(core, target, transfer_id, vec![manifest], introduction, content).await
    }
    .await;
    report(core, transfer_id, outcome)
}

fn report(
    core: &NexSendCore,
    transfer_id: &str,
    outcome: CoreResult<CompletedLanTransfer>,
) -> CoreResult<CompletedLanTransfer> {
    match &outcome {
        Ok(_) => core.complete_outgoing_transfer(transfer_id, now_unix_ms()),
        // Changes nothing if the user cancelled.
        Err(err) => core.fail_transfer(transfer_id, err.user_message()),
    }
    outcome
}

/// Zero stands for "none".
fn random_item_id() -> i64 {
    rand::random::<i64>().unsigned_abs().clamp(1, i64::MAX as u64) as i64
}

/// Quick Share refuses a folder with two dots in a row. Other forbidden characters cannot occur.
fn path_for_quick_share(path: &str) -> String {
    path.replace("..", "__")
}

fn is_single_link(text: &str) -> bool {
    let text = text.trim();
    (text.starts_with("https://") || text.starts_with("http://"))
        && !text.chars().any(char::is_whitespace)
}

fn file_kind(mime: &str, name: &str) -> i32 {
    let is_app = name.to_ascii_lowercase().ends_with(".apk");
    match mime.split('/').next().unwrap_or_default() {
        _ if is_app => 3,
        "image" => 1,
        "video" => 2,
        "audio" => 4,
        _ => 0,
    }
}

async fn describe_files(
    specs: &[OutgoingFileSpec],
) -> CoreResult<(Vec<FileToSend>, Vec<TransferItemManifest>, Introduction)> {
    let mut files = Vec::new();
    let mut manifests = Vec::new();
    let mut introduction = Introduction::default();
    let no_hash = compute_blake3_hex(&[]);
    for spec in specs {
        if spec.content_kind == TransferContentKind::Directory {
            continue;
        }
        let relative_path = sanitize_relative_path(&spec.relative_path)?;
        let metadata = tokio::fs::metadata(&spec.local_disk_path)
            .await
            .map_err(|e| CoreError::IoError { message: e.to_string() })?;
        let shown_path = path_for_quick_share(&relative_path);
        let (folder, name) = match shown_path.rsplit_once('/') {
            Some((folder, name)) => (folder.to_string(), name.to_string()),
            None => (String::new(), shown_path.clone()),
        };
        let payload_id = loop {
            let id: i64 = rand::random();
            if files.iter().all(|f: &FileToSend| f.payload_id != id) {
                break id;
            }
        };
        introduction.files.push(SharedFile {
            name: name.clone(),
            kind: file_kind(&spec.mime_type, &name),
            payload_id,
            size: metadata.len() as i64,
            mime_type: spec.mime_type.clone(),
            parent_folder: folder.clone(),
            id: random_item_id(),
        });
        manifests.push(TransferItemManifest {
            file_id: spec.file_id.clone(),
            relative_path: relative_path.clone(),
            size_bytes: metadata.len(),
            mime_type: spec.mime_type.clone(),
            content_kind: spec.content_kind,
            total_chunks: 1,
            // The protocol checks every message by itself and has no place for a file hash.
            full_file_blake3_hex: no_hash.clone(),
            thumbnail_base64: None,
            is_executable_warning: is_executable_or_risky(&relative_path),
            modified_unix_ms: None,
        });
        files.push(FileToSend {
            file_id: spec.file_id.clone(),
            path: spec.local_disk_path.clone(),
            payload_id,
            size: metadata.len(),
            name,
            folder,
        });
    }
    Ok((files, manifests, introduction))
}

fn cancelled() -> CoreError {
    CoreError::ActionUnavailable { message: "Transfer cancelled by sender.".into() }
}

fn link_error(err: LinkError) -> CoreError {
    CoreError::ActionUnavailable { message: err.to_string() }
}

fn unreachable(peer: &DeviceProfile) -> CoreError {
    CoreError::ActionUnavailable {
        message: format!(
            "Couldn't reach {}. Keep Quick Share open on it and both devices on the same network.",
            peer.display_name
        ),
    }
}

async fn send(
    core: &NexSendCore,
    target: &PeerTransferTarget,
    transfer_id: &str,
    manifests: Vec<TransferItemManifest>,
    introduction: Introduction,
    content: Content<'_>,
) -> CoreResult<CompletedLanTransfer> {
    let address = parse_endpoint(&target.endpoint).ok_or_else(|| CoreError::ConnectionFailed {
        detail: format!("Invalid Quick Share address '{}'", target.endpoint),
    })?;
    let peer = target
        .device_id
        .as_deref()
        .and_then(|id| core.discovered_peer(id).map(|d| d.profile))
        .unwrap_or_else(|| DeviceProfile {
            device_id: target.device_id.clone().unwrap_or_else(|| format!("QS-{}", address.ip())),
            display_name: target
                .display_name
                .clone()
                .unwrap_or_else(|| "Quick Share device".into()),
            avatar_icon: "quickshare_compat".into(),
            form_factor: DeviceFormFactor::Phone,
            platform: DevicePlatform::Android,
            public_key_hex: String::new(),
        });
    let total_bytes = manifests.iter().map(|m| m.size_bytes).sum();
    core.register_outgoing_transfer_with_chunk_size(
        transfer_id,
        &peer,
        TransportKind::Lan,
        manifests,
        CHUNK_BYTES as u32,
        now_unix_ms(),
    );

    let stream = tokio::select! {
        connected = tokio::time::timeout(CONNECT_LIMIT, crate::local_routes::connect_tcp(address)) => {
            connected
                .map_err(|_| unreachable(&peer))?
                .map_err(|_| unreachable(&peer))?
        }
        _ = until_stopped(core, transfer_id) => return Err(cancelled()),
    };
    let own = core.local_identity().profile;
    let own_id = random_endpoint_id();
    let introducing = Introducing {
        endpoint_id: own_id.iter().map(|b| char::from(*b)).collect(),
        endpoint_info: EndpointInfo {
            kind: DeviceKind::of(own.form_factor),
            name: Some(own.display_name.clone()),
            qr_data: None,
        }
        .encode(),
        endpoint_name: own.display_name,
    };
    let link = tokio::select! {
        link = tokio::time::timeout(HANDSHAKE_LIMIT, Link::connect(stream, &introducing)) => {
            link.map_err(|_| link_error(LinkError::TimedOut))?.map_err(link_error)?
        }
        _ = until_stopped(core, transfer_id) => return Err(cancelled()),
    };
    let Link { reader, writer, keys } = link;
    let pin = keys.pin();
    core.set_transfer_verification_code(transfer_id, Some(pin.clone()), now_unix_ms());
    let qr_signature = core
        .quickshare_qr()
        .filter(|qr| qr.was_scanned_by(&target.endpoint))
        .map(|qr| qr.key.sign(&keys.auth_string));

    let (events, incoming) = mpsc::channel(32);
    let mut sending = Sending {
        core,
        transfer_id,
        writer,
        incoming,
        keep_alive: keep_alive_timer(),
        last_progress: Instant::now(),
        content_ids: match &content {
            Content::Files(files) => files.iter().map(|f| f.payload_id).collect(),
            Content::Text { payload_id, .. } => HashSet::from([*payload_id]),
        },
        is_cut_off: false,
    };
    let reading = tokio::spawn(read_events(reader, events));
    let outcome = sending.run(introduction, content, qr_signature).await;
    let Sending { mut writer, mut incoming, is_cut_off, .. } = sending;
    if is_cut_off {
        drop(writer);
    } else {
        if outcome.is_err() {
            let _ = writer.send_share(&ShareFrame::Cancel).await;
        }
        writer.close().await;
    }
    // Lets the other device read everything before the connection goes away.
    let _ = tokio::time::timeout(Duration::from_secs(3), async {
        while incoming.recv().await.is_some() {}
    })
    .await;
    reading.abort();
    outcome?;
    Ok(CompletedLanTransfer {
        transfer_id: transfer_id.to_string(),
        peer_profile: peer,
        sas: SasVerification { digits: pin, emojis: Default::default() },
        saved_files: Vec::new(),
        total_bytes,
    })
}

async fn until_stopped(core: &NexSendCore, transfer_id: &str) {
    while !core.is_transfer_stopped(transfer_id) {
        tokio::time::sleep(Duration::from_millis(200)).await;
    }
}

enum Event {
    Share(ShareFrame),
    Ping,
    /// A sign of life without meaning for the transfer.
    Alive,
    /// The other device gave up on one payload.
    Stopped { id: i64, is_error: bool },
    /// The other device said goodbye or closed the connection properly.
    Closed,
    Failed(LinkError),
}

/// Reads all the time, so that a "cancel" is noticed while a large part is being sent.
async fn read_events(mut reader: LinkReader, events: mpsc::Sender<Event>) {
    loop {
        let event = match reader.next().await {
            Ok(Received::Bytes { data, .. }) => match ShareFrame::decode(&data) {
                Ok(frame) => Event::Share(frame),
                Err(_) => Event::Alive,
            },
            Ok(Received::Ping) => Event::Ping,
            Ok(Received::PayloadStopped { id, is_error }) => Event::Stopped { id, is_error },
            Ok(Received::Disconnected) | Err(LinkError::Closed) => Event::Closed,
            Ok(_) => Event::Alive,
            Err(err) => Event::Failed(err),
        };
        let is_final = matches!(event, Event::Closed | Event::Failed(_));
        if events.send(event).await.is_err() || is_final {
            break;
        }
    }
    drain(reader, Duration::from_secs(3)).await;
}

struct Sending<'a> {
    core: &'a NexSendCore,
    transfer_id: &'a str,
    writer: LinkWriter,
    incoming: mpsc::Receiver<Event>,
    keep_alive: tokio::time::Interval,
    last_progress: Instant,
    /// The payloads that carry the files or the text.
    content_ids: HashSet<i64>,
    /// A message was sent only in part, so nothing more can be said on this connection.
    is_cut_off: bool,
}

impl Sending<'_> {
    async fn run(
        &mut self,
        introduction: Introduction,
        content: Content<'_>,
        qr_signature: Option<Vec<u8>>,
    ) -> CoreResult<()> {
        self.share(&ShareFrame::PairedKeyEncryption {
            secret_id_hash: random_bytes::<6>().to_vec(),
            signed_data: random_bytes::<72>().to_vec(),
            qr_signature,
        })
        .await?;
        loop {
            match self.next_frame(HANDSHAKE_LIMIT).await? {
                ShareFrame::PairedKeyEncryption { .. } => {
                    self.share(&ShareFrame::PairedKeyResult).await?;
                }
                ShareFrame::PairedKeyResult => break,
                _ => {}
            }
        }
        self.share(&ShareFrame::Introduction(introduction)).await?;
        let answer = loop {
            if let ShareFrame::Response(answer) = self.next_frame(ANSWER_LIMIT).await? {
                break answer;
            }
        };
        let refusal = match answer {
            ShareAnswer::Accept => None,
            ShareAnswer::Reject => Some("The other device declined the transfer."),
            ShareAnswer::NotEnoughSpace => Some("The other device does not have enough free space."),
            ShareAnswer::UnsupportedType => Some("The other device cannot receive this kind of item."),
            ShareAnswer::TimedOut => Some("Nobody answered on the other device."),
            ShareAnswer::Unknown => Some("The other device gave an unknown answer."),
        };
        if let Some(message) = refusal {
            return Err(CoreError::ActionUnavailable { message: message.into() });
        }

        match content {
            Content::Files(files) => {
                for file in &files {
                    self.send_file(file).await?;
                }
            }
            Content::Text { payload_id, text } => {
                self.writer
                    .send_bytes(payload_id, text.as_bytes())
                    .await
                    .map_err(link_error)?;
            }
        }
        self.wait_for_goodbye().await
    }

    async fn share(&mut self, frame: &ShareFrame) -> CoreResult<()> {
        self.writer.send_share(frame).await.map_err(link_error)
    }

    /// Waits for the next message of the other device and keeps the connection alive meanwhile.
    async fn next_frame(&mut self, limit: Duration) -> CoreResult<ShareFrame> {
        let deadline = Instant::now() + limit;
        loop {
            tokio::select! {
                _ = tokio::time::sleep_until(deadline) => return Err(link_error(LinkError::TimedOut)),
                _ = until_stopped(self.core, self.transfer_id) => return Err(cancelled()),
                _ = self.keep_alive.tick() => {
                    self.writer.keep_alive(false).await.map_err(link_error)?;
                }
                event = self.incoming.recv() => {
                    if let Some(frame) = self.handle(event).await? {
                        return Ok(frame);
                    }
                }
            }
        }
    }

    /// Turns everything that ends the transfer into an error.
    async fn handle(&mut self, event: Option<Event>) -> CoreResult<Option<ShareFrame>> {
        let stopped = || CoreError::ActionUnavailable {
            message: "The other device cancelled the transfer.".into(),
        };
        match event {
            Some(Event::Share(ShareFrame::Cancel)) => Err(stopped()),
            // Says nothing about the transfer if it is about one of the short messages.
            Some(Event::Stopped { id, .. }) if !self.content_ids.contains(&id) => Ok(None),
            Some(Event::Stopped { is_error: true, .. }) => Err(CoreError::ActionUnavailable {
                message: "The other device could not save what was sent.".into(),
            }),
            Some(Event::Stopped { .. }) => Err(stopped()),
            Some(Event::Share(frame)) => Ok(Some(frame)),
            Some(Event::Ping) => {
                self.writer.keep_alive(true).await.map_err(link_error)?;
                Ok(None)
            }
            Some(Event::Alive) => Ok(None),
            Some(Event::Closed) | None => Err(link_error(LinkError::Closed)),
            Some(Event::Failed(err)) => Err(link_error(err)),
        }
    }

    /// Deals with everything that has arrived, without waiting.
    async fn handle_arrived(&mut self) -> CoreResult<()> {
        while let Ok(event) = self.incoming.try_recv() {
            self.handle(Some(event)).await?;
        }
        Ok(())
    }

    async fn send_file(&mut self, file: &FileToSend) -> CoreResult<()> {
        let io_error = |e: std::io::Error| CoreError::IoError { message: e.to_string() };
        let mut source = tokio::fs::File::open(&file.path).await.map_err(io_error)?;
        let limiter_core = self.core.clone();
        let limiter = AsyncBandwidthLimiter::new(move || limiter_core.max_upload_bytes_per_sec());
        let mut sent = 0u64;
        while sent < file.size {
            self.wait_while_paused(&file.file_id).await?;
            self.handle_arrived().await?;
            let chunk_len =
                if limiter.current_limit_bps() > 0 { CHUNK_BYTES_LIMITED } else { CHUNK_BYTES };
            let wanted = usize::try_from(file.size - sent).unwrap_or(usize::MAX).min(chunk_len);
            let mut body = vec![0u8; wanted];
            let mut filled = 0;
            while filled < wanted {
                match source.read(&mut body[filled..]).await.map_err(io_error)? {
                    0 => {
                        return Err(CoreError::ActionUnavailable {
                            message: format!("\"{}\" became shorter while it was sent.", file.name),
                        });
                    }
                    n => filled += n,
                }
            }
            limiter.consume(wanted as u64).await;
            self.send_part(file, sent, false, body).await?;
            sent += wanted as u64;
            if self.last_progress.elapsed() >= PROGRESS_INTERVAL || sent == file.size {
                self.last_progress = Instant::now();
                self.core.set_transfer_live_bytes(
                    self.transfer_id,
                    &file.file_id,
                    sent,
                    now_unix_ms(),
                );
            }
        }
        // An empty part marks the end of the file.
        self.send_part(file, sent, true, Vec::new()).await?;
        let _ = self.core.mark_outgoing_chunk_acked(
            self.transfer_id,
            &file.file_id,
            0,
            file.size,
            now_unix_ms(),
        );
        Ok(())
    }

    async fn send_part(
        &mut self,
        file: &FileToSend,
        offset: u64,
        is_last: bool,
        body: Vec<u8>,
    ) -> CoreResult<()> {
        let frame = OfflineFrame::Payload(PayloadChunk {
            id: file.payload_id,
            kind: PayloadKind::File,
            total_size: file.size as i64,
            offset: offset as i64,
            is_last,
            body,
            file_name: file.name.clone(),
            parent_folder: file.folder.clone(),
        });
        let (sent, was_stopped) = {
            let sending = tokio::time::timeout(SILENCE_LIMIT, self.writer.send(&frame));
            tokio::pin!(sending);
            tokio::select! {
                sent = &mut sending => (sent, false),
                // A part that is cut off would keep the other device from reading "cancelled".
                _ = until_stopped(self.core, self.transfer_id) => {
                    (tokio::time::timeout(CANCEL_LIMIT, sending).await.and_then(|sent| sent), true)
                }
            }
        };
        self.is_cut_off = !matches!(sent, Ok(Ok(())));
        if was_stopped {
            return Err(cancelled());
        }
        match sent {
            Ok(Ok(())) => Ok(()),
            Ok(Err(err)) => {
                // The reason may have arrived just before the connection went away.
                self.handle_arrived().await?;
                Err(link_error(err))
            }
            Err(_) => Err(link_error(LinkError::TimedOut)),
        }
    }

    async fn wait_while_paused(&mut self, file_id: &str) -> CoreResult<()> {
        let waiting = self.core.wait_while_paused_or_cancelled(self.transfer_id, file_id);
        tokio::pin!(waiting);
        loop {
            tokio::select! {
                biased;
                state = &mut waiting => return state.map_err(|_| cancelled()),
                _ = self.keep_alive.tick() => {
                    self.writer.keep_alive(false).await.map_err(link_error)?;
                }
            }
        }
    }

    /// The other device hangs up once everything is saved. Going first would be wrong: Quick
    /// Share for Windows then reports a failure. If it stays silent nobody knows whether
    /// everything arrived, so this must not be reported as delivered. A plain close counts:
    /// closing with unread data resets the connection instead, and that is an error.
    async fn wait_for_goodbye(&mut self) -> CoreResult<()> {
        let deadline = Instant::now() + FINISH_LIMIT;
        loop {
            tokio::select! {
                _ = tokio::time::sleep_until(deadline) => {
                    self.writer.say_goodbye().await;
                    // Nothing can be sent on this connection anymore.
                    self.is_cut_off = true;
                    return Err(CoreError::ActionUnavailable {
                        message: "The other device did not confirm that everything arrived.".into(),
                    });
                }
                _ = until_stopped(self.core, self.transfer_id) => return Err(cancelled()),
                // Only answers go out now. Anything more could cross with the other device hanging
                // up, which would turn its proper goodbye into a connection error.
                event = self.incoming.recv() => match event {
                    None | Some(Event::Closed) => return Ok(()),
                    event => {
                        self.handle(event).await?;
                    }
                },
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::boundary::CoreEvent;
    use crate::protocol::TransferControlAction;
    use crate::protocol_adapter::{ProtocolRegistry, QuickShareAdapter};
    use crate::settings::{AppSettings, QuickSaveMode};
    use p256::ecdsa::signature::Verifier;
    use tokio::sync::{broadcast, watch};

    // Messages of the protocol

    #[test]
    fn numbers_use_the_standard_wire_format() {
        // The example from the Protocol Buffers documentation: field 1 = 150.
        assert_eq!(Writer::new().int(1, 150).finish(), [0x08, 0x96, 0x01]);
        // Negative numbers always take ten bytes.
        let minus_one = Writer::new().int(1, -1).finish();
        assert_eq!(minus_one.len(), 11);
        let mut reader = Reader::new(&minus_one);
        assert_eq!(reader.next().unwrap().unwrap().1.int(), Ok(-1));
        // Field 2 = "testing", also from the documentation.
        assert_eq!(
            Writer::new().string(2, "testing").finish(),
            [0x12, 0x07, 0x74, 0x65, 0x73, 0x74, 0x69, 0x6e, 0x67]
        );
    }

    fn every_offline_frame() -> Vec<OfflineFrame> {
        vec![
            OfflineFrame::ConnectionRequest {
                endpoint_id: "aB3d".into(),
                endpoint_name: "Ada's phone".into(),
                endpoint_info: vec![2; 30],
            },
            OfflineFrame::ConnectionResponse { accepted: true, os: 3 },
            OfflineFrame::ConnectionResponse { accepted: false, os: 1 },
            OfflineFrame::Payload(PayloadChunk {
                id: -9_000_000_000,
                kind: PayloadKind::File,
                total_size: 5_000_000_000,
                offset: 4_999_999_999,
                is_last: true,
                body: vec![9; 300],
                file_name: String::new(),
                parent_folder: String::new(),
            }),
            OfflineFrame::PayloadStopped { id: 77, is_error: false },
            OfflineFrame::PayloadStopped { id: 78, is_error: true },
            OfflineFrame::KeepAlive { ack: true },
            OfflineFrame::KeepAlive { ack: false },
            OfflineFrame::Disconnection,
        ]
    }

    fn every_share_frame() -> Vec<ShareFrame> {
        vec![
            ShareFrame::Introduction(Introduction {
                files: vec![SharedFile {
                    name: "Ünï.jpg".into(),
                    kind: 1,
                    payload_id: i64::MIN,
                    size: 12,
                    mime_type: "image/jpeg".into(),
                    parent_folder: "A/B".into(),
                    id: 7,
                }],
                texts: vec![SharedText {
                    title: "Hi".into(),
                    kind: 2,
                    payload_id: i64::MAX,
                    size: 3,
                    id: 8,
                }],
                unsupported_items: 0,
            }),
            ShareFrame::Response(ShareAnswer::Accept),
            ShareFrame::Response(ShareAnswer::NotEnoughSpace),
            ShareFrame::PairedKeyEncryption {
                secret_id_hash: vec![1; 6],
                signed_data: vec![2; 72],
                qr_signature: Some(vec![3; 64]),
            },
            ShareFrame::PairedKeyResult,
            ShareFrame::Cancel,
        ]
    }

    #[test]
    fn frames_survive_a_round_trip() {
        for frame in every_offline_frame() {
            assert_eq!(OfflineFrame::decode(&frame.encode()), Ok(frame));
        }
        for frame in every_share_frame() {
            assert_eq!(ShareFrame::decode(&frame.encode()), Ok(frame));
        }
    }

    #[test]
    fn damaged_or_random_input_never_panics() {
        let mut samples: Vec<Vec<u8>> = every_offline_frame().iter().map(|f| f.encode()).collect();
        samples.extend(every_share_frame().iter().map(|f| f.encode()));
        for sample in samples {
            for cut in 0..sample.len() {
                let _ = OfflineFrame::decode(&sample[..cut]);
                let _ = ShareFrame::decode(&sample[..cut]);
                for flip in [0x01, 0x80, 0xFF] {
                    let mut broken = sample.clone();
                    broken[cut] ^= flip;
                    let _ = OfflineFrame::decode(&broken);
                    let _ = ShareFrame::decode(&broken);
                    let _ = decode_secure_message(&broken);
                    let _ = decode_header_and_body(&broken);
                    let _ = decode_p256_public_key(&broken);
                }
            }
        }
        // A length far beyond the message must be refused, not allocated.
        assert_eq!(
            Ukey2Message::decode(&[0x12, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x7F]),
            Err(Malformed)
        );
    }

    #[test]
    fn unknown_fields_are_skipped() {
        let mut raw = OfflineFrame::KeepAlive { ack: true }.encode();
        raw.extend(Writer::new().string(900, "from the future").finish());
        assert_eq!(OfflineFrame::decode(&raw), Ok(OfflineFrame::KeepAlive { ack: true }));
    }

    /// Sends a small picture to a running Quick Share: `NEXSEND_QS_TARGET=192.168.1.5:11591`.
    #[tokio::test]
    #[ignore = "needs somebody to accept on the other device"]
    async fn a_picture_reaches_a_real_quick_share() {
        let address = std::env::var("NEXSEND_QS_TARGET").expect("address of the other device");
        let core = core_named("NexSend test");
        let source = new_dir("real");
        let picture = file(&source, "NexSend test.png", include_bytes!("../../../apps/desktop/public/favicon.png"));
        let sent = start_sending(&core, &format!("{ENDPOINT_SCHEME}{address}"), "real", vec![picture]);
        sent.await.unwrap().unwrap();
    }

    #[test]
    fn a_list_of_empty_entries_is_refused_early() {
        let entries = |count: usize| [0x0A, 0x00].repeat(count);
        assert_eq!(decode_introduction(&entries(MAX_ITEMS)).unwrap().files.len(), MAX_ITEMS);
        assert!(decode_introduction(&entries(MAX_ITEMS + 1)).is_err());
    }

    // Keys and encryption

    fn agreed_pair() -> (SharedKeys, SharedKeys) {
        let client = HandshakeKey::generate();
        let server = HandshakeKey::generate();
        (
            client.agree(&server.public_key_message(), b"one", b"two").ok().unwrap(),
            server.agree(&client.public_key_message(), b"one", b"two").ok().unwrap(),
        )
    }

    #[test]
    fn hkdf_matches_the_published_vector() {
        // RFC 5869, test case 1, first 32 bytes.
        let out = hkdf::<32>(
            &[0x0b; 22],
            &hex::decode("000102030405060708090a0b0c").unwrap(),
            &hex::decode("f0f1f2f3f4f5f6f7f8f9").unwrap(),
        );
        assert_eq!(
            hex::encode(out.as_slice()),
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"
        );
    }

    #[test]
    fn fixed_salts_match_the_published_constants() {
        assert_eq!(
            hex::encode_upper(Sha256::digest(b"D2D")),
            "82AA55A0D397F88346CA1CEE8D3909B95F13FA7DEB1D4AB38376B8256DA85510"
        );
        assert_eq!(
            hex::encode_upper(Sha256::digest(b"SecureMessage")),
            "BF9D2A53C63616D75DB0A7165B91C1EF73E537F2427405FA23610A4BE657642E"
        );
    }

    #[test]
    fn both_sides_agree_and_a_changed_transcript_does_not() {
        for _ in 0..64 {
            let (client, server) = agreed_pair();
            assert_eq!(client.auth_string, server.auth_string);
            assert_eq!(client.pin(), server.pin());
            assert_eq!(client.pin().len(), 4);
        }
        let a = HandshakeKey::generate();
        let b = HandshakeKey::generate();
        let one = a.agree(&b.public_key_message(), b"one", b"two").ok().unwrap();
        let other = b.agree(&a.public_key_message(), b"one", b"changed").ok().unwrap();
        assert_ne!(one.auth_string, other.auth_string);
    }

    #[test]
    fn pin_treats_bytes_as_signed_numbers() {
        assert_eq!(pin_of(&[]), "0000");
        assert_eq!(pin_of(&[1, 1]), "0032");
        assert_eq!(pin_of(&[0xFF]), "0001");
        // -1 + 2 * 31
        assert_eq!(pin_of(&[0xFF, 2]), "0061");
    }

    #[test]
    fn public_keys_are_checked() {
        let key = HandshakeKey::generate();
        let off_curve = encode_p256_public_key(&[1; 32], &[1; 32]);
        assert!(key.agree(&off_curve, b"", b"").is_err());
        let too_long = encode_p256_public_key(&[1; 40], &[1; 32]);
        assert!(key.agree(&too_long, b"", b"").is_err());
        assert!(key.agree(b"", b"", b"").is_err());
    }

    #[test]
    fn coordinates_keep_their_value() {
        let mut small = [0u8; 32];
        small[31] = 5;
        assert_eq!(signed_coordinate(&small), [5]);
        assert_eq!(fixed_coordinate(&[5]), Ok(small));
        let large = [0x80u8; 32];
        assert_eq!(signed_coordinate(&large).len(), 33);
        assert_eq!(fixed_coordinate(&signed_coordinate(&large)), Ok(large));
    }

    #[test]
    fn messages_reach_the_other_side_once_and_unchanged() {
        let (client, server) = agreed_pair();
        let (mut send, mut client_receive) = client.channel(true);
        let (mut reply, mut receive) = server.channel(false);
        let first = send.seal(b"hello").unwrap();
        let second = send.seal(&[7; 100_000]).unwrap();
        assert!(receive.open(&second).is_err(), "a skipped message is noticed");
        assert_eq!(receive.open(&first).unwrap(), b"hello");
        assert!(receive.open(&first).is_err(), "a replayed message is noticed");
        assert_eq!(receive.open(&second).unwrap(), vec![7; 100_000]);
        let answer = reply.seal(b"hi").unwrap();
        assert!(receive.open(&answer).is_err(), "a reflected message is noticed");
        assert_eq!(client_receive.open(&answer).unwrap(), b"hi");

        let mut changed = send.seal(b"third").unwrap();
        let middle = changed.len() / 2;
        changed[middle] ^= 1;
        assert!(receive.open(&changed).is_err());
    }

    #[test]
    fn qr_code_identifies_the_phone_that_scanned_it() {
        let qr = QrKey::generate();
        let encoded = qr.url();
        let encoded = encoded.strip_prefix("https://quickshare.google/qrcode#key=").unwrap();
        let key_bytes = BASE64.decode(encoded).unwrap();
        assert_eq!(key_bytes.len(), 35);
        assert_eq!(key_bytes[..2], [0, 0]);
        assert!(matches!(key_bytes[2], 2 | 3));

        // What the phone does with the scanned key.
        let token = hkdf::<16>(&key_bytes, b"", b"advertisingContext");
        assert_eq!(*token, qr.advertising_token);
        let name_key = hkdf::<16>(&key_bytes, b"", b"encryptionKey");
        let nonce = [9u8; 12];
        let mut sealed = nonce.to_vec();
        sealed.extend(
            aes_gcm::Aes128Gcm::new_from_slice(name_key.as_slice())
                .unwrap()
                .encrypt(&nonce.into(), Payload { msg: "Ada's Pixel".as_bytes(), aad: token.as_slice() })
                .unwrap(),
        );
        assert_eq!(qr.decrypt_name(&sealed).as_deref(), Some("Ada's Pixel"));
        assert_eq!(QrKey::generate().decrypt_name(&sealed), None);
        assert_eq!(qr.decrypt_name(&sealed[..20]), None);

        let public = p256::PublicKey::from_sec1_bytes(&key_bytes[2..]).unwrap();
        let signature = p256::ecdsa::Signature::from_slice(&qr.sign(b"auth")).unwrap();
        assert!(p256::ecdsa::VerifyingKey::from(&public).verify(b"auth", &signature).is_ok());
    }

    // Announcing and finding devices

    fn announcement(name: &str) -> Announcement {
        Announcement {
            endpoint_id: *b"aB3d",
            info: EndpointInfo { kind: DeviceKind::Phone, name: Some(name.into()), qr_data: None }
                .encode(),
            port: 40_123,
        }
    }

    const PHONE: Ipv4Addr = Ipv4Addr::new(192, 168, 1, 7);

    #[test]
    fn instance_names_follow_the_documented_layout() {
        let name = instance_name(*b"aB3d");
        assert_eq!(BASE64.decode(&name).unwrap(), b"\x23aB3d\xFC\x9F\x5E\0\0");
        assert_eq!(endpoint_id_of(&format!("{name}.{SERVICE}")), Some(*b"aB3d"));
        assert_eq!(endpoint_id_of("printer._ipp._tcp.local"), None);
        assert_eq!(endpoint_id_of(""), None);
    }

    #[test]
    fn endpoint_info_round_trip_and_known_bits() {
        let info = EndpointInfo {
            kind: DeviceKind::Computer,
            name: Some("Büro".into()),
            qr_data: Some(vec![7; 16]),
        };
        let raw = info.encode();
        assert_eq!(raw[0], 0b0000_0110, "visible laptop");
        assert_eq!(EndpointInfo::decode(&raw), Some(info));
        let hidden = EndpointInfo { kind: DeviceKind::Phone, name: None, qr_data: Some(vec![1; 40]) };
        let raw = hidden.encode();
        assert_eq!(raw[0], 0b0001_0010, "hidden phone");
        assert_eq!(EndpointInfo::decode(&raw), Some(hidden));
        for len in 0..raw.len() {
            let _ = EndpointInfo::decode(&raw[..len]);
        }
        let long = EndpointInfo { kind: DeviceKind::Phone, name: Some("ü".repeat(200)), qr_data: None };
        let decoded = EndpointInfo::decode(&long.encode()).unwrap().name.unwrap();
        assert_eq!(decoded, "ü".repeat(MAX_NAME_BYTES / 2));
    }

    #[test]
    fn an_announced_device_is_found_and_its_goodbye_removes_it() {
        let ann = announcement("Pixel");
        let mut browser = Browser::default();
        let packet = Packet::parse(&ann.regular_packet(PHONE)).unwrap();
        let changes = browser.observe(&packet, PHONE.into(), None, 1_000);
        assert_eq!(changes.found.len(), 1);
        assert_eq!(changes.found[0].address, SocketAddr::from((PHONE, 40_123)));
        assert_eq!(changes.found[0].info.name.as_deref(), Some("Pixel"));

        let own = Browser::default().observe(&packet, PHONE.into(), Some(*b"aB3d"), 1_000);
        assert_eq!(own, Changes::default(), "this device does not find itself");

        let bye = Packet::parse(&ann.goodbye_packet(PHONE)).unwrap();
        assert_eq!(browser.observe(&bye, PHONE.into(), None, 2_000).gone, vec![*b"aB3d"]);
        assert!(browser.known.is_empty());
    }

    #[test]
    fn records_may_arrive_one_by_one() {
        let ann = announcement("Pixel");
        let full = Packet::parse(&ann.regular_packet(PHONE)).unwrap();
        let mut browser = Browser::default();
        let part = |index: usize| Packet {
            is_response: true,
            records: vec![full.records[index].clone()],
            ..Packet::default()
        };
        assert!(browser.observe(&part(0), PHONE.into(), None, 1_000).found.is_empty());
        let questions = browser.open_questions(5_000);
        assert_eq!(questions.len(), 2, "asks for port and name");
        assert!(ann.answers(&Packet::parse(&build_query(&questions)).unwrap()));
        assert!(browser.open_questions(5_100).is_empty(), "does not ask again at once");
        assert!(browser.observe(&part(1), PHONE.into(), None, 5_000).found.is_empty());
        let found = browser.observe(&part(2), PHONE.into(), None, 5_000).found;
        assert_eq!(found[0].address.ip(), IpAddr::V4(PHONE), "falls back to the sender address");
        assert_eq!(browser.forget_silent(10_000, 20_000), vec![*b"aB3d"]);
    }

    #[test]
    fn only_matching_questions_are_answered() {
        let ann = announcement("Pixel");
        assert!(ann.answers(&Packet::parse(&browse_query()).unwrap()));
        let other = build_query(&[("_ipp._tcp.local".into(), TYPE_PTR)]);
        assert!(!ann.answers(&Packet::parse(&other).unwrap()));
        let reply = Packet::parse(&ann.regular_packet(PHONE)).unwrap();
        assert!(!ann.answers(&reply), "answers are not questions");

        let mut query = browse_query();
        query[1] = 42;
        let query = Packet::parse(&query).unwrap();
        let direct = Packet::parse(&ann.direct_answer(PHONE, &query)).unwrap();
        assert_eq!((direct.id, direct.questions.len(), direct.records.len()), (42, 1, 4));
        // Whatever else is asked is not repeated, or a small question could cause a huge answer.
        let mut greedy: Vec<(String, u16)> = vec![("a.very.long.name.local".into(), TYPE_A); 40];
        greedy.push((SERVICE.into(), TYPE_PTR));
        let greedy = ann.direct_answer(PHONE, &Packet::parse(&build_query(&greedy)).unwrap());
        assert_eq!(Packet::parse(&greedy).unwrap().questions.len(), 1);
        assert!(Packet::parse(&build_query(&vec![(SERVICE.into(), TYPE_PTR); 65])).is_none());
    }

    #[test]
    fn a_phone_that_scanned_the_code_is_recognised() {
        let key = QrKey::generate();
        let mut info = EndpointInfo {
            kind: DeviceKind::Phone,
            name: Some("Pixel".into()),
            qr_data: Some(key.advertising_token.to_vec()),
        };
        assert_eq!(info.name_after_scanning(&key).as_deref(), Some("Pixel"));
        assert_eq!(info.name_after_scanning(&QrKey::generate()), None);
        info.qr_data = None;
        assert_eq!(info.name_after_scanning(&key), None);
    }

    #[test]
    fn damaged_packets_never_panic() {
        let good = announcement("Pixel").regular_packet(PHONE);
        for cut in 0..good.len() {
            let _ = Packet::parse(&good[..cut]);
            for flip in [0x01, 0x80, 0xFF] {
                let mut broken = good.clone();
                broken[cut] ^= flip;
                if let Some(packet) = Packet::parse(&broken) {
                    Browser::default().observe(&packet, PHONE.into(), None, 1);
                }
            }
        }
    }

    // The encrypted connection

    async fn socket_pair() -> (TcpStream, TcpStream) {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let (client, server) = tokio::join!(TcpStream::connect(addr), listener.accept());
        (client.unwrap(), server.unwrap().0)
    }

    fn own() -> Introducing {
        Introducing {
            endpoint_id: "aB3d".into(),
            endpoint_name: "Ada".into(),
            endpoint_info: vec![1, 2, 3],
        }
    }

    #[tokio::test]
    async fn both_sides_end_up_with_the_same_pin_and_can_talk() {
        let (client, server) = socket_pair().await;
        let introducing = own();
        let (client, server) =
            tokio::join!(Link::connect(client, &introducing), Link::accept(server));
        let (mut client, (mut server, sender)) = (client.unwrap(), server.unwrap());
        assert_eq!(client.keys.pin(), server.keys.pin());
        assert_eq!((sender.endpoint_name.as_str(), sender.endpoint_info), ("Ada", vec![1, 2, 3]));

        client.writer.send_bytes(5, b"some text").await.unwrap();
        assert!(matches!(server.reader.next().await, Ok(Received::Nothing)));
        match server.reader.next().await {
            Ok(Received::Bytes { id: 5, data }) => assert_eq!(data, b"some text"),
            other => panic!("unexpected {other:?}"),
        }
        server.writer.keep_alive(false).await.unwrap();
        assert!(matches!(client.reader.next().await, Ok(Received::Ping)));
        client.writer.close().await;
        assert!(matches!(server.reader.next().await, Ok(Received::Disconnected)));
        assert!(matches!(server.reader.next().await, Err(LinkError::Closed)));
    }

    #[tokio::test]
    async fn a_frame_survives_a_reader_that_was_interrupted() {
        let (mut client, server) = socket_pair().await;
        let (half, _keep) = server.into_split();
        let mut frames = FrameReader { half, buf: BytesMut::new() };
        client.write_all(&[0, 0, 0, 4, b'a']).await.unwrap();
        let early = tokio::time::timeout(Duration::from_millis(100), frames.next(100)).await;
        assert!(early.is_err());
        client.write_all(b"bcd").await.unwrap();
        assert_eq!(frames.next(100).await.unwrap(), b"abcd");
        client.write_all(&[0xFF; 4]).await.unwrap();
        assert!(matches!(frames.next(100).await, Err(LinkError::Protocol(_))));
    }

    /// A device that swaps in its own key after seeing ours must be refused.
    #[tokio::test]
    async fn a_key_that_was_not_promised_is_refused() {
        let (client, server) = socket_pair().await;
        let accept = tokio::spawn(Link::accept(server));
        let (half, mut writer) = client.into_split();
        let mut frames = FrameReader { half, buf: BytesMut::new() };
        let request = OfflineFrame::ConnectionRequest {
            endpoint_id: "aB3d".into(),
            endpoint_name: "Mallory".into(),
            endpoint_info: Vec::new(),
        };
        write_frame(&mut writer, &request.encode()).await.unwrap();
        let init = ClientInit {
            version: 1,
            random: vec![1; 32],
            commitments: vec![(HANDSHAKE_CIPHER_P256_SHA512, vec![0; 64])],
            next_protocol: NEXT_PROTOCOL.into(),
        };
        let init = Ukey2Message { kind: ukey2_type::CLIENT_INIT, data: init.encode() };
        write_frame(&mut writer, &init.encode()).await.unwrap();
        frames.next(MAX_HANDSHAKE_FRAME).await.unwrap();
        let finish = Ukey2Message {
            kind: ukey2_type::CLIENT_FINISH,
            data: encode_client_finished(&HandshakeKey::generate().public_key_message()),
        };
        write_frame(&mut writer, &finish.encode()).await.unwrap();
        assert!(matches!(accept.await.unwrap(), Err(LinkError::Protocol(_))));
    }

    #[tokio::test]
    async fn unknown_settings_get_an_alert() {
        let (client, server) = socket_pair().await;
        let accept = tokio::spawn(Link::accept(server));
        let (half, mut writer) = client.into_split();
        let mut frames = FrameReader { half, buf: BytesMut::new() };
        let request = OfflineFrame::ConnectionRequest {
            endpoint_id: "aB3d".into(),
            endpoint_name: "Ada".into(),
            endpoint_info: Vec::new(),
        };
        write_frame(&mut writer, &request.encode()).await.unwrap();
        let init = ClientInit { version: 2, random: vec![1; 32], ..ClientInit::default() };
        let init = Ukey2Message { kind: ukey2_type::CLIENT_INIT, data: init.encode() };
        write_frame(&mut writer, &init.encode()).await.unwrap();
        let alert = Ukey2Message::decode(&frames.next(MAX_HANDSHAKE_FRAME).await.unwrap()).unwrap();
        assert_eq!(alert.kind, ukey2_type::ALERT);
        assert_eq!(alert.data, encode_ukey2_alert(100));
        assert!(accept.await.unwrap().is_err());
    }

    // Receiving

    #[test]
    fn names_from_the_sender_cannot_leave_the_folder() {
        assert_eq!(safe_relative_path("", "photo.jpg", 0), "photo.jpg");
        assert_eq!(safe_relative_path("", "../../evil.sh", 0), ".._.._evil.sh");
        assert_eq!(safe_relative_path("", "a:b?.txt", 0), "a_b_.txt");
        assert_eq!(safe_relative_path("", "CON.txt", 0), "_CON.txt");
        assert_eq!(safe_relative_path("", "", 4), "file-5");
        assert_eq!(safe_relative_path("", "..", 0), "file-1");
        assert_eq!(safe_relative_path("Trip/Day 1", "a.jpg", 0), "Trip/Day 1/a.jpg");
        assert_eq!(safe_relative_path("/Trip/", "a.jpg", 0), "Trip/a.jpg");
        assert_eq!(safe_relative_path("../..", "a.jpg", 0), "a.jpg");
        assert_eq!(safe_relative_path("C:\\Windows", "a.jpg", 0), "C_/Windows/a.jpg");
        let long = safe_relative_path("", &format!("{}.jpeg", "ü".repeat(300)), 0);
        assert!(long.len() <= 200 && long.ends_with(".jpeg"));
        for name in ["photo.jpg", "../x", "NUL", "...", "a\0b", " . "] {
            assert!(sanitize_relative_path(&safe_relative_path("..", name, 0)).is_ok(), "{name:?}");
        }
    }

    // Sending

    #[test]
    fn links_and_file_kinds_are_told_apart() {
        assert!(is_single_link("https://example.com/a?b=c"));
        assert!(!is_single_link("see https://example.com"));
        assert!(!is_single_link("https://example.com and more"));
        assert_eq!(file_kind("image/png", "a.png"), 1);
        assert_eq!(file_kind("application/octet-stream", "Setup.APK"), 3);
        assert_eq!(file_kind("application/pdf", "a.pdf"), 0);
    }

    // Whole transfers over real sockets on this computer, and senders that break the rules

    fn core_named(name: &str) -> NexSendCore {
        let core = NexSendCore::new(
            AppSettings {
                device_name: name.into(),
                visibility_mode: VisibilityMode::Everyone,
                quick_save_mode: QuickSaveMode::Off,
                enable_quickshare_compat: true,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        core.dispatch(CoreCommand::SetServerRunning { running: true }, now_unix_ms()).unwrap();
        core
    }

    fn new_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("nexsend_qs_{tag}_{:016x}", rand::random::<u64>()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    /// Waits for connections like the service does, without the network part.
    struct Receiver {
        core: NexSendCore,
        dir: PathBuf,
        endpoint: String,
        events: broadcast::Receiver<CoreEvent>,
    }

    impl Receiver {
        async fn start(tag: &str) -> Self {
            let core = core_named("Receiver");
            let dir = new_dir(tag);
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let endpoint = format_endpoint(listener.local_addr().unwrap());
            let events = core.subscribe_events();
            let (accepting, save_dir) = (core.clone(), dir.clone());
            tokio::spawn(async move {
                while let Ok((stream, _)) = listener.accept().await {
                    let (core, dir) = (accepting.clone(), save_dir.clone());
                    tokio::spawn(async move {
                        serve(&core, stream, &dir, &Semaphore::new(MAX_UNDECIDED_OFFERS)).await
                    });
                }
            });
            Self { core, dir, endpoint, events }
        }

        async fn event<T>(&mut self, pick: impl Fn(CoreEvent) -> Option<T>) -> T {
            tokio::time::timeout(Duration::from_secs(20), async {
                loop {
                    if let Some(found) = pick(self.events.recv().await.expect("events go on")) {
                        return found;
                    }
                }
            })
            .await
            .expect("the event arrives in time")
        }

        /// The offer the user is asked about: transfer, PIN and file names.
        async fn offer(&mut self) -> (String, String, Vec<String>) {
            self.event(|event| match event {
                CoreEvent::IncomingTransferRequest { transfer_id, items, sas, .. } => Some((
                    transfer_id,
                    sas.expect("a PIN to compare").digits,
                    items.into_iter().map(|i| i.relative_path).collect(),
                )),
                _ => None,
            })
            .await
        }

        fn answer(&self, transfer_id: &str, decision: ReceiverDecisionChoice) {
            self.core
                .dispatch(
                    CoreCommand::RespondToIncomingTransfer { transfer_id: transfer_id.into(), decision },
                    now_unix_ms(),
                )
                .unwrap();
        }

        async fn ended(&self, transfer_id: &str) -> TransferStatus {
            ended(&self.core, transfer_id).await
        }

        /// The question went away, and nothing of it is kept.
        async fn withdrawn(&mut self, id: &str) {
            self.event(|event| match event {
                CoreEvent::TransferFailed { transfer_id, .. } if transfer_id == id => Some(()),
                _ => None,
            })
            .await;
            tokio::time::sleep(Duration::from_millis(100)).await;
            let state = self.core.state_snapshot(now_unix_ms());
            assert!(state.active_transfers.is_empty() && state.history.is_empty());
        }

        /// Everything below the download folder, with `/` between the parts.
        fn files(&self) -> Vec<String> {
            fn walk(dir: &Path, prefix: &str, out: &mut Vec<String>) {
                for entry in std::fs::read_dir(dir).unwrap().flatten() {
                    let name = format!("{prefix}{}", entry.file_name().to_string_lossy());
                    if entry.path().is_dir() {
                        walk(&entry.path(), &format!("{name}/"), out);
                    } else {
                        out.push(name);
                    }
                }
            }
            let mut out = Vec::new();
            walk(&self.dir, "", &mut out);
            out.sort();
            out
        }
    }

    async fn ended(core: &NexSendCore, transfer_id: &str) -> TransferStatus {
        for _ in 0..400 {
            let status = core.transfer_pause_state(transfer_id, None).map(|(status, _)| status);
            if let Some(
                status @ (TransferStatus::Completed
                | TransferStatus::Cancelled
                | TransferStatus::Declined
                | TransferStatus::Failed { .. }),
            ) = status
            {
                return status;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        panic!("the transfer {transfer_id} did not end");
    }

    fn file(dir: &Path, relative_path: &str, content: &[u8]) -> OutgoingFileSpec {
        let path = dir.join(relative_path);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, content).unwrap();
        OutgoingFileSpec {
            file_id: relative_path.to_string(),
            relative_path: relative_path.to_string(),
            local_disk_path: path,
            mime_type: "application/octet-stream".into(),
            content_kind: TransferContentKind::File,
        }
    }

    type SendTask = JoinHandle<CoreResult<CompletedLanTransfer>>;

    /// Sends the way the apps do: through the registry, with only the address known.
    fn start_sending(core: &NexSendCore, endpoint: &str, id: &str, files: Vec<OutgoingFileSpec>) -> SendTask {
        let (core, endpoint, id) = (core.clone(), endpoint.to_string(), id.to_string());
        tokio::spawn(async move {
            crate::protocol_adapter::send_files_to_peer_endpoint(&core, &endpoint, &id, &files, 0).await
        })
    }

    fn pattern(len: usize) -> Vec<u8> {
        (0..len).map(|i| (i.wrapping_mul(31) >> 3) as u8).collect()
    }

    #[tokio::test]
    async fn files_arrive_unchanged_and_both_sides_show_the_same_pin() {
        let mut receiver = Receiver::start("files").await;
        let sender = core_named("Sender");
        let source = new_dir("files_source");
        let big = pattern(3 * 1024 * 1024 + 17);
        let files = vec![
            file(&source, "big.bin", &big),
            file(&source, "Trip/Day 1/note.txt", b"hello"),
            file(&source, "empty.txt", b""),
        ];
        let sending = start_sending(&sender, &receiver.endpoint, "tx", files);
        let (id, pin, names) = receiver.offer().await;
        assert_eq!(names, ["big.bin", "Trip/Day 1/note.txt", "empty.txt"]);
        let shown = sender.state_snapshot(now_unix_ms()).active_transfers[0].verification_code.clone();
        assert_eq!(shown.as_deref(), Some(pin.as_str()));
        assert!(receiver.files().is_empty(), "nothing is saved before the user agrees");

        receiver.answer(&id, ReceiverDecisionChoice::Accept);
        let done = sending.await.unwrap().unwrap();
        assert_eq!((done.total_bytes, done.sas.digits), (big.len() as u64 + 5, pin));
        assert_eq!(receiver.ended(&id).await, TransferStatus::Completed);
        assert_eq!(ended(&sender, "tx").await, TransferStatus::Completed);
        assert_eq!(receiver.files(), ["Trip/Day 1/note.txt", "big.bin", "empty.txt"]);
        assert_eq!(std::fs::read(receiver.dir.join("big.bin")).unwrap(), big);
    }

    #[tokio::test]
    async fn text_arrives_after_consent() {
        let mut receiver = Receiver::start("text").await;
        let sender = core_named("Sender");
        let text = "https://example.com/ü";
        let target = ProtocolRegistry::with_default_adapters()
            .resolve_target_for_endpoint(&sender, &receiver.endpoint)
            .unwrap();
        assert_eq!(target.protocol, PeerProtocolKind::QuickShare);
        let core = sender.clone();
        let sending = tokio::spawn(async move { send_text(&core, &target, "tx", text).await });
        let (id, _, names) = receiver.offer().await;
        assert_eq!(names, ["Link"]);
        receiver.answer(&id, ReceiverDecisionChoice::Accept);
        let received = receiver
            .event(|event| match event {
                CoreEvent::IncomingTextReceived { sender_name, text_content, .. } => {
                    Some((sender_name, text_content))
                }
                _ => None,
            })
            .await;
        assert_eq!(received, ("Sender".to_string(), text.to_string()));
        sending.await.unwrap().unwrap();
        assert_eq!(receiver.ended(&id).await, TransferStatus::Completed);
    }

    #[tokio::test]
    async fn a_declined_offer_leaves_nothing_behind() {
        let mut receiver = Receiver::start("decline").await;
        let sender = core_named("Sender");
        let source = new_dir("decline_source");
        let sending =
            start_sending(&sender, &receiver.endpoint, "tx", vec![file(&source, "a.txt", b"secret")]);
        let (id, ..) = receiver.offer().await;
        receiver.answer(&id, ReceiverDecisionChoice::Decline);
        let err = sending.await.unwrap().unwrap_err();
        assert!(err.user_message().contains("declined"), "{}", err.user_message());
        assert!(matches!(ended(&sender, "tx").await, TransferStatus::Failed { .. }));
        assert!(receiver.files().is_empty());
    }

    fn cancel(core: &NexSendCore, transfer_id: &str) {
        let command = CoreCommand::ControlTransfer {
            transfer_id: transfer_id.into(),
            action: TransferControlAction::Cancel { reason: "Test".into() },
        };
        core.dispatch(command, now_unix_ms()).unwrap();
    }

    /// A transfer that takes long enough to be cancelled in the middle.
    async fn slow_transfer(tag: &str) -> (Receiver, NexSendCore, SendTask, String) {
        let mut receiver = Receiver::start(tag).await;
        let sender = core_named("Sender");
        let mut settings = sender.current_settings();
        settings.max_upload_bytes_per_sec = 300_000;
        sender.dispatch(CoreCommand::UpdateSettings { settings }, now_unix_ms()).unwrap();
        let source = new_dir("slow_source");
        let files = vec![file(&source, "slow.bin", &pattern(20_000_000))];
        let sending = start_sending(&sender, &receiver.endpoint, "tx", files);
        let (id, ..) = receiver.offer().await;
        receiver.answer(&id, ReceiverDecisionChoice::Accept);
        receiver
            .event(|event| match event {
                CoreEvent::TransferProgressUpdated { progress } if progress.bytes_transferred > 0 => Some(()),
                _ => None,
            })
            .await;
        (receiver, sender, sending, id)
    }

    #[tokio::test]
    async fn cancelling_while_sending_ends_both_sides() {
        let (receiver, sender, sending, id) = slow_transfer("cancel_tx").await;
        cancel(&sender, "tx");
        assert!(sending.await.unwrap().is_err());
        assert_eq!(ended(&sender, "tx").await, TransferStatus::Cancelled);
        match receiver.ended(&id).await {
            TransferStatus::Failed { user_reason } => assert!(user_reason.contains("Cancelled"), "{user_reason}"),
            other => panic!("unexpected {other:?}"),
        }
        assert!(receiver.files().is_empty(), "the unfinished file is removed");
    }

    #[tokio::test]
    async fn cancelling_while_receiving_ends_both_sides() {
        let (receiver, sender, sending, id) = slow_transfer("cancel_rx").await;
        cancel(&receiver.core, &id);
        let err = sending.await.unwrap().unwrap_err();
        assert!(err.user_message().contains("cancelled"), "{}", err.user_message());
        assert_eq!(receiver.ended(&id).await, TransferStatus::Cancelled);
        assert!(matches!(ended(&sender, "tx").await, TransferStatus::Failed { .. }));
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(receiver.files().is_empty(), "the unfinished file is removed");
    }

    #[tokio::test]
    async fn cancelling_before_the_answer_takes_the_question_back() {
        let mut receiver = Receiver::start("early").await;
        let sender = core_named("Sender");
        let source = new_dir("early_source");
        let sending = start_sending(&sender, &receiver.endpoint, "tx", vec![file(&source, "a.txt", b"a")]);
        let (id, ..) = receiver.offer().await;
        cancel(&sender, "tx");
        assert!(sending.await.unwrap().is_err());
        receiver.withdrawn(&id).await;
    }

    #[tokio::test]
    async fn switching_off_takes_the_question_back() {
        let mut receiver = Receiver::start("off").await;
        let sender = core_named("Sender");
        let source = new_dir("off_source");
        let sending = start_sending(&sender, &receiver.endpoint, "tx", vec![file(&source, "a.txt", b"a")]);
        let (id, ..) = receiver.offer().await;
        let off = CoreCommand::SetQuickShareCompat { enabled: false };
        receiver.core.dispatch(off, now_unix_ms()).unwrap();
        receiver.withdrawn(&id).await;
        assert!(sending.await.unwrap().is_err());
        // A connection from before is not worth more.
        let late = start_sending(&sender, &receiver.endpoint, "late", vec![file(&source, "a.txt", b"a")]);
        assert!(late.await.unwrap().is_err());
        assert!(receiver.core.state_snapshot(now_unix_ms()).active_transfers.is_empty());
    }

    #[tokio::test]
    async fn only_the_chosen_files_are_saved_and_in_the_chosen_folder() {
        let mut receiver = Receiver::start("subset").await;
        let sender = core_named("Sender");
        let source = new_dir("subset_source");
        let files = vec![file(&source, "no.txt", b"no"), file(&source, "yes.txt", b"yes")];
        let sending = start_sending(&sender, &receiver.endpoint, "tx", files);
        let (id, ..) = receiver.offer().await;
        let chosen = new_dir("subset_chosen");
        receiver
            .core
            .dispatch(
                CoreCommand::RespondToIncomingTransferWithOptions {
                    transfer_id: id.clone(),
                    decision: ReceiverDecisionChoice::Accept,
                    override_save_dir: Some(chosen.display().to_string()),
                    accepted_file_ids: Some(vec!["qs-1".into()]),
                },
                now_unix_ms(),
            )
            .unwrap();
        assert_eq!(receiver.ended(&id).await, TransferStatus::Completed);
        let _ = sending.await.unwrap();
        assert!(receiver.files().is_empty());
        let saved: Vec<_> = std::fs::read_dir(&chosen).unwrap().flatten().map(|e| e.file_name()).collect();
        assert_eq!(saved, ["yes.txt"]);
    }

    #[tokio::test]
    async fn a_blocked_name_cannot_ask() {
        let mut receiver = Receiver::start("blocked").await;
        let sender = core_named("Sender");
        let source = new_dir("blocked_source");
        let first = start_sending(&sender, &receiver.endpoint, "one", vec![file(&source, "a.txt", b"a")]);
        let (id, ..) = receiver.offer().await;
        receiver.answer(&id, ReceiverDecisionChoice::Decline);
        assert!(first.await.unwrap().is_err());
        receiver
            .core
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: device_id_for_name("Sender"),
                    trust_level: crate::crypto::TrustLevel::Blocked,
                },
                now_unix_ms(),
            )
            .unwrap();
        let second = start_sending(&sender, &receiver.endpoint, "two", vec![file(&source, "a.txt", b"a")]);
        assert!(second.await.unwrap().is_err());
        while let Ok(event) = receiver.events.try_recv() {
            assert!(!matches!(event, CoreEvent::IncomingTransferRequest { .. }), "asked again");
        }
    }

    // ---------------------------------------------------------------------------------------------
    // A sender written by hand, to break the rules
    // ---------------------------------------------------------------------------------------------

    struct HandSender {
        link: Link,
    }

    impl HandSender {
        async fn connect(endpoint: &str) -> Self {
            let stream = tokio::net::TcpStream::connect(parse_endpoint(endpoint).unwrap()).await.unwrap();
            let own = Introducing {
                endpoint_id: "aB3d".into(),
                endpoint_name: "Mallory".into(),
                endpoint_info: Vec::new(),
            };
            let mut link = Link::connect(stream, &own).await.unwrap();
            let hello = ShareFrame::PairedKeyEncryption {
                secret_id_hash: vec![0; 6],
                signed_data: vec![0; 72],
                qr_signature: None,
            };
            link.writer.send_share(&hello).await.unwrap();
            link.writer.send_share(&ShareFrame::PairedKeyResult).await.unwrap();
            Self { link }
        }

        async fn offer(&mut self, files: Vec<SharedFile>) {
            let introduction = Introduction { files, ..Introduction::default() };
            self.link.writer.send_share(&ShareFrame::Introduction(introduction)).await.unwrap();
        }

        async fn chunk(&mut self, id: i64, offset: i64, body: &[u8], is_last: bool) {
            let chunk = PayloadChunk {
                id,
                kind: PayloadKind::File,
                total_size: 0,
                offset,
                is_last,
                body: body.to_vec(),
                file_name: String::new(),
                parent_folder: String::new(),
            };
            // The receiver may have hung up already.
            let _ = self.link.writer.send(&OfflineFrame::Payload(chunk)).await;
        }

        async fn answer(&mut self) -> ShareAnswer {
            loop {
                if let Received::Bytes { data, .. } = self.link.reader.next().await.unwrap() {
                    if let Ok(ShareFrame::Response(answer)) = ShareFrame::decode(&data) {
                        return answer;
                    }
                }
            }
        }
    }

    /// A receiver that takes everything and never says anything about it.
    #[test]
    fn a_file_part_names_the_file() {
        let part = OfflineFrame::Payload(PayloadChunk {
            id: 9,
            kind: PayloadKind::File,
            total_size: 3,
            offset: 0,
            is_last: false,
            body: b"abc".to_vec(),
            file_name: "a.b".into(),
            parent_folder: "C".into(),
        });
        // Header: id, type, size, not sensitive, name, folder. Chunk: flags, offset, body.
        let expected = [
            &[0x08, 1, 0x12, 35, 0x08, 3, 0x22, 31][..],
            &[0x08, 1, 0x12, 16, 0x08, 9, 0x10, 2, 0x18, 3, 0x20, 0],
            &[0x2A, 3, b'a', b'.', b'b', 0x32, 1, b'C'],
            &[0x1A, 9, 0x08, 0, 0x10, 0, 0x1A, 3, b'a', b'b', b'c'],
        ]
        .concat();
        assert_eq!(part.encode(), expected);
    }

    #[tokio::test]
    async fn every_file_of_an_offer_has_its_own_id() {
        let source = new_dir("ids");
        let mut specs: Vec<_> = (0..20).map(|i| file(&source, &format!("{i}.txt"), b"a")).collect();
        specs[0].relative_path = "a..b/x.txt".into();
        let (files, manifests, introduction) = describe_files(&specs).await.unwrap();
        let ids: HashSet<i64> = introduction.files.iter().map(|f| f.id).collect();
        assert_eq!(ids.len(), 20);
        assert!(ids.iter().all(|id| *id > 0));
        for (sent, offered) in files.iter().zip(&introduction.files) {
            assert_eq!((&sent.name, &sent.folder), (&offered.name, &offered.parent_folder));
        }
        // Names that would end the connection are changed for the other device only.
        assert_eq!((files[0].folder.as_str(), files[0].name.as_str()), ("a__b", "x.txt"));
        assert_eq!(manifests[0].relative_path, "a..b/x.txt");
    }

    /// A receiver that reports trouble with one payload right after it accepted.
    async fn send_to_complaining_receiver(is_about_the_file: bool, is_error: bool) -> TransferStatus {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format_endpoint(listener.local_addr().unwrap());
        let receiver = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let (Link { mut reader, mut writer, .. }, _) = Link::accept(stream).await.unwrap();
            while let Ok(received) = reader.next().await {
                let Received::Bytes { id, data } = received else {
                    if matches!(&received, Received::FileChunk(chunk) if chunk.is_last) {
                        break;
                    }
                    continue;
                };
                match ShareFrame::decode(&data).unwrap() {
                    ShareFrame::PairedKeyEncryption { .. } => {
                        writer.send_share(&ShareFrame::PairedKeyResult).await.unwrap();
                    }
                    ShareFrame::Introduction(introduction) => {
                        let accept = ShareFrame::Response(ShareAnswer::Accept);
                        writer.send_share(&accept).await.unwrap();
                        let id = if is_about_the_file { introduction.files[0].payload_id } else { id };
                        writer.send(&OfflineFrame::PayloadStopped { id, is_error }).await.unwrap();
                    }
                    _ => {}
                }
            }
        });
        let core = core_named("Sender");
        let source = new_dir("complaint");
        let sending = start_sending(&core, &endpoint, "c", vec![file(&source, "a.txt", b"a")]);
        let _ = sending.await.unwrap();
        receiver.abort();
        ended(&core, "c").await
    }

    #[tokio::test]
    async fn only_trouble_with_the_files_ends_a_transfer() {
        let (other, failed, cancelled) = tokio::join!(
            send_to_complaining_receiver(false, true),
            send_to_complaining_receiver(true, true),
            send_to_complaining_receiver(true, false),
        );
        assert_eq!(other, TransferStatus::Completed);
        assert!(format!("{failed:?}").contains("could not save"), "{failed:?}");
        assert!(format!("{cancelled:?}").contains("cancelled the transfer"), "{cancelled:?}");
    }

    async fn send_to_silent_receiver(hangs_up: bool, busy_for: u32) -> TransferStatus {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let endpoint = format_endpoint(listener.local_addr().unwrap());
        let receiver = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let (Link { mut reader, mut writer, .. }, _) = Link::accept(stream).await.unwrap();
            loop {
                match reader.next().await {
                    Ok(Received::Bytes { data, .. }) => match ShareFrame::decode(&data) {
                        Ok(ShareFrame::PairedKeyEncryption { .. }) => {
                            writer.send_share(&ShareFrame::PairedKeyResult).await.unwrap();
                        }
                        Ok(ShareFrame::Introduction(_)) => {
                            let accept = ShareFrame::Response(ShareAnswer::Accept);
                            writer.send_share(&accept).await.unwrap();
                        }
                        _ => {}
                    },
                    Ok(Received::FileChunk(chunk)) if chunk.is_last => break,
                    Ok(Received::Disconnected) => panic!("said goodbye before everything was saved"),
                    Err(err) => panic!("{err}"),
                    Ok(_) => {}
                }
            }
            // Still saving.
            for _ in 0..busy_for {
                tokio::time::sleep(Duration::from_millis(400)).await;
                writer.keep_alive(false).await.unwrap();
                assert!(matches!(reader.next().await, Ok(Received::Nothing)));
            }
            if !hangs_up {
                tokio::time::sleep(Duration::from_secs(10)).await;
            }
        });
        let core = core_named("Sender");
        let source = new_dir("silent");
        let sending = start_sending(&core, &endpoint, "s", vec![file(&source, "a.txt", b"a")]);
        let _ = sending.await.unwrap();
        receiver.abort();
        ended(&core, "s").await
    }

    #[tokio::test]
    async fn only_a_confirmed_transfer_counts_as_delivered() {
        let (confirmed, slow, unconfirmed) = tokio::join!(
            send_to_silent_receiver(true, 0),
            send_to_silent_receiver(true, 2),
            send_to_silent_receiver(false, 0),
        );
        assert_eq!(confirmed, TransferStatus::Completed);
        assert_eq!(slow, TransferStatus::Completed);
        assert!(matches!(unconfirmed, TransferStatus::Failed { .. }), "{unconfirmed:?}");
    }

    #[tokio::test]
    async fn a_phone_that_opens_quick_share_again_is_listed_once() {
        let core = core_named("Viewer");
        let mut service = idle_service(&core).await;
        service.list(found(b"aaaa", 7, Some("Galaxy"), None));
        let mut again = found(b"bbbb", 7, Some("Galaxy"), None);
        again.address.set_port(5_000);
        service.list(again);
        let devices = core.state_snapshot(now_unix_ms()).nearby_devices;
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[0].endpoints[0].address, "quickshare://192.168.1.7:5000");
    }

    fn offered(name: &str, folder: &str, payload_id: i64, size: i64) -> SharedFile {
        SharedFile {
            name: name.into(),
            kind: 0,
            payload_id,
            size,
            mime_type: String::new(),
            parent_folder: folder.into(),
            id: 1,
        }
    }

    #[tokio::test]
    async fn a_file_that_breaks_the_agreement_is_refused_and_removed() {
        // Too long, a gap, and too short.
        let attempts: [&[(i64, &[u8], bool)]; 3] = [
            &[(0, b"abcdef", false), (0, b"", true)],
            &[(0, b"ab", false), (3, b"d", false)],
            &[(0, b"ab", false), (2, b"", true)],
        ];
        for parts in attempts {
            let mut receiver = Receiver::start("rules").await;
            let mut sender = HandSender::connect(&receiver.endpoint).await;
            sender.offer(vec![offered("a.txt", "", 7, 4)]).await;
            let (id, ..) = receiver.offer().await;
            receiver.answer(&id, ReceiverDecisionChoice::Accept);
            assert_eq!(sender.answer().await, ShareAnswer::Accept);
            for (offset, body, is_last) in parts {
                sender.chunk(7, *offset, body, *is_last).await;
            }
            assert!(matches!(receiver.ended(&id).await, TransferStatus::Failed { .. }), "{parts:?}");
            assert!(receiver.files().is_empty(), "{parts:?}");
        }
    }

    #[tokio::test]
    async fn data_before_the_answer_ends_the_transfer() {
        let mut receiver = Receiver::start("eager").await;
        let mut sender = HandSender::connect(&receiver.endpoint).await;
        sender.offer(vec![offered("a.txt", "", 7, 4)]).await;
        let (id, ..) = receiver.offer().await;
        sender.chunk(7, 0, b"abcd", true).await;
        receiver.withdrawn(&id).await;
        assert!(receiver.files().is_empty());
    }

    #[tokio::test]
    async fn paths_cannot_leave_the_download_folder() {
        let mut receiver = Receiver::start("paths").await;
        let mut sender = HandSender::connect(&receiver.endpoint).await;
        sender
            .offer(vec![
                offered("../../up.txt", "", 1, 1),
                offered("a.txt", "../../up", 2, 1),
                offered("C:\\Windows\\x.txt", "", 3, 1),
            ])
            .await;
        let (id, ..) = receiver.offer().await;
        receiver.answer(&id, ReceiverDecisionChoice::Accept);
        assert_eq!(sender.answer().await, ShareAnswer::Accept);
        for payload in 1..=3 {
            sender.chunk(payload, 0, b"x", true).await;
        }
        assert_eq!(receiver.ended(&id).await, TransferStatus::Completed);
        assert_eq!(receiver.files(), [".._.._up.txt", "C__Windows_x.txt", "a.txt"]);
    }

    #[tokio::test]
    async fn a_sender_that_hangs_up_right_after_the_last_byte_is_fine_but_not_earlier() {
        for (sent, is_enough) in [(b"abcd".as_slice(), true), (b"ab".as_slice(), false)] {
            let mut receiver = Receiver::start("hangup").await;
            let mut sender = HandSender::connect(&receiver.endpoint).await;
            sender.offer(vec![offered("a.txt", "", 7, 4), offered("empty", "", 8, 0)]).await;
            let (id, ..) = receiver.offer().await;
            receiver.answer(&id, ReceiverDecisionChoice::Accept);
            assert_eq!(sender.answer().await, ShareAnswer::Accept);
            sender.chunk(7, 0, sent, false).await;
            sender.link.writer.close().await;
            let status = receiver.ended(&id).await;
            assert_eq!(status == TransferStatus::Completed, is_enough, "{status:?}");
            assert_eq!(receiver.files().len(), if is_enough { 2 } else { 0 });
        }
    }

    #[tokio::test]
    async fn offers_that_cannot_be_taken_get_an_answer() {
        let receiver = Receiver::start("odd").await;
        for (files, expected) in [
            (Vec::new(), ShareAnswer::UnsupportedType),
            (vec![offered("a", "", 1, -5)], ShareAnswer::Reject),
            (vec![offered("a", "", 1, 5), offered("b", "", 1, 5)], ShareAnswer::Reject),
            (vec![offered("a", "", 1, i64::MAX)], ShareAnswer::NotEnoughSpace),
        ] {
            let mut sender = HandSender::connect(&receiver.endpoint).await;
            sender.offer(files).await;
            assert_eq!(sender.answer().await, expected);
        }
    }

    #[tokio::test]
    async fn pausing_holds_the_data_back_and_resuming_finishes() {
        let mut receiver = Receiver::start("pause").await;
        let mut sender = HandSender::connect(&receiver.endpoint).await;
        sender.offer(vec![offered("a.txt", "", 7, 4)]).await;
        let (id, ..) = receiver.offer().await;
        receiver.answer(&id, ReceiverDecisionChoice::Accept);
        assert_eq!(sender.answer().await, ShareAnswer::Accept);
        let control = |action| {
            let command = CoreCommand::ControlTransfer { transfer_id: id.clone(), action };
            receiver.core.dispatch(command, now_unix_ms()).unwrap();
        };
        control(TransferControlAction::Pause { file_id: None });
        tokio::time::sleep(Duration::from_millis(600)).await;
        sender.chunk(7, 0, b"abcd", true).await;
        tokio::time::sleep(Duration::from_millis(600)).await;
        assert!(receiver.files().is_empty());
        control(TransferControlAction::Resume { file_id: None });
        assert_eq!(receiver.ended(&id).await, TransferStatus::Completed);
        assert_eq!(receiver.files(), ["a.txt"]);
    }

    // ---------------------------------------------------------------------------------------------
    // Service, QR code and device list
    // ---------------------------------------------------------------------------------------------

    struct Running {
        core: NexSendCore,
        port: u16,
        shutdown: watch::Sender<bool>,
        _scan: watch::Sender<u64>,
    }

    async fn start_service() -> Running {
        let core = core_named("Service");
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let (shutdown, shutdown_rx) = watch::channel(false);
        let (scan, scan_rx) = watch::channel(0);
        let mut ctx = ProtocolAdapterContext {
            core: core.clone(),
            base_bind_ip: "127.0.0.1".parse().unwrap(),
            download_dir: new_dir("service"),
            heartbeat_interval: Duration::from_secs(2),
            shutdown_rx,
            reconfig_rx: core.subscribe_reconfig(),
            scan_rx,
        };
        let mut service = Service::new(&core, listener, ctx.download_dir.clone()).await;
        tokio::spawn(async move { service.run(&mut ctx).await });
        Running { core, port, shutdown, _scan: scan }
    }

    /// Needs a network, so it only runs when asked for.
    #[tokio::test]
    #[ignore = "sends to the local network"]
    async fn a_question_on_the_real_network_is_answered() {
        let own_ip = enumerate_os_ipv4_broadcast_targets(true).first().expect("a network").0;
        let core = core_named("Real network");
        let listener = TcpListener::bind("0.0.0.0:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let (shutdown, shutdown_rx) = watch::channel(false);
        let (_scan, scan_rx) = watch::channel(0);
        let mut ctx = ProtocolAdapterContext {
            core: core.clone(),
            base_bind_ip: "0.0.0.0".parse().unwrap(),
            download_dir: new_dir("network"),
            heartbeat_interval: Duration::from_secs(2),
            shutdown_rx,
            reconfig_rx: core.subscribe_reconfig(),
            scan_rx,
        };
        let mut service = Service::new(&core, listener, ctx.download_dir.clone()).await;
        let socket = bind_mdns_socket(&[own_ip.to_string()]).await.unwrap();
        // Devices do not hear themselves, but here the question comes from the same computer.
        socket.set_multicast_loop_v4(true).unwrap();
        service.socket = Some(socket);
        let running = tokio::spawn(async move { service.run(&mut ctx).await });
        tokio::time::sleep(Duration::from_millis(1_500)).await;

        let client = UdpSocket::bind((own_ip, 0)).await.unwrap();
        socket2::SockRef::from(&client).set_multicast_if_v4(&own_ip).unwrap();
        client.send_to(&browse_query(), (MDNS_MULTICAST_IPV4, MDNS_PORT)).await.unwrap();
        let mut buf = vec![0u8; 9_000];
        let (len, source) = tokio::time::timeout(Duration::from_secs(3), client.recv_from(&mut buf))
            .await
            .expect("no answer")
            .unwrap();
        let packet = Packet::parse(&buf[..len]).unwrap();
        let found = Browser::default().observe(&packet, source.ip(), None, 1).found;
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].address, SocketAddr::from((own_ip, port)));
        assert_eq!(found[0].info.name.as_deref(), Some("Real network"));
        let _ = shutdown.send(true);
        let _ = tokio::time::timeout(Duration::from_secs(3), running).await;
    }

    async fn can_connect(port: u16) -> bool {
        let Ok(stream) = tokio::net::TcpStream::connect(("127.0.0.1", port)).await else {
            return false;
        };
        let own = Introducing {
            endpoint_id: "aB3d".into(),
            endpoint_name: "Ada".into(),
            endpoint_info: Vec::new(),
        };
        Link::connect(stream, &own).await.is_ok()
    }

    #[tokio::test]
    async fn only_a_visible_device_takes_connections() {
        let service = start_service().await;
        let set_visibility = |mode| {
            let mut settings = service.core.current_settings();
            settings.visibility_mode = mode;
            service.core.dispatch(CoreCommand::UpdateSettings { settings }, now_unix_ms()).unwrap();
        };
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(can_connect(service.port).await);
        for mode in [VisibilityMode::Hidden, VisibilityMode::ContactsOnly] {
            set_visibility(mode);
            tokio::time::sleep(Duration::from_millis(300)).await;
            assert!(!can_connect(service.port).await, "{mode:?}");
        }
        set_visibility(VisibilityMode::Everyone);
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(can_connect(service.port).await);

        service.core.dispatch(CoreCommand::SetQuickShareCompat { enabled: false }, now_unix_ms()).unwrap();
        tokio::time::sleep(Duration::from_millis(300)).await;
        assert!(!can_connect(service.port).await, "switched off");
        let _ = service.shutdown.send(true);
    }

    fn found(endpoint_id: &[u8; 4], last_number: u8, name: Option<&str>, qr_data: Option<Vec<u8>>) -> FoundEndpoint {
        FoundEndpoint {
            endpoint_id: *endpoint_id,
            address: SocketAddr::from(([192, 168, 1, last_number], 4_000)),
            info: EndpointInfo { kind: DeviceKind::Phone, name: name.map(Into::into), qr_data },
        }
    }

    async fn idle_service(core: &NexSendCore) -> Service {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        Service::new(core, listener, new_dir("idle")).await
    }

    #[tokio::test]
    async fn devices_with_the_same_name_stay_apart_and_leave_one_by_one() {
        let core = core_named("Viewer");
        let mut service = idle_service(&core).await;
        service.list(found(b"aaaa", 7, Some("Galaxy"), None));
        service.list(found(b"bbbb", 8, Some("Galaxy"), None));
        service.list(found(b"cccc", 9, None, None));
        let devices = core.state_snapshot(now_unix_ms()).nearby_devices;
        assert_eq!(devices.len(), 2, "a phone that hides its name is not listed");
        let registry = ProtocolRegistry::with_default_adapters();
        for device in &devices {
            assert_eq!(device.protocol_kind, PeerProtocolKind::QuickShare);
            let target = registry.resolve_target_for_device(&core, &device.profile.device_id).unwrap();
            assert_eq!(target.protocol, PeerProtocolKind::QuickShare);
        }
        service.unlist(*b"aaaa");
        // The remaining phone must not slip into the place of the one that left.
        service.list(found(b"bbbb", 8, Some("Galaxy"), None));
        assert!(core.discovered_peer(&device_id_for_name("Galaxy")).is_none());
        let left = core.state_snapshot(now_unix_ms()).nearby_devices;
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].endpoints[0].address, "quickshare://192.168.1.8:4000");
        core.dispatch(CoreCommand::SetQuickShareCompat { enabled: false }, now_unix_ms()).unwrap();
        assert!(core.state_snapshot(now_unix_ms()).nearby_devices.is_empty());
    }

    #[tokio::test]
    async fn a_phone_with_nexsend_is_listed_once() {
        let core = core_named("Viewer");
        let mut service = idle_service(&core).await;
        service.list(found(b"aaaa", 7, Some("Galaxy"), None));
        let native = crate::identity::LocalDeviceIdentity::generate(
            "Galaxy",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        core.notify_peer_discovered(
            native.profile,
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.7:53319".into(),
                rtt_ms: None,
            }],
            now_unix_ms(),
        );
        service.list(found(b"aaaa", 7, Some("Galaxy"), None));
        let devices = core.state_snapshot(now_unix_ms()).nearby_devices;
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[0].protocol_kind, PeerProtocolKind::NexSend);
    }

    #[tokio::test]
    async fn the_phone_that_scanned_the_code_gets_proof() {
        let core = core_named("Shower");
        assert_eq!(core.state_snapshot(now_unix_ms()).quickshare_qr_url, None);
        core.dispatch(CoreCommand::QuickShareShowQr, now_unix_ms()).unwrap();
        let qr = core.quickshare_qr().unwrap();
        assert_eq!(core.state_snapshot(now_unix_ms()).quickshare_qr_url, Some(qr.url()));

        // The phone: announces the token, takes the connection and reads the proof.
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let phone = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let (mut link, _) = Link::accept(stream).await.unwrap();
            loop {
                if let Received::Bytes { data, .. } = link.reader.next().await.unwrap() {
                    if let Ok(ShareFrame::PairedKeyEncryption { qr_signature, .. }) = ShareFrame::decode(&data) {
                        return (qr_signature, link.keys.auth_string);
                    }
                }
            }
        });
        let mut service = idle_service(&core).await;
        service.list(FoundEndpoint {
            address,
            ..found(b"aaaa", 7, Some("Pixel"), Some(qr.key.advertising_token.to_vec()))
        });
        let device = core.state_snapshot(now_unix_ms()).nearby_devices.remove(0);
        assert!(device.discovery_methods.contains(&DiscoveryMethod::ManualCodeOrQr));

        let source = new_dir("qr_source");
        let sending = start_sending(&core, &device.endpoints[0].address, "tx", vec![file(&source, "a", b"a")]);
        let (signature, auth_string) = phone.await.unwrap();
        let signature = p256::ecdsa::Signature::from_slice(&signature.expect("a proof")).unwrap();
        assert!(qr.key.verifying_key().verify(&auth_string, &signature).is_ok());
        assert!(sending.await.unwrap().is_err(), "the phone hung up");
    }

    #[test]
    fn the_qr_code_needs_the_setting_and_ends() {
        let core = core_named("Shower");
        core.dispatch(CoreCommand::SetQuickShareCompat { enabled: false }, now_unix_ms()).unwrap();
        assert!(core.dispatch(CoreCommand::QuickShareShowQr, now_unix_ms()).is_err());
        core.dispatch(CoreCommand::SetQuickShareCompat { enabled: true }, now_unix_ms()).unwrap();
        core.dispatch(CoreCommand::QuickShareShowQr, now_unix_ms()).unwrap();
        let later = now_unix_ms() + QR_LIFETIME_MS + 1_000;
        assert_eq!(core.state_snapshot(later).quickshare_qr_url, None);
    }

    #[test]
    fn on_unless_the_user_turns_it_off() {
        assert!(AppSettings::default().enable_quickshare_compat);
        let older: AppSettings = {
            let mut value = serde_json::to_value(AppSettings::default()).unwrap();
            value.as_object_mut().unwrap().remove("enable_quickshare_compat");
            serde_json::from_value(value).unwrap()
        };
        assert!(older.enable_quickshare_compat, "settings saved by an older version still load");
        use crate::protocol_adapter::ProtocolAdapter;
        assert!(QuickShareAdapter.is_enabled(&older));
        let off = AppSettings { enable_quickshare_compat: false, ..older };
        assert!(!QuickShareAdapter.is_enabled(&off));
    }

    #[test]
    fn names_are_made_readable() {
        assert_eq!(readable_name("  Ada's\nphone "), "Ada'sphone");
        assert_eq!(readable_name("\u{202E}gpj.exe"), "gpj.exe");
        assert_eq!(readable_name(""), "Quick Share device");
        assert_eq!(readable_name(&"x".repeat(500)).len(), 64);
    }

    #[test]
    fn one_address_cannot_take_every_connection() {
        let counts = Arc::default();
        let address: IpAddr = "192.168.1.7".parse().unwrap();
        let slots: Vec<_> = (0..MAX_CONNECTIONS_PER_ADDRESS)
            .map(|_| AddressSlot::take(&counts, address).expect("room"))
            .collect();
        assert!(AddressSlot::take(&counts, address).is_none());
        assert!(AddressSlot::take(&counts, "192.168.1.8".parse().unwrap()).is_some());
        drop(slots);
        for _ in MAX_CONNECTIONS_PER_ADDRESS..MAX_CONNECTIONS_PER_MINUTE {
            assert!(AddressSlot::take(&counts, address).is_some());
        }
        assert!(AddressSlot::take(&counts, address).is_none(), "too many in one minute");
    }
}
