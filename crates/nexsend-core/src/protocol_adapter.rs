//! Modular protocol adapter architecture separating native NexSend transport from external
//! interoperability adapters (LocalSend v2.2, PairDrop v1.11.2+, and future protocols).
//!
//! NexSend always retains its own identity and native E2EE protocol for NexSend <-> NexSend
//! communication. External applications are modeled strictly as protocol adapters selected by
//! each discovered peer's advertised `PeerProtocolKind` and `ProtocolCapabilities`.

use crate::discovery::PeerProtocolKind;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{derive_sas_verification, DeviceFormFactor, DevicePlatform, DeviceProfile};
use crate::net_transport::{
    send_files_over_native_lan, send_text_over_native_lan, CompletedLanTransfer, OutgoingFileSpec,
};
use crate::settings::AppSettings;
use serde::{Deserialize, Serialize};
use std::future::Future;
use std::net::{IpAddr, SocketAddr};
use std::path::PathBuf;
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::sync::watch;
use tokio::task::JoinHandle;

/// Boxed async future returned by trait methods on `ProtocolAdapter` (object-safe).
pub type AdapterFuture<'a, T> = Pin<Box<dyn Future<Output = T> + Send + 'a>>;

/// Capability flags advertised by a discovered device and its registered protocol adapter.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct ProtocolCapabilities {
    pub send_files: bool,
    pub receive_files: bool,
    pub send_folders: bool,
    pub send_text: bool,
    pub encrypted_transport: bool,
    pub supports_pin: bool,
    pub supports_pairing: bool,
    pub supports_public_rooms: bool,
    pub supports_resume: bool,
}

impl ProtocolCapabilities {
    /// Returns the canonical capability set for one of NexSend's built-in protocols.
    pub const fn for_protocol(kind: PeerProtocolKind) -> Self {
        match kind {
            PeerProtocolKind::NexSend => Self {
                send_files: true,
                receive_files: true,
                send_folders: true,
                send_text: true,
                encrypted_transport: true,
                supports_pin: false,
                supports_pairing: true,
                supports_public_rooms: true,
                supports_resume: true,
            },
            PeerProtocolKind::LocalSend => Self {
                send_files: true,
                receive_files: true,
                send_folders: true,
                send_text: true,
                encrypted_transport: true,
                supports_pin: true,
                supports_pairing: false,
                supports_public_rooms: false,
                supports_resume: false,
            },
            PeerProtocolKind::PairDrop => Self {
                send_files: true,
                receive_files: true,
                send_folders: false,
                send_text: true,
                encrypted_transport: true,
                supports_pin: false,
                supports_pairing: true,
                supports_public_rooms: true,
                supports_resume: false,
            },
            PeerProtocolKind::QuickShare => Self {
                send_files: true,
                receive_files: true,
                // Folder names travel along, but the other app may put all files in one place.
                send_folders: false,
                send_text: true,
                encrypted_transport: true,
                supports_pin: false,
                supports_pairing: false,
                supports_public_rooms: false,
                supports_resume: false,
            },
        }
    }
}

impl Default for ProtocolCapabilities {
    fn default() -> Self {
        Self::for_protocol(PeerProtocolKind::NexSend)
    }
}

/// Unified transfer target resolved from a discovered device ID or raw endpoint string.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PeerTransferTarget {
    pub protocol: PeerProtocolKind,
    pub device_id: Option<String>,
    pub display_name: Option<String>,
    pub endpoint: String,
    pub capabilities: ProtocolCapabilities,
}

impl PeerTransferTarget {
    /// Parses `endpoint` as a `SocketAddr` when targeting a socket-based protocol.
    pub fn socket_addr(&self) -> CoreResult<SocketAddr> {
        self.endpoint
            .parse::<SocketAddr>()
            .map_err(|e| CoreError::ConnectionFailed {
                detail: format!("Invalid socket endpoint '{}': {e}", self.endpoint),
            })
    }
}

/// Lifecycle inputs passed when spawning background protocol adapter services.
pub struct ProtocolAdapterContext {
    pub core: NexSendCore,
    pub base_bind_ip: IpAddr,
    pub download_dir: PathBuf,
    pub heartbeat_interval: Duration,
    pub shutdown_rx: watch::Receiver<bool>,
    pub reconfig_rx: watch::Receiver<u64>,
    pub scan_rx: watch::Receiver<u64>,
}

/// Contract implemented by every native or interoperability protocol adapter in `nexsend-core`.
pub trait ProtocolAdapter: Send + Sync {
    /// Unique protocol identifier for routing discovered peers.
    fn protocol_kind(&self) -> PeerProtocolKind;

    /// Human-readable adapter name.
    fn name(&self) -> &'static str;

    /// Feature matrix supported by this protocol.
    fn capabilities(&self) -> ProtocolCapabilities;

    /// Whether this adapter is currently enabled according to `settings`.
    fn is_enabled(&self, settings: &AppSettings) -> bool;

    /// Returns `true` if a raw endpoint string (e.g. `pairdrop://...` or registered socket)
    /// belongs to this adapter.
    fn matches_endpoint(&self, endpoint: &str) -> bool;

    /// Optionally spawns a background listener / discovery / signaling loop managed by `NexSendRuntime`.
    fn spawn_service(&self, ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>>;

    /// Transfers one or more prepared files to `target`.
    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>>;

    /// Sends a plain-text or URL snippet to `target`.
    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>>;
}

/// Built-in adapter for NexSend's native X25519 + Ed25519 + ChaCha20-Poly1305 + BLAKE3 protocol.
#[derive(Debug, Default)]
pub struct NativeNexSendAdapter;

impl ProtocolAdapter for NativeNexSendAdapter {
    fn protocol_kind(&self) -> PeerProtocolKind {
        PeerProtocolKind::NexSend
    }

    fn name(&self) -> &'static str {
        "NexSend Native"
    }

    fn capabilities(&self) -> ProtocolCapabilities {
        ProtocolCapabilities::for_protocol(PeerProtocolKind::NexSend)
    }

    fn is_enabled(&self, _settings: &AppSettings) -> bool {
        true
    }

    fn matches_endpoint(&self, endpoint: &str) -> bool {
        endpoint.parse::<SocketAddr>().is_ok()
    }

    fn spawn_service(&self, _ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>> {
        // Core native discovery & TCP transfer loops are owned directly by `NexSendRuntime`.
        None
    }

    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let addr = target.socket_addr()?;
            send_files_over_native_lan(core, addr, transfer_id, files, chunk_size_bytes).await
        })
    }

    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let addr = target.socket_addr()?;
            send_text_over_native_lan(core, addr, transfer_id, text_content).await
        })
    }
}

/// Isolated interoperability adapter for LocalSend v2.2 (`:53317` HTTPS/mTLS + HTTP/multicast).
#[derive(Debug, Default)]
pub struct LocalSendAdapter;

impl ProtocolAdapter for LocalSendAdapter {
    fn protocol_kind(&self) -> PeerProtocolKind {
        PeerProtocolKind::LocalSend
    }

    fn name(&self) -> &'static str {
        "LocalSend v2.2"
    }

    fn capabilities(&self) -> ProtocolCapabilities {
        ProtocolCapabilities::for_protocol(PeerProtocolKind::LocalSend)
    }

    fn is_enabled(&self, settings: &AppSettings) -> bool {
        settings.enable_localsend_compat
    }

    fn matches_endpoint(&self, endpoint: &str) -> bool {
        endpoint
            .parse::<SocketAddr>()
            .ok()
            .is_some_and(crate::localsend_compat::is_registered_localsend_peer)
    }

    fn spawn_service(&self, ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>> {
        Some(crate::localsend_compat::spawn_runtime_localsend_loop(
            ctx.core,
            ctx.base_bind_ip,
            ctx.download_dir,
            ctx.heartbeat_interval,
            ctx.shutdown_rx,
            ctx.reconfig_rx,
            ctx.scan_rx,
        ))
    }

    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        _chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let addr = target.socket_addr()?;
            let summary =
                crate::localsend_compat::send_to_localsend_v2_peer(core, addr, transfer_id, files)
                    .await?;
            let peer_profile = core.peer_profile_for_addr(addr).unwrap_or_else(|| DeviceProfile {
                device_id: target
                    .device_id
                    .clone()
                    .unwrap_or_else(|| format!("LS-{}", addr.port())),
                display_name: target
                    .display_name
                    .clone()
                    .unwrap_or_else(|| format!("LocalSend ({addr})")),
                avatar_icon: "localsend_compat".to_string(),
                form_factor: DeviceFormFactor::Desktop,
                platform: DevicePlatform::Linux,
                public_key_hex: String::new(),
            });
            let sas = derive_sas_verification(
                &core.local_identity().profile.public_key_hex,
                &peer_profile.public_key_hex,
                summary.session_id.as_bytes(),
            );
            Ok(CompletedLanTransfer {
                transfer_id: transfer_id.to_string(),
                peer_profile,
                sas,
                saved_files: files.iter().map(|f| f.local_disk_path.clone()).collect(),
                total_bytes: summary.total_bytes,
            })
        })
    }

    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let addr = target.socket_addr()?;
            let summary = crate::localsend_compat::send_text_to_localsend_peer(
                core,
                addr,
                transfer_id,
                text_content,
            )
            .await?;
            let peer_profile = core.peer_profile_for_addr(addr).unwrap_or_else(|| DeviceProfile {
                device_id: target
                    .device_id
                    .clone()
                    .unwrap_or_else(|| format!("LS-{}", addr.port())),
                display_name: target
                    .display_name
                    .clone()
                    .unwrap_or_else(|| format!("LocalSend ({addr})")),
                avatar_icon: "localsend_compat".to_string(),
                form_factor: DeviceFormFactor::Desktop,
                platform: DevicePlatform::Linux,
                public_key_hex: String::new(),
            });
            let sas = derive_sas_verification(
                &core.local_identity().profile.public_key_hex,
                &peer_profile.public_key_hex,
                summary.session_id.as_bytes(),
            );
            Ok(CompletedLanTransfer {
                transfer_id: transfer_id.to_string(),
                peer_profile,
                sas,
                saved_files: Vec::new(),
                total_bytes: summary.total_bytes,
            })
        })
    }
}

/// Isolated interoperability adapter for PairDrop WebSocket signaling + WebRTC/WSPeer transport.
#[derive(Debug, Default)]
pub struct PairDropAdapter;

impl ProtocolAdapter for PairDropAdapter {
    fn protocol_kind(&self) -> PeerProtocolKind {
        PeerProtocolKind::PairDrop
    }

    fn name(&self) -> &'static str {
        "PairDrop WebRTC"
    }

    fn capabilities(&self) -> ProtocolCapabilities {
        ProtocolCapabilities::for_protocol(PeerProtocolKind::PairDrop)
    }

    fn is_enabled(&self, settings: &AppSettings) -> bool {
        settings.enable_pairdrop_compat
    }

    fn matches_endpoint(&self, endpoint: &str) -> bool {
        crate::pairdrop_compat::is_pairdrop_endpoint(endpoint)
    }

    fn spawn_service(&self, ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>> {
        Some(crate::pairdrop_compat::spawn_runtime_pairdrop_loop(
            ctx.core,
            ctx.base_bind_ip,
            ctx.download_dir,
            ctx.shutdown_rx,
            ctx.reconfig_rx,
        ))
    }

    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        _chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let pd_id = crate::pairdrop_compat::parse_pairdrop_endpoint(&target.endpoint)
                .unwrap_or(target.endpoint.trim());
            crate::pairdrop_compat::send_files_to_pairdrop_peer(core, pd_id, transfer_id, files)
                .await
        })
    }

    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            let pd_id = crate::pairdrop_compat::parse_pairdrop_endpoint(&target.endpoint)
                .unwrap_or(target.endpoint.trim());
            crate::pairdrop_compat::send_text_to_pairdrop_peer(
                core,
                pd_id,
                transfer_id,
                text_content,
            )
            .await?;
            let peer_profile = target
                .device_id
                .as_deref()
                .and_then(|id| core.discovered_peer(id).map(|d| d.profile))
                .unwrap_or_else(|| DeviceProfile {
                    device_id: target
                        .device_id
                        .clone()
                        .unwrap_or_else(|| format!("PD-{}", &pd_id[..pd_id.len().min(8)])),
                    display_name: target
                        .display_name
                        .clone()
                        .unwrap_or_else(|| "PairDrop Peer".to_string()),
                    avatar_icon: "pairdrop_compat".to_string(),
                    form_factor: DeviceFormFactor::Browser,
                    platform: DevicePlatform::Browser,
                    public_key_hex: String::new(),
                });
            let sas = derive_sas_verification(
                &core.local_identity().profile.public_key_hex,
                &peer_profile.public_key_hex,
                transfer_id.as_bytes(),
            );
            Ok(CompletedLanTransfer {
                transfer_id: transfer_id.to_string(),
                peer_profile,
                sas,
                saved_files: Vec::new(),
                total_bytes: text_content.len() as u64,
            })
        })
    }
}

/// Built-in adapter for Quick Share, the sharing function of Android.
#[derive(Debug, Default)]
pub struct QuickShareAdapter;

impl ProtocolAdapter for QuickShareAdapter {
    fn protocol_kind(&self) -> PeerProtocolKind {
        PeerProtocolKind::QuickShare
    }

    fn name(&self) -> &'static str {
        "Quick Share"
    }

    fn capabilities(&self) -> ProtocolCapabilities {
        ProtocolCapabilities::for_protocol(PeerProtocolKind::QuickShare)
    }

    fn is_enabled(&self, settings: &AppSettings) -> bool {
        settings.enable_quickshare_compat
    }

    fn matches_endpoint(&self, endpoint: &str) -> bool {
        crate::quickshare_compat::parse_endpoint(endpoint).is_some()
    }

    fn spawn_service(&self, ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>> {
        Some(crate::quickshare_compat::spawn_service(ctx))
    }

    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        _chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(crate::quickshare_compat::send_files(core, target, transfer_id, files))
    }

    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(crate::quickshare_compat::send_text(core, target, transfer_id, text_content))
    }
}

/// Extensible registry coordinating all registered protocol adapters without coupling
/// platform UI shells or native transfer logic to specific external protocols.
#[derive(Clone, Default)]
pub struct ProtocolRegistry {
    adapters: Vec<Arc<dyn ProtocolAdapter>>,
}

impl ProtocolRegistry {
    /// Creates an empty protocol registry.
    pub fn new() -> Self {
        Self {
            adapters: Vec::new(),
        }
    }

    /// Creates a registry populated with NexSend's built-in protocol adapters
    /// (`NexSend Native`, `LocalSend v2.2`, `PairDrop WebRTC` and `Quick Share`).
    pub fn with_default_adapters() -> Self {
        let mut reg = Self::new();
        reg.register(Arc::new(NativeNexSendAdapter));
        reg.register(Arc::new(LocalSendAdapter));
        reg.register(Arc::new(PairDropAdapter));
        reg.register(Arc::new(QuickShareAdapter));
        reg
    }

    /// Registers or replaces a protocol adapter for its `protocol_kind()`.
    pub fn register(&mut self, adapter: Arc<dyn ProtocolAdapter>) {
        let kind = adapter.protocol_kind();
        self.adapters.retain(|a| a.protocol_kind() != kind);
        self.adapters.push(adapter);
    }

    /// Returns all registered adapters in registration order.
    pub fn adapters(&self) -> &[Arc<dyn ProtocolAdapter>] {
        &self.adapters
    }

    /// Looks up the registered adapter for `kind`.
    pub fn adapter_for(&self, kind: PeerProtocolKind) -> Option<Arc<dyn ProtocolAdapter>> {
        self.adapters
            .iter()
            .find(|a| a.protocol_kind() == kind)
            .cloned()
    }

    /// Resolves a `PeerTransferTarget` for an active discovered `device_id`.
    pub fn resolve_target_for_device(
        &self,
        core: &NexSendCore,
        device_id: &str,
    ) -> CoreResult<PeerTransferTarget> {
        let peer = core
            .discovered_peer(device_id)
            .ok_or_else(|| CoreError::DeviceNotFound {
                device_id: device_id.to_string(),
            })?;
        let endpoint = peer
            .endpoints
            .first()
            .map(|ep| ep.address.clone())
            .ok_or(CoreError::NoTransportAvailable)?;
        let caps = self
            .adapter_for(peer.protocol_kind)
            .map(|a| a.capabilities())
            .unwrap_or(peer.capabilities);
        Ok(PeerTransferTarget {
            protocol: peer.protocol_kind,
            device_id: Some(peer.profile.device_id),
            display_name: Some(peer.profile.display_name),
            endpoint,
            capabilities: caps,
        })
    }

    /// Resolves a `PeerTransferTarget` from a raw endpoint string (matching known peers first,
    /// then probing non-native registered adapters via `matches_endpoint`, and falling back to
    /// `NexSend` for direct socket addresses).
    pub fn resolve_target_for_endpoint(
        &self,
        core: &NexSendCore,
        endpoint: &str,
    ) -> CoreResult<PeerTransferTarget> {
        let trimmed = endpoint.trim();
        let snap = core.state_snapshot(now_unix_ms());
        for peer in snap.nearby_devices {
            if peer.endpoints.iter().any(|ep| ep.address == trimmed) {
                let caps = self
                    .adapter_for(peer.protocol_kind)
                    .map(|a| a.capabilities())
                    .unwrap_or(peer.capabilities);
                return Ok(PeerTransferTarget {
                    protocol: peer.protocol_kind,
                    device_id: Some(peer.profile.device_id),
                    display_name: Some(peer.profile.display_name),
                    endpoint: trimmed.to_string(),
                    capabilities: caps,
                });
            }
        }

        for adapter in &self.adapters {
            if adapter.protocol_kind() != PeerProtocolKind::NexSend
                && adapter.matches_endpoint(trimmed)
            {
                return Ok(PeerTransferTarget {
                    protocol: adapter.protocol_kind(),
                    device_id: None,
                    display_name: None,
                    endpoint: trimmed.to_string(),
                    capabilities: adapter.capabilities(),
                });
            }
        }

        if let Some(native) = self.adapter_for(PeerProtocolKind::NexSend) {
            if native.matches_endpoint(trimmed) {
                return Ok(PeerTransferTarget {
                    protocol: PeerProtocolKind::NexSend,
                    device_id: None,
                    display_name: None,
                    endpoint: trimmed.to_string(),
                    capabilities: native.capabilities(),
                });
            }
        }

        Err(CoreError::ConnectionFailed {
            detail: format!("Invalid or unsupported peer endpoint '{trimmed}'"),
        })
    }

    /// Spawns background services for all registered adapters that require daemon loops.
    #[allow(clippy::too_many_arguments)]
    pub fn spawn_all_services(
        &self,
        core: NexSendCore,
        base_bind_ip: IpAddr,
        download_dir: PathBuf,
        heartbeat_interval: Duration,
        shutdown_tx: &watch::Sender<bool>,
        reconfig_rx: &watch::Receiver<u64>,
        scan_rx: &watch::Receiver<u64>,
    ) -> Vec<JoinHandle<()>> {
        let mut handles = Vec::new();
        for adapter in &self.adapters {
            let ctx = ProtocolAdapterContext {
                core: core.clone(),
                base_bind_ip,
                download_dir: download_dir.clone(),
                heartbeat_interval,
                shutdown_rx: shutdown_tx.subscribe(),
                reconfig_rx: reconfig_rx.clone(),
                scan_rx: scan_rx.clone(),
            };
            if let Some(jh) = adapter.spawn_service(ctx) {
                handles.push(jh);
            }
        }
        handles
    }

    /// Sends files using the adapter matching `target.protocol`, checking capability support.
    pub async fn send_files_to_target(
        &self,
        core: &NexSendCore,
        target: &PeerTransferTarget,
        transfer_id: &str,
        files: &[OutgoingFileSpec],
        chunk_size_bytes: u32,
    ) -> CoreResult<CompletedLanTransfer> {
        if !target.capabilities.send_files {
            return Err(CoreError::ActionUnavailable {
                message: format!(
                    "Protocol '{:?}' does not support file sending.",
                    target.protocol
                ),
            });
        }
        let adapter = self
            .adapter_for(target.protocol)
            .ok_or(CoreError::NoTransportAvailable)?;
        adapter
            .send_files(core, target, transfer_id, files, chunk_size_bytes)
            .await
    }

    /// Sends text using the adapter matching `target.protocol`, checking capability support.
    pub async fn send_text_to_target(
        &self,
        core: &NexSendCore,
        target: &PeerTransferTarget,
        transfer_id: &str,
        text_content: &str,
    ) -> CoreResult<CompletedLanTransfer> {
        if !target.capabilities.send_text {
            return Err(CoreError::ActionUnavailable {
                message: format!(
                    "Protocol '{:?}' does not support text messaging.",
                    target.protocol
                ),
            });
        }
        let adapter = self
            .adapter_for(target.protocol)
            .ok_or(CoreError::NoTransportAvailable)?;
        adapter
            .send_text(core, target, transfer_id, text_content)
            .await
    }
}

/// Routes a file transfer for any endpoint (`SocketAddr` or adapter URI) through the default registry.
pub async fn send_files_to_peer_endpoint(
    core: &NexSendCore,
    endpoint: &str,
    transfer_id: &str,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let reg = ProtocolRegistry::with_default_adapters();
    let target = reg.resolve_target_for_endpoint(core, endpoint)?;
    reg.send_files_to_target(core, &target, transfer_id, files, chunk_size_bytes)
        .await
}

/// Routes a text transfer for any endpoint (`SocketAddr` or adapter URI) through the default registry.
pub async fn send_text_to_peer_endpoint(
    core: &NexSendCore,
    endpoint: &str,
    transfer_id: &str,
    text_content: &str,
) -> CoreResult<CompletedLanTransfer> {
    let reg = ProtocolRegistry::with_default_adapters();
    let target = reg.resolve_target_for_endpoint(core, endpoint)?;
    reg.send_text_to_target(core, &target, transfer_id, text_content)
        .await
}

/// Routes a file transfer for a discovered `device_id` through the default registry.
pub async fn send_files_to_device(
    core: &NexSendCore,
    device_id: &str,
    transfer_id: &str,
    files: &[OutgoingFileSpec],
    chunk_size_bytes: u32,
) -> CoreResult<CompletedLanTransfer> {
    let reg = ProtocolRegistry::with_default_adapters();
    let target = reg.resolve_target_for_device(core, device_id)?;
    reg.send_files_to_target(core, &target, transfer_id, files, chunk_size_bytes)
        .await
}

/// Routes a text transfer for a discovered `device_id` through the default registry.
pub async fn send_text_to_device(
    core: &NexSendCore,
    device_id: &str,
    transfer_id: &str,
    text_content: &str,
) -> CoreResult<CompletedLanTransfer> {
    let reg = ProtocolRegistry::with_default_adapters();
    let target = reg.resolve_target_for_device(core, device_id)?;
    reg.send_text_to_target(core, &target, transfer_id, text_content)
        .await
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
