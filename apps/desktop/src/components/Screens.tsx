import React, { useEffect, useRef, useState } from "react";
import {
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  HistoryEntry,
  SaveLocationRules,
  ThemePreference,
  TransferItemProgress,
  TransferProgressSnapshot,
  desktopApi,
  isTauriRuntime,
} from "../bridge";
import type { TabId } from "../App";
import {
  DesktopTheme,
  UI,
  iconBoxStyle,
  UI_ACCENTS,
  UI_SKINS,
  microLabel,
  normalizeUiAccent,
  normalizeUiSkin,
  withAlpha,
  mixHex,
  monoFact,
  formatBytes,
  formatDateTime,
  formatEta,
  formatTimer,
  formatTransferSpeed,
} from "../theme";
import {
  LucideCompass,
  LucideFileArchive,
  LucideFileText,
  LucideFilm,
  LucideFolderOpen,
  LucideFolderPlus,
  LucideGlobe,
  LucideHash,
  LucideHeadphones,
  LucideImage,
  LucideLayoutGrid,
  LucideLock,
  LucideQrCode,
  LucideSlidersHorizontal,
  LucideSparkles,
  LucideTrash2,
  LucideChevronRight,
  LucideRotateCw,
  LucideSend,
  LucideStar,
  LucideBan,
  LucideCheck,
  LucideEye,
  LucideKeyRound,
  LucideMessageSquare,
  LucideRadio,
  LucideShieldCheck,
  LucideX,
  LucideArrowUpRight,
} from "./LucideIcons";
import {
  BrowseSortMode,
  HistoryFilterMode,
  buildPairedDevicesList,
  bytesPerSecToMbpsInput,
  computeRadarPeerPositions,
  filterBrowseEntries,
  filterHistoryEntries,
  formatBandwidthLimitLabel,
  getFileExtensionBadge,
  getTransferStatusVisual,
  isPreviewableRasterImage,
  mbpsInputToBytesPerSec,
  normalizeBrowseCategory,
  resolveLivePeerStatus,
  sortBrowseEntries,
  toggleBrowsePathSelection,
  toggleSelectAllBrowsePaths,
} from "../utils/transferHelpers";
import { ActiveModal, QrSvgPreview } from "./Modals";
import {
  DeviceAvatar,
  NexSendLogoMark,
  SegmentedCodeStrip,
  TransferDial,
} from "./ShowcaseArtwork";

export interface ScreenSharedProps {
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  qrSvg: string;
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
  onNavigateTab: (tab: TabId) => void;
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
  onVaultLockPath: (path: string) => Promise<void>;
  onTrashMovePath: (path: string) => Promise<void>;
  onQueueForOfflinePeer?: (deviceId: string) => Promise<void>;
  onSyncFolderDelta?: (deviceId: string) => Promise<void>;
  onPushClipboardNow?: () => Promise<void>;
  onUpdateRelayConfig?: (enableInternetRelayOptIn: boolean, relayServerUrl: string) => Promise<void>;
  onSetLocalSendCompat?: (enabled: boolean) => Promise<void>;
  onNotify: (msg: string) => void;
  /** Whether the less common controls are shown. A view preference, kept by the window. */
  showAdvanced: boolean;
  onSetShowAdvanced: (next: boolean) => void;
  reduceMotion: boolean;
  onSetReduceMotion: (next: boolean) => void;
}

/** A hairline card on the page. Give the element the `ns-card` class so lists inside it pick the nested fill. */
/**
 * Text that may run long (names, paths, lists of files): it wraps, breaking inside a word when it
 * must, and only after `lines` full lines is the rest elided.
 */
function clampLines(lines: number): React.CSSProperties {
  return {
    display: "-webkit-box",
    WebkitBoxOrient: "vertical",
    WebkitLineClamp: lines,
    overflow: "hidden",
    overflowWrap: "anywhere",
  };
}

/** Temporary and partial files in the storage bar. */
const SoftAmber = "#E0A23A";

function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.bgCard,
    borderRadius: UI.radiusCard,
    padding: 22,
    color: theme.textPrimary,
  };
}

/**
 * Buttons, in the order of emphasis: `primary` is filled, `soft` is tonal, `neutral` is outlined
 * and `text` has no container. `danger` is the tonal form of a destructive action.
 */
function btnStyle(
  theme: DesktopTheme,
  tone: "primary" | "neutral" | "danger" | "soft" | "text" = "neutral",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: { bg: theme.accentSolid, fg: theme.onAccent, border: "transparent" },
    neutral: { bg: theme.bgCard, fg: theme.textPrimary, border: theme.borderSubtle },
    danger: { bg: theme.bgCard, fg: theme.dangerText, border: theme.borderSubtle },
    soft: { bg: theme.bgPill, fg: theme.textPrimary, border: "transparent" },
    text: { bg: "transparent", fg: theme.textPrimary, border: "transparent" },
  }[tone];
  // A text button is a quiet link: the small monospaced label, in ink.
  const typography: React.CSSProperties =
    tone === "text"
      ? { ...microLabel(), lineHeight: 1.2 }
      : { fontSize: 13.5, fontWeight: 400, lineHeight: 1.2 };
  return {
    border: `1px solid ${map.border}`,
    borderRadius: UI.radiusButton,
    minHeight: UI.controlHeight,
    padding: tone === "text" ? "0 10px" : "0 16px",
    ...typography,
    background: map.bg,
    color: map.fg,
    boxShadow: tone === "neutral" || tone === "danger" ? theme.shadowCard : "none",
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.45 : 1,
    whiteSpace: "nowrap",
    display: "inline-flex",
    alignItems: "center",
    justifyContent: "center",
    gap: 8,
  };
}

/** A round, icon-only button. Give it an `aria-label` and a `title`: the icon alone names nothing. */
function iconBtnStyle(theme: DesktopTheme, tone: "neutral" | "danger" | "soft" = "neutral"): React.CSSProperties {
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
function SectionHeader({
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
function StatusChip({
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

function SwitchToggle({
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

function isTransferTerminalStatus(status: TransferProgressSnapshot["status"]): boolean {
  return (
    typeof status !== "string" ||
    status === "Completed" ||
    status === "Cancelled" ||
    status === "Declined"
  );
}

/** The platform name as its maker writes it. */
function platformLabel(platform: string): string {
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

/** How a device stands with the user, in plain words. */
function trustLabel(trustLevel: string): string {
  switch (trustLevel) {
    case "MyDevice":
      return "My device";
    case "Unknown":
      return "Not paired";
    default:
      return trustLevel;
  }
}

/** The mark of a finished or running transfer, drawn rather than typed so it matches the other icons. */
function TransferStatusIcon({ kind, size = 17 }: { kind: "completed" | "failed" | "cancelled" | "active"; size?: number }) {
  if (kind === "completed") return <LucideCheck size={size} />;
  if (kind === "failed") return <LucideX size={size} />;
  if (kind === "cancelled") return <LucideBan size={size} />;
  return <LucideRotateCw size={size} />;
}

export function StartScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [codeRevealed, setCodeRevealed] = useState(false);
  const peers = snapshot.nearby_devices.filter((d) =>
    p.searchQuery.trim()
      ? d.profile.display_name.toLowerCase().includes(p.searchQuery.toLowerCase()) ||
        d.endpoints.some((e) => e.address.includes(p.searchQuery))
      : true,
  );
  const selectedPeer =
    peers.find((d) => d.profile.device_id === p.selectedPeerId) ?? peers[0] ?? null;

  const sendMode = snapshot.settings.send_mode;
  const isMultiMode = sendMode === "MultipleRecipients";
  const isWebLinkMode = sendMode === "ShareViaLink";

  const nextQuickSaveMode =
    snapshot.settings.quick_save_mode === "Off"
      ? "Favorites"
      : snapshot.settings.quick_save_mode === "Favorites"
      ? "On"
      : "Off";

  const nextSendMode =
    sendMode === "SingleRecipient"
      ? "MultipleRecipients"
      : sendMode === "MultipleRecipients"
      ? "ShareViaLink"
      : "SingleRecipient";

  const stagedCount = snapshot.staged_send_items.length;
  const stagedBytes = snapshot.staged_send_items.reduce((sum, item) => sum + item.size_bytes, 0);

  const radarPeers = peers.slice(0, 8);
  const radarPositions = computeRadarPeerPositions(radarPeers.length);

  const handlePrimaryHeroAction = async () => {
    if (isWebLinkMode) {
      if (snapshot.staged_send_items.length > 0) {
        await p.onShareStagedToWeb();
      } else if (!(await p.onPickAndStage(false, false, true))) {
        // Picker cancelled: do not start the web server or leave the screen with nothing shared.
        return;
      }
      if (snapshot.browser_share.status !== "Running") {
        await p.onDispatch({ command: "set_browser_share_status", status: "Running" });
      }
      p.onNavigateTab("connect");
      return;
    }
    if (isMultiMode && p.selectedMultiPeerIds.length > 0) {
      await p.onSendStagedToMultiplePeers(p.selectedMultiPeerIds);
      return;
    }
    if (snapshot.staged_send_items.length > 0) {
      p.onNavigateTab("transfer");
    } else {
      await p.onPickAndStage(false);
    }
  };

  // Secondary actions on the send panel sit on the panel's own color.
  const heroSecondaryStyle: React.CSSProperties = {
    ...btnStyle(theme, "neutral"),
    minHeight: 48,
    padding: "0 20px",
    fontSize: 14.5,
  };

  const receiveRows = [
    {
      label: "Receiving",
      icon: <LucideRadio size={18} />,
      value:
        snapshot.effective_visibility === "Everyone"
          ? `Open to Receive (${formatTimer(snapshot.visibility_timer_remaining_secs)})`
          : snapshot.effective_visibility === "ContactsOnly"
          ? "Receive: Trusted Only"
          : "Receive: Hidden",
      hint: "Make this device visible to everyone nearby for 10 minutes",
      emphasis: snapshot.effective_visibility === "Everyone",
      onClick: () => p.onDispatch({ command: "enable_everyone_for_ten_minutes" }),
    },
    {
      label: "Visibility",
      icon: <LucideEye size={18} />,
      value:
        snapshot.effective_visibility === "Everyone"
          ? "Everyone"
          : snapshot.effective_visibility === "ContactsOnly"
          ? "Trusted Only"
          : "Hidden",
      hint: "Who can see this device. Click to change.",
      emphasis: false,
      onClick: () =>
        p.onDispatch({
          command: "set_visibility_mode",
          mode:
            snapshot.effective_visibility === "Everyone"
              ? "ContactsOnly"
              : snapshot.effective_visibility === "ContactsOnly"
              ? "Hidden"
              : "Everyone",
        }),
    },
    {
      label: "Auto-Accept",
      icon: <LucideShieldCheck size={18} />,
      value:
        snapshot.settings.quick_save_mode === "Off"
          ? "Ask First"
          : snapshot.settings.quick_save_mode === "Favorites"
          ? "Trusted Favorites"
          : "All Nearby",
      hint: "Whether incoming transfers need your approval. Click to change.",
      emphasis: snapshot.settings.quick_save_mode !== "Off",
      onClick: () => p.onDispatch({ command: "set_quick_save_mode", mode: nextQuickSaveMode }),
    },
    {
      label: "Send Mode",
      icon: <LucideSend size={18} />,
      value:
        sendMode === "SingleRecipient"
          ? "One Device"
          : sendMode === "MultipleRecipients"
          ? "Multiple Devices"
          : "Web Link",
      hint: "Send to one device, several at once, or publish a web link. Click to change.",
      emphasis: sendMode !== "SingleRecipient",
      onClick: () => p.onDispatch({ command: "set_send_mode", mode: nextSendMode }),
    },
  ]
    // Stays visible while a non-default mode is active, so it can always be switched back.
    .filter((row) => row.label !== "Send Mode" || p.showAdvanced || sendMode !== "SingleRecipient");

  const pairedDevices = buildPairedDevicesList(snapshot, p.searchQuery);

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 20 }}>
      <div className="ns-hero-layout">
        {/* Send panel: the primary action of the app */}
        <section
          className="ns-glass-hero"
          style={{
            position: "relative",
            overflow: "hidden",
            background: theme.primaryContainer,
            color: theme.onPrimaryContainer,
            border: `1px solid ${theme.primaryEdge}`,
            boxShadow: theme.shadowCard,
            borderRadius: 28,
            padding: "22px 24px 24px",
            display: "flex",
            flexDirection: "column",
            justifyContent: "space-between",
            gap: 26,
            minWidth: 0,
            minHeight: 248,
          }}
        >
          <div style={{ position: "relative", minWidth: 0 }}>
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 12 }}>
              <div style={{ ...microLabel(theme.textMuted), display: "inline-flex", alignItems: "center", gap: 8 }}>
                <LucideLock size={13} />
                <span>Send · Encrypted end to end</span>
              </div>
              <span
                aria-hidden="true"
                style={{
                  width: 34,
                  height: 34,
                  borderRadius: "50%",
                  display: "grid",
                  placeItems: "center",
                  flexShrink: 0,
                  background: withAlpha(theme.accentSolid, theme.isDark ? 0.16 : 0.14),
                  color: theme.accentText,
                }}
              >
                <LucideArrowUpRight size={16} />
              </span>
            </div>
            {stagedCount > 0 ? (
              <h2
                style={{
                  margin: "14px 0 0",
                  display: "flex",
                  alignItems: "baseline",
                  flexWrap: "wrap",
                  columnGap: 14,
                  rowGap: 4,
                  fontWeight: 500,
                }}
              >
                <span className="ns-figure" style={{ fontSize: 84, color: theme.accentText }}>
                  {stagedCount}
                </span>
                <span style={{ fontSize: 22, letterSpacing: "-0.03em", lineHeight: 1.1 }}>
                  item{stagedCount === 1 ? "" : "s"} ready to send
                </span>
              </h2>
            ) : (
              <h2 style={{ margin: "18px 0 0", fontSize: 44, fontWeight: 500, letterSpacing: "-0.045em", lineHeight: 1 }}>
                Send files
              </h2>
            )}
            <p style={{ margin: "10px 0 0", fontSize: 14, fontWeight: 400, lineHeight: 1.5, color: theme.textMuted, maxWidth: 460 }}>
              {stagedCount > 0
                ? `${formatBytes(stagedBytes)} staged. Choose a device below, or review the queue first.`
                : "Drop files or folders anywhere in this window, or choose them here."}
            </p>
            {stagedCount > 0 && (
              <div style={{ display: "flex", flexWrap: "wrap", gap: 6, marginTop: 14 }}>
                {snapshot.staged_send_items.slice(0, 3).map((item) => (
                  <span
                    key={item.file_id}
                    title={item.relative_path}
                    style={{
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 7,
                      maxWidth: 200,
                      height: 30,
                      padding: "0 12px 0 10px",
                      borderRadius: UI.radiusButton,
                      background: theme.bgCard,
                      border: `1px solid ${theme.borderSubtle}`,
                      fontSize: 12.5,
                      fontWeight: 500,
                    }}
                  >
                    <LucideFileText size={14} color={theme.textMuted} />
                    <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                      {item.relative_path.split(/[\\/]/).pop() || item.relative_path}
                    </span>
                  </span>
                ))}
                {stagedCount > 3 && (
                  <span style={{ ...microLabel(theme.textMuted), alignSelf: "center", paddingInlineStart: 6 }}>
                    +{stagedCount - 3} more
                  </span>
                )}
              </div>
            )}
          </div>
          <div style={{ position: "relative", display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              onClick={() => void handlePrimaryHeroAction()}
              style={{ ...btnStyle(theme, "primary"), minHeight: 48, padding: "0 24px", fontSize: 14.5 }}
            >
              <LucideSend size={17} />
              <span>
                {isWebLinkMode
                  ? snapshot.staged_send_items.length > 0
                    ? `Publish (${snapshot.staged_send_items.length}) to Web Link`
                    : "Share Files via Web Link"
                  : isMultiMode && p.selectedMultiPeerIds.length > 0
                  ? `Send to ${p.selectedMultiPeerIds.length} Selected Device(s)`
                  : snapshot.staged_send_items.length > 0
                  ? `Review & Send (${snapshot.staged_send_items.length})`
                  : "Select Files to Send"}
              </span>
            </button>
            <button
              className="ns-pressable"
              onClick={() => p.onPickAndStage(true, !isWebLinkMode, isWebLinkMode)}
              style={heroSecondaryStyle}
            >
              <LucideFolderPlus size={17} />
              <span>Add Folder</span>
            </button>
            <button
              className="ns-pressable"
              style={heroSecondaryStyle}
              onClick={() => p.onOpenModal({ type: "send_text", preselectedDeviceId: selectedPeer?.profile.device_id })}
            >
              <LucideMessageSquare size={17} />
              <span>Send Text / Link</span>
            </button>
          </div>
        </section>

        {/* This device: how it receives */}
        <section className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, alignContent: "start", minWidth: 0 }}>
          <SectionHeader theme={theme} title="This device" subtitle={snapshot.local_profile.display_name} />
          <div className="ns-list">
            {receiveRows.map((row) => (
              <button
                key={row.label}
                className="ns-row ns-row-hover"
                title={row.hint}
                aria-label={`${row.label}: ${row.value}`}
                onClick={row.onClick}
                style={{
                  width: "100%",
                  minHeight: 52,
                  cursor: "pointer",
                  textAlign: "start",
                  color: theme.textPrimary,
                  font: "inherit",
                }}
              >
                <span style={{ color: row.emphasis ? theme.accentText : theme.textMuted, display: "inline-flex" }}>
                  {row.icon}
                </span>
                {/* The label keeps its width; a long value wraps beside it instead of running over it. */}
                <span style={{ flex: "1 0 auto", fontSize: 13.5, fontWeight: 500 }}>{row.label}</span>
                <span
                  style={{
                    flex: "0 1 auto",
                    minWidth: 0,
                    textAlign: "end",
                    fontSize: 13,
                    fontWeight: 500,
                    color: row.emphasis ? theme.accentText : theme.textMuted,
                    ...clampLines(2),
                  }}
                >
                  {row.value}
                </span>
                <LucideChevronRight size={16} color={theme.textMuted} />
              </button>
            ))}
            <div style={{ display: "grid" }}>
              <button
                className="ns-row ns-row-hover"
                title="A short code another NexSend app can type to pair with this device"
                aria-expanded={codeRevealed}
                onClick={() => setCodeRevealed((v) => !v)}
                style={{
                  width: "100%",
                  minHeight: 52,
                  cursor: "pointer",
                  textAlign: "start",
                  color: theme.textPrimary,
                  font: "inherit",
                  border: 0,
                  background: "transparent",
                }}
              >
                <span style={{ color: codeRevealed ? theme.accentText : theme.textMuted, display: "inline-flex" }}>
                  <LucideKeyRound size={18} />
                </span>
                <span style={{ flex: 1, minWidth: 0, fontSize: 13.5, fontWeight: 500, whiteSpace: "nowrap" }}>
                  Instant Pair Code
                </span>
                <span style={{ fontSize: 13, fontWeight: 500, color: codeRevealed ? theme.accentText : theme.textMuted, whiteSpace: "nowrap" }}>
                  {codeRevealed ? "Hide Code" : "Reveal Code"}
                </span>
                <LucideChevronRight size={16} color={theme.textMuted} />
              </button>
              {codeRevealed && (
                <div
                  className="ns-reveal"
                  style={{ display: "grid", justifyItems: "center", gap: 6, padding: "4px 16px 12px" }}
                >
                  <SegmentedCodeStrip code={snapshot.browser_share.short_access_code} dark={theme.isDark} />
                  <button
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, "text"), minHeight: 32 }}
                    onClick={() => p.onOpenModal({ type: "qr_connect" })}
                  >
                    <LucideQrCode size={15} />
                    <span>Show QR instead</span>
                  </button>
                </div>
              )}
            </div>
          </div>
        </section>
      </div>

      {/* Nearby devices: the radar and the list show the same devices */}
      <section className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 16 }}>
        <SectionHeader
          theme={theme}
          title="Nearby devices"
          subtitle={
            peers.length === 0
              ? "No devices found yet. Scan the network or add one manually."
              : `${peers.length} device${peers.length === 1 ? "" : "s"} on ${
                  p.showAdvanced ? snapshot.local_ips[0] ?? "LAN" : "this network"
                }`
          }
        >
          <button
            className="ns-pressable"
            style={btnStyle(theme, "text")}
            title={`Share with any browser, no app needed. Web Share is ${snapshot.browser_share.status.toLowerCase()}.`}
            onClick={() => p.onNavigateTab("connect")}
          >
            <LucideGlobe size={16} />
            <span>Web Link</span>
            {snapshot.browser_share.status === "Running" && (
              <span
                title="Active"
                aria-label="Active"
                style={{ width: 8, height: 8, borderRadius: "50%", background: theme.onlineDot, flexShrink: 0 }}
              />
            )}
          </button>
          <button
            className="ns-pressable"
            style={btnStyle(theme, "text")}
            title="Add a device by its address or pair code"
            onClick={() => p.onOpenModal({ type: "manual_connect" })}
          >
            <LucideHash size={16} />
            <span>Manual / Code</span>
          </button>
          <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={p.onScanNetwork}>
            <LucideRotateCw size={16} />
            <span>Scan Now</span>
          </button>
        </SectionHeader>

        {isMultiMode && peers.length > 0 && (
          <div className="ns-batch-bar" style={{ background: theme.primaryContainer }}>
            <div style={{ fontSize: 13, fontWeight: 500, color: theme.onPrimaryContainer }}>
              Multiple Devices Mode: {p.selectedMultiPeerIds.length} peer(s) selected
            </div>
            <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={() => {
                  const eligibleIds = peers
                    .filter((d) => d.trust_level !== "Blocked")
                    .map((d) => d.profile.device_id);
                  const allSelected =
                    eligibleIds.length > 0 &&
                    eligibleIds.every((id) => p.selectedMultiPeerIds.includes(id));
                  for (const id of eligibleIds) {
                    const has = p.selectedMultiPeerIds.includes(id);
                    if (allSelected && has) p.onToggleMultiPeerId(id);
                    else if (!allSelected && !has) p.onToggleMultiPeerId(id);
                  }
                }}
              >
                Toggle All
              </button>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "primary", p.selectedMultiPeerIds.length === 0)}
                disabled={p.selectedMultiPeerIds.length === 0}
                onClick={() => void p.onSendStagedToMultiplePeers(p.selectedMultiPeerIds)}
              >
                {snapshot.staged_send_items.length > 0
                  ? `Send (${snapshot.staged_send_items.length}) to ${p.selectedMultiPeerIds.length} Peers`
                  : `Pick & Send to ${p.selectedMultiPeerIds.length} Peers`}
              </button>
            </div>
          </div>
        )}

        {isWebLinkMode && (
          <div className="ns-batch-bar" style={{ background: theme.primaryContainer }}>
            <div style={{ fontSize: 13, fontWeight: 500, color: theme.onPrimaryContainer }}>
              Web Link Mode Active — publish files to a zero-install browser link & QR
            </div>
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "primary")}
              onClick={() => void handlePrimaryHeroAction()}
            >
              {snapshot.staged_send_items.length > 0 ? "Publish Staged to Web" : "Select Files for Web Link"}
            </button>
          </div>
        )}

        <div className="ns-grid-home-radar">
          {/* Orbital radar */}
          <div
            className="ns-radar-canvas"
            style={
              {
                background: theme.bgCardAlt,
                "--ns-ring": theme.isDark ? "rgba(255, 255, 255, 0.2)" : "rgba(20, 20, 18, 0.16)",
              } as React.CSSProperties
            }
          >
            {[292, 198, 106].map((d, i) => (
              <div
                key={d}
                className="ns-radar-ring"
                style={{
                  width: d,
                  height: d,
                  background: i === 0 ? (theme.isDark ? "rgba(29, 29, 27, 0.6)" : "rgba(255, 254, 251, 0.6)") : undefined,
                  pointerEvents: "none",
                }}
              />
            ))}
            <div className="ns-radar-sweep" style={{ width: 292, height: 292, pointerEvents: "none" }} />
            <div className="ns-radar-pulse" style={{ width: 292, height: 292, pointerEvents: "none" }} />
            <div
              title={snapshot.local_profile.display_name}
              style={{
                display: "grid",
                justifyItems: "center",
                gap: 8,
                zIndex: 2,
                // The label hangs under the dot, so the dot itself stays on the radar's center.
                height: 14,
                alignContent: "start",
              }}
            >
              <span
                style={{
                  width: 14,
                  height: 14,
                  borderRadius: "50%",
                  background: theme.accentSolid,
                  boxShadow: `0 0 0 6px ${withAlpha(theme.accentSolid, theme.isDark ? 0.22 : 0.2)}`,
                }}
              />
              <span style={microLabel(theme.textMuted)}>You</span>
            </div>
            {radarPeers.map((peer, idx) => {
              const pos = radarPositions[idx];
              const isSelected = isMultiMode
                ? p.selectedMultiPeerIds.includes(peer.profile.device_id)
                : selectedPeer?.profile.device_id === peer.profile.device_id;
              const isBlocked = peer.trust_level === "Blocked";
              return (
                <button
                  key={peer.profile.device_id}
                  type="button"
                  data-peer-drop-id={!isBlocked ? peer.profile.device_id : undefined}
                  className="ns-radar-node"
                  onClick={() => {
                    if (isMultiMode && !isBlocked) {
                      p.onToggleMultiPeerId(peer.profile.device_id);
                    } else {
                      p.setSelectedPeerId(peer.profile.device_id);
                    }
                  }}
                  title={`${peer.profile.display_name} (${
                    p.showAdvanced ? peer.endpoints[0]?.address ?? peer.profile.platform : platformLabel(peer.profile.platform)
                  })`}
                  aria-label={peer.profile.display_name}
                  aria-pressed={isSelected}
                  style={{
                    position: "absolute",
                    transform: `translate(${pos.x * 1.1}px, ${pos.y * 1.1 + 8}px)`,
                    zIndex: 3,
                    opacity: isBlocked ? 0.45 : 1,
                  }}
                >
                  <span style={{ borderRadius: "50%", display: "block" }}>
                    <DeviceAvatar
                      platform={peer.profile.platform}
                      seed={peer.profile.display_name}
                      theme={theme}
                      size={46}
                      selected={isSelected}
                      plain
                    />
                  </span>
                  <span
                    style={{
                      ...microLabel(isSelected ? theme.accentText : theme.textPrimary),
                      // Up to two centered lines, so a long device name is not cut after a few letters.
                      display: "-webkit-box",
                      WebkitBoxOrient: "vertical",
                      WebkitLineClamp: 2,
                      maxWidth: 124,
                      padding: "0 4px",
                      borderRadius: 4,
                      background: theme.bgCardAlt,
                      overflow: "hidden",
                      textAlign: "center",
                      overflowWrap: "anywhere",
                    }}
                  >
                    {peer.profile.display_name}
                  </span>
                </button>
              );
            })}
            {peers.length === 0 && (
              <div
                style={{
                  position: "absolute",
                  bottom: 16,
                  fontSize: 12.5,
                  fontWeight: 500,
                  color: theme.textMuted,
                }}
              >
                Looking for devices…
              </div>
            )}
            {peers.length > 8 && (
              <div style={{ position: "absolute", bottom: 10, insetInlineEnd: 12, zIndex: 4 }}>
                <StatusChip theme={theme} tone="accent">
                  +{peers.length - 8} more
                </StatusChip>
              </div>
            )}
          </div>

          {/* Discovered devices */}
          <div className="ns-list" style={{ maxHeight: 300, overflowY: "auto", alignContent: "start" }}>
            {peers.length === 0 ? (
              <div
                style={{
                  padding: "18px 20px",
                  color: theme.textMuted,
                  fontSize: 13,
                  fontWeight: 400,
                  lineHeight: 1.55,
                }}
              >
                {p.showAdvanced ? "Waiting for mDNS / UDP discovery beacons. " : ""}Ensure both devices share the same Wi-Fi
                or tap <b>Pair QR</b> to link directly.
              </div>
            ) : (
              peers.map((peer) => {
                const isBlocked = peer.trust_level === "Blocked";
                const isMultiSelected = p.selectedMultiPeerIds.includes(peer.profile.device_id);
                const isSelected = isMultiMode
                  ? isMultiSelected
                  : selectedPeer?.profile.device_id === peer.profile.device_id;
                const isTrusted =
                  peer.trust_level === "Trusted" || peer.trust_level === "MyDevice";
                return (
                  <div
                    key={peer.profile.device_id}
                    data-peer-drop-id={!isBlocked ? peer.profile.device_id : undefined}
                    className="ns-peer-row"
                    style={{
                      ...(isSelected ? { background: theme.primaryContainer, color: theme.onPrimaryContainer } : {}),
                      display: "grid",
                      gap: 6,
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0 }}>
                      {isMultiMode && (
                        <input
                          type="checkbox"
                          disabled={isBlocked}
                          checked={isMultiSelected}
                          onChange={() => p.onToggleMultiPeerId(peer.profile.device_id)}
                          aria-label={`Select ${peer.profile.display_name}`}
                          style={{ accentColor: theme.accentSolid, width: 16, height: 16 }}
                        />
                      )}
                      <button
                        type="button"
                        onClick={() =>
                          isMultiMode && !isBlocked
                            ? p.onToggleMultiPeerId(peer.profile.device_id)
                            : p.setSelectedPeerId(peer.profile.device_id)
                        }
                        aria-pressed={isSelected}
                        style={{
                          minWidth: 0,
                          flex: 1,
                          background: "transparent",
                          border: "none",
                          padding: 0,
                          textAlign: "start",
                          color: "inherit",
                          cursor: "pointer",
                          display: "flex",
                          alignItems: "center",
                          gap: 12,
                          font: "inherit",
                        }}
                      >
                        <DeviceAvatar
                          platform={peer.profile.platform}
                          seed={peer.profile.display_name}
                          theme={theme}
                          size={40}
                          selected={isSelected}
                        />
                        <span style={{ minWidth: 0, flex: 1 }}>
                          <span
                            style={{
                              fontSize: 14,
                              fontWeight: 500,
                              display: "flex",
                              alignItems: "center",
                              gap: 8,
                              minWidth: 0,
                            }}
                          >
                            <span style={clampLines(2)}>
                              {peer.profile.display_name}
                            </span>
                            {peer.protocol_kind && peer.protocol_kind !== "NexSend" && (
                              <StatusChip theme={theme}>{peer.protocol_kind}</StatusChip>
                            )}
                          </span>
                          <span
                            style={{
                              display: "block",
                              fontSize: 12.5,
                              fontWeight: 400,
                              color: isSelected ? "inherit" : theme.textMuted,
                              opacity: isSelected ? 0.8 : 1,
                              ...clampLines(2),
                            }}
                          >
                            {platformLabel(peer.profile.platform)}
                            {p.showAdvanced ? ` · ${peer.endpoints[0]?.address ?? "no IP"}` : ""} ·{" "}
                            {trustLabel(peer.trust_level)}
                            {p.showAdvanced ? ` · ${peer.connection_quality_label}` : ""}
                          </span>
                        </span>
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        aria-label={peer.is_favorite ? "Unstar" : "Star"}
                        aria-pressed={peer.is_favorite}
                        title={peer.is_favorite ? "Remove from favorites" : "Add to favorites"}
                        style={{
                          ...iconBtnStyle(theme),
                          color: peer.is_favorite ? theme.accentText : isSelected ? "inherit" : theme.textMuted,
                          flexShrink: 0,
                        }}
                        onClick={() =>
                          p.onDispatch({
                            command: "set_peer_favorite",
                            device_id: peer.profile.device_id,
                            is_favorite: !peer.is_favorite,
                          })
                        }
                      >
                        <LucideStar size={17} fill={peer.is_favorite ? "currentColor" : "none"} />
                      </button>
                      <button
                        className="ns-pressable"
                        style={{
                          ...btnStyle(theme, isSelected ? "primary" : "neutral", isBlocked),
                          flexShrink: 0,
                        }}
                        disabled={isBlocked}
                        onClick={() => {
                          if (isWebLinkMode) {
                            void handlePrimaryHeroAction();
                          } else if (isMultiMode && p.selectedMultiPeerIds.length > 0) {
                            const targets = p.selectedMultiPeerIds.includes(peer.profile.device_id)
                              ? p.selectedMultiPeerIds
                              : [...p.selectedMultiPeerIds, peer.profile.device_id];
                            void p.onSendStagedToMultiplePeers(targets);
                          } else {
                            void p.onSendStagedToPeer(peer.profile.device_id);
                          }
                        }}
                      >
                        {isWebLinkMode
                          ? "Web Link"
                          : snapshot.staged_send_items.length > 0
                          ? `Send (${snapshot.staged_send_items.length})`
                          : "Pick & Send"}
                      </button>
                    </div>
                    {isSelected && (
                      <div className="ns-reveal" style={{ display: "flex", gap: 2, flexWrap: "wrap", paddingInlineStart: 44 }}>
                        {!isBlocked && peer.trust_level !== "MyDevice" && (
                          <button
                            className="ns-pressable"
                            style={{ ...btnStyle(theme, "text"), minHeight: 30, color: "inherit" }}
                            onClick={() =>
                              void p.onDispatch({
                                command: "set_peer_trust",
                                device_id: peer.profile.device_id,
                                trust_level: "MyDevice",
                              })
                            }
                          >
                            Mark as My Device
                          </button>
                        )}
                        <button
                          className="ns-pressable"
                          style={{
                            ...btnStyle(theme, "text"),
                            minHeight: 30,
                            color: isTrusted && !isBlocked ? theme.dangerText : "inherit",
                          }}
                          title={
                            isBlocked
                              ? "Allow this device again"
                              : isTrusted
                              ? "Stop trusting this device and block it"
                              : "Trust this device"
                          }
                          onClick={() => {
                            const nextTrust = isBlocked ? "Unknown" : isTrusted ? "Blocked" : "Trusted";
                            void p.onDispatch({
                              command: "set_peer_trust",
                              device_id: peer.profile.device_id,
                              trust_level: nextTrust,
                            });
                          }}
                        >
                          {isBlocked ? "Unblock" : isTrusted ? "Block" : "Trust"}
                        </button>
                        {!isBlocked && p.showAdvanced && (
                          <button
                            className="ns-pressable"
                            style={{ ...btnStyle(theme, "text"), minHeight: 30, color: "inherit" }}
                            onClick={() => void p.onSyncFolderDelta?.(peer.profile.device_id)}
                          >
                            Sync Folder (Delta)
                          </button>
                        )}
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </div>
      </section>

      <div className="ns-grid-home">
        {/* My & Paired Devices */}
        <section className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, minWidth: 0 }}>
          <SectionHeader
            theme={theme}
            title={`My & Paired Devices (${pairedDevices.length})`}
            subtitle={
              p.showAdvanced
                ? "Your own and trusted devices, with live status, folder sync and queuing for devices that are offline"
                : "Your own and trusted devices. Files queued for one that is offline are sent when it returns."
            }
          />

          {pairedDevices.length === 0 ? (
            <div
              style={{
                padding: "16px 18px",
                borderRadius: UI.radiusPanel,
                background: theme.bgCardAlt,
                fontSize: 13,
                fontWeight: 400,
                color: theme.textMuted,
                lineHeight: 1.55,
              }}
            >
              No paired devices yet. Select a nearby device above and choose <b>Mark as My Device</b> or{" "}
              <b>Trust</b> to keep it here.
            </div>
          ) : (
            <div className="ns-list">
              {pairedDevices.map((entry) => {
                const id = entry.profile.device_id;
                const isMyDevice = entry.trustLevel === "MyDevice";
                return (
                  <div
                    key={id}
                    data-peer-drop-id={entry.isOnline ? id : undefined}
                    className="ns-peer-row"
                    style={{
                      padding: "12px 12px 12px 16px",
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      gap: 12,
                      flexWrap: "wrap",
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0, flex: "1 1 220px" }}>
                      <DeviceAvatar platform={entry.profile.platform} seed={entry.profile.display_name} theme={theme} size={40} />
                      <div style={{ minWidth: 0 }}>
                        <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                          <span
                            style={{
                              fontSize: 14,
                              fontWeight: 500,
                              ...clampLines(2),
                            }}
                          >
                            {entry.profile.display_name}
                          </span>
                          {entry.isFavorite && (
                            <span title="Favorite" aria-label="Favorite" style={{ color: theme.accentText, display: "inline-flex" }}>
                              <LucideStar size={14} fill="currentColor" />
                            </span>
                          )}
                          <StatusChip theme={theme} tone={isMyDevice ? "accent" : "neutral"}>
                            {isMyDevice ? "My device" : "Trusted"}
                          </StatusChip>
                        </div>
                        <div
                          style={{
                            fontSize: 12.5,
                            fontWeight: 400,
                            color: theme.textMuted,
                            marginTop: 2,
                            display: "flex",
                            alignItems: "center",
                            gap: 6,
                            flexWrap: "wrap",
                          }}
                        >
                          <span
                            aria-hidden="true"
                            style={{
                              width: 7,
                              height: 7,
                              borderRadius: "50%",
                              background: entry.isOnline ? theme.onlineDot : theme.outline,
                              flexShrink: 0,
                            }}
                          />
                          <span style={{ color: entry.isOnline ? theme.okText : theme.textMuted, fontWeight: 500 }}>
                            {entry.statusLabel}
                          </span>
                          <span>·</span>
                          {platformLabel(entry.profile.platform)}
                          {p.showAdvanced && entry.endpointAddress ? ` • ${entry.endpointAddress}` : ""}
                          {p.showAdvanced ? ` • ${id.slice(0, 12)}…` : ""}
                        </div>
                      </div>
                    </div>

                    <div style={{ display: "flex", gap: 6, flexWrap: "wrap", justifyContent: "flex-end" }}>
                      {!p.showAdvanced ? null : isMyDevice ? (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "text")}
                          onClick={() =>
                            void p.onDispatch({
                              command: "set_peer_trust",
                              device_id: id,
                              trust_level: "Trusted",
                            })
                          }
                        >
                          Trusted
                        </button>
                      ) : (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "text")}
                          onClick={() =>
                            void p.onDispatch({
                              command: "set_peer_trust",
                              device_id: id,
                              trust_level: "MyDevice",
                            })
                          }
                        >
                          Mark as My Device
                        </button>
                      )}
                      <button
                        type="button"
                        className="ns-pressable"
                        style={btnStyle(theme, "text")}
                        onClick={() =>
                          void p.onDispatch({
                            command: "set_peer_trust",
                            device_id: id,
                            trust_level: "Unknown",
                          })
                        }
                      >
                        Untrust
                      </button>
                      {p.showAdvanced && (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "text")}
                          onClick={() => void p.onSyncFolderDelta?.(id)}
                        >
                          Sync Folder (Delta)
                        </button>
                      )}
                      {entry.isOnline ? (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
                          onClick={() => void p.onSendStagedToPeer(id)}
                        >
                          {snapshot.staged_send_items.length > 0
                            ? `Send (${snapshot.staged_send_items.length})`
                            : "Pick & Send"}
                        </button>
                      ) : (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
                          onClick={() => {
                            if (p.onQueueForOfflinePeer) {
                              void p.onQueueForOfflinePeer(id);
                            } else {
                              void p.onDispatch({
                                command: "queue_for_offline_peer",
                                target_device_id: id,
                                paths: [],
                              });
                            }
                          }}
                        >
                          Queue Staged for When Online
                        </button>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </section>

        {/* Recent transfers */}
        <section className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, minWidth: 0 }}>
          <SectionHeader theme={theme} title="Recent Transfers">
            <button
              className="ns-pressable"
              style={btnStyle(theme, "text")}
              onClick={() => p.onNavigateTab("transfer")}
            >
              History
            </button>
            <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={p.onOpenDownloads}>
              Open Folder
            </button>
          </SectionHeader>
          {snapshot.history.length === 0 ? (
            <div style={{ fontSize: 13, fontWeight: 400, color: theme.textMuted, lineHeight: 1.55 }}>
              No transfers recorded yet. Sent or received items appear here with status & quick actions.
            </div>
          ) : (
            <div className="ns-list">
              {snapshot.history.slice(0, 5).map((h) => {
                const visual = getTransferStatusVisual(h.status);
                const badgeBg =
                  visual.kind === "completed"
                    ? theme.okBg
                    : visual.kind === "failed"
                    ? theme.dangerBg
                    : theme.bgPill;
                const badgeFg =
                  visual.kind === "completed"
                    ? theme.okText
                    : visual.kind === "failed"
                    ? theme.dangerText
                    : theme.textMuted;
                return (
                  <div key={h.transfer_id} className="ns-row" style={{ gap: 12 }}>
                    <div
                      role="img"
                      aria-label={visual.label}
                      title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
                      style={{
                        width: 36,
                        height: 36,
                        borderRadius: "50%",
                        background: badgeBg,
                        color: badgeFg,
                        display: "grid",
                        placeItems: "center",
                        flexShrink: 0,
                      }}
                    >
                      <TransferStatusIcon kind={visual.kind} />
                    </div>
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div
                        style={{
                          fontSize: 13.5,
                          fontWeight: 500,
                          ...clampLines(2),
                        }}
                      >
                        {h.file_names.join(", ") || "Transfer"}
                      </div>
                      <div
                        style={{
                          fontSize: 12.5,
                          fontWeight: 400,
                          color: theme.textMuted,
                          ...clampLines(2),
                        }}
                      >
                        {visual.label} · {h.peer_display_name} · {formatBytes(h.total_bytes)}
                      </div>
                    </div>
                    <span style={{ fontSize: 12, fontWeight: 500, color: theme.textMuted, flexShrink: 0 }}>
                      {formatDateTime(h.timestamp_unix_ms).slice(11)}
                    </span>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>
    </div>
  );
}

export function BrowseScreen(p: ScreenSharedProps) {
  const { theme } = p;
  const [pageLimit, setPageLimit] = useState(40);
  const [sortMode, setSortMode] = useState<BrowseSortMode>("date_desc");
  const [selectedPaths, setSelectedPaths] = useState<string[]>([]);
  const [previewUrls, setPreviewUrls] = useState<Record<string, string>>({});
  const requestedPreviewsRef = useRef<Set<string>>(new Set());
  const [confirmFileAction, setConfirmFileAction] = useState<{
    paths: string[];
    label: string;
    kind: "vault" | "trash";
  } | null>(null);

  // Prune selections if files leave downloads
  useEffect(() => {
    const existing = new Set(p.downloads.map((d) => d.path));
    setSelectedPaths((prev) => prev.filter((pt) => existing.has(pt)));
  }, [p.downloads]);

  const categories = [
    {
      name: "Photos",
      icon: <LucideImage size={17} />,
      subtitle: "Images & RAW",
      tone: theme.tones.blue,
    },
    {
      name: "Videos",
      icon: <LucideFilm size={17} />,
      subtitle: "Clips & movies",
      tone: theme.tones.lavender,
    },
    {
      name: "Audio",
      icon: <LucideHeadphones size={17} />,
      subtitle: "Music & voice",
      tone: theme.tones.ice,
    },
    {
      name: "Documents",
      icon: <LucideFileText size={17} />,
      subtitle: "PDF & office",
      tone: theme.tones.honey,
    },
    {
      name: "Apps",
      icon: <LucideLayoutGrid size={17} />,
      subtitle: "Installers",
      tone: theme.tones.peach,
    },
    {
      name: "Archives",
      icon: <LucideFileArchive size={17} />,
      subtitle: "ZIP, RAR & ZST",
      tone: theme.tones.blush,
    },
    {
      name: "Other",
      icon: <LucideSparkles size={17} />,
      subtitle: "Misc files",
      tone: theme.tones.sage,
    },
  ];

  const counts: Record<string, number> = {};
  for (const f of p.downloads) {
    const cat = normalizeBrowseCategory(f.category);
    counts[cat] = (counts[cat] ?? 0) + 1;
  }

  const filtered = sortBrowseEntries(
    filterBrowseEntries(p.downloads, p.selectedCategory, p.searchQuery),
    sortMode,
  );
  const visibleSlice = filtered.slice(0, pageLimit);

  // Lazy-load bounded image previews for visible raster images in Tauri runtime.
  // Results are keyed by path, so a late response is still valid after a re-render; only an
  // unmounted screen must ignore it. Cancelling per render would drop every in-flight batch,
  // because the first resolved preview re-renders the screen.
  const previewsMountedRef = useRef(true);
  useEffect(() => {
    previewsMountedRef.current = true;
    return () => {
      previewsMountedRef.current = false;
    };
  }, []);
  const visiblePathsKey = visibleSlice.map((f) => f.path).join("\n");
  useEffect(() => {
    if (!isTauriRuntime()) return;
    const candidates = visibleSlice
      .filter(
        (f) =>
          isPreviewableRasterImage(f.name, f.size_bytes) &&
          !requestedPreviewsRef.current.has(f.path),
      )
      .slice(0, 16);

    for (const entry of candidates) {
      requestedPreviewsRef.current.add(entry.path);
      desktopApi
        .readImagePreview(entry.path)
        .then((url) => {
          if (previewsMountedRef.current && url) {
            setPreviewUrls((prev) => ({ ...prev, [entry.path]: url }));
          }
        })
        .catch(() => {
          // A failed preview keeps the generic file glyph; the path stays marked so it is not retried.
        });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- keyed on the joined visible paths
  }, [visiblePathsKey]);

  const usedPct =
    p.storageReport && p.storageReport.total_bytes > 0
      ? Math.min(100, (p.storageReport.used_bytes / p.storageReport.total_bytes) * 100)
      : 0;

  const selectedSet = new Set(selectedPaths);
  const selectedTotalBytes = p.downloads
    .filter((f) => selectedSet.has(f.path))
    .reduce((acc, f) => acc + f.size_bytes, 0);
  const allVisibleSelected =
    visibleSlice.length > 0 && visibleSlice.every((f) => selectedSet.has(f.path));

  // File-type badges take the accent of their category tile, so the two always match.
  const categoryBadgeTone = (rawCategory: string): string => {
    const norm = normalizeBrowseCategory(rawCategory);
    return categories.find((cat) => cat.name === norm)?.tone.accent ?? theme.textMuted;
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 20 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div
          title={p.snapshot.settings.save_rules.default_download_dir}
          style={{
            display: "flex",
            alignItems: "center",
            gap: 9,
            minWidth: 0,
            flex: "1 1 240px",
            fontSize: 13,
            fontWeight: 500,
            color: theme.textMuted,
          }}
        >
          <LucideFolderOpen size={17} color={theme.textMuted} />
          <span style={{ overflowWrap: "anywhere" }}>
            {p.snapshot.settings.save_rules.default_download_dir}
          </span>
        </div>
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap", flexShrink: 0 }}>
          <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={p.onPickDownloadFolder}>
            Change Folder
          </button>
          <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
            Open Folder
          </button>
          <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={() => p.onPickAndStage(false)}>
            + Stage New Files
          </button>
        </div>
      </div>

      {p.filesLoadError && (
        <div
          role="alert"
          style={{
            background: theme.dangerBg,
            color: theme.dangerText,
            borderRadius: UI.radiusPanel,
            padding: "12px 16px",
            fontSize: 13,
            fontWeight: 500,
          }}
        >
          Could not scan downloads folder: {p.filesLoadError}
        </div>
      )}

      {/* Storage, Safe Vault and Trash */}
      <div className="ns-files-overview">
        <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 12, alignContent: "space-between" }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
            <span className="ns-section-title">Downloads Storage</span>
            <StatusChip theme={theme}>{p.storageReport ? `${Math.round(usedPct)}% used` : "Calculating..."}</StatusChip>
          </div>
          {(() => {
            const report = p.storageReport;
            const [usedValue, usedUnit = ""] = report ? formatBytes(report.used_bytes).split(" ") : ["–", ""];
            const total = report && report.total_bytes > 0 ? report.total_bytes : 0;
            const share = (bytes: number) => (total > 0 ? Math.max(0, Math.min(100, (bytes / total) * 100)) : 0);
            const downloads = report ? share(report.downloads_bytes) : 0;
            const temp = report ? share(report.part_files_bytes ?? 0) : 0;
            const other = Math.max(0, usedPct - downloads - temp);
            const segments = [
              { key: "other", label: "Other files", pct: other, color: theme.isDark ? "#F6F4EE" : "#4A4843" },
              { key: "downloads", label: "Downloads", pct: downloads, color: theme.accentSolid },
              { key: "temp", label: "Temp", pct: temp, color: SoftAmber },
            ];
            return (
              <>
                <div style={{ display: "flex", alignItems: "baseline", flexWrap: "wrap", columnGap: 12 }}>
                  <span className="ns-figure" style={{ fontSize: 56 }}>
                    {usedValue}
                    <span style={{ fontSize: 16, letterSpacing: 0, color: theme.textMuted, marginInlineStart: 6 }}>{usedUnit}</span>
                  </span>
                  {report && (
                    <span style={{ fontSize: 13.5, color: theme.textMuted }}>of {formatBytes(report.total_bytes)}</span>
                  )}
                </div>
                <div
                  role="img"
                  aria-label={report ? `${Math.round(usedPct)} percent of the disk is used` : "Disk usage is being calculated"}
                  style={{ display: "flex", height: 8, borderRadius: UI.radiusButton, background: theme.track, overflow: "hidden" }}
                >
                  {segments.map((seg) =>
                    seg.pct > 0 ? (
                      <span key={seg.key} style={{ flex: `0 0 ${seg.pct}%`, minWidth: 3, background: seg.color }} />
                    ) : null,
                  )}
                </div>
                <div style={{ ...microLabel(theme.textMuted), display: "flex", flexWrap: "wrap", columnGap: 14, rowGap: 4 }}>
                  {segments
                    .filter((seg) => seg.key !== "temp" || seg.pct > 0)
                    .map((seg) => (
                      <span key={seg.key} style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                        <span style={{ width: 7, height: 7, borderRadius: 2, background: seg.color }} />
                        {seg.label}
                      </span>
                    ))}
                </div>
              </>
            );
          })()}
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap", fontSize: 12.5, fontWeight: 400, color: theme.textMuted }}>
            <span>
              {p.storageReport
                ? `${formatBytes(p.storageReport.free_bytes)} free • Downloads: ${formatBytes(p.storageReport.downloads_bytes)}${
                    p.storageReport.part_files_bytes
                      ? ` • Temp/Part: ${formatBytes(p.storageReport.part_files_bytes)}`
                      : ""
                  }`
                : "Inspecting local disk capacity"}
            </span>
            {(p.storageReport?.part_files_bytes ?? 0) > 0 && (
              <button
                type="button"
                className="ns-pressable"
                style={{ ...btnStyle(theme, "text"), minHeight: 30 }}
                onClick={() => void p.onCleanTempFiles()}
              >
                Clean Temp
              </button>
            )}
          </div>
        </div>

        {[
          {
            id: "vault",
            title: "Safe Vault",
            subtitle: "Encrypted storage for private files, opened with your passcode",
            icon: <LucideLock size={19} />,
            tone: theme.tones.lavender,
            onClick: () => p.onOpenModal({ type: "vault" }),
          },
          {
            id: "trash",
            title: "Trash & Restore",
            subtitle: "Recover moved downloads or empty permanently",
            icon: <LucideTrash2 size={19} />,
            tone: theme.tones.blush,
            onClick: () => p.onOpenModal({ type: "trash" }),
          },
        ].map((tile) => (
          <button
            key={tile.id}
            className="ns-bento-tile ns-pressable"
            onClick={tile.onClick}
            style={{
              background: theme.bgCard,
              border: `1px solid ${theme.borderSubtle}`,
              boxShadow: theme.shadowCard,
              padding: 20,
              color: theme.textPrimary,
              textAlign: "start",
              cursor: "pointer",
              display: "flex",
              alignItems: "center",
              gap: 14,
              minWidth: 0,
            }}
          >
            <span
              aria-hidden="true"
              className="ns-icon-box"
              style={iconBoxStyle(theme, tile.tone.accent)}
            >
              {tile.icon}
            </span>
            <span style={{ minWidth: 0, flex: 1 }}>
              <span style={{ display: "block", fontSize: 15, fontWeight: 500, letterSpacing: "-0.015em" }}>{tile.title}</span>
              <span style={{ display: "block", fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 3, lineHeight: 1.4 }}>
                {tile.subtitle}
              </span>
            </span>
            <LucideChevronRight size={18} color={theme.textMuted} />
          </button>
        ))}
      </div>

      {/* Category filters */}
      <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }} role="group" aria-label="Filter by type">
        <button
          className="ns-pressable ns-filter-chip"
          aria-pressed={p.selectedCategory === "All"}
          onClick={() => p.setSelectedCategory("All")}
          style={{
            background: p.selectedCategory === "All" ? theme.inverse : theme.bgCard,
            color: p.selectedCategory === "All" ? theme.onInverse : theme.textPrimary,
          }}
        >
          <span>{p.selectedCategory === "All" ? "All files" : `Show All (${p.downloads.length})`}</span>
          {p.selectedCategory === "All" && <span style={{ opacity: 0.7 }}>{p.downloads.length}</span>}
        </button>
        {categories.map((cat) => {
          const active = normalizeBrowseCategory(p.selectedCategory) === cat.name;
          return (
            <button
              key={cat.name}
              aria-pressed={active}
              className="ns-pressable ns-filter-chip"
              title={`${cat.name}: ${cat.subtitle}`}
              onClick={() => p.setSelectedCategory(active ? "All" : cat.name)}
              style={{
                background: active ? theme.inverse : theme.bgCard,
                color: active ? theme.onInverse : theme.textPrimary,
              }}
            >
              <span aria-hidden="true" style={{ color: active ? theme.onInverse : cat.tone.accent, display: "inline-flex" }}>
                {cat.icon}
              </span>
              <span>{cat.name}</span>
              <span style={{ opacity: 0.7, fontWeight: 500 }}>
                {(counts[cat.name] ?? 0) === 1 ? "1 file" : `${counts[cat.name] ?? 0} files`}
              </span>
            </button>
          );
        })}
      </div>

      {/* Filtered, sortable, multi-select file list */}
      <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
        <SectionHeader
          theme={theme}
          title={
            p.selectedCategory === "All"
              ? "Recent Downloads"
              : `${normalizeBrowseCategory(p.selectedCategory)} (${filtered.length})`
          }
          subtitle={`${filtered.length} matching`}
        >
          {visibleSlice.length > 0 && (
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "text")}
              onClick={() =>
                setSelectedPaths((prev) => toggleSelectAllBrowsePaths(prev, visibleSlice))
              }
            >
              {allVisibleSelected ? "Deselect All" : "Select All"}
            </button>
          )}
          <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
            <span>Sort:</span>
            <select
              className="ns-select ns-input"
              aria-label="Sort downloaded files"
              value={sortMode}
              onChange={(e) => setSortMode(e.target.value as BrowseSortMode)}
              style={{
                height: UI.controlHeight,
                borderRadius: UI.radiusControl,
                border: `1px solid ${theme.outline}`,
                background: theme.bgCard,
                color: theme.textPrimary,
                padding: "0 10px",
                fontSize: 13,
                fontWeight: 500,
              }}
            >
              <option value="date_desc">Date (Newest)</option>
              <option value="date_asc">Date (Oldest)</option>
              <option value="name_asc">Name (A–Z)</option>
              <option value="name_desc">Name (Z–A)</option>
              <option value="size_desc">Size (Largest)</option>
              <option value="size_asc">Size (Smallest)</option>
            </select>
          </label>
        </SectionHeader>

        {/* Contextual multi-select action bar */}
        {selectedPaths.length > 0 && (
          <div className="ns-batch-bar ns-reveal" style={{ background: theme.primaryContainer }}>
            <div style={{ fontSize: 13, fontWeight: 500, color: theme.onPrimaryContainer }}>
              {selectedPaths.length} selected ({formatBytes(selectedTotalBytes)})
            </div>
            <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "primary")}
                onClick={async () => {
                  const batch = [...selectedPaths];
                  setSelectedPaths([]);
                  await p.onStagePaths(batch, false);
                  p.onNavigateTab("transfer");
                }}
              >
                Send Selected
              </button>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={async () => {
                  const batch = [...selectedPaths];
                  setSelectedPaths([]);
                  await p.onStagePaths(batch, true);
                  p.onNavigateTab("connect");
                }}
              >
                Share to Web
              </button>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={() =>
                  setConfirmFileAction({
                    paths: [...selectedPaths],
                    label: `${selectedPaths.length} selected file(s)`,
                    kind: "vault",
                  })
                }
              >
                Lock in Vault
              </button>
              <button
                type="button"
                className="ns-pressable"
                style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                onClick={() =>
                  setConfirmFileAction({
                    paths: [...selectedPaths],
                    label: `${selectedPaths.length} selected file(s)`,
                    kind: "trash",
                  })
                }
              >
                Move to Trash
              </button>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={() => setSelectedPaths([])}
              >
                Clear
              </button>
            </div>
          </div>
        )}

        {filtered.length === 0 ? (
          <div
            style={{
              padding: "36px 16px",
              borderRadius: UI.radiusPanel,
              background: theme.bgCardAlt,
              textAlign: "center",
              fontSize: 13.5,
              fontWeight: 400,
              color: theme.textMuted,
            }}
          >
            No files found in{" "}
            {p.selectedCategory === "All"
              ? "NexSend Downloads"
              : normalizeBrowseCategory(p.selectedCategory)}
            .
          </div>
        ) : (
          <>
            {confirmFileAction && (
              <div
                className="ns-reveal"
                style={{
                  background: confirmFileAction.kind === "trash" ? theme.dangerBg : theme.bgCardAlt,
                  borderRadius: UI.radiusPanel,
                  padding: "10px 10px 10px 16px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  gap: 10,
                  flexWrap: "wrap",
                  fontSize: 13,
                  fontWeight: 500,
                }}
              >
                <span>
                  {confirmFileAction.kind === "vault"
                    ? `Encrypt and move ${confirmFileAction.label} into Safe Vault?`
                    : `Move ${confirmFileAction.label} to Trash?`}
                </span>
                <div style={{ display: "flex", gap: 6 }}>
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "text")}
                    onClick={() => setConfirmFileAction(null)}
                  >
                    Cancel
                  </button>
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, confirmFileAction.kind === "trash" ? "danger" : "primary")}
                    onClick={async () => {
                      const act = confirmFileAction;
                      setConfirmFileAction(null);
                      setSelectedPaths((prev) => prev.filter((pt) => !act.paths.includes(pt)));
                      for (const targetPath of act.paths) {
                        if (act.kind === "vault") await p.onVaultLockPath(targetPath);
                        else await p.onTrashMovePath(targetPath);
                      }
                    }}
                  >
                    {confirmFileAction.kind === "vault" ? "Confirm Lock" : "Move to Trash"}
                  </button>
                </div>
              </div>
            )}

            <div className="ns-list">
              {visibleSlice.map((file) => {
                const checked = selectedSet.has(file.path);
                const thumbUrl = previewUrls[file.path];
                const normCat = normalizeBrowseCategory(file.category);
                const dateLabel = file.modified_display || formatDateTime(file.modified_ms);
                const badgeTone = categoryBadgeTone(normCat);
                return (
                  <div
                    key={file.path}
                    className="ns-row ns-row-hover"
                    style={{
                      ...(checked ? { background: theme.primaryContainer, color: theme.onPrimaryContainer } : {}),
                      padding: "9px 10px 9px 16px",
                      justifyContent: "space-between",
                      flexWrap: "wrap",
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 14, minWidth: 0, flex: "1 1 220px" }}>
                      <input
                        type="checkbox"
                        checked={checked}
                        onChange={() =>
                          setSelectedPaths((prev) => toggleBrowsePathSelection(prev, file.path))
                        }
                        aria-label={`Select ${file.name}`}
                        style={{ accentColor: theme.accentSolid, width: 16, height: 16, flexShrink: 0 }}
                      />
                      {thumbUrl ? (
                        <img
                          src={thumbUrl}
                          alt={file.name}
                          width={42}
                          height={42}
                          style={{
                            width: 42,
                            height: 42,
                            borderRadius: 13,
                            objectFit: "cover",
                            flexShrink: 0,
                          }}
                        />
                      ) : (
                        <div
                          aria-hidden="true"
                          style={{
                            ...iconBoxStyle(theme, badgeTone.startsWith("#") ? badgeTone : theme.accentSolid),
                            width: 42,
                            height: 42,
                            borderRadius: 13,
                            display: "grid",
                            placeItems: "center",
                            fontFamily: "var(--ns-mono)",
                            fontSize: 10,
                            fontWeight: 500,
                            letterSpacing: "0.04em",
                            flexShrink: 0,
                          }}
                        >
                          {getFileExtensionBadge(file.name)}
                        </div>
                      )}
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div
                          style={{
                            fontSize: 13.5,
                            fontWeight: 500,
                            ...clampLines(2),
                          }}
                          title={file.name}
                        >
                          {file.name}
                        </div>
                        <div style={{ ...microLabel(checked ? "inherit" : theme.textMuted), opacity: checked ? 0.8 : 1, marginTop: 3 }}>
                          {normCat} · {formatBytes(file.size_bytes)} · {dateLabel}
                        </div>
                      </div>
                    </div>
                    <div style={{ display: "flex", gap: 2, flexShrink: 0, flexWrap: "wrap", alignItems: "center" }}>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "text")}
                        onClick={() => void p.onOpenFile(file.path)}
                      >
                        Open
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label="Show in Folder"
                        title="Show in Folder"
                        onClick={() => void p.onRevealInFolder(file.path)}
                      >
                        <LucideFolderOpen size={17} color={theme.textMuted} />
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label="Stage to send"
                        title="Stage to send"
                        onClick={() => void p.onStagePaths([file.path])}
                      >
                        <LucideSend size={17} color={theme.accentText} />
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label="Move to Vault"
                        title="Move to Vault"
                        onClick={() =>
                          setConfirmFileAction({ paths: [file.path], label: `"${file.name}"`, kind: "vault" })
                        }
                      >
                        <LucideLock size={17} color={theme.textMuted} />
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label="Move to Trash"
                        title="Move to Trash"
                        onClick={() =>
                          setConfirmFileAction({ paths: [file.path], label: `"${file.name}"`, kind: "trash" })
                        }
                      >
                        <LucideTrash2 size={17} color={theme.dangerText} />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
            {filtered.length > pageLimit && (
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10 }}>
                <span style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted }}>
                  Showing {pageLimit} of {filtered.length} matching files
                </span>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "soft")}
                  onClick={() => setPageLimit((prev) => prev + 40)}
                >
                  Show 40 More
                </button>
              </div>
            )}
          </>
        )}
      </div>
    </div>
  );
}

/**
 * Memoized active transfer item row so 15 Hz progress ticks
 * only re-render items whose progress changed.
 */
export const ActiveTransferItemRow = React.memo(function ActiveTransferItemRow({
  item,
  transferId,
  parentTerminal,
  theme,
  onDispatch,
}: {
  item: TransferItemProgress;
  transferId: string;
  parentTerminal: boolean;
  theme: DesktopTheme;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
}) {
  const pct = Math.min(100, Math.max(0, Math.round(item.percent_complete)));
  const itemToneBg =
    item.status === "Completed"
      ? theme.okBg
      : item.status === "Failed" || item.status === "Cancelled"
      ? theme.dangerBg
      : item.status === "Transferring" || item.status === "Verifying"
      ? theme.brandBlueSoft
      : theme.bgCardAlt;
  const itemToneFg =
    item.status === "Completed"
      ? theme.okText
      : item.status === "Failed" || item.status === "Cancelled"
      ? theme.dangerText
      : item.status === "Transferring" || item.status === "Verifying"
      ? theme.accentText
      : theme.textMuted;

  return (
    <div className="ns-transfer-item-card">
      <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10 }}>
        <div
          style={{
            fontSize: 13,
            fontWeight: 500,
            ...clampLines(2),
            minWidth: 0,
            flex: 1,
          }}
        >
          {item.relative_path}
        </div>
        <span
          style={{
            fontSize: 11.5,
            fontWeight: 500,
            lineHeight: "20px",
            padding: "0 8px",
            borderRadius: UI.radiusChip,
            background: itemToneBg,
            color: itemToneFg,
            flexShrink: 0,
          }}
        >
          {item.status}
        </span>
        {!parentTerminal &&
          (item.status === "Transferring" || item.status === "Waiting" || item.status === "Paused") && (
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "text"), minHeight: 28, fontSize: 12.5 }}
              onClick={() =>
                void onDispatch({
                  command: "control_transfer",
                  transfer_id: transferId,
                  action:
                    item.status === "Paused"
                      ? { Resume: { file_id: item.file_id } }
                      : { Pause: { file_id: item.file_id } },
                })
              }
            >
              {item.status === "Paused" ? "Resume" : "Pause"}
            </button>
          )}
      </div>
      {/* The bar is scaled, not resized, so a progress tick costs no layout. */}
      <div style={{ height: 4, borderRadius: UI.radiusButton, background: theme.track, overflow: "hidden" }}>
        <div
          style={{
            width: "100%",
            height: "100%",
            borderRadius: UI.radiusButton,
            background:
              item.status === "Failed" || item.status === "Cancelled"
                ? theme.dangerText
                : item.status === "Completed"
                ? theme.okText
                : theme.textPrimary,
            transformOrigin: "left center",
            transform: `scaleX(${pct / 100})`,
            transition: "transform 160ms linear",
          }}
        />
      </div>
      <div style={{ display: "flex", justifyContent: "space-between", fontSize: 12, fontWeight: 400, color: theme.textMuted }}>
        <span>
          {formatBytes(item.bytes_transferred)} / {formatBytes(item.total_bytes)}
        </span>
        <span style={{ fontWeight: 500, color: theme.textPrimary }}>{pct}%</span>
      </div>
    </div>
  );
});

export const SecondaryTransferCard = React.memo(function SecondaryTransferCard({
  transfer: t,
  canRetry,
  theme,
  onDispatch,
  onRetryTransfer,
}: {
  transfer: TransferProgressSnapshot;
  canRetry: boolean;
  theme: DesktopTheme;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onRetryTransfer: (transferId: string) => Promise<void>;
}) {
  const pct =
    t.total_bytes > 0
      ? Math.min(100, Math.max(0, (t.bytes_transferred / t.total_bytes) * 100))
      : 0;
  const speedText = formatTransferSpeed(t.smoothed_bytes_per_sec);
  const statusLabel =
    typeof t.status === "string" ? t.status : `Failed: ${t.status.Failed.user_reason}`;
  const isPaused = statusLabel.toLowerCase().includes("paused");
  const isQueued = t.status === "Queued";
  const terminal = isTransferTerminalStatus(t.status);

  return (
    <div
      style={{
        padding: "12px 12px 12px 16px",
        display: "grid",
        gap: 8,
      }}
    >
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div style={{ minWidth: 0, flex: "1 1 220px" }}>
          <div style={{ fontSize: 13.5, fontWeight: 500 }}>
            {t.direction} {t.files_completed}/{t.total_files} • {t.peer_display_name} ({speedText})
          </div>
          <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted }}>
            {statusLabel} • {Math.round(pct)}% • {formatBytes(t.bytes_transferred)} / {formatBytes(t.total_bytes)}
          </div>
          {!terminal && (
            <div className="ns-progress" aria-hidden="true" style={{ marginTop: 8, maxWidth: 320 }}>
              <i style={{ transform: `scaleX(${pct / 100})` }} />
            </div>
          )}
        </div>
        <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
          {isQueued && (
            <button
              className="ns-pressable"
              style={btnStyle(theme, "soft")}
              onClick={() =>
                void onDispatch({
                  command: "reorder_queued_transfer",
                  transfer_id: t.transfer_id,
                  move_to_front: true,
                })
              }
            >
              Prioritize
            </button>
          )}
          {terminal ? (
            <>
              {canRetry && (
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "primary")}
                  onClick={() => void onRetryTransfer(t.transfer_id)}
                >
                  Retry
                </button>
              )}
              <button
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={() =>
                  void onDispatch({
                    command: "dismiss_transfer",
                    transfer_id: t.transfer_id,
                  })
                }
              >
                Dismiss
              </button>
            </>
          ) : (
            <>
              <button
                className="ns-pressable"
                style={btnStyle(theme, "text")}
                onClick={() =>
                  void onDispatch({
                    command: "control_transfer",
                    transfer_id: t.transfer_id,
                    action: isPaused ? { Resume: { file_id: null } } : { Pause: { file_id: null } },
                  })
                }
              >
                {isPaused ? "Resume" : "Pause"}
              </button>
              <button
                className="ns-pressable"
                style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                onClick={() =>
                  void onDispatch({
                    command: "control_transfer",
                    transfer_id: t.transfer_id,
                    action: { Cancel: { reason: "Cancelled by user" } },
                  })
                }
              >
                Cancel
              </button>
            </>
          )}
        </div>
      </div>
      {t.items && t.items.length > 0 && (
        <div style={{ display: "grid", gap: 4 }}>
          {t.items.map((item) => (
            <div
              key={item.file_id}
              style={{
                display: "flex",
                justifyContent: "space-between",
                fontSize: 12,
                fontWeight: 400,
                color: theme.textMuted,
                gap: 8,
              }}
            >
              <span style={{ minWidth: 0, overflowWrap: "anywhere" }}>
                {item.relative_path}
              </span>
              <span>
                {item.status} • {Math.round(item.percent_complete)}% ({formatBytes(item.bytes_transferred)}/{formatBytes(item.total_bytes)})
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
});

/** How long a completed transfer card stays visible before auto-clearing. */
const AUTO_CLEAR_COMPLETED_DELAY_MS = 3000;

export function TransferScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [autoClearedIds, setAutoClearedIds] = useState<string[]>([]);
  const [historyFilter, setHistoryFilter] = useState<HistoryFilterMode>("all");
  const [historySearch, setHistorySearch] = useState("");
  const [expandedHistoryIds, setExpandedHistoryIds] = useState<string[]>([]);
  const [confirmClearHist, setConfirmClearHist] = useState(false);

  const retryableSet = new Set(p.retryableTransferIds);

  // Honor auto_close_when_done by clearing finished transfer cards after a brief completion beat.
  // The effect keys on the joined ids of not-yet-cleared completed transfers, so progress ticks of
  // other transfers neither restart the timer nor re-run the effect.
  const autoCloseWhenDone = snapshot.settings.auto_close_when_done;
  const pendingAutoClearKey = autoCloseWhenDone
    ? snapshot.active_transfers
        .filter((t) => t.status === "Completed" && !autoClearedIds.includes(t.transfer_id))
        .map((t) => t.transfer_id)
        .join("\n")
    : "";
  useEffect(() => {
    if (!autoCloseWhenDone) {
      setAutoClearedIds((prev) => (prev.length === 0 ? prev : []));
      return;
    }
    if (pendingAutoClearKey === "") return;
    const doneIds = pendingAutoClearKey.split("\n");
    const timer = window.setTimeout(() => {
      setAutoClearedIds((prev) => [...new Set([...prev, ...doneIds])]);
    }, AUTO_CLEAR_COMPLETED_DELAY_MS);
    return () => window.clearTimeout(timer);
  }, [autoCloseWhenDone, pendingAutoClearKey]);

  const active = [...snapshot.active_transfers]
    .filter((t) => !autoClearedIds.includes(t.transfer_id))
    .sort((a, b) => Number(isTransferTerminalStatus(a.status)) - Number(isTransferTerminalStatus(b.status)));
  const primaryTransfer = active[0] ?? null;
  const targetPeer =
    snapshot.nearby_devices.find((d) => d.profile.device_id === p.selectedPeerId) ??
    snapshot.nearby_devices[0] ??
    null;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";
  const isWebLinkMode = snapshot.settings.send_mode === "ShareViaLink";

  const combinedHistoryQuery = [p.searchQuery.trim(), historySearch.trim()].filter(Boolean).join(" ");
  const filteredHistory = filterHistoryEntries(snapshot.history, combinedHistoryQuery, historyFilter);

  const toggleExpandedHistory = (transferId: string) => {
    setExpandedHistoryIds((prev) =>
      prev.includes(transferId) ? prev.filter((id) => id !== transferId) : [...prev, transferId],
    );
  };

  const canRetryOutgoing = (
    direction: "Sending" | "Receiving",
    transferId: string,
    status?: TransferProgressSnapshot["status"],
  ): boolean => {
    if (direction !== "Sending") return false;
    const visual = getTransferStatusVisual(status);
    if (visual.kind !== "failed" && visual.kind !== "cancelled") return false;
    return retryableSet.has(transferId);
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", flexWrap: "wrap", gap: 10 }}>
        <h2 className="ns-section-title" style={{ margin: 0 }}>
          {active.length === 0 ? "No active transfers" : `Active transfers (${active.length} active)`}
        </h2>
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
          <button
            className="ns-pressable"
            style={btnStyle(theme, "text", active.length === 0)}
            onClick={() => p.onDispatch({ command: "pause_all_transfers" })}
            disabled={active.length === 0}
          >
            Pause All
          </button>
          <button
            className="ns-pressable"
            style={btnStyle(theme, "text", active.length === 0)}
            onClick={() => p.onDispatch({ command: "resume_all_transfers" })}
            disabled={active.length === 0}
          >
            Resume All
          </button>
        </div>
      </div>

      {/* Transfer Spotlight */}
      {primaryTransfer ? (
        <div
          className="ns-glass-card ns-card"
          style={{
            ...cardStyle(theme),
            position: "relative",
            overflow: "hidden",
            padding: "24px 24px 20px",
          }}
        >
          <div className="ns-transfer-spotlight">
            {(() => {
              const pct =
                primaryTransfer.total_bytes > 0
                  ? Math.min(
                      100,
                      Math.max(0, (primaryTransfer.bytes_transferred / primaryTransfer.total_bytes) * 100),
                    )
                  : primaryTransfer.status === "Completed"
                  ? 100
                  : 0;
              const stateWord =
                typeof primaryTransfer.status === "string"
                  ? primaryTransfer.status.replace(/([a-z])([A-Z])/g, "$1 $2")
                  : "Failed";
              return <TransferDial percent={pct} size={236} caption={stateWord} theme={theme} />;
            })()}

            <div style={{ display: "flex", flexDirection: "column", gap: 14, minWidth: 0 }}>
              <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
                <span style={microLabel(theme.textMuted)}>
                  {primaryTransfer.direction} {primaryTransfer.files_completed}/{primaryTransfer.total_files} file(s)
                </span>
                <StatusChip theme={theme} tone="accent">
                  {primaryTransfer.transport_status_text}
                </StatusChip>
              </div>
              <div
                style={{
                  fontSize: 34,
                  fontWeight: 500,
                  letterSpacing: "-0.04em",
                  lineHeight: 1.05,
                  overflowWrap: "anywhere",
                }}
              >
                {primaryTransfer.peer_display_name}
              </div>
              {(() => {
                const [speedValue, speedUnit = ""] = formatTransferSpeed(primaryTransfer.smoothed_bytes_per_sec).split(" ");
                const eta = formatEta(
                  primaryTransfer.estimated_remaining_secs,
                  typeof primaryTransfer.status === "string" &&
                    primaryTransfer.status.toLowerCase().includes("paused"),
                );
                const etaIsTime = eta.endsWith(" remaining");
                const stats: [string, string][] = [
                  [speedValue, speedUnit],
                  [etaIsTime ? eta.slice(0, -" remaining".length) : eta.replace(/\.+$/, ""), etaIsTime ? "Left" : "Time left"],
                  [formatBytes(primaryTransfer.bytes_transferred), `of ${formatBytes(primaryTransfer.total_bytes)}`],
                ];
                return (
                  <div
                    style={{
                      display: "grid",
                      gridTemplateColumns: "repeat(3, minmax(0, 1fr))",
                      border: `1px solid ${theme.borderSubtle}`,
                      borderRadius: 22,
                      background: theme.bgCard,
                      boxShadow: theme.shadowCard,
                      maxWidth: 520,
                    }}
                  >
                    {stats.map(([value, label], i) => (
                      <div
                        key={label}
                        style={{
                          padding: "14px 12px 14px 16px",
                          minWidth: 0,
                          borderInlineStart: i === 0 ? "none" : `1px solid ${theme.borderSubtle}`,
                        }}
                      >
                        <div
                          style={{
                            fontSize: 21,
                            fontWeight: 500,
                            letterSpacing: "-0.035em",
                            lineHeight: 1.15,
                            marginBottom: 4,
                            overflowWrap: "anywhere",
                          }}
                        >
                          {value}
                        </div>
                        <div style={microLabel(theme.textMuted)}>{label}</div>
                      </div>
                    ))}
                  </div>
                );
              })()}
              <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                {(() => {
                  const isFailed = typeof primaryTransfer.status !== "string";
                  const isCancelled =
                    primaryTransfer.status === "Cancelled" || primaryTransfer.status === "Declined";
                  const isCompleted = primaryTransfer.status === "Completed";
                  const isQueued = primaryTransfer.status === "Queued";
                  const statusLabel =
                    typeof primaryTransfer.status === "string"
                      ? primaryTransfer.status
                      : `Failed: ${primaryTransfer.status.Failed.user_reason}`;
                  const isPaused = statusLabel.toLowerCase().includes("paused");
                  const canRetry = canRetryOutgoing(
                    primaryTransfer.direction,
                    primaryTransfer.transfer_id,
                    primaryTransfer.status,
                  );

                  if (isFailed || isCancelled || isCompleted) {
                    return (
                      <>
                        {canRetry && (
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "primary")}
                            onClick={() => void p.onRetryTransfer(primaryTransfer.transfer_id)}
                          >
                            Retry
                          </button>
                        )}
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() =>
                            p.onDispatch({
                              command: "dismiss_transfer",
                              transfer_id: primaryTransfer.transfer_id,
                            })
                          }
                        >
                          Dismiss
                        </button>
                      </>
                    );
                  }
                  return (
                    <>
                      {isQueued && (
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
                          onClick={() =>
                            p.onDispatch({
                              command: "reorder_queued_transfer",
                              transfer_id: primaryTransfer.transfer_id,
                              move_to_front: true,
                            })
                          }
                        >
                          Prioritize
                        </button>
                      )}
                      <button
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "primary"), minHeight: 46, minWidth: 132, padding: "0 24px", fontSize: 14.5 }}
                        onClick={() =>
                          p.onDispatch({
                            command: "control_transfer",
                            transfer_id: primaryTransfer.transfer_id,
                            action: isPaused ? { Resume: { file_id: null } } : { Pause: { file_id: null } },
                          })
                        }
                      >
                        {isPaused ? "Resume" : "Pause"}
                      </button>
                      <button
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "neutral"), minHeight: 46, minWidth: 132, padding: "0 24px", fontSize: 14.5 }}
                        onClick={() =>
                          p.onDispatch({
                            command: "control_transfer",
                            transfer_id: primaryTransfer.transfer_id,
                            action: { Cancel: { reason: "Cancelled by user" } },
                          })
                        }
                      >
                        Cancel
                      </button>
                    </>
                  );
                })()}
              </div>
            </div>
          </div>

          {primaryTransfer.items && primaryTransfer.items.length > 0 && (
            <div style={{ position: "relative", zIndex: 1, marginTop: 20, display: "grid", gap: 10 }}>
              <div className="ns-section-label">
                Files in Transfer ({primaryTransfer.items.length})
              </div>
              <div className="ns-list">
                {primaryTransfer.items.map((item) => (
                  <ActiveTransferItemRow
                    key={item.file_id}
                    item={item}
                    transferId={primaryTransfer.transfer_id}
                    parentTerminal={isTransferTerminalStatus(primaryTransfer.status)}
                    theme={theme}
                    onDispatch={p.onDispatch}
                  />
                ))}
              </div>
            </div>
          )}

          {active.length > 1 && (
            <div className="ns-list" style={{ position: "relative", zIndex: 1, marginTop: 18 }}>
              {active.slice(1).map((t) => (
                <SecondaryTransferCard
                  key={t.transfer_id}
                  transfer={t}
                  canRetry={canRetryOutgoing(t.direction, t.transfer_id, t.status)}
                  theme={theme}
                  onDispatch={p.onDispatch}
                  onRetryTransfer={p.onRetryTransfer}
                />
              ))}
            </div>
          )}
        </div>
      ) : (
        <div
          className="ns-glass-card"
          style={{
            ...cardStyle(theme),
            position: "relative",
            overflow: "hidden",
            padding: "24px",
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            gap: 18,
            flexWrap: "wrap",
          }}
        >
          <div style={{ position: "relative", zIndex: 1 }}>
            <div style={{ fontSize: 20, fontWeight: 600, letterSpacing: -0.4 }}>Ready for High-Speed LAN Transfer</div>
            <div style={{ fontSize: 14, fontWeight: 400, color: theme.textMuted, marginTop: 6 }}>
              No active transfers right now. Drop files anywhere on the window or stage below.
            </div>
          </div>
          <div style={{ position: "relative", zIndex: 1, display: "flex", gap: 8 }}>
            <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => p.onPickAndStage(false)}>
              + Add Files
            </button>
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(true)}>
              + Add Folder
            </button>
          </div>
        </div>
      )}

      {/* Two-Column Staged Queue & Recipients */}
      <div className="ns-grid-2col">
        {/* File Queue */}
        <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, alignContent: "start" }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
            <h2 className="ns-section-title" style={{ margin: 0 }}>
              Staged Queue ({snapshot.staged_send_items.length})
            </h2>
            <div style={{ display: "flex", gap: 4, flexWrap: "wrap" }}>
              <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => p.onPickAndStage(false)}>
                + Files
              </button>
              <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => p.onPickAndStage(true)}>
                + Folder
              </button>
              {snapshot.staged_send_items.length > 0 && (
                <>
                  <button
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                    onClick={() => p.onDispatch({ command: "clear_staged_items" })}
                  >
                    Clear
                  </button>
                  <button
                    className="ns-pressable"
                    style={btnStyle(
                      theme,
                      "primary",
                      isWebLinkMode
                        ? false
                        : isMulti
                        ? p.selectedMultiPeerIds.length === 0
                        : !targetPeer,
                    )}
                    disabled={
                      !isWebLinkMode &&
                      (isMulti ? p.selectedMultiPeerIds.length === 0 : !targetPeer)
                    }
                    onClick={async () => {
                      if (isWebLinkMode) {
                        await p.onShareStagedToWeb();
                        p.onNavigateTab("connect");
                      } else if (isMulti) {
                        await p.onSendStagedToMultiplePeers(p.selectedMultiPeerIds);
                      } else if (targetPeer) {
                        await p.onSendStagedToPeer(targetPeer.profile.device_id);
                      }
                    }}
                  >
                    {isWebLinkMode
                      ? "Publish to Web Link"
                      : isMulti
                      ? `Send to ${p.selectedMultiPeerIds.length} Peer(s)`
                      : targetPeer
                      ? `Send to ${targetPeer.profile.display_name}`
                      : "No Peer Selected"}
                  </button>
                </>
              )}
            </div>
          </div>

          {snapshot.staged_send_items.length === 0 ? (
            <div style={{ fontSize: 13, fontWeight: 400, color: theme.textMuted, lineHeight: 1.55 }}>
              Drag and drop files or folders onto NexSend, or click + Files above.
            </div>
          ) : (
            <div className="ns-list" style={{ maxHeight: 268, overflowY: "auto" }}>
              {snapshot.staged_send_items.map((item) => (
                <div
                  key={item.file_id}
                  className="ns-row"
                  style={{
                    minHeight: 48,
                    padding: "6px 8px 6px 16px",
                    justifyContent: "space-between",
                    fontSize: 13.5,
                  }}
                >
                  <span
                    style={{
                      fontWeight: 500,
                      minWidth: 0,
                      ...clampLines(2),
                    }}
                  >
                    {item.relative_path}
                  </span>
                  <div style={{ display: "flex", alignItems: "center", gap: 10, flexShrink: 0 }}>
                    <span style={{ color: theme.textMuted, fontSize: 12.5, fontWeight: 500 }}>{formatBytes(item.size_bytes)}</span>
                    <button
                      className="ns-pressable ns-icon-btn"
                      aria-label={`Remove ${item.relative_path} from queue`}
                      title="Remove from queue"
                      style={iconBtnStyle(theme)}
                      onClick={() => p.onDispatch({ command: "remove_staged_item", file_id: item.file_id })}
                    >
                      <LucideX size={16} />
                    </button>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>

        {/* Peer Target & Queue Options */}
        <div style={{ display: "grid", gap: 20, alignContent: "start" }}>
          <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <h2 className="ns-section-title" style={{ margin: 0 }}>
                Send to {isMulti ? "(several devices)" : isWebLinkMode ? "(web link)" : ""}
              </h2>
              <div style={{ display: "flex", gap: 4, flexWrap: "wrap" }}>
                {/* Stays visible while a non-default mode is active, so it can always be switched back. */}
                {(p.showAdvanced || isMulti || isWebLinkMode) && (
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "text")}
                  onClick={() =>
                    p.onDispatch({
                      command: "set_send_mode",
                      mode:
                        snapshot.settings.send_mode === "SingleRecipient"
                          ? "MultipleRecipients"
                          : snapshot.settings.send_mode === "MultipleRecipients"
                          ? "ShareViaLink"
                          : "SingleRecipient",
                    })
                  }
                >
                  Mode:{" "}
                  {isMulti ? "Multi" : isWebLinkMode ? "Web Link" : "Single"}
                </button>
                )}
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "text")}
                  onClick={() => p.onOpenModal({ type: "manual_connect" })}
                >
                  + IP / Code
                </button>
                {p.showAdvanced && targetPeer && targetPeer.trust_level !== "Blocked" && (
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "text")}
                    onClick={() => void p.onSyncFolderDelta?.(targetPeer.profile.device_id)}
                  >
                    Sync Folder (Delta)
                  </button>
                )}
              </div>
            </div>
            {snapshot.nearby_devices.length === 0 ? (
              <div style={{ fontSize: 13, fontWeight: 400, color: theme.textMuted, lineHeight: 1.55 }}>
                No devices found yet. Use + IP / Code, or Scan in the top bar.
              </div>
            ) : (
              <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                {snapshot.nearby_devices.map((peer) => {
                  const isBlocked = peer.trust_level === "Blocked";
                  const chosen = isMulti
                    ? p.selectedMultiPeerIds.includes(peer.profile.device_id)
                    : targetPeer?.profile.device_id === peer.profile.device_id;
                  return (
                    <button
                      key={peer.profile.device_id}
                      disabled={isBlocked}
                      aria-pressed={chosen}
                      className="ns-pressable ns-filter-chip"
                      onClick={() =>
                        isMulti
                          ? p.onToggleMultiPeerId(peer.profile.device_id)
                          : p.setSelectedPeerId(peer.profile.device_id)
                      }
                      style={{
                        height: 44,
                        padding: "0 16px 0 6px",
                        borderRadius: 999,
                        background: chosen ? theme.inverse : theme.bgCard,
                        color: chosen ? theme.onInverse : theme.textPrimary,
                        cursor: isBlocked ? "not-allowed" : "pointer",
                        opacity: isBlocked ? 0.5 : 1,
                      }}
                    >
                      <DeviceAvatar
                        platform={peer.profile.platform}
                        seed={peer.profile.display_name}
                        theme={theme}
                        size={32}
                        selected={chosen}
                      />
                      <span>
                        {peer.profile.display_name} ({platformLabel(peer.profile.platform)})
                        {peer.protocol_kind && peer.protocol_kind !== "NexSend"
                          ? ` • ${peer.protocol_kind}`
                          : ""}
                      </span>
                      {isMulti && chosen && <LucideCheck size={15} />}
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
            <h2 className="ns-section-title" style={{ margin: 0 }}>When a transfer finishes</h2>
            <SwitchToggle
              theme={theme}
              label="Auto-clear completed transfers"
              hint="Removes finished transfers from this list after 3 seconds. They stay in History."
              checked={snapshot.settings.auto_close_when_done}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: snapshot.settings.speed_boost_enabled,
                  auto_close_when_done: checked,
                })
              }
            />
            {p.showAdvanced && (
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 8,
                fontSize: 12,
                color: theme.textMuted,
                padding: "4px 2px 0",
                flexWrap: "wrap",
              }}
            >
              <span>
                Transport profile:{" "}
                <b style={{ color: theme.textPrimary }}>
                  {snapshot.settings.speed_boost_enabled ? "1 MiB pipelined" : "64 KiB conservative"}
                </b>
                {" • "}
                Up: {formatBandwidthLimitLabel(snapshot.settings.max_upload_bytes_per_sec)} • Down:{" "}
                {formatBandwidthLimitLabel(snapshot.settings.max_download_bytes_per_sec)}
              </span>
              <button
                type="button"
                className="ns-pressable"
                style={{
                  border: "none",
                  background: "transparent",
                  color: theme.accentText,
                  fontWeight: 500,
                  fontSize: 12,
                  cursor: "pointer",
                  padding: 0,
                }}
                onClick={() => p.onNavigateTab("utilities")}
              >
                Tune in Settings →
              </button>
            </div>
            )}
          </div>
        </div>
      </div>

      {/* Full Interactive Transfer History Section on TransferScreen */}
      <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
          <div>
            <h2 className="ns-section-title" style={{ margin: 0 }}>
              Transfer History ({filteredHistory.length})
            </h2>
            <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 2 }}>
              Completed, failed, and cancelled transfers with per-file access & true retry
            </div>
          </div>
          <div style={{ display: "flex", gap: 4, flexWrap: "wrap" }}>
            <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={p.onOpenDownloads}>
              Open Downloads Folder
            </button>
            {snapshot.history.length > 0 &&
              (confirmClearHist ? (
                <>
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "danger")}
                    onClick={() => {
                      setConfirmClearHist(false);
                      void p.onDispatch({ command: "clear_history" });
                    }}
                  >
                    Confirm Clear All
                  </button>
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "text")}
                    onClick={() => setConfirmClearHist(false)}
                  >
                    Cancel
                  </button>
                </>
              ) : (
                <button
                  className="ns-pressable"
                  style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                  onClick={() => setConfirmClearHist(true)}
                >
                  Clear History
                </button>
              ))}
          </div>
        </div>

        {/* History Search & Status Filter Bar */}
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
          <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
            {(
              [
                ["all", "All"],
                ["completed", "Completed"],
                ["failed", "Failed / Stopped"],
                ["sent", "Sent"],
                ["received", "Received"],
              ] as const
            ).map(([mode, label]) => {
              const activeMode = historyFilter === mode;
              return (
                <button
                  key={mode}
                  type="button"
                  aria-pressed={activeMode}
                  className="ns-pressable ns-filter-chip"
                  style={{
                    height: 34,
                    background: activeMode ? theme.inverse : theme.bgCard,
                    color: activeMode ? theme.onInverse : theme.textPrimary,
                  }}
                  onClick={() => setHistoryFilter(mode)}
                >
                  {activeMode && <LucideCheck size={14} />}
                  {label}
                </button>
              );
            })}
          </div>
          <input
            className="ns-input"
            value={historySearch}
            onChange={(e) => setHistorySearch(e.target.value)}
            placeholder="Filter history by peer or file name..."
            aria-label="Filter transfer history"
            style={{
              minWidth: 220,
              flex: "1 1 220px",
              maxWidth: 320,
              height: UI.controlHeight,
              borderRadius: UI.radiusButton,
              border: "1px solid transparent",
              background: theme.bgCardAlt,
              color: theme.textPrimary,
              padding: "0 16px",
              fontSize: 13,
              fontWeight: 400,
            }}
          />
        </div>

        {filteredHistory.length === 0 ? (
          <div
            style={{
              padding: "32px 16px",
              borderRadius: UI.radiusPanel,
              background: theme.bgCardAlt,
              textAlign: "center",
              fontSize: 13.5,
              fontWeight: 400,
              color: theme.textMuted,
            }}
          >
            {snapshot.history.length === 0
              ? "No transfer history entries yet."
              : "No history entries match the active filter."}
          </div>
        ) : (
          <div className="ns-list">
            {filteredHistory.map((h: HistoryEntry) => {
              const visual = getTransferStatusVisual(h.status);
              const badgeBg =
                visual.kind === "completed"
                  ? theme.okBg
                  : visual.kind === "failed"
                  ? theme.dangerBg
                  : theme.bgPill;
              const badgeFg =
                visual.kind === "completed"
                  ? theme.okText
                  : visual.kind === "failed"
                  ? theme.dangerText
                  : theme.textMuted;
              const isMultiFile = h.saved_paths.length > 1;
              const isExpanded = expandedHistoryIds.includes(h.transfer_id);
              const canRetry = canRetryOutgoing(h.direction, h.transfer_id, h.status);

              return (
                <div
                  key={h.transfer_id}
                  style={{
                    padding: "10px 10px 10px 16px",
                    fontSize: 12.5,
                  }}
                >
                  <div
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      gap: 10,
                      flexWrap: "wrap",
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0, flex: "1 1 220px" }}>
                      <div
                        role="img"
                        aria-label={visual.label}
                        title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
                        style={{
                          width: 36,
                          height: 36,
                          borderRadius: "50%",
                          background: badgeBg,
                          color: badgeFg,
                          display: "grid",
                          placeItems: "center",
                          flexShrink: 0,
                        }}
                      >
                        <TransferStatusIcon kind={visual.kind} />
                      </div>
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div
                          style={{
                            fontWeight: 500,
                            fontSize: 13.5,
                            ...clampLines(2),
                          }}
                        >
                          {h.direction} • {h.file_names.join(", ") || "Transfer"}
                        </div>
                        <div style={{ color: theme.textMuted, fontWeight: 400, marginTop: 2 }}>
                          {visual.label}
                          {visual.detail ? ` (${visual.detail})` : ""} • Peer: {h.peer_display_name} •{" "}
                          {formatDateTime(h.timestamp_unix_ms)} • {formatBytes(h.total_bytes)}
                        </div>
                      </div>
                    </div>

                    <div style={{ display: "flex", gap: 2, flexShrink: 0, flexWrap: "wrap", alignItems: "center" }}>
                      {canRetry && (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
                          onClick={() => void p.onRetryTransfer(h.transfer_id)}
                        >
                          Retry
                        </button>
                      )}
                      {isMultiFile ? (
                        <>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, isExpanded ? "soft" : "text")}
                            onClick={() => toggleExpandedHistory(h.transfer_id)}
                          >
                            {isExpanded ? "Hide Files" : `Files (${h.saved_paths.length})`}
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() => void p.onRevealInFolder(h.saved_paths[0])}
                          >
                            Show in Folder
                          </button>
                        </>
                      ) : h.saved_paths[0] ? (
                        <>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() => void p.onOpenFile(h.saved_paths[0])}
                          >
                            Open
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() => void p.onRevealInFolder(h.saved_paths[0])}
                          >
                            Show in Folder
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() => p.onCopy(h.saved_paths[0], "Saved file path")}
                          >
                            Copy Path
                          </button>
                        </>
                      ) : null}
                      <button
                        type="button"
                        className="ns-pressable ns-icon-btn"
                        aria-label={`Delete history entry ${h.transfer_id}`}
                        title="Delete from history"
                        style={iconBtnStyle(theme)}
                        onClick={() =>
                          void p.onDispatch({
                            command: "remove_history_entry",
                            transfer_id: h.transfer_id,
                          })
                        }
                      >
                        <LucideTrash2 size={17} color={theme.dangerText} />
                      </button>
                    </div>
                  </div>

                  {/* Expandable Multi-File Per-Item Open & Show in Folder */}
                  {isMultiFile && isExpanded && (
                    <div
                      className="ns-history-file-sublist ns-reveal"
                    >
                      {h.saved_paths.map((savedPath, idx) => {
                        const displayName =
                          h.file_names[idx] || savedPath.split(/[/\\]/).pop() || savedPath;
                        return (
                          <div
                            key={`${h.transfer_id}-${idx}-${savedPath}`}
                            style={{
                              display: "flex",
                              justifyContent: "space-between",
                              alignItems: "center",
                              gap: 8,
                              padding: "4px 4px 4px 14px",
                              borderRadius: UI.radiusControl,
                              background: theme.bgCard,
                              flexWrap: "wrap",
                            }}
                          >
                            <span
                              style={{
                                fontWeight: 500,
                                minWidth: 0,
                                ...clampLines(2),
                                flex: "1 1 180px",
                              }}
                              title={savedPath}
                            >
                              {displayName}
                            </span>
                            <div style={{ display: "flex", gap: 2, flexShrink: 0 }}>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "text"), minHeight: 30, fontSize: 12.5 }}
                                onClick={() => void p.onOpenFile(savedPath)}
                              >
                                Open
                              </button>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "text"), minHeight: 30, fontSize: 12.5 }}
                                onClick={() => void p.onRevealInFolder(savedPath)}
                              >
                                Show in Folder
                              </button>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "text"), minHeight: 30, fontSize: 12.5 }}
                                onClick={() => p.onCopy(savedPath, `Path for ${displayName}`)}
                              >
                                Copy Path
                              </button>
                            </div>
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}

function generatePrivatePin(): string {
  const arr = new Uint32Array(1);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(arr);
  } else {
    arr[0] = Math.floor(Math.random() * 1_000_000);
  }
  return String(100000 + (arr[0] % 900000));
}

function generateRoomCode(): string {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const arr = new Uint32Array(6);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(arr);
  } else {
    for (let i = 0; i < arr.length; i += 1) {
      arr[i] = Math.floor(Math.random() * alphabet.length);
    }
  }
  return Array.from(arr, (v) => alphabet[v % alphabet.length]).join("");
}

export function CrossPlatformScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [roomInput, setRoomInput] = useState(snapshot.active_room?.room_code ?? "");
  const [dropTitle, setDropTitle] = useState("");
  const [pinInput, setPinInput] = useState(
    snapshot.settings.large_file_link_password || snapshot.browser_share.pin_code || "",
  );
  const [showPin, setShowPin] = useState(false);
  const pinInputRef = useRef<HTMLInputElement | null>(null);
  const b = snapshot.browser_share;
  const locStrings = snapshot.localized_bundle?.strings ?? {};

  useEffect(() => {
    if (snapshot.active_room?.room_code) {
      setRoomInput(snapshot.active_room.room_code);
    }
  }, [snapshot.active_room?.room_code]);

  useEffect(() => {
    if (typeof document === "undefined" || document.activeElement !== pinInputRef.current) {
      setPinInput(snapshot.settings.large_file_link_password || b.pin_code || "");
    }
  }, [snapshot.settings.large_file_link_password, b.pin_code]);

  const savedPin = (snapshot.settings.large_file_link_password || b.pin_code || "").trim();
  const isPinDirty = pinInput.trim() !== savedPin;

  const normalizedExpiry =
    snapshot.settings.large_file_link_expiry === "Never"
      ? "unlimited"
      : snapshot.settings.large_file_link_expiry === "OneTime"
      ? "one-time"
      : snapshot.settings.large_file_link_expiry || "24h";

  const remoteRoomPeersCount = snapshot.active_room
    ? Object.keys(snapshot.active_room.members).filter(
        (id) => id !== snapshot.local_profile.device_id,
      ).length
    : 0;

  // Secondary actions on the web share panel sit on the panel's own color.
  const webSecondaryStyle: React.CSSProperties = {
    ...btnStyle(theme, "neutral"),
    minHeight: 40,
    background: theme.isDark ? "rgba(255, 255, 255, 0.08)" : "rgba(255, 255, 255, 0.72)",
    border: "1px solid transparent",
    color: theme.onPrimaryContainer,
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 20 }}>
      {/* Share to Browser QR Card (Explicit Web Share Dropzone) */}
      <div
        data-webshare-dropzone="true"
        className="ns-glass-hero ns-webshare-card-grid"
        style={{
          background: theme.primaryContainer,
          color: theme.onPrimaryContainer,
          borderRadius: 28,
          padding: 28,
        }}
      >
        <div
          style={{
            position: "relative",
            padding: 14,
            borderRadius: 22,
            background: "#FFFFFF",
            display: "grid",
            placeItems: "center",
            opacity: b.status === "Running" ? 1 : 0.55,
            transition: "opacity 240ms cubic-bezier(0.2, 0, 0, 1)",
          }}
        >
          <QrSvgPreview svg={p.qrSvg} size={188} />
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "flex-start", gap: 12, flexWrap: "wrap" }}>
            <div style={{ minWidth: 0 }}>
              <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap", marginBottom: 8 }}>
                <StatusChip
                  theme={theme}
                  tone={b.status === "Running" ? (b.has_approved_visitor ? "ok" : "neutral") : "danger"}
                >
                  {b.status === "Running"
                    ? b.has_approved_visitor
                      ? "Active • Approved Visitor"
                      : "Live • Direct URL QR"
                    : "Stopped"}
                </StatusChip>
                <span style={{ fontSize: 12.5, fontWeight: 500, opacity: 0.78 }}>Web Share Link</span>
              </div>
              <h2 style={{ fontSize: 30, fontWeight: 500, letterSpacing: "-0.04em", lineHeight: 1.08, margin: 0 }}>
                {locStrings["connect.title"] ?? "Share with a browser"}
              </h2>
            </div>
            <button
              className="ns-pressable"
              style={{
                ...btnStyle(theme, b.status === "Running" ? "danger" : "primary"),
                minHeight: 44,
                padding: "0 22px",
                fontSize: 14,
                ...(b.status === "Running" ? { background: theme.bgCard } : {}),
              }}
              onClick={() =>
                p.onDispatch({
                  command: "set_browser_share_status",
                  status: b.status === "Running" ? "Stopped" : "Running",
                })
              }
            >
              {b.status === "Running" ? "Stop Web Server" : "Start Web Server"}
            </button>
          </div>
          <div
            style={{
              display: "flex",
              alignItems: "center",
              gap: 8,
              minHeight: 44,
              padding: "4px 6px 4px 16px",
              borderRadius: UI.radiusControl,
              background: theme.isDark ? "rgba(255, 255, 255, 0.08)" : "rgba(255, 255, 255, 0.66)",
              fontFamily: "var(--ns-mono)",
              fontSize: 13,
              fontWeight: 500,
              minWidth: 0,
            }}
          >
            <span style={{ flex: 1, minWidth: 0, wordBreak: "break-all" }}>{b.url}</span>
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "text"), color: theme.onPrimaryContainer, fontFamily: "var(--ns-font)" }}
              onClick={() => p.onCopy(b.url, "Browser Share URL")}
            >
              Copy URL
            </button>
          </div>
          {b.share_url_with_slug && b.share_url_with_slug.trim().length > 0 && (
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                flexWrap: "wrap",
                padding: "8px 6px 8px 16px",
                borderRadius: UI.radiusControl,
                background: theme.isDark ? "rgba(255, 255, 255, 0.08)" : "rgba(255, 255, 255, 0.66)",
              }}
            >
              <div style={{ minWidth: 0 }}>
                <div style={{ fontSize: 12, fontWeight: 500, opacity: 0.78 }}>
                  Expiring Capability Link
                </div>
                <div style={{ fontSize: 12.5, fontWeight: 500, fontFamily: "var(--ns-mono)", wordBreak: "break-all" }}>
                  {b.share_url_with_slug}
                </div>
              </div>
              <button
                type="button"
                className="ns-pressable"
                style={{ ...btnStyle(theme, "text"), color: theme.onPrimaryContainer }}
                onClick={() => p.onCopy(b.share_url_with_slug!, "Expiring Capability Link")}
              >
                Copy Expiring Capability Link
              </button>
            </div>
          )}
          <div style={{ fontSize: 13.5, fontWeight: 400, lineHeight: 1.5, opacity: 0.86 }}>
            Scan this QR with any phone camera or browser to open the Web Share portal (use Pair QR in header for native pairing). Exposed items:{" "}
            <b>{b.shared_items.length}</b>
          </div>
          {b.link_expired && (
            <div style={{ fontSize: 13, color: theme.dangerText, fontWeight: 500 }}>
              Current Web Share link expired or one-time download consumed. Change expiry or toggle server to refresh.
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              style={webSecondaryStyle}
              onClick={() => p.onPickAndStage(false, false, true)}
            >
              + Share Files to Web
            </button>
            {snapshot.staged_send_items.length > 0 && (
              <button
                className="ns-pressable"
                style={webSecondaryStyle}
                onClick={() => p.onShareStagedToWeb()}
              >
                Share Queued ({snapshot.staged_send_items.length})
              </button>
            )}
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "text"), minHeight: 40, color: theme.onPrimaryContainer }}
              onClick={p.onOpenDownloads}
            >
              Open Downloads Folder
            </button>
          </div>
          {b.shared_items.length > 0 && (
            <div className="ns-list" style={{ maxHeight: 150, overflowY: "auto", marginTop: 4 }}>
              {b.shared_items.map((item) => (
                <div
                  key={item.item_id}
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    fontSize: 13,
                    fontWeight: 500,
                    background: theme.isDark ? "rgba(255, 255, 255, 0.08)" : "rgba(255, 255, 255, 0.66)",
                    padding: "4px 6px 4px 16px",
                    gap: 8,
                  }}
                >
                  <span style={{ minWidth: 0, overflowWrap: "anywhere" }}>
                    {item.display_name} ({formatBytes(item.size_bytes)})
                  </span>
                  <button
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, "text"), minHeight: 32, color: theme.onPrimaryContainer }}
                    onClick={async () => {
                      const ok = await p.onDispatch({ command: "remove_browser_shared_item", item_id: item.item_id });
                      if (ok) {
                        p.onNotify(`Removed "${item.display_name}" from Web Share.`);
                      }
                    }}
                  >
                    Remove
                  </button>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Group Room File Sharing + Masked Web Access Security */}
      <div className="ns-grid-2col">
        {/* A room the user is already in stays visible whatever the view preference. */}
        {(p.showAdvanced || snapshot.active_room) && (
        <div className="ns-glass-card ns-card" style={cardStyle(theme)}>
          <h2 className="ns-section-title" style={{ margin: "0 0 2px" }}>Local LAN Group Room</h2>
          <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginBottom: 14 }}>
            Send real staged files directly to discovered room members or share quick room notes.
          </div>
          {snapshot.active_room ? (
            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                <div style={{ fontSize: 13 }}>
                  Room <b>{snapshot.active_room.room_code}</b> •{" "}
                  {Object.keys(snapshot.active_room.members).length} member(s) ({remoteRoomPeersCount} remote)
                </div>
                <button
                  type="button"
                  className="ns-pressable"
                  style={btnStyle(theme, "primary")}
                  onClick={() => void p.onShareStagedToRoom()}
                >
                  {snapshot.staged_send_items.length > 0
                    ? `Share Staged to Room (${snapshot.staged_send_items.length})`
                    : "Share Staged to Room"}
                </button>
              </div>
              <div style={{ display: "flex", flexWrap: "wrap", gap: 6 }}>
                {Object.values(snapshot.active_room.members).map((m) => (
                  <StatusChip key={m.device_id} theme={theme} tone="accent">
                    {m.display_name}
                  </StatusChip>
                ))}
              </div>
              {snapshot.active_room.dropped_items.length > 0 && (
                <div style={{ display: "flex", flexDirection: "column", gap: 4, maxHeight: 90, overflowY: "auto" }}>
                  {snapshot.active_room.dropped_items.map((item) => (
                    <div
                      key={item.item_id}
                      style={{
                        background: theme.bgCardAlt,
                        borderRadius: UI.radiusChip,
                        padding: "8px 12px",
                        fontSize: 12.5,
                        fontWeight: 400,
                        display: "flex",
                        justifyContent: "space-between",
                        gap: 8,
                      }}
                    >
                      <span>{item.sender_name}: {item.title}</span>
                      <span style={{ color: theme.textMuted }}>{formatBytes(item.size_bytes)}</span>
                    </div>
                  ))}
                </div>
              )}
              <form
                style={{ display: "flex", gap: 8 }}
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!dropTitle.trim()) return;
                  void p.onDispatch({ command: "drop_room_item", title: dropTitle.trim(), size_bytes: dropTitle.trim().length });
                  setDropTitle("");
                }}
              >
                <input
                  className="ns-input"
                  aria-label="Send chat note to room"
                  style={{
                    flex: 1,
                    borderRadius: UI.radiusControl,
                    border: `1px solid ${theme.outline}`,
                    background: theme.bgCard,
                    color: theme.textPrimary,
                    padding: "0 14px",
                    minHeight: 40,
                    fontSize: 13.5,
                    fontWeight: 400,
                  }}
                  placeholder="Send chat note to room..."
                  value={dropTitle}
                  onChange={(e) => setDropTitle(e.target.value)}
                />
                <button type="submit" className="ns-pressable" style={{ ...btnStyle(theme, "soft"), minHeight: 40 }}>
                  Post Note
                </button>
              </form>
              <button
                className="ns-pressable"
                style={{ ...btnStyle(theme, "text"), color: theme.dangerText, justifySelf: "start", alignSelf: "flex-start" }}
                onClick={() => p.onDispatch({ command: "leave_room" })}
              >
                Leave Room
              </button>
            </div>
          ) : (
            <form
              style={{ display: "flex", gap: 8 }}
              onSubmit={(e) => {
                e.preventDefault();
                const trimmed = roomInput.trim();
                if (trimmed.length > 0 && trimmed.length < 4) {
                  p.onNotify("Room code must be at least 4 characters (or leave blank to generate one).");
                  return;
                }
                const code = trimmed || generateRoomCode();
                setRoomInput(code);
                void p.onDispatch({ command: "create_or_join_room", room_code: code });
              }}
            >
              <input
                className="ns-input"
                aria-label="Room code"
                style={{
                  flex: 1,
                  borderRadius: UI.radiusControl,
                  border: `1px solid ${theme.outline}`,
                  background: theme.bgCard,
                  color: theme.textPrimary,
                  padding: "0 14px",
                  minHeight: 40,
                  fontSize: 13.5,
                  fontWeight: 400,
                }}
                placeholder="Room code (4+ chars, or blank)"
                value={roomInput}
                onChange={(e) => setRoomInput(e.target.value.toUpperCase())}
              />
              <button type="submit" className="ns-pressable" style={{ ...btnStyle(theme, "soft"), minHeight: 40 }}>
                Join / Create
              </button>
            </form>
          )}
        </div>
        )}

        <div className="ns-glass-card ns-card" style={cardStyle(theme)}>
          <h2 className="ns-section-title" style={{ margin: "0 0 14px" }}>Web Access & Link Security</h2>
          <div className="ns-list">
            <div className="ns-row" style={{ justifyContent: "space-between", fontSize: 13.5 }}>
              <label htmlFor="ns-web-expiry" style={{ fontWeight: 500 }}>Expiry</label>
              <select
                id="ns-web-expiry"
                value={normalizedExpiry}
                onChange={(e) => {
                  const effectivePin = snapshot.settings.large_file_link_password_enabled
                    ? pinInput.trim().length >= 4
                      ? pinInput.trim()
                      : generatePrivatePin()
                    : pinInput;
                  void p.onDispatch({
                    command: "set_large_file_link_options",
                    expiry: e.target.value,
                    password_enabled: snapshot.settings.large_file_link_password_enabled,
                    password: effectivePin,
                  });
                }}
                style={{
                  borderRadius: UI.radiusControl,
                  border: `1px solid ${theme.outline}`,
                  background: theme.bgCard,
                  color: theme.textPrimary,
                  padding: "0 14px",
                  minHeight: 40,
                  fontSize: 13.5,
                  fontWeight: 400,
                }}
              >
                <option value="unlimited">Unlimited</option>
                <option value="one-time">One-Time Download</option>
                <option value="1h">1 Hour</option>
                <option value="24h">24 Hours</option>
                <option value="7d">7 Days</option>
              </select>
            </div>
            <SwitchToggle
              theme={theme}
              label="Require host approval on first webpage open"
              checked={b.require_visitor_approval ?? true}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_browser_share_require_visitor_approval",
                  require_approval: checked,
                })
              }
            />
            <SwitchToggle
              theme={theme}
              label="Require host approval for browser uploads"
              checked={b.require_upload_approval}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_browser_share_require_approval",
                  require_approval: checked,
                })
              }
            />
            <SwitchToggle
              theme={theme}
              label="Protect Web Share with PIN"
              checked={Boolean(b.pin_code) || snapshot.settings.large_file_link_password_enabled}
              onChange={(checked) => {
                const defaultPin =
                  pinInput.trim().length >= 4
                    ? pinInput.trim()
                    : snapshot.settings.large_file_link_password?.trim().length >= 4
                    ? snapshot.settings.large_file_link_password.trim()
                    : generatePrivatePin();
                if (checked) setPinInput(defaultPin);
                void p.onDispatch({
                  command: "set_large_file_link_options",
                  expiry: normalizedExpiry,
                  password_enabled: checked,
                  password: checked ? defaultPin : "",
                });
              }}
            />
            {(Boolean(b.pin_code) || snapshot.settings.large_file_link_password_enabled) && (
              <div className="ns-reveal" style={{ display: "grid", gap: 8, padding: "12px 12px 12px 16px" }}>
                <form
                  style={{ display: "flex", gap: 8, flexWrap: "wrap" }}
                  onSubmit={(e) => {
                    e.preventDefault();
                    if (pinInput.trim().length < 4) {
                      p.onNotify("Browser Share PIN must be at least 4 characters.");
                      return;
                    }
                    void p.onDispatch({
                      command: "set_large_file_link_options",
                      expiry: normalizedExpiry,
                      password_enabled: true,
                      password: pinInput.trim(),
                    });
                  }}
                >
                  <input
                    ref={pinInputRef}
                    type={showPin ? "text" : "password"}
                    className="ns-input"
                    aria-label="Web share PIN"
                    value={pinInput}
                    onChange={(e) => setPinInput(e.target.value)}
                    placeholder="Web share PIN (4+ chars)"
                    style={{
                      flex: "1 1 140px",
                      borderRadius: UI.radiusControl,
                      border: `1px solid ${isPinDirty ? theme.brandBlue : theme.outline}`,
                      background: theme.bgCard,
                      color: theme.textPrimary,
                      padding: "0 14px",
                      minHeight: 40,
                      fontSize: 13.5,
                      fontWeight: 400,
                    }}
                  />
                  <button
                    type="button"
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, "text"), minHeight: 40 }}
                    onClick={() => setShowPin((v) => !v)}
                  >
                    {showPin ? "Hide" : "Show"}
                  </button>
                  <button
                    type="submit"
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, isPinDirty ? "primary" : "soft"), minHeight: 40 }}
                  >
                    {isPinDirty ? "Apply PIN *" : "PIN Applied ✓"}
                  </button>
                </form>
                {isPinDirty && (
                  <div style={{ fontSize: 12.5, color: theme.accentText, fontWeight: 500 }}>
                    Unsaved PIN edits — click Apply PIN to update Web Share protection.
                  </div>
                )}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

export function UtilitiesScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  // Mode, surface palette and accent: the three appearance choices.
  const modes: readonly (readonly [ThemePreference, string])[] = [
    ["Light", "Light"],
    ["Dark", "Dark"],
    ["System", "Auto"],
  ];
  const activeSkin = normalizeUiSkin(snapshot.settings.ui_skin);
  const activeAccent = normalizeUiAccent(snapshot.settings.ui_accent);
  const [confirmRegenId, setConfirmRegenId] = useState(false);
  const [confirmBlockPeerId, setConfirmBlockPeerId] = useState<string | null>(null);
  const [uploadLimitMbps, setUploadLimitMbps] = useState(() =>
    bytesPerSecToMbpsInput(snapshot.settings.max_upload_bytes_per_sec),
  );
  const [downloadLimitMbps, setDownloadLimitMbps] = useState(() =>
    bytesPerSecToMbpsInput(snapshot.settings.max_download_bytes_per_sec),
  );
  const [relayUrlInput, setRelayUrlInput] = useState(
    () => snapshot.settings.relay_server_url ?? "",
  );
  const [lsPinInput, setLsPinInput] = useState(
    () => snapshot.settings.localsend_pin ?? "",
  );
  const [requireIncomingLsPin, setRequireIncomingLsPin] = useState(
    () => Boolean(snapshot.settings.localsend_pin),
  );
  const [showLsPin, setShowLsPin] = useState(false);

  useEffect(() => {
    setUploadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_upload_bytes_per_sec));
    setDownloadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_download_bytes_per_sec));
  }, [snapshot.settings.max_upload_bytes_per_sec, snapshot.settings.max_download_bytes_per_sec]);

  useEffect(() => {
    setRelayUrlInput(snapshot.settings.relay_server_url ?? "");
  }, [snapshot.settings.relay_server_url]);

  useEffect(() => {
    setLsPinInput(snapshot.settings.localsend_pin ?? "");
    if (snapshot.settings.localsend_pin) {
      setRequireIncomingLsPin(true);
    }
  }, [snapshot.settings.localsend_pin]);

  const saveRules = snapshot.settings.save_rules;
  const q = p.searchQuery.trim().toLowerCase();
  const locStrings = snapshot.localized_bundle?.strings ?? {};
  const relayDirty = relayUrlInput.trim() !== (snapshot.settings.relay_server_url ?? "").trim();
  const nearbyById = new Map(
    snapshot.nearby_devices.map((d) => [d.profile.device_id, d]),
  );

  const filteredPeers = (snapshot.trusted_devices ?? []).filter((rec) => {
    if (!q) return true;
    return (
      rec.profile.display_name.toLowerCase().includes(q) ||
      rec.profile.platform.toLowerCase().includes(q) ||
      rec.trust_level.toLowerCase().includes(q) ||
      rec.profile.device_id.toLowerCase().includes(q)
    );
  });

  const pendingUpBytes = mbpsInputToBytesPerSec(uploadLimitMbps);
  const pendingDownBytes = mbpsInputToBytesPerSec(downloadLimitMbps);
  const limitsDirty =
    pendingUpBytes !== (snapshot.settings.max_upload_bytes_per_sec ?? 0) ||
    pendingDownBytes !== (snapshot.settings.max_download_bytes_per_sec ?? 0);

  const fieldStyle: React.CSSProperties = {
    minHeight: 40,
    borderRadius: UI.radiusControl,
    border: `1px solid ${theme.outline}`,
    background: theme.bgCard,
    color: theme.textPrimary,
    padding: "0 14px",
    fontSize: 13.5,
    fontWeight: 400,
    minWidth: 0,
  };
  const rowTitle: React.CSSProperties = { fontSize: 13.5, fontWeight: 500, color: theme.textPrimary };
  const rowHint: React.CSSProperties = { fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 2 };

  /** A set of choices where exactly one is on: joined buttons, the chosen one filled. */
  const segmented = <T extends string>(
    options: readonly (readonly [T, string])[],
    current: T,
    onPick: (value: T) => void,
  ) => (
    <div
      className="ns-segmented"
      style={
        {
          "--ns-seg-n": options.length,
          "--ns-seg-i": Math.max(0, options.findIndex(([value]) => value === current)),
        } as React.CSSProperties
      }
    >
      <span className="ns-segmented-thumb" aria-hidden="true" />
      {options.map(([value, label]) => {
        const active = current === value;
        return (
          <button key={value} aria-pressed={active} onClick={() => onPick(value)}>
            {active && <LucideCheck size={13} />}
            {label}
          </button>
        );
      })}
    </div>
  );

  const group = (title: React.ReactNode, children: React.ReactNode) => (
    <section style={{ display: "grid", gap: 10, minWidth: 0 }}>
      <h2 className="ns-section-label" style={{ margin: "0 0 0 16px" }}>
        {title}
      </h2>
      <div className="ns-list">{children}</div>
    </section>
  );

  const actionRow = (
    icon: React.ReactNode,
    accent: string,
    title: string,
    hint: React.ReactNode,
    onClick: () => void,
  ) => (
    <button
      className="ns-row ns-row-hover"
      onClick={onClick}
      style={{ width: "100%", cursor: "pointer", textAlign: "start", color: theme.textPrimary, font: "inherit" }}
    >
      <span
        aria-hidden="true"
        style={{
          width: 40,
          height: 40,
          borderRadius: "50%",
          background: mixHex(theme.bgCard, accent, theme.isDark ? 0.22 : 0.13),
          color: accent,
          display: "grid",
          placeItems: "center",
          flexShrink: 0,
        }}
      >
        {icon}
      </span>
      <span style={{ flex: 1, minWidth: 0 }}>
        <span style={{ display: "block", ...rowTitle }}>{title}</span>
        <span style={{ display: "block", ...rowHint }}>{hint}</span>
      </span>
      <LucideChevronRight size={18} color={theme.textMuted} />
    </button>
  );

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 28 }}>
      <div className="ns-grid-settings">
        <div style={{ display: "flex", flexDirection: "column", gap: 28, minWidth: 0 }}>
          {group(
            locStrings["settings.theme"] ?? "Appearance",
            <>
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={rowTitle}>Mode</div>
                {segmented(modes, snapshot.settings.theme, (t) =>
                  void p.onDispatch({ command: "set_theme_preference", theme: t }),
                )}
              </div>
              <div className="ns-row" style={{ flexDirection: "column", alignItems: "stretch", gap: 12 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
                  <div style={rowTitle}>Theme</div>
                  <span style={microLabel(theme.textMuted)}>
                    {UI_SKINS.find((skin) => skin.id === activeSkin)?.label}
                  </span>
                </div>
                <div className="ns-skins" role="group" aria-label="Theme">
                  {UI_SKINS.map((skin) => {
                    const surface = theme.isDark ? skin.dark : skin.light;
                    const active = skin.id === activeSkin;
                    return (
                      <button
                        key={skin.id}
                        type="button"
                        className={active ? "ns-skin is-on" : "ns-skin"}
                        aria-pressed={active}
                        aria-label={`${skin.label} theme`}
                        onClick={() => void p.onDispatch({ command: "set_appearance", skin: skin.id })}
                      >
                        <i style={{ background: surface.canvas }} aria-hidden="true">
                          <b style={{ background: surface.card }} />
                          <u style={{ background: theme.accentSolid }} />
                        </i>
                        <span>{skin.label}</span>
                      </button>
                    );
                  })}
                </div>
              </div>
              <div className="ns-row" style={{ flexDirection: "column", alignItems: "stretch", gap: 12 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
                  <div style={rowTitle}>Accent</div>
                  <span style={microLabel(theme.textMuted)}>
                    {UI_ACCENTS.find((accent) => accent.id === activeAccent)?.label}
                  </span>
                </div>
                <div className="ns-accents" role="group" aria-label="Accent">
                  {UI_ACCENTS.map((accent) => {
                    const active = accent.id === activeAccent;
                    return (
                      <button
                        key={accent.id}
                        type="button"
                        className={active ? "ns-accent-dot is-on" : "ns-accent-dot"}
                        aria-pressed={active}
                        aria-label={`${accent.label} accent`}
                        title={accent.label}
                        style={
                          {
                            "--ns-dot": theme.isDark ? accent.dark : accent.light,
                            color: theme.onAccent,
                          } as React.CSSProperties
                        }
                        onClick={() => void p.onDispatch({ command: "set_appearance", accent: accent.id })}
                      >
                        <LucideCheck size={16} />
                      </button>
                    );
                  })}
                </div>
              </div>
              <SwitchToggle
                theme={theme}
                checked={p.reduceMotion}
                onChange={p.onSetReduceMotion}
                label="Reduce motion"
                hint="Turn off interface animations"
              />
            </>,
          )}

          {group(
            "Downloads folder",
            <>
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0, flex: "1 1 200px" }}>
                  <LucideFolderOpen size={19} color={theme.textMuted} />
                  <span style={{ ...rowTitle, wordBreak: "break-all" }}>{saveRules.default_download_dir}</span>
                </div>
                <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={p.onPickDownloadFolder}>
                  Change Folder
                </button>
              </div>
              <SwitchToggle
                theme={theme}
                label="Route images into Pictures subfolder"
                checked={saveRules.route_images_to_pictures}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_images_to_pictures: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Route videos into Videos subfolder"
                checked={saveRules.route_videos_to_videos}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_videos_to_videos: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Route documents into Documents subfolder"
                checked={saveRules.route_documents_to_documents}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_documents_to_documents: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Route audio into Music subfolder"
                checked={saveRules.route_audio_to_music}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_audio_to_music: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Create subfolder per sender"
                checked={saveRules.create_per_sender_subfolder}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, create_per_sender_subfolder: checked })}
              />
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={rowTitle}>Duplicate-file conflict policy</div>
                {segmented(
                  [
                    ["Rename", "Rename (copy)"],
                    ["Overwrite", "Overwrite"],
                    ["SkipIdentical", "Skip identical"],
                  ] as const,
                  (snapshot.settings.conflict_resolution_policy ?? "Rename") as "Rename" | "Overwrite" | "SkipIdentical",
                  (policy) => void p.onDispatch({ command: "set_conflict_resolution_policy", policy }),
                )}
              </div>
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ minWidth: 0, flex: "1 1 200px" }}>
                  <div style={rowTitle}>Clean Incomplete / Temp Files</div>
                  <div style={rowHint}>
                    Remove what interrupted transfers left behind
                    {p.storageReport?.part_files_bytes
                      ? ` (${formatBytes(p.storageReport.part_files_bytes)} detected)`
                      : ""}
                  </div>
                </div>
                <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => void p.onCleanTempFiles()}>
                  Clean
                </button>
              </div>
            </>,
          )}
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 28, minWidth: 0 }}>
          {group(
            `Paired & blocked devices (${filteredPeers.length})`,
            filteredPeers.length === 0 ? (
              <div className="ns-row" style={{ ...rowHint, marginTop: 0, lineHeight: 1.55 }}>
                {q
                  ? `No saved peer trust records matching "${p.searchQuery}".`
                  : "No saved peer trust records yet. Pair or block a peer to manage trust here."}
              </div>
            ) : (
              filteredPeers.map((rec) => {
                const id = rec.profile.device_id;
                const isBlocked = rec.trust_level === "Blocked";
                const isMyDevice = rec.trust_level === "MyDevice";
                const isTrusted = rec.trust_level === "Trusted";
                const liveStatus = resolveLivePeerStatus(nearbyById.get(id));
                return (
                  <div
                    key={id}
                    className="ns-row"
                    style={{
                      padding: "12px 8px 12px 16px",
                      justifyContent: "space-between",
                      flexWrap: "wrap",
                      rowGap: 6,
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0, flex: "1 1 100%" }}>
                      <DeviceAvatar platform={rec.profile.platform} seed={rec.profile.display_name} theme={theme} size={40} />
                      <div style={{ minWidth: 0 }}>
                        <div
                          style={{
                            ...rowTitle,
                            fontWeight: 500,
                            ...clampLines(2),
                          }}
                        >
                          {rec.profile.display_name} ({rec.trust_level})
                        </div>
                        <div style={rowHint}>
                          {platformLabel(rec.profile.platform)}
                          {!isBlocked ? ` • ${liveStatus.statusLabel}` : ""}
                          {p.showAdvanced ? ` • ${id.slice(0, 12)}…` : ""}
                        </div>
                      </div>
                    </div>
                    <div style={{ display: "flex", gap: 2, flexWrap: "wrap", paddingInlineStart: 38 }}>
                      {isBlocked ? (
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
                          onClick={() =>
                            void p.onDispatch({ command: "set_peer_trust", device_id: id, trust_level: "Unknown" })
                          }
                        >
                          Unblock
                        </button>
                      ) : confirmBlockPeerId === id ? (
                        <>
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "danger")}
                            onClick={() => {
                              setConfirmBlockPeerId(null);
                              void p.onDispatch({ command: "set_peer_trust", device_id: id, trust_level: "Blocked" });
                            }}
                          >
                            Confirm Block
                          </button>
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() => setConfirmBlockPeerId(null)}
                          >
                            Cancel
                          </button>
                        </>
                      ) : (
                        <>
                          {!isMyDevice && (
                            <button
                              className="ns-pressable"
                              style={btnStyle(theme, "text")}
                              onClick={() =>
                                void p.onDispatch({
                                  command: "set_peer_trust",
                                  device_id: id,
                                  trust_level: "MyDevice",
                                })
                              }
                            >
                              Mark as My Device
                            </button>
                          )}
                          {isMyDevice && (
                            <button
                              className="ns-pressable"
                              style={btnStyle(theme, "text")}
                              onClick={() =>
                                void p.onDispatch({
                                  command: "set_peer_trust",
                                  device_id: id,
                                  trust_level: "Trusted",
                                })
                              }
                            >
                              Trusted
                            </button>
                          )}
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "text")}
                            onClick={() =>
                              void p.onDispatch({
                                command: "set_peer_trust",
                                device_id: id,
                                trust_level: isTrusted || isMyDevice ? "Unknown" : "Trusted",
                              })
                            }
                          >
                            {isTrusted || isMyDevice ? "Untrust" : "Trust"}
                          </button>
                          {(isTrusted || isMyDevice) && !liveStatus.isOnline && (
                            <button
                              className="ns-pressable"
                              style={btnStyle(theme, "soft")}
                              onClick={() => void p.onQueueForOfflinePeer?.(id)}
                            >
                              Queue Staged for When Online
                            </button>
                          )}
                          <button
                            className="ns-pressable"
                            style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                            onClick={() => setConfirmBlockPeerId(id)}
                          >
                            Block
                          </button>
                        </>
                      )}
                    </div>
                  </div>
                );
              })
            ),
          )}

          {group(
            "More",
            <SwitchToggle
              theme={theme}
              checked={p.showAdvanced}
              onChange={p.onSetShowAdvanced}
              label="Show advanced options"
              hint="Network tools, speed limits, clipboard sync, compatibility with other apps, relay, sending to several devices and folder sync"
            />,
          )}
        </div>
      </div>

      {p.showAdvanced && (
        <div className="ns-reveal ns-grid-settings">
          <div style={{ display: "flex", flexDirection: "column", gap: 28, minWidth: 0 }}>
            {group(
              "Advanced",
              <>
                {actionRow(
                  <LucideSlidersHorizontal size={18} />,
                  theme.tones.ice.accent,
                  "LAN Share & Ports",
                  `Ports ${snapshot.settings.discovery_port}/${snapshot.settings.transfer_port} • Firewall helper`,
                  () => p.onOpenModal({ type: "lan_config" }),
                )}
                {actionRow(
                  <LucideCompass size={18} />,
                  theme.tones.lavender.accent,
                  "Network Diagnostics",
                  "Check TCP/UDP sockets, firewall rule & LAN health",
                  p.onRunDiagnostics,
                )}
              </>,
            )}

            {group(
              "Speed & bandwidth",
              <>
                <div className="ns-row" style={{ justifyContent: "space-between" }}>
                  <div style={{ minWidth: 0 }}>
                    <div style={rowTitle}>End-to-End Encryption (ChaCha20-Poly1305)</div>
                    <div style={rowHint}>
                      All LAN transfers and shared rooms are authenticated and encrypted automatically
                    </div>
                  </div>
                  <StatusChip theme={theme} tone="ok">
                    Always Active
                  </StatusChip>
                </div>

                {/* Deduplicated Accurate Speed Boost Copy */}
                <SwitchToggle
                  theme={theme}
                  label="Speed Boost"
                  hint="1 MiB pipelined chunks vs 64 KiB conservative mode"
                  checked={snapshot.settings.speed_boost_enabled}
                  onChange={(checked) =>
                    void p.onDispatch({
                      command: "set_transfer_options",
                      speed_boost_enabled: checked,
                      auto_close_when_done: snapshot.settings.auto_close_when_done,
                    })
                  }
                />

                {/* Upload & Download Bandwidth Rate Limits */}
                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    void p.onUpdateBandwidthLimits(pendingUpBytes, pendingDownBytes);
                  }}
                  style={{ padding: "14px 16px", display: "grid", gap: 12 }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline", gap: 8, flexWrap: "wrap" }}>
                    <div style={rowTitle}>Bandwidth Limits (QoS)</div>
                    <span style={{ ...rowHint, marginTop: 0 }}>Leave blank or 0 for Unlimited</span>
                  </div>
                  <div className="ns-split-2col">
                    <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                      <span>Max Upload (MB/s)</span>
                      <input
                        type="number"
                        min="0"
                        step="0.5"
                        className="ns-input"
                        aria-label="Max Upload MB/s"
                        placeholder="Unlimited"
                        value={uploadLimitMbps}
                        onChange={(e) => setUploadLimitMbps(e.target.value)}
                        style={fieldStyle}
                      />
                    </label>
                    <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                      <span>Max Download (MB/s)</span>
                      <input
                        type="number"
                        min="0"
                        step="0.5"
                        className="ns-input"
                        aria-label="Max Download MB/s"
                        placeholder="Unlimited"
                        value={downloadLimitMbps}
                        onChange={(e) => setDownloadLimitMbps(e.target.value)}
                        style={fieldStyle}
                      />
                    </label>
                  </div>
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => {
                        setUploadLimitMbps("");
                        setDownloadLimitMbps("");
                        void p.onUpdateBandwidthLimits(0, 0);
                      }}
                    >
                      Reset Unlimited
                    </button>
                    <button
                      type="submit"
                      className="ns-pressable"
                      style={btnStyle(theme, limitsDirty ? "primary" : "soft")}
                    >
                      {limitsDirty ? "Apply Limits *" : "Limits Saved ✓"}
                    </button>
                  </div>
                </form>
              </>,
            )}

            {group(
              "Identity",
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ minWidth: 0 }}>
                  <div style={rowTitle}>Device Cryptographic Keypair</div>
                  <div style={{ ...rowHint, fontFamily: "var(--ns-mono)" }}>
                    ID: {snapshot.local_profile.device_id.slice(0, 14)}…
                  </div>
                </div>
                <div style={{ display: "flex", gap: 4 }}>
                  {confirmRegenId ? (
                    <>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "danger")}
                        onClick={() => {
                          setConfirmRegenId(false);
                          void p.onDispatch({ command: "regenerate_identity" });
                        }}
                      >
                        Confirm Regenerate
                      </button>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "text")}
                        onClick={() => setConfirmRegenId(false)}
                      >
                        Cancel
                      </button>
                    </>
                  ) : (
                    <button
                      className="ns-pressable"
                      style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                      onClick={() => setConfirmRegenId(true)}
                    >
                      Regenerate Identity
                    </button>
                  )}
                </div>
              </div>,
            )}
          </div>

          <div style={{ display: "flex", flexDirection: "column", gap: 28, minWidth: 0 }}>
            {/* Clipboard Sync, LocalSend v2 & Cross-Network Relay */}
            {group(
              "Clipboard, compatibility & relay",
              <>
                <SwitchToggle
                  theme={theme}
                  label="Real-Time Clipboard Sync (My Devices Only)"
                  hint="Opt-in E2EE text clipboard sync strictly between your own MyDevice peers (BLAKE3 deduplicated)"
                  checked={Boolean(snapshot.settings.enable_clipboard_sync)}
                  onChange={(checked) =>
                    void p.onDispatch({
                      command: "set_clipboard_sync_enabled",
                      enabled: checked,
                    })
                  }
                />

                <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                  <span style={{ ...rowHint, marginTop: 0, flex: "1 1 200px" }}>
                    Send current copied text immediately to all online MyDevice peers:
                  </span>
                  <button
                    type="button"
                    className="ns-pressable"
                    style={btnStyle(theme, "soft")}
                    onClick={() => void p.onPushClipboardNow?.()}
                  >
                    Push Clipboard Now
                  </button>
                </div>

                <SwitchToggle
                  theme={theme}
                  label="LocalSend v2 Compatibility (:53317)"
                  hint="Discover and transfer files with LocalSend v2 devices on port 53317"
                  checked={Boolean(snapshot.settings.enable_localsend_compat)}
                  onChange={(checked) =>
                    void p.onDispatch({
                      command: "set_localsend_compat",
                      enabled: checked,
                      pin: requireIncomingLsPin ? lsPinInput.trim() || null : null,
                    })
                  }
                />

                {snapshot.settings.enable_localsend_compat && (
                  <SwitchToggle
                    theme={theme}
                    label="Require PIN for incoming LocalSend transfers"
                    hint="Outbound transfers prompt dynamically when a LocalSend receiver asks for a PIN"
                    checked={requireIncomingLsPin || Boolean(snapshot.settings.localsend_pin)}
                    onChange={(checked) => {
                      setRequireIncomingLsPin(checked);
                      if (!checked) {
                        setLsPinInput("");
                        void p.onDispatch({
                          command: "set_localsend_compat",
                          enabled: true,
                          pin: null,
                        });
                      }
                    }}
                  />
                )}
                {snapshot.settings.enable_localsend_compat &&
                  (requireIncomingLsPin || Boolean(snapshot.settings.localsend_pin)) && (
                    <div className="ns-row" style={{ flexWrap: "wrap", gap: 8 }}>
                      <input
                        type={showLsPin ? "text" : "password"}
                        className="ns-input"
                        aria-label="Incoming LocalSend PIN"
                        placeholder="Enter PIN for incoming transfers"
                        value={lsPinInput}
                        onChange={(e) => setLsPinInput(e.target.value.slice(0, 32))}
                        style={{ ...fieldStyle, flex: "1 1 140px" }}
                      />
                      <button
                        type="button"
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "text"), minHeight: 40 }}
                        onClick={() => setShowLsPin((v) => !v)}
                      >
                        {showLsPin ? "Hide" : "Show"}
                      </button>
                      <button
                        type="button"
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "soft", !lsPinInput.trim()), minHeight: 40 }}
                        disabled={!lsPinInput.trim()}
                        onClick={() =>
                          void p.onDispatch({
                            command: "set_localsend_compat",
                            enabled: true,
                            pin: lsPinInput.trim() || null,
                          })
                        }
                      >
                        Save PIN
                      </button>
                    </div>
                  )}

                <SwitchToggle
                  theme={theme}
                  label="PairDrop Compatibility (WebRTC + Signaling)"
                  hint={
                    snapshot.pairdrop_status?.connected
                      ? `Connected to ${snapshot.pairdrop_status.server_url}${
                          snapshot.pairdrop_status.display_name
                            ? ` as ${snapshot.pairdrop_status.display_name}`
                            : ""
                        }${
                          snapshot.pairdrop_status.public_room_id
                            ? ` • Room: ${snapshot.pairdrop_status.public_room_id}`
                            : ""
                        }`
                      : "Exchange files & text with PairDrop web and mobile users"
                  }
                  checked={Boolean(snapshot.settings.enable_pairdrop_compat)}
                  onChange={(checked) => {
                    void p.onDispatch({
                      command: "set_pairdrop_compat",
                      enabled: checked,
                      server_url: snapshot.settings.pairdrop_server_url ?? "https://pairdrop.net",
                    });
                    if (checked) {
                      p.onOpenModal({ type: "pairdrop_settings" });
                    }
                  }}
                />
                {snapshot.settings.enable_pairdrop_compat && (
                  <div className="ns-row" style={{ justifyContent: "flex-end", minHeight: 48 }}>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => p.onOpenModal({ type: "pairdrop_settings" })}
                    >
                      PairDrop Settings
                    </button>
                  </div>
                )}

                <SwitchToggle
                  theme={theme}
                  label="Enable E2EE Internet Relay (Opt-In)"
                  hint="Reach your paired devices through an encrypted relay when they are not on this network"
                  checked={Boolean(snapshot.settings.enable_internet_relay_opt_in)}
                  onChange={(checked) =>
                    void p.onUpdateRelayConfig?.(checked, relayUrlInput)
                  }
                />

                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    void p.onUpdateRelayConfig?.(
                      Boolean(snapshot.settings.enable_internet_relay_opt_in),
                      relayUrlInput,
                    );
                  }}
                  style={{ padding: "14px 16px", display: "grid", gap: 12 }}
                >
                  <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                    <span>Relay Server Endpoint (e.g. 127.0.0.1:53325 or custom self-hosted relay)</span>
                    <input
                      className="ns-input"
                      aria-label="Relay server URL"
                      placeholder="127.0.0.1:53325"
                      value={relayUrlInput}
                      onChange={(e) => setRelayUrlInput(e.target.value)}
                      style={{ ...fieldStyle, borderColor: relayDirty ? theme.accentSolid : theme.outline }}
                    />
                  </label>
                  <div style={{ display: "flex", justifyContent: "flex-end" }}>
                    <button
                      type="submit"
                      className="ns-pressable"
                      style={btnStyle(theme, relayDirty ? "primary" : "soft")}
                    >
                      {relayDirty ? "Save Relay Endpoint *" : "Relay Saved ✓"}
                    </button>
                  </div>
                </form>
              </>,
            )}
          </div>
        </div>
      )}

      {/* About NexSend */}
      <div
        style={{
          display: "flex",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 14,
          flexWrap: "wrap",
          padding: "4px 16px",
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: 14 }}>
          <NexSendLogoMark size={44} />
          <div>
            <div style={{ fontSize: 16, fontWeight: 600, letterSpacing: -0.3 }}>NexSend</div>
            <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 2 }}>
              Version 0.1.0 • Encrypted Cross-Platform LAN & Web Share
            </div>
          </div>
        </div>
        <div style={{ fontSize: 12, color: theme.textMuted, fontWeight: 500 }}>
          ChaCha20-Poly1305 • Ed25519 Identity • Local Discovery
        </div>
      </div>
    </div>
  );
}
