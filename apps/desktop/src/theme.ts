import { ThemePreference } from "./bridge";

/**
 * Clear Glass Candy accents & tonal palette for Desktop.
 */
export const Candy = {
  Tomato: "#FF5B4F",
  Tangerine: "#FF9F0A",
  Lemon: "#FFC21A",
  Lime: "#34C759",
  Mint: "#00BFB3",
  Sky: "#0A84FF",
  Grape: "#5E5CE6",
  Bubblegum: "#FF4F8B",
  Chip: "#EEF27E",
  InkBlue: "#2C6DB5",
} as const;

export interface ClearToneStyle {
  bg: string;
  fg: string;
  edge: string;
}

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
  tones: {
    ice: ClearToneStyle;
    blush: ClearToneStyle;
    lavender: ClearToneStyle;
    honey: ClearToneStyle;
    sage: ClearToneStyle;
    peach: ClearToneStyle;
    blue: ClearToneStyle;
  };
}

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: "#A8BEE3",
  bgCard: "rgba(255, 255, 255, 0.56)",
  bgCardAlt: "rgba(255, 255, 255, 0.44)",
  bgPill: "rgba(255, 255, 255, 0.68)",
  glassBg: "rgba(255, 255, 255, 0.28)",
  glassFrost: "rgba(243, 246, 252, 0.86)",
  glassRim: "rgba(255, 255, 255, 0.78)",
  borderSubtle: "rgba(23, 32, 51, 0.09)",
  textPrimary: "#172033",
  textMuted: "rgba(23, 32, 51, 0.58)",
  brandBlue: Candy.Sky,
  brandBlueEnd: Candy.InkBlue,
  brandBlueSoft: "rgba(10, 132, 255, 0.14)",
  accentText: Candy.InkBlue,
  sandBeige: "rgba(255, 255, 255, 0.72)",
  tilePhotos: "linear-gradient(180deg, #FADBE2 0%, #F3C5D0 100%)",
  tilePhotosFg: "#9C3052",
  tileVideos: "linear-gradient(180deg, #CDEEF7 0%, #ADE0EE 100%)",
  tileVideosFg: "#147494",
  tileAudio: "linear-gradient(180deg, #FEECC4 0%, #F9DD9E 100%)",
  tileAudioFg: "#8C6214",
  tileDocs: "linear-gradient(180deg, #E8DEF8 0%, #D6C9EE 100%)",
  tileDocsFg: "#514394",
  tileApps: "linear-gradient(180deg, #DCF2E0 0%, #C4E5CB 100%)",
  tileAppsFg: "#237039",
  tileArchived: "linear-gradient(180deg, #FDE0CE 0%, #F7CBB1 100%)",
  tileArchivedFg: "#A0481E",
  tileTextDark: "#172033",
  dangerBg: "rgba(255, 91, 79, 0.14)",
  dangerText: "#C62828",
  okBg: "rgba(52, 199, 89, 0.16)",
  okText: "#187938",
  shadowCard: "0 14px 36px rgba(23, 32, 51, 0.09)",
  tones: {
    ice: { bg: "linear-gradient(180deg, #CDEEF7 0%, #ADE0EE 100%)", fg: "#147494", edge: "rgba(255,255,255,0.78)" },
    blush: { bg: "linear-gradient(180deg, #FADBE2 0%, #F3C5D0 100%)", fg: "#9C3052", edge: "rgba(255,255,255,0.78)" },
    lavender: { bg: "linear-gradient(180deg, #E8DEF8 0%, #D6C9EE 100%)", fg: "#514394", edge: "rgba(255,255,255,0.78)" },
    honey: { bg: "linear-gradient(180deg, #FEECC4 0%, #F9DD9E 100%)", fg: "#8C6214", edge: "rgba(255,255,255,0.78)" },
    sage: { bg: "linear-gradient(180deg, #DCF2E0 0%, #C4E5CB 100%)", fg: "#237039", edge: "rgba(255,255,255,0.78)" },
    peach: { bg: "linear-gradient(180deg, #FDE0CE 0%, #F7CBB1 100%)", fg: "#A0481E", edge: "rgba(255,255,255,0.78)" },
    blue: { bg: "linear-gradient(180deg, #3A8CF2 0%, #2166CC 100%)", fg: "#FFFFFF", edge: "rgba(255,255,255,0.36)" },
  },
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: "#0A0B1E",
  bgCard: "rgba(30, 34, 68, 0.68)",
  bgCardAlt: "rgba(255, 255, 255, 0.06)",
  bgPill: "rgba(255, 255, 255, 0.12)",
  glassBg: "rgba(201, 210, 255, 0.11)",
  glassFrost: "rgba(26, 27, 60, 0.90)",
  glassRim: "rgba(255, 255, 255, 0.24)",
  borderSubtle: "rgba(255, 255, 255, 0.10)",
  textPrimary: "#EEF1FF",
  textMuted: "rgba(238, 241, 255, 0.60)",
  brandBlue: Candy.Sky,
  brandBlueEnd: Candy.Grape,
  brandBlueSoft: "rgba(10, 132, 255, 0.22)",
  accentText: "#72BAFF",
  sandBeige: "rgba(40, 43, 84, 0.85)",
  tilePhotos: "linear-gradient(180deg, #3C192A 0%, #280D1B 100%)",
  tilePhotosFg: "#F49BB4",
  tileVideos: "linear-gradient(180deg, #123244 0%, #0A202E 100%)",
  tileVideosFg: "#72D6EE",
  tileAudio: "linear-gradient(180deg, #3A2C0F 0%, #261C08 100%)",
  tileAudioFg: "#F7CF68",
  tileDocs: "linear-gradient(180deg, #291D48 0%, #1A1132 100%)",
  tileDocsFg: "#C4B0F8",
  tileApps: "linear-gradient(180deg, #133622 0%, #0B2214 100%)",
  tileAppsFg: "#7CE09C",
  tileArchived: "linear-gradient(180deg, #3F2114 0%, #2A140B 100%)",
  tileArchivedFg: "#F8AC86",
  tileTextDark: "#EEF1FF",
  dangerBg: "rgba(255, 91, 79, 0.20)",
  dangerText: "#FCA5A5",
  okBg: "rgba(52, 199, 89, 0.20)",
  okText: "#7CE09C",
  shadowCard: "0 18px 42px rgba(0, 0, 0, 0.40)",
  tones: {
    ice: { bg: "linear-gradient(180deg, #123244 0%, #0A202E 100%)", fg: "#72D6EE", edge: "rgba(56,189,248,0.24)" },
    blush: { bg: "linear-gradient(180deg, #3C192A 0%, #280D1B 100%)", fg: "#F49BB4", edge: "rgba(244,114,182,0.22)" },
    lavender: { bg: "linear-gradient(180deg, #291D48 0%, #1A1132 100%)", fg: "#C4B0F8", edge: "rgba(167,139,250,0.24)" },
    honey: { bg: "linear-gradient(180deg, #3A2C0F 0%, #261C08 100%)", fg: "#F7CF68", edge: "rgba(251,191,36,0.24)" },
    sage: { bg: "linear-gradient(180deg, #133622 0%, #0B2214 100%)", fg: "#7CE09C", edge: "rgba(52,211,153,0.22)" },
    peach: { bg: "linear-gradient(180deg, #3F2114 0%, #2A140B 100%)", fg: "#F8AC86", edge: "rgba(251,146,60,0.22)" },
    blue: { bg: "linear-gradient(180deg, #2465CC 0%, #174494 100%)", fg: "#FFFFFF", edge: "rgba(96,165,250,0.32)" },
  },
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: "#000000",
  bgCard: "rgba(16, 19, 30, 0.94)",
  bgCardAlt: "rgba(24, 27, 42, 0.90)",
  bgPill: "#141624",
  glassBg: "rgba(12, 14, 24, 0.88)",
  glassFrost: "rgba(12, 14, 24, 0.95)",
  glassRim: "rgba(255, 255, 255, 0.18)",
  borderSubtle: "rgba(255, 255, 255, 0.12)",
  sandBeige: "#141624",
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
