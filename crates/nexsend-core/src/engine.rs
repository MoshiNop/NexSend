//! `NexSendCore` — the central orchestrator coordinating discovery, transport ranking,
//! encrypted transfers, browser sharing, settings, history, and UI events.

use crate::boundary::{
    CoreCommand, CoreEvent, CoreStateSnapshot, HotspotCredentials, NoopHardwareAdapter,
    PlatformHardwareAdapter,
};
use crate::crypto::{compute_blake3_hex, PeerRateLimiter, TrustLevel, TrustStore};
use crate::diagnostics::analyze_diagnostics;
use crate::discovery::{
    is_safe_local_interface, DiscoveredDevice, DiscoveryMethod, DiscoveryRegistry,
    ManualConnectTicket,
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
    sanitize_relative_path, verify_sufficient_storage, TransferContentKind, TransferDirection,
    TransferItemManifest, TransferSession, TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind, TransportManager};
use crate::web_share::{BrowserShareController, BrowserUploadRequest};
use std::collections::{BTreeMap, HashMap};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::sync::{broadcast, mpsc, watch};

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
    active_room: Option<GroupRoomSession>,
    server_running: bool,
    local_ips: Vec<String>,
    staged_send_items: Vec<TransferItemManifest>,
    pending_sas_verifications: HashMap<DeviceId, (Option<bool>, usize)>,
}

/// Outbound network tasks enqueued by `NexSendCore::dispatch` for execution by `NexSendRuntime`.
#[derive(Debug, Clone)]
pub(crate) enum RuntimeOutboundTask {
    SendText {
        transfer_id: String,
        target_addr: SocketAddr,
        text_content: String,
    },
    BroadcastRoomDrop {
        transfer_id: String,
        target_addr: SocketAddr,
        payload_text: String,
    },
}

/// Thread-safe handle to the shared NexSend Rust brain.
#[derive(Clone)]
pub struct NexSendCore {
    inner: Arc<Mutex<CoreInner>>,
    hardware: Arc<dyn PlatformHardwareAdapter>,
    event_tx: broadcast::Sender<CoreEvent>,
    decision_tx: watch::Sender<u64>,
    reconfig_tx: watch::Sender<u64>,
    outbound_tx: mpsc::UnboundedSender<RuntimeOutboundTask>,
    outbound_rx: Arc<Mutex<Option<mpsc::UnboundedReceiver<RuntimeOutboundTask>>>>,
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

        // Acquire multicast lock on startup if visible
        let _ = hardware_adapter.set_multicast_lock(true);

        let (event_tx, _) = broadcast::channel(256);
        let (decision_tx, _) = watch::channel(0u64);
        let (reconfig_tx, _) = watch::channel(0u64);
        let (outbound_tx, outbound_rx) = mpsc::unbounded_channel();

        let mut inner = CoreInner {
            identity,
            settings,
            trust_store,
            rate_limiter: PeerRateLimiter::new(10, 10_000), // Max 10 offers per 10 seconds per peer
            discovery,
            transport_manager: TransportManager::default(),
            transfers: BTreeMap::new(),
            browser_share,
            history,
            queue_scheduler: TransferQueueScheduler::default(),
            clipboard_sync: ClipboardSyncManager::default(),
            transfer_counter: 0,
            active_hotspot: None,
            active_room: None,
            server_running: true,
            local_ips: vec![initial_lan_ip],
            staged_send_items: Vec::new(),
            pending_sas_verifications: HashMap::new(),
        };
        let created_ms = inner.browser_share.created_unix_ms;
        sync_local_pairing_ticket(&mut inner, created_ms);

        Self {
            inner: Arc::new(Mutex::new(inner)),
            hardware: hardware_adapter,
            event_tx,
            decision_tx,
            reconfig_tx,
            outbound_tx,
            outbound_rx: Arc::new(Mutex::new(Some(outbound_rx))),
        }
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
            Ok(Self::build_from_parts(
                identity,
                persisted.settings,
                persisted.trust_store,
                persisted.history,
                lan_ip,
                hardware,
            ))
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
            }
        };
        StatePersistenceManager::new(data_dir).save(state)
    }

    /// Subscribes to the live stream of `CoreEvent`s emitted by the Rust core.
    pub fn subscribe_events(&self) -> broadcast::Receiver<CoreEvent> {
        self.event_tx.subscribe()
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
        let browser_share = guard.browser_share.snapshot_at(now_unix_ms);
        let trusted_devices = guard.trust_store.all_records();
        let history = guard.history.query(&HistoryQuery::default());
        let localized_bundle = crate::i18n::get_localized_bundle(&guard.settings.locale_code);
        let local_pairing_uri = format_pairing_uri(&guard);

        CoreStateSnapshot {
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
            localized_bundle,
        }
    }

    /// Dispatches a `CoreCommand` from a UI shell and returns all `CoreEvent`s produced.
    pub fn dispatch(&self, command: CoreCommand, now_unix_ms: u64) -> CoreResult<Vec<CoreEvent>> {
        // Perform blocking/OS hardware calls outside `self.inner` mutex to prevent stalls or deadlocks.
        match command {
            CoreCommand::StartGuidedHotspot => {
                let creds = self.hardware.start_local_hotspot()?;
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    guard
                        .browser_share
                        .update_network_address(creds.gateway_ip.clone(), None);
                    guard.active_hotspot = Some(creds);
                    guard.browser_share.snapshot_at(now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
                let ev = CoreEvent::BrowserShareUpdated { snapshot: snap };
                let _ = self.event_tx.send(ev.clone());
                return Ok(vec![ev]);
            }
            CoreCommand::StopGuidedHotspot => {
                let _ = self.hardware.stop_local_hotspot();
                let snap = {
                    let mut guard = self.inner.lock().expect("core mutex poisoned");
                    guard.active_hotspot = None;
                    if let Some(primary_ip) = guard.local_ips.first().cloned() {
                        guard.browser_share.update_network_address(primary_ip, None);
                    }
                    guard.browser_share.snapshot_at(now_unix_ms)
                };
                self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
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
                notify_reconfig = true;
            }

            CoreCommand::EnableEveryoneForTenMinutes => {
                guard.discovery.enable_everyone_for_ten_minutes(now_unix_ms);
                events.push(CoreEvent::VisibilityChanged {
                    effective_mode: guard.discovery.effective_visibility(now_unix_ms),
                    remaining_timer_secs: guard
                        .discovery
                        .temporary_timer_remaining_secs(now_unix_ms),
                });
                notify_reconfig = true;
            }

            CoreCommand::ConnectByManualCode { code } => {
                let CoreInner {
                    ref mut discovery,
                    ref mut trust_store,
                    ..
                } = *guard;
                let device = discovery.connect_by_short_code(&code, trust_store, now_unix_ms)?;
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

                    let best_ep = guard
                        .transport_manager
                        .select_best_endpoint(&peer.endpoints)?;
                    let best_kind = best_ep.kind;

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
                let peer_id = {
                    let session = guard.transfers.get_mut(&transfer_id).ok_or_else(|| {
                        CoreError::TransferNotFound {
                            transfer_id: transfer_id.clone(),
                        }
                    })?;
                    match decision {
                        ReceiverDecisionChoice::Accept => {
                            session.status = TransferStatus::InProgress;
                        }
                        ReceiverDecisionChoice::AlwaysAcceptFromDevice => {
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

                let session = guard.transfers.get_mut(&transfer_id).unwrap();
                if decision == ReceiverDecisionChoice::Decline {
                    events.push(CoreEvent::TransferFailed {
                        transfer_id,
                        user_message: "Transfer declined.".to_string(),
                    });
                } else {
                    events.push(CoreEvent::TransferProgressUpdated {
                        progress: session.snapshot(now_unix_ms),
                    });
                }
                notify_decision = true;
            }

            CoreCommand::RespondToSasVerification {
                device_id,
                confirmed,
                trust_device,
            } => {
                let entry = guard
                    .pending_sas_verifications
                    .entry(device_id.clone())
                    .or_insert((Some(confirmed), 0));
                entry.0 = Some(confirmed);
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
                    let CoreInner {
                        ref mut transfers,
                        ref mut queue_scheduler,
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
                            } else {
                                session.status = TransferStatus::Paused;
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
                            } else {
                                session.status = TransferStatus::InProgress;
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

            CoreCommand::SetBrowserShareStatus { status } => {
                guard.browser_share.set_status(status);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::SetBrowserShareRequireVisitorApproval { require_approval } => {
                guard.browser_share.require_visitor_approval = require_approval;
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::AddBrowserSharedItem { item } => {
                guard.browser_share.add_shared_item(item);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::RemoveBrowserSharedItem { item_id } => {
                guard.browser_share.remove_shared_item(&item_id);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
            }

            CoreCommand::UpdateSettings { mut settings } => {
                let reconfig_needed = guard.settings.discovery_port != settings.discovery_port
                    || guard.settings.transfer_port != settings.transfer_port
                    || guard.settings.browser_share_port != settings.browser_share_port
                    || guard.settings.multicast_address != settings.multicast_address
                    || guard.settings.visibility_mode != settings.visibility_mode
                    || guard.settings.save_rules.default_download_dir
                        != settings.save_rules.default_download_dir;

                settings.normalize_consistency();
                guard.identity.profile.display_name = settings.device_name.clone();
                guard.identity.profile.avatar_icon = settings.avatar_icon.clone();
                guard.discovery.set_visibility_mode(settings.visibility_mode);
                guard.browser_share.require_upload_approval =
                    settings.browser_share_require_upload_approval;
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
                events.push(CoreEvent::SettingsUpdated { settings });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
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
                let report = analyze_diagnostics(&probe);
                events.push(CoreEvent::DiagnosticReportReady { report });
            }

            CoreCommand::NotifyNetworkChanged { interfaces } => {
                let valid_ips: Vec<String> = interfaces
                    .iter()
                    .filter(|iface| {
                        if guard.settings.ignore_virtual_vpn_interfaces {
                            is_safe_local_interface(iface)
                        } else {
                            !iface.is_loopback && !iface.ip_address.is_empty()
                        }
                    })
                    .map(|iface| iface.ip_address.clone())
                    .collect();
                if let Some(best_ip) = valid_ips.first().cloned() {
                    guard.local_ips = valid_ips;
                    guard
                        .browser_share
                        .update_network_address(best_ip, None);
                    sync_local_pairing_ticket(&mut guard, now_unix_ms);
                    events.push(CoreEvent::BrowserShareUpdated {
                        snapshot: guard.browser_share.snapshot(),
                    });
                    notify_reconfig = true;
                }
            }

            CoreCommand::SetThemePreference { theme } => {
                guard.settings.theme = theme;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetLocale { locale_code } => {
                guard.settings.locale_code =
                    crate::i18n::normalize_locale(&locale_code).to_string();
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
                    let (best_kind, target_addr) =
                        resolve_peer_socket_addr(&peer, &guard.transport_manager)?;
                    resolved_targets.push((peer, best_kind, target_addr));
                }
                for (peer, best_kind, target_addr) in resolved_targets {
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
                        target_addr,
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
                guard.settings.ignore_virtual_vpn_interfaces = ignore_vpn;
                guard.settings.encryption_enabled = encryption_enabled;
                guard.settings.normalize_consistency();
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_reconfig = true;
            }

            CoreCommand::SetServerRunning { running } => {
                guard.server_running = running;
                post_multicast_lock = Some(running);
                notify_reconfig = true;
            }

            CoreCommand::RegenerateIdentity => {
                let name = guard.settings.device_name.clone();
                let icon = guard.settings.avatar_icon.clone();
                let ff = guard.identity.profile.form_factor;
                let pf = guard.identity.profile.platform;
                guard.identity = LocalDeviceIdentity::generate(&name, &icon, ff, pf);
                sync_local_pairing_ticket(&mut guard, now_unix_ms);
                notify_reconfig = true;
            }

            CoreCommand::AddManualPeer {
                ip_address,
                port,
                alias,
                is_favorite,
            } => {
                let display = alias
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| format!("Peer ({ip_address}:{port})"));
                let synthetic = LocalDeviceIdentity::generate(
                    &display,
                    "radar_teal",
                    DeviceFormFactor::Desktop,
                    DevicePlatform::Linux,
                );
                let dev_id = synthetic.profile.device_id.clone();
                let ep = TransportEndpoint {
                    kind: TransportKind::Lan,
                    address: format!("{ip_address}:{port}"),
                    rtt_ms: Some(3),
                };
                let CoreInner {
                    ref mut discovery,
                    ref mut trust_store,
                    ..
                } = *guard;
                trust_store.upsert_peer(synthetic.profile.clone(), now_unix_ms);
                if is_favorite {
                    let _ = trust_store.set_favorite(&dev_id, true);
                }
                if let Some(dev) = discovery.record_peer_observation(
                    synthetic.profile,
                    DiscoveryMethod::ManualCodeOrQr,
                    vec![ep],
                    trust_store,
                    now_unix_ms,
                ) {
                    events.push(CoreEvent::DeviceDiscoveredOrUpdated { device: dev });
                }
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
                });
                notify_decision = true;
            }
        }

        drop(guard);

        if let Some(lock_running) = post_multicast_lock {
            let _ = self.hardware.set_multicast_lock(lock_running);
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

    /// Records a discovered peer from any discovery method (mDNS, UDP broadcast, subnet scan, BLE)
    /// and broadcasts `DeviceDiscoveredOrUpdated`.
    pub fn notify_peer_discovered(
        &self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let CoreInner {
            ref mut discovery,
            ref mut trust_store,
            ..
        } = *guard;

        let dev = discovery.record_peer_observation(
            profile,
            method,
            endpoints,
            trust_store,
            now_unix_ms,
        )?;
        let _ = self.event_tx.send(CoreEvent::DeviceDiscoveredOrUpdated {
            device: dev.clone(),
        });
        Some(dev)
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

    /// Emits `SasPairingVerificationRequired` and prepares the decision slot for `wait_for_sas_verification`.
    pub fn begin_sas_verification(&self, peer_profile: DeviceProfile, sas: SasVerification) {
        let should_emit = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let entry = guard
                .pending_sas_verifications
                .entry(peer_profile.device_id.clone())
                .or_insert((None, 0));
            entry.1 += 1;
            entry.0.is_none() && entry.1 == 1
        };
        if should_emit {
            let _ = self
                .event_tx
                .send(CoreEvent::SasPairingVerificationRequired { peer_profile, sas });
        }
    }

    /// Awaits a user `RespondToSasVerification` decision (up to 90s); returns `false` on decline or timeout.
    pub async fn wait_for_sas_verification(&self, device_id: &str) -> bool {
        let mut decision_rx = self.decision_tx.subscribe();
        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(90);
        loop {
            decision_rx.borrow_and_update();
            let decided = {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                if let Some((Some(ans), waiters)) =
                    guard.pending_sas_verifications.get_mut(device_id)
                {
                    let ans = *ans;
                    *waiters = waiters.saturating_sub(1);
                    if *waiters == 0 {
                        guard.pending_sas_verifications.remove(device_id);
                    }
                    Some(ans)
                } else {
                    None
                }
            };
            if let Some(ans) = decided {
                return ans;
            }
            if tokio::time::timeout_at(deadline, decision_rx.changed())
                .await
                .is_err()
            {
                let mut guard = self.inner.lock().expect("core mutex poisoned");
                let remove_entry = match guard.pending_sas_verifications.get_mut(device_id) {
                    Some((_, waiters)) => {
                        *waiters = waiters.saturating_sub(1);
                        *waiters == 0
                    }
                    None => false,
                };
                if remove_entry {
                    guard.pending_sas_verifications.remove(device_id);
                }
                return false;
            }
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
        let mut total_bytes = 0u64;
        for item in &items {
            sanitize_relative_path(&item.relative_path)?;
            total_bytes = total_bytes.saturating_add(item.size_bytes);
        }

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

            guard.trust_store.upsert_peer(sender.clone(), now_unix_ms);
            Ok(guard.trust_store.trust_level(&sender.device_id))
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

        let should_auto_accept = match guard.settings.quick_save_mode {
            QuickSaveMode::Off => false,
            QuickSaveMode::Favorites => match trust_level {
                TrustLevel::MyDevice => guard.settings.auto_accept_my_devices,
                TrustLevel::Trusted => {
                    guard.settings.auto_accept_trusted_devices && total_bytes <= max_auto_bytes
                }
                TrustLevel::Unknown | TrustLevel::Blocked => false,
            },
            QuickSaveMode::On => total_bytes <= max_auto_bytes,
        };

        let tid = transfer_id.into();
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
            let sas = if guard.settings.require_sas_verification_on_first_connect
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

    /// Returns whether the background discovery & transfer listeners should currently run.
    pub fn is_server_running(&self) -> bool {
        self.inner.lock().expect("core mutex poisoned").server_running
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
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let local_id = guard.identity.profile.device_id.clone();
        if profile.device_id == local_id {
            return;
        }
        if let Some(room) = guard.active_room.as_mut() {
            match peer_room_code {
                Some(code) if room.room_code.eq_ignore_ascii_case(code) => {
                    if !room.members.contains_key(&profile.device_id) && room.members.len() < 32 {
                        room.join_member(profile);
                    }
                }
                _ => {
                    room.leave_member(&profile.device_id);
                }
            }
        }
    }

    /// Registers a manual connection ticket (for QR scan or 6-character code entry).
    pub fn register_manual_ticket(&self, ticket: crate::discovery::ManualConnectTicket) {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.discovery.register_manual_ticket(ticket);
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

    /// Atomically verifies non-expiry and reserves one-time download slots before streaming bytes.
    pub fn try_reserve_browser_download(
        &self,
        item_id: Option<&str>,
        now_unix_ms: u64,
    ) -> Result<Vec<String>, &'static str> {
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.try_reserve_download(item_id, now_unix_ms)
    }

    /// Releases reserved one-time download slots if preparation failed before streaming headers.
    pub fn release_browser_download_reservation(&self, reserved_ids: &[String]) {
        if reserved_ids.is_empty() {
            return;
        }
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        guard.browser_share.release_download_reservation(reserved_ids);
    }

    /// Broadcasts `BrowserShareUpdated` using the current timestamp.
    pub fn notify_browser_share_updated(&self, now_unix_ms: u64) {
        let snap = self
            .inner
            .lock()
            .expect("core mutex poisoned")
            .browser_share
            .snapshot_at(now_unix_ms);
        let _ = self
            .event_tx
            .send(CoreEvent::BrowserShareUpdated { snapshot: snap });
    }

    /// Records a completed browser download for one-time expiry enforcement.
    pub fn record_browser_item_downloaded(&self, item_id: &str) {
        let snap = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            guard.browser_share.record_item_downloaded(item_id);
            guard.browser_share.snapshot()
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

    /// Checks browser upload approval policy; returns `Ok(true)` if immediately allowed,
    /// or `Ok(false)` while emitting `BrowserUploadApprovalRequested` for interactive consent.
    pub fn check_or_request_browser_upload(
        &self,
        request_id: &str,
        visitor_label: &str,
        session_id: &str,
        file_name: &str,
        total_bytes: u64,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserUploadRequest> {
        let (req, snap) = {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let req = guard.browser_share.submit_upload_request(
                request_id,
                visitor_label,
                session_id,
                vec![file_name.to_string()],
                total_bytes,
                now_unix_ms,
            )?;
            let snap = guard.browser_share.snapshot_at(now_unix_ms);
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
            let snap = guard.browser_share.snapshot_at(now_unix_ms);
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
            let prev_paused = guard
                .transfers
                .get(transfer_id)
                .map(|s| s.status == TransferStatus::Paused)
                .unwrap_or(false);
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
            if session.is_all_chunks_verified() {
                session.status = TransferStatus::Completed;
            }
            session.snapshot(now_unix_ms)
        };
        let _ = self
            .event_tx
            .send(CoreEvent::TransferProgressUpdated { progress: snap });
        Ok(())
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

    /// Marks a transfer as failed/cancelled and emits `TransferFailed`.
    pub fn fail_transfer(&self, transfer_id: &str, user_message: impl Into<String>) {
        let msg = user_message.into();
        let mut extra_events = Vec::new();
        let mut emit_failed_event = true;
        {
            let mut guard = self.inner.lock().expect("core mutex poisoned");
            let failed_status = TransferStatus::Failed {
                user_reason: msg.clone(),
            };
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
                }
            }
            let promoted = guard.queue_scheduler.finish_job(transfer_id, failed_status);
            promote_queued_sessions(&mut guard, &promoted, 0, &mut extra_events);
        }
        self.decision_tx.send_modify(|v| *v = v.wrapping_add(1));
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
                    let changed = if let Some(fid) = file_id {
                        session.paused_files.insert(fid.clone())
                    } else if session.status != TransferStatus::Paused {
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
                    snapshot: guard.browser_share.snapshot_at(now_unix_ms),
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
}

fn sync_local_pairing_ticket(guard: &mut CoreInner, now_unix_ms: u64) {
    let ip = guard
        .local_ips
        .first()
        .cloned()
        .unwrap_or_else(|| "127.0.0.1".to_string());
    let addr = if ip.contains(':') {
        format!("[{ip}]:{}", guard.settings.transfer_port)
    } else {
        format!("{ip}:{}", guard.settings.transfer_port)
    };
    let short_code = guard.browser_share.short_access_code.clone();
    let expires_at = now_unix_ms.saturating_add(7 * 24 * 3_600_000);
    guard.discovery.register_manual_ticket(ManualConnectTicket {
        profile: guard.identity.profile.clone(),
        endpoints: vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: addr,
            rtt_ms: Some(1),
        }],
        short_code,
        expires_at_unix_ms: expires_at,
    });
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
    let encoded_name = percent_encode_uri_component(&guard.identity.profile.display_name);
    format!("nexsend://pair?ip={ip}&port={port}&id={id}&pk={pk}&name={encoded_name}&code={code}")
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

fn build_history_entry(
    session: &TransferSession,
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
        status: TransferStatus::Completed,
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

