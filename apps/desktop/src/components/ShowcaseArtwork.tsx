import React from "react";
import nexsendIconUrl from "../assets/nexsend-icon.png";
import { SoftPalette } from "../theme";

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

const FACE_BG_POOL = [
  SoftPalette.Butter,
  SoftPalette.Lavender,
  SoftPalette.Mint,
  SoftPalette.Peach,
  SoftPalette.Pink,
  SoftPalette.Sky,
];

function hashSeed(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i += 1) {
    h = (h * 31 + seed.charCodeAt(i)) | 0;
  }
  return Math.abs(h);
}

export function SoftFaceAvatar({
  seed = "NexSend",
  size = 38,
  bg,
}: {
  seed?: string;
  size?: number;
  bg?: string;
}) {
  const idx = hashSeed(seed) % FACE_BG_POOL.length;
  const fill = bg ?? FACE_BG_POOL[idx];
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 44 44"
      fill="none"
      aria-hidden="true"
      style={{ flexShrink: 0, display: "block" }}
    >
      <circle cx="22" cy="22" r="21" fill={fill} stroke="rgba(30, 27, 26, 0.08)" strokeWidth="1.5" />
      <circle cx="16.2" cy="19.5" r="2.2" fill="#1E1B1A" />
      <circle cx="27.8" cy="19.5" r="2.2" fill="#1E1B1A" />
      <path
        d="M15.5 26.2C17.2 29.2 26.8 29.2 28.5 26.2"
        stroke="#1E1B1A"
        strokeWidth="2.3"
        strokeLinecap="round"
      />
    </svg>
  );
}

export function SoftHeroArtwork({ size = 128 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 140 140"
      fill="none"
      aria-hidden="true"
      style={{ flexShrink: 0, display: "block" }}
    >
      {/* Back butter file card */}
      <rect
        x="18"
        y="30"
        width="64"
        height="76"
        rx="18"
        transform="rotate(-8 18 30)"
        fill={SoftPalette.Butter}
        stroke="#1E1B1A"
        strokeWidth="2.5"
      />
      {/* Front warm paper card */}
      <rect
        x="48"
        y="34"
        width="70"
        height="82"
        rx="20"
        fill="#FFFFFF"
        stroke="#1E1B1A"
        strokeWidth="2.5"
      />
      <rect x="62" y="54" width="38" height="7" rx="3.5" fill="#E9E2DB" />
      <rect x="62" y="68" width="28" height="7" rx="3.5" fill="#E9E2DB" />
      {/* Action orange send badge */}
      <circle cx="96" cy="96" r="20" fill={SoftPalette.Orange} stroke="#1E1B1A" strokeWidth="2.5" />
      <path
        d="M90 102L102 90M102 90H92.5M102 90V99.5"
        stroke="#FFFFFF"
        strokeWidth="2.8"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      {/* Mint sparkle accent */}
      <circle cx="34" cy="112" r="7" fill={SoftPalette.Mint} stroke="#1E1B1A" strokeWidth="2" />
    </svg>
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
