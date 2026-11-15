//! Unified async background daemon (`NexSendRuntime`) that coordinates live UDP discovery
//! heartbeats & rebinds, stale peer eviction, concurrent incoming encrypted LAN transfers,
//! and the concurrent embedded Browser Sharing HTTP server.

use crate::discovery::VisibilityMode;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::net_discovery::{
    bind_mdns_socket, build_mdns_announcement, build_mdns_ptr_query, is_mdns_nexsend_ptr_query,
    parse_mdns_nexsend_hints, BeaconKind, UdpDiscoveryNode, MDNS_MULTICAST_IPV4, MDNS_PORT,
    NEXSEND_MULTICAST_IPV4,
};
use crate::net_transport::receive_stream_over_lan;
use crate::net_web_share::{serve_http_stream, BrowserShareHttpServer};
use std::collections::BTreeMap;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU16, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;
use tokio::sync::{watch, Semaphore};
use tokio::task::JoinHandle;

const MAX_CONCURRENT_LAN_CONNECTIONS: usize = 64;
const MAX_CONCURRENT_WEB_CONNECTIONS: usize = 128;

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
    udp_node: Arc<UdpDiscoveryNode>,
    shutdown_tx: watch::Sender<bool>,
    tasks: Vec<JoinHandle<()>>,
}

impl NexSendRuntime {
    /// Binds all local sockets and spawns the discovery, concurrent transfer receiver, and concurrent browser share loops.
    pub async fn start(core: NexSendCore, config: RuntimeConfig) -> CoreResult<Self> {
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

        let web_server = Arc::new(
            BrowserShareHttpServer::bind(
                config.browser_share_bind_addr,
                config.download_dir.clone(),
            )
            .await?,
        );
        let browser_share_addr = web_server.local_addr()?;

        let (shutdown_tx, shutdown_rx) = watch::channel(false);
        let live_tx_port = Arc::new(AtomicU16::new(transfer_addr.port()));
        let mut tasks = Vec::with_capacity(3);

        udp_node.join_multicast_on_ips(multicast_ip, &snap.local_ips);
        let mdns_sock = if config.discovery_bind_addr.ip().is_loopback() {
            None
        } else {
            bind_mdns_socket(&snap.local_ips).await
        };

        // 1. UDP Discovery Receiver + Periodic Signed Presence & mDNS Broadcast + Live Reconfig Loop
        {
            let core_disc = core.clone();
            let mut active_udp = udp_node.clone();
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
                let mut mdns_buf = [0u8; 2048];
                let mdns_mcast_addr = SocketAddr::new(IpAddr::V4(MDNS_MULTICAST_IPV4), MDNS_PORT);
                let mut tick_count = 0u64;
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                break;
                            }
                        }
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
                            if s.settings.discovery_port != last_cfg_disc_port || new_mcast != active_mcast {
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
                                        active_udp = Arc::new(rebound);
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
                        }
                        _ = ticker.tick() => {
                            tick_count = tick_count.wrapping_add(1);
                            let now = now_ms();
                            core_disc.prune_stale_peers(now);
                            if core_disc.is_server_running() && !base_bind_ip.is_loopback() {
                                let s = core_disc.state_snapshot(now);
                                if s.effective_visibility != VisibilityMode::Hidden {
                                    let room = core_disc.active_room_code();
                                    let short_code = Some(core_disc.local_short_access_code());
                                    let cur_id = core_disc.local_identity();
                                    let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                    let mcast_target = SocketAddr::new(IpAddr::V4(active_mcast), active_disc_port);
                                    let bcast_target = SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), active_disc_port);
                                    let _ = active_udp.send_beacon_with_identity_and_code(BeaconKind::Presence, mcast_target, &cur_id, cur_tx_port, room.clone(), short_code.clone()).await;
                                    let _ = active_udp.send_beacon_with_identity_and_code(BeaconKind::Presence, bcast_target, &cur_id, cur_tx_port, room, short_code).await;
                                    if let Some(ref msock) = mdns_sock {
                                        if tick_count % 2 == 1 {
                                            let host_ip = s.local_ips.iter().find_map(|ip| ip.parse::<Ipv4Addr>().ok());
                                            let ann = build_mdns_announcement(
                                                &cur_id.profile.device_id,
                                                &cur_id.profile.display_name,
                                                cur_tx_port,
                                                active_disc_port,
                                                host_ip,
                                            );
                                            let _ = msock.send_to(&ann, mdns_mcast_addr).await;
                                            let q = build_mdns_ptr_query(true);
                                            let _ = msock.send_to(&q, mdns_mcast_addr).await;
                                        }
                                    }
                                }
                            }
                        }
                        res = active_udp.recv_and_process_once(&core_disc) => {
                            let _ = res;
                        }
                        mdns_res = async {
                            match mdns_sock.as_ref() {
                                Some(sock) => sock.recv_from(&mut mdns_buf).await.ok(),
                                None => std::future::pending().await,
                            }
                        } => {
                            if let Some((len, src_addr)) = mdns_res {
                                let pkt = &mdns_buf[..len];
                                let cur_id = core_disc.local_identity();
                                if is_mdns_nexsend_ptr_query(pkt) && core_disc.is_server_running() {
                                    let s = core_disc.state_snapshot(now_ms());
                                    if s.effective_visibility != VisibilityMode::Hidden {
                                        let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                        let host_ip = s.local_ips.iter().find_map(|ip| ip.parse::<Ipv4Addr>().ok());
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
                                }
                                for hint in parse_mdns_nexsend_hints(pkt) {
                                    if hint.device_id != cur_id.profile.device_id && hint.discovery_port > 0 {
                                        let probe_addr = SocketAddr::new(src_addr.ip(), hint.discovery_port);
                                        let cur_tx_port = tx_port_ref.load(Ordering::Relaxed);
                                        let room = core_disc.active_room_code();
                                        let short_code = Some(core_disc.local_short_access_code());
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
            let udp_port_sync = udp_node.clone();
            let mut listener = tcp_listener;
            let mut rx = shutdown_rx.clone();
            let mut reconfig_rx = core.subscribe_reconfig();
            let lan_conn_limit = Arc::new(Semaphore::new(MAX_CONCURRENT_LAN_CONNECTIONS));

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
                                            udp_port_sync.set_transfer_port(active_tx_port);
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
                            if let Ok((stream, _peer)) = accept_res {
                                if !core_tx.is_server_running() {
                                    drop(stream);
                                    continue;
                                }
                                let Ok(permit) = lan_conn_limit.clone().try_acquire_owned() else {
                                    drop(stream);
                                    continue;
                                };
                                let c = core_tx.clone();
                                let dir = save_dir.clone();
                                tokio::spawn(async move {
                                    let _permit = permit;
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

        // 3. Concurrent Embedded Browser Sharing HTTP Server Loop
        {
            let core_web = core.clone();
            let mut web_srv = web_server;
            let base_bind_ip = config.browser_share_bind_addr.ip();
            let mut last_cfg_web_port = snap.settings.browser_share_port;
            let mut active_web_port = browser_share_addr.port();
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
                                break;
                            }
                        }
                        _ = reconfig_rx.changed() => {
                            let s = core_web.state_snapshot(now_ms());
                            let cur_dl = s.settings.save_rules.default_download_dir;
                            if !cur_dl.trim().is_empty() && cur_dl != last_cfg_dl_dir {
                                save_dir = PathBuf::from(&cur_dl);
                                last_cfg_dl_dir = cur_dl;
                                if let Ok(new_srv) = BrowserShareHttpServer::bind(
                                    SocketAddr::new(base_bind_ip, active_web_port),
                                    save_dir.clone(),
                                ).await {
                                    web_srv = Arc::new(new_srv);
                                }
                            }
                            let new_port = s.settings.browser_share_port;
                            if new_port != last_cfg_web_port && new_port != active_web_port {
                                match BrowserShareHttpServer::bind(
                                    SocketAddr::new(base_bind_ip, new_port),
                                    save_dir.clone(),
                                ).await {
                                    Ok(new_srv) => {
                                        if let Ok(addr) = new_srv.local_addr() {
                                            active_web_port = addr.port();
                                        }
                                        web_srv = Arc::new(new_srv);
                                        last_cfg_web_port = new_port;
                                    }
                                    Err(e) => {
                                        last_cfg_web_port = active_web_port;
                                        core_web.revert_failed_port_rebind(
                                            None,
                                            None,
                                            Some(active_web_port),
                                            format!(
                                                "Could not bind Browser Share port {new_port}: {e}. Reverted to active port {active_web_port}."
                                            ),
                                            now_ms(),
                                        );
                                    }
                                }
                            }
                        }
                        accept_res = web_srv.accept_connection() => {
                            if let Ok((stream, peer_addr, dir)) = accept_res {
                                if !core_web.is_server_running() {
                                    drop(stream);
                                    continue;
                                }
                                let Ok(permit) = web_conn_limit.clone().try_acquire_owned() else {
                                    drop(stream);
                                    continue;
                                };
                                let c = core_web.clone();
                                tokio::spawn(async move {
                                    let _permit = permit;
                                    let _ = serve_http_stream(stream, peer_addr, c, dir).await;
                                });
                            }
                        }
                    }
                }
            }));
        }

        // Task #4: Outbound text snippet & Group Room drop dispatcher
        if let Some(mut outbound_rx) = core.take_outbound_rx() {
            let core_out = core.clone();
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
                            tokio::spawn(async move {
                                match task {
                                    crate::engine::RuntimeOutboundTask::SendText {
                                        transfer_id,
                                        target_addr,
                                        text_content,
                                    }
                                    | crate::engine::RuntimeOutboundTask::BroadcastRoomDrop {
                                        transfer_id,
                                        target_addr,
                                        payload_text: text_content,
                                    } => {
                                        if let Err(err) = crate::net_transport::send_text_over_lan(
                                            &task_core,
                                            target_addr,
                                            &transfer_id,
                                            &text_content,
                                        ).await {
                                            task_core.fail_transfer(&transfer_id, err.to_string());
                                        }
                                    }
                                }
                            });
                        }
                    }
                }
            }));
        }

        Ok(Self {
            discovery_addr,
            transfer_addr,
            browser_share_addr,
            core,
            udp_node,
            shutdown_tx,
            tasks,
        })
    }

    /// Returns a cloned handle to the underlying UDP discovery socket for lock-free probes.
    pub fn udp_node(&self) -> Arc<UdpDiscoveryNode> {
        self.udp_node.clone()
    }

    /// Sends a signed UDP discovery beacon (`Presence`, `Probe`, or `Goodbye`) to `target`.
    pub async fn send_beacon(&self, kind: BeaconKind, target: SocketAddr) -> CoreResult<()> {
        let room = self.core.active_room_code();
        let identity = self.core.local_identity();
        let short_code = Some(self.core.local_short_access_code());
        self.udp_node
            .send_beacon_with_identity_and_code(
                kind,
                target,
                &identity,
                self.transfer_addr.port(),
                room,
                short_code,
            )
            .await
    }

    /// Reuses `UdpDiscoveryNode::scan_subnet_with_identity_and_code` to probe `a.b.c.1..=254` on `discovery_port`.
    pub async fn scan_subnet(&self, base_subnet: [u8; 3], discovery_port: u16) {
        let identity = self.core.local_identity();
        let room = self.core.active_room_code();
        let short_code = Some(self.core.local_short_access_code());
        self.udp_node
            .scan_subnet_with_identity_and_code(
                &identity,
                self.transfer_addr.port(),
                base_subnet,
                discovery_port,
                room,
                short_code,
            )
            .await;
    }

    /// Broadcasts `Goodbye` on LAN discovery channels and stops all background tasks.
    pub async fn shutdown(self) {
        if !self.discovery_addr.ip().is_loopback() {
            let s = self.core.state_snapshot(now_ms());
            let identity = self.core.local_identity();
            let mcast = s
                .settings
                .multicast_address
                .parse::<Ipv4Addr>()
                .unwrap_or(NEXSEND_MULTICAST_IPV4);
            let mcast_target = SocketAddr::new(IpAddr::V4(mcast), s.settings.discovery_port);
            let bcast_target =
                SocketAddr::new(IpAddr::V4(Ipv4Addr::BROADCAST), s.settings.discovery_port);
            let _ = self
                .udp_node
                .send_beacon_with_identity(
                    BeaconKind::Goodbye,
                    mcast_target,
                    &identity,
                    self.transfer_addr.port(),
                    None,
                )
                .await;
            let _ = self
                .udp_node
                .send_beacon_with_identity(
                    BeaconKind::Goodbye,
                    bcast_target,
                    &identity,
                    self.transfer_addr.port(),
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

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
