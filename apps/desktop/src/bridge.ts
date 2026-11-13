/**
 * TypeScript boundary matching `nexsend_core::boundary::{CoreCommand, CoreEvent, CoreStateSnapshot}`.
 */

export type VisibilityMode = "Everyone" | "ContactsOnly" | "Hidden";
export type ThemePreference = "System" | "Light" | "Dark" | "Amoled";
export type QuickSaveMode = "Off" | "Favorites" | "On";
export type SendMode = "SingleRecipient" | "MultipleRecipients" | "ShareViaLink";
export type TrustLevel = "Unknown" | "Trusted" | "MyDevice" | "Blocked";
export type TransportKind = "Lan" | "WifiDirect" | "Hotspot" | "Relay" | "Bluetooth";
export type DeviceFormFactor = "Phone" | "Tablet" | "Laptop" | "Desktop" | "Browser" | "Tv";
export type DevicePlatform = "Android" | "Windows" | "Linux" | "Browser" | "MacOs" | "Ios" | "ChromeOs";
export type BrowserShareStatus = "Running" | "Paused" | "Stopped";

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
  connection_quality_label: string;
  last_seen_unix_ms: number;
}

export interface StagedSendItem {
  file_id: string;
  name: string;
  size_bytes: number;
  kind: "File" | "FolderItem" | "PhotoOrVideo" | "TextOrLink";
  progress_pct: number;
  is_paused: boolean;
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
  size_bytes: number;
  deleted_at: string;
}

export type CoreCommand =
  | { command: "set_visibility_mode"; mode: VisibilityMode }
  | { command: "enable_everyone_for_ten_minutes" }
  | { command: "connect_by_manual_code"; code: string }
  | { command: "set_theme_preference"; theme: ThemePreference }
  | { command: "set_device_alias"; alias: string }
  | { command: "generate_random_alias" }
  | { command: "set_quick_save_mode"; mode: QuickSaveMode }
  | { command: "set_send_mode"; mode: SendMode }
  | { command: "pause_all_transfers" }
  | { command: "resume_all_transfers" }
  | {
      command: "set_transfer_options";
      speed_boost_enabled: boolean;
      auto_close_when_done: boolean;
    }
  | {
      command: "set_security_options";
      encrypt_files_before_send: boolean;
      secure_share_aes256: boolean;
    }
  | {
      command: "set_large_file_link_options";
      expiry: string;
      password_enabled: boolean;
      password: string;
    }
  | {
      command: "update_network_config";
      multicast_address: string;
      discovery_port: number;
      transfer_port: number;
      browser_share_port: number;
      ignore_vpn: boolean;
      encryption_enabled: boolean;
    }
  | { command: "set_server_running"; running: boolean }
  | { command: "regenerate_identity" }
  | {
      command: "add_manual_peer";
      ip_address: string;
      port: number;
      alias: string | null;
      is_favorite: boolean;
    }
  | {
      command: "send_text_snippet";
      target_device_ids: string[];
      text_content: string;
    }
  | { command: "set_peer_trust"; device_id: string; trust_level: TrustLevel }
  | { command: "set_peer_favorite"; device_id: string; is_favorite: boolean }
  | { command: "set_browser_share_status"; status: BrowserShareStatus }
  | { command: "set_browser_share_pin"; pin: string | null }
  | { command: "start_guided_hotspot" }
  | { command: "stop_guided_hotspot" }
  | { command: "create_or_join_room"; room_code: string }
  | { command: "leave_room" }
  | { command: "drop_room_item"; title: string; size_bytes: number }
  | { command: "clear_history" };
