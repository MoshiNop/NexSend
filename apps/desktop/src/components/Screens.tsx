import React, { useEffect, useState } from "react";
import {
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  SaveLocationRules,
  ThemePreference,
} from "../bridge";
import type { TabId } from "../App";
import { DesktopTheme, formatBytes, formatClock, formatEta, formatTimer } from "../theme";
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
  searchQuery: string;
  setSearchQuery: (q: string) => void;
  selectedPeerId: string;
  setSelectedPeerId: (id: string) => void;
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
  onScanNetwork: () => Promise<void>;
  onCopy: (value: string, label: string) => void;
  onOpenDownloads: () => Promise<void>;
  onOpenFile: (path: string) => Promise<void>;
  onRevealInFolder: (path: string) => Promise<void>;
  onPickDownloadFolder: () => Promise<void>;
  onUpdateSaveRules: (rules: SaveLocationRules) => Promise<void>;
  onRunDiagnostics: () => void;
  onVaultLockPath: (path: string) => Promise<void>;
  onTrashMovePath: (path: string) => Promise<void>;
  onCloneDownloads: () => Promise<void>;
  onNotify: (msg: string) => void;
}

function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.glassBg,
    border: `1px solid ${theme.borderSubtle}`,
    borderRadius: 24,
    padding: 18,
    color: theme.textPrimary,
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
      border: "transparent",
    },
    neutral: {
      bg: theme.bgCardAlt,
      fg: theme.textPrimary,
      border: theme.borderSubtle,
    },
    danger: {
      bg: theme.dangerBg,
      fg: theme.dangerText,
      border: "rgba(239, 68, 68, 0.22)",
    },
    soft: {
      bg: theme.brandBlueSoft,
      fg: theme.accentText,
      border: "rgba(59, 130, 246, 0.24)",
    },
  }[tone];
  return {
    border: `1px solid ${map.border}`,
    borderRadius: 14,
    padding: "8px 14px",
    fontSize: 12.5,
    fontWeight: 700,
    background: map.bg,
    color: map.fg,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.5 : 1,
    whiteSpace: "nowrap",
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
        borderRadius: 16,
        background: theme.bgCardAlt,
        border: `1px solid ${theme.borderSubtle}`,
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
            width: 44,
            height: 24,
            margin: 0,
            cursor: "pointer",
          }}
        />
        <div
          className="ns-switch-track"
          style={{
            width: 44,
            height: 24,
            borderRadius: 999,
            background: checked ? theme.brandBlue : theme.bgPill,
            transition: "background-color 220ms cubic-bezier(0.32, 0.72, 0, 1)",
            padding: 3,
            boxSizing: "border-box",
            display: "flex",
            alignItems: "center",
            justifyContent: checked ? "flex-end" : "flex-start",
          }}
        >
          <div
            style={{
              width: 18,
              height: 18,
              borderRadius: "50%",
              background: "#FFFFFF",
              boxShadow: "0 2px 6px rgba(15, 27, 51, 0.25)",
            }}
          />
        </div>
      </div>
    </label>
  );
}

export function StartScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const peers = snapshot.nearby_devices.filter((d) =>
    p.searchQuery.trim()
      ? d.profile.display_name.toLowerCase().includes(p.searchQuery.toLowerCase()) ||
        d.endpoints.some((e) => e.address.includes(p.searchQuery))
      : true,
  );
  const selectedPeer =
    peers.find((d) => d.profile.device_id === p.selectedPeerId) ?? peers[0] ?? null;

  const nextQuickSaveMode =
    snapshot.settings.quick_save_mode === "Off"
      ? "Favorites"
      : snapshot.settings.quick_save_mode === "Favorites"
      ? "On"
      : "Off";

  const nextSendMode =
    snapshot.settings.send_mode === "SingleRecipient"
      ? "MultipleRecipients"
      : snapshot.settings.send_mode === "MultipleRecipients"
      ? "ShareViaLink"
      : "SingleRecipient";

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      {/* Showcase Royal Blue Hero Banner */}
      <section
        className="ns-glass-hero"
        style={{
          padding: "24px 28px",
          display: "grid",
          gridTemplateColumns: "minmax(0, 1fr) auto",
          gap: 18,
          alignItems: "center",
        }}
      >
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
            <span>⚡ Encrypted LAN & Browser Share</span>
            {snapshot.staged_send_items.length > 0 && (
              <span>• {snapshot.staged_send_items.length} staged</span>
            )}
          </div>
          <h1
            style={{
              margin: 0,
              fontSize: 28,
              fontWeight: 800,
              letterSpacing: -0.7,
              lineHeight: 1.12,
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
              onClick={() => {
                if (snapshot.staged_send_items.length > 0) {
                  p.onNavigateTab("transfer");
                } else {
                  void p.onPickAndStage(false);
                }
              }}
              style={{
                border: "none",
                borderRadius: 16,
                background: "#FFFFFF",
                color: "#1554D9",
                padding: "11px 20px",
                fontSize: 13.5,
                fontWeight: 800,
                cursor: "pointer",
                boxShadow: "0 10px 24px rgba(8, 32, 92, 0.22)",
              }}
            >
              {snapshot.staged_send_items.length > 0
                ? `Review & Send (${snapshot.staged_send_items.length})`
                : "Select Files to Send"}
            </button>
            <button
              className="ns-pressable"
              onClick={() => p.onDispatch({ command: "enable_everyone_for_ten_minutes" })}
              style={{
                border: "1px solid rgba(255, 255, 255, 0.36)",
                borderRadius: 16,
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
              onClick={() => p.onPickAndStage(true)}
              style={{
                border: "1px solid rgba(255, 255, 255, 0.30)",
                borderRadius: 16,
                background: "rgba(8, 28, 86, 0.24)",
                color: "#FFFFFF",
                padding: "11px 16px",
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
          <NexSendElephantMascot size={140} floating />
        </div>
      </section>

      {/* 4-Tile Quick Methods Bento */}
      <div className="ns-method-grid">
        {[
          {
            id: "folder",
            glyph: "📁",
            title: "Send Folder",
            subtitle: "Stage an entire folder cleanly",
            fg: theme.tilePhotosFg,
            bg: theme.isAmoled
              ? "linear-gradient(180deg, rgba(16,16,20,0.96), rgba(10,10,12,0.94))"
              : theme.isDark
              ? "linear-gradient(180deg, rgba(25,43,82,0.92), rgba(18,31,60,0.88))"
              : "linear-gradient(180deg, #E8F1FF, #D6E7FF)",
            active: snapshot.staged_send_items.length > 0,
            onClick: () => void p.onPickAndStage(true),
          },
          {
            id: "code",
            glyph: "#",
            title: "Manual / Code",
            subtitle: "Pair via IP:Port or short code",
            fg: theme.tileVideosFg,
            bg: theme.isAmoled
              ? "linear-gradient(180deg, rgba(16,16,20,0.96), rgba(10,10,12,0.94))"
              : theme.isDark
              ? "linear-gradient(180deg, rgba(33,36,77,0.92), rgba(23,26,56,0.88))"
              : "linear-gradient(180deg, #EFEAFF, #E1D8FF)",
            active: false,
            onClick: () => p.onOpenModal({ type: "manual_connect" }),
          },
          {
            id: "qr",
            glyph: "⊞",
            title: "Scan / Show QR",
            subtitle: `Access code ${snapshot.browser_share.short_access_code}`,
            fg: theme.tileAudioFg,
            bg: theme.isAmoled
              ? "linear-gradient(180deg, rgba(16,16,20,0.96), rgba(10,10,12,0.94))"
              : theme.isDark
              ? "linear-gradient(180deg, rgba(19,51,58,0.92), rgba(14,38,43,0.88))"
              : "linear-gradient(180deg, #E2F8F5, #CDF0EC)",
            active: false,
            onClick: () => p.onOpenModal({ type: "qr_connect" }),
          },
          {
            id: "web",
            glyph: "↗",
            title: "Web Link",
            subtitle: `${snapshot.browser_share.status} • Copy portal URL`,
            fg: theme.tileAppsFg,
            bg: theme.isAmoled
              ? "linear-gradient(180deg, rgba(16,16,20,0.96), rgba(10,10,12,0.94))"
              : theme.isDark
              ? "linear-gradient(180deg, rgba(51,38,32,0.92), rgba(38,28,23,0.88))"
              : "linear-gradient(180deg, #FFF0E6, #FFE2CF)",
            active: snapshot.browser_share.status === "Running",
            onClick: () => p.onCopy(snapshot.browser_share.url, "Browser Share URL"),
          },
        ].map((tile) => (
          <button
            key={tile.id}
            className="ns-bento-tile ns-pressable"
            onClick={tile.onClick}
            style={{
              background: tile.bg,
              border: `1px solid ${
                theme.isDark ? "rgba(255,255,255,0.16)" : "rgba(255,255,255,0.82)"
              }`,
              boxShadow: theme.isDark
                ? "0 10px 26px rgba(0,0,0,0.32), inset 0 1px 0 rgba(255,255,255,0.14)"
                : "0 10px 26px rgba(18,62,160,0.08), inset 0 1px 0 rgba(255,255,255,0.9)",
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
                fontSize: 56,
                fontWeight: 900,
                color: tile.fg,
                opacity: theme.isDark ? 0.2 : 0.13,
                transform: "rotate(-12deg)",
                pointerEvents: "none",
                lineHeight: 1,
              }}
            >
              {tile.glyph}
            </span>
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", zIndex: 1 }}>
              <div
                style={{
                  width: 36,
                  height: 36,
                  borderRadius: 12,
                  background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.82)",
                  border: `1px solid ${
                    theme.isDark ? "rgba(255,255,255,0.18)" : "rgba(255,255,255,0.95)"
                  }`,
                  color: tile.fg,
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 800,
                  fontSize: 16,
                }}
              >
                {tile.glyph}
              </div>
              {tile.active && (
                <span
                  style={{
                    fontSize: 10,
                    fontWeight: 800,
                    padding: "2px 7px",
                    borderRadius: 999,
                    background: theme.isDark ? "rgba(255,255,255,0.14)" : "rgba(255,255,255,0.88)",
                    color: tile.fg,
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
          style={btnStyle(theme, "neutral")}
          onClick={() => p.onDispatch({ command: "set_send_mode", mode: nextSendMode })}
        >
          Send Mode:{" "}
          {snapshot.settings.send_mode === "SingleRecipient"
            ? "One Device"
            : snapshot.settings.send_mode === "MultipleRecipients"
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
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10 }}>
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

          <div className="ns-grid-home-radar">
            {/* Animated Concentric Radar */}
            <div
              style={{
                position: "relative",
                height: 210,
                borderRadius: 20,
                background: theme.bgCardAlt,
                border: `1px solid ${theme.borderSubtle}`,
                overflow: "hidden",
                display: "grid",
                placeItems: "center",
              }}
            >
              <div
                style={{
                  position: "absolute",
                  width: 190,
                  height: 190,
                  borderRadius: "50%",
                  border: `1.5px solid ${theme.brandBlue}`,
                  animation: "nsRadarPulse 2.8s cubic-bezier(0.2, 0.7, 0.4, 1) infinite",
                  pointerEvents: "none",
                }}
              />
              {[168, 118, 70].map((d) => (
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
                  width: 48,
                  height: 48,
                  borderRadius: "50%",
                  background: `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`,
                  color: "#FFFFFF",
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 800,
                  fontSize: 11.5,
                  zIndex: 2,
                  boxShadow: "0 8px 20px rgba(22, 99, 255, 0.35)",
                }}
              >
                YOU
              </div>
              {peers.slice(0, 6).map((peer, idx) => {
                const angle =
                  (idx / Math.max(1, Math.min(peers.length, 6))) * Math.PI * 2 - Math.PI / 3;
                const r = 64;
                const x = Math.cos(angle) * r;
                const y = Math.sin(angle) * r;
                const active = selectedPeer?.profile.device_id === peer.profile.device_id;
                return (
                  <button
                    key={peer.profile.device_id}
                    className="ns-pressable"
                    onClick={() => p.setSelectedPeerId(peer.profile.device_id)}
                    title={`${peer.profile.display_name} (${peer.endpoints[0]?.address ?? ""})`}
                    style={{
                      position: "absolute",
                      transform: `translate(${x}px, ${y}px)`,
                      border: active ? `2px solid ${theme.brandBlue}` : `1px solid ${theme.borderSubtle}`,
                      background: theme.glassFrost,
                      color: theme.textPrimary,
                      borderRadius: 999,
                      padding: "4px 9px",
                      fontSize: 11,
                      fontWeight: 700,
                      cursor: "pointer",
                      zIndex: 3,
                      maxWidth: 92,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                      boxShadow: theme.shadowCard,
                    }}
                  >
                    {peer.profile.display_name}
                  </button>
                );
              })}
              {peers.length > 6 && (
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
                  +{peers.length - 6} more
                </div>
              )}
            </div>

            {/* Discovered Peers List */}
            <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 225, overflowY: "auto" }}>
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
                  const isSelected = selectedPeer?.profile.device_id === peer.profile.device_id;
                  const isTrusted =
                    peer.trust_level === "Trusted" || peer.trust_level === "MyDevice";
                  const isBlocked = peer.trust_level === "Blocked";
                  return (
                    <div
                      key={peer.profile.device_id}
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
                      <button
                        type="button"
                        onClick={() => p.setSelectedPeerId(peer.profile.device_id)}
                        aria-pressed={isSelected}
                        style={{
                          minWidth: 0,
                          flex: "1 1 160px",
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
                          }}
                        >
                          {peer.profile.display_name} {peer.is_favorite ? "★" : ""}
                        </div>
                        <div style={{ fontSize: 11, color: theme.textMuted }}>
                          {peer.profile.platform} • {peer.endpoints[0]?.address ?? "no IP"} •{" "}
                          {peer.trust_level} • {peer.connection_quality_label}
                        </div>
                      </button>
                      <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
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
                          {isBlocked ? "Blocked" : isTrusted ? "Trusted" : "Trust"}
                        </button>
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "primary", isBlocked)}
                          disabled={isBlocked}
                          onClick={() => void p.onSendStagedToPeer(peer.profile.device_id)}
                        >
                          {snapshot.staged_send_items.length > 0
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

        {/* Right: Quick Pair Code & Recent Transfers Card */}
        <div style={{ display: "grid", gap: 14 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <div>
                <div style={{ fontSize: 15, fontWeight: 800 }}>Instant Pair Code</div>
                <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                  Enter on Web Share or mobile
                </div>
              </div>
              <button
                className="ns-pressable"
                style={btnStyle(theme, "soft")}
                onClick={() => p.onOpenModal({ type: "qr_connect" })}
              >
                Show QR
              </button>
            </div>
            <div style={{ display: "flex", justifyContent: "center", padding: "6px 0" }}>
              <SegmentedCodeStrip
                code={snapshot.browser_share.short_access_code}
                dark={theme.isDark}
              />
            </div>
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <div style={{ fontSize: 15, fontWeight: 800 }}>Recent Transfers</div>
              <button
                className="ns-pressable"
                style={btnStyle(theme, "neutral")}
                onClick={p.onOpenDownloads}
              >
                Open Folder
              </button>
            </div>
            {snapshot.history.length === 0 ? (
              <div style={{ fontSize: 12.5, color: theme.textMuted, padding: "6px 0" }}>
                No completed transfers yet. Sent or received items appear here with one-click access.
              </div>
            ) : (
              <div style={{ display: "grid", gap: 7, maxHeight: 165, overflowY: "auto" }}>
                {snapshot.history.slice(0, 5).map((h) => (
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
                        style={{
                          width: 28,
                          height: 28,
                          borderRadius: 10,
                          background: theme.okBg,
                          color: theme.okText,
                          display: "grid",
                          placeItems: "center",
                          fontWeight: 800,
                          fontSize: 13,
                          flexShrink: 0,
                        }}
                      >
                        ✓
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
                          {h.peer_display_name} • {formatBytes(h.total_bytes)}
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
                      {formatClock(h.timestamp_unix_ms)}
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

export function BrowseScreen(p: ScreenSharedProps) {
  const { theme } = p;
  const [pageLimit, setPageLimit] = useState(40);
  const [confirmFileAction, setConfirmFileAction] = useState<{
    path: string;
    name: string;
    kind: "vault" | "trash";
  } | null>(null);
  const categories = [
    {
      name: "Photos",
      glyph: "◫",
      subtitle: "Images & RAW",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(25,43,82,0.92), rgba(18,31,60,0.88))"
        : "linear-gradient(180deg, #E8F1FF, #D6E7FF)",
      fg: theme.tilePhotosFg,
    },
    {
      name: "Videos",
      glyph: "▶",
      subtitle: "Clips & movies",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(33,36,77,0.92), rgba(23,26,56,0.88))"
        : "linear-gradient(180deg, #EFEAFF, #E1D8FF)",
      fg: theme.tileVideosFg,
    },
    {
      name: "Audio",
      glyph: "♫",
      subtitle: "Music & voice",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(19,51,58,0.92), rgba(14,38,43,0.88))"
        : "linear-gradient(180deg, #E2F8F5, #CDF0EC)",
      fg: theme.tileAudioFg,
    },
    {
      name: "Documents",
      glyph: "▤",
      subtitle: "PDF & office",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(51,45,27,0.92), rgba(36,31,18,0.88))"
        : "linear-gradient(180deg, #FFF6DC, #FFECC2)",
      fg: theme.tileDocsFg,
    },
    {
      name: "Apps",
      glyph: "❖",
      subtitle: "Installers",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(51,38,32,0.92), rgba(38,28,23,0.88))"
        : "linear-gradient(180deg, #FFF0E6, #FFE2CF)",
      fg: theme.tileAppsFg,
    },
    {
      name: "Archived",
      glyph: "▣",
      subtitle: "ZIP & bundles",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(54,31,49,0.92), rgba(40,22,36,0.88))"
        : "linear-gradient(180deg, #FDEAF6, #FAD7EE)",
      fg: theme.tileArchivedFg,
    },
    {
      name: "Other",
      glyph: "✦",
      subtitle: "Misc files",
      bg: theme.isDark
        ? "linear-gradient(180deg, rgba(28,36,56,0.92), rgba(20,27,44,0.88))"
        : "linear-gradient(180deg, #F1F5FF, #E4ECFF)",
      fg: theme.textPrimary,
    },
  ];

  const counts: Record<string, number> = {};
  for (const f of p.downloads) {
    counts[f.category] = (counts[f.category] ?? 0) + 1;
  }

  const filtered = p.downloads.filter((f) => {
    const catOk = p.selectedCategory === "All" || f.category === p.selectedCategory;
    const qOk = !p.searchQuery.trim() || f.name.toLowerCase().includes(p.searchQuery.toLowerCase());
    return catOk && qOk;
  });

  const usedPct =
    p.storageReport && p.storageReport.total_bytes > 0
      ? Math.min(100, (p.storageReport.used_bytes / p.storageReport.total_bytes) * 100)
      : 0;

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
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(156px, 1fr))", gap: 11 }}>
        {categories.map((cat) => {
          const active = p.selectedCategory === cat.name;
          return (
            <button
              key={cat.name}
              aria-pressed={active}
              className="ns-bento-tile ns-pressable"
              onClick={() => p.setSelectedCategory(active ? "All" : cat.name)}
              style={{
                background: theme.isAmoled
                  ? "linear-gradient(180deg, rgba(16,16,20,0.96), rgba(10,10,12,0.94))"
                  : cat.bg,
                border: active
                  ? `2px solid ${cat.fg}`
                  : `1px solid ${theme.isDark ? "rgba(255,255,255,0.16)" : "rgba(255,255,255,0.82)"}`,
                boxShadow: active
                  ? "0 12px 28px rgba(22, 99, 255, 0.18)"
                  : theme.isDark
                  ? "0 10px 24px rgba(0,0,0,0.30), inset 0 1px 0 rgba(255,255,255,0.14)"
                  : "0 10px 24px rgba(18,62,160,0.08), inset 0 1px 0 rgba(255,255,255,0.92)",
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
                  fontSize: 52,
                  fontWeight: 900,
                  color: cat.fg,
                  opacity: theme.isDark ? 0.2 : 0.13,
                  transform: "rotate(-12deg)",
                  pointerEvents: "none",
                  lineHeight: 1,
                }}
              >
                {cat.glyph}
              </span>
              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", zIndex: 1 }}>
                <div
                  style={{
                    width: 34,
                    height: 34,
                    borderRadius: 11,
                    background: theme.isDark ? "rgba(255,255,255,0.10)" : "rgba(255,255,255,0.82)",
                    border: `1px solid ${
                      theme.isDark ? "rgba(255,255,255,0.18)" : "rgba(255,255,255,0.95)"
                    }`,
                    color: cat.fg,
                    display: "grid",
                    placeItems: "center",
                    fontWeight: 800,
                    fontSize: 15,
                  }}
                >
                  {cat.glyph}
                </div>
                {active && (
                  <span
                    style={{
                      width: 8,
                      height: 8,
                      borderRadius: "50%",
                      background: cat.fg,
                      boxShadow: `0 0 0 2px ${theme.isDark ? "#0B1224" : "#FFFFFF"}`,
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
        <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12 }}>
          <button
            className="ns-glass-card ns-pressable"
            onClick={() => p.onOpenModal({ type: "vault" })}
            style={{
              ...cardStyle(theme),
              textAlign: "start",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 800 }}>Safe Vault</div>
            <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
              PIN-protected ChaCha20-Poly1305 encrypted file storage
            </div>
          </button>

          <button
            className="ns-glass-card ns-pressable"
            onClick={() => p.onOpenModal({ type: "trash" })}
            style={{
              ...cardStyle(theme),
              textAlign: "start",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 800 }}>Trash & Restore</div>
            <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4, lineHeight: 1.4 }}>
              Recover moved downloads or empty permanently
            </div>
          </button>
        </div>

        <div
          className="ns-glass-card"
          style={{ ...cardStyle(theme), display: "grid", gap: 10 }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", fontSize: 13.5, fontWeight: 700 }}>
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
          <div style={{ fontSize: 11.5, color: theme.textMuted }}>
            {p.storageReport
              ? `${formatBytes(p.storageReport.free_bytes)} free • Downloads: ${formatBytes(p.storageReport.downloads_bytes)}`
              : "Inspecting local disk capacity"}
          </div>
        </div>
      </div>

      {/* Recent / Filtered Files */}
      <div className="ns-glass-card" style={cardStyle(theme)}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 12 }}>
          <div style={{ fontSize: 15.5, fontWeight: 800 }}>
            {p.selectedCategory === "All" ? "Recent Downloads" : `${p.selectedCategory} (${filtered.length})`}
          </div>
          <span style={{ fontSize: 12, color: theme.textMuted }}>{filtered.length} matching</span>
        </div>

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
            No files found in {p.selectedCategory === "All" ? "NexSend Downloads" : p.selectedCategory}.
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
                    ? `Encrypt and move "${confirmFileAction.name}" into Safe Vault?`
                    : `Move "${confirmFileAction.name}" to Trash?`}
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
                    onClick={() => {
                      const act = confirmFileAction;
                      setConfirmFileAction(null);
                      if (act.kind === "vault") void p.onVaultLockPath(act.path);
                      else void p.onTrashMovePath(act.path);
                    }}
                  >
                    {confirmFileAction.kind === "vault" ? "Confirm Lock" : "Move to Trash"}
                  </button>
                </div>
              </div>
            )}
            <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 340, overflowY: "auto" }}>
              {filtered.slice(0, pageLimit).map((file) => (
                <div
                  key={file.path}
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: 16,
                    padding: "10px 14px",
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    gap: 12,
                    flexWrap: "wrap",
                  }}
                >
                  <div style={{ minWidth: 0, flex: "1 1 200px" }}>
                    <div
                      style={{
                        fontSize: 13.5,
                        fontWeight: 700,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        whiteSpace: "nowrap",
                      }}
                    >
                      {file.name}
                    </div>
                    <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                      {file.category} • {formatBytes(file.size_bytes)} • {formatClock(file.modified_ms)}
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
                      style={btnStyle(theme, "primary")}
                      onClick={() => p.onStagePaths([file.path])}
                    >
                      Stage
                    </button>
                    <button
                      className="ns-pressable"
                      style={btnStyle(theme, "neutral")}
                      onClick={() => setConfirmFileAction({ path: file.path, name: file.name, kind: "vault" })}
                    >
                      Vault
                    </button>
                    <button
                      className="ns-pressable"
                      style={btnStyle(theme, "danger")}
                      onClick={() => setConfirmFileAction({ path: file.path, name: file.name, kind: "trash" })}
                    >
                      Trash
                    </button>
                  </div>
                </div>
              ))}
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

export function TransferScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [multiPeerIds, setMultiPeerIds] = useState<string[]>([]);
  const [autoClearedIds, setAutoClearedIds] = useState<string[]>([]);

  // Prune stale multi-select IDs whenever nearby peers change
  useEffect(() => {
    const liveIds = new Set(snapshot.nearby_devices.map((d) => d.profile.device_id));
    setMultiPeerIds((prev) => prev.filter((id) => liveIds.has(id)));
  }, [snapshot.nearby_devices]);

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

  const active = snapshot.active_transfers.filter((t) => !autoClearedIds.includes(t.transfer_id));
  const primaryTransfer = active[0] ?? null;
  const targetPeer =
    snapshot.nearby_devices.find((d) => d.profile.device_id === p.selectedPeerId) ??
    snapshot.nearby_devices[0] ??
    null;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";
  const isWebLinkMode = snapshot.settings.send_mode === "ShareViaLink";

  const toggleMultiPeer = (id: string) => {
    setMultiPeerIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", flexWrap: "wrap", gap: 10 }}>
        <h1 style={{ margin: 0, fontSize: 22, fontWeight: 800, letterSpacing: -0.4 }}>
          Transfers ({active.length} active)
        </h1>
        <div style={{ display: "flex", gap: 8 }}>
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
          <div
            style={{
              position: "relative",
              zIndex: 1,
              display: "grid",
              gridTemplateColumns: "auto minmax(0, 1fr)",
              gap: 24,
              alignItems: "center",
            }}
          >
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
              const speedMbps = (primaryTransfer.smoothed_bytes_per_sec / (1024 * 1024)).toFixed(1);
              return (
                <CircularTransferRing
                  percent={pct}
                  size={156}
                  label={`${speedMbps} MB/s`}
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
              <div style={{ display: "flex", gap: 8, marginTop: 4 }}>
                {(() => {
                  const isFailed = typeof primaryTransfer.status !== "string";
                  const statusLabel =
                    typeof primaryTransfer.status === "string"
                      ? primaryTransfer.status
                      : `Failed: ${primaryTransfer.status.Failed.user_reason}`;
                  const isPaused = statusLabel.toLowerCase().includes("paused");
                  const canRetry =
                    isFailed &&
                    primaryTransfer.direction === "Sending" &&
                    snapshot.staged_send_items.length > 0;
                  if (isFailed) {
                    return (
                      <>
                        {canRetry && (
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "primary")}
                            onClick={() => void p.onSendStagedToPeer(primaryTransfer.peer_device_id)}
                          >
                            Retry
                          </button>
                        )}
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() =>
                            p.onDispatch({
                              command: "control_transfer",
                              transfer_id: primaryTransfer.transfer_id,
                              action: { Cancel: { reason: "Dismissed by user" } },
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

          {active.length > 1 && (
            <div style={{ position: "relative", zIndex: 1, marginTop: 18, display: "grid", gap: 8 }}>
              {active.slice(1).map((t) => {
                const pct =
                  t.total_bytes > 0
                    ? Math.min(100, Math.max(0, (t.bytes_transferred / t.total_bytes) * 100))
                    : 0;
                const speedMbps = (t.smoothed_bytes_per_sec / (1024 * 1024)).toFixed(1);
                const statusLabel =
                  typeof t.status === "string" ? t.status : `Failed: ${t.status.Failed.user_reason}`;
                const isPaused = statusLabel.toLowerCase().includes("paused");
                return (
                  <div
                    key={t.transfer_id}
                    style={{
                      background: theme.glassFrost,
                      border: `1px solid ${theme.borderSubtle}`,
                      borderRadius: 16,
                      padding: "10px 14px",
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      gap: 12,
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontSize: 13.5, fontWeight: 700 }}>
                        {t.direction} {t.files_completed}/{t.total_files} • {t.peer_display_name} ({speedMbps} MB/s)
                      </div>
                      <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                        {Math.round(pct)}% • {formatBytes(t.bytes_transferred)} / {formatBytes(t.total_bytes)}
                      </div>
                    </div>
                    <div style={{ display: "flex", gap: 6 }}>
                      {typeof t.status !== "string" ? (
                        <>
                          {t.direction === "Sending" && snapshot.staged_send_items.length > 0 && (
                            <button
                              className="ns-pressable"
                              style={btnStyle(theme, "primary")}
                              onClick={() => void p.onSendStagedToPeer(t.peer_device_id)}
                            >
                              Retry
                            </button>
                          )}
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, "neutral")}
                            onClick={() =>
                              p.onDispatch({
                                command: "control_transfer",
                                transfer_id: t.transfer_id,
                                action: { Cancel: { reason: "Dismissed by user" } },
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
                              p.onDispatch({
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
                              p.onDispatch({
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
                );
              })}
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
                      isWebLinkMode ? false : isMulti ? multiPeerIds.length === 0 : !targetPeer,
                    )}
                    disabled={!isWebLinkMode && (isMulti ? multiPeerIds.length === 0 : !targetPeer)}
                    onClick={async () => {
                      if (isWebLinkMode) {
                        await p.onShareStagedToWeb();
                        p.onNavigateTab("connect");
                      } else if (isMulti) {
                        await Promise.all(multiPeerIds.map((id) => p.onSendStagedToPeer(id)));
                      } else if (targetPeer) {
                        await p.onSendStagedToPeer(targetPeer.profile.device_id);
                      }
                    }}
                  >
                    {isWebLinkMode
                      ? "Publish to Web Link"
                      : isMulti
                      ? `Send to ${multiPeerIds.length} Peer(s)`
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

        {/* Peer Target & Engine Options */}
        <div style={{ display: "grid", gap: 14 }}>
          <div className="ns-glass-card" style={cardStyle(theme)}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10 }}>
              <span style={{ fontSize: 15, fontWeight: 800 }}>
                Target Peer {isMulti ? "(Multi-Select)" : ""}
              </span>
              <button
                className="ns-pressable"
                style={btnStyle(theme, "soft")}
                onClick={() => p.onOpenModal({ type: "manual_connect" })}
              >
                + IP / Code
              </button>
            </div>
            {snapshot.nearby_devices.length === 0 ? (
              <div style={{ fontSize: 12.5, color: theme.textMuted }}>
                No discovered peers yet. Use + IP / Code or click Scan LAN.
              </div>
            ) : (
              <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                {snapshot.nearby_devices.map((peer) => {
                  const chosen = isMulti
                    ? multiPeerIds.includes(peer.profile.device_id)
                    : targetPeer?.profile.device_id === peer.profile.device_id;
                  return (
                    <button
                      key={peer.profile.device_id}
                      className="ns-pressable"
                      onClick={() =>
                        isMulti
                          ? toggleMultiPeer(peer.profile.device_id)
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
                        cursor: "pointer",
                      }}
                    >
                      {peer.profile.display_name} ({peer.profile.platform})
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ fontSize: 15, fontWeight: 800 }}>Transfer Options</div>
            <SwitchToggle
              theme={theme}
              label="Speed boost (256 KiB bursts)"
              checked={snapshot.settings.speed_boost_enabled}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: checked,
                  auto_close_when_done: snapshot.settings.auto_close_when_done,
                })
              }
            />
            <SwitchToggle
              theme={theme}
              label="Auto-clear completed transfers"
              hint="Clears finished transfers from active view automatically"
              checked={snapshot.settings.auto_close_when_done}
              onChange={(checked) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: snapshot.settings.speed_boost_enabled,
                  auto_close_when_done: checked,
                })
              }
            />
          </div>
        </div>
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
  const [pinInput, setPinInput] = useState(snapshot.settings.large_file_link_password);
  const pinInputRef = React.useRef<HTMLInputElement | null>(null);
  const b = snapshot.browser_share;

  useEffect(() => {
    if (snapshot.active_room?.room_code) {
      setRoomInput(snapshot.active_room.room_code);
    }
  }, [snapshot.active_room?.room_code]);

  useEffect(() => {
    if (document.activeElement !== pinInputRef.current) {
      setPinInput(snapshot.settings.large_file_link_password || b.pin_code || "");
    }
  }, [snapshot.settings.large_file_link_password, b.pin_code]);

  const normalizedExpiry =
    snapshot.settings.large_file_link_expiry === "Never"
      ? "unlimited"
      : snapshot.settings.large_file_link_expiry === "OneTime"
      ? "one-time"
      : snapshot.settings.large_file_link_expiry || "24h";

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", flexWrap: "wrap", gap: 10 }}>
        <h1 style={{ fontSize: 22, fontWeight: 800, letterSpacing: -0.4, margin: 0 }}>Web Share & Cross-OS</h1>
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

      {/* Share to Browser QR Card */}
      <div
        className="ns-glass-card"
        style={{
          ...cardStyle(theme),
          display: "grid",
          gridTemplateColumns: "auto minmax(0, 1fr)",
          gap: 22,
          alignItems: "center",
        }}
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
          <div style={{ fontSize: 12.5 }}>
            Scan this QR to open the portal directly. First webpage visit requests host approval. Exposed items:{" "}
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

      {/* Local LAN Room Board + Link Security */}
      <div className="ns-grid-2col">
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 15.5, fontWeight: 800, marginBottom: 4 }}>Local LAN Room Board</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginBottom: 10 }}>
            Lightweight shared note & manifest board for peers on your local network.
          </div>
          {snapshot.active_room ? (
            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              <div style={{ fontSize: 13 }}>
                Room <b>{snapshot.active_room.room_code}</b> •{" "}
                {Object.keys(snapshot.active_room.members).length} peer(s)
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
                  aria-label="Broadcast note title"
                  style={{
                    flex: 1,
                    borderRadius: 12,
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.bgCardAlt,
                    color: theme.textPrimary,
                    padding: "8px 12px",
                    fontSize: 12.5,
                  }}
                  placeholder="Broadcast note title"
                  value={dropTitle}
                  onChange={(e) => setDropTitle(e.target.value)}
                />
                <button type="submit" className="ns-pressable" style={btnStyle(theme, "primary")}>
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
              <form
                style={{ display: "flex", gap: 8 }}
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
                  className="ns-input"
                  aria-label="Web share PIN"
                  value={pinInput}
                  onChange={(e) => setPinInput(e.target.value)}
                  placeholder="Web share PIN (4+ chars)"
                  style={{
                    flex: 1,
                    borderRadius: 12,
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.bgCardAlt,
                    color: theme.textPrimary,
                    padding: "8px 11px",
                    fontSize: 12.5,
                  }}
                />
                <button type="submit" className="ns-pressable" style={btnStyle(theme, "primary")}>
                  Apply PIN
                </button>
              </form>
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
  const [confirmClearHist, setConfirmClearHist] = useState(false);
  const [confirmClone, setConfirmClone] = useState(false);
  const [confirmBlockPeerId, setConfirmBlockPeerId] = useState<string | null>(null);

  const isAmoled = theme.isAmoled;
  const saveRules = snapshot.settings.save_rules;
  const totalDownloadsBytes =
    p.storageReport?.downloads_bytes ?? p.downloads.reduce((acc, d) => acc + d.size_bytes, 0);
  const q = p.searchQuery.trim().toLowerCase();

  const tileStyle = (lightBg: string, darkBg: string): React.CSSProperties => ({
    background: isAmoled ? "linear-gradient(180deg, #15151A, #0E0E12)" : theme.isDark ? darkBg : lightBg,
    border: `1px solid ${theme.isDark ? "rgba(255,255,255,0.14)" : "rgba(255,255,255,0.82)"}`,
    boxShadow: theme.isDark
      ? "0 10px 26px rgba(0,0,0,0.32), inset 0 1px 0 rgba(255,255,255,0.10)"
      : "0 10px 26px rgba(18,62,160,0.08), inset 0 1px 0 rgba(255,255,255,0.9)",
    color: theme.textPrimary,
    padding: 18,
    textAlign: "start",
    cursor: "pointer",
  });

  const filteredPeers = (snapshot.trusted_devices ?? []).filter((rec) => {
    if (!q) return true;
    return (
      rec.profile.display_name.toLowerCase().includes(q) ||
      rec.profile.platform.toLowerCase().includes(q) ||
      rec.trust_level.toLowerCase().includes(q) ||
      rec.profile.device_id.toLowerCase().includes(q)
    );
  });

  const filteredHistory = snapshot.history.filter((h) => {
    if (!q) return true;
    return (
      h.peer_display_name.toLowerCase().includes(q) ||
      h.direction.toLowerCase().includes(q) ||
      h.file_names.some((name) => name.toLowerCase().includes(q))
    );
  });

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 18 }}>
      <h1 style={{ fontSize: 22, fontWeight: 800, letterSpacing: -0.4, margin: 0 }}>Toolbox & Settings</h1>

      {/* 3-Card Utility Bento Grid */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(220px, 1fr))", gap: 12 }}>
        <button
          className="ns-bento-tile ns-pressable"
          onClick={() => {
            if (totalDownloadsBytes > 50 * 1024 * 1024) {
              setConfirmClone(true);
            } else {
              void p.onCloneDownloads();
            }
          }}
          style={tileStyle(
            "linear-gradient(180deg, #E8F1FF, #D6E7FF)",
            "linear-gradient(180deg, rgba(25,43,82,0.92), rgba(18,31,60,0.88))",
          )}
        >
          <div style={{ fontSize: 15.5, fontWeight: 800 }}>Phone Clone</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
            Stage all downloads & folders for migration ({formatBytes(totalDownloadsBytes)})
          </div>
        </button>

        <button
          className="ns-bento-tile ns-pressable"
          onClick={() => p.onOpenModal({ type: "lan_config" })}
          style={tileStyle(
            "linear-gradient(180deg, #E2F8F5, #CDF0EC)",
            "linear-gradient(180deg, rgba(19,51,58,0.92), rgba(14,38,43,0.88))",
          )}
        >
          <div style={{ fontSize: 15.5, fontWeight: 800 }}>LAN Share</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
            Ports {snapshot.settings.discovery_port}/{snapshot.settings.transfer_port} • Firewall helper
          </div>
        </button>

        <button
          className="ns-bento-tile ns-pressable"
          onClick={p.onRunDiagnostics}
          style={tileStyle(
            "linear-gradient(180deg, #F3EDFF, #E6DCFF)",
            "linear-gradient(180deg, rgba(39,30,68,0.92), rgba(27,21,49,0.88))",
          )}
        >
          <div style={{ fontSize: 15.5, fontWeight: 800 }}>Network Diagnostics</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 4 }}>
            Check TCP/UDP sockets, firewall rule & LAN health
          </div>
        </button>
      </div>

      {confirmClone && (
        <div
          className="ns-glass-card"
          style={{
            ...cardStyle(theme, theme.bgCardAlt),
            padding: "12px 16px",
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            gap: 12,
            flexWrap: "wrap",
          }}
        >
          <div style={{ fontSize: 12.5 }}>
            <b>Stage {formatBytes(totalDownloadsBytes)}</b> from your Downloads folder into the send queue?
          </div>
          <div style={{ display: "flex", gap: 8 }}>
            <button
              className="ns-pressable"
              style={btnStyle(theme, "primary")}
              onClick={() => {
                setConfirmClone(false);
                void p.onCloneDownloads();
              }}
            >
              Confirm Stage All
            </button>
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => setConfirmClone(false)}>
              Cancel
            </button>
          </div>
        </div>
      )}

      {/* Grouped Frosted Settings Cards */}
      <div className="ns-grid-2col">
        <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 12 }}>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>Security & Transport</div>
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
            <SwitchToggle
              theme={theme}
              label="Speed Boost (adaptive chunk buffers)"
              hint="Uses larger network buffers for fast gigabit transfers"
              checked={snapshot.settings.speed_boost_enabled}
              onChange={(checked) =>
                void p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: checked,
                  auto_close_when_done: snapshot.settings.auto_close_when_done,
                })
              }
            />
          </div>

          <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 10 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10, flexWrap: "wrap" }}>
              <div style={{ fontSize: 15.5, fontWeight: 800 }}>Save Folder & Auto-Sorting</div>
              <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={p.onPickDownloadFolder}>
                Change Folder
              </button>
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
                    ["SkipIdentical", "Skip identical"]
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

        <div className="ns-glass-card" style={{ ...cardStyle(theme), display: "grid", gap: 14, alignContent: "start" }}>
          <div style={{ fontSize: 15.5, fontWeight: 800 }}>Appearance & Identity</div>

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
      </div>

      {/* Trusted & Blocked Peers + Transfer History */}
      <div className="ns-grid-2col">
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ fontSize: 15.5, fontWeight: 800, marginBottom: 10 }}>
            Trusted & Blocked Peers ({filteredPeers.length})
          </div>
          {filteredPeers.length === 0 ? (
            <div style={{ fontSize: 12.5, color: theme.textMuted }}>
              {q
                ? `No saved peer trust records matching "${p.searchQuery}".`
                : "No saved peer trust records yet. Pair or block a peer to manage trust here."}
            </div>
          ) : (
            <div style={{ display: "flex", flexDirection: "column", gap: 7, maxHeight: 240, overflowY: "auto" }}>
              {filteredPeers.map((rec) => {
                const id = rec.profile.device_id;
                const isBlocked = rec.trust_level === "Blocked";
                const isTrusted = rec.trust_level === "Trusted";
                return (
                  <div
                    key={id}
                    style={{
                      background: theme.bgCardAlt,
                      border: `1px solid ${theme.borderSubtle}`,
                      borderRadius: 14,
                      padding: "10px 12px",
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      fontSize: 12,
                      gap: 10,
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
                        {rec.profile.platform} • {id.slice(0, 12)}…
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
                          <button
                            className="ns-pressable"
                            style={btnStyle(theme, isTrusted ? "neutral" : "primary")}
                            onClick={() =>
                              void p.onDispatch({
                                command: "set_peer_trust",
                                device_id: id,
                                trust_level: isTrusted ? "Unknown" : "Trusted",
                              })
                            }
                          >
                            {isTrusted ? "Untrust" : "Trust"}
                          </button>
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

        {/* History & Logging */}
        <div className="ns-glass-card" style={cardStyle(theme)}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10, gap: 8 }}>
            <div style={{ fontSize: 15.5, fontWeight: 800 }}>
              Transfer History ({filteredHistory.length})
            </div>
            <div style={{ display: "flex", gap: 6 }}>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
                Open Folder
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
                      Confirm Clear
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
                    Clear
                  </button>
                ))}
            </div>
          </div>
          {filteredHistory.length === 0 ? (
            <div style={{ fontSize: 12.5, color: theme.textMuted }}>
              {q ? `No history entries matching "${p.searchQuery}".` : "No completed transfers logged yet."}
            </div>
          ) : (
            <div style={{ display: "flex", flexDirection: "column", gap: 7, maxHeight: 240, overflowY: "auto" }}>
              {filteredHistory.map((h) => (
                <div
                  key={h.transfer_id}
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: 14,
                    padding: "10px 12px",
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    fontSize: 12,
                    gap: 10,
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
                      {h.direction} • {h.file_names.join(", ") || "Transfer"}
                    </div>
                    <div style={{ color: theme.textMuted }}>
                      Peer: {h.peer_display_name} • {formatClock(h.timestamp_unix_ms)} • {formatBytes(h.total_bytes)}
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                    {h.saved_paths[0] ? (
                      <>
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() => p.onCopy(h.saved_paths[0], "Saved file path")}
                        >
                          Copy Path
                        </button>
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() => void p.onRevealInFolder(h.saved_paths[0])}
                        >
                          Show in Folder
                        </button>
                        <button
                          className="ns-pressable"
                          style={btnStyle(theme, "neutral")}
                          onClick={() => void p.onOpenFile(h.saved_paths[0])}
                        >
                          Open
                        </button>
                      </>
                    ) : (
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "neutral")}
                        onClick={() => void p.onOpenDownloads()}
                      >
                        Open Downloads
                      </button>
                    )}
                  </div>
                </div>
              ))}
            </div>
          )}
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
