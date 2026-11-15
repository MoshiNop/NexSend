/**
 * Typed IPC bridge matching `nexsend_core::boundary::{CoreCommand, CoreEvent, CoreStateSnapshot}`
 * and desktop Tauri v2 OS utility commands.
 */

export type VisibilityMode = "Everyone" | "ContactsOnly" | "Hidden";
export type ThemePreference = "System" | "Light" | "Dark" | "Amoled";
export type QuickSaveMode = "Off" | "Favorites" | "On";
export type ConflictResolutionPolicy = "Rename" | "Overwrite" | "SkipIdentical";
export type SendMode = "SingleRecipient" | "MultipleRecipients" | "ShareViaLink";
export type TrustLevel = "Unknown" | "Trusted" | "MyDevice" | "Blocked";
export type TransportKind = "Lan" | "WifiDirect" | "Hotspot" | "Relay" | "Bluetooth";
export type DeviceFormFactor = "Phone" | "Tablet" | "Laptop" | "Desktop" | "Browser" | "Tv";
export type DevicePlatform = "Android" | "Windows" | "Linux" | "Browser" | "MacOs" | "Ios" | "ChromeOs";
export type BrowserShareStatus = "Running" | "Paused" | "Stopped";
export type TransferContentKind = "File" | "FolderItem" | "PhotoOrVideo" | "TextOrLink" | "Clipboard";
export type TransferDirection = "Sending" | "Receiving";
export type ReceiverDecisionChoice = "Accept" | "AlwaysAcceptFromDevice" | "Decline";
export type TransferStatus =
  | "Queued"
  | "AwaitingReceiverApproval"
  | "InProgress"
  | "Paused"
  | "VerifyingIntegrity"
  | "Completed"
  | "Declined"
  | "Cancelled"
  | { Failed: { user_reason: string } };

export interface DeviceProfile {
  device_id: string;
  display_name: string;
  avatar_icon: string;
  form_factor: DeviceFormFactor;
  platform: DevicePlatform;
  public_key_hex: string;
}

export interface TransportEndpoint {
  kind: TransportKind;
  address: string;
  rtt_ms: number | null;
}

export interface DiscoveredDevice {
  profile: DeviceProfile;
  trust_level: TrustLevel;
  is_favorite: boolean;
  endpoints: TransportEndpoint[];
  best_transport: TransportKind | null;
  discovery_methods?: string[];
  connection_quality_label: string;
  last_seen_unix_ms: number;
}

export interface TransferItemManifest {
  file_id: string;
  relative_path: string;
  size_bytes: number;
  mime_type: string;
  content_kind: TransferContentKind;
  total_chunks: number;
  full_file_blake3_hex: string;
  thumbnail_base64: string | null;
  is_executable_warning: boolean;
}

export interface SasVerification {
  digits: string;
  emojis: string[];
}

export interface TransferProgressSnapshot {
  transfer_id: string;
  peer_device_id: string;
  peer_display_name: string;
  direction: TransferDirection;
  status: TransferStatus;
  active_transport: TransportKind;
  transport_status_text: string;
  bytes_transferred: number;
  total_bytes: number;
  smoothed_bytes_per_sec: number;
  estimated_remaining_secs: number | null;
  files_completed: number;
  total_files: number;
}

export interface BrowserSharedItem {
  item_id: string;
  display_name: string;
  local_path: string;
  size_bytes: number;
  mime_type: string;
  is_folder: boolean;
}

export interface BrowserUploadRequest {
  request_id: string;
  visitor_label: string;
  session_id: string;
  file_names: string[];
  total_bytes: number;
  approved: boolean | null;
}

export interface BrowserVisitorRequest {
  request_id: string;
  visitor_label: string;
  session_id: string;
  approved: boolean | null;
}

export interface BrowserShareSnapshot {
  status: BrowserShareStatus;
  local_ip: string;
  port: number;
  url: string;
  qr_payload: string;
  short_access_code: string;
  pin_code: string | null;
  require_upload_approval: boolean;
  require_visitor_approval?: boolean;
  has_approved_visitor?: boolean;
  expiry_mode?: string;
  expires_at_unix_ms?: number | null;
  link_expired?: boolean;
  shared_items: BrowserSharedItem[];
  pending_uploads?: BrowserUploadRequest[];
  pending_visitors?: BrowserVisitorRequest[];
}

export interface TrustRecord {
  profile: DeviceProfile;
  trust_level: TrustLevel;
  is_favorite: boolean;
  auto_accept_max_bytes: number | null;
  first_seen_unix_ms: number;
  last_seen_unix_ms: number;
}

export interface HistoryEntry {
  transfer_id: string;
  peer_device_id: string;
  peer_display_name: string;
  direction: TransferDirection;
  primary_kind: TransferContentKind;
  file_names: string[];
  saved_paths: string[];
  total_bytes: number;
  status?: TransferStatus;
  timestamp_unix_ms: number;
}

export interface GroupRoomSession {
  room_code: string;
  host_device_id?: string;
  members: Record<string, DeviceProfile>;
  dropped_items: {
    item_id: string;
    sender_id?: string;
    sender_name: string;
    title: string;
    size_bytes: number;
    blake3_hex?: string;
  }[];
}

export interface SaveLocationRules {
  default_download_dir: string;
  route_images_to_pictures: boolean;
  route_videos_to_videos: boolean;
  route_documents_to_documents: boolean;
  route_audio_to_music: boolean;
  create_per_sender_subfolder: boolean;
}

export type DiagnosticSeverity = "Healthy" | "Warning" | "ActionRequired";

export interface DiagnosticFinding {
  check_id: string;
  title: string;
  severity: DiagnosticSeverity;
  plain_explanation: string;
  suggested_fix: string | null;
}

export interface DiagnosticReport {
  overall_healthy: boolean;
  findings: DiagnosticFinding[];
  privacy_scrubbed_log: string;
}

export interface AppSettings {
  device_name: string;
  avatar_icon: string;
  visibility_mode: VisibilityMode;
  save_rules: SaveLocationRules;
  ignore_virtual_vpn_interfaces: boolean;
  discovery_port: number;
  transfer_port: number;
  multicast_address: string;
  quick_save_mode: QuickSaveMode;
  conflict_resolution_policy?: ConflictResolutionPolicy;
  send_mode: SendMode;
  encryption_enabled: boolean;
  speed_boost_enabled: boolean;
  auto_close_when_done: boolean;
  encrypt_files_before_send: boolean;
  secure_share_aes256: boolean;
  large_file_link_expiry: string;
  large_file_link_password_enabled: boolean;
  large_file_link_password: string;
  browser_share_port: number;
  browser_share_require_upload_approval?: boolean;
  locale_code?: string;
  theme: ThemePreference;
}

export interface LocalizedBundle {
  locale_code: string;
  is_rtl: boolean;
  strings: Record<string, string>;
}

export interface CoreStateSnapshot {
  local_profile: DeviceProfile;
  effective_visibility: VisibilityMode;
  visibility_timer_remaining_secs: number | null;
  nearby_devices: DiscoveredDevice[];
  active_transfers: TransferProgressSnapshot[];
  browser_share: BrowserShareSnapshot;
  trusted_devices?: TrustRecord[];
  history: HistoryEntry[];
  settings: AppSettings;
  active_hotspot: { ssid: string; passphrase: string; gateway_ip: string; wifi_qr_string: string } | null;
  active_room: GroupRoomSession | null;
  server_running: boolean;
  local_ips: string[];
  staged_send_items: TransferItemManifest[];
  localized_bundle?: LocalizedBundle;
}

export interface SnapshotWithQr {
  snapshot: CoreStateSnapshot;
  qr_svg: string;
  pairing_uri: string;
}

export interface VaultItem {
  id: string;
  name: string;
  size_bytes: number;
  locked_at: string;
}

export interface TrashItem {
  id: string;
  name: string;
  original_path: string;
  size_bytes: number;
  deleted_at: string;
}

export interface DesktopFileEntry {
  name: string;
  path: string;
  size_bytes: number;
  category: "Photos" | "Videos" | "Audio" | "Documents" | "Apps" | "Archived" | "Other";
  modified_ms: number;
}

export interface DesktopStorageReport {
  total_bytes: number;
  free_bytes: number;
  used_bytes: number;
  downloads_bytes: number;
  category_bytes: Record<string, number>;
}

export type SasPairingPrompt = {
  peer_profile: DeviceProfile;
  sas: SasVerification;
};

export type IncomingTransferPrompt = {
  transfer_id: string;
  sender: DeviceProfile;
  items: TransferItemManifest[];
  total_bytes: number;
  text_preview: string | null;
  sas: SasVerification | null;
};

export type CoreEvent =
  | { event: "device_discovered_or_updated"; device: DiscoveredDevice }
  | { event: "device_lost"; device_id: string }
  | { event: "visibility_changed"; effective_mode: VisibilityMode; remaining_timer_secs: number | null }
  | { event: "sas_pairing_verification_required"; peer_profile: DeviceProfile; sas: SasVerification }
  | { event: "incoming_transfer_request"; transfer_id: string; sender: DeviceProfile; items: TransferItemManifest[]; total_bytes: number; text_preview: string | null; sas: SasVerification | null }
  | { event: "transfer_progress_updated"; progress: TransferProgressSnapshot }
  | { event: "transfer_completed"; transfer_id: string; history_entry: HistoryEntry }
  | { event: "transfer_failed"; transfer_id: string; user_message: string }
  | { event: "browser_share_updated"; snapshot: BrowserShareSnapshot }
  | { event: "browser_upload_approval_requested"; request: BrowserUploadRequest }
  | { event: "browser_visitor_approval_requested"; request: BrowserVisitorRequest }
  | { event: "incoming_text_received"; sender_name: string; text_content: string; saved_path: string | null; received_unix_ms: number }
  | { event: "settings_updated"; settings: AppSettings }
  | { event: "diagnostic_report_ready"; report: unknown }
  | { event: "error_banner"; user_message: string }
  | { event: "visibility_timer_tick"; remaining_seconds: number | null };

export type CoreCommand =
  | { command: "set_visibility_mode"; mode: VisibilityMode }
  | { command: "enable_everyone_for_ten_minutes" }
  | { command: "connect_by_manual_code"; code: string }
  | { command: "send_items_to_devices"; target_device_ids: string[]; items: TransferItemManifest[]; text_preview: string | null }
  | { command: "set_theme_preference"; theme: ThemePreference }
  | { command: "set_device_alias"; alias: string }
  | { command: "generate_random_alias" }
  | { command: "set_quick_save_mode"; mode: QuickSaveMode }
  | { command: "set_conflict_resolution_policy"; policy: ConflictResolutionPolicy }
  | { command: "set_send_mode"; mode: SendMode }
  | { command: "respond_to_incoming_transfer"; transfer_id: string; decision: ReceiverDecisionChoice }
  | { command: "respond_to_sas_verification"; device_id: string; confirmed: boolean; trust_device: boolean }
  | { command: "control_transfer"; transfer_id: string; action: { Pause: { file_id: string | null } } | { Resume: { file_id: string | null } } | { Cancel: { reason: string } } }
  | { command: "pause_all_transfers" }
  | { command: "resume_all_transfers" }
  | { command: "stage_send_item"; item: TransferItemManifest }
  | { command: "remove_staged_item"; file_id: string }
  | { command: "clear_staged_items" }
  | { command: "add_browser_shared_item"; item: BrowserSharedItem }
  | { command: "remove_browser_shared_item"; item_id: string }
  | { command: "respond_to_browser_upload"; request_id: string; approve: boolean; trust_session: boolean }
  | { command: "respond_to_browser_visitor_access"; request_id: string; approve: boolean; trust_session: boolean }
  | { command: "set_browser_share_require_approval"; require_approval: boolean }
  | { command: "set_browser_share_require_visitor_approval"; require_approval: boolean }
  | { command: "set_transfer_options"; speed_boost_enabled: boolean; auto_close_when_done: boolean }
  | { command: "set_security_options"; encrypt_files_before_send: boolean; secure_share_aes256: boolean }
  | { command: "set_large_file_link_options"; expiry: string; password_enabled: boolean; password: string }
  | { command: "set_locale"; locale_code: string }
  | { command: "update_network_config"; multicast_address: string; discovery_port: number; transfer_port: number; browser_share_port: number; ignore_vpn: boolean; encryption_enabled: boolean }
  | { command: "set_server_running"; running: boolean }
  | { command: "regenerate_identity" }
  | { command: "add_manual_peer"; ip_address: string; port: number; alias: string | null; is_favorite: boolean }
  | { command: "set_peer_trust"; device_id: string; trust_level: TrustLevel }
  | { command: "set_peer_favorite"; device_id: string; is_favorite: boolean }
  | { command: "set_browser_share_status"; status: BrowserShareStatus }
  | { command: "set_browser_share_pin"; pin: string | null }
  | { command: "start_guided_hotspot" }
  | { command: "stop_guided_hotspot" }
  | { command: "create_or_join_room"; room_code: string }
  | { command: "leave_room" }
  | { command: "drop_room_item"; title: string; size_bytes: number }
  | { command: "send_text_snippet"; target_device_ids: string[]; text_content: string }
  | { command: "remove_history_entry"; transfer_id: string }
  | { command: "clear_history" };

export function isTauriRuntime(): boolean {
  return typeof window !== "undefined" && "__TAURI_INTERNALS__" in window;
}

async function tauriInvoke<T>(cmd: string, args?: Record<string, unknown>): Promise<T> {
  if (!isTauriRuntime()) {
    throw new Error("Run NexSend Desktop via Tauri (cargo run -p nexsend-desktop or Tauri shell) for live native IPC.");
  }
  const { invoke } = await import("@tauri-apps/api/core");
  return invoke<T>(cmd, args);
}

export async function subscribeCoreEvents(handler: (ev: CoreEvent) => void): Promise<() => void> {
  if (!isTauriRuntime()) return () => {};
  const { listen } = await import("@tauri-apps/api/event");
  return listen<CoreEvent>("nexsend-event", (event) => handler(event.payload));
}

export async function subscribeLaunchSend(handler: (paths: string[]) => void): Promise<() => void> {
  if (!isTauriRuntime()) return () => {};
  const { listen } = await import("@tauri-apps/api/event");
  return listen<string[]>("nexsend-launch-send", (event) => handler(event.payload ?? []));
}

export async function subscribeCloseRequested(handler: () => void): Promise<() => void> {
  if (!isTauriRuntime()) return () => {};
  const { listen } = await import("@tauri-apps/api/event");
  return listen<void>("nexsend-close-requested", () => handler());
}

export const desktopApi = {
  getSnapshot: () => tauriInvoke<SnapshotWithQr>("cmd_get_snapshot"),
  dispatch: (cmd: CoreCommand) => tauriInvoke<SnapshotWithQr>("cmd_dispatch", { command: cmd }),
  scanNetwork: (subnetPrefix?: string) => tauriInvoke<boolean>("cmd_scan_network", { subnetPrefix: subnetPrefix ?? null }),
  pickPaths: (pickFolder: boolean) => tauriInvoke<string[]>("cmd_pick_paths", { pickFolder }),
  stagePaths: (paths: string[], shareToWeb = false) =>
    tauriInvoke<SnapshotWithQr>("cmd_stage_paths", { paths, shareToWeb }),
  shareStagedToWeb: () => tauriInvoke<SnapshotWithQr>("cmd_share_staged_to_web"),
  sendToPeer: (targetDeviceId: string, paths: string[]) =>
    tauriInvoke<{ transfer_id: string; total_bytes: number; peer_name: string }>("cmd_send_files", {
      targetDeviceId,
      paths,
    }),
  sendTextToPeer: (targetDeviceId: string, text: string) =>
    tauriInvoke<{ transfer_id: string; total_bytes: number; peer_name: string }>("cmd_send_text", { targetDeviceId, text }),
  listDownloads: () => tauriInvoke<DesktopFileEntry[]>("cmd_list_downloads"),
  getStorageReport: () => tauriInvoke<DesktopStorageReport>("cmd_storage_report"),
  vaultStatus: () => tauriInvoke<{ initialized: boolean; unlocked: boolean }>("cmd_vault_status"),
  vaultList: () => tauriInvoke<VaultItem[]>("cmd_vault_list"),
  vaultUnlockOrSetup: (pin: string) => tauriInvoke<VaultItem[]>("cmd_vault_unlock", { pin }),
  vaultLockVault: () => tauriInvoke<{ initialized: boolean; unlocked: boolean }>("cmd_vault_lock_vault"),
  vaultLockFile: (path: string) => tauriInvoke<VaultItem[]>("cmd_vault_lock", { path }),
  vaultRestoreFile: (id: string) => tauriInvoke<VaultItem[]>("cmd_vault_restore", { id }),
  trashList: () => tauriInvoke<TrashItem[]>("cmd_trash_list"),
  trashMoveFile: (path: string) => tauriInvoke<TrashItem[]>("cmd_trash_move", { path }),
  trashRestoreItem: (id: string) => tauriInvoke<TrashItem[]>("cmd_trash_restore", { id }),
  trashEmpty: () => tauriInvoke<TrashItem[]>("cmd_trash_empty"),
  getFirewallCommand: () => tauriInvoke<string>("cmd_firewall_command"),
  openDownloadsFolder: () => tauriInvoke<void>("cmd_open_downloads"),
  openFile: (path: string) => tauriInvoke<void>("cmd_open_file", { path }),
  revealInFolder: (path: string) => tauriInvoke<void>("cmd_reveal_in_folder", { path }),
  pickDownloadFolder: () => tauriInvoke<SnapshotWithQr | null>("cmd_pick_download_folder"),
  updateSaveRules: (saveRules: SaveLocationRules) =>
    tauriInvoke<SnapshotWithQr>("cmd_update_save_rules", { saveRules }),
  runDiagnostics: () => tauriInvoke<DiagnosticReport>("cmd_run_diagnostics"),
  consumeLaunchRoute: () => tauriInvoke<string | null>("cmd_consume_launch_route"),
  hideToTray: () => tauriInvoke<void>("cmd_hide_to_tray"),
  quitApp: () => tauriInvoke<void>("cmd_quit_app"),
};
