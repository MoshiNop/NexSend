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
  LucideZap,
} from "./LucideIcons";
import {
  BrowseSortMode,
  HistoryFilterMode,
  SUPPORTED_UI_LOCALES,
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
  CircularTransferRing,
  NexSendLogoMark,
  SegmentedCodeStrip,
  SoftHeroArtwork,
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

function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.bgCard,
    border: `1px solid ${theme.borderSubtle}`,
    borderRadius: UI.radiusCard,
    padding: 16,
    color: theme.textPrimary,
    boxShadow: theme.shadowCard,
  };
}

function btnStyle(
  theme: DesktopTheme,
  tone: "primary" | "neutral" | "danger" | "soft" = "neutral",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: { bg: theme.accentSolid, fg: theme.onAccent, border: theme.accentSolid },
    neutral: { bg: theme.bgCard, fg: theme.textPrimary, border: theme.borderSubtle },
    danger: { bg: theme.dangerBg, fg: theme.dangerText, border: "transparent" },
    soft: { bg: theme.brandBlueSoft, fg: theme.accentText, border: "transparent" },
  }[tone];
  return {
    border: `1px solid ${map.border}`,
    borderRadius: UI.radiusButton,
    minHeight: UI.controlHeight,
    padding: "0 14px",
    fontSize: 12.5,
    fontWeight: tone === "primary" ? 600 : 500,
    lineHeight: 1.2,
    background: map.bg,
    color: map.fg,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.5 : 1,
    whiteSpace: "nowrap",
    display: "inline-flex",
    alignItems: "center",
    justifyContent: "center",
    gap: 6,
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
    background: tone === "neutral" ? "transparent" : btnStyle(theme, tone).background,
  };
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
      style={{
        display: "flex",
        justifyContent: "space-between",
        alignItems: "center",
        gap: 12,
        padding: "10px 12px",
        borderRadius: UI.radiusPanel,
        background: theme.bgCardAlt,
        border: `1px solid ${theme.borderSubtle}`,
        cursor: "pointer",
      }}
    >
      <div style={{ minWidth: 0 }}>
        <div style={{ fontSize: 13, fontWeight: 500, color: theme.textPrimary }}>{label}</div>
        {hint && <div style={{ fontSize: 11.5, color: theme.textMuted, marginTop: 2 }}>{hint}</div>}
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
            width: 36,
            height: 20,
            margin: 0,
            cursor: "pointer",
          }}
        />
        <div
          className="ns-switch-track"
          style={{
            width: 36,
            height: 20,
            borderRadius: UI.radiusButton,
            background: checked ? theme.accentSolid : theme.isDark ? "#4B4959" : "#BDBACB",
            border: "none",
            transition: "background-color 200ms cubic-bezier(0.2, 0, 0, 1)",
            padding: 2,
            boxSizing: "border-box",
            display: "flex",
            alignItems: "center",
          }}
        >
          <div
            className="ns-switch-thumb"
            style={{
              width: 16,
              height: 16,
              borderRadius: "50%",
              background: "#FFFFFF",
              boxShadow: "0 1px 2px rgba(27, 26, 34, 0.3)",
              transform: checked ? "translateX(16px)" : "translateX(0)",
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

function platformShortGlyph(platform: string): string {
  switch (platform) {
    case "Android":
    case "Ios":
      return "📱";
    case "MacOs":
    case "Linux":
    case "Windows":
      return "💻";
    default:
      return "🌐";
  }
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

  const rowActionStyle: React.CSSProperties = {
    ...btnStyle(theme, "neutral"),
    minHeight: 26,
    padding: "0 9px",
    fontSize: 12,
  };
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

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      {/* Send panel: the primary action and the settings that govern it */}
      <section className="ns-glass-hero ns-hero-layout">
        <div style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
          <div>
            <h1 style={{ margin: 0, fontSize: 17, fontWeight: 600, letterSpacing: -0.2, lineHeight: 1.3 }}>
              {stagedCount > 0
                ? `${stagedCount} item${stagedCount === 1 ? "" : "s"} ready to send`
                : "Send files"}
            </h1>
            <p style={{ margin: "3px 0 0", fontSize: 12.5, color: theme.textMuted, maxWidth: 520 }}>
              {stagedCount > 0
                ? `${formatBytes(stagedBytes)} staged. Choose a device below, or review the queue first.`
                : "Drop files or folders anywhere in this window, or choose them here. Transfers are encrypted end to end."}
            </p>
          </div>
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              onClick={() => void handlePrimaryHeroAction()}
              style={{ ...btnStyle(theme, "primary"), minHeight: 34, padding: "0 14px", fontSize: 13 }}
            >
              {isWebLinkMode
                ? snapshot.staged_send_items.length > 0
                  ? `Publish (${snapshot.staged_send_items.length}) to Web Link`
                  : "Share Files via Web Link"
                : isMultiMode && p.selectedMultiPeerIds.length > 0
                ? `Send to ${p.selectedMultiPeerIds.length} Selected Device(s)`
                : snapshot.staged_send_items.length > 0
                ? `Review & Send (${snapshot.staged_send_items.length})`
                : "Select Files to Send"}
            </button>
            <button
              className="ns-pressable"
              onClick={() => p.onPickAndStage(true, !isWebLinkMode, isWebLinkMode)}
              style={{ ...btnStyle(theme, "neutral"), minHeight: 34 }}
            >
              <LucideFolderPlus size={15} />
              <span>Add Folder</span>
            </button>
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "neutral"), minHeight: 34 }}
              onClick={() => p.onOpenModal({ type: "send_text", preselectedDeviceId: selectedPeer?.profile.device_id })}
            >
              Send Text / Link
            </button>
          </div>
        </div>

        <dl
          style={{
            margin: 0,
            display: "grid",
            gridTemplateColumns: "auto minmax(0, 1fr)",
            columnGap: 14,
            rowGap: 6,
            alignItems: "center",
            paddingInlineStart: 20,
            borderInlineStart: `1px solid ${theme.borderSubtle}`,
            minWidth: 250,
          }}
        >
          {[
            {
              label: "Receiving",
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
            .filter((row) => row.label !== "Send Mode" || p.showAdvanced || sendMode !== "SingleRecipient")
            .map((row) => (
            <React.Fragment key={row.label}>
              <dt style={{ fontSize: 12, color: theme.textMuted, whiteSpace: "nowrap" }}>{row.label}</dt>
              <dd style={{ margin: 0, minWidth: 0 }}>
                <button
                  className="ns-pressable"
                  title={row.hint}
                  aria-label={`${row.label}: ${row.value}`}
                  onClick={row.onClick}
                  style={{
                    ...btnStyle(theme, row.emphasis ? "soft" : "neutral"),
                    minHeight: 26,
                    padding: "0 9px",
                    fontSize: 12,
                    width: "100%",
                    justifyContent: "space-between",
                  }}
                >
                  <span style={{ overflow: "hidden", textOverflow: "ellipsis" }}>{row.value}</span>
                  <LucideChevronRight size={13} color={row.emphasis ? theme.accentText : theme.textMuted} />
                </button>
              </dd>
            </React.Fragment>
          ))}
        </dl>
      </section>

      {/* Ways to connect */}
      <div className="ns-method-grid">
        {[
          {
            id: "folder",
            icon: <LucideFolderPlus size={17} />,
            title: "Send Folder",
            subtitle: "Stage an entire folder cleanly",
            tone: theme.tones.blue,
            active: snapshot.staged_send_items.length > 0,
            onClick: () => void p.onPickAndStage(true),
          },
          {
            id: "code",
            icon: <LucideHash size={17} />,
            title: "Manual / Code",
            subtitle: "Pair via IP:Port or short code",
            tone: theme.tones.lavender,
            active: false,
            onClick: () => p.onOpenModal({ type: "manual_connect" }),
          },
          {
            id: "qr",
            icon: <LucideQrCode size={17} />,
            title: "Scan / Show QR",
            subtitle: `Access code ${snapshot.browser_share.short_access_code}`,
            tone: theme.tones.ice,
            active: false,
            onClick: () => p.onOpenModal({ type: "qr_connect" }),
          },
          {
            id: "web",
            icon: <LucideGlobe size={17} />,
            title: "Web Link",
            subtitle: `${snapshot.browser_share.status} · Open Web Share`,
            tone: theme.tones.peach,
            active: snapshot.browser_share.status === "Running",
            onClick: () => p.onNavigateTab("connect"),
          },
        ].map((tile) => (
          <button
            key={tile.id}
            className="ns-bento-tile ns-pressable"
            onClick={tile.onClick}
            style={{
              background: tile.tone.bg,
              border: `1px solid ${tile.tone.edge}`,
              padding: "11px 12px",
              textAlign: "start",
              cursor: "pointer",
              display: "flex",
              alignItems: "center",
              gap: 11,
              color: theme.textPrimary,
              minWidth: 0,
            }}
          >
            <span
              aria-hidden="true"
              style={{
                width: 34,
                height: 34,
                borderRadius: UI.radiusPanel,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                color: tile.tone.accent,
                display: "grid",
                placeItems: "center",
                flexShrink: 0,
              }}
            >
              {tile.icon}
            </span>
            <span style={{ minWidth: 0, flex: 1 }}>
              <span style={{ display: "flex", alignItems: "center", gap: 6 }}>
                <span style={{ fontSize: 13, fontWeight: 600, whiteSpace: "nowrap", overflow: "hidden", textOverflow: "ellipsis" }}>
                  {tile.title}
                </span>
                {tile.active && (
                  <span
                    title="Active"
                    aria-label="Active"
                    style={{ width: 7, height: 7, borderRadius: "50%", background: theme.accentText, flexShrink: 0 }}
                  />
                )}
              </span>
              <span
                style={{
                  display: "block",
                  fontSize: 11.5,
                  color: theme.textMuted,
                  whiteSpace: "nowrap",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                }}
              >
                {tile.subtitle}
              </span>
            </span>
          </button>
        ))}
      </div>

      {/* Main Two-Column Home Workspace */}
      <div className="ns-grid-home">
        {/* Left: Live Radar & Nearby Devices */}
        <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 14, fontWeight: 600 }}>Nearby devices</div>
              <div style={{ fontSize: 12, color: theme.textMuted }}>
                {peers.length === 0
                  ? "No devices found yet. Scan the network or add one manually."
                  : `${peers.length} device${peers.length === 1 ? "" : "s"} on ${snapshot.local_ips[0] ?? "LAN"}`}
              </div>
            </div>
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onScanNetwork}>
              <LucideRotateCw size={14} />
              <span>Scan Now</span>
            </button>
          </div>

          {isMultiMode && peers.length > 0 && (
            <div
              className="ns-batch-bar"
              style={{
                background: theme.brandBlueSoft,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div style={{ fontSize: 12.5, fontWeight: 600, color: theme.accentText }}>
                Multiple Devices Mode: {p.selectedMultiPeerIds.length} peer(s) selected
              </div>
              <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
                <button
                  type="button"
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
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
            <div
              className="ns-batch-bar"
              style={{
                background: theme.brandBlueSoft,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div style={{ fontSize: 12.5, fontWeight: 600, color: theme.accentText }}>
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
            {/* Non-Overlapping Orbital Radar */}
            <div
              className="ns-radar-canvas"
              style={{
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div
                style={{
                  position: "absolute",
                  width: 226,
                  height: 226,
                  borderRadius: "50%",
                  border: `1px solid ${theme.accentText}`,
                  animation: "nsRadarPulse 3.2s cubic-bezier(0.2, 0.7, 0.4, 1) infinite",
                  pointerEvents: "none",
                }}
              />
              {[216, 154, 92].map((d) => (
                <div
                  key={d}
                  style={{
                    position: "absolute",
                    width: d,
                    height: d,
                    borderRadius: "50%",
                    border: `1px solid ${theme.borderSubtle}`,
                    pointerEvents: "none",
                  }}
                />
              ))}
              <div
                style={{
                  width: 44,
                  height: 44,
                  borderRadius: "50%",
                  background: theme.accentSolid,
                  color: theme.onAccent,
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 600,
                  fontSize: 10.5,
                  letterSpacing: 0.3,
                  zIndex: 2,
                }}
              >
                YOU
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
                    className="ns-pressable"
                    onClick={() => {
                      if (isMultiMode && !isBlocked) {
                        p.onToggleMultiPeerId(peer.profile.device_id);
                      } else {
                        p.setSelectedPeerId(peer.profile.device_id);
                      }
                    }}
                    title={`${peer.profile.display_name} (${peer.endpoints[0]?.address ?? peer.profile.platform})`}
                    style={{
                      position: "absolute",
                      transform: `translate(${pos.x}px, ${pos.y}px)`,
                      border: `1px solid ${isSelected ? theme.accentText : theme.borderSubtle}`,
                      background: theme.glassFrost,
                      color: theme.textPrimary,
                      borderRadius: UI.radiusChip,
                      padding: "3px 8px",
                      fontSize: 10.5,
                      fontWeight: 600,
                      cursor: "pointer",
                      zIndex: 3,
                      maxWidth: 74,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                      boxShadow: theme.shadowCard,
                    }}
                  >
                    {platformShortGlyph(peer.profile.platform)} {peer.profile.display_name}
                  </button>
                );
              })}
              {peers.length > 8 && (
                <div
                  style={{
                    position: "absolute",
                    bottom: 8,
                    insetInlineEnd: 10,
                    fontSize: 10.5,
                    fontWeight: 600,
                    padding: "2px 8px",
                    borderRadius: UI.radiusChip,
                    background: theme.glassFrost,
                    border: `1px solid ${theme.borderSubtle}`,
                    color: theme.accentText,
                    zIndex: 4,
                  }}
                >
                  +{peers.length - 8} more
                </div>
              )}
            </div>

            {/* Discovered Peers List */}
            <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 268, overflowY: "auto" }}>
              {peers.length === 0 ? (
                <div
                  style={{
                    padding: 18,
                    borderRadius: UI.radiusPanel,
                    background: theme.bgCardAlt,
                    color: theme.textMuted,
                    fontSize: 12.5,
                    lineHeight: 1.5,
                  }}
                >
                  Waiting for mDNS / UDP discovery beacons. Ensure both devices share the same Wi-Fi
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
                        background: isSelected ? theme.brandBlueSoft : theme.bgCard,
                        border: `1px solid ${isSelected ? theme.accentText : theme.borderSubtle}`,
                        display: "grid",
                        gap: 8,
                      }}
                    >
                      <div style={{ display: "flex", alignItems: "center", gap: 9, minWidth: 0 }}>
                        {isMultiMode && (
                          <input
                            type="checkbox"
                            disabled={isBlocked}
                            checked={isMultiSelected}
                            onChange={() => p.onToggleMultiPeerId(peer.profile.device_id)}
                            aria-label={`Select ${peer.profile.display_name}`}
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
                          }}
                        >
                          <div
                            style={{
                              fontSize: 13,
                              fontWeight: 600,
                              display: "flex",
                              alignItems: "center",
                              gap: 6,
                              minWidth: 0,
                            }}
                          >
                            <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                              {peer.profile.display_name}
                            </span>
                            {peer.protocol_kind && peer.protocol_kind !== "NexSend" && (
                              <span
                                style={{
                                  fontSize: 10.5,
                                  fontWeight: 500,
                                  padding: "0 5px",
                                  borderRadius: 4,
                                  border: `1px solid ${theme.borderSubtle}`,
                                  color: theme.textMuted,
                                  flexShrink: 0,
                                }}
                              >
                                {peer.protocol_kind}
                              </span>
                            )}
                          </div>
                          <div
                            style={{
                              fontSize: 11.5,
                              color: theme.textMuted,
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                            }}
                          >
                            {platformLabel(peer.profile.platform)}
                            {p.showAdvanced ? ` · ${peer.endpoints[0]?.address ?? "no IP"}` : ""} ·{" "}
                            {trustLabel(peer.trust_level)} · {peer.connection_quality_label}
                          </div>
                        </button>
                        <button
                          className="ns-pressable"
                          aria-label={peer.is_favorite ? "Unstar" : "Star"}
                          aria-pressed={peer.is_favorite}
                          title={peer.is_favorite ? "Remove from favorites" : "Add to favorites"}
                          style={{
                            ...btnStyle(theme, "neutral"),
                            width: UI.controlHeight,
                            padding: 0,
                            border: "1px solid transparent",
                            background: "transparent",
                            color: peer.is_favorite ? theme.accentText : theme.textMuted,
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
                          <LucideStar size={15} fill={peer.is_favorite ? "currentColor" : "none"} />
                        </button>
                        <button
                          className="ns-pressable"
                          style={{ ...btnStyle(theme, isSelected ? "primary" : "neutral", isBlocked), flexShrink: 0 }}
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
                        <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
                          {!isBlocked && peer.trust_level !== "MyDevice" && (
                            <button
                              className="ns-pressable"
                              style={rowActionStyle}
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
                            style={{ ...rowActionStyle, color: isTrusted && !isBlocked ? theme.dangerText : theme.textPrimary }}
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
                              style={rowActionStyle}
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
        </div>

        {/* Right: pair code and recent transfers */}
        <div style={{ display: "grid", gridTemplateColumns: "minmax(0, 1fr)", gap: 16, minWidth: 0 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <div>
                <div style={{ fontSize: 14, fontWeight: 600 }}>Instant Pair Code</div>
                <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                  {codeRevealed ? "Share with a nearby NexSend app" : "Hidden by default"}
                </div>
              </div>
              <div style={{ display: "flex", gap: 6 }}>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
                  onClick={() => setCodeRevealed((v) => !v)}
                >
                  {codeRevealed ? "Hide Code" : "Reveal Code"}
                </button>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
                  onClick={() => p.onOpenModal({ type: "qr_connect" })}
                >
                  QR
                </button>
              </div>
            </div>
            {codeRevealed && (
              <div style={{ display: "flex", justifyContent: "center", padding: "6px 0" }}>
                <SegmentedCodeStrip
                  code={snapshot.browser_share.short_access_code}
                  dark={theme.isDark}
                />
              </div>
            )}
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <div style={{ fontSize: 14, fontWeight: 600 }}>Recent Transfers</div>
              <div style={{ display: "flex", gap: 6 }}>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
                  onClick={() => p.onNavigateTab("transfer")}
                >
                  History
                </button>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
                  onClick={p.onOpenDownloads}
                >
                  Open Folder
                </button>
              </div>
            </div>
            {snapshot.history.length === 0 ? (
              <div style={{ fontSize: 12.5, color: theme.textMuted, padding: "6px 0" }}>
                No transfers recorded yet. Sent or received items appear here with status & quick actions.
              </div>
            ) : (
              <div style={{ display: "grid", gridTemplateColumns: "minmax(0, 1fr)", maxHeight: 232, overflowY: "auto" }}>
                {snapshot.history.slice(0, 5).map((h, historyIdx) => {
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
                    <div
                      key={h.transfer_id}
                      style={{
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        gap: 10,
                        padding: "8px 0",
                        borderTop: historyIdx === 0 ? "none" : `1px solid ${theme.borderSubtle}`,
                        minWidth: 0,
                      }}
                    >
                      <div style={{ display: "flex", alignItems: "center", gap: 9, minWidth: 0 }}>
                        <div
                          aria-label={visual.label}
                          title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
                          style={{
                            width: 24,
                            height: 24,
                            borderRadius: UI.radiusChip,
                            background: badgeBg,
                            color: badgeFg,
                            display: "grid",
                            placeItems: "center",
                            fontWeight: 600,
                            fontSize: 13,
                            flexShrink: 0,
                          }}
                        >
                          {visual.icon}
                        </div>
                        <div style={{ minWidth: 0 }}>
                          <div
                            style={{
                              fontSize: 12.5,
                              fontWeight: 600,
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                            }}
                          >
                            {h.file_names.join(", ") || "Transfer"}
                          </div>
                          <div
                            style={{
                              fontSize: 11.5,
                              color: theme.textMuted,
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                            }}
                          >
                            {visual.label} · {h.peer_display_name} · {formatBytes(h.total_bytes)}
                          </div>
                        </div>
                      </div>
                      <span
                        style={{
                          fontSize: 11.5,
                          color: theme.textMuted,
                          flexShrink: 0,
                        }}
                      >
                        {formatDateTime(h.timestamp_unix_ms).slice(11)}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Persistent My & Paired Devices Section */}
      {(() => {
        const pairedDevices = buildPairedDevicesList(snapshot, p.searchQuery);
        return (
          <section className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                flexWrap: "wrap",
              }}
            >
              <div>
                <div style={{ fontSize: 14, fontWeight: 600 }}>
                  My & Paired Devices ({pairedDevices.length})
                </div>
                <div style={{ fontSize: 12, color: theme.textMuted }}>
                  {p.showAdvanced
                    ? "Your own and trusted devices, with live status, folder sync and queuing for devices that are offline"
                    : "Your own and trusted devices. Files queued for one that is offline are sent when it returns."}
                </div>
              </div>
            </div>

            {pairedDevices.length === 0 ? (
              <div
                style={{
                  padding: "14px 16px",
                  borderRadius: UI.radiusPanel,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  fontSize: 12.5,
                  color: theme.textMuted,
                  lineHeight: 1.5,
                }}
              >
                No paired devices yet. Select a nearby device above and choose <b>Mark as My Device</b> or{" "}
                <b>Trust</b> to keep it here.
              </div>
            ) : (
              <div style={{ display: "grid", gap: 8 }}>
                {pairedDevices.map((entry) => {
                  const id = entry.profile.device_id;
                  const isMyDevice = entry.trustLevel === "MyDevice";
                  return (
                    <div
                      key={id}
                      data-peer-drop-id={entry.isOnline ? id : undefined}
                      className="ns-peer-row"
                      style={{
                        background: theme.bgCard,
                        border: `1px solid ${theme.borderSubtle}`,
                        borderRadius: UI.radiusPanel,
                        padding: "11px 14px",
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                        gap: 12,
                        flexWrap: "wrap",
                      }}
                    >
                      <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0, flex: "1 1 220px" }}>
                        <span style={{ fontSize: 20 }} aria-hidden="true">
                          {platformShortGlyph(entry.profile.platform)}
                        </span>
                        <div style={{ minWidth: 0 }}>
                          <div style={{ display: "flex", alignItems: "center", gap: 7, flexWrap: "wrap" }}>
                            <span
                              style={{
                                fontSize: 13.5,
                                fontWeight: 600,
                                overflow: "hidden",
                                textOverflow: "ellipsis",
                                whiteSpace: "nowrap",
                              }}
                            >
                              {entry.profile.display_name} {entry.isFavorite ? "★" : ""}
                            </span>
                            <span
                              style={{
                                fontSize: 10.5,
                                fontWeight: 600,
                                padding: "2px 8px",
                                borderRadius: UI.radiusChip,
                                background: isMyDevice ? theme.brandBlueSoft : theme.bgPill,
                                color: isMyDevice ? theme.accentText : theme.textPrimary,
                              }}
                            >
                              {isMyDevice ? "MyDevice" : "Trusted"}
                            </span>
                            <span
                              style={{
                                fontSize: 10.5,
                                fontWeight: 600,
                                padding: "2px 8px",
                                borderRadius: UI.radiusChip,
                                background: entry.isOnline ? theme.okBg : theme.bgPill,
                                color: entry.isOnline ? theme.okText : theme.textMuted,
                              }}
                            >
                              {entry.statusLabel}
                            </span>
                          </div>
                          <div style={{ fontSize: 11.5, color: theme.textMuted, marginTop: 2 }}>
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
                            style={btnStyle(theme, "neutral")}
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
                            style={btnStyle(theme, "soft")}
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
                          style={btnStyle(theme, "neutral")}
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
                            style={btnStyle(theme, "neutral")}
                            onClick={() => void p.onSyncFolderDelta?.(id)}
                          >
                            Sync Folder (Delta)
                          </button>
                        )}
                        {entry.isOnline ? (
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "primary")}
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
                            style={btnStyle(theme, "primary")}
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
        );
      })()}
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
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div style={{ minWidth: 0 }}>
          <h1 style={{ margin: 0, fontSize: 18, fontWeight: 600, letterSpacing: -0.2 }}>Files</h1>
          <div
            style={{
              fontSize: 12,
              color: theme.textMuted,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
            }}
          >
            {p.snapshot.settings.save_rules.default_download_dir}
          </div>
        </div>
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap", flexShrink: 0 }}>
          {p.selectedCategory !== "All" && (
            <button
              className="ns-pressable"
              style={btnStyle(theme, "soft")}
              onClick={() => p.setSelectedCategory("All")}
            >
              Show All ({p.downloads.length})
            </button>
          )}
          <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onPickDownloadFolder}>
            Change Folder
          </button>
          <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
            Open Folder
          </button>
          <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => p.onPickAndStage(false)}>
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
            padding: "10px 14px",
            fontSize: 12.5,
            fontWeight: 500,
          }}
        >
          Could not scan downloads folder: {p.filesLoadError}
        </div>
      )}

      {/* Bento Category Tiles */}
      <div className="ns-category-grid">
        {categories.map((cat) => {
          const active = normalizeBrowseCategory(p.selectedCategory) === cat.name;
          return (
            <button
              key={cat.name}
              aria-pressed={active}
              className="ns-bento-tile ns-pressable"
              title={`${cat.name}: ${cat.subtitle}`}
              onClick={() => p.setSelectedCategory(active ? "All" : cat.name)}
              style={{
                background: active ? theme.brandBlueSoft : cat.tone.bg,
                border: `1px solid ${active ? theme.accentText : cat.tone.edge}`,
                color: theme.textPrimary,
                padding: "10px 11px",
                textAlign: "start",
                cursor: "pointer",
                display: "flex",
                alignItems: "center",
                gap: 10,
                minWidth: 0,
              }}
            >
              <span
                aria-hidden="true"
                style={{
                  width: 32,
                  height: 32,
                  borderRadius: UI.radiusPanel,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  color: cat.tone.accent,
                  display: "grid",
                  placeItems: "center",
                  flexShrink: 0,
                }}
              >
                {cat.icon}
              </span>
              <span style={{ minWidth: 0 }}>
                <span style={{ display: "block", fontSize: 13, fontWeight: 600 }}>{cat.name}</span>
                <span
                  style={{
                    display: "block",
                    fontSize: 11.5,
                    color: theme.textMuted,
                    whiteSpace: "nowrap",
                    overflow: "hidden",
                    textOverflow: "ellipsis",
                  }}
                >
                  {(counts[cat.name] ?? 0) === 1 ? "1 file" : `${counts[cat.name] ?? 0} files`}
                </span>
              </span>
            </button>
          );
        })}
      </div>

      {/* Safe Vault, Trash & Storage Split */}
      <div className="ns-grid-2col">
        <div className="ns-split-2col">
          <button
            className="ns-bento-tile ns-pressable"
            onClick={() => p.onOpenModal({ type: "vault" })}
            style={{
              background: theme.tones.lavender.bg,
              border: `1px solid ${theme.tones.lavender.edge}`,
              padding: 18,
              color: theme.textPrimary,
              textAlign: "start",
              cursor: "pointer",
              display: "grid",
              gap: 8,
            }}
          >
            <div
              style={{
                width: 36,
                height: 36,
                borderRadius: UI.radiusControl,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                color: theme.tones.lavender.accent,
                display: "grid",
                placeItems: "center",
              }}
            >
              <LucideLock size={17} />
            </div>
            <div>
              <div style={{ fontSize: 13.5, fontWeight: 600, color: theme.textPrimary }}>Safe Vault</div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
                Encrypted storage for private files, opened with your passcode
              </div>
            </div>
          </button>

          <button
            className="ns-bento-tile ns-pressable"
            onClick={() => p.onOpenModal({ type: "trash" })}
            style={{
              background: theme.tones.blush.bg,
              border: `1px solid ${theme.tones.blush.edge}`,
              padding: 18,
              color: theme.textPrimary,
              textAlign: "start",
              cursor: "pointer",
              display: "grid",
              gap: 8,
            }}
          >
            <div
              style={{
                width: 36,
                height: 36,
                borderRadius: UI.radiusControl,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                color: theme.tones.blush.accent,
                display: "grid",
                placeItems: "center",
              }}
            >
              <LucideTrash2 size={17} />
            </div>
            <div>
              <div style={{ fontSize: 13.5, fontWeight: 600, color: theme.textPrimary }}>Trash & Restore</div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
                Recover moved downloads or empty permanently
              </div>
            </div>
          </button>
        </div>

        <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap", fontSize: 13.5, fontWeight: 600 }}>
            <span>Downloads Storage</span>
            <span style={{ color: theme.accentText }}>
              {p.storageReport
                ? `${formatBytes(p.storageReport.used_bytes)} / ${formatBytes(p.storageReport.total_bytes)}`
                : "Calculating..."}
            </span>
          </div>
          <div style={{ height: 10, borderRadius: UI.radiusButton, background: theme.bgPill, overflow: "hidden" }}>
            <div
              style={{
                width: `${usedPct}%`,
                height: "100%",
                background: theme.accentSolid,
                borderRadius: UI.radiusButton,
                transition: "width 380ms cubic-bezier(0.32, 0.72, 0, 1)",
              }}
            />
          </div>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap", fontSize: 11.5, color: theme.textMuted }}>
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
                style={{ ...btnStyle(theme, "soft"), padding: "4px 10px", fontSize: 11 }}
                onClick={() => void p.onCleanTempFiles()}
              >
                Clean Temp
              </button>
            )}
          </div>
        </div>
      </div>

      {/* Filtered, Sortable, Multi-Select Files Browser */}
      <div className="ns-glass-card" style={cardStyle(theme)}>
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            marginBottom: 12,
            gap: 10,
            flexWrap: "wrap",
          }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
            <div style={{ fontSize: 14, fontWeight: 600 }}>
              {p.selectedCategory === "All"
                ? "Recent Downloads"
                : `${normalizeBrowseCategory(p.selectedCategory)} (${filtered.length})`}
            </div>
            <span style={{ fontSize: 12, color: theme.textMuted }}>{filtered.length} matching</span>
          </div>

          <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
            {visibleSlice.length > 0 && (
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, allVisibleSelected ? "soft" : "neutral")}
                onClick={() =>
                  setSelectedPaths((prev) => toggleSelectAllBrowsePaths(prev, visibleSlice))
                }
              >
                {allVisibleSelected ? "Deselect All" : "Select All"}
              </button>
            )}
            <label style={{ display: "flex", alignItems: "center", gap: 6, fontSize: 12, color: theme.textMuted, fontWeight: 500 }}>
              <span>Sort:</span>
              <select
                className="ns-select ns-input"
                aria-label="Sort downloaded files"
                value={sortMode}
                onChange={(e) => setSortMode(e.target.value as BrowseSortMode)}
                style={{
                  borderRadius: UI.radiusControl,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "6px 10px",
                  fontSize: 12,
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
          </div>
        </div>

        {/* Contextual Multi-Select Batch Action Bar */}
        {selectedPaths.length > 0 && (
          <div
            className="ns-batch-bar"
            style={{
              background: theme.brandBlueSoft,
              border: `1px solid ${theme.borderSubtle}`,
              marginBottom: 12,
            }}
          >
            <div style={{ fontSize: 12.5, fontWeight: 600, color: theme.accentText }}>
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
                style={btnStyle(theme, "soft")}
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
                style={btnStyle(theme, "neutral")}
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
                style={btnStyle(theme, "danger")}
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
                style={btnStyle(theme, "neutral")}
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
              padding: "24px 16px",
              borderRadius: UI.radiusPanel,
              background: theme.bgCardAlt,
              textAlign: "center",
              fontSize: 13,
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
                style={{
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  borderRadius: UI.radiusPanel,
                  padding: "10px 12px",
                  marginBottom: 10,
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  gap: 10,
                  flexWrap: "wrap",
                  fontSize: 12.5,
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
                    style={btnStyle(theme, "neutral")}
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

            <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 380, overflowY: "auto" }}>
              {visibleSlice.map((file) => {
                const checked = selectedSet.has(file.path);
                const thumbUrl = previewUrls[file.path];
                const normCat = normalizeBrowseCategory(file.category);
                const dateLabel = file.modified_display || formatDateTime(file.modified_ms);
                return (
                  <div
                    key={file.path}
                    style={{
                      background: checked ? theme.brandBlueSoft : theme.bgCardAlt,
                      border: `1px solid ${checked ? theme.brandBlue : theme.borderSubtle}`,
                      borderRadius: UI.radiusPanel,
                      padding: "10px 14px",
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      gap: 12,
                      flexWrap: "wrap",
                    }}
                  >
                    <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0, flex: "1 1 220px" }}>
                      <input
                        type="checkbox"
                        checked={checked}
                        onChange={() =>
                          setSelectedPaths((prev) => toggleBrowsePathSelection(prev, file.path))
                        }
                        aria-label={`Select ${file.name}`}
                      />
                      {thumbUrl ? (
                        <img
                          src={thumbUrl}
                          alt={file.name}
                          width={40}
                          height={40}
                          style={{
                            width: 40,
                            height: 40,
                            borderRadius: UI.radiusChip,
                            objectFit: "cover",
                            flexShrink: 0,
                            border: `1px solid ${theme.borderSubtle}`,
                          }}
                        />
                      ) : (
                        <div
                          aria-hidden="true"
                          style={{
                            width: 40,
                            height: 40,
                            borderRadius: UI.radiusChip,
                            background: theme.bgCard,
                            border: `1px solid ${theme.borderSubtle}`,
                            color: categoryBadgeTone(normCat),
                            display: "grid",
                            placeItems: "center",
                            fontSize: 10,
                            fontWeight: 600,
                            letterSpacing: 0.2,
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
                            fontWeight: 600,
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                            whiteSpace: "nowrap",
                          }}
                          title={file.name}
                        >
                          {file.name}
                        </div>
                        <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                          {normCat} • {formatBytes(file.size_bytes)} • {dateLabel}
                        </div>
                      </div>
                    </div>
                    <div style={{ display: "flex", gap: 6, flexShrink: 0, flexWrap: "wrap" }}>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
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
                        <LucideFolderOpen size={16} color={theme.textMuted} />
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label="Stage to send"
                        title="Stage to send"
                        onClick={() => void p.onStagePaths([file.path])}
                      >
                        <LucideSend size={16} color={theme.accentText} />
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
                        <LucideLock size={16} color={theme.textMuted} />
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
                        <LucideTrash2 size={16} color={theme.dangerText} />
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
            {filtered.length > pageLimit && (
              <div style={{ marginTop: 10, display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10 }}>
                <span style={{ fontSize: 11.5, color: theme.textMuted }}>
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
    <div
      className="ns-transfer-item-card"
      style={{
        background: theme.glassFrost,
        border: `1px solid ${theme.borderSubtle}`,
      }}
    >
      <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
        <div
          style={{
            fontSize: 12.5,
            fontWeight: 600,
            overflow: "hidden",
            textOverflow: "ellipsis",
            whiteSpace: "nowrap",
            minWidth: 0,
            flex: 1,
          }}
        >
          {item.relative_path}
        </div>
        <span
          style={{
            fontSize: 11,
            fontWeight: 600,
            padding: "2px 8px",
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
              style={{ ...btnStyle(theme, "neutral"), padding: "3px 9px", fontSize: 11 }}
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
      <div style={{ height: 6, borderRadius: UI.radiusButton, background: theme.bgCardAlt, overflow: "hidden" }}>
        <div
          style={{
            width: `${pct}%`,
            height: "100%",
            borderRadius: UI.radiusButton,
            background:
              item.status === "Failed" || item.status === "Cancelled"
                ? theme.dangerText
                : item.status === "Completed"
                ? theme.okText
                : theme.brandBlue,
            transition: "width 140ms ease",
          }}
        />
      </div>
      <div style={{ display: "flex", justifyContent: "space-between", fontSize: 11, color: theme.textMuted }}>
        <span>
          {formatBytes(item.bytes_transferred)} / {formatBytes(item.total_bytes)}
        </span>
        <span style={{ fontWeight: 600, color: theme.textPrimary }}>{pct}%</span>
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
        background: theme.glassFrost,
        border: `1px solid ${theme.borderSubtle}`,
        borderRadius: UI.radiusPanel,
        padding: "10px 14px",
        display: "grid",
        gap: 8,
      }}
    >
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div style={{ minWidth: 0 }}>
          <div style={{ fontSize: 13.5, fontWeight: 600 }}>
            {t.direction} {t.files_completed}/{t.total_files} • {t.peer_display_name} ({speedText})
          </div>
          <div style={{ fontSize: 11.5, color: theme.textMuted }}>
            {statusLabel} • {Math.round(pct)}% • {formatBytes(t.bytes_transferred)} / {formatBytes(t.total_bytes)}
          </div>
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
                style={btnStyle(theme, "neutral")}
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
                style={btnStyle(theme, "neutral")}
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
                style={btnStyle(theme, "danger")}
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
                fontSize: 11.5,
                color: theme.textMuted,
                gap: 8,
              }}
            >
              <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", maxWidth: "60%" }}>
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
        <h1 style={{ margin: 0, fontSize: 18, fontWeight: 600, letterSpacing: -0.2 }}>
          {snapshot.localized_bundle?.strings["nav.transfers"] ?? "Transfers & History"} ({active.length} active)
        </h1>
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
          <button
            className="ns-pressable"
            style={btnStyle(theme, "soft", active.length === 0)}
            onClick={() => p.onDispatch({ command: "pause_all_transfers" })}
            disabled={active.length === 0}
          >
            Pause All
          </button>
          <button
            className="ns-pressable"
            style={btnStyle(theme, "neutral", active.length === 0)}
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
          className="ns-glass-card"
          style={{
            ...cardStyle(theme),
            position: "relative",
            overflow: "hidden",
            padding: "22px 24px 26px",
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
              return (
                <CircularTransferRing
                  percent={pct}
                  size={156}
                  label={formatTransferSpeed(primaryTransfer.smoothed_bytes_per_sec)}
                  sublabel={primaryTransfer.direction}
                  dark={theme.isDark}
                />
              );
            })()}

            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              <div style={{ fontSize: 15, fontWeight: 600 }}>
                {primaryTransfer.direction} {primaryTransfer.files_completed}/{primaryTransfer.total_files}{" "}
                file(s) • {primaryTransfer.peer_display_name}
              </div>
              <div style={{ fontSize: 13, color: theme.textMuted }}>
                {formatBytes(primaryTransfer.bytes_transferred)} / {formatBytes(primaryTransfer.total_bytes)} •{" "}
                {formatEta(
                  primaryTransfer.estimated_remaining_secs,
                  typeof primaryTransfer.status === "string" &&
                    primaryTransfer.status.toLowerCase().includes("paused"),
                )}
              </div>
              <div style={{ fontSize: 12, color: theme.accentText, fontWeight: 600 }}>
                {primaryTransfer.transport_status_text}
              </div>
              <div style={{ display: "flex", gap: 8, marginTop: 4, flexWrap: "wrap" }}>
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
                        style={btnStyle(theme, "neutral")}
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
                        style={btnStyle(theme, "danger")}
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
            <div style={{ position: "relative", zIndex: 1, marginTop: 16, display: "grid", gap: 8 }}>
              <div style={{ fontSize: 12, fontWeight: 600, color: theme.textMuted }}>
                Files in Transfer ({primaryTransfer.items.length})
              </div>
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
          )}

          {active.length > 1 && (
            <div style={{ position: "relative", zIndex: 1, marginTop: 18, display: "grid", gap: 8 }}>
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
            <div style={{ fontSize: 15, fontWeight: 600 }}>Ready for High-Speed LAN Transfer</div>
            <div style={{ fontSize: 13, color: theme.textMuted, marginTop: 4 }}>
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
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 12, gap: 8, flexWrap: "wrap" }}>
            <div style={{ fontSize: 14, fontWeight: 600 }}>
              Staged Queue ({snapshot.staged_send_items.length})
            </div>
            <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(false)}>
                + Files
              </button>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(true)}>
                + Folder
              </button>
              {snapshot.staged_send_items.length > 0 && (
                <>
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "danger")}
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
            <div style={{ fontSize: 12.5, color: theme.textMuted, padding: "8px 0" }}>
              Drag and drop files or folders onto NexSend, or click + Files above.
            </div>
          ) : (
            <div style={{ display: "flex", flexDirection: "column", gap: 7, maxHeight: 230, overflowY: "auto" }}>
              {snapshot.staged_send_items.map((item) => (
                <div
                  key={item.file_id}
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: UI.radiusPanel,
                    padding: "9px 12px",
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    fontSize: 12.5,
                    gap: 10,
                  }}
                >
                  <span
                    style={{
                      fontWeight: 600,
                      minWidth: 0,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                    }}
                  >
                    {item.relative_path}
                  </span>
                  <div style={{ display: "flex", alignItems: "center", gap: 10, flexShrink: 0 }}>
                    <span style={{ color: theme.textMuted }}>{formatBytes(item.size_bytes)}</span>
                    <button
                      className="ns-pressable"
                      aria-label={`Remove ${item.relative_path} from queue`}
                      style={btnStyle(theme, "neutral")}
                      onClick={() => p.onDispatch({ command: "remove_staged_item", file_id: item.file_id })}
                    >
                      ✕
                    </button>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>

        {/* Peer Target & Queue Options */}
        <div style={{ display: "grid", gap: 14 }}>
          <div className="ns-glass-card" style={cardStyle(theme)}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10, gap: 8, flexWrap: "wrap" }}>
              <span style={{ fontSize: 14, fontWeight: 600 }}>
                Send to {isMulti ? "(several devices)" : isWebLinkMode ? "(web link)" : ""}
              </span>
              <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
                {/* Stays visible while a non-default mode is active, so it can always be switched back. */}
                {(p.showAdvanced || isMulti || isWebLinkMode) && (
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "neutral")}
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
                  style={btnStyle(theme, "soft")}
                  onClick={() => p.onOpenModal({ type: "manual_connect" })}
                >
                  + IP / Code
                </button>
                {p.showAdvanced && targetPeer && targetPeer.trust_level !== "Blocked" && (
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "neutral")}
                    onClick={() => void p.onSyncFolderDelta?.(targetPeer.profile.device_id)}
                  >
                    Sync Folder (Delta)
                  </button>
                )}
              </div>
            </div>
            {snapshot.nearby_devices.length === 0 ? (
              <div style={{ fontSize: 12.5, color: theme.textMuted }}>
                No discovered peers yet. Use + IP / Code or click Scan LAN.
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
                      className="ns-pressable"
                      onClick={() =>
                        isMulti
                          ? p.onToggleMultiPeerId(peer.profile.device_id)
                          : p.setSelectedPeerId(peer.profile.device_id)
                      }
                      style={{
                        border: chosen ? `2px solid ${theme.brandBlue}` : `1px solid ${theme.borderSubtle}`,
                        background: chosen ? theme.brandBlueSoft : theme.bgCardAlt,
                        color: chosen ? theme.accentText : theme.textPrimary,
                        borderRadius: UI.radiusControl,
                        padding: "7px 14px",
                        fontSize: 12.5,
                        fontWeight: 600,
                        cursor: isBlocked ? "not-allowed" : "pointer",
                        opacity: isBlocked ? 0.5 : 1,
                      }}
                    >
                      {isMulti ? (chosen ? "☑ " : "☐ ") : ""}
                      {peer.profile.display_name} ({platformLabel(peer.profile.platform)})
                      {peer.protocol_kind && peer.protocol_kind !== "NexSend"
                        ? ` • ${peer.protocol_kind}`
                        : ""}
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ fontSize: 14, fontWeight: 600 }}>When a transfer finishes</div>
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
                  fontWeight: 600,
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
      <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
          <div>
            <div style={{ fontSize: 14, fontWeight: 600 }}>
              Transfer History ({filteredHistory.length})
            </div>
            <div style={{ fontSize: 12, color: theme.textMuted }}>
              Completed, failed, and cancelled transfers with per-file access & true retry
            </div>
          </div>
          <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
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
                    style={btnStyle(theme, "neutral")}
                    onClick={() => setConfirmClearHist(false)}
                  >
                    Cancel
                  </button>
                </>
              ) : (
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "danger")}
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
                  className="ns-pressable"
                  style={btnStyle(theme, activeMode ? "primary" : "neutral")}
                  onClick={() => setHistoryFilter(mode)}
                >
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
              borderRadius: UI.radiusControl,
              border: `1px solid ${theme.borderSubtle}`,
              background: theme.bgCardAlt,
              color: theme.textPrimary,
              padding: "7px 12px",
              fontSize: 12.5,
            }}
          />
        </div>

        {filteredHistory.length === 0 ? (
          <div
            style={{
              padding: "20px 14px",
              borderRadius: UI.radiusPanel,
              background: theme.bgCardAlt,
              textAlign: "center",
              fontSize: 12.5,
              color: theme.textMuted,
            }}
          >
            {snapshot.history.length === 0
              ? "No transfer history entries yet."
              : "No history entries match the active filter."}
          </div>
        ) : (
          <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 360, overflowY: "auto" }}>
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
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: UI.radiusPanel,
                    padding: "10px 14px",
                    fontSize: 12,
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
                    <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 0, flex: "1 1 220px" }}>
                      <div
                        aria-label={visual.label}
                        title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
                        style={{
                          width: 30,
                          height: 30,
                          borderRadius: UI.radiusChip,
                          background: badgeBg,
                          color: badgeFg,
                          display: "grid",
                          placeItems: "center",
                          fontWeight: 600,
                          fontSize: 13.5,
                          flexShrink: 0,
                        }}
                      >
                        {visual.icon}
                      </div>
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div
                          style={{
                            fontWeight: 600,
                            fontSize: 13,
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                            whiteSpace: "nowrap",
                          }}
                        >
                          {h.direction} • {h.file_names.join(", ") || "Transfer"}
                        </div>
                        <div style={{ color: theme.textMuted, marginTop: 2 }}>
                          {visual.label}
                          {visual.detail ? ` (${visual.detail})` : ""} • Peer: {h.peer_display_name} •{" "}
                          {formatDateTime(h.timestamp_unix_ms)} • {formatBytes(h.total_bytes)}
                        </div>
                      </div>
                    </div>

                    <div style={{ display: "flex", gap: 6, flexShrink: 0, flexWrap: "wrap" }}>
                      {canRetry && (
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "primary")}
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
                            style={btnStyle(theme, isExpanded ? "soft" : "neutral")}
                            onClick={() => toggleExpandedHistory(h.transfer_id)}
                          >
                            {isExpanded ? "Hide Files" : `Files (${h.saved_paths.length})`}
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "neutral")}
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
                            style={btnStyle(theme, "neutral")}
                            onClick={() => void p.onOpenFile(h.saved_paths[0])}
                          >
                            Open
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "neutral")}
                            onClick={() => void p.onRevealInFolder(h.saved_paths[0])}
                          >
                            Show in Folder
                          </button>
                          <button
                            type="button"
                            className="ns-pressable"
                            style={btnStyle(theme, "neutral")}
                            onClick={() => p.onCopy(h.saved_paths[0], "Saved file path")}
                          >
                            Copy Path
                          </button>
                        </>
                      ) : null}
                      <button
                        type="button"
                        className="ns-pressable"
                        aria-label={`Delete history entry ${h.transfer_id}`}
                        style={btnStyle(theme, "danger")}
                        onClick={() =>
                          void p.onDispatch({
                            command: "remove_history_entry",
                            transfer_id: h.transfer_id,
                          })
                        }
                      >
                        Delete
                      </button>
                    </div>
                  </div>

                  {/* Expandable Multi-File Per-Item Open & Show in Folder */}
                  {isMultiFile && isExpanded && (
                    <div
                      className="ns-history-file-sublist"
                      style={{ borderTop: `1px solid ${theme.borderSubtle}` }}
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
                              padding: "6px 10px",
                              borderRadius: UI.radiusChip,
                              background: theme.glassFrost,
                              flexWrap: "wrap",
                            }}
                          >
                            <span
                              style={{
                                fontWeight: 500,
                                minWidth: 0,
                                overflow: "hidden",
                                textOverflow: "ellipsis",
                                whiteSpace: "nowrap",
                                flex: "1 1 180px",
                              }}
                              title={savedPath}
                            >
                              {displayName}
                            </span>
                            <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "neutral"), padding: "4px 10px", fontSize: 11.5 }}
                                onClick={() => void p.onOpenFile(savedPath)}
                              >
                                Open
                              </button>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "neutral"), padding: "4px 10px", fontSize: 11.5 }}
                                onClick={() => void p.onRevealInFolder(savedPath)}
                              >
                                Show in Folder
                              </button>
                              <button
                                type="button"
                                className="ns-pressable"
                                style={{ ...btnStyle(theme, "neutral"), padding: "4px 10px", fontSize: 11.5 }}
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

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", flexWrap: "wrap", gap: 10 }}>
        <h1 style={{ fontSize: 18, fontWeight: 600, letterSpacing: -0.2, margin: 0 }}>
          {locStrings["connect.title"] ?? "Share with a browser"}
        </h1>
        <button
          className="ns-pressable"
          style={btnStyle(theme, b.status === "Running" ? "danger" : "primary")}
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

      {/* Share to Browser QR Card (Explicit Web Share Dropzone) */}
      <div
        data-webshare-dropzone="true"
        className="ns-glass-card ns-webshare-card-grid"
        style={cardStyle(theme)}
      >
        <div
          style={{
            position: "relative",
            padding: 16,
            borderRadius: UI.radiusPanel,
            background: theme.bgCardAlt,
            border: `1px solid ${theme.borderSubtle}`,
            display: "grid",
            placeItems: "center",
          }}
        >
          <QrSvgPreview svg={p.qrSvg} size={188} />
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 10, minWidth: 0 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
            <div style={{ fontSize: 15, fontWeight: 600 }}>Web Share Link</div>
            <span
              style={{
                padding: "4px 10px",
                borderRadius: UI.radiusChip,
                fontSize: 12,
                fontWeight: 600,
                background:
                  b.status === "Running"
                    ? b.has_approved_visitor
                      ? theme.brandBlueSoft
                      : theme.bgCardAlt
                    : theme.dangerBg,
                color: b.status === "Running" ? theme.textPrimary : theme.dangerText,
              }}
            >
              {b.status === "Running"
                ? b.has_approved_visitor
                  ? "Active • Approved Visitor"
                  : "Live • Direct URL QR"
                : "Stopped"}
            </span>
          </div>
          <div style={{ fontSize: 13, color: theme.textMuted, wordBreak: "break-all" }}>{b.url}</div>
          {b.share_url_with_slug && b.share_url_with_slug.trim().length > 0 && (
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                flexWrap: "wrap",
                padding: "8px 11px",
                borderRadius: UI.radiusPanel,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div style={{ minWidth: 0 }}>
                <div style={{ fontSize: 11, fontWeight: 600, color: theme.accentText }}>
                  Expiring Capability Link
                </div>
                <div style={{ fontSize: 12, color: theme.textPrimary, wordBreak: "break-all" }}>
                  {b.share_url_with_slug}
                </div>
              </div>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "soft")}
                onClick={() => p.onCopy(b.share_url_with_slug!, "Expiring Capability Link")}
              >
                Copy Expiring Capability Link
              </button>
            </div>
          )}
          <div style={{ fontSize: 12.5 }}>
            Scan this QR with any phone camera or browser to open the Web Share portal (use Pair QR in header for native pairing). Exposed items:{" "}
            <b>{b.shared_items.length}</b>
          </div>
          {b.link_expired && (
            <div style={{ fontSize: 12, color: theme.dangerText, fontWeight: 600 }}>
              Current Web Share link expired or one-time download consumed. Change expiry or toggle server to refresh.
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => p.onCopy(b.url, "Browser Share URL")}
            >
              Copy URL
            </button>
            <button
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => p.onPickAndStage(false, false, true)}
            >
              + Share Files to Web
            </button>
            {snapshot.staged_send_items.length > 0 && (
              <button
                className="ns-pressable"
                style={btnStyle(theme, "soft")}
                onClick={() => p.onShareStagedToWeb()}
              >
                Share Queued ({snapshot.staged_send_items.length})
              </button>
            )}
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
              Open Downloads Folder
            </button>
          </div>
          {b.shared_items.length > 0 && (
            <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 120, overflowY: "auto", marginTop: 4 }}>
              {b.shared_items.map((item) => (
                <div
                  key={item.item_id}
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    fontSize: 12,
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: UI.radiusControl,
                    padding: "6px 10px",
                    gap: 8,
                  }}
                >
                  <span style={{ minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    {item.display_name} ({formatBytes(item.size_bytes)})
                  </span>
                  <button
                    className="ns-pressable"
                    style={{ ...btnStyle(theme, "neutral"), padding: "4px 10px", fontSize: 11.5 }}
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
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 14, fontWeight: 600, marginBottom: 4 }}>Local LAN Group Room</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginBottom: 10 }}>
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
                  <span
                    key={m.device_id}
                    style={{
                      background: theme.brandBlueSoft,
                      color: theme.accentText,
                      borderRadius: UI.radiusChip,
                      padding: "4px 10px",
                      fontSize: 11.5,
                      fontWeight: 600,
                    }}
                  >
                    {m.display_name}
                  </span>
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
                        padding: "6px 10px",
                        fontSize: 11.5,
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
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.bgCardAlt,
                    color: theme.textPrimary,
                    padding: "8px 12px",
                    fontSize: 12.5,
                  }}
                  placeholder="Send chat note to room..."
                  value={dropTitle}
                  onChange={(e) => setDropTitle(e.target.value)}
                />
                <button type="submit" className="ns-pressable" style={btnStyle(theme, "neutral")}>
                  Post Note
                </button>
              </form>
              <button
                className="ns-pressable"
                style={btnStyle(theme, "danger")}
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
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "9px 12px",
                  fontSize: 12.5,
                }}
                placeholder="Room code (4+ chars, or blank)"
                value={roomInput}
                onChange={(e) => setRoomInput(e.target.value.toUpperCase())}
              />
              <button type="submit" className="ns-pressable" style={btnStyle(theme, "neutral")}>
                Join / Create
              </button>
            </form>
          )}
        </div>
        )}

        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 14, fontWeight: 600, marginBottom: 10 }}>Web Access & Link Security</div>
          <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13 }}>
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
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "7px 11px",
                  fontSize: 12.5,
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
              <div style={{ display: "grid", gap: 6 }}>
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
                      border: `1px solid ${isPinDirty ? theme.brandBlue : theme.borderSubtle}`,
                      background: theme.bgCardAlt,
                      color: theme.textPrimary,
                      padding: "8px 11px",
                      fontSize: 12.5,
                    }}
                  />
                  <button
                    type="button"
                    className="ns-pressable"
                    style={btnStyle(theme, "neutral")}
                    onClick={() => setShowPin((v) => !v)}
                  >
                    {showPin ? "Hide" : "Show"}
                  </button>
                  <button
                    type="submit"
                    className="ns-pressable"
                    style={btnStyle(theme, isPinDirty ? "primary" : "soft")}
                  >
                    {isPinDirty ? "Apply PIN *" : "PIN Applied ✓"}
                  </button>
                </form>
                {isPinDirty && (
                  <div style={{ fontSize: 11.5, color: theme.accentText, fontWeight: 600 }}>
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
  const themes: ThemePreference[] = ["System", "Light", "Dark", "Amoled"];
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
  const activeLocale = snapshot.localized_bundle?.locale_code || snapshot.settings.locale_code || "en";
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

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <h1 style={{ fontSize: 18, fontWeight: 600, letterSpacing: -0.2, margin: 0 }}>
        {locStrings["nav.settings"] ?? "Settings"}
      </h1>

      <div className="ns-grid-2col">
        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, alignContent: "start" }}>
            <div style={{ fontSize: 14, fontWeight: 600 }}>
              {locStrings["settings.theme"] ?? "Appearance"}
            </div>

            {/* Multi-Language UI & RTL Selector */}
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                padding: "10px 12px",
                borderRadius: UI.radiusPanel,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                flexWrap: "wrap",
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 600 }}>
                  {locStrings["settings.language"] ?? "Language"}
                </div>
                <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                  UI locale & automatic RTL layout direction
                </div>
              </div>
              <select
                className="ns-select ns-input"
                aria-label="Language"
                value={activeLocale}
                onChange={(e) =>
                  void p.onDispatch({
                    command: "set_locale",
                    locale_code: e.target.value,
                  })
                }
                style={{
                  borderRadius: UI.radiusControl,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.glassFrost,
                  color: theme.textPrimary,
                  padding: "7px 12px",
                  fontSize: 12.5,
                  fontWeight: 600,
                }}
              >
                {SUPPORTED_UI_LOCALES.map((loc) => (
                  <option key={loc.code} value={loc.code}>
                    {loc.label}
                  </option>
                ))}
              </select>
            </div>

            <div>
              <div style={{ fontSize: 12.5, fontWeight: 600, marginBottom: 7 }}>Theme</div>
              <div style={{ display: "flex", gap: 7, flexWrap: "wrap" }}>
                {themes.map((t) => (
                  <button
                    key={t}
                    aria-pressed={snapshot.settings.theme === t}
                    className="ns-pressable"
                    style={btnStyle(theme, snapshot.settings.theme === t ? "primary" : "neutral")}
                    onClick={() => p.onDispatch({ command: "set_theme_preference", theme: t })}
                  >
                    {t}
                  </button>
                ))}
              </div>
            </div>
            <SwitchToggle
              theme={theme}
              checked={p.reduceMotion}
              onChange={p.onSetReduceMotion}
              label="Reduce motion"
              hint="Turn off interface animations"
            />
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
              <div style={{ fontSize: 14, fontWeight: 600 }}>Downloads folder</div>
              <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
                <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onCleanTempFiles()}>
                  Clean Incomplete / Temp Files
                </button>
                <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={p.onPickDownloadFolder}>
                  Change Folder
                </button>
              </div>
            </div>
            <div
              style={{
                fontSize: 12,
                color: theme.textMuted,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                borderRadius: UI.radiusControl,
                padding: "8px 10px",
                wordBreak: "break-all",
              }}
            >
              {saveRules.default_download_dir}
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
            <div>
              <div style={{ fontSize: 12.5, fontWeight: 600, marginBottom: 7 }}>Duplicate-file conflict policy</div>
              <div style={{ display: "flex", gap: 7, flexWrap: "wrap" }}>
                {(
                  [
                    ["Rename", "Rename (copy)"],
                    ["Overwrite", "Overwrite"],
                    ["SkipIdentical", "Skip identical"],
                  ] as const
                ).map(([policy, label]) => {
                  const active = (snapshot.settings.conflict_resolution_policy ?? "Rename") === policy;
                  return (
                    <button
                      key={policy}
                      aria-pressed={active}
                      className="ns-pressable"
                      style={btnStyle(theme, active ? "primary" : "neutral")}
                      onClick={() => p.onDispatch({ command: "set_conflict_resolution_policy", policy })}
                    >
                      {label}
                    </button>
                  );
                })}
              </div>
            </div>
          </div>
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <div className="ns-glass-card" style={cardStyle(theme)}>
            <div style={{ fontSize: 14, fontWeight: 600, marginBottom: 10 }}>
              Paired & blocked devices ({filteredPeers.length})
            </div>
            {filteredPeers.length === 0 ? (
              <div style={{ fontSize: 12.5, color: theme.textMuted }}>
                {q
                  ? `No saved peer trust records matching "${p.searchQuery}".`
                  : "No saved peer trust records yet. Pair or block a peer to manage trust here."}
              </div>
            ) : (
              <div style={{ display: "flex", flexDirection: "column", gap: 7, maxHeight: 280, overflowY: "auto" }}>
                {filteredPeers.map((rec) => {
                  const id = rec.profile.device_id;
                  const isBlocked = rec.trust_level === "Blocked";
                  const isMyDevice = rec.trust_level === "MyDevice";
                  const isTrusted = rec.trust_level === "Trusted";
                  const liveStatus = resolveLivePeerStatus(nearbyById.get(id));
                  return (
                    <div
                      key={id}
                      style={{
                        background: theme.bgCard,
                        border: `1px solid ${theme.borderSubtle}`,
                        borderRadius: UI.radiusPanel,
                        padding: "10px 12px",
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                        fontSize: 12,
                        gap: 10,
                        flexWrap: "wrap",
                      }}
                    >
                      <div style={{ minWidth: 0 }}>
                        <div
                          style={{
                            fontWeight: 600,
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                            whiteSpace: "nowrap",
                          }}
                        >
                          {rec.profile.display_name} ({rec.trust_level})
                        </div>
                        <div style={{ color: theme.textMuted }}>
                          {platformLabel(rec.profile.platform)}
                          {!isBlocked ? ` • ${liveStatus.statusLabel}` : ""}
                          {p.showAdvanced ? ` • ${id.slice(0, 12)}…` : ""}
                        </div>
                      </div>
                      <div style={{ display: "flex", gap: 6, flexShrink: 0, flexWrap: "wrap", justifyContent: "flex-end" }}>
                        {isBlocked ? (
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "primary")}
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
                              style={btnStyle(theme, "neutral")}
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
                                style={btnStyle(theme, "soft")}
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
                                style={btnStyle(theme, "neutral")}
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
                              style={btnStyle(theme, isTrusted || isMyDevice ? "neutral" : "primary")}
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
                                style={btnStyle(theme, "primary")}
                                onClick={() => void p.onQueueForOfflinePeer?.(id)}
                              >
                                Queue Staged for When Online
                              </button>
                            )}
                            <button
                              className="ns-pressable"
                              style={btnStyle(theme, "danger")}
                              onClick={() => setConfirmBlockPeerId(id)}
                            >
                              Block
                            </button>
                          </>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>

          <div className="ns-glass-card" style={cardStyle(theme)}>
            <SwitchToggle
              theme={theme}
              checked={p.showAdvanced}
              onChange={p.onSetShowAdvanced}
              label="Show advanced options"
              hint="Network tools, speed limits, clipboard sync, compatibility with other apps, relay, sending to several devices and folder sync"
            />
          </div>
        </div>
      </div>

      {p.showAdvanced && (
        <div className="ns-reveal" style={{ display: "flex", flexDirection: "column", gap: 18 }}>
          <div className="ns-section-label">Advanced</div>

          {/* 3-Card Honest Desktop Utility Bento Grid */}
          <div className="ns-utility-bento-grid">
            <button
              className="ns-bento-tile ns-pressable"
              onClick={() => p.onOpenModal({ type: "lan_config" })}
              style={{
                background: theme.tones.ice.bg,
                border: `1px solid ${theme.tones.ice.edge}`,
                color: theme.textPrimary,
                padding: 18,
                textAlign: "start",
                cursor: "pointer",
                display: "grid",
                gap: 10,
              }}
            >
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: UI.radiusControl,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  color: theme.tones.ice.accent,
                  display: "grid",
                  placeItems: "center",
                }}
              >
                <LucideSlidersHorizontal size={17} />
              </div>
              <div>
                <div style={{ fontSize: 13.5, fontWeight: 600, color: theme.textPrimary }}>LAN Share & Ports</div>
                <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
                  Ports {snapshot.settings.discovery_port}/{snapshot.settings.transfer_port} • Firewall helper
                </div>
              </div>
            </button>

            <button
              className="ns-bento-tile ns-pressable"
              onClick={p.onRunDiagnostics}
              style={{
                background: theme.tones.lavender.bg,
                border: `1px solid ${theme.tones.lavender.edge}`,
                color: theme.textPrimary,
                padding: 18,
                textAlign: "start",
                cursor: "pointer",
                display: "grid",
                gap: 10,
              }}
            >
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: UI.radiusControl,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  color: theme.tones.lavender.accent,
                  display: "grid",
                  placeItems: "center",
                }}
              >
                <LucideCompass size={17} />
              </div>
              <div>
                <div style={{ fontSize: 13.5, fontWeight: 600, color: theme.textPrimary }}>Network Diagnostics</div>
                <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
                  Check TCP/UDP sockets, firewall rule & LAN health
                </div>
              </div>
            </button>

            <button
              className="ns-bento-tile ns-pressable"
              onClick={() => void p.onCleanTempFiles()}
              style={{
                background: theme.tones.sage.bg,
                border: `1px solid ${theme.tones.sage.edge}`,
                color: theme.textPrimary,
                padding: 18,
                textAlign: "start",
                cursor: "pointer",
                display: "grid",
                gap: 10,
              }}
            >
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: UI.radiusControl,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  color: theme.tones.sage.accent,
                  display: "grid",
                  placeItems: "center",
                }}
              >
                <LucideSparkles size={17} />
              </div>
              <div>
                <div style={{ fontSize: 13.5, fontWeight: 600, color: theme.textPrimary }}>Clean Incomplete / Temp Files</div>
                <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
                  Sweep orphaned .part chunks, resume journals & paste cache
                  {p.storageReport?.part_files_bytes
                    ? ` (${formatBytes(p.storageReport.part_files_bytes)} detected)`
                    : ""}
                </div>
              </div>
            </button>
          </div>

          <div className="ns-grid-2col">
            <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
              <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
                <div style={{ fontSize: 14, fontWeight: 600 }}>Speed & bandwidth</div>
                <div
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    gap: 10,
                    padding: "10px 12px",
                    borderRadius: UI.radiusPanel,
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                  }}
                >
                  <div>
                    <div style={{ fontSize: 13, fontWeight: 600 }}>End-to-End Encryption (ChaCha20-Poly1305)</div>
                    <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                      All LAN transfers and shared rooms are authenticated and encrypted automatically
                    </div>
                  </div>
                  <span
                    style={{
                      background: theme.okBg,
                      color: theme.okText,
                      borderRadius: UI.radiusChip,
                      padding: "4px 10px",
                      fontSize: 11,
                      fontWeight: 600,
                      flexShrink: 0,
                    }}
                  >
                    Always Active
                  </span>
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
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: UI.radiusPanel,
                    padding: 12,
                    display: "grid",
                    gap: 10,
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                    <div style={{ fontSize: 13, fontWeight: 600 }}>Bandwidth Limits (QoS)</div>
                    <span style={{ fontSize: 11.5, color: theme.textMuted }}>
                      Leave blank or 0 for Unlimited
                    </span>
                  </div>
                  <div className="ns-split-2col">
                    <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 500 }}>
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
                        style={{
                          borderRadius: UI.radiusChip,
                          border: `1px solid ${theme.borderSubtle}`,
                          background: theme.glassFrost,
                          color: theme.textPrimary,
                          padding: "7px 10px",
                          fontSize: 12.5,
                        }}
                      />
                    </label>
                    <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 500 }}>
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
                        style={{
                          borderRadius: UI.radiusChip,
                          border: `1px solid ${theme.borderSubtle}`,
                          background: theme.glassFrost,
                          color: theme.textPrimary,
                          padding: "7px 10px",
                          fontSize: 12.5,
                        }}
                      />
                    </label>
                  </div>
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "neutral")}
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
              </div>

              <div className="ns-glass-card" style={cardStyle(theme)}>
                <div
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    gap: 10,
                    padding: "10px 12px",
                    borderRadius: UI.radiusPanel,
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    flexWrap: "wrap",
                  }}
                >
                  <div>
                    <div style={{ fontSize: 13, fontWeight: 600 }}>Device Cryptographic Keypair</div>
                    <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                      ID: {snapshot.local_profile.device_id.slice(0, 14)}…
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6 }}>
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
                          style={btnStyle(theme, "neutral")}
                          onClick={() => setConfirmRegenId(false)}
                        >
                          Cancel
                        </button>
                      </>
                    ) : (
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "danger")}
                        onClick={() => setConfirmRegenId(true)}
                      >
                        Regenerate Identity
                      </button>
                    )}
                  </div>
                </div>
              </div>
            </div>

            <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
              {/* Clipboard Sync, LocalSend v2 & Cross-Network Relay Card */}
              <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
                <div style={{ fontSize: 14, fontWeight: 600 }}>
                  Clipboard, compatibility & relay
                </div>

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

                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                  <span style={{ fontSize: 11.5, color: theme.textMuted }}>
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
                  <div
                    style={{
                      background: theme.bgCardAlt,
                      border: `1px solid ${theme.borderSubtle}`,
                      borderRadius: UI.radiusPanel,
                      padding: "10px 12px",
                      display: "grid",
                      gap: 8,
                    }}
                  >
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
                    {(requireIncomingLsPin || Boolean(snapshot.settings.localsend_pin)) && (
                      <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                        <input
                          type={showLsPin ? "text" : "password"}
                          className="ns-input"
                          aria-label="Incoming LocalSend PIN"
                          placeholder="Enter PIN for incoming transfers"
                          value={lsPinInput}
                          onChange={(e) => setLsPinInput(e.target.value.slice(0, 32))}
                          style={{
                            flex: "1 1 140px",
                            borderRadius: UI.radiusChip,
                            border: `1px solid ${theme.borderSubtle}`,
                            background: theme.bgCard,
                            color: theme.textPrimary,
                            padding: "6px 10px",
                            fontSize: 12,
                          }}
                        />
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() => setShowLsPin((v) => !v)}
                        >
                          {showLsPin ? "Hide" : "Show"}
                        </button>
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "soft")}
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
                  </div>
                )}

                <div
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: 10,
                    flexWrap: "wrap",
                  }}
                >
                  <div style={{ flex: "1 1 240px", minWidth: 0 }}>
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
                  </div>
                  {snapshot.settings.enable_pairdrop_compat && (
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "soft")}
                      onClick={() => p.onOpenModal({ type: "pairdrop_settings" })}
                    >
                      PairDrop Settings
                    </button>
                  )}
                </div>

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
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: UI.radiusPanel,
                    padding: 12,
                    display: "grid",
                    gap: 8,
                  }}
                >
                  <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 500 }}>
                    <span>Relay Server Endpoint (e.g. 127.0.0.1:53325 or custom self-hosted relay)</span>
                    <input
                      className="ns-input"
                      aria-label="Relay server URL"
                      placeholder="127.0.0.1:53325"
                      value={relayUrlInput}
                      onChange={(e) => setRelayUrlInput(e.target.value)}
                      style={{
                        borderRadius: UI.radiusChip,
                        border: `1px solid ${relayDirty ? theme.brandBlue : theme.borderSubtle}`,
                        background: theme.glassFrost,
                        color: theme.textPrimary,
                        padding: "7px 10px",
                        fontSize: 12.5,
                      }}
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
              </div>
            </div>
          </div>
        </div>
      )}

      {/* About NexSend */}
      <div
        className="ns-glass-card"
        style={{
          ...cardStyle(theme),
          display: "flex",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 14,
          flexWrap: "wrap",
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: 14 }}>
          <NexSendLogoMark size={48} />
          <div>
            <div style={{ fontSize: 16, fontWeight: 600, letterSpacing: -0.3 }}>NexSend</div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginTop: 2 }}>
              Version 0.1.0 • Encrypted Cross-Platform LAN & Web Share
            </div>
          </div>
        </div>
        <div style={{ fontSize: 11.5, color: theme.textMuted, fontWeight: 500 }}>
          ChaCha20-Poly1305 • Ed25519 Identity • Local Discovery
        </div>
      </div>
    </div>
  );
}
