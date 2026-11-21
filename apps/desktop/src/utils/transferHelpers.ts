import type {
  BrowserUploadRequest,
  BrowserVisitorRequest,
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DeviceProfile,
  DiscoveredDevice,
  HistoryEntry,
  IncomingTransferPrompt,
  LocalSendPinPrompt,
  ReceiverDecisionChoice,
  SasPairingPrompt,
  TransferStatus,
  TrustLevel,
} from "../bridge";
import type { ActiveModal, IncomingTextModalState } from "../components/Modals";

export type ParsedQrAction =
  | { kind: "empty" }
  | { kind: "invalid" }
  | { kind: "native_pair"; code: string; fromDualQrUrl: boolean }
  | { kind: "external_url"; url: string }
  | { kind: "wifi"; payload: string };

function hasUnsafeControlChars(raw: string): boolean {
  for (let i = 0; i < raw.length; i += 1) {
    const code = raw.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) return true;
  }
  return false;
}

/**
 * Smart Dual-Purpose QR & Manual Code Parser.
 * Extracts native `nexsend://pair?...` URIs embedded inside Web Share `#nexsend-pair=` URLs
 * so scanning a dual-purpose Web Share QR from NexSend pairs natively over LAN instead of launching a browser.
 */
export function parseQrConnectPayload(raw: string): ParsedQrAction {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { kind: "empty" };
  }
  if (hasUnsafeControlChars(trimmed)) {
    return { kind: "invalid" };
  }

  const lower = trimmed.toLowerCase();
  if (lower.startsWith("http://") || lower.startsWith("https://")) {
    const hashIdx = trimmed.indexOf("#");
    if (hashIdx >= 0 && hashIdx + 1 < trimmed.length) {
      const fragment = trimmed.slice(hashIdx + 1);
      const extracted = extractEmbeddedPairUriFromFragment(fragment);
      if (extracted) {
        return { kind: "native_pair", code: extracted, fromDualQrUrl: true };
      }
    }
    return { kind: "external_url", url: trimmed };
  }

  if (lower.startsWith("wifi:")) {
    return { kind: "wifi", payload: trimmed };
  }

  if (lower.startsWith("nexsend://")) {
    return { kind: "native_pair", code: trimmed, fromDualQrUrl: false };
  }

  const compact = trimmed.replace(/[-\s]/g, "");
  if (/^[a-z0-9]{6}$/i.test(compact) && !trimmed.includes(".")) {
    return { kind: "native_pair", code: trimmed, fromDualQrUrl: false };
  }
  if (/^\d{1,3}(\.\d{1,3}){3}(:\d{1,5})?$/.test(trimmed)) {
    return { kind: "native_pair", code: trimmed, fromDualQrUrl: false };
  }
  if (/^\[[0-9a-f:]+\](:\d{1,5})?$/i.test(trimmed)) {
    return { kind: "native_pair", code: trimmed, fromDualQrUrl: false };
  }

  return { kind: "invalid" };
}

function extractEmbeddedPairUriFromFragment(fragment: string): string | null {
  const prefix = "nexsend-pair=";
  let rawEncoded: string | null = null;
  if (fragment.startsWith(prefix)) {
    const rest = fragment.slice(prefix.length);
    const amp = rest.indexOf("&");
    rawEncoded = amp >= 0 ? rest.slice(0, amp) : rest;
  } else {
    try {
      const params = new URLSearchParams(fragment);
      rawEncoded = params.get("nexsend-pair");
    } catch {
      rawEncoded = null;
    }
  }
  if (!rawEncoded) return null;
  try {
    const decoded = decodeURIComponent(rawEncoded).trim();
    if (
      decoded.toLowerCase().startsWith("nexsend://") &&
      !hasUnsafeControlChars(decoded) &&
      decoded.length <= 2048
    ) {
      return decoded;
    }
  } catch {
    return null;
  }
  return null;
}

/**
 * Formats base64 thumbnail strings into safe `data:image/...;base64,...` URLs.
 */
export function resolveThumbnailDataUrl(
  thumbnailBase64: string | null | undefined,
  mimeType?: string,
): string | null {
  if (!thumbnailBase64) return null;
  const trimmed = thumbnailBase64.trim();
  if (!trimmed) return null;
  if (/^data:image\/(jpeg|jpg|png|webp|gif|bmp|avif);base64,/i.test(trimmed)) {
    return trimmed;
  }
  // Reject non-base64 / suspicious markup
  if (!/^[A-Za-z0-9+/=\s_-]+$/.test(trimmed)) {
    return null;
  }
  const cleanB64 = trimmed.replace(/\s+/g, "");
  const lowerMime = (mimeType ?? "").toLowerCase();
  const safeMime =
    lowerMime === "image/png" ||
    lowerMime === "image/webp" ||
    lowerMime === "image/gif" ||
    lowerMime === "image/bmp" ||
    lowerMime === "image/avif"
      ? lowerMime
      : "image/jpeg";
  return `data:${safeMime};base64,${cleanB64}`;
}

/**
 * Constructs either `respond_to_incoming_transfer` (default) or
 * `respond_to_incoming_transfer_with_options` when the user customizes
 * `overrideSaveDir` or unchecks one or more offered files.
 */
export function buildIncomingTransferResponseCommand(params: {
  transferId: string;
  decision: ReceiverDecisionChoice;
  allFileIds: string[];
  acceptedFileIds: string[];
  overrideSaveDir: string | null;
}): CoreCommand {
  const { transferId, decision, allFileIds, acceptedFileIds, overrideSaveDir } = params;
  const cleanOverride = overrideSaveDir?.trim() ? overrideSaveDir.trim() : null;
  const acceptedSet = new Set(acceptedFileIds);
  const orderedAccepted = allFileIds.filter((id) => acceptedSet.has(id));
  const isSubset = orderedAccepted.length < allFileIds.length;

  if (decision === "Decline" || (cleanOverride === null && !isSubset)) {
    return {
      command: "respond_to_incoming_transfer",
      transfer_id: transferId,
      decision,
    };
  }

  return {
    command: "respond_to_incoming_transfer_with_options",
    transfer_id: transferId,
    decision: decision === "AlwaysAcceptFromDevice" ? "AlwaysAcceptFromPeer" : decision,
    override_save_dir: cleanOverride,
    accepted_file_ids: orderedAccepted,
  };
}

export interface TransferStatusVisual {
  kind: "completed" | "failed" | "cancelled" | "active";
  icon: "✓" | "✕" | "⊘" | "↻";
  label: string;
  detail?: string;
}

/**
 * Maps `TransferStatus` to unambiguous status icons & labels.
 * Never returns a green checkmark (`✓`) for `Failed`, `Cancelled`, or `Declined` transfers!
 */
export function getTransferStatusVisual(status?: TransferStatus): TransferStatusVisual {
  if (status === undefined || status === "Completed") {
    return { kind: "completed", icon: "✓", label: "Completed" };
  }
  if (typeof status !== "string" && "Failed" in status) {
    return {
      kind: "failed",
      icon: "✕",
      label: "Failed",
      detail: status.Failed.user_reason,
    };
  }
  if (status === "Cancelled" || status === "Declined") {
    return { kind: "cancelled", icon: "⊘", label: status };
  }
  return { kind: "active", icon: "↻", label: status };
}

export interface RadarPeerOrbitalPosition {
  index: number;
  x: number;
  y: number;
  radius: number;
  angleRad: number;
}

/**
 * Computes up to 8 non-overlapping orbital positions around the `44x44` center `"YOU"` badge.
 */
export function computeRadarPeerPositions(count: number): RadarPeerOrbitalPosition[] {
  const capped = Math.max(0, Math.min(8, Math.floor(count)));
  if (capped === 0) return [];
  const positions: RadarPeerOrbitalPosition[] = [];
  for (let i = 0; i < capped; i += 1) {
    const angleRad = (i / capped) * Math.PI * 2 - Math.PI / 2;
    const radius = capped <= 4 ? 94 : i % 2 === 0 ? 86 : 106;
    const x = Math.round(Math.cos(angleRad) * radius * 10) / 10;
    const y = Math.round(Math.sin(angleRad) * radius * 10) / 10;
    positions.push({ index: i, x, y, radius, angleRad });
  }
  return positions;
}

export type BrowseSortMode =
  | "date_desc"
  | "date_asc"
  | "name_asc"
  | "name_desc"
  | "size_desc"
  | "size_asc";

export function normalizeBrowseCategory(category: string): string {
  if (category === "Archived") return "Archives";
  return category;
}

export function filterBrowseEntries(
  entries: DesktopFileEntry[],
  selectedCategory: string,
  searchQuery: string,
): DesktopFileEntry[] {
  const normTarget = normalizeBrowseCategory(selectedCategory);
  const q = searchQuery.trim().toLowerCase();
  return entries.filter((f) => {
    const catOk = normTarget === "All" || normalizeBrowseCategory(f.category) === normTarget;
    const qOk = !q || f.name.toLowerCase().includes(q);
    return catOk && qOk;
  });
}

export function sortBrowseEntries(
  entries: DesktopFileEntry[],
  sortMode: BrowseSortMode,
): DesktopFileEntry[] {
  const copy = [...entries];
  copy.sort((a, b) => {
    switch (sortMode) {
      case "date_asc":
        return a.modified_ms - b.modified_ms || a.name.localeCompare(b.name);
      case "name_asc":
        return a.name.localeCompare(b.name, undefined, { sensitivity: "base" });
      case "name_desc":
        return b.name.localeCompare(a.name, undefined, { sensitivity: "base" });
      case "size_desc":
        return b.size_bytes - a.size_bytes || b.modified_ms - a.modified_ms;
      case "size_asc":
        return a.size_bytes - b.size_bytes || b.modified_ms - a.modified_ms;
      case "date_desc":
      default:
        return b.modified_ms - a.modified_ms || a.name.localeCompare(b.name);
    }
  });
  return copy;
}

export function toggleBrowsePathSelection(selectedPaths: string[], path: string): string[] {
  return selectedPaths.includes(path)
    ? selectedPaths.filter((p) => p !== path)
    : [...selectedPaths, path];
}

export function toggleSelectAllBrowsePaths(
  selectedPaths: string[],
  visibleEntries: DesktopFileEntry[],
): string[] {
  if (visibleEntries.length === 0) return [];
  const visibleSet = new Set(visibleEntries.map((e) => e.path));
  const allVisibleSelected = visibleEntries.every((e) => selectedPaths.includes(e.path));
  if (allVisibleSelected) {
    return selectedPaths.filter((p) => !visibleSet.has(p));
  }
  const merged = new Set(selectedPaths);
  for (const e of visibleEntries) {
    merged.add(e.path);
  }
  return Array.from(merged);
}

export function getFileExtensionBadge(filename: string): string {
  const dot = filename.lastIndexOf(".");
  if (dot <= 0 || dot === filename.length - 1) return "FILE";
  const ext = filename.slice(dot + 1).toUpperCase();
  return ext.length <= 5 ? ext : ext.slice(0, 4);
}

export function isPreviewableRasterImage(filename: string, sizeBytes: number): boolean {
  if (sizeBytes <= 0 || sizeBytes > 4 * 1024 * 1024) return false;
  const lower = filename.toLowerCase();
  return (
    lower.endsWith(".png") ||
    lower.endsWith(".jpg") ||
    lower.endsWith(".jpeg") ||
    lower.endsWith(".webp") ||
    lower.endsWith(".gif") ||
    lower.endsWith(".bmp") ||
    lower.endsWith(".ico") ||
    lower.endsWith(".avif")
  );
}

export type HistoryFilterMode = "all" | "completed" | "failed" | "sent" | "received";

export function filterHistoryEntries(
  entries: HistoryEntry[],
  searchQuery: string,
  filterMode: HistoryFilterMode,
): HistoryEntry[] {
  const q = searchQuery.trim().toLowerCase();
  return entries.filter((h) => {
    const visual = getTransferStatusVisual(h.status);
    if (filterMode === "completed" && visual.kind !== "completed") return false;
    if (filterMode === "failed" && visual.kind !== "failed" && visual.kind !== "cancelled") {
      return false;
    }
    if (filterMode === "sent" && h.direction !== "Sending") return false;
    if (filterMode === "received" && h.direction !== "Receiving") return false;

    if (!q) return true;
    return (
      h.peer_display_name.toLowerCase().includes(q) ||
      h.direction.toLowerCase().includes(q) ||
      visual.label.toLowerCase().includes(q) ||
      h.file_names.some((name) => name.toLowerCase().includes(q))
    );
  });
}

export function mbpsInputToBytesPerSec(raw: string): number {
  const trimmed = raw.trim();
  if (!trimmed) return 0;
  const val = Number(trimmed);
  if (!Number.isFinite(val) || val <= 0) return 0;
  return Math.round(val * 1024 * 1024);
}

export function bytesPerSecToMbpsInput(bytesPerSec?: number): string {
  if (!bytesPerSec || bytesPerSec <= 0) return "";
  const mb = bytesPerSec / (1024 * 1024);
  return Number.isInteger(mb) ? String(mb) : mb.toFixed(1).replace(/\.0$/, "");
}

export function formatBandwidthLimitLabel(bytesPerSec?: number): string {
  if (!bytesPerSec || bytesPerSec <= 0) return "Unlimited";
  return `${bytesPerSecToMbpsInput(bytesPerSec)} MB/s`;
}

export type ActiveModalPresentation =
  | null
  | { kind: "close_confirm" }
  | { kind: "sas_verification"; prompt: SasPairingPrompt }
  | { kind: "localsend_pin"; prompt: LocalSendPinPrompt }
  | { kind: "incoming_consent"; prompt: IncomingTransferPrompt }
  | { kind: "browser_visitor"; request: BrowserVisitorRequest }
  | { kind: "browser_upload"; request: BrowserUploadRequest }
  | { kind: "incoming_text"; data: IncomingTextModalState }
  | { kind: "utility"; modal: Exclude<ActiveModal, null> };

/**
 * Selects the single highest-priority active modal so two dark modal backdrops
 * NEVER stack simultaneously.
 */
export function selectActiveDesktopModal(state: {
  closeConfirmOpen: boolean;
  sasQueue: SasPairingPrompt[];
  localSendPinQueue?: LocalSendPinPrompt[];
  incomingQueue: IncomingTransferPrompt[];
  browserVisitorQueue: BrowserVisitorRequest[];
  browserUploadQueue: BrowserUploadRequest[];
  incomingText: IncomingTextModalState | null;
  utilityModal: ActiveModal;
}): ActiveModalPresentation {
  if (state.closeConfirmOpen) {
    return { kind: "close_confirm" };
  }
  if (state.sasQueue.length > 0) {
    return { kind: "sas_verification", prompt: state.sasQueue[0] };
  }
  if (state.localSendPinQueue && state.localSendPinQueue.length > 0) {
    return { kind: "localsend_pin", prompt: state.localSendPinQueue[0] };
  }
  if (state.incomingQueue.length > 0) {
    return { kind: "incoming_consent", prompt: state.incomingQueue[0] };
  }
  if (state.browserVisitorQueue.length > 0) {
    return { kind: "browser_visitor", request: state.browserVisitorQueue[0] };
  }
  if (state.browserUploadQueue.length > 0) {
    return { kind: "browser_upload", request: state.browserUploadQueue[0] };
  }
  if (state.incomingText) {
    return { kind: "incoming_text", data: state.incomingText };
  }
  if (state.utilityModal) {
    return { kind: "utility", modal: state.utilityModal };
  }
  return null;
}

export type PairedOnlineStatus = "Online • LAN" | "Online • Relay" | "Offline";

export interface PairedDeviceViewEntry {
  profile: DeviceProfile;
  trustLevel: Extract<TrustLevel, "MyDevice" | "Trusted">;
  isFavorite: boolean;
  isOnline: boolean;
  statusLabel: PairedOnlineStatus;
  endpointAddress: string | null;
  lastSeenUnixMs: number;
}

export function resolveLivePeerStatus(livePeer?: DiscoveredDevice | null): {
  isOnline: boolean;
  statusLabel: PairedOnlineStatus;
  endpointAddress: string | null;
} {
  if (!livePeer) {
    return { isOnline: false, statusLabel: "Offline", endpointAddress: null };
  }
  const isRelay =
    livePeer.best_transport === "Relay" ||
    (livePeer.endpoints.length > 0 && livePeer.endpoints.every((ep) => ep.kind === "Relay"));
  return {
    isOnline: true,
    statusLabel: isRelay ? "Online • Relay" : "Online • LAN",
    endpointAddress: livePeer.endpoints[0]?.address ?? null,
  };
}

/**
 * Merges persistent `MyDevice` and `Trusted` records from `snapshot.trusted_devices`
 * with live reachability from `snapshot.nearby_devices`.
 */
export function buildPairedDevicesList(
  snapshot: CoreStateSnapshot,
  searchQuery = "",
): PairedDeviceViewEntry[] {
  const nearbyById = new Map<string, DiscoveredDevice>();
  for (const peer of snapshot.nearby_devices) {
    nearbyById.set(peer.profile.device_id, peer);
  }

  const q = searchQuery.trim().toLowerCase();
  const entries: PairedDeviceViewEntry[] = [];

  for (const rec of snapshot.trusted_devices ?? []) {
    if (rec.trust_level !== "MyDevice" && rec.trust_level !== "Trusted") {
      continue;
    }
    const live = nearbyById.get(rec.profile.device_id);
    const { isOnline, statusLabel, endpointAddress } = resolveLivePeerStatus(live);
    const profile = live ? live.profile : rec.profile;
    const entry: PairedDeviceViewEntry = {
      profile,
      trustLevel: rec.trust_level,
      isFavorite: live?.is_favorite ?? rec.is_favorite,
      isOnline,
      statusLabel,
      endpointAddress,
      lastSeenUnixMs: Math.max(rec.last_seen_unix_ms, live?.last_seen_unix_ms ?? 0),
    };
    if (q) {
      const hay = `${profile.display_name} ${profile.platform} ${profile.device_id} ${entry.trustLevel} ${statusLabel} ${endpointAddress ?? ""}`.toLowerCase();
      if (!hay.includes(q)) continue;
    }
    entries.push(entry);
  }

  entries.sort((a, b) => {
    const rankA = a.trustLevel === "MyDevice" ? 0 : 1;
    const rankB = b.trustLevel === "MyDevice" ? 0 : 1;
    if (rankA !== rankB) return rankA - rankB;
    if (a.isOnline !== b.isOnline) return a.isOnline ? -1 : 1;
    if (a.isFavorite !== b.isFavorite) return a.isFavorite ? -1 : 1;
    return a.profile.display_name.localeCompare(b.profile.display_name);
  });

  return entries;
}

export const SUPPORTED_UI_LOCALES: readonly { code: string; label: string }[] = [
  { code: "en", label: "English (en)" },
  { code: "es", label: "Español (es)" },
  { code: "fr", label: "Français (fr)" },
  { code: "de", label: "Deutsch (de)" },
  { code: "bn", label: "বাংলা (bn)" },
  { code: "ar", label: "العربية (ar)" },
  { code: "hi", label: "हिन्दी (hi)" },
  { code: "ja", label: "日本語 (ja)" },
  { code: "zh", label: "中文 (zh)" },
];

export function generateWormholeCode(): string {
  const wordsA = ["cobalt", "solar", "emerald", "quantum", "glacier", "velvet", "nordic", "amber"];
  const wordsB = ["falcon", "orca", "lynx", "comet", "narwhal", "phoenix", "raven", "dolphin"];
  const arr = new Uint32Array(3);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(arr);
  } else {
    arr[0] = Math.floor(Math.random() * 900);
    arr[1] = Math.floor(Math.random() * wordsA.length);
    arr[2] = Math.floor(Math.random() * wordsB.length);
  }
  const num = 100 + (arr[0] % 900);
  const w1 = wordsA[arr[1] % wordsA.length];
  const w2 = wordsB[arr[2] % wordsB.length];
  return `${num}-${w1}-${w2}`;
}
