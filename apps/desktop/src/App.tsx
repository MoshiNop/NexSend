import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  BrowserUploadRequest,
  BrowserVisitorRequest,
  CoreCommand,
  CoreEvent,
  CoreStateSnapshot,
  DesktopFileEntry,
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
import {
  NexSendLogoMark,
  NexSendElephantMascot,
} from "./components/ShowcaseArtwork";
import {
  LucideArrowLeftRight,
  LucideFolder,
  LucideHouse,
  LucidePlus,
  LucideQrCode,
  LucideSearch,
  LucideSettings,
  LucideTabletSmartphone,
} from "./components/LucideIcons";
import { formatBytes, resolveDesktopTheme } from "./theme";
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

export function NexSendDesktopApp({
  initialSnapshot,
}: {
  initialSnapshot?: CoreStateSnapshot;
} = {}) {
  const [snapshot, setSnapshot] = useState<CoreStateSnapshot | null>(initialSnapshot ?? null);
  const [qrSvg, setQrSvg] = useState<string>("");
  const [pairingQrSvg, setPairingQrSvg] = useState<string>("");
  const [pairingUri, setPairingUri] = useState<string>("");
  const [retryableTransferIds, setRetryableTransferIds] = useState<string[]>([]);
  const [tab, setTab] = useState<TabId>("start");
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
  const [wallpaper, setWallpaper] = useState<"aurora" | "liquid">(() => {
    try {
      return window.localStorage.getItem("nexsend.wallpaper") === "liquid" ? "liquid" : "aurora";
    } catch {
      return "aurora";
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

  useEffect(() => {
    if (!snapshot) return;
    const liveIds = new Set(snapshot.nearby_devices.map((d) => d.profile.device_id));
    setSelectedMultiPeerIds((prev) => prev.filter((id) => liveIds.has(id)));
  }, [snapshot]);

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
          if (route === "transfer") setTab("transfer");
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
        setTab("transfer");
        notify(`Added ${paths.length} item(s) from OS shortcut to Transfer Queue`);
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
                      setTab("transfer");
                      notify(`Sending ${droppedPaths.length} dropped item(s) to ${sent.peer_name}...`);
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
                        notify(`Shared ${droppedPaths.length} dropped item(s) to Web Share`);
                      } else {
                        setTab("transfer");
                        notify(`Queued ${droppedPaths.length} dropped item(s) privately for LAN transfer`);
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
              : "Peer connected & added to Nearby Devices",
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
            ? `Shared ${paths.length} item(s) to Web Share`
            : `Staged ${paths.length} item(s) for LAN transfer`,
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
        if (paths.length > 0) {
          await stagePaths(paths, shareToWeb);
          if (navigateToTransfer) {
            setTab("transfer");
          }
        }
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify, stagePaths],
  );

  const shareStagedToWeb = useCallback(async () => {
    try {
      const res = await desktopApi.shareStagedToWeb();
      applySnapshotWithQr(res);
      notify(`Exposed ${res.snapshot.browser_share.shared_items.length} item(s) on Web Share`);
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
        notify(`Sending ${itemRefs.length} item(s) to ${res.peer_name}...`);
        setTab("transfer");
        void refreshSnapshot();
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify, refreshSnapshot, snapshot],
  );

  const sendStagedToMultiplePeers = useCallback(
    async (deviceIds: string[]) => {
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
          notify(`Sending ${itemRefs.length} item(s) to ${okCount} device(s)...`);
          setTab("transfer");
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
    [applySnapshotWithQr, notify, refreshSnapshot, snapshot],
  );

  const handleRetryTransfer = useCallback(
    async (transferId: string) => {
      try {
        const res = await desktopApi.retryTransfer(transferId);
        notify(`Retrying transfer to ${res.peer_name}...`);
        setTab("transfer");
        void refreshSnapshot();
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify, refreshSnapshot],
  );

  const handleShareStagedToRoom = useCallback(async () => {
    if (!snapshot?.active_room) return;
    const myId = snapshot.local_profile.device_id;
    const roomMemberIds = Object.keys(snapshot.active_room.members).filter((id) => id !== myId);
    const reachableSet = new Set(snapshot.nearby_devices.map((d) => d.profile.device_id));
    const targetIds = roomMemberIds.filter((id) => reachableSet.has(id));

    if (targetIds.length === 0) {
      notify(
        `No other reachable peers are in Room ${snapshot.active_room.room_code} yet. Have a peer join the same room code on LAN first.`,
      );
      return;
    }
    await sendStagedToMultiplePeers(targetIds);
  }, [notify, sendStagedToMultiplePeers, snapshot]);

  const copyText = useCallback(
    (value: string, label: string) => {
      navigator.clipboard
        ?.writeText(value)
        .then(() => notify(`${label} copied`))
        .catch(() => notify(`Clipboard unavailable`));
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
      if (ok) {
        setSasQueue((prev) => prev.filter((item) => item.peer_profile.device_id !== deviceId));
      }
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
      if (ok) {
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
      notify("Scanning local subnet & multicast...");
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
        notify("Save location rules updated");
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
        notify("No orphaned incomplete or temporary files found.");
      } else {
        notify(
          `Cleaned ${cleaned.removed_files} incomplete/temp file(s) (${formatBytes(cleaned.reclaimed_bytes)} reclaimed)`,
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
        notify("Bandwidth limits updated");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify],
  );

  const handleQueueForOfflinePeer = useCallback(
    async (deviceId: string) => {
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
        notify("Queued staged item(s) to send automatically when device comes online");
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify, snapshot],
  );

  const handleSendStagedViaWormhole = useCallback(
    async (wormholeCode: string) => {
      if (!snapshot) return;
      const trimmed = wormholeCode.trim();
      if (trimmed.length < 4) {
        notify("Enter or generate a Wormhole code (4+ characters) first.");
        return;
      }
      try {
        if (snapshot.staged_send_items.length === 0) {
          const picked = await desktopApi.pickPaths(false);
          if (picked.length === 0) return;
          const staged = await desktopApi.stagePaths(picked, false);
          applySnapshotWithQr(staged);
        }
        const updated = await desktopApi.sendStagedViaWormhole(trimmed);
        applySnapshotWithQr(updated);
        setTab("transfer");
        notify(`Sending staged item(s) via E2EE Wormhole ${trimmed}...`);
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [applySnapshotWithQr, notify, snapshot],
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
          setTab("transfer");
          notify(`Incremental folder delta sync started for ${chosenFolder}`);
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
      notify("Pushed clipboard text to My Devices");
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
        notify("Cross-network relay configuration saved");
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

  void systemDarkSeq;
  const theme = resolveDesktopTheme(snapshot?.settings.theme ?? "System");

  useEffect(() => {
    document.body.style.background = theme.bgPage;
    document.body.style.color = theme.textPrimary;
    document.documentElement.style.colorScheme = theme.isDark ? "dark" : "light";
  }, [theme.bgPage, theme.textPrimary, theme.isDark]);

  const themePref = snapshot?.settings.theme;
  useEffect(() => {
    if (!themePref) return;
    try {
      window.localStorage.setItem("nexsend.themePref", themePref);
    } catch {
      // Ignore storage errors
    }
  }, [themePref]);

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
    const onKeyDown = (e: KeyboardEvent) => {
      if (anyModalOpenRef.current) return;
      if (!(e.ctrlKey || e.metaKey)) return;
      const key = e.key.toLowerCase();
      if (key === "1") {
        e.preventDefault();
        setTab("start");
      } else if (key === "2") {
        e.preventDefault();
        setTab("browse");
      } else if (key === "3") {
        e.preventDefault();
        setTab("transfer");
      } else if (key === "4") {
        e.preventDefault();
        setTab("connect");
      } else if (key === "5") {
        e.preventDefault();
        setTab("utilities");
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
  }, [handleScanNetwork, pickAndStage]);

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
            setTab("transfer");
            notify(`Pasted ${res.paths.length} copied item(s) into Transfer Queue`);
          } else if (res.kind === "image") {
            if (res.snapshot) applySnapshotWithQr(res.snapshot);
            setTab("transfer");
            notify("Pasted screenshot from clipboard into Transfer Queue");
          } else if (res.kind === "text" && res.text) {
            setModal({
              type: "send_text",
              preselectedDeviceId: selectedPeerIdRef.current || undefined,
              initialText: res.text,
            });
            notify("Clipboard text pasted — select a peer to send");
          } else {
            notify("Clipboard is empty or has no pastable files, screenshots, or text");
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
    "--ns-select-bg": theme.isDark ? "#121D36" : "#FFFFFF",
    "--ns-select-fg": theme.textPrimary,
  } as React.CSSProperties;

  if (!snapshot) {
    return (
      <div
        className="ns-app-root"
        data-reduce-motion={reduceMotion ? "true" : "false"}
        style={{
          ...rootVars,
          background: theme.bgPage,
          color: theme.textPrimary,
          display: "grid",
          placeItems: "center",
          padding: 24,
        }}
      >
        <div className="ns-aurora-bg">
          <div
            className="ns-aurora-blob"
            style={{
              width: 520,
              height: 520,
              top: -160,
              left: -120,
              background: theme.isDark
                ? "radial-gradient(circle, rgba(37,99,235,0.34), transparent 70%)"
                : "radial-gradient(circle, rgba(82,152,255,0.34), transparent 70%)",
            }}
          />
        </div>
        <div
          className="ns-glass-card ns-view-enter"
          style={{
            position: "relative",
            zIndex: 1,
            background: theme.glassFrost,
            padding: "36px 40px",
            maxWidth: 420,
            textAlign: "center",
            display: "grid",
            justifyItems: "center",
            gap: 14,
          }}
        >
          <NexSendLogoMark size={74} />
          <h1 style={{ margin: 0, fontSize: 26, fontWeight: 800, letterSpacing: -0.6 }}>NexSend</h1>
          <div style={{ fontSize: 13.5, color: theme.textMuted, lineHeight: 1.5 }}>
            {loadError ?? "Starting local discovery & encrypted transport engine..."}
          </div>
          {loadError && (
            <button
              className="ns-pressable"
              onClick={() => void refreshSnapshot()}
              style={{
                border: "none",
                borderRadius: 14,
                padding: "9px 18px",
                background: `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`,
                color: "#FFFFFF",
                fontWeight: 700,
                fontSize: 13,
                cursor: "pointer",
              }}
            >
              Retry Connection
            </button>
          )}
        </div>
      </div>
    );
  }

  const locStrings = snapshot.localized_bundle?.strings ?? {};
  const isRtl = Boolean(snapshot.localized_bundle?.is_rtl);
  const navItems: { id: TabId; label: string; badge?: number }[] = [
    { id: "start", label: locStrings["nav.nearby"] ?? "Home", badge: snapshot.nearby_devices.length || undefined },
    { id: "browse", label: locStrings["nav.files"] ?? "Files", badge: downloads.length || undefined },
    {
      id: "transfer",
      label: locStrings["nav.transfers"] ?? "Transfers & History",
      badge:
        snapshot.active_transfers.length > 0
          ? snapshot.active_transfers.length
          : snapshot.staged_send_items.length || undefined,
    },
    { id: "connect", label: locStrings["nav.browser_share"] ?? "Connect" },
    { id: "utilities", label: locStrings["nav.settings"] ?? "Settings" },
  ];

  const renderNavIcon = (id: TabId, active: boolean) => {
    const color = active ? theme.brandBlue : theme.textMuted;
    switch (id) {
      case "start":
        return <LucideHouse size={18} color={color} />;
      case "browse":
        return <LucideFolder size={18} color={active ? "#5E5CE6" : theme.textMuted} />;
      case "transfer":
        return <LucideArrowLeftRight size={18} color={active ? "#00BFB3" : theme.textMuted} />;
      case "connect":
        return <LucideTabletSmartphone size={18} color={active ? "#FF9F0A" : theme.textMuted} />;
      case "utilities":
        return <LucideSettings size={18} color={active ? "#2C6DB5" : theme.textMuted} />;
    }
  };

  const activeNavTitle = navItems.find((n) => n.id === tab)?.label ?? "NexSend";

  const sharedScreenProps = {
    theme,
    snapshot,
    qrSvg,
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
    onNavigateTab: setTab,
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
    onRunDiagnostics: () => {
      setModal({ type: "diagnostics" });
      void handleRunDiagnostics();
    },
    onVaultLockPath: handleVaultLockPath,
    onTrashMovePath: handleTrashMovePath,
    onQueueForOfflinePeer: handleQueueForOfflinePeer,
    onSendStagedViaWormhole: handleSendStagedViaWormhole,
    onSyncFolderDelta: handleSyncFolderDelta,
    onPushClipboardNow: handlePushClipboardNow,
    onUpdateRelayConfig: handleUpdateRelayConfig,
    onSetLocalSendCompat: handleSetLocalSendCompat,
    onNotify: notify,
  };

  return (
    <div
      dir={isRtl ? "rtl" : "ltr"}
      data-reduce-motion={reduceMotion ? "true" : "false"}
      data-dark={theme.isDark ? "true" : "false"}
      data-amoled={theme.isAmoled ? "true" : "false"}
      data-wallpaper={wallpaper}
      className="ns-app-root"
      style={{
        ...rootVars,
        background: theme.isAmoled
          ? "#000000"
          : theme.isDark
          ? "linear-gradient(155deg, #0A0B1E 0%, #14123A 55%, #0B1030 100%)"
          : "linear-gradient(155deg, #9AB4DC 0%, #B3C5E8 52%, #A8BEE3 100%)",
        color: theme.textPrimary,
      }}
    >
      {/* Ambient 5-Bloom Aurora Sky Canvas */}
      {!theme.isAmoled && (
        <div className="ns-aurora-bg" aria-hidden="true">
          <div
            className="ns-aurora-blob"
            style={{
              width: 620,
              height: 620,
              top: -210,
              left: -130,
              background: theme.isDark
                ? "radial-gradient(circle, rgba(30,111,217,0.46), transparent 70%)"
                : "radial-gradient(circle, rgba(205,242,243,0.65), transparent 70%)",
              transform:
                tab === "transfer"
                  ? "translate3d(40px, 24px, 0)"
                  : tab === "connect"
                  ? "translate3d(-20px, 50px, 0)"
                  : "translate3d(0, 0, 0)",
            }}
          />
          <div
            className="ns-aurora-blob"
            style={{
              width: 560,
              height: 560,
              top: -90,
              right: -110,
              background: theme.isDark
                ? "radial-gradient(circle, rgba(124,58,237,0.50), transparent 70%)"
                : "radial-gradient(circle, rgba(217,195,244,0.62), transparent 70%)",
            }}
          />
          <div
            className="ns-aurora-blob"
            style={{
              width: 520,
              height: 520,
              bottom: -160,
              left: "18%",
              background: theme.isDark
                ? "radial-gradient(circle, rgba(214,44,134,0.28), transparent 70%)"
                : "radial-gradient(circle, rgba(247,190,221,0.42), transparent 70%)",
            }}
          />
          <div
            className="ns-aurora-blob"
            style={{
              width: 500,
              height: 500,
              bottom: -180,
              right: -120,
              background: theme.isDark
                ? "radial-gradient(circle, rgba(59,79,216,0.42), transparent 70%)"
                : "radial-gradient(circle, rgba(138,164,215,0.46), transparent 70%)",
            }}
          />
        </div>
      )}

      <div
        ref={shellRef}
        dir={isRtl ? "rtl" : "ltr"}
        className="ns-shell"
        aria-hidden={anyModalOpen ? "true" : undefined}
      >
        {/* Desktop Left Frosted Navigation Rail */}
        <aside
          className="ns-sidebar"
          aria-label="Primary navigation"
          style={{
            background: theme.isAmoled ? "rgba(8,10,16,0.92)" : theme.glassBg,
          }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: 11, padding: "4px 6px" }}>
            <NexSendLogoMark size={38} />
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 17, fontWeight: 800, letterSpacing: -0.4, lineHeight: 1.1 }}>
                NexSend
              </div>
              <div
                style={{
                  fontSize: 11,
                  color: theme.textMuted,
                  whiteSpace: "nowrap",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                }}
              >
                {snapshot.active_transfers.length > 0
                  ? `${snapshot.active_transfers.length} active transfer`
                  : `${snapshot.nearby_devices.length} nearby device${snapshot.nearby_devices.length === 1 ? "" : "s"}`}
              </div>
            </div>
          </div>

          <button
            className="ns-pressable"
            onClick={() => void pickAndStage(false)}
            title={`Pick and stage files (${MOD_SHORTCUT_PREFIX}O)`}
            style={{
              border: "none",
              borderRadius: 999,
              padding: "11px 16px",
              background: "linear-gradient(135deg, #0A84FF, #2C6DB5)",
              color: "#FFFFFF",
              fontWeight: 700,
              fontSize: 13.5,
              cursor: "pointer",
              display: "flex",
              alignItems: "center",
              justifyContent: "space-between",
              boxShadow: "0 10px 26px rgba(10, 132, 255, 0.30), inset 0 1px 0 rgba(255,255,255,0.38)",
            }}
          >
            <span style={{ display: "flex", alignItems: "center", gap: 8 }}>
              <LucidePlus size={16} color="#FFFFFF" />
              <span>{locStrings["action.send"] ?? "Send Files"}</span>
            </span>
            <span
              style={{
                fontSize: 10.5,
                padding: "2px 7px",
                borderRadius: 999,
                background: "rgba(255,255,255,0.22)",
                fontWeight: 600,
              }}
            >
              {MOD_SHORTCUT_PREFIX}O
            </span>
          </button>

          <nav aria-label="Primary navigation" style={{ display: "grid", gap: 4 }}>
            {navItems.map((item, idx) => {
              const active = tab === item.id;
              return (
                <button
                  key={item.id}
                  onClick={() => setTab(item.id)}
                  aria-current={active ? "page" : undefined}
                  title={`${item.label} (${MOD_SHORTCUT_PREFIX}${idx + 1})`}
                  className={`ns-nav-btn ${active ? "is-active" : ""}`}
                  style={{
                    color: active ? theme.textPrimary : theme.textMuted,
                  }}
                >
                  {renderNavIcon(item.id, active)}
                  <span style={{ flex: 1 }}>{item.label}</span>
                  {item.badge !== undefined && item.badge > 0 ? (
                    <span
                      style={{
                        fontSize: 11,
                        fontWeight: 700,
                        padding: "2px 8px",
                        borderRadius: 999,
                        background: active ? theme.brandBlue : theme.bgPill,
                        color: active ? "#FFFFFF" : theme.textPrimary,
                      }}
                    >
                      {item.badge}
                    </span>
                  ) : (
                    <span style={{ fontSize: 10, color: theme.textMuted, opacity: 0.65 }}>
                      {MOD_SHORTCUT_PREFIX}{idx + 1}
                    </span>
                  )}
                </button>
              );
            })}
          </nav>

          <div style={{ marginTop: "auto", display: "grid", gap: 8 }}>
            <button
              className="ns-pressable"
              onClick={() =>
                setWallpaper((w) => {
                  const next = w === "aurora" ? "liquid" : "aurora";
                  try {
                    window.localStorage.setItem("nexsend.wallpaper", next);
                  } catch {
                    /* ignore */
                  }
                  return next;
                })
              }
              title="Switch background wallpaper (Aurora / Liquid)"
              style={{
                border: `1px solid ${theme.borderSubtle}`,
                borderRadius: 999,
                background: theme.bgCardAlt,
                color: theme.textMuted,
                padding: "8px 13px",
                fontSize: 11.5,
                fontWeight: 600,
                cursor: "pointer",
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
              }}
            >
              <span>Wallpaper</span>
              <span style={{ color: theme.brandBlue, fontWeight: 700 }}>
                {wallpaper === "liquid" ? "Liquid" : "Aurora"}
              </span>
            </button>

            <button
              className="ns-pressable"
              onClick={() => setReduceMotion((v) => !v)}
              title="Toggle reduced UI animations"
              style={{
                border: `1px solid ${theme.borderSubtle}`,
                borderRadius: 999,
                background: theme.bgCardAlt,
                color: theme.textMuted,
                padding: "8px 13px",
                fontSize: 11.5,
                fontWeight: 600,
                cursor: "pointer",
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
              }}
            >
              <span>Fluid Motion</span>
              <span style={{ color: reduceMotion ? theme.textMuted : theme.brandBlue, fontWeight: 700 }}>
                {reduceMotion ? "Reduced" : "On"}
              </span>
            </button>

            <button
              className="ns-pressable"
              onClick={() =>
                setModal({ type: "alias_edit", currentAlias: snapshot.local_profile.display_name })
              }
              style={{
                border: `1px solid ${theme.borderSubtle}`,
                borderRadius: 18,
                background: theme.bgCardAlt,
                color: theme.textPrimary,
                padding: "11px 12px",
                cursor: "pointer",
                textAlign: "start",
                display: "grid",
                gap: 3,
              }}
            >
              <div style={{ fontSize: 12.5, fontWeight: 700, whiteSpace: "nowrap", overflow: "hidden", textOverflow: "ellipsis" }}>
                {snapshot.local_profile.display_name}
              </div>
              <div style={{ fontSize: 11, color: theme.textMuted }}>
                {snapshot.local_ips[0] ?? "127.0.0.1"} • {snapshot.effective_visibility}
              </div>
            </button>
          </div>
        </aside>

        {/* Right Workspace Pane */}
        <div className="ns-workspace">
          <header
            className="ns-topbar"
            style={{
              background: theme.isAmoled ? "rgba(8,10,16,0.88)" : theme.glassBg,
            }}
          >
            <div style={{ display: "flex", alignItems: "center", gap: 10, minWidth: 120 }}>
              <span className="ns-compact-brand">
                <NexSendLogoMark size={30} />
              </span>
              <div>
                <div style={{ fontSize: 16, fontWeight: 800, letterSpacing: -0.3 }}>{activeNavTitle}</div>
                <div style={{ fontSize: 11.5, color: theme.textMuted }}>
                  {locStrings["app.tagline"] ? `${locStrings["app.tagline"]} • ` : ""}
                  {snapshot.browser_share.status === "Running" ? "Web Share Live" : "Encrypted LAN Ready"}
                </div>
              </div>
            </div>

            <div style={{ position: "relative", flex: 1, maxWidth: 420 }}>
              <span
                aria-hidden="true"
                style={{
                  position: "absolute",
                  insetInlineStart: 13,
                  top: "50%",
                  transform: "translateY(-50%)",
                  display: "inline-flex",
                  pointerEvents: "none",
                }}
              >
                <LucideSearch size={15} color={theme.textMuted} />
              </span>
              <input
                ref={searchInputRef}
                className="ns-input"
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder={`Search peers, files, or history... (${MOD_SHORTCUT_PREFIX}K)`}
                aria-label="Search peers or downloaded files"
                style={{
                  width: "100%",
                  boxSizing: "border-box",
                  borderRadius: 999,
                  border: `1px solid ${theme.borderSubtle}`,
                  background: theme.bgCardAlt,
                  color: theme.textPrimary,
                  paddingBlock: 9,
                  paddingInlineStart: 36,
                  paddingInlineEnd: 34,
                  fontSize: 13,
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
                    border: "none",
                    background: "transparent",
                    color: theme.textMuted,
                    cursor: "pointer",
                    fontSize: 14,
                    fontWeight: 700,
                  }}
                >
                  ×
                </button>
              )}
            </div>

            <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
              <button
                className="ns-pressable"
                onClick={() => void handleScanNetwork()}
                style={{
                  border: `1px solid ${theme.borderSubtle}`,
                  borderRadius: 999,
                  background: theme.bgCard,
                  color: theme.textPrimary,
                  padding: "8px 13px",
                  fontSize: 12,
                  fontWeight: 700,
                  cursor: "pointer",
                }}
              >
                Scan LAN
              </button>
              <button
                className="ns-pressable"
                onClick={() => setModal({ type: "qr_connect" })}
                style={{
                  border: `1px solid ${theme.glassRim}`,
                  borderRadius: 999,
                  background: theme.brandBlueSoft,
                  color: theme.accentText,
                  padding: "8px 14px",
                  fontSize: 12,
                  fontWeight: 700,
                  cursor: "pointer",
                  display: "inline-flex",
                  alignItems: "center",
                  gap: 6,
                }}
              >
                <LucideQrCode size={14} color={theme.accentText} />
                <span>Pair QR</span>
              </button>
            </div>
          </header>

          <main className="ns-main">
            <div key={tab} className="ns-view-enter">
              {tab === "start" && <StartScreen {...sharedScreenProps} />}
              {tab === "browse" && <BrowseScreen {...sharedScreenProps} />}
              {tab === "transfer" && <TransferScreen {...sharedScreenProps} />}
              {tab === "connect" && <CrossPlatformScreen {...sharedScreenProps} />}
              {tab === "utilities" && <UtilitiesScreen {...sharedScreenProps} />}
            </div>
          </main>
        </div>
      </div>

      {/* Narrow-Window Floating Glass Dock (hidden >= 821px) */}
      <nav
        ref={compactDockRef}
        className="ns-compact-dock"
        aria-label="Compact navigation"
        aria-hidden={anyModalOpen ? "true" : undefined}
        style={{
          background: theme.glassFrost,
        }}
      >
        {navItems.map((item) => {
          const active = tab === item.id;
          return (
            <button
              key={item.id}
              onClick={() => setTab(item.id)}
              aria-current={active ? "page" : undefined}
              className="ns-pressable"
              style={{
                border: "none",
                borderRadius: 999,
                padding: "8px 12px",
                background: active ? theme.brandBlueSoft : "transparent",
                color: active ? theme.accentText : theme.textMuted,
                fontSize: 11.5,
                fontWeight: active ? 700 : 600,
                cursor: "pointer",
                display: "flex",
                alignItems: "center",
                gap: 5,
                flexShrink: 0,
              }}
            >
              {renderNavIcon(item.id, active)}
              <span>{item.label}</span>
            </button>
          );
        })}
      </nav>

      {/* Drag-Drop Frosted Overlay */}
      {isDragOver && (
        <div
          style={{
            position: "fixed",
            inset: 16,
            zIndex: 95,
            borderRadius: 28,
            border: `2.5px dashed ${theme.brandBlue}`,
            background: theme.isDark ? "rgba(8, 14, 30, 0.84)" : "rgba(238, 244, 255, 0.86)",
            backdropFilter: "blur(18px)",
            WebkitBackdropFilter: "blur(18px)",
            display: "grid",
            placeItems: "center",
            pointerEvents: "none",
          }}
        >
          <div style={{ textAlign: "center", display: "grid", justifyItems: "center", gap: 10 }}>
            <NexSendElephantMascot size={110} floating />
            <div style={{ fontSize: 22, fontWeight: 800, color: theme.brandBlue }}>
              {dragTargetKind === "peer"
                ? "Drop to send directly to this peer"
                : dragTargetKind === "webshare"
                ? "Drop to publish on Web Share"
                : "Drop files or folders to stage privately"}
            </div>
            <div style={{ fontSize: 13, color: theme.textMuted, maxWidth: 460 }}>
              {dragTargetKind === "peer"
                ? "Starts an encrypted LAN transfer immediately to the hovered device"
                : dragTargetKind === "webshare"
                ? "Exposes dropped items on your local Browser Web Share portal"
                : "Added privately to your LAN Transfer Queue — never exposed on Web Share unless dropped onto a Web Share dropzone"}
            </div>
          </div>
        </div>
      )}

      {/* Frosted Glass Toast Pill */}
      {toast && (
        <div
          role="status"
          aria-live="polite"
          style={{
            position: "fixed",
            bottom: 24,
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
            className="ns-modal-pop ns-pressable"
            style={{
              pointerEvents: "auto",
              display: "inline-flex",
              alignItems: "center",
              gap: 10,
              maxWidth: 520,
              background: theme.isDark
                ? "rgba(16, 28, 58, 0.92)"
                : "rgba(246, 250, 255, 0.94)",
              color: theme.textPrimary,
              border: `1px solid ${
                theme.isDark ? "rgba(147, 197, 253, 0.32)" : "rgba(22, 99, 255, 0.20)"
              }`,
              borderRadius: 999,
              padding: "8px 18px 8px 10px",
              fontSize: 12.5,
              fontWeight: 650,
              backdropFilter: "blur(20px) saturate(170%)",
              WebkitBackdropFilter: "blur(20px) saturate(170%)",
              boxShadow:
                "0 16px 38px rgba(16, 62, 160, 0.22), inset 0 1px 0 var(--ns-rim, rgba(255, 255, 255, 0.16))",
              cursor: "pointer",
            }}
          >
            <span
              style={{
                width: 24,
                height: 24,
                borderRadius: "50%",
                background: "linear-gradient(135deg, #1663FF, #5298FF)",
                color: "#FFFFFF",
                display: "grid",
                placeItems: "center",
                fontSize: 11,
                fontWeight: 900,
                flexShrink: 0,
              }}
            >
              N
            </span>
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
