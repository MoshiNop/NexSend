import React, { useState } from "react";
import { desktopApi, isTauriRuntime } from "../../bridge";
import { DesktopTheme, mixHex } from "../../theme";
import {
  LucideArrowUpRight,
  LucideChevronRight,
  LucideFileText,
  LucideGithub,
  LucideKeyRound,
  LucideLock,
  LucideScale,
  LucideShieldCheck,
  LucideSparkles,
  LucideTriangleAlert,
} from "../LucideIcons";
import { PaperPlane } from "../PaperArt";
import { NexSendLogoMark } from "../ShowcaseArtwork";
import { btnStyle } from "./shared";

export const APP_VERSION = "0.1.1";
export const SOURCE_URL = "https://github.com/MoshiNop/NexSend";

const MIT_LICENSE = [
  "Copyright (c) 2026 MoshiNop and NexSend Contributors",
  'Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:',
  "The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.",
  'THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.',
];

const MADE_WITH = [
  "Geist and Geist Mono, SIL Open Font License 1.1",
  "Lucide icons, ISC License",
  "Tauri and React, MIT License",
  "Rust and the crates listed in Cargo.lock, under their own licenses",
];

/** The app's icon before its sun, with the paper plane on its way over the hills. */
function Scene({ theme }: { theme: DesktopTheme }) {
  const accent = theme.accentSolid;
  const sky = theme.primaryContainer;
  const hill = (amount: number) => mixHex(sky, theme.isDark ? mixHex(accent, "#000000", 0.35) : accent, amount);
  return (
    <div className="ns-about-scene" aria-hidden="true" style={{ background: sky }}>
      {[330, 240, 160].map((d, i) => (
        <span key={d} className="ns-paper-ring" style={{ width: d, height: d, top: 84, background: accent, animationDelay: `${i * -0.9}s` }} />
      ))}
      <svg viewBox="0 0 760 90" preserveAspectRatio="none" className="ns-about-hills">
        <path d="M0 44C120 8 220 30 330 40S560 4 760 34V90H0Z" fill={hill(0.16)} />
        <path d="M0 60C150 30 260 66 400 54S640 30 760 56V90H0Z" fill={hill(0.28)} />
        <path d="M0 78C180 58 300 84 460 72S680 62 760 74V90H0Z" fill={hill(0.42)} />
      </svg>
      <span className="ns-about-plane">
        <PaperPlane accent={accent} dark={theme.isDark} />
      </span>
      <span className="ns-about-icon">
        <NexSendLogoMark size={92} />
      </span>
    </div>
  );
}

/** The app itself: what it is, how it protects files, who may use its code, and where that code is. */
export function About({ theme, onNotify }: { theme: DesktopTheme; onNotify: (msg: string) => void }) {
  const [shown, setShown] = useState<"license" | "parts" | null>(null);
  const open = (url: string) => {
    if (!isTauriRuntime()) return;
    desktopApi.openExternalUrl(url).catch(() => onNotify(`Could not open the browser. The address is ${url}`));
  };
  const link = (icon: React.ReactNode, title: string, hint: string, url: string) => (
    <button type="button" className="ns-row ns-row-hover ns-row-btn" onClick={() => open(url)} title={url}>
      <span style={{ color: theme.accentText, display: "inline-flex" }}>{icon}</span>
      <span style={{ flex: 1, minWidth: 0 }}>
        <span style={{ display: "block", fontSize: 13.5, fontWeight: 500 }}>{title}</span>
        <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted, marginTop: 1 }}>{hint}</span>
      </span>
      <LucideArrowUpRight size={16} color={theme.textMuted} />
    </button>
  );
  const fold = (id: "license" | "parts", icon: React.ReactNode, title: string, hint: string, lines: readonly string[]) => (
    <div>
      <button
        type="button"
        className="ns-row ns-row-hover ns-row-btn"
        aria-expanded={shown === id}
        onClick={() => setShown((prev) => (prev === id ? null : id))}
      >
        <span style={{ color: theme.accentText, display: "inline-flex" }}>{icon}</span>
        <span style={{ flex: 1, minWidth: 0 }}>
          <span style={{ display: "block", fontSize: 13.5, fontWeight: 500 }}>{title}</span>
          <span style={{ display: "block", fontSize: 12.5, color: theme.textMuted, marginTop: 1 }}>{hint}</span>
        </span>
        <span aria-hidden="true" className={shown === id ? "ns-fold-mark is-open" : "ns-fold-mark"}>
          <LucideChevronRight size={16} color={theme.textMuted} />
        </span>
      </button>
      {shown === id && (
        <div className="ns-reveal ns-fine-print">
          {lines.map((line) => (
            <p key={line}>{line}</p>
          ))}
        </div>
      )}
    </div>
  );
  const facts = [
    { icon: <LucideLock size={17} />, tone: theme.tones.lavender, title: "Encrypted", text: "End to end with ChaCha20-Poly1305" },
    { icon: <LucideShieldCheck size={17} />, tone: theme.tones.sage, title: "Checked", text: "BLAKE3 on every file that arrives" },
    { icon: <LucideKeyRound size={17} />, tone: theme.tones.honey, title: "Recognized", text: "Ed25519 keys, kept on this computer" },
  ];
  return (
    <>
      <section className="ns-about-card" style={{ background: theme.bgCard }}>
        <Scene theme={theme} />
        <div className="ns-about-words">
          <div style={{ fontSize: 34, fontWeight: 500, letterSpacing: "-0.05em", lineHeight: 1.1 }}>NexSend</div>
          <div className="ns-micro" style={{ color: theme.textMuted }}>Version {APP_VERSION} · Free and open source</div>
          <p style={{ margin: 0, fontSize: 14, lineHeight: 1.5, color: theme.textMuted }}>
            Your files go straight from device to device. No account, no cloud.
          </p>
          <button
            type="button"
            className="ns-pressable"
            style={{ ...btnStyle(theme, "primary"), minHeight: 44, padding: "0 22px", marginTop: 6 }}
            title={SOURCE_URL}
            onClick={() => open(SOURCE_URL)}
          >
            <LucideGithub size={17} />
            <span>View on GitHub</span>
          </button>
        </div>
      </section>

      <div className="ns-about-facts">
        {facts.map((fact) => (
          <div key={fact.title} className="ns-about-fact" style={{ background: theme.bgCard }}>
            <span style={{ background: fact.tone.bg, color: fact.tone.accent }}>{fact.icon}</span>
            <strong>{fact.title}</strong>
            <small style={{ color: theme.textMuted }}>{fact.text}</small>
          </div>
        ))}
      </div>

      <div className="ns-list">
        {fold("license", <LucideScale size={18} />, "MIT License", "Use it, change it and share it, also in your own work", MIT_LICENSE)}
        {fold("parts", <LucideFileText size={18} />, "Made with", "Typeface, icons and libraries of others", MADE_WITH)}
      </div>

      <div className="ns-list">
        {link(<LucideSparkles size={18} />, "What is new", "Every version, with its installers", `${SOURCE_URL}/releases`)}
        {link(<LucideTriangleAlert size={18} />, "Report a problem", "Or suggest something", `${SOURCE_URL}/issues`)}
      </div>
    </>
  );
}
