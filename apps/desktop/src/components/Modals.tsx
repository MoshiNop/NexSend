import React, { useEffect, useId, useRef, useState } from "react";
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
  ReceiverDecisionChoice,
  SasPairingPrompt,
  TrashItem,
  VaultItem,
} from "../bridge";
import { DesktopTheme, formatBytes } from "../theme";
import { SegmentedCodeStrip } from "./ShowcaseArtwork";

export type ActiveModal =
  | null
  | { type: "manual_connect" }
  | { type: "qr_connect" }
  | { type: "send_text"; preselectedDeviceId?: string }
  | { type: "alias_edit"; currentAlias: string }
  | { type: "vault" }
  | { type: "trash" }
  | { type: "lan_config" }
  | { type: "diagnostics" };

const openModalStack: symbol[] = [];

export interface IncomingTextModalState {
  senderName: string;
  textContent: string;
  savedPath: string | null;
}

export function QrSvgPreview({ svg, size = 176 }: { svg: string; size?: number }) {
  if (!svg) {
    return (
      <div
        style={{
          width: size,
          height: size,
          borderRadius: 14,
          display: "grid",
          placeItems: "center",
          background: "#FFFFFF",
          color: "#524E48",
          fontSize: 12,
        }}
      >
        QR unavailable
      </div>
    );
  }
  const src = `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`;
  return (
    <img
      src={src}
      alt="NexSend Pairing QR Code"
      style={{
        width: size,
        height: size,
        borderRadius: 14,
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
            'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
          ),
        );
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        if (e.shiftKey && document.activeElement === first) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && document.activeElement === last) {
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
      style={{
        position: "fixed",
        inset: 0,
        zIndex: 80,
        background: "rgba(8, 14, 30, 0.56)",
        backdropFilter: "blur(10px)",
        WebkitBackdropFilter: "blur(10px)",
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
          background: theme.glassFrost,
          color: theme.textPrimary,
          borderRadius: 28,
          border: `1px solid ${theme.borderSubtle}`,
          backdropFilter: "blur(24px) saturate(170%)",
          WebkitBackdropFilter: "blur(24px) saturate(170%)",
          boxShadow: `0 28px 64px rgba(8, 18, 44, 0.38), inset 0 1px 0 ${theme.glassRim}`,
          padding: 24,
          display: "flex",
          flexDirection: "column",
          gap: 14,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: "flex", alignItems: "flex-start", justifyContent: "space-between", gap: 12 }}>
          <div>
            <h2 id={titleId} style={{ margin: 0, fontSize: 18.5, fontWeight: 800, letterSpacing: -0.3 }}>
              {title}
            </h2>
            {subtitle && (
              <div style={{ fontSize: 12.5, color: theme.textMuted, marginTop: 3 }}>{subtitle}</div>
            )}
          </div>
          {showCloseButton && onClose && (
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              onClick={onClose}
              aria-label="Close dialog"
              style={{
                border: `1px solid ${theme.borderSubtle}`,
                background: theme.bgCardAlt,
                color: theme.textPrimary,
                borderRadius: 999,
                padding: "6px 13px",
                fontSize: 12,
                fontWeight: 700,
                cursor: "pointer",
              }}
            >
              Close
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
  const bg =
    variant === "primary"
      ? `linear-gradient(135deg, ${theme.brandBlue}, ${theme.brandBlueEnd})`
      : variant === "danger"
      ? theme.dangerBg
      : theme.bgCardAlt;
  const fg =
    variant === "primary"
      ? "#FFFFFF"
      : variant === "danger"
      ? theme.dangerText
      : theme.textPrimary;
  return {
    border: variant === "primary" ? "none" : `1px solid ${theme.borderSubtle}`,
    borderRadius: 14,
    padding: "9px 15px",
    fontSize: 13,
    fontWeight: 700,
    background: bg,
    color: fg,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.55 : 1,
    boxShadow: variant === "primary" && !disabled ? "0 8px 20px rgba(22, 99, 255, 0.25)" : "none",
  };
}

function inputStyle(theme: DesktopTheme): React.CSSProperties {
  return {
    width: "100%",
    boxSizing: "border-box",
    borderRadius: 14,
    border: `1px solid ${theme.borderSubtle}`,
    background: theme.bgCardAlt,
    color: theme.textPrimary,
    padding: "10px 13px",
    fontSize: 13,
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
        borderRadius: 10,
        padding: "8px 11px",
        fontSize: 12,
        fontWeight: 600,
      }}
    >
      {message}
    </div>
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
          borderRadius: 18,
          padding: 16,
          display: "flex",
          flexDirection: "column",
          gap: 10,
        }}
      >
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
          <div style={{ fontSize: 11, fontWeight: 800, color: theme.accentText, letterSpacing: 0.4 }}>
            SECURITY VERIFICATION CODE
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
  onRespond,
}: {
  theme: DesktopTheme;
  prompt: IncomingTransferPrompt;
  onRespond: (transferId: string, decision: ReceiverDecisionChoice) => void;
}) {
  const hasExecutable = prompt.items.some((i) => i.is_executable_warning);
  return (
    <ModalShell
      theme={theme}
      title={`Incoming Transfer from ${prompt.sender.display_name}`}
      subtitle={`${prompt.items.length} item(s) • ${formatBytes(prompt.total_bytes)}`}
      dismissOnBackdropClick={false}
      closeOnEscape={false}
      showCloseButton={false}
    >
      {prompt.sas && (
        <div
          style={{
            background: theme.brandBlueSoft,
            border: `1px solid ${theme.borderSubtle}`,
            borderRadius: 18,
            padding: 14,
            display: "flex",
            flexDirection: "column",
            gap: 8,
          }}
        >
          <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
            <div style={{ fontSize: 11, fontWeight: 800, color: theme.accentText, letterSpacing: 0.4 }}>
              SECURITY VERIFICATION CODE
            </div>
            <div style={{ fontSize: 20 }}>{prompt.sas.emojis.join(" ")}</div>
          </div>
          <SegmentedCodeStrip code={prompt.sas.digits} dark={theme.isDark} />
        </div>
      )}

      {prompt.text_preview && (
        <div
          style={{
            background: theme.bgCardAlt,
            borderRadius: 12,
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
          style={{
            background: theme.dangerBg,
            color: theme.dangerText,
            borderRadius: 12,
            padding: "9px 12px",
            fontSize: 12,
            fontWeight: 600,
          }}
        >
          Security notice: one or more files look executable. Only accept from trusted peers.
        </div>
      )}

      <div style={{ display: "flex", flexDirection: "column", gap: 6, maxHeight: 170, overflowY: "auto" }}>
        {prompt.items.slice(0, 15).map((item) => (
          <div
            key={item.file_id}
            style={{
              display: "flex",
              justifyContent: "space-between",
              background: theme.bgCardAlt,
              borderRadius: 10,
              padding: "8px 11px",
              fontSize: 12,
              gap: 8,
            }}
          >
            <span style={{ fontWeight: 600, minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
              {item.relative_path}
            </span>
            <span style={{ color: theme.textMuted, flexShrink: 0 }}>{formatBytes(item.size_bytes)}</span>
          </div>
        ))}
      </div>

      <div style={{ display: "flex", flexWrap: "wrap", gap: 8, justifyContent: "flex-end", marginTop: 6 }}>
        <button style={pillButtonStyle(theme, "danger")} onClick={() => onRespond(prompt.transfer_id, "Decline")}>
          Decline
        </button>
        <button
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => onRespond(prompt.transfer_id, "AlwaysAcceptFromDevice")}
        >
          Always Trust
        </button>
        <button style={pillButtonStyle(theme, "primary")} onClick={() => onRespond(prompt.transfer_id, "Accept")}>
          Accept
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
  const [trustSession, setTrustSession] = useState(true);
  return (
    <ModalShell
      theme={theme}
      title={`Browser Upload from ${request.visitor_label}`}
      subtitle={`${request.file_names.length} file(s) • ${formatBytes(request.total_bytes)}`}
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
              borderRadius: 10,
              padding: "8px 11px",
              fontSize: 12,
              fontWeight: 600,
              overflow: "hidden",
              textOverflow: "ellipsis",
              whiteSpace: "nowrap",
            }}
          >
            {name}
          </div>
        ))}
      </div>

      <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 13 }}>
        <input
          type="checkbox"
          checked={trustSession}
          onChange={(e) => setTrustSession(e.target.checked)}
        />
        Trust this browser visitor for 30 minutes
      </label>

      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
        <button
          style={pillButtonStyle(theme, "danger")}
          onClick={() => onRespond(request.request_id, false, false)}
        >
          Decline
        </button>
        <button
          style={pillButtonStyle(theme, "primary")}
          onClick={() => onRespond(request.request_id, true, trustSession)}
        >
          Allow Upload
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
  const [trustSession, setTrustSession] = useState(true);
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
          borderRadius: 12,
          padding: "10px 12px",
          fontSize: 13,
          color: theme.textMuted,
        }}
      >
        Allowing access lets this browser view your shared files and keeps Web Share active until you explicitly stop the server.
      </div>

      <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 13 }}>
        <input
          type="checkbox"
          checked={trustSession}
          onChange={(e) => setTrustSession(e.target.checked)}
        />
        Keep this browser session approved for 30 minutes
      </label>

      <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
        <button
          style={pillButtonStyle(theme, "danger")}
          onClick={() => onRespond(request.request_id, false, false)}
        >
          Decline
        </button>
        <button
          style={pillButtonStyle(theme, "primary")}
          onClick={() => onRespond(request.request_id, true, trustSession)}
        >
          Allow Access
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
          borderRadius: 14,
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
  const { modal, theme, snapshot, qrSvg, pairingUri } = props;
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

  const snapshotRef = useRef(snapshot);
  snapshotRef.current = snapshot;
  const modalType = modal?.type ?? null;
  const modalAlias = modal?.type === "alias_edit" ? modal.currentAlias : undefined;
  const modalPreselectedPeer = modal?.type === "send_text" ? modal.preselectedDeviceId : undefined;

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
    } else if (modalType === "lan_config") {
      setMulticastAddr(cur.settings.multicast_address);
      setDiscPort(String(cur.settings.discovery_port));
      setXferPort(String(cur.settings.transfer_port));
      setWebPort(String(cur.settings.browser_share_port));
      setIgnoreVpn(cur.settings.ignore_virtual_vpn_interfaces);
    } else if (modalType === "vault") {
      setVaultPin("");
      setVaultConfirmPin("");
      setShowVaultPin(false);
    }
  }, [modalType, modalAlias, modalPreselectedPeer]);

  if (!modal) return null;

  if (modal.type === "alias_edit") {
    return (
      <ModalShell theme={theme} title="Device Identity" subtitle="Visible to nearby peers" onClose={props.onClose}>
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!aliasInput.trim()) {
              setFormError("Device alias cannot be empty.");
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
            placeholder="Device alias"
            aria-label="Device alias"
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
              Randomize
            </button>
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Save Alias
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
        title="Manual Peer or Code Connect"
        subtitle="Enter an IPv4 + port or a short QR/room ticket"
        onClose={props.onClose}
      >
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!manualCode.trim()) {
              setFormError("Enter a pairing code or ticket URI.");
              return;
            }
            const ok = await props.onDispatch({ command: "connect_by_manual_code", code: manualCode.trim() });
            if (ok) props.onClose();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 8 }}
        >
          <div style={{ fontSize: 12, fontWeight: 700, color: theme.textMuted }}>CONNECT BY SHORT CODE OR TICKET</div>
          <div style={{ display: "flex", gap: 8 }}>
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualCode}
              onChange={(e) => {
                setFormError(null);
                setManualCode(e.target.value);
              }}
              placeholder="e.g. nexsend://pair?... or 6-char code"
              aria-label="Pairing code or ticket URI"
            />
            <button
              type="submit"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "primary")}
            >
              Join
            </button>
          </div>
        </form>

        <div style={{ height: 1, background: theme.borderSubtle, margin: "4px 0" }} />

        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!manualIp.trim()) {
              setFormError("Enter the peer IPv4 address.");
              return;
            }
            const p = parsePort(manualPort, "Peer port");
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
          <div style={{ fontSize: 12, fontWeight: 700, color: theme.textMuted }}>CONNECT DIRECTLY BY IP & PORT</div>
          <div style={{ display: "grid", gridTemplateColumns: "2fr 1fr", gap: 8 }}>
            <input
              className="ns-input"
              style={inputStyle(theme)}
              value={manualIp}
              onChange={(e) => {
                setFormError(null);
                setManualIp(e.target.value);
              }}
              placeholder="192.168.1.42"
              aria-label="Peer IPv4 address"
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
              aria-label="Peer port"
            />
          </div>
          <InlineError theme={theme} message={formError} />
          <button
            type="submit"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary")}
          >
            Add Peer Endpoint
          </button>
        </form>
      </ModalShell>
    );
  }

  if (modal.type === "qr_connect") {
    return (
      <ModalShell
        theme={theme}
        title="Scan QR & Local Access"
        subtitle={`Pairing code: ${snapshot.browser_share.short_access_code}`}
        onClose={props.onClose}
      >
        <div style={{ display: "flex", flexDirection: "column", alignItems: "center", gap: 12 }}>
          <div
            style={{
              position: "relative",
              padding: 18,
              borderRadius: 24,
              background: theme.isDark ? "#0B1224" : "#FFFFFF",
              border: theme.isDark
                ? "1px solid rgba(56, 189, 248, 0.36)"
                : "1px solid rgba(22, 99, 255, 0.18)",
              boxShadow: theme.isDark
                ? "0 18px 40px rgba(8, 14, 30, 0.40)"
                : "0 14px 32px rgba(18, 62, 160, 0.12)",
            }}
          >
            <QrSvgPreview svg={qrSvg} size={190} />
          </div>
          <div style={{ textAlign: "center" }}>
            <div style={{ fontSize: 11, fontWeight: 700, color: theme.textMuted, marginBottom: 4 }}>
              PEER PAIRING CODE (LAN)
            </div>
            <SegmentedCodeStrip code={snapshot.browser_share.short_access_code} dark={theme.isDark} />
          </div>
          <div style={{ fontSize: 12, color: theme.textMuted, textAlign: "center", wordBreak: "break-all" }}>
            Web Share URL: {snapshot.browser_share.url}
          </div>
          {pairingUri && (
            <div style={{ fontSize: 11, color: theme.textMuted, textAlign: "center", wordBreak: "break-all" }}>
              Peer Pairing URI: {pairingUri}
            </div>
          )}
        </div>
        <form
          onSubmit={async (e) => {
            e.preventDefault();
            if (!manualCode.trim()) {
              setFormError("Paste a QR link or pairing code first.");
              return;
            }
            const ok = await props.onDispatch({ command: "connect_by_manual_code", code: manualCode.trim() });
            if (ok) props.onClose();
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
            placeholder="Paste nexsend:// URI, IP:port, or 6-digit code..."
            aria-label="Pairing code or URI"
          />
          <button
            type="submit"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "primary")}
          >
            Pair
          </button>
        </form>
        <InlineError theme={theme} message={formError} />
        <div style={{ display: "flex", justifyContent: "space-between", gap: 8, flexWrap: "wrap" }}>
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => props.onCopy(snapshot.browser_share.url, "Browser Share URL")}
          >
            Copy Web URL
          </button>
          {pairingUri && (
            <button
              type="button"
              className="ns-modal-btn ns-pressable"
              style={pillButtonStyle(theme, "secondary")}
              onClick={() => props.onCopy(pairingUri, "Peer Pairing URI")}
            >
              Copy Pairing URI
            </button>
          )}
          <button
            type="button"
            className="ns-modal-btn ns-pressable"
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => props.onCopy(snapshot.browser_share.short_access_code, "Access Code")}
          >
            Copy Access Code
          </button>
        </div>
      </ModalShell>
    );
  }

  if (modal.type === "send_text") {
    const peers: DiscoveredDevice[] = snapshot.nearby_devices;
    const chosenId = textTargetId || peers[0]?.profile.device_id || "";
    const submitText = async () => {
      if (!chosenId) {
        setFormError("Select a reachable device first.");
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
      <ModalShell theme={theme} title="Send Text or Link" subtitle="Delivered instantly over LAN" onClose={props.onClose}>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitText();
          }}
          style={{ display: "flex", flexDirection: "column", gap: 10 }}
        >
          {peers.length === 0 ? (
            <div style={{ fontSize: 13, color: theme.textMuted }}>
              No peers discovered yet. Connect manually or scan the network first.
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
            placeholder="Paste a URL, snippet, or note..."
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
              Send Note
            </button>
          </div>
        </form>
      </ModalShell>
    );
  }

  if (modal.type === "vault") {
    const handleUnlockSubmit = async () => {
      const trimmed = vaultPin.trim();
      if (trimmed.length < 4) {
        setFormError("PIN must be at least 4 characters.");
        return;
      }
      if (!props.vaultStatus.initialized && trimmed !== vaultConfirmPin.trim()) {
        setFormError("PIN confirmation does not match.");
        return;
      }
      const res = await props.onVaultUnlock(trimmed);
      if (res.ok) {
        setVaultPin("");
        setVaultConfirmPin("");
        setFormError(null);
      } else {
        setFormError(res.error || "Incorrect PIN or vault could not be unlocked.");
      }
    };

    return (
      <ModalShell
        theme={theme}
        title="Safe Vault (ChaCha20-Poly1305)"
        subtitle={
          props.vaultStatus.initialized
            ? props.vaultStatus.unlocked
              ? "Vault unlocked — PBKDF2-HMAC-SHA256 + per-file ChaCha20-Poly1305"
              : "Enter your personal vault PIN to unlock"
            : "Create a personal vault PIN (minimum 4 characters)"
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
                placeholder={props.vaultStatus.initialized ? "Enter vault PIN" : "Choose new PIN (4+ chars)"}
                aria-label="Vault PIN"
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
                placeholder="Confirm vault PIN"
                aria-label="Confirm vault PIN"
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
                  border: `1px solid ${theme.borderSubtle}`,
                  borderRadius: 14,
                  padding: "10px 12px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                  gap: 10,
                  flexWrap: "wrap",
                  fontSize: 12,
                }}
              >
                <span style={{ fontWeight: 600 }}>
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
                      borderRadius: 12,
                      padding: "9px 12px",
                      fontSize: 12,
                      gap: 10,
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontWeight: 700, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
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
      <ModalShell theme={theme} title="Trash & Restore" subtitle={`${props.trashItems.length} trashed item(s)`} onClose={props.onClose}>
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
                  borderRadius: 12,
                  padding: "9px 12px",
                  fontSize: 12,
                  gap: 10,
                }}
              >
                <div style={{ minWidth: 0 }}>
                  <div style={{ fontWeight: 700, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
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

  if (modal.type === "diagnostics") {
    const rep = props.diagnosticReport;
    return (
      <ModalShell
        theme={theme}
        title="Network & Firewall Diagnostics"
        subtitle={
          rep
            ? rep.overall_healthy
              ? "All local discovery and transfer checks passed"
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
                  : f.severity === "Warning"
                  ? theme.accentText
                  : theme.dangerText;
              const badgeBg =
                f.severity === "Healthy"
                  ? theme.okBg
                  : f.severity === "Warning"
                  ? theme.brandBlueSoft
                  : theme.dangerBg;
              return (
                <div
                  key={f.check_id}
                  style={{
                    background: theme.bgCardAlt,
                    border: `1px solid ${theme.borderSubtle}`,
                    borderRadius: 14,
                    padding: "10px 12px",
                    display: "grid",
                    gap: 4,
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
                    <span style={{ fontSize: 13, fontWeight: 700 }}>{f.title}</span>
                    <span
                      style={{
                        fontSize: 10.5,
                        fontWeight: 700,
                        padding: "2px 8px",
                        borderRadius: 999,
                        background: badgeBg,
                        color: badgeColor,
                      }}
                    >
                      {f.severity === "ActionRequired" ? "Action Required" : f.severity}
                    </span>
                  </div>
                  <div style={{ fontSize: 12, color: theme.textMuted, lineHeight: 1.4 }}>{f.plain_explanation}</div>
                  {f.suggested_fix && (
                    <div style={{ fontSize: 11.5, color: theme.textPrimary, fontWeight: 600 }}>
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
        <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
          <div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Multicast IPv4</div>
            <input
              className="ns-input"
              aria-label="Multicast IPv4"
              style={inputStyle(theme)}
              value={multicastAddr}
              onChange={(e) => setMulticastAddr(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Discovery UDP Port</div>
            <input
              className="ns-input"
              aria-label="Discovery UDP Port"
              style={inputStyle(theme)}
              value={discPort}
              onChange={(e) => setDiscPort(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Transfer TCP Port</div>
            <input
              className="ns-input"
              aria-label="Transfer TCP Port"
              style={inputStyle(theme)}
              value={xferPort}
              onChange={(e) => setXferPort(e.target.value)}
            />
          </div>
          <div>
            <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Web Share HTTP Port</div>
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
            borderRadius: 12,
            padding: "8px 11px",
            fontSize: 12,
            fontWeight: 600,
          }}
        >
          Transport Security: Mandatory E2EE (X25519 + ChaCha20-Poly1305)
        </div>

        {props.firewallCommand && (
          <div style={{ background: theme.bgCardAlt, borderRadius: 12, padding: 10, fontSize: 11, wordBreak: "break-all" }}>
            <div style={{ fontWeight: 700, marginBottom: 4 }}>OS Firewall Helper Command</div>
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
