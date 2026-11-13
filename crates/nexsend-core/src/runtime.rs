//! Unified async background daemon (`NexSendRuntime`) that coordinates live UDP discovery
//! heartbeats, stale peer eviction, incoming encrypted LAN transfers, and the embedded
//! Browser Sharing HTTP server.

use crate::engine::NexSendCore;
use crate::error::CoreResult;
use crate::net_discovery::{BeaconKind, UdpDiscoveryNode};
use crate::net_transport::receive_once_over_lan;
use crate::net_web_share::BrowserShareHttpServer;
use std::collections::BTreeMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;
use tokio::sync::watch;
use tokio::task::JoinHandle;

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

/// Handle to a running `NexSendRuntime` daemon; dropping or calling `shutdown()` stops all background tasks.
pub struct NexSendRuntime {
    pub discovery_addr: SocketAddr,
    pub transfer_addr: SocketAddr,
    pub browser_share_addr: SocketAddr,
    udp_node: Arc<UdpDiscoveryNode>,
    shutdown_tx: watch::Sender<bool>,
    tasks: Vec<JoinHandle<()>>,
}

impl NexSendRuntime {
    /// Binds all local sockets and spawns the discovery, transfer receiver, and browser share loops.
    pub async fn start(core: NexSendCore, config: RuntimeConfig) -> CoreResult<Self> {
        let tcp_listener = TcpListener::bind(config.transfer_bind_addr)
            .await
            .map_err(|e| crate::error::CoreError::IoError {
                message: format!("Failed to bind transfer listener: {e}"),
            })?;
        let transfer_addr = tcp_listener
            .local_addr()
            .map_err(|e| crate::error::CoreError::IoError {
                message: e.to_string(),
            })?;

        let udp_node = Arc::new(
            UdpDiscoveryNode::bind(
                config.discovery_bind_addr,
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
        let mut tasks = Vec::with_capacity(3);

        // 1. UDP Discovery Receiver + Stale Peer Eviction Loop
        {
            let core_disc = core.clone();
            let udp_disc = udp_node.clone();
            let mut rx = shutdown_rx.clone();
            let interval = config.heartbeat_interval;
            tasks.push(tokio::spawn(async move {
                let mut ticker = tokio::time::interval(interval);
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                break;
                            }
                        }
                        _ = ticker.tick() => {
                            core_disc.prune_stale_peers(now_ms());
                        }
                        res = udp_disc.recv_and_process_once(&core_disc) => {
                            let _ = res;
                        }
                    }
                }
            }));
        }

        // 2. Incoming Encrypted Transfer Listener Loop
        {
            let core_tx = core.clone();
            let save_dir = config.download_dir.clone();
            let mut rx = shutdown_rx.clone();
            tasks.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                break;
                            }
                        }
                        res = receive_once_over_lan(&core_tx, &tcp_listener, &save_dir, BTreeMap::new()) => {
                            let _ = res;
                        }
                    }
                }
            }));
        }

        // 3. Embedded Browser Sharing HTTP Server Loop
        {
            let core_web = core;
            let web_srv = web_server;
            let mut rx = shutdown_rx;
            tasks.push(tokio::spawn(async move {
                loop {
                    tokio::select! {
                        _ = rx.changed() => {
                            if *rx.borrow() {
                                break;
                            }
                        }
                        res = web_srv.accept_and_serve_once(&core_web) => {
                            let _ = res;
                        }
                    }
                }
            }));
        }

        Ok(Self {
            discovery_addr,
            transfer_addr,
            browser_share_addr,
            udp_node,
            shutdown_tx,
            tasks,
        })
    }

    /// Sends a signed UDP discovery beacon (`Presence`, `Probe`, or `Goodbye`) to `target`.
    pub async fn send_beacon(&self, kind: BeaconKind, target: SocketAddr) -> CoreResult<()> {
        self.udp_node.send_beacon(kind, target).await
    }

    /// Gracefully stops all background network loops.
    pub async fn shutdown(self) {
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
