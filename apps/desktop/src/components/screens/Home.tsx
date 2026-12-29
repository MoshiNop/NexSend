import React, { useEffect, useState } from "react";
import type { CoreStateSnapshot, DeviceFormFactor, DiscoveredDevice, HistoryEntry, TransferItemManifest } from "../../bridge";
import { DesktopTheme, UI, formatBytes, formatDateTime, microLabel, withAlpha } from "../../theme";
import {
  PairedDeviceViewEntry,
  buildPairedDevicesList,
  computeRadarPeerPositions,
  getTransferStatusVisual,
  resolveThumbnailDataUrl,
  resolveLivePeerStatus,
} from "../../utils/transferHelpers";
import {
  LucideEye,
  LucideFolderPlus,
  LucideGlobe,
  LucideHash,
  LucideKeyRound,
  LucideList,
  LucideMessageSquare,
  LucidePlus,
  LucideQrCode,
  LucideRadio,
  LucideRotateCw,
  LucideSend,
  LucideShieldCheck,
  LucideStar,
  LucideX,
} from "../LucideIcons";
import { FilePicture } from "../PaperArt";
import { DeviceAvatar, SegmentedCodeStrip } from "../ShowcaseArtwork";
import {
  AUTO_ACCEPT_OPTIONS,
  ActionMenu,
  ChoiceMenu,
  EmptyState,
  HistoryPicture,
  SEND_MODE_OPTIONS,
  ScreenSharedProps,
  SectionHeader,
  StatusChip,
  TrustMenu,
  ViewHeader,
  btnStyle,
  cardStyle,
  clampLines,
  countOf,
  currentVisibilityChoice,
  historyActions,
  iconBtnStyle,
  platformLabel,
  protocolName,
  trustLabel,
  visibilityCommand,
  visibilityOptions,
} from "./shared";

const fileNameOf = (path: string): string => path.split(/[\\/]/).pop() || path;

/** The files waiting to be sent, as removable chips. */
export function ReadyFiles({
  theme,
  items,
  limit = 6,
  oneLine = false,
  onRemove,
  onClear,
  onShowAll,
}: {
  theme: DesktopTheme;
  items: readonly TransferItemManifest[];
  limit?: number;
  /** Shortens the names instead of starting another line. */
  oneLine?: boolean;
  onRemove: (fileId: string) => void;
  onClear?: () => void;
  /** Makes the count of the files that are not shown lead to all of them. */
  onShowAll?: () => void;
}) {
  return (
    <div className={oneLine ? "ns-ready-files is-one-line" : "ns-ready-files"}>
      {items.slice(0, limit).map((item) => (
        <span key={item.file_id} className="ns-file-chip" title={item.relative_path} style={{ background: theme.bgCard }}>
          <FilePicture
            name={item.relative_path}
            category={item.content_kind}
            dark={theme.isDark}
            size={24}
            preview={resolveThumbnailDataUrl(item.thumbnail_base64, item.mime_type)}
          />
          <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
            {fileNameOf(item.relative_path)}
          </span>
          <button
            type="button"
            aria-label={`Remove ${item.relative_path}`}
            title="Remove"
            onClick={() => onRemove(item.file_id)}
            style={{ color: theme.textMuted }}
          >
            <LucideX size={14} />
          </button>
        </span>
      ))}
      {items.length > limit && onShowAll && (
        <button type="button" className="ns-pressable" style={{ ...btnStyle(theme, "text"), minHeight: 36 }} onClick={onShowAll}>
          +{items.length - limit} more
        </button>
      )}
      {items.length > limit && !onShowAll && (
        <span style={{ ...microLabel(theme.textMuted), alignSelf: "center", paddingInlineStart: 6 }}>
          +{items.length - limit} more
        </span>
      )}
      {onClear && items.length > 1 && (
        <button type="button" className="ns-pressable" style={{ ...btnStyle(theme, "text"), minHeight: 36 }} onClick={onClear}>
          Clear all
        </button>
      )}
    </div>
  );
}

/** A short list of past transfers. A click shows the files in their folder; the menu has the rest. */
function RecentList(p: ScreenSharedProps & { entries: readonly HistoryEntry[]; showPeer: boolean }) {
  const { theme, entries, showPeer } = p;
  return (
    <div className="ns-list">
      {entries.map((h) => {
        const visual = getTransferStatusVisual(h.status);
        return (
          <div key={h.transfer_id} className="ns-row ns-row-hover ns-recent">
            <button
              type="button"
              className="ns-recent-main"
              title={h.saved_paths[0] ? "Show in folder" : "Open the history"}
              onClick={() => {
                if (h.saved_paths[0]) void p.onRevealInFolder(h.saved_paths[0]);
                else p.onNavigateTab("transfer", "all");
              }}
            >
              <HistoryPicture theme={theme} entry={h} />
              <span style={{ minWidth: 0, flex: 1 }}>
                <span style={{ fontSize: 13.5, fontWeight: 500, ...clampLines(2) }}>{h.file_names.join(", ") || "Transfer"}</span>
                <span style={{ fontSize: 12.5, color: theme.textMuted, ...clampLines(2) }}>
                  {h.direction === "Sending" ? "Sent" : "Received"}
                  {showPeer ? ` ${h.direction === "Sending" ? "to" : "from"} ${h.peer_display_name}` : ""} ·{" "}
                  {formatBytes(h.total_bytes)}
                  {visual.kind === "completed" ? "" : ` · ${visual.label}`} · {formatDateTime(h.timestamp_unix_ms).slice(5)}
                </span>
              </span>
            </button>
            <ActionMenu theme={theme} label={`Options for ${h.file_names[0] || "transfer"}`} actions={historyActions(p, h)} />
          </div>
        );
      })}
    </div>
  );
}

interface DeviceEntry {
  id: string;
  name: string;
  platform: string;
  form: DeviceFormFactor;
  trust: string;
  isFavorite: boolean;
  live: DiscoveredDevice | null;
  paired: PairedDeviceViewEntry | null;
}

/** Every device the user can act on: those on the network now, then paired ones that are away. */
function buildDeviceEntries(snapshot: CoreStateSnapshot, search: string): { here: DeviceEntry[]; away: DeviceEntry[] } {
  const paired = new Map(buildPairedDevicesList(snapshot).map((entry) => [entry.profile.device_id, entry]));
  const all: DeviceEntry[] = snapshot.nearby_devices.map((live) => ({
    id: live.profile.device_id,
    name: live.profile.display_name,
    platform: live.profile.platform,
    form: live.profile.form_factor,
    trust: live.trust_level,
    isFavorite: live.is_favorite,
    live,
    paired: paired.get(live.profile.device_id) ?? null,
  }));
  const liveIds = new Set(all.map((entry) => entry.id));
  for (const [id, entry] of paired) {
    if (liveIds.has(id)) continue;
    all.push({
      id,
      name: entry.profile.display_name,
      platform: entry.profile.platform,
      form: entry.profile.form_factor,
      trust: entry.trustLevel,
      isFavorite: entry.isFavorite,
      live: null,
      paired: entry,
    });
  }
  const q = search.trim().toLowerCase();
  const matching = q
    ? all.filter(
        (entry) =>
          entry.name.toLowerCase().includes(q) ||
          platformLabel(entry.platform).toLowerCase().includes(q) ||
          (entry.live?.endpoints.some((e) => e.address.includes(q)) ?? false),
      )
    : all;
  const rank = (entry: DeviceEntry) =>
    entry.trust === "Blocked" ? 4 : entry.isFavorite ? 0 : entry.trust === "MyDevice" ? 1 : entry.trust === "Trusted" ? 2 : 3;
  const sorted = [...matching].sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name));
  return { here: sorted.filter((entry) => entry.live), away: sorted.filter((entry) => !entry.live) };
}

export function StartScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const { here, away } = buildDeviceEntries(snapshot, p.searchQuery);
  const selected = [...here, ...away].find((entry) => entry.id === p.selectedPeerId) ?? null;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";

  const deviceRow = (entry: DeviceEntry) => {
    const active = entry.id === selected?.id;
    const isBlocked = entry.trust === "Blocked";
    const picture = <DeviceAvatar platform={entry.platform} form={entry.form} seed={entry.name} theme={theme} size={40} />;
    return (
      <div
        key={entry.id}
        className={active ? "ns-device is-active" : "ns-device"}
        data-peer-drop-id={entry.live && !isBlocked ? entry.id : undefined}
        style={{ opacity: isBlocked ? 0.6 : 1 }}
      >
        {isMulti && entry.live && (
          <label className="ns-pick" title={`Select ${entry.name}`}>
            <input
              type="checkbox"
              disabled={isBlocked}
              checked={p.selectedMultiPeerIds.includes(entry.id)}
              onChange={() => p.onToggleMultiPeerId(entry.id)}
              aria-label={`Select ${entry.name}`}
              style={{ accentColor: theme.accentSolid }}
            />
            {picture}
          </label>
        )}
        <button type="button" aria-current={active ? "true" : undefined} onClick={() => p.setSelectedPeerId(entry.id)}>
          {!(isMulti && entry.live) && picture}
          <span style={{ minWidth: 0, flex: 1 }}>
            <span style={{ fontSize: 13.5, fontWeight: 500, lineHeight: 1.3, ...clampLines(2) }}>{entry.name}</span>
            <span style={{ display: "block", fontSize: 12, color: theme.textMuted, marginTop: 1 }}>
              {entry.live?.protocol_kind && entry.live.protocol_kind !== "NexSend"
                ? protocolName(entry.live.protocol_kind)
                : platformLabel(entry.platform)}{" "}
              · {trustLabel(entry.trust)}
            </span>
          </span>
          {entry.isFavorite && (
            <span role="img" aria-label="Favorite" style={{ color: theme.accentText, display: "inline-flex" }}>
              <LucideStar size={14} fill="currentColor" />
            </span>
          )}
        </button>
      </div>
    );
  };

  return (
    <div className="ns-panes ns-panes-list">
      <aside className="ns-pane ns-pane-menu" aria-label="Devices">
        <div className="ns-pane-head">
          <h2 className="ns-section-title" style={{ margin: 0 }}>Nearby devices</h2>
          <button
            type="button"
            className="ns-pressable ns-icon-btn"
            style={iconBtnStyle(theme)}
            aria-label="Look for devices again"
            title="Look for devices again (Ctrl+R)"
            onClick={() => void p.onScanNetwork()}
          >
            <LucideRotateCw size={16} />
          </button>
        </div>
        <nav aria-label="Devices" className="ns-menu">
          <button
            type="button"
            className={selected ? "ns-menu-btn" : "ns-menu-btn is-active"}
            aria-current={selected ? undefined : "true"}
            onClick={() => p.setSelectedPeerId("")}
          >
            <LucideRadio size={17} />
            <span style={{ flex: 1 }}>Overview</span>
          </button>
          <div className="ns-devices">
            {here.map(deviceRow)}
            {here.length === 0 && (
              <div style={{ padding: "10px 12px", fontSize: 13, color: theme.textMuted, lineHeight: 1.5 }}>
                {p.searchQuery.trim() ? "No device matches your search." : "Looking for devices on this network…"}
              </div>
            )}
          </div>
          {away.length > 0 && (
            <>
              <div className="ns-section-label ns-menu-title">Paired, away now</div>
              <div className="ns-devices">{away.map(deviceRow)}</div>
            </>
          )}
        </nav>
        <div className="ns-pane-footer">
          <button
            type="button"
            className="ns-menu-btn"
            title="Add a device by its code or address"
            onClick={() => p.onOpenModal({ type: "manual_connect" })}
          >
            <LucideHash size={17} />
            <span>Add by code or address</span>
          </button>
          <button type="button" className="ns-menu-btn" onClick={() => p.onNavigateTab("connect", "web")}>
            <LucideGlobe size={17} />
            <span>Send without the app</span>
          </button>
        </div>
      </aside>
      <section className="ns-pane ns-pane-view" aria-label={selected ? selected.name : "Overview"}>
        <div key={selected?.id ?? ""} className="ns-view-body ns-reveal">
          {p.firewallBlocked && <FirewallNotice {...p} />}
          {selected ? <DeviceView {...p} entry={selected} /> : <Overview {...p} here={here} />}
        </div>
      </section>
    </div>
  );
}

/** Without this, a blocked computer only looks as if nobody could send to it. */
function FirewallNotice({ theme, onAllowInFirewall }: ScreenSharedProps) {
  const [asking, setAsking] = useState(false);
  return (
    <div
      role="alert"
      style={{
        ...cardStyle(theme),
        display: "flex",
        alignItems: "center",
        justifyContent: "space-between",
        flexWrap: "wrap",
        gap: 12,
      }}
    >
      <div style={{ flex: "1 1 260px", minWidth: 0 }}>
        <div style={{ fontSize: 14, fontWeight: 500 }}>Your firewall blocks other devices</div>
        <div style={{ fontSize: 13, lineHeight: 1.5, color: theme.textMuted }}>
          They may not find this computer, and cannot send files to it. Windows asks for your permission to change this.
        </div>
      </div>
      <button
        type="button"
        className="ns-pressable"
        style={btnStyle(theme, "primary")}
        disabled={asking}
        onClick={async () => {
          setAsking(true);
          await onAllowInFirewall?.();
          setAsking(false);
        }}
      >
        {asking ? "Waiting for Windows…" : "Allow in firewall"}
      </button>
    </div>
  );
}

/* ---------- One device ---------- */

function DeviceView(p: ScreenSharedProps & { entry: DeviceEntry }) {
  const { theme, snapshot, entry } = p;
  const staged = snapshot.staged_send_items;
  const stagedBytes = staged.reduce((sum, item) => sum + item.size_bytes, 0);
  const isBlocked = entry.trust === "Blocked";
  const isHere = entry.live !== null;
  const recent = snapshot.history.filter((h) => h.peer_device_id === entry.id).slice(0, 6);

  return (
    <>
      <div style={{ display: "flex", alignItems: "center", gap: 16, flexWrap: "wrap" }}>
        <DeviceAvatar platform={entry.platform} form={entry.form} seed={entry.name} theme={theme} size={72} />
        <div style={{ minWidth: 0, flex: "1 1 200px" }}>
          <h2 className="ns-view-title" style={{ overflowWrap: "anywhere" }}>{entry.name}</h2>
          <div style={{ display: "flex", alignItems: "center", flexWrap: "wrap", gap: 8, marginTop: 8, fontSize: 13, color: theme.textMuted }}>
            <span className="ns-dot" style={{ background: isHere ? theme.onlineDot : theme.outline }} aria-hidden="true" />
            <span>
              {!isHere ? "Away" : resolveLivePeerStatus(entry.live).statusLabel === "Online • Relay" ? "Online through the relay" : "On this network"} ·{" "}
              {platformLabel(entry.platform)}
            </span>
            <StatusChip theme={theme} tone={isBlocked ? "danger" : entry.trust === "MyDevice" ? "accent" : "neutral"}>
              {trustLabel(entry.trust)}
            </StatusChip>
            {entry.live?.protocol_kind && entry.live.protocol_kind !== "NexSend" && (
              <StatusChip theme={theme}>{protocolName(entry.live.protocol_kind)}</StatusChip>
            )}
          </div>
        </div>
        <button
          type="button"
          className="ns-pressable ns-icon-btn"
          aria-label={entry.isFavorite ? "Remove from favorites" : "Add to favorites"}
          aria-pressed={entry.isFavorite}
          title={entry.isFavorite ? "Remove from favorites" : "Add to favorites"}
          style={{ ...iconBtnStyle(theme), color: entry.isFavorite ? theme.accentText : theme.textMuted }}
          onClick={() =>
            void p.onDispatch({ command: "set_peer_favorite", device_id: entry.id, is_favorite: !entry.isFavorite })
          }
        >
          <LucideStar size={19} fill={entry.isFavorite ? "currentColor" : "none"} />
        </button>
      </div>

      {isBlocked ? (
        <EmptyState
          theme={theme}
          title="This device is blocked"
          actions={
            <button
              className="ns-pressable"
              style={btnStyle(theme, "primary")}
              onClick={() => void p.onDispatch({ command: "set_peer_trust", device_id: entry.id, trust_level: "Unknown" })}
            >
              Unblock
            </button>
          }
        >
          It cannot find this computer or send to it. Unblock it to share files again.
        </EmptyState>
      ) : (
        <section
          className="ns-send-card"
          data-peer-drop-id={isHere ? entry.id : undefined}
          style={{ background: theme.primaryContainer, borderColor: theme.primaryEdge, color: theme.onPrimaryContainer }}
        >
          {staged.length > 0 ? (
            <>
              <div style={{ fontSize: 22, fontWeight: 500, letterSpacing: "-0.03em" }}>
                {countOf(staged.length, "file")} ready · {formatBytes(stagedBytes)}
              </div>
              <ReadyFiles
                theme={theme}
                items={staged}
                onRemove={(file_id) => void p.onDispatch({ command: "remove_staged_item", file_id })}
                onClear={() => void p.onDispatch({ command: "clear_staged_items" })}
              />
            </>
          ) : (
            <div>
              <div style={{ fontSize: 22, fontWeight: 500, letterSpacing: "-0.03em" }}>Drop files here to send</div>
              <div style={{ fontSize: 13.5, color: theme.textMuted, marginTop: 6, lineHeight: 1.5 }}>
                {isHere
                  ? "They go straight to this device, encrypted. Or choose them below."
                  : "This device is away. Files you choose wait here and go out when it comes back."}
              </div>
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "primary"), minHeight: 46, padding: "0 22px", fontSize: 14.5 }}
              onClick={() =>
                void (isHere
                  ? p.onSendStagedToPeer(entry.id)
                  : p.onQueueForOfflinePeer
                  ? p.onQueueForOfflinePeer(entry.id)
                  : p.onDispatch({ command: "queue_for_offline_peer", target_device_id: entry.id, paths: [] }))
              }
            >
              <LucideSend size={17} />
              <span>
                {isHere
                  ? staged.length > 0
                    ? `Send ${countOf(staged.length, "file")}`
                    : "Choose files to send"
                  : staged.length > 0
                  ? "Send when it is back"
                  : "Choose files to send later"}
              </span>
            </button>
            {staged.length > 0 && (
              <button className="ns-pressable" style={{ ...btnStyle(theme, "neutral"), minHeight: 46 }} onClick={() => void p.onPickAndStage(false, false)}>
                <LucidePlus size={16} />
                <span>Add files</span>
              </button>
            )}
            <button className="ns-pressable" style={{ ...btnStyle(theme, "neutral"), minHeight: 46 }} onClick={() => void p.onPickAndStage(true, false)}>
              <LucideFolderPlus size={16} />
              <span>Add folder</span>
            </button>
            {isHere && (
              <button
                className="ns-pressable"
                style={{ ...btnStyle(theme, "neutral"), minHeight: 46 }}
                onClick={() => p.onOpenModal({ type: "send_text", preselectedDeviceId: entry.id })}
              >
                <LucideMessageSquare size={16} />
                <span>Send text</span>
              </button>
            )}
          </div>
        </section>
      )}

      <section style={{ display: "grid", gap: 10 }}>
        <SectionHeader theme={theme} title="About this device" />
        <div className="ns-list">
          <TrustMenu theme={theme} row deviceId={entry.id} trust={entry.trust} onDispatch={p.onDispatch} />
          {p.showAdvanced && !isBlocked && (
            <div className="ns-row">
              <div style={{ flex: 1, minWidth: 0 }}>
                <div style={{ fontSize: 13.5, fontWeight: 500 }}>Sync a folder</div>
                <div style={{ fontSize: 12.5, color: theme.textMuted }}>Sends only the parts that changed since the last time</div>
              </div>
              <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={() => void p.onSyncFolderDelta?.(entry.id)}>
                Choose folder
              </button>
            </div>
          )}
          {p.showAdvanced && (
            <div className="ns-row" style={{ alignItems: "baseline" }}>
              <span style={{ flex: 1, fontSize: 13.5, fontWeight: 500 }}>Address</span>
              <span className="ns-fact" style={{ color: theme.textMuted, textAlign: "end", overflowWrap: "anywhere", minWidth: 0 }}>
                {entry.live?.endpoints[0]?.address ?? "Not connected"}
                {entry.live ? ` · ${entry.live.connection_quality_label}` : ""} · {entry.id.slice(0, 12)}
              </span>
            </div>
          )}
        </div>
      </section>

      <section style={{ display: "grid", gap: 10 }}>
        <SectionHeader theme={theme} title="Shared with this device" />
        {recent.length > 0 ? (
          <RecentList {...p} entries={recent} showPeer={false} />
        ) : (
          <div style={{ fontSize: 13, color: theme.textMuted }}>Nothing yet.</div>
        )}
      </section>
    </>
  );
}

/* ---------- Overview ---------- */

/** How many past transfers the window has room for beside the radar. */
const recentThatFit = () => (typeof window === "undefined" ? 5 : Math.max(5, Math.min(14, Math.floor((window.innerHeight - 440) / 66))));

function useRecentCount(): number {
  const [count, setCount] = useState(recentThatFit);
  useEffect(() => {
    const measure = () => setCount(recentThatFit());
    window.addEventListener("resize", measure);
    return () => window.removeEventListener("resize", measure);
  }, []);
  return count;
}

function Overview(p: ScreenSharedProps & { here: DeviceEntry[] }) {
  const { theme, snapshot, here } = p;
  const [codeRevealed, setCodeRevealed] = useState(false);
  const sendMode = snapshot.settings.send_mode;
  const isMulti = sendMode === "MultipleRecipients";
  const isWebLink = sendMode === "ShareViaLink";
  const staged = snapshot.staged_send_items;
  const stagedBytes = staged.reduce((sum, item) => sum + item.size_bytes, 0);
  const chosen = p.selectedMultiPeerIds;
  const asList = p.nearbyView === "list";
  const recentShown = useRecentCount();

  const publishToWeb = async () => {
    if (staged.length > 0) {
      await p.onShareStagedToWeb();
    } else if (!(await p.onPickAndStage(false, false, true))) {
      // Picker cancelled: do not start the web server or leave the screen with nothing shared.
      return;
    }
    if (snapshot.browser_share.status !== "Running") {
      await p.onDispatch({ command: "set_browser_share_status", status: "Running" });
    }
    p.onNavigateTab("connect", "web");
  };

  const primary = isWebLink
    ? { label: staged.length > 0 ? `Publish ${countOf(staged.length, "file")} as a link` : "Choose files for a link", run: publishToWeb }
    : isMulti && chosen.length > 0
    ? {
        label: `${staged.length > 0 ? "Send" : "Choose files and send"} to ${countOf(chosen.length, "device")}`,
        run: () => p.onSendStagedToMultiplePeers(chosen),
      }
    : staged.length > 0
    ? { label: "Choose a device", run: async () => p.onNavigateTab("transfer", "queue") }
    : { label: "Choose files", run: async () => void (await p.onPickAndStage(false, false)) };

  return (
    <div className="ns-overview">
      <div className="ns-overview-col">
        <section
          className="ns-send-card ns-send-card-low"
          style={{ background: theme.primaryContainer, borderColor: theme.primaryEdge, color: theme.onPrimaryContainer }}
        >
          <div>
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10 }}>
              <h2 style={{ margin: 0, fontSize: 24, fontWeight: 500, letterSpacing: "-0.04em", lineHeight: 1.1 }}>
                {staged.length > 0 ? `${countOf(staged.length, "file")} ready to send` : "Send files"}
              </h2>
              {staged.length > 0 && (
                <button
                  type="button"
                  className="ns-pressable"
                  style={btnStyle(theme, "text")}
                  onClick={() => void p.onDispatch({ command: "clear_staged_items" })}
                >
                  Clear all
                </button>
              )}
            </div>
            <p style={{ margin: "6px 0 0", fontSize: 13.5, lineHeight: 1.45, color: theme.textMuted }}>
              {staged.length > 0
                ? `${formatBytes(stagedBytes)}. ${
                    isWebLink ? "Publish them as a link." : isMulti ? "Tick the devices that should get them." : "Now click the device that should get them."
                  }`
                : "Drop them on a device or anywhere in this window. They travel encrypted, end to end."}
            </p>
          </div>
          {staged.length > 0 && (
            <ReadyFiles theme={theme} items={staged} limit={2} oneLine onRemove={(file_id) => void p.onDispatch({ command: "remove_staged_item", file_id })} onShowAll={() => p.onNavigateTab("transfer", "queue")} />
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button
              className="ns-pressable"
              style={{ ...btnStyle(theme, "primary"), minHeight: 46, padding: "0 22px", fontSize: 14.5 }}
              onClick={() => void primary.run()}
            >
              <LucideSend size={17} />
              <span>{primary.label}</span>
            </button>
            <button className="ns-pressable" style={{ ...btnStyle(theme, "neutral"), minHeight: 46 }} onClick={() => void p.onPickAndStage(true, false, isWebLink)}>
              <LucideFolderPlus size={16} />
              <span>Folder</span>
            </button>
            <button className="ns-pressable" aria-label="Text or link" title="Send a text or a link" style={{ ...btnStyle(theme, "neutral"), minHeight: 46 }} onClick={() => p.onOpenModal({ type: "send_text" })}>
              <LucideMessageSquare size={16} />
              <span>Text</span>
            </button>
          </div>
        </section>

        <section style={{ display: "grid", gap: 10 }}>
          <SectionHeader theme={theme} title="Around you">
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "text")}
              title={asList ? "Show the devices on the radar" : "Show the devices as a list"}
              onClick={() => p.onSetNearbyView(asList ? "radar" : "list")}
            >
              {asList ? <LucideRadio size={15} /> : <LucideList size={15} />}
              <span>{asList ? "Radar" : "List"}</span>
            </button>
          </SectionHeader>
          <div className="ns-glass-card ns-card" style={{ ...cardStyle(theme), padding: 12, display: "grid", gap: 12 }}>
            {isMulti && here.length > 0 && (
              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8, flexWrap: "wrap" }}>
                <span style={{ fontSize: 13, fontWeight: 500 }}>{countOf(chosen.length, "device")} chosen</span>
                <button
                  type="button"
                  className="ns-pressable"
                  style={btnStyle(theme, "text")}
                  onClick={() => {
                    const ids = here.filter((d) => d.trust !== "Blocked").map((d) => d.id);
                    const all = ids.length > 0 && ids.every((id) => chosen.includes(id));
                    for (const id of ids) if (all === chosen.includes(id)) p.onToggleMultiPeerId(id);
                  }}
                >
                  Choose all or none
                </button>
              </div>
            )}
            {here.length === 0 && !p.searchQuery.trim() && (
              <div style={{ display: "grid", gap: 10, padding: "6px 6px 8px" }}>
                <div style={{ fontSize: 16, fontWeight: 500, letterSpacing: "-0.02em" }}>No devices found yet</div>
                <ol style={{ margin: 0, paddingInlineStart: 20, fontSize: 13.5, lineHeight: 1.7, color: theme.textMuted }}>
                  <li>Open NexSend on the other device.</li>
                  <li>Connect both to the same Wi-Fi or network.</li>
                  <li>Still nothing? Pair them with a QR code, or use a web link.</li>
                </ol>
                <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                  <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={() => p.onOpenModal({ type: "qr_connect" })}>
                    <LucideQrCode size={16} />
                    <span>Pair with QR</span>
                  </button>
                  <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onNavigateTab("connect", "web")}>
                    <LucideGlobe size={16} />
                    <span>Use a web link</span>
                  </button>
                </div>
              </div>
            )}
            {asList ? here.length > 0 && <NearbyList {...p} /> : <Radar {...p} />}
          </div>
        </section>
      </div>

      <div className="ns-overview-col">
        <section style={{ display: "grid", gap: 10 }}>
          <SectionHeader theme={theme} title="Receiving" />
          <div className="ns-list">
            <ChoiceMenu
              theme={theme}
              row
              label="Visibility"
              icon={<LucideEye size={18} />}
              options={visibilityOptions(snapshot)}
              value={currentVisibilityChoice(snapshot)}
              onPick={(choice) => void p.onDispatch(visibilityCommand(choice))}
            />
            <ChoiceMenu
              theme={theme}
              row
              label="Auto-accept"
              icon={<LucideShieldCheck size={18} />}
              options={AUTO_ACCEPT_OPTIONS}
              value={snapshot.settings.quick_save_mode}
              onPick={(mode) => void p.onDispatch({ command: "set_quick_save_mode", mode })}
            />
            {/* Stays visible while a non-default mode is active, so it can always be switched back. */}
            {(p.showAdvanced || sendMode !== "SingleRecipient") && (
              <ChoiceMenu
                theme={theme}
                row
                label="Send to"
                icon={<LucideSend size={18} />}
                options={SEND_MODE_OPTIONS}
                value={sendMode}
                onPick={(mode) => void p.onDispatch({ command: "set_send_mode", mode })}
              />
            )}
            <div>
              <button
                type="button"
                className="ns-row ns-row-hover ns-row-btn"
                title="A short code another NexSend app can type to pair with this device"
                aria-expanded={codeRevealed}
                onClick={() => setCodeRevealed((v) => !v)}
              >
                <span style={{ color: theme.textMuted, display: "inline-flex" }}>
                  <LucideKeyRound size={18} />
                </span>
                <span style={{ flex: 1, fontSize: 13.5, fontWeight: 500 }}>Pair code</span>
                <span style={{ fontSize: 13, color: theme.textMuted }}>{codeRevealed ? "Hide" : "Show"}</span>
              </button>
              {codeRevealed && (
                <div className="ns-reveal" style={{ display: "grid", justifyItems: "center", gap: 6, padding: "4px 16px 12px" }}>
                  <SegmentedCodeStrip code={snapshot.browser_share.short_access_code} dark={theme.isDark} />
                  <button
                    className="ns-pressable"
                    style={btnStyle(theme, "text")}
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

        <section style={{ display: "grid", gap: 10 }}>
          <SectionHeader theme={theme} title="Recent">
            <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => p.onNavigateTab("transfer", "all")}>
              All history
            </button>
          </SectionHeader>
          {snapshot.history.length === 0 ? (
            <div style={{ fontSize: 13, color: theme.textMuted, lineHeight: 1.55 }}>What you send and receive shows up here.</div>
          ) : (
            <RecentList {...p} entries={snapshot.history.slice(0, recentShown)} showPeer />
          )}
        </section>
      </div>
    </div>
  );
}

/** The devices around this one as rows: every one of them, where the radar has room for eight. */
function NearbyList(p: ScreenSharedProps & { here: DeviceEntry[] }) {
  const { theme, snapshot, here } = p;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";
  return (
    <div className="ns-nearby-list">
      {here.map((entry) => {
        const isBlocked = entry.trust === "Blocked";
        const isTicked = isMulti && p.selectedMultiPeerIds.includes(entry.id);
        return (
          <button
            key={entry.id}
            type="button"
            data-peer-drop-id={!isBlocked ? entry.id : undefined}
            className="ns-option"
            title={isMulti ? `Choose ${entry.name}` : `Send to ${entry.name}`}
            aria-pressed={isMulti ? isTicked : undefined}
            style={{ opacity: isBlocked ? 0.6 : 1 }}
            onClick={() => (isMulti && !isBlocked ? p.onToggleMultiPeerId(entry.id) : p.setSelectedPeerId(entry.id))}
          >
            <DeviceAvatar platform={entry.platform} form={entry.form} seed={entry.name} theme={theme} size={44} selected={isTicked} />
            <span style={{ minWidth: 0, flex: 1 }}>
              <span style={{ fontSize: 13.5, fontWeight: 500, lineHeight: 1.3, ...clampLines(2) }}>{entry.name}</span>
              <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted, marginTop: 1 }}>
                {platformLabel(entry.platform)} · {trustLabel(entry.trust)}
              </span>
            </span>
            {!isMulti && !isBlocked && (
              <span aria-hidden="true" style={{ color: theme.textMuted, display: "inline-flex" }}>
                <LucideSend size={16} />
              </span>
            )}
          </button>
        );
      })}
    </div>
  );
}

/** The positions are made for a radar 320 pixels high, and drawn a tenth further out. */
const RADAR_SHARE = (1.1 / 320) * 100;

/** The devices around this one. Click one to open it; in "several devices" mode, to tick it. */
function Radar(p: ScreenSharedProps & { here: DeviceEntry[] }) {
  const { theme, snapshot, here } = p;
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";
  const shown = here.slice(0, 8);
  const positions = computeRadarPeerPositions(shown.length);
  return (
    <div
      className="ns-radar-canvas"
      style={
        {
          background: theme.bgCardAlt,
          "--ns-ring": theme.isDark ? "rgba(255, 255, 255, 0.2)" : "rgba(20, 20, 18, 0.16)",
        } as React.CSSProperties
      }
    >
      {[91, 62, 33].map((d, i) => (
        <div
          key={d}
          className="ns-radar-ring"
          style={{
            width: `${d}cqmin`,
            height: `${d}cqmin`,
            background: i === 0 ? withAlpha(theme.bgCard, 0.6) : undefined,
            pointerEvents: "none",
          }}
        />
      ))}
      <div className="ns-radar-sweep" />
      <div className="ns-radar-pulse" />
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
      {shown.map((entry, idx) => {
        const pos = positions[idx];
        const isBlocked = entry.trust === "Blocked";
        const isTicked = isMulti && p.selectedMultiPeerIds.includes(entry.id);
        return (
          <button
            key={entry.id}
            type="button"
            data-peer-drop-id={!isBlocked ? entry.id : undefined}
            className="ns-radar-node"
            onClick={() => (isMulti && !isBlocked ? p.onToggleMultiPeerId(entry.id) : p.setSelectedPeerId(entry.id))}
            title={isMulti ? `Choose ${entry.name}` : `Send to ${entry.name}`}
            aria-label={entry.name}
            aria-pressed={isMulti ? isTicked : undefined}
            style={{
              position: "absolute",
              // In shares of the radar, so the devices keep their places when it grows.
              transform: `translate(${RADAR_SHARE * pos.x}cqmin, calc(${RADAR_SHARE * pos.y}cqmin + 8px))`,
              zIndex: 3,
              opacity: isBlocked ? 0.45 : 1,
            }}
          >
            <span style={{ display: "block" }}>
              <DeviceAvatar platform={entry.platform} form={entry.form} seed={entry.name} theme={theme} size="clamp(52px, 15cqmin, 80px)" selected={isTicked} />
            </span>
            <span className="ns-radar-name" style={{ color: isTicked ? theme.accentText : theme.textPrimary }}>
              {entry.name}
            </span>
          </button>
        );
      })}
      {here.length > 8 && (
        <div style={{ position: "absolute", bottom: 10, insetInlineEnd: 12, zIndex: 4 }}>
          <StatusChip theme={theme} tone="accent">+{here.length - 8} in the list</StatusChip>
        </div>
      )}
    </div>
  );
}
