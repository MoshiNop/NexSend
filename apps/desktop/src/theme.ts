import { ThemePreference } from "./bridge";

export interface DesktopTheme {
  isDark: boolean;
  bgPage: string;
  bgCard: string;
  bgCardAlt: string;
  bgPill: string;
  borderSubtle: string;
  textPrimary: string;
  textMuted: string;
  brandBlue: string;
  brandBlueSoft: string;
  sandBeige: string;
  tilePhotos: string;
  tileVideos: string;
  tileAudio: string;
  tileDocs: string;
  tileApps: string;
  tileArchived: string;
  tileTextDark: string;
  dangerBg: string;
  dangerText: string;
  okBg: string;
  okText: string;
}

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  bgPage: "#FBF8F3",
  bgCard: "#FFFFFF",
  bgCardAlt: "#EFECE6",
  bgPill: "#E6E1D9",
  borderSubtle: "#E4DDD3",
  textPrimary: "#1E1F22",
  textMuted: "#6F6B65",
  brandBlue: "#486D9A",
  brandBlueSoft: "#DAE5F0",
  sandBeige: "#EAE4DC",
  tilePhotos: "#A5BCD3",
  tileVideos: "#CB6D44",
  tileAudio: "#DFA773",
  tileDocs: "#E2C39B",
  tileApps: "#A8BDAB",
  tileArchived: "#91918D",
  tileTextDark: "#1B1D20",
  dangerBg: "#FCE8E6",
  dangerText: "#9E2A2B",
  okBg: "#E3EFE7",
  okText: "#1E5E38",
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  bgPage: "#171513",
  bgCard: "#211E1B",
  bgCardAlt: "#2B2723",
  bgPill: "#35302B",
  borderSubtle: "#3D3731",
  textPrimary: "#F5F1EB",
  textMuted: "#ABA399",
  brandBlue: "#6B93C6",
  brandBlueSoft: "#263649",
  sandBeige: "#2D2823",
  tilePhotos: "#415E80",
  tileVideos: "#8F4322",
  tileAudio: "#82572B",
  tileDocs: "#6E5639",
  tileApps: "#435A47",
  tileArchived: "#4A4845",
  tileTextDark: "#FAF7F2",
  dangerBg: "#3F1F20",
  dangerText: "#F28B82",
  okBg: "#1F3729",
  okText: "#8FD1A6",
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  bgPage: "#000000",
  bgCard: "#121110",
  bgCardAlt: "#1B1917",
  bgPill: "#262320",
  borderSubtle: "#2B2723",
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

export function formatTimer(secs: number | null): string {
  if (secs === null || secs <= 0) return "10 min";
  const m = Math.floor(secs / 60);
  const s = secs % 60;
  return `${m}:${s < 10 ? "0" : ""}${s}`;
}
