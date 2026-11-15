import React from "react";
import nexsendIconUrl from "../assets/nexsend-icon.png";

export function NexSendLogoMark({ size = 38 }: { size?: number }) {
  const radius = Math.max(8, Math.round(size * 0.24));
  return (
    <img
      src={nexsendIconUrl}
      width={size}
      height={size}
      alt="NexSend"
      draggable={false}
      style={{
        width: size,
        height: size,
        borderRadius: radius,
        objectFit: "cover",
        display: "block",
        flexShrink: 0,
        boxShadow: "0 6px 16px rgba(18, 62, 160, 0.24)",
        userSelect: "none",
      }}
    />
  );
}

export function NexSendElephantMascot({
  size = 112,
  floating = true,
}: {
  size?: number;
  floating?: boolean;
}) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 140 140"
      fill="none"
      aria-hidden="true"
      className={floating ? "ns-float-mascot" : undefined}
      style={{ flexShrink: 0 }}
    >
      <ellipse cx="70" cy="126" rx="44" ry="8" fill="rgba(16, 42, 106, 0.14)" />
      {/* Left & Right Ears */}
      <ellipse cx="36" cy="56" rx="18" ry="22" fill="#7CB9FF" stroke="#1E3A8A" strokeWidth="2.5" />
      <ellipse cx="37" cy="57" rx="10" ry="13" fill="#A9D2FF" />
      <ellipse cx="104" cy="56" rx="18" ry="22" fill="#7CB9FF" stroke="#1E3A8A" strokeWidth="2.5" />
      <ellipse cx="103" cy="57" rx="10" ry="13" fill="#A9D2FF" />
      {/* Body */}
      <ellipse cx="70" cy="96" rx="28" ry="25" fill="#8EC5FF" stroke="#1E3A8A" strokeWidth="2.5" />
      {/* Feet */}
      <circle cx="51" cy="116" r="10" fill="#7CB9FF" stroke="#1E3A8A" strokeWidth="2.5" />
      <circle cx="89" cy="116" r="10" fill="#7CB9FF" stroke="#1E3A8A" strokeWidth="2.5" />
      {/* Head */}
      <circle cx="70" cy="54" r="27" fill="#99CCFF" stroke="#1E3A8A" strokeWidth="2.5" />
      {/* Cute tuft */}
      <path d="M68 27C69 20 75 19 75 26" stroke="#1E3A8A" strokeWidth="2.5" strokeLinecap="round" />
      {/* Happy squinting eyes & blush */}
      <path d="M55 50C57 47 61 47 63 50" stroke="#1E3A8A" strokeWidth="2.5" strokeLinecap="round" />
      <path d="M77 50C79 47 83 47 85 50" stroke="#1E3A8A" strokeWidth="2.5" strokeLinecap="round" />
      <ellipse cx="53" cy="56" rx="4.5" ry="2.6" fill="#FF9EB5" opacity="0.65" />
      <ellipse cx="87" cy="56" rx="4.5" ry="2.6" fill="#FF9EB5" opacity="0.65" />
      {/* Trunk */}
      <path
        d="M64 58C64 68 58 76 50 75C46 74 45 69 49 67"
        stroke="#1E3A8A"
        strokeWidth="6.5"
        strokeLinecap="round"
      />
      <path
        d="M64 58C64 68 58 76 50 75C46 74 45 69 49 67"
        stroke="#99CCFF"
        strokeWidth="3.5"
        strokeLinecap="round"
      />
      {/* Laptop held in front */}
      <rect
        x="48"
        y="78"
        width="46"
        height="30"
        rx="6"
        fill="#1663FF"
        stroke="#0F2D7A"
        strokeWidth="2.5"
      />
      <path
        d="M63 99L66.5 87H70L73 94L75 87H78.5L75 99H71.5L68.5 92L66.5 99H63Z"
        fill="#FFFFFF"
      />
      <circle cx="81" cy="90" r="1.7" fill="#FFFFFF" />
      <circle cx="81" cy="96" r="1.7" fill="#CBE4FF" />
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
            background: dark ? "rgba(30, 52, 98, 0.85)" : "rgba(255, 255, 255, 0.92)",
            color: dark ? "#EFF6FF" : "#0F295C",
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
  const stroke = 12;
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
        <defs>
          <linearGradient id="ns-ring-grad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#1663FF" />
            <stop offset="100%" stopColor="#4DA3FF" />
          </linearGradient>
        </defs>
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke={dark ? "rgba(147, 197, 253, 0.16)" : "rgba(22, 99, 255, 0.14)"}
          strokeWidth={stroke}
        />
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke="url(#ns-ring-grad)"
          strokeWidth={stroke}
          strokeLinecap="round"
          strokeDasharray={circumference}
          strokeDashoffset={dashOffset}
          style={{
            transition: "stroke-dashoffset 280ms cubic-bezier(0.32, 0.72, 0, 1)",
          }}
        />
      </svg>
      <div style={{ position: "absolute", textAlign: "center" }}>
        <div
          style={{
            fontSize: 30,
            fontWeight: 800,
            lineHeight: 1.05,
            color: dark ? "#EFF4FF" : "#0F1B33",
            fontVariantNumeric: "tabular-nums",
          }}
        >
          {label}
        </div>
        <div style={{ fontSize: 11, fontWeight: 600, opacity: 0.72, marginTop: 3 }}>
          {sublabel}
        </div>
      </div>
    </div>
  );
}

export function OceanWaveFooter({ dark }: { dark: boolean }) {
  return (
    <svg
      viewBox="0 0 600 90"
      preserveAspectRatio="none"
      aria-hidden="true"
      style={{
        position: "absolute",
        bottom: 0,
        left: 0,
        right: 0,
        width: "100%",
        height: 52,
        display: "block",
        pointerEvents: "none",
      }}
    >
      <path
        d="M0 42 C110 10, 210 68, 330 34 C440 2, 520 56, 600 28 L600 90 L0 90 Z"
        fill={dark ? "rgba(37, 99, 235, 0.16)" : "rgba(59, 130, 246, 0.14)"}
      />
      <path
        d="M0 58 C140 28, 250 80, 390 46 C490 22, 550 64, 600 44 L600 90 L0 90 Z"
        fill={dark ? "rgba(59, 130, 246, 0.22)" : "rgba(22, 99, 255, 0.18)"}
      />
    </svg>
  );
}
