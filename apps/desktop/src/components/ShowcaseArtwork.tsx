import React from "react";
import nexsendIconUrl from "../assets/nexsend-icon.png";
import { DesktopTheme, iconBoxStyle } from "../theme";
import { LucideGlobe, LucideLaptop, LucideMonitor, LucideSmartphone } from "./LucideIcons";

export function NexSendLogoMark({ size = 38 }: { size?: number }) {
  return (
    <span
      style={{
        width: size,
        height: size,
        borderRadius: Math.round(size * 0.34),
        background: "#1E1B1A",
        display: "inline-grid",
        placeItems: "center",
        flexShrink: 0,
        padding: Math.max(4, Math.round(size * 0.14)),
        boxSizing: "border-box",
      }}
    >
      <img
        src={nexsendIconUrl}
        width={Math.round(size * 0.72)}
        height={Math.round(size * 0.72)}
        alt="NexSend"
        draggable={false}
        style={{
          width: "100%",
          height: "100%",
          objectFit: "contain",
          display: "block",
          userSelect: "none",
        }}
      />
    </span>
  );
}

function hashSeed(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i += 1) {
    h = (h * 31 + seed.charCodeAt(i)) | 0;
  }
  return Math.abs(h);
}

const AVATAR_TONES = ["lavender", "ice", "sage", "peach", "blush", "honey", "blue"] as const;

/**
 * A device shown as a tinted disc with its platform's icon and a hairline ring. The tint is picked
 * from the device's name, so the same device keeps its color everywhere it appears.
 */
export function DeviceAvatar({
  platform,
  seed,
  theme,
  size = 40,
  selected = false,
  plain = false,
}: {
  platform: string;
  seed: string;
  theme: DesktopTheme;
  size?: number;
  selected?: boolean;
  /** On the radar the disc is the card color with a hairline ring; only the icon is tinted. */
  plain?: boolean;
}) {
  const tone = theme.tones[AVATAR_TONES[Math.abs(hashSeed(seed)) % AVATAR_TONES.length]];
  const iconSize = Math.round(size * 0.46);
  const box = iconBoxStyle(theme, tone.accent);
  const fg = selected ? theme.onAccent : tone.accent;
  const Icon =
    platform === "Android" || platform === "Ios"
      ? LucideSmartphone
      : platform === "MacOs"
      ? LucideLaptop
      : platform === "Windows" || platform === "Linux"
      ? LucideMonitor
      : LucideGlobe;
  return (
    <span
      aria-hidden="true"
      style={{
        width: size,
        height: size,
        borderRadius: "50%",
        background: selected ? theme.accentSolid : plain ? theme.bgCard : box.background,
        boxShadow: selected
          ? "none"
          : plain
          ? `inset 0 0 0 1px ${theme.outline}, ${theme.shadowCard}`
          : box.boxShadow,
        color: fg,
        display: "grid",
        placeItems: "center",
        flexShrink: 0,
        transition: "background-color 350ms cubic-bezier(0.2, 0.8, 0.2, 1)",
      }}
    >
      <Icon size={iconSize} color={fg} />
    </span>
  );
}

export function SegmentedCodeStrip({
  code,
  dark,
}: {
  code: string;
  dark: boolean;
}) {
  const digits = code.replace(/[^0-9A-Za-z]/g, "").slice(0, 8).split("");
  return (
    <div className="ns-code-strip" aria-label={`Pairing code ${code}`}>
      {digits.map((ch, idx) => (
        <span key={`${idx}-${ch}`} className="ns-code-slot" data-dark={dark ? "true" : "false"}>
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
