import React, { useEffect, useState } from "react";
import type { CoreCommand, HistoryEntry, TransferItemProgress, TransferProgressSnapshot } from "../../bridge";
import {
  DesktopTheme,
  UI,
  formatBytes,
  formatDateTime,
  formatEta,
  formatTransferSpeed,
  microLabel,
} from "../../theme";
import {
  HistoryFilterMode,
  filterHistoryEntries,
  formatBandwidthLimitLabel,
  getTransferStatusVisual,
} from "../../utils/transferHelpers";
import {
  LucideArrowDownLeft,
  LucideArrowLeftRight,
  LucideArrowUpRight,
  LucideBan,
  LucideCheck,
  LucideFileText,
  LucideFolderPlus,
  LucideHash,
  LucidePlus,
  LucideRotateCw,
  LucideSend,
  LucideTrash2,
  LucideX,
} from "../LucideIcons";
import { DeviceAvatar, TransferDial } from "../ShowcaseArtwork";
import {
  ChoiceMenu,
  EmptyState,
  PaneMenu,
  SEND_MODE_OPTIONS,
  ScreenSharedProps,
  SectionHeader,
  StatusChip,
  SwitchToggle,
  TransferStatusIcon,
  ViewHeader,
  btnStyle,
  canRetryOutgoing,
  cardStyle,
  clampLines,
  countOf,
  iconBtnStyle,
  isTransferTerminalStatus,
  codeToCompare,
  platformLabel,
  protocolName,
  trustLabel,
} from "./shared";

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
            {t.direction === "Sending" ? "To" : "From"} {t.peer_display_name} · {t.files_completed} of {t.total_files} · {speedText}
          </div>
          <div style={{ fontSize: 12.5, fontWeight: 400, color: theme.textMuted }}>
            {codeToCompare(t) ? `Code ${codeToCompare(t)} · ` : ""}
            {statusLabel} · {Math.round(pct)}% · {formatBytes(t.bytes_transferred)} / {formatBytes(t.total_bytes)}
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
              Send this first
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

type TransferSection = "active" | "queue" | HistoryFilterMode;

const HISTORY_SECTIONS: readonly (readonly [HistoryFilterMode, string, React.ReactNode])[] = [
  ["all", "All history", <LucideFileText key="i" size={17} />],
  ["sent", "Sent", <LucideArrowUpRight key="i" size={17} />],
  ["received", "Received", <LucideArrowDownLeft key="i" size={17} />],
  ["completed", "Completed", <LucideCheck key="i" size={17} />],
  ["failed", "Failed or stopped", <LucideBan key="i" size={17} />],
];

export function TransferScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [autoClearedIds, setAutoClearedIds] = useState<string[]>([]);
  const [expandedHistoryIds, setExpandedHistoryIds] = useState<string[]>([]);
  const [confirmClearHist, setConfirmClearHist] = useState(false);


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
  const isMulti = snapshot.settings.send_mode === "MultipleRecipients";
  const isWebLinkMode = snapshot.settings.send_mode === "ShareViaLink";
  const staged = snapshot.staged_send_items;

  // Opened without a choice, the screen shows what matters most right now.
  const section: TransferSection =
    (p.sections.transfer as TransferSection | undefined) || (active.length > 0 ? "active" : staged.length > 0 ? "queue" : "all");
  const historyMode: HistoryFilterMode | null = section === "active" || section === "queue" ? null : section;
  const filteredHistory = historyMode ? filterHistoryEntries(snapshot.history, p.searchQuery.trim(), historyMode) : [];

  const toggleExpandedHistory = (transferId: string) => {
    setExpandedHistoryIds((prev) =>
      prev.includes(transferId) ? prev.filter((id) => id !== transferId) : [...prev, transferId],
    );
  };

  return (
    <div className="ns-panes">
      <PaneMenu
        label="Transfers"
        current={section}
        onPick={(id) => p.onNavigateTab("transfer", id)}
        groups={[
          {
            title: "Now",
            items: [
              { id: "active", label: "In progress", icon: <LucideArrowLeftRight size={17} />, badge: active.length },
              { id: "queue", label: "Ready to send", icon: <LucideSend size={17} />, badge: staged.length },
            ],
          },
          { title: "History", items: HISTORY_SECTIONS.map(([id, label, icon]) => ({ id, label, icon })) },
        ]}
      />
      <section className="ns-pane ns-pane-view" aria-label="Transfers">
        <div key={section} className="ns-view-body ns-reveal">
          {section === "active" ? renderActive() : section === "queue" ? <SendQueue {...p} /> : renderHistory()}
        </div>
      </section>
    </div>
  );

  function renderActive() {
    return (
      <>
        <ViewHeader theme={theme} title="In progress">
          {active.length > 0 && (
            <>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onDispatch({ command: "pause_all_transfers" })}>
                Pause all
              </button>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onDispatch({ command: "resume_all_transfers" })}>
                Resume all
              </button>
            </>
          )}
        </ViewHeader>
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
                  {primaryTransfer.direction === "Sending" ? "Sending to" : "Receiving from"} · {primaryTransfer.files_completed} of {countOf(primaryTransfer.total_files, "file")}
                </span>
                <StatusChip theme={theme} tone="accent">
                  {primaryTransfer.transport_status_text}
                </StatusChip>
                {codeToCompare(primaryTransfer) && (
                  <StatusChip theme={theme} tone="accent">
                    Both devices show code {codeToCompare(primaryTransfer)}
                  </StatusChip>
                )}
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
                    p.retryableTransferIds,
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
                          Send this first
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
                Files ({primaryTransfer.items.length})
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
                  canRetry={canRetryOutgoing(p.retryableTransferIds, t.direction, t.transfer_id, t.status)}
                  theme={theme}
                  onDispatch={p.onDispatch}
                  onRetryTransfer={p.onRetryTransfer}
                />
              ))}
            </div>
          )}
        </div>
        ) : (
          <EmptyState
            theme={theme}
            title="Nothing is moving right now"
            actions={
              <>
                <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => void p.onPickAndStage(false)}>
                  <LucidePlus size={16} />
                  <span>Choose files</span>
                </button>
                <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onPickAndStage(true)}>
                  <LucideFolderPlus size={16} />
                  <span>Choose a folder</span>
                </button>
              </>
            }
          >
            Files on their way show their progress here. Drop files anywhere in the window to start.
          </EmptyState>
        )}
        <div className="ns-list">
          <SwitchToggle
            theme={theme}
            label="Clear finished transfers"
            hint="Takes them off this list after 3 seconds. They stay in History."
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
            <div className="ns-row" style={{ flexWrap: "wrap", fontSize: 12.5, color: theme.textMuted }}>
              <span style={{ flex: "1 1 200px" }}>
                Speed Boost {snapshot.settings.speed_boost_enabled ? "on" : "off"} · Upload limit:{" "}
                {formatBandwidthLimitLabel(snapshot.settings.max_upload_bytes_per_sec)} · Download limit:{" "}
                {formatBandwidthLimitLabel(snapshot.settings.max_download_bytes_per_sec)}
              </span>
              <button type="button" className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => p.onNavigateTab("utilities", "speed")}>
                Change speed settings
              </button>
            </div>
          )}
        </div>
      </>
    );
  }

  function renderHistory() {
    const title = HISTORY_SECTIONS.find(([id]) => id === historyMode)?.[1] ?? "History";
    return (
      <>
        <ViewHeader theme={theme} title={title} subtitle={p.searchQuery.trim() ? `${countOf(filteredHistory.length, "match")}`.replace("matchs", "matches") : countOf(filteredHistory.length, "transfer")}>
          <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
            Open downloads folder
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
                  Clear everything
                </button>
                <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => setConfirmClearHist(false)}>
                  Keep
                </button>
              </>
            ) : (
              <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => setConfirmClearHist(true)}>
                Clear history
              </button>
            ))}
        </ViewHeader>
        {filteredHistory.length === 0 ? (
          <EmptyState theme={theme} title={snapshot.history.length === 0 ? "No transfers yet" : "Nothing here"}>
            {snapshot.history.length === 0
              ? "Everything you send and receive is listed here. The files themselves stay in your downloads folder."
              : "No transfer fits this view or your search."}
          </EmptyState>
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
              const canRetry = canRetryOutgoing(p.retryableTransferIds, h.direction, h.transfer_id, h.status);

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
                          {h.file_names.join(", ") || "Transfer"}
                        </div>
                        <div style={{ color: theme.textMuted, fontWeight: 400, marginTop: 2 }}>
                          {h.direction === "Sending" ? "To" : "From"} {h.peer_display_name} · {formatBytes(h.total_bytes)} ·{" "}
                          {formatDateTime(h.timestamp_unix_ms)}
                          {visual.kind === "completed" ? "" : ` · ${visual.label}`}
                          {visual.detail ? ` (${visual.detail})` : ""}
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
      </>
    );
  }
}

/** The files waiting to go out, who gets them, and one button that sends. */
function SendQueue(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const mode = snapshot.settings.send_mode;
  const isMulti = mode === "MultipleRecipients";
  const isWebLink = mode === "ShareViaLink";
  const staged = snapshot.staged_send_items;
  const totalBytes = staged.reduce((sum, item) => sum + item.size_bytes, 0);
  const devices = snapshot.nearby_devices.filter((d) => d.trust_level !== "Blocked");
  // With a single device around there is nothing to choose.
  const target = devices.find((d) => d.profile.device_id === p.selectedPeerId) ?? (devices.length === 1 ? devices[0] : null);
  const canSend = isWebLink || (isMulti ? p.selectedMultiPeerIds.length > 0 : target !== null);

  const send = async () => {
    if (isWebLink) {
      await p.onShareStagedToWeb();
      if (snapshot.browser_share.status !== "Running") {
        await p.onDispatch({ command: "set_browser_share_status", status: "Running" });
      }
      p.onNavigateTab("connect", "web");
    } else if (isMulti) {
      await p.onSendStagedToMultiplePeers(p.selectedMultiPeerIds);
    } else if (target) {
      await p.onSendStagedToPeer(target.profile.device_id);
    }
  };

  if (staged.length === 0) {
    return (
      <>
        <ViewHeader theme={theme} title="Ready to send" />
        <EmptyState
          theme={theme}
          title="No files chosen"
          actions={
            <>
              <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => void p.onPickAndStage(false)}>
                <LucidePlus size={16} />
                <span>Choose files</span>
              </button>
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onPickAndStage(true)}>
                <LucideFolderPlus size={16} />
                <span>Choose a folder</span>
              </button>
            </>
          }
        >
          Drop files or folders anywhere in this window, paste them with Ctrl+V, or choose them here.
        </EmptyState>
      </>
    );
  }

  return (
    <>
      <ViewHeader theme={theme} title="Ready to send" subtitle={`${countOf(staged.length, "file")} · ${formatBytes(totalBytes)}`}>
        <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onPickAndStage(false)}>
          <LucidePlus size={16} />
          <span>Add files</span>
        </button>
        <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onPickAndStage(true)}>
          <LucideFolderPlus size={16} />
          <span>Add folder</span>
        </button>
        <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => p.onDispatch({ command: "clear_staged_items" })}>
          Clear
        </button>
      </ViewHeader>

      <div className="ns-list">
        {staged.map((item) => (
          <div key={item.file_id} className="ns-row" style={{ minHeight: 48, padding: "6px 8px 6px 16px" }}>
            <span style={{ flex: 1, minWidth: 0, fontSize: 13.5, fontWeight: 500, ...clampLines(2) }}>{item.relative_path}</span>
            <span className="ns-fact" style={{ color: theme.textMuted, flexShrink: 0 }}>{formatBytes(item.size_bytes)}</span>
            <button
              className="ns-pressable ns-icon-btn"
              aria-label={`Remove ${item.relative_path}`}
              title="Remove"
              style={iconBtnStyle(theme)}
              onClick={() => p.onDispatch({ command: "remove_staged_item", file_id: item.file_id })}
            >
              <LucideX size={16} />
            </button>
          </div>
        ))}
      </div>

      <section style={{ display: "grid", gap: 10 }}>
        <SectionHeader theme={theme} title="Send to">
          {/* Stays visible while a non-default mode is active, so it can always be switched back. */}
          {(p.showAdvanced || mode !== "SingleRecipient") && (
            <ChoiceMenu
              theme={theme}
              label="Send to"
              options={SEND_MODE_OPTIONS}
              value={mode}
              onPick={(next) => void p.onDispatch({ command: "set_send_mode", mode: next })}
            />
          )}
          <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onOpenModal({ type: "manual_connect" })}>
            <LucideHash size={15} />
            <span>Add by code or address</span>
          </button>
        </SectionHeader>
        {isWebLink ? (
          <div className="ns-list">
            <div className="ns-row" style={{ fontSize: 13.5, color: theme.textMuted }}>
              Anyone on your network with the link can open it in a browser. No app needed.
            </div>
          </div>
        ) : devices.length === 0 ? (
          <div className="ns-list">
            <div className="ns-row" style={{ fontSize: 13.5, color: theme.textMuted }}>
              No devices found yet. Open NexSend on the other device, on the same network.
            </div>
          </div>
        ) : (
          <div className="ns-list" role={isMulti ? "group" : "radiogroup"} aria-label="Send to">
            {devices.map((peer) => {
              const id = peer.profile.device_id;
              const chosen = isMulti ? p.selectedMultiPeerIds.includes(id) : target?.profile.device_id === id;
              return (
                <button
                  key={id}
                  type="button"
                  role={isMulti ? "checkbox" : "radio"}
                  aria-checked={chosen}
                  data-peer-drop-id={id}
                  className="ns-row ns-row-hover ns-row-btn"
                  onClick={() => (isMulti ? p.onToggleMultiPeerId(id) : p.setSelectedPeerId(id))}
                >
                  <DeviceAvatar platform={peer.profile.platform} seed={peer.profile.display_name} theme={theme} size={36} />
                  <span style={{ flex: 1, minWidth: 0 }}>
                    <span style={{ fontSize: 13.5, fontWeight: 500, ...clampLines(2) }}>{peer.profile.display_name}</span>
                    <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted }}>
                      {peer.protocol_kind && peer.protocol_kind !== "NexSend"
                        ? protocolName(peer.protocol_kind)
                        : platformLabel(peer.profile.platform)}{" "}
                      · {trustLabel(peer.trust_level)}
                    </span>
                  </span>
                  <span className={chosen ? "ns-check is-on" : "ns-check"} aria-hidden="true">
                    <LucideCheck size={14} />
                  </span>
                </button>
              );
            })}
          </div>
        )}
      </section>

      <div className="ns-send-bar" style={{ background: theme.bgCard, boxShadow: theme.shadowOverlay }}>
        <span style={{ flex: 1, minWidth: 0, fontSize: 13, color: theme.textMuted }}>
          {canSend ? `${countOf(staged.length, "file")} · ${formatBytes(totalBytes)}` : "Choose who gets the files"}
        </span>
        <button
          className="ns-pressable"
          style={{ ...btnStyle(theme, "primary", !canSend), minHeight: 44, padding: "0 22px", fontSize: 14.5, minWidth: 0 }}
          disabled={!canSend}
          onClick={() => void send()}
        >
          <LucideSend size={16} />
          <span style={{ overflow: "hidden", textOverflow: "ellipsis" }}>
            {isWebLink
              ? "Create web link"
              : isMulti
              ? `Send to ${countOf(p.selectedMultiPeerIds.length, "device")}`
              : target
              ? `Send to ${target.profile.display_name}`
              : "Send"}
          </span>
        </button>
      </div>
    </>
  );
}
