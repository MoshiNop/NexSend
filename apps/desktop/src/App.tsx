import React, { useState, useRef } from "react";
import {
  DiscoveredDevice,
  ThemePreference,
  StagedSendItem,
  VaultItem,
  TrashItem,
} from "./bridge";

type FiveScreenTab = "home" | "files" | "transfer" | "connect" | "settings";

const RANDOM_ALIASES = [
  "Swift Falcon",
  "Crimson Comet",
  "Cobalt Otter",
  "Emerald Lynx",
  "Solar Phoenix",
  "Quantum Orca",
];

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1048576) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1073741824) return `${(bytes / 1048576).toFixed(1)} MB`;
  return `${(bytes / 1073741824).toFixed(2)} GB`;
}

export const NexSendDesktopApp: React.FC = () => {
  const [activeTab, setActiveTab] = useState<FiveScreenTab>("home");
  const [themePref, setThemePref] = useState<ThemePreference>("Light");
  const [searchQuery, setSearchQuery] = useState("");
  const [alias, setAlias] = useState("Desktop-PC");
  const [localIp] = useState("192.168.1.100");
  const [transferPort, setTransferPort] = useState(53319);
  const [discoveryPort, setDiscoveryPort] = useState(53318);
  const [webSharePort, setWebSharePort] = useState(53320);
  const [multicastAddr, setMulticastAddr] = useState("224.0.0.167");

  // Screen 3 Transfer Status State
  const [isAllPaused, setIsAllPaused] = useState(false);
  const [overallProgressPct, setOverallProgressPct] = useState(72);
  const [speedMbPerSec, setSpeedMbPerSec] = useState(42);
  const [remainingText, setRemainingText] = useState("2m remaining");
  const [speedBoost, setSpeedBoost] = useState(true);
  const [autoCloseWhenDone, setAutoCloseWhenDone] = useState(true);

  // Screen 4 Connect & Global State
  const [linkExpiry, setLinkExpiry] = useState("All moments");
  const [protectWithPassword, setProtectWithPassword] = useState(true);
  const [activeRoomCode, setActiveRoomCode] = useState("NEX-505");

  // Screen 5 Security & Toolbox State
  const [encryptBeforeSend, setEncryptBeforeSend] = useState(true);
  const [storageUsedGb, setStorageUsedGb] = useState(64);
  const [storageTotalGb] = useState(128);

  // Modals
  const [activeModal, setActiveModal] = useState<
    null | "vault" | "trash" | "clone" | "zip" | "analyzer" | "lan"
  >(null);
  const [toast, setToast] = useState<string | null>(null);

  const fileInputRef = useRef<HTMLInputElement>(null);

  const [peers, setPeers] = useState<DiscoveredDevice[]>([
    {
      profile: {
        device_id: "DEV-SAM",
        display_name: "Sam's Phone",
        avatar_icon: "phone",
        form_factor: "Phone",
        platform: "Android",
        public_key_hex: "90f1571ba43323c2",
      },
      trust_level: "Trusted",
      is_favorite: true,
      endpoints: [{ kind: "Lan", address: "192.168.1.104:53319", rtt_ms: 2 }],
      best_transport: "Lan",
      connection_quality_label: "Local Wi-Fi • 2 ms",
      last_seen_unix_ms: Date.now(),
    },
    {
      profile: {
        device_id: "DEV-PC",
        display_name: "Desktop-PC",
        avatar_icon: "desktop",
        form_factor: "Desktop",
        platform: "Windows",
        public_key_hex: "a1b2c3d4e5f60718",
      },
      trust_level: "MyDevice",
      is_favorite: true,
      endpoints: [{ kind: "Lan", address: "192.168.1.100:53319", rtt_ms: 1 }],
      best_transport: "Lan",
      connection_quality_label: "Gigabit LAN • 1 ms",
      last_seen_unix_ms: Date.now(),
    },
    {
      profile: {
        device_id: "DEV-TV",
        display_name: "Living Room TV",
        avatar_icon: "tv",
        form_factor: "Tv",
        platform: "Android",
        public_key_hex: "f00dbabe11223344",
      },
      trust_level: "Trusted",
      is_favorite: false,
      endpoints: [{ kind: "Lan", address: "192.168.1.118:53319", rtt_ms: 4 }],
      best_transport: "Lan",
      connection_quality_label: "Local Wi-Fi • 4 ms",
      last_seen_unix_ms: Date.now(),
    },
  ]);

  const [stagedQueue, setStagedQueue] = useState<StagedSendItem[]>([
    {
      file_id: "q-1",
      name: "Holiday_Video.mp4",
      size_bytes: 48_234_496,
      kind: "PhotoOrVideo",
      progress_pct: 78,
      is_paused: false,
    },
    {
      file_id: "q-2",
      name: "Assets.zip",
      size_bytes: 19_456_000,
      kind: "File",
      progress_pct: 64,
      is_paused: false,
    },
  ]);

  const [vaultItems, setVaultItems] = useState<VaultItem[]>([
    { id: "v-1", name: "Tax_Return_2026.pdf", size_bytes: 2_450_000, locked_at: "1:40 AM" },
  ]);

  const [trashItems, setTrashItems] = useState<TrashItem[]>([]);

  const [historyEntries, setHistoryEntries] = useState([
    {
      id: "h-1",
      title: "Transfer History protected",
      sub: "Past transaction: 1:52 AM • Holiday_Video.mp4 (BLAKE3 verified)",
    },
    {
      id: "h-2",
      title: "Transfer History log",
      sub: "Past transaction: 1:55 AM • Assets.zip → Sam's Phone",
    },
  ]);

  const showToast = (msg: string) => {
    setToast(msg);
    setTimeout(() => setToast(null), 2800);
  };

  const isDark = themePref === "Dark" || themePref === "Amoled";
  const palette = isDark
    ? {
        bgSurface: themePref === "Amoled" ? "#000000" : "#171513",
        cardSand: themePref === "Amoled" ? "#141210" : "#25211D",
        cardElevated: "#312C27",
        cardSoftBlue: "#1D2938",
        slateBlue: "#6B93C6",
        tileBlue: "#53759C",
        terracotta: "#C86D55",
        ochre: "#CC9258",
        softGold: "#B89A67",
        sageGreen: "#6E8D71",
        warmTaupe: "#4A433C",
        textPrimary: "#F5F0E9",
        textSecondary: "#B7AEA4",
        navBar: "#1F1C18",
      }
    : {
        bgSurface: "#FBF8F3",
        cardSand: "#EAE3D9",
        cardElevated: "#DFD6CA",
        cardSoftBlue: "#DCE7F3",
        slateBlue: "#486D9A",
        tileBlue: "#8AA8C7",
        terracotta: "#C86D55",
        ochre: "#DDA36A",
        softGold: "#E2C391",
        sageGreen: "#93AE95",
        warmTaupe: "#CEC4B8",
        textPrimary: "#1F1C18",
        textSecondary: "#625A52",
        navBar: "#F4EFE7",
      };

  const handleFilesSelected = (fileList: FileList | null) => {
    if (!fileList || fileList.length === 0) return;
    const added: StagedSendItem[] = Array.from(fileList).map((f, idx) => ({
      file_id: `f-${Date.now()}-${idx}`,
      name: f.name,
      size_bytes: f.size,
      kind: f.type.startsWith("image/") || f.type.startsWith("video/") ? "PhotoOrVideo" : "File",
      progress_pct: 25,
      is_paused: false,
    }));
    setStagedQueue((prev) => [...prev, ...added]);
    setActiveTab("transfer");
    showToast(`Added ${added.length} file(s) to Transfer Queue`);
  };

  const triggerTransferToPeer = (peer: DiscoveredDevice) => {
    setIsAllPaused(false);
    setSpeedMbPerSec(speedBoost ? 68 : 42);
    setOverallProgressPct(100);
    setRemainingText("Completed ✓");
    setStagedQueue((prev) => prev.map((item) => ({ ...item, progress_pct: 100, is_paused: false })));
    setHistoryEntries((prev) => [
      {
        id: `h-${Date.now()}`,
        title: `Sent ${stagedQueue.length} file(s) to ${peer.profile.display_name}`,
        sub: `Past transaction: ${new Date().toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })} • BLAKE3 verified`,
      },
      ...prev,
    ]);
    showToast(`Sent ${stagedQueue.length} file(s) to ${peer.profile.display_name} ✓`);
  };

  return (
    <div
      style={{
        minHeight: "100vh",
        background: palette.bgSurface,
        color: palette.textPrimary,
        fontFamily: "'Inter', 'Plus Jakarta Sans', system-ui, sans-serif",
        display: "flex",
        flexDirection: "column",
        justifyContent: "space-between",
      }}
    >
      <input
        ref={fileInputRef}
        type="file"
        multiple
        style={{ display: "none" }}
        onChange={(e) => handleFilesSelected(e.target.files)}
      />

      {/* Main Content Container */}
      <main
        style={{
          maxWidth: 960,
          width: "100%",
          margin: "0 auto",
          padding: "24px 20px 100px",
          display: "flex",
          flexDirection: "column",
          gap: 18,
        }}
      >
        {/* =================================================================
            SCREEN 1: START ("Home" Tab)
           ================================================================= */}
        {activeTab === "home" && (
          <>
            <header style={{ display: "flex", alignItems: "center", gap: 14 }}>
              <h1 style={{ fontSize: 28, fontWeight: 800, margin: 0 }}>NexSend</h1>
              <div
                onClick={() => setActiveTab("files")}
                style={{
                  flex: 1,
                  background: palette.cardSand,
                  borderRadius: 999,
                  padding: "10px 18px",
                  color: palette.textSecondary,
                  cursor: "pointer",
                  fontSize: 14,
                }}
              >
                🔍 Search files, peers, or history...
              </div>
              <button
                onClick={() =>
                  setThemePref(themePref === "Light" ? "Dark" : themePref === "Dark" ? "Amoled" : "Light")
                }
                style={{
                  border: "none",
                  borderRadius: 999,
                  padding: "9px 14px",
                  background: palette.cardSand,
                  color: palette.textPrimary,
                  fontWeight: 600,
                  cursor: "pointer",
                }}
              >
                Theme: {themePref}
              </button>
              <div
                onClick={() => setActiveModal("lan")}
                style={{
                  width: 40,
                  height: 40,
                  borderRadius: "50%",
                  background: palette.terracotta,
                  color: "#fff",
                  display: "grid",
                  placeItems: "center",
                  fontWeight: 700,
                  cursor: "pointer",
                }}
              >
                {alias.slice(0, 1)}
              </div>
            </header>

            {/* Dual Hero Action Cards: Send & Receive */}
            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 16 }}>
              <div
                onClick={() => fileInputRef.current?.click()}
                style={{
                  height: 156,
                  borderRadius: 24,
                  background: palette.slateBlue,
                  color: "#ffffff",
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                  justifyContent: "center",
                  gap: 10,
                  cursor: "pointer",
                }}
              >
                <span style={{ fontSize: 36, fontWeight: 700 }}>→</span>
                <span style={{ fontSize: 20, fontWeight: 600 }}>Send</span>
              </div>

              <div
                onClick={() => showToast(`Receive Mode Active on ${localIp}:${transferPort}`)}
                style={{
                  height: 156,
                  borderRadius: 24,
                  background: palette.cardSand,
                  color: palette.textPrimary,
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                  justifyContent: "center",
                  gap: 10,
                  cursor: "pointer",
                }}
              >
                <span style={{ fontSize: 36, fontWeight: 700 }}>⇥</span>
                <span style={{ fontSize: 20, fontWeight: 600 }}>Receive</span>
              </div>
            </div>

            {/* Quick Connect Radar Card */}
            <div
              style={{
                background: palette.cardSoftBlue,
                borderRadius: 26,
                padding: 22,
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 18 }}>Quick Connect</div>
              <div style={{ fontSize: 13, color: palette.textSecondary }}>
                Local devices detected ({peers.length})
              </div>

              <div
                style={{
                  position: "relative",
                  height: 210,
                  display: "grid",
                  placeItems: "center",
                  marginTop: 8,
                }}
              >
                {[180, 134, 88].map((sz) => (
                  <div
                    key={sz}
                    style={{
                      position: "absolute",
                      width: sz,
                      height: sz,
                      borderRadius: "50%",
                      border: `1.5px solid ${palette.slateBlue}44`,
                      background: `${palette.slateBlue}14`,
                    }}
                  />
                ))}
                <div
                  style={{
                    width: 22,
                    height: 22,
                    borderRadius: "50%",
                    background: palette.slateBlue,
                    zIndex: 2,
                  }}
                />
                {peers.map((p, idx) => {
                  const offsets = [
                    { top: 38, left: "32%" },
                    { top: 44, right: "30%" },
                    { bottom: 32, left: "54%" },
                  ];
                  const pos = offsets[idx % offsets.length];
                  return (
                    <button
                      key={p.profile.device_id}
                      onClick={() => {
                        triggerTransferToPeer(p);
                        setActiveTab("transfer");
                      }}
                      title={`Send to ${p.profile.display_name}`}
                      style={{
                        position: "absolute",
                        ...pos,
                        padding: "6px 12px",
                        borderRadius: 999,
                        border: "none",
                        background: "#ffffff",
                        color: "#1F1C18",
                        fontWeight: 600,
                        fontSize: 12,
                        cursor: "pointer",
                        boxShadow: "0 4px 12px rgba(0,0,0,0.12)",
                      }}
                    >
                      💻 {p.profile.display_name}
                    </button>
                  );
                })}
              </div>
            </div>

            {/* Sharing Methods Grid */}
            <div style={{ fontWeight: 700, fontSize: 18 }}>Sharing Methods Grid</div>
            <div style={{ display: "grid", gridTemplateColumns: "repeat(4, 1fr)", gap: 12 }}>
              {[
                { label: "Wi-Fi Direct", bg: palette.cardSand, action: () => showToast("Wi-Fi Direct Hotspot Ready") },
                { label: "Bluetooth", bg: `${palette.tileBlue}88`, action: () => showToast("BLE Fast Beacon Scanning") },
                { label: "Scan QR", bg: palette.cardSand, action: () => setActiveTab("connect") },
                { label: "Web Link", bg: `${palette.sageGreen}88`, action: () => setActiveTab("connect") },
              ].map((m) => (
                <div
                  key={m.label}
                  onClick={m.action}
                  style={{
                    background: m.bg,
                    borderRadius: 18,
                    padding: "18px 12px",
                    textAlign: "center",
                    fontWeight: 600,
                    fontSize: 14,
                    cursor: "pointer",
                  }}
                >
                  {m.label}
                </div>
              ))}
            </div>
          </>
        )}

        {/* =================================================================
            SCREEN 2: BROWSE ("Files" Tab — Explore)
           ================================================================= */}
        {activeTab === "files" && (
          <>
            <h1 style={{ fontSize: 30, fontWeight: 800, margin: 0 }}>Explore</h1>
            <input
              type="text"
              placeholder="🔍 Search"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              style={{
                width: "100%",
                padding: "14px 18px",
                borderRadius: 999,
                border: "none",
                background: palette.cardSand,
                color: palette.textPrimary,
                fontSize: 15,
              }}
            />

            {/* 2x3 Colored Category Grid */}
            <div style={{ display: "grid", gridTemplateColumns: "repeat(3, 1fr)", gap: 12 }}>
              {[
                { title: "Photos", color: palette.tileBlue },
                { title: "Videos", color: palette.terracotta },
                { title: "Audio", color: palette.ochre },
                { title: "Documents", color: palette.softGold },
                { title: "Apps", color: palette.sageGreen },
                { title: "Archived", color: palette.warmTaupe },
              ].map((cat) => (
                <div
                  key={cat.title}
                  onClick={() => fileInputRef.current?.click()}
                  style={{
                    height: 96,
                    borderRadius: 20,
                    background: cat.color,
                    color: "#1F1C18",
                    display: "flex",
                    flexDirection: "column",
                    alignItems: "center",
                    justifyContent: "center",
                    fontWeight: 600,
                    fontSize: 15,
                    cursor: "pointer",
                  }}
                >
                  {cat.title}
                </div>
              ))}
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>Features</div>
            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 12 }}>
              <div
                onClick={() => setActiveModal("vault")}
                style={{
                  background: palette.cardSand,
                  borderRadius: 20,
                  padding: 18,
                  cursor: "pointer",
                  fontWeight: 600,
                }}
              >
                🔒 Safe Vault ({vaultItems.length})
              </div>
              <div
                onClick={() => setActiveModal("trash")}
                style={{
                  background: palette.cardSand,
                  borderRadius: 20,
                  padding: 18,
                  cursor: "pointer",
                  fontWeight: 600,
                }}
              >
                🗑️ Trash & Restore ({trashItems.length})
              </div>
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>Storage</div>
            <div
              onClick={() => setActiveModal("analyzer")}
              style={{
                background: palette.cardSand,
                borderRadius: 22,
                padding: 18,
                cursor: "pointer",
              }}
            >
              <div style={{ fontWeight: 600, marginBottom: 10 }}>Internal storage</div>
              <div
                style={{
                  height: 12,
                  borderRadius: 999,
                  background: palette.warmTaupe,
                  overflow: "hidden",
                  display: "flex",
                }}
              >
                <div style={{ width: "42%", background: palette.slateBlue }} />
                <div style={{ width: "18%", background: palette.terracotta }} />
              </div>
              <div style={{ fontSize: 13, color: palette.textSecondary, marginTop: 8 }}>
                {storageUsedGb} GB of {storageTotalGb} GB used
              </div>
            </div>

            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <span style={{ fontWeight: 700, fontSize: 18 }}>Recent files</span>
              <span style={{ fontWeight: 700, fontSize: 20 }}>→</span>
            </div>
            <div style={{ display: "grid", gridTemplateColumns: "repeat(4, 1fr)", gap: 12 }}>
              {["Alpine_Lake.jpg", "Holiday_Video.mp4", "Forest_4K.mp4", "Sunset_Camp.jpg"]
                .filter((name) => !searchQuery || name.toLowerCase().includes(searchQuery.toLowerCase()))
                .map((name, i) => (
                  <div
                    key={name}
                    onClick={() => {
                      setStagedQueue((prev) => [
                        ...prev,
                        {
                          file_id: `rec-${Date.now()}`,
                          name,
                          size_bytes: 12_400_000,
                          kind: "PhotoOrVideo",
                          progress_pct: 50,
                          is_paused: false,
                        },
                      ]);
                      setActiveTab("transfer");
                    }}
                    style={{
                      height: 86,
                      borderRadius: 16,
                      background: i % 2 === 0 ? palette.slateBlue : palette.ochre,
                      color: "#fff",
                      padding: 10,
                      display: "flex",
                      alignItems: "flex-end",
                      fontWeight: 600,
                      fontSize: 12,
                      cursor: "pointer",
                    }}
                  >
                    {name}
                  </div>
                ))}
            </div>
          </>
        )}

        {/* =================================================================
            SCREEN 3: TRANSFER STATUS ("Transfer" Tab)
           ================================================================= */}
        {activeTab === "transfer" && (
          <>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <h2 style={{ fontSize: 23, fontWeight: 800, margin: 0 }}>
                Active transfers ({stagedQueue.length})
              </h2>
              <button
                onClick={() => {
                  const next = !isAllPaused;
                  setIsAllPaused(next);
                  setStagedQueue((prev) => prev.map((q) => ({ ...q, is_paused: next })));
                }}
                style={{
                  border: "none",
                  borderRadius: 999,
                  padding: "8px 18px",
                  background: palette.tileBlue,
                  color: "#1F1C18",
                  fontWeight: 600,
                  cursor: "pointer",
                }}
              >
                {isAllPaused ? "Resume-all" : "Pause-all"}
              </button>
            </div>

            {/* Hero Summary Card with Circular 72% Ring */}
            <div
              style={{
                background: palette.cardSand,
                borderRadius: 24,
                padding: 20,
                display: "flex",
                flexDirection: "column",
                gap: 14,
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 18 }}>
                Sending {stagedQueue.length} files • {speedMbPerSec} MB/s
              </div>
              <div style={{ display: "flex", alignItems: "center", gap: 20 }}>
                <div
                  style={{
                    width: 76,
                    height: 76,
                    borderRadius: "50%",
                    border: `7px solid ${palette.slateBlue}`,
                    display: "grid",
                    placeItems: "center",
                    fontWeight: 800,
                    fontSize: 18,
                  }}
                >
                  {overallProgressPct}%
                </div>
                <div style={{ flex: 1 }}>
                  <div
                    style={{
                      height: 7,
                      borderRadius: 999,
                      background: palette.warmTaupe,
                      overflow: "hidden",
                      marginBottom: 8,
                    }}
                  >
                    <div
                      style={{
                        width: `${overallProgressPct}%`,
                        height: "100%",
                        background: palette.slateBlue,
                      }}
                    />
                  </div>
                  <div style={{ fontSize: 13, color: palette.textSecondary }}>{remainingText}</div>
                </div>
              </div>
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>Peer list</div>
            <div style={{ display: "flex", flexWrap: "wrap", gap: 10 }}>
              {peers.map((peer, idx) => (
                <button
                  key={peer.profile.device_id}
                  onClick={() => triggerTransferToPeer(peer)}
                  style={{
                    border: "none",
                    borderRadius: 999,
                    padding: "9px 16px",
                    background: idx === 0 ? palette.tileBlue : palette.cardSand,
                    color: palette.textPrimary,
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  {peer.profile.display_name}
                </button>
              ))}
              <button
                onClick={() => setActiveModal("lan")}
                style={{
                  border: "none",
                  borderRadius: 999,
                  padding: "9px 16px",
                  background: palette.cardSand,
                  color: palette.textPrimary,
                  cursor: "pointer",
                }}
              >
                + Manual IP
              </button>
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>Options</div>
            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                <span>⇄ Speed boost (Wi-Fi + Data)</span>
                <input
                  type="checkbox"
                  checked={speedBoost}
                  onChange={(e) => setSpeedBoost(e.target.checked)}
                />
              </label>
              <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                <span>⏱ Auto-close when done</span>
                <input
                  type="checkbox"
                  checked={autoCloseWhenDone}
                  onChange={(e) => setAutoCloseWhenDone(e.target.checked)}
                />
              </label>
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>File Queue</div>
            <div style={{ display: "flex", flexDirection: "column", gap: 10 }}>
              {stagedQueue.map((item) => (
                <div
                  key={item.file_id}
                  style={{
                    background: palette.cardSand,
                    borderRadius: 18,
                    padding: "14px 16px",
                    display: "flex",
                    alignItems: "center",
                    gap: 14,
                  }}
                >
                  <div style={{ flex: 1 }}>
                    <div style={{ fontWeight: 600, marginBottom: 6 }}>
                      {item.name} ({formatBytes(item.size_bytes)})
                    </div>
                    <div
                      style={{
                        height: 5,
                        borderRadius: 999,
                        background: palette.warmTaupe,
                        overflow: "hidden",
                      }}
                    >
                      <div
                        style={{
                          width: `${item.progress_pct}%`,
                          height: "100%",
                          background: palette.terracotta,
                        }}
                      />
                    </div>
                  </div>
                  <button
                    onClick={() =>
                      setStagedQueue((prev) =>
                        prev.map((q) =>
                          q.file_id === item.file_id ? { ...q, is_paused: !q.is_paused } : q
                        )
                      )
                    }
                    style={{
                      border: "none",
                      borderRadius: 999,
                      padding: "6px 14px",
                      background: palette.cardElevated,
                      color: palette.textPrimary,
                      cursor: "pointer",
                    }}
                  >
                    {item.is_paused ? "Resume" : "Pause"}
                  </button>
                  <button
                    onClick={() => {
                      setTrashItems((prev) => [
                        ...prev,
                        {
                          id: item.file_id,
                          name: item.name,
                          size_bytes: item.size_bytes,
                          deleted_at: "Just now",
                        },
                      ]);
                      setStagedQueue((prev) => prev.filter((q) => q.file_id !== item.file_id));
                      showToast(`Moved ${item.name} to Trash & Restore`);
                    }}
                    style={{
                      border: "none",
                      background: "transparent",
                      color: palette.textSecondary,
                      fontSize: 16,
                      cursor: "pointer",
                    }}
                  >
                    ✕
                  </button>
                </div>
              ))}
            </div>
          </>
        )}

        {/* =================================================================
            SCREEN 4: CROSS-PLATFORM ("Connect" Tab — Web & Global)
           ================================================================= */}
        {activeTab === "connect" && (
          <>
            <h1 style={{ fontSize: 28, fontWeight: 800, margin: 0 }}>Web & Global</h1>

            <div
              style={{
                background: palette.cardSand,
                borderRadius: 24,
                padding: 22,
                textAlign: "center",
              }}
            >
              <div style={{ fontWeight: 600, fontSize: 17 }}>🖥️ Share to PC</div>
              <div style={{ fontWeight: 800, fontSize: 20, margin: "6px 0 14px" }}>{localIp}</div>
              <div
                style={{
                  width: 140,
                  height: 140,
                  margin: "0 auto",
                  background: "#fff",
                  borderRadius: 16,
                  display: "grid",
                  placeItems: "center",
                  color: "#1F1C18",
                  fontWeight: 700,
                  fontSize: 13,
                }}
              >
                QR: {localIp}:{webSharePort}
              </div>
            </div>

            <div
              style={{
                background: palette.cardSand,
                borderRadius: 22,
                padding: 18,
                textAlign: "center",
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 17, textAlign: "left" }}>
                👥 Group Share (Room: {activeRoomCode})
              </div>
              <div style={{ margin: "12px 0", fontWeight: 600 }}>
                Sam • Desktop-PC • Living Room TV • Maya • Alex
              </div>
              <div style={{ fontSize: 13, color: palette.textSecondary }}>
                Share with up to 5 nearby friends
              </div>
            </div>

            <div
              style={{
                background: palette.cardSand,
                borderRadius: 22,
                padding: 18,
                display: "flex",
                flexDirection: "column",
                gap: 12,
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 17 }}>🔗 Large File Link</div>
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                <span>Expiry</span>
                <select
                  value={linkExpiry}
                  onChange={(e) => setLinkExpiry(e.target.value)}
                  style={{
                    padding: "8px 12px",
                    borderRadius: 10,
                    background: palette.bgSurface,
                    color: palette.textPrimary,
                  }}
                >
                  <option>All moments</option>
                  <option>10 minutes</option>
                  <option>1 hour</option>
                  <option>24 hours</option>
                </select>
              </div>
              <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                <span>Protect with password</span>
                <input
                  type="checkbox"
                  checked={protectWithPassword}
                  onChange={(e) => setProtectWithPassword(e.target.checked)}
                />
              </label>
            </div>

            <div
              style={{
                background: palette.cardSand,
                borderRadius: 22,
                padding: 18,
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 17, marginBottom: 14 }}>☁️ Cloud Bridge</div>
              <div style={{ display: "flex", justifyContent: "space-around" }}>
                {["Drive", "Dropbox", "OneDrive"].map((cloud) => (
                  <button
                    key={cloud}
                    onClick={() => showToast(`Connected Cloud Bridge: ${cloud}`)}
                    style={{
                      border: "none",
                      borderRadius: 14,
                      padding: "12px 22px",
                      background: palette.bgSurface,
                      color: palette.textPrimary,
                      fontWeight: 600,
                      cursor: "pointer",
                    }}
                  >
                    {cloud}
                  </button>
                ))}
              </div>
            </div>
          </>
        )}

        {/* =================================================================
            SCREEN 5: UTILITIES ("Settings" Tab — Toolbox & Settings)
           ================================================================= */}
        {activeTab === "settings" && (
          <>
            <h1 style={{ fontSize: 28, fontWeight: 800, margin: 0 }}>Toolbox & Settings</h1>

            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 14 }}>
              <div
                onClick={() => setActiveModal("clone")}
                style={{
                  background: palette.tileBlue,
                  color: "#1F1C18",
                  borderRadius: 22,
                  padding: 20,
                  textAlign: "center",
                  cursor: "pointer",
                }}
              >
                <div style={{ fontWeight: 700, fontSize: 16 }}>Phone Clone</div>
                <div style={{ fontSize: 13 }}>(Move everything)</div>
              </div>

              <div
                onClick={() => setActiveModal("zip")}
                style={{
                  background: palette.terracotta,
                  color: "#1F1C18",
                  borderRadius: 22,
                  padding: 20,
                  textAlign: "center",
                  cursor: "pointer",
                }}
              >
                <div style={{ fontWeight: 700, fontSize: 16 }}>Zip/Unzip</div>
                <div style={{ fontSize: 13 }}>utility</div>
              </div>

              <div
                onClick={() => setActiveModal("analyzer")}
                style={{
                  background: palette.ochre,
                  color: "#1F1C18",
                  borderRadius: 22,
                  padding: 20,
                  textAlign: "center",
                  cursor: "pointer",
                }}
              >
                <div style={{ fontWeight: 700, fontSize: 16 }}>Storage Analyzer</div>
                <div style={{ fontSize: 13 }}>(Clean junk)</div>
              </div>

              <div
                onClick={() => setActiveModal("lan")}
                style={{
                  background: palette.sageGreen,
                  color: "#1F1C18",
                  borderRadius: 22,
                  padding: 20,
                  textAlign: "center",
                  cursor: "pointer",
                }}
              >
                <div style={{ fontWeight: 700, fontSize: 16 }}>LAN Share</div>
                <div style={{ fontSize: 13 }}>Ports & Alias</div>
              </div>
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>Security settings</div>
            <label style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <span>🔒 Encrypt files before send</span>
              <input
                type="checkbox"
                checked={encryptBeforeSend}
                onChange={(e) => setEncryptBeforeSend(e.target.checked)}
              />
            </label>
            <div
              onClick={() => setActiveModal("vault")}
              style={{ cursor: "pointer", fontWeight: 500 }}
            >
              🛡️ Secure Share (AES-256)
            </div>

            <div style={{ fontWeight: 700, fontSize: 18 }}>History & Logging</div>
            <div
              style={{
                background: palette.cardSand,
                borderRadius: 22,
                padding: 18,
                display: "flex",
                flexDirection: "column",
                gap: 12,
              }}
            >
              <div style={{ fontWeight: 700, fontSize: 17 }}>Transfer History</div>
              {historyEntries.map((h) => (
                <div key={h.id}>
                  <div style={{ fontWeight: 600, fontSize: 14 }}>{h.title}</div>
                  <div style={{ fontSize: 13, color: palette.textSecondary }}>{h.sub}</div>
                </div>
              ))}
            </div>
          </>
        )}
      </main>

      {/* Modals for Advanced Utilities */}
      {activeModal && (
        <div
          onClick={() => setActiveModal(null)}
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.45)",
            display: "grid",
            placeItems: "center",
            zIndex: 50,
          }}
        >
          <div
            onClick={(e) => e.stopPropagation()}
            style={{
              background: palette.bgSurface,
              color: palette.textPrimary,
              padding: 24,
              borderRadius: 24,
              maxWidth: 440,
              width: "90%",
              display: "flex",
              flexDirection: "column",
              gap: 12,
            }}
          >
            <h3 style={{ margin: 0 }}>
              {activeModal === "vault" && "Safe Vault (AES-256)"}
              {activeModal === "trash" && "Trash & Restore"}
              {activeModal === "clone" && "Phone Clone — Move Everything"}
              {activeModal === "zip" && "Zip / Unzip Utility"}
              {activeModal === "analyzer" && "Storage Analyzer & Junk Cleaner"}
              {activeModal === "lan" && "LAN Share & Network Customization"}
            </h3>

            {activeModal === "lan" && (
              <>
                <label>
                  Device Alias:
                  <input
                    value={alias}
                    onChange={(e) => setAlias(e.target.value)}
                    style={{ width: "100%", padding: 8, marginTop: 4 }}
                  />
                </label>
                <button
                  onClick={() =>
                    setAlias(RANDOM_ALIASES[Math.floor(Math.random() * RANDOM_ALIASES.length)])
                  }
                >
                  🎲 Randomize Alias
                </button>
                <div style={{ fontSize: 13 }}>
                  TCP Port: {transferPort} | UDP Port: {discoveryPort} | Multicast: {multicastAddr}
                </div>
              </>
            )}

            {activeModal === "analyzer" && (
              <>
                <div>
                  Internal Storage: {storageUsedGb} GB of {storageTotalGb} GB used
                </div>
                <button
                  onClick={() => {
                    setStorageUsedGb((g) => Math.max(48, g - 2));
                    setActiveModal(null);
                    showToast("Cleaned temporary cache & junk files!");
                  }}
                >
                  Clean Junk & Cache
                </button>
              </>
            )}

            {activeModal === "zip" && (
              <button
                onClick={() => {
                  setStagedQueue((prev) => [
                    ...prev,
                    {
                      file_id: `zip-${Date.now()}`,
                      name: "NexSend_Archive.zip",
                      size_bytes: 14_200_000,
                      kind: "File",
                      progress_pct: 100,
                      is_paused: false,
                    },
                  ]);
                  setActiveModal(null);
                  setActiveTab("transfer");
                  showToast("Created NexSend_Archive.zip");
                }}
              >
                Compress Queue into .ZIP
              </button>
            )}

            {activeModal === "clone" && (
              <button
                onClick={() => {
                  setStagedQueue((prev) => [
                    ...prev,
                    {
                      file_id: `clone-${Date.now()}`,
                      name: "PhoneClone_Full_Backup.zip",
                      size_bytes: 1_450_000_000,
                      kind: "File",
                      progress_pct: 40,
                      is_paused: false,
                    },
                  ]);
                  setActiveModal(null);
                  setActiveTab("transfer");
                  showToast("Phone Clone bundle staged!");
                }}
              >
                Prepare Full Clone Bundle
              </button>
            )}

            {activeModal === "vault" && (
              <>
                {vaultItems.map((v) => (
                  <div key={v.id}>
                    🔒 {v.name} ({formatBytes(v.size_bytes)})
                  </div>
                ))}
              </>
            )}

            {activeModal === "trash" && (
              <>
                {trashItems.length === 0 ? (
                  <div>Trash bin is empty.</div>
                ) : (
                  trashItems.map((t) => <div key={t.id}>🗑️ {t.name}</div>)
                )}
              </>
            )}

            <button onClick={() => setActiveModal(null)} style={{ padding: 10, borderRadius: 12 }}>
              Close
            </button>
          </div>
        </div>
      )}

      {toast && (
        <div
          style={{
            position: "fixed",
            bottom: 78,
            left: "50%",
            transform: "translateX(-50%)",
            background: palette.slateBlue,
            color: "#fff",
            padding: "10px 20px",
            borderRadius: 999,
            fontWeight: 600,
          }}
        >
          {toast}
        </div>
      )}

      {/* 5-Tab Bottom Navigation Bar matching the 5-Screen Design */}
      <nav
        style={{
          position: "fixed",
          bottom: 0,
          left: 0,
          right: 0,
          background: palette.navBar,
          display: "flex",
          justifyContent: "space-around",
          padding: "10px 0",
          borderTop: `1px solid ${palette.warmTaupe}55`,
        }}
      >
        {(
          [
            { id: "home", label: "Home", icon: "⌂" },
            { id: "files", label: "Files", icon: "📄" },
            { id: "transfer", label: "Transfer", icon: "⇄" },
            { id: "connect", label: "Connect", icon: "🔗" },
            { id: "settings", label: "Settings", icon: "⚙" },
          ] as const
        ).map((tab) => {
          const active = activeTab === tab.id;
          return (
            <button
              key={tab.id}
              onClick={() => setActiveTab(tab.id)}
              style={{
                border: "none",
                background: active ? palette.warmTaupe : "transparent",
                color: palette.textPrimary,
                padding: "6px 18px",
                borderRadius: 999,
                fontWeight: active ? 700 : 500,
                cursor: "pointer",
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                gap: 2,
              }}
            >
              <span>{tab.icon}</span>
              <span style={{ fontSize: 12 }}>{tab.label}</span>
            </button>
          );
        })}
      </nav>
    </div>
  );
};

export default NexSendDesktopApp;
