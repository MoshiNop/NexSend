import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  BrowserUploadRequest,
  BrowserVisitorRequest,
  CoreCommand,
  CoreEvent,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopOptions,
  DesktopStorageReport,
  DiagnosticReport,
  IncomingTransferPrompt,
  LocalSendPinPrompt,
  SasPairingPrompt,
  SaveLocationRules,
  SnapshotWithQr,
  TrashItem,
  VaultItem,
  desktopApi,
  isTauriRuntime,
  subscribeCloseRequested,
  subscribeCoreEvents,
  subscribeLaunchSend,
  subscribeResync,
} from "./bridge";
import {
  ActiveModal,
  BrowserUploadApprovalModal,
  BrowserVisitorApprovalModal,
  CloseConfirmationModal,
  IncomingConsentModal,
  IncomingTextModal,
  IncomingTextModalState,
  LocalSendPinModal,
  SasPairingVerificationModal,
  UtilityModals,
} from "./components/Modals";
import {
  BrowseScreen,
  CrossPlatformScreen,
  StartScreen,
  TransferScreen,
  UtilitiesScreen,
} from "./components/Screens";
import { NearbyView, Popover, ReceiveChoices, countOf, visibilitySummary } from "./components/screens/shared";
import {
  NexSendLogoMark,
  DeviceAvatar,
} from "./components/ShowcaseArtwork";
import {
  LucideArrowLeftRight,
  LucideFolder,
  LucideFolderPlus,
  LucideHouse,
  LucidePencil,
  LucidePlus,
  LucideQrCode,
  LucideSearch,
  LucideSettings,
  LucideTabletSmartphone,
} from "./components/LucideIcons";
import { UI, formatBytes, normalizeUiSkin, resolveDesktopTheme, withAlpha } from "./theme";
import { useProgressQuietSnapshot } from "./utils/snapshotStability";
import { selectActiveDesktopModal } from "./utils/transferHelpers";

export type TabId = "start" | "browse" | "transfer" | "connect" | "utilities";

const IS_MAC_PLATFORM =
  typeof navigator !== "undefined" && /Mac|iPhone|iPad|Darwin/i.test(navigator.platform || navigator.userAgent);
const MOD_SHORTCUT_PREFIX = IS_MAC_PLATFORM ? "⌘" : "Ctrl+";

function inspectDropTargetAt(pos?: { x: number; y: number }): {
  isWebShareZone: boolean;
  peerDeviceId: string | null;
} {
  if (!pos || typeof document === "undefined") {
    return { isWebShareZone: false, peerDeviceId: null };
  }
  const dpr = window.devicePixelRatio || 1;
  const candidates: (Element | null)[] = [
    document.elementFromPoint(pos.x / dpr, pos.y / dpr),
    dpr !== 1 ? document.elementFromPoint(pos.x, pos.y) : null,
  ];
  for (const el of candidates) {
    if (!el) continue;
    const peerEl = el.closest?.("[data-peer-drop-id]");
    if (peerEl) {
      const peerId = peerEl.getAttribute("data-peer-drop-id")?.trim();
      if (peerId) {
        return { isWebShareZone: false, peerDeviceId: peerId };
      }
    }
    if (el.closest?.('[data-webshare-dropzone="true"]')) {
      return { isWebShareZone: true, peerDeviceId: null };
    }
  }
  return { isWebShareZone: false, peerDeviceId: null };
}

function isEditableFocusElement(node: EventTarget | Element | null): boolean {
  if (!node || !(node instanceof HTMLElement)) return false;
  const tag = node.tagName.toLowerCase();
  if (tag === "input" || tag === "textarea" || tag === "select") return true;
  if (node.isContentEditable) return true;
  return Boolean(node.closest?.('[contenteditable="true"]'));
}

// Screens are large trees. Memoized, they render again only when one of their own props
// changes, not on every state change of the shell around them.
const MemoStartScreen = React.memo(StartScreen);
const MemoBrowseScreen = React.memo(BrowseScreen);
const MemoTransferScreen = React.memo(TransferScreen);
const MemoCrossPlatformScreen = React.memo(CrossPlatformScreen);
const MemoUtilitiesScreen = React.memo(UtilitiesScreen);

export function NexSendDesktopApp({
  initialSnapshot,
}: {
  initialSnapshot?: CoreStateSnapshot;
} = {}) {
  const [snapshot, setSnapshot] = useState<CoreStateSnapshot | null>(initialSnapshot ?? null);
  // Action handlers read the snapshot through this ref, so their identity does not change on
  // every progress report and memoized screens are not rendered again for nothing.
  const snapshotRef = useRef(snapshot);
  snapshotRef.current = snapshot;
  const quietSnapshot = useProgressQuietSnapshot(snapshot);
  const [qrSvg, setQrSvg] = useState<string>("");
  const [pairingQrSvg, setPairingQrSvg] = useState<string>("");
  const [quickShareQrSvg, setQuickShareQrSvg] = useState<string>("");
  const [pairingUri, setPairingUri] = useState<string>("");
  const [retryableTransferIds, setRetryableTransferIds] = useState<string[]>([]);
  const [tab, setTab] = useState<TabId>("start");
  // The open entry of each screen's own menu, so coming back to a screen finds it as it was left.
  const [sections, setSections] = useState<Partial<Record<TabId, string>>>({});
  const [deviceMenuAnchor, setDeviceMenuAnchor] = useState<HTMLElement | null>(null);
  const [searchQuery, setSearchQuery] = useState("");
  const [selectedPeerId, setSelectedPeerId] = useState("");
  const [selectedMultiPeerIds, setSelectedMultiPeerIds] = useState<string[]>([]);
  const [downloads, setDownloads] = useState<DesktopFileEntry[]>([]);
  const [selectedCategory, setSelectedCategory] = useState("All");
  const [storageReport, setStorageReport] = useState<DesktopStorageReport | null>(null);
  const [vaultStatus, setVaultStatus] = useState<{ initialized: boolean; unlocked: boolean }>({
    initialized: false,
    unlocked: false,
  });
  const [vaultItems, setVaultItems] = useState<VaultItem[]>([]);
  const [trashItems, setTrashItems] = useState<TrashItem[]>([]);
  const [firewallCommand, setFirewallCommand] = useState("");
  const [firewallBlocked, setFirewallBlocked] = useState(false);
  const [modal, setModal] = useState<ActiveModal>(null);
  const [sasQueue, setSasQueue] = useState<SasPairingPrompt[]>([]);
  const [localSendPinQueue, setLocalSendPinQueue] = useState<LocalSendPinPrompt[]>([]);
  const [incomingQueue, setIncomingQueue] = useState<IncomingTransferPrompt[]>([]);
  const [browserUploadQueue, setBrowserUploadQueue] = useState<BrowserUploadRequest[]>([]);
  const [browserVisitorQueue, setBrowserVisitorQueue] = useState<BrowserVisitorRequest[]>([]);
  const [incomingText, setIncomingText] = useState<IncomingTextModalState | null>(null);
  const [isDragOver, setIsDragOver] = useState(false);
  const [dragTargetKind, setDragTargetKind] = useState<"lan" | "webshare" | "peer">("lan");
  const [systemDarkSeq, setSystemDarkSeq] = useState(0);
  const [reduceMotion, setReduceMotion] = useState<boolean>(() => {
    try {
      return window.localStorage.getItem("nexsend.reduceMotion") === "true";
    } catch {
      return false;
    }
  });
  const [showAdvanced, setShowAdvanced] = useState<boolean>(() => {
    try {
      return window.localStorage.getItem("nexsend.showAdvanced") === "true";
    } catch {
      return false;
    }
  });
  const [nearbyView, setNearbyView] = useState<NearbyView>(() => {
    try {
      return window.localStorage.getItem("nexsend.nearbyView") === "list" ? "list" : "radar";
    } catch {
      return "radar";
    }
  });
  const [toast, setToast] = useState<string | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [filesLoadError, setFilesLoadError] = useState<string | null>(null);
  const [diagnosticReport, setDiagnosticReport] = useState<DiagnosticReport | null>(null);
  const [diagnosticLoading, setDiagnosticLoading] = useState(false);
  const [closeConfirmOpen, setCloseConfirmOpen] = useState(false);
  const toastTimer = useRef<number | null>(null);
  const searchInputRef = useRef<HTMLInputElement | null>(null);
  const shellRef = useRef<HTMLDivElement | null>(null);
  const compactDockRef = useRef<HTMLElement | null>(null);

  const tabRef = useRef<TabId>(tab);
  tabRef.current = tab;
  const selectedPeerIdRef = useRef<string>(selectedPeerId);
  selectedPeerIdRef.current = selectedPeerId;
  const activeModalPresentation = selectActiveDesktopModal({
    closeConfirmOpen,
    sasQueue,
    localSendPinQueue,
    incomingQueue,
    browserVisitorQueue,
    browserUploadQueue,
    incomingText,
    utilityModal: modal,
  });
  const anyModalOpen = activeModalPresentation !== null;
  const anyModalOpenRef = useRef(anyModalOpen);
  anyModalOpenRef.current = anyModalOpen;
  const blockingPromptOpen =
    sasQueue.length > 0 ||
    localSendPinQueue.length > 0 ||
    incomingQueue.length > 0 ||
    browserUploadQueue.length > 0 ||
    browserVisitorQueue.length > 0 ||
    closeConfirmOpen;
  const blockingPromptOpenRef = useRef(blockingPromptOpen);
  blockingPromptOpenRef.current = blockingPromptOpen;

  useEffect(() => {
    const shellEl = shellRef.current as (HTMLDivElement & { inert?: boolean }) | null;
    const dockEl = compactDockRef.current as (HTMLElement & { inert?: boolean }) | null;
    if (shellEl) shellEl.inert = anyModalOpen;
    if (dockEl) dockEl.inert = anyModalOpen;
  }, [anyModalOpen]);

  const nearbyDevices = snapshot?.nearby_devices;
  useEffect(() => {
    if (!nearbyDevices) return;
    const liveIds = new Set(nearbyDevices.map((d) => d.profile.device_id));
    // Keep the same array when nothing was removed: a new one would render the app again.
    setSelectedMultiPeerIds((prev) => (prev.every((id) => liveIds.has(id)) ? prev : prev.filter((id) => liveIds.has(id))));
  }, [nearbyDevices]);

  const openScreen = useCallback((next: TabId, section?: string) => {
    setTab(next);
    if (section !== undefined) setSections((prev) => (prev[next] === section ? prev : { ...prev, [next]: section }));
  }, []);

  /** Opens a screen from the main menu. Transfers opens on what matters most right now. */
  const openFromMenu = useCallback(
    (next: TabId) => {
      const current = snapshotRef.current;
      openScreen(
        next,
        next !== "transfer" || !current
          ? undefined
          : current.active_transfers.length > 0
          ? "active"
          : current.staged_send_items.length > 0
          ? "queue"
          : "all",
      );
    },
    [openScreen],
  );

  const notify = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimer.current) window.clearTimeout(toastTimer.current);
    toastTimer.current = window.setTimeout(() => setToast(null), 4200);
  }, []);

  const refreshFilesAndStorage = useCallback(async () => {
    if (!isTauriRuntime()) return;
    try {
      const [files, report, trash, vs] = await Promise.all([
        desktopApi.listDownloads(),
        desktopApi.getStorageReport(),
        desktopApi.trashList(),
        desktopApi.vaultStatus(),
      ]);
      setDownloads(files);
      setStorageReport(report);
      setTrashItems(trash);
      setVaultStatus(vs);
      setFilesLoadError(null);
      if (vs.unlocked) {
        const vItems = await desktopApi.vaultList();
        setVaultItems(vItems);
      }
    } catch (err) {
      setFilesLoadError(err instanceof Error ? err.message : "Could not refresh local Downloads folder.");
    }
  }, []);

  const applySnapshotWithQr = useCallback((res: SnapshotWithQr) => {
    setSnapshot(res.snapshot);
    setQrSvg(res.qr_svg);
    setPairingQrSvg(res.pairing_qr_svg ?? "");
    setQuickShareQrSvg(res.quickshare_qr_svg ?? "");
    setPairingUri(res.pairing_uri);
    setRetryableTransferIds(res.retryable_transfer_ids ?? []);

    const pendingUploads = (res.snapshot.browser_share.pending_uploads ?? []).filter(
      (u) => u.approved === null,
    );
    setBrowserUploadQueue(pendingUploads);

    const pendingVisitors = (res.snapshot.browser_share.pending_visitors ?? []).filter(
      (v) => v.approved === null,
    );
    setBrowserVisitorQueue(pendingVisitors);

    setLocalSendPinQueue(res.snapshot.pending_localsend_pin_prompts ?? []);
  }, []);

  const refreshSnapshot = useCallback(async () => {
    try {
      const res = await desktopApi.getSnapshot();
      applySnapshotWithQr(res);
      setLoadError(null);
    } catch (err) {
      setLoadError(err instanceof Error ? err.message : String(err));
    }
  }, [applySnapshotWithQr]);

  useEffect(() => {
    void refreshSnapshot();
    void refreshFilesAndStorage();
    if (isTauriRuntime()) {
      desktopApi.getFirewallCommand().then(setFirewallCommand).catch(() => {});
      desktopApi
        .consumeLaunchRoute()
        .then((route) => {
          if (route === "transfer") openScreen("transfer", "queue");
        })
        .catch(() => {});
    }

    const media = window.matchMedia?.("(prefers-color-scheme: dark)");
    const onSchemeChange = () => setSystemDarkSeq((s) => s + 1);
    media?.addEventListener?.("change", onSchemeChange);

    let unlistenEvents: (() => void) | null = null;
    let unlistenDrag: (() => void) | null = null;
    let unlistenLaunchSend: (() => void) | null = null;
    let unlistenCloseReq: (() => void) | null = null;
    let unlistenResync: (() => void) | null = null;

    subscribeLaunchSend((paths) => {
      if (paths.length > 0) {
        openScreen("transfer", "queue");
        notify(`${countOf(paths.length, "file")} ready to send`);
        void refreshSnapshot();
      }
    })
      .then((fn) => {
        unlistenLaunchSend = fn;
      })
      .catch(() => {});

    subscribeCloseRequested(() => {
      setCloseConfirmOpen(true);
    })
      .then((fn) => {
        unlistenCloseReq = fn;
      })
      .catch(() => {});

    subscribeResync(() => {
      void refreshSnapshot();
      void refreshFilesAndStorage();
    })
      .then((fn) => {
        unlistenResync = fn;
      })
      .catch(() => {});

    subscribeCoreEvents((ev: CoreEvent) => {
      if (ev.event === "sas_pairing_verification_required") {
        setSasQueue((prev) => [
          ...prev.filter((p) => p.peer_profile.device_id !== ev.peer_profile.device_id),
          { peer_profile: ev.peer_profile, sas: ev.sas },
        ]);
        return;
      }
      if (ev.event === "localsend_pin_required") {
        setLocalSendPinQueue((prev) => [
          ...prev.filter((p) => p.transfer_id !== ev.transfer_id),
          {
            transfer_id: ev.transfer_id,
            peer_device_id: ev.peer_device_id,
            peer_display_name: ev.peer_display_name,
            invalid_attempt: ev.invalid_attempt,
          },
        ]);
        return;
      }
      if (ev.event === "incoming_transfer_request") {
        setIncomingQueue((prev) => [
          ...prev.filter((p) => p.transfer_id !== ev.transfer_id),
          {
            transfer_id: ev.transfer_id,
            sender: ev.sender,
            items: ev.items,
            total_bytes: ev.total_bytes,
            text_preview: ev.text_preview,
            sas: ev.sas,
          },
        ]);
        return;
      }
      if (ev.event === "browser_upload_approval_requested") {
        setBrowserUploadQueue((prev) => [
          ...prev.filter((r) => r.request_id !== ev.request.request_id),
          ev.request,
        ]);
        return;
      }
      if (ev.event === "browser_visitor_approval_requested") {
        setBrowserVisitorQueue((prev) => [
          ...prev.filter((r) => r.request_id !== ev.request.request_id),
          ev.request,
        ]);
        return;
      }
      if (ev.event === "transfer_progress_updated") {
        setSnapshot((prev) => {
          if (!prev) return prev;
          const idx = prev.active_transfers.findIndex(
            (t) => t.transfer_id === ev.progress.transfer_id,
          );
          const nextTransfers =
            idx >= 0
              ? prev.active_transfers.map((t, i) => (i === idx ? ev.progress : t))
              : [...prev.active_transfers, ev.progress];
          return { ...prev, active_transfers: nextTransfers };
        });
        return;
      }
      if (ev.event === "browser_transfer_progress") {
        // Arrives several times per second and changes nothing in the snapshot.
        return;
      }
      if (ev.event === "visibility_timer_tick") {
        setSnapshot((prev) =>
          prev ? { ...prev, visibility_timer_remaining_secs: ev.remaining_seconds } : prev,
        );
        return;
      }
      if (ev.event === "error_banner") {
        notify(ev.user_message);
        return;
      }
      if (ev.event === "clipboard_synced") {
        if (isTauriRuntime()) {
          void desktopApi.writeClipboardText(ev.text_content).catch(() => {});
        } else {
          void navigator.clipboard?.writeText(ev.text_content).catch(() => {});
        }
        notify(`Clipboard synced from ${ev.sender_name}`);
        return;
      }
      if (ev.event === "incoming_text_received") {
        setIncomingText({
          senderName: ev.sender_name,
          textContent: ev.text_content,
          savedPath: ev.saved_path,
        });
        void refreshSnapshot();
        void refreshFilesAndStorage();
        return;
      }
      if (ev.event === "transfer_completed") {
        setIncomingQueue((prev) => prev.filter((p) => p.transfer_id !== ev.transfer_id));
        setLocalSendPinQueue((prev) => prev.filter((p) => p.transfer_id !== ev.transfer_id));
        notify(`Transfer complete (${ev.history_entry.file_names.join(", ") || "done"})`);
        void refreshSnapshot();
        void refreshFilesAndStorage();
        return;
      }
      if (ev.event === "transfer_failed") {
        setIncomingQueue((prev) => prev.filter((p) => p.transfer_id !== ev.transfer_id));
        setLocalSendPinQueue((prev) => prev.filter((p) => p.transfer_id !== ev.transfer_id));
        notify(`Transfer stopped: ${ev.user_message}`);
        void refreshSnapshot();
        return;
      }
      if (ev.event === "pairdrop_status_updated") {
        setSnapshot((prev) => (prev ? { ...prev, pairdrop_status: ev.status } : prev));
        return;
      }
      if (ev.event === "relay_status_changed") {
        setSnapshot((prev) => (prev ? { ...prev, relay_status: ev.status } : prev));
        return;
      }
      void refreshSnapshot();
    })
      .then((fn) => {
        unlistenEvents = fn;
      })
      .catch(() => {});

    if (isTauriRuntime()) {
      import("@tauri-apps/api/webview")
        .then(async ({ getCurrentWebview }) => {
          unlistenDrag = await getCurrentWebview().onDragDropEvent((event) => {
            const payload = event.payload;
            if (blockingPromptOpenRef.current) {
              setIsDragOver(false);
              setDragTargetKind("lan");
              return;
            }
            if (payload.type === "enter" || payload.type === "over") {
              setIsDragOver(true);
              const hit = inspectDropTargetAt(payload.position);
              setDragTargetKind(
                hit.peerDeviceId ? "peer" : hit.isWebShareZone ? "webshare" : "lan",
              );
            } else if (payload.type === "leave") {
              setIsDragOver(false);
              setDragTargetKind("lan");
            } else if (payload.type === "drop") {
              setIsDragOver(false);
              setDragTargetKind("lan");
              if (payload.paths.length > 0) {
                const droppedPaths = payload.paths;
                const hit = inspectDropTargetAt(payload.position);
                if (hit.peerDeviceId) {
                  const targetPeerId = hit.peerDeviceId;
                  desktopApi
                    .stagePaths(droppedPaths, false)
                    .then(async (res) => {
                      applySnapshotWithQr(res);
                      const sent = await desktopApi.sendToPeer(targetPeerId, droppedPaths);
                      openScreen("transfer", "active");
                      notify(`Sending ${countOf(droppedPaths.length, "file")} to ${sent.peer_name}`);
                      void refreshSnapshot();
                    })
                    .catch((e) => notify(e instanceof Error ? e.message : String(e)));
                } else {
                  const shareToWeb = hit.isWebShareZone;
                  desktopApi
                    .stagePaths(droppedPaths, shareToWeb)
                    .then((res) => {
                      applySnapshotWithQr(res);
                      if (shareToWeb) {
                        notify(`${countOf(droppedPaths.length, "file")} added to the web link`);
                      } else {
                        // On Home the files wait beside the devices, one click from being sent.
                        if (tabRef.current !== "start") openScreen("transfer", "queue");
                        notify(`${countOf(droppedPaths.length, "file")} ready to send`);
                      }
                    })
                    .catch((e) => notify(e instanceof Error ? e.message : String(e)));
                }
              }
            }
          });
        })
        .catch(() => {});
    }

    return () => {
      media?.removeEventListener?.("change", onSchemeChange);
      unlistenEvents?.();
      unlistenDrag?.();
      unlistenLaunchSend?.();
      unlistenCloseReq?.();
      unlistenResync?.();
    };
  }, [applySnapshotWithQr, notify, refreshFilesAndStorage, refreshSnapshot]);

  const dispatchCommand = useCallback(
    async (cmd: CoreCommand): Promise<boolean> => {
      try {
        const res = await desktopApi.dispatch(cmd);
        applySnapshotWithQr(res);
        if (cmd.command === "connect_by_manual_code" || cmd.command === "add_manual_peer") {
          const newest = res.snapshot.nearby_devices.find(
            (d) =>
              d.discovery_methods?.includes("ManualCodeOrQr") ||
              d.discovery_methods?.includes("ManualEndpoint"),
          );
          notify(
            newest
              ? `Paired with ${newest.profile.display_name}`
              : "Device added to your nearby devices",
          );
        }
        return true;
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
        return false;
      }
    },
    [applySnapshotWithQr, notify],
  );

  const stagePaths = useCallback(
    async (paths: string[], shareToWeb = false) => {
      if (paths.length === 0) return;
      try {
        const res = await desktopApi.stagePaths(paths, shareToWeb);
        applySnapshotWithQr(res);
        notify(
          shareToWeb
            ? `${countOf(paths.length, "file")} added to the web link`
            : `${countOf(paths.length, "file")} ready to send`,
        );
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const pickAndStage = useCallback(
    async (folder: boolean, navigateToTransfer = true, shareToWeb = false) => {
      try {
        const paths = await desktopApi.pickPaths(folder);
        if (paths.length === 0) {
          return false;
        }
        await stagePaths(paths, shareToWeb);
        if (navigateToTransfer) {
          openScreen("transfer", "queue");
        }
        return true;
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
        return false;
      }
    },
    [notify, openScreen, stagePaths],
  );

  const shareStagedToWeb = useCallback(async () => {
    try {
      const res = await desktopApi.shareStagedToWeb();
      applySnapshotWithQr(res);
      notify(`${countOf(res.snapshot.browser_share.shared_items.length, "file")} on the web link`);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [applySnapshotWithQr, notify]);

  const toggleMultiPeerId = useCallback((deviceId: string) => {
    setSelectedMultiPeerIds((prev) =>
      prev.includes(deviceId) ? prev.filter((id) => id !== deviceId) : [...prev, deviceId],
    );
  }, []);

  const sendStagedToPeer = useCallback(
    async (deviceId: string) => {
      const snapshot = snapshotRef.current;
      if (!snapshot) return;
      try {
        let itemRefs = snapshot.staged_send_items.map((i) => i.file_id);
        if (itemRefs.length === 0) {
          const picked = await desktopApi.pickPaths(false);
          if (picked.length === 0) return;
          const staged = await desktopApi.stagePaths(picked, false);
          applySnapshotWithQr(staged);
          itemRefs = staged.snapshot.staged_send_items.map((i) => i.file_id);
        }
        const res = await desktopApi.sendToPeer(deviceId, itemRefs);
        notify(`Sending ${countOf(itemRefs.length, "file")} to ${res.peer_name}`);
        openScreen("transfer", "active");
        void refreshSnapshot();
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify, refreshSnapshot],
  );

  const sendStagedToMultiplePeers = useCallback(
    async (deviceIds: string[]) => {
      const snapshot = snapshotRef.current;
      if (!snapshot || deviceIds.length === 0) return;
      try {
        let itemRefs = snapshot.staged_send_items.map((i) => i.file_id);
        if (itemRefs.length === 0) {
          const picked = await desktopApi.pickPaths(false);
          if (picked.length === 0) return;
          const staged = await desktopApi.stagePaths(picked, false);
          applySnapshotWithQr(staged);
          itemRefs = staged.snapshot.staged_send_items.map((i) => i.file_id);
        }
        const results = await Promise.allSettled(
          deviceIds.map((id) => desktopApi.sendToPeer(id, itemRefs)),
        );
        const okCount = results.filter((r) => r.status === "fulfilled").length;
        if (okCount > 0) {
          notify(`Sending ${countOf(itemRefs.length, "file")} to ${countOf(okCount, "device")}`);
          openScreen("transfer", "active");
          void refreshSnapshot();
        } else {
          const firstRejected = results.find((r) => r.status === "rejected") as
            | PromiseRejectedResult
            | undefined;
          notify(firstRejected ? String(firstRejected.reason) : "Could not send to selected devices.");
        }
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify, refreshSnapshot],
  );

  const handleRetryTransfer = useCallback(
    async (transferId: string) => {
      try {
        const res = await desktopApi.retryTransfer(transferId);
        notify(`Trying again to send to ${res.peer_name}`);
        openScreen("transfer", "active");
        void refreshSnapshot();
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify, refreshSnapshot],
  );

  const handleShareStagedToRoom = useCallback(async () => {
    const snapshot = snapshotRef.current;
    if (!snapshot?.active_room) return;
    const myId = snapshot.local_profile.device_id;
    const roomMemberIds = Object.keys(snapshot.active_room.members).filter((id) => id !== myId);
    const reachableSet = new Set(snapshot.nearby_devices.map((d) => d.profile.device_id));
    const targetIds = roomMemberIds.filter((id) => reachableSet.has(id));

    if (targetIds.length === 0) {
      notify(
        `Nobody else is in room ${snapshot.active_room.room_code} yet. Ask them to enter the same code on this network.`,
      );
      return;
    }
    await sendStagedToMultiplePeers(targetIds);
  }, [notify, sendStagedToMultiplePeers]);

  const copyText = useCallback(
    (value: string, label: string) => {
      navigator.clipboard
        ?.writeText(value)
        .then(() => notify(`${label} copied`))
        .catch(() => notify("The clipboard is not available"));
    },
    [notify],
  );

  const handleSasResponse = useCallback(
    async (deviceId: string, confirmed: boolean, trustDevice: boolean) => {
      const ok = await dispatchCommand({
        command: "respond_to_sas_verification",
        device_id: deviceId,
        confirmed,
        trust_device: trustDevice,
      });
      // Always retire the prompt. When the core rejects the answer the verification has already
      // timed out or been answered, so keeping the modal open would block the whole window with
      // a prompt that can never succeed (the failure itself is surfaced by dispatchCommand).
      void ok;
      setSasQueue((prev) => prev.filter((item) => item.peer_profile.device_id !== deviceId));
    },
    [dispatchCommand],
  );

  const handleLocalSendPinResponse = useCallback(
    async (transferId: string, pin: string | null) => {
      const ok = await dispatchCommand({
        command: "respond_to_localsend_pin",
        transfer_id: transferId,
        pin,
      });
      // A cancel always closes the prompt: if the core no longer knows the transfer there is
      // nothing left to answer, and the modal must not trap the user.
      if (ok || pin === null) {
        setLocalSendPinQueue((prev) => prev.filter((item) => item.transfer_id !== transferId));
      }
    },
    [dispatchCommand],
  );

  const handleConsentCommand = useCallback(
    async (transferId: string, cmd: CoreCommand) => {
      const ok = await dispatchCommand(cmd);
      if (ok) {
        setIncomingQueue((prev) => prev.filter((item) => item.transfer_id !== transferId));
      }
    },
    [dispatchCommand],
  );

  const handleBrowserUploadResponse = useCallback(
    async (requestId: string, approve: boolean, trustSession: boolean) => {
      const ok = await dispatchCommand({
        command: "respond_to_browser_upload",
        request_id: requestId,
        approve,
        trust_session: trustSession,
      });
      if (ok) {
        setBrowserUploadQueue((prev) => prev.filter((r) => r.request_id !== requestId));
      }
    },
    [dispatchCommand],
  );

  const handleBrowserVisitorResponse = useCallback(
    async (requestId: string, approve: boolean, trustSession: boolean) => {
      const ok = await dispatchCommand({
        command: "respond_to_browser_visitor_access",
        request_id: requestId,
        approve,
        trust_session: trustSession,
      });
      if (ok) {
        setBrowserVisitorQueue((prev) => prev.filter((r) => r.request_id !== requestId));
      }
    },
    [dispatchCommand],
  );

  const handleScanNetwork = useCallback(async () => {
    try {
      await desktopApi.scanNetwork();
      notify("Looking for devices on this network");
      void refreshSnapshot();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [notify, refreshSnapshot]);

  const handleOpenDownloads = useCallback(async () => {
    try {
      await desktopApi.openDownloadsFolder();
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [notify]);

  const handleOpenFile = useCallback(
    async (path: string) => {
      try {
        await desktopApi.openFile(path);
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify],
  );

  const handleRevealInFolder = useCallback(
    async (path: string) => {
      try {
        await desktopApi.revealInFolder(path);
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify],
  );

  const handlePickDownloadFolder = useCallback(async () => {
    try {
      const updated = await desktopApi.pickDownloadFolder();
      if (updated) {
        applySnapshotWithQr(updated);
        void refreshFilesAndStorage();
        notify(`Download folder set to ${updated.snapshot.settings.save_rules.default_download_dir}`);
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [applySnapshotWithQr, notify, refreshFilesAndStorage]);

  const handleUpdateSaveRules = useCallback(
    async (rules: SaveLocationRules) => {
      try {
        const updated = await desktopApi.updateSaveRules(rules);
        applySnapshotWithQr(updated);
        notify("Saved");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleRunDiagnostics = useCallback(async () => {
    setDiagnosticLoading(true);
    try {
      const rep = await desktopApi.runDiagnostics();
      setDiagnosticReport(rep);
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    } finally {
      setDiagnosticLoading(false);
    }
  }, [notify]);

  // Checked a little after the start, because Windows may be asking its own question then, and again
  // on every new network and when the window gets the focus while the notice shows.
  const localAddresses = (snapshot?.local_ips ?? []).join();
  useEffect(() => {
    if (!isTauriRuntime()) return;
    let current = true;
    const check = () => {
      desktopApi
        .isFirewallBlocking()
        .then((blocked) => {
          if (current) setFirewallBlocked(blocked);
        })
        .catch(() => {});
    };
    const timer = window.setTimeout(check, 8000);
    if (firewallBlocked) window.addEventListener("focus", check);
    return () => {
      current = false;
      window.clearTimeout(timer);
      window.removeEventListener("focus", check);
    };
  }, [localAddresses, firewallBlocked]);

  const handleAllowInFirewall = useCallback(async () => {
    try {
      await desktopApi.allowInFirewall();
      setFirewallBlocked(false);
      notify("Other devices can reach this computer now");
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [notify]);

  const openDiagnostics = useCallback(() => {
    setModal({ type: "diagnostics" });
    void handleRunDiagnostics();
  }, [handleRunDiagnostics]);

  const handleVaultLockPath = useCallback(
    async (path: string) => {
      try {
        const items = await desktopApi.vaultLockFile(path);
        setVaultItems(items);
        void refreshFilesAndStorage();
        notify("Encrypted and moved to Safe Vault");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
        setModal({ type: "vault" });
      }
    },
    [notify, refreshFilesAndStorage],
  );

  const handleTrashMovePath = useCallback(
    async (path: string) => {
      try {
        const items = await desktopApi.trashMoveFile(path);
        setTrashItems(items);
        void refreshFilesAndStorage();
        notify("Moved to Trash");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify, refreshFilesAndStorage],
  );

  const handleCleanTempFiles = useCallback(async () => {
    try {
      const cleaned = await desktopApi.cleanTempFiles();
      void refreshFilesAndStorage();
      if (cleaned.removed_files === 0) {
        notify("No unfinished files found.");
      } else {
        notify(
          `Removed ${countOf(cleaned.removed_files, "unfinished file")} (${formatBytes(cleaned.reclaimed_bytes)})`,
        );
      }
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [notify, refreshFilesAndStorage]);

  const handleUpdateBandwidthLimits = useCallback(
    async (maxUploadBytesPerSec: number, maxDownloadBytesPerSec: number) => {
      try {
        const updated = await desktopApi.updateBandwidthLimits(
          maxUploadBytesPerSec,
          maxDownloadBytesPerSec,
        );
        applySnapshotWithQr(updated);
        notify("Speed limits saved");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleUpdateDesktopOptions = useCallback(
    async (options: DesktopOptions) => {
      try {
        applySnapshotWithQr(await desktopApi.updateDesktopOptions(options));
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleQueueForOfflinePeer = useCallback(
    async (deviceId: string) => {
      const snapshot = snapshotRef.current;
      if (!snapshot) return;
      try {
        if (snapshot.staged_send_items.length === 0) {
          const picked = await desktopApi.pickPaths(false);
          if (picked.length === 0) return;
          const staged = await desktopApi.stagePaths(picked, false);
          applySnapshotWithQr(staged);
        }
        const updated = await desktopApi.queueForOfflinePeer(deviceId);
        applySnapshotWithQr(updated);
        notify("The files go out when that device is back");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleSyncFolderDelta = useCallback(
    async (deviceId: string) => {
      try {
        const picked = await desktopApi.pickPaths(true);
        if (picked.length === 0) return;
        const chosenFolder = picked[0];
        const ok = await dispatchCommand({
          command: "sync_folder_delta",
          target_device_id: deviceId,
          folder_path: chosenFolder,
        });
        if (ok) {
          openScreen("transfer", "active");
          notify(`Syncing ${chosenFolder}`);
        }
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [dispatchCommand, notify],
  );

  const handlePushClipboardNow = useCallback(async () => {
    try {
      const updated = await desktopApi.pushClipboardNow();
      applySnapshotWithQr(updated);
      notify("Clipboard sent to your devices");
    } catch (err) {
      notify(err instanceof Error ? err.message : String(err));
    }
  }, [applySnapshotWithQr, notify]);

  const handleUpdateRelayConfig = useCallback(
    async (enableInternetRelayOptIn: boolean, relayServerUrl: string) => {
      try {
        const updated = await desktopApi.updateRelayConfig(
          enableInternetRelayOptIn,
          relayServerUrl,
        );
        applySnapshotWithQr(updated);
        notify("Relay settings saved");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleSetLocalSendCompat = useCallback(
    async (enabled: boolean) => {
      try {
        const updated = await desktopApi.setLocalSendCompat(enabled);
        applySnapshotWithQr(updated);
        notify(
          enabled
            ? "LocalSend v2 compatibility (:53317) enabled"
            : "LocalSend v2 compatibility disabled",
        );
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const closeDeviceMenu = useCallback(() => setDeviceMenuAnchor(null), []);

  void systemDarkSeq;
  const theme = resolveDesktopTheme(
    snapshot?.settings.theme ?? "System",
    snapshot?.settings.ui_skin,
    snapshot?.settings.ui_accent,
  );

  useEffect(() => {
    document.body.style.background = theme.bgPage;
    document.body.style.color = theme.textPrimary;
    document.documentElement.style.colorScheme = theme.isDark ? "dark" : "light";
  }, [theme.bgPage, theme.textPrimary, theme.isDark]);

  // Kept for the next launch, so the window paints in the chosen colors before the app loads.
  const themePref = snapshot?.settings.theme;
  const themeSkin = snapshot ? normalizeUiSkin(snapshot.settings.ui_skin) : undefined;
  useEffect(() => {
    if (!themePref) return;
    try {
      window.localStorage.setItem("nexsend.themePref", themePref);
      if (themeSkin) window.localStorage.setItem("nexsend.themeSkin", themeSkin);
    } catch {
      // Ignore storage errors
    }
  }, [themePref, themeSkin]);

  const timerActive = (snapshot?.visibility_timer_remaining_secs ?? 0) > 0;
  useEffect(() => {
    if (!timerActive) return;
    const id = window.setInterval(() => {
      setSnapshot((prev) => {
        if (!prev || prev.visibility_timer_remaining_secs === null) return prev;
        if (prev.visibility_timer_remaining_secs <= 1) {
          void refreshSnapshot();
          return { ...prev, visibility_timer_remaining_secs: 0 };
        }
        return {
          ...prev,
          visibility_timer_remaining_secs: prev.visibility_timer_remaining_secs - 1,
        };
      });
    }, 1000);
    return () => window.clearInterval(id);
  }, [timerActive, refreshSnapshot]);

  useEffect(() => {
    try {
      window.localStorage.setItem("nexsend.reduceMotion", String(reduceMotion));
    } catch {
      // Ignore storage failures in restricted contexts
    }
  }, [reduceMotion]);

  useEffect(() => {
    try {
      window.localStorage.setItem("nexsend.showAdvanced", String(showAdvanced));
    } catch {
      // Storage can be unavailable; the preference then lasts for this window only.
    }
  }, [showAdvanced]);

  useEffect(() => {
    try {
      window.localStorage.setItem("nexsend.nearbyView", nearbyView);
    } catch {
      // As above: without storage the choice lasts for this window only.
    }
  }, [nearbyView]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (anyModalOpenRef.current) return;
      if (!(e.ctrlKey || e.metaKey)) return;
      const key = e.key.toLowerCase();
      if (key === "1") {
        e.preventDefault();
        openFromMenu("start");
      } else if (key === "2") {
        e.preventDefault();
        openFromMenu("browse");
      } else if (key === "3") {
        e.preventDefault();
        openFromMenu("transfer");
      } else if (key === "4") {
        e.preventDefault();
        openFromMenu("connect");
      } else if (key === "5") {
        e.preventDefault();
        openFromMenu("utilities");
      } else if (key === "k") {
        e.preventDefault();
        searchInputRef.current?.focus();
        searchInputRef.current?.select();
      } else if (key === "o") {
        e.preventDefault();
        void pickAndStage(false);
      } else if (key === "r" && !e.shiftKey) {
        e.preventDefault();
        void handleScanNetwork();
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [handleScanNetwork, openFromMenu, pickAndStage]);

  useEffect(() => {
    const onPaste = (e: ClipboardEvent) => {
      if (!isTauriRuntime() || anyModalOpenRef.current) return;
      if (isEditableFocusElement(e.target) || isEditableFocusElement(document.activeElement)) {
        return;
      }
      e.preventDefault();
      void desktopApi
        .pasteClipboard()
        .then((res) => {
          if (res.kind === "files") {
            if (res.snapshot) applySnapshotWithQr(res.snapshot);
            openScreen("transfer", "queue");
            notify(`${countOf(res.paths.length, "file")} ready to send`);
          } else if (res.kind === "image") {
            if (res.snapshot) applySnapshotWithQr(res.snapshot);
            openScreen("transfer", "queue");
            notify("Picture from the clipboard ready to send");
          } else if (res.kind === "text" && res.text) {
            setModal({
              type: "send_text",
              preselectedDeviceId: selectedPeerIdRef.current || undefined,
              initialText: res.text,
            });
            notify("Choose who gets the text");
          } else {
            notify("The clipboard has no files, picture or text");
          }
        })
        .catch((err) => {
          notify(err instanceof Error ? err.message : String(err));
        });
    };
    window.addEventListener("paste", onPaste);
    return () => window.removeEventListener("paste", onPaste);
  }, [applySnapshotWithQr, notify]);

  const rootVars = {
    "--ns-border": theme.borderSubtle,
    "--ns-shadow": theme.shadowCard,
    "--ns-rim": theme.glassRim,
    "--ns-select-bg": theme.bgCard,
    "--ns-select-fg": theme.textPrimary,
    "--ns-card": theme.bgCard,
    "--ns-card-alt": theme.bgCardAlt,
    "--ns-accent-text": theme.accentText,
    "--ns-text": theme.textPrimary,
    "--ns-muted": theme.textMuted,
    "--ns-hover": theme.bgHover,
    "--ns-pill": theme.bgPill,
    "--ns-border-strong": theme.outline,
    "--ns-outline": theme.outline,
    "--ns-page": theme.bgPage,
    "--ns-fill": theme.bgPill,
    "--ns-track": theme.track,
    "--ns-accent": theme.accentSolid,
    "--ns-on-accent": theme.onAccent,
    "--ns-focus": theme.accentSolid,
    "--ns-focus-ring": theme.brandBlueSoft,
    "--ns-nav-active": theme.bgPill,
    "--ns-nav-active-fg": theme.textPrimary,
    "--ns-shadow-overlay": theme.shadowOverlay,
    "--ns-shadow-lift": theme.shadowCard,
    "--ns-scroll": theme.isDark ? "rgba(246, 244, 238, 0.22)" : "rgba(20, 20, 18, 0.22)",
    "--ns-scroll-hover": theme.isDark ? "rgba(246, 244, 238, 0.38)" : "rgba(20, 20, 18, 0.38)",
    // The faint accent wash in the top corner of the window, and the radar's sweep.
    "--ns-wall": theme.isDark
      ? `radial-gradient(80% 30% at 85% 0%, ${withAlpha(theme.accentSolid, 0.15)}, transparent 70%)`
      : `radial-gradient(70% 30% at 88% 0%, ${withAlpha(theme.accentSolid, 0.09)}, transparent 70%)`,
    "--ns-sweep": withAlpha(theme.accentSolid, theme.isDark ? 0.24 : 0.22),
  } as React.CSSProperties;

  if (!snapshot) {
    return (
      <div
        className="ns-app-root"
        data-reduce-motion={reduceMotion ? "true" : "false"}
        data-dark={theme.isDark ? "true" : "false"}
        data-amoled={theme.isAmoled ? "true" : "false"}
        style={{
          ...rootVars,
          background: theme.bgPage,
          color: theme.textPrimary,
          display: "grid",
          placeItems: "center",
          padding: 24,
        }}
      >
        <div
          className="ns-glass-card ns-view-enter"
          style={{
            position: "relative",
            zIndex: 1,
            background: theme.bgCard,
            padding: "36px 40px",
            maxWidth: 420,
            textAlign: "center",
            display: "grid",
            justifyItems: "center",
            gap: 14,
          }}
        >
          <NexSendLogoMark size={68} />
          <h1 style={{ margin: 0, fontSize: 34, fontWeight: 400, letterSpacing: "-0.045em", lineHeight: 1 }}>NexSend</h1>
          <div style={{ fontSize: 13.5, color: theme.textMuted, lineHeight: 1.5 }}>
            {loadError ?? "Starting…"}
          </div>
          {loadError && (
            <button
              className="ns-pressable"
              onClick={() => void refreshSnapshot()}
              style={{
                border: "none",
                borderRadius: UI.radiusButton,
                minHeight: 44,
                padding: "0 22px",
                background: theme.accentSolid,
                color: theme.onAccent,
                fontWeight: 400,
                fontSize: 14,
                cursor: "pointer",
              }}
            >
              Try again
            </button>
          )}
        </div>
      </div>
    );
  }

  // Labels are written here, not read from the core's string catalog: the app is English only,
  // and the catalog words these differently ("Nearby Devices", "Browser Share", "Send").
  const navItems: { id: TabId; label: string; badge?: number }[] = [
    { id: "start", label: "Home", badge: snapshot.nearby_devices.length || undefined },
    { id: "browse", label: "Files" },
    {
      id: "transfer",
      label: "Transfers",
      badge:
        snapshot.active_transfers.length > 0
          ? snapshot.active_transfers.length
          : snapshot.staged_send_items.length || undefined,
    },
    { id: "connect", label: "Connect" },
    { id: "utilities", label: "Settings" },
  ];

  const renderNavIcon = (id: TabId, active: boolean) => {
    const color = active ? theme.textPrimary : theme.textMuted;
    const size = 19;
    switch (id) {
      case "start":
        return <LucideHouse size={size} color={color} />;
      case "browse":
        return <LucideFolder size={size} color={color} />;
      case "transfer":
        return <LucideArrowLeftRight size={size} color={color} />;
      case "connect":
        return <LucideTabletSmartphone size={size} color={color} />;
      case "utilities":
        return <LucideSettings size={size} color={color} />;
    }
  };

  const activeNavTitle = navItems.find((n) => n.id === tab)?.label ?? "NexSend";

  // Tool row buttons: bordered pills on the card color, like every other secondary action.
  const topbarButtonStyle: React.CSSProperties = {
    border: `1px solid ${theme.borderSubtle}`,
    borderRadius: UI.radiusButton,
    height: 40,
    background: theme.bgCard,
    color: theme.textPrimary,
    boxShadow: theme.shadowCard,
    padding: "0 16px",
    fontSize: 13.5,
    fontWeight: 400,
    cursor: "pointer",
    display: "inline-flex",
    alignItems: "center",
    gap: 8,
    whiteSpace: "nowrap",
  };

  const sharedScreenProps = {
    theme,
    snapshot: quietSnapshot ?? snapshot,
    qrSvg,
    pairingQrSvg,
    sections,
    retryableTransferIds,
    searchQuery,
    setSearchQuery,
    selectedPeerId,
    setSelectedPeerId,
    selectedMultiPeerIds,
    onToggleMultiPeerId: toggleMultiPeerId,
    onSendStagedToMultiplePeers: sendStagedToMultiplePeers,
    downloads,
    selectedCategory,
    setSelectedCategory,
    storageReport,
    filesLoadError,
    onDispatch: dispatchCommand,
    onOpenModal: setModal,
    onNavigateTab: openScreen,
    onPickAndStage: pickAndStage,
    onStagePaths: stagePaths,
    onShareStagedToWeb: shareStagedToWeb,
    onSendStagedToPeer: sendStagedToPeer,
    onRetryTransfer: handleRetryTransfer,
    onShareStagedToRoom: handleShareStagedToRoom,
    onScanNetwork: handleScanNetwork,
    onCopy: copyText,
    onOpenDownloads: handleOpenDownloads,
    onOpenFile: handleOpenFile,
    onRevealInFolder: handleRevealInFolder,
    onPickDownloadFolder: handlePickDownloadFolder,
    onUpdateSaveRules: handleUpdateSaveRules,
    onUpdateBandwidthLimits: handleUpdateBandwidthLimits,
    onCleanTempFiles: handleCleanTempFiles,
    onRunDiagnostics: openDiagnostics,
    firewallBlocked,
    onAllowInFirewall: handleAllowInFirewall,
    onVaultLockPath: handleVaultLockPath,
    onTrashMovePath: handleTrashMovePath,
    onQueueForOfflinePeer: handleQueueForOfflinePeer,
    onSyncFolderDelta: handleSyncFolderDelta,
    onPushClipboardNow: handlePushClipboardNow,
    onUpdateRelayConfig: handleUpdateRelayConfig,
    onSetLocalSendCompat: handleSetLocalSendCompat,
    onUpdateDesktopOptions: handleUpdateDesktopOptions,
    onNotify: notify,
    showAdvanced,
    onSetShowAdvanced: setShowAdvanced,
    reduceMotion,
    onSetReduceMotion: setReduceMotion,
    nearbyView,
    onSetNearbyView: setNearbyView,
  };

  return (
    <div
      dir="ltr"
      data-reduce-motion={reduceMotion ? "true" : "false"}
      data-dark={theme.isDark ? "true" : "false"}
      data-amoled={theme.isAmoled ? "true" : "false"}
      className="ns-app-root"
      style={{
        ...rootVars,
        background: theme.bgPage,
        color: theme.textPrimary,
      }}
    >
      <div
        ref={shellRef}
        dir="ltr"
        className="ns-shell"
        aria-hidden={anyModalOpen ? "true" : undefined}
      >
        {/* The main menu. It has the full height of the window and never moves with a page. */}
        <aside
          className="ns-sidebar"
          aria-label="Primary navigation"
          style={{ background: theme.bgChrome }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: 10, padding: "2px 6px 0" }}>
            <NexSendLogoMark size={30} />
            <div style={{ fontSize: 17, fontWeight: 500, letterSpacing: "-0.025em" }}>NexSend</div>
          </div>

          <button
            className="ns-pressable"
            onClick={() => void pickAndStage(false)}
            title={`Choose files to send (${MOD_SHORTCUT_PREFIX}O)`}
            style={{
              border: 0,
              borderRadius: UI.radiusButton,
              minHeight: 50,
              padding: "0 20px 0 16px",
              background: theme.accentSolid,
              color: theme.onAccent,
              fontWeight: 400,
              fontSize: 14.5,
              cursor: "pointer",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
              gap: 10,
            }}
          >
            <LucidePlus size={19} color={theme.onAccent} />
            <span>Send Files</span>
          </button>

          <nav aria-label="Primary navigation" style={{ display: "grid", gridTemplateColumns: "minmax(0, 1fr)", gap: 2 }}>
            {navItems.map((item, idx) => {
              const active = tab === item.id;
              return (
                <button
                  key={item.id}
                  onClick={() => openFromMenu(item.id)}
                  aria-current={active ? "page" : undefined}
                  title={`${item.label} (${MOD_SHORTCUT_PREFIX}${idx + 1})`}
                  className={`ns-nav-btn ${active ? "is-active" : ""}`}
                  style={{ color: active ? theme.textPrimary : theme.textMuted }}
                >
                  {renderNavIcon(item.id, active)}
                  <span style={{ flex: 1, minWidth: 0, lineHeight: 1.25 }}>
                    {item.label}
                  </span>
                  {item.badge !== undefined && item.badge > 0 && (
                    <span
                      style={
                        item.id === "transfer" && snapshot.active_transfers.length > 0
                          ? {
                              fontFamily: "var(--ns-mono)",
                              fontSize: 10.5,
                              fontWeight: 400,
                              minWidth: 20,
                              height: 20,
                              padding: "0 6px",
                              borderRadius: 999,
                              display: "inline-grid",
                              placeItems: "center",
                              background: theme.accentSolid,
                              color: theme.onAccent,
                            }
                          : { fontFamily: "var(--ns-mono)", fontSize: 10.5, fontWeight: 400, color: theme.textMuted }
                      }
                    >
                      {item.badge}
                    </span>
                  )}
                </button>
              );
            })}
          </nav>

          <div style={{ marginTop: "auto", display: "grid", gridTemplateColumns: "minmax(0, 1fr)", gap: 2 }}>
            <button
              className="ns-nav-btn"
              onClick={(e) => {
                const card = e.currentTarget;
                setDeviceMenuAnchor((prev) => (prev ? null : card));
              }}
              aria-haspopup="dialog"
              aria-expanded={deviceMenuAnchor !== null}
              title="Who can find this device, and what it accepts"
              style={{
                color: theme.textPrimary,
                padding: "10px 12px",
                borderRadius: 22,
                background: theme.bgCard,
                border: `1px solid ${theme.borderSubtle}`,
                boxShadow: theme.shadowCard,
                minHeight: 62,
              }}
            >
              <DeviceAvatar
                platform={snapshot.local_profile.platform}
                seed={snapshot.local_profile.display_name}
                theme={theme}
                size={38}
              />
              <div style={{ minWidth: 0, flex: 1 }}>
                <div
                  style={{
                    fontSize: 13.5,
                    fontWeight: 400,
                    lineHeight: 1.25,
                    display: "-webkit-box",
                    WebkitBoxOrient: "vertical",
                    WebkitLineClamp: 2,
                    overflow: "hidden",
                    overflowWrap: "anywhere",
                  }}
                >
                  {snapshot.local_profile.display_name}
                </div>
                <div style={{ marginTop: 2, fontSize: 12, color: theme.textMuted, lineHeight: 1.35 }}>
                  {snapshot.server_running ? visibilitySummary(snapshot) : "Receiving is off"}
                </div>
              </div>
              <LucideSettings size={16} color={theme.textMuted} />
            </button>
          </div>
        </aside>
        {deviceMenuAnchor && !anyModalOpen && (
          <Popover theme={theme} anchor={deviceMenuAnchor} label="This device" onClose={closeDeviceMenu}>
            <ReceiveChoices theme={theme} snapshot={snapshot} onDispatch={dispatchCommand} />
            <button
              type="button"
              className="ns-menu-btn"
              style={{ marginTop: 8 }}
              onClick={() => {
                setDeviceMenuAnchor(null);
                setModal({ type: "alias_edit", currentAlias: snapshot.local_profile.display_name });
              }}
            >
              <LucidePencil size={17} />
              <span>Rename this device</span>
            </button>
          </Popover>
        )}

        {/* Workspace */}
        <div className="ns-workspace">
          <header className="ns-topbar">
            <div className="ns-toolbar">
            <div className="ns-toolbar-title">
              <span className="ns-compact-brand">
                <NexSendLogoMark size={24} />
              </span>
              <h1 className="ns-page-title">{activeNavTitle}</h1>
            </div>

            <div className="ns-toolbar-search" style={{ position: "relative", flex: 1, maxWidth: 440, minWidth: 160 }}>
              <span
                aria-hidden="true"
                style={{
                  position: "absolute",
                  insetInlineStart: 15,
                  top: "50%",
                  transform: "translateY(-50%)",
                  display: "inline-flex",
                  pointerEvents: "none",
                  zIndex: 1,
                }}
              >
                <LucideSearch size={16} color={theme.textMuted} />
              </span>
              <input
                ref={searchInputRef}
                className="ns-input"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder={tab === "utilities" ? "Search settings" : "Search devices, files and history"}
                title={`Search (${MOD_SHORTCUT_PREFIX}K)`}
                aria-label="Search"
                style={{
                  width: "100%",
                  boxSizing: "border-box",
                  height: 40,
                  borderRadius: UI.radiusButton,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCard,
                  boxShadow: theme.shadowCard,
                  color: theme.textPrimary,
                  paddingBlock: 0,
                  paddingInlineStart: 42,
                  paddingInlineEnd: 36,
                  fontSize: 13.5,
                  fontWeight: 400,
                }}
              />
              {searchQuery && (
                <button
                  onClick={() => setSearchQuery("")}
                  aria-label="Clear search"
                  style={{
                    position: "absolute",
                    insetInlineEnd: 10,
                    top: "50%",
                    transform: "translateY(-50%)",
                    width: 26,
                    height: 26,
                    borderRadius: 999,
                    border: "none",
                    background: "transparent",
                    color: theme.textMuted,
                    cursor: "pointer",
                    fontSize: 15,
                    lineHeight: 1,
                  }}
                >
                  ×
                </button>
              )}
            </div>

            <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
              {snapshot.browser_share.status === "Running" && (
                <button
                  className="ns-pressable ns-topbar-secondary"
                  onClick={() => openScreen("connect", "web")}
                  style={topbarButtonStyle}
                  title="The web link is on. Click to see it or turn it off."
                >
                  <span aria-hidden="true" className="ns-dot" style={{ background: theme.onlineDot }} />
                  <span>Web link on</span>
                </button>
              )}
              <button
                className="ns-pressable ns-compact-only"
                onClick={() => void pickAndStage(false)}
                title={`Choose files to send (${MOD_SHORTCUT_PREFIX}O)`}
                style={{ ...topbarButtonStyle, background: theme.accentSolid, borderColor: "transparent", boxShadow: "none", color: theme.onAccent }}
              >
                <LucidePlus size={16} color={theme.onAccent} />
                <span>Send</span>
              </button>
              <button
                className="ns-pressable"
                onClick={() => setModal({ type: "qr_connect" })}
                style={topbarButtonStyle}
              >
                <LucideQrCode size={16} color={theme.textPrimary} />
                <span>Pair with QR</span>
              </button>
            </div>
            </div>
          </header>

          <main className="ns-main">
            <div key={tab} className="ns-view-enter">
              {tab === "start" && <MemoStartScreen {...sharedScreenProps} />}
              {tab === "browse" && <MemoBrowseScreen {...sharedScreenProps} />}
              {/* The only screen that draws transfer progress, so it takes the live snapshot. */}
              {tab === "transfer" && <MemoTransferScreen {...sharedScreenProps} snapshot={snapshot} />}
              {tab === "connect" && <MemoCrossPlatformScreen {...sharedScreenProps} />}
              {tab === "utilities" && <MemoUtilitiesScreen {...sharedScreenProps} />}
            </div>
          </main>
        </div>
      </div>

      {/* Narrow-Window Warm Soft Dock (hidden >= 821px) */}
      <nav
        ref={compactDockRef}
        className="ns-compact-dock"
        aria-label="Compact navigation"
        aria-hidden={anyModalOpen ? "true" : undefined}
        style={{
          background: theme.bgCard,
        }}
      >
        {navItems.map((item) => {
          const active = tab === item.id;
          return (
            <button
              key={item.id}
              onClick={() => openFromMenu(item.id)}
              aria-current={active ? "page" : undefined}
              aria-label={item.label}
              title={item.label}
              className={`ns-dock-btn ${active ? "is-active" : ""}`}
            >
              {renderNavIcon(item.id, active)}
              <span>{item.label}</span>
            </button>
          );
        })}
      </nav>

      {/* Drag-Drop Soft Overlay */}
      {isDragOver && (
        <div
          style={{
            position: "fixed",
            inset: 12,
            zIndex: 95,
            borderRadius: UI.radiusCard,
            border: `1.5px dashed ${theme.accentText}`,
            background: theme.isDark ? "rgba(11, 11, 10, 0.9)" : "rgba(239, 236, 229, 0.92)",
            display: "grid",
            placeItems: "center",
            pointerEvents: "none",
          }}
        >
          <div style={{ textAlign: "center", display: "grid", justifyItems: "center", gap: 10 }}>
            <LucideFolderPlus size={30} color={theme.accentText} />
            <div style={{ fontSize: 30, fontWeight: 400, letterSpacing: "-0.04em", lineHeight: 1.1, color: theme.textPrimary }}>
              {dragTargetKind === "peer"
                ? "Drop to send to this device"
                : dragTargetKind === "webshare"
                ? "Drop to add to the web link"
                : "Drop to get files ready to send"}
            </div>
            <div style={{ fontSize: 13, color: theme.textMuted, maxWidth: 460 }}>
              {dragTargetKind === "peer"
                ? "The transfer starts at once"
                : dragTargetKind === "webshare"
                ? "Anyone who can open the link can download them"
                : "You choose who gets them next. Drop on a device to send at once."}
            </div>
          </div>
        </div>
      )}

      {/* NexSend Soft Toast Pill */}
      {toast && (
        <div
          role="status"
          aria-live="polite"
          style={{
            position: "fixed",
            top: 18,
            left: 0,
            right: 0,
            zIndex: 90,
            display: "flex",
            justifyContent: "center",
            padding: "0 16px",
            pointerEvents: "none",
          }}
        >
          <button
            type="button"
            onClick={() => setToast(null)}
            className="ns-toast-in ns-pressable"
            style={{
              pointerEvents: "auto",
              display: "inline-flex",
              alignItems: "center",
              gap: 10,
              maxWidth: 520,
              background: theme.inverse,
              color: theme.onInverse,
              border: 0,
              borderRadius: UI.radiusButton,
              padding: "11px 18px 11px 14px",
              fontSize: 13.5,
              fontWeight: 400,
              textAlign: "start",
              boxShadow: theme.shadowOverlay,
              cursor: "pointer",
            }}
          >
            <span
              style={{
                width: 7,
                height: 7,
                borderRadius: "50%",
                background: theme.accentSolid,
                flexShrink: 0,
              }}
            />
            <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
              {toast}
            </span>
          </button>
        </div>
      )}

      {/* Unified Single-Backdrop Modal Presenter */}
      {activeModalPresentation?.kind === "close_confirm" && (
        <CloseConfirmationModal
          theme={theme}
          onCancel={() => setCloseConfirmOpen(false)}
          onHideToTray={() => {
            setCloseConfirmOpen(false);
            void desktopApi.hideToTray();
          }}
          onQuitNow={() => {
            setCloseConfirmOpen(false);
            void desktopApi.quitApp();
          }}
        />
      )}

      {activeModalPresentation?.kind === "sas_verification" && (
        <SasPairingVerificationModal
          theme={theme}
          prompt={activeModalPresentation.prompt}
          onRespond={handleSasResponse}
        />
      )}

      {activeModalPresentation?.kind === "localsend_pin" && (
        <LocalSendPinModal
          theme={theme}
          prompt={activeModalPresentation.prompt}
          onRespond={handleLocalSendPinResponse}
        />
      )}

      {activeModalPresentation?.kind === "incoming_consent" && (
        <IncomingConsentModal
          theme={theme}
          prompt={activeModalPresentation.prompt}
          defaultDownloadDir={snapshot.settings.save_rules.default_download_dir}
          freeBytes={storageReport?.free_bytes}
          onRespondCommand={handleConsentCommand}
        />
      )}

      {activeModalPresentation?.kind === "browser_visitor" && (
        <BrowserVisitorApprovalModal
          theme={theme}
          request={activeModalPresentation.request}
          onRespond={handleBrowserVisitorResponse}
        />
      )}

      {activeModalPresentation?.kind === "browser_upload" && (
        <BrowserUploadApprovalModal
          theme={theme}
          request={activeModalPresentation.request}
          onRespond={handleBrowserUploadResponse}
        />
      )}

      {activeModalPresentation?.kind === "incoming_text" && (
        <IncomingTextModal
          theme={theme}
          data={activeModalPresentation.data}
          onClose={() => setIncomingText(null)}
          onCopy={(txt) => copyText(txt, "Note text")}
        />
      )}

      {activeModalPresentation?.kind === "utility" && (
        <UtilityModals
          modal={activeModalPresentation.modal}
          theme={theme}
          snapshot={snapshot}
          qrSvg={qrSvg}
          pairingQrSvg={pairingQrSvg}
          quickShareQrSvg={quickShareQrSvg}
          pairingUri={pairingUri}
          downloads={downloads}
          storageReport={storageReport}
          vaultStatus={vaultStatus}
          vaultItems={vaultItems}
          trashItems={trashItems}
          firewallCommand={firewallCommand}
          diagnosticReport={diagnosticReport}
          diagnosticLoading={diagnosticLoading}
          onClose={() => setModal(null)}
          onDispatch={dispatchCommand}
          onSendText={async (targetId, text) => {
            try {
              const res = await desktopApi.sendTextToPeer(targetId, text);
              notify(`Text note sent to ${res.peer_name}`);
              void refreshSnapshot();
              return true;
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
              return false;
            }
          }}
          onVaultUnlock={async (pin) => {
            try {
              const items = await desktopApi.vaultUnlockOrSetup(pin);
              setVaultItems(items);
              setVaultStatus({ initialized: true, unlocked: true });
              notify("Safe Vault unlocked");
              return { ok: true };
            } catch (err) {
              const msg = err instanceof Error ? err.message : String(err);
              return { ok: false, error: msg };
            }
          }}
          onRunDiagnostics={handleRunDiagnostics}
          onVaultLockVault={async () => {
            try {
              const vs = await desktopApi.vaultLockVault();
              setVaultStatus(vs);
              setVaultItems([]);
              notify("Safe Vault locked");
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
            }
          }}
          onVaultLockPick={async () => {
            try {
              const picked = await desktopApi.pickPaths(false);
              for (const path of picked) {
                const items = await desktopApi.vaultLockFile(path);
                setVaultItems(items);
              }
              if (picked.length > 0) {
                void refreshFilesAndStorage();
                notify(`Encrypted ${picked.length} file(s) into Safe Vault`);
              }
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
            }
          }}
          onVaultLockPath={handleVaultLockPath}
          onVaultRestore={async (id) => {
            try {
              const items = await desktopApi.vaultRestoreFile(id);
              setVaultItems(items);
              void refreshFilesAndStorage();
              notify("Decrypted & restored to Downloads");
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
            }
          }}
          onTrashRestore={async (id) => {
            try {
              const items = await desktopApi.trashRestoreItem(id);
              setTrashItems(items);
              void refreshFilesAndStorage();
              notify("Restored from Trash");
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
            }
          }}
          onTrashEmpty={async () => {
            try {
              const items = await desktopApi.trashEmpty();
              setTrashItems(items);
              void refreshFilesAndStorage();
              notify("Trash emptied");
            } catch (err) {
              notify(err instanceof Error ? err.message : String(err));
            }
          }}
          onCopy={copyText}
        />
      )}
    </div>
  );
}
