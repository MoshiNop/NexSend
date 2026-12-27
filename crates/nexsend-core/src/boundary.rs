//! Clean, stable boundary between `nexsend-core` (the brain) and the thin native UI shells.
//!
//! Commands flow in (`CoreCommand`), events flow out (`CoreEvent`), and OS-gated hardware
//! capabilities are supplied through `PlatformHardwareAdapter`.

use crate::browser_progress::BrowserTransferProgress;
use crate::crypto::{TrustLevel, TrustRecord};
use crate::diagnostics::{DiagnosticProbeInput, DiagnosticReport};
use crate::discovery::{DiscoveredDevice, NetworkInterfaceInfo, VisibilityMode};
use crate::error::CoreResult;
use crate::history::{HistoryEntry, HistoryQuery};
use crate::identity::{DeviceId, DeviceProfile, SasVerification};
use crate::i18n::LocalizedBundle;
use crate::protocol::{ReceiverDecisionChoice, TransferControlAction};
use crate::rooms_and_relay::GroupRoomSession;
use crate::settings::{
    AppSettings, ConflictResolutionPolicy, QuickSaveMode, SendMode, ThemePreference,
};
use crate::transfer::{TransferItemManifest, TransferProgressSnapshot};
use crate::web_share::{
    BrowserShareSnapshot, BrowserShareStatus, BrowserSharedItem, BrowserUploadRequest,
    BrowserVisitorRequest,
};
use serde::{Deserialize, Serialize};

/// Commands sent from a native UI shell (Android Compose, Windows/Linux Tauri) into `nexsend-core`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "command", rename_all = "snake_case")]
#[allow(clippy::large_enum_variant)]
pub enum CoreCommand {
    /// Changes the permanent visibility mode (`Everyone`, `ContactsOnly`, `Hidden`).
    SetVisibilityMode { mode: VisibilityMode },

    /// Turns on "Visible to everyone for 10 minutes" and then returns to the mode chosen before
    /// it (`ContactsOnly` when that was `Everyone`).
    EnableEveryoneForTenMinutes,

    /// Connects to a peer using a 6-character pairing code or scanned QR code.
    ConnectByManualCode { code: String },

    /// Initiates sending one or more items (files, folders, text/clipboard) to one or more target devices.
    SendItemsToDevices {
        target_device_ids: Vec<DeviceId>,
        items: Vec<TransferItemManifest>,
        text_preview: Option<String>,
    },

    /// Accepts, always-accepts, or declines an incoming transfer request.
    RespondToIncomingTransfer {
        transfer_id: String,
        decision: ReceiverDecisionChoice,
    },

    /// Accepts, always-accepts, or declines an incoming transfer request with optional per-transfer
    /// save directory override and accepted file-subset filtering.
    RespondToIncomingTransferWithOptions {
        transfer_id: String,
        decision: ReceiverDecisionChoice,
        #[serde(default)]
        override_save_dir: Option<String>,
        #[serde(default)]
        accepted_file_ids: Option<Vec<String>>,
    },

    /// Reorders a queued outgoing transfer job to the front (`move_to_front = true`) or back of the queue.
    ReorderQueuedTransfer {
        transfer_id: String,
        move_to_front: bool,
    },

    /// Confirms or rejects a pre-transfer SAS pairing verification code on first connection.
    RespondToSasVerification {
        device_id: DeviceId,
        confirmed: bool,
        trust_device: bool,
    },

    /// Pauses, resumes, cancels, or upgrades an active transfer.
    ControlTransfer {
        transfer_id: String,
        action: TransferControlAction,
    },

    /// Removes a completed, cancelled, declined, or failed transfer entry from the active list.
    DismissTransfer { transfer_id: String },

    /// Updates the trust level (`Unknown`, `Trusted`, `MyDevice`, `Blocked`) of a peer.
    SetPeerTrust {
        device_id: DeviceId,
        trust_level: TrustLevel,
    },

    /// Pins or unpins a device as a favorite at the top of the nearby list.
    SetPeerFavorite {
        device_id: DeviceId,
        is_favorite: bool,
    },

    /// Forgets one remembered device: its trust, favorite mark, pinned key and block.
    RemoveTrustRecord { device_id: DeviceId },

    /// Forgets the remembered devices that are not paired, or with `include_paired` those too.
    /// The user's own (`MyDevice`) and blocked devices stay.
    ClearKnownDevices { include_paired: bool },

    /// Controls the embedded Browser Sharing server (`Running`, `Paused`, `Stopped`).
    SetBrowserShareStatus { status: BrowserShareStatus },

    /// Sets or clears the optional PIN code protecting the Browser Sharing page.
    SetBrowserSharePin { pin: Option<String> },

    /// Enables or disables interactive approval for incoming Browser Sharing uploads.
    SetBrowserShareRequireApproval { require_approval: bool },

    /// Enables or disables first-time host approval when a visitor opens the Browser Sharing page.
    SetBrowserShareRequireVisitorApproval { require_approval: bool },

    /// Adds an item to the Browser Sharing download list.
    AddBrowserSharedItem { item: BrowserSharedItem },

    /// Removes an item from the Browser Sharing download list.
    RemoveBrowserSharedItem { item_id: String },

    /// Approves or declines an incoming browser upload request.
    RespondToBrowserUpload {
        request_id: String,
        approve: bool,
        trust_session: bool,
    },

    /// Approves or declines a first-time browser visitor request to open the Web Share portal.
    RespondToBrowserVisitorAccess {
        request_id: String,
        approve: bool,
        trust_session: bool,
    },

    /// Applies updated user settings.
    UpdateSettings { settings: AppSettings },

    /// Deletes a single item from transfer history.
    RemoveHistoryEntry { transfer_id: String },

    /// Clears all transfer history.
    ClearHistory,

    /// Runs connection diagnostics using platform probe data.
    RunDiagnostics { probe: DiagnosticProbeInput },

    /// Notifies the Rust core that the OS network interfaces changed (e.g., joined Wi-Fi or started Hotspot).
    NotifyNetworkChanged {
        interfaces: Vec<NetworkInterfaceInfo>,
    },

    /// Tells whether nobody is looking at the app, so beacons may go out less often.
    SetAppInBackground { in_background: bool },

    /// Toggles Dark, Light, or System theme preference across all UI shells.
    SetThemePreference { theme: ThemePreference },

    /// Chooses the surface palette and/or the accent color. A field left out keeps its value;
    /// an unknown name falls back to the default.
    SetAppearance {
        #[serde(default)]
        skin: Option<String>,
        #[serde(default)]
        accent: Option<String>,
    },

    /// Sends a plain-text snippet, link, or clipboard payload to one or more nearby devices.
    SendTextSnippet {
        target_device_ids: Vec<DeviceId>,
        text_content: String,
    },

    /// Starts a Guided Wi-Fi Hotspot session for high-speed offline transfers without a router.
    StartGuidedHotspot,

    /// Stops an active Guided Wi-Fi Hotspot session.
    StopGuidedHotspot,

    /// Creates or joins a temporary multi-device Group Room using a short room code.
    CreateOrJoinRoom { room_code: String },

    /// Leaves the currently active Group Room.
    LeaveRoom,

    /// Drops a shared file or snippet into the active Group Room for all members.
    DropRoomItem { title: String, size_bytes: u64 },

    /// Updates the device display alias advertised on the network.
    SetDeviceAlias { alias: String },

    /// Generates a random `"Adjective Noun"` device alias for this device.
    GenerateRandomAlias,

    /// Sets the Quick Save behavior (`Off`, `Favorites`, `On`) for incoming transfers.
    SetQuickSaveMode { mode: QuickSaveMode },

    /// Sets how incoming file collisions are handled (`Rename`, `Overwrite`, `SkipIdentical`).
    SetConflictResolutionPolicy { policy: ConflictResolutionPolicy },

    /// Sets the Send Mode (`SingleRecipient`, `MultipleRecipients`, `ShareViaLink`).
    SetSendMode { mode: SendMode },

    /// Updates advanced network parameters (multicast group, ports, VPN filtering, encryption).
    UpdateNetworkConfig {
        multicast_address: String,
        discovery_port: u16,
        transfer_port: u16,
        browser_share_port: u16,
        ignore_vpn: bool,
        encryption_enabled: bool,
    },

    /// Starts, stops, or restarts the local discovery & transfer server.
    SetServerRunning { running: bool },

    /// Regenerates the local Ed25519 cryptographic identity and fingerprint.
    RegenerateIdentity,

    /// Adds a manual IP:Port peer (and optionally pins it as a Favorite) for cross-subnet or Tailscale/VPN transfers.
    AddManualPeer {
        ip_address: String,
        port: u16,
        alias: Option<String>,
        is_favorite: bool,
    },

    /// Adds a file, media item, folder entry, or text snippet to the Send Selection Tray.
    StageSendItem { item: TransferItemManifest },

    /// Removes an item from the Send Selection Tray.
    RemoveStagedItem { file_id: String },

    /// Clears all items from the Send Selection Tray.
    ClearStagedItems,

    /// Pauses all active transfers in the transfer queue.
    PauseAllTransfers,

    /// Resumes all paused transfers in the transfer queue.
    ResumeAllTransfers,

    /// Updates transfer queue options (`Speed boost (Wi-Fi + Data)` and `Auto-close when done`).
    SetTransferOptions {
        speed_boost_enabled: bool,
        auto_close_when_done: bool,
    },

    /// Updates security options (`Encrypt files before send` and `Secure Share (AES-256)`).
    SetSecurityOptions {
        encrypt_files_before_send: bool,
        secure_share_aes256: bool,
    },

    /// Updates Large File Link options (expiry window and password protection).
    SetLargeFileLinkOptions {
        expiry: String,
        password_enabled: bool,
        password: String,
    },

    /// Enables or disables opt-in real-time E2EE clipboard synchronization (`TrustLevel::MyDevice` only).
    SetClipboardSyncEnabled { enabled: bool },

    /// Pushes a clipboard text update to all online `TrustLevel::MyDevice` peers.
    PushClipboardToMyDevices { text_content: String },

    /// Incrementally synchronizes only new/modified files in `folder_path` to `target_device_id`.
    SyncFolderDelta {
        target_device_id: DeviceId,
        folder_path: String,
    },

    /// Queues files/folders for automatic delivery as soon as a paired (`Trusted` / `MyDevice`) peer comes online.
    QueueForOfflinePeer {
        target_device_id: DeviceId,
        paths: Vec<String>,
    },

    /// Configures LocalSend v2/HTTPS interoperability and optional PIN verification.
    #[serde(rename = "set_localsend_compat", alias = "set_local_send_compat")]
    SetLocalSendCompat {
        enabled: bool,
        pin: Option<String>,
    },

    /// Enables or configures PairDrop signaling / WebRTC interoperability.
    #[serde(rename = "set_pairdrop_compat", alias = "set_pair_drop_compat")]
    SetPairDropCompat {
        enabled: bool,
        server_url: Option<String>,
    },

    /// Turns Quick Share compatibility on or off.
    #[serde(rename = "set_quickshare_compat", alias = "set_quick_share_compat")]
    SetQuickShareCompat { enabled: bool },

    /// Makes a QR code that lets an Android phone show itself to this device.
    #[serde(rename = "quickshare_show_qr", alias = "quick_share_show_qr")]
    QuickShareShowQr,

    /// Generates a 6-digit PairDrop pairing key to trust a PairDrop browser or peer.
    #[serde(rename = "pairdrop_initiate_pair", alias = "pair_drop_initiate_pair")]
    PairDropInitiatePair,

    /// Joins a 6-digit PairDrop pairing key shown on another PairDrop device.
    #[serde(rename = "pairdrop_join_pair_key", alias = "pair_drop_join_pair_key")]
    PairDropJoinPairKey { pair_key: String },

    /// Cancels an active pending PairDrop 6-digit pairing request.
    #[serde(rename = "pairdrop_cancel_pair", alias = "pair_drop_cancel_pair")]
    PairDropCancelPair,

    /// Creates or joins a 5-letter PairDrop temporary public room.
    #[serde(rename = "pairdrop_join_public_room", alias = "pair_drop_join_public_room")]
    PairDropJoinPublicRoom { room_id: Option<String> },

    /// Leaves the active PairDrop public room.
    #[serde(rename = "pairdrop_leave_public_room", alias = "pair_drop_leave_public_room")]
    PairDropLeavePublicRoom,

    /// Removes a persisted PairDrop paired room secret.
    #[serde(rename = "pairdrop_unpair_secret", alias = "pair_drop_unpair_secret")]
    PairDropUnpairSecret { room_secret: String },

    /// Triggers an immediate compatibility peer refresh/scan (LocalSend multicast + subnet fallback & PairDrop).
    ScanCompatPeers,

    /// Supplies or cancels the ephemeral PIN requested by a remote LocalSend receiver (HTTP 401).
    #[serde(rename = "respond_to_localsend_pin", alias = "respond_to_local_send_pin")]
    RespondToLocalSendPin {
        transfer_id: String,
        #[serde(default)]
        pin: Option<String>,
    },
}

/// Events emitted from `nexsend-core` to subscribed UI shells.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum CoreEvent {
    /// A nearby device appeared or its connection quality / metadata changed.
    DeviceDiscoveredOrUpdated { device: DiscoveredDevice },

    /// A nearby device went offline or left range.
    DeviceLost { device_id: DeviceId },

    /// Visibility mode or 10-minute countdown timer changed.
    VisibilityChanged {
        effective_mode: VisibilityMode,
        remaining_timer_secs: Option<u64>,
    },

    /// First-time pairing requires the user to verify a 6-digit code / 4-emoji SAS sequence.
    SasPairingVerificationRequired {
        peer_profile: DeviceProfile,
        sas: SasVerification,
    },

    /// Another device wants to send files/folders/text and needs receiver consent.
    IncomingTransferRequest {
        transfer_id: String,
        sender: DeviceProfile,
        items: Vec<TransferItemManifest>,
        total_bytes: u64,
        text_preview: Option<String>,
        sas: Option<SasVerification>,
    },

    /// Live progress update for an active transfer (speed, ETA, transport status, chunk count).
    TransferProgressUpdated { progress: TransferProgressSnapshot },

    /// A transfer finished and passed full-file BLAKE3 integrity verification.
    TransferCompleted {
        transfer_id: String,
        history_entry: HistoryEntry,
    },

    /// A transfer was declined, cancelled, or failed with a plain-language explanation.
    TransferFailed {
        transfer_id: String,
        user_message: String,
    },

    /// Browser Sharing state, URL, QR code, or shared item list changed.
    BrowserShareUpdated { snapshot: BrowserShareSnapshot },

    /// Live byte progress of a browser upload or download through the Web Share portal.
    BrowserTransferProgress { progress: BrowserTransferProgress },

    /// A browser visitor requested to upload files to this device.
    BrowserUploadApprovalRequested { request: BrowserUploadRequest },

    /// A browser visitor opened the Web Share portal for the first time and needs host approval.
    BrowserVisitorApprovalRequested { request: BrowserVisitorRequest },

    /// An instant text/link snippet was received from a browser visitor or nearby peer.
    IncomingTextReceived {
        sender_name: String,
        text_content: String,
        saved_path: Option<String>,
        received_unix_ms: u64,
    },

    /// User settings were updated.
    SettingsUpdated { settings: AppSettings },

    /// Self-service diagnostic report completed.
    DiagnosticReportReady { report: DiagnosticReport },

    /// An authenticated `MyDevice` peer synchronized its clipboard text end-to-end encrypted.
    ClipboardSynced {
        sender_id: DeviceId,
        sender_name: String,
        text_content: String,
    },

    /// Friendly error notification for the UI banner/toast.
    ErrorBanner { user_message: String },

    /// Live PairDrop interoperability status (signaling connection, room, 6-digit pairing key).
    #[serde(rename = "pairdrop_status_updated", alias = "pair_drop_status_updated")]
    PairDropStatusUpdated { status: PairDropStatusSnapshot },

    /// The connection to the relay server came up, went down or failed.
    RelayStatusChanged { status: RelayConnectionStatus },

    /// A remote LocalSend receiver returned HTTP 401 and requires a PIN for this transfer.
    #[serde(rename = "localsend_pin_required", alias = "local_send_pin_required")]
    LocalSendPinRequired {
        transfer_id: String,
        peer_device_id: String,
        peer_display_name: String,
        invalid_attempt: bool,
    },
}

/// Active outbound LocalSend transfer waiting for the user to enter the receiver's PIN.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PendingLocalSendPinPrompt {
    pub transfer_id: String,
    pub peer_device_id: String,
    pub peer_display_name: String,
    pub invalid_attempt: bool,
}

/// Live status of the PairDrop WebSocket signaling + WebRTC/WS compatibility adapter.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairDropStatusSnapshot {
    pub enabled: bool,
    pub connected: bool,
    pub server_url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub peer_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub display_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub active_pair_key: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub public_room_id: Option<String>,
    pub paired_room_count: usize,
    pub ws_fallback: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub last_error: Option<String>,
}

/// How far this device got with the relay server the user configured.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RelayConnectionPhase {
    /// The relay is switched off.
    #[default]
    Off,
    Connecting,
    Connected,
    /// Not connected. Attempts go on in the background unless the address itself is unusable.
    Failed,
}

/// Live state of the relay connection, for the relay settings screens.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RelayConnectionStatus {
    pub phase: RelayConnectionPhase,
    /// Why the connection failed, in plain language.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
}

/// Full atomic state snapshot so any UI screen can render immediately on mount or resume.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CoreStateSnapshot {
    #[serde(default)]
    pub revision: u64,
    pub local_profile: DeviceProfile,
    pub effective_visibility: VisibilityMode,
    pub visibility_timer_remaining_secs: Option<u64>,
    pub nearby_devices: Vec<DiscoveredDevice>,
    pub active_transfers: Vec<TransferProgressSnapshot>,
    pub browser_share: BrowserShareSnapshot,
    pub trusted_devices: Vec<TrustRecord>,
    pub history: Vec<HistoryEntry>,
    pub settings: AppSettings,
    pub active_hotspot: Option<HotspotCredentials>,
    pub active_room: Option<GroupRoomSession>,
    pub server_running: bool,
    pub local_ips: Vec<String>,
    #[serde(default)]
    pub local_pairing_uri: String,
    pub staged_send_items: Vec<TransferItemManifest>,
    /// Files kept for paired devices that are away. They must stay on disk until delivered.
    #[serde(default)]
    pub offline_deliveries: Vec<crate::queue::PendingOfflineDelivery>,
    pub localized_bundle: LocalizedBundle,
    #[serde(default)]
    pub pairdrop_status: PairDropStatusSnapshot,
    #[serde(default)]
    pub relay_status: RelayConnectionStatus,
    #[serde(default)]
    pub pending_localsend_pin_prompts: Vec<PendingLocalSendPinPrompt>,
    /// Content of the Quick Share QR code while one is valid.
    #[serde(default)]
    pub quickshare_qr_url: Option<String>,
}

/// Hotspot credentials created by the OS hardware adapter when entering Guided Hotspot Mode.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HotspotCredentials {
    pub ssid: String,
    pub passphrase: String,
    pub gateway_ip: String,
    pub wifi_qr_string: String,
}

/// Trait implemented by thin OS-native hardware adapters (Android Kotlin via UniFFI, Windows/Linux native)
/// for capabilities where the OS requires a platform API.
pub trait PlatformHardwareAdapter: Send + Sync {
    /// Acquires or releases the Android `WifiManager.MulticastLock` (no-op on desktop).
    fn set_multicast_lock(&self, enabled: bool) -> CoreResult<()>;

    /// Starts or stops Bluetooth Low Energy beacon advertising and scanning.
    fn set_ble_discovery(&self, enabled: bool, payload_bytes: &[u8]) -> CoreResult<()>;

    /// Starts a local Wi-Fi Hotspot for high-speed offline sharing and returns its credentials.
    fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials>;

    /// Stops a previously created local Wi-Fi Hotspot.
    fn stop_local_hotspot(&self) -> CoreResult<()>;

    /// Queries free available disk space in bytes for the target save directory.
    fn query_available_storage_bytes(&self, path: &str) -> CoreResult<u64>;
}

/// Default no-op hardware adapter used in headless tests and on platforms before native adapters attach.
#[derive(Debug, Default)]
pub struct NoopHardwareAdapter;

impl PlatformHardwareAdapter for NoopHardwareAdapter {
    fn set_multicast_lock(&self, _enabled: bool) -> CoreResult<()> {
        Ok(())
    }

    fn set_ble_discovery(&self, _enabled: bool, _payload_bytes: &[u8]) -> CoreResult<()> {
        Ok(())
    }

    fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials> {
        let ssid = format!("NexSend-{}", rand::random::<u16>());
        let pass = format!("{:08}", rand::random::<u32>() % 100_000_000);
        let qr = format!("WIFI:T:WPA;S:{ssid};P:{pass};;");
        Ok(HotspotCredentials {
            ssid,
            passphrase: pass,
            gateway_ip: "192.168.49.1".to_string(),
            wifi_qr_string: qr,
        })
    }

    fn stop_local_hotspot(&self) -> CoreResult<()> {
        Ok(())
    }

    fn query_available_storage_bytes(&self, _path: &str) -> CoreResult<u64> {
        // Default 100 GiB in headless/mock mode
        Ok(100 * 1024 * 1024 * 1024)
    }
}

/// Simple helper for querying history from the UI boundary.
pub type HistoryFilter = HistoryQuery;

