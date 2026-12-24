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
const LIGHT_TONE_ACCENTS: Omit<ToneAccents, "blue"> = {
  lavender: "#3A3835",
  ice: "#9C5262",
  honey: "#8A6420",
  peach: "#6A675F",
  blush: "#4F5B66",
  sage: "#2E7253",
};

const DARK_TONE_ACCENTS: Omit<ToneAccents, "blue"> = {
  lavender: "#C9C6BE",
  ice: "#E3A3AE",
  honey: "#E2B869",
  peach: "#A9A69E",
  blush: "#9FB3C4",
  sage: "#7CC7A2",
};

/** A surface palette: page, card, fill and quiet text, for light and for dark. */
export interface SkinSpec {
  id: UiSkin;
  label: string;
  light: { canvas: string; card: string; fill: string; mute: string; wash: string };
  dark: { canvas: string; card: string; fill: string; mute: string; wash: string };
}

export type UiSkin = "paper" | "mist" | "sage" | "snow";
export type UiAccent = "claret" | "ochre" | "pine" | "azure" | "iris" | "mulberry";

/**
 * The surface palettes offered in Settings. The dark Snow palette is pure black. `wash` is the
 * palette's hue stated plainly; it colors only the palette's picture in Settings, so the four can
 * be told apart at a glance.
 */
export const UI_SKINS: readonly SkinSpec[] = [
  {
    id: "paper",
    label: "Paper",
    light: { canvas: SoftPalette.CanvasLight, card: SoftPalette.SurfaceLight, fill: SoftPalette.FillLight, mute: "#75726A", wash: "#E2D2B0" },
    dark: { canvas: SoftPalette.CanvasDark, card: SoftPalette.SurfaceDark, fill: SoftPalette.FillDark, mute: "#A3A098", wash: "#5A4A30" },
  },
  {
    id: "mist",
    label: "Mist",
    light: { canvas: "#E9ECF0", card: "#FFFFFF", fill: "#DCE1E7", mute: "#6C737C", wash: "#B4C6DE" },
    dark: { canvas: "#090B0E", card: "#1A1E24", fill: "#2D323A", mute: "#A0A7B1", wash: "#2E4460" },
  },
  {
    id: "sage",
    label: "Sage",
    light: { canvas: "#E8ECE3", card: "#FDFEFB", fill: "#DAE0D3", mute: "#6E7467", wash: "#B5CCA6" },
    dark: { canvas: "#090C09", card: "#1A1F1A", fill: "#2C332C", mute: "#A0A89B", wash: "#33502F" },
  },
  {
    id: "snow",
    label: "Snow",
    light: { canvas: "#EFEFEF", card: "#FFFFFF", fill: "#E2E2E2", mute: "#727272", wash: "#FFFFFF" },
    dark: { canvas: SoftPalette.CanvasAmoled, card: SoftPalette.SurfaceAmoled, fill: SoftPalette.FillAmoled, mute: "#A6A6A6", wash: "#454545" },
  },
];

/** The accents offered in Settings: the color on light surfaces and its lighter form for dark ones. */
export const UI_ACCENTS: readonly { id: UiAccent; label: string; light: string; dark: string }[] = [
  { id: "claret", label: "Claret", light: SoftPalette.Claret, dark: SoftPalette.ClaretBright },
  { id: "ochre", label: "Ochre", light: "#85601E", dark: "#E2B869" },
  { id: "pine", label: "Pine", light: "#2F6B52", dark: "#7CC7A2" },
  { id: "azure", label: "Azure", light: "#2C5F8F", dark: "#7FB2E3" },
  { id: "iris", label: "Iris", light: "#4F4FB0", dark: "#A3A4F2" },
  { id: "mulberry", label: "Mulberry", light: "#7E3F78", dark: "#CF94CB" },
];

/** The stored palette name as one of the offered palettes; anything else is the default. */
export function normalizeUiSkin(raw: string | undefined | null): UiSkin {
  const wanted = (raw ?? "").trim().toLowerCase();
  return UI_SKINS.find((skin) => skin.id === wanted)?.id ?? "paper";
}

/** The stored accent name as one of the offered accents. `dynamic` (system colors) has no desktop source, so it is the default here. */
export function normalizeUiAccent(raw: string | undefined | null): UiAccent {
  const wanted = (raw ?? "").trim().toLowerCase();
  return UI_ACCENTS.find((accent) => accent.id === wanted)?.id ?? "claret";
}

/** `#RRGGBB` as an `rgba()` color. */
export function withAlpha(hex: string, alpha: number): string {
  const channel = (i: number) => parseInt(hex.slice(i, i + 2), 16);
  return `rgba(${channel(1)}, ${channel(3)}, ${channel(5)}, ${alpha})`;
}

function buildTheme(isDark: boolean, skinId: UiSkin, accentId: UiAccent): DesktopTheme {
  const skin = UI_SKINS.find((s) => s.id === skinId) ?? UI_SKINS[0];
  const accentSpec = UI_ACCENTS.find((a) => a.id === accentId) ?? UI_ACCENTS[0];
  const surface = isDark ? skin.dark : skin.light;
  const accent = isDark ? accentSpec.dark : accentSpec.light;
  const ink = isDark ? SoftPalette.InkDark : SoftPalette.InkLight;
  const hairline = isDark ? SoftPalette.HairlineDark : SoftPalette.HairlineLight;
  // Quiet text is a step darker than the palette's own on light surfaces, so it stays readable on the page.
  const muted = isDark ? surface.mute : mixHex(surface.mute, SoftPalette.InkLight, 0.1);
  const cardAlt = isDark ? mixHex(surface.card, surface.fill, 0.5) : mixHex(surface.card, surface.canvas, 0.5);
  const accentHover = isDark ? mixHex(accent, "#FFFFFF", 0.2) : mixHex(accent, "#000000", 0.14);
  const toneAccents: ToneAccents = { blue: accent, ...(isDark ? DARK_TONE_ACCENTS : LIGHT_TONE_ACCENTS) };
  const tint = isDark ? 0.1 : 0.07;
  const tile = (hue: string) => mixHex(surface.card, hue, tint);

  return {
    isDark,
    isAmoled: isDark && skin.id === "snow",
    bgPage: surface.canvas,
    bgCard: surface.card,
    bgCardAlt: cardAlt,
    bgPill: surface.fill,
    glassBg: surface.canvas,
    glassFrost: surface.card,
    glassRim: hairline,
    borderSubtle: hairline,
    textPrimary: ink,
    textMuted: muted,
    brandBlue: accent,
    brandBlueEnd: accentHover,
    brandBlueSoft: withAlpha(accent, isDark ? 0.18 : 0.12),
    accentText: accent,
    sandBeige: cardAlt,
    tilePhotos: tile(toneAccents.blue),
    tilePhotosFg: ink,
    tileVideos: tile(toneAccents.lavender),
    tileVideosFg: ink,
    tileAudio: tile(toneAccents.ice),
    tileAudioFg: ink,
    tileDocs: tile(toneAccents.honey),
    tileDocsFg: ink,
    tileApps: tile(toneAccents.peach),
    tileAppsFg: ink,
    tileArchived: tile(toneAccents.blush),
    tileArchivedFg: ink,
    tileTextDark: ink,
    accentSolid: accent,
    accentSolidHover: accentHover,
    onAccent: isDark ? SoftPalette.Block : "#FFFFFF",
    bgChrome: surface.canvas,
    bgHover: isDark ? "rgba(255, 255, 255, 0.07)" : "rgba(20, 20, 18, 0.05)",
    primaryContainer: mixHex(surface.card, accent, isDark ? 0.14 : 0.1),
    onPrimaryContainer: ink,
    primaryEdge: mixHex(surface.card, accent, isDark ? 0.34 : 0.3),
    outline: isDark ? "rgba(255, 255, 255, 0.24)" : "rgba(20, 20, 18, 0.22)",
    track: mixHex(surface.canvas, ink, isDark ? 0.22 : 0.17),
    block: isDark ? surface.card : SoftPalette.Block,
    onBlock: isDark ? SoftPalette.InkDark : SoftPalette.OnBlock,
    inverse: isDark ? SoftPalette.InkDark : SoftPalette.Block,
    onInverse: isDark ? SoftPalette.Block : SoftPalette.OnBlock,
    onlineDot: isDark ? SoftPalette.OnlineDotDark : SoftPalette.OnlineDot,
    warnBg: isDark ? "rgba(226, 184, 105, 0.16)" : "rgba(224, 162, 58, 0.18)",
    warnText: isDark ? "#E2B869" : "#7A5410",
    shadowOverlay: isDark
      ? "0 28px 64px -20px rgba(0, 0, 0, 0.75), 0 2px 8px rgba(0, 0, 0, 0.4)"
      : "0 28px 64px -24px rgba(0, 0, 0, 0.38), 0 2px 8px rgba(0, 0, 0, 0.08)",
    dangerBg: isDark ? "rgba(255, 138, 122, 0.14)" : "rgba(179, 38, 30, 0.08)",
    dangerText: isDark ? "#FF8A7A" : "#B3261E",
    okBg: isDark ? "rgba(79, 216, 149, 0.14)" : "rgba(62, 142, 105, 0.13)",
    okText: isDark ? "#4FD895" : "#2E7253",
    shadowCard: isDark
      ? "inset 0 1px 0 rgba(255, 255, 255, 0.04)"
      : "0 1px 2px rgba(0, 0, 0, 0.05), 0 10px 26px -18px rgba(0, 0, 0, 0.24)",
    tones: tintedTones(surface.card, ink, tint, toneAccents),
  };
}

/* One object per combination, so a theme keeps its identity between renders. */
const THEME_CACHE = new Map<string, DesktopTheme>();

/** Whether `pref` resolves to a dark interface on this machine right now. */
export function prefersDark(pref: ThemePreference): boolean {
  if (pref === "Dark" || pref === "Amoled") return true;
  if (pref === "Light") return false;
  return typeof window !== "undefined" && Boolean(window.matchMedia?.("(prefers-color-scheme: dark)").matches);
}

/**
 * The colors for a mode, a surface palette and an accent. The older `Amoled` mode is dark with
 * the Snow palette.
 */
export function resolveDesktopTheme(pref: ThemePreference, skin?: string | null, accent?: string | null): DesktopTheme {
  const isDark = prefersDark(pref);
  const skinId = pref === "Amoled" ? "snow" : normalizeUiSkin(skin);
  const accentId = normalizeUiAccent(accent);
  const key = `${isDark ? "d" : "l"}:${skinId}:${accentId}`;
  let theme = THEME_CACHE.get(key);
  if (!theme) {
    theme = buildTheme(isDark, skinId, accentId);
    THEME_CACHE.set(key, theme);
  }
  return theme;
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
