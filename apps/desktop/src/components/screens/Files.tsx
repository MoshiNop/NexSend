import React, { useEffect, useRef, useState } from "react";
import { DesktopFileEntry, isTauriRuntime } from "../../bridge";
import { DesktopTheme, UI, formatBytes, formatDateTime } from "../../theme";
import {
  BrowseSortMode,
  filterBrowseEntries,
  isPreviewableRasterImage,
  normalizeBrowseCategory,
  sortBrowseEntries,
  toggleBrowsePathSelection,
  toggleSelectAllBrowsePaths,
} from "../../utils/transferHelpers";
import {
  LucideArrowUpRight,
  LucideFileArchive,
  LucideFileText,
  LucideFilm,
  LucideFolder,
  LucideFolderOpen,
  LucideGlobe,
  LucideHeadphones,
  LucideImage,
  LucideLayoutGrid,
  LucideLock,
  LucidePlus,
  LucideSend,
  LucideSparkles,
  LucideTrash2,
  LucideX,
} from "../LucideIcons";
import { FilePicture, loadPreview } from "../PaperArt";
import {
  ChoiceMenu,
  ChoiceOption,
  EmptyState,
  PaneMenu,
  ScreenSharedProps,
  SoftAmber,
  ViewHeader,
  btnStyle,
  clampLines,
  countOf,
  iconBtnStyle,
} from "./shared";
import { SendToPopover } from "./SendTo";

const CATEGORIES = [
  { name: "Photos", icon: <LucideImage size={17} /> },
  { name: "Videos", icon: <LucideFilm size={17} /> },
  { name: "Audio", icon: <LucideHeadphones size={17} /> },
  { name: "Documents", icon: <LucideFileText size={17} /> },
  { name: "Apps", icon: <LucideLayoutGrid size={17} /> },
  { name: "Archives", icon: <LucideFileArchive size={17} /> },
  { name: "Other", icon: <LucideSparkles size={17} /> },
] as const;

const SORT_OPTIONS: readonly ChoiceOption<BrowseSortMode>[] = [
  { value: "date_desc", label: "Newest first" },
  { value: "date_asc", label: "Oldest first" },
  { value: "name_asc", label: "Name, A to Z" },
  { value: "name_desc", label: "Name, Z to A" },
  { value: "size_desc", label: "Largest first" },
  { value: "size_asc", label: "Smallest first" },
];

/** How full the disk is, and what this app holds of it. */
export function StorageMeter({ theme, storageReport, onCleanTempFiles }: Pick<ScreenSharedProps, "theme" | "storageReport" | "onCleanTempFiles">) {
  const report = storageReport;
  if (!report) return <div style={{ padding: "8px 12px", fontSize: 12.5, color: theme.textMuted }}>Measuring storage…</div>;
  const total = Math.max(0, report.total_bytes);
  const share = (bytes: number) => (total > 0 ? Math.max(0, Math.min(100, (bytes / total) * 100)) : 0);
  const used = share(report.used_bytes);
  const temp = report.part_files_bytes ?? 0;
  const segments = [
    { key: "other", label: "Other files", pct: Math.max(0, used - share(report.downloads_bytes) - share(temp)), color: theme.isDark ? "#F6F4EE" : "#4A4843" },
    { key: "downloads", label: "Downloads", pct: share(report.downloads_bytes), color: theme.accentSolid },
    { key: "temp", label: "Unfinished", pct: share(temp), color: SoftAmber },
  ].filter((segment) => segment.key !== "temp" || temp > 0);
  return (
    <div style={{ display: "grid", gap: 8, padding: "10px 12px 6px" }}>
      <div style={{ display: "flex", justifyContent: "space-between", gap: 8, fontSize: 12.5 }}>
        <span style={{ fontWeight: 500 }}>Storage</span>
        <span style={{ color: theme.textMuted }}>{Math.round(used)}% used</span>
      </div>
      <div
        role="img"
        aria-label={`${Math.round(used)} percent of the disk is used`}
        style={{ display: "flex", height: 7, borderRadius: UI.radiusButton, background: theme.track, overflow: "hidden" }}
      >
        {segments.map((segment) =>
          segment.pct > 0 ? (
            <span key={segment.key} title={segment.label} style={{ flex: `0 0 ${segment.pct}%`, minWidth: 3, background: segment.color }} />
          ) : null,
        )}
      </div>
      <div style={{ fontSize: 12.5, color: theme.textMuted, lineHeight: 1.45 }}>
        {formatBytes(report.free_bytes)} free of {formatBytes(total)}
      </div>
      {temp > 0 && (
        <button
          type="button"
          className="ns-pressable"
          title="What interrupted transfers left behind"
          style={{ ...btnStyle(theme, "neutral"), minHeight: 32, padding: "0 12px" }}
          onClick={() => void onCleanTempFiles()}
        >
          Clean up {formatBytes(temp)}
        </button>
      )}
    </div>
  );
}

/** Everything about one file, and everything that can be done with it. */
export function FileDetails({
  theme,
  file,
  preview,
  onClose,
  onOpen,
  onReveal,
  onSend,
  onShareToWeb,
  onVault,
  onTrash,
}: {
  theme: DesktopTheme;
  file: DesktopFileEntry;
  preview?: string;
  onClose: () => void;
  onOpen: () => void;
  onReveal: () => void;
  onSend: (button: HTMLElement) => void;
  onShareToWeb: () => void;
  onVault: () => void;
  onTrash: () => void;
}) {
  const action = (icon: React.ReactNode, label: string, run: () => void, color?: string) => (
    <button type="button" className="ns-menu-btn" style={color ? { color } : undefined} onClick={run}>
      {icon}
      <span>{label}</span>
    </button>
  );
  return (
    <aside className="ns-pane ns-pane-detail ns-reveal" aria-label={`Details of ${file.name}`}>
      <div style={{ display: "flex", justifyContent: "flex-end" }}>
        <button type="button" className="ns-pressable ns-icon-btn" style={iconBtnStyle(theme)} aria-label="Close details" title="Close" onClick={onClose}>
          <LucideX size={17} />
        </button>
      </div>
      <div style={{ display: "grid", justifyItems: "center", gap: 14, textAlign: "center" }}>
        <FilePicture name={file.name} category={file.category} dark={theme.isDark} preview={preview} size={preview ? 180 : 112} />
        <div style={{ minWidth: 0, maxWidth: "100%" }}>
          <div style={{ fontSize: 15, fontWeight: 500, lineHeight: 1.35, overflowWrap: "anywhere" }}>{file.name}</div>
          <div style={{ fontSize: 12.5, color: theme.textMuted, marginTop: 5, lineHeight: 1.5 }}>
            {normalizeBrowseCategory(file.category)} · {formatBytes(file.size_bytes)}
            <br />
            {file.modified_display || formatDateTime(file.modified_ms)}
          </div>
        </div>
      </div>
      <div style={{ display: "grid", gap: 8 }}>
        <button type="button" className="ns-pressable" style={{ ...btnStyle(theme, "primary"), minHeight: 44 }} onClick={onOpen}>
          <LucideArrowUpRight size={16} />
          <span>Open</span>
        </button>
        <button type="button" className="ns-pressable" style={{ ...btnStyle(theme, "neutral"), minHeight: 44 }} onClick={(e) => onSend(e.currentTarget)}>
          <LucideSend size={16} />
          <span>Send to a device</span>
        </button>
      </div>
      <div className="ns-menu">
        {action(<LucideFolderOpen size={17} />, "Show in folder", onReveal)}
        {action(<LucideGlobe size={17} />, "Share as web link", onShareToWeb)}
        {action(<LucideLock size={17} />, "Move to Safe Vault", onVault)}
        {action(<LucideTrash2 size={17} />, "Move to Trash", onTrash, theme.dangerText)}
      </div>
    </aside>
  );
}

export function BrowseScreen(p: ScreenSharedProps) {
  const { theme } = p;
  const [pageLimit, setPageLimit] = useState(40);
  const [sortMode, setSortMode] = useState<BrowseSortMode>("date_desc");
  const [selectedPaths, setSelectedPaths] = useState<string[]>([]);
  const [openPath, setOpenPath] = useState<string | null>(null);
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

  const counts: Record<string, number> = {};
  for (const f of p.downloads) {
    const cat = normalizeBrowseCategory(f.category);
    counts[cat] = (counts[cat] ?? 0) + 1;
  }

  const category = p.selectedCategory === "All" ? "All" : normalizeBrowseCategory(p.selectedCategory);
  const filtered = sortBrowseEntries(filterBrowseEntries(p.downloads, p.selectedCategory, p.searchQuery), sortMode);
  const visibleSlice = filtered.slice(0, pageLimit);
  const openFile = filtered.find((f) => f.path === openPath) ?? null;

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
      // A failed preview keeps the drawn cover; the path stays marked so it is not retried.
      void loadPreview(entry.path).then((url) => {
        if (previewsMountedRef.current && url) {
          setPreviewUrls((prev) => ({ ...prev, [entry.path]: url }));
        }
      });
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps -- keyed on the joined visible paths
  }, [visiblePathsKey]);

  const selectedSet = new Set(selectedPaths);
  const selectedTotalBytes = p.downloads
    .filter((f) => selectedSet.has(f.path))
    .reduce((acc, f) => acc + f.size_bytes, 0);
  const allVisibleSelected = visibleSlice.length > 0 && visibleSlice.every((f) => selectedSet.has(f.path));

  // The files for which the choice of devices is open, and the button it hangs on.
  const [sending, setSending] = useState<{ paths: string[]; anchor: HTMLElement } | null>(null);
  const askWho = (paths: string[], anchor: HTMLElement) => setSending((prev) => (prev?.anchor === anchor ? null : { paths, anchor }));
  const sharePaths = async (paths: string[]) => {
    setSelectedPaths([]);
    await p.onStagePaths(paths, true);
    p.onNavigateTab("connect", "web");
  };
  const askFor = (kind: "vault" | "trash", paths: string[], label: string) => setConfirmFileAction({ kind, paths, label });

  const barAction = (icon: React.ReactNode, label: string, title: string, run: () => void, tone: "neutral" | "danger" = "neutral") => (
    <button type="button" className="ns-pressable ns-bar-action" style={{ ...btnStyle(theme, tone), minHeight: 44 }} aria-label={title} title={title} onClick={run}>
      {icon}
      <span>{label}</span>
    </button>
  );

  return (
    <div className={openFile ? "ns-panes has-detail" : "ns-panes"}>
      <PaneMenu
        label="File types"
        current={category}
        onPick={(id) => {
          if (id === "vault" || id === "trash") {
            p.onOpenModal({ type: id });
            return;
          }
          setPageLimit(40);
          p.setSelectedCategory(id);
        }}
        groups={[
          {
            title: "Downloads",
            items: [
              { id: "All", label: "All files", icon: <LucideFolder size={17} />, badge: p.downloads.length },
              ...CATEGORIES.map((cat) => ({ id: cat.name, label: cat.name, icon: cat.icon, badge: counts[cat.name] })),
            ],
          },
          {
            title: "Kept apart",
            items: [
              { id: "vault", label: "Safe Vault", icon: <LucideLock size={17} /> },
              { id: "trash", label: "Trash", icon: <LucideTrash2 size={17} /> },
            ],
          },
        ]}
        footer={<StorageMeter theme={theme} storageReport={p.storageReport} onCleanTempFiles={p.onCleanTempFiles} />}
      />

      <section className="ns-pane ns-pane-view" aria-label="Files">
        <div key={category} className="ns-view-body ns-reveal">
          <ViewHeader
            theme={theme}
            title={category === "All" ? "All files" : category}
            subtitle={
              <span style={{ overflowWrap: "anywhere" }}>
                {countOf(filtered.length, "file")} in {p.snapshot.settings.save_rules.default_download_dir}
              </span>
            }
          >
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={p.onOpenDownloads}>
              <LucideFolderOpen size={16} />
              <span>Open folder</span>
            </button>
            <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={p.onPickDownloadFolder}>
              Change folder
            </button>
          </ViewHeader>

          {p.filesLoadError && (
            <div
              role="alert"
              style={{ background: theme.dangerBg, color: theme.dangerText, borderRadius: UI.radiusPanel, padding: "12px 16px", fontSize: 13, fontWeight: 500 }}
            >
              Could not read the downloads folder: {p.filesLoadError}
            </div>
          )}

          {filtered.length === 0 ? (
            <EmptyState
              theme={theme}
              picture={p.searchQuery.trim() ? "search" : "files"}
              title={p.downloads.length === 0 ? "No files received yet" : "No files here"}
              actions={
                <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => void p.onPickAndStage(false)}>
                  <LucidePlus size={16} />
                  <span>Send a file</span>
                </button>
              }
            >
              {p.searchQuery.trim()
                ? `Nothing matches "${p.searchQuery.trim()}".`
                : "Files other devices send you are saved in this folder and listed here."}
            </EmptyState>
          ) : (
            <>
              <div style={{ display: "flex", alignItems: "center", gap: 8, flexWrap: "wrap", minHeight: 40 }}>
                <label style={{ display: "flex", alignItems: "center", gap: 10, fontSize: 13, cursor: "pointer", flex: 1, paddingInlineStart: 16, whiteSpace: "nowrap" }}>
                  <input
                    type="checkbox"
                    checked={allVisibleSelected}
                    onChange={() => setSelectedPaths((prev) => toggleSelectAllBrowsePaths(prev, visibleSlice))}
                    style={{ accentColor: theme.accentSolid, width: 16, height: 16 }}
                  />
                  <span>Select all</span>
                </label>
                <ChoiceMenu theme={theme} label="Sort files" options={SORT_OPTIONS} value={sortMode} onPick={setSortMode} />
              </div>

              {confirmFileAction && (
                <div
                  role="alertdialog"
                  aria-label="Confirm"
                  className="ns-reveal ns-confirm"
                  style={{ background: theme.bgCard, borderColor: confirmFileAction.kind === "trash" ? theme.dangerText : theme.outline }}
                >
                  <span>
                    {confirmFileAction.kind === "vault"
                      ? `Encrypt ${confirmFileAction.label} and move into Safe Vault?`
                      : `Move ${confirmFileAction.label} to Trash?`}
                  </span>
                  <div style={{ display: "flex", gap: 6 }}>
                    <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => setConfirmFileAction(null)}>
                      Cancel
                    </button>
                    <button
                      autoFocus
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
                      {confirmFileAction.kind === "vault" ? "Move to Safe Vault" : "Move to Trash"}
                    </button>
                  </div>
                </div>
              )}

              <div className="ns-list">
                {visibleSlice.map((file) => {
                  const checked = selectedSet.has(file.path);
                  const isOpen = file.path === openFile?.path;
                  return (
                    <div
                      key={file.path}
                      className={isOpen ? "ns-row ns-row-hover ns-file is-open" : "ns-row ns-row-hover ns-file"}
                      style={checked ? { background: theme.primaryContainer, color: theme.onPrimaryContainer } : undefined}
                    >
                      {/* The box and the picture beside it choose the file; its name opens it. */}
                      <label className="ns-pick" title={`Select ${file.name}`}>
                        <input
                          type="checkbox"
                          checked={checked}
                          onChange={() => setSelectedPaths((prev) => toggleBrowsePathSelection(prev, file.path))}
                          aria-label={`Select ${file.name}`}
                          style={{ accentColor: theme.accentSolid }}
                        />
                        <FilePicture name={file.name} category={file.category} dark={theme.isDark} preview={previewUrls[file.path]} size={42} />
                      </label>
                      <button
                        type="button"
                        className="ns-file-main"
                        aria-expanded={isOpen}
                        title={`${file.name}\nDouble-click to open`}
                        onClick={() => setOpenPath(isOpen ? null : file.path)}
                        onDoubleClick={() => {
                          setOpenPath(file.path);
                          void p.onOpenFile(file.path);
                        }}
                      >
                        <span style={{ minWidth: 0, flex: 1 }}>
                          <span style={{ fontSize: 13.5, fontWeight: 500, ...clampLines(2) }}>{file.name}</span>
                          <span style={{ display: "block", fontSize: 12.5, color: checked ? "inherit" : theme.textMuted, marginTop: 1 }}>
                            {normalizeBrowseCategory(file.category)} · {formatBytes(file.size_bytes)} ·{" "}
                            {file.modified_display || formatDateTime(file.modified_ms)}
                          </span>
                        </span>
                      </button>
                      <button
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label={`Send ${file.name}`}
                        title="Send to a device"
                        onClick={(e) => askWho([file.path], e.currentTarget)}
                      >
                        <LucideSend size={17} color={theme.accentText} />
                      </button>
                    </div>
                  );
                })}
              </div>
              {filtered.length > pageLimit && (
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 10 }}>
                  <span style={{ fontSize: 12.5, color: theme.textMuted }}>
                    Showing {pageLimit} of {countOf(filtered.length, "file")}
                  </span>
                  <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={() => setPageLimit((prev) => prev + 40)}>
                    Show 40 more
                  </button>
                </div>
              )}

              {selectedPaths.length > 0 && (
                <div
                  role="toolbar"
                  aria-label="Chosen files"
                  className="ns-send-bar ns-select-bar"
                  style={{ background: theme.bgCard, boxShadow: theme.shadowOverlay }}
                >
                  <span style={{ flex: 1, minWidth: 0 }}>
                    <span style={{ display: "block", fontSize: 14, fontWeight: 500 }}>{selectedPaths.length} selected</span>
                    <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted }}>{formatBytes(selectedTotalBytes)}</span>
                  </span>
                  <button
                    type="button"
                    className="ns-pressable"
                    aria-haspopup="dialog"
                    style={{ ...btnStyle(theme, "primary"), minHeight: 44, padding: "0 20px" }}
                    onClick={(e) => askWho([...selectedPaths], e.currentTarget)}
                  >
                    <LucideSend size={16} />
                    <span>Send</span>
                  </button>
                  {barAction(<LucideGlobe size={16} />, "Web link", "Share as web link", () => void sharePaths([...selectedPaths]))}
                  {barAction(<LucideLock size={16} />, "To vault", "Move to Safe Vault", () =>
                    askFor("vault", [...selectedPaths], countOf(selectedPaths.length, "file")),
                  )}
                  {barAction(
                    <LucideTrash2 size={16} />,
                    "Trash",
                    "Move to Trash",
                    () => askFor("trash", [...selectedPaths], countOf(selectedPaths.length, "file")),
                    "danger",
                  )}
                  <button
                    type="button"
                    className="ns-pressable ns-icon-btn"
                    style={iconBtnStyle(theme)}
                    aria-label="Clear selection"
                    title="Clear selection"
                    onClick={() => setSelectedPaths([])}
                  >
                    <LucideX size={17} />
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      </section>

      {openFile && (
        <FileDetails
          key={openFile.path}
          theme={theme}
          file={openFile}
          preview={previewUrls[openFile.path]}
          onClose={() => setOpenPath(null)}
          onOpen={() => void p.onOpenFile(openFile.path)}
          onReveal={() => void p.onRevealInFolder(openFile.path)}
          onSend={(button) => askWho([openFile.path], button)}
          onShareToWeb={() => void sharePaths([openFile.path])}
          onVault={() => askFor("vault", [openFile.path], `"${openFile.name}"`)}
          onTrash={() => askFor("trash", [openFile.path], `"${openFile.name}"`)}
        />
      )}

      {sending && (
        <SendToPopover
          key={sending.paths.join("\n")}
          p={p}
          anchor={sending.anchor}
          onSend={(ids) => {
            setSelectedPaths([]);
            void p.onSendToDevices(ids, sending.paths);
          }}
          onWebLink={() => void sharePaths(sending.paths)}
          onClose={() => setSending(null)}
        />
      )}
    </div>
  );
}
