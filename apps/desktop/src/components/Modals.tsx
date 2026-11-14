import React, { useEffect, useState } from "react";
import {
  BrowserUploadRequest,
  CoreCommand,
  CoreStateSnapshot,
  DesktopFileEntry,
  DesktopStorageReport,
  DiscoveredDevice,
  IncomingTransferPrompt,
  ReceiverDecisionChoice,
  TrashItem,
  VaultItem,
} from "../bridge";
import { DesktopTheme, formatBytes } from "../theme";

export type ActiveModal =
  | null
  | { type: "manual_connect" }
  | { type: "qr_connect" }
  | { type: "send_text"; preselectedDeviceId?: string }
  | { type: "alias_edit"; currentAlias: string }
  | { type: "vault" }
  | { type: "trash" }
  | { type: "zip" }
  | { type: "storage" }
  | { type: "lan_config" };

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
          color: "#6F6B65",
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
  onClose: () => void;
  dismissOnBackdropClick?: boolean;
  children: React.ReactNode;
}

function ModalShell({
  theme,
  title,
  subtitle,
  onClose,
  dismissOnBackdropClick = true,
  children,
}: ModalShellProps) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        onClose();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const titleId = "nexsend-modal-title";

  return (
    <div
      style={{
        position: "fixed",
        inset: 0,
        zIndex: 80,
        background: "rgba(18, 16, 14, 0.56)",
        backdropFilter: "blur(6px)",
        display: "grid",
        placeItems: "center",
        padding: 20,
      }}
      onClick={dismissOnBackdropClick ? onClose : undefined}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        style={{
          width: "min(540px, 100%)",
          maxHeight: "86vh",
          overflowY: "auto",
          background: theme.bgCard,
          color: theme.textPrimary,
          borderRadius: 24,
          border: `1px solid ${theme.borderSubtle}`,
          boxShadow: "0 24px 60px rgba(0, 0, 0, 0.35)",
          padding: 22,
          display: "flex",
          flexDirection: "column",
          gap: 14,
        }}
        onClick={(e) => e.stopPropagation()}
      >
        <div style={{ display: "flex", alignItems: "flex-start", justifyContent: "space-between", gap: 12 }}>
          <div>
            <div id={titleId} style={{ fontSize: 18, fontWeight: 700 }}>
              {title}
            </div>
            {subtitle && (
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 3 }}>{subtitle}</div>
            )}
          </div>
          <button
            onClick={onClose}
            aria-label="Close dialog"
            style={{
              border: "none",
              background: theme.bgPill,
              color: theme.textPrimary,
              borderRadius: 999,
              padding: "6px 12px",
              fontSize: 12,
              fontWeight: 600,
              cursor: "pointer",
            }}
          >
            Close
          </button>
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
      ? theme.brandBlue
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
    border: "none",
    borderRadius: 12,
    padding: "9px 14px",
    fontSize: 13,
    fontWeight: 600,
    background: bg,
    color: fg,
    cursor: disabled ? "not-allowed" : "pointer",
    opacity: disabled ? 0.55 : 1,
  };
}

function inputStyle(theme: DesktopTheme): React.CSSProperties {
  return {
    width: "100%",
    boxSizing: "border-box",
    borderRadius: 12,
    border: `1px solid ${theme.borderSubtle}`,
    background: theme.bgCardAlt,
    color: theme.textPrimary,
    padding: "10px 12px",
    fontSize: 13,
    outline: "none",
  };
}

function InlineError({ theme, message }: { theme: DesktopTheme; message: string | null }) {
  if (!message) return null;
  return (
    <div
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
      onClose={() => onRespond(prompt.transfer_id, "Decline")}
      dismissOnBackdropClick={false}
    >
      {prompt.sas && (
        <div
          style={{
            background: theme.brandBlueSoft,
            borderRadius: 14,
            padding: 12,
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            gap: 10,
          }}
        >
          <div>
            <div style={{ fontSize: 11, fontWeight: 700, color: theme.brandBlue }}>SAS VERIFICATION</div>
            <div style={{ fontSize: 18, fontWeight: 800, letterSpacing: 2 }}>{prompt.sas.digits}</div>
          </div>
          <div style={{ fontSize: 20 }}>{prompt.sas.emojis.join(" ")}</div>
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
      onClose={() => onRespond(request.request_id, false, false)}
      dismissOnBackdropClick={false}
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

export interface UtilityModalsProps {
  modal: ActiveModal;
  theme: DesktopTheme;
  snapshot: CoreStateSnapshot;
  qrSvg: string;
  downloads: DesktopFileEntry[];
  storageReport: DesktopStorageReport | null;
  vaultStatus: { initialized: boolean; unlocked: boolean };
  vaultItems: VaultItem[];
  trashItems: TrashItem[];
  firewallCommand: string;
  onClose: () => void;
  onDispatch: (cmd: CoreCommand) => Promise<boolean>;
  onSendText: (targetDeviceId: string, text: string) => Promise<boolean>;
  onVaultUnlock: (pin: string) => Promise<boolean>;
  onVaultLockVault: () => Promise<void>;
  onVaultLockPick: () => Promise<void>;
  onVaultLockPath: (path: string) => Promise<void>;
  onVaultRestore: (id: string) => Promise<void>;
  onTrashRestore: (id: string) => Promise<void>;
  onTrashEmpty: () => Promise<void>;
  onZipCreate: (archiveName: string) => Promise<void>;
  onZipExtract: () => Promise<void>;
  onCleanJunk: () => Promise<void>;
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
  const { modal, theme, snapshot, qrSvg } = props;
  const [manualIp, setManualIp] = useState("");
  const [manualPort, setManualPort] = useState(String(snapshot.settings.transfer_port || 53319));
  const [manualCode, setManualCode] = useState("");
  const [aliasInput, setAliasInput] = useState(snapshot.local_profile.display_name);
  const [textTargetId, setTextTargetId] = useState<string>(snapshot.nearby_devices[0]?.profile.device_id ?? "");
  const [textBody, setTextBody] = useState("");
  const [vaultPin, setVaultPin] = useState("");
  const [vaultConfirmPin, setVaultConfirmPin] = useState("");
  const [showVaultPin, setShowVaultPin] = useState(false);
  const [confirmTrashEmpty, setConfirmTrashEmpty] = useState(false);
  const [zipName, setZipName] = useState("NexSend_Archive.zip");
  const [formError, setFormError] = useState<string | null>(null);

  const [multicastAddr, setMulticastAddr] = useState(snapshot.settings.multicast_address);
  const [discPort, setDiscPort] = useState(String(snapshot.settings.discovery_port));
  const [xferPort, setXferPort] = useState(String(snapshot.settings.transfer_port));
  const [webPort, setWebPort] = useState(String(snapshot.settings.browser_share_port));
  const [ignoreVpn, setIgnoreVpn] = useState(snapshot.settings.ignore_virtual_vpn_interfaces);
  const [encEnabled, setEncEnabled] = useState(snapshot.settings.encryption_enabled);

  useEffect(() => {
    setFormError(null);
    setConfirmTrashEmpty(false);
    if (!modal) return;
    if (modal.type === "alias_edit") {
      setAliasInput(modal.currentAlias || snapshot.local_profile.display_name);
    } else if (modal.type === "manual_connect" || modal.type === "qr_connect") {
      setManualPort(String(snapshot.settings.transfer_port || 53319));
      setManualCode("");
    } else if (modal.type === "send_text") {
      setTextTargetId(modal.preselectedDeviceId ?? snapshot.nearby_devices[0]?.profile.device_id ?? "");
    } else if (modal.type === "lan_config") {
      setMulticastAddr(snapshot.settings.multicast_address);
      setDiscPort(String(snapshot.settings.discovery_port));
      setXferPort(String(snapshot.settings.transfer_port));
      setWebPort(String(snapshot.settings.browser_share_port));
      setIgnoreVpn(snapshot.settings.ignore_virtual_vpn_interfaces);
      setEncEnabled(snapshot.settings.encryption_enabled);
    } else if (modal.type === "vault") {
      setVaultPin("");
      setVaultConfirmPin("");
      setShowVaultPin(false);
    }
  }, [modal, snapshot.local_profile.display_name, snapshot.nearby_devices, snapshot.settings]);

  if (!modal) return null;

  if (modal.type === "alias_edit") {
    return (
      <ModalShell theme={theme} title="Device Identity" subtitle="Visible to nearby peers" onClose={props.onClose}>
        <input
          style={inputStyle(theme)}
          value={aliasInput}
          onChange={(e) => {
            setFormError(null);
            setAliasInput(e.target.value);
          }}
          placeholder="Device alias"
        />
        <InlineError theme={theme} message={formError} />
        <div style={{ display: "flex", justifyContent: "space-between", gap: 8 }}>
          <button
            style={pillButtonStyle(theme, "secondary")}
            onClick={async () => {
              const ok = await props.onDispatch({ command: "generate_random_alias" });
              if (ok) props.onClose();
            }}
          >
            Randomize
          </button>
          <button
            style={pillButtonStyle(theme, "primary")}
            onClick={async () => {
              if (!aliasInput.trim()) {
                setFormError("Device alias cannot be empty.");
                return;
              }
              const ok = await props.onDispatch({ command: "set_device_alias", alias: aliasInput.trim() });
              if (ok) props.onClose();
            }}
          >
            Save Alias
          </button>
        </div>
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
        <div style={{ fontSize: 12, fontWeight: 700, color: theme.textMuted }}>CONNECT BY SHORT CODE OR TICKET</div>
        <div style={{ display: "flex", gap: 8 }}>
          <input
            style={inputStyle(theme)}
            value={manualCode}
            onChange={(e) => {
              setFormError(null);
              setManualCode(e.target.value);
            }}
            placeholder="e.g. nexsend://pair?... or 6-char code"
          />
          <button
            style={pillButtonStyle(theme, "primary")}
            onClick={async () => {
              if (!manualCode.trim()) {
                setFormError("Enter a pairing code or ticket URI.");
                return;
              }
              const ok = await props.onDispatch({ command: "connect_by_manual_code", code: manualCode.trim() });
              if (ok) props.onClose();
            }}
          >
            Join
          </button>
        </div>

        <div style={{ height: 1, background: theme.borderSubtle, margin: "4px 0" }} />

        <div style={{ fontSize: 12, fontWeight: 700, color: theme.textMuted }}>CONNECT DIRECTLY BY IP & PORT</div>
        <div style={{ display: "grid", gridTemplateColumns: "2fr 1fr", gap: 8 }}>
          <input
            style={inputStyle(theme)}
            value={manualIp}
            onChange={(e) => {
              setFormError(null);
              setManualIp(e.target.value);
            }}
            placeholder="192.168.1.42"
          />
          <input
            style={inputStyle(theme)}
            value={manualPort}
            onChange={(e) => {
              setFormError(null);
              setManualPort(e.target.value);
            }}
            placeholder="53319"
          />
        </div>
        <InlineError theme={theme} message={formError} />
        <button
          style={pillButtonStyle(theme, "primary")}
          onClick={async () => {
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
        >
          Add Peer Endpoint
        </button>
      </ModalShell>
    );
  }

  if (modal.type === "qr_connect") {
    return (
      <ModalShell
        theme={theme}
        title="Scan QR & Local Access"
        subtitle={`Access code: ${snapshot.browser_share.short_access_code}`}
        onClose={props.onClose}
      >
        <div style={{ display: "flex", flexDirection: "column", alignItems: "center", gap: 12 }}>
          <QrSvgPreview svg={qrSvg} size={196} />
          <div style={{ fontSize: 12, color: theme.textMuted, textAlign: "center", wordBreak: "break-all" }}>
            {snapshot.browser_share.url}
          </div>
        </div>
        <div style={{ display: "flex", gap: 8 }}>
          <input
            style={inputStyle(theme)}
            value={manualCode}
            onChange={(e) => {
              setFormError(null);
              setManualCode(e.target.value);
            }}
            placeholder="Paste scanned QR URI or peer access code..."
          />
          <button
            style={pillButtonStyle(theme, "primary")}
            onClick={async () => {
              if (!manualCode.trim()) {
                setFormError("Paste a QR link or pairing code first.");
                return;
              }
              const ok = await props.onDispatch({ command: "connect_by_manual_code", code: manualCode.trim() });
              if (ok) props.onClose();
            }}
          >
            Pair
          </button>
        </div>
        <InlineError theme={theme} message={formError} />
        <div style={{ display: "flex", justifyContent: "space-between", gap: 8 }}>
          <button
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => props.onCopy(snapshot.browser_share.url, "Browser Share URL")}
          >
            Copy URL
          </button>
          <button
            style={pillButtonStyle(theme, "secondary")}
            onClick={() => props.onCopy(snapshot.browser_share.short_access_code, "Access Code")}
          >
            Copy Code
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
        {peers.length === 0 ? (
          <div style={{ fontSize: 13, color: theme.textMuted }}>
            No peers discovered yet. Connect manually or scan the network first.
          </div>
        ) : (
          <select
            style={inputStyle(theme)}
            value={chosenId}
            onChange={(e) => setTextTargetId(e.target.value)}
          >
            {peers.map((p) => (
              <option key={p.profile.device_id} value={p.profile.device_id}>
                {p.profile.display_name} ({p.endpoints[0]?.address ?? p.profile.platform})
              </option>
            ))}
          </select>
        )}
        <textarea
          style={{ ...inputStyle(theme), minHeight: 110, resize: "vertical", fontFamily: "inherit" }}
          placeholder="Paste a URL, snippet, or note..."
          value={textBody}
          onChange={(e) => {
            setFormError(null);
            setTextBody(e.target.value);
          }}
        />
        <InlineError theme={theme} message={formError} />
        <div style={{ display: "flex", justifyContent: "flex-end", gap: 8 }}>
          <button
            style={pillButtonStyle(theme, "primary", !chosenId || !textBody.trim())}
            disabled={!chosenId || !textBody.trim()}
            onClick={submitText}
          >
            Send Note
          </button>
        </div>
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
      const ok = await props.onVaultUnlock(trimmed);
      if (ok) {
        setVaultPin("");
        setVaultConfirmPin("");
        setFormError(null);
      } else {
        setFormError("Incorrect PIN or vault could not be unlocked.");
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
          <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
            <div style={{ display: "flex", gap: 8 }}>
              <input
                type={showVaultPin ? "text" : "password"}
                style={inputStyle(theme)}
                value={vaultPin}
                onChange={(e) => {
                  setFormError(null);
                  setVaultPin(e.target.value);
                }}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void handleUnlockSubmit();
                }}
                placeholder={props.vaultStatus.initialized ? "Enter vault PIN" : "Choose new PIN (4+ chars)"}
              />
              <button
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
                style={inputStyle(theme)}
                value={vaultConfirmPin}
                onChange={(e) => {
                  setFormError(null);
                  setVaultConfirmPin(e.target.value);
                }}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void handleUnlockSubmit();
                }}
                placeholder="Confirm vault PIN"
              />
            )}
            <InlineError theme={theme} message={formError} />
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button style={pillButtonStyle(theme, "primary")} onClick={() => void handleUnlockSubmit()}>
                {props.vaultStatus.initialized ? "Unlock" : "Create & Unlock"}
              </button>
            </div>
          </div>
        ) : (
          <>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
              <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                <button style={pillButtonStyle(theme, "primary")} onClick={props.onVaultLockPick}>
                  + Pick File to Lock
                </button>
                {props.downloads.slice(0, 2).map((d) => (
                  <button
                    key={d.path}
                    style={pillButtonStyle(theme, "secondary")}
                    onClick={() => props.onVaultLockPath(d.path)}
                  >
                    Lock {d.name}
                  </button>
                ))}
              </div>
              <button style={pillButtonStyle(theme, "danger")} onClick={props.onVaultLockVault}>
                Lock Vault
              </button>
            </div>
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

  if (modal.type === "zip") {
    return (
      <ModalShell
        theme={theme}
        title="Zip / Unzip Utility"
        subtitle="Compress staged files or extract an archive safely into Downloads"
        onClose={props.onClose}
      >
        <div style={{ fontSize: 12, color: theme.textMuted }}>
          Currently staged files: {snapshot.staged_send_items.length}. Creating a Zip will compress staged items (or prompt you to pick files).
        </div>
        <div style={{ display: "flex", gap: 8 }}>
          <input
            style={inputStyle(theme)}
            value={zipName}
            onChange={(e) => {
              setFormError(null);
              setZipName(e.target.value);
            }}
            placeholder="Archive name (.zip)"
          />
          <button
            style={pillButtonStyle(theme, "primary")}
            onClick={() => {
              if (!zipName.trim()) {
                setFormError("Archive name cannot be empty.");
                return;
              }
              void props.onZipCreate(zipName.trim());
            }}
          >
            Create Zip
          </button>
        </div>
        <InlineError theme={theme} message={formError} />
        <button style={pillButtonStyle(theme, "secondary")} onClick={props.onZipExtract}>
          Pick .zip Archive to Extract Safely
        </button>
      </ModalShell>
    );
  }

  if (modal.type === "storage") {
    const r = props.storageReport;
    return (
      <ModalShell theme={theme} title="Storage Analyzer" subtitle="Live filesystem capacity & Downloads cleanup" onClose={props.onClose}>
        {r ? (
          <>
            <div style={{ background: theme.bgCardAlt, borderRadius: 14, padding: 14 }}>
              <div style={{ display: "flex", justifyContent: "space-between", fontSize: 13, fontWeight: 700 }}>
                <span>Used: {formatBytes(r.used_bytes)}</span>
                <span>Total: {formatBytes(r.total_bytes)}</span>
              </div>
              <div style={{ height: 10, borderRadius: 99, background: theme.bgPill, overflow: "hidden", marginTop: 8 }}>
                <div
                  style={{
                    width: `${r.total_bytes > 0 ? Math.min(100, (r.used_bytes / r.total_bytes) * 100) : 0}%`,
                    height: "100%",
                    background: theme.brandBlue,
                  }}
                />
              </div>
              <div style={{ fontSize: 12, color: theme.textMuted, marginTop: 8 }}>
                Free: {formatBytes(r.free_bytes)} • Downloads: {formatBytes(r.downloads_bytes)} • Stale partials/junk:{" "}
                {formatBytes(r.junk_bytes)}
              </div>
            </div>
            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 8 }}>
              {Object.entries(r.category_bytes).map(([cat, bytes]) => (
                <div
                  key={cat}
                  style={{
                    background: theme.bgCardAlt,
                    borderRadius: 12,
                    padding: "9px 12px",
                    display: "flex",
                    justifyContent: "space-between",
                    fontSize: 12,
                  }}
                >
                  <span style={{ fontWeight: 600 }}>{cat}</span>
                  <span style={{ color: theme.textMuted }}>{formatBytes(bytes)}</span>
                </div>
              ))}
            </div>
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button style={pillButtonStyle(theme, "primary")} onClick={props.onCleanJunk}>
                Clean Junk & Partial Files
              </button>
            </div>
          </>
        ) : (
          <div style={{ fontSize: 13, color: theme.textMuted }}>Loading storage report...</div>
        )}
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
      <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
        <div>
          <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Multicast IPv4</div>
          <input style={inputStyle(theme)} value={multicastAddr} onChange={(e) => setMulticastAddr(e.target.value)} />
        </div>
        <div>
          <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Discovery UDP Port</div>
          <input style={inputStyle(theme)} value={discPort} onChange={(e) => setDiscPort(e.target.value)} />
        </div>
        <div>
          <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Transfer TCP Port</div>
          <input style={inputStyle(theme)} value={xferPort} onChange={(e) => setXferPort(e.target.value)} />
        </div>
        <div>
          <div style={{ fontSize: 11, color: theme.textMuted, marginBottom: 4 }}>Web Share HTTP Port</div>
          <input style={inputStyle(theme)} value={webPort} onChange={(e) => setWebPort(e.target.value)} />
        </div>
      </div>

      <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 13 }}>
        <input type="checkbox" checked={ignoreVpn} onChange={(e) => setIgnoreVpn(e.target.checked)} />
        Ignore virtual VPN interfaces
      </label>
      <label style={{ display: "flex", alignItems: "center", gap: 8, fontSize: 13 }}>
        <input type="checkbox" checked={encEnabled} onChange={(e) => setEncEnabled(e.target.checked)} />
        Enable E2EE transport framing
      </label>

      {props.firewallCommand && (
        <div style={{ background: theme.bgCardAlt, borderRadius: 12, padding: 10, fontSize: 11, wordBreak: "break-all" }}>
          <div style={{ fontWeight: 700, marginBottom: 4 }}>OS Firewall Helper Command</div>
          <div>{props.firewallCommand}</div>
        </div>
      )}

      <InlineError theme={theme} message={formError} />

      <div style={{ display: "flex", justifyContent: "space-between", flexWrap: "wrap", gap: 8 }}>
        <button
          style={pillButtonStyle(theme, "secondary")}
          onClick={() => props.onCopy(props.firewallCommand, "Firewall command")}
        >
          Copy Firewall Cmd
        </button>
        <div style={{ display: "flex", gap: 8 }}>
          <button
            style={pillButtonStyle(theme, snapshot.server_running ? "danger" : "secondary")}
            onClick={() => props.onDispatch({ command: "set_server_running", running: !snapshot.server_running })}
          >
            {snapshot.server_running ? "Pause Listeners" : "Resume Listeners"}
          </button>
          <button
            style={pillButtonStyle(theme, "primary")}
            onClick={async () => {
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
                encryption_enabled: encEnabled,
              });
              if (ok) props.onClose();
            }}
          >
            Apply & Rebind
          </button>
        </div>
      </div>
    </ModalShell>
  );
}
