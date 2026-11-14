import React, { useEffect, useState } from "react";
import {
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  ThemePreference,
} from "../bridge";
import { DesktopTheme, formatBytes, formatClock, formatEta, formatTimer } from "../theme";
import { ActiveModal, QrSvgPreview } from "./Modals";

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
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onOpenModal: (m: ActiveModal) => void;
  onPickAndStage: (folder: boolean, navigateToTransfer?: boolean) => Promise<void>;
  onStagePaths: (paths: string[]) => Promise<void>;
  onSendStagedToPeer: (deviceId: string) => Promise<void>;
  onScanNetwork: () => Promise<void>;
  onCopy: (value: string, label: string) => void;
  onOpenDownloads: () => Promise<void>;
  onVaultLockPath: (path: string) => Promise<void>;
  onTrashMovePath: (path: string) => Promise<void>;
  onCloneDownloads: () => Promise<void>;
  onNotify: (msg: string) => void;
}

function cardStyle(theme: DesktopTheme, bg?: string): React.CSSProperties {
  return {
    background: bg ?? theme.bgCard,
    border: `1px solid ${theme.borderSubtle}`,
    borderRadius: 22,
    padding: 16,
    color: theme.textPrimary,
  };
}

function btnStyle(
  theme: DesktopTheme,
  tone: "primary" | "neutral" | "danger" | "soft" = "neutral",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: { bg: theme.brandBlue, fg: "#FFFFFF" },
    neutral: { bg: theme.bgCardAlt, fg: theme.textPrimary },
    danger: { bg: theme.dangerBg, fg: theme.dangerText },
    soft: { bg: theme.brandBlueSoft, fg: theme.brandBlue },
  }[tone];
  return {
    border: "none",
    borderRadius: 12,
    padding: "8px 13px",
    fontSize: 12,
    fontWeight: 600,
    background: map.bg,
    color: map.fg,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.55 : 1,
  };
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
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      {/* Top Hero Send / Receive */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(240px, 1fr))", gap: 14 }}>
        <button
          onClick={() => p.onPickAndStage(false)}
          style={{
            border: "none",
            borderRadius: 24,
            background: theme.brandBlue,
            color: "#FFFFFF",
            padding: "22px 20px",
            textAlign: "left",
            cursor: "pointer",
            display: "flex",
            flexDirection: "column",
            gap: 8,
          }}
        >
          <div style={{ fontSize: 22, fontWeight: 700 }}>→ Send</div>
          <div style={{ fontSize: 13, opacity: 0.94 }}>
            Pick files or drop anywhere on the window ({snapshot.staged_send_items.length} staged)
          </div>
        </button>

        <button
          onClick={() => p.onDispatch({ command: "enable_everyone_for_ten_minutes" })}
          style={{
            border: `1px solid ${theme.borderSubtle}`,
            borderRadius: 24,
            background: theme.sandBeige,
            color: theme.textPrimary,
            padding: "22px 20px",
            textAlign: "left",
            cursor: "pointer",
            display: "flex",
            flexDirection: "column",
            gap: 8,
          }}
        >
          <div style={{ fontSize: 22, fontWeight: 700 }}>⇥ Receive</div>
          <div style={{ fontSize: 13, color: theme.textMuted }}>
            {snapshot.effective_visibility === "Everyone"
              ? `Visible to everyone (${formatTimer(snapshot.visibility_timer_remaining_secs)})`
              : `Mode: ${snapshot.effective_visibility} — click for 10m open visibility`}
          </div>
        </button>
      </div>

      {/* Quick utility pills */}
      <div style={{ display: "flex", flexWrap: "wrap", gap: 8, alignItems: "center" }}>
        <button style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(true)}>
          + Stage Folder
        </button>
        <button
          style={btnStyle(theme, "neutral")}
          onClick={() => p.onOpenModal({ type: "send_text", preselectedDeviceId: selectedPeer?.profile.device_id })}
        >
          ✎ Send Text / Link
        </button>
        <button
          style={btnStyle(theme, snapshot.settings.quick_save_mode !== "Off" ? "soft" : "neutral")}
          onClick={() => p.onDispatch({ command: "set_quick_save_mode", mode: nextQuickSaveMode })}
        >
          QuickSave: {snapshot.settings.quick_save_mode}
        </button>
        <button
          style={btnStyle(theme, "neutral")}
          onClick={() => p.onDispatch({ command: "set_send_mode", mode: nextSendMode })}
        >
          Send Mode: {snapshot.settings.send_mode}
        </button>
        <button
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
          Visibility: {snapshot.effective_visibility}
        </button>
      </div>

      {/* Quick Connect Radar Card */}
      <div
        style={{
          ...cardStyle(theme, theme.brandBlueSoft),
          display: "grid",
          gridTemplateColumns: "minmax(230px, 280px) 1fr",
          gap: 18,
          alignItems: "center",
        }}
      >
        <div
          style={{
            position: "relative",
            height: 210,
            borderRadius: 20,
            background: theme.isDark ? "rgba(23,21,19,0.65)" : "rgba(255,255,255,0.72)",
            overflow: "hidden",
            display: "grid",
            placeItems: "center",
          }}
        >
          {[168, 118, 70].map((d) => (
            <div
              key={d}
              style={{
                position: "absolute",
                width: d,
                height: d,
                borderRadius: "50%",
                border: `1.5px dashed ${theme.brandBlue}`,
                opacity: 0.35,
              }}
            />
          ))}
          <div
            style={{
              width: 50,
              height: 50,
              borderRadius: "50%",
              background: theme.brandBlue,
              color: "#FFFFFF",
              display: "grid",
              placeItems: "center",
              fontWeight: 700,
              fontSize: 12,
              zIndex: 2,
            }}
          >
            YOU
          </div>
          {peers.slice(0, 6).map((peer, idx) => {
            const angle = (idx / Math.max(1, Math.min(peers.length, 6))) * Math.PI * 2 - Math.PI / 3;
            const r = 58;
            const x = Math.cos(angle) * r;
            const y = Math.sin(angle) * r;
            const active = selectedPeer?.profile.device_id === peer.profile.device_id;
            return (
              <button
                key={peer.profile.device_id}
                onClick={() => p.setSelectedPeerId(peer.profile.device_id)}
                title={`${peer.profile.display_name} (${peer.endpoints[0]?.address ?? ""})`}
                style={{
                  position: "absolute",
                  transform: `translate(${x}px, ${y}px)`,
                  border: active ? `2px solid ${theme.brandBlue}` : `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCard,
                  color: theme.textPrimary,
                  borderRadius: 999,
                  padding: "4px 8px",
                  fontSize: 11,
                  fontWeight: 700,
                  cursor: "pointer",
                  zIndex: 3,
                  maxWidth: 92,
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                  whiteSpace: "nowrap",
                }}
              >
                {peer.profile.display_name}
              </button>
            );
          })}
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: 10, minWidth: 0 }}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 16, fontWeight: 700 }}>Quick Connect</div>
              <div style={{ fontSize: 12, color: theme.textMuted }}>
                {peers.length === 0
                  ? "No local peers detected yet — scan subnet or add by IP/QR"
                  : `${peers.length} local device(s) detected on ${snapshot.local_ips[0] ?? "LAN"}`}
              </div>
            </div>
            <button style={{ ...btnStyle(theme, "primary"), flexShrink: 0 }} onClick={p.onScanNetwork}>
              Scan Now
            </button>
          </div>

          <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 165, overflowY: "auto" }}>
            {peers.map((peer) => {
              const isSelected = selectedPeer?.profile.device_id === peer.profile.device_id;
              const isTrusted = peer.trust_level === "Trusted" || peer.trust_level === "MyDevice";
              const isBlocked = peer.trust_level === "Blocked";
              return (
                <div
                  key={peer.profile.device_id}
                  onClick={() => p.setSelectedPeerId(peer.profile.device_id)}
                  style={{
                    background: theme.bgCard,
                    border: `1.5px solid ${isSelected ? theme.brandBlue : theme.borderSubtle}`,
                    borderRadius: 14,
                    padding: "9px 12px",
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    gap: 10,
                    cursor: "pointer",
                  }}
                >
                  <div style={{ minWidth: 0 }}>
                    <div
                      style={{
                        fontSize: 13,
                        fontWeight: 700,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        whiteSpace: "nowrap",
                      }}
                    >
                      {peer.profile.display_name} {peer.is_favorite ? "★" : ""}
                    </div>
                    <div style={{ fontSize: 11, color: theme.textMuted }}>
                      {peer.profile.platform} • {peer.endpoints[0]?.address ?? "no IP"} • {peer.trust_level} •{" "}
                      {peer.connection_quality_label}
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                    <button
                      style={btnStyle(theme, "neutral")}
                      onClick={(e) => {
                        e.stopPropagation();
                        p.onDispatch({
                          command: "set_peer_favorite",
                          device_id: peer.profile.device_id,
                          is_favorite: !peer.is_favorite,
                        });
                      }}
                    >
                      {peer.is_favorite ? "Unstar" : "Star"}
                    </button>
                    <button
                      style={btnStyle(theme, isBlocked ? "danger" : isTrusted ? "soft" : "neutral")}
                      onClick={(e) => {
                        e.stopPropagation();
                        const nextTrust = isBlocked ? "Unknown" : isTrusted ? "Blocked" : "Trusted";
                        p.onDispatch({
                          command: "set_peer_trust",
                          device_id: peer.profile.device_id,
                          trust_level: nextTrust,
                        });
                      }}
                    >
                      {isBlocked ? "Blocked" : isTrusted ? "Trusted" : "Trust"}
                    </button>
                    <button
                      style={btnStyle(theme, "primary", isBlocked)}
                      disabled={isBlocked}
                      onClick={(e) => {
                        e.stopPropagation();
                        p.onSendStagedToPeer(peer.profile.device_id);
                      }}
                    >
                      {snapshot.staged_send_items.length > 0
                        ? `Send (${snapshot.staged_send_items.length})`
                        : "Pick & Send"}
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      </div>

      {/* Sharing Methods */}
      <div>
        <div style={{ fontSize: 14, fontWeight: 700, marginBottom: 10 }}>Sharing Methods</div>
        <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(165px, 1fr))", gap: 10 }}>
          <button
            onClick={() =>
              p.onDispatch({
                command: snapshot.active_hotspot ? "stop_guided_hotspot" : "start_guided_hotspot",
              })
            }
            style={{
              ...cardStyle(theme, theme.sandBeige),
              color: theme.textPrimary,
              textAlign: "left",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 700 }}>Wi-Fi Direct</div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginTop: 4 }}>
              {snapshot.active_hotspot
                ? `SSID: ${snapshot.active_hotspot.ssid} • PIN: ${snapshot.active_hotspot.passphrase}`
                : "Guided hotspot check"}
            </div>
          </button>

          <button
            onClick={() => p.onOpenModal({ type: "manual_connect" })}
            style={{
              ...cardStyle(theme, theme.brandBlueSoft),
              color: theme.textPrimary,
              textAlign: "left",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 700 }}>Manual / Code</div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginTop: 4 }}>
              Connect via IP:Port or short code
            </div>
          </button>

          <button
            onClick={() => p.onOpenModal({ type: "qr_connect" })}
            style={{
              ...cardStyle(theme, theme.bgCardAlt),
              color: theme.textPrimary,
              textAlign: "left",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 700 }}>Scan / Show QR</div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginTop: 4 }}>
              Code {snapshot.browser_share.short_access_code}
            </div>
          </button>

          <button
            onClick={() => p.onCopy(snapshot.browser_share.url, "Browser Share URL")}
            style={{
              ...cardStyle(theme, theme.tileApps),
              color: theme.tileTextDark,
              textAlign: "left",
              cursor: "pointer",
            }}
          >
            <div style={{ fontSize: 15, fontWeight: 700 }}>Web Link</div>
            <div style={{ fontSize: 11, marginTop: 4 }}>
              {snapshot.browser_share.status} • Copy HTTP link
            </div>
          </button>
        </div>
      </div>
    </div>
  );
}

export function BrowseScreen(p: ScreenSharedProps) {
  const { theme } = p;
  const categories = [
    { name: "Photos", color: theme.tilePhotos },
    { name: "Videos", color: theme.tileVideos },
    { name: "Audio", color: theme.tileAudio },
    { name: "Documents", color: theme.tileDocs },
    { name: "Apps", color: theme.tileApps },
    { name: "Archived", color: theme.tileArchived },
    { name: "Other", color: theme.sandBeige, usePrimaryText: true },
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
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
        <div style={{ minWidth: 0 }}>
          <div style={{ fontSize: 22, fontWeight: 800 }}>Explore</div>
          <div
            style={{
              fontSize: 12,
              color: theme.textMuted,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
            }}
          >
            NexSend Downloads • {p.snapshot.settings.save_rules.default_download_dir}
          </div>
        </div>
        <div style={{ display: "flex", gap: 8, flexShrink: 0 }}>
          {p.selectedCategory !== "All" && (
            <button style={btnStyle(theme, "soft")} onClick={() => p.setSelectedCategory("All")}>
              Show All ({p.downloads.length})
            </button>
          )}
          <button style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
            Open Folder
          </button>
        </div>
      </div>

      {/* Category Tiles including Other */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(150px, 1fr))", gap: 10 }}>
        {categories.map((cat) => {
          const active = p.selectedCategory === cat.name;
          return (
            <button
              key={cat.name}
              onClick={() => p.setSelectedCategory(active ? "All" : cat.name)}
              style={{
                border: active ? `2.5px solid ${theme.textPrimary}` : "none",
                borderRadius: 18,
                background: cat.color,
                color: cat.usePrimaryText ? theme.textPrimary : theme.tileTextDark,
                padding: "16px 14px",
                textAlign: "left",
                cursor: "pointer",
              }}
            >
              <div style={{ fontSize: 15, fontWeight: 700 }}>{cat.name}</div>
              <div style={{ fontSize: 12, marginTop: 4 }}>{counts[cat.name] ?? 0} files</div>
            </button>
          );
        })}
      </div>

      {/* Safe Vault + Trash & Restore */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(220px, 1fr))", gap: 10 }}>
        <button
          onClick={() => p.onOpenModal({ type: "vault" })}
          style={{
            ...cardStyle(theme, theme.bgCardAlt),
            color: theme.textPrimary,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>Safe Vault</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 3 }}>
            PIN-protected ChaCha20-Poly1305 encrypted file storage
          </div>
        </button>

        <button
          onClick={() => p.onOpenModal({ type: "trash" })}
          style={{
            ...cardStyle(theme, theme.bgCardAlt),
            color: theme.textPrimary,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>Trash & Restore</div>
          <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 3 }}>
            Recover moved downloads or empty permanently
          </div>
        </button>
      </div>

      {/* Storage Card */}
      <div
        onClick={() => p.onOpenModal({ type: "storage" })}
        style={{ ...cardStyle(theme), cursor: "pointer" }}
      >
        <div style={{ display: "flex", justifyContent: "space-between", fontSize: 13, fontWeight: 700 }}>
          <span>Internal storage</span>
          <span>
            {p.storageReport
              ? `${formatBytes(p.storageReport.used_bytes)} of ${formatBytes(p.storageReport.total_bytes)} used`
              : "Calculating..."}
          </span>
        </div>
        <div style={{ height: 10, borderRadius: 99, background: theme.bgPill, overflow: "hidden", marginTop: 8 }}>
          <div style={{ width: `${usedPct}%`, height: "100%", background: theme.tileVideos }} />
        </div>
      </div>

      {/* Recent / Filtered Files */}
      <div style={cardStyle(theme)}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10 }}>
          <div style={{ fontSize: 15, fontWeight: 700 }}>
            {p.selectedCategory === "All" ? "Recent Downloads" : `${p.selectedCategory} (${filtered.length})`}
          </div>
          <button style={btnStyle(theme, "primary")} onClick={() => p.onPickAndStage(false)}>
            + Stage New Files
          </button>
        </div>

        {filtered.length === 0 ? (
          <div style={{ fontSize: 13, color: theme.textMuted, padding: "12px 0" }}>
            No files found in {p.selectedCategory === "All" ? "NexSend Downloads" : p.selectedCategory}.
          </div>
        ) : (
          <>
            <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 260, overflowY: "auto" }}>
              {filtered.slice(0, 40).map((file) => (
                <div
                  key={file.path}
                  style={{
                    background: theme.bgCardAlt,
                    borderRadius: 14,
                    padding: "9px 12px",
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    gap: 10,
                  }}
                >
                  <div style={{ minWidth: 0 }}>
                    <div
                      style={{
                        fontSize: 13,
                        fontWeight: 700,
                        overflow: "hidden",
                        textOverflow: "ellipsis",
                        whiteSpace: "nowrap",
                      }}
                    >
                      {file.name}
                    </div>
                    <div style={{ fontSize: 11, color: theme.textMuted }}>
                      {file.category} • {formatBytes(file.size_bytes)}
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                    <button style={btnStyle(theme, "primary")} onClick={() => p.onStagePaths([file.path])}>
                      Stage
                    </button>
                    <button style={btnStyle(theme, "neutral")} onClick={() => p.onVaultLockPath(file.path)}>
                      Vault
                    </button>
                    <button style={btnStyle(theme, "danger")} onClick={() => p.onTrashMovePath(file.path)}>
                      Trash
                    </button>
                  </div>
                </div>
              ))}
            </div>
            {filtered.length > 40 && (
              <div style={{ fontSize: 11, color: theme.textMuted, marginTop: 8 }}>
                Showing first 40 of {filtered.length} files — use the search bar or category tiles to narrow results.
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
  const active = snapshot.active_transfers;
  const targetPeer =
    snapshot.nearby_devices.find((d) => d.profile.device_id === p.selectedPeerId) ??
    snapshot.nearby_devices[0] ??
    null;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";

  const toggleMultiPeer = (id: string) => {
    setMultiPeerIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
        <div style={{ fontSize: 20, fontWeight: 800 }}>Active transfers ({active.length})</div>
        <div style={{ display: "flex", gap: 8 }}>
          <button
            style={btnStyle(theme, "soft", active.length === 0)}
            onClick={() => p.onDispatch({ command: "pause_all_transfers" })}
            disabled={active.length === 0}
          >
            Pause-all
          </button>
          <button
            style={btnStyle(theme, "neutral", active.length === 0)}
            onClick={() => p.onDispatch({ command: "resume_all_transfers" })}
            disabled={active.length === 0}
          >
            Resume-all
          </button>
        </div>
      </div>

      {/* Live Transfers */}
      {active.length === 0 ? (
        <div style={{ ...cardStyle(theme), color: theme.textMuted, fontSize: 13 }}>
          No active transfers in progress. Stage files below or receive from a nearby peer.
        </div>
      ) : (
        <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          {active.map((t) => {
            const pct =
              t.total_bytes > 0
                ? Math.min(100, Math.max(0, (t.bytes_transferred / t.total_bytes) * 100))
                : t.status === "Completed"
                ? 100
                : 0;
            const speedMbps = (t.smoothed_bytes_per_sec / (1024 * 1024)).toFixed(1);
            const statusLabel =
              typeof t.status === "string" ? t.status : `Failed: ${t.status.Failed.user_reason}`;
            const isPaused = statusLabel.toLowerCase().includes("paused");
            return (
              <div key={t.transfer_id} style={cardStyle(theme, theme.bgCardAlt)}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontSize: 15, fontWeight: 700 }}>
                      {t.direction} {t.files_completed}/{t.total_files} file(s) • {speedMbps} MB/s
                    </div>
                    <div style={{ fontSize: 12, color: theme.textMuted }}>
                      Peer: {t.peer_display_name} • {statusLabel} •{" "}
                      {formatBytes(t.bytes_transferred)} / {formatBytes(t.total_bytes)} •{" "}
                      {formatEta(t.estimated_remaining_secs, isPaused)}
                    </div>
                  </div>
                  <div style={{ fontSize: 20, fontWeight: 800, color: theme.brandBlue, flexShrink: 0 }}>
                    {Math.round(pct)}%
                  </div>
                </div>
                <div style={{ height: 9, borderRadius: 99, background: theme.bgPill, overflow: "hidden", marginTop: 10 }}>
                  <div style={{ width: `${pct}%`, height: "100%", background: theme.brandBlue }} />
                </div>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, marginTop: 10 }}>
                  <span style={{ fontSize: 11, color: theme.textMuted }}>{t.transport_status_text}</span>
                  <div style={{ display: "flex", gap: 8 }}>
                    <button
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
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}

      {/* Peer list & Options */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(260px, 1fr))", gap: 12 }}>
        <div style={cardStyle(theme)}>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 8 }}>
            <span style={{ fontSize: 14, fontWeight: 700 }}>
              Peer list {isMulti ? "(Multi-Select)" : ""}
            </span>
            <button style={btnStyle(theme, "neutral")} onClick={() => p.onOpenModal({ type: "manual_connect" })}>
              + IP / Code
            </button>
          </div>
          {snapshot.nearby_devices.length === 0 ? (
            <div style={{ fontSize: 12, color: theme.textMuted }}>No discovered peers yet.</div>
          ) : (
            <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
              {snapshot.nearby_devices.map((peer) => {
                const chosen = isMulti
                  ? multiPeerIds.includes(peer.profile.device_id)
                  : targetPeer?.profile.device_id === peer.profile.device_id;
                return (
                  <button
                    key={peer.profile.device_id}
                    onClick={() =>
                      isMulti
                        ? toggleMultiPeer(peer.profile.device_id)
                        : p.setSelectedPeerId(peer.profile.device_id)
                    }
                    style={{
                      border: chosen ? `2px solid ${theme.brandBlue}` : `1px solid ${theme.borderSubtle}`,
                      background: chosen ? theme.brandBlueSoft : theme.bgCardAlt,
                      color: theme.textPrimary,
                      borderRadius: 999,
                      padding: "6px 12px",
                      fontSize: 12,
                      fontWeight: 600,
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

        <div style={cardStyle(theme)}>
          <div style={{ fontSize: 14, fontWeight: 700, marginBottom: 8 }}>Options</div>
          <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13, marginBottom: 8 }}>
            <span>Speed boost (256 KiB bursts)</span>
            <input
              type="checkbox"
              checked={snapshot.settings.speed_boost_enabled}
              onChange={(e) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: e.target.checked,
                  auto_close_when_done: snapshot.settings.auto_close_when_done,
                })
              }
            />
          </label>
          <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13 }}>
            <span>Auto-close when done</span>
            <input
              type="checkbox"
              checked={snapshot.settings.auto_close_when_done}
              onChange={(e) =>
                p.onDispatch({
                  command: "set_transfer_options",
                  speed_boost_enabled: snapshot.settings.speed_boost_enabled,
                  auto_close_when_done: e.target.checked,
                })
              }
            />
          </label>
        </div>
      </div>

      {/* File Queue */}
      <div style={cardStyle(theme)}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 10, gap: 8, flexWrap: "wrap" }}>
          <div style={{ fontSize: 15, fontWeight: 700 }}>
            File Queue ({snapshot.staged_send_items.length} staged)
          </div>
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(false)}>
              + Files
            </button>
            <button style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(true)}>
              + Folder
            </button>
            {snapshot.staged_send_items.length > 0 && (
              <>
                <button
                  style={btnStyle(theme, "danger")}
                  onClick={() => p.onDispatch({ command: "clear_staged_items" })}
                >
                  Clear
                </button>
                <button
                  style={btnStyle(theme, "primary", isMulti ? multiPeerIds.length === 0 : !targetPeer)}
                  disabled={isMulti ? multiPeerIds.length === 0 : !targetPeer}
                  onClick={async () => {
                    if (isMulti) {
                      for (const id of multiPeerIds) {
                        await p.onSendStagedToPeer(id);
                      }
                    } else if (targetPeer) {
                      await p.onSendStagedToPeer(targetPeer.profile.device_id);
                    }
                  }}
                >
                  {isMulti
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
          <div style={{ fontSize: 12, color: theme.textMuted }}>
            Drag and drop files/folders onto the app window or click + Files above to queue items.
          </div>
        ) : (
          <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 200, overflowY: "auto" }}>
            {snapshot.staged_send_items.map((item) => (
              <div
                key={item.file_id}
                style={{
                  background: theme.bgCardAlt,
                  borderRadius: 12,
                  padding: "8px 12px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  fontSize: 12,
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
    </div>
  );
}

export function CrossPlatformScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [roomInput, setRoomInput] = useState(snapshot.active_room?.room_code ?? "");
  const [dropTitle, setDropTitle] = useState("");
  const [pinInput, setPinInput] = useState(snapshot.settings.large_file_link_password);
  const b = snapshot.browser_share;

  useEffect(() => {
    if (snapshot.active_room?.room_code) {
      setRoomInput(snapshot.active_room.room_code);
    }
  }, [snapshot.active_room?.room_code]);

  useEffect(() => {
    setPinInput(snapshot.settings.large_file_link_password || b.pin_code || "");
  }, [snapshot.settings.large_file_link_password, b.pin_code]);

  const normalizedExpiry =
    snapshot.settings.large_file_link_expiry === "Never"
      ? "unlimited"
      : snapshot.settings.large_file_link_expiry === "OneTime"
      ? "one-time"
      : snapshot.settings.large_file_link_expiry || "24h";

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
        <div style={{ fontSize: 22, fontWeight: 800 }}>Web & Global</div>
        <button
          style={btnStyle(theme, b.status === "Running" ? "soft" : "danger")}
          onClick={() =>
            p.onDispatch({
              command: "set_browser_share_status",
              status: b.status === "Running" ? "Paused" : "Running",
            })
          }
        >
          Web Server: {b.status}
        </button>
      </div>

      {/* Share to PC / Browser QR Card */}
      <div
        style={{
          ...cardStyle(theme),
          display: "grid",
          gridTemplateColumns: "auto 1fr",
          gap: 18,
          alignItems: "center",
        }}
      >
        <QrSvgPreview svg={p.qrSvg} size={146} />
        <div style={{ display: "flex", flexDirection: "column", gap: 8, minWidth: 0 }}>
          <div style={{ fontSize: 17, fontWeight: 800 }}>Share to Browser / Any OS</div>
          <div style={{ fontSize: 13, color: theme.textMuted, wordBreak: "break-all" }}>{b.url}</div>
          <div style={{ fontSize: 12 }}>
            Shared items on HTTP server: <b>{b.shared_items.length}</b> • Access code: <b>{b.short_access_code}</b>
          </div>
          {b.link_expired && (
            <div style={{ fontSize: 12, color: theme.dangerText, fontWeight: 700 }}>
              Current Web Share link expired or one-time download was consumed. Change expiry or toggle server to refresh.
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button style={btnStyle(theme, "primary")} onClick={() => p.onCopy(b.url, "Browser Share URL")}>
              Copy URL
            </button>
            <button style={btnStyle(theme, "neutral")} onClick={() => p.onPickAndStage(false, false)}>
              + Share Files to Web
            </button>
          </div>
          {b.shared_items.length > 0 && (
            <div style={{ display: "flex", flexDirection: "column", gap: 4, maxHeight: 110, overflowY: "auto", marginTop: 4 }}>
              {b.shared_items.map((item) => (
                <div
                  key={item.item_id}
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                    fontSize: 11,
                    background: theme.bgCardAlt,
                    borderRadius: 8,
                    padding: "4px 8px",
                    gap: 8,
                  }}
                >
                  <span style={{ minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    {item.display_name} ({formatBytes(item.size_bytes)})
                  </span>
                  <button
                    style={{ ...btnStyle(theme, "neutral"), padding: "3px 8px", fontSize: 11 }}
                    onClick={() => p.onDispatch({ command: "remove_browser_shared_item", item_id: item.item_id })}
                  >
                    Remove
                  </button>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Group Share + Large File Link */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(260px, 1fr))", gap: 12 }}>
        <div style={cardStyle(theme)}>
          <div style={{ fontSize: 15, fontWeight: 700, marginBottom: 8 }}>Group Share Room</div>
          {snapshot.active_room ? (
            <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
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
                      color: theme.brandBlue,
                      borderRadius: 999,
                      padding: "4px 10px",
                      fontSize: 11,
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
                        borderRadius: 8,
                        padding: "5px 8px",
                        fontSize: 11,
                        display: "flex",
                        justifyContent: "space-between",
                      }}
                    >
                      <span>{item.sender_name}: {item.title}</span>
                      <span style={{ color: theme.textMuted }}>{formatBytes(item.size_bytes)}</span>
                    </div>
                  ))}
                </div>
              )}
              <div style={{ display: "flex", gap: 6 }}>
                <input
                  style={{
                    flex: 1,
                    borderRadius: 10,
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.bgCardAlt,
                    color: theme.textPrimary,
                    padding: "7px 10px",
                    fontSize: 12,
                  }}
                  placeholder="Broadcast note/item title"
                  value={dropTitle}
                  onChange={(e) => setDropTitle(e.target.value)}
                />
                <button
                  style={btnStyle(theme, "primary")}
                  onClick={() => {
                    if (!dropTitle.trim()) return;
                    p.onDispatch({ command: "drop_room_item", title: dropTitle.trim(), size_bytes: dropTitle.length });
                    setDropTitle("");
                  }}
                >
                  Drop
                </button>
              </div>
              <button style={btnStyle(theme, "danger")} onClick={() => p.onDispatch({ command: "leave_room" })}>
                Leave Room
              </button>
            </div>
          ) : (
            <div style={{ display: "flex", gap: 8 }}>
              <input
                style={{
                  flex: 1,
                  borderRadius: 10,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "8px 10px",
                  fontSize: 12,
                }}
                placeholder="Room code (e.g. TEAM42)"
                value={roomInput}
                onChange={(e) => setRoomInput(e.target.value.toUpperCase())}
              />
              <button
                style={btnStyle(theme, "primary")}
                onClick={() => {
                  const code = roomInput.trim() || Math.random().toString(36).slice(2, 8).toUpperCase();
                  setRoomInput(code);
                  p.onDispatch({ command: "create_or_join_room", room_code: code });
                }}
              >
                Join / Create
              </button>
            </div>
          )}
        </div>

        <div style={cardStyle(theme)}>
          <div style={{ fontSize: 15, fontWeight: 700, marginBottom: 8 }}>Web Access & Link Security</div>
          <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 12 }}>
              <span>Expiry</span>
              <select
                value={normalizedExpiry}
                onChange={(e) => {
                  const effectivePin =
                    snapshot.settings.large_file_link_password_enabled
                      ? pinInput.trim() || b.short_access_code.replace("-", "")
                      : pinInput;
                  void p.onDispatch({
                    command: "set_large_file_link_options",
                    expiry: e.target.value,
                    password_enabled: snapshot.settings.large_file_link_password_enabled,
                    password: effectivePin,
                  });
                }}
                style={{
                  borderRadius: 10,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  padding: "6px 10px",
                  fontSize: 12,
                }}
              >
                <option value="unlimited">Unlimited</option>
                <option value="one-time">One-Time Download</option>
                <option value="1h">1 Hour</option>
                <option value="24h">24 Hours</option>
                <option value="7d">7 Days</option>
              </select>
            </div>
            <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 12 }}>
              <span>Require upload approval</span>
              <input
                type="checkbox"
                checked={b.require_upload_approval}
                onChange={(e) =>
                  p.onDispatch({
                    command: "set_browser_share_require_approval",
                    require_approval: e.target.checked,
                  })
                }
              />
            </label>
            <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 12 }}>
              <span>Protect with PIN</span>
              <input
                type="checkbox"
                checked={snapshot.settings.large_file_link_password_enabled}
                onChange={(e) => {
                  const defaultPin = pinInput.trim().length >= 4 ? pinInput.trim() : b.short_access_code.replace("-", "");
                  if (e.target.checked) setPinInput(defaultPin);
                  void p.onDispatch({
                    command: "set_large_file_link_options",
                    expiry: normalizedExpiry,
                    password_enabled: e.target.checked,
                    password: defaultPin,
                  });
                }}
              />
            </label>
            {snapshot.settings.large_file_link_password_enabled && (
              <div style={{ display: "flex", gap: 6 }}>
                <input
                  value={pinInput}
                  onChange={(e) => setPinInput(e.target.value)}
                  placeholder="Web share PIN (4+ chars)"
                  style={{
                    flex: 1,
                    borderRadius: 10,
                    border: `1px solid ${theme.borderSubtle}`,
                    background: theme.bgCardAlt,
                    color: theme.textPrimary,
                    padding: "6px 10px",
                    fontSize: 12,
                  }}
                />
                <button
                  style={btnStyle(theme, "primary")}
                  onClick={() => {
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
                  Apply PIN
                </button>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* Cloud & Cross-OS Bridge */}
      <div style={cardStyle(theme, theme.bgCardAlt)}>
        <div style={{ fontSize: 15, fontWeight: 700, marginBottom: 6 }}>Cross-OS Export & Web Bridge</div>
        <div style={{ fontSize: 12, color: theme.textMuted, marginBottom: 10 }}>
          Stage files into a portable ZIP archive or copy the browser portal link for iOS, macOS, ChromeOS, and Linux browsers.
        </div>
        <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
          <button style={btnStyle(theme, "primary")} onClick={() => p.onOpenModal({ type: "zip" })}>
            Export Staged as .ZIP
          </button>
          <button style={btnStyle(theme, "neutral")} onClick={() => p.onCopy(b.url, "Web Portal URL")}>
            Copy Web Portal Link
          </button>
          <button style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
            Open Synced Downloads Folder
          </button>
        </div>
      </div>
    </div>
  );
}

export function UtilitiesScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const themes: ThemePreference[] = ["System", "Light", "Dark", "Amoled"];

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
      <div style={{ fontSize: 22, fontWeight: 800 }}>Toolbox & Settings</div>

      {/* 2x2 Utility Grid */}
      <div style={{ display: "grid", gridTemplateColumns: "repeat(auto-fit, minmax(220px, 1fr))", gap: 10 }}>
        <button
          onClick={p.onCloneDownloads}
          style={{
            border: "none",
            borderRadius: 18,
            background: theme.tilePhotos,
            color: theme.tileTextDark,
            padding: 16,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>Phone Clone</div>
          <div style={{ fontSize: 12, marginTop: 4 }}>Stage all downloads & folders for migration</div>
        </button>

        <button
          onClick={() => p.onOpenModal({ type: "zip" })}
          style={{
            border: "none",
            borderRadius: 18,
            background: theme.tileVideos,
            color: theme.tileTextDark,
            padding: 16,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>Zip / Unzip utility</div>
          <div style={{ fontSize: 12, marginTop: 4 }}>Create or safely extract archives</div>
        </button>

        <button
          onClick={() => p.onOpenModal({ type: "storage" })}
          style={{
            border: "none",
            borderRadius: 18,
            background: theme.tileDocs,
            color: theme.tileTextDark,
            padding: 16,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>Storage Analyzer</div>
          <div style={{ fontSize: 12, marginTop: 4 }}>Inspect usage & clean partial junk</div>
        </button>

        <button
          onClick={() => p.onOpenModal({ type: "lan_config" })}
          style={{
            border: "none",
            borderRadius: 18,
            background: theme.tileApps,
            color: theme.tileTextDark,
            padding: 16,
            textAlign: "left",
            cursor: "pointer",
          }}
        >
          <div style={{ fontSize: 15, fontWeight: 700 }}>LAN Share</div>
          <div style={{ fontSize: 12, marginTop: 4 }}>
            Ports {snapshot.settings.discovery_port}/{snapshot.settings.transfer_port} • Firewall helper
          </div>
        </button>
      </div>

      {/* Security & Appearance */}
      <div style={cardStyle(theme)}>
        <div style={{ fontSize: 15, fontWeight: 700, marginBottom: 10 }}>Security & Appearance</div>
        <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
          <label style={{ display: "flex", justifyContent: "space-between", fontSize: 13 }}>
            <span>Encrypt files before send</span>
            <input
              type="checkbox"
              checked={snapshot.settings.encrypt_files_before_send}
              onChange={(e) =>
                p.onDispatch({
                  command: "set_security_options",
                  encrypt_files_before_send: e.target.checked,
                  secure_share_aes256: snapshot.settings.secure_share_aes256,
                })
              }
            />
          </label>
          <label style={{ display: "flex", justifyContent: "space-between", fontSize: 13 }}>
            <span>Secure Share (ChaCha20-Poly1305)</span>
            <input
              type="checkbox"
              checked={snapshot.settings.secure_share_aes256}
              onChange={(e) =>
                p.onDispatch({
                  command: "set_security_options",
                  encrypt_files_before_send: snapshot.settings.encrypt_files_before_send,
                  secure_share_aes256: e.target.checked,
                })
              }
            />
          </label>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13, gap: 8, flexWrap: "wrap" }}>
            <span>Theme</span>
            <div style={{ display: "flex", gap: 6, flexWrap: "wrap" }}>
              {themes.map((t) => (
                <button
                  key={t}
                  style={btnStyle(theme, snapshot.settings.theme === t ? "primary" : "neutral")}
                  onClick={() => p.onDispatch({ command: "set_theme_preference", theme: t })}
                >
                  {t}
                </button>
              ))}
            </div>
          </div>
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 13 }}>
            <span>Device Keypair ({snapshot.local_profile.device_id.slice(0, 12)}…)</span>
            <button
              style={btnStyle(theme, "danger")}
              onClick={() => p.onDispatch({ command: "regenerate_identity" })}
            >
              Regenerate Identity
            </button>
          </div>
        </div>
      </div>

      {/* History & Logging */}
      <div style={cardStyle(theme)}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", marginBottom: 8 }}>
          <div style={{ fontSize: 15, fontWeight: 700 }}>Transfer History ({snapshot.history.length})</div>
          <div style={{ display: "flex", gap: 8 }}>
            <button style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
              Open Folder
            </button>
            {snapshot.history.length > 0 && (
              <button style={btnStyle(theme, "danger")} onClick={() => p.onDispatch({ command: "clear_history" })}>
                Clear
              </button>
            )}
          </div>
        </div>
        {snapshot.history.length === 0 ? (
          <div style={{ fontSize: 12, color: theme.textMuted }}>No completed transfers logged yet.</div>
        ) : (
          <div style={{ display: "flex", flexDirection: "column", gap: 7, maxHeight: 220, overflowY: "auto" }}>
            {snapshot.history.map((h) => (
              <div
                key={h.transfer_id}
                style={{
                  background: theme.bgCardAlt,
                  borderRadius: 12,
                  padding: "9px 12px",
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
                  {h.saved_paths[0] && (
                    <button
                      style={btnStyle(theme, "neutral")}
                      onClick={() => p.onCopy(h.saved_paths[0], "Saved file path")}
                    >
                      Copy Path
                    </button>
                  )}
                  <button style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
                    Open
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
