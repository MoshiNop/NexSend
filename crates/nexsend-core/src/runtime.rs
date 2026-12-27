//! Unified async background daemon (`NexSendRuntime`) that coordinates live UDP discovery
//! heartbeats & rebinds, stale peer eviction, concurrent incoming encrypted LAN transfers,
//! and the concurrent embedded Browser Sharing HTTP server.

use crate::diagnostics::Evidence;
use crate::discovery::{VisibilityMode, MAX_BEACON_INTERVAL_SECS, MIN_BEACON_INTERVAL_SECS};
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::net_discovery::{
    bind_mdns_socket, build_mdns_announcement, build_mdns_ptr_query, is_mdns_nexsend_ptr_query,
    mdns_socket_hears_announcements, parse_mdns_nexsend_hints, refresh_mdns_socket,
    silent_peer_probe_targets, BeaconKind, UdpDiscoveryNode, MDNS_MULTICAST_IPV4, MDNS_PORT,
    NEXSEND_MULTICAST_IPV4,
};
use crate::net_transport::receive_stream_over_lan;
use crate::discovery::PeerProtocolKind;
use crate::subnet_sweep::{SweepKind, FULL_SWEEP_HOSTS, REPEATED_SWEEP_HOSTS};
use crate::transport::TransportKind;
use crate::net_web_share::{serve_http_stream_with_permit, BrowserShareHttpServer};
pub use crate::resume_journal::sweep_stale_temp_files;
use std::collections::{BTreeMap, HashMap};
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU16, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;
use tokio::sync::{watch, Semaphore};
use tokio::task::JoinHandle;

const MAX_CONCURRENT_LAN_CONNECTIONS: usize = 64;
const MAX_CONCURRENT_LAN_PER_IP: usize = 16;
const MAX_CONCURRENT_WEB_CONNECTIONS: usize = 128;

struct IpSlotGuard {
    ip: IpAddr,
    counts: Arc<Mutex<HashMap<IpAddr, usize>>>,
}

impl IpSlotGuard {
    fn try_acquire(ip: IpAddr, counts: Arc<Mutex<HashMap<IpAddr, usize>>>, max_per_ip: usize) -> Option<Self> {
        {
            let mut guard = counts.lock().unwrap_or_else(|e| e.into_inner());
            let cur = guard.get(&ip).copied().unwrap_or(0);
            if cur >= max_per_ip {
                return None;
            }
            guard.insert(ip, cur + 1);
        }
        Some(Self { ip, counts })
    }
}

impl Drop for IpSlotGuard {
    fn drop(&mut self) {
        let mut guard = self.counts.lock().unwrap_or_else(|e| e.into_inner());
        let remove = match guard.get_mut(&self.ip) {
            Some(c) => {
                *c = c.saturating_sub(1);
                *c == 0
            }
            None => false,
        };
        if remove {
            guard.remove(&self.ip);
        }
    }
}

/// Shortest and longest time between two sweeps while no device is in view.
const SWEEP_AGAIN_MIN_MS: u64 = 15_000;
const SWEEP_AGAIN_MAX_MS: u64 = 120_000;

/// Decides when to ask every address of the local subnets, because some networks drop the
/// broadcasts that normally find devices.
///
/// It happens once on every new network, then only while nobody is in view, less and less often.
#[derive(Debug, Default)]
pub(crate) struct SweepSchedule {
    network: Option<(u64, Vec<String>, VisibilityMode)>,
    again_at_ms: u64,
    wait_ms: u64,
}

impl SweepSchedule {
    /// How many addresses to ask now, if any. `network` changes when this device joins another
    /// network, which may give it the same address as before.
    pub(crate) fn hosts_due(
        &mut self,
        now_ms: u64,
        network: u64,
        local_ips: &[String],
        visibility: VisibilityMode,
        someone_in_view: bool,
    ) -> Option<usize> {
        let mut ips: Vec<String> =
            local_ips.iter().filter(|ip| !ip.starts_with("127.")).cloned().collect();
        ips.sort();
        if ips.is_empty() || visibility == VisibilityMode::Hidden {
            self.network = None;
            return None;
        }
        let network = Some((network, ips, visibility));
        let is_new = self.network != network;
        if is_new {
            self.network = network;
            self.wait_ms = SWEEP_AGAIN_MIN_MS;
        } else if someone_in_view {
            self.wait_ms = SWEEP_AGAIN_MIN_MS;
            self.again_at_ms = now_ms + self.wait_ms;
            return None;
        } else if now_ms < self.again_at_ms {
            return None;
        } else {
            self.wait_ms = (self.wait_ms * 2).min(SWEEP_AGAIN_MAX_MS);
        }
        self.again_at_ms = now_ms + self.wait_ms;
        Some(if is_new { FULL_SWEEP_HOSTS } else { REPEATED_SWEEP_HOSTS })
    }
}

/// Time between two beacons while nobody looks at the app and nobody depends on frequent ones.
const RESTING_BEACON_INTERVAL: Duration = Duration::from_secs(10);

/// Heartbeats between attempts to get the mDNS port when another program holds it.
const MDNS_RETRY_TICKS: u64 = 15;

/// Configuration for launching a live `NexSendRuntime`.
#[derive(Debug, Clone)]
pub struct RuntimeConfig {
    pub discovery_bind_addr: SocketAddr,
    pub transfer_bind_addr: SocketAddr,
    pub browser_share_bind_addr: SocketAddr,
    pub download_dir: PathBuf,
    pub heartbeat_interval: Duration,
}

impl Default for RuntimeConfig {
    fn default() -> Self {
        Self {
            discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], 53318)),
            transfer_bind_addr: SocketAddr::from(([0, 0, 0, 0], 53319)),
            browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], 53320)),
            download_dir: std::env::temp_dir().join("NexSendDownloads"),
            heartbeat_interval: Duration::from_secs(2),
        }
    }
}

/// Handle to a running `NexSendRuntime` daemon; calling `shutdown()` broadcasts `Goodbye` and stops all background tasks.
pub struct NexSendRuntime {
    pub discovery_addr: SocketAddr,
    pub transfer_addr: SocketAddr,
    pub browser_share_addr: SocketAddr,
    core: NexSendCore,
    udp_node: Arc<RwLock<Arc<UdpDiscoveryNode>>>,
    live_tx_port: Arc<AtomicU16>,
    shutdown_tx: watch::Sender<bool>,
    tasks: Vec<JoinHandle<()>>,
}

impl NexSendRuntime {
    /// Binds all local sockets and spawns the discovery, concurrent transfer receiver, and concurrent browser share loops.
    pub async fn start(core: NexSendCore, config: RuntimeConfig) -> CoreResult<Self> {
        let _ = sweep_stale_temp_files(&config.download_dir, Duration::from_secs(7 * 24 * 3600)).await;
        let snap = core.state_snapshot(now_ms());
        let multicast_ip = snap
            .settings
            .multicast_address
            .parse::<Ipv4Addr>()
            .unwrap_or(NEXSEND_MULTICAST_IPV4);

        let tcp_listener = TcpListener::bind(config.transfer_bind_addr)
            .await
            .map_err(|e| {
                if e.kind() == std::io::ErrorKind::AddrInUse {
                    CoreError::PortInUse {
                        port: config.transfer_bind_addr.port(),
                    }
                } else {
                    CoreError::ConnectionFailed {
                        detail: format!("Failed to bind transfer listener: {e}"),
                    }
                }
            })?;
        let transfer_addr = tcp_listener.local_addr().map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;

        let udp_node = Arc::new(
            UdpDiscoveryNode::bind_with_multicast(
                config.discovery_bind_addr,
                multicast_ip,
                core.local_identity(),
                transfer_addr.port(),
            )
            .await?,
        );
        let discovery_addr = udp_node.local_addr()?;

        let web_server = if core.desired_browser_share_running() {
            match bind_browser_share_with_fallback(
                config.browser_share_bind_addr.ip(),
                config.browser_share_bind_addr.port(),
                config.download_dir.clone(),
                true,
            )
            .await
            {
                Ok((srv, fallback_note)) => {
                    let bound_port = srv.local_addr().map(|a| a.port()).ok();
                    if let Some(msg) = fallback_note {
                        core.sync_browser_share_listener_state(true, bound_port, Some(msg), now_ms());
                    } else if let Some(port) = bound_port {
                        core.sync_browser_share_listener_state(true, Some(port), None, now_ms());
                    }
                    Some(Arc::new(srv))
                }
                Err(e) => {
                    core.sync_browser_share_listener_state(
                        false,
                        None,
                        Some(format!("Web Share server could not start: {}", e.user_message())),
                        now_ms(),
                    );
                    None
                }
            }
        } else {
            None
        };
        let browser_share_addr = web_server
            .as_ref()
            .and_then(|srv| srv.local_addr().ok())
            .unwrap_or(config.browser_share_bind_addr);

        let (shutdown_tx, shutdown_rx) = watch::channel(false);
        let live_tx_port = Arc::new(AtomicU16::new(transfer_addr.port()));
        let udp_slot = Arc::new(RwLock::new(udp_node.clone()));
        let mut tasks = Vec::with_capacity(4);

        udp_node.join_multicast_on_ips(multicast_ip, &snap.local_ips);
        let mut mdns_sock = if config.discovery_bind_addr.ip().is_loopback() {
            None
        } else {
            bind_mdns_socket(&snap.local_ips).await
        };

        // 1. UDP Discovery Receiver + Periodic Signed Presence & mDNS Broadcast + Live Reconfig Loop
        {
            let core_disc = core.clone();
            let mut active_udp = udp_node.clone();
            let udp_slot_disc = udp_slot.clone();
            let base_bind_ip = config.discovery_bind_addr.ip();
            let mut last_cfg_disc_port = snap.settings.discovery_port;
            let mut active_disc_port = discovery_addr.port();
            let mut active_mcast = multicast_ip;
            let tx_port_ref = live_tx_port.clone();
            let mut rx = shutdown_rx.clone();
            let mut reconfig_rx = core.subscribe_reconfig();
            let interval = config.heartbeat_interval;

            tasks.push(tokio::spawn(async move {
                let mut ticker = tokio::time::interval(interval);
                // After a computer slept there is no point in catching up on missed heartbeats.
                ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
                let full_rate_secs = interval
                    .as_secs()
                    .clamp(MIN_BEACON_INTERVAL_SECS, MAX_BEACON_INTERVAL_SECS);
                let mut attention_rx = core_disc.subscribe_attention();
                let mut passed_on_rx = core_disc.subscribe_mdns_answers();
                let mut was_in_background = core_disc.is_app_in_background();
                let mut was_resting = false;
                let mut beacon_count = 0u64;
                let mut last_beacon = tokio::time::Instant::now();
                let mut mdns_buf = [0u8; 2048];
                let mdns_mcast_addr = SocketAddr::new(IpAddr::V4(MDNS_MULTICAST_IPV4), MDNS_PORT);
                let mut tick_count = 0u64;
                let mut sweeps = SweepSchedule::default();
                let started = tokio::time::Instant::now();
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                active_udp.stop_sweeps();
                                break;
                            }
                        }
                        // The next heartbeat follows at once, see `ticker.tick()` below.
                        _ = attention_rx.changed() => ticker.reset_immediately(),
                        _ = reconfig_rx.changed() => {
                            let s = core_disc.state_snapshot(now_ms());
                            let cur_id = core_disc.local_identity();
                            let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                            let should_hide = s.effective_visibility == VisibilityMode::Hidden || !core_disc.is_server_running();
                            if should_hide && !base_bind_ip.is_loopback() {
                                let mcast_target = SocketAddr::new(IpAddr::V4(active_mcast), active_disc_port);
                                let bcast_target = SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), active_disc_port);
                                let _ = active_udp.send_beacon_with_identity(BeaconKind::Goodbye, mcast_target, &cur_id, cur_tx_port, None).await;
                                let _ = active_udp.send_beacon_with_identity(BeaconKind::Goodbye, bcast_target, &cur_id, cur_tx_port, None).await;
                            }
                            let new_mcast = s.settings.multicast_address.parse::<Ipv4Addr>().unwrap_or(NEXSEND_MULTICAST_IPV4);
                            let disc_port_changed = s.settings.discovery_port != last_cfg_disc_port
                                && s.settings.discovery_port != active_disc_port;
                            if disc_port_changed || new_mcast != active_mcast {
                                let requested_port = s.settings.discovery_port;
                                let new_bind = SocketAddr::new(base_bind_ip, requested_port);
                                match UdpDiscoveryNode::bind_with_multicast(
                                    new_bind,
                                    new_mcast,
                                    cur_id,
                                    cur_tx_port,
                                ).await {
                                    Ok(rebound) => {
                                        rebound.join_multicast_on_ips(new_mcast, &s.local_ips);
                                        active_udp.stop_sweeps();
                                        active_udp = Arc::new(rebound);
                                        if let Ok(mut slot) = udp_slot_disc.write() {
                                            *slot = active_udp.clone();
                                        }
                                        if let Ok(bound_addr) = active_udp.local_addr() {
                                            active_disc_port = bound_addr.port();
                                        }
                                        last_cfg_disc_port = requested_port;
                                        active_mcast = new_mcast;
                                    }
                                    Err(e) => {
                                        last_cfg_disc_port = active_disc_port;
                                        core_disc.revert_failed_port_rebind(
                                            Some(active_disc_port),
                                            None,
                                            None,
                                            format!(
                                                "Could not bind discovery port {requested_port}: {e}. Reverted to active port {active_disc_port}."
                                            ),
                                            now_ms(),
                                        );
                                    }
                                }
                            } else {
                                active_udp.join_multicast_on_ips(active_mcast, &s.local_ips);
                            }
                            if !base_bind_ip.is_loopback() {
                                mdns_sock = refresh_mdns_socket(mdns_sock.take(), &s.local_ips).await;
                            }
                        }
                        _ = ticker.tick() => {
                            tick_count = tick_count.wrapping_add(1);
                            let now = now_ms();
                            core_disc.prune_stale_peers(now);
                            if core_disc.is_server_running()
                                && core_disc.is_lan_discovery_enabled()
                                && !base_bind_ip.is_loopback()
                            {
                                let s = core_disc.state_snapshot(now);
                                // Another program may have held the mDNS port until now.
                                if tick_count.is_multiple_of(MDNS_RETRY_TICKS)
                                    && !mdns_socket_hears_announcements(mdns_sock.as_ref())
                                {
                                    mdns_sock = refresh_mdns_socket(mdns_sock.take(), &s.local_ips).await;
                                }
                                let someone_in_view = s.nearby_devices.iter().any(|d| {
                                    d.protocol_kind == PeerProtocolKind::NexSend
                                        && d.endpoints.iter().any(|e| e.kind == TransportKind::Lan)
                                });
                                let in_background = core_disc.is_app_in_background();
                                let came_to_front = was_in_background && !in_background;
                                was_in_background = in_background;
                                let resting = core_disc.beacons_may_rest(now);
                                // The beacon that starts a slower rate tells others to expect it.
                                let beacon_due = resting != was_resting
                                    || came_to_front
                                    || !resting
                                    || last_beacon.elapsed() + interval / 2 >= RESTING_BEACON_INTERVAL;
                                was_resting = resting;
                                active_udp.set_beacon_interval_secs(if resting {
                                    RESTING_BEACON_INTERVAL.as_secs().max(full_rate_secs)
                                } else {
                                    full_rate_secs
                                });

                                if let Some(hosts) = sweeps.hosts_due(
                                    started.elapsed().as_millis() as u64,
                                    core_disc.network_generation(),
                                    &s.local_ips,
                                    s.effective_visibility,
                                    someone_in_view,
                                ) {
                                    if s.effective_visibility == VisibilityMode::Everyone {
                                        active_udp.broadcast_probe(&core_disc, None).await;
                                    }
                                    active_udp.spawn_sweep(&core_disc, SweepKind::Automatic, hosts, None);
                                } else if came_to_front
                                    && s.effective_visibility == VisibilityMode::Everyone
                                {
                                    // Others may announce themselves rarely, so ask them.
                                    active_udp.broadcast_probe(&core_disc, None).await;
                                }
                                let silent = core_disc.silent_peers(now);
                                for target in silent_peer_probe_targets(&silent, s.effective_visibility, active_disc_port) {
                                    let _ = active_udp
                                        .send_beacon_with_identity_and_code(
                                            BeaconKind::Probe,
                                            target,
                                            &core_disc.local_identity(),
                                            tx_port_ref.load(Ordering::Relaxed),
                                            core_disc.active_room_code(),
                                            Some(core_disc.local_short_access_code()),
                                        )
                                        .await;
                                }
                                if beacon_due {
                                    last_beacon = tokio::time::Instant::now();
                                    beacon_count = beacon_count.wrapping_add(1);
                                }
                                if !beacon_due {
                                    // Nothing to say yet.
                                } else if s.effective_visibility == VisibilityMode::ContactsOnly {
                                    // Contacts only: nothing that identifies this device is
                                    // broadcast. Trusted devices already in view get the signed
                                    // presence directly; others are looked for with an anonymous
                                    // rendezvous datagram only they can recognise.
                                    let room = core_disc.active_room_code();
                                    let short_code = Some(core_disc.local_short_access_code());
                                    let cur_id = core_disc.local_identity();
                                    let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                    for target in crate::net_discovery::contacts_only_presence_targets(&s.nearby_devices, active_disc_port) {
                                        let _ = active_udp.send_beacon_with_identity_and_code(BeaconKind::Presence, target, &cur_id, cur_tx_port, room.clone(), short_code.clone()).await;
                                    }
                                    let trusted_ids = crate::net_discovery::trusted_contact_device_ids(&s.trusted_devices);
                                    let mcast_target = SocketAddr::new(IpAddr::V4(active_mcast), active_disc_port);
                                    let bcast_target = SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), active_disc_port);
                                    let _ = active_udp.send_contact_rendezvous(mcast_target, &cur_id.profile.device_id, &trusted_ids).await;
                                    let _ = active_udp.send_contact_rendezvous(bcast_target, &cur_id.profile.device_id, &trusted_ids).await;
                                } else if s.effective_visibility == VisibilityMode::Everyone {
                                    let room = core_disc.active_room_code();
                                    let short_code = Some(core_disc.local_short_access_code());
                                    let cur_id = core_disc.local_identity();
                                    let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                    let mcast_target = SocketAddr::new(IpAddr::V4(active_mcast), active_disc_port);
                                    let bcast_target = SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), active_disc_port);
                                    let _ = active_udp.send_beacon_with_identity_and_code(BeaconKind::Presence, mcast_target, &cur_id, cur_tx_port, room.clone(), short_code.clone()).await;
                                    let _ = active_udp.send_beacon_with_identity_and_code(BeaconKind::Presence, bcast_target, &cur_id, cur_tx_port, room, short_code).await;
                                    if let Some(ref msock) = mdns_sock {
                                        if resting || beacon_count % 2 == 1 {
                                            let host_ip = s.local_ips.iter().find_map(|ip| ip.parse::<Ipv4Addr>().ok());
                                            let ann = build_mdns_announcement(
                                                &cur_id.profile.device_id,
                                                &cur_id.profile.display_name,
                                                cur_tx_port,
                                                active_disc_port,
                                                host_ip,
                                            );
                                            let q = build_mdns_ptr_query(true);
                                            let mcast_targets = crate::net_discovery::enumerate_os_ipv4_broadcast_targets(true);
                                            for (iface_ip, _) in &mcast_targets {
                                                let _ = socket2::SockRef::from(msock).set_multicast_if_v4(iface_ip);
                                                let _ = msock.send_to(&ann, mdns_mcast_addr).await;
                                                let _ = msock.send_to(&q, mdns_mcast_addr).await;
                                            }
                                            if !mcast_targets.is_empty() {
                                                let _ = socket2::SockRef::from(msock).set_multicast_if_v4(&Ipv4Addr::UNSPECIFIED);
                                            } else if crate::net_discovery::default_route_is_local_only() {
                                                let _ = msock.send_to(&ann, mdns_mcast_addr).await;
                                                let _ = msock.send_to(&q, mdns_mcast_addr).await;
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        res = active_udp.recv_and_process_once(&core_disc) => {
                            let _ = res;
                        }
                        mdns_res = async {
                            let received = async {
                                match mdns_sock.as_ref() {
                                    Some(sock) => sock.recv_from(&mut mdns_buf).await.ok(),
                                    None => std::future::pending().await,
                                }
                            };
                            tokio::select! {
                                received = received => received,
                                // Answers that reached the Quick Share socket on the same port.
                                Ok((packet, source)) = passed_on_rx.recv() => {
                                    let len = packet.len().min(mdns_buf.len());
                                    mdns_buf[..len].copy_from_slice(&packet[..len]);
                                    Some((len, source))
                                }
                            }
                        } => {
                            if let Some((len, src_addr)) = mdns_res {
                                core_disc.note_evidence(Evidence::Mdns, src_addr.ip(), now_ms());
                                let pkt = &mdns_buf[..len];
                                let cur_id = core_disc.local_identity();
                                let s = core_disc.state_snapshot(now_ms());
                                if core_disc.is_server_running()
                                    && s.effective_visibility != VisibilityMode::Hidden
                                {
                                    // An mDNS query is anonymous, so only a device visible to
                                    // everyone answers it with its name.
                                    if s.effective_visibility == VisibilityMode::Everyone
                                        && is_mdns_nexsend_ptr_query(pkt)
                                    {
                                        let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                        let host_ip = s
                                            .local_ips
                                            .iter()
                                            .find_map(|ip| ip.parse::<Ipv4Addr>().ok());
                                        let ann = build_mdns_announcement(
                                            &cur_id.profile.device_id,
                                            &cur_id.profile.display_name,
                                            cur_tx_port,
                                            active_disc_port,
                                            host_ip,
                                        );
                                        if let Some(ref msock) = mdns_sock {
                                            let _ = msock.send_to(&ann, src_addr).await;
                                        }
                                    }
                                    for hint in parse_mdns_nexsend_hints(pkt) {
                                        if hint.device_id != cur_id.profile.device_id
                                            && hint.discovery_port > 0
                                        {
                                            let probe_addr =
                                                SocketAddr::new(src_addr.ip(), hint.discovery_port);
                                            // Anyone can announce a service, so contacts-only
                                            // mode must not answer one with this device's name.
                                            if s.effective_visibility != VisibilityMode::Everyone {
                                                let trusted_ids = crate::net_discovery::trusted_contact_device_ids(&s.trusted_devices);
                                                let _ = active_udp.send_contact_rendezvous(probe_addr, &cur_id.profile.device_id, &trusted_ids).await;
                                                continue;
                                            }
                                            let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                            let room = core_disc.active_room_code();
                                            let short_code =
                                                Some(core_disc.local_short_access_code());
                                            let _ = active_udp
                                                .send_beacon_with_identity_and_code(
                                                    BeaconKind::Probe,
                                                    probe_addr,
                                                    &cur_id,
                                                    cur_tx_port,
                                                    room,
                                                    short_code,
                                                )
                                                .await;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }));
        }

        // 2. Concurrent Incoming Encrypted Transfer Listener Loop
        {
            let core_tx = core.clone();
            let mut save_dir = config.download_dir.clone();
            let mut last_cfg_dl_dir = snap.settings.save_rules.default_download_dir.clone();
            let base_bind_ip = config.transfer_bind_addr.ip();
            let mut last_cfg_tx_port = snap.settings.transfer_port;
            let mut active_tx_port = transfer_addr.port();
            let tx_port_ref = live_tx_port.clone();
            let udp_port_sync = udp_slot.clone();
            let mut listener = tcp_listener;
            let mut rx = shutdown_rx.clone();
            let mut reconfig_rx = core.subscribe_reconfig();
            let lan_conn_limit = Arc::new(Semaphore::new(MAX_CONCURRENT_LAN_CONNECTIONS));
            let lan_ip_counts: Arc<Mutex<HashMap<IpAddr, usize>>> = Arc::new(Mutex::new(HashMap::new()));

            tasks.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                break;
                            }
                        }
                        _ = reconfig_rx.changed() => {
                            let s = core_tx.state_snapshot(now_ms());
                            let new_port = s.settings.transfer_port;
                            if new_port != last_cfg_tx_port && new_port != active_tx_port {
                                match TcpListener::bind(SocketAddr::new(base_bind_ip, new_port)).await {
                                    Ok(new_l) => {
                                        if let Ok(addr) = new_l.local_addr() {
                                            active_tx_port = addr.port();
                                            tx_port_ref.store(active_tx_port, Ordering::Relaxed);
                                            if let Ok(cur_udp) = udp_port_sync.read() {
                                                cur_udp.set_transfer_port(active_tx_port);
                                            }
                                        }
                                        listener = new_l;
                                        last_cfg_tx_port = new_port;
                                    }
                                    Err(e) => {
                                        last_cfg_tx_port = active_tx_port;
                                        core_tx.revert_failed_port_rebind(
                                            None,
                                            Some(active_tx_port),
                                            None,
                                            format!(
                                                "Could not bind transfer port {new_port}: {e}. Reverted to active port {active_tx_port}."
                                            ),
                                            now_ms(),
                                        );
                                    }
                                }
                            }
                            let cur_dl = s.settings.save_rules.default_download_dir;
                            if !cur_dl.trim().is_empty() && cur_dl != last_cfg_dl_dir {
                                save_dir = PathBuf::from(&cur_dl);
                                last_cfg_dl_dir = cur_dl;
                            }
                        }
                        accept_res = listener.accept() => {
                            if let Ok((stream, peer_addr)) = accept_res {
                                if !core_tx.is_server_running() {
                                    drop(stream);
                                    continue;
                                }
                                core_tx.note_evidence(
                                    Evidence::IncomingConnection,
                                    peer_addr.ip(),
                                    now_ms(),
                                );
                                let ip_limit = if peer_addr.ip().is_loopback() {
                                    MAX_CONCURRENT_LAN_CONNECTIONS
                                } else {
                                    MAX_CONCURRENT_LAN_PER_IP
                                };
                                let Some(ip_guard) = IpSlotGuard::try_acquire(
                                    peer_addr.ip(),
                                    lan_ip_counts.clone(),
                                    ip_limit,
                                ) else {
                                    drop(stream);
                                    continue;
                                };
                                let Ok(permit) = lan_conn_limit.clone().try_acquire_owned() else {
                                    drop(stream);
                                    drop(ip_guard);
                                    continue;
                                };
                                let c = core_tx.clone();
                                let dir = save_dir.clone();
                                tokio::spawn(async move {
                                    let _permit = permit;
                                    let _ip_guard = ip_guard;
                                    if let Err(err) = receive_stream_over_lan(&c, stream, &dir, BTreeMap::new()).await {
                                        tracing::warn!(%err, "Incoming encrypted LAN transfer failed");
                                    }
                                });
                            }
                        }
                    }
                }
            }));
        }

        // 3. Concurrent Embedded Browser Sharing HTTP Server Loop (Lifecycle-Managed Start/Stop/Restart)
        {
            let core_web = core.clone();
            let mut web_srv: Option<Arc<BrowserShareHttpServer>> = web_server;
            let base_bind_ip = config.browser_share_bind_addr.ip();
            let mut active_web_port = web_srv
                .as_ref()
                .and_then(|s| s.local_addr().ok().map(|a| a.port()))
                .unwrap_or(snap.settings.browser_share_port);
            let mut save_dir = config.download_dir.clone();
            let mut last_cfg_dl_dir = snap.settings.save_rules.default_download_dir.clone();
            let mut rx = shutdown_rx;
            let mut reconfig_rx = core.subscribe_reconfig();
            let web_conn_limit = Arc::new(Semaphore::new(MAX_CONCURRENT_WEB_CONNECTIONS));

            tasks.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                drop(web_srv);
                                break;
                            }
                        }
                        _ = reconfig_rx.changed() => {
                            let s = core_web.state_snapshot(now_ms());
                            let cur_dl = s.settings.save_rules.default_download_dir.clone();
                            let dl_changed = !cur_dl.trim().is_empty() && cur_dl != last_cfg_dl_dir;
                            if dl_changed {
                                save_dir = PathBuf::from(&cur_dl);
                                last_cfg_dl_dir = cur_dl;
                            }

                            let desired_running = core_web.desired_browser_share_running();
                            let target_port = s.settings.browser_share_port;
                            let port_changed = target_port != active_web_port;

                            if !desired_running {
                                // Drop listener cleanly to close port and avoid stale/duplicate servers.
                                if web_srv.take().is_some() {
                                    tracing::info!("Browser Share HTTP listener stopped");
                                }
                            } else if web_srv.is_none() || port_changed || dl_changed {
                                let prev_port = active_web_port;
                                // Only drop the old listener first when rebinding the same port or directory;
                                // when switching to a different port, keep the existing listener alive until the new bind succeeds.
                                let had_listener = web_srv.is_some();
                                let must_release_first = web_srv.is_some() && !port_changed;
                                if must_release_first {
                                    web_srv = None;
                                    tokio::time::sleep(Duration::from_millis(25)).await;
                                }
                                let allow_fallback = !(had_listener && port_changed);
                                match bind_browser_share_with_fallback(
                                    base_bind_ip,
                                    target_port,
                                    save_dir.clone(),
                                    allow_fallback,
                                )
                                .await
                                {
                                    Ok((new_srv, fallback_note)) => {
                                        let bound_port = new_srv
                                            .local_addr()
                                            .map(|a| a.port())
                                            .unwrap_or(target_port);
                                        active_web_port = bound_port;
                                        web_srv = Some(Arc::new(new_srv));
                                        core_web.sync_browser_share_listener_state(
                                            true,
                                            Some(bound_port),
                                            fallback_note,
                                            now_ms(),
                                        );
                                    }
                                    Err(e) => {
                                        if had_listener && port_changed && prev_port != 0 {
                                            core_web.revert_failed_port_rebind(
                                                None,
                                                None,
                                                Some(prev_port),
                                                format!(
                                                    "Could not bind Browser Share port {target_port}: {}. Reverted to active port {prev_port}.",
                                                    e.user_message()
                                                ),
                                                now_ms(),
                                            );
                                            continue;
                                        }
                                        web_srv = None;
                                        core_web.sync_browser_share_listener_state(
                                            false,
                                            None,
                                            Some(format!(
                                                "Could not start Web Share server: {}",
                                                e.user_message()
                                            )),
                                            now_ms(),
                                        );
                                    }
                                }
                            }
                        }
                        accept_res = async {
                            match web_srv.as_ref() {
                                Some(srv) => Some(srv.accept_connection().await),
                                None => std::future::pending().await,
                            }
                        } => {
                            let Some(res) = accept_res else {
                                continue;
                            };
                            match res {
                                Ok((stream, peer_addr, dir)) => {
                                    if !core_web.desired_browser_share_running() {
                                        drop(stream);
                                        web_srv = None;
                                        continue;
                                    }
                                    let Ok(permit) = web_conn_limit.clone().try_acquire_owned() else {
                                        drop(stream);
                                        continue;
                                    };
                                    let c = core_web.clone();
                                    tokio::spawn(async move {
                                        let _ = serve_http_stream_with_permit(
                                            stream,
                                            peer_addr,
                                            c,
                                            dir,
                                            Some(permit),
                                        )
                                        .await;
                                    });
                                }
                                Err(err) => {
                                    tracing::warn!(%err, "Browser Share accept error; resetting listener");
                                    web_srv = None;
                                    tokio::time::sleep(Duration::from_millis(120)).await;
                                    if core_web.desired_browser_share_running() {
                                        let desired_port = core_web
                                            .state_snapshot(now_ms())
                                            .settings
                                            .browser_share_port;
                                        match bind_browser_share_with_fallback(
                                            base_bind_ip,
                                            desired_port,
                                            save_dir.clone(),
                                            true,
                                        )
                                        .await
                                        {
                                            Ok((new_srv, fallback_note)) => {
                                                let bound_port = new_srv
                                                    .local_addr()
                                                    .map(|a| a.port())
                                                    .unwrap_or(desired_port);
                                                active_web_port = bound_port;
                                                web_srv = Some(Arc::new(new_srv));
                                                core_web.sync_browser_share_listener_state(
                                                    true,
                                                    Some(bound_port),
                                                    fallback_note,
                                                    now_ms(),
                                                );
                                            }
                                            Err(rebind_err) => {
                                                core_web.sync_browser_share_listener_state(
                                                    false,
                                                    None,
                                                    Some(format!(
                                                        "Web Share server stopped after listener error: {}",
                                                        rebind_err.user_message()
                                                    )),
                                                    now_ms(),
                                                );
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }));
        }

        // Task #4: Outbound text, room manifest, clipboard, delta sync, and offline-queue dispatcher
        let (compat_scan_tx, compat_scan_rx) = watch::channel(0u64);
        if let Some(mut outbound_rx) = core.take_outbound_rx() {
            let core_out = core.clone();
            let scan_tx_out = compat_scan_tx.clone();
            let mut rx_shutdown = shutdown_tx.subscribe();
            tasks.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx_shutdown.changed() => {
                            if *rx_shutdown.borrow() {
                                break;
                            }
                        }
                        maybe_task = outbound_rx.recv() => {
                            let Some(task) = maybe_task else {
                                break;
                            };
                            let task_core = core_out.clone();
                            let task_scan_tx = scan_tx_out.clone();
                            tokio::spawn(async move {
                                match task {
                                    crate::engine::RuntimeOutboundTask::SendText {
                                        transfer_id,
                                        target_device_id,
                                        endpoint,
                                        text_content,
                                    } => {
                                        let reg = crate::protocol_adapter::ProtocolRegistry::with_default_adapters();
                                        let res = match reg.resolve_target_for_device(&task_core, &target_device_id) {
                                            Ok(target) => {
                                                reg.send_text_to_target(
                                                    &task_core,
                                                    &target,
                                                    &transfer_id,
                                                    &text_content,
                                                )
                                                .await
                                            }
                                            Err(_) => {
                                                crate::protocol_adapter::send_text_to_peer_endpoint(
                                                    &task_core,
                                                    &endpoint,
                                                    &transfer_id,
                                                    &text_content,
                                                )
                                                .await
                                            }
                                        };
                                        if let Err(err) = res {
                                            task_core.fail_transfer(&transfer_id, err.to_string());
                                        }
                                    }
                                    crate::engine::RuntimeOutboundTask::ScanLocalSendCompat => {
                                        task_scan_tx.send_modify(|v| *v = v.wrapping_add(1));
                                    }
                                    crate::engine::RuntimeOutboundTask::PairDropControl {
                                        action,
                                    } => {
                                        crate::pairdrop_compat::dispatch_pairdrop_control(
                                            &task_core,
                                            action,
                                        );
                                    }
                                    crate::engine::RuntimeOutboundTask::BroadcastRoomDrop {
                                        transfer_id,
                                        target_addr,
                                        room_code,
                                        dropped_items,
                                        payload_text,
                                    } => {
                                        if let Err(err) =
                                            crate::net_transport::send_room_drop_and_sync_over_lan(
                                                &task_core,
                                                target_addr,
                                                &transfer_id,
                                                &room_code,
                                                dropped_items,
                                                &payload_text,
                                            )
                                            .await
                                        {
                                            task_core.fail_transfer(&transfer_id, err.to_string());
                                        }
                                    }
                                    crate::engine::RuntimeOutboundTask::SyncRoomManifest {
                                        target_addr,
                                        room_code,
                                        dropped_items,
                                    } => {
                                        let _ =
                                            crate::net_transport::send_room_manifest_sync_over_lan(
                                                &task_core,
                                                target_addr,
                                                &room_code,
                                                dropped_items,
                                            )
                                            .await;
                                    }
                                    crate::engine::RuntimeOutboundTask::SendClipboardPush {
                                        target_addr,
                                        text_content,
                                        timestamp_unix_ms,
                                    } => {
                                        let _ =
                                            crate::net_transport::send_clipboard_push_over_lan(
                                                &task_core,
                                                target_addr,
                                                &text_content,
                                                timestamp_unix_ms,
                                            )
                                            .await;
                                    }
                                    crate::engine::RuntimeOutboundTask::SyncFolderDelta {
                                        transfer_id,
                                        target_addr,
                                        folder_path,
                                    } => {
                                        if let Err(err) =
                                            crate::folder_sync::sync_folder_delta_over_lan(
                                                &task_core,
                                                target_addr,
                                                &transfer_id,
                                                std::path::Path::new(&folder_path),
                                            )
                                            .await
                                        {
                                            task_core.fail_transfer(&transfer_id, err.to_string());
                                        }
                                    }
                                    crate::engine::RuntimeOutboundTask::SendOfflineQueuedFiles {
                                        queue_id,
                                        target_device_id,
                                        target_addr,
                                        paths,
                                        interruptions,
                                    } => {
                                        let path_bufs: Vec<PathBuf> =
                                            paths.iter().map(PathBuf::from).collect();
                                        let chunk_sz = task_core
                                            .transport_kind_for_addr(target_addr)
                                            .recommended_chunk_bytes();
                                        match crate::folder_scanner::scan_paths_for_transfer(
                                            &path_bufs, chunk_sz,
                                        )
                                        .await
                                        {
                                            Ok(scanned) if !scanned.is_empty() => {
                                                let specs: Vec<_> = scanned
                                                    .into_iter()
                                                    .map(|(spec, _)| spec)
                                                    .collect();
                                                if let Err(err) =
                                                    crate::net_transport::send_files_over_lan(
                                                        &task_core,
                                                        target_addr,
                                                        &queue_id,
                                                        &specs,
                                                        chunk_sz,
                                                    )
                                                    .await
                                                {
                                                    if matches!(
                                                        err,
                                                        CoreError::ConnectionFailed { .. }
                                                            | CoreError::ConnectionTimedOut
                                                    ) {
                                                        task_core.requeue_offline_delivery(
                                                            crate::queue::PendingOfflineDelivery {
                                                                queue_id,
                                                                target_device_id,
                                                                paths,
                                                                created_unix_ms: now_ms(),
                                                                interruptions,
                                                            },
                                                        );
                                                    } else {
                                                        task_core.fail_transfer(
                                                            &queue_id,
                                                            err.user_message(),
                                                        );
                                                    }
                                                }
                                            }
                                            Ok(_) => {}
                                            Err(err) => {
                                                task_core
                                                    .fail_transfer(&queue_id, err.user_message());
                                            }
                                        }
                                    }
                                    crate::engine::RuntimeOutboundTask::ProbeManualPeer {
                                        target_addr,
                                        placeholder_device_id,
                                        alias,
                                        is_favorite,
                                    } => {
                                        match crate::net_transport::probe_peer_profile_over_lan(
                                            &task_core,
                                            target_addr,
                                        )
                                        .await
                                        {
                                            Ok(real_profile) => {
                                                let _ = task_core.resolve_probed_manual_peer(
                                                    &placeholder_device_id,
                                                    real_profile,
                                                    target_addr,
                                                    alias,
                                                    is_favorite,
                                                    now_ms(),
                                                );
                                            }
                                            Err(CoreError::ActionUnavailable { message }) => {
                                                task_core.reject_probed_self_peer(
                                                    &placeholder_device_id,
                                                    message,
                                                );
                                            }
                                            Err(_) => {}
                                        }
                                    }
                                }
                            });
                        }
                    }
                }
            }));
        }

        // Task #5: Opt-in E2EE Internet Relay Presence & Channel Rendezvous Loop
        tasks.push(crate::relay_net::spawn_runtime_relay_presence_loop(
            core.clone(),
            shutdown_tx.subscribe(),
            core.subscribe_reconfig(),
            config.download_dir.clone(),
            config.heartbeat_interval,
        ));

        // Task #6+: Modular Protocol Adapter services (LocalSend v2.2, PairDrop WebRTC/WSPeer, ...)
        let adapter_registry = crate::protocol_adapter::ProtocolRegistry::with_default_adapters();
        let reconfig_rx = core.subscribe_reconfig();
        tasks.extend(adapter_registry.spawn_all_services(
            core.clone(),
            config.transfer_bind_addr.ip(),
            config.download_dir.clone(),
            config.heartbeat_interval,
            &shutdown_tx,
            &reconfig_rx,
            &compat_scan_rx,
        ));

        Ok(Self {
            discovery_addr,
            transfer_addr,
            browser_share_addr,
            core,
            udp_node: udp_slot,
            live_tx_port,
            shutdown_tx,
            tasks,
        })
    }

    /// Returns a cloned handle to the currently bound UDP discovery socket for lock-free probes.
    pub fn udp_node(&self) -> Arc<UdpDiscoveryNode> {
        self.udp_node
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }

    /// Returns the currently bound TCP LAN transfer listening port (reflecting any live rebinds).
    pub fn active_transfer_port(&self) -> u16 {
        self.live_tx_port.load(Ordering::Relaxed)
    }

    /// Sends a signed UDP discovery beacon (`Presence`, `Probe`, or `Goodbye`) to `target`.
    pub async fn send_beacon(&self, kind: BeaconKind, target: SocketAddr) -> CoreResult<()> {
        let s = self.core.state_snapshot(now_ms());
        let room = self.core.active_room_code();
        let identity = self.core.local_identity();
        let short_code = if s.effective_visibility == VisibilityMode::Hidden
            || kind == BeaconKind::Goodbye
        {
            None
        } else {
            Some(self.core.local_short_access_code())
        };
        let udp = self.udp_node();
        let tx_port = self.active_transfer_port();
        udp.send_beacon_with_identity_and_code(
            kind,
            target,
            &identity,
            tx_port,
            room,
            short_code,
        )
        .await
    }

    /// Reuses `UdpDiscoveryNode::scan_subnet_with_identity_and_code` to probe `a.b.c.1..=254` on `discovery_port`.
    pub async fn scan_subnet(&self, base_subnet: [u8; 3], discovery_port: u16) {
        let s = self.core.state_snapshot(now_ms());
        let identity = self.core.local_identity();
        let room = self.core.active_room_code();
        let short_code = if s.effective_visibility == VisibilityMode::Hidden {
            None
        } else {
            Some(self.core.local_short_access_code())
        };
        let udp = self.udp_node();
        let tx_port = self.active_transfer_port();
        udp.scan_subnet_with_identity_and_code(
            &identity,
            tx_port,
            base_subnet,
            discovery_port,
            room,
            short_code,
        )
        .await;
    }

    /// Broadcasts `Goodbye` on LAN discovery channels and stops all background tasks.
    pub async fn shutdown(self) {
        // A question sent after the goodbye would bring this device back into other lists.
        self.udp_node().stop_sweeps();
        if !self.discovery_addr.ip().is_loopback() {
            let s = self.core.state_snapshot(now_ms());
            let identity = self.core.local_identity();
            let udp = self.udp_node();
            let tx_port = self.active_transfer_port();
            let mcast = s
                .settings
                .multicast_address
                .parse::<Ipv4Addr>()
                .unwrap_or(NEXSEND_MULTICAST_IPV4);
            let mcast_target = SocketAddr::new(IpAddr::V4(mcast), s.settings.discovery_port);
            let bcast_target =
                SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), s.settings.discovery_port);
            let _ = udp
                .send_beacon_with_identity(
                    BeaconKind::Goodbye,
                    mcast_target,
                    &identity,
                    tx_port,
                    None,
                )
                .await;
            let _ = udp
                .send_beacon_with_identity(
                    BeaconKind::Goodbye,
                    bcast_target,
                    &identity,
                    tx_port,
                    None,
                )
                .await;
        }
        let _ = self.shutdown_tx.send(true);
        for handle in self.tasks {
            handle.abort();
        }
    }
}

async fn bind_browser_share_with_fallback(
    bind_ip: IpAddr,
    preferred_port: u16,
    save_dir: PathBuf,
    allow_ephemeral_fallback: bool,
) -> CoreResult<(BrowserShareHttpServer, Option<String>)> {
    let preferred_addr = SocketAddr::new(bind_ip, preferred_port);
    match BrowserShareHttpServer::bind(preferred_addr, save_dir.clone()).await {
        Ok(srv) => Ok((srv, None)),
        Err(CoreError::PortInUse { .. }) if allow_ephemeral_fallback => {
            // Briefly wait in case an immediately stopped listener is still releasing on the OS.
            tokio::time::sleep(Duration::from_millis(80)).await;
            match BrowserShareHttpServer::bind(preferred_addr, save_dir.clone()).await {
                Ok(srv) => Ok((srv, None)),
                Err(CoreError::PortInUse { .. }) if preferred_port != 0 => {
                    let fallback_addr = SocketAddr::new(bind_ip, 0);
                    let srv = BrowserShareHttpServer::bind(fallback_addr, save_dir).await?;
                    let actual_port = srv.local_addr().map(|a| a.port()).unwrap_or(0);
                    Ok((
                        srv,
                        Some(format!(
                            "Port {preferred_port} was already in use; Web Share moved to port {actual_port}."
                        )),
                    ))
                }
                Err(e) => Err(e),
            }
        }
        Err(e) => Err(e),
    }
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
