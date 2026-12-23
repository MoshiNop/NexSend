import { ThemePreference } from "./bridge";

/**
 * Brand and illustration colors.
 *
 * `Iris` is the interface's primary color, taken from the violet of the NexSend mark. `Orange`
 * is the mark's warm counterpart and appears in illustrations. The page is a faintly iris-tinted
 * canvas and content sits on it as flat, borderless surfaces, the way Material 3 layers a surface
 * on a surface container; the pastel values are illustration-only.
 */
export const SoftPalette = {
  CanvasLight: "#F3F1FA",
  CanvasDark: "#121117",
  CanvasAmoled: "#000000",
  SurfaceLight: "#FFFFFF",
  SurfaceDark: "#1D1C25",
  SurfaceAmoled: "#111017",
  HairlineLight: "#E3E0EE",
  HairlineDark: "#31303D",
  Iris: "#5448E0",
  IrisDeep: "#463BC9",
  IrisBright: "#6459EA",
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
  /** Cards and dialogs. */
  radiusCard: 20,
  /** Rows and panels nested inside a card. */
  radiusPanel: 14,
  /** Text fields and selects. */
  radiusControl: 12,
  /** Badges and small tiles. */
  radiusChip: 8,
  /** Buttons are fully rounded, which sets them apart from fields at a glance. */
  radiusButton: 999,
  controlHeight: 36,
} as const;

/**
 * A tile surface with an identifying accent. `accent` colors the icon and `bg` is the card
 * surface with a little of that accent mixed in, so a grid of tiles is told apart by color
 * without any tile shouting.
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
  /** Fill of the most prominent surface on a screen, and the text that sits on it. */
  primaryContainer: string;
  onPrimaryContainer: string;
  /** Border of an outlined control: stronger than `borderSubtle`, which only separates. */
  outline: string;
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

/** Mixes `amount` (0..1) of `tint` into `base`. Both are `#RRGGBB`; so is the result. */
export function mixHex(base: string, tint: string, amount: number): string {
  const channel = (hex: string, i: number) => parseInt(hex.slice(i, i + 2), 16);
  return (
    "#" +
    [1, 3, 5]
      .map((i) => Math.round(channel(base, i) + (channel(tint, i) - channel(base, i)) * amount))
      .map((v) => v.toString(16).padStart(2, "0"))
      .join("")
      .toUpperCase()
  );
}

function tintedTones(surface: string, fg: string, tint: number, accents: ToneAccents): DesktopTheme["tones"] {
  const tone = (accent: string): SoftToneStyle => ({
    bg: mixHex(surface, accent, tint),
    fg,
    edge: mixHex(surface, accent, tint * 2.4),
    accent,
  });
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
  blue: "#4A5FC1",
};

const DARK_TONE_ACCENTS: ToneAccents = {
  ice: "#7FB4EE",
  blush: "#EC8FBF",
  lavender: "#A9A3F5",
  honey: "#E2B953",
  sage: "#6FCFA2",
  peach: "#FF9A63",
  blue: "#9DB0FF",
};

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: SoftPalette.CanvasLight,
  bgCard: SoftPalette.SurfaceLight,
  bgCardAlt: "#F5F3FC",
  bgPill: "#EAE7F6",
  glassBg: SoftPalette.CanvasLight,
  glassFrost: SoftPalette.SurfaceLight,
  glassRim: SoftPalette.HairlineLight,
  borderSubtle: SoftPalette.HairlineLight,
  textPrimary: "#1B1A22",
  textMuted: "#5F5C74",
  brandBlue: SoftPalette.Iris,
  brandBlueEnd: SoftPalette.IrisDeep,
  brandBlueSoft: "rgba(84, 72, 224, 0.10)",
  accentText: "#463BC9",
  sandBeige: "#F5F3FC",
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
  accentSolid: SoftPalette.Iris,
  accentSolidHover: SoftPalette.IrisDeep,
  onAccent: "#FFFFFF",
  bgChrome: SoftPalette.CanvasLight,
  bgHover: "rgba(27, 26, 34, 0.05)",
  primaryContainer: "#E5E1FF",
  onPrimaryContainer: "#1D1470",
  outline: "#CBC7DB",
  warnBg: "rgba(181, 121, 0, 0.12)",
  warnText: "#7A5200",
  shadowOverlay: "0 18px 44px rgba(34, 28, 84, 0.18), 0 2px 6px rgba(34, 28, 84, 0.08)",
  dangerBg: "rgba(200, 40, 28, 0.08)",
  dangerText: "#B42318",
  okBg: "rgba(29, 116, 80, 0.10)",
  okText: "#17603F",
  shadowCard: "none",
  tones: tintedTones(SoftPalette.SurfaceLight, "#1B1A22", 0.07, LIGHT_TONE_ACCENTS),
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: SoftPalette.CanvasDark,
  bgCard: SoftPalette.SurfaceDark,
  bgCardAlt: "#262530",
  bgPill: "#302F3B",
  glassBg: SoftPalette.CanvasDark,
  glassFrost: SoftPalette.SurfaceDark,
  glassRim: SoftPalette.HairlineDark,
  borderSubtle: SoftPalette.HairlineDark,
  textPrimary: "#ECEAF3",
  textMuted: "#9C99AE",
  brandBlue: "#A49DFF",
  brandBlueEnd: SoftPalette.IrisBright,
  brandBlueSoft: "rgba(164, 157, 255, 0.16)",
  accentText: "#B5AFFF",
  sandBeige: "#262530",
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
  accentSolid: SoftPalette.IrisBright,
  accentSolidHover: "#7268F0",
  onAccent: "#FFFFFF",
  bgChrome: SoftPalette.CanvasDark,
  bgHover: "rgba(236, 234, 243, 0.06)",
  primaryContainer: "#322C7E",
  onPrimaryContainer: "#E5E1FF",
  outline: "#4B495A",
  warnBg: "rgba(226, 185, 83, 0.14)",
  warnText: "#E2B953",
  shadowOverlay: "0 16px 40px rgba(0, 0, 0, 0.5), 0 2px 6px rgba(0, 0, 0, 0.3)",
  dangerBg: "rgba(240, 68, 56, 0.14)",
  dangerText: "#FDA29B",
  okBg: "rgba(47, 178, 122, 0.14)",
  okText: "#6CE9B2",
  shadowCard: "none",
  tones: tintedTones(SoftPalette.SurfaceDark, "#ECEAF3", 0.1, DARK_TONE_ACCENTS),
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: SoftPalette.CanvasAmoled,
  bgCard: SoftPalette.SurfaceAmoled,
  bgCardAlt: "#1A1922",
  bgPill: "#24232E",
  glassBg: SoftPalette.CanvasAmoled,
  glassFrost: SoftPalette.SurfaceAmoled,
  glassRim: "#25242F",
  borderSubtle: "#25242F",
  sandBeige: "#1A1922",
  primaryContainer: "#27226A",
  outline: "#3D3B4B",
  bgChrome: SoftPalette.CanvasAmoled,
  tones: tintedTones(SoftPalette.SurfaceAmoled, "#ECEAF3", 0.1, DARK_TONE_ACCENTS),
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
