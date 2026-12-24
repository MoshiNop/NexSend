import type { CSSProperties } from "react";
import { ThemePreference } from "./bridge";

/**
 * Brand and surface colors.
 *
 * The interface is warm paper with near-black ink and one accent, `Claret`. Content sits on the
 * page as hairline-bordered cards; color is kept for the accent, for state (ok, warn, danger) and
 * for a short set of muted category colors that tell file kinds and devices apart.
 */
export const SoftPalette = {
  CanvasLight: "#EFECE5",
  CanvasDark: "#0B0B0A",
  CanvasAmoled: "#000000",
  SurfaceLight: "#FFFEFB",
  SurfaceDark: "#1D1D1B",
  SurfaceAmoled: "#171717",
  FillLight: "#E3DFD6",
  FillDark: "#30302C",
  FillAmoled: "#2A2A2A",
  HairlineLight: "rgba(20, 20, 18, 0.12)",
  HairlineDark: "rgba(255, 255, 255, 0.17)",
  InkLight: "#141412",
  InkDark: "#F6F4EE",
  /** The accent, and its lighter form for dark surfaces. */
  Claret: "#A3423F",
  ClaretDeep: "#8C3633",
  ClaretBright: "#E08C82",
  /** The solid "block" surface that carries a headline figure, and the text on it. */
  Block: "#0E0E0C",
  OnBlock: "#F3F1EC",
  Amber: "#E0A23A",
  OnlineDot: "#3E8E69",
  OnlineDotDark: "#4FD895",
} as const;

/** Shape and size constants shared by every screen. */
export const UI = {
  /** Cards and dialogs. */
  radiusCard: 26,
  /** Rows and panels nested inside a card. */
  radiusPanel: 18,
  /** Text fields and selects. */
  radiusControl: 14,
  /** Icon boxes and small tiles. */
  radiusChip: 13,
  /** Buttons are fully rounded, which sets them apart from fields at a glance. */
  radiusButton: 999,
  controlHeight: 38,
} as const;

/** Type roles that are set inline. The families themselves are declared in `nexsend.css`. */
export const TYPE = {
  mono: 'var(--ns-mono)',
} as const;

/**
 * The small label of the interface: section names, state pills and row facts. Geist Mono, upper
 * case and letter-spaced. Use it for words the app writes, never for names, paths, codes or other
 * text whose letter case carries meaning.
 */
export function microLabel(color?: string): CSSProperties {
  return {
    fontFamily: TYPE.mono,
    fontSize: 10.5,
    fontWeight: 500,
    letterSpacing: "0.09em",
    textTransform: "uppercase",
    lineHeight: 1.35,
    ...(color ? { color } : {}),
  };
}

/** Facts in a row (sizes, dates, addresses): Geist Mono without the upper case, so data reads as typed. */
export function monoFact(color?: string): CSSProperties {
  return {
    fontFamily: TYPE.mono,
    fontSize: 11,
    fontWeight: 500,
    letterSpacing: "0.02em",
    lineHeight: 1.45,
    ...(color ? { color } : {}),
  };
}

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
  /** Solid fill of the primary action. The label on it meets WCAG AA. */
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
  /** Border of the accent-tinted surface. */
  primaryEdge: string;
  /** Border of an outlined control: stronger than `borderSubtle`, which only separates. */
  outline: string;
  /** Track of a switch, a progress bar or a dial: a step darker than the fill. */
  track: string;
  /** The solid block that carries a headline figure, and the text on it. */
  block: string;
  onBlock: string;
  /** Selected chip and other inverted controls: ink as a fill, page color as text. */
  inverse: string;
  onInverse: string;
  onlineDot: string;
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

/**
 * The fill and ring of an icon box or a device disc: the card with some of the icon's own color
 * mixed in, edged by a one-pixel ring of the same color.
 */
export function iconBoxStyle(theme: DesktopTheme, accent: string): { background: string; boxShadow: string; color: string } {
  return {
    background: mixHex(theme.bgCard, accent, theme.isDark ? 0.24 : 0.17),
    boxShadow: `inset 0 0 0 1px ${mixHex(theme.bgCard, accent, theme.isDark ? 0.4 : 0.34)}`,
    color: accent,
  };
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

/* Category colors: the accent for images, then graphite, rose, ochre, stone, slate and pine.
   The light values are the darker cut of each, so an icon stays readable on its own tint. */
const LIGHT_TONE_ACCENTS: ToneAccents = {
  blue: SoftPalette.Claret,
  lavender: "#3A3835",
  ice: "#9C5262",
  honey: "#8A6420",
  peach: "#6A675F",
  blush: "#4F5B66",
  sage: "#2E7253",
};

const DARK_TONE_ACCENTS: ToneAccents = {
  blue: SoftPalette.ClaretBright,
  lavender: "#C9C6BE",
  ice: "#E3A3AE",
  honey: "#E2B869",
  peach: "#A9A69E",
  blush: "#9FB3C4",
  sage: "#7CC7A2",
};

const LIGHT_THEME: DesktopTheme = {
  isDark: false,
  isAmoled: false,
  bgPage: SoftPalette.CanvasLight,
  bgCard: SoftPalette.SurfaceLight,
  bgCardAlt: "#F7F5F0",
  bgPill: SoftPalette.FillLight,
  glassBg: SoftPalette.CanvasLight,
  glassFrost: SoftPalette.SurfaceLight,
  glassRim: SoftPalette.HairlineLight,
  borderSubtle: SoftPalette.HairlineLight,
  textPrimary: SoftPalette.InkLight,
  textMuted: "#6B6860",
  brandBlue: SoftPalette.Claret,
  brandBlueEnd: SoftPalette.ClaretDeep,
  brandBlueSoft: "rgba(163, 66, 63, 0.12)",
  accentText: SoftPalette.Claret,
  sandBeige: "#F7F5F0",
  tilePhotos: "#F9F1EE",
  tilePhotosFg: SoftPalette.InkLight,
  tileVideos: "#F1F0ED",
  tileVideosFg: SoftPalette.InkLight,
  tileAudio: "#F8F2F0",
  tileAudioFg: SoftPalette.InkLight,
  tileDocs: "#F7F3EC",
  tileDocsFg: SoftPalette.InkLight,
  tileApps: "#F5F3F0",
  tileAppsFg: SoftPalette.InkLight,
  tileArchived: "#F3F3F1",
  tileArchivedFg: SoftPalette.InkLight,
  tileTextDark: SoftPalette.InkLight,
  accentSolid: SoftPalette.Claret,
  accentSolidHover: SoftPalette.ClaretDeep,
  onAccent: "#FFFFFF",
  bgChrome: SoftPalette.CanvasLight,
  bgHover: "rgba(20, 20, 18, 0.05)",
  primaryContainer: "#F6EBE8",
  onPrimaryContainer: SoftPalette.InkLight,
  primaryEdge: "#E3C6C3",
  outline: "rgba(20, 20, 18, 0.22)",
  track: "#CAC7C1",
  block: SoftPalette.Block,
  onBlock: SoftPalette.OnBlock,
  inverse: SoftPalette.Block,
  onInverse: SoftPalette.OnBlock,
  onlineDot: SoftPalette.OnlineDot,
  warnBg: "rgba(224, 162, 58, 0.18)",
  warnText: "#7A5410",
  shadowOverlay: "0 28px 64px -24px rgba(0, 0, 0, 0.38), 0 2px 8px rgba(0, 0, 0, 0.08)",
  dangerBg: "rgba(179, 38, 30, 0.08)",
  dangerText: "#B3261E",
  okBg: "rgba(62, 142, 105, 0.13)",
  okText: "#2E7253",
  shadowCard: "0 1px 2px rgba(0, 0, 0, 0.05), 0 10px 26px -18px rgba(0, 0, 0, 0.24)",
  tones: tintedTones(SoftPalette.SurfaceLight, SoftPalette.InkLight, 0.07, LIGHT_TONE_ACCENTS),
};

const DARK_THEME: DesktopTheme = {
  isDark: true,
  isAmoled: false,
  bgPage: SoftPalette.CanvasDark,
  bgCard: SoftPalette.SurfaceDark,
  bgCardAlt: "#262623",
  bgPill: SoftPalette.FillDark,
  glassBg: SoftPalette.CanvasDark,
  glassFrost: SoftPalette.SurfaceDark,
  glassRim: SoftPalette.HairlineDark,
  borderSubtle: SoftPalette.HairlineDark,
  textPrimary: SoftPalette.InkDark,
  textMuted: "#A3A098",
  brandBlue: SoftPalette.ClaretBright,
  brandBlueEnd: "#E9A096",
  brandBlueSoft: "rgba(224, 140, 130, 0.18)",
  accentText: SoftPalette.ClaretBright,
  sandBeige: "#262623",
  tilePhotos: "#302825",
  tilePhotosFg: SoftPalette.InkDark,
  tileVideos: "#2E2E2B",
  tileVideosFg: SoftPalette.InkDark,
  tileAudio: "#312A2A",
  tileAudioFg: SoftPalette.InkDark,
  tileDocs: "#312C23",
  tileDocsFg: SoftPalette.InkDark,
  tileApps: "#2B2B28",
  tileAppsFg: SoftPalette.InkDark,
  tileArchived: "#2A2C2C",
  tileArchivedFg: SoftPalette.InkDark,
  tileTextDark: SoftPalette.InkDark,
  accentSolid: SoftPalette.ClaretBright,
  accentSolidHover: "#E9A096",
  onAccent: SoftPalette.Block,
  bgChrome: SoftPalette.CanvasDark,
  bgHover: "rgba(255, 255, 255, 0.07)",
  primaryContainer: "#382D29",
  onPrimaryContainer: SoftPalette.InkDark,
  primaryEdge: "#5F433E",
  outline: "rgba(255, 255, 255, 0.24)",
  track: "#3C3C38",
  block: SoftPalette.SurfaceDark,
  onBlock: SoftPalette.InkDark,
  inverse: SoftPalette.InkDark,
  onInverse: SoftPalette.Block,
  onlineDot: SoftPalette.OnlineDotDark,
  warnBg: "rgba(226, 184, 105, 0.16)",
  warnText: "#E2B869",
  shadowOverlay: "0 28px 64px -20px rgba(0, 0, 0, 0.75), 0 2px 8px rgba(0, 0, 0, 0.4)",
  dangerBg: "rgba(255, 138, 122, 0.14)",
  dangerText: "#FF8A7A",
  okBg: "rgba(79, 216, 149, 0.14)",
  okText: "#4FD895",
  shadowCard: "inset 0 1px 0 rgba(255, 255, 255, 0.04)",
  tones: tintedTones(SoftPalette.SurfaceDark, SoftPalette.InkDark, 0.1, DARK_TONE_ACCENTS),
};

const AMOLED_THEME: DesktopTheme = {
  ...DARK_THEME,
  isAmoled: true,
  bgPage: SoftPalette.CanvasAmoled,
  bgCard: SoftPalette.SurfaceAmoled,
  bgCardAlt: "#202020",
  bgPill: SoftPalette.FillAmoled,
  glassBg: SoftPalette.CanvasAmoled,
  glassFrost: SoftPalette.SurfaceAmoled,
  sandBeige: "#202020",
  primaryContainer: "#332726",
  primaryEdge: "#553B38",
  track: "#363636",
  block: SoftPalette.SurfaceAmoled,
  bgChrome: SoftPalette.CanvasAmoled,
  tones: tintedTones(SoftPalette.SurfaceAmoled, SoftPalette.InkDark, 0.1, DARK_TONE_ACCENTS),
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
