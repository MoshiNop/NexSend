//! `NexSendCore` — the central orchestrator coordinating discovery, transport ranking,
//! encrypted transfers, browser sharing, settings, history, and UI events.

use crate::boundary::{
    CoreCommand, CoreEvent, CoreStateSnapshot, HotspotCredentials, NoopHardwareAdapter,
    PairDropStatusSnapshot, PendingLocalSendPinPrompt, PlatformHardwareAdapter,
    RelayConnectionPhase, RelayConnectionStatus,
};
use crate::browser_progress::BrowserDownloads;
use crate::crypto::{compute_blake3_hex, PeerRateLimiter, TrustLevel, TrustStore};
use crate::diagnostics::{analyze_diagnostics, Evidence, NetworkEvidence};
use crate::discovery::{
    is_self_endpoint, is_usable_local_interface, self_pairing_error,
    settle_self_assigned_addresses, DiscoveredDevice, DiscoveryMethod, DiscoveryRegistry, NetworkInterfaceInfo,
    PeerProtocolKind, VisibilityMode,
};
use crate::error::{CoreError, CoreResult};
use crate::history::{HistoryEntry, HistoryQuery, HistoryStore};
use crate::i18n::{get_localized_bundle, LocalizedBundle};
use crate::identity::{
    derive_sas_verification, DeviceFormFactor, DeviceId, DevicePlatform, DeviceProfile,
    LocalDeviceIdentity, SasVerification,
};
use crate::persistence::{PersistedCoreState, StatePersistenceManager};
use crate::protocol::{ReceiverDecisionChoice, TransferControlAction};
use crate::queue::{QueuedTransferJob, TransferQueueScheduler};
use crate::rooms_and_relay::{ClipboardSyncManager, GroupRoomSession, RoomDroppedItem};
use crate::settings::{generate_random_alias, AppSettings, QuickSaveMode};
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, verify_sufficient_storage,
    TransferContentKind, TransferDirection, TransferItemManifest, TransferSession, TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind, TransportManager};
use crate::web_share::{BrowserShareController, BrowserShareStatus, BrowserUploadRequest};
use std::collections::{BTreeMap, HashMap};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::sync::{broadcast, mpsc, watch};

#[derive(Debug, Clone)]
struct PendingSasVerification {
    session_id: String,
    decision: Option<bool>,
}

#[derive(Debug, Clone)]
struct PendingLocalSendPinSlot {
    prompt: PendingLocalSendPinPrompt,
    attempt_seq: u64,
    /// `None` = waiting for user input, `Some(Some(pin))` = submitted PIN, `Some(None)` = cancelled.
    response: Option<Option<String>>,
}

struct CoreInner {
    identity: LocalDeviceIdentity,
    settings: AppSettings,
    trust_store: TrustStore,
    rate_limiter: PeerRateLimiter,
    discovery: DiscoveryRegistry,
    transport_manager: TransportManager,
    transfers: BTreeMap<String, TransferSession>,
    browser_share: BrowserShareController,
    history: HistoryStore,
    queue_scheduler: TransferQueueScheduler,
    clipboard_sync: ClipboardSyncManager,
    transfer_counter: u64,
    active_hotspot: Option<HotspotCredentials>,
    active_hotspot_session: Option<crate::radio_coordinator::GuidedHotspotSession>,
    pre_hotspot_local_ips: Option<Vec<String>>,
    active_room: Option<GroupRoomSession>,
    server_running: bool,
    local_ips: Vec<String>,
    staged_send_items: Vec<TransferItemManifest>,
    pending_sas_verifications: HashMap<DeviceId, PendingSasVerification>,
    pending_localsend_pins: HashMap<String, PendingLocalSendPinSlot>,
    next_localsend_pin_seq: u64,
    sse_active_total: usize,
    sse_active_by_ip: HashMap<std::net::IpAddr, usize>,
    state_revision: u64,
    pairdrop_status: PairDropStatusSnapshot,
    relay_status: RelayConnectionStatus,
    clock_skew: ClockSkewWatch,
    evidence: NetworkEvidence,
    /// The network adapters last reported, to choose again when a network setting changes.
    known_interfaces: Vec<NetworkInterfaceInfo>,
    /// Counts how often the local addresses changed.
    address_changes: u64,
    /// Last address of each paired device on a local network, asked first when it is searched.
    paired_addresses: HashMap<DeviceId, std::net::Ipv4Addr>,
    app_in_background: bool,
    quickshare_qr: Option<Arc<crate::quickshare_compat::QrSession>>,
    last_scan_ms: Option<u64>,
    /// When a beacon last came from a version that forgets this device within seconds if beacons
    /// come less often.
    older_version_seen_ms: Option<u64>,
}

/// Most paired devices whose last address is remembered.
const MAX_PAIRED_ADDRESSES: usize = 64;

/// How long beacons keep their full rate after someone searched for devices.
const SCAN_ATTENTION_MS: u64 = 60_000;

/// How long beacons keep their full rate for an older version. A hidden one may still be there
/// long after it was last heard.
const OLDER_VERSION_ATTENTION_MS: u64 = 10 * 60 * 1_000;

/// Limits what beacons with a wrong time may cost and how often the user hears about them.
#[derive(Debug, Default)]
struct ClockSkewWatch {
    last_checked_ms: Option<u64>,
    last_seen_ms: Option<u64>,
    last_notice_ms: Option<u64>,
}

/// Shortest time between two signature checks of beacons whose time is off.
const CLOCK_SKEW_CHECK_INTERVAL_MS: u64 = 1_000;
/// Shortest time between two notices about a wrong clock.
const CLOCK_SKEW_NOTICE_INTERVAL_MS: u64 = 10 * 60 * 1_000;

impl ClockSkewWatch {
    fn elapsed(since: Option<u64>, now_unix_ms: u64) -> u64 {
        since.map_or(u64::MAX, |then| now_unix_ms.saturating_sub(then))
    }

    fn seen_recently(&self, now_unix_ms: u64) -> bool {
        Self::elapsed(self.last_seen_ms, now_unix_ms) < CLOCK_SKEW_NOTICE_INTERVAL_MS
    }
}

impl CoreInner {
    fn network_generation(&self) -> u64 {
        self.address_changes.wrapping_add(crate::local_routes::changes())
    }
}

#[derive(Debug, Clone)]
pub(crate) enum PairDropControlAction {
    InitiatePair,
    JoinPairKey(String),
    CancelPair,
    JoinPublicRoom(Option<String>),
    LeavePublicRoom,
    UnpairSecret(String),
    RefreshRooms,
}

/// Outbound network tasks enqueued by `NexSendCore::dispatch` for execution by `NexSendRuntime`.
#[derive(Debug, Clone)]
pub(crate) enum RuntimeOutboundTask {
    SendText {
        transfer_id: String,
        target_device_id: String,
        endpoint: String,
        text_content: String,
    },
    PairDropControl {
        action: PairDropControlAction,
    },
    ScanLocalSendCompat,
    BroadcastRoomDrop {
        transfer_id: String,
        target_addr: SocketAddr,
        room_code: String,
        dropped_items: Vec<RoomDroppedItem>,
        payload_text: String,
    },
    SyncRoomManifest {
        target_addr: SocketAddr,
        room_code: String,
        dropped_items: Vec<RoomDroppedItem>,
    },
    SendClipboardPush {
        target_addr: SocketAddr,
        text_content: String,
        timestamp_unix_ms: u64,
    },
    SyncFolderDelta {
        transfer_id: String,
        target_addr: SocketAddr,
        folder_path: String,
    },
    SendOfflineQueuedFiles {
        queue_id: String,
        target_device_id: DeviceId,
        target_addr: SocketAddr,
        paths: Vec<String>,
        interruptions: u32,
    },
    ProbeManualPeer {
        target_addr: SocketAddr,
        placeholder_device_id: String,
        alias: Option<String>,
        is_favorite: bool,
    },
}

/// Whether the transport proved the identity a sender claims.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum SenderIdentityProof {
    /// The sender proved possession of the key its identifier is derived from.
    Verified,
    /// The sender only stated who it is.
    Unverified,
}

/// Thread-safe handle to the shared NexSend Rust brain.
#[derive(Clone)]
pub struct NexSendCore {
    inner: Arc<Mutex<CoreInner>>,
    hardware: Arc<dyn PlatformHardwareAdapter>,
    event_tx: broadcast::Sender<CoreEvent>,
    decision_tx: watch::Sender<u64>,
    reconfig_tx: watch::Sender<u64>,
    /// Signals that the app came to the front or left it.
    attention_tx: watch::Sender<u64>,
    mdns_answer_tx: broadcast::Sender<(Vec<u8>, SocketAddr)>,
    outbound_tx: mpsc::UnboundedSender<RuntimeOutboundTask>,
    outbound_rx: Arc<Mutex<Option<mpsc::UnboundedReceiver<RuntimeOutboundTask>>>>,
    pairdrop_hub_tx: Arc<Mutex<Option<mpsc::UnboundedSender<crate::pairdrop_compat::PairDropHubCommand>>>>,
    browser_downloads: Arc<Mutex<BrowserDownloads>>,
}

impl NexSendCore {
    fn build_from_parts(
        identity: LocalDeviceIdentity,
        mut settings: AppSettings,
        trust_store: TrustStore,
        mut history: HistoryStore,
        initial_lan_ip: String,
        hardware: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> Self {
        let discovery = DiscoveryRegistry::new(settings.visibility_mode);
        let mut browser_share = BrowserShareController::new(
            initial_lan_ip.clone(),
            settings.browser_share_port,
            settings.browser_share_auto_start,
        );
        browser_share.require_upload_approval = settings.browser_share_require_upload_approval;
        browser_share.require_visitor_approval = settings.browser_share_require_visitor_approval;
        browser_share.expiry_mode = settings.large_file_link_expiry.clone();
        let initial_pin = if settings.large_file_link_password_enabled
            && settings.large_file_link_password.trim().len() >= 4
        {
            Some(settings.large_file_link_password.trim().to_string())
        } else {
            settings
                .browser_share_pin
                .as_deref()
                .map(str::trim)
                .filter(|p| p.len() >= 4)
                .map(ToString::to_string)
        };
        if let Some(ref p) = initial_pin {
            if browser_share.set_pin_code(Some(p.clone())).is_ok() {
                settings.large_file_link_password_enabled = true;
                settings.large_file_link_password = p.clone();
                settings.browser_share_pin = Some(p.clone());
            }
        }
        settings.normalize_consistency();
        history.drop_oldest_beyond_limit();
        if let Some(days) = settings.auto_clear_history_days.filter(|d| *d > 0) {
            let wall_ms = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis() as u64)
                .unwrap_or(0);
            if wall_ms > 0 {
                history.prune_older_than(days, wall_ms);
            }
        }
        let hardware_adapter: Arc<dyn PlatformHardwareAdapter> =
            hardware.unwrap_or_else(|| Arc::new(NoopHardwareAdapter));

        // Acquire multicast lock on startup if LAN Wi-Fi is enabled
        let _ = hardware_adapter.set_multicast_lock(settings.enable_lan_wifi);

        let (event_tx, _) = broadcast::channel(256);
        let (decision_tx, _) = watch::channel(0u64);
        let (reconfig_tx, _) = watch::channel(0u64);
        let (outbound_tx, outbound_rx) = mpsc::unbounded_channel();

        let mut transport_manager = TransportManager::default();
        sync_transport_manager_from_settings(&mut transport_manager, &settings);
        let clipboard_sync = ClipboardSyncManager::new(settings.enable_clipboard_sync);

        let initial_pd_status = PairDropStatusSnapshot {
            enabled: settings.enable_pairdrop_compat,
            connected: false,
            server_url: settings.pairdrop_server_url.clone(),
            peer_id: None,
            display_name: None,
            device_name: None,
            active_pair_key: None,
            public_room_id: None,
            paired_room_count: settings.pairdrop_room_secrets.len(),
            ws_fallback: false,
            last_error: None,
        };

        let mut inner = CoreInner {
            identity,
            settings,
            trust_store,
            rate_limiter: PeerRateLimiter::new(10, 10_000), // Max 10 offers per 10 seconds per peer
            discovery,
            transport_manager,
            transfers: BTreeMap::new(),
            browser_share,
            history,
            queue_scheduler: TransferQueueScheduler::default(),
            clipboard_sync,
            transfer_counter: 0,
            active_hotspot: None,
            active_hotspot_session: None,
            pre_hotspot_local_ips: None,
            active_room: None,
            server_running: true,
            local_ips: vec![initial_lan_ip],
            staged_send_items: Vec::new(),
            pending_sas_verifications: HashMap::new(),
            pending_localsend_pins: HashMap::new(),
            next_localsend_pin_seq: 0,
            sse_active_total: 0,
            sse_active_by_ip: HashMap::new(),
            state_revision: 1,
            pairdrop_status: initial_pd_status,
            relay_status: RelayConnectionStatus::default(),
            clock_skew: ClockSkewWatch::default(),
            evidence: NetworkEvidence::default(),
            known_interfaces: Vec::new(),
            address_changes: 0,
            paired_addresses: HashMap::new(),
            app_in_background: false,
            quickshare_qr: None,
            last_scan_ms: None,
            older_version_seen_ms: None,
        };
        let created_ms = inner.browser_share.created_unix_ms;
        sync_local_pairing_ticket(&mut inner, created_ms);
        let (ble_enabled, ble_bytes) = compute_ble_discovery_state(&mut inner, created_ms);
        let _ = hardware_adapter.set_ble_discovery(ble_enabled, &ble_bytes);

        Self {
            inner: Arc::new(Mutex::new(inner)),
            hardware: hardware_adapter,
            event_tx,
            decision_tx,
            reconfig_tx,
            attention_tx: watch::channel(0).0,
            mdns_answer_tx: broadcast::channel(32).0,
            outbound_tx,
            outbound_rx: Arc::new(Mutex::new(Some(outbound_rx))),
            pairdrop_hub_tx: Arc::new(Mutex::new(None)),
            browser_downloads: Arc::default(),
        }
    }

    pub(crate) fn browser_downloads(&self) -> std::sync::MutexGuard<'_, BrowserDownloads> {
        self.browser_downloads
            .lock()
            .unwrap_or_else(|e| e.into_inner())
    }

    pub(crate) fn set_pairdrop_hub_tx(
        &self,
        tx: Option<mpsc::UnboundedSender<crate::pairdrop_compat::PairDropHubCommand>>,
    ) {
        *self
            .pairdrop_hub_tx
            .lock()
            .expect("pairdrop_hub_tx mutex poisoned") = tx;
    }

    pub(crate) fn pairdrop_hub_tx(
        &self,
    ) -> Option<mpsc::UnboundedSender<crate::pairdrop_compat::PairDropHubCommand>> {
        self.pairdrop_hub_tx
            .lock()
            .expect("pairdrop_hub_tx mutex poisoned")
            .clone()
    }

    /// Creates a new `NexSendCore` instance with default or restored settings and a hardware adapter.
    pub fn new(
        settings: AppSettings,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
        initial_lan_ip: impl Into<String>,
        hardware: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> Self {
        let identity = LocalDeviceIdentity::generate(
            &settings.device_name,
            &settings.avatar_icon,
            form_factor,
            platform,
        );
        Self::build_from_parts(
            identity,
            settings,
            TrustStore::new(),
            HistoryStore::new(),
            initial_lan_ip.into(),
            hardware,
        )
    }

    /// Loads persisted identity, settings, trust store, and history from `data_dir`,
    /// or initializes and saves a fresh instance if none exists.
    pub fn load_or_init(
        data_dir: &std::path::Path,
        default_settings: AppSettings,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
        initial_lan_ip: impl Into<String>,
        hardware: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> CoreResult<Self> {
        let mgr = StatePersistenceManager::new(data_dir);
        let lan_ip = initial_lan_ip.into();

        if let Some((identity, persisted)) = mgr.load(form_factor, platform)? {
            let (settings, mut trust_store, history, offline_deliveries) =
                persisted.into_parts_with_offline();
            // Older versions remembered every device they ever saw.
            trust_store.enforce_limit();
            let core = Self::build_from_parts(
                identity,
                settings,
                trust_store,
                history,
                lan_ip,
                hardware,
            );
            if !offline_deliveries.is_empty() {
                let mut guard = core.inner.lock().expect("core mutex poisoned");
                for item in offline_deliveries {
                    guard.queue_scheduler.enqueue_offline_delivery(item);
                }
            }
            Ok(core)
        } else {
            let core = Self::new(default_settings, form_factor, platform, lan_ip, hardware);
            core.save_to_dir(data_dir)?;
            Ok(core)
        }
    }

    /// Atomically persists the local identity seed, settings, trust store, and history to `data_dir`.
    pub fn save_to_dir(&self, data_dir: &std::path::Path) -> CoreResult<()> {
        let state = {
            let guard = self.inner.lock().expect("core mutex poisoned");
            PersistedCoreState {
                identity_secret_hex: hex::encode(guard.identity.secret_bytes()),
                settings: guard.settings.clone(),
                trust_store: guard.trust_store.clone(),
                history: guard.history.clone(),
                offline_deliveries: guard.queue_scheduler.pending_offline_deliveries(),
            }
        };
        StatePersistenceManager::new(data_dir).save(state)
    }

    /// Subscribes to the live stream of `CoreEvent`s emitted by the Rust core.
    pub fn subscribe_events(&self) -> broadcast::Receiver<CoreEvent> {
        self.event_tx.subscribe()
    }

    /// Identifies this core among the cores of one process; every clone of the handle
    /// returns the same value. Process-wide registries use it to tell the entries of one
    /// core from those of another. It says nothing about the device identity and changes
    /// from run to run.
    pub(crate) fn instance_token(&self) -> usize {
        Arc::as_ptr(&self.inner) as usize
    }

    /// Returns a clone of the local cryptographic device identity.
    pub fn local_identity(&self) -> LocalDeviceIdentity {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.identity.clone()
    }

    /// Returns the currently configured TCP LAN transfer listening port.
    pub fn transfer_port(&self) -> u16 {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.settings.transfer_port
    }

    /// Returns the configured receiver duplicate-file conflict policy.
    pub fn conflict_resolution_policy(&self) -> crate::settings::ConflictResolutionPolicy {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.settings.conflict_resolution_policy
    }

    /// Checks whether the local node should respond to a discovery probe based on visibility and trust.
    pub fn should_respond_to_discovery_probe(
        &self,
        peer_device_id: Option<&str>,
        now_unix_ms: u64,
    ) -> bool {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let CoreInner {
            ref mut discovery,
            ref trust_store,
            ..
        } = *guard;
        discovery.should_announce_to_peer(peer_device_id, trust_store, now_unix_ms)
    }

    /// Enforces per-peer monotonic beacon timestamps to prevent replay-based `Goodbye` eviction DoS.
    pub fn accept_monotonic_beacon_timestamp(
        &self,
        device_id: &str,
        timestamp_unix_ms: u64,
        is_goodbye: bool,
    ) -> bool {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .discovery
            .check_and_record_beacon_timestamp(device_id, timestamp_unix_ms, is_goodbye)
    }

    /// Removes a peer immediately (e.g. upon receiving a signed `Goodbye` beacon) and emits `DeviceLost`.
    pub fn notify_peer_lost(&self, device_id: &str) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        if guard.discovery.remove_peer(device_id).is_some() {
            let _ = self.event_tx.send(CoreEvent::DeviceLost {
                device_id: device_id.to_string(),
            });
        }
    }

    /// Prunes peers that have not sent a heartbeat within `STALE_DEVICE_TIMEOUT_MS` and emits `DeviceLost`.
    pub fn prune_stale_peers(&self, now_unix_ms: u64) -> Vec<String> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let evicted = guard.discovery.prune_stale_peers(now_unix_ms);
        for id in &evicted {
            let _ = self.event_tx.send(CoreEvent::DeviceLost {
                device_id: id.clone(),
            });
        }
        evicted
    }

    /// Verifies a Browser Sharing PIN code if PIN protection is active.
    pub fn verify_browser_share_pin(&self, candidate_pin: Option<&str>) -> CoreResult<()> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.verify_pin(candidate_pin)
    }

    /// Records a completed browser upload in transfer history and emits `TransferCompleted`.
    #[allow(clippy::too_many_arguments)]
    pub fn record_browser_upload_completed(
        &self,
        transfer_id: impl Into<String>,
        visitor_label: impl Into<String>,
        file_name: String,
        saved_path: String,
        size_bytes: u64,
        content_kind: TransferContentKind,
        now_unix_ms: u64,
    ) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let tid = transfer_id.into();
        let entry = HistoryEntry {
            transfer_id: tid.clone(),
            peer_device_id: "BROWSER-CLIENT".to_string(),
            peer_display_name: visitor_label.into(),
            direction: TransferDirection::Receiving,
            primary_kind: content_kind,
            file_names: vec![file_name],
            saved_paths: vec![saved_path],
            total_bytes: size_bytes,
            status: TransferStatus::Completed,
            timestamp_unix_ms: now_unix_ms,
        };
        let no_history = guard.settings.privacy_no_history_mode;
        guard.history.record(entry.clone(), no_history);
        let _ = self.event_tx.send(CoreEvent::TransferCompleted {
            transfer_id: tid,
            history_entry: entry,
        });
    }

    /// Returns a complete atomic state snapshot for hydrating any UI screen.
    pub fn state_snapshot(&self, now_unix_ms: u64) -> CoreStateSnapshot {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let effective_visibility = guard.discovery.effective_visibility(now_unix_ms);
        let timer_secs = guard.discovery.temporary_timer_remaining_secs(now_unix_ms);
        let nearby_devices = guard.discovery.sorted_peers();
        let active_transfers = guard
            .transfers
            .values_mut()
            .map(|t| t.snapshot(now_unix_ms))
            .collect();
        let browser_share = browser_share_snapshot_with_smart_qr(&guard, now_unix_ms);
        let trusted_devices = guard.trust_store.all_records();
        let history = guard.history.query(&HistoryQuery::default());
        let localized_bundle = crate::i18n::get_localized_bundle(&guard.settings.locale_code);
        let local_pairing_uri = format_pairing_uri(&guard);
        let pairdrop_status = guard.pairdrop_status.clone();
        let relay_status = guard.relay_status.clone();
        let mut pending_localsend_pin_prompts: Vec<PendingLocalSendPinPrompt> = guard
            .pending_localsend_pins
            .values()
            .filter(|slot| slot.response.is_none())
            .map(|slot| slot.prompt.clone())
            .collect();
        pending_localsend_pin_prompts.sort_by(|a, b| a.transfer_id.cmp(&b.transfer_id));

        let quickshare_qr_url =
            guard.quickshare_qr.as_ref().filter(|qr| qr.is_valid(now_unix_ms)).map(|qr| qr.url());

        guard.state_revision = guard.state_revision.wrapping_add(1);
        let revision = guard.state_revision;

        CoreStateSnapshot {
            revision,
            local_profile: guard.identity.profile.clone(),
            effective_visibility,
            visibility_timer_remaining_secs: timer_secs,
            nearby_devices,
            active_transfers,
            browser_share,
            trusted_devices,
            history,
            settings: guard.settings.clone(),
            active_hotspot: guard.active_hotspot.clone(),
            active_room: guard.active_room.clone(),
            server_running: guard.server_running,
            local_ips: guard.local_ips.clone(),
            local_pairing_uri,
            staged_send_items: guard.staged_send_items.clone(),
            offline_deliveries: guard.queue_scheduler.pending_offline_deliveries(),
            localized_bundle,
            pairdrop_status,
            relay_status,
            pending_localsend_pin_prompts,
            quickshare_qr_url,
        }
    }

    /// Dispatches a `CoreCommand` from a UI shell and returns all `CoreEvent`s produced.
    pub fn dispatch(&self, command: CoreCommand, now_unix_ms: u64) -> CoreResult<Vec<CoreEvent>> {
        // Perform blocking/OS hardware calls outside `self.inner` mutex to prevent stalls or deadlocks.
        match command {
            CoreCommand::StartGuidedHotspot => {
                let (tx_port, web_port, short_code) = {
                    let guard = self.inner.lock().expect("core mutex poisoned");
                    (
                        guard.settings.transfer_port,
                        guard.settings.browser_share_port,
                        guard.browser_share.short_access_code.clone(),
                    )
                };
                let session = crate::radio_coordinator::start_guided_hotspot_session(
                    &self.hardware,
                    tx_port,
                    web_port,
                    &short_code,
                )?;
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    if guard.pre_hotspot_local_ips.is_none() {
                        guard.pre_hotspot_local_ips = Some(guard.local_ips.clone());
                    }
                    let gateway_ip = session.credentials.gateway_ip.clone();
                    if !gateway_ip.trim().is_empty() {
                        guard.local_ips.retain(|ip| ip != &gateway_ip);
                        guard.local_ips.insert(0, gateway_ip.clone());
                        guard
                            .browser_share
                            .update_network_address(gateway_ip, None);
                    }
                    guard.active_hotspot = Some(session.credentials.clone());
                    guard.active_hotspot_session = Some(session);
                    sync_local_pairing_ticket(&mut guard, now_unix_ms);
                    browser_share_snapshot_with_smart_qr(&guard, now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
                self.reconfig_tx.send_modify(|v| *v = v.wrapping_add(1));
                let ev = CoreEvent::BrowserShareUpdated { snapshot: snap };
                let _ = self.event_tx.send(ev.clone());
                return Ok(vec![ev]);
            }
            CoreCommand::StopGuidedHotspot => {
                let _ = self.hardware.stop_local_hotspot();
                let mut os_interfaces = crate::net_discovery::enumerate_os_network_interfaces();
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    crate::net_discovery::prioritize_interfaces_by_preference(
                        &mut os_interfaces,
                        guard.settings.preferred_network_interface.as_deref(),
                    );
                    let old_gateway = guard.active_hotspot.take().map(|c| c.gateway_ip);
                    guard.active_hotspot_session = None;
                    let mut restored: Vec<String> = guard
                        .pre_hotspot_local_ips
                        .take()
                        .unwrap_or_default()
                        .into_iter()
                        .filter(|ip| old_gateway.as_deref() != Some(ip.as_str()))
                        .collect();
                    if restored.is_empty() {
                        let ignore_vpn = guard.settings.ignore_virtual_vpn_interfaces;
                        restored = os_interfaces
                            .iter()
                            .filter(|iface| {
                                is_usable_local_interface(iface, ignore_vpn)
                            })
                            .map(|iface| iface.ip_address.clone())
                            .collect();
                    }
                    if restored.is_empty() {
                        restored.push("127.0.0.1".to_string());
                    }
                    guard.local_ips = restored;
                    if let Some(primary_ip) = guard.local_ips.first().cloned() {
                        guard.browser_share.update_network_address(primary_ip, None);
                    }
                    sync_local_pairing_ticket(&mut guard, now_unix_ms);
                    browser_share_snapshot_with_smart_qr(&guard, now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
                self.reconfig_tx.send_modify(|v| *v = v.wrapping_add(1));
                let ev = CoreEvent::BrowserShareUpdated { snapshot: snap };
                let _ = self.event_tx.send(ev.clone());
                return Ok(vec![ev]);
            }
            _ => {}
        }

        let mut events = Vec::new();
        let mut notify_decision = false;
        let mut notify_reconfig = false;
        let mut post_multicast_lock: Option<bool> = None;
        let mut post_ble_discovery: Option<(bool, [u8; 20])> = None;
        let mut outbound_tasks: Vec<RuntimeOutboundTask> = Vec::new();
        let mut guard = self.inner.lock().expect("core mutex poisoned");

        match command {
            CoreCommand::SetVisibilityMode { mode } => {
                guard.discovery.set_visibility_mode(mode);
                guard.settings.visibility_mode = mode;
                events.push(CoreEvent::VisibilityChanged {
                    effective_mode: guard.discovery.effective_visibility(now_unix_ms),
                    remaining_timer_secs: None,
                });
                post_ble_discovery = Some(compute_ble_discovery_state(&mut guard, now_unix_ms));
                notify_reconfig = true;
            }

            CoreCommand::EnableEveryoneForTenMinutes => {
                guard.discovery.enable_everyone_for_ten_minutes(now_unix_ms);
                // Saved with the settings, so a restart keeps the mode the timer returns to.
                guard.settings.visibility_mode = guard.discovery.base_visibility();
                events.push(CoreEvent::VisibilityChanged {
                    effective_mode: guard.discovery.effective_visibility(now_unix_ms),
                    remaining_timer_secs: guard
                        .discovery
                        .temporary_timer_remaining_secs(now_unix_ms),
                });
                post_ble_discovery = Some(compute_ble_discovery_state(&mut guard, now_unix_ms));
                notify_reconfig = true;
            }

            CoreCommand::ConnectByManualCode { code } => {
                let local_dev_id = guard.identity.profile.device_id.clone();
                let local_short = guard.browser_share.short_access_code.clone();
                let local_ips = guard.local_ips.clone();
                let local_tx_port = if guard.server_running {
                    guard.settings.transfer_port
                } else {
                    0
                };
                let CoreInner {
                    ref mut discovery,
                    ref mut trust_store,
                    ..
                } = *guard;
                let (mut device, maybe_probe) = discovery.connect_by_short_code_checked(
                    &code,
                    &local_dev_id,
                    &local_short,
                    &local_ips,
                    local_tx_port,
                    trust_store,
                    now_unix_ms,
                )?;
                {
                    let CoreInner {
                        ref mut discovery,
                        ref transport_manager,
                        ..
                    } = *guard;
                    if let Some((updated, _)) = discovery.apply_transport_manager(
                        &device.profile.device_id,
                        device.best_transport,
                        transport_manager,
                    ) {
                        device = updated;
                    }
                }
                if let Some((target_addr, placeholder_device_id, alias, is_favorite)) = maybe_probe
                {
                    outbound_tasks.push(RuntimeOutboundTask::ProbeManualPeer {
                        target_addr,
                        placeholder_device_id,
                        alias,
                        is_favorite,
                    });
                } else if let Ok((_, target_addr)) =
                    resolve_peer_socket_addr(&device, &guard.transport_manager)
                {
                    for item in guard
                        .queue_scheduler
                        .drain_offline_deliveries_for(&device.profile.device_id)
                    {
                        outbound_tasks.push(RuntimeOutboundTask::SendOfflineQueuedFiles {
                            queue_id: item.queue_id,
                            target_device_id: item.target_device_id,
                            target_addr,
                            paths: item.paths,
                            interruptions: item.interruptions,
                        });
                    }
                }
                events.push(CoreEvent::DeviceDiscoveredOrUpdated { device });
            }

            CoreCommand::SendItemsToDevices {
                target_device_ids,
                items,
                text_preview: _,
            } => {
                if target_device_ids.is_empty() {
                    return Err(CoreError::ActionUnavailable {
                        message: "Select at least one nearby device to send to.".to_string(),
                    });
                }
                for item in &items {
                    sanitize_relative_path(&item.relative_path)?;
                }

                let fanout_batch_id = if target_device_ids.len() > 1 {
                    Some(format!("batch-{now_unix_ms}-{}", guard.transfer_counter + 1))
                } else {
                    None
                };
                let total_bytes: u64 = items.iter().map(|i| i.size_bytes).sum();

                for target_id in target_device_ids {
                    let peer = guard
                        .discovery
                        .get_peer(&target_id)
                        .cloned()
                        .ok_or_else(|| CoreError::DeviceNotFound {
                            device_id: target_id.clone(),
                        })?;

                    let (best_kind, _) = resolve_peer_endpoint(&peer, &guard.transport_manager)?;

                    guard.transfer_counter += 1;
                    let transfer_id = format!("tx-{}-{now_unix_ms}", guard.transfer_counter);
                    let mut session = TransferSession::new(
                        &transfer_id,
                        &peer.profile.device_id,
                        &peer.profile.display_name,
                        TransferDirection::Sending,
                        best_kind,
                        items.clone(),
                    );
                    guard.queue_scheduler.enqueue(QueuedTransferJob {
                        transfer_id: transfer_id.clone(),
                        fanout_batch_id: fanout_batch_id.clone(),
                        target_device_id: peer.profile.device_id.clone(),
                        target_display_name: peer.profile.display_name.clone(),
                        transport: best_kind,
                        items: items.clone(),
                        total_bytes,
                        status: TransferStatus::Queued,
                    });
                    let promoted = guard
                        .queue_scheduler
                        .jobs()
                        .into_iter()
                        .any(|j| j.transfer_id == transfer_id && j.status == TransferStatus::InProgress);
                    if promoted {
                        session.status = TransferStatus::InProgress;
                    }
                    let snap = session.snapshot(now_unix_ms);
                    guard.transfers.insert(transfer_id, session);
                    events.push(CoreEvent::TransferProgressUpdated { progress: snap });
                }
            }

            CoreCommand::RespondToIncomingTransfer {
                transfer_id,
                decision,
            } => {
                apply_incoming_transfer_response(
                    &mut guard,
                    &transfer_id,
                    decision,
                    None,
                    None,
                    now_unix_ms,
                    &mut events,
                )?;
                notify_decision = true;
            }

            CoreCommand::RespondToIncomingTransferWithOptions {
                transfer_id,
                decision,
                override_save_dir,
                accepted_file_ids,
            } => {
                apply_incoming_transfer_response(
                    &mut guard,
                    &transfer_id,
                    decision,
                    override_save_dir,
                    accepted_file_ids,
                    now_unix_ms,
                    &mut events,
                )?;
                notify_decision = true;
            }

            CoreCommand::ReorderQueuedTransfer {
                transfer_id,
                move_to_front,
            } => {
                let (found, promoted_ids) =
                    guard.queue_scheduler.reorder_job(&transfer_id, move_to_front);
                if !found && !guard.transfers.contains_key(&transfer_id) {
                    return Err(CoreError::TransferNotFound { transfer_id });
                }
                promote_queued_sessions(&mut guard, &promoted_ids, now_unix_ms, &mut events);
                notify_decision = true;
            }

            CoreCommand::RespondToSasVerification {
                device_id,
                confirmed,
                trust_device,
            } => {
                let Some(entry) = guard.pending_sas_verifications.get_mut(&device_id) else {
                    return Err(CoreError::ActionUnavailable {
                        message: "No active pairing verification request for this device."
                            .to_string(),
                    });
                };
                if entry.decision.is_some() {
                    return Err(CoreError::ActionUnavailable {
                        message: "Pairing verification has already been answered.".to_string(),
                    });
                }
                entry.decision = Some(confirmed);
                if confirmed && trust_device {
                    let _ = guard
                        .trust_store
                        .set_trust_level(&device_id, TrustLevel::Trusted);
                }
                notify_decision = true;
            }

            CoreCommand::ControlTransfer {
                transfer_id,
                action,
            } => {
                let promoted_ids = {
                    let privacy_no_history = guard.settings.privacy_no_history_mode;
                    let CoreInner {
                        ref mut transfers,
                        ref mut queue_scheduler,
                        ref mut history,
                        ref mut pending_localsend_pins,
                        ..
                    } = *guard;
                    let session = transfers.get_mut(&transfer_id).ok_or_else(|| {
                        CoreError::TransferNotFound {
                            transfer_id: transfer_id.clone(),
                        }
                    })?;

                    match action {
                        TransferControlAction::Pause { file_id } => {
                            let whole_transfer = file_id.is_none();
                            if let Some(fid) = file_id {
                                session.paused_files.insert(fid);
                            } else if matches!(
                                session.status,
                                TransferStatus::InProgress | TransferStatus::Queued
                            ) {
                                session.status = TransferStatus::Paused;
                            } else {
                                // Pausing a finished or not-yet-approved transfer would leave it
                                // in a state no worker ever moves it out of. The request can
                                // legitimately race with completion, so it is ignored, not failed.
                                return Ok(Vec::new());
                            }
                            events.push(CoreEvent::TransferProgressUpdated {
                                progress: session.snapshot(now_unix_ms),
                            });
                            if whole_transfer {
                                queue_scheduler.pause_job(&transfer_id)
                            } else {
                                Vec::new()
                            }
                        }
                        TransferControlAction::Resume { file_id } => {
                            let whole_transfer = file_id.is_none();
                            if let Some(fid) = file_id {
                                session.paused_files.remove(&fid);
                            } else if session.status == TransferStatus::Paused {
                                session.status = TransferStatus::InProgress;
                            } else {
                                // Resuming anything but a paused transfer would revive a finished
                                // session or accept one that is still awaiting approval. The
                                // request can race with completion, so it is ignored, not failed.
                                return Ok(Vec::new());
                            }
                            events.push(CoreEvent::TransferProgressUpdated {
                                progress: session.snapshot(now_unix_ms),
                            });
                            if whole_transfer {
                                queue_scheduler.resume_job(&transfer_id)
                            } else {
                                Vec::new()
                            }
                        }
                        TransferControlAction::Cancel { reason } => {
                            session.status = TransferStatus::Cancelled;
                            pending_localsend_pins.remove(&transfer_id);
                            if !privacy_no_history && !history.contains_transfer(&transfer_id) {
                                let entry = build_history_entry_with_status(
                                    session,
                                    TransferStatus::Cancelled,
                                    Some(Vec::new()),
                                    now_unix_ms,
                                );
                                history.record(entry, false);
                            }
                            events.push(CoreEvent::TransferProgressUpdated {
                                progress: session.snapshot(now_unix_ms),
                            });
                            events.push(CoreEvent::TransferFailed {
                                transfer_id: transfer_id.clone(),
                                user_message: format!("Transfer cancelled: {reason}"),
                            });
                            queue_scheduler.finish_job(&transfer_id, TransferStatus::Cancelled)
                        }
                        TransferControlAction::SwitchTransport { new_endpoint } => {
                            session.active_transport = new_endpoint.kind;
                            events.push(CoreEvent::TransferProgressUpdated {
                                progress: session.snapshot(now_unix_ms),
                            });
                            Vec::new()
                        }
                    }
                };
                promote_queued_sessions(&mut guard, &promoted_ids, now_unix_ms, &mut events);
                notify_decision = true;
            }

            CoreCommand::DismissTransfer { transfer_id } => {
                guard.transfers.remove(&transfer_id);
            }

            CoreCommand::SetPeerTrust {
                device_id,
                trust_level,
            } => {
                guard
                    .trust_store
                    .set_trust_level(&device_id, trust_level)?;
                if trust_level == TrustLevel::Blocked
                    && guard.discovery.remove_peer(&device_id).is_some()
                {
                    events.push(CoreEvent::DeviceLost { device_id });
                }
            }

            CoreCommand::SetPeerFavorite {
                device_id,
                is_favorite,
            } => {
                guard.trust_store.set_favorite(&device_id, is_favorite)?;
            }

            CoreCommand::RemoveTrustRecord { device_id } => {
                guard.trust_store.remove(&device_id);
                guard.discovery.reset_peer_trust(&device_id);
            }

            CoreCommand::ClearKnownDevices { include_paired } => {
                for device_id in guard.trust_store.clear_known(include_paired) {
                    guard.discovery.reset_peer_trust(&device_id);
                }
            }

            CoreCommand::SetBrowserShareStatus { status } => {
                guard.browser_share.set_status(status);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
                notify_reconfig = true;
            }

            CoreCommand::SetBrowserSharePin { pin } => {
                guard.browser_share.set_pin_code(pin)?;
                let synced_pin = guard.browser_share.pin_code.clone();
                guard.settings.browser_share_pin = synced_pin.clone();
                guard.settings.large_file_link_password_enabled = synced_pin.is_some();
                guard.settings.large_file_link_password = synced_pin.unwrap_or_default();
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::SetBrowserShareRequireApproval { require_approval } => {
                guard.browser_share.require_upload_approval = require_approval;
                guard.settings.browser_share_require_upload_approval = require_approval;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::SetBrowserShareRequireVisitorApproval { require_approval } => {
                guard.browser_share.require_visitor_approval = require_approval;
                guard.settings.browser_share_require_visitor_approval = require_approval;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::AddBrowserSharedItem { item } => {
                guard.browser_share.add_shared_item(item);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::RemoveBrowserSharedItem { item_id } => {
                guard.browser_share.remove_shared_item(&item_id);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::RespondToBrowserUpload {
                request_id,
                approve,
                trust_session,
            } => {
                guard.browser_share.respond_to_upload(
                    &request_id,
                    approve,
                    trust_session,
                    now_unix_ms,
                )?;
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::RespondToBrowserVisitorAccess {
                request_id,
                approve,
                trust_session,
            } => {
                guard.browser_share.respond_to_visitor_access(
                    &request_id,
                    approve,
                    trust_session,
                    now_unix_ms,
                )?;
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::UpdateSettings { mut settings } => {
                settings.relay_server_url = settings.relay_server_url.trim().to_string();
                // An address that was stored earlier must not block saving other settings.
                if settings.relay_server_url != guard.settings.relay_server_url
                    && !settings.relay_server_url.is_empty()
                {
                    crate::relay_net::RelayServerAddress::parse(&settings.relay_server_url)?;
                }
                let prev_localsend = guard.settings.enable_localsend_compat;
                let prev_pairdrop = guard.settings.enable_pairdrop_compat;
                let prev_quickshare = guard.settings.enable_quickshare_compat;
                let reconfig_needed = guard.settings.discovery_port != settings.discovery_port
                    || guard.settings.transfer_port != settings.transfer_port
                    || guard.settings.browser_share_port != settings.browser_share_port
                    || guard.settings.multicast_address != settings.multicast_address
                    || guard.settings.visibility_mode != settings.visibility_mode
                    || guard.settings.save_rules.default_download_dir
                        != settings.save_rules.default_download_dir
                    || guard.settings.enable_lan_wifi != settings.enable_lan_wifi
                    || guard.settings.enable_wifi_direct != settings.enable_wifi_direct
                    || guard.settings.enable_hotspot != settings.enable_hotspot
                    || guard.settings.enable_bluetooth != settings.enable_bluetooth
                    || guard.settings.enable_internet_relay_opt_in
                        != settings.enable_internet_relay_opt_in
                    || guard.settings.relay_server_url != settings.relay_server_url
                    || prev_localsend != settings.enable_localsend_compat
                    || guard.settings.localsend_pin != settings.localsend_pin
                    || prev_pairdrop != settings.enable_pairdrop_compat
                    || guard.settings.pairdrop_server_url != settings.pairdrop_server_url
                    || prev_quickshare != settings.enable_quickshare_compat
                    || guard.settings.preferred_network_interface
                        != settings.preferred_network_interface;

                settings.normalize_consistency();
                guard.identity.profile.display_name = settings.device_name.clone();
                guard.identity.profile.avatar_icon = settings.avatar_icon.clone();
                // Saving some other setting must not end a running 10-minute timer.
                if guard.discovery.base_visibility() != settings.visibility_mode {
                    guard.discovery.set_visibility_mode(settings.visibility_mode);
                }
                sync_transport_manager_from_settings(&mut guard.transport_manager, &settings);
                guard.clipboard_sync.enabled_opt_in = settings.enable_clipboard_sync;
                if prev_localsend && !settings.enable_localsend_compat {
                    crate::localsend_compat::clear_localsend_endpoints_found_by(self.instance_token());
                    remove_peers_by_protocol_locked(
                        &mut guard.discovery,
                        PeerProtocolKind::LocalSend,
                        &mut events,
                    );
                }
                if prev_quickshare && !settings.enable_quickshare_compat {
                    guard.quickshare_qr = None;
                    remove_peers_by_protocol_locked(
                        &mut guard.discovery,
                        PeerProtocolKind::QuickShare,
                        &mut events,
                    );
                }
                guard.pairdrop_status.enabled = settings.enable_pairdrop_compat;
                guard.pairdrop_status.server_url = settings.pairdrop_server_url.clone();
                guard.pairdrop_status.paired_room_count = settings.pairdrop_room_secrets.len();
                if !settings.enable_pairdrop_compat {
                    guard.pairdrop_status.connected = false;
                    guard.pairdrop_status.peer_id = None;
                    guard.pairdrop_status.display_name = None;
                    guard.pairdrop_status.device_name = None;
                    guard.pairdrop_status.active_pair_key = None;
                    guard.pairdrop_status.public_room_id = None;
                    guard.pairdrop_status.last_error = None;
                    if prev_pairdrop {
                        remove_peers_by_protocol_locked(
                            &mut guard.discovery,
                            PeerProtocolKind::PairDrop,
                            &mut events,
                        );
                    }
                }
                if prev_pairdrop != settings.enable_pairdrop_compat {
                    events.push(CoreEvent::PairDropStatusUpdated {
                        status: guard.pairdrop_status.clone(),
                    });
                }

                let peer_ids: Vec<String> = guard
                    .discovery
                    .sorted_peers()
                    .into_iter()
                    .map(|p| p.profile.device_id)
                    .collect();
                for pid in peer_ids {
                    let prev = guard
                        .discovery
                        .get_peer(&pid)
                        .and_then(|d| d.best_transport);
                    let updated_opt = {
                        let CoreInner {
                            ref mut discovery,
                            ref transport_manager,
                            ..
                        } = *guard;
                        discovery
                            .apply_transport_manager(&pid, prev, transport_manager)
                            .map(|(u, _)| u)
                    };
                    if let Some(updated) = updated_opt {
                        events.push(CoreEvent::DeviceDiscoveredOrUpdated { device: updated });
                    }
                }

                if let Some(pref) = settings
                    .preferred_network_interface
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    if let Some(pos) = guard.local_ips.iter().position(|ip| ip == pref) {
                        let ip = guard.local_ips.remove(pos);
                        guard.local_ips.insert(0, ip);
                    } else {
                        let mut os_ifaces = crate::net_discovery::enumerate_os_network_interfaces();
                        crate::net_discovery::prioritize_interfaces_by_preference(
                            &mut os_ifaces,
                            Some(pref),
                        );
                        if let Some(matched) = os_ifaces.first().filter(|iface| {
                            iface.name.eq_ignore_ascii_case(pref)
                                || iface.ip_address.eq_ignore_ascii_case(pref)
                                || iface
                                    .name
                                    .to_ascii_lowercase()
                                    .contains(&pref.to_ascii_lowercase())
                        }) {
                            if !matched.ip_address.is_empty() {
                                guard.local_ips.retain(|ip| ip != &matched.ip_address);
                                guard.local_ips.insert(0, matched.ip_address.clone());
                            }
                        }
                    }
                }

                guard.browser_share.require_upload_approval =
                    settings.browser_share_require_upload_approval;
                guard.browser_share.require_visitor_approval =
                    settings.browser_share_require_visitor_approval;
                if guard.browser_share.expiry_mode != settings.large_file_link_expiry {
                    guard
                        .browser_share
                        .set_link_expiry(settings.large_file_link_expiry.clone(), now_unix_ms);
                }
                guard
                    .browser_share
                    .set_pin_code(settings.browser_share_pin.clone())?;
                if let Some(days) = settings.auto_clear_history_days.filter(|d| *d > 0) {
                    guard.history.prune_older_than(days, now_unix_ms);
                }
                let net_ip = guard
                    .local_ips
                    .first()
                    .cloned()
                    .unwrap_or_else(|| guard.browser_share.local_ip.clone());
                guard
                    .browser_share
                    .update_network_address(net_ip, Some(settings.browser_share_port));
                guard.settings = settings.clone();
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                post_multicast_lock = Some(guard.server_running && guard.settings.enable_lan_wifi);
                post_ble_discovery = Some(compute_ble_discovery_state(&mut guard, now_unix_ms));
                events.push(CoreEvent::SettingsUpdated { settings });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_reconfig |= reconfig_needed;
                notify_decision = true;
            }

            CoreCommand::RemoveHistoryEntry { transfer_id } => {
                guard.history.remove(&transfer_id);
            }

            CoreCommand::ClearHistory => {
                guard.history.clear();
            }

            CoreCommand::RunDiagnostics { probe } => {
                let network = guard.network_generation();
                let evidence = guard.evidence.on_network(network);
                let receiving = guard.server_running;
                let mut report =
                    analyze_diagnostics(&probe, &evidence, receiving, now_unix_ms);
                if guard.clock_skew.seen_recently(now_unix_ms) {
                    report.overall_healthy = false;
                    report.findings.push(crate::diagnostics::clock_skew_finding());
                }
                events.push(CoreEvent::DiagnosticReportReady { report });
            }

            CoreCommand::SetAppInBackground { in_background } => {
                if guard.app_in_background != in_background {
                    guard.app_in_background = in_background;
                    self.attention_tx.send_modify(|v| *v = v.wrapping_add(1));
                }
            }

            CoreCommand::NotifyNetworkChanged { interfaces } => {
                apply_local_interfaces(&mut guard, interfaces);
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetThemePreference { theme } => {
                guard.settings.theme = theme;
                guard.settings.normalize_consistency();
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetAppearance { skin, accent } => {
                if let Some(skin) = skin {
                    guard.settings.ui_skin =
                        crate::settings::normalize_ui_skin(&skin).to_string();
                }
                if let Some(accent) = accent {
                    guard.settings.ui_accent =
                        crate::settings::normalize_ui_accent(&accent).to_string();
                }
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SendTextSnippet {
                target_device_ids,
                text_content,
            } => {
                if target_device_ids.is_empty() || text_content.trim().is_empty() {
                    return Err(CoreError::ActionUnavailable {
                        message: "Provide non-empty text and at least one target device.".to_string(),
                    });
                }
                let raw_bytes = text_content.as_bytes();
                let manifest = TransferItemManifest {
                    file_id: format!("txt-{now_unix_ms}"),
                    relative_path: "snippet.txt".to_string(),
                    size_bytes: raw_bytes.len() as u64,
                    mime_type: "text/plain".to_string(),
                    content_kind: TransferContentKind::TextOrLink,
                    total_chunks: 1,
                    full_file_blake3_hex: compute_blake3_hex(raw_bytes),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: Some(now_unix_ms),
                };
                let mut resolved_targets = Vec::with_capacity(target_device_ids.len());
                for target_id in target_device_ids {
                    let peer = guard
                        .discovery
                        .get_peer(&target_id)
                        .cloned()
                        .ok_or_else(|| CoreError::DeviceNotFound {
                            device_id: target_id.clone(),
                        })?;
                    let (best_kind, endpoint) =
                        resolve_peer_endpoint(&peer, &guard.transport_manager)?;
                    resolved_targets.push((peer, best_kind, endpoint));
                }
                for (peer, best_kind, endpoint) in resolved_targets {
                    guard.transfer_counter += 1;
                    let transfer_id = format!("tx-{}-{now_unix_ms}", guard.transfer_counter);
                    let mut session = TransferSession::new(
                        &transfer_id,
                        &peer.profile.device_id,
                        &peer.profile.display_name,
                        TransferDirection::Sending,
                        best_kind,
                        vec![manifest.clone()],
                    );
                    session.status = TransferStatus::Queued;
                    let snap = session.snapshot(now_unix_ms);
                    guard.transfers.insert(transfer_id.clone(), session);
                    events.push(CoreEvent::TransferProgressUpdated { progress: snap });
                    outbound_tasks.push(RuntimeOutboundTask::SendText {
                        transfer_id,
                        target_device_id: peer.profile.device_id,
                        endpoint,
                        text_content: text_content.clone(),
                    });
                }
            }

            CoreCommand::StartGuidedHotspot | CoreCommand::StopGuidedHotspot => {
                unreachable!("handled prior to acquiring core mutex")
            }

            CoreCommand::CreateOrJoinRoom { room_code } => {
                let trimmed = room_code.trim().to_uppercase();
                if trimmed.len() < 4 {
                    return Err(CoreError::InvalidPairingCode);
                }
                let room = GroupRoomSession::create(trimmed, guard.identity.profile.clone());
                guard.active_room = Some(room);
                notify_reconfig = true;
            }

            CoreCommand::LeaveRoom => {
                guard.active_room = None;
                notify_reconfig = true;
            }

            CoreCommand::DropRoomItem { title, size_bytes } => {
                let CoreInner {
                    ref mut active_room,
                    ref discovery,
                    ref transport_manager,
                    ref identity,
                    ref mut transfer_counter,
                    ..
                } = *guard;
                let local_profile = identity.profile.clone();
                if let Some(room) = active_room.as_mut() {
                    let room_code = room.room_code.clone();
                    let item = RoomDroppedItem {
                        item_id: format!("room-item-{now_unix_ms}"),
                        sender_id: local_profile.device_id,
                        sender_name: local_profile.display_name,
                        title: title.clone(),
                        size_bytes,
                        blake3_hex: compute_blake3_hex(title.as_bytes()),
                    };
                    if let Ok(recipients) = room.drop_item_for_all(item.clone()) {
                        let dropped_snapshot = room.dropped_items.clone();
                        let payload_text = format!(
                            "[NexSend Room {room_code}] {} dropped: {} ({} bytes)",
                            item.sender_name, item.title, item.size_bytes
                        );
                        for recipient_id in recipients {
                            if let Some(peer) = discovery.get_peer(&recipient_id) {
                                if let Ok((_, target_addr)) =
                                    resolve_peer_socket_addr(peer, transport_manager)
                                {
                                    *transfer_counter += 1;
                                    let transfer_id =
                                        format!("room-tx-{}-{now_unix_ms}", *transfer_counter);
                                    outbound_tasks.push(RuntimeOutboundTask::BroadcastRoomDrop {
                                        transfer_id,
                                        target_addr,
                                        room_code: room_code.clone(),
                                        dropped_items: dropped_snapshot.clone(),
                                        payload_text: payload_text.clone(),
                                    });
                                }
                            }
                        }
                    }
                }
            }

            CoreCommand::SetDeviceAlias { alias } => {
                let clean = alias.trim().to_string();
                if !clean.is_empty() {
                    guard.settings.device_name = clean.clone();
                    guard.identity.profile.display_name = clean;
                    events.push(CoreEvent::SettingsUpdated {
                        settings: guard.settings.clone(),
                    });
                    notify_reconfig = true;
                }
            }

            CoreCommand::GenerateRandomAlias => {
                let alias = generate_random_alias(now_unix_ms ^ (guard.transfer_counter + 0x9E37));
                guard.transfer_counter += 1;
                guard.settings.device_name = alias.clone();
                guard.identity.profile.display_name = alias;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetQuickSaveMode { mode } => {
                guard.settings.quick_save_mode = mode;
                match mode {
                    QuickSaveMode::Off => {
                        guard.settings.auto_accept_trusted_devices = false;
                        guard.settings.auto_accept_my_devices = false;
                    }
                    QuickSaveMode::Favorites => {
                        guard.settings.auto_accept_trusted_devices = true;
                        guard.settings.auto_accept_my_devices = true;
                    }
                    QuickSaveMode::On => {
                        guard.settings.auto_accept_trusted_devices = true;
                        guard.settings.auto_accept_my_devices = true;
                    }
                }
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetConflictResolutionPolicy { policy } => {
                guard.settings.conflict_resolution_policy = policy;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetSendMode { mode } => {
                guard.settings.send_mode = mode;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::UpdateNetworkConfig {
                multicast_address,
                discovery_port,
                transfer_port,
                browser_share_port,
                ignore_vpn,
                encryption_enabled,
            } => {
                guard.settings.multicast_address = multicast_address;
                guard.settings.discovery_port = discovery_port;
                guard.settings.transfer_port = transfer_port;
                guard.settings.browser_share_port = browser_share_port;
                let is_new_filter = guard.settings.ignore_virtual_vpn_interfaces != ignore_vpn;
                guard.settings.ignore_virtual_vpn_interfaces = ignore_vpn;
                guard.settings.encryption_enabled = encryption_enabled;
                guard.settings.normalize_consistency();
                if is_new_filter && !guard.known_interfaces.is_empty() {
                    let interfaces = std::mem::take(&mut guard.known_interfaces);
                    apply_local_interfaces(&mut guard, interfaces);
                }
                let current_ip = guard
                    .local_ips
                    .first()
                    .cloned()
                    .unwrap_or_else(|| "127.0.0.1".to_string());
                guard
                    .browser_share
                    .update_network_address(current_ip, Some(browser_share_port));
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetServerRunning { running } => {
                guard.server_running = running;
                post_multicast_lock = Some(running && guard.settings.enable_lan_wifi);
                post_ble_discovery = Some(compute_ble_discovery_state(&mut guard, now_unix_ms));
                notify_reconfig = true;
            }

            CoreCommand::RegenerateIdentity => {
                let name = guard.settings.device_name.clone();
                let icon = guard.settings.avatar_icon.clone();
                let ff = guard.identity.profile.form_factor;
                let pf = guard.identity.profile.platform;
                guard.identity = LocalDeviceIdentity::generate(&name, &icon, ff, pf);
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                post_ble_discovery = Some(compute_ble_discovery_state(&mut guard, now_unix_ms));
                notify_reconfig = true;
            }

            CoreCommand::AddManualPeer {
                ip_address,
                port,
                alias,
                is_favorite,
            } => {
                if port == 0 {
                    return Err(CoreError::InvalidConfiguration {
                        reason: "Port must be between 1 and 65535.".to_string(),
                    });
                }
                let trimmed_ip = ip_address.trim();
                let parsed_ip: std::net::IpAddr = trimmed_ip
                    .trim_start_matches('[')
                    .trim_end_matches(']')
                    .parse()
                    .or_else(|_| trimmed_ip.parse::<SocketAddr>().map(|s| s.ip()))
                    .map_err(|_| CoreError::InvalidConfiguration {
                        reason: format!("Invalid IP address '{trimmed_ip}'."),
                    })?;
                let local_tx_port = if guard.server_running {
                    guard.settings.transfer_port
                } else {
                    0
                };
                if is_self_endpoint(parsed_ip, port, &guard.local_ips, local_tx_port) {
                    return Err(self_pairing_error());
                }
                let clean_alias = alias
                    .map(|s| s.trim().to_string())
                    .filter(|s| !s.is_empty());
                let (dev, target_addr, placeholder_device_id) = guard
                    .discovery
                    .insert_unverified_manual_placeholder(
                        parsed_ip,
                        port,
                        clean_alias.clone(),
                        is_favorite,
                        now_unix_ms,
                    );
                outbound_tasks.push(RuntimeOutboundTask::ProbeManualPeer {
                    target_addr,
                    placeholder_device_id,
                    alias: clean_alias,
                    is_favorite,
                });
                events.push(CoreEvent::DeviceDiscoveredOrUpdated { device: dev });
            }

            CoreCommand::StageSendItem { item } => {
                guard.staged_send_items.retain(|i| i.file_id != item.file_id);
                guard.staged_send_items.push(item);
            }

            CoreCommand::RemoveStagedItem { file_id } => {
                guard.staged_send_items.retain(|i| i.file_id != file_id);
                guard.browser_share.remove_shared_item(&file_id);
            }

            CoreCommand::ClearStagedItems => {
                let ids: Vec<String> = guard
                    .staged_send_items
                    .iter()
                    .map(|i| i.file_id.clone())
                    .collect();
                for id in ids {
                    guard.browser_share.remove_shared_item(&id);
                }
                guard.staged_send_items.clear();
            }

            CoreCommand::PauseAllTransfers => {
                for session in guard.transfers.values_mut() {
                    if session.status == TransferStatus::InProgress
                        || session.status == TransferStatus::Queued
                    {
                        session.status = TransferStatus::Paused;
                        events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                }
                notify_decision = true;
            }

            CoreCommand::ResumeAllTransfers => {
                for session in guard.transfers.values_mut() {
                    if session.status == TransferStatus::Paused {
                        session.status = TransferStatus::InProgress;
                        session.paused_files.clear();
                        events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                }
                notify_decision = true;
            }

            CoreCommand::SetTransferOptions {
                speed_boost_enabled,
                auto_close_when_done,
            } => {
                guard.settings.speed_boost_enabled = speed_boost_enabled;
                guard.settings.auto_close_when_done = auto_close_when_done;
                guard.settings.auto_finish_transfers = auto_close_when_done;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetSecurityOptions {
                encrypt_files_before_send: _,
                secure_share_aes256: _,
            } => {
                // Wire encryption is always active across all transports; keep state normalized and honest.
                guard.settings.normalize_consistency();
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetLargeFileLinkOptions {
                expiry,
                password_enabled,
                password,
            } => {
                let pin_opt = if password_enabled {
                    let trimmed = password.trim();
                    if !(4..=32).contains(&trimmed.len()) {
                        return Err(CoreError::InvalidConfiguration {
                            reason: "Browser Share PIN must be 4 to 32 characters.".to_string(),
                        });
                    }
                    Some(trimmed.to_string())
                } else {
                    None
                };
                guard.browser_share.set_pin_code(pin_opt)?;
                guard.settings.large_file_link_expiry = expiry.clone();
                guard.settings.large_file_link_password_enabled = password_enabled;
                guard.settings.large_file_link_password = password.trim().to_string();
                guard.settings.browser_share_pin = guard.browser_share.pin_code.clone();
                guard.settings.normalize_consistency();
                guard.browser_share.set_link_expiry(expiry, now_unix_ms);
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::SetClipboardSyncEnabled { enabled } => {
                guard.settings.enable_clipboard_sync = enabled;
                guard.clipboard_sync.enabled_opt_in = enabled;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::PushClipboardToMyDevices { text_content } => {
                if text_content.trim().is_empty() {
                    return Err(CoreError::ActionUnavailable {
                        message: "Clipboard text is empty.".to_string(),
                    });
                }
                if !guard.clipboard_sync.enabled_opt_in {
                    return Err(CoreError::ActionUnavailable {
                        message: "Enable Clipboard Sync in Settings before pushing clipboard items."
                            .to_string(),
                    });
                }
                let target_ids = {
                    let CoreInner {
                        ref mut clipboard_sync,
                        ref trust_store,
                        ..
                    } = *guard;
                    clipboard_sync.prepare_outgoing_clipboard(&text_content, trust_store)
                };
                for target_id in target_ids {
                    if let Some(peer) = guard.discovery.get_peer(&target_id) {
                        if let Ok((_, target_addr)) =
                            resolve_peer_socket_addr(peer, &guard.transport_manager)
                        {
                            outbound_tasks.push(RuntimeOutboundTask::SendClipboardPush {
                                target_addr,
                                text_content: text_content.clone(),
                                timestamp_unix_ms: now_unix_ms,
                            });
                        }
                    }
                }
            }

            CoreCommand::SyncFolderDelta {
                target_device_id,
                folder_path,
            } => {
                let clean_folder = folder_path.trim().to_string();
                if clean_folder.is_empty() {
                    return Err(CoreError::InvalidConfiguration {
                        reason: "Folder path cannot be empty.".to_string(),
                    });
                }
                let peer = guard
                    .discovery
                    .get_peer(&target_device_id)
                    .cloned()
                    .ok_or_else(|| CoreError::DeviceNotFound {
                        device_id: target_device_id.clone(),
                    })?;
                let (best_kind, target_addr) =
                    resolve_peer_socket_addr(&peer, &guard.transport_manager)?;
                guard.transfer_counter += 1;
                let transfer_id = format!("sync-{}-{now_unix_ms}", guard.transfer_counter);
                let folder_label = Path::new(&clean_folder)
                    .file_name()
                    .map(|n| n.to_string_lossy().to_string())
                    .filter(|s| !s.is_empty())
                    .unwrap_or_else(|| "Folder".to_string());
                let placeholder = TransferItemManifest {
                    file_id: format!("sync-root-{now_unix_ms}"),
                    relative_path: folder_label,
                    size_bytes: 0,
                    mime_type: "inode/directory".to_string(),
                    content_kind: TransferContentKind::Directory,
                    total_chunks: 1,
                    full_file_blake3_hex: compute_blake3_hex(b""),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: Some(now_unix_ms),
                };
                let mut session = TransferSession::new(
                    &transfer_id,
                    &peer.profile.device_id,
                    &peer.profile.display_name,
                    TransferDirection::Sending,
                    best_kind,
                    vec![placeholder],
                );
                session.status = TransferStatus::Queued;
                let snap = session.snapshot(now_unix_ms);
                guard.transfers.insert(transfer_id.clone(), session);
                events.push(CoreEvent::TransferProgressUpdated { progress: snap });
                outbound_tasks.push(RuntimeOutboundTask::SyncFolderDelta {
                    transfer_id,
                    target_addr,
                    folder_path: clean_folder,
                });
            }

            CoreCommand::QueueForOfflinePeer {
                target_device_id,
                paths,
            } => {
                if paths.is_empty() {
                    return Err(CoreError::ActionUnavailable {
                        message: "Select at least one file or folder to queue for offline delivery."
                            .to_string(),
                    });
                }
                let trust = guard.trust_store.trust_level(&target_device_id);
                if !matches!(trust, TrustLevel::Trusted | TrustLevel::MyDevice) {
                    return Err(CoreError::ActionUnavailable {
                        message:
                            "Queue-until-online delivery is restricted to Trusted and MyDevice peers."
                                .to_string(),
                    });
                }
                guard.transfer_counter += 1;
                let queue_id = format!("offline-q-{}-{now_unix_ms}", guard.transfer_counter);
                let online_addr = guard
                    .discovery
                    .get_peer(&target_device_id)
                    .and_then(|peer| resolve_peer_socket_addr(peer, &guard.transport_manager).ok())
                    .map(|(_, addr)| addr);
                if let Some(target_addr) = online_addr {
                    outbound_tasks.push(RuntimeOutboundTask::SendOfflineQueuedFiles {
                        queue_id,
                        target_device_id,
                        target_addr,
                        paths,
                        interruptions: 0,
                    });
                } else {
                    guard.queue_scheduler.enqueue_offline_delivery(
                        crate::queue::PendingOfflineDelivery {
                            queue_id,
                            target_device_id,
                            paths,
                            created_unix_ms: now_unix_ms,
                            interruptions: 0,
                        },
                    );
                }
            }

            CoreCommand::SetLocalSendCompat { enabled, pin } => {
                guard.settings.enable_localsend_compat = enabled;
                guard.settings.localsend_pin = pin;
                guard.settings.normalize_consistency();
                if !enabled {
                    crate::localsend_compat::clear_localsend_endpoints_found_by(self.instance_token());
                    remove_peers_by_protocol_locked(
                        &mut guard.discovery,
                        PeerProtocolKind::LocalSend,
                        &mut events,
                    );
                }
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetPairDropCompat {
                enabled,
                server_url,
            } => {
                guard.settings.enable_pairdrop_compat = enabled;
                if let Some(url) = server_url {
                    guard.settings.pairdrop_server_url = url;
                }
                guard.settings.normalize_consistency();
                guard.pairdrop_status.enabled = guard.settings.enable_pairdrop_compat;
                guard.pairdrop_status.server_url = guard.settings.pairdrop_server_url.clone();
                if !enabled {
                    guard.pairdrop_status.connected = false;
                    guard.pairdrop_status.peer_id = None;
                    guard.pairdrop_status.display_name = None;
                    guard.pairdrop_status.device_name = None;
                    guard.pairdrop_status.active_pair_key = None;
                    guard.pairdrop_status.public_room_id = None;
                    guard.pairdrop_status.last_error = None;
                    remove_peers_by_protocol_locked(
                        &mut guard.discovery,
                        PeerProtocolKind::PairDrop,
                        &mut events,
                    );
                }
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::PairDropStatusUpdated {
                    status: guard.pairdrop_status.clone(),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetQuickShareCompat { enabled } => {
                guard.settings.enable_quickshare_compat = enabled;
                if !enabled {
                    guard.quickshare_qr = None;
                    remove_peers_by_protocol_locked(
                        &mut guard.discovery,
                        PeerProtocolKind::QuickShare,
                        &mut events,
                    );
                }
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                notify_reconfig = true;
            }

            CoreCommand::QuickShareShowQr => {
                if !guard.settings.enable_quickshare_compat {
                    return Err(CoreError::ActionUnavailable {
                        message: "Turn on Quick Share first.".to_string(),
                    });
                }
                // A new code each time: an old one could still be in a photo of the screen.
                guard.quickshare_qr =
                    Some(Arc::new(crate::quickshare_compat::QrSession::new(now_unix_ms)));
                notify_reconfig = true;
            }

            CoreCommand::PairDropInitiatePair => {
                if !guard.settings.enable_pairdrop_compat {
                    return Err(CoreError::ActionUnavailable {
                        message: "Enable PairDrop compatibility first.".to_string(),
                    });
                }
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::InitiatePair,
                });
            }

            CoreCommand::PairDropJoinPairKey { pair_key } => {
                if !guard.settings.enable_pairdrop_compat {
                    return Err(CoreError::ActionUnavailable {
                        message: "Enable PairDrop compatibility first.".to_string(),
                    });
                }
                let digits: String = pair_key.chars().filter(|c| c.is_ascii_digit()).collect();
                if digits.len() != 6 {
                    return Err(CoreError::InvalidPairingCode);
                }
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::JoinPairKey(digits),
                });
            }

            CoreCommand::PairDropCancelPair => {
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::CancelPair,
                });
            }

            CoreCommand::PairDropJoinPublicRoom { room_id } => {
                if !guard.settings.enable_pairdrop_compat {
                    return Err(CoreError::ActionUnavailable {
                        message: "Enable PairDrop compatibility first.".to_string(),
                    });
                }
                let clean = room_id
                    .as_deref()
                    .map(|s| s.trim().to_ascii_lowercase())
                    .filter(|s| !s.is_empty());
                if let Some(ref id) = clean {
                    if id.len() != 5 || !id.chars().all(|c| c.is_ascii_lowercase()) {
                        return Err(CoreError::InvalidPairingCode);
                    }
                }
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::JoinPublicRoom(clean),
                });
            }

            CoreCommand::PairDropLeavePublicRoom => {
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::LeavePublicRoom,
                });
            }

            CoreCommand::PairDropUnpairSecret { room_secret } => {
                guard
                    .settings
                    .pairdrop_room_secrets
                    .retain(|s| s != &room_secret);
                guard.pairdrop_status.paired_room_count =
                    guard.settings.pairdrop_room_secrets.len();
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::PairDropStatusUpdated {
                    status: guard.pairdrop_status.clone(),
                });
                outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                    action: PairDropControlAction::UnpairSecret(room_secret),
                });
            }

            CoreCommand::ScanCompatPeers => {
                if guard.settings.enable_localsend_compat {
                    outbound_tasks.push(RuntimeOutboundTask::ScanLocalSendCompat);
                }
                if guard.settings.enable_pairdrop_compat {
                    outbound_tasks.push(RuntimeOutboundTask::PairDropControl {
                        action: PairDropControlAction::RefreshRooms,
                    });
                }
            }

            CoreCommand::RespondToLocalSendPin { transfer_id, pin } => {
                let Some(slot) = guard.pending_localsend_pins.get_mut(&transfer_id) else {
                    return Err(CoreError::ActionUnavailable {
                        message: "No active LocalSend PIN request for this transfer.".to_string(),
                    });
                };
                if slot.response.is_some() {
                    return Err(CoreError::ActionUnavailable {
                        message: "LocalSend PIN response has already been submitted.".to_string(),
                    });
                }
                let normalized_pin = pin
                    .map(|p| p.trim().to_string())
                    .filter(|p| !p.is_empty());
                slot.response = Some(normalized_pin);
                notify_decision = true;
            }
        }

        drop(guard);

        if let Some(lock_running) = post_multicast_lock {
            let _ = self.hardware.set_multicast_lock(lock_running);
        }
        if let Some((ble_enabled, ble_bytes)) = post_ble_discovery {
            let _ = self.hardware.set_ble_discovery(ble_enabled, &ble_bytes);
        }
        if notify_decision {
            self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
        }
        if notify_reconfig {
            self.reconfig_tx.send_modify(|v| *v = v.wrapping_add(1));
        }
        for task in outbound_tasks {
            let _ = self.outbound_tx.send(task);
        }

        for ev in &events {
            let _ = self.event_tx.send(ev.clone());
        }
        Ok(events)
    }

    /// Records a discovered peer from any discovery method and broadcasts `DeviceDiscoveredOrUpdated`.
    pub fn notify_peer_discovered(
        &self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        self.notify_compat_peer_discovered(
            profile,
            method,
            endpoints,
            PeerProtocolKind::NexSend,
            None,
            now_unix_ms,
        )
    }

    /// Records a discovered native or compatibility peer (`LocalSend` / `PairDrop`) with protocol metadata.
    pub fn notify_compat_peer_discovered(
        &self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        protocol_kind: PeerProtocolKind,
        protocol_label: Option<String>,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        let mut upgrade_events = Vec::new();
        let mut offline_tasks = Vec::new();
        let dev = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let prev_best = guard
                .discovery
                .get_peer(&profile.device_id)
                .and_then(|d| d.best_transport);
            let mut dev = {
                let CoreInner {
                    ref mut discovery,
                    ref mut trust_store,
                    ..
                } = *guard;
                if protocol_kind == PeerProtocolKind::NexSend {
                    discovery.record_peer_observation(
                        profile,
                        method,
                        endpoints,
                        trust_store,
                        now_unix_ms,
                    )?
                } else {
                    discovery.record_compat_peer_observation(
                        profile,
                        method,
                        endpoints,
                        protocol_kind,
                        protocol_label,
                        trust_store,
                        now_unix_ms,
                    )?
                }
            };

            let upgraded_ep = {
                let CoreInner {
                    ref mut discovery,
                    ref transport_manager,
                    ..
                } = *guard;
                if let Some((updated_dev, maybe_up)) = discovery.apply_transport_manager(
                    &dev.profile.device_id,
                    prev_best,
                    transport_manager,
                ) {
                    dev = updated_dev;
                    maybe_up
                } else {
                    None
                }
            };

            let nearby_ip = dev.endpoints.iter().find_map(|ep| {
                match ep.address.parse::<SocketAddr>().ok()?.ip() {
                    std::net::IpAddr::V4(ip) if ep.kind == TransportKind::Lan => Some(ip),
                    _ => None,
                }
            });
            if let Some(ip) = nearby_ip {
                let id = &dev.profile.device_id;
                let is_paired =
                    matches!(dev.trust_level, TrustLevel::Trusted | TrustLevel::MyDevice);
                let has_room = guard.paired_addresses.len() < MAX_PAIRED_ADDRESSES
                    || guard.paired_addresses.contains_key(id);
                if is_paired && has_room {
                    guard.paired_addresses.insert(id.clone(), ip);
                }
            }

            if let Some(new_ep) = upgraded_ep {
                for session in guard.transfers.values_mut() {
                    if session.peer_device_id == dev.profile.device_id
                        && matches!(
                            session.status,
                            TransferStatus::InProgress
                                | TransferStatus::Queued
                                | TransferStatus::Paused
                                | TransferStatus::AwaitingReceiverApproval
                        )
                        && session.active_transport.speed_rank() < new_ep.kind.speed_rank()
                    {
                        session.active_transport = new_ep.kind;
                        upgrade_events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                }
            }

            if let Ok((_, target_addr)) = resolve_peer_socket_addr(&dev, &guard.transport_manager) {
                for item in guard
                    .queue_scheduler
                    .drain_offline_deliveries_for(&dev.profile.device_id)
                {
                    offline_tasks.push(RuntimeOutboundTask::SendOfflineQueuedFiles {
                        queue_id: item.queue_id,
                        target_device_id: item.target_device_id,
                        target_addr,
                        paths: item.paths,
                        interruptions: item.interruptions,
                    });
                }
            }
            dev
        };

        let _ = self.event_tx.send(CoreEvent::DeviceDiscoveredOrUpdated {
            device: dev.clone(),
        });
        for ev in upgrade_events {
            let _ = self.event_tx.send(ev);
        }
        for task in offline_tasks {
            let _ = self.outbound_tx.send(task);
        }
        Some(dev)
    }

    /// Returns the discovered `DiscoveredDevice` entry for `device_id`, if present.
    pub fn discovered_peer(&self, device_id: &str) -> Option<DiscoveredDevice> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .discovery
            .get_peer(device_id)
            .cloned()
    }

    /// Returns the discovered protocol kind (`NexSend`, `LocalSend`, or `PairDrop`) for `device_id`.
    pub fn peer_protocol_kind_for_id(&self, device_id: &str) -> Option<PeerProtocolKind> {
        self.discovered_peer(device_id).map(|d| d.protocol_kind)
    }

    /// Removes all discovered peers matching `protocol` and emits `DeviceLost` events.
    pub fn remove_peers_by_protocol(&self, protocol: PeerProtocolKind) {
        let mut events = Vec::new();
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            remove_peers_by_protocol_locked(&mut guard.discovery, protocol, &mut events);
        }
        for ev in events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Remembers how often a device says it sends a beacon.
    pub(crate) fn note_beacon_interval(
        &self,
        device_id: &str,
        interval_secs: Option<u64>,
        now_unix_ms: u64,
    ) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.discovery.note_beacon_interval(device_id, interval_secs);
        if interval_secs.is_none() {
            guard.older_version_seen_ms = Some(now_unix_ms);
        }
    }

    /// Whether beacons may go out less often: nobody looks at the app, nothing is being sent and
    /// no device in view depends on frequent beacons.
    pub(crate) fn beacons_may_rest(&self, now_unix_ms: u64) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        let is_recent = |at: Option<u64>, limit_ms| {
            at.is_some_and(|at| now_unix_ms.saturating_sub(at) < limit_ms)
        };
        let is_transferring = guard.transfers.values().any(|transfer| {
            matches!(
                transfer.status,
                TransferStatus::Queued
                    | TransferStatus::AwaitingReceiverApproval
                    | TransferStatus::InProgress
                    | TransferStatus::VerifyingIntegrity
            )
        });
        guard.app_in_background
            && !is_recent(guard.last_scan_ms, SCAN_ATTENTION_MS)
            && !is_recent(guard.older_version_seen_ms, OLDER_VERSION_ATTENTION_MS)
            && !is_transferring
    }

    pub(crate) fn is_app_in_background(&self) -> bool {
        self.inner.lock().expect("core mutex poisoned").app_in_background
    }

    /// Subscribes to the app coming to the front or leaving it.
    /// Hands an answer about a NexSend device, received by another part of the app, to discovery.
    pub(crate) fn pass_on_mdns_answer(&self, packet: &[u8], source: SocketAddr) {
        let _ = self.mdns_answer_tx.send((packet.to_vec(), source));
    }

    pub(crate) fn subscribe_mdns_answers(&self) -> broadcast::Receiver<(Vec<u8>, SocketAddr)> {
        self.mdns_answer_tx.subscribe()
    }

    pub(crate) fn subscribe_attention(&self) -> watch::Receiver<u64> {
        self.attention_tx.subscribe()
    }

    /// Notes that someone searches for devices.
    pub(crate) fn note_scan(&self, now_unix_ms: u64) {
        self.inner.lock().expect("core mutex poisoned").last_scan_ms = Some(now_unix_ms);
    }

    pub(crate) fn current_settings(&self) -> AppSettings {
        self.inner.lock().expect("core mutex poisoned").settings.clone()
    }

    pub(crate) fn local_ips(&self) -> Vec<String> {
        self.inner.lock().expect("core mutex poisoned").local_ips.clone()
    }

    /// The Quick Share QR code that is valid now.
    pub(crate) fn quickshare_qr(&self) -> Option<Arc<crate::quickshare_compat::QrSession>> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.quickshare_qr.clone().filter(|qr| qr.is_valid(wall_clock_ms()))
    }

    /// Sets the code both devices show for an outgoing transfer.
    pub(crate) fn set_transfer_verification_code(
        &self,
        transfer_id: &str,
        code: Option<String>,
        now_unix_ms: u64,
    ) {
        let progress = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let Some(session) = guard.transfers.get_mut(transfer_id) else {
                return;
            };
            session.verification_code = code;
            session.snapshot(now_unix_ms)
        };
        let _ = self.event_tx.send(CoreEvent::TransferProgressUpdated { progress });
    }

    pub(crate) fn effective_visibility(&self, now_unix_ms: u64) -> VisibilityMode {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .discovery
            .effective_visibility(now_unix_ms)
    }

    pub(crate) fn trusted_contact_ids(&self) -> Vec<String> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        crate::net_discovery::trusted_contact_device_ids(&guard.trust_store.all_records())
    }

    /// Where paired devices were last seen, this run only.
    pub(crate) fn known_lan_addresses(&self) -> Vec<std::net::Ipv4Addr> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.paired_addresses.values().copied().collect()
    }

    /// A number that changes whenever this device joins, leaves or switches a network.
    pub(crate) fn network_generation(&self) -> u64 {
        self.inner.lock().expect("core mutex poisoned").network_generation()
    }

    /// Notes that `evidence` arrived from `source`, unless that is this device itself or a
    /// virtual machine on it.
    pub(crate) fn note_evidence(
        &self,
        evidence: Evidence,
        source: std::net::IpAddr,
        now_unix_ms: u64,
    ) {
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let network = guard.network_generation();
            // Looking up the addresses of this device costs time, so not for every packet.
            if !guard.evidence.is_due(evidence, network, now_unix_ms) {
                return;
            }
        }
        if !crate::net_discovery::is_other_device_nearby(source) {
            return;
        }
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let network = guard.network_generation();
        guard.evidence.note(evidence, network, now_unix_ms);
    }

    /// Native devices that went quiet and should be asked whether they are still there.
    pub(crate) fn silent_peers(&self, now_unix_ms: u64) -> Vec<DiscoveredDevice> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .discovery
            .silent_peers(now_unix_ms)
    }

    /// Records how the relay connection is doing and tells the apps when that changed.
    pub(crate) fn update_relay_status(&self, phase: RelayConnectionPhase, reason: Option<String>) {
        let status = RelayConnectionStatus { phase, reason };
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if guard.relay_status == status {
                return;
            }
            guard.relay_status = status.clone();
        }
        let _ = self.event_tx.send(CoreEvent::RelayStatusChanged { status });
    }

    /// Tells the user when a beacon was refused only because of its time.
    ///
    /// The beacon may be an old recording, so it never adds a device or touches a trust record.
    pub(crate) fn note_rejected_beacon(
        &self,
        beacon: &crate::net_discovery::DiscoveryBeacon,
        now_unix_ms: u64,
    ) {
        let skew_ms = now_unix_ms.abs_diff(beacon.timestamp_unix_ms);
        if skew_ms <= crate::net_discovery::MAX_BEACON_SKEW_MS {
            return;
        }
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let since_check =
                ClockSkewWatch::elapsed(guard.clock_skew.last_checked_ms, now_unix_ms);
            if since_check < CLOCK_SKEW_CHECK_INTERVAL_MS
                || guard.trust_store.is_blocked(&beacon.profile.device_id)
            {
                return;
            }
            guard.clock_skew.last_checked_ms = Some(now_unix_ms);
        }
        if !beacon.verify() {
            return;
        }
        let notify = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            guard.clock_skew.last_seen_ms = Some(now_unix_ms);
            let since_notice =
                ClockSkewWatch::elapsed(guard.clock_skew.last_notice_ms, now_unix_ms);
            let due = since_notice >= CLOCK_SKEW_NOTICE_INTERVAL_MS;
            if due {
                guard.clock_skew.last_notice_ms = Some(now_unix_ms);
            }
            due
        };
        if notify {
            tracing::warn!(skew_ms, "Refused a correctly signed beacon with a wrong time");
            let _ = self.event_tx.send(CoreEvent::ErrorBanner {
                user_message: crate::diagnostics::CLOCK_SKEW_MESSAGE.to_string(),
            });
        }
    }

    /// Addresses to try for a connection to `first`: that one, then the other addresses of the
    /// same device, best first.
    pub(crate) fn connect_candidates(
        &self,
        transfer_id: Option<&str>,
        first: SocketAddr,
    ) -> Vec<SocketAddr> {
        const MAX_CANDIDATES: usize = 4;
        let guard = self.inner.lock().expect("core mutex poisoned");
        let first_str = first.to_string();
        let peer = transfer_id
            .and_then(|tid| guard.transfers.get(tid))
            .and_then(|session| guard.discovery.get_peer(&session.peer_device_id))
            .cloned()
            .or_else(|| {
                guard.discovery.sorted_peers().into_iter().find(|peer| {
                    peer.endpoints.iter().any(|ep| ep.address == first_str)
                })
            })
            .filter(|peer| peer.protocol_kind == PeerProtocolKind::NexSend);
        let mut candidates = vec![first];
        for endpoint in peer.iter().flat_map(|peer| &peer.endpoints) {
            if !guard.transport_manager.enabled_transports.contains(&endpoint.kind) {
                continue;
            }
            if let Ok(addr) = endpoint.address.parse::<SocketAddr>() {
                if !candidates.contains(&addr) {
                    candidates.push(addr);
                }
            }
        }
        candidates.truncate(MAX_CANDIDATES);
        candidates
    }

    /// Updates live PairDrop adapter status and emits `PairDropStatusUpdated`.
    pub fn update_pairdrop_status(&self, mut status: PairDropStatusSnapshot) {
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            status.paired_room_count = guard.settings.pairdrop_room_secrets.len();
            guard.pairdrop_status = status.clone();
        }
        let _ = self
            .event_tx
            .send(CoreEvent::PairDropStatusUpdated { status });
    }

    /// Atomically updates live PairDrop status fields under lock and emits `PairDropStatusUpdated`.
    pub fn patch_pairdrop_status(&self, f: impl FnOnce(&mut PairDropStatusSnapshot)) {
        let status = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            f(&mut guard.pairdrop_status);
            guard.pairdrop_status.paired_room_count = guard.settings.pairdrop_room_secrets.len();
            guard.pairdrop_status.clone()
        };
        let _ = self
            .event_tx
            .send(CoreEvent::PairDropStatusUpdated { status });
    }

    /// Adds a persisted PairDrop paired `roomSecret` if valid (`64..=256` ASCII chars).
    pub fn add_pairdrop_room_secret(&self, secret: String) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let trimmed = secret.trim().to_string();
        if (64..=256).contains(&trimmed.len())
            && trimmed.is_ascii()
            && !guard.settings.pairdrop_room_secrets.contains(&trimmed)
        {
            guard.settings.pairdrop_room_secrets.push(trimmed);
            guard.pairdrop_status.paired_room_count = guard.settings.pairdrop_room_secrets.len();
            let _ = self.event_tx.send(CoreEvent::SettingsUpdated {
                settings: guard.settings.clone(),
            });
            let _ = self.event_tx.send(CoreEvent::PairDropStatusUpdated {
                status: guard.pairdrop_status.clone(),
            });
        }
    }

    /// Replaces a rotated PairDrop `roomSecret` when `room-secret-regenerated` arrives.
    pub fn replace_pairdrop_room_secret(&self, old_secret: &str, new_secret: String) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let clean_new = new_secret.trim().to_string();
        if (64..=256).contains(&clean_new.len()) && clean_new.is_ascii() {
            guard.settings.pairdrop_room_secrets.retain(|s| s != old_secret);
            if !guard.settings.pairdrop_room_secrets.contains(&clean_new) {
                guard.settings.pairdrop_room_secrets.push(clean_new);
            }
            guard.pairdrop_status.paired_room_count = guard.settings.pairdrop_room_secrets.len();
            let _ = self.event_tx.send(CoreEvent::SettingsUpdated {
                settings: guard.settings.clone(),
            });
        }
    }

    /// Removes a deleted PairDrop `roomSecret` when unpaired or evicted.
    pub fn remove_pairdrop_room_secret(&self, secret: &str) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let prev = guard.settings.pairdrop_room_secrets.len();
        guard.settings.pairdrop_room_secrets.retain(|s| s != secret);
        if guard.settings.pairdrop_room_secrets.len() != prev {
            guard.pairdrop_status.paired_room_count = guard.settings.pairdrop_room_secrets.len();
            let _ = self.event_tx.send(CoreEvent::SettingsUpdated {
                settings: guard.settings.clone(),
            });
            let _ = self.event_tx.send(CoreEvent::PairDropStatusUpdated {
                status: guard.pairdrop_status.clone(),
            });
        }
    }

    /// Returns the configured LocalSend PIN if enabled.
    pub fn localsend_pin(&self) -> Option<String> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .settings
            .localsend_pin
            .clone()
    }

    /// Verifies that `target_dir` has enough free space for `required_bytes` without holding `inner`.
    pub fn verify_sufficient_storage(
        &self,
        target_dir: &Path,
        required_bytes: u64,
    ) -> CoreResult<()> {
        let dir_str = target_dir.to_string_lossy().to_string();
        let free_bytes = self.hardware.query_available_storage_bytes(&dir_str)?;
        verify_sufficient_storage(required_bytes, free_bytes)
    }

    /// Returns whether `device_id` is currently blocked in the trust store.
    pub fn is_peer_blocked(&self, device_id: &str) -> bool {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .trust_store
            .is_blocked(device_id)
    }

    /// Returns whether `device_id` is already trusted (`Trusted` or `MyDevice`).
    pub fn is_peer_trusted(&self, device_id: &str) -> bool {
        let level = self
            .inner
            .lock()
            .expect("core mutex poisoned")
            .trust_store
            .trust_level(device_id);
        matches!(level, TrustLevel::Trusted | TrustLevel::MyDevice)
    }

    /// Enforces blocked-peer rejection and key pinning against `TrustStore` for an authenticated peer.
    /// Rejects any public key substitution for a known `device_id` and records/updates the peer on success.
    pub fn verify_and_pin_peer_identity(
        &self,
        peer: &DeviceProfile,
        now_unix_ms: u64,
    ) -> CoreResult<TrustLevel> {
        let mut key_mismatch_msg: Option<String> = None;
        let res = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if guard.trust_store.is_blocked(&peer.device_id) {
                Err(CoreError::DeviceBlocked {
                    device_id: peer.device_id.clone(),
                })
            } else if let Some(existing) = guard.trust_store.get(&peer.device_id) {
                if existing.profile.public_key_hex != peer.public_key_hex {
                    key_mismatch_msg = Some(format!(
                        "Security alert: Identity public key mismatch for {} ({}). Connection rejected.",
                        peer.display_name, peer.device_id
                    ));
                    Err(CoreError::AuthenticationFailed)
                } else {
                    guard.trust_store.upsert_peer(peer.clone(), now_unix_ms);
                    Ok(guard.trust_store.trust_level(&peer.device_id))
                }
            } else {
                guard.trust_store.upsert_peer(peer.clone(), now_unix_ms);
                Ok(guard.trust_store.trust_level(&peer.device_id))
            }
        };

        if let Some(msg) = key_mismatch_msg {
            let _ = self.event_tx.send(CoreEvent::ErrorBanner { user_message: msg });
        }
        res
    }

    /// Returns whether pre-transfer SAS confirmation is required on first connection with `device_id`.
    pub fn requires_sas_confirmation_for(&self, device_id: &str) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.settings.require_sas_verification_on_first_connect
            && !matches!(
                guard.trust_store.trust_level(device_id),
                TrustLevel::Trusted | TrustLevel::MyDevice
            )
    }

    /// Emits `SasPairingVerificationRequired` and registers an exclusive session-bound decision slot.
    /// Rejects any concurrent ambiguous SAS handshake for the same `DeviceId` to prevent session-confusion MITM.
    pub fn try_begin_sas_verification(
        &self,
        peer_profile: DeviceProfile,
        sas: SasVerification,
    ) -> CoreResult<String> {
        let mut session_bytes = [0u8; 16];
        rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut session_bytes);
        let session_id = hex::encode(session_bytes);

        let rejected_name = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if let Some(existing) = guard.pending_sas_verifications.get(&peer_profile.device_id) {
                if existing.decision.is_none() {
                    Some(peer_profile.display_name.clone())
                } else {
                    guard.pending_sas_verifications.insert(
                        peer_profile.device_id.clone(),
                        PendingSasVerification {
                            session_id: session_id.clone(),
                            decision: None,
                        },
                    );
                    None
                }
            } else {
                guard.pending_sas_verifications.insert(
                    peer_profile.device_id.clone(),
                    PendingSasVerification {
                        session_id: session_id.clone(),
                        decision: None,
                    },
                );
                None
            }
        };

        if let Some(name) = rejected_name {
            let _ = self.event_tx.send(CoreEvent::ErrorBanner {
                user_message: format!(
                    "Security alert: Rejected concurrent overlapping pairing attempt for {name}."
                ),
            });
            return Err(CoreError::AuthenticationFailed);
        }

        let _ = self
            .event_tx
            .send(CoreEvent::SasPairingVerificationRequired { peer_profile, sas });
        Ok(session_id)
    }

    /// Serializes SAS verification prompts per `DeviceId` across legitimate concurrent transfers
    /// while preserving strict cryptographic key-pinning and per-session SAS transcript isolation.
    pub async fn run_serialized_sas_verification(
        &self,
        peer_profile: DeviceProfile,
        sas: SasVerification,
    ) -> CoreResult<bool> {
        let mut decision_rx = self.decision_tx.subscribe();
        let wait_deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(90);
        let session_id = loop {
            decision_rx.borrow_and_update();
            enum AcquireStep {
                WaitActive,
                AlreadyTrusted,
                Acquired(String),
                RejectedKeyMismatch,
            }
            let step = {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                if guard
                    .pending_sas_verifications
                    .get(&peer_profile.device_id)
                    .is_some_and(|e| e.decision.is_none())
                {
                    AcquireStep::WaitActive
                } else {
                    let rec_trust = guard
                        .trust_store
                        .try_upsert_peer(peer_profile.clone(), 0)
                        .map(|r| r.trust_level);
                    match rec_trust {
                        Err(_) => AcquireStep::RejectedKeyMismatch,
                        Ok(trust_level) => {
                            let needs_sas = guard.settings.require_sas_verification_on_first_connect
                                && trust_level == TrustLevel::Unknown;
                            if !needs_sas {
                                AcquireStep::AlreadyTrusted
                            } else {
                                let mut session_bytes = [0u8; 16];
                                rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut session_bytes);
                                let sid = hex::encode(session_bytes);
                                guard.pending_sas_verifications.insert(
                                    peer_profile.device_id.clone(),
                                    PendingSasVerification {
                                        session_id: sid.clone(),
                                        decision: None,
                                    },
                                );
                                AcquireStep::Acquired(sid)
                            }
                        }
                    }
                }
            };
            match step {
                AcquireStep::RejectedKeyMismatch => return Err(CoreError::AuthenticationFailed),
                AcquireStep::AlreadyTrusted => return Ok(true),
                AcquireStep::Acquired(sid) => {
                    let _ = self.event_tx.send(CoreEvent::SasPairingVerificationRequired {
                        peer_profile: peer_profile.clone(),
                        sas,
                    });
                    break sid;
                }
                AcquireStep::WaitActive => {
                    if tokio::time::timeout_at(wait_deadline, decision_rx.changed())
                        .await
                        .is_err()
                    {
                        return Ok(false);
                    }
                }
            }
        };

        let ok = self
            .wait_for_sas_verification(&peer_profile.device_id, &session_id)
            .await;
        // Wake any queued sibling connection waiting on this peer's SAS turn.
        let next_tick = self.decision_tx.borrow().wrapping_add(1);
        let _ = self.decision_tx.send(next_tick);
        Ok(ok)
    }

    pub(crate) fn try_acquire_sse_slot(
        &self,
        ip: std::net::IpAddr,
        max_total: usize,
        max_per_ip: usize,
    ) -> bool {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        if guard.sse_active_total >= max_total {
            return false;
        }
        let cur_ip = guard.sse_active_by_ip.get(&ip).copied().unwrap_or(0);
        if cur_ip >= max_per_ip {
            return false;
        }
        guard.sse_active_total += 1;
        guard.sse_active_by_ip.insert(ip, cur_ip + 1);
        true
    }

    pub(crate) fn release_sse_slot(&self, ip: std::net::IpAddr) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.sse_active_total = guard.sse_active_total.saturating_sub(1);
        let remove = match guard.sse_active_by_ip.get_mut(&ip) {
            Some(c) => {
                *c = c.saturating_sub(1);
                *c == 0
            }
            None => false,
        };
        if remove {
            guard.sse_active_by_ip.remove(&ip);
        }
    }

    /// Awaits a user `RespondToSasVerification` decision (up to 90s) bound strictly to `session_id`.
    pub async fn wait_for_sas_verification(&self, device_id: &str, session_id: &str) -> bool {
        let mut decision_rx = self.decision_tx.subscribe();
        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(90);
        loop {
            decision_rx.borrow_and_update();
            let outcome = {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                match guard.pending_sas_verifications.get(device_id) {
                    Some(entry) if entry.session_id == session_id => {
                        if let Some(ans) = entry.decision {
                            guard.pending_sas_verifications.remove(device_id);
                            Some(ans)
                        } else {
                            None
                        }
                    }
                    _ => Some(false),
                }
            };
            if let Some(ans) = outcome {
                return ans;
            }
            if tokio::time::timeout_at(deadline, decision_rx.changed())
                .await
                .is_err()
            {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                if guard
                    .pending_sas_verifications
                    .get(device_id)
                    .is_some_and(|e| e.session_id == session_id)
                {
                    guard.pending_sas_verifications.remove(device_id);
                }
                return false;
            }
        }
    }

    /// Emits `LocalSendPinRequired` for an outbound LocalSend transfer receiving HTTP 401 and
    /// awaits the user's `RespondToLocalSendPin` input (up to 120s). Returns `None` if cancelled or timed out.
    pub async fn request_and_wait_for_localsend_pin(
        &self,
        transfer_id: &str,
        peer_device_id: &str,
        peer_display_name: &str,
        invalid_attempt: bool,
    ) -> Option<String> {
        let mut decision_rx = self.decision_tx.subscribe();
        decision_rx.borrow_and_update();

        let prompt = PendingLocalSendPinPrompt {
            transfer_id: transfer_id.to_string(),
            peer_device_id: peer_device_id.to_string(),
            peer_display_name: peer_display_name.to_string(),
            invalid_attempt,
        };

        let attempt_seq = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            guard.next_localsend_pin_seq = guard.next_localsend_pin_seq.wrapping_add(1);
            let seq = guard.next_localsend_pin_seq;
            guard.pending_localsend_pins.insert(
                transfer_id.to_string(),
                PendingLocalSendPinSlot {
                    prompt,
                    attempt_seq: seq,
                    response: None,
                },
            );
            seq
        };

        struct PinSlotDropGuard<'a> {
            core: &'a NexSendCore,
            transfer_id: &'a str,
            attempt_seq: u64,
        }
        impl Drop for PinSlotDropGuard<'_> {
            fn drop(&mut self) {
                let mut guard = self.core.inner.lock().expect("core mutex poisoned");
                if guard
                    .pending_localsend_pins
                    .get(self.transfer_id)
                    .is_some_and(|s| s.attempt_seq == self.attempt_seq)
                {
                    guard.pending_localsend_pins.remove(self.transfer_id);
                }
            }
        }
        let _cleanup = PinSlotDropGuard {
            core: self,
            transfer_id,
            attempt_seq,
        };

        let _ = self.event_tx.send(CoreEvent::LocalSendPinRequired {
            transfer_id: transfer_id.to_string(),
            peer_device_id: peer_device_id.to_string(),
            peer_display_name: peer_display_name.to_string(),
            invalid_attempt,
        });

        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(120);
        loop {
            if self.is_transfer_stopped(transfer_id) {
                return None;
            }
            let resolved = {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                match guard.pending_localsend_pins.get(transfer_id) {
                    Some(slot) if slot.attempt_seq == attempt_seq => {
                        if let Some(ref ans) = slot.response {
                            let out = ans.clone();
                            guard.pending_localsend_pins.remove(transfer_id);
                            Some(out)
                        } else {
                            None
                        }
                    }
                    _ => Some(None),
                }
            };
            if let Some(ans) = resolved {
                return ans;
            }
            if tokio::time::timeout_at(deadline, decision_rx.changed())
                .await
                .is_err()
            {
                return None;
            }
            decision_rx.borrow_and_update();
        }
    }

    /// Handles an incoming transfer offer from a remote peer:
    /// 1. Rejects blocked peers and enforces rate limits.
    /// 2. Sanitizes every relative path.
    /// 3. Checks available disk space via the `PlatformHardwareAdapter`.
    /// 4. Auto-accepts if the peer is trusted/`MyDevice` and under the size limit; otherwise emits `IncomingTransferRequest`.
    #[allow(clippy::too_many_arguments)]
    pub fn handle_incoming_transfer_offer(
        &self,
        transfer_id: impl Into<String>,
        sender: DeviceProfile,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        session_nonce: &[u8],
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.handle_incoming_transfer_offer_with_chunk_size(
            transfer_id,
            sender,
            items,
            text_preview,
            transport,
            transport.recommended_chunk_bytes(),
            session_nonce,
            now_unix_ms,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn handle_incoming_transfer_offer_with_chunk_size(
        &self,
        transfer_id: impl Into<String>,
        sender: DeviceProfile,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        chunk_size_bytes: u32,
        session_nonce: &[u8],
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.handle_incoming_transfer_offer_with_options(
            transfer_id,
            sender,
            items,
            text_preview,
            transport,
            chunk_size_bytes,
            session_nonce,
            true,
            None,
            now_unix_ms,
        )
    }

    #[allow(clippy::too_many_arguments)]
    pub fn handle_incoming_transfer_offer_with_options(
        &self,
        transfer_id: impl Into<String>,
        sender: DeviceProfile,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        chunk_size_bytes: u32,
        session_nonce: &[u8],
        verify_storage: bool,
        override_save_dir: Option<&Path>,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.handle_incoming_transfer_offer_checked(
            transfer_id,
            sender,
            SenderIdentityProof::Verified,
            items,
            text_preview,
            transport,
            chunk_size_bytes,
            session_nonce,
            verify_storage,
            override_save_dir,
            now_unix_ms,
        )
    }

    /// Registers an incoming offer, stating whether anything proved who the sender is.
    ///
    /// The compatibility protocols let a sender name itself. With
    /// [`SenderIdentityProof::Unverified`] that name still labels the transfer and is still
    /// checked against the block list, but it earns nothing from a trust record or favorite
    /// that carries the same identifier, and it cannot rewrite that record.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn handle_incoming_transfer_offer_checked(
        &self,
        transfer_id: impl Into<String>,
        sender: DeviceProfile,
        sender_proof: SenderIdentityProof,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        chunk_size_bytes: u32,
        session_nonce: &[u8],
        verify_storage: bool,
        override_save_dir: Option<&Path>,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.register_incoming_offer(
            transfer_id.into(),
            sender,
            sender_proof,
            items,
            text_preview,
            transport,
            chunk_size_bytes,
            session_nonce,
            None,
            verify_storage,
            override_save_dir,
            now_unix_ms,
        )
    }

    /// Registers an incoming offer of a protocol that has its own code for the user to compare.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn handle_incoming_transfer_offer_with_code(
        &self,
        transfer_id: &str,
        sender: DeviceProfile,
        sender_proof: SenderIdentityProof,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        chunk_size_bytes: u32,
        code: Option<SasVerification>,
        override_save_dir: Option<&Path>,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.register_incoming_offer(
            transfer_id.to_string(),
            sender,
            sender_proof,
            items,
            text_preview,
            transport,
            chunk_size_bytes,
            b"",
            code,
            false,
            override_save_dir,
            now_unix_ms,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn register_incoming_offer(
        &self,
        transfer_id: String,
        sender: DeviceProfile,
        sender_proof: SenderIdentityProof,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
        transport: TransportKind,
        chunk_size_bytes: u32,
        session_nonce: &[u8],
        code: Option<SasVerification>,
        verify_storage: bool,
        override_save_dir: Option<&Path>,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        let sender_is_verified = sender_proof == SenderIdentityProof::Verified;
        let mut total_bytes = 0u64;
        let mut sanitized_items = Vec::with_capacity(items.len());
        for mut item in items {
            let clean_rel = sanitize_relative_path(&item.relative_path)?;
            item.is_executable_warning |= is_executable_or_risky(&clean_rel);
            item.relative_path = clean_rel;
            total_bytes = total_bytes.saturating_add(item.size_bytes);
            sanitized_items.push(item);
        }
        let items = sanitized_items;

        let download_dir = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if guard.trust_store.is_blocked(&sender.device_id) {
                return Err(CoreError::DeviceBlocked {
                    device_id: sender.device_id,
                });
            }
            guard
                .rate_limiter
                .check_and_record(&sender.device_id, now_unix_ms)?;
            override_save_dir
                .map(|p| p.to_string_lossy().to_string())
                .unwrap_or_else(|| guard.settings.save_rules.default_download_dir.clone())
        };

        if verify_storage {
            let free_bytes = self.hardware.query_available_storage_bytes(&download_dir)?;
            verify_sufficient_storage(total_bytes, free_bytes)?;
        }

        let mut key_mismatch_alert: Option<String> = None;
        let result = (|| {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if guard.trust_store.is_blocked(&sender.device_id) {
                return Err(CoreError::DeviceBlocked {
                    device_id: sender.device_id.clone(),
                });
            }
            if let Some(existing) = guard.trust_store.get(&sender.device_id) {
                if existing.profile.public_key_hex != sender.public_key_hex {
                    key_mismatch_alert = Some(format!(
                        "Security alert: Identity public key mismatch for {} ({}). Transfer rejected.",
                        sender.display_name, sender.device_id
                    ));
                    return Err(CoreError::AuthenticationFailed);
                }
            }

            if sender_is_verified {
                guard.trust_store.upsert_peer(sender.clone(), now_unix_ms);
                return Ok(guard.trust_store.trust_level(&sender.device_id));
            }
            if guard.trust_store.get(&sender.device_id).is_none() {
                guard.trust_store.upsert_peer(sender.clone(), now_unix_ms);
            }
            Ok(TrustLevel::Unknown)
        })();
        if let Some(msg) = key_mismatch_alert {
            let _ = self.event_tx.send(CoreEvent::ErrorBanner { user_message: msg });
        }
        let trust_level = result?;

        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let max_auto_bytes = guard
            .settings
            .auto_accept_max_size_mb
            .saturating_mul(1024 * 1024);

        let is_favorite_peer = sender_is_verified
            && guard
                .trust_store
                .get(&sender.device_id)
                .is_some_and(|r| r.is_favorite);
        let should_auto_accept = match guard.settings.quick_save_mode {
            QuickSaveMode::Off => false,
            QuickSaveMode::Favorites => match trust_level {
                TrustLevel::Blocked => false,
                TrustLevel::MyDevice => guard.settings.auto_accept_my_devices,
                TrustLevel::Trusted => {
                    guard.settings.auto_accept_trusted_devices && total_bytes <= max_auto_bytes
                }
                TrustLevel::Unknown => is_favorite_peer && total_bytes <= max_auto_bytes,
            },
            QuickSaveMode::On => total_bytes <= max_auto_bytes,
        };

        let tid = transfer_id;
        // The transfer id is chosen by the sender. Replacing a live session under the same id
        // would let a second offer ride on the consent given to the first, or overwrite one of
        // our own outgoing transfers.
        let collides_with_live_session = guard.transfers.get(&tid).is_some_and(|existing| {
            !matches!(
                existing.status,
                TransferStatus::Completed
                    | TransferStatus::Declined
                    | TransferStatus::Cancelled
                    | TransferStatus::Failed { .. }
            )
        });
        if collides_with_live_session {
            return Err(CoreError::InvalidConfiguration {
                reason: "A transfer with this identifier is already in progress.".to_string(),
            });
        }
        let mut session = TransferSession::new_with_chunk_size(
            &tid,
            &sender.device_id,
            &sender.display_name,
            TransferDirection::Receiving,
            transport,
            items.clone(),
            chunk_size_bytes,
        );

        let mut events = Vec::new();
        if should_auto_accept {
            session.status = TransferStatus::InProgress;
            let snap = session.snapshot(now_unix_ms);
            guard.transfers.insert(tid, session);
            events.push(CoreEvent::TransferProgressUpdated { progress: snap });
        } else {
            let sas = if code.is_some() {
                code
            } else if !session_nonce.is_empty()
                && guard.settings.require_sas_verification_on_first_connect
                && trust_level == TrustLevel::Unknown
            {
                Some(derive_sas_verification(
                    &guard.identity.profile.public_key_hex,
                    &sender.public_key_hex,
                    session_nonce,
                ))
            } else {
                None
            };
            guard.transfers.insert(tid.clone(), session);
            events.push(CoreEvent::IncomingTransferRequest {
                transfer_id: tid,
                sender,
                items,
                total_bytes,
                text_preview,
                sas,
            });
        }

        for ev in &events {
            let _ = self.event_tx.send(ev.clone());
        }
        Ok(events)
    }

    /// Restores pre-verified chunk indices from a `ResumeJournal` into an active transfer session.
    pub fn restore_verified_chunks(
        &self,
        transfer_id: &str,
        bitmap: &BTreeMap<String, Vec<u32>>,
    ) -> CoreResult<()> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
            CoreError::TransferNotFound {
                transfer_id: transfer_id.to_string(),
            }
        })?;
        session.restore_verified_chunks(bitmap);
        // Everything may have arrived in an earlier attempt. The files are still to be checked and
        // saved, and that can fail.
        if session.status == TransferStatus::Completed {
            session.status = TransferStatus::VerifyingIntegrity;
        }
        Ok(())
    }

    /// Ingests and verifies a chunk for an active transfer session, emitting progress and
    /// `TransferCompleted` once all chunks pass BLAKE3 verification.
    pub fn ingest_transfer_chunk(
        &self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        chunk_bytes: &[u8],
        expected_blake3_hex: &str,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.ingest_transfer_chunk_internal(
            transfer_id,
            file_id,
            chunk_index,
            chunk_bytes,
            expected_blake3_hex,
            now_unix_ms,
            true,
        )
    }

    /// Ingests and verifies a chunk while deferring `TransferCompleted` until full-file BLAKE3 root
    /// verification and atomic rename succeed in `finalize_received_transfer`.
    pub fn ingest_transfer_chunk_progress(
        &self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        chunk_bytes: &[u8],
        expected_blake3_hex: &str,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        self.ingest_transfer_chunk_internal(
            transfer_id,
            file_id,
            chunk_index,
            chunk_bytes,
            expected_blake3_hex,
            now_unix_ms,
            false,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn ingest_transfer_chunk_internal(
        &self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        chunk_bytes: &[u8],
        expected_blake3_hex: &str,
        now_unix_ms: u64,
        finalize_history_on_last: bool,
    ) -> CoreResult<Vec<CoreEvent>> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let privacy_no_history = guard.settings.privacy_no_history_mode;

        let (snap, completed_entry) = {
            let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
                CoreError::TransferNotFound {
                    transfer_id: transfer_id.to_string(),
                }
            })?;

            session.verify_and_mark_chunk(file_id, chunk_index, chunk_bytes, expected_blake3_hex)?;
            if !finalize_history_on_last && session.status == TransferStatus::Completed {
                session.status = TransferStatus::VerifyingIntegrity;
            }
            let snap = session.snapshot(now_unix_ms);

            let entry = if finalize_history_on_last && session.status == TransferStatus::Completed {
                Some(build_history_entry(session, None, now_unix_ms))
            } else {
                None
            };
            (snap, entry)
        };

        let mut events = vec![CoreEvent::TransferProgressUpdated { progress: snap }];
        if let Some(entry) = completed_entry {
            guard.history.record(entry.clone(), privacy_no_history);
            events.push(CoreEvent::TransferCompleted {
                transfer_id: transfer_id.to_string(),
                history_entry: entry,
            });
            let promoted = guard
                .queue_scheduler
                .finish_job(transfer_id, TransferStatus::Completed);
            promote_queued_sessions(&mut guard, &promoted, now_unix_ms, &mut events);
        }

        for ev in &events {
            let _ = self.event_tx.send(ev.clone());
        }
        Ok(events)
    }

    /// Finalizes a received network transfer after full-file BLAKE3 verification and atomic rename
    /// succeed, storing actual resolved disk `saved_paths` in history and emitting `TransferCompleted`.
    pub fn finalize_received_transfer(
        &self,
        transfer_id: &str,
        saved_paths: Vec<String>,
        now_unix_ms: u64,
    ) {
        let mut extra_events = Vec::new();
        let (snap, entry) = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let privacy_no_history = guard.settings.privacy_no_history_mode;
            let entry_opt = {
                let Some(session) = guard.transfers.get_mut(transfer_id) else {
                    return;
                };
                session.status = TransferStatus::Completed;
                let snap = session.snapshot(now_unix_ms);
                let entry = build_history_entry(session, Some(saved_paths), now_unix_ms);
                (snap, entry)
            };
            guard.history.record(entry_opt.1.clone(), privacy_no_history);
            let promoted = guard
                .queue_scheduler
                .finish_job(transfer_id, TransferStatus::Completed);
            promote_queued_sessions(&mut guard, &promoted, now_unix_ms, &mut extra_events);
            entry_opt
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
        let _ = self.event_tx.send(CoreEvent::TransferCompleted {
            transfer_id: transfer_id.to_string(),
            history_entry: entry,
        });
        for ev in extra_events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Subscribes to live network/server reconfiguration notifications for `NexSendRuntime`.
    pub fn subscribe_reconfig(&self) -> watch::Receiver<u64> {
        self.reconfig_tx.subscribe()
    }

    /// Returns whether LAN / Hotspot / Wi-Fi Direct UDP discovery is currently enabled in `AppSettings`.
    pub fn is_lan_discovery_enabled(&self) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.settings.enable_lan_wifi
            || guard.settings.enable_wifi_direct
            || (guard.settings.enable_hotspot && guard.active_hotspot.is_some())
    }

    /// Returns whether the background discovery & transfer listeners should currently run.
    pub fn is_server_running(&self) -> bool {
        self.inner.lock().expect("core mutex poisoned").server_running
    }

    /// Returns whether the Browser Share HTTP listener should currently be bound and serving
    /// (`Running` serves the portal; `Paused` keeps the listener bound and serves `503 Temporarily Paused`).
    pub fn desired_browser_share_running(&self) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.server_running
            && matches!(
                guard.browser_share.status,
                BrowserShareStatus::Running | BrowserShareStatus::Paused
            )
    }

    /// Synchronizes Browser Share core state with actual OS TCP listener bind/shutdown results.
    pub fn sync_browser_share_listener_state(
        &self,
        running: bool,
        bound_port: Option<u16>,
        error_msg: Option<String>,
        now_unix_ms: u64,
    ) {
        let mut events = Vec::new();
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let target_status = if running {
                if guard.browser_share.status == BrowserShareStatus::Paused {
                    BrowserShareStatus::Paused
                } else {
                    BrowserShareStatus::Running
                }
            } else {
                BrowserShareStatus::Stopped
            };
            let mut port_changed = false;
            if let Some(port) = bound_port {
                if guard.settings.browser_share_port != port || guard.browser_share.port != port {
                    guard.settings.browser_share_port = port;
                    let current_ip = guard
                        .local_ips
                        .first()
                        .cloned()
                        .unwrap_or_else(|| guard.browser_share.local_ip.clone());
                    guard.browser_share.update_network_address(current_ip, Some(port));
                    port_changed = true;
                }
            }
            let status_changed = guard.browser_share.status != target_status;
            if status_changed {
                guard.browser_share.set_status(target_status);
            }
            if port_changed {
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }
            if port_changed || status_changed {
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
            }
            if let Some(msg) = error_msg {
                events.push(CoreEvent::ErrorBanner { user_message: msg });
            }
        }
        for ev in events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Returns the active Group Room code if this device is currently in a room.
    pub fn active_room_code(&self) -> Option<String> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .active_room
            .as_ref()
            .map(|r| r.room_code.clone())
    }

    /// Returns this device's 6-character short access code used for pairing and browser access.
    pub fn local_short_access_code(&self) -> String {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .browser_share
            .short_access_code
            .clone()
    }

    /// Synchronizes a nearby peer advertising `room_code` into our local active room if matching.
    pub fn sync_discovered_room_member(&self, room_code: &str, profile: DeviceProfile) {
        self.sync_peer_room_state(Some(room_code), profile);
    }

    /// Joins or removes a discovered peer in the local active Group Room based on their advertised room code.
    pub fn sync_peer_room_state(&self, peer_room_code: Option<&str>, profile: DeviceProfile) {
        let maybe_sync_task = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let local_id = guard.identity.profile.device_id.clone();
            if profile.device_id == local_id {
                return;
            }
            let CoreInner {
                ref mut active_room,
                ref discovery,
                ref transport_manager,
                ..
            } = *guard;
            let mut task = None;
            if let Some(room) = active_room.as_mut() {
                match peer_room_code {
                    Some(code) if room.room_code.eq_ignore_ascii_case(code) => {
                        let is_new = !room.members.contains_key(&profile.device_id);
                        if is_new && room.members.len() < 32 {
                            let peer_id = profile.device_id.clone();
                            room.join_member(profile);
                            if !room.dropped_items.is_empty() {
                                if let Some(peer) = discovery.get_peer(&peer_id) {
                                    if let Ok((_, target_addr)) =
                                        resolve_peer_socket_addr(peer, transport_manager)
                                    {
                                        task = Some(RuntimeOutboundTask::SyncRoomManifest {
                                            target_addr,
                                            room_code: room.room_code.clone(),
                                            dropped_items: room.dropped_items.clone(),
                                        });
                                    }
                                }
                            }
                        }
                    }
                    _ => {
                        room.leave_member(&profile.device_id);
                    }
                }
            }
            task
        };
        if let Some(task) = maybe_sync_task {
            let _ = self.outbound_tx.send(task);
        }
    }

    /// Registers a manual connection ticket (for QR scan or 6-character code entry).
    pub fn register_manual_ticket(&self, ticket: crate::discovery::ManualConnectTicket) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.discovery.register_manual_ticket(ticket, wall_clock_ms());
    }

    /// Emits `IncomingTextReceived` to subscribed UI shells and records it in history.
    pub fn notify_incoming_text_received(
        &self,
        sender_name: String,
        text_content: String,
        saved_path: Option<String>,
        now_unix_ms: u64,
    ) {
        let _ = self.event_tx.send(CoreEvent::IncomingTextReceived {
            sender_name,
            text_content,
            saved_path,
            received_unix_ms: now_unix_ms,
        });
    }

    /// Returns whether the active Browser Share link or one-time item has expired.
    pub fn is_browser_share_expired(&self, item_id: Option<&str>, now_unix_ms: u64) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.is_expired(item_id, now_unix_ms)
    }

    /// Returns whether Browser Share may move bytes right now: the server is on and the
    /// portal is `Running` (neither paused nor stopped).
    pub(crate) fn is_browser_share_serving(&self) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.server_running && guard.browser_share.status == BrowserShareStatus::Running
    }

    /// Returns whether a time-bound Browser Share link (`1h`, `24h`, `7d`) has run out.
    /// Unlike `is_browser_share_expired` this ignores one-time download limits, which are
    /// reached as soon as the permitted download starts streaming.
    pub(crate) fn is_browser_share_link_timed_out(&self, now_unix_ms: u64) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .browser_share
            .expires_at_unix_ms()
            .is_some_and(|expires_at| now_unix_ms > expires_at)
    }

    /// Atomically verifies non-expiry and reserves one-time download slots before streaming bytes.
    pub fn try_reserve_browser_download(
        &self,
        item_id: Option<&str>,
        now_unix_ms: u64,
    ) -> Result<Vec<String>, &'static str> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.try_reserve_download(item_id, now_unix_ms)
    }

    /// Atomically verifies non-expiry and reserves `"one-time"` download slots while honoring
    /// short-lived per-visitor `Range`-probe leases for matching `nexsend_sid` cookie sessions.
    pub fn try_reserve_browser_download_for_session(
        &self,
        item_id: Option<&str>,
        session_id: Option<&str>,
        is_range_request: bool,
        now_unix_ms: u64,
    ) -> Result<Vec<String>, &'static str> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.try_reserve_download_with_session(
            item_id,
            session_id,
            is_range_request,
            now_unix_ms,
        )
    }

    /// Releases reserved one-time download slots if preparation failed before streaming headers.
    pub fn release_browser_download_reservation(&self, reserved_ids: &[String]) {
        if reserved_ids.is_empty() {
            return;
        }
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.release_download_reservation(reserved_ids);
    }

    /// Sends an event that changes nothing in the core state.
    pub(crate) fn emit_event(&self, event: CoreEvent) {
        let _ = self.event_tx.send(event);
    }

    /// Broadcasts `BrowserShareUpdated` using the current timestamp.
    pub fn notify_browser_share_updated(&self, now_unix_ms: u64) {
        let snap = {
            let guard = self.inner.lock().expect("core mutex poisoned");
            browser_share_snapshot_with_smart_qr(&guard, now_unix_ms)
        };
        let _ = self
            .event_tx
            .send(CoreEvent::BrowserShareUpdated { snapshot: snap });
    }

    /// Records a completed browser download for one-time expiry enforcement.
    pub fn record_browser_item_downloaded(&self, item_id: &str) {
        let now_ms = wall_clock_ms();
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            guard.browser_share.record_item_downloaded(item_id);
            browser_share_snapshot_with_smart_qr(&guard, now_ms)
        };
        let _ = self
            .event_tx
            .send(CoreEvent::BrowserShareUpdated { snapshot: snap });
    }

    /// Resolves the target directory for an incoming file using `SaveLocationRules` anchored at `base_dir`.
    pub fn resolve_save_dir(&self, base_dir: &Path, mime_type: &str, sender_name: &str) -> PathBuf {
        let mut rules = self
            .inner
            .lock()
            .expect("core mutex poisoned")
            .settings
            .save_rules
            .clone();
        rules.default_download_dir = base_dir.to_string_lossy().to_string();
        rules.resolve_target_dir(mime_type, sender_name)
    }

    /// Checks browser upload approval policy; returns `Ok(req)` with `approved == Some(true)` if immediately allowed,
    /// or `approved == None` while emitting `BrowserUploadApprovalRequested` for interactive consent.
    pub fn check_or_request_browser_upload(
        &self,
        request_id: &str,
        visitor_label: &str,
        session_id: &str,
        file_name: &str,
        total_bytes: u64,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserUploadRequest> {
        self.check_or_request_browser_upload_batch(
            request_id,
            visitor_label,
            session_id,
            vec![file_name.to_string()],
            total_bytes,
            now_unix_ms,
        )
    }

    /// Submits a multi-file batch browser upload pre-flight request so the host only approves ONCE per batch.
    pub fn check_or_request_browser_upload_batch(
        &self,
        request_id: &str,
        visitor_label: &str,
        session_id: &str,
        file_names: Vec<String>,
        total_bytes: u64,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserUploadRequest> {
        let (req, snap) = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let req = guard.browser_share.submit_prepared_batch_upload(
                request_id,
                visitor_label,
                session_id,
                file_names,
                total_bytes,
                now_unix_ms,
            )?;
            let snap = browser_share_snapshot_with_smart_qr(&guard, now_unix_ms);
            (req, snap)
        };
        if req.approved.is_none() {
            let _ = self.event_tx.send(CoreEvent::BrowserUploadApprovalRequested {
                request: req.clone(),
            });
            let _ = self
                .event_tx
                .send(CoreEvent::BrowserShareUpdated { snapshot: snap });
        }
        Ok(req)
    }

    /// Checks or creates a first-time browser visitor portal access request.
    /// Emits `BrowserVisitorApprovalRequested` once when interactive host approval is needed.
    pub fn check_or_request_browser_visitor_access(
        &self,
        request_id: &str,
        visitor_label: &str,
        session_id: &str,
        now_unix_ms: u64,
    ) -> CoreResult<crate::web_share::BrowserVisitorRequest> {
        let (req, should_emit, snap) = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let (req, should_emit) = guard.browser_share.check_or_request_visitor_access(
                request_id,
                visitor_label,
                session_id,
            )?;
            let snap = browser_share_snapshot_with_smart_qr(&guard, now_unix_ms);
            (req, should_emit, snap)
        };
        if should_emit {
            let _ = self.event_tx.send(CoreEvent::BrowserVisitorApprovalRequested {
                request: req.clone(),
            });
            let _ = self
                .event_tx
                .send(CoreEvent::BrowserShareUpdated { snapshot: snap });
        }
        Ok(req)
    }

    /// Returns whether a visitor `session_id` currently holds host approval to use Browser Share.
    pub fn browser_visitor_access_decision(&self, session_id: &str) -> Option<bool> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.visitor_access_decision(session_id)
    }

    /// Waits for a user's `RespondToBrowserUpload` decision (`true` = approved, `false` = declined/timeout).
    pub async fn wait_for_browser_upload_decision(&self, request_id: &str) -> bool {
        let mut decision_rx = self.decision_tx.subscribe();
        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(90);
        loop {
            decision_rx.borrow_and_update();
            let decision = {
                let guard = self.inner.lock().expect("core mutex poisoned");
                guard
                    .browser_share
                    .snapshot()
                    .pending_uploads
                    .into_iter()
                    .find(|u| u.request_id == request_id)
                    .and_then(|u| u.approved)
            };
            if let Some(approved) = decision {
                return approved;
            }
            if tokio::time::timeout_at(deadline, decision_rx.changed())
                .await
                .is_err()
            {
                return false;
            }
        }
    }

    /// Registers an outgoing transfer in `TransferStatus::Queued` before scanning/connecting
    /// so async frontends (Android FFI / UI) receive a canonical `transfer_id` immediately for cancel/pause.
    pub fn register_queued_outgoing_transfer(
        &self,
        transfer_id: &str,
        peer_device_id: &str,
        peer_display_name: &str,
        transport: TransportKind,
        items: Vec<TransferItemManifest>,
        now_unix_ms: u64,
    ) {
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let mut session = TransferSession::new(
                transfer_id,
                peer_device_id,
                peer_display_name,
                TransferDirection::Sending,
                transport,
                items,
            );
            session.status = TransferStatus::Queued;
            let snap = session.snapshot(now_unix_ms);
            guard.transfers.insert(transfer_id.to_string(), session);
            snap
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
    }

    /// Returns `true` if `transfer_id` was cancelled, declined, or already failed.
    pub fn is_transfer_stopped(&self, transfer_id: &str) -> bool {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .transfers
            .get(transfer_id)
            .map(|s| {
                matches!(
                    s.status,
                    TransferStatus::Cancelled
                        | TransferStatus::Declined
                        | TransferStatus::Failed { .. }
                )
            })
            .unwrap_or(false)
    }

    /// Registers an outgoing network `TransferSession` in `InProgress` state so pause/cancel/progress work live.
    pub fn register_outgoing_transfer(
        &self,
        transfer_id: &str,
        peer: &DeviceProfile,
        transport: TransportKind,
        items: Vec<TransferItemManifest>,
        now_unix_ms: u64,
    ) {
        self.register_outgoing_transfer_with_chunk_size(
            transfer_id,
            peer,
            transport,
            items,
            transport.recommended_chunk_bytes(),
            now_unix_ms,
        );
    }

    /// Registers an outgoing network `TransferSession` using the exact negotiated wire `chunk_size_bytes`.
    pub fn register_outgoing_transfer_with_chunk_size(
        &self,
        transfer_id: &str,
        peer: &DeviceProfile,
        transport: TransportKind,
        items: Vec<TransferItemManifest>,
        chunk_size_bytes: u32,
        now_unix_ms: u64,
    ) {
        let snap_opt = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let (prev_paused, prev_paused_files) = guard
                .transfers
                .get(transfer_id)
                .map(|s| (s.status == TransferStatus::Paused, s.paused_files.clone()))
                .unwrap_or((false, std::collections::BTreeSet::new()));
            let prev_stopped = guard
                .transfers
                .get(transfer_id)
                .map(|s| {
                    matches!(
                        s.status,
                        TransferStatus::Cancelled
                            | TransferStatus::Declined
                            | TransferStatus::Failed { .. }
                    )
                })
                .unwrap_or(false);
            if prev_stopped {
                None
            } else {
                let mut session = TransferSession::new_with_chunk_size(
                    transfer_id,
                    &peer.device_id,
                    &peer.display_name,
                    TransferDirection::Sending,
                    transport,
                    items,
                    chunk_size_bytes,
                );
                session.paused_files = prev_paused_files;
                session.status = if prev_paused {
                    TransferStatus::Paused
                } else {
                    TransferStatus::InProgress
                };
                let snap = session.snapshot(now_unix_ms);
                guard.transfers.insert(transfer_id.to_string(), session);
                Some(snap)
            }
        };
        if let Some(snap) = snap_opt {
            let _ = self
                .event_tx
                .send(CoreEvent::TransferProgressUpdated { progress: snap });
        }
    }

    /// Checks that the peer authenticated on an outgoing connection is the device the user
    /// chose for `transfer_id`.
    ///
    /// The address a send connects to comes from discovery (the source address of a beacon), so
    /// whoever currently answers there is not necessarily the selected device. Without this
    /// check any other identity reachable at that address would receive the files, subject only
    /// to its own trust state. Transfers that were not queued for a known device identity
    /// (direct address sends, `PENDING-` manual placeholders) are not bound.
    pub fn verify_outgoing_peer_identity(
        &self,
        transfer_id: &str,
        authenticated_peer: &DeviceProfile,
    ) -> CoreResult<()> {
        let expected_device_id = {
            let guard = self.inner.lock().expect("core mutex poisoned");
            guard
                .transfers
                .get(transfer_id)
                .filter(|session| session.direction == TransferDirection::Sending)
                .map(|session| session.peer_device_id.clone())
        };
        let Some(expected_device_id) = expected_device_id else {
            return Ok(());
        };
        let is_native_device_id = expected_device_id.len() == 16
            && expected_device_id.bytes().all(|b| b.is_ascii_hexdigit());
        if !is_native_device_id || expected_device_id == authenticated_peer.device_id {
            return Ok(());
        }
        Err(CoreError::ActionUnavailable {
            message: format!(
                "The device at this address identified itself as '{}', not the device you selected. Nothing was sent.",
                authenticated_peer.display_name
            ),
        })
    }

    /// Updates progress for an acknowledged outgoing chunk on the sender side.
    pub fn mark_outgoing_chunk_acked(
        &self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        _chunk_bytes_len: u64,
        now_unix_ms: u64,
    ) -> CoreResult<()> {
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
                CoreError::TransferNotFound {
                    transfer_id: transfer_id.to_string(),
                }
            })?;
            session.verified_chunks.entry(file_id.to_string()).or_default().insert(chunk_index);
            // Every chunk being acknowledged is not success yet: the receiver still has to verify
            // the whole files and may report a failure. `complete_outgoing_transfer*` is the only
            // place that marks an outgoing transfer `Completed`, so a later `fail_transfer` is
            // not swallowed, and a cancelled or failed session is never revived here. A pause
            // has nothing left to hold back once every chunk is delivered, so it ends here too;
            // otherwise a later resume would send a control frame to a receiver that may already
            // have finished and closed the connection.
            if matches!(
                session.status,
                TransferStatus::InProgress | TransferStatus::Paused
            ) && session.is_all_chunks_verified()
            {
                session.status = TransferStatus::VerifyingIntegrity;
            }
            session.snapshot(now_unix_ms)
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
        Ok(())
    }

    /// Takes files out of the send queue once they were delivered. What the user published on the
    /// Browser Sharing page stays there; `CoreCommand::RemoveStagedItem` removes from both.
    pub fn unstage_sent_items(&self, file_ids: &[String]) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .staged_send_items
            .retain(|item| !file_ids.contains(&item.file_id));
    }

    /// Marks an outgoing transfer complete, records sender history, and emits `TransferCompleted`.
    pub fn complete_outgoing_transfer(&self, transfer_id: &str, now_unix_ms: u64) {
        self.complete_outgoing_transfer_with_paths(transfer_id, None, now_unix_ms);
    }

    /// Marks an outgoing transfer complete, optionally recording actual source disk paths in history.
    pub fn complete_outgoing_transfer_with_paths(
        &self,
        transfer_id: &str,
        saved_paths: Option<Vec<String>>,
        now_unix_ms: u64,
    ) {
        let mut extra_events = Vec::new();
        let (snap, entry) = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let privacy_no_history = guard.settings.privacy_no_history_mode;
            let entry_opt = {
                let Some(session) = guard.transfers.get_mut(transfer_id) else {
                    return;
                };
                session.status = TransferStatus::Completed;
                let snap = session.snapshot(now_unix_ms);
                let entry = build_history_entry(session, saved_paths, now_unix_ms);
                (snap, entry)
            };
            guard.history.record(entry_opt.1.clone(), privacy_no_history);
            let promoted = guard
                .queue_scheduler
                .finish_job(transfer_id, TransferStatus::Completed);
            promote_queued_sessions(&mut guard, &promoted, now_unix_ms, &mut extra_events);
            entry_opt
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
        let _ = self.event_tx.send(CoreEvent::TransferCompleted {
            transfer_id: transfer_id.to_string(),
            history_entry: entry,
        });
        for ev in extra_events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Marks a transfer as failed/cancelled, records it in `HistoryStore` (when `!privacy_no_history_mode`),
    /// and emits `TransferFailed`.
    pub fn fail_transfer(&self, transfer_id: &str, user_message: impl Into<String>) {
        let msg = user_message.into();
        let now_ms = wall_clock_ms();
        let mut extra_events = Vec::new();
        let mut emit_failed_event = true;
        let mut failed_snap_event: Option<CoreEvent> = None;
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            guard.pending_localsend_pins.remove(transfer_id);
            let privacy_no_history = guard.settings.privacy_no_history_mode;
            let failed_status = TransferStatus::Failed {
                user_reason: msg.clone(),
            };
            let mut maybe_hist_entry: Option<HistoryEntry> = None;
            if let Some(session) = guard.transfers.get_mut(transfer_id) {
                if matches!(
                    session.status,
                    TransferStatus::Declined
                        | TransferStatus::Cancelled
                        | TransferStatus::Completed
                        | TransferStatus::Failed { .. }
                ) {
                    emit_failed_event = false;
                } else {
                    session.status = failed_status.clone();
                    maybe_hist_entry = Some(build_history_entry_with_status(
                        session,
                        failed_status.clone(),
                        Some(Vec::new()),
                        now_ms,
                    ));
                    failed_snap_event = Some(CoreEvent::TransferProgressUpdated {
                        progress: session.snapshot(now_ms),
                    });
                }
            }
            if let Some(entry) = maybe_hist_entry {
                if !privacy_no_history && !guard.history.contains_transfer(transfer_id) {
                    guard.history.record(entry, false);
                }
            }
            let promoted = guard.queue_scheduler.finish_job(transfer_id, failed_status);
            promote_queued_sessions(&mut guard, &promoted, now_ms, &mut extra_events);
        }
        self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
        if let Some(ev) = failed_snap_event {
            let _ = self.event_tx.send(ev);
        }
        if emit_failed_event {
            let _ = self.event_tx.send(CoreEvent::TransferFailed {
                transfer_id: transfer_id.to_string(),
                user_message: msg,
            });
        }
        for ev in extra_events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Returns the currently configured upload bandwidth ceiling in bytes/sec (`0` = unlimited).
    pub fn max_upload_bytes_per_sec(&self) -> u64 {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .settings
            .max_upload_bytes_per_sec
    }

    /// Returns the currently configured download bandwidth ceiling in bytes/sec (`0` = unlimited).
    pub fn max_download_bytes_per_sec(&self) -> u64 {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .settings
            .max_download_bytes_per_sec
    }

    /// Returns `(override_save_dir, accepted_file_ids)` chosen via `RespondToIncomingTransferWithOptions`.
    pub fn incoming_transfer_consent_options(
        &self,
        transfer_id: &str,
    ) -> (Option<PathBuf>, Option<Vec<String>>) {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .transfers
            .get(transfer_id)
            .map(|s| {
                (
                    s.override_save_dir.as_deref().map(PathBuf::from),
                    s.accepted_file_ids.clone(),
                )
            })
            .unwrap_or((None, None))
    }

    /// Updates an outgoing or active `TransferSession` to retain only `accepted_file_ids` selected by the receiver.
    pub fn apply_accepted_file_subset(
        &self,
        transfer_id: &str,
        accepted_file_ids: &[String],
        now_unix_ms: u64,
    ) {
        let subset: std::collections::HashSet<&str> =
            accepted_file_ids.iter().map(String::as_str).collect();
        let snap_opt = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if let Some(session) = guard.transfers.get_mut(transfer_id) {
                session.items.retain(|i| subset.contains(i.file_id.as_str()));
                session.total_bytes = session
                    .items
                    .iter()
                    .fold(0u64, |acc, i| acc.saturating_add(i.size_bytes));
                session
                    .verified_chunks
                    .retain(|fid, _| subset.contains(fid.as_str()));
                session
                    .paused_files
                    .retain(|fid| subset.contains(fid.as_str()));
                session.accepted_file_ids = Some(accepted_file_ids.to_vec());
                Some(session.snapshot(now_unix_ms))
            } else {
                None
            }
        };
        if let Some(snap) = snap_opt {
            let _ = self
                .event_tx
                .send(CoreEvent::TransferProgressUpdated { progress: snap });
        }
    }

    /// Looks up any caller-supplied `thumbnail_base64` on a staged outgoing item matching `file_id` or `relative_path`.
    pub fn staged_thumbnail_for_item(&self, file_id: &str, relative_path: &str) -> Option<String> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard
            .staged_send_items
            .iter()
            .find(|i| i.file_id == file_id || i.relative_path == relative_path)
            .and_then(|i| i.thumbnail_base64.clone())
    }

    /// Records progress for a chunk whose BLAKE3 digest was already verified by the transport layer,
    /// avoiding a redundant second BLAKE3 pass over the chunk payload.
    pub fn ingest_transfer_chunk_preverified(
        &self,
        transfer_id: &str,
        file_id: &str,
        chunk_index: u32,
        now_unix_ms: u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
                CoreError::TransferNotFound {
                    transfer_id: transfer_id.to_string(),
                }
            })?;
            session.mark_preverified_chunk(file_id, chunk_index);
            if session.status == TransferStatus::Completed {
                session.status = TransferStatus::VerifyingIntegrity;
            }
            session.snapshot(now_unix_ms)
        };
        let ev = CoreEvent::TransferProgressUpdated { progress: snap };
        let _ = self.event_tx.send(ev.clone());
        Ok(vec![ev])
    }

    /// Records byte-stream progress for compatibility protocols (LocalSend / PairDrop) and emits
    /// `TransferProgressUpdated`.
    pub fn set_transfer_live_bytes(
        &self,
        transfer_id: &str,
        file_id: &str,
        transferred_bytes: u64,
        now_unix_ms: u64,
    ) {
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let Some(session) = guard.transfers.get_mut(transfer_id) else {
                return;
            };
            session.set_live_bytes(file_id, transferred_bytes);
            session.snapshot(now_unix_ms)
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
    }

    /// Returns a snapshot mapping staged `file_id`s to their on-disk paths (used by LocalSend
    /// `prepare-download` / `download` endpoints and PairDrop exports).
    pub fn staged_disk_paths_snapshot(&self) -> BTreeMap<String, PathBuf> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.shared_item_disk_paths()
    }

    /// Awaits a receiver decision (`Accept`, `AlwaysAcceptFromDevice`, or `Decline`) for `transfer_id`.
    /// Times out and declines after 90 seconds if the user does not respond.
    pub async fn wait_for_incoming_transfer_decision(
        &self,
        transfer_id: &str,
    ) -> ReceiverDecisionChoice {
        let mut decision_rx = self.decision_tx.subscribe();
        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(90);
        loop {
            decision_rx.borrow_and_update();
            let status = {
                let guard = self.inner.lock().expect("core mutex poisoned");
                guard.transfers.get(transfer_id).map(|s| s.status.clone())
            };
            match status {
                Some(TransferStatus::InProgress | TransferStatus::Completed) => {
                    return ReceiverDecisionChoice::Accept;
                }
                Some(
                    TransferStatus::Declined
                    | TransferStatus::Cancelled
                    | TransferStatus::Failed { .. },
                )
                | None => {
                    return ReceiverDecisionChoice::Decline;
                }
                Some(
                    TransferStatus::AwaitingReceiverApproval
                    | TransferStatus::Queued
                    | TransferStatus::Paused
                    | TransferStatus::VerifyingIntegrity,
                ) => {}
            }
            if tokio::time::timeout_at(deadline, decision_rx.changed())
                .await
                .is_err()
            {
                let _ = self.dispatch(
                    CoreCommand::RespondToIncomingTransfer {
                        transfer_id: transfer_id.to_string(),
                        decision: ReceiverDecisionChoice::Decline,
                    },
                    0,
                );
                return ReceiverDecisionChoice::Decline;
            }
        }
    }

    /// Returns a watch receiver notified whenever transfer pause/resume/cancel/consent state changes.
    pub fn subscribe_decisions(&self) -> watch::Receiver<u64> {
        self.decision_tx.subscribe()
    }

    /// Returns a snapshot of `(session.status, is_file_paused)` for transport pause coordination.
    pub fn transfer_pause_state(
        &self,
        transfer_id: &str,
        file_id: Option<&str>,
    ) -> Option<(TransferStatus, bool)> {
        let guard = self.inner.lock().expect("core mutex poisoned");
        guard.transfers.get(transfer_id).map(|s| {
            let file_paused = file_id.is_some_and(|fid| s.paused_files.contains(fid));
            (s.status.clone(), file_paused)
        })
    }

    /// Applies a remote `ProtocolFrame::TransferControl` frame (`Pause`, `Resume`, `Cancel`) locally.
    pub fn apply_remote_transfer_control(
        &self,
        transfer_id: &str,
        action: &TransferControlAction,
        now_unix_ms: u64,
    ) {
        match action {
            TransferControlAction::Pause { file_id } => {
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    let Some(session) = guard.transfers.get_mut(transfer_id) else {
                        return;
                    };
                    // Only a running transfer can be paused. In particular a session that is
                    // still awaiting the user's approval must never become `Paused`, because
                    // resuming it would mark it `InProgress` without consent.
                    let changed = if let Some(fid) = file_id {
                        session.paused_files.insert(fid.clone())
                    } else if session.status == TransferStatus::InProgress {
                        session.status = TransferStatus::Paused;
                        true
                    } else {
                        false
                    };
                    if !changed {
                        return;
                    }
                    session.snapshot(now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
                let _ = self
                    .event_tx
                    .send(CoreEvent::TransferProgressUpdated { progress: snap });
            }
            TransferControlAction::Resume { file_id } => {
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    let Some(session) = guard.transfers.get_mut(transfer_id) else {
                        return;
                    };
                    let changed = if let Some(fid) = file_id {
                        session.paused_files.remove(fid)
                    } else if session.status == TransferStatus::Paused {
                        session.status = TransferStatus::InProgress;
                        true
                    } else {
                        false
                    };
                    if !changed {
                        return;
                    }
                    session.snapshot(now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
                let _ = self
                    .event_tx
                    .send(CoreEvent::TransferProgressUpdated { progress: snap });
            }
            TransferControlAction::Cancel { reason } => {
                self.fail_transfer(transfer_id, format!("Cancelled by peer: {reason}"));
            }
            TransferControlAction::SwitchTransport { new_endpoint } => {
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    let Some(session) = guard.transfers.get_mut(transfer_id) else {
                        return;
                    };
                    if session.active_transport == new_endpoint.kind {
                        return;
                    }
                    session.active_transport = new_endpoint.kind;
                    session.snapshot(now_unix_ms)
                };
                let _ = self
                    .event_tx
                    .send(CoreEvent::TransferProgressUpdated { progress: snap });
            }
        }
    }

    /// Returns a collision-free transfer identifier backed by Core's monotonic counter.
    pub fn next_transfer_id(&self, prefix: &str, now_unix_ms: u64) -> String {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.transfer_counter += 1;
        format!("{prefix}-{now_unix_ms}-{}", guard.transfer_counter)
    }

    /// Returns the live `nexsend://pair?...` QR pairing URI for direct peer scanning or copy-paste.
    pub fn local_pairing_uri(&self) -> String {
        let guard = self.inner.lock().expect("core mutex poisoned");
        format_pairing_uri(&guard)
    }

    /// Returns `Ok(())` when the transfer/file is active, or waits while paused; returns `Err(status)` if cancelled/declined/failed.
    pub async fn wait_while_paused_or_cancelled(
        &self,
        transfer_id: &str,
        file_id: &str,
    ) -> Result<(), TransferStatus> {
        let mut decision_rx = self.decision_tx.subscribe();
        loop {
            decision_rx.borrow_and_update();
            let state = {
                let guard = self.inner.lock().expect("core mutex poisoned");
                guard.transfers.get(transfer_id).map(|s| {
                    (s.status.clone(), s.paused_files.contains(file_id))
                })
            };
            match state {
                Some((TransferStatus::Cancelled, _)) => return Err(TransferStatus::Cancelled),
                Some((TransferStatus::Declined, _)) => return Err(TransferStatus::Declined),
                Some((TransferStatus::Failed { user_reason }, _)) => {
                    return Err(TransferStatus::Failed { user_reason })
                }
                None => return Err(TransferStatus::Cancelled),
                Some((TransferStatus::Paused, _)) | Some((_, true)) => {
                    let _ = tokio::time::timeout(
                        std::time::Duration::from_millis(250),
                        decision_rx.changed(),
                    )
                    .await;
                }
                Some(_) => return Ok(()),
            }
        }
    }

    /// Takes the outbound task receiver for `NexSendRuntime` (returns `None` if already started).
    pub(crate) fn take_outbound_rx(
        &self,
    ) -> Option<mpsc::UnboundedReceiver<RuntimeOutboundTask>> {
        self.outbound_rx
            .lock()
            .expect("outbound_rx mutex poisoned")
            .take()
    }

    /// Reverts configured socket port(s) back to the active bound port after a failed runtime rebind
    /// without firing `reconfig_tx` again, keeping UI/QR state aligned with live sockets.
    pub(crate) fn revert_failed_port_rebind(
        &self,
        disc_port: Option<u16>,
        tx_port: Option<u16>,
        web_port: Option<u16>,
        user_message: impl Into<String>,
        now_unix_ms: u64,
    ) {
        let user_message = user_message.into();
        let mut events = Vec::new();
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if let Some(port) = disc_port {
                guard.settings.discovery_port = port;
            }
            if let Some(port) = tx_port {
                guard.settings.transfer_port = port;
            }
            if let Some(port) = web_port {
                guard.settings.browser_share_port = port;
            }
            guard.settings.normalize_consistency();
            let current_ip = guard
                .local_ips
                .first()
                .cloned()
                .unwrap_or_else(|| "127.0.0.1".to_string());
            let active_web = guard.settings.browser_share_port;
            guard
                .browser_share
                .update_network_address(current_ip, Some(active_web));
            sync_local_pairing_ticket(&mut guard, now_unix_ms);
            events.push(CoreEvent::SettingsUpdated {
                settings: guard.settings.clone(),
            });
            if web_port.is_some() {
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: browser_share_snapshot_with_smart_qr(&guard, now_unix_ms),
                });
            }
            events.push(CoreEvent::ErrorBanner { user_message });
        }
        for ev in events {
            let _ = self.event_tx.send(ev);
        }
    }

    /// Returns a snapshot of queued and active scheduled transfer jobs.
    pub fn queued_jobs(&self) -> Vec<QueuedTransferJob> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .queue_scheduler
            .jobs()
    }

    /// Returns the localized UI string bundle for `locale_override` (or current configured locale).
    pub fn localized_bundle(&self, locale_override: Option<&str>) -> LocalizedBundle {
        let locale = {
            let guard = self.inner.lock().expect("core mutex poisoned");
            locale_override
                .unwrap_or(&guard.settings.locale_code)
                .to_string()
        };
        get_localized_bundle(&locale)
    }

    /// Enables or disables opt-in clipboard sync restricted to `TrustLevel::MyDevice` peers.
    pub fn set_clipboard_sync_enabled(&self, enabled: bool) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.clipboard_sync.enabled_opt_in = enabled;
    }

    /// Returns target `MyDevice` peer IDs for an outgoing clipboard update (deduplicated).
    pub fn prepare_outgoing_clipboard_targets(&self, clipboard_text: &str) -> Vec<DeviceId> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let CoreInner {
            ref mut clipboard_sync,
            ref trust_store,
            ..
        } = *guard;
        clipboard_sync.prepare_outgoing_clipboard(clipboard_text, trust_store)
    }

    /// Returns the active `GuidedHotspotSession` bundle (including combined Wi-Fi + NexSend QR) if hosting.
    pub fn active_hotspot_session(
        &self,
    ) -> Option<crate::radio_coordinator::GuidedHotspotSession> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .active_hotspot_session
            .clone()
    }

    /// Replaces an unverified manual `IP:Port` placeholder with the real Ed25519-authenticated
    /// `DeviceProfile` obtained via `probe_peer_profile_over_lan`, pinning its real public key in `TrustStore`.
    pub fn resolve_probed_manual_peer(
        &self,
        placeholder_device_id: &str,
        mut real_profile: DeviceProfile,
        target_addr: SocketAddr,
        alias: Option<String>,
        is_favorite: bool,
        now_unix_ms: u64,
    ) -> CoreResult<DiscoveredDevice> {
        {
            let local_id = self
                .inner
                .lock()
                .expect("core mutex poisoned")
                .identity
                .profile
                .device_id
                .clone();
            if real_profile.device_id == local_id {
                let err = self_pairing_error();
                self.reject_probed_self_peer(placeholder_device_id, err.user_message());
                return Err(err);
            }
        }
        if real_profile.display_name.trim().is_empty() {
            if let Some(a) = alias.filter(|s| !s.trim().is_empty()) {
                real_profile.display_name = a;
            }
        }

        // Enforces blocked-peer rejection and TOFU public-key pinning before recording in discovery.
        self.verify_and_pin_peer_identity(&real_profile, now_unix_ms)?;

        let mut removed_placeholder = false;
        let mut offline_tasks = Vec::new();
        let dev = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if !placeholder_device_id.is_empty()
                && placeholder_device_id != real_profile.device_id
                && guard.discovery.remove_peer(placeholder_device_id).is_some()
            {
                removed_placeholder = true;
            }
            if is_favorite {
                let _ = guard
                    .trust_store
                    .set_favorite(&real_profile.device_id, true);
            }
            let ep = TransportEndpoint {
                kind: TransportKind::Lan,
                address: target_addr.to_string(),
                rtt_ms: Some(2),
            };
            let dev = {
                let CoreInner {
                    ref mut discovery,
                    ref mut trust_store,
                    ..
                } = *guard;
                discovery
                    .record_peer_observation(
                        real_profile.clone(),
                        DiscoveryMethod::ManualCodeOrQr,
                        vec![ep],
                        trust_store,
                        now_unix_ms,
                    )
                    .ok_or_else(|| CoreError::DeviceBlocked {
                        device_id: real_profile.device_id.clone(),
                    })?
            };
            for item in guard
                .queue_scheduler
                .drain_offline_deliveries_for(&dev.profile.device_id)
            {
                offline_tasks.push(RuntimeOutboundTask::SendOfflineQueuedFiles {
                    queue_id: item.queue_id,
                    target_device_id: item.target_device_id,
                    target_addr,
                    paths: item.paths,
                    interruptions: item.interruptions,
                });
            }
            dev
        };

        if removed_placeholder {
            let _ = self.event_tx.send(CoreEvent::DeviceLost {
                device_id: placeholder_device_id.to_string(),
            });
        }
        let _ = self.event_tx.send(CoreEvent::DeviceDiscoveredOrUpdated {
            device: dev.clone(),
        });
        for task in offline_tasks {
            let _ = self.outbound_tx.send(task);
        }
        Ok(dev)
    }

    pub(crate) fn reject_probed_self_peer(&self, placeholder_device_id: &str, user_message: String) {
        let removed = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            !placeholder_device_id.is_empty()
                && guard.discovery.remove_peer(placeholder_device_id).is_some()
        };
        if removed {
            let _ = self.event_tx.send(CoreEvent::DeviceLost {
                device_id: placeholder_device_id.to_string(),
            });
        }
        let _ = self.event_tx.send(CoreEvent::ErrorBanner { user_message });
    }

    /// Validates and deduplicates an incoming clipboard sync payload from `sender_device_id`.
    pub fn accept_incoming_clipboard(
        &self,
        sender_device_id: &str,
        clipboard_text: &str,
    ) -> CoreResult<bool> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let CoreInner {
            ref mut clipboard_sync,
            ref trust_store,
            ..
        } = *guard;
        clipboard_sync.accept_incoming_clipboard(sender_device_id, clipboard_text, trust_store)
    }

    /// Validates an authenticated incoming `ClipboardSyncPush` frame (`TrustLevel::MyDevice` only)
    /// and emits `CoreEvent::ClipboardSynced` when accepted and non-duplicate.
    pub fn handle_incoming_clipboard_push(
        &self,
        sender_profile: &DeviceProfile,
        text_content: &str,
    ) -> CoreResult<bool> {
        let accepted = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            if guard.trust_store.is_blocked(&sender_profile.device_id) {
                return Err(CoreError::DeviceBlocked {
                    device_id: sender_profile.device_id.clone(),
                });
            }
            if let Some(existing) = guard.trust_store.get(&sender_profile.device_id) {
                if existing.profile.public_key_hex != sender_profile.public_key_hex {
                    return Err(CoreError::AuthenticationFailed);
                }
            }
            let CoreInner {
                ref mut clipboard_sync,
                ref trust_store,
                ..
            } = *guard;
            clipboard_sync.accept_incoming_clipboard(
                &sender_profile.device_id,
                text_content,
                trust_store,
            )?
        };
        if accepted {
            let _ = self.event_tx.send(CoreEvent::ClipboardSynced {
                sender_id: sender_profile.device_id.clone(),
                sender_name: sender_profile.display_name.clone(),
                text_content: text_content.to_string(),
            });
        }
        Ok(accepted)
    }

    /// Merges an authenticated `ProtocolFrame::RoomManifestSync` payload into the active Group Room.
    pub fn apply_incoming_room_manifest_sync(
        &self,
        room_code: &str,
        sender: DeviceProfile,
        dropped_items: Vec<RoomDroppedItem>,
    ) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        if guard.trust_store.is_blocked(&sender.device_id) {
            return;
        }
        if let Some(room) = guard.active_room.as_mut() {
            if room.room_code.eq_ignore_ascii_case(room_code) {
                room.merge_remote_manifest(sender, dropped_items);
            }
        }
    }

    /// Resolves the advertised `TransportKind` for `addr` from known peer endpoints (defaulting to `Lan`).
    pub fn transport_kind_for_addr(&self, addr: SocketAddr) -> TransportKind {
        let addr_str = addr.to_string();
        let guard = self.inner.lock().expect("core mutex poisoned");
        for peer in guard.discovery.sorted_peers() {
            for ep in &peer.endpoints {
                if ep.address == addr_str {
                    return ep.kind;
                }
            }
        }
        TransportKind::Lan
    }

    /// Looks up the `DeviceProfile` of a discovered peer owning `addr`, if known.
    pub fn peer_profile_for_addr(&self, addr: SocketAddr) -> Option<DeviceProfile> {
        let addr_str = addr.to_string();
        let guard = self.inner.lock().expect("core mutex poisoned");
        for peer in guard.discovery.sorted_peers() {
            if peer.endpoints.iter().any(|ep| ep.address == addr_str) {
                return Some(peer.profile);
            }
        }
        None
    }

    /// Returns a snapshot of queued deliveries waiting for offline paired peers to come online.
    pub fn pending_offline_deliveries(&self) -> Vec<crate::queue::PendingOfflineDelivery> {
        self.inner
            .lock()
            .expect("core mutex poisoned")
            .queue_scheduler
            .pending_offline_deliveries()
    }

    /// Re-queues an offline delivery if a transient connection attempt failed while the peer flapped.
    /// Keeps a delivery whose connection failed for the next time the device is seen.
    ///
    /// A transfer that had already begun has ended as failed, so the next attempt needs an id of
    /// its own. It continues where this one stopped.
    pub(crate) fn requeue_offline_delivery(
        &self,
        mut delivery: crate::queue::PendingOfflineDelivery,
    ) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        match guard.transfers.get(&delivery.queue_id).map(|session| &session.status) {
            None => {}
            Some(TransferStatus::Cancelled | TransferStatus::Declined) => return,
            Some(_) => {
                delivery.interruptions += 1;
                if delivery.interruptions > crate::queue::MAX_OFFLINE_DELIVERY_INTERRUPTIONS {
                    return;
                }
                guard.transfer_counter += 1;
                delivery.queue_id =
                    format!("offline-q-{}-{}", guard.transfer_counter, delivery.created_unix_ms);
            }
        }
        guard.queue_scheduler.enqueue_offline_delivery(delivery);
    }

    /// Processes a 20-byte `BleFastBeacon` received from the platform BLE scanner,
    /// resolving any known trusted peer profile matching the 8-byte `DeviceId` prefix and recording
    /// a `TransportKind::Bluetooth` observation so `TransportManager::should_upgrade` can seamlessly
    /// promote the peer when LAN/Hotspot/Wi-Fi Direct comes online.
    pub fn notify_ble_beacon_received(
        &self,
        raw_beacon: &[u8],
        ble_address: &str,
        now_unix_ms: u64,
    ) -> CoreResult<Option<DiscoveredDevice>> {
        let parsed = crate::radio_coordinator::BleFastBeacon::from_bytes(raw_beacon)?;
        let profile = {
            let guard = self.inner.lock().expect("core mutex poisoned");
            if !guard.settings.enable_bluetooth {
                return Ok(None);
            }
            if guard.identity.profile.device_id == parsed.device_id_hex {
                return Ok(None);
            }
            guard
                .trust_store
                .get(&parsed.device_id_hex)
                .map(|r| r.profile.clone())
                .or_else(|| {
                    guard
                        .discovery
                        .get_peer(&parsed.device_id_hex)
                        .map(|d| d.profile.clone())
                })
                .unwrap_or(DeviceProfile {
                    device_id: parsed.device_id_hex.clone(),
                    display_name: format!("NexSend ({})", &parsed.device_id_hex[..6.min(parsed.device_id_hex.len())]),
                    avatar_icon: "bluetooth".to_string(),
                    form_factor: parsed.form_factor,
                    platform: parsed.platform,
                    public_key_hex: String::new(),
                })
        };
        let ep = TransportEndpoint {
            kind: TransportKind::Bluetooth,
            address: ble_address.to_string(),
            rtt_ms: Some(45),
        };
        Ok(self.notify_peer_discovered(profile, DiscoveryMethod::BluetoothLe, vec![ep], now_unix_ms))
    }
}

fn sync_transport_manager_from_settings(tm: &mut TransportManager, settings: &AppSettings) {
    tm.enabled_transports.clear();
    if settings.enable_lan_wifi {
        tm.enabled_transports.insert(TransportKind::Lan);
    }
    if settings.enable_wifi_direct {
        tm.enabled_transports.insert(TransportKind::WifiDirect);
    }
    if settings.enable_hotspot {
        tm.enabled_transports.insert(TransportKind::Hotspot);
    }
    if settings.enable_bluetooth {
        tm.enabled_transports.insert(TransportKind::Bluetooth);
    }
    if settings.enable_internet_relay_opt_in {
        tm.enabled_transports.insert(TransportKind::Relay);
    }
}

fn compute_ble_discovery_state(guard: &mut CoreInner, now_unix_ms: u64) -> (bool, [u8; 20]) {
    let eff_vis = guard.discovery.effective_visibility(now_unix_ms);
    let should_enable = guard.server_running
        && guard.settings.enable_bluetooth
        && eff_vis != crate::discovery::VisibilityMode::Hidden;
    let beacon = crate::radio_coordinator::BleFastBeacon {
        version: 1,
        platform: guard.identity.profile.platform,
        form_factor: guard.identity.profile.form_factor,
        device_id_hex: guard.identity.profile.device_id.clone(),
        supports_lan: guard.settings.enable_lan_wifi,
        supports_wifi_direct: guard.settings.enable_wifi_direct,
        supports_hotspot: guard.settings.enable_hotspot,
        short_token: guard.browser_share.short_access_code.clone(),
    };
    let bytes = beacon.to_bytes().unwrap_or([0u8; 20]);
    (should_enable, bytes)
}

/// Takes over the network adapters of this device and keeps the usable addresses, best one first.
fn apply_local_interfaces(guard: &mut CoreInner, mut interfaces: Vec<NetworkInterfaceInfo>) {
    settle_self_assigned_addresses(&mut interfaces, |iface| iface);
    crate::net_discovery::prioritize_interfaces_by_preference(
        &mut interfaces,
        guard.settings.preferred_network_interface.as_deref(),
    );
    let mut valid_ips: Vec<String> = interfaces
        .iter()
        .filter(|iface| {
            is_usable_local_interface(iface, guard.settings.ignore_virtual_vpn_interfaces)
        })
        .map(|iface| iface.ip_address.clone())
        .collect();
    guard.known_interfaces = interfaces;
    if let Some(gw) = guard.active_hotspot.as_ref().map(|hs| hs.gateway_ip.clone()) {
        if !valid_ips.is_empty() {
            guard.pre_hotspot_local_ips = Some(valid_ips.clone());
        }
        if !gw.trim().is_empty() {
            valid_ips.retain(|ip| ip != &gw);
            valid_ips.insert(0, gw);
        }
    }
    // Without a local network the old address must go: a web link or QR code made from it would
    // point at a device that is not there.
    if valid_ips.is_empty() {
        valid_ips.push("127.0.0.1".to_string());
    }
    if guard.local_ips != valid_ips {
        guard.address_changes = guard.address_changes.wrapping_add(1);
    }
    let best_ip = valid_ips[0].clone();
    guard.local_ips = valid_ips;
    guard.browser_share.update_network_address(best_ip, None);
}

fn sync_local_pairing_ticket(guard: &mut CoreInner, _now_unix_ms: u64) {
    // Never insert this device's own 6-digit code or profile into `short_code_tickets` or `peers`
    // so local manual-code lookups can never self-pair.
    let local_id = guard.identity.profile.device_id.clone();
    guard.discovery.remove_peer(&local_id);
}

fn format_pairing_uri(guard: &CoreInner) -> String {
    let ip = guard
        .local_ips
        .first()
        .map(String::as_str)
        .unwrap_or("127.0.0.1");
    let port = guard.settings.transfer_port;
    let id = &guard.identity.profile.device_id;
    let pk = &guard.identity.profile.public_key_hex;
    let code = &guard.browser_share.short_access_code;
    let pf = guard.identity.profile.platform.as_uri_slug();
    let ff = guard.identity.profile.form_factor.as_uri_slug();
    let encoded_name = percent_encode_uri_component(&guard.identity.profile.display_name);
    format!(
        "nexsend://pair?ip={ip}&port={port}&id={id}&pk={pk}&name={encoded_name}&code={code}&pf={pf}&ff={ff}"
    )
}

fn percent_encode_uri_component(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for &b in input.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

fn wall_clock_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn browser_share_snapshot_with_smart_qr(
    guard: &CoreInner,
    now_unix_ms: u64,
) -> crate::web_share::BrowserShareSnapshot {
    // Emit the clean direct Web Share URL (`http://<ip>:<port>`) so any camera or browser opens
    // the portal directly without an oversized `#nexsend-pair=` fragment breaking compatibility.
    // Dedicated app-to-app pairing remains on `local_pairing_uri` (`nexsend://pair?...`).
    guard.browser_share.snapshot_at(now_unix_ms)
}

fn apply_incoming_transfer_response(
    guard: &mut CoreInner,
    transfer_id: &str,
    decision: ReceiverDecisionChoice,
    override_save_dir: Option<String>,
    accepted_file_ids: Option<Vec<String>>,
    now_unix_ms: u64,
    events: &mut Vec<CoreEvent>,
) -> CoreResult<()> {
    let clean_override_dir = match override_save_dir {
        Some(raw) => {
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                None
            } else if trimmed.chars().any(|c| c.is_control()) {
                return Err(CoreError::InvalidConfiguration {
                    reason: "Override destination directory contains invalid control characters."
                        .to_string(),
                });
            } else {
                Some(trimmed.to_string())
            }
        }
        None => None,
    };

    let peer_id = {
        let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
            CoreError::TransferNotFound {
                transfer_id: transfer_id.to_string(),
            }
        })?;

        // The sender gave up, or the request was answered or ran out of time.
        if matches!(
            session.status,
            TransferStatus::Declined
                | TransferStatus::Cancelled
                | TransferStatus::Completed
                | TransferStatus::Failed { .. }
        ) {
            if decision == ReceiverDecisionChoice::Decline {
                return Ok(());
            }
            return Err(CoreError::ActionUnavailable {
                message: "This request has ended. Ask the sender to send it again.".to_string(),
            });
        }

        if decision != ReceiverDecisionChoice::Decline {
            if let Some(subset) = accepted_file_ids {
                let allowed: std::collections::HashSet<&str> =
                    subset.iter().map(String::as_str).collect();
                let matching_count = session
                    .items
                    .iter()
                    .filter(|i| allowed.contains(i.file_id.as_str()))
                    .count();
                if matching_count == 0 {
                    return Err(CoreError::InvalidConfiguration {
                        reason: "Select at least one offered file to accept, or decline the transfer."
                            .to_string(),
                    });
                }
                session
                    .items
                    .retain(|i| allowed.contains(i.file_id.as_str()));
                session.total_bytes = session
                    .items
                    .iter()
                    .fold(0u64, |acc, i| acc.saturating_add(i.size_bytes));
                session
                    .verified_chunks
                    .retain(|fid, _| allowed.contains(fid.as_str()));
                session.accepted_file_ids = Some(
                    session
                        .items
                        .iter()
                        .map(|i| i.file_id.clone())
                        .collect(),
                );
            }
            if let Some(dir) = clean_override_dir {
                session.override_save_dir = Some(dir);
            }
        }

        match decision {
            ReceiverDecisionChoice::Accept | ReceiverDecisionChoice::AlwaysAcceptFromDevice => {
                session.status = TransferStatus::InProgress;
            }
            ReceiverDecisionChoice::Decline => {
                session.status = TransferStatus::Declined;
            }
        }
        session.peer_device_id.clone()
    };

    if decision == ReceiverDecisionChoice::AlwaysAcceptFromDevice {
        let _ = guard
            .trust_store
            .set_trust_level(&peer_id, TrustLevel::Trusted);
    }

    let session = guard.transfers.get_mut(transfer_id).expect("transfer exists");
    if decision == ReceiverDecisionChoice::Decline {
        events.push(CoreEvent::TransferFailed {
            transfer_id: transfer_id.to_string(),
            user_message: "Transfer declined.".to_string(),
        });
    } else {
        events.push(CoreEvent::TransferProgressUpdated {
            progress: session.snapshot(now_unix_ms),
        });
    }
    Ok(())
}

fn build_history_entry(
    session: &TransferSession,
    saved_paths_override: Option<Vec<String>>,
    now_unix_ms: u64,
) -> HistoryEntry {
    build_history_entry_with_status(
        session,
        TransferStatus::Completed,
        saved_paths_override,
        now_unix_ms,
    )
}

fn build_history_entry_with_status(
    session: &TransferSession,
    status: TransferStatus,
    saved_paths_override: Option<Vec<String>>,
    now_unix_ms: u64,
) -> HistoryEntry {
    let file_names: Vec<String> = session
        .items
        .iter()
        .map(|i| i.relative_path.clone())
        .collect();
    let saved_paths = saved_paths_override.unwrap_or_else(|| {
        if session.direction == TransferDirection::Sending {
            Vec::new()
        } else {
            file_names.clone()
        }
    });
    HistoryEntry {
        transfer_id: session.transfer_id.clone(),
        peer_device_id: session.peer_device_id.clone(),
        peer_display_name: session.peer_display_name.clone(),
        direction: session.direction,
        primary_kind: session
            .items
            .first()
            .map(|i| i.content_kind)
            .unwrap_or(TransferContentKind::File),
        file_names,
        saved_paths,
        total_bytes: session.total_bytes,
        status,
        timestamp_unix_ms: now_unix_ms,
    }
}

fn promote_queued_sessions(
    guard: &mut CoreInner,
    promoted_ids: &[String],
    now_unix_ms: u64,
    events: &mut Vec<CoreEvent>,
) {
    for tid in promoted_ids {
        if let Some(session) = guard.transfers.get_mut(tid) {
            if session.status == TransferStatus::Queued {
                session.status = TransferStatus::InProgress;
                events.push(CoreEvent::TransferProgressUpdated {
                    progress: session.snapshot(now_unix_ms),
                });
            }
        }
    }
}

fn remove_peers_by_protocol_locked(
    discovery: &mut DiscoveryRegistry,
    protocol: PeerProtocolKind,
    events: &mut Vec<CoreEvent>,
) {
    let ids: Vec<String> = discovery
        .sorted_peers()
        .into_iter()
        .filter(|d| d.protocol_kind == protocol)
        .map(|d| d.profile.device_id)
        .collect();
    for id in ids {
        discovery.remove_peer(&id);
        events.push(CoreEvent::DeviceLost { device_id: id });
    }
}

fn resolve_peer_endpoint(
    peer: &DiscoveredDevice,
    transport_manager: &TransportManager,
) -> CoreResult<(TransportKind, String)> {
    if peer.protocol_kind != PeerProtocolKind::NexSend {
        if let Ok(ep) = transport_manager.select_best_endpoint(&peer.endpoints) {
            return Ok((ep.kind, ep.address.clone()));
        }
        if let Some(ep) = peer.endpoints.first() {
            return Ok((ep.kind, ep.address.clone()));
        }
        return Err(CoreError::NoTransportAvailable);
    }
    let (kind, addr) = resolve_peer_socket_addr(peer, transport_manager)?;
    Ok((kind, addr.to_string()))
}

fn resolve_peer_socket_addr(
    peer: &DiscoveredDevice,
    transport_manager: &TransportManager,
) -> CoreResult<(TransportKind, SocketAddr)> {
    let best_ep = transport_manager.select_best_endpoint(&peer.endpoints)?;
    let target_addr = best_ep
        .address
        .parse::<SocketAddr>()
        .or_else(|_| {
            peer.endpoints
                .iter()
                .find_map(|ep| ep.address.parse::<SocketAddr>().ok())
                .ok_or(())
        })
        .map_err(|_| CoreError::ActionUnavailable {
            message: format!(
                "No reachable IP endpoint available for device {}",
                peer.profile.display_name
            ),
        })?;
    Ok((best_ep.kind, target_addr))
}

