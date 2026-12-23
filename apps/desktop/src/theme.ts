import { ThemePreference } from "./bridge";

/**
 * Brand and illustration colors.
 *
 * `Orange` is the NexSend brand color. The pastel values are used only inside illustrations;
 * interface surfaces take their colors from `DesktopTheme`, which is neutral with one accent.
 */
export const SoftPalette = {
  CanvasLight: "#F5F4F1",
  CanvasDark: "#141413",
  CanvasAmoled: "#000000",
  SurfaceLight: "#FFFFFF",
  SurfaceDark: "#1C1C1A",
  SurfaceAmoled: "#0E0E0D",
  HairlineLight: "#E3E1DC",
  HairlineDark: "#302F2C",
  Orange: "#E8590C",
  OrangeDeep: "#C2410C",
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

/** Shape and size constants shared by every screen. */
export const UI = {
  radiusCard: 10,
  radiusControl: 7,
  radiusChip: 5,
  controlHeight: 30,
} as const;

/**
 * A quiet surface with an identifying accent. `accent` colors the icon; the surface itself
 * stays neutral so a grid of tiles reads as one group.
 */
export interface SoftToneStyle {
  bg: string;
  fg: string;
  edge: string;
  accent: string;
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
  /** Solid fill of the primary action. White text on it meets WCAG AA. */
  accentSolid: string;
  accentSolidHover: string;
  onAccent: string;
  /** Background of the navigation rail and the top bar. */
  bgChrome: string;
  /** Row and control hover fill. */
  bgHover: string;
  warnBg: string;
  warnText: string;
  shadowOverlay: string;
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

type ToneAccents = Record<keyof DesktopTheme["tones"], string>;

function neutralTones(bg: string, fg: string, edge: string, accents: ToneAccents): DesktopTheme["tones"] {
  const tone = (accent: string): SoftToneStyle => ({ bg, fg, edge, accent });
  return {
    ice: tone(accents.ice),
    blush: tone(accents.blush),
    lavender: tone(accents.lavender),
    honey: tone(accents.honey),
    sage: tone(accents.sage),
    peach: tone(accents.peach),
    blue: tone(accents.blue),
  };
}

const LIGHT_TONE_ACCENTS: ToneAccents = {
  ice: "#2563A8",
  blush: "#B0306F",
  lavender: "#5A52C4",
  honey: "#8F6400",
  sage: "#1D7450",
  peach: "#C2410C",
  blue: "#5F5C57",
};

const DARK_TONE_ACCENTS: ToneAccents = {
  ice: "#7FB4EE",
  blush: "#EC8FBF",
  lavender: "#A9A3F5",
  honey: "#E2B953",
  sage: "#6FCFA2",
  peach: "#FF9A63",
  blue: "#B4B0A9",
};

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: SoftPalette.CanvasLight,
  bgCard: SoftPalette.SurfaceLight,
  bgCardAlt: "#F7F6F4",
  bgPill: "#EEEDEA",
  glassBg: SoftPalette.CanvasLight,
  glassFrost: SoftPalette.SurfaceLight,
  glassRim: SoftPalette.HairlineLight,
  borderSubtle: SoftPalette.HairlineLight,
  textPrimary: "#1B1A18",
  textMuted: "#6A6762",
  brandBlue: SoftPalette.OrangeDeep,
  brandBlueEnd: "#A8380A",
  brandBlueSoft: "rgba(194, 65, 12, 0.08)",
  accentText: "#B93A07",
  sandBeige: "#F7F6F4",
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
  accentSolid: SoftPalette.OrangeDeep,
  accentSolidHover: "#A8380A",
  onAccent: "#FFFFFF",
  bgChrome: SoftPalette.CanvasLight,
  bgHover: "rgba(27, 26, 24, 0.05)",
  warnBg: "rgba(181, 121, 0, 0.12)",
  warnText: "#7A5200",
  shadowOverlay: "0 16px 40px rgba(27, 26, 24, 0.16), 0 2px 6px rgba(27, 26, 24, 0.08)",
  dangerBg: "rgba(200, 40, 28, 0.08)",
  dangerText: "#B42318",
  okBg: "rgba(29, 116, 80, 0.10)",
  okText: "#17603F",
  shadowCard: "0 1px 2px rgba(27, 26, 24, 0.04)",
  tones: neutralTones(SoftPalette.SurfaceLight, "#1B1A18", SoftPalette.HairlineLight, LIGHT_TONE_ACCENTS),
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: SoftPalette.CanvasDark,
  bgCard: SoftPalette.SurfaceDark,
  bgCardAlt: "#232321",
  bgPill: "#2B2A28",
  glassBg: SoftPalette.CanvasDark,
  glassFrost: SoftPalette.SurfaceDark,
  glassRim: SoftPalette.HairlineDark,
  borderSubtle: SoftPalette.HairlineDark,
  textPrimary: "#ECEBE8",
  textMuted: "#9B9892",
  brandBlue: SoftPalette.Orange,
  brandBlueEnd: SoftPalette.OrangeDeep,
  brandBlueSoft: "rgba(232, 89, 12, 0.14)",
  accentText: "#FF8B4C",
  sandBeige: "#232321",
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
  accentSolid: SoftPalette.OrangeDeep,
  accentSolidHover: "#D24A10",
  onAccent: "#FFFFFF",
  bgChrome: SoftPalette.CanvasDark,
  bgHover: "rgba(236, 235, 232, 0.06)",
  warnBg: "rgba(226, 185, 83, 0.14)",
  warnText: "#E2B953",
  shadowOverlay: "0 16px 40px rgba(0, 0, 0, 0.5), 0 2px 6px rgba(0, 0, 0, 0.3)",
  dangerBg: "rgba(240, 68, 56, 0.14)",
  dangerText: "#FDA29B",
  okBg: "rgba(47, 178, 122, 0.14)",
  okText: "#6CE9B2",
  shadowCard: "none",
  tones: neutralTones(SoftPalette.SurfaceDark, "#ECEBE8", SoftPalette.HairlineDark, DARK_TONE_ACCENTS),
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: SoftPalette.CanvasAmoled,
  bgCard: SoftPalette.SurfaceAmoled,
  bgCardAlt: "#161615",
  bgPill: "#1F1F1D",
  glassBg: SoftPalette.CanvasAmoled,
  glassFrost: SoftPalette.SurfaceAmoled,
  glassRim: "#262624",
  borderSubtle: "#262624",
  sandBeige: "#161615",
  bgChrome: SoftPalette.CanvasAmoled,
  tones: neutralTones(SoftPalette.SurfaceAmoled, "#ECEBE8", "#262624", DARK_TONE_ACCENTS),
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
