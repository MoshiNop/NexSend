import React from "react";
import nexsendIconUrl from "../assets/nexsend-icon.png";
import type { DeviceFormFactor } from "../bridge";
import type { DesktopTheme } from "../theme";
import { DevicePicture } from "./PaperArt";

export function NexSendLogoMark({ size = 38 }: { size?: number }) {
  return (
    <img
      src={nexsendIconUrl}
      width={size}
      height={size}
      alt="NexSend"
      draggable={false}
      style={{ width: size, height: size, display: "block", flexShrink: 0, userSelect: "none" }}
    />
  );
}

/**
 * A device, drawn as what it is. Its screen has a color picked from its name, so the same device
 * looks the same everywhere it appears. A chosen device stands on a disc of the accent.
 */
export function DeviceAvatar({
  platform,
  form,
  seed,
  theme,
  size = 40,
  selected = false,
}: {
  platform: string;
  form?: DeviceFormFactor | null;
  /** The device's name. */
  seed: string;
  theme: DesktopTheme;
  size?: number | string;
  selected?: boolean;
}) {
  return (
    <span aria-hidden="true" className={selected ? "ns-device-picture is-selected" : "ns-device-picture"} style={{ width: size, height: size }}>
      <DevicePicture platform={platform} name={seed} form={form} dark={theme.isDark} size="100%" />
    </span>
  );
}

/** The pairing code, one box per character. The boxes shrink with the card they are in. */
export function SegmentedCodeStrip({
  code,
  dark,
}: {
  code: string;
  dark: boolean;
}) {
  const digits = code.replace(/[^0-9A-Za-z]/g, "").slice(0, 8).split("");
  // A code of an even length is read in two halves, so it is shown in two.
  const second = digits.length % 2 === 0 ? digits.length / 2 : -1;
  return (
    <div className="ns-code-strip" aria-label={`Pairing code ${code}`}>
      {digits.map((ch, idx) => (
        <span
          key={`${idx}-${ch}`}
          className={idx === second ? "ns-code-slot is-second-half" : "ns-code-slot"}
          data-dark={dark ? "true" : "false"}
        >
          {ch}
        </span>
      ))}
    </div>
  );
}

const DIAL_TICKS = 72;

/**
 * Transfer progress as a dial of ticks: each tick lights as its share of the transfer completes,
 * and the newest one carries the accent. The percentage is the figure in the middle.
 */
export function TransferDial({
  percent,
  size = 240,
  caption,
  theme,
}: {
  percent: number;
  size?: number;
  caption: string;
  theme: DesktopTheme;
}) {
  const clamped = Math.max(0, Math.min(100, percent));
  const lit = Math.round((clamped / 100) * DIAL_TICKS);

  return (
    <div
      style={{
        position: "relative",
        width: size,
        height: size,
        display: "grid",
        placeItems: "center",
        margin: "0 auto",
        flexShrink: 0,
      }}
    >
      <svg
        className="ns-dial"
        viewBox="0 0 300 300"
        width={size}
        height={size}
        role="img"
        aria-label={`${Math.floor(clamped)} percent complete`}
        style={{ position: "absolute", inset: 0 }}
      >
        {Array.from({ length: DIAL_TICKS }, (_, i) => {
          const angle = (i / DIAL_TICKS) * Math.PI * 2 - Math.PI / 2;
          const cos = Math.cos(angle);
          const sin = Math.sin(angle);
          return (
            <line
              key={i}
              className={i === lit - 1 && clamped < 100 ? "is-on is-head" : i < lit ? "is-on" : undefined}
              x1={(150 + cos * 128).toFixed(2)}
              y1={(150 + sin * 128).toFixed(2)}
              x2={(150 + cos * 146).toFixed(2)}
              y2={(150 + sin * 146).toFixed(2)}
            />
          );
        })}
      </svg>
      <div style={{ position: "relative", textAlign: "center" }}>
        <div
          style={{
            display: "flex",
            alignItems: "flex-start",
            justifyContent: "center",
            fontSize: Math.round(size * 0.31),
            fontWeight: 300,
            letterSpacing: "-0.065em",
            lineHeight: 1,
            color: theme.textPrimary,
            fontVariantNumeric: "tabular-nums",
          }}
        >
          <span>{Math.floor(clamped)}</span>
          <span
            style={{
              fontSize: Math.round(size * 0.075),
              fontWeight: 500,
              letterSpacing: 0,
              color: theme.textMuted,
              margin: `${Math.round(size * 0.03)}px 0 0 4px`,
            }}
          >
            %
          </span>
        </div>
        <div className="ns-micro" style={{ color: theme.textMuted, marginTop: 10 }}>
          {caption}
        </div>
      </div>
    </div>
  );
}
