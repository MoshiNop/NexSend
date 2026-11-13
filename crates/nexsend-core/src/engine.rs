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
};
use crate::error::{CoreError, CoreResult};
use crate::history::{HistoryEntry, HistoryQuery, HistoryStore};
use crate::identity::{
    derive_sas_verification, DeviceFormFactor, DevicePlatform, DeviceProfile, LocalDeviceIdentity,
};
use crate::persistence::{PersistedCoreState, StatePersistenceManager};
use crate::protocol::{ReceiverDecisionChoice, TransferControlAction};
use crate::rooms_and_relay::{GroupRoomSession, RoomDroppedItem};
use crate::settings::{generate_random_alias, AppSettings, QuickSaveMode};
use crate::transfer::{
    sanitize_relative_path, verify_sufficient_storage, TransferContentKind, TransferDirection,
    TransferItemManifest, TransferSession, TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind, TransportManager};
use crate::web_share::BrowserShareController;
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};
use tokio::sync::broadcast;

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
    transfer_counter: u64,
    active_hotspot: Option<HotspotCredentials>,
    active_room: Option<GroupRoomSession>,
    server_running: bool,
    local_ips: Vec<String>,
    staged_send_items: Vec<TransferItemManifest>,
}

/// Thread-safe handle to the shared NexSend Rust brain.
#[derive(Clone)]
pub struct NexSendCore {
    inner: Arc<Mutex<CoreInner>>,
    hardware: Arc<dyn PlatformHardwareAdapter>,
    event_tx: broadcast::Sender<CoreEvent>,
}

impl NexSendCore {
    /// Creates a new `NexSendCore` instance with default or restored settings and a hardware adapter.
    pub fn new(
        settings: AppSettings,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
        initial_lan_ip: impl Into<String>,
        hardware: Option<Arc<dyn PlatformHardwareAdapter>>,
    ) -> Self {
        let lan_ip_str = initial_lan_ip.into();
        let identity = LocalDeviceIdentity::generate(
            &settings.device_name,
            &settings.avatar_icon,
            form_factor,
            platform,
        );
        let discovery = DiscoveryRegistry::new(settings.visibility_mode);
        let browser_share = BrowserShareController::new(
            lan_ip_str.clone(),
            settings.browser_share_port,
            settings.browser_share_auto_start,
        );
        let hardware_adapter: Arc<dyn PlatformHardwareAdapter> =
            hardware.unwrap_or_else(|| Arc::new(NoopHardwareAdapter));

        // Acquire multicast lock on startup if visible
        let _ = hardware_adapter.set_multicast_lock(true);

        let (event_tx, _) = broadcast::channel(256);

        let inner = CoreInner {
            identity,
            settings,
            trust_store: TrustStore::new(),
            rate_limiter: PeerRateLimiter::new(10, 10_000), // Max 10 offers per 10 seconds per peer
            discovery,
            transport_manager: TransportManager::default(),
            transfers: BTreeMap::new(),
            browser_share,
            history: HistoryStore::new(),
            transfer_counter: 0,
            active_hotspot: None,
            active_room: None,
            server_running: true,
            local_ips: vec![lan_ip_str],
            staged_send_items: Vec::new(),
        };

        Self {
            inner: Arc::new(Mutex::new(inner)),
            hardware: hardware_adapter,
            event_tx,
        }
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
            let discovery = DiscoveryRegistry::new(persisted.settings.visibility_mode);
            let browser_share = BrowserShareController::new(
                lan_ip.clone(),
                persisted.settings.browser_share_port,
                persisted.settings.browser_share_auto_start,
            );
            let hardware_adapter: Arc<dyn PlatformHardwareAdapter> =
                hardware.unwrap_or_else(|| Arc::new(NoopHardwareAdapter));
            let _ = hardware_adapter.set_multicast_lock(true);
            let (event_tx, _) = broadcast::channel(256);

            let inner = CoreInner {
                identity,
                settings: persisted.settings,
                trust_store: persisted.trust_store,
                rate_limiter: PeerRateLimiter::new(10, 10_000),
                discovery,
                transport_manager: TransportManager::default(),
                transfers: BTreeMap::new(),
                browser_share,
                history: persisted.history,
                transfer_counter: 0,
                active_hotspot: None,
                active_room: None,
                server_running: true,
                local_ips: vec![lan_ip],
                staged_send_items: Vec::new(),
            };

            Ok(Self {
                inner: Arc::new(Mutex::new(inner)),
                hardware: hardware_adapter,
                event_tx,
            })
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
        let browser_share = guard.browser_share.snapshot();
        let trusted_devices = guard.trust_store.all_records();
        let history = guard.history.query(&HistoryQuery::default());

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
            staged_send_items: guard.staged_send_items.clone(),
        }
    }

    /// Dispatches a `CoreCommand` from a UI shell and returns all `CoreEvent`s produced.
    pub fn dispatch(&self, command: CoreCommand, now_unix_ms: u64) -> CoreResult<Vec<CoreEvent>> {
        let mut events = Vec::new();
        let mut guard = self.inner.lock().expect("core mutex poisoned");

        match command {
            CoreCommand::SetVisibilityMode { mode } => {
                guard.discovery.set_visibility_mode(mode);
                guard.settings.visibility_mode = mode;
                events.push(CoreEvent::VisibilityChanged {
                    effective_mode: guard.discovery.effective_visibility(now_unix_ms),
                    remaining_timer_secs: None,
                });
            }

            CoreCommand::EnableEveryoneForTenMinutes => {
                guard.discovery.enable_everyone_for_ten_minutes(now_unix_ms);
                events.push(CoreEvent::VisibilityChanged {
                    effective_mode: guard.discovery.effective_visibility(now_unix_ms),
                    remaining_timer_secs: guard
                        .discovery
                        .temporary_timer_remaining_secs(now_unix_ms),
                });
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
                    return Err(CoreError::InvalidConfiguration {
                        reason: "Select at least one nearby device to send to.".to_string(),
                    });
                }
                for item in &items {
                    sanitize_relative_path(&item.relative_path)?;
                }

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
            }

            CoreCommand::ControlTransfer {
                transfer_id,
                action,
            } => {
                let session = guard.transfers.get_mut(&transfer_id).ok_or_else(|| {
                    CoreError::TransferNotFound {
                        transfer_id: transfer_id.clone(),
                    }
                })?;

                match action {
                    TransferControlAction::Pause { file_id } => {
                        if let Some(fid) = file_id {
                            session.paused_files.insert(fid);
                        } else {
                            session.status = TransferStatus::Paused;
                        }
                        events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                    TransferControlAction::Resume { file_id } => {
                        if let Some(fid) = file_id {
                            session.paused_files.remove(&fid);
                        } else {
                            session.status = TransferStatus::InProgress;
                        }
                        events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                    TransferControlAction::Cancel { reason } => {
                        session.status = TransferStatus::Cancelled;
                        events.push(CoreEvent::TransferFailed {
                            transfer_id,
                            user_message: format!("Transfer cancelled: {reason}"),
                        });
                    }
                    TransferControlAction::SwitchTransport { new_endpoint } => {
                        session.active_transport = new_endpoint.kind;
                        events.push(CoreEvent::TransferProgressUpdated {
                            progress: session.snapshot(now_unix_ms),
                        });
                    }
                }
            }

            CoreCommand::SetPeerTrust {
                device_id,
                trust_level,
            } => {
                guard
                    .trust_store
                    .set_trust_level(&device_id, trust_level)?;
                if trust_level == TrustLevel::Blocked {
                    if guard.discovery.remove_peer(&device_id).is_some() {
                        events.push(CoreEvent::DeviceLost { device_id });
                    }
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
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::SetBrowserSharePin { pin } => {
                guard.browser_share.set_pin_code(pin)?;
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::AddBrowserSharedItem { item } => {
                guard.browser_share.add_shared_item(item);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::RemoveBrowserSharedItem { item_id } => {
                guard.browser_share.remove_shared_item(&item_id);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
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
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::UpdateSettings { settings } => {
                guard.identity.profile.display_name = settings.device_name.clone();
                guard.identity.profile.avatar_icon = settings.avatar_icon.clone();
                guard.discovery.set_visibility_mode(settings.visibility_mode);
                guard.browser_share.require_upload_approval =
                    settings.browser_share_require_upload_approval;
                guard.settings = settings.clone();
                events.push(CoreEvent::SettingsUpdated { settings });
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
                    events.push(CoreEvent::BrowserShareUpdated {
                        snapshot: guard.browser_share.snapshot(),
                    });
                }
            }

            CoreCommand::SetThemePreference { theme } => {
                guard.settings.theme = theme;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SendTextSnippet {
                target_device_ids,
                text_content,
            } => {
                if target_device_ids.is_empty() || text_content.trim().is_empty() {
                    return Err(CoreError::InvalidConfiguration {
                        reason: "Provide non-empty text and at least one target device.".to_string(),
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
                    guard.transfer_counter += 1;
                    let transfer_id = format!("tx-{}-{now_unix_ms}", guard.transfer_counter);
                    let mut session = TransferSession::new(
                        &transfer_id,
                        &peer.profile.device_id,
                        &peer.profile.display_name,
                        TransferDirection::Sending,
                        best_ep.kind,
                        vec![manifest.clone()],
                    );
                    session.status = TransferStatus::Completed;
                    let snap = session.snapshot(now_unix_ms);
                    guard.transfers.insert(transfer_id.clone(), session);
                    let entry = HistoryEntry {
                        transfer_id: transfer_id.clone(),
                        peer_device_id: peer.profile.device_id,
                        peer_display_name: peer.profile.display_name,
                        direction: TransferDirection::Sending,
                        primary_kind: TransferContentKind::TextOrLink,
                        file_names: vec![text_content.chars().take(60).collect()],
                        saved_paths: Vec::new(),
                        total_bytes: raw_bytes.len() as u64,
                        status: TransferStatus::Completed,
                        timestamp_unix_ms: now_unix_ms,
                    };
                    let no_hist = guard.settings.privacy_no_history_mode;
                    guard.history.record(entry.clone(), no_hist);
                    events.push(CoreEvent::TransferProgressUpdated { progress: snap });
                    events.push(CoreEvent::TransferCompleted {
                        transfer_id,
                        history_entry: entry,
                    });
                }
            }

            CoreCommand::StartGuidedHotspot => {
                let creds = self.hardware.start_local_hotspot()?;
                guard
                    .browser_share
                    .update_network_address(creds.gateway_ip.clone(), None);
                guard.active_hotspot = Some(creds);
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::StopGuidedHotspot => {
                let _ = self.hardware.stop_local_hotspot();
                guard.active_hotspot = None;
            }

            CoreCommand::CreateOrJoinRoom { room_code } => {
                let trimmed = room_code.trim().to_uppercase();
                if trimmed.len() < 4 {
                    return Err(CoreError::InvalidPairingCode);
                }
                let mut room = GroupRoomSession::create(trimmed, guard.identity.profile.clone());
                for peer in guard.discovery.sorted_peers().into_iter().take(4) {
                    room.join_member(peer.profile);
                }
                guard.active_room = Some(room);
            }

            CoreCommand::LeaveRoom => {
                guard.active_room = None;
            }

            CoreCommand::DropRoomItem { title, size_bytes } => {
                let local_profile = guard.identity.profile.clone();
                if let Some(room) = guard.active_room.as_mut() {
                    let item = RoomDroppedItem {
                        item_id: format!("room-item-{now_unix_ms}"),
                        sender_id: local_profile.device_id,
                        sender_name: local_profile.display_name,
                        title: title.clone(),
                        size_bytes,
                        blake3_hex: compute_blake3_hex(title.as_bytes()),
                    };
                    let _ = room.drop_item_for_all(item);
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
                let current_ip = guard
                    .local_ips
                    .first()
                    .cloned()
                    .unwrap_or_else(|| "127.0.0.1".to_string());
                guard
                    .browser_share
                    .update_network_address(current_ip, Some(browser_share_port));
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
            }

            CoreCommand::SetServerRunning { running } => {
                guard.server_running = running;
                let _ = self.hardware.set_multicast_lock(running);
            }

            CoreCommand::RegenerateIdentity => {
                let name = guard.settings.device_name.clone();
                let icon = guard.settings.avatar_icon.clone();
                let ff = guard.identity.profile.form_factor;
                let pf = guard.identity.profile.platform;
                guard.identity = LocalDeviceIdentity::generate(&name, &icon, ff, pf);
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
                if let Some(mut dev) = discovery.record_peer_observation(
                    synthetic.profile,
                    DiscoveryMethod::ManualCodeOrQr,
                    vec![ep],
                    trust_store,
                    now_unix_ms,
                ) {
                    if is_favorite {
                        let _ = trust_store.set_favorite(&dev_id, true);
                        let _ = trust_store.set_trust_level(&dev_id, TrustLevel::Trusted);
                        dev.is_favorite = true;
                        dev.trust_level = TrustLevel::Trusted;
                    }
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
                encrypt_files_before_send,
                secure_share_aes256,
            } => {
                guard.settings.encrypt_files_before_send = encrypt_files_before_send;
                guard.settings.encryption_enabled = encrypt_files_before_send;
                guard.settings.secure_share_aes256 = secure_share_aes256;
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
            }

            CoreCommand::SetLargeFileLinkOptions {
                expiry,
                password_enabled,
                password,
            } => {
                guard.settings.large_file_link_expiry = expiry;
                guard.settings.large_file_link_password_enabled = password_enabled;
                guard.settings.large_file_link_password = password.clone();
                let pin_opt = if password_enabled && !password.trim().is_empty() {
                    Some(password.trim().to_string())
                } else {
                    None
                };
                let _ = guard.browser_share.set_pin_code(pin_opt);
                events.push(CoreEvent::SettingsUpdated {
                    settings: guard.settings.clone(),
                });
                events.push(CoreEvent::BrowserShareUpdated {
                    snapshot: guard.browser_share.snapshot(),
                });
            }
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

    /// Handles an incoming transfer offer from a remote peer:
    /// 1. Rejects blocked peers and enforces rate limits.
    /// 2. Sanitizes every relative path.
    /// 3. Checks available disk space via the `PlatformHardwareAdapter`.
    /// 4. Auto-accepts if the peer is trusted/`MyDevice` and under the size limit; otherwise emits `IncomingTransferRequest`.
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
        let mut guard = self.inner.lock().expect("core mutex poisoned");

        if guard.trust_store.is_blocked(&sender.device_id) {
            return Err(CoreError::DeviceBlocked {
                device_id: sender.device_id,
            });
        }

        guard
            .rate_limiter
            .check_and_record(&sender.device_id, now_unix_ms)?;

        let mut total_bytes = 0u64;
        for item in &items {
            sanitize_relative_path(&item.relative_path)?;
            total_bytes = total_bytes.saturating_add(item.size_bytes);
        }

        let free_bytes = self
            .hardware
            .query_available_storage_bytes(&guard.settings.save_rules.default_download_dir)?;
        verify_sufficient_storage(total_bytes, free_bytes)?;

        guard.trust_store.upsert_peer(sender.clone(), now_unix_ms);
        let trust_level = guard.trust_store.trust_level(&sender.device_id);
        let max_auto_bytes = guard
            .settings
            .auto_accept_max_size_mb
            .saturating_mul(1024 * 1024);

        let should_auto_accept = if guard.settings.quick_save_mode == QuickSaveMode::On {
            total_bytes <= max_auto_bytes
        } else {
            match trust_level {
                TrustLevel::MyDevice => guard.settings.auto_accept_my_devices,
                TrustLevel::Trusted => {
                    guard.settings.auto_accept_trusted_devices && total_bytes <= max_auto_bytes
                }
                TrustLevel::Unknown | TrustLevel::Blocked => false,
            }
        };

        let tid = transfer_id.into();
        let mut session = TransferSession::new(
            &tid,
            &sender.device_id,
            &sender.display_name,
            TransferDirection::Receiving,
            transport,
            items.clone(),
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
        let mut guard = self.inner.lock().expect("core mutex poisoned");
        let privacy_no_history = guard.settings.privacy_no_history_mode;

        let (snap, completed_entry) = {
            let session = guard.transfers.get_mut(transfer_id).ok_or_else(|| {
                CoreError::TransferNotFound {
                    transfer_id: transfer_id.to_string(),
                }
            })?;

            session.verify_and_mark_chunk(file_id, chunk_index, chunk_bytes, expected_blake3_hex)?;
            let snap = session.snapshot(now_unix_ms);

            let entry = if session.status == TransferStatus::Completed {
                Some(HistoryEntry {
                    transfer_id: session.transfer_id.clone(),
                    peer_device_id: session.peer_device_id.clone(),
                    peer_display_name: session.peer_display_name.clone(),
                    direction: session.direction,
                    primary_kind: session
                        .items
                        .first()
                        .map(|i| i.content_kind)
                        .unwrap_or(TransferContentKind::File),
                    file_names: session
                        .items
                        .iter()
                        .map(|i| i.relative_path.clone())
                        .collect(),
                    saved_paths: session
                        .items
                        .iter()
                        .map(|i| i.relative_path.clone())
                        .collect(),
                    total_bytes: session.total_bytes,
                    status: TransferStatus::Completed,
                    timestamp_unix_ms: now_unix_ms,
                })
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
        }

        for ev in &events {
            let _ = self.event_tx.send(ev.clone());
        }
        Ok(events)
    }
}

