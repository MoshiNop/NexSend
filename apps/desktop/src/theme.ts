import { ThemePreference } from "./bridge";

export interface DesktopTheme {
  isDark: boolean;
  isAmoled: boolean;
  bgPage: string;
  bgCard: string;
  bgCardAlt: string;
  bgPill: string;
  glassBg: string;
  glassFrost: string;
  glassRim: string;
  borderSubtle: string;
  textPrimary: string;
  textMuted: string;
  brandBlue: string;
  brandBlueEnd: string;
  brandBlueSoft: string;
  accentText: string;
  sandBeige: string;
  tilePhotos: string;
  tilePhotosFg: string;
  tileVideos: string;
  tileVideosFg: string;
  tileAudio: string;
  tileAudioFg: string;
  tileDocs: string;
  tileDocsFg: string;
  tileApps: string;
  tileAppsFg: string;
  tileArchived: string;
  tileArchivedFg: string;
  tileTextDark: string;
  dangerBg: string;
  dangerText: string;
  okBg: string;
  okText: string;
  shadowCard: string;
}

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: "#EEF4FF",
  bgCard: "rgba(255, 255, 255, 0.78)",
  bgCardAlt: "rgba(232, 241, 255, 0.72)",
  bgPill: "rgba(222, 234, 255, 0.85)",
  glassBg: "rgba(255, 255, 255, 0.72)",
  glassFrost: "rgba(246, 250, 255, 0.90)",
  glassRim: "rgba(255, 255, 255, 0.92)",
  borderSubtle: "rgba(22, 99, 255, 0.13)",
  textPrimary: "#0F1B33",
  textMuted: "#4C5E7D",
  brandBlue: "#1663FF",
  brandBlueEnd: "#4A8CFF",
  brandBlueSoft: "rgba(22, 99, 255, 0.12)",
  accentText: "#1554D9",
  sandBeige: "rgba(232, 241, 255, 0.88)",
  tilePhotos: "#DDEAFF",
  tilePhotosFg: "#1448B8",
  tileVideos: "#EAE5FF",
  tileVideosFg: "#5835D4",
  tileAudio: "#D6F5EE",
  tileAudioFg: "#0A7C64",
  tileDocs: "#FEF1D6",
  tileDocsFg: "#A45B08",
  tileApps: "#DCF7E6",
  tileAppsFg: "#117440",
  tileArchived: "#E3EAF7",
  tileArchivedFg: "#314873",
  tileTextDark: "#0F1B33",
  dangerBg: "rgba(239, 68, 68, 0.14)",
  dangerText: "#C62828",
  okBg: "rgba(22, 163, 74, 0.14)",
  okText: "#15803D",
  shadowCard: "0 12px 32px rgba(18, 62, 160, 0.08)",
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: "#080E1E",
  bgCard: "rgba(18, 29, 54, 0.74)",
  bgCardAlt: "rgba(26, 40, 74, 0.72)",
  bgPill: "rgba(33, 50, 90, 0.84)",
  glassBg: "rgba(18, 29, 54, 0.70)",
  glassFrost: "rgba(13, 22, 42, 0.92)",
  glassRim: "rgba(147, 197, 253, 0.22)",
  borderSubtle: "rgba(116, 162, 255, 0.16)",
  textPrimary: "#EFF4FF",
  textMuted: "#A5B9DC",
  brandBlue: "#2563EB",
  brandBlueEnd: "#3B82F6",
  brandBlueSoft: "rgba(59, 130, 246, 0.22)",
  accentText: "#60A5FA",
  sandBeige: "rgba(30, 48, 86, 0.85)",
  tilePhotos: "rgba(37, 99, 235, 0.24)",
  tilePhotosFg: "#93C5FD",
  tileVideos: "rgba(124, 58, 237, 0.24)",
  tileVideosFg: "#C4B5FD",
  tileAudio: "rgba(13, 148, 136, 0.24)",
  tileAudioFg: "#5EEAD4",
  tileDocs: "rgba(217, 119, 6, 0.24)",
  tileDocsFg: "#FCD34D",
  tileApps: "rgba(22, 163, 74, 0.24)",
  tileAppsFg: "#86EFAC",
  tileArchived: "rgba(71, 85, 105, 0.30)",
  tileArchivedFg: "#CBD5E1",
  tileTextDark: "#EFF4FF",
  dangerBg: "rgba(248, 113, 113, 0.18)",
  dangerText: "#FCA5A5",
  okBg: "rgba(52, 211, 153, 0.18)",
  okText: "#6EE7B7",
  shadowCard: "0 16px 38px rgba(0, 0, 0, 0.38)",
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: "#000000",
  bgCard: "rgba(8, 8, 10, 0.94)",
  bgCardAlt: "rgba(16, 16, 20, 0.92)",
  bgPill: "#141418",
  glassBg: "rgba(6, 6, 8, 0.92)",
  glassFrost: "rgba(10, 10, 13, 0.96)",
  glassRim: "rgba(255, 255, 255, 0.12)",
  borderSubtle: "rgba(255, 255, 255, 0.14)",
  sandBeige: "#101014",
};

export function resolveDesktopTheme(pref: ThemePreference): DesktopTheme {
  if (pref === "Dark") return DARK_THEME;
  if (pref === "Amoled") return AMOLED_THEME;
  if (pref === "System" && typeof window !== "undefined") {
    return window.matchMedia?.("(prefers-color-scheme: dark)").matches ? DARK_THEME : LIGHT_THEME;
  }
  return LIGHT_THEME;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let idx = 0;
  let val = bytes;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return `${val < 10 && idx > 0 ? val.toFixed(1) : Math.round(val)} ${units[idx]}`;
}

export function formatEta(seconds: number | null, isPaused = false): string {
  if (isPaused) return "paused";
  if (seconds === null || !Number.isFinite(seconds)) return "calculating...";
  if (seconds <= 0) return "finishing...";
  if (seconds < 60) return `${Math.round(seconds)}s remaining`;
  const mins = Math.floor(seconds / 60);
  const secs = Math.round(seconds % 60);
  return `${mins}m ${secs}s remaining`;
}

export function formatClock(ms: number): string {
  try {
    return new Date(ms).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  } catch {
    return "--:--";
  }
}

export function formatDateTime(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return "1970-01-01 00:00";
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "1970-01-01 00:00";
  const yyyy = d.getFullYear();
  const mm = String(d.getMonth() + 1).padStart(2, "0");
  const dd = String(d.getDate()).padStart(2, "0");
  const hh = String(d.getHours()).padStart(2, "0");
  const min = String(d.getMinutes()).padStart(2, "0");
  return `${yyyy}-${mm}-${dd} ${hh}:${min}`;
}

export function formatTransferSpeed(bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) return "0.0 MB/s";
  if (bytesPerSec < 1024 * 1024) {
    return `${Math.max(1, Math.round(bytesPerSec / 1024))} KB/s`;
  }
  return `${(bytesPerSec / (1024 * 1024)).toFixed(1)} MB/s`;
}

export function formatTimer(secs: number | null): string {
  if (secs === null || secs <= 0) return "10 min";
  const m = Math.floor(secs / 60);
  const s = secs % 60;
  return `${m}:${s < 10 ? "0" : ""}${s}`;
}
