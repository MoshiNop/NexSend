import React, { useEffect, useId, useRef, useState } from "react";
import jsQR from "jsqr";
import {
  BrowserUploadRequest,
  BrowserVisitorRequest,
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  DiagnosticReport,
  DiscoveredDevice,
  IncomingTransferPrompt,
  LocalSendPinPrompt,
  ReceiverDecisionChoice,
  SasPairingPrompt,
  TrashItem,
  VaultItem,
  desktopApi,
} from "../bridge";
import { DesktopTheme, UI, formatBytes } from "../theme";
import { LucideX } from "./LucideIcons";
import {
  buildIncomingTransferResponseCommand,
  parseQrConnectPayload,
  resolveThumbnailDataUrl,
} from "../utils/transferHelpers";
import { SegmentedCodeStrip } from "./ShowcaseArtwork";
import { countOf } from "./screens/shared";

export type ActiveModal =
  | null
  | { type: "manual_connect" }
  | { type: "qr_connect" }
  | { type: "send_text"; preselectedDeviceId?: string; initialText?: string }
  | { type: "alias_edit"; currentAlias: string }
  | { type: "vault" }
  | { type: "trash" }
  | { type: "lan_config" }
  | { type: "pairdrop_settings" }
  | { type: "quickshare_code" }
  | { type: "diagnostics" };

const openModalStack: symbol[] = [];

export interface IncomingTextModalState {
  senderName: string;
  textContent: string;
  savedPath: string | null;
}

export function QrSvgPreview({
  svg,
  size = 176,
  alt = "NexSend Pairing QR Code",
  emptyText = "QR unavailable",
}: {
  svg: string;
  size?: number;
  alt?: string;
  emptyText?: string;
}) {
  if (!svg) {
    return (
      <div
        style={{
          width: size,
          height: size,
          borderRadius: UI.radiusPanel,
          display: "grid",
          placeItems: "center",
          background: "#FFFFFF",
          color: "#524E48",
          fontSize: 13,
        }}
      >
        {emptyText}
      </div>
    );
  }
  const src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
  return (
    <img
      src={src}
      alt={alt}
      style={{
        width: size,
        height: size,
        borderRadius: UI.radiusPanel,
        background: "#FFFFFF",
        padding: 8,
        boxSizing: "border-box",
        imageRendering: "pixelated",
      }}
    />
  );
}

interface ModalShellProps {
  theme: DesktopTheme;
  title: string;
  subtitle?: string;
  onClose?: () => void;
  dismissOnBackdropClick?: boolean;
  closeOnEscape?: boolean;
  showCloseButton?: boolean;
  children: React.ReactNode;
}

function ModalShell({
  theme,
  title,
  subtitle,
  onClose,
  dismissOnBackdropClick = true,
  closeOnEscape = true,
  showCloseButton = true,
  children,
}: ModalShellProps) {
  const modalTokenRef = useRef<symbol>(Symbol("ns-modal"));
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const previousFocusRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const token = modalTokenRef.current;
    openModalStack.push(token);
    previousFocusRef.current = document.activeElement as HTMLElement | null;

    const raf = window.requestAnimationFrame(() => {
      const root = dialogRef.current;
      if (!root) return;
      const autofocused = root.querySelector<HTMLElement>(
        'input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button:not([disabled])',
      );
      (autofocused ?? root).focus();
    });

    return () => {
      window.cancelAnimationFrame(raf);
      const idx = openModalStack.lastIndexOf(token);
      if (idx >= 0) openModalStack.splice(idx, 1);
      previousFocusRef.current?.focus?.();
    };
  }, []);

  useEffect(() => {
    const token = modalTokenRef.current;
    const onKey = (e: KeyboardEvent) => {
      if (openModalStack[openModalStack.length - 1] !== token) return;
      if (e.key === "Escape") {
        if (closeOnEscape && onClose) {
          e.preventDefault();
          onClose();
        }
        return;
      }
      if (e.key === "Tab" && dialogRef.current) {
        const focusables = Array.from(
          dialogRef.current.querySelectorAll<HTMLElement>(
            'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [href], [tabindex]:not([tabindex="-1"])',
          ),
        );
        if (focusables.length === 0) {
          e.preventDefault();
          dialogRef.current.focus();
          return;
        }
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        const active = document.activeElement as HTMLElement | null;
        const isInside = active ? dialogRef.current.contains(active) : false;
        if (active === dialogRef.current || !isInside) {
          e.preventDefault();
          (e.shiftKey ? last : first).focus();
        } else if (e.shiftKey && active === first) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && active === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [closeOnEscape, onClose]);

  const titleId = useId();

  return (
    <div
      className="ns-fade-in"
      style={{
        position: "fixed",
        inset: 0,
        zIndex: 80,
        background: theme.isDark ? "rgba(0, 0, 0, 0.66)" : "rgba(20, 20, 18, 0.42)",
        display: "grid",
        placeItems: "center",
        padding: 20,
      }}
      onClick={dismissOnBackdropClick && onClose ? onClose : undefined}
    >
      <div
        ref={dialogRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
        className="ns-modal-pop"
        style={{
          width: "min(550px, 100%)",
          maxHeight: "86vh",
          overflowY: "auto",
          background: theme.bgCard,
          color: theme.textPrimary,
          borderRadius: 30,
          border: `1px solid ${theme.borderSubtle}`,
          boxShadow: theme.shadowOverlay,
          padding: 26,
          display: "flex",
          flexDirection: "column",
          gap: 18,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: "flex", alignItems: "flex-start", justifyContent: "space-between", gap: 12 }}>
          <div>
            <h2 id={titleId} style={{ margin: 0, fontSize: 30, fontWeight: 400, letterSpacing: "-0.04em", lineHeight: 1.05 }}>
              {title}
            </h2>
            {subtitle && (
              <div style={{ fontSize: 13.5, fontWeight: 400, color: theme.textMuted, marginTop: 8, lineHeight: 1.5 }}>
                {subtitle}
              </div>
            )}
          </div>
          {showCloseButton && onClose && (
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              onClick={onClose}
              aria-label="Close dialog"
              title="Close"
              style={{
                border: `1px solid ${theme.borderSubtle}`,
                background: theme.bgCard,
                color: theme.textPrimary,
                boxShadow: theme.shadowCard,
                borderRadius: "50%",
                width: 40,
                height: 40,
                padding: 0,
                display: "grid",
                placeItems: "center",
                flexShrink: 0,
                cursor: "pointer",
              }}
            >
              <LucideX size={16} />
            </button>
          )}
        </div>
        {children}
      </div>
    </div>
  );
}

function pillButtonStyle(
  theme: DesktopTheme,
  variant: "primary" | "secondary" | "danger" = "secondary",
  disabled = false,
): React.CSSProperties {
  const map = {
    primary: { bg: theme.accentSolid, fg: theme.onAccent, border: "transparent" },
    secondary: { bg: theme.bgCard, fg: theme.textPrimary, border: theme.borderSubtle },
    danger: { bg: theme.bgCard, fg: theme.dangerText, border: theme.borderSubtle },
  }[variant];
  return {
    border: `1px solid ${map.border}`,
    borderRadius: UI.radiusButton,
    minHeight: 44,
    padding: "0 22px",
    fontSize: 14,
    fontWeight: 400,
    background: map.bg,
    color: map.fg,
    boxShadow: variant === "primary" ? "none" : theme.shadowCard,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.5 : 1,
  };
}

function inputStyle(theme: DesktopTheme): React.CSSProperties {
  return {
    width: "100%",
    boxSizing: "border-box",
    borderRadius: UI.radiusControl,
    border: `1px solid ${theme.outline}`,
    background: theme.isDark ? theme.bgCardAlt : theme.bgCard,
    color: theme.textPrimary,
    minHeight: 46,
    padding: "10px 16px",
    fontSize: 14,
    fontWeight: 400,
  };
}

function InlineError({ theme, message }: { theme: DesktopTheme; message: string | null }) {
  if (!message) return null;
  return (
    <div
      role="alert"
      style={{
        background: theme.dangerBg,
        color: theme.dangerText,
        borderRadius: UI.radiusControl,
        padding: "10px 14px",
        fontSize: 13,
        fontWeight: 500,
      }}
    >
      {message}
    </div>
  );
}

export function LocalSendPinModal({
  theme,
  prompt,
  onRespond,
}: {
  theme: DesktopTheme;
  prompt: LocalSendPinPrompt;
  onRespond: (transferId: string, pin: string | null) => void;
}) {
  const [pinDraft, setPinDraft] = useState("");
  const [showPin, setShowPin] = useState(false);

  useEffect(() => {
    setPinDraft("");
  }, [prompt.transfer_id, prompt.invalid_attempt]);

  return (
    <ModalShell
      theme={theme}
      title={`LocalSend PIN for ${prompt.peer_display_name}`}
      subtitle="The receiving LocalSend device requested a PIN before accepting this transfer."
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      {prompt.invalid_attempt && (
        <InlineError
          theme={theme}
          message="Incorrect PIN rejected by receiver. Enter the PIN shown on the receiving device."
        />
      )}
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const trimmed = pinDraft.trim();
          if (!trimmed) return;
          onRespond(prompt.transfer_id, trimmed);
        }}
        style={{ display: "flex", flexDirection: "column", gap: 12 }}
      >
        <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
          <input
            type={showPin ? "text" : "password"}
            autoComplete="off"
            className="ns-input"
            aria-label="LocalSend receiver PIN"
            placeholder="Enter receiver PIN"
            value={pinDraft}
            onChange={(e) => setPinDraft(e.target.value.slice(0, 32))}
            style={inputStyle(theme)}
          />
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => setShowPin((v) => !v)}
          >
            {showPin ? "Hide" : "Show"}
          </button>
        </div>
        <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "danger")}
            onClick={() => onRespond(prompt.transfer_id, null)}
          >
            Cancel Transfer
          </button>
          <button
            type="submit"
            className="ns-modal-btn ns-pressable"
            disabled={!pinDraft.trim()}
            style={pillButtonStyle(theme, "primary", !pinDraft.trim())}
          >
            Send PIN
          </button>
        </div>
      </form>
    </ModalShell>
  );
}

export function SasPairingVerificationModal({
  theme,
  prompt,
  onRespond,
}: {
  theme: DesktopTheme;
  prompt: SasPairingPrompt;
  onRespond: (deviceId: string, confirmed: boolean, trustDevice: boolean) => void;
}) {
  return (
    <ModalShell
      theme={theme}
      title={`Verify Security Code for ${prompt.peer_profile.display_name}`}
      subtitle="Compare this 6-digit code and 4 emojis with the other device before transferring."
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      <div
        style={{
          background: theme.brandBlueSoft,
          border: `1px solid ${theme.borderSubtle}`,
          borderRadius: UI.radiusPanel,
          padding: 16,
          display: "flex",
          flexDirection: "column",
          gap: 10,
        }}
      >
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
          <div style={{ fontSize: 12.5, fontWeight: 500, color: theme.accentText }}>
            Security verification code
          </div>
          <div style={{ fontSize: 22 }}>{prompt.sas.emojis.join(" ")}</div>
        </div>
        <div style={{ display: "flex", justifyContent: "center" }}>
          <SegmentedCodeStrip code={prompt.sas.digits} dark={theme.isDark} />
        </div>
      </div>

      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
        <button
          style={pillButtonStyle(theme, "danger")}
          onClick={() => onRespond(prompt.peer_profile.device_id, false, false)}
        >
          Mismatch / Cancel
        </button>
        <button
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => onRespond(prompt.peer_profile.device_id, true, false)}
        >
          Confirm Once
        </button>
        <button
          style={pillButtonStyle(theme, "primary")}
          onClick={() => onRespond(prompt.peer_profile.device_id, true, true)}
        >
          Confirm & Trust Device
        </button>
      </div>
    </ModalShell>
  );
}

export function IncomingConsentModal({
  theme,
  prompt,
  defaultDownloadDir = "Downloads/NexSend",
  freeBytes,
  initialShowAllFiles = false,
  onPickOverrideFolder,
  onRespondCommand,
  onRespond,
}: {
  theme: DesktopTheme;
  prompt: IncomingTransferPrompt;
  defaultDownloadDir?: string;
  freeBytes?: number;
  initialShowAllFiles?: boolean;
  onPickOverrideFolder?: () => Promise<string | null>;
  onRespondCommand?: (transferId: string, cmd: CoreCommand) => void;
  onRespond?: (transferId: string, decision: ReceiverDecisionChoice) => void;
}) {
  const [showAllFiles, setShowAllFiles] = useState(initialShowAllFiles);
  const [selectedIds, setSelectedIds] = useState<string[]>(() => prompt.items.map((i) => i.file_id));
  const [overrideSaveDir, setOverrideSaveDir] = useState<string | null>(null);

  useEffect(() => {
    setShowAllFiles(initialShowAllFiles);
    setSelectedIds(prompt.items.map((i) => i.file_id));
    setOverrideSaveDir(null);
  }, [prompt.transfer_id, prompt.items, initialShowAllFiles]);

  const allFileIds = prompt.items.map((i) => i.file_id);
  const selectedSet = new Set(selectedIds);
  const selectedBytes = prompt.items
    .filter((i) => selectedSet.has(i.file_id))
    .reduce((acc, i) => acc + i.size_bytes, 0);
  const hasExecutable = prompt.items.some((i) => i.is_executable_warning);
  const visibleItems = showAllFiles ? prompt.items : prompt.items.slice(0, 15);
  const hiddenCount = Math.max(0, prompt.items.length - 15);
  const canAccept = prompt.items.length === 0 || selectedIds.length > 0;
  const effectiveSaveDir = overrideSaveDir ?? defaultDownloadDir;

  const toggleItemChecked = (fileId: string) => {
    setSelectedIds((prev) =>
      prev.includes(fileId) ? prev.filter((id) => id !== fileId) : [...prev, fileId],
    );
  };

  const handleChooseCustomFolder = async () => {
    try {
      const picked = onPickOverrideFolder
        ? await onPickOverrideFolder()
        : ((await desktopApi.pickPaths(true))[0] ?? null);
      if (picked && picked.trim()) {
        setOverrideSaveDir(picked.trim());
      }
    } catch {
      // User cancelled native folder dialog or unavailable outside Tauri
    }
  };

  const dispatchDecision = (decision: ReceiverDecisionChoice) => {
    const cmd = buildIncomingTransferResponseCommand({
      transferId: prompt.transfer_id,
      decision,
      allFileIds,
      acceptedFileIds: selectedIds,
      overrideSaveDir,
    });
    if (onRespondCommand) {
      onRespondCommand(prompt.transfer_id, cmd);
    } else if (onRespond) {
      onRespond(prompt.transfer_id, decision);
    }
  };

  return (
    <ModalShell
      theme={theme}
      title={`Incoming Transfer from ${prompt.sender.display_name}`}
      subtitle={`${countOf(prompt.items.length, "file")} • ${formatBytes(prompt.total_bytes)}`}
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      {prompt.sas && (
        <div
          style={{
            background: theme.brandBlueSoft,
            border: `1px solid ${theme.borderSubtle}`,
            borderRadius: UI.radiusPanel,
            padding: 14,
            display: "flex",
            flexDirection: "column",
            gap: 8,
          }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <div style={{ fontSize: 12.5, fontWeight: 500, color: theme.accentText }}>
              Security verification code
            </div>
            <div style={{ fontSize: 20 }}>{prompt.sas.emojis.join(" ").trim()}</div>
          </div>
          <SegmentedCodeStrip code={prompt.sas.digits} dark={theme.isDark} />
        </div>
      )}

      {prompt.text_preview && (
        <div
          style={{
            background: theme.bgCardAlt,
            borderRadius: UI.radiusControl,
            padding: 12,
            fontSize: 13,
            whiteSpace: "pre-wrap",
          }}
        >
          {prompt.text_preview}
        </div>
      )}

      {hasExecutable && (
        <div
          role="alert"
          style={{
            background: theme.dangerBg,
            color: theme.dangerText,
            borderRadius: UI.radiusControl,
            padding: "9px 12px",
            fontSize: 13,
            fontWeight: 500,
          }}
        >
          ⚠ Security warning: one or more files look executable or installable. Only accept from trusted peers.
        </div>
      )}

      {/* Destination Folder Override Bar */}
      <div
        style={{
          background: theme.bgCardAlt,
          borderRadius: UI.radiusPanel,
          padding: "9px 12px",
          display: "flex",
          justifyContent: "space-between",
          alignItems: "center",
          gap: 10,
          flexWrap: "wrap",
        }}
      >
        <div style={{ minWidth: 0, flex: "1 1 200px" }}>
          <div style={{ fontSize: 12.5, fontWeight: 500, color: theme.textMuted }}>
            Save destination {overrideSaveDir ? "(Custom for this transfer)" : ""}
            {freeBytes !== undefined && freeBytes > 0 ? ` • ${formatBytes(freeBytes)} free` : ""}
          </div>
          <div
            style={{
              fontSize: 13,
              fontWeight: 500,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
              marginTop: 2,
            }}
            title={effectiveSaveDir}
          >
            {effectiveSaveDir}
          </div>
        </div>
        <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
          {overrideSaveDir && (
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "secondary")}
              onClick={() => setOverrideSaveDir(null)}
            >
              Reset
            </button>
          )}
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => void handleChooseCustomFolder()}
          >
            Change Folder...
          </button>
        </div>
      </div>

      {prompt.items.length > 1 && (
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", fontSize: 12 }}>
          <span style={{ color: theme.textMuted, fontWeight: 400 }}>
            {selectedIds.length} of {countOf(prompt.items.length, "file")} selected ({formatBytes(selectedBytes)})
          </span>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={{
              border: "none",
              background: "transparent",
              color: theme.accentText,
              fontWeight: 500,
              fontSize: 13,
              cursor: "pointer",
              padding: "2px 4px",
            }}
            onClick={() =>
              setSelectedIds(selectedIds.length === prompt.items.length ? [] : allFileIds)
            }
          >
            {selectedIds.length === prompt.items.length ? "Deselect All" : "Select All"}
          </button>
        </div>
      )}

      <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 220, overflowY: "auto" }}>
        {visibleItems.map((item) => {
          const checked = selectedSet.has(item.file_id);
          const thumbSrc = resolveThumbnailDataUrl(item.thumbnail_base64, item.mime_type);
          return (
            <label
              key={item.file_id}
              style={{
                display: "flex",
                alignItems: "center",
                justifyContent: "space-between",
                background: theme.bgCardAlt,
                border: item.is_executable_warning
                  ? `1px solid ${theme.dangerText}`
                  : "1px solid transparent",
                borderRadius: UI.radiusControl,
                minHeight: 48,
                padding: "8px 14px",
                fontSize: 13.5,
                gap: 10,
                cursor: "pointer",
                opacity: checked ? 1 : 0.62,
              }}
            >
              <div style={{ display: "flex", alignItems: "center", gap: 9, minWidth: 0, flex: 1 }}>
                <input
                  type="checkbox"
                  checked={checked}
                  onChange={() => toggleItemChecked(item.file_id)}
                  aria-label={`Accept ${item.relative_path}`}
                />
                {thumbSrc && (
                  <img
                    src={thumbSrc}
                    alt={`Preview of ${item.relative_path}`}
                    width={38}
                    height={38}
                    style={{
                      width: 38,
                      height: 38,
                      borderRadius: UI.radiusPanel,
                      objectFit: "cover",
                      flexShrink: 0,
                      border: `1px solid ${theme.borderSubtle}`,
                    }}
                  />
                )}
                <div style={{ minWidth: 0, flex: 1 }}>
                  <div
                    style={{
                      fontWeight: 500,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                    }}
                  >
                    {item.relative_path}
                  </div>
                  {item.is_executable_warning && (
                    <span
                      style={{
                        display: "inline-block",
                        marginTop: 2,
                        padding: "1px 7px",
                        borderRadius: UI.radiusChip,
                        background: theme.dangerBg,
                        color: theme.dangerText,
                        fontSize: 12.5,
                        fontWeight: 500,
                      }}
                    >
                      ⚠ Executable Warning
                    </span>
                  )}
                </div>
              </div>
              <span style={{ color: theme.textMuted, flexShrink: 0 }}>{formatBytes(item.size_bytes)}</span>
            </label>
          );
        })}
      </div>

      {prompt.items.length > 15 && (
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => setShowAllFiles((v) => !v)}
        >
          {showAllFiles
            ? "Collapse file list"
            : `Show all ${prompt.items.length} files (+${hiddenCount} more)`}
        </button>
      )}

      {!canAccept && (
        <div style={{ fontSize: 12.5, color: theme.dangerText, fontWeight: 400 }}>
          Select at least one file to accept, or click Decline.
        </div>
      )}

      <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "flex-end", marginTop: 4 }}>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "danger")}
          onClick={() => dispatchDecision("Decline")}
        >
          Decline
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "secondary", !canAccept)}
          disabled={!canAccept}
          onClick={() => dispatchDecision("AlwaysAcceptFromDevice")}
        >
          Always Trust
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "primary", !canAccept)}
          disabled={!canAccept}
          onClick={() => dispatchDecision("Accept")}
        >
          {overrideSaveDir || selectedIds.length < prompt.items.length
            ? `Accept (${selectedIds.length})`
            : "Accept"}
        </button>
      </div>
    </ModalShell>
  );
}

export function BrowserUploadApprovalModal({
  theme,
  request,
  onRespond,
}: {
  theme: DesktopTheme;
  request: BrowserUploadRequest;
  onRespond: (requestId: string, approve: boolean, trustSession: boolean) => void;
}) {
  return (
    <ModalShell
      theme={theme}
      title={`Browser Upload from ${request.visitor_label}`}
      subtitle={`${countOf(request.file_names.length, "file")} • ${formatBytes(request.total_bytes)}`}
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 160, overflowY: "auto" }}>
        {request.file_names.map((name, idx) => (
          <div
            key={`${name}-${idx}`}
            style={{
              background: theme.bgCardAlt,
              borderRadius: UI.radiusChip,
              padding: "8px 11px",
              fontSize: 13,
              fontWeight: 400,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
            }}
          >
            {name}
          </div>
        ))}
      </div>

      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "danger")}
          onClick={() => onRespond(request.request_id, false, false)}
        >
          Decline
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => onRespond(request.request_id, true, false)}
        >
          Allow Once
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "primary")}
          onClick={() => onRespond(request.request_id, true, true)}
        >
          Allow & Trust
        </button>
      </div>
    </ModalShell>
  );
}

export function BrowserVisitorApprovalModal({
  theme,
  request,
  onRespond,
}: {
  theme: DesktopTheme;
  request: BrowserVisitorRequest;
  onRespond: (requestId: string, approve: boolean, trustSession: boolean) => void;
}) {
  return (
    <ModalShell
      theme={theme}
      title="Approve Browser Access"
      subtitle={`${request.visitor_label} is opening your Web Share portal`}
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      <div
        style={{
          background: theme.bgCardAlt,
          borderRadius: UI.radiusControl,
          padding: "10px 12px",
          fontSize: 13,
          color: theme.textMuted,
          lineHeight: 1.45,
        }}
      >
        Choose <b>Allow Once</b> for this page request only, or <b>Allow & Trust</b> to keep this browser session approved for 30 minutes.
      </div>

      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "danger")}
          onClick={() => onRespond(request.request_id, false, false)}
        >
          Decline
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => onRespond(request.request_id, true, false)}
        >
          Allow Once
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "primary")}
          onClick={() => onRespond(request.request_id, true, true)}
        >
          Allow & Trust
        </button>
      </div>
    </ModalShell>
  );
}

export function IncomingTextModal({
  theme,
  data,
  onClose,
  onCopy,
}: {
  theme: DesktopTheme;
  data: IncomingTextModalState;
  onClose: () => void;
  onCopy: (text: string) => void;
}) {
  return (
    <ModalShell
      theme={theme}
      title={`Note from ${data.senderName}`}
      subtitle={data.savedPath ? `Saved to ${data.savedPath}` : "Received via NexSend"}
      onClose={onClose}
    >
      <div
        style={{
          background: theme.bgCardAlt,
          borderRadius: UI.radiusPanel,
          padding: 14,
          fontSize: 13,
          lineHeight: 1.5,
          whiteSpace: "pre-wrap",
          wordBreak: "break-word",
          maxHeight: 260,
          overflowY: "auto",
        }}
      >
        {data.textContent}
      </div>
      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
        <button style={pillButtonStyle(theme, "primary")} onClick={() => onCopy(data.textContent)}>
          Copy Text
        </button>
      </div>
    </ModalShell>
  );
}

export function CloseConfirmationModal({
  theme,
  onHideToTray,
  onCancel,
  onQuitNow,
}: {
  theme: DesktopTheme;
  onHideToTray: () => void;
  onCancel: () => void;
  onQuitNow: () => void;
}) {
  return (
    <ModalShell
      theme={theme}
      title="Active Transfers or Web Share Running"
      subtitle="Closing now will interrupt active transfers or stop your Web Share portal."
      onClose={onCancel}
      dismissOnBackdropClick={false}
      closeOnEscape={true}
      showCloseButton={true}
    >
      <div style={{ fontSize: 13, color: theme.textMuted, lineHeight: 1.5 }}>
        Choose <b>Keep Running in Tray</b> to continue sharing in the background, or quit NexSend immediately.
      </div>
      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "secondary")}
          onClick={onCancel}
        >
          Stay Open
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "primary")}
          onClick={onHideToTray}
        >
          Keep Running in Tray
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, "danger")}
          onClick={onQuitNow}
        >
          Quit Anyway
        </button>
      </div>
    </ModalShell>
  );
}

export interface UtilityModalsProps {
  modal: ActiveModal;
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  qrSvg: string;
  pairingQrSvg: string;
  quickShareQrSvg?: string;
  pairingUri: string;
  downloads: DesktopFileEntry[];
  storageReport: DesktopStorageReport | null;
  vaultStatus: { initialized: boolean; unlocked: boolean };
  vaultItems: VaultItem[];
  trashItems: TrashItem[];
  firewallCommand: string;
  diagnosticReport: DiagnosticReport | null;
  diagnosticLoading: boolean;
  onClose: () => void;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onSendText: (targetDeviceId: string, text: string) => Promise<boolean>;
  onVaultUnlock: (pin: string) => Promise<{ ok: boolean; error?: string }>;
  onVaultLockVault: () => Promise<void>;
  onVaultLockPick: () => Promise<void>;
  onVaultLockPath: (path: string) => Promise<void>;
  onVaultRestore: (id: string) => Promise<void>;
  onTrashRestore: (id: string) => Promise<void>;
  onTrashEmpty: () => Promise<void>;
  onRunDiagnostics: () => Promise<void>;
  onCopy: (value: string, label: string) => void;
}

function parsePort(raw: string, label: string): { ok: true; value: number } | { ok: false; error: string } {
  const n = Number(raw.trim());
  if (!Number.isInteger(n) || n < 1 || n > 65535) {
    return { ok: false, error: `${label} must be a valid port (1–65535).` };
  }
  return { ok: true, value: n };
}

export function UtilityModals(props: UtilityModalsProps) {
  const { modal, theme, snapshot, pairingQrSvg, pairingUri } = props;
  const [manualIp, setManualIp] = useState("");
  const [manualPort, setManualPort] = useState(String(snapshot.settings.transfer_port || 53319));
  const [manualCode, setManualCode] = useState("");
  const [aliasInput, setAliasInput] = useState(snapshot.local_profile.display_name);
  const [textTargetId, setTextTargetId] = useState<string>(snapshot.nearby_devices[0]?.profile.device_id ?? "");
  const [textBody, setTextBody] = useState("");
  const [vaultPin, setVaultPin] = useState("");
  const [vaultConfirmPin, setVaultConfirmPin] = useState("");
  const [showVaultPin, setShowVaultPin] = useState(false);
  const [pendingVaultLock, setPendingVaultLock] = useState<{ path: string; name: string } | null>(null);
  const [confirmTrashEmpty, setConfirmTrashEmpty] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);

  const [multicastAddr, setMulticastAddr] = useState(snapshot.settings.multicast_address);
  const [discPort, setDiscPort] = useState(String(snapshot.settings.discovery_port));
  const [xferPort, setXferPort] = useState(String(snapshot.settings.transfer_port));
  const [webPort, setWebPort] = useState(String(snapshot.settings.browser_share_port));
  const [ignoreVpn, setIgnoreVpn] = useState(snapshot.settings.ignore_virtual_vpn_interfaces);
  const [pairDropUrlInput, setPairDropUrlInput] = useState(
    snapshot.settings.pairdrop_server_url ?? "https://pairdrop.net",
  );
  const [pdPairKeyInput, setPdPairKeyInput] = useState("");
  const [pdPublicRoomInput, setPdPublicRoomInput] = useState("");

  const snapshotRef = useRef(snapshot);
  snapshotRef.current = snapshot;
  const modalType = modal?.type ?? null;
  const modalAlias = modal?.type === "alias_edit" ? modal.currentAlias : undefined;
  const modalPreselectedPeer = modal?.type === "send_text" ? modal.preselectedDeviceId : undefined;
  const modalInitialText = modal?.type === "send_text" ? modal.initialText : undefined;

  useEffect(() => {
    setFormError(null);
    setConfirmTrashEmpty(false);
    setPendingVaultLock(null);
    if (!modalType) return;
    const cur = snapshotRef.current;
    if (modalType === "alias_edit") {
      setAliasInput(modalAlias || cur.local_profile.display_name);
    } else if (modalType === "manual_connect" || modalType === "qr_connect") {
      setManualPort(String(cur.settings.transfer_port || 53319));
      setManualCode("");
    } else if (modalType === "send_text") {
      setTextTargetId(modalPreselectedPeer ?? cur.nearby_devices[0]?.profile.device_id ?? "");
      if (modalInitialText !== undefined) {
        setTextBody(modalInitialText);
      }
    } else if (modalType === "lan_config") {
      setMulticastAddr(cur.settings.multicast_address);
      setDiscPort(String(cur.settings.discovery_port));
      setXferPort(String(cur.settings.transfer_port));
      setWebPort(String(cur.settings.browser_share_port));
      setIgnoreVpn(cur.settings.ignore_virtual_vpn_interfaces);
    } else if (modalType === "pairdrop_settings") {
      setPairDropUrlInput(cur.settings.pairdrop_server_url ?? "https://pairdrop.net");
      setPdPairKeyInput("");
      setPdPublicRoomInput("");
    } else if (modalType === "vault") {
      setVaultPin("");
      setVaultConfirmPin("");
      setShowVaultPin(false);
    }
  }, [modalType, modalAlias, modalPreselectedPeer, modalInitialText]);

  if (!modal) return null;

  if (modal.type === "alias_edit") {
    return (
      <ModalShell theme={theme} title="Rename this device" subtitle="The name other devices see" onClose={props.onClose}>
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!aliasInput.trim()) {
              setFormError("Type a name.");
              return;
            }
            const ok = await props.onDispatch({ command: "set_device_alias", alias: aliasInput.trim() });
            if (ok) props.onClose();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 12 }}
        >
          <input
            className="ns-input"
            style={inputStyle(theme)}
            value={aliasInput}
            onChange={(e) => {
              setFormError(null);
              setAliasInput(e.target.value);
            }}
            placeholder="Device name"
            aria-label="Device name"
          />
          <InlineError theme={theme} message={formError} />
          <div style={{ display: "flex", justifyContent: "space-between", gap: 8 }}>
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "secondary")}
              onClick={async () => {
                const ok = await props.onDispatch({ command: "generate_random_alias" });
                if (ok) props.onClose();
              }}
            >
              Suggest a name
            </button>
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Save
            </button>
          </div>
        </form>
      </ModalShell>
    );
  }

  if (modal.type === "manual_connect") {
    return (
      <ModalShell
        theme={theme}
        title="Add a device"
        subtitle="With the code it shows, or with its address"
        onClose={props.onClose}
      >
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            const parsed = parseQrConnectPayload(manualCode);
            if (parsed.kind === "empty") {
              setFormError("Type the code of the other device.");
              return;
            }
            const effectiveCode = parsed.kind === "native_pair" ? parsed.code : manualCode.trim();
            const ok = await props.onDispatch({ command: "connect_by_manual_code", code: effectiveCode });
            if (ok) props.onClose();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 8 }}
        >
          <div style={{ fontSize: 13, fontWeight: 500, color: theme.accentText }}>With a code</div>
          <div style={{ display: "flex", gap: 8 }}>
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualCode}
              onChange={(e) => {
                setFormError(null);
                setManualCode(e.target.value);
              }}
              placeholder="Code or pairing link"
              aria-label="Pairing code"
            />
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Connect
            </button>
          </div>
        </form>

        <div style={{ height: 1, background: theme.borderSubtle, margin: "4px 0" }} />

        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!manualIp.trim()) {
              setFormError("Type the address of the other device.");
              return;
            }
            const p = parsePort(manualPort, "Port");
            if (!p.ok) {
              setFormError(p.error);
              return;
            }
            const ok = await props.onDispatch({
              command: "add_manual_peer",
              ip_address: manualIp.trim(),
              port: p.value,
              alias: null,
              is_favorite: false,
            });
            if (ok) props.onClose();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 8 }}
        >
          <div style={{ fontSize: 13, fontWeight: 500, color: theme.accentText }}>With an IP address and port</div>
          <div className="ns-ip-port-grid">
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualIp}
              onChange={(e) => {
                setFormError(null);
                setManualIp(e.target.value);
              }}
              placeholder="192.168.1.42"
              aria-label="IP address"
            />
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualPort}
              onChange={(e) => {
                setFormError(null);
                setManualPort(e.target.value);
              }}
              placeholder="53319"
              aria-label="Port"
            />
          </div>
          <InlineError theme={theme} message={formError} />
          <button
            type="submit"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary")}
          >
            Add device
          </button>
        </form>
      </ModalShell>
    );
  }

  if (modal.type === "qr_connect") {
    return (
      <QrConnectModal
        theme={theme}
        snapshot={snapshot}
        pairingQrSvg={pairingQrSvg}
        pairingUri={pairingUri}
        onDispatch={props.onDispatch}
        onCopy={props.onCopy}
        onClose={props.onClose}
      />
    );
  }

  if (modal.type === "send_text") {
    const peers: DiscoveredDevice[] = snapshot.nearby_devices;
    const chosenId = textTargetId || peers[0]?.profile.device_id || "";
    const submitText = async () => {
      if (!chosenId) {
        setFormError("Choose a device first.");
        return;
      }
      if (!textBody.trim()) {
        setFormError("Enter text or a URL to send.");
        return;
      }
      const ok = await props.onSendText(chosenId, textBody.trim());
      if (ok) {
        setTextBody("");
        props.onClose();
      }
    };
    return (
      <ModalShell theme={theme} title="Send text or a link" subtitle="It opens on the other device right away" onClose={props.onClose}>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitText();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 10 }}
        >
          {peers.length === 0 ? (
            <div style={{ fontSize: 13, color: theme.textMuted }}>
              No devices found yet. Open NexSend on the other device, on the same network.
            </div>
          ) : (
            <select
              className="ns-select ns-input"
              style={inputStyle(theme)}
              value={chosenId}
              onChange={(e) => setTextTargetId(e.target.value)}
              aria-label="Target device"
            >
              {peers.map((p) => (
                <option key={p.profile.device_id} value={p.profile.device_id}>
                  {p.profile.display_name} ({p.endpoints[0]?.address ?? p.profile.platform})
                </option>
              ))}
            </select>
          )}
          <textarea
            className="ns-input"
            style={{ ...inputStyle(theme), minHeight: 110, resize: "vertical", fontFamily: "inherit" }}
            placeholder="Type or paste text or a link"
            aria-label="Text or URL to send"
            value={textBody}
            onChange={(e) => {
              setFormError(null);
              setTextBody(e.target.value);
            }}
          />
          <InlineError theme={theme} message={formError} />
          <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary", !chosenId || !textBody.trim())}
              disabled={!chosenId || !textBody.trim()}
            >
              Send
            </button>
          </div>
        </form>
      </ModalShell>
    );
  }

  if (modal.type === "vault") {
    const handleUnlockSubmit = async () => {
      const trimmed = vaultPin.trim();
      const minLen = props.vaultStatus.initialized ? 4 : 6;
      if (Array.from(trimmed).length < minLen) {
        setFormError(`Passcode must be at least ${minLen} characters.`);
        return;
      }
      if (!props.vaultStatus.initialized && trimmed !== vaultConfirmPin.trim()) {
        setFormError("Passcode confirmation does not match.");
        return;
      }
      const res = await props.onVaultUnlock(trimmed);
      if (res.ok) {
        setVaultPin("");
        setVaultConfirmPin("");
        setFormError(null);
      } else {
        setFormError(res.error || "Incorrect passcode or vault could not be unlocked.");
      }
    };

    return (
      <ModalShell
        theme={theme}
        title="Safe Vault"
        subtitle={
          props.vaultStatus.initialized
            ? props.vaultStatus.unlocked
              ? "Vault unlocked. Files and the file list are encrypted on disk."
              : "Enter your personal vault passcode to unlock"
            : "Create a personal vault passcode (minimum 6 characters)"
        }
        onClose={props.onClose}
      >
        {!props.vaultStatus.unlocked ? (
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleUnlockSubmit();
            }}
            style={{ display: "flex", flexDirection: "column", gap: 8 }}
          >
            <div style={{ display: "flex", gap: 8 }}>
              <input
                type={showVaultPin ? "text" : "password"}
                className="ns-input"
                style={inputStyle(theme)}
                value={vaultPin}
                onChange={(e) => {
                  setFormError(null);
                  setVaultPin(e.target.value);
                }}
                placeholder={props.vaultStatus.initialized ? "Enter vault passcode" : "Choose new passcode (6+ chars)"}
                aria-label="Vault passcode"
              />
              <button
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "secondary")}
                type="button"
                onClick={() => setShowVaultPin((v) => !v)}
              >
                {showVaultPin ? "Hide" : "Show"}
              </button>
            </div>
            {!props.vaultStatus.initialized && (
              <input
                type={showVaultPin ? "text" : "password"}
                className="ns-input"
                style={inputStyle(theme)}
                value={vaultConfirmPin}
                onChange={(e) => {
                  setFormError(null);
                  setVaultConfirmPin(e.target.value);
                }}
                placeholder="Confirm passcode"
                aria-label="Confirm passcode"
              />
            )}
            <InlineError theme={theme} message={formError} />
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button type="submit" className="ns-modal-btn ns-pressable" style={pillButtonStyle(theme, "primary")}>
                {props.vaultStatus.initialized ? "Unlock" : "Create & Unlock"}
              </button>
            </div>
          </form>
        ) : (
          <>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <div style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}>
                <button type="button" className="ns-modal-btn ns-pressable" style={pillButtonStyle(theme, "primary")} onClick={props.onVaultLockPick}>
                  + Pick File to Lock
                </button>
                {props.downloads.slice(0, 2).map((d) => (
                  <button
                    key={d.path}
                    type="button"
                    className="ns-modal-btn ns-pressable"
                    title={`Encrypt and move ${d.name} into Safe Vault`}
                    style={{
                      ...pillButtonStyle(theme, "secondary"),
                      maxWidth: 168,
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                      whiteSpace: "nowrap",
                    }}
                    onClick={() => setPendingVaultLock({ path: d.path, name: d.name })}
                  >
                    Lock {d.name}
                  </button>
                ))}
              </div>
              <button type="button" className="ns-modal-btn ns-pressable" style={pillButtonStyle(theme, "danger")} onClick={props.onVaultLockVault}>
                Lock Vault
              </button>
            </div>
            {pendingVaultLock && (
              <div
                style={{
                  background: theme.bgCardAlt,
                  borderRadius: UI.radiusPanel,
                  padding: "10px 12px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  gap: 10,
                  flexWrap: "wrap",
                  fontSize: 13,
                }}
              >
                <span style={{ fontWeight: 400 }}>
                  Encrypt & move <b>{pendingVaultLock.name}</b> from Downloads into Vault?
                </span>
                <div style={{ display: "flex", gap: 6 }}>
                  <button
                    type="button"
                    className="ns-modal-btn ns-pressable"
                    style={pillButtonStyle(theme, "secondary")}
                    onClick={() => setPendingVaultLock(null)}
                  >
                    Cancel
                  </button>
                  <button
                    type="button"
                    className="ns-modal-btn ns-pressable"
                    style={pillButtonStyle(theme, "primary")}
                    onClick={() => {
                      const target = pendingVaultLock.path;
                      setPendingVaultLock(null);
                      void props.onVaultLockPath(target);
                    }}
                  >
                    Confirm Lock
                  </button>
                </div>
              </div>
            )}
            <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 220, overflowY: "auto" }}>
              {props.vaultItems.length === 0 ? (
                <div style={{ fontSize: 13, color: theme.textMuted }}>Vault is empty.</div>
              ) : (
                props.vaultItems.map((item) => (
                  <div
                    key={item.id}
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      background: theme.bgCardAlt,
                      borderRadius: UI.radiusControl,
                      padding: "9px 12px",
                      fontSize: 13,
                      gap: 10,
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                        {item.name}
                      </div>
                      <div style={{ color: theme.textMuted }}>{formatBytes(item.size_bytes)}</div>
                    </div>
                    <button
                      style={{ ...pillButtonStyle(theme, "primary"), flexShrink: 0 }}
                      onClick={() => props.onVaultRestore(item.id)}
                    >
                      Decrypt & Restore
                    </button>
                  </div>
                ))
              )}
            </div>
          </>
        )}
      </ModalShell>
    );
  }

  if (modal.type === "trash") {
    return (
      <ModalShell theme={theme} title="Trash & Restore" subtitle={`${countOf(props.trashItems.length, "file")} in the trash`} onClose={props.onClose}>
        <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 260, overflowY: "auto" }}>
          {props.trashItems.length === 0 ? (
            <div style={{ fontSize: 13, color: theme.textMuted }}>Trash is empty.</div>
          ) : (
            props.trashItems.map((item) => (
              <div
                key={item.id}
                style={{
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  background: theme.bgCardAlt,
                  borderRadius: UI.radiusControl,
                  padding: "9px 12px",
                  fontSize: 13,
                  gap: 10,
                }}
              >
                <div style={{ minWidth: 0 }}>
                  <div style={{ fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    {item.name}
                  </div>
                  <div style={{ color: theme.textMuted, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                    {formatBytes(item.size_bytes)} • {item.original_path}
                  </div>
                </div>
                <button
                  style={{ ...pillButtonStyle(theme, "primary"), flexShrink: 0 }}
                  onClick={() => props.onTrashRestore(item.id)}
                >
                  Restore
                </button>
              </div>
            ))
          )}
        </div>
        {props.trashItems.length > 0 && (
          <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
            {!confirmTrashEmpty ? (
              <button style={pillButtonStyle(theme, "danger")} onClick={() => setConfirmTrashEmpty(true)}>
                Empty Trash Permanently
              </button>
            ) : (
              <>
                <button style={pillButtonStyle(theme, "secondary")} onClick={() => setConfirmTrashEmpty(false)}>
                  Cancel
                </button>
                <button
                  style={pillButtonStyle(theme, "danger")}
                  onClick={async () => {
                    await props.onTrashEmpty();
                    setConfirmTrashEmpty(false);
                  }}
                >
                  Confirm Delete All
                </button>
              </>
            )}
          </div>
        )}
      </ModalShell>
    );
  }

  if (modal.type === "pairdrop_settings") {
    const pdEnabled = Boolean(snapshot.settings.enable_pairdrop_compat);
    const pdStatus = snapshot.pairdrop_status;
    const isConnected = Boolean(pdStatus?.connected);
    const cleanInputUrl = pairDropUrlInput.trim() || "https://pairdrop.net";

    return (
      <ModalShell
        theme={theme}
        title="PairDrop Settings"
        subtitle="Connection server, pairing codes and public rooms"
        onClose={props.onClose}
      >
        {/* Live Connection Status Card */}
        <div
          style={{
            background: theme.bgCardAlt,
            borderRadius: UI.radiusPanel,
            padding: "12px 14px",
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            gap: 10,
            flexWrap: "wrap",
          }}
        >
          <div style={{ minWidth: 0, flex: 1 }}>
            <div style={{ fontSize: 13, fontWeight: 500, wordBreak: "break-word" }}>
              {isConnected
                ? `Connected to ${pdStatus?.server_url || cleanInputUrl}`
                : pdEnabled
                ? `Connecting to ${pdStatus?.server_url || cleanInputUrl}...`
                : "PairDrop Compatibility Disabled"}
            </div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginTop: 2 }}>
              {isConnected && pdStatus?.display_name
                ? `Visible as ${pdStatus.display_name} • ${countOf(pdStatus.paired_room_count ?? 0, "paired room")}`
                : `${countOf(pdStatus?.paired_room_count ?? 0, "paired room")}${
                    pdStatus?.ws_fallback ? " • WS relay fallback active" : ""
                  }`}
            </div>
          </div>
          <span
            style={{
              padding: "4px 10px",
              borderRadius: UI.radiusChip,
              fontSize: 12.5,
              fontWeight: 500,
              background: isConnected
                ? theme.okBg
                : pdEnabled
                ? theme.brandBlueSoft
                : theme.dangerBg,
              color: isConnected
                ? theme.okText
                : pdEnabled
                ? theme.accentText
                : theme.dangerText,
              flexShrink: 0,
            }}
          >
            {isConnected ? "Connected" : pdEnabled ? "Connecting" : "Off"}
          </span>
        </div>

        <InlineError theme={theme} message={pdStatus?.last_error ?? null} />

        {/* Connection server */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void props.onDispatch({
              command: "set_pairdrop_compat",
              enabled: true,
              server_url: cleanInputUrl,
            });
          }}
          style={{
            background: theme.bgCardAlt,
            borderRadius: UI.radiusPanel,
            padding: 12,
            display: "grid",
            gap: 8,
          }}
        >
          <div style={{ fontSize: 13, fontWeight: 500, color: theme.accentText }}>
            Connection server
          </div>
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap", alignItems: "center" }}>
            <input
              className="ns-input"
              aria-label="PairDrop Server URL"
              placeholder="https://pairdrop.net"
              value={pairDropUrlInput}
              onChange={(e) => setPairDropUrlInput(e.target.value)}
              style={{ ...inputStyle(theme), flex: "1 1 220px" }}
            />
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Connect
            </button>
            {cleanInputUrl !== "https://pairdrop.net" && (
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "secondary")}
                onClick={() => {
                  setPairDropUrlInput("https://pairdrop.net");
                  void props.onDispatch({
                    command: "set_pairdrop_compat",
                    enabled: true,
                    server_url: "https://pairdrop.net",
                  });
                }}
              >
                Reset
              </button>
            )}
          </div>
        </form>

        {/* 6-Digit Persistent Pairing */}
        <div
          style={{
            background: theme.bgCardAlt,
            borderRadius: UI.radiusPanel,
            padding: 12,
            display: "grid",
            gap: 10,
          }}
        >
          <div style={{ fontSize: 13, fontWeight: 500, color: theme.accentText }}>
            Pair a new device
          </div>
          <div style={{ fontSize: 12.5, color: theme.textMuted }}>
            PairDrop only finds devices that share your internet address. If one is missing, pair it
            once: press the link icon on its PairDrop page and enter this code there.
          </div>
          <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
            {pdStatus?.active_pair_key ? (
              <>
                <span style={{ fontSize: 13.5, fontWeight: 500, color: theme.accentText }}>
                  Pairing code: {pdStatus.active_pair_key}
                </span>
                <button
                  type="button"
                  className="ns-modal-btn ns-pressable"
                  style={pillButtonStyle(theme, "secondary")}
                  onClick={() => props.onCopy(pdStatus.active_pair_key!, "Pairing code")}
                >
                  Copy
                </button>
                <button
                  type="button"
                  className="ns-modal-btn ns-pressable"
                  style={pillButtonStyle(theme, "danger")}
                  onClick={() => void props.onDispatch({ command: "pairdrop_cancel_pair" })}
                >
                  Cancel
                </button>
              </>
            ) : (
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "secondary")}
                onClick={() => void props.onDispatch({ command: "pairdrop_initiate_pair" })}
              >
                Create pairing code
              </button>
            )}
          </div>
          <form
            onSubmit={(e) => {
              e.preventDefault();
              if (pdPairKeyInput.length !== 6) return;
              const code = pdPairKeyInput;
              setPdPairKeyInput("");
              void props.onDispatch({ command: "pairdrop_join_pair_key", pair_key: code });
            }}
            style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}
          >
            <input
              className="ns-input"
              aria-label="PairDrop pairing code"
              placeholder="Enter the 6-digit code"
              value={pdPairKeyInput}
              onChange={(e) => setPdPairKeyInput(e.target.value.replace(/\D/g, "").slice(0, 6))}
              style={{ ...inputStyle(theme), flex: "1 1 160px" }}
            />
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary", pdPairKeyInput.length !== 6)}
              disabled={pdPairKeyInput.length !== 6}
            >
              Join
            </button>
          </form>
        </div>

        {/* 5-Letter Temporary Public Room */}
        <div
          style={{
            background: theme.bgCardAlt,
            borderRadius: UI.radiusPanel,
            padding: 12,
            display: "grid",
            gap: 10,
          }}
        >
          <div style={{ fontSize: 13, fontWeight: 500, color: theme.accentText }}>
            PUBLIC ROOM (CROSS-NETWORK)
          </div>
          {pdStatus?.public_room_id ? (
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <span style={{ fontSize: 13.5, fontWeight: 500, color: theme.accentText }}>
                Public Room: {pdStatus.public_room_id}
              </span>
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "secondary")}
                onClick={() => props.onCopy(pdStatus.public_room_id!, "PairDrop Public Room")}
              >
                Copy Room
              </button>
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "danger")}
                onClick={() => void props.onDispatch({ command: "pairdrop_leave_public_room" })}
              >
                Leave Room
              </button>
            </div>
          ) : (
            <form
              onSubmit={(e) => {
                e.preventDefault();
                if (pdPublicRoomInput.length !== 5) return;
                const code = pdPublicRoomInput;
                setPdPublicRoomInput("");
                void props.onDispatch({ command: "pairdrop_join_public_room", room_id: code });
              }}
              style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}
            >
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "secondary")}
                onClick={() =>
                  void props.onDispatch({ command: "pairdrop_join_public_room", room_id: null })
                }
              >
                Create Public Room
              </button>
              <input
                className="ns-input"
                aria-label="PairDrop 5-letter room code"
                placeholder="5-char room"
                value={pdPublicRoomInput}
                onChange={(e) =>
                  setPdPublicRoomInput(
                    e.target.value.toLowerCase().replace(/[^a-z]/g, "").slice(0, 5),
                  )
                }
                style={{ ...inputStyle(theme), width: 128, flex: "1 1 120px" }}
              />
              <button
                type="submit"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "primary", pdPublicRoomInput.length !== 5)}
                disabled={pdPublicRoomInput.length !== 5}
              >
                Join Room
              </button>
            </form>
          )}
        </div>

        <div style={{ display: "flex", justifyContent: "space-between", gap: 8, flexWrap: "wrap" }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => void props.onDispatch({ command: "scan_compat_peers" })}
          >
            Refresh Rooms
          </button>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary")}
            onClick={props.onClose}
          >
            Done
          </button>
        </div>
      </ModalShell>
    );
  }

  if (modal.type === "quickshare_code") {
    return (
      <ModalShell
        theme={theme}
        title="Quick Share"
        subtitle="Scan this code with the phone you want to send to"
        onClose={props.onClose}
      >
        <div style={{ display: "grid", justifyItems: "center", gap: 14 }}>
          <div className="ns-qr">
            <QrSvgPreview
              svg={props.quickShareQrSvg ?? ""}
              size={220}
              alt="Quick Share QR code"
              emptyText="The code has expired"
            />
          </div>
          <p style={{ margin: 0, fontSize: 13, lineHeight: 1.5, color: theme.textMuted, textAlign: "center" }}>
            The phone then appears among your devices. The code works for 10 minutes. To receive
            from a phone, set your visibility to Everyone.
          </p>
        </div>
        <div style={{ display: "flex", justifyContent: "flex-end", gap: 8, flexWrap: "wrap" }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => void props.onDispatch({ command: "quickshare_show_qr" })}
          >
            New code
          </button>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary")}
            onClick={props.onClose}
          >
            Done
          </button>
        </div>
      </ModalShell>
    );
  }

  if (modal.type === "diagnostics") {
    const rep = props.diagnosticReport;
    return (
      <ModalShell
        theme={theme}
        title="Network & Firewall Diagnostics"
        subtitle={
          rep
            ? rep.overall_healthy
              ? rep.others_heard
                ? "Everything works"
                : "No problem found, but no other device was heard yet"
              : "One or more items need attention"
            : "Inspecting local interfaces, ports, and firewall state..."
        }
        onClose={props.onClose}
      >
        {props.diagnosticLoading && !rep ? (
          <div style={{ fontSize: 13, color: theme.textMuted }}>Running local socket and firewall probes...</div>
        ) : rep ? (
          <div style={{ display: "flex", flexDirection: "column", gap: 8, maxHeight: 280, overflowY: "auto" }}>
            {rep.findings.map((f) => {
              const badgeColor =
                f.severity === "Healthy"
                  ? theme.okText
                  : f.severity === "NotConfirmed"
                  ? theme.textMuted
                  : f.severity === "Warning"
                  ? theme.accentText
                  : theme.dangerText;
              const badgeBg =
                f.severity === "Healthy"
                  ? theme.okBg
                  : f.severity === "NotConfirmed"
                  ? theme.bgCard
                  : f.severity === "Warning"
                  ? theme.brandBlueSoft
                  : theme.dangerBg;
              return (
                <div
                  key={f.check_id}
                  style={{
                    background: theme.bgCardAlt,
                    borderRadius: UI.radiusPanel,
                    padding: "10px 12px",
                    display: "grid",
                    gap: 4,
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
                    <span style={{ fontSize: 13, fontWeight: 500 }}>{f.title}</span>
                    <span
                      style={{
                        fontSize: 12.5,
                        fontWeight: 500,
                        padding: "2px 8px",
                        borderRadius: UI.radiusChip,
                        background: badgeBg,
                        color: badgeColor,
                      }}
                    >
                      {f.severity === "ActionRequired"
                        ? "Action required"
                        : f.severity === "NotConfirmed"
                        ? "Not confirmed"
                        : f.severity}
                    </span>
                  </div>
                  <div style={{ fontSize: 13, color: theme.textMuted, lineHeight: 1.4 }}>{f.plain_explanation}</div>
                  {f.suggested_fix && (
                    <div style={{ fontSize: 12.5, color: theme.textPrimary, fontWeight: 400 }}>
                      Fix: {f.suggested_fix}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        ) : null}

        <div style={{ display: "flex", justifyContent: "space-between", gap: 8, flexWrap: "wrap" }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            disabled={!rep}
            onClick={() => rep && props.onCopy(rep.privacy_scrubbed_log, "Diagnostic report log")}
          >
            Copy Diagnostic Log
          </button>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary", props.diagnosticLoading)}
            disabled={props.diagnosticLoading}
            onClick={() => void props.onRunDiagnostics()}
          >
            {props.diagnosticLoading ? "Running..." : "Re-run Checks"}
          </button>
        </div>
      </ModalShell>
    );
  }

  return (
    <ModalShell
      theme={theme}
      title="LAN Share & Firewall Config"
      subtitle={`Server state: ${snapshot.server_running ? "Running" : "Stopped"}`}
      onClose={props.onClose}
    >
      <form
        onSubmit={async (e) => {
          e.preventDefault();
          const dp = parsePort(discPort, "Discovery port");
          const xp = parsePort(xferPort, "Transfer port");
          const wp = parsePort(webPort, "Web Share port");
          if (!dp.ok) return setFormError(dp.error);
          if (!xp.ok) return setFormError(xp.error);
          if (!wp.ok) return setFormError(wp.error);
          const ok = await props.onDispatch({
            command: "update_network_config",
            multicast_address: multicastAddr.trim() || "224.0.0.167",
            discovery_port: dp.value,
            transfer_port: xp.value,
            browser_share_port: wp.value,
            ignore_vpn: ignoreVpn,
            encryption_enabled: true,
          });
          if (ok) props.onClose();
        }}
        style={{ display: "flex", flexDirection: "column", gap: 12 }}
      >
        <div className="ns-split-2col">
          <div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginBottom: 4 }}>Discovery address</div>
            <input
              className="ns-input"
              aria-label="Discovery address"
              style={inputStyle(theme)}
              value={multicastAddr}
              onChange={(e) => setMulticastAddr(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginBottom: 4 }}>Discovery UDP Port</div>
            <input
              className="ns-input"
              aria-label="Discovery UDP Port"
              style={inputStyle(theme)}
              value={discPort}
              onChange={(e) => setDiscPort(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginBottom: 4 }}>Transfer TCP Port</div>
            <input
              className="ns-input"
              aria-label="Transfer TCP Port"
              style={inputStyle(theme)}
              value={xferPort}
              onChange={(e) => setXferPort(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 12.5, color: theme.textMuted, marginBottom: 4 }}>Web Share HTTP Port</div>
            <input
              className="ns-input"
              aria-label="Web Share HTTP Port"
              style={inputStyle(theme)}
              value={webPort}
              onChange={(e) => setWebPort(e.target.value)}
            />
          </div>
        </div>

        <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 13 }}>
          <input type="checkbox" checked={ignoreVpn} onChange={(e) => setIgnoreVpn(e.target.checked)} />
          Ignore virtual VPN interfaces
        </label>
        <div
          style={{
            background: theme.brandBlueSoft,
            color: theme.textPrimary,
            borderRadius: UI.radiusControl,
            padding: "8px 11px",
            fontSize: 13,
            fontWeight: 400,
          }}
        >
          Transport Security: Mandatory E2EE (X25519 + ChaCha20-Poly1305)
        </div>

        {props.firewallCommand && (
          <div style={{ background: theme.bgCardAlt, borderRadius: UI.radiusControl, padding: 10, fontSize: 12.5, wordBreak: "break-all" }}>
            <div style={{ fontWeight: 500, marginBottom: 4 }}>OS Firewall Helper Command</div>
            <div>{props.firewallCommand}</div>
          </div>
        )}

        <InlineError theme={theme} message={formError} />

        <div style={{ display: "flex", justifyContent: "space-between", flexWrap: "wrap", gap: 8 }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => props.onCopy(props.firewallCommand, "Firewall command")}
          >
            Copy Firewall Cmd
          </button>
          <div style={{ display: "flex", gap: 8 }}>
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, snapshot.server_running ? "danger" : "secondary")}
              onClick={() => props.onDispatch({ command: "set_server_running", running: !snapshot.server_running })}
            >
              {snapshot.server_running ? "Pause Listeners" : "Resume Listeners"}
            </button>
            <button type="submit" className="ns-modal-btn ns-pressable" style={pillButtonStyle(theme, "primary")}>
              Apply & Rebind
            </button>
          </div>
        </div>
      </form>
    </ModalShell>
  );
}

export function QrConnectModal({
  theme,
  snapshot,
  pairingQrSvg,
  pairingUri,
  onDispatch,
  onCopy,
  onClose,
}: {
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  pairingQrSvg: string;
  pairingUri: string;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onCopy: (text: string, label: string) => void;
  onClose: () => void;
}) {
  const [tab, setTab] = useState<"scan" | "show">("show");
  const [manualCode, setManualCode] = useState("");
  const [formError, setFormError] = useState<string | null>(null);
  const [cameraActive, setCameraActive] = useState(false);
  const [scanStatus, setScanStatus] = useState<string | null>(null);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const handledScanRef = useRef(false);

  const processQrPayload = async (raw: string) => {
    const parsed = parseQrConnectPayload(raw);
    if (parsed.kind === "empty") {
      setFormError("QR code is empty.");
      return;
    }
    if (parsed.kind === "invalid") {
      setFormError("Unsupported QR code. Scan a NexSend pairing QR, Web Link URL, or device IP.");
      return;
    }
    setFormError(null);

    if (parsed.kind === "external_url") {
      setScanStatus("Opening Web Share link in default browser...");
      try {
        await desktopApi.openExternalUrl(parsed.url);
        onCopy(parsed.url, "Web Share URL");
        onClose();
      } catch (err) {
        handledScanRef.current = false;
        setFormError(err instanceof Error ? err.message : String(err));
      }
      return;
    }

    if (parsed.kind === "wifi") {
      onCopy(parsed.payload, "Wi-Fi QR Payload");
      setScanStatus("Wi-Fi QR detected and copied. Join that Wi-Fi network in OS Wi-Fi settings.");
      return;
    }

    if (parsed.fromDualQrUrl) {
      setScanStatus("Smart Web Share QR detected — pairing natively over LAN...");
    }
    const ok = await onDispatch({ command: "connect_by_manual_code", code: parsed.code });
    if (ok) {
      onClose();
    } else {
      handledScanRef.current = false;
      setFormError("Could not pair with this QR code (invalid, expired, or peer offline).");
    }
  };

  useEffect(() => {
    if (!cameraActive || tab !== "scan") {
      streamRef.current?.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
      return;
    }
    let cancelled = false;
    let rafId = 0;
    const canvas = document.createElement("canvas");
    const ctx = canvas.getContext("2d", { willReadFrequently: true });

    const startCamera = async () => {
      try {
        if (!navigator.mediaDevices?.getUserMedia) {
          setFormError("Camera scanning is unavailable on this device. Use Scan QR Image below.");
          setCameraActive(false);
          return;
        }
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { facingMode: "environment" },
        });
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        streamRef.current = stream;
        if (videoRef.current) {
          videoRef.current.srcObject = stream;
          await videoRef.current.play();
        }
        setScanStatus("Scanning camera feed for QR code...");

        const tick = () => {
          if (cancelled || handledScanRef.current) return;
          const video = videoRef.current;
          if (video && ctx && video.readyState >= 2 && video.videoWidth > 0 && video.videoHeight > 0) {
            canvas.width = video.videoWidth;
            canvas.height = video.videoHeight;
            ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
            const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
            const code = jsQR(imgData.data, imgData.width, imgData.height, {
              inversionAttempts: "attemptBoth",
            });
            if (code?.data) {
              handledScanRef.current = true;
              setCameraActive(false);
              void processQrPayload(code.data);
              return;
            }
          }
          rafId = window.requestAnimationFrame(tick);
        };
        rafId = window.requestAnimationFrame(tick);
      } catch (err) {
        if (!cancelled) {
          const msg = err instanceof Error ? err.message : String(err);
          setFormError(`Camera unavailable (${msg}). Use Scan QR Image below.`);
          setCameraActive(false);
        }
      }
    };
    void startCamera();

    return () => {
      cancelled = true;
      if (rafId) window.cancelAnimationFrame(rafId);
      streamRef.current?.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [cameraActive, tab]);

  const handleImageFile = (file: File) => {
    setFormError(null);
    setScanStatus("Decoding QR image...");
    const reader = new FileReader();
    reader.onload = () => {
      const img = new Image();
      img.onload = () => {
        const canvas = document.createElement("canvas");
        canvas.width = img.naturalWidth || img.width;
        canvas.height = img.naturalHeight || img.height;
        const ctx = canvas.getContext("2d", { willReadFrequently: true });
        if (!ctx) {
          setFormError("Could not read image canvas.");
          return;
        }
        ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
        const data = ctx.getImageData(0, 0, canvas.width, canvas.height);
        const decoded = jsQR(data.data, data.width, data.height, {
          inversionAttempts: "attemptBoth",
        });
        if (!decoded?.data) {
          setScanStatus(null);
          setFormError("No readable QR code found in the selected image.");
          return;
        }
        void processQrPayload(decoded.data);
      };
      img.onerror = () => {
        setScanStatus(null);
        setFormError("Selected file could not be loaded as an image.");
      };
      img.src = String(reader.result || "");
    };
    reader.readAsDataURL(file);
  };

  return (
    <ModalShell
      theme={theme}
      title="Pair with QR"
      subtitle="Scan this code from NexSend on the other device, or scan its code here"
      onClose={onClose}
    >
      <div style={{ display: "flex", gap: 8 }}>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, tab === "show" ? "primary" : "secondary")}
          onClick={() => {
            setCameraActive(false);
            setFormError(null);
            setTab("show");
          }}
        >
          Show my code
        </button>
        <button
          type="button"
          className="ns-modal-btn ns-pressable"
          style={pillButtonStyle(theme, tab === "scan" ? "primary" : "secondary")}
          onClick={() => {
            setFormError(null);
            setTab("scan");
          }}
        >
          Scan a code
        </button>
      </div>

      {tab === "scan" ? (
        <div style={{ display: "grid", gap: 12 }}>
          <div
            style={{
              borderRadius: UI.radiusPanel,
              overflow: "hidden",
              background: "#111110",
              border: `1px solid ${theme.borderSubtle}`,
              minHeight: cameraActive ? 220 : 120,
              display: "grid",
              placeItems: "center",
              position: "relative",
            }}
          >
            {cameraActive ? (
              <video
                ref={videoRef}
                muted
                playsInline
                style={{ width: "100%", maxHeight: 240, objectFit: "cover", display: "block" }}
              />
            ) : (
              <div style={{ padding: 18, textAlign: "center", color: "#CBD5E1", fontSize: 12.5 }}>
                Use the camera, or choose a picture of the code.
              </div>
            )}
          </div>

          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, cameraActive ? "danger" : "primary")}
              onClick={() => {
                setFormError(null);
                handledScanRef.current = false;
                setCameraActive((v) => !v);
              }}
            >
              {cameraActive ? "Stop Camera" : "Scan with Camera"}
            </button>
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "secondary")}
              onClick={() => fileInputRef.current?.click()}
            >
              Scan QR Image
            </button>
            <input
              ref={fileInputRef}
              type="file"
              accept="image/*"
              style={{ display: "none" }}
              onChange={(e) => {
                const f = e.target.files?.[0];
                e.target.value = "";
                if (f) handleImageFile(f);
              }}
            />
          </div>

          {scanStatus && (
            <div style={{ fontSize: 13, color: theme.accentText, fontWeight: 400 }}>{scanStatus}</div>
          )}

          <form
            onSubmit={async (e) => {
              e.preventDefault();
              await processQrPayload(manualCode);
            }}
            style={{ display: "flex", gap: 8 }}
          >
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualCode}
              onChange={(e) => {
                setFormError(null);
                setManualCode(e.target.value);
              }}
              placeholder="Or paste a code, link or address"
              aria-label="Pairing code or QR payload"
            />
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Connect
            </button>
          </form>
          <InlineError theme={theme} message={formError} />
        </div>
      ) : (
        <div style={{ display: "flex", flexDirection: "column", alignItems: "center", gap: 12 }}>
          <div
            style={{
              fontSize: 12.5,
              fontWeight: 500,
              letterSpacing: 0.4,
              color: theme.textMuted,
            }}
          >
            Scan with NexSend on the other device
          </div>
          <div
            style={{
              position: "relative",
              padding: 14,
              borderRadius: UI.radiusPanel,
              background: theme.bgCardAlt,
              }}
          >
            <QrSvgPreview svg={pairingQrSvg} size={190} />
          </div>
          <div style={{ textAlign: "center" }}>
            <div style={{ fontSize: 12.5, fontWeight: 500, color: theme.textMuted, marginBottom: 4 }}>
              or type this code
            </div>
            <SegmentedCodeStrip code={snapshot.browser_share.short_access_code} dark={theme.isDark} />
          </div>
          {pairingUri && (
            <div style={{ fontSize: 12.5, color: theme.textMuted, textAlign: "center", wordBreak: "break-all" }}>
              {pairingUri}
            </div>
          )}
          <div style={{ fontSize: 12.5, color: theme.textMuted, textAlign: "center" }}>
            The other device has no NexSend? Use Connect, Web link.
          </div>
          <div style={{ display: "flex", justifyContent: "center", gap: 8, flexWrap: "wrap" }}>
            {pairingUri && (
              <button
                type="button"
                className="ns-modal-btn ns-pressable"
                style={pillButtonStyle(theme, "primary")}
                onClick={() => onCopy(pairingUri, "Pairing link")}
              >
                Copy link
              </button>
            )}
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "secondary")}
              onClick={() => onCopy(snapshot.browser_share.short_access_code, "Pair code")}
            >
              Copy code
            </button>
          </div>
        </div>
      )}
    </ModalShell>
  );
}
