import React, { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopOptions,
  DesktopStorageReport,
  HistoryEntry,
  QuickSaveMode,
  SaveLocationRules,
  SendMode,
  TransferProgressSnapshot,
  VisibilityMode,
} from "../../bridge";
import type { TabId } from "../../App";
import { DesktopTheme, UI, formatTimer, microLabel } from "../../theme";
import {
  LucideBan,
  LucideCheck,
  LucideChevronRight,
  LucideCopy,
  LucideEllipsisVertical,
  LucideFolderOpen,
  LucideArrowUpRight,
  LucideRotateCw,
  LucideTrash2,
  LucideX,
} from "../LucideIcons";
import { getTransferStatusVisual } from "../../utils/transferHelpers";
import type { ActiveModal } from "../Modals";
import { FilePicture, PaperObject, PaperObjectName, usePreview } from "../PaperArt";

export interface ScreenSharedProps {
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  qrSvg: string;
  pairingQrSvg: string;
  retryableTransferIds: string[];
  searchQuery: string;
  setSearchQuery: (q: string) => void;
  selectedPeerId: string;
  setSelectedPeerId: (id: string) => void;
  selectedMultiPeerIds: string[];
  onToggleMultiPeerId: (id: string) => void;
  onSendStagedToMultiplePeers: (deviceIds: string[]) => Promise<void>;
  downloads: DesktopFileEntry[];
  selectedCategory: string;
  setSelectedCategory: (cat: string) => void;
  storageReport: DesktopStorageReport | null;
  filesLoadError: string | null;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onOpenModal: (m: ActiveModal) => void;
  /** Opens a screen, and with `section` a given entry of that screen's menu. */
  onNavigateTab: (tab: TabId, section?: string) => void;
  /** The menu entry that is open on each screen; empty until the user or an action picks one. */
  sections: Partial<Record<TabId, string>>;
  /** Resolves to `true` when the user picked something and it was staged, `false` on cancel or error. */
  onPickAndStage: (folder: boolean, navigateToTransfer?: boolean, shareToWeb?: boolean) => Promise<boolean>;
  onStagePaths: (paths: string[], shareToWeb?: boolean) => Promise<void>;
  onShareStagedToWeb: () => Promise<void>;
  onSendStagedToPeer: (deviceId: string) => Promise<void>;
  onRetryTransfer: (transferId: string) => Promise<void>;
  onShareStagedToRoom: () => Promise<void>;
  onScanNetwork: () => Promise<void>;
  onCopy: (value: string, label: string) => void;
  onOpenDownloads: () => Promise<void>;
  onOpenFile: (path: string) => Promise<void>;
  onRevealInFolder: (path: string) => Promise<void>;
  onPickDownloadFolder: () => Promise<void>;
  onUpdateSaveRules: (rules: SaveLocationRules) => Promise<void>;
  onUpdateBandwidthLimits: (maxUploadBytesPerSec: number, maxDownloadBytesPerSec: number) => Promise<void>;
  onCleanTempFiles: () => Promise<void>;
  onRunDiagnostics: () => void;
  /** The system firewall keeps other devices from reaching this computer. */
  firewallBlocked?: boolean;
  onAllowInFirewall?: () => Promise<void>;
  onVaultLockPath: (path: string) => Promise<void>;
  onTrashMovePath: (path: string) => Promise<void>;
  onQueueForOfflinePeer?: (deviceId: string) => Promise<void>;
  onSyncFolderDelta?: (deviceId: string) => Promise<void>;
  onPushClipboardNow?: () => Promise<void>;
  onUpdateRelayConfig?: (enableInternetRelayOptIn: boolean, relayServerUrl: string) => Promise<void>;
  onSetLocalSendCompat?: (enabled: boolean) => Promise<void>;
  onUpdateDesktopOptions?: (options: DesktopOptions) => Promise<void>;
  onNotify: (msg: string) => void;
  /** Whether the less common controls are shown. A view preference, kept by the window. */
  showAdvanced: boolean;
  onSetShowAdvanced: (next: boolean) => void;
  reduceMotion: boolean;
  onSetReduceMotion: (next: boolean) => void;
  /** Whether Home draws the devices around this one as a radar or as a list. Kept by the window. */
  nearbyView: NearbyView;
  onSetNearbyView: (next: NearbyView) => void;
}

export type NearbyView = "radar" | "list";

/**
 * Text that may run long (names, paths, lists of files): it wraps, breaking inside a word when it
 * must, and only after `lines` full lines is the rest elided.
 */
export function clampLines(lines: number): React.CSSProperties {
  return {
    display: "-webkit-box",
    WebkitBoxOrient: "vertical",
    WebkitLineClamp: lines,
    overflow: "hidden",
    overflowWrap: "anywhere",
  };
}

/** Temporary and partial files in the storage bar. */
export const SoftAmber = "#E0A23A";

/** A hairline card on the page. Give the element the `ns-card` class so lists inside it pick the nested fill. */
export function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.bgCard,
    borderRadius: UI.radiusCard,
    padding: 22,
    color: theme.textPrimary,
  };
}

/**
 * Buttons, in the order of emphasis: `primary` is filled, `soft` is tonal, `neutral` is outlined
 * and `text` is a small tonal button for side actions. `danger` is a destructive action.
 */
export function btnStyle(
  theme: DesktopTheme,
  tone: "primary" | "neutral" | "danger" | "soft" | "text" = "neutral",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: { bg: theme.accentSolid, fg: theme.onAccent, border: "transparent" },
    neutral: { bg: theme.bgCard, fg: theme.textPrimary, border: theme.borderSubtle },
    danger: { bg: theme.bgCard, fg: theme.dangerText, border: theme.borderSubtle },
    soft: { bg: theme.bgPill, fg: theme.textPrimary, border: "transparent" },
    text: { bg: theme.bgPill, fg: theme.textPrimary, border: "transparent" },
  }[tone];
  return {
    border: `1px solid ${map.border}`,
    borderRadius: UI.radiusButton,
    minHeight: tone === "text" ? 32 : UI.controlHeight,
    padding: tone === "text" ? "0 13px" : "0 16px",
    fontSize: tone === "text" ? 12.5 : 13.5,
    fontWeight: tone === "text" ? 500 : 400,
    lineHeight: 1.2,
    background: map.bg,
    color: map.fg,
    boxShadow: tone === "neutral" || tone === "danger" ? theme.shadowCard : "none",
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.45 : 1,
    whiteSpace: "nowrap",
    display: "inline-flex",
    alignItems: "center",
    justifyContent: "center",
    gap: tone === "text" ? 6 : 8,
  };
}

/** A round, icon-only button. Give it an `aria-label` and a `title`: the icon alone names nothing. */
export function iconBtnStyle(theme: DesktopTheme, tone: "neutral" | "danger" | "soft" = "neutral"): React.CSSProperties {
  return {
    ...btnStyle(theme, tone),
    width: UI.controlHeight,
    minWidth: UI.controlHeight,
    padding: 0,
    border: "1px solid transparent",
    boxShadow: "none",
    color: tone === "neutral" ? theme.textMuted : btnStyle(theme, tone).color,
    background: tone === "soft" ? btnStyle(theme, tone).background : "transparent",
  };
}

/** The heading of a section: a title, an optional line under it, and the section's actions. */
export function SectionHeader({
  theme,
  title,
  subtitle,
  children,
}: {
  theme: DesktopTheme;
  title: React.ReactNode;
  subtitle?: React.ReactNode;
  children?: React.ReactNode;
}) {
  return (
    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
      <div style={{ minWidth: 0 }}>
        <h2 className="ns-section-title" style={{ margin: 0 }}>
          {title}
        </h2>
        {subtitle && (
          <div style={{ fontSize: 13, fontWeight: 400, color: theme.textMuted, marginTop: 5 }}>{subtitle}</div>
        )}
      </div>
      {children && <div style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}>{children}</div>}
    </div>
  );
}

/** A small rounded label for a state such as "Online" or "My device". */
export function StatusChip({
  theme,
  tone = "neutral",
  children,
}: {
  theme: DesktopTheme;
  tone?: "neutral" | "accent" | "ok" | "danger" | "warn";
  children: React.ReactNode;
}) {
  // A hairline pill: the state is carried by the color of the words and of the border.
  const map = {
    neutral: { fg: theme.textMuted, border: theme.outline },
    accent: { fg: theme.accentText, border: theme.primaryEdge },
    ok: { fg: theme.okText, border: theme.isDark ? "rgba(79, 216, 149, 0.45)" : "rgba(62, 142, 105, 0.5)" },
    danger: { fg: theme.dangerText, border: theme.isDark ? "rgba(255, 138, 122, 0.45)" : "rgba(179, 38, 30, 0.4)" },
    warn: { fg: theme.warnText, border: theme.isDark ? "rgba(226, 184, 105, 0.45)" : "rgba(122, 84, 16, 0.4)" },
  }[tone];
  return (
    <span
      style={{
        ...microLabel(map.fg),
        lineHeight: "20px",
        padding: "0 8px",
        borderRadius: UI.radiusButton,
        background: theme.bgCard,
        border: `1px solid ${map.border}`,
        whiteSpace: "nowrap",
        flexShrink: 0,
      }}
    >
      {children}
    </span>
  );
}

export function SwitchToggle({
  checked,
  onChange,
  theme,
  label,
  hint,
}: {
  checked: boolean;
  onChange: (next: boolean) => void;
  theme: DesktopTheme;
  label: string;
  hint?: string;
}) {
  return (
    <label
      className="ns-switch-row"
      style={{
        display: "flex",
        justifyContent: "space-between",
        alignItems: "center",
        gap: 16,
        minHeight: 56,
        padding: "10px 16px",
        cursor: "pointer",
      }}
    >
      <div style={{ minWidth: 0 }}>
        <div style={{ fontSize: 14, fontWeight: 400, letterSpacing: "-0.01em", color: theme.textPrimary }}>{label}</div>
        {hint && <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 2 }}>{hint}</div>}
      </div>
      <div style={{ position: "relative", flexShrink: 0 }}>
        <input
          type="checkbox"
          className="ns-switch-input"
          checked={checked}
          onChange={(e) => onChange(e.target.checked)}
          style={{
            position: "absolute",
            opacity: 0,
            width: 46,
            height: 28,
            margin: 0,
            cursor: "pointer",
          }}
        />
        <div
          className="ns-switch-track"
          style={{
            width: 46,
            height: 28,
            borderRadius: UI.radiusButton,
            background: checked ? theme.accentSolid : theme.track,
            padding: 3,
            boxSizing: "border-box",
            display: "flex",
            alignItems: "center",
          }}
        >
          <div
            className="ns-switch-thumb"
            style={{
              width: 22,
              height: 22,
              borderRadius: "50%",
              background: theme.isDark ? "#F6F4EE" : "#FFFFFF",
              boxShadow: "0 1px 3px rgba(0, 0, 0, 0.25)",
              transform: checked ? "translateX(18px)" : "translateX(0)",
            }}
          />
        </div>
      </div>
    </label>
  );
}

export function isTransferTerminalStatus(status: TransferProgressSnapshot["status"]): boolean {
  return (
    typeof status !== "string" ||
    status === "Completed" ||
    status === "Cancelled" ||
    status === "Declined"
  );
}

/** The platform name as its maker writes it. */
export function platformLabel(platform: string): string {
  switch (platform) {
    case "MacOs":
      return "macOS";
    case "Ios":
      return "iOS";
    case "ChromeOs":
      return "ChromeOS";
    default:
      return platform;
  }
}

/** The name of the app or function a device was found through. */
export function protocolName(kind: string): string {
  return kind === "QuickShare" ? "Quick Share" : kind;
}

/** The code to compare with the other device, until the first bytes are sent. */
export function codeToCompare(transfer: TransferProgressSnapshot): string | null {
  const isWaiting =
    transfer.status === "Queued" ||
    transfer.status === "AwaitingReceiverApproval" ||
    transfer.status === "InProgress";
  return isWaiting && transfer.bytes_transferred === 0 ? transfer.verification_code ?? null : null;
}

/** How a device stands with the user, in plain words. */
export function trustLabel(trustLevel: string): string {
  switch (trustLevel) {
    case "MyDevice":
      return "My device";
    case "Unknown":
      return "Not paired";
    case "Trusted":
      return "Paired";
    default:
      return trustLevel;
  }
}

/** The mark of a finished or running transfer, drawn rather than typed so it matches the other icons. */
export function TransferStatusIcon({ kind, size = 17 }: { kind: "completed" | "failed" | "cancelled" | "active"; size?: number }) {
  if (kind === "completed") return <LucideCheck size={size} />;
  if (kind === "failed") return <LucideX size={size} />;
  if (kind === "cancelled") return <LucideBan size={size} />;
  return <LucideRotateCw size={size} />;
}

/* ---------- Choices ---------- */

export interface ChoiceOption<T extends string> {
  value: T;
  label: string;
  hint?: string;
  /** A short live fact beside the label, such as the time left. */
  note?: string;
}

/** Every option of a one-of-many choice, spelled out, with the chosen one marked. */
export function OptionList<T extends string>({
  theme,
  label,
  options,
  value,
  onPick,
}: {
  theme: DesktopTheme;
  label: string;
  options: readonly ChoiceOption<T>[];
  value: T;
  onPick: (value: T) => void;
}) {
  const ref = useRef<HTMLDivElement | null>(null);
  const move = (e: React.KeyboardEvent) => {
    const step = e.key === "ArrowDown" || e.key === "ArrowRight" ? 1 : e.key === "ArrowUp" || e.key === "ArrowLeft" ? -1 : 0;
    if (step === 0) return;
    e.preventDefault();
    const radios = Array.from(ref.current?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? []);
    const at = radios.indexOf(document.activeElement as HTMLButtonElement);
    radios[(at + step + radios.length) % radios.length]?.focus();
  };
  return (
    <div ref={ref} role="radiogroup" aria-label={label} className="ns-options" onKeyDown={move}>
      {options.map((option) => {
        const on = option.value === value;
        return (
          <button
            key={option.value}
            type="button"
            role="radio"
            aria-checked={on}
            tabIndex={on || !options.some((o) => o.value === value) ? 0 : -1}
            className="ns-option"
            onClick={() => onPick(option.value)}
          >
            <span className={on ? "ns-check is-on" : "ns-check"} aria-hidden="true">
              <LucideCheck size={14} />
            </span>
            <span style={{ flex: 1, minWidth: 0 }}>
              <span style={{ display: "flex", alignItems: "baseline", gap: 8, fontSize: 13.5, fontWeight: 500 }}>
                <span>{option.label}</span>
                {option.note && <span style={{ color: theme.accentText, fontSize: 12.5 }}>{option.note}</span>}
              </span>
              {option.hint && (
                <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted, lineHeight: 1.4, marginTop: 1 }}>
                  {option.hint}
                </span>
              )}
            </span>
          </button>
        );
      })}
    </div>
  );
}

/**
 * A small panel attached to the control that opened it. It is drawn above the panes, so a pane's
 * scroll area never cuts it, and it closes on Escape, on a click elsewhere and when the page moves.
 */
export function Popover({
  theme,
  anchor,
  label,
  width = 330,
  onClose,
  children,
}: {
  theme: DesktopTheme;
  anchor: HTMLElement;
  label: string;
  width?: number;
  onClose: () => void;
  children: React.ReactNode;
}) {
  const panelRef = useRef<HTMLDivElement | null>(null);
  const [place, setPlace] = useState<{ left: number; top: number; maxHeight: number } | null>(null);
  const closeRef = useRef(onClose);
  closeRef.current = onClose;

  useLayoutEffect(() => {
    const panel = panelRef.current;
    if (!panel) return;
    const a = anchor.getBoundingClientRect();
    const margin = 10;
    const height = panel.scrollHeight + 2;
    const below = window.innerHeight - a.bottom - margin - 6;
    const above = a.top - margin - 6;
    const openBelow = height <= below || below >= above;
    const maxHeight = Math.max(160, openBelow ? below : above);
    const shown = Math.min(height, maxHeight);
    // Lined up with the anchor's nearer edge, and always inside the window.
    const wanted = a.left + a.width / 2 < window.innerWidth / 2 ? a.left : a.right - width;
    setPlace({
      left: Math.max(margin, Math.min(wanted, window.innerWidth - width - margin)),
      top: openBelow ? a.bottom + 6 : a.top - 6 - shown,
      maxHeight,
    });
  }, [anchor, width]);

  const placed = place !== null;
  useEffect(() => {
    if (!placed) return;
    const panel = panelRef.current;
    (
      panel?.querySelector<HTMLElement>('[role="radio"][aria-checked="true"]') ??
      panel?.querySelector<HTMLElement>("button, input, select")
    )?.focus({ preventScroll: true });
  }, [placed]);

  useEffect(() => {
    const inside = (target: EventTarget | null) =>
      target instanceof Node && (panelRef.current?.contains(target) || anchor.contains(target));
    const onPointer = (e: PointerEvent) => {
      if (!inside(e.target)) closeRef.current();
    };
    const onScroll = (e: Event) => {
      if (!inside(e.target)) closeRef.current();
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      e.preventDefault();
      e.stopPropagation();
      closeRef.current();
      anchor.focus();
    };
    const onResize = () => closeRef.current();
    document.addEventListener("pointerdown", onPointer, true);
    document.addEventListener("scroll", onScroll, true);
    document.addEventListener("keydown", onKey, true);
    window.addEventListener("resize", onResize);
    return () => {
      document.removeEventListener("pointerdown", onPointer, true);
      document.removeEventListener("scroll", onScroll, true);
      document.removeEventListener("keydown", onKey, true);
      window.removeEventListener("resize", onResize);
    };
  }, [anchor]);

  return createPortal(
    <div
      ref={panelRef}
      role="dialog"
      aria-label={label}
      className="ns-popover"
      style={{
        width,
        left: place?.left ?? 0,
        top: place?.top ?? 0,
        maxHeight: place?.maxHeight,
        visibility: placed ? "visible" : "hidden",
        background: theme.bgCard,
        color: theme.textPrimary,
        boxShadow: theme.shadowOverlay,
      }}
    >
      {children}
    </div>,
    anchor.closest(".ns-app-root") ?? document.body,
  );
}

/** A button that names the current choice and opens the full list of options. */
export function ChoiceMenu<T extends string>({
  theme,
  label,
  options,
  value,
  onPick,
  row = false,
  icon,
}: {
  theme: DesktopTheme;
  label: string;
  options: readonly ChoiceOption<T>[];
  value: T;
  onPick: (value: T) => void;
  /** Drawn as a full-width list row with its label, instead of a pill with the value alone. */
  row?: boolean;
  icon?: React.ReactNode;
}) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const current = options.find((option) => option.value === value);
  const shown = current ? [current.label, current.note].filter(Boolean).join(" · ") : "Choose";
  const toggle = (e: React.MouseEvent<HTMLElement>) => {
    const target = e.currentTarget;
    setAnchor((prev) => (prev ? null : target));
  };
  return (
    <>
      <button
        type="button"
        aria-haspopup="dialog"
        aria-expanded={anchor !== null}
        aria-label={`${label}: ${shown}`}
        onClick={toggle}
        className={row ? "ns-row ns-row-hover ns-row-btn" : "ns-pressable"}
        style={row ? undefined : btnStyle(theme, "neutral")}
      >
        {icon && <span style={{ color: theme.textMuted, display: "inline-flex" }}>{icon}</span>}
        {row && <span style={{ flex: "1 0 auto", fontSize: 13.5, fontWeight: 500 }}>{label}</span>}
        <span
          style={
            row
              ? { flex: "0 1 auto", minWidth: 0, textAlign: "end", fontSize: 13, color: theme.textMuted }
              : { minWidth: 0 }
          }
        >
          {shown}
        </span>
        <span aria-hidden="true" style={{ display: "inline-flex", transform: "rotate(90deg)" }}>
          <LucideChevronRight size={15} color={theme.textMuted} />
        </span>
      </button>
      {anchor && (
        <Popover theme={theme} anchor={anchor} label={label} onClose={() => setAnchor(null)}>
          <OptionList
            theme={theme}
            label={label}
            options={options}
            value={value}
            onPick={(next) => {
              const from = anchor;
              setAnchor(null);
              from.focus();
              if (next !== value) onPick(next);
            }}
          />
        </Popover>
      )}
    </>
  );
}

export interface MenuAction {
  label: string;
  icon?: React.ReactNode;
  danger?: boolean;
  onPick: () => void;
}

/** The three-dot button of a row, with what can be done with that row. */
export function ActionMenu({ theme, label, actions }: { theme: DesktopTheme; label: string; actions: readonly MenuAction[] }) {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  return (
    <>
      <button
        type="button"
        className="ns-pressable ns-icon-btn"
        style={iconBtnStyle(theme)}
        aria-haspopup="dialog"
        aria-expanded={anchor !== null}
        aria-label={label}
        title="More"
        onClick={(e) => {
          const target = e.currentTarget;
          setAnchor((prev) => (prev ? null : target));
        }}
      >
        <LucideEllipsisVertical size={17} />
      </button>
      {anchor && (
        <Popover theme={theme} anchor={anchor} label={label} width={230} onClose={() => setAnchor(null)}>
          <div className="ns-options">
            {actions.map((action) => (
              <button
                key={action.label}
                type="button"
                className="ns-option"
                style={{ fontSize: 13.5, fontWeight: 500, color: action.danger ? theme.dangerText : undefined }}
                onClick={() => {
                  anchor.focus();
                  setAnchor(null);
                  action.onPick();
                }}
              >
                {action.icon}
                <span>{action.label}</span>
              </button>
            ))}
          </div>
        </Popover>
      )}
    </>
  );
}

/* ---------- Past transfers ---------- */

export function canRetryOutgoing(
  retryableIds: readonly string[],
  direction: "Sending" | "Receiving",
  transferId: string,
  status?: TransferProgressSnapshot["status"],
): boolean {
  if (direction !== "Sending") return false;
  const { kind } = getTransferStatusVisual(status);
  return (kind === "failed" || kind === "cancelled") && retryableIds.includes(transferId);
}

/** What was sent or received, with a small mark of how it ended. */
export function HistoryPicture({ theme, entry }: { theme: DesktopTheme; entry: HistoryEntry }) {
  const visual = getTransferStatusVisual(entry.status);
  const single = entry.saved_paths.length === 1 ? entry.saved_paths[0] : null;
  const preview = usePreview(single, entry.total_bytes);
  const tone =
    visual.kind === "completed"
      ? { bg: theme.okBg, fg: theme.okText }
      : visual.kind === "failed"
      ? { bg: theme.dangerBg, fg: theme.dangerText }
      : { bg: theme.bgPill, fg: theme.textMuted };
  return (
    <span className="ns-history-picture">
      <FilePicture name={entry.file_names[0] ?? ""} dark={theme.isDark} size={40} preview={preview} />
      <span
        role="img"
        aria-label={visual.label}
        title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
        className="ns-state-mark"
        style={{ background: tone.bg, color: tone.fg }}
      >
        <TransferStatusIcon kind={visual.kind} size={11} />
      </span>
    </span>
  );
}

/** What can be done with a past transfer: the same choices as in the history. */
export function historyActions(p: ScreenSharedProps, entry: HistoryEntry): MenuAction[] {
  const [path] = entry.saved_paths;
  const actions: MenuAction[] = [];
  if (canRetryOutgoing(p.retryableTransferIds, entry.direction, entry.transfer_id, entry.status)) {
    actions.push({ label: "Retry", icon: <LucideRotateCw size={16} />, onPick: () => void p.onRetryTransfer(entry.transfer_id) });
  }
  if (path && entry.saved_paths.length === 1) {
    actions.push({ label: "Open", icon: <LucideArrowUpRight size={16} />, onPick: () => void p.onOpenFile(path) });
  }
  if (path) {
    actions.push({ label: "Show in folder", icon: <LucideFolderOpen size={16} />, onPick: () => void p.onRevealInFolder(path) });
    actions.push({
      label: entry.saved_paths.length === 1 ? "Copy path" : "Copy paths",
      icon: <LucideCopy size={16} />,
      onPick: () => p.onCopy(entry.saved_paths.join("\n"), entry.saved_paths.length === 1 ? "Saved file path" : "Saved file paths"),
    });
  }
  actions.push({
    label: "Remove from history",
    icon: <LucideTrash2 size={16} />,
    danger: true,
    onPick: () => void p.onDispatch({ command: "remove_history_entry", transfer_id: entry.transfer_id }),
  });
  return actions;
}

/* ---------- Receiving ---------- */

/** What the user can choose for visibility: the core's modes, and "everyone" for a limited time. */
export type VisibilityChoice = VisibilityMode | "EveryoneTimed";

export function currentVisibilityChoice(snapshot: CoreStateSnapshot): VisibilityChoice {
  return (snapshot.visibility_timer_remaining_secs ?? 0) > 0 ? "EveryoneTimed" : snapshot.effective_visibility;
}

export function visibilityOptions(snapshot: CoreStateSnapshot): ChoiceOption<VisibilityChoice>[] {
  const left = snapshot.visibility_timer_remaining_secs ?? 0;
  return [
    { value: "Everyone", label: "Everyone nearby", hint: "Any device on this network can find this one" },
    {
      value: "EveryoneTimed",
      label: "Everyone for 10 minutes",
      hint: "Goes back to paired devices or hidden by itself",
      note: left > 0 ? `${formatTimer(left)} left` : undefined,
    },
    { value: "ContactsOnly", label: "Paired devices only", hint: "Your own devices and the ones you paired" },
    { value: "Hidden", label: "Hidden", hint: "Nobody can find this device. You can still send." },
  ];
}

export function visibilityCommand(choice: VisibilityChoice): CoreCommand {
  return choice === "EveryoneTimed"
    ? { command: "enable_everyone_for_ten_minutes" }
    : { command: "set_visibility_mode", mode: choice };
}

/** One line for the place where the state is shown but not changed. */
export function visibilitySummary(snapshot: CoreStateSnapshot): string {
  switch (currentVisibilityChoice(snapshot)) {
    case "EveryoneTimed":
      return `Visible to everyone · ${formatTimer(snapshot.visibility_timer_remaining_secs)}`;
    case "Everyone":
      return "Visible to everyone";
    case "ContactsOnly":
      return "Visible to paired devices";
    default:
      return "Hidden";
  }
}

export const AUTO_ACCEPT_OPTIONS: readonly ChoiceOption<QuickSaveMode>[] = [
  { value: "Off", label: "Ask every time", hint: "You approve each transfer" },
  { value: "Favorites", label: "Paired and favorites", hint: "Saved without asking; every other device still asks" },
  { value: "On", label: "Every device", hint: "Nothing asks. Use it only on a network you trust." },
];

export const SEND_MODE_OPTIONS: readonly ChoiceOption<SendMode>[] = [
  { value: "SingleRecipient", label: "One device", hint: "Files go to the device you choose" },
  { value: "MultipleRecipients", label: "Several devices", hint: "Tick the devices and send to all at once" },
  { value: "ShareViaLink", label: "Web link", hint: "Publish the files as a link any browser can open" },
];

/** Who can find this device and what happens to incoming files, with every option in sight. */
export function ReceiveChoices({
  theme,
  snapshot,
  onDispatch,
}: {
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
}) {
  return (
    <>
      <div className="ns-section-label" style={{ padding: "10px 14px 4px" }}>Who can find this device</div>
      <OptionList
        theme={theme}
        label="Who can find this device"
        options={visibilityOptions(snapshot)}
        value={currentVisibilityChoice(snapshot)}
        onPick={(choice) => void onDispatch(visibilityCommand(choice))}
      />
      <div className="ns-section-label" style={{ padding: "14px 14px 4px" }}>Accept files without asking</div>
      <OptionList
        theme={theme}
        label="Accept files without asking"
        options={AUTO_ACCEPT_OPTIONS}
        value={snapshot.settings.quick_save_mode}
        onPick={(mode) => void onDispatch({ command: "set_quick_save_mode", mode })}
      />
    </>
  );
}

/* ---------- Trust ---------- */

export type TrustChoice = "MyDevice" | "Trusted" | "Unknown" | "Blocked";

export const TRUST_OPTIONS: readonly ChoiceOption<TrustChoice>[] = [
  { value: "MyDevice", label: "My device", hint: "Yours: can share the clipboard, and files wait for it while it is away" },
  { value: "Trusted", label: "Paired", hint: "Someone you know. It finds this device in paired-only mode." },
  { value: "Unknown", label: "Not paired", hint: "Asks each time, like any new device" },
  { value: "Blocked", label: "Blocked", hint: "Cannot find this device or send to it" },
];

/** The one control for how a device is trusted. */
export function TrustMenu({
  theme,
  deviceId,
  trust,
  onDispatch,
  row = false,
}: {
  theme: DesktopTheme;
  deviceId: string;
  trust: string;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  row?: boolean;
}) {
  return (
    <ChoiceMenu<TrustChoice>
      theme={theme}
      row={row}
      label="Trust"
      options={TRUST_OPTIONS}
      value={trust as TrustChoice}
      onPick={(trust_level) => void onDispatch({ command: "set_peer_trust", device_id: deviceId, trust_level })}
    />
  );
}

/* ---------- Panes ---------- */

export interface PaneMenuItem {
  id: string;
  label: string;
  icon?: React.ReactNode;
  badge?: number;
}

/** The menu of a screen: what the view beside it can show. It scrolls on its own. */
export function PaneMenu({
  label,
  groups,
  current,
  onPick,
  footer,
}: {
  label: string;
  groups: { title?: string; items: PaneMenuItem[] }[];
  current: string;
  onPick: (id: string) => void;
  footer?: React.ReactNode;
}) {
  const labelId = useId();
  return (
    <aside className="ns-pane ns-pane-menu" aria-label={label}>
      <nav aria-label={label} className="ns-menu">
        {groups.map((group, i) => (
          <div key={group.title ?? i} className="ns-menu-group" role="group" aria-labelledby={group.title ? `${labelId}-${i}` : undefined}>
            {group.title && (
              <div id={`${labelId}-${i}`} className="ns-section-label ns-menu-title">
                {group.title}
              </div>
            )}
            {group.items.map((item) => {
              const active = item.id === current;
              return (
                <button
                  key={item.id}
                  type="button"
                  className={active ? "ns-menu-btn is-active" : "ns-menu-btn"}
                  aria-current={active ? "true" : undefined}
                  onClick={() => onPick(item.id)}
                >
                  {item.icon}
                  <span style={{ flex: 1, minWidth: 0 }}>{item.label}</span>
                  {item.badge !== undefined && item.badge > 0 && <span className="ns-menu-badge">{item.badge}</span>}
                </button>
              );
            })}
          </div>
        ))}
      </nav>
      {footer && <div className="ns-pane-footer">{footer}</div>}
    </aside>
  );
}

/** The heading of a view: what is open, one line about it, and its actions. */
export function ViewHeader({
  theme,
  title,
  subtitle,
  children,
}: {
  theme: DesktopTheme;
  title: React.ReactNode;
  subtitle?: React.ReactNode;
  children?: React.ReactNode;
}) {
  return (
    <div className="ns-view-head">
      <div style={{ minWidth: 0, flex: "1 1 220px" }}>
        <h2 className="ns-view-title">{title}</h2>
        {subtitle && <div style={{ fontSize: 13, color: theme.textMuted, marginTop: 5, lineHeight: 1.5 }}>{subtitle}</div>}
      </div>
      {children && <div style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}>{children}</div>}
    </div>
  );
}

/** What a view says when it has nothing to show, and what to do about it. */
export function EmptyState({
  theme,
  title,
  picture,
  children,
  actions,
}: {
  theme: DesktopTheme;
  title: string;
  picture?: PaperObjectName;
  children?: React.ReactNode;
  actions?: React.ReactNode;
}) {
  return (
    <div className="ns-empty" style={{ background: theme.bgCard }}>
      {picture && <PaperObject name={picture} theme={theme} />}
      <div style={{ fontSize: 19, fontWeight: 500, letterSpacing: "-0.025em" }}>{title}</div>
      {children && (
        <div style={{ fontSize: 13.5, color: theme.textMuted, lineHeight: 1.55, maxWidth: 440 }}>{children}</div>
      )}
      {actions && <div style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "center", marginTop: 8 }}>{actions}</div>}
    </div>
  );
}

/** "1 file", "3 files". */
export function countOf(n: number, noun: string): string {
  return `${n} ${noun}${n === 1 ? "" : "s"}`;
}
