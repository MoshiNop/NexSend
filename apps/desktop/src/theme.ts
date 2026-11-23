import { ThemePreference } from "./bridge";

/**
 * NexSend Soft color palette & semantic pastel tokens for Desktop.
 * Solid pastel blocks retain vivid fills with deep charcoal ink (#1E1B1A)
 * across Light, Dark, and AMOLED themes.
 */
export const SoftPalette = {
  CanvasLight: "#F6F1EC",
  CanvasDark: "#14110F",
  CanvasAmoled: "#000000",
  SurfaceLight: "#FFFFFF",
  SurfaceDark: "#221E1C",
  SurfaceAmoled: "#161412",
  HairlineLight: "#E9E2DB",
  HairlineDark: "#332E2B",
  Orange: "#E8590C",
  OrangeDeep: "#D34F08",
  Yellow: "#FDBA2D",
  Lavender: "#C9CEFB",
  Butter: "#F6DA72",
  Mint: "#C4E3D6",
  Peach: "#FFD8BE",
  Blush: "#EEDCD1",
  Pink: "#F7D2E7",
  Sky: "#CBE0F7",
  OnPastelInk: "#1E1B1A",
  OnPastelMuted: "rgba(30, 27, 26, 0.72)",
  OnlineDot: "#2FB27A",
} as const;

export interface SoftToneStyle {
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
    ice: SoftToneStyle;
    blush: SoftToneStyle;
    lavender: SoftToneStyle;
    honey: SoftToneStyle;
    sage: SoftToneStyle;
    peach: SoftToneStyle;
    blue: SoftToneStyle;
  };
}

const SOFT_TONES: DesktopTheme["tones"] = {
  ice: { bg: SoftPalette.Sky, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  blush: { bg: SoftPalette.Pink, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  lavender: { bg: SoftPalette.Lavender, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  honey: { bg: SoftPalette.Butter, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  sage: { bg: SoftPalette.Mint, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  peach: { bg: SoftPalette.Peach, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
  blue: { bg: SoftPalette.Blush, fg: SoftPalette.OnPastelInk, edge: "rgba(30, 27, 26, 0.08)" },
};

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: SoftPalette.CanvasLight,
  bgCard: SoftPalette.SurfaceLight,
  bgCardAlt: "#F2ECE6",
  bgPill: "#EDE7E1",
  glassBg: "#F6F1EC",
  glassFrost: SoftPalette.SurfaceLight,
  glassRim: SoftPalette.HairlineLight,
  borderSubtle: SoftPalette.HairlineLight,
  textPrimary: "#1E1B1A",
  textMuted: "#78706A",
  brandBlue: SoftPalette.Orange,
  brandBlueEnd: SoftPalette.OrangeDeep,
  brandBlueSoft: "rgba(232, 89, 12, 0.11)",
  accentText: "#C84A07",
  sandBeige: "#F2ECE6",
  tilePhotos: SoftPalette.Pink,
  tilePhotosFg: SoftPalette.OnPastelInk,
  tileVideos: SoftPalette.Sky,
  tileVideosFg: SoftPalette.OnPastelInk,
  tileAudio: SoftPalette.Butter,
  tileAudioFg: SoftPalette.OnPastelInk,
  tileDocs: SoftPalette.Lavender,
  tileDocsFg: SoftPalette.OnPastelInk,
  tileApps: SoftPalette.Mint,
  tileAppsFg: SoftPalette.OnPastelInk,
  tileArchived: SoftPalette.Peach,
  tileArchivedFg: SoftPalette.OnPastelInk,
  tileTextDark: SoftPalette.OnPastelInk,
  dangerBg: "rgba(217, 45, 32, 0.11)",
  dangerText: "#B42318",
  okBg: "rgba(47, 178, 122, 0.14)",
  okText: "#166E49",
  shadowCard: "0 2px 12px rgba(30, 27, 26, 0.04)",
  tones: SOFT_TONES,
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: SoftPalette.CanvasDark,
  bgCard: SoftPalette.SurfaceDark,
  bgCardAlt: "#2B2624",
  bgPill: "#352F2C",
  glassBg: "#1A1614",
  glassFrost: SoftPalette.SurfaceDark,
  glassRim: SoftPalette.HairlineDark,
  borderSubtle: SoftPalette.HairlineDark,
  textPrimary: "#F6F1EC",
  textMuted: "#A69E97",
  brandBlue: SoftPalette.Orange,
  brandBlueEnd: SoftPalette.OrangeDeep,
  brandBlueSoft: "rgba(232, 89, 12, 0.20)",
  accentText: "#FF8B4C",
  sandBeige: "#2B2624",
  tilePhotos: SoftPalette.Pink,
  tilePhotosFg: SoftPalette.OnPastelInk,
  tileVideos: SoftPalette.Sky,
  tileVideosFg: SoftPalette.OnPastelInk,
  tileAudio: SoftPalette.Butter,
  tileAudioFg: SoftPalette.OnPastelInk,
  tileDocs: SoftPalette.Lavender,
  tileDocsFg: SoftPalette.OnPastelInk,
  tileApps: SoftPalette.Mint,
  tileAppsFg: SoftPalette.OnPastelInk,
  tileArchived: SoftPalette.Peach,
  tileArchivedFg: SoftPalette.OnPastelInk,
  tileTextDark: SoftPalette.OnPastelInk,
  dangerBg: "rgba(240, 68, 56, 0.18)",
  dangerText: "#FDA29B",
  okBg: "rgba(47, 178, 122, 0.20)",
  okText: "#6CE9B2",
  shadowCard: "0 4px 18px rgba(0, 0, 0, 0.28)",
  tones: SOFT_TONES,
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: SoftPalette.CanvasAmoled,
  bgCard: SoftPalette.SurfaceAmoled,
  bgCardAlt: "#1E1B19",
  bgPill: "#262220",
  glassBg: "#0A0908",
  glassFrost: SoftPalette.SurfaceAmoled,
  glassRim: "#2A2523",
  borderSubtle: "#2A2523",
  sandBeige: "#1E1B19",
  shadowCard: "0 2px 12px rgba(0, 0, 0, 0.45)",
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
