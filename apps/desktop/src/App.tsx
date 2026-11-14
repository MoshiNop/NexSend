import React, { useCallback, useEffect, useRef, useState } from "react";
import {
  BrowserUploadRequest,
  CoreCommand,
  CoreEvent,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  IncomingTransferPrompt,
  ReceiverDecisionChoice,
  TrashItem,
  VaultItem,
  desktopApi,
  isTauriRuntime,
  subscribeCoreEvents,
} from "./bridge";
import {
  ActiveModal,
  BrowserUploadApprovalModal,
  IncomingConsentModal,
  IncomingTextModal,
  IncomingTextModalState,
  UtilityModals,
} from "./components/Modals";
import {
  BrowseScreen,
  CrossPlatformScreen,
  StartScreen,
  TransferScreen,
  UtilitiesScreen,
} from "./components/Screens";
import { resolveDesktopTheme } from "./theme";

type TabId = "start" | "browse" | "transfer" | "connect" | "utilities";

export function NexSendDesktopApp() {
  const [snapshot, setSnapshot] = useState<CoreStateSnapshot | null>(null);
  const [qrSvg, setQrSvg] = useState<string>("");
  const [tab, setTab] = useState<TabId>("start");
  const [searchQuery, setSearchQuery] = useState("");
  const [selectedPeerId, setSelectedPeerId] = useState("");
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
  const [incomingQueue, setIncomingQueue] = useState<IncomingTransferPrompt[]>([]);
  const [browserUploadQueue, setBrowserUploadQueue] = useState<BrowserUploadRequest[]>([]);
  const [incomingText, setIncomingText] = useState<IncomingTextModalState | null>(null);
  const [isDragOver, setIsDragOver] = useState(false);
  const [systemDarkSeq, setSystemDarkSeq] = useState(0);
  const [toast, setToast] = useState<string | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const toastTimer = useRef<number | null>(null);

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
      if (vs.unlocked) {
        const vItems = await desktopApi.vaultList();
        setVaultItems(vItems);
      }
    } catch {
      // Non-fatal background refresh error
    }
  }, []);

  const refreshSnapshot = useCallback(async () => {
    try {
      const res = await desktopApi.getSnapshot();
      setSnapshot(res.snapshot);
      setQrSvg(res.qr_svg);
      setLoadError(null);
    } catch (err) {
      setLoadError(err instanceof Error ? err.message : String(err));
    }
  }, []);

  useEffect(() => {
    void refreshSnapshot();
    void refreshFilesAndStorage();
    if (isTauriRuntime()) {
      desktopApi.getFirewallCommand().then(setFirewallCommand).catch(() => {});
    }

    const media = window.matchMedia?.("(prefers-color-scheme: dark)");
    const onSchemeChange = () => setSystemDarkSeq((s) => s + 1);
    media?.addEventListener?.("change", onSchemeChange);

    let unlistenEvents: (() => void) | null = null;
    let unlistenDrag: (() => void) | null = null;

    subscribeCoreEvents((ev: CoreEvent) => {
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
        notify(`Transfer complete (${ev.history_entry.file_names.join(", ") || "done"})`);
        void refreshSnapshot();
        void refreshFilesAndStorage();
        return;
      }
      if (ev.event === "transfer_failed") {
        setIncomingQueue((prev) => prev.filter((p) => p.transfer_id !== ev.transfer_id));
        notify(`Transfer stopped: ${ev.user_message}`);
        void refreshSnapshot();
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
            if (payload.type === "enter" || payload.type === "over") {
              setIsDragOver(true);
            } else if (payload.type === "leave") {
              setIsDragOver(false);
            } else if (payload.type === "drop") {
              setIsDragOver(false);
              if (payload.paths.length > 0) {
                const droppedPaths = payload.paths;
                desktopApi
                  .stagePaths(droppedPaths)
                  .then((res) => {
                    setSnapshot(res.snapshot);
                    setQrSvg(res.qr_svg);
                    setTab("transfer");
                    notify(`Staged ${droppedPaths.length} dropped item(s)`);
                  })
                  .catch((e) => notify(String(e)));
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
    };
  }, [notify, refreshFilesAndStorage, refreshSnapshot]);

  const dispatchCommand = useCallback(
    async (cmd: CoreCommand): Promise<boolean> => {
      try {
        const res = await desktopApi.dispatch(cmd);
        setSnapshot(res.snapshot);
        setQrSvg(res.qr_svg);
        return true;
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
        return false;
      }
    },
    [notify],
  );

  const stagePaths = useCallback(
    async (paths: string[]) => {
      if (paths.length === 0) return;
      try {
        const res = await desktopApi.stagePaths(paths);
        setSnapshot(res.snapshot);
        setQrSvg(res.qr_svg);
        notify(`Staged ${paths.length} item(s)`);
      } catch (err) {
        notify(err instanceof Error ? err.message : String(err));
      }
    },
    [notify],
  );

  const pickAndStage = useCallback(
    async (folder: boolean, navigateToTransfer = true) => {
      try {
        const paths = await desktopApi.pickPaths(folder);
        if (paths.length > 0) {
          await stagePaths(paths);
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

  const sendStagedToPeer = useCallback(
    async (deviceId: string) => {
      if (!snapshot) return;
      try {
        let itemRefs = snapshot.staged_send_items.map((i) => i.file_id);
        if (itemRefs.length === 0) {
          const picked = await desktopApi.pickPaths(false);
          if (picked.length === 0) return;
          const staged = await desktopApi.stagePaths(picked);
          setSnapshot(staged.snapshot);
          setQrSvg(staged.qr_svg);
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
    [notify, refreshSnapshot, snapshot],
  );

  const copyText = useCallback(
    (value: string, label: string) => {
      navigator.clipboard
        ?.writeText(value)
        .then(() => notify(`${label} copied`))
        .catch(() => notify(`Clipboard unavailable`));
    },
    [notify],
  );

  const handleConsentResponse = useCallback(
    async (transferId: string, decision: ReceiverDecisionChoice) => {
      const ok = await dispatchCommand({
        command: "respond_to_incoming_transfer",
        transfer_id: transferId,
        decision,
      });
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

  const handleCloneDownloads = useCallback(async () => {
    const allPaths = downloads.map((d) => d.path);
    if (allPaths.length > 0) {
      await stagePaths(allPaths);
      setTab("transfer");
    } else {
      await pickAndStage(true);
    }
  }, [downloads, pickAndStage, stagePaths]);

  void systemDarkSeq;
  const theme = resolveDesktopTheme(snapshot?.settings.theme ?? "System");

  useEffect(() => {
    document.body.style.background = theme.bgPage;
    document.body.style.color = theme.textPrimary;
  }, [theme.bgPage, theme.textPrimary]);

  if (!snapshot) {
    return (
      <div
        style={{
          minHeight: "100vh",
          background: theme.bgPage,
          color: theme.textPrimary,
          fontFamily: "system-ui, -apple-system, Segoe UI, sans-serif",
          display: "grid",
          placeItems: "center",
          padding: 24,
        }}
      >
        <div style={{ maxWidth: 460, textAlign: "center" }}>
          <div style={{ fontSize: 24, fontWeight: 800, marginBottom: 8 }}>NexSend Desktop</div>
          <div style={{ fontSize: 13, color: theme.textMuted }}>
            {loadError ?? "Starting local discovery & transport engine..."}
          </div>
        </div>
      </div>
    );
  }

  const navItems: { id: TabId; label: string; icon: string }[] = [
    { id: "start", label: "Home", icon: "⌂" },
    { id: "browse", label: "Files", icon: "▤" },
    { id: "transfer", label: "Transfer", icon: "⇅" },
    { id: "connect", label: "Connect", icon: "∞" },
    { id: "utilities", label: "Settings", icon: "⚙" },
  ];

  const sharedScreenProps = {
    theme,
    snapshot,
    qrSvg,
    searchQuery,
    setSearchQuery,
    selectedPeerId,
    setSelectedPeerId,
    downloads,
    selectedCategory,
    setSelectedCategory,
    storageReport,
    onDispatch: dispatchCommand,
    onOpenModal: setModal,
    onPickAndStage: pickAndStage,
    onStagePaths: stagePaths,
    onSendStagedToPeer: sendStagedToPeer,
    onScanNetwork: handleScanNetwork,
    onCopy: copyText,
    onOpenDownloads: handleOpenDownloads,
    onVaultLockPath: handleVaultLockPath,
    onTrashMovePath: handleTrashMovePath,
    onCloneDownloads: handleCloneDownloads,
    onNotify: notify,
  };

  return (
    <div
      style={{
        minHeight: "100vh",
        background: theme.bgPage,
        color: theme.textPrimary,
        fontFamily: "system-ui, -apple-system, Segoe UI, sans-serif",
        display: "flex",
        flexDirection: "column",
      }}
    >
      {/* Top App Bar */}
      <header
        style={{
          position: "sticky",
          top: 0,
          zIndex: 30,
          background: theme.bgPage,
          borderBottom: `1px solid ${theme.borderSubtle}`,
          padding: "12px 20px",
          display: "flex",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 14,
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <div
            style={{
              width: 34,
              height: 34,
              borderRadius: 11,
              background: theme.brandBlue,
              color: "#FFFFFF",
              display: "grid",
              placeItems: "center",
              fontWeight: 800,
              fontSize: 16,
            }}
          >
            N
          </div>
          <div>
            <div style={{ fontSize: 17, fontWeight: 800, lineHeight: 1.1 }}>NexSend</div>
            <div style={{ fontSize: 11, color: theme.textMuted }}>
              {snapshot.local_ips[0] ?? "127.0.0.1"} • {snapshot.active_transfers.length} active
            </div>
          </div>
        </div>

        <input
          value={searchQuery}
          onChange={(e) => setSearchQuery(e.target.value)}
          placeholder="Search peers or downloaded files..."
          style={{
            flex: 1,
            maxWidth: 380,
            borderRadius: 999,
            border: `1px solid ${theme.borderSubtle}`,
            background: theme.bgCardAlt,
            color: theme.textPrimary,
            padding: "8px 14px",
            fontSize: 13,
            outline: "none",
          }}
        />

        <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
          <button
            onClick={() =>
              setModal({ type: "alias_edit", currentAlias: snapshot.local_profile.display_name })
            }
            style={{
              border: `1px solid ${theme.borderSubtle}`,
              borderRadius: 999,
              background: theme.bgCard,
              color: theme.textPrimary,
              padding: "7px 13px",
              fontSize: 12,
              fontWeight: 700,
              cursor: "pointer",
            }}
          >
            {snapshot.local_profile.display_name}
          </button>
        </div>
      </header>

      {/* Main Content */}
      <main
        style={{
          flex: 1,
          width: "min(980px, 100%)",
          margin: "0 auto",
          padding: "18px 20px 92px",
          boxSizing: "border-box",
        }}
      >
        {tab === "start" && <StartScreen {...sharedScreenProps} />}
        {tab === "browse" && <BrowseScreen {...sharedScreenProps} />}
        {tab === "transfer" && <TransferScreen {...sharedScreenProps} />}
        {tab === "connect" && <CrossPlatformScreen {...sharedScreenProps} />}
        {tab === "utilities" && <UtilitiesScreen {...sharedScreenProps} />}
      </main>

      {/* Bottom 5-Tab Bar */}
      <nav
        style={{
          position: "fixed",
          bottom: 12,
          left: "50%",
          transform: "translateX(-50%)",
          zIndex: 40,
          background: theme.bgCard,
          border: `1px solid ${theme.borderSubtle}`,
          borderRadius: 999,
          padding: "6px 10px",
          display: "flex",
          gap: 6,
          boxShadow: "0 10px 30px rgba(0, 0, 0, 0.14)",
        }}
      >
        {navItems.map((item) => {
          const active = tab === item.id;
          return (
            <button
              key={item.id}
              onClick={() => setTab(item.id)}
              style={{
                border: "none",
                borderRadius: 999,
                padding: "8px 16px",
                background: active ? theme.sandBeige : "transparent",
                color: active ? theme.textPrimary : theme.textMuted,
                fontSize: 12,
                fontWeight: active ? 700 : 600,
                cursor: "pointer",
                display: "flex",
                alignItems: "center",
                gap: 6,
              }}
            >
              <span>{item.icon}</span>
              <span>{item.label}</span>
            </button>
          );
        })}
      </nav>

      {/* Drag-Drop Overlay */}
      {isDragOver && (
        <div
          style={{
            position: "fixed",
            inset: 14,
            zIndex: 95,
            borderRadius: 24,
            border: `2.5px dashed ${theme.brandBlue}`,
            background: theme.isDark ? "rgba(23, 21, 19, 0.86)" : "rgba(251, 248, 243, 0.88)",
            display: "grid",
            placeItems: "center",
            pointerEvents: "none",
          }}
        >
          <div style={{ textAlign: "center" }}>
            <div style={{ fontSize: 22, fontWeight: 800, color: theme.brandBlue }}>
              Drop files or folders to stage
            </div>
            <div style={{ fontSize: 13, color: theme.textMuted, marginTop: 4 }}>
              Items are added to both LAN Transfer Queue and Web Share
            </div>
          </div>
        </div>
      )}

      {/* Toast Feedback */}
      {toast && (
        <div
          style={{
            position: "fixed",
            bottom: 76,
            left: "50%",
            transform: "translateX(-50%)",
            zIndex: 90,
            background: theme.textPrimary,
            color: theme.bgPage,
            borderRadius: 999,
            padding: "9px 18px",
            fontSize: 12,
            fontWeight: 600,
            boxShadow: "0 12px 30px rgba(0, 0, 0, 0.25)",
          }}
        >
          {toast}
        </div>
      )}

      {/* Incoming Consent + SAS Prompt */}
      {incomingQueue.length > 0 && (
        <IncomingConsentModal
          theme={theme}
          prompt={incomingQueue[0]}
          onRespond={handleConsentResponse}
        />
      )}

      {/* Browser Upload Approval Prompt */}
      {browserUploadQueue.length > 0 && (
        <BrowserUploadApprovalModal
          theme={theme}
          request={browserUploadQueue[0]}
          onRespond={handleBrowserUploadResponse}
        />
      )}

      {/* Incoming Text Note */}
      {incomingText && (
        <IncomingTextModal
          theme={theme}
          data={incomingText}
          onClose={() => setIncomingText(null)}
          onCopy={(txt) => copyText(txt, "Note text")}
        />
      )}

      {/* Utility Modals */}
      <UtilityModals
        modal={modal}
        theme={theme}
        snapshot={snapshot}
        qrSvg={qrSvg}
        downloads={downloads}
        storageReport={storageReport}
        vaultStatus={vaultStatus}
        vaultItems={vaultItems}
        trashItems={trashItems}
        firewallCommand={firewallCommand}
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
            return true;
          } catch (err) {
            notify(err instanceof Error ? err.message : String(err));
            return false;
          }
        }}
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
        onZipCreate={async (archiveName) => {
          try {
            let paths = snapshot.staged_send_items.map((i) => i.file_id);
            if (paths.length === 0) {
              paths = await desktopApi.pickPaths(false);
            }
            if (paths.length === 0) return;
            const out = await desktopApi.zipCreate(paths, archiveName);
            void refreshFilesAndStorage();
            notify(`Created archive: ${out}`);
            setModal(null);
          } catch (err) {
            notify(err instanceof Error ? err.message : String(err));
          }
        }}
        onZipExtract={async () => {
          try {
            const picked = await desktopApi.pickPaths(false);
            if (!picked[0]) return;
            const extracted = await desktopApi.zipExtract(picked[0]);
            void refreshFilesAndStorage();
            notify(`Extracted ${extracted.length} entry(ies) safely`);
            setModal(null);
          } catch (err) {
            notify(err instanceof Error ? err.message : String(err));
          }
        }}
        onCleanJunk={async () => {
          try {
            const removed = await desktopApi.cleanJunkFiles();
            void refreshFilesAndStorage();
            notify(`Cleaned ${removed} bytes of junk/partial files`);
          } catch (err) {
            notify(err instanceof Error ? err.message : String(err));
          }
        }}
        onCopy={copyText}
      />
    </div>
  );
}
