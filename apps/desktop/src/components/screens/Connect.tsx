import React, { useEffect, useRef, useState } from "react";
import { formatBytes } from "../../theme";
import { LucideCopy, LucideGlobe, LucideHash, LucideMessageSquare, LucidePlus, LucideQrCode, LucideSend, LucideX } from "../LucideIcons";
import { QrSvgPreview } from "../Modals";
import { SegmentedCodeStrip } from "../ShowcaseArtwork";
import {
  ChoiceMenu,
  ChoiceOption,
  PaneMenu,
  ScreenSharedProps,
  SectionHeader,
  StatusChip,
  SwitchToggle,
  ViewHeader,
  btnStyle,
  countOf,
  iconBtnStyle,
} from "./shared";

type LinkExpiry = "unlimited" | "one-time" | "1h" | "24h" | "7d";

const EXPIRY_OPTIONS: readonly ChoiceOption<LinkExpiry>[] = [
  { value: "1h", label: "After 1 hour" },
  { value: "24h", label: "After 24 hours" },
  { value: "7d", label: "After 7 days" },
  { value: "one-time", label: "After one download" },
  { value: "unlimited", label: "Never" },
];

function normalizeExpiry(raw: string | undefined): LinkExpiry {
  if (raw === "Never") return "unlimited";
  if (raw === "OneTime") return "one-time";
  return EXPIRY_OPTIONS.some((option) => option.value === raw) ? (raw as LinkExpiry) : "24h";
}

function generatePrivatePin(): string {
  const arr = new Uint32Array(1);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(arr);
  } else {
    arr[0] = Math.floor(Math.random() * 1_000_000);
  }
  return String(100000 + (arr[0] % 900000));
}

function generateRoomCode(): string {
  const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const arr = new Uint32Array(6);
  if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
    crypto.getRandomValues(arr);
  } else {
    for (let i = 0; i < arr.length; i += 1) {
      arr[i] = Math.floor(Math.random() * alphabet.length);
    }
  }
  return Array.from(arr, (v) => alphabet[v % alphabet.length]).join("");
}

export function CrossPlatformScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const wanted = p.sections.connect;
  // A room the user is already in stays reachable whatever the view preference.
  const roomShown = p.showAdvanced || snapshot.active_room !== null;
  const section = wanted === "room" && roomShown ? "room" : wanted === "pair" ? "pair" : "web";
  return (
    <div className="ns-panes">
      <PaneMenu
        label="Connect"
        current={section}
        onPick={(id) => p.onNavigateTab("connect", id)}
        groups={[
          {
            title: "Without the app",
            items: [
              { id: "web", label: "Web link", icon: <LucideGlobe size={17} />, badge: snapshot.browser_share.shared_items.length },
            ],
          },
          {
            title: "With the app",
            items: [
              { id: "pair", label: "Pair a device", icon: <LucideQrCode size={17} /> },
              ...(roomShown ? [{ id: "room", label: "Group room", icon: <LucideMessageSquare size={17} /> }] : []),
            ],
          },
        ]}
      />
      <section className="ns-pane ns-pane-view" aria-label="Connect">
        <div key={section} className="ns-view-body ns-reveal">
          {section === "pair" ? <PairView {...p} /> : section === "room" ? <RoomView {...p} /> : <WebLinkView {...p} />}
        </div>
      </section>
    </div>
  );
}

/* ---------- Pair a device ---------- */

function PairView(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState(false);
  const pairingUri = snapshot.local_pairing_uri ?? "";
  return (
    <>
      <ViewHeader
        theme={theme}
        title="Pair a device"
        subtitle="Devices on the same network find each other without this. Pair when one does not show up, or to trust it for good."
      />
      <div className="ns-duo">
        <section className="ns-side-card" style={{ background: theme.primaryContainer, color: theme.onPrimaryContainer }}>
          <SectionHeader theme={theme} title="From the other device" subtitle="Open NexSend there and scan this code" />
          <div className="ns-qr">
            <QrSvgPreview svg={p.pairingQrSvg} size={196} />
          </div>
          <div style={{ display: "grid", justifyItems: "center", gap: 8 }}>
            <span style={{ fontSize: 13, color: theme.textMuted }}>or type this code</span>
            <SegmentedCodeStrip code={snapshot.browser_share.short_access_code} dark={theme.isDark} />
          </div>
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "center" }}>
            <button
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => p.onCopy(snapshot.browser_share.short_access_code, "Pair code")}
            >
              <LucideCopy size={15} />
              <span>Copy code</span>
            </button>
            {pairingUri && (
              <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => p.onCopy(pairingUri, "Pairing link")}>
                Copy pairing link
              </button>
            )}
          </div>
        </section>

        <section className="ns-side-card" style={{ background: theme.bgCard }}>
          <SectionHeader theme={theme} title="From this computer" subtitle="Enter what the other device shows" />
          <form
            style={{ display: "grid", gap: 10 }}
            onSubmit={async (e) => {
              e.preventDefault();
              if (!code.trim() || busy) return;
              setBusy(true);
              try {
                if (await p.onDispatch({ command: "connect_by_manual_code", code: code.trim() })) {
                  setCode("");
                  p.onNotify("Device added");
                }
              } finally {
                setBusy(false);
              }
            }}
          >
            <input
              className="ns-input ns-field"
              aria-label="Code of the other device"
              placeholder="Code or pairing link"
              value={code}
              onChange={(e) => setCode(e.target.value)}
            />
            <button type="submit" className="ns-pressable" style={{ ...btnStyle(theme, "primary", !code.trim() || busy), minHeight: 44 }} disabled={!code.trim() || busy}>
              {busy ? "Connecting…" : "Connect"}
            </button>
          </form>
          <div className="ns-menu">
            <button type="button" className="ns-menu-btn" onClick={() => p.onOpenModal({ type: "qr_connect" })}>
              <LucideQrCode size={17} />
              <span>Scan its QR code</span>
            </button>
            <button type="button" className="ns-menu-btn" onClick={() => p.onOpenModal({ type: "manual_connect" })}>
              <LucideHash size={17} />
              <span>Use an IP address</span>
            </button>
          </div>
        </section>
      </div>
    </>
  );
}

/* ---------- Web link ---------- */

function WebLinkView(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const b = snapshot.browser_share;
  const settings = snapshot.settings;
  const [pinInput, setPinInput] = useState(settings.large_file_link_password || b.pin_code || "");
  const [showPin, setShowPin] = useState(false);
  const pinInputRef = useRef<HTMLInputElement | null>(null);

  // A PIN saved elsewhere replaces the field's text, except while the user is typing in it.
  useEffect(() => {
    if (typeof document === "undefined" || document.activeElement !== pinInputRef.current) {
      setPinInput(settings.large_file_link_password || b.pin_code || "");
    }
  }, [settings.large_file_link_password, b.pin_code]);

  const savedPin = (settings.large_file_link_password || b.pin_code || "").trim();
  const isPinDirty = pinInput.trim() !== savedPin;
  const pinOn = Boolean(b.pin_code) || settings.large_file_link_password_enabled;
  const expiry = normalizeExpiry(settings.large_file_link_expiry);
  const running = b.status === "Running";
  const staged = snapshot.staged_send_items;
  const expiringLink = b.share_url_with_slug?.trim() ?? "";

  const linkRow = (label: string, url: string) => (
    <div className="ns-link-row">
      <div style={{ flex: 1, minWidth: 0 }}>
        <div style={{ fontSize: 12.5, color: theme.textMuted }}>{label}</div>
        <div className="ns-fact" style={{ fontSize: 13, wordBreak: "break-all", marginTop: 2 }}>{url}</div>
      </div>
      <button type="button" className="ns-pressable" style={btnStyle(theme, "neutral")} aria-label={`Copy: ${label}`} onClick={() => p.onCopy(url, label)}>
        <LucideCopy size={15} />
        <span>Copy</span>
      </button>
    </div>
  );

  return (
    <div data-webshare-dropzone="true" style={{ display: "grid", gap: 24, gridTemplateColumns: "minmax(0, 1fr)" }}>
      <ViewHeader
        theme={theme}
        title="Web link"
        subtitle="Any phone or computer on this network can open the link in its browser, download your files and send files back."
      >
        <StatusChip theme={theme} tone={running ? "ok" : "neutral"}>
          {running ? (b.has_approved_visitor ? "On, someone is connected" : "On") : "Off"}
        </StatusChip>
        <button
          className="ns-pressable"
          style={{ ...btnStyle(theme, running ? "danger" : "primary"), minHeight: 44, padding: "0 22px" }}
          onClick={() => void p.onDispatch({ command: "set_browser_share_status", status: running ? "Stopped" : "Running" })}
        >
          {running ? "Turn off" : "Turn on"}
        </button>
      </ViewHeader>

      <div className="ns-duo">
        <section
          className="ns-side-card"
          style={{ background: theme.primaryContainer, color: theme.onPrimaryContainer }}
        >
          <div className="ns-qr" style={{ opacity: running ? 1 : 0.4 }}>
            <QrSvgPreview svg={p.qrSvg} size={188} />
          </div>
          <div style={{ fontSize: 13.5, textAlign: "center", lineHeight: 1.5, color: theme.textMuted }}>
            {running ? "Scan with any phone camera, or send the link." : "Turn the web link on to use this code."}
          </div>
          {linkRow("Link", b.url)}
          {expiringLink && linkRow("Link that expires", expiringLink)}
          {b.link_expired && (
            <div role="status" style={{ fontSize: 13, color: theme.dangerText, fontWeight: 500, lineHeight: 1.5 }}>
              This link has expired. Choose another expiry, or turn the web link off and on again, to get a new one.
            </div>
          )}
        </section>

        <section className="ns-side-card" style={{ background: theme.bgCard }}>
          <SectionHeader theme={theme} title="Files on the link" subtitle={b.shared_items.length > 0 ? countOf(b.shared_items.length, "file") : undefined} />
          {b.shared_items.length > 0 ? (
            <div className="ns-list" style={{ maxHeight: 260, overflowY: "auto" }}>
              {b.shared_items.map((item) => (
                <div key={item.item_id} className="ns-row" style={{ minHeight: 46, padding: "5px 6px 5px 14px" }}>
                  <span style={{ flex: 1, minWidth: 0, fontSize: 13.5, overflowWrap: "anywhere" }}>{item.display_name}</span>
                  <span className="ns-fact" style={{ color: theme.textMuted, flexShrink: 0 }}>{formatBytes(item.size_bytes)}</span>
                  <button
                    type="button"
                    className="ns-pressable ns-icon-btn"
                    style={iconBtnStyle(theme)}
                    aria-label={`Remove ${item.display_name} from the link`}
                    title="Remove"
                    onClick={async () => {
                      if (await p.onDispatch({ command: "remove_browser_shared_item", item_id: item.item_id })) {
                        p.onNotify(`"${item.display_name}" is no longer shared`);
                      }
                    }}
                  >
                    <LucideX size={16} />
                  </button>
                </div>
              ))}
            </div>
          ) : (
            <div style={{ fontSize: 13.5, color: theme.textMuted, lineHeight: 1.55 }}>
              Nothing shared yet. Drop files here or choose them. Only what you add can be downloaded.
            </div>
          )}
          <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
            <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => void p.onPickAndStage(false, false, true)}>
              <LucidePlus size={16} />
              <span>Add files</span>
            </button>
            <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onPickAndStage(true, false, true)}>
              Add folder
            </button>
            {staged.length > 0 && (
              <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => void p.onShareStagedToWeb()}>
                Add the {countOf(staged.length, "file")} ready to send
              </button>
            )}
          </div>
          <button className="ns-pressable" style={{ ...btnStyle(theme, "text"), justifySelf: "start" }} onClick={p.onOpenDownloads}>
            Open downloads folder
          </button>
        </section>
      </div>

      <section style={{ display: "grid", gap: 10 }}>
        <SectionHeader theme={theme} title="Who can use the link" />
        <div className="ns-list">
          <ChoiceMenu
            theme={theme}
            row
            label="Link expires"
            options={EXPIRY_OPTIONS}
            value={expiry}
            onPick={(next) => {
              const pin = !settings.large_file_link_password_enabled
                ? pinInput
                : pinInput.trim().length >= 4
                ? pinInput.trim()
                : generatePrivatePin();
              void p.onDispatch({
                command: "set_large_file_link_options",
                expiry: next,
                password_enabled: settings.large_file_link_password_enabled,
                password: pin,
              });
            }}
          />
          <SwitchToggle
            theme={theme}
            label="Ask me before a new visitor gets in"
            checked={b.require_visitor_approval ?? true}
            onChange={(checked) => void p.onDispatch({ command: "set_browser_share_require_visitor_approval", require_approval: checked })}
          />
          <SwitchToggle
            theme={theme}
            label="Ask me before a visitor sends files here"
            checked={b.require_upload_approval}
            onChange={(checked) => void p.onDispatch({ command: "set_browser_share_require_approval", require_approval: checked })}
          />
          <SwitchToggle
            theme={theme}
            label="Protect with a PIN"
            checked={pinOn}
            onChange={(checked) => {
              const saved = settings.large_file_link_password?.trim() ?? "";
              const pin = pinInput.trim().length >= 4 ? pinInput.trim() : saved.length >= 4 ? saved : generatePrivatePin();
              if (checked) setPinInput(pin);
              void p.onDispatch({
                command: "set_large_file_link_options",
                expiry,
                password_enabled: checked,
                password: checked ? pin : "",
              });
            }}
          />
          {pinOn && (
            <form
              className="ns-row ns-reveal"
              style={{ flexWrap: "wrap", gap: 8 }}
              onSubmit={(e) => {
                e.preventDefault();
                if (pinInput.trim().length < 4) {
                  p.onNotify("The PIN needs at least 4 characters.");
                  return;
                }
                void p.onDispatch({ command: "set_large_file_link_options", expiry, password_enabled: true, password: pinInput.trim() });
              }}
            >
              <input
                ref={pinInputRef}
                type={showPin ? "text" : "password"}
                className="ns-input ns-field"
                aria-label="Web share PIN"
                placeholder="At least 4 characters"
                value={pinInput}
                onChange={(e) => setPinInput(e.target.value)}
                style={{ flex: "1 1 140px" }}
              />
              <button type="button" className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => setShowPin((v) => !v)}>
                {showPin ? "Hide" : "Show"}
              </button>
              <button type="submit" className="ns-pressable" style={btnStyle(theme, "primary", !isPinDirty)} disabled={!isPinDirty}>
                {isPinDirty ? "Save PIN" : "Saved"}
              </button>
            </form>
          )}
        </div>
      </section>
    </div>
  );
}

/* ---------- Group room ---------- */

function RoomView(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  const room = snapshot.active_room;
  const [roomInput, setRoomInput] = useState(room?.room_code ?? "");
  const [note, setNote] = useState("");
  const staged = snapshot.staged_send_items;

  if (!room) {
    return (
      <>
        <ViewHeader theme={theme} title="Group room" subtitle="Everyone who enters the same code can share files and short notes with the whole group." />
        <form
          className="ns-side-card"
          style={{ background: theme.bgCard, maxWidth: 460 }}
          onSubmit={(e) => {
            e.preventDefault();
            const trimmed = roomInput.trim();
            if (trimmed.length > 0 && trimmed.length < 4) {
              p.onNotify("A room code needs at least 4 characters. Leave it empty to get a new one.");
              return;
            }
            const code = trimmed || generateRoomCode();
            setRoomInput(code);
            void p.onDispatch({ command: "create_or_join_room", room_code: code });
          }}
        >
          <input
            className="ns-input ns-field"
            aria-label="Room code"
            placeholder="Room code"
            value={roomInput}
            onChange={(e) => setRoomInput(e.target.value.toUpperCase())}
          />
          <button type="submit" className="ns-pressable" style={{ ...btnStyle(theme, "primary"), minHeight: 44 }}>
            {roomInput.trim() ? "Join room" : "Start a new room"}
          </button>
        </form>
      </>
    );
  }

  const members = Object.values(room.members);
  return (
    <>
      <ViewHeader theme={theme} title={`Room ${room.room_code}`} subtitle={countOf(members.length, "member")}>
        <button className="ns-pressable" style={btnStyle(theme, "neutral")} onClick={() => p.onCopy(room.room_code, "Room code")}>
          <LucideCopy size={15} />
          <span>Copy code</span>
        </button>
        <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => void p.onDispatch({ command: "leave_room" })}>
          Leave room
        </button>
      </ViewHeader>
      <div style={{ display: "flex", flexWrap: "wrap", gap: 6 }}>
        {members.map((m) => (
          <StatusChip key={m.device_id} theme={theme} tone={m.device_id === snapshot.local_profile.device_id ? "neutral" : "accent"}>
            {m.display_name}
          </StatusChip>
        ))}
      </div>
      <div style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
        <button
          type="button"
          className="ns-pressable"
          style={{ ...btnStyle(theme, "primary"), minHeight: 44 }}
          onClick={() => void (staged.length > 0 ? p.onShareStagedToRoom() : p.onPickAndStage(false, false))}
        >
          <LucideSend size={16} />
          <span>{staged.length > 0 ? `Send ${countOf(staged.length, "file")} to the room` : "Choose files for the room"}</span>
        </button>
      </div>
      <section style={{ display: "grid", gap: 10 }}>
        <SectionHeader theme={theme} title="Shared in this room" />
        <div className="ns-list">
          {room.dropped_items.length === 0 && (
            <div className="ns-row" style={{ fontSize: 13.5, color: theme.textMuted }}>Nothing yet.</div>
          )}
          {room.dropped_items.map((item) => (
            <div key={item.item_id} className="ns-row">
              <span style={{ flex: 1, minWidth: 0, fontSize: 13.5, overflowWrap: "anywhere" }}>
                <b style={{ fontWeight: 500 }}>{item.sender_name}</b> {item.title}
              </span>
              <span className="ns-fact" style={{ color: theme.textMuted, flexShrink: 0 }}>{formatBytes(item.size_bytes)}</span>
            </div>
          ))}
          <form
            className="ns-row"
            style={{ gap: 8 }}
            onSubmit={(e) => {
              e.preventDefault();
              const title = note.trim();
              if (!title) return;
              void p.onDispatch({ command: "drop_room_item", title, size_bytes: title.length });
              setNote("");
            }}
          >
            <input
              className="ns-input ns-field"
              aria-label="Note to the room"
              placeholder="Write a note to the room"
              value={note}
              onChange={(e) => setNote(e.target.value)}
              style={{ flex: 1 }}
            />
            <button type="submit" className="ns-pressable" style={btnStyle(theme, "soft", !note.trim())} disabled={!note.trim()}>
              Post
            </button>
          </form>
        </div>
      </section>
    </>
  );
}

