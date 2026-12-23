import React from "react";
import nexsendIconUrl from "../assets/nexsend-icon.png";
import { DesktopTheme, SoftPalette, mixHex } from "../theme";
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
 * A device shown as a tinted disc with its platform's icon. The tint is picked from the device's
 * name, so the same device keeps its color everywhere it appears.
 */
export function DeviceAvatar({
  platform,
  seed,
  theme,
  size = 40,
  selected = false,
}: {
  platform: string;
  seed: string;
  theme: DesktopTheme;
  size?: number;
  selected?: boolean;
}) {
  const tone = theme.tones[AVATAR_TONES[Math.abs(hashSeed(seed)) % AVATAR_TONES.length]];
  const iconSize = Math.round(size * 0.48);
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
        background: selected ? theme.accentSolid : mixHex(theme.bgCard, tone.accent, theme.isDark ? 0.22 : 0.14),
        color: fg,
        display: "grid",
        placeItems: "center",
        flexShrink: 0,
        transition: "background-color 200ms cubic-bezier(0.2, 0, 0, 1)",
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
        <span
          key={`${idx}-${ch}`}
          className="ns-code-slot"
          style={{
            background: dark ? "#2B2A28" : "#F7F6F4",
            color: dark ? "#ECEAF3" : "#1B1A22",
          }}
        >
          {ch}
        </span>
      ))}
    </div>
  );
}

export function CircularTransferRing({
  percent,
  size = 152,
  label,
  sublabel,
  dark,
}: {
  percent: number;
  size?: number;
  label: string;
  sublabel: string;
  dark: boolean;
}) {
  const clamped = Math.max(0, Math.min(100, percent));
  const stroke = 11;
  const radius = (size - stroke) / 2;
  const circumference = 2 * Math.PI * radius;
  const dashOffset = circumference * (1 - clamped / 100);

  return (
    <div
      style={{
        position: "relative",
        width: size,
        height: size,
        display: "grid",
        placeItems: "center",
        margin: "0 auto",
      }}
    >
      <svg width={size} height={size} style={{ transform: "rotate(-90deg)" }}>
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke={dark ? "#2B2A36" : "#ECEAF6"}
          strokeWidth={stroke}
        />
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke={dark ? SoftPalette.IrisBright : SoftPalette.Iris}
          strokeWidth={stroke}
          strokeLinecap="round"
          strokeDasharray={circumference}
          strokeDashoffset={dashOffset}
          style={{
            transition: "stroke-dashoffset 260ms cubic-bezier(0.32, 0.72, 0, 1)",
          }}
        />
      </svg>
      <div style={{ position: "absolute", textAlign: "center" }}>
        <div
          style={{
            fontSize: 26,
            fontWeight: 800,
            lineHeight: 1.05,
            color: dark ? "#ECEAF3" : "#1B1A22",
            fontVariantNumeric: "tabular-nums",
          }}
        >
          {label}
        </div>
        <div
          style={{
            fontSize: 11,
            fontWeight: 600,
            color: dark ? "#A69E97" : "#78706A",
            marginTop: 4,
          }}
        >
          {sublabel}
        </div>
      </div>
    </div>
  );
}
