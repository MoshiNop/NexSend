/**
 * TypeScript boundary matching `nexsend_core::boundary::{CoreCommand, CoreEvent, CoreStateSnapshot}`.
 */

export type VisibilityMode = "Everyone" | "ContactsOnly" | "Hidden";
export type ThemePreference = "System" | "Light" | "Dark";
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

export interface SasVerification {
  digits: string;
  emojis: [string, string, string, string];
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
}

export interface RoomDroppedItem {
  item_id: string;
  sender_id: string;
  sender_name: string;
  title: string;
  size_bytes: number;
  blake3_hex: string;
}

export interface GroupRoomSession {
  room_code: string;
  host_device_id: string;
  members: Record<string, DeviceProfile>;
  dropped_items: RoomDroppedItem[];
}

export type CoreCommand =
  | { command: "set_visibility_mode"; mode: VisibilityMode }
  | { command: "enable_everyone_for_ten_minutes" }
  | { command: "connect_by_manual_code"; code: string }
  | { command: "set_theme_preference"; theme: ThemePreference }
  | {
      command: "send_text_snippet";
      target_device_ids: string[];
      text_content: string;
    }
  | {
      command: "respond_to_incoming_transfer";
      transfer_id: string;
      decision: "Accept" | "AlwaysAcceptFromDevice" | "Decline";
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
