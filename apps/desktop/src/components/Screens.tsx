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
  Candy,
  DesktopTheme,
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
  generateWormholeCode,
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
  NexSendElephantMascot,
  NexSendLogoMark,
  OceanWaveFooter,
  SegmentedCodeStrip,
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
  onPickAndStage: (folder: boolean, navigateToTransfer?: boolean, shareToWeb?: boolean) => Promise<void>;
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
  onSendStagedViaWormhole?: (wormholeCode: string) => Promise<void>;
  onSyncFolderDelta?: (deviceId: string) => Promise<void>;
  onPushClipboardNow?: () => Promise<void>;
  onUpdateRelayConfig?: (enableInternetRelayOptIn: boolean, relayServerUrl: string) => Promise<void>;
  onSetLocalSendCompat?: (enabled: boolean) => Promise<void>;
  onNotify: (msg: string) => void;
}

function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.glassFrost,
    border: `1px solid ${theme.glassRim}`,
    borderRadius: 26,
    padding: 18,
    color: theme.textPrimary,
    backdropFilter: "blur(24px) saturate(165%)",
    WebkitBackdropFilter: "blur(24px) saturate(165%)",
    boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.glassRim}`,
  };
}

function btnStyle(
  theme: DesktopTheme,
  tone: "primary" | "neutral" | "danger" | "soft" = "neutral",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: {
      bg: `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`,
      fg: "#FFFFFF",
      border: "rgba(255, 255, 255, 0.24)",
      shadow: "0 8px 20px rgba(10, 132, 255, 0.24), inset 0 1px 0 rgba(255,255,255,0.28)",
    },
    neutral: {
      bg: theme.bgCardAlt,
      fg: theme.textPrimary,
      border: theme.borderSubtle,
      shadow: `inset 0 1px 0 ${theme.glassRim}`,
    },
    danger: {
      bg: theme.dangerBg,
      fg: theme.dangerText,
      border: "rgba(243, 66, 70, 0.24)",
      shadow: "none",
    },
    soft: {
      bg: theme.brandBlueSoft,
      fg: theme.accentText,
      border: "rgba(10, 132, 255, 0.24)",
      shadow: `inset 0 1px 0 ${theme.glassRim}`,
    },
  }[tone];
  return {
    border: `1px solid ${map.border}`,
    borderRadius: 999,
    padding: "8px 15px",
    fontSize: 12.5,
    fontWeight: 700,
    background: map.bg,
    color: map.fg,
    boxShadow: map.shadow,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.5 : 1,
    whiteSpace: "nowrap",
    display: "inline-flex",
    alignItems: "center",
    justifyContent: "center",
    gap: 6,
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
        padding: "11px 14px",
        borderRadius: 18,
        background: theme.bgCardAlt,
        border: `1px solid ${theme.borderSubtle}`,
        boxShadow: `inset 0 1px 0 ${theme.glassRim}`,
        cursor: "pointer",
      }}
    >
      <div style={{ minWidth: 0 }}>
        <div style={{ fontSize: 13, fontWeight: 700, color: theme.textPrimary }}>{label}</div>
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
            width: 48,
            height: 28,
            margin: 0,
            cursor: "pointer",
          }}
        />
        <div
          className="ns-switch-track"
          style={{
            width: 48,
            height: 28,
            borderRadius: 999,
            background: checked
              ? `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`
              : theme.bgPill,
            border: `1px solid ${checked ? "rgba(255,255,255,0.22)" : theme.borderSubtle}`,
            boxShadow: checked
              ? "0 4px 12px rgba(10, 132, 255, 0.25), inset 0 1px 0 rgba(255,255,255,0.28)"
              : "inset 0 1px 2px rgba(15, 27, 51, 0.08)",
            transition: "background 220ms cubic-bezier(0.32, 0.72, 0, 1), box-shadow 220ms ease",
            padding: 3,
            boxSizing: "border-box",
            display: "flex",
            alignItems: "center",
            justifyContent: checked ? "flex-end" : "flex-start",
          }}
        >
          <div
            style={{
              width: 20,
              height: 20,
              borderRadius: "50%",
              background: "#FFFFFF",
              boxShadow: "0 2px 7px rgba(15, 27, 51, 0.28)",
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

  const radarPeers = peers.slice(0, 8);
  const radarPositions = computeRadarPeerPositions(radarPeers.length);

  const handlePrimaryHeroAction = async () => {
    if (isWebLinkMode) {
      if (snapshot.staged_send_items.length > 0) {
        await p.onShareStagedToWeb();
      } else {
        await p.onPickAndStage(false, false, true);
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
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      {/* Showcase Royal Blue Hero Banner */}
      <section className="ns-glass-hero ns-hero-layout">
        <div style={{ display: "flex", flexDirection: "column", gap: 10, zIndex: 1 }}>
          <div
            style={{
              display: "inline-flex",
              alignItems: "center",
              gap: 6,
              alignSelf: "flex-start",
              padding: "4px 11px",
              borderRadius: 999,
              background: "rgba(8, 28, 86, 0.34)",
              color: "#FFFFFF",
              fontSize: 11.5,
              fontWeight: 700,
              letterSpacing: 0.2,
            }}
          >
            <span><LucideZap size={13} color={Candy.Lemon} /></span>
            <span>Encrypted LAN & Browser Share</span>
            {snapshot.staged_send_items.length > 0 && (
              <span>• {snapshot.staged_send_items.length} staged</span>
            )}
          </div>
          <h1
            style={{
              margin: 0,
              fontSize: 30,
              fontWeight: 800,
              letterSpacing: -0.9,
              lineHeight: 1.08,
            }}
          >
            Share Files Anywhere
          </h1>
          <p
            style={{
              margin: 0,
              fontSize: 13.5,
              opacity: 0.94,
              maxWidth: 480,
              lineHeight: 1.45,
            }}
          >
            Pick files or drop folders anywhere in the window for instant encrypted
            peer transfers or zero-install Web Share links.
          </p>
          <div style={{ display: "flex", flexWrap: "wrap", gap: 10, marginTop: 4 }}>
            <button
              className="ns-pressable"
              onClick={() => void handlePrimaryHeroAction()}
              style={{
                border: "none",
                borderRadius: 999,
                background: "#FFFFFF",
                color: Candy.InkBlue,
                padding: "11px 22px",
                fontSize: 13.5,
                fontWeight: 800,
                cursor: "pointer",
                boxShadow: "0 10px 24px rgba(8, 32, 92, 0.22)",
              }}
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
              onClick={() => p.onDispatch({ command: "enable_everyone_for_ten_minutes" })}
              style={{
                border: "1px solid rgba(255, 255, 255, 0.36)",
                borderRadius: 999,
                background: "rgba(8, 28, 86, 0.32)",
                color: "#FFFFFF",
                padding: "11px 18px",
                fontSize: 13.5,
                fontWeight: 700,
                cursor: "pointer",
                backdropFilter: "blur(10px)",
              }}
            >
              {snapshot.effective_visibility === "Everyone"
                ? `Open to Receive (${formatTimer(snapshot.visibility_timer_remaining_secs)})`
                : snapshot.effective_visibility === "ContactsOnly"
                ? "Receive: Trusted Only"
                : "Receive: Hidden"}
            </button>
            <button
              className="ns-pressable"
              onClick={() => p.onPickAndStage(true, !isWebLinkMode, isWebLinkMode)}
              style={{
                border: "1px solid rgba(255, 255, 255, 0.30)",
                borderRadius: 999,
                background: "rgba(8, 28, 86, 0.24)",
                color: "#FFFFFF",
                padding: "11px 18px",
                fontSize: 13,
                fontWeight: 700,
                cursor: "pointer",
              }}
            >
              + Folder
            </button>
          </div>
        </div>

        <div style={{ display: "grid", placeItems: "center", zIndex: 1 }}>
          <NexSendElephantMascot size={132} floating />
        </div>
      </section>

      {/* 4-Tile Quick Methods Bento */}
      <div className="ns-method-grid">
        {[
          {
            id: "folder",
            icon: <LucideFolderPlus size={18} />,
            watermark: <LucideFolderPlus size={56} />,
            title: "Send Folder",
            subtitle: "Stage an entire folder cleanly",
            tone: theme.tones.blue,
            active: snapshot.staged_send_items.length > 0,
            onClick: () => void p.onPickAndStage(true),
          },
          {
            id: "code",
            icon: <LucideHash size={18} />,
            watermark: <LucideHash size={56} />,
            title: "Manual / Code",
            subtitle: "Pair via IP:Port or short code",
            tone: theme.tones.lavender,
            active: false,
            onClick: () => p.onOpenModal({ type: "manual_connect" }),
          },
          {
            id: "qr",
            icon: <LucideQrCode size={18} />,
            watermark: <LucideQrCode size={56} />,
            title: "Scan / Show QR",
            subtitle: `Access code ${snapshot.browser_share.short_access_code}`,
            tone: theme.tones.ice,
            active: false,
            onClick: () => p.onOpenModal({ type: "qr_connect" }),
          },
          {
            id: "web",
            icon: <LucideGlobe size={18} />,
            watermark: <LucideGlobe size={56} />,
            title: "Web Link",
            subtitle: `${snapshot.browser_share.status} • Open Web Share`,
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
              boxShadow: theme.isDark
                ? `0 12px 26px rgba(0,0,0,0.34), inset 0 1px 0 ${tile.tone.edge}`
                : `0 10px 26px rgba(15,27,51,0.07), inset 0 1px 0 ${tile.tone.edge}`,
              padding: 16,
              textAlign: "start",
              cursor: "pointer",
              display: "grid",
              gap: 10,
              color: theme.textPrimary,
            }}
          >
            <span
              aria-hidden="true"
              style={{
                position: "absolute",
                insetInlineEnd: -6,
                top: -10,
                color: tile.tone.fg,
                opacity: theme.isDark ? 0.16 : 0.10,
                transform: "rotate(-12deg)",
                pointerEvents: "none",
                lineHeight: 1,
              }}
            >
              {tile.watermark}
            </span>
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", zIndex: 1 }}>
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: 12,
                  background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
                  border: `1px solid ${tile.tone.edge}`,
                  color: tile.tone.fg,
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 800,
                }}
              >
                {tile.icon}
              </div>
              {tile.active && (
                <span
                  style={{
                    fontSize: 10,
                    fontWeight: 800,
                    padding: "2px 8px",
                    borderRadius: 999,
                    background: Candy.Chip,
                    color: Candy.InkBlue,
                  }}
                >
                  Active
                </span>
              )}
            </div>
            <div style={{ zIndex: 1 }}>
              <div style={{ fontSize: 14.5, fontWeight: 800 }}>{tile.title}</div>
              <div style={{ fontSize: 11.5, color: theme.textMuted, lineHeight: 1.35, marginTop: 2 }}>
                {tile.subtitle}
              </div>
            </div>
          </button>
        ))}
      </div>

      {/* Quick Control Pills */}
      <div style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center" }}>
        <button
          className="ns-pressable"
          style={btnStyle(theme, "neutral")}
          onClick={() => p.onOpenModal({ type: "send_text", preselectedDeviceId: selectedPeer?.profile.device_id })}
        >
          Send Text / Link
        </button>
        <button
          className="ns-pressable"
          style={btnStyle(theme, snapshot.settings.quick_save_mode !== "Off" ? "soft" : "neutral")}
          onClick={() => p.onDispatch({ command: "set_quick_save_mode", mode: nextQuickSaveMode })}
        >
          Auto-Accept:{" "}
          {snapshot.settings.quick_save_mode === "Off"
            ? "Ask First"
            : snapshot.settings.quick_save_mode === "Favorites"
            ? "Trusted Favorites"
            : "All Nearby"}
        </button>
        <button
          className="ns-pressable"
          style={btnStyle(theme, sendMode !== "SingleRecipient" ? "soft" : "neutral")}
          onClick={() => p.onDispatch({ command: "set_send_mode", mode: nextSendMode })}
        >
          Send Mode:{" "}
          {sendMode === "SingleRecipient"
            ? "One Device"
            : sendMode === "MultipleRecipients"
            ? "Multiple Devices"
            : "Web Link"}
        </button>
        <button
          className="ns-pressable"
          style={btnStyle(theme, "neutral")}
          onClick={() =>
            p.onDispatch({
              command: "set_visibility_mode",
              mode:
                snapshot.effective_visibility === "Everyone"
                  ? "ContactsOnly"
                  : snapshot.effective_visibility === "ContactsOnly"
                  ? "Hidden"
                  : "Everyone",
            })
          }
        >
          Visibility:{" "}
          {snapshot.effective_visibility === "Everyone"
            ? "Everyone"
            : snapshot.effective_visibility === "ContactsOnly"
            ? "Trusted Only"
            : "Hidden"}
        </button>
      </div>

      {/* Main Two-Column Home Workspace */}
      <div className="ns-grid-home">
        {/* Left: Live Radar & Nearby Devices */}
        <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 14 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 16.5, fontWeight: 800 }}>Nearby Radar & Devices</div>
              <div style={{ fontSize: 12, color: theme.textMuted }}>
                {peers.length === 0
                  ? "No local peers detected yet — scan subnet or add manually"
                  : `${peers.length} device(s) live on ${snapshot.local_ips[0] ?? "LAN"}`}
              </div>
            </div>
            <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={p.onScanNetwork}>
              Scan Now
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
              <div style={{ fontSize: 12.5, fontWeight: 700, color: theme.accentText }}>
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
              <div style={{ fontSize: 12.5, fontWeight: 700, color: theme.accentText }}>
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
                  border: `1.5px solid ${theme.brandBlue}`,
                  animation: "nsRadarPulse 2.8s cubic-bezier(0.2, 0.7, 0.4, 1) infinite",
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
                    border: `1.5px dashed ${theme.brandBlue}`,
                    opacity: 0.28,
                    pointerEvents: "none",
                  }}
                />
              ))}
              <div
                style={{
                  width: 44,
                  height: 44,
                  borderRadius: "50%",
                  background: `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`,
                  color: "#FFFFFF",
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 800,
                  fontSize: 11,
                  zIndex: 2,
                  boxShadow: "0 8px 20px rgba(22, 99, 255, 0.35)",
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
                      border: isSelected ? `2px solid ${theme.brandBlue}` : `1px solid ${theme.borderSubtle}`,
                      background: isSelected ? theme.brandBlueSoft : theme.glassFrost,
                      color: theme.textPrimary,
                      borderRadius: 999,
                      padding: "3px 8px",
                      fontSize: 10.5,
                      fontWeight: 700,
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
                    fontWeight: 700,
                    padding: "2px 8px",
                    borderRadius: 999,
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
                    borderRadius: 18,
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
                        background: isSelected ? theme.brandBlueSoft : theme.bgCardAlt,
                        border: `1.5px solid ${isSelected ? theme.brandBlue : theme.borderSubtle}`,
                        borderRadius: 16,
                        padding: "10px 12px",
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                        gap: 10,
                        flexWrap: "wrap",
                      }}
                    >
                      <div style={{ display: "flex", alignItems: "center", gap: 9, minWidth: 0, flex: "1 1 160px" }}>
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
                              fontSize: 13.5,
                              fontWeight: 700,
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                              display: "flex",
                              alignItems: "center",
                              gap: 6,
                            }}
                          >
                            <span style={{ overflow: "hidden", textOverflow: "ellipsis" }}>
                              {peer.profile.display_name} {peer.is_favorite ? "★" : ""}
                            </span>
                            {peer.protocol_kind && peer.protocol_kind !== "NexSend" && (
                              <span
                                style={{
                                  fontSize: 10,
                                  fontWeight: 700,
                                  padding: "1px 6px",
                                  borderRadius: 999,
                                  background: theme.brandBlueSoft,
                                  color: theme.accentText,
                                  flexShrink: 0,
                                }}
                              >
                                {peer.protocol_kind}
                              </span>
                            )}
                          </div>
                          <div style={{ fontSize: 11, color: theme.textMuted }}>
                            {peer.profile.platform} • {peer.endpoints[0]?.address ?? "no IP"} •{" "}
                            {peer.trust_level} • {peer.connection_quality_label}
                          </div>
                        </button>
                      </div>
                      <div style={{ display: "flex", gap: 6, flexShrink: 0, flexWrap: "wrap" }}>
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() =>
                            p.onDispatch({
                              command: "set_peer_favorite",
                              device_id: peer.profile.device_id,
                              is_favorite: !peer.is_favorite,
                            })
                          }
                        >
                          {peer.is_favorite ? "Unstar" : "Star"}
                        </button>
                        {!isBlocked && peer.trust_level !== "MyDevice" && (
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "soft")}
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
                          style={btnStyle(theme, isBlocked ? "danger" : isTrusted ? "soft" : "neutral")}
                          onClick={() => {
                            const nextTrust = isBlocked ? "Unknown" : isTrusted ? "Blocked" : "Trusted";
                            void p.onDispatch({
                              command: "set_peer_trust",
                              device_id: peer.profile.device_id,
                              trust_level: nextTrust,
                            });
                          }}
                        >
                          {isBlocked
                            ? "Blocked"
                            : peer.trust_level === "MyDevice"
                            ? "MyDevice"
                            : isTrusted
                            ? "Trusted"
                            : "Trust"}
                        </button>
                        {!isBlocked && (
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "neutral")}
                            onClick={() => void p.onSyncFolderDelta?.(peer.profile.device_id)}
                          >
                            Sync Folder (Delta)
                          </button>
                        )}
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "primary", isBlocked)}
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
                    </div>
                  );
                })
              )}
            </div>
          </div>
        </div>

        {/* Right: Quick Pair Code & Accurate Status Recent Transfers Card */}
        <div style={{ display: "grid", gap: 14 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <div>
                <div style={{ fontSize: 15, fontWeight: 800 }}>Instant Pair Code</div>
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
                  style={btnStyle(theme, "soft")}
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
              <div style={{ fontSize: 15, fontWeight: 800 }}>Recent Transfers</div>
              <div style={{ display: "flex", gap: 6 }}>
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "soft")}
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
              <div style={{ display: "grid", gap: 7, maxHeight: 195, overflowY: "auto" }}>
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
                    <div
                      key={h.transfer_id}
                      style={{
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        gap: 10,
                        padding: "8px 11px",
                        borderRadius: 14,
                        background: theme.bgCardAlt,
                        border: `1px solid ${theme.borderSubtle}`,
                      }}
                    >
                      <div style={{ display: "flex", alignItems: "center", gap: 9, minWidth: 0 }}>
                        <div
                          aria-label={visual.label}
                          title={visual.detail ? `${visual.label}: ${visual.detail}` : visual.label}
                          style={{
                            width: 28,
                            height: 28,
                            borderRadius: 10,
                            background: badgeBg,
                            color: badgeFg,
                            display: "grid",
                            placeItems: "center",
                            fontWeight: 800,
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
                              fontWeight: 700,
                              overflow: "hidden",
                              textOverflow: "ellipsis",
                              whiteSpace: "nowrap",
                            }}
                          >
                            {h.file_names.join(", ") || "Transfer"}
                          </div>
                          <div style={{ fontSize: 11, color: theme.textMuted }}>
                            {visual.label} • {h.peer_display_name} • {formatBytes(h.total_bytes)}
                          </div>
                        </div>
                      </div>
                      <span
                        style={{
                          fontSize: 11,
                          fontWeight: 700,
                          color: theme.accentText,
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
                <div style={{ fontSize: 16.5, fontWeight: 800 }}>
                  My & Paired Devices ({pairedDevices.length})
                </div>
                <div style={{ fontSize: 12, color: theme.textMuted }}>
                  Persistent MyDevice & Trusted peers with live LAN/Relay status, folder delta sync, and offline auto-queue
                </div>
              </div>
              <button
                type="button"
                className="ns-pressable"
                style={btnStyle(theme, "soft")}
                onClick={() => p.onNavigateTab("connect")}
              >
                Cross-Network Wormhole →
              </button>
            </div>

            {pairedDevices.length === 0 ? (
              <div
                style={{
                  padding: "14px 16px",
                  borderRadius: 16,
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  fontSize: 12.5,
                  color: theme.textMuted,
                  lineHeight: 1.5,
                }}
              >
                No persistent paired devices saved yet. Click <b>Mark as My Device</b> or <b>Trust</b> on any
                nearby peer above to pin it here for 1-click delta folder sync, opt-in E2EE clipboard sync, and
                offline transfer queuing.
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
                        background: theme.bgCardAlt,
                        border: `1px solid ${isMyDevice ? theme.brandBlue : theme.borderSubtle}`,
                        borderRadius: 16,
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
                                fontWeight: 800,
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
                                fontWeight: 800,
                                padding: "2px 8px",
                                borderRadius: 999,
                                background: isMyDevice ? theme.brandBlueSoft : theme.bgPill,
                                color: isMyDevice ? theme.accentText : theme.textPrimary,
                              }}
                            >
                              {isMyDevice ? "MyDevice" : "Trusted"}
                            </span>
                            <span
                              style={{
                                fontSize: 10.5,
                                fontWeight: 800,
                                padding: "2px 8px",
                                borderRadius: 999,
                                background: entry.isOnline ? theme.okBg : theme.bgPill,
                                color: entry.isOnline ? theme.okText : theme.textMuted,
                              }}
                            >
                              {entry.statusLabel}
                            </span>
                          </div>
                          <div style={{ fontSize: 11.5, color: theme.textMuted, marginTop: 2 }}>
                            {entry.profile.platform}
                            {entry.endpointAddress ? ` • ${entry.endpointAddress}` : ""}
                            {" • "}
                            {id.slice(0, 12)}…
                          </div>
                        </div>
                      </div>

                      <div style={{ display: "flex", gap: 6, flexWrap: "wrap", justifyContent: "flex-end" }}>
                        {isMyDevice ? (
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
                        <button
                          type="button"
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() => void p.onSyncFolderDelta?.(id)}
                        >
                          Sync Folder (Delta)
                        </button>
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
      watermark: <LucideImage size={52} />,
      subtitle: "Images & RAW",
      tone: theme.tones.blue,
    },
    {
      name: "Videos",
      icon: <LucideFilm size={17} />,
      watermark: <LucideFilm size={52} />,
      subtitle: "Clips & movies",
      tone: theme.tones.lavender,
    },
    {
      name: "Audio",
      icon: <LucideHeadphones size={17} />,
      watermark: <LucideHeadphones size={52} />,
      subtitle: "Music & voice",
      tone: theme.tones.ice,
    },
    {
      name: "Documents",
      icon: <LucideFileText size={17} />,
      watermark: <LucideFileText size={52} />,
      subtitle: "PDF & office",
      tone: theme.tones.honey,
    },
    {
      name: "Apps",
      icon: <LucideLayoutGrid size={17} />,
      watermark: <LucideLayoutGrid size={52} />,
      subtitle: "Installers",
      tone: theme.tones.peach,
    },
    {
      name: "Archives",
      icon: <LucideFileArchive size={17} />,
      watermark: <LucideFileArchive size={52} />,
      subtitle: "ZIP, RAR & ZST",
      tone: theme.tones.blush,
    },
    {
      name: "Other",
      icon: <LucideSparkles size={17} />,
      watermark: <LucideSparkles size={52} />,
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

  // Lazy-load bounded image previews for visible raster images in Tauri runtime
  useEffect(() => {
    if (!isTauriRuntime()) return;
    let cancelled = false;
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
          if (!cancelled && url) {
            setPreviewUrls((prev) => ({ ...prev, [entry.path]: url }));
          }
        })
        .catch(() => {});
    }
    return () => {
      cancelled = true;
    };
  }, [visibleSlice]);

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

  const categoryBadgeTone = (rawCategory: string): string => {
    const norm = normalizeBrowseCategory(rawCategory);
    switch (norm) {
      case "Photos":
        return theme.tilePhotosFg;
      case "Videos":
        return theme.tileVideosFg;
      case "Audio":
        return theme.tileAudioFg;
      case "Documents":
        return theme.tileDocsFg;
      case "Apps":
        return theme.tileAppsFg;
      case "Archives":
        return theme.tileArchivedFg;
      default:
        return theme.accentText;
    }
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div style={{ minWidth: 0 }}>
          <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: -0.4 }}>Explore Downloads</h1>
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
            borderRadius: 16,
            padding: "10px 14px",
            fontSize: 12.5,
            fontWeight: 600,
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
              onClick={() => p.setSelectedCategory(active ? "All" : cat.name)}
              style={{
                background: cat.tone.bg,
                border: active
                  ? `2px solid ${cat.tone.fg}`
                  : `1px solid ${cat.tone.edge}`,
                boxShadow: active
                  ? `0 12px 28px rgba(10, 132, 255, 0.22), inset 0 1px 0 ${cat.tone.edge}`
                  : theme.isDark
                  ? `0 10px 24px rgba(0,0,0,0.32), inset 0 1px 0 ${cat.tone.edge}`
                  : `0 10px 24px rgba(15,27,51,0.07), inset 0 1px 0 ${cat.tone.edge}`,
                color: theme.textPrimary,
                padding: 15,
                textAlign: "start",
                cursor: "pointer",
                display: "grid",
                gap: 9,
              }}
            >
              <span
                aria-hidden="true"
                style={{
                  position: "absolute",
                  insetInlineEnd: -5,
                  top: -9,
                  color: cat.tone.fg,
                  opacity: theme.isDark ? 0.16 : 0.10,
                  transform: "rotate(-12deg)",
                  pointerEvents: "none",
                  lineHeight: 1,
                }}
              >
                {cat.watermark}
              </span>
              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", zIndex: 1 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 11,
                    background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
                    border: `1px solid ${cat.tone.edge}`,
                    color: cat.tone.fg,
                    display: "grid",
                    placeItems: "center",
                    fontWeight: 800,
                  }}
                >
                  {cat.icon}
                </div>
                {active && (
                  <span
                    style={{
                      width: 8,
                      height: 8,
                      borderRadius: "50%",
                      background: cat.tone.fg,
                      boxShadow: `0 0 0 2px ${theme.isDark ? "#0A0B1E" : "#FFFFFF"}`,
                    }}
                  />
                )}
              </div>
              <div style={{ zIndex: 1 }}>
                <div style={{ fontSize: 14.5, fontWeight: 800 }}>{cat.name}</div>
                <div style={{ fontSize: 11.5, color: theme.textMuted, marginTop: 2 }}>
                  {counts[cat.name] ?? 0} files • {cat.subtitle}
                </div>
              </div>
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
              boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.tones.lavender.edge}`,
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
                borderRadius: 12,
                background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
                border: `1px solid ${theme.tones.lavender.edge}`,
                color: theme.tones.lavender.fg,
                display: "grid",
                placeItems: "center",
              }}
            >
              <LucideLock size={17} />
            </div>
            <div>
              <div style={{ fontSize: 15, fontWeight: 800 }}>Safe Vault</div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
                PIN-protected ChaCha20-Poly1305 encrypted file storage
              </div>
            </div>
          </button>

          <button
            className="ns-bento-tile ns-pressable"
            onClick={() => p.onOpenModal({ type: "trash" })}
            style={{
              background: theme.tones.blush.bg,
              border: `1px solid ${theme.tones.blush.edge}`,
              boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.tones.blush.edge}`,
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
                borderRadius: 12,
                background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
                border: `1px solid ${theme.tones.blush.edge}`,
                color: theme.tones.blush.fg,
                display: "grid",
                placeItems: "center",
              }}
            >
              <LucideTrash2 size={17} />
            </div>
            <div>
              <div style={{ fontSize: 15, fontWeight: 800 }}>Trash & Restore</div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
                Recover moved downloads or empty permanently
              </div>
            </div>
          </button>
        </div>

        <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap", fontSize: 13.5, fontWeight: 700 }}>
            <span>Downloads Storage</span>
            <span style={{ color: theme.brandBlue }}>
              {p.storageReport
                ? `${formatBytes(p.storageReport.used_bytes)} / ${formatBytes(p.storageReport.total_bytes)}`
                : "Calculating..."}
            </span>
          </div>
          <div style={{ height: 10, borderRadius: 99, background: theme.bgPill, overflow: "hidden" }}>
            <div
              style={{
                width: `${usedPct}%`,
                height: "100%",
                background: `linear-gradient(90deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`,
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
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>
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
            <label style={{ display: "flex", alignItems: "center", gap: 6, fontSize: 12, color: theme.textMuted, fontWeight: 600 }}>
              <span>Sort:</span>
              <select
                className="ns-select ns-input"
                aria-label="Sort downloaded files"
                value={sortMode}
                onChange={(e) => setSortMode(e.target.value as BrowseSortMode)}
                style={{
                  borderRadius: 12,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "6px 10px",
                  fontSize: 12,
                  fontWeight: 600,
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
            <div style={{ fontSize: 12.5, fontWeight: 800, color: theme.accentText }}>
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
              borderRadius: 18,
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
                  borderRadius: 14,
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
                      borderRadius: 16,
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
                            borderRadius: 10,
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
                            borderRadius: 10,
                            background: theme.isDark ? "rgba(255,255,255,0.08)" : "rgba(255,255,255,0.82)",
                            border: `1px solid ${theme.borderSubtle}`,
                            color: categoryBadgeTone(normCat),
                            display: "grid",
                            placeItems: "center",
                            fontSize: 10,
                            fontWeight: 800,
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
                            fontWeight: 700,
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
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        onClick={() => void p.onRevealInFolder(file.path)}
                      >
                        Show in Folder
                      </button>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "primary")}
                        onClick={() => void p.onStagePaths([file.path])}
                      >
                        Stage
                      </button>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        onClick={() =>
                          setConfirmFileAction({ paths: [file.path], label: `"${file.name}"`, kind: "vault" })
                        }
                      >
                        Vault
                      </button>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "danger")}
                        onClick={() =>
                          setConfirmFileAction({ paths: [file.path], label: `"${file.name}"`, kind: "trash" })
                        }
                      >
                        Trash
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
            fontWeight: 700,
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
            fontWeight: 700,
            padding: "2px 8px",
            borderRadius: 999,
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
      <div style={{ height: 6, borderRadius: 999, background: theme.bgCardAlt, overflow: "hidden" }}>
        <div
          style={{
            width: `${pct}%`,
            height: "100%",
            borderRadius: 999,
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
        <span style={{ fontWeight: 700, color: theme.textPrimary }}>{pct}%</span>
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
        borderRadius: 16,
        padding: "10px 14px",
        display: "grid",
        gap: 8,
      }}
    >
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
        <div style={{ minWidth: 0 }}>
          <div style={{ fontSize: 13.5, fontWeight: 700 }}>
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

export function TransferScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [autoClearedIds, setAutoClearedIds] = useState<string[]>([]);
  const [historyFilter, setHistoryFilter] = useState<HistoryFilterMode>("all");
  const [historySearch, setHistorySearch] = useState("");
  const [expandedHistoryIds, setExpandedHistoryIds] = useState<string[]>([]);
  const [confirmClearHist, setConfirmClearHist] = useState(false);

  const retryableSet = new Set(p.retryableTransferIds);

  // Honor auto_close_when_done by clearing finished transfer cards after a brief completion beat
  useEffect(() => {
    if (!snapshot.settings.auto_close_when_done) {
      setAutoClearedIds([]);
      return;
    }
    const doneIds = snapshot.active_transfers
      .filter((t) => t.status === "Completed" && !autoClearedIds.includes(t.transfer_id))
      .map((t) => t.transfer_id);
    if (doneIds.length === 0) return;
    const timer = window.setTimeout(() => {
      setAutoClearedIds((prev) => [...new Set([...prev, ...doneIds])]);
    }, 3000);
    return () => window.clearTimeout(timer);
  }, [snapshot.active_transfers, snapshot.settings.auto_close_when_done, autoClearedIds]);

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
    return retryableSet.size === 0 ? true : retryableSet.has(transferId);
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", flexWrap: "wrap", gap: 10 }}>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: -0.4 }}>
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

      {/* Showcase Ocean Wave & Radial Ring Transfer Spotlight */}
      {primaryTransfer ? (
        <div
          className="ns-glass-card"
          style={{
            ...cardStyle(theme),
            position: "relative",
            overflow: "hidden",
            padding: "22px 24px 28px",
          }}
        >
          <OceanWaveFooter dark={theme.isDark} />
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
              <div style={{ fontSize: 18, fontWeight: 800 }}>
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
              <div style={{ fontSize: 12, color: theme.accentText, fontWeight: 700 }}>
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
              <div style={{ fontSize: 12, fontWeight: 700, color: theme.textMuted }}>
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
          <OceanWaveFooter dark={theme.isDark} />
          <div style={{ position: "relative", zIndex: 1 }}>
            <div style={{ fontSize: 17, fontWeight: 800 }}>Ready for High-Speed LAN Transfer</div>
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
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>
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
                    borderRadius: 14,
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
                      fontWeight: 700,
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
              <span style={{ fontSize: 15, fontWeight: 800 }}>
                Target Peer {isMulti ? "(Multi-Select)" : isWebLinkMode ? "(Web Link Mode)" : ""}
              </span>
              <div style={{ display: "flex", gap: 6 }}>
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
                <button
                  className="ns-pressable"
                  style={btnStyle(theme, "soft")}
                  onClick={() => p.onOpenModal({ type: "manual_connect" })}
                >
                  + IP / Code
                </button>
                {targetPeer && targetPeer.trust_level !== "Blocked" && (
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
                        borderRadius: 999,
                        padding: "7px 14px",
                        fontSize: 12.5,
                        fontWeight: 700,
                        cursor: isBlocked ? "not-allowed" : "pointer",
                        opacity: isBlocked ? 0.5 : 1,
                      }}
                    >
                      {isMulti ? (chosen ? "☑ " : "☐ ") : ""}
                      {peer.profile.display_name} ({peer.profile.platform})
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
            <div style={{ fontSize: 15, fontWeight: 800 }}>Queue Behavior</div>
            <SwitchToggle
              theme={theme}
              label="Auto-clear completed transfers"
              hint="Clears finished transfers from active view automatically after 3 seconds"
              checked={snapshot.settings.auto_close_when_done}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: snapshot.settings.speed_boost_enabled,
                  auto_close_when_done: checked,
                })
              }
            />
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
                  fontWeight: 700,
                  fontSize: 12,
                  cursor: "pointer",
                  padding: 0,
                }}
                onClick={() => p.onNavigateTab("utilities")}
              >
                Tune in Settings →
              </button>
            </div>
          </div>
        </div>
      </div>

      {/* Full Interactive Transfer History Section on TransferScreen */}
      <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
          <div>
            <div style={{ fontSize: 16.5, fontWeight: 800 }}>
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
              borderRadius: 12,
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
              borderRadius: 16,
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
                    borderRadius: 16,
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
                          borderRadius: 10,
                          background: badgeBg,
                          color: badgeFg,
                          display: "grid",
                          placeItems: "center",
                          fontWeight: 800,
                          fontSize: 13.5,
                          flexShrink: 0,
                        }}
                      >
                        {visual.icon}
                      </div>
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div
                          style={{
                            fontWeight: 700,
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
                              borderRadius: 10,
                              background: theme.glassFrost,
                              flexWrap: "wrap",
                            }}
                          >
                            <span
                              style={{
                                fontWeight: 600,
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
  const [wormholeCode, setWormholeCode] = useState("");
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
        <h1 style={{ fontSize: 22, fontWeight: 800, letterSpacing: -0.4, margin: 0 }}>
          {locStrings["connect.title"] ?? "Web Share & Cross-OS"}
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
            borderRadius: 22,
            background: theme.isDark ? "#0B1224" : "#FFFFFF",
            border: `1px solid ${theme.borderSubtle}`,
            display: "grid",
            placeItems: "center",
            boxShadow: theme.isDark ? "0 14px 30px rgba(0, 0, 0, 0.36)" : "0 10px 24px rgba(15, 23, 42, 0.08)",
          }}
        >
          <QrSvgPreview svg={p.qrSvg} size={146} />
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 10, minWidth: 0 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
            <div style={{ fontSize: 18, fontWeight: 800 }}>Web Share Link</div>
            <span
              style={{
                padding: "4px 10px",
                borderRadius: 999,
                fontSize: 12,
                fontWeight: 700,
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
                borderRadius: 14,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div style={{ minWidth: 0 }}>
                <div style={{ fontSize: 11, fontWeight: 800, color: theme.accentText }}>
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
            Scan this QR to open the portal directly (or scan from NexSend to pair natively). Exposed items:{" "}
            <b>{b.shared_items.length}</b>
          </div>
          {b.link_expired && (
            <div style={{ fontSize: 12, color: theme.dangerText, fontWeight: 700 }}>
              Current Web Share link expired or one-time download consumed. Change expiry or toggle server to refresh.
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              style={btnStyle(theme, "primary")}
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
                    borderRadius: 12,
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

      {/* Cross-Network Wormhole & E2EE Relay Panel */}
      <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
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
            <div style={{ fontSize: 16.5, fontWeight: 800 }}>
              Cross-Network Wormhole & E2EE Relay
            </div>
            <div style={{ fontSize: 12, color: theme.textMuted }}>
              End-to-end encrypted one-time Wormhole transfer across NATs and separate networks (ChaCha20-Poly1305)
            </div>
          </div>
          <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
            <span
              style={{
                padding: "4px 10px",
                borderRadius: 999,
                fontSize: 11.5,
                fontWeight: 700,
                background: snapshot.settings.enable_internet_relay_opt_in
                  ? theme.okBg
                  : theme.bgCardAlt,
                color: snapshot.settings.enable_internet_relay_opt_in
                  ? theme.okText
                  : theme.textMuted,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              {snapshot.settings.enable_internet_relay_opt_in
                ? `Relay Enabled (${snapshot.settings.relay_server_url || "Default"})`
                : "Relay Opt-In Disabled"}
            </span>
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => p.onNavigateTab("utilities")}
            >
              Relay Settings →
            </button>
          </div>
        </div>

        <div style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}>
          <input
            className="ns-input"
            aria-label="Wormhole code"
            value={wormholeCode}
            onChange={(e) => setWormholeCode(e.target.value)}
            placeholder="Enter or generate Wormhole code (e.g. 742-cobalt-falcon)"
            style={{
              flex: "1 1 240px",
              borderRadius: 12,
              border: `1px solid ${theme.borderSubtle}`,
              background: theme.bgCardAlt,
              color: theme.textPrimary,
              padding: "9px 12px",
              fontSize: 12.5,
            }}
          />
          <button
            type="button"
            className="ns-pressable"
            style={btnStyle(theme, "neutral")}
            onClick={() => setWormholeCode(generateWormholeCode())}
          >
            Generate Code
          </button>
          {wormholeCode.trim().length > 0 && (
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => p.onCopy(wormholeCode.trim(), "Wormhole code")}
            >
              Copy Code
            </button>
          )}
          <button
            type="button"
            className="ns-pressable"
            style={btnStyle(theme, "primary")}
            onClick={() => {
              const code = wormholeCode.trim() || generateWormholeCode();
              if (!wormholeCode.trim()) setWormholeCode(code);
              if (p.onSendStagedViaWormhole) {
                void p.onSendStagedViaWormhole(code);
              } else {
                void p.onDispatch({
                  command: "send_via_relay_wormhole",
                  wormhole_code: code,
                  paths: [],
                });
              }
            }}
          >
            {snapshot.staged_send_items.length > 0
              ? `Send Staged via Wormhole (${snapshot.staged_send_items.length})`
              : "Send Staged via Wormhole"}
          </button>
          <button
            type="button"
            className="ns-pressable"
            style={btnStyle(theme, "soft")}
            onClick={() => {
              const trimmed = wormholeCode.trim();
              if (trimmed.length < 4) {
                p.onNotify("Enter the sender's Wormhole code (4+ characters) to receive.");
                return;
              }
              void p.onDispatch({
                command: "receive_via_relay_wormhole",
                wormhole_code: trimmed,
              });
            }}
          >
            Receive via Wormhole
          </button>
        </div>
      </div>

      {/* Group Room File Sharing + Masked Web Access Security */}
      <div className="ns-grid-2col">
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 15.5, fontWeight: 800, marginBottom: 4 }}>Local LAN Group Room</div>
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
                      borderRadius: 999,
                      padding: "4px 10px",
                      fontSize: 11.5,
                      fontWeight: 700,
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
                        borderRadius: 10,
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
                    borderRadius: 12,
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
                  borderRadius: 12,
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
              <button type="submit" className="ns-pressable" style={btnStyle(theme, "primary")}>
                Join / Create
              </button>
            </form>
          )}
        </div>

        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 15.5, fontWeight: 800, marginBottom: 10 }}>Web Access & Link Security</div>
          <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13 }}>
              <label htmlFor="ns-web-expiry" style={{ fontWeight: 600 }}>Expiry</label>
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
                  borderRadius: 12,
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
                      borderRadius: 12,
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
                  <div style={{ fontSize: 11.5, color: theme.accentText, fontWeight: 700 }}>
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
  const [pairDropUrlInput, setPairDropUrlInput] = useState(
    () => snapshot.settings.pairdrop_server_url ?? "https://pairdrop.net",
  );
  const [pdPairKeyInput, setPdPairKeyInput] = useState("");
  const [pdPublicRoomInput, setPdPublicRoomInput] = useState("");

  useEffect(() => {
    setUploadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_upload_bytes_per_sec));
    setDownloadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_download_bytes_per_sec));
  }, [snapshot.settings.max_upload_bytes_per_sec, snapshot.settings.max_download_bytes_per_sec]);

  useEffect(() => {
    setRelayUrlInput(snapshot.settings.relay_server_url ?? "");
  }, [snapshot.settings.relay_server_url]);

  useEffect(() => {
    setLsPinInput(snapshot.settings.localsend_pin ?? "");
  }, [snapshot.settings.localsend_pin]);

  useEffect(() => {
    setPairDropUrlInput(snapshot.settings.pairdrop_server_url ?? "https://pairdrop.net");
  }, [snapshot.settings.pairdrop_server_url]);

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
      <h1 style={{ fontSize: 22, fontWeight: 800, letterSpacing: -0.4, margin: 0 }}>
        {locStrings["nav.settings"] ?? "Toolbox & Settings"}
      </h1>

      {/* 3-Card Honest Desktop Utility Bento Grid */}
      <div className="ns-utility-bento-grid">
        <button
          className="ns-bento-tile ns-pressable"
          onClick={() => p.onOpenModal({ type: "lan_config" })}
          style={{
            background: theme.tones.ice.bg,
            border: `1px solid ${theme.tones.ice.edge}`,
            boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.tones.ice.edge}`,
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
              borderRadius: 12,
              background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
              border: `1px solid ${theme.tones.ice.edge}`,
              color: theme.tones.ice.fg,
              display: "grid",
              placeItems: "center",
            }}
          >
            <LucideSlidersHorizontal size={17} />
          </div>
          <div>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>LAN Share & Ports</div>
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
            boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.tones.lavender.edge}`,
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
              borderRadius: 12,
              background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
              border: `1px solid ${theme.tones.lavender.edge}`,
              color: theme.tones.lavender.fg,
              display: "grid",
              placeItems: "center",
            }}
          >
            <LucideCompass size={17} />
          </div>
          <div>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>Network Diagnostics</div>
            <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
              Check TCP/UDP sockets, firewall rule & LAN health
            </div>
          </div>
        </button>

        <button
          className="ns-bento-tile ns-pressable"
          onClick={() => void p.onCleanTempFiles()}
          style={{
            background: theme.tones.blue.bg,
            border: `1px solid ${theme.tones.blue.edge}`,
            boxShadow: `${theme.shadowCard}, inset 0 1px 0 ${theme.tones.blue.edge}`,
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
              borderRadius: 12,
              background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.86)",
              border: `1px solid ${theme.tones.blue.edge}`,
              color: theme.tones.blue.fg,
              display: "grid",
              placeItems: "center",
            }}
          >
            <LucideSparkles size={17} />
          </div>
          <div>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>Clean Incomplete / Temp Files</div>
            <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
              Sweep orphaned .part chunks, resume journals & paste cache
              {p.storageReport?.part_files_bytes
                ? ` (${formatBytes(p.storageReport.part_files_bytes)} detected)`
                : ""}
            </div>
          </div>
        </button>
      </div>

      {/* Grouped Frosted Settings Cards */}
      <div className="ns-grid-2col">
        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>Security, Speed & Bandwidth</div>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                padding: "10px 12px",
                borderRadius: 16,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 700 }}>End-to-End Encryption (ChaCha20-Poly1305)</div>
                <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                  All LAN transfers and shared rooms are authenticated and encrypted automatically
                </div>
              </div>
              <span
                style={{
                  background: theme.okBg,
                  color: theme.okText,
                  borderRadius: 999,
                  padding: "4px 10px",
                  fontSize: 11,
                  fontWeight: 800,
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
                borderRadius: 16,
                padding: 12,
                display: "grid",
                gap: 10,
              }}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                <div style={{ fontSize: 13, fontWeight: 700 }}>Bandwidth Limits (QoS)</div>
                <span style={{ fontSize: 11.5, color: theme.textMuted }}>
                  Leave blank or 0 for Unlimited
                </span>
              </div>
              <div className="ns-split-2col">
                <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 600 }}>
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
                      borderRadius: 10,
                      border: `1px solid ${theme.borderSubtle}`,
                      background: theme.glassFrost,
                      color: theme.textPrimary,
                      padding: "7px 10px",
                      fontSize: 12.5,
                    }}
                  />
                </label>
                <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 600 }}>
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
                      borderRadius: 10,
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

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
              <div style={{ fontSize: 15.5, fontWeight: 800 }}>Save Folder, Storage & Cleanup</div>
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
                borderRadius: 12,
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
              <div style={{ fontSize: 12.5, fontWeight: 700, marginBottom: 7 }}>Duplicate-file conflict policy</div>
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
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, alignContent: "start" }}>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>
              {locStrings["settings.theme"] ?? "Appearance, Language & Identity"}
            </div>

            {/* Multi-Language UI & RTL Selector */}
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                padding: "10px 12px",
                borderRadius: 16,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                flexWrap: "wrap",
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 700 }}>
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
                  borderRadius: 12,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.glassFrost,
                  color: theme.textPrimary,
                  padding: "7px 12px",
                  fontSize: 12.5,
                  fontWeight: 700,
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
              <div style={{ fontSize: 12.5, fontWeight: 700, marginBottom: 7 }}>Theme</div>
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

            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                gap: 10,
                padding: "10px 12px",
                borderRadius: 16,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                flexWrap: "wrap",
              }}
            >
              <div>
                <div style={{ fontSize: 13, fontWeight: 700 }}>Device Cryptographic Keypair</div>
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

          {/* Clipboard Sync, LocalSend v2 & Cross-Network Relay Card */}
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>
              Clipboard Sync, Relay & Interoperability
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
                  pin: lsPinInput.trim() || null,
                })
              }
            />

            {snapshot.settings.enable_localsend_compat && (
              <div
                style={{
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  borderRadius: 14,
                  padding: 10,
                  display: "flex",
                  gap: 8,
                  alignItems: "center",
                  flexWrap: "wrap",
                }}
              >
                <span style={{ fontSize: 11.5, color: theme.textMuted, fontWeight: 600 }}>
                  Optional LocalSend PIN:
                </span>
                <input
                  className="ns-input"
                  placeholder="Blank = no PIN"
                  value={lsPinInput}
                  onChange={(e) => setLsPinInput(e.target.value.slice(0, 32))}
                  style={{
                    flex: "1 1 120px",
                    borderRadius: 10,
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.glassFrost,
                    color: theme.textPrimary,
                    padding: "6px 10px",
                    fontSize: 12,
                  }}
                />
                <button
                  type="button"
                  className="ns-pressable"
                  style={btnStyle(theme, "soft")}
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
                    }`
                  : "Discover and transfer files directly with PairDrop web and mobile users"
              }
              checked={Boolean(snapshot.settings.enable_pairdrop_compat)}
              onChange={(checked) =>
                void p.onDispatch({
                  command: "set_pairdrop_compat",
                  enabled: checked,
                  server_url: pairDropUrlInput.trim() || "https://pairdrop.net",
                })
              }
            />

            {snapshot.settings.enable_pairdrop_compat && (
              <div
                style={{
                  background: theme.bgCardAlt,
                  border: `1px solid ${theme.borderSubtle}`,
                  borderRadius: 16,
                  padding: 12,
                  display: "grid",
                  gap: 8,
                }}
              >
                {snapshot.pairdrop_status?.last_error && (
                  <div style={{ fontSize: 11.5, color: "#ef4444", fontWeight: 600 }}>
                    {snapshot.pairdrop_status.last_error}
                  </div>
                )}
                <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                  <input
                    className="ns-input"
                    aria-label="PairDrop Server URL"
                    placeholder="https://pairdrop.net"
                    value={pairDropUrlInput}
                    onChange={(e) => setPairDropUrlInput(e.target.value)}
                    style={{
                      flex: "1 1 200px",
                      borderRadius: 10,
                      border: `1px solid ${theme.borderSubtle}`,
                      background: theme.glassFrost,
                      color: theme.textPrimary,
                      padding: "6px 10px",
                      fontSize: 12,
                    }}
                  />
                  <button
                    type="button"
                    className="ns-pressable"
                    style={btnStyle(theme, "soft")}
                    onClick={() =>
                      void p.onDispatch({
                        command: "set_pairdrop_compat",
                        enabled: true,
                        server_url: pairDropUrlInput.trim() || "https://pairdrop.net",
                      })
                    }
                  >
                    Connect
                  </button>
                </div>

                <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                  {snapshot.pairdrop_status?.active_pair_key ? (
                    <>
                      <span style={{ fontSize: 12, fontWeight: 700, color: theme.accentText }}>
                        Pair Code: {snapshot.pairdrop_status.active_pair_key}
                      </span>
                      <button
                        type="button"
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        onClick={() => void p.onDispatch({ command: "pairdrop_cancel_pair" })}
                      >
                        Cancel Key
                      </button>
                    </>
                  ) : (
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "soft")}
                      onClick={() => void p.onDispatch({ command: "pairdrop_initiate_pair" })}
                    >
                      Pair New Device ({snapshot.pairdrop_status?.paired_room_count ?? 0} paired)
                    </button>
                  )}
                  <input
                    className="ns-input"
                    placeholder="6-digit key"
                    value={pdPairKeyInput}
                    onChange={(e) => setPdPairKeyInput(e.target.value.replace(/\D/g, "").slice(0, 6))}
                    style={{
                      width: 105,
                      borderRadius: 10,
                      border: `1px solid ${theme.borderSubtle}`,
                      background: theme.glassFrost,
                      color: theme.textPrimary,
                      padding: "6px 10px",
                      fontSize: 12,
                    }}
                  />
                  <button
                    type="button"
                    className="ns-pressable"
                    style={btnStyle(theme, "neutral")}
                    disabled={pdPairKeyInput.length !== 6}
                    onClick={() => {
                      const code = pdPairKeyInput;
                      setPdPairKeyInput("");
                      void p.onDispatch({ command: "pairdrop_join_pair_key", pair_key: code });
                    }}
                  >
                    Join Key
                  </button>
                </div>

                <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
                  {snapshot.pairdrop_status?.public_room_id ? (
                    <>
                      <span style={{ fontSize: 12, fontWeight: 700, color: theme.accentText }}>
                        Public Room: {snapshot.pairdrop_status.public_room_id}
                      </span>
                      <button
                        type="button"
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        onClick={() => void p.onDispatch({ command: "pairdrop_leave_public_room" })}
                      >
                        Leave Room
                      </button>
                    </>
                  ) : (
                    <>
                      <button
                        type="button"
                        className="ns-pressable"
                        style={btnStyle(theme, "soft")}
                        onClick={() =>
                          void p.onDispatch({ command: "pairdrop_join_public_room", room_id: null })
                        }
                      >
                        Create Public Room
                      </button>
                      <input
                        className="ns-input"
                        placeholder="5-char room"
                        value={pdPublicRoomInput}
                        onChange={(e) =>
                          setPdPublicRoomInput(
                            e.target.value.toLowerCase().replace(/[^a-z]/g, "").slice(0, 5),
                          )
                        }
                        style={{
                          width: 105,
                          borderRadius: 10,
                          border: `1px solid ${theme.borderSubtle}`,
                          background: theme.glassFrost,
                          color: theme.textPrimary,
                          padding: "6px 10px",
                          fontSize: 12,
                        }}
                      />
                      <button
                        type="button"
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        disabled={pdPublicRoomInput.length !== 5}
                        onClick={() => {
                          const code = pdPublicRoomInput;
                          setPdPublicRoomInput("");
                          void p.onDispatch({ command: "pairdrop_join_public_room", room_id: code });
                        }}
                      >
                        Join Room
                      </button>
                    </>
                  )}
                </div>
              </div>
            )}

            <SwitchToggle
              theme={theme}
              label="Enable E2EE Internet Relay (Opt-In)"
              hint="Allow encrypted cross-network Wormhole & MyDevice relay transfers when off-LAN"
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
                borderRadius: 16,
                padding: 12,
                display: "grid",
                gap: 8,
              }}
            >
              <label style={{ display: "grid", gap: 4, fontSize: 11.5, color: theme.textMuted, fontWeight: 600 }}>
                <span>Relay Server Endpoint (e.g. 127.0.0.1:53325 or custom self-hosted relay)</span>
                <input
                  className="ns-input"
                  aria-label="Relay server URL"
                  placeholder="127.0.0.1:53325"
                  value={relayUrlInput}
                  onChange={(e) => setRelayUrlInput(e.target.value)}
                  style={{
                    borderRadius: 10,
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

          <div className="ns-glass-card" style={cardStyle(theme)}>
            <div style={{ fontSize: 15.5, fontWeight: 800, marginBottom: 10 }}>
              My & Paired / Blocked Peers ({filteredPeers.length})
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
                        background: theme.bgCardAlt,
                        border: `1px solid ${isMyDevice ? theme.brandBlue : theme.borderSubtle}`,
                        borderRadius: 14,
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
                            fontWeight: 700,
                            overflow: "hidden",
                            textOverflow: "ellipsis",
                            whiteSpace: "nowrap",
                          }}
                        >
                          {rec.profile.display_name} ({rec.trust_level})
                        </div>
                        <div style={{ color: theme.textMuted }}>
                          {rec.profile.platform} • {!isBlocked ? `${liveStatus.statusLabel} • ` : ""}
                          {id.slice(0, 12)}…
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

          <div
            className="ns-glass-card"
            style={{
              ...cardStyle(theme),
              display: "flex",
              justifyContent: "space-between",
              alignItems: "center",
              gap: 12,
              flexWrap: "wrap",
            }}
          >
            <div>
              <div style={{ fontSize: 14.5, fontWeight: 800 }}>
                Transfer History ({snapshot.history.length})
              </div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 2 }}>
                View, filter, retry, or reveal multi-file transfers in Transfers & History
              </div>
            </div>
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "soft")}
              onClick={() => p.onNavigateTab("transfer")}
            >
              Open Transfers & History →
            </button>
          </div>
        </div>
      </div>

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
            <div style={{ fontSize: 16, fontWeight: 800, letterSpacing: -0.3 }}>NexSend</div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginTop: 2 }}>
              Version 0.1.0 • Encrypted Cross-Platform LAN & Web Share
            </div>
          </div>
        </div>
        <div style={{ fontSize: 11.5, color: theme.textMuted, fontWeight: 600 }}>
          ChaCha20-Poly1305 • Ed25519 Identity • Local Discovery
        </div>
      </div>
    </div>
  );
}
