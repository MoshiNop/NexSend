import React, { useState } from "react";
import type { CoreStateSnapshot, DiscoveredDevice } from "../../bridge";
import type { DesktopTheme } from "../../theme";
import { LucideCheck, LucideGlobe, LucideQrCode, LucideSend, LucideTabletSmartphone } from "../LucideIcons";
import { DeviceAvatar } from "../ShowcaseArtwork";
import { Popover, ScreenSharedProps, btnStyle, clampLines, platformLabel, protocolName, trustLabel } from "./shared";

/** The devices that files can be sent to now. */
export function devicesToSendTo(snapshot: CoreStateSnapshot): DiscoveredDevice[] {
  return snapshot.nearby_devices.filter((d) => d.trust_level !== "Blocked");
}

/** What the button says: it always names who gets the files. */
export function sendToLabel(devices: readonly DiscoveredDevice[], chosen: readonly string[]): string {
  const picked = devices.filter((d) => chosen.includes(d.profile.device_id));
  if (picked.length === 0) return "Choose a device";
  if (picked.length === 1) return `Send to ${picked[0].profile.display_name}`;
  return picked.length === devices.length ? `Send to all ${picked.length} devices` : `Send to ${picked.length} devices`;
}

/**
 * Who gets the files. The only device near is ticked at the start. One that appears later never
 * is, so files cannot go to a device that took the place of another at the last moment.
 */
export function useDeviceChoice(devices: readonly DiscoveredDevice[], preferredId = "") {
  const [picked, setPicked] = useState<string[]>(() => {
    const first = devices.find((d) => d.profile.device_id === preferredId) ?? (devices.length === 1 ? devices[0] : undefined);
    return first ? [first.profile.device_id] : [];
  });
  const ids = devices.map((d) => d.profile.device_id);
  const chosen = ids.filter((id) => picked.includes(id));
  return {
    chosen,
    toggle: (id: string) => setPicked(chosen.includes(id) ? chosen.filter((other) => other !== id) : [...chosen, id]),
    toggleAll: () => setPicked(chosen.length === ids.length ? [] : ids),
  };
}

export type DeviceChoice = ReturnType<typeof useDeviceChoice>;

/** The devices near as rows to tick, with one row for all of them. */
export function DeviceChoiceRows({
  theme,
  devices,
  choice,
  rowClass,
}: {
  theme: DesktopTheme;
  devices: readonly DiscoveredDevice[];
  choice: DeviceChoice;
  rowClass: string;
}) {
  const row = (key: string, on: boolean, run: () => void, picture: React.ReactNode, name: string, note: string, dropId?: string) => (
    <button
      key={key}
      type="button"
      role="checkbox"
      aria-checked={on}
      aria-label={name}
      data-peer-drop-id={dropId}
      className={rowClass}
      onClick={run}
    >
      <span className={on ? "ns-check is-on" : "ns-check"} aria-hidden="true">
        <LucideCheck size={14} />
      </span>
      <span style={{ width: 40, display: "grid", placeItems: "center", flexShrink: 0 }}>{picture}</span>
      <span style={{ flex: 1, minWidth: 0 }}>
        <span style={{ fontSize: 13.5, fontWeight: 500, lineHeight: 1.3, ...clampLines(2) }}>{name}</span>
        <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted, marginTop: 1 }}>{note}</span>
      </span>
    </button>
  );
  return (
    <>
      {devices.length > 1 &&
        row(
          "all",
          choice.chosen.length === devices.length,
          choice.toggleAll,
          <LucideTabletSmartphone size={22} />,
          "All devices",
          `${devices.length} near you`,
        )}
      {devices.map((peer) => {
        const { device_id, display_name, platform, form_factor } = peer.profile;
        const kind = peer.protocol_kind && peer.protocol_kind !== "NexSend" ? protocolName(peer.protocol_kind) : platformLabel(platform);
        return row(
          device_id,
          choice.chosen.includes(device_id),
          () => choice.toggle(device_id),
          <DeviceAvatar platform={platform} form={form_factor} seed={display_name} theme={theme} size={40} />,
          display_name,
          `${kind} · ${trustLabel(peer.trust_level)}`,
          device_id,
        );
      })}
    </>
  );
}

/** The choice of devices, attached to the button that sends. */
export function SendToPopover({
  p,
  anchor,
  onSend,
  onWebLink,
  onClose,
}: {
  p: ScreenSharedProps;
  anchor: HTMLElement;
  onSend: (deviceIds: string[]) => void;
  onWebLink: () => void;
  onClose: () => void;
}) {
  const { theme } = p;
  const devices = devicesToSendTo(p.snapshot);
  const choice = useDeviceChoice(devices);
  const ready = choice.chosen.length > 0;
  const finish = (run: () => void) => {
    onClose();
    run();
  };
  return (
    <Popover theme={theme} anchor={anchor} label="Send to" width={340} onClose={onClose}>
      <div className="ns-send-to">
        <div className="ns-send-to-head">
          <span style={{ fontSize: 15, fontWeight: 500 }}>Send to</span>
          <button type="button" className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => finish(onWebLink)}>
            <LucideGlobe size={15} />
            <span>Web link</span>
          </button>
        </div>
        {devices.length === 0 ? (
          <div style={{ display: "grid", gap: 12, padding: "2px 12px 10px", fontSize: 13.5, lineHeight: 1.5, color: theme.textMuted }}>
            <span>No devices found yet. Open NexSend on the other device, on the same network.</span>
            <button
              type="button"
              className="ns-pressable"
              style={btnStyle(theme, "neutral")}
              onClick={() => finish(() => p.onOpenModal({ type: "qr_connect" }))}
            >
              <LucideQrCode size={16} />
              <span>Pair with QR</span>
            </button>
          </div>
        ) : (
          <>
            <div className="ns-options ns-send-to-list" role="group" aria-label="Devices">
              <DeviceChoiceRows theme={theme} devices={devices} choice={choice} rowClass="ns-option" />
            </div>
            <button
              type="button"
              className="ns-pressable"
              style={{ ...btnStyle(theme, "primary", !ready), minHeight: 44, minWidth: 0 }}
              disabled={!ready}
              onClick={() => finish(() => onSend(choice.chosen))}
            >
              <LucideSend size={16} />
              <span style={{ overflow: "hidden", textOverflow: "ellipsis" }}>{sendToLabel(devices, choice.chosen)}</span>
            </button>
          </>
        )}
      </div>
    </Popover>
  );
}

/** Puts the waiting files on the web link and shows it. */
export async function shareStagedAsLink(p: ScreenSharedProps): Promise<void> {
  await p.onShareStagedToWeb();
  if (p.snapshot.browser_share.status !== "Running") {
    await p.onDispatch({ command: "set_browser_share_status", status: "Running" });
  }
  p.onNavigateTab("connect", "web");
}
