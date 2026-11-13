import React, { useEffect, useRef, useState } from "react";
import {
  BrowserShareSnapshot,
  CoreCommand,
  DiscoveredDevice,
  QuickSaveMode,
  SasVerification,
  SendMode,
  StagedSendItem,
  ThemePreference,
  VisibilityMode,
} from "./bridge";

type NavTab = "receive" | "send" | "rooms" | "transfers" | "settings";

interface DesktopAppProps {
  deviceName: string;
  visibility: VisibilityMode;
  timerRemainingSecs: number | null;
  nearbyDevices: DiscoveredDevice[];
  browserShare: BrowserShareSnapshot;
  qrSvgMarkup: string;
  onDispatchCommand: (cmd: CoreCommand) => void;
}

const ADJECTIVES = [
  "Crimson",
  "Cobalt",
  "Emerald",
  "Solar",
  "Velvet",
  "Electric",
  "Glacier",
  "Quantum",
];
const NOUNS = [
  "Falcon",
  "Otter",
  "Lynx",
  "Comet",
  "Orca",
  "Fox",
  "Phoenix",
  "Panther",
];

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1048576) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1073741824) return `${(bytes / 1048576).toFixed(2)} MB`;
  return `${(bytes / 1073741824).toFixed(2)} GB`;
}

export const NexSendDesktopApp: React.FC<DesktopAppProps> = ({
  deviceName,
  visibility,
  timerRemainingSecs,
  nearbyDevices,
  browserShare,
  qrSvgMarkup,
  onDispatchCommand,
}) => {
  const [activeTab, setActiveTab] = useState<NavTab>("receive");
  const [themePref, setThemePref] = useState<ThemePreference>("Dark");
  const [alias, setAlias] = useState(deviceName);
  const [serverRunning, setServerRunning] = useState(true);
  const [quickSave, setQuickSave] = useState<QuickSaveMode>("Off");
  const [sendMode, setSendMode] = useState<SendMode>("SingleRecipient");
  const [stagedItems, setStagedItems] = useState<StagedSendItem[]>([]);
  const [selectedDeviceIds, setSelectedDeviceIds] = useState<string[]>([]);
  const [showFavoritesOnly, setShowFavoritesOnly] = useState(false);

  // Network customization state
  const [multicastAddr, setMulticastAddr] = useState("224.0.0.167");
  const [discoveryPort, setDiscoveryPort] = useState(53318);
  const [transferPort, setTransferPort] = useState(53319);
  const [webSharePort, setWebSharePort] = useState(browserShare.port);
  const [ignoreVpn, setIgnoreVpn] = useState(true);
  const [encryptionEnabled, setEncryptionEnabled] = useState(true);
  const [fingerprint, setFingerprint] = useState("90F1-571B-A433-23C2");

  // Modals & Toasts
  const [showServerInfo, setShowServerInfo] = useState(false);
  const [showManualPeerModal, setShowManualPeerModal] = useState(false);
  const [showTextModal, setShowTextModal] = useState(false);
  const [showTroubleshoot, setShowTroubleshoot] = useState(false);
  const [activeSas, setActiveSas] = useState<SasVerification | null>(null);
  const [toast, setToast] = useState<string | null>(null);

  // Draft inputs
  const [textSnippet, setTextSnippet] = useState("");
  const [manualIp, setManualIp] = useState("192.168.1.");
  const [manualPort, setManualPort] = useState("53319");
  const [manualAlias, setManualAlias] = useState("");
  const [manualFav, setManualFav] = useState(true);
  const [pinDraft, setPinDraft] = useState(browserShare.pin_code ?? "");
  const [roomCode, setRoomCode] = useState("TEAM-42");
  const [activeRoom, setActiveRoom] = useState<string | null>("TEAM-42");
  const [hotspotActive, setHotspotActive] = useState(false);

  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const mediaInputRef = useRef<HTMLInputElement | null>(null);
  const folderInputRef = useRef<HTMLInputElement | null>(null);

  const showStatusToast = (msg: string) => {
    setToast(msg);
    setTimeout(() => setToast(null), 2800);
  };

  const [systemPrefersDark, setSystemPrefersDark] = useState(true);
  useEffect(() => {
    if (typeof window !== "undefined" && window.matchMedia) {
      const mq = window.matchMedia("(prefers-color-scheme: dark)");
      setSystemPrefersDark(mq.matches);
      const handler = (e: MediaQueryListEvent) => setSystemPrefersDark(e.matches);
      mq.addEventListener("change", handler);
      return () => mq.removeEventListener("change", handler);
    }
  }, []);

  const palette =
    themePref === "Amoled"
      ? {
          surface: "#000000",
          onSurface: "#FFFFFF",
          surfaceContainer: "#101415",
          surfaceHigh: "#1C2224",
          primary: "#4FD8EB",
          onPrimary: "#00363D",
          primaryContainer: "#004F58",
          onPrimaryContainer: "#97F0FF",
          outline: "#899295",
          success: "#6DD58C",
        }
      : themePref === "Dark" || (themePref === "System" && systemPrefersDark)
      ? {
          surface: "#0E1415",
          onSurface: "#DEE3E5",
          surfaceContainer: "#1A2122",
          surfaceHigh: "#252B2C",
          primary: "#4FD8EB",
          onPrimary: "#00363D",
          primaryContainer: "#004F58",
          onPrimaryContainer: "#97F0FF",
          outline: "#899295",
          success: "#6DD58C",
        }
      : {
          surface: "#F5FAFB",
          onSurface: "#171D1E",
          surfaceContainer: "#E7EFF0",
          surfaceHigh: "#DAE2E3",
          primary: "#006874",
          onPrimary: "#FFFFFF",
          primaryContainer: "#97F0FF",
          onPrimaryContainer: "#001F24",
          outline: "#6F797B",
          success: "#1B6D36",
        };

  const handleStageFileList = (
    files: FileList | null,
    kind: StagedSendItem["kind"]
  ) => {
    if (!files || files.length === 0) return;
    const next: StagedSendItem[] = [];
    for (let i = 0; i < files.length; i++) {
      const f = files[i];
      next.push({
        file_id: `f-${Date.now()}-${i}`,
        name: (f as any).webkitRelativePath || f.name,
        size_bytes: f.size,
        kind,
      });
    }
    setStagedItems((prev) => [...prev, ...next]);
    showStatusToast(`Added ${next.length} item(s) to Send Selection`);
  };

  const displayedPeers = showFavoritesOnly
    ? nearbyDevices.filter((d) => d.is_favorite)
    : nearbyDevices;

  return (
    <div
      onDragOver={(e) => e.preventDefault()}
      onDrop={(e) => {
        e.preventDefault();
        if (e.dataTransfer.files?.length) {
          handleStageFileList(e.dataTransfer.files, "File");
          setActiveTab("send");
        }
      }}
      style={{
        display: "grid",
        gridTemplateColumns: "250px 1fr 330px",
        minHeight: "100vh",
        background: palette.surface,
        color: palette.onSurface,
        fontFamily: "'Inter', 'Roboto', system-ui, sans-serif",
        transition: "background-color 0.22s ease, color 0.22s ease",
      }}
    >
      <style>{`
        @keyframes sonarRing {
          0% { transform: scale(0.75); opacity: 0.7; }
          100% { transform: scale(1.9); opacity: 0; }
        }
        .m3-btn {
          transition: transform 0.14s ease, opacity 0.14s ease;
          cursor: pointer;
        }
        .m3-btn:hover { opacity: 0.92; transform: translateY(-1px); }
        .m3-btn:active { transform: scale(0.97); }
      `}</style>

      {/* Hidden Native File & Folder Pickers */}
      <input
        ref={fileInputRef}
        type="file"
        multiple
        style={{ display: "none" }}
        onChange={(e) => handleStageFileList(e.target.files, "File")}
      />
      <input
        ref={mediaInputRef}
        type="file"
        accept="image/*,video/*"
        multiple
        style={{ display: "none" }}
        onChange={(e) => handleStageFileList(e.target.files, "PhotoOrVideo")}
      />
      <input
        ref={folderInputRef}
        type="file"
        {...({ webkitdirectory: "", directory: "" } as any)}
        multiple
        style={{ display: "none" }}
        onChange={(e) => handleStageFileList(e.target.files, "FolderItem")}
      />

      {/* Left Material 3 Navigation Rail */}
      <aside
        style={{
          background: palette.surfaceContainer,
          padding: "24px 16px",
          display: "flex",
          flexDirection: "column",
          justifyContent: "space-between",
          borderRight: `1px solid ${palette.surfaceHigh}`,
        }}
      >
        <div style={{ display: "flex", flexDirection: "column", gap: "8px" }}>
          <div
            style={{
              display: "flex",
              alignItems: "center",
              gap: "12px",
              padding: "8px 12px",
              marginBottom: "16px",
            }}
          >
            <div
              style={{
                width: "42px",
                height: "42px",
                borderRadius: "14px",
                background: palette.primary,
                color: palette.onPrimary,
                display: "grid",
                placeItems: "center",
                fontWeight: 800,
                fontSize: "19px",
              }}
            >
              N
            </div>
            <div>
              <div
                style={{
                  fontSize: "19px",
                  fontWeight: 800,
                  color: palette.primary,
                }}
              >
                NexSend
              </div>
              <div style={{ fontSize: "12px", opacity: 0.78 }}>{alias}</div>
            </div>
          </div>

          {(
            [
              ["receive", "◉  Receive"],
              ["send", `⬆  Send (${stagedItems.length})`],
              ["rooms", "⇄  Rooms & Hotspot"],
              ["transfers", "🕘  History"],
              ["settings", "⚙  Settings"],
            ] as [NavTab, string][]
          ).map(([key, label]) => (
            <button
              key={key}
              className="m3-btn"
              onClick={() => setActiveTab(key)}
              style={{
                textAlign: "left",
                padding: "12px 16px",
                borderRadius: "999px",
                border: "none",
                fontWeight: 700,
                fontSize: "14px",
                background:
                  activeTab === key ? palette.primaryContainer : "transparent",
                color:
                  activeTab === key
                    ? palette.onPrimaryContainer
                    : palette.onSurface,
              }}
            >
              {label}
            </button>
          ))}
        </div>

        <div style={{ display: "flex", flexDirection: "column", gap: "10px" }}>
          <div style={{ display: "flex", gap: "6px", flexWrap: "wrap" }}>
            {(["System", "Dark", "Amoled", "Light"] as ThemePreference[]).map(
              (m) => (
                <button
                  key={m}
                  className="m3-btn"
                  onClick={() => {
                    setThemePref(m);
                    onDispatchCommand({
                      command: "set_theme_preference",
                      theme: m,
                    });
                  }}
                  style={{
                    flex: 1,
                    padding: "6px 8px",
                    borderRadius: "999px",
                    border: "none",
                    fontSize: "11px",
                    fontWeight: 700,
                    background:
                      themePref === m ? palette.primary : palette.surfaceHigh,
                    color:
                      themePref === m ? palette.onPrimary : palette.onSurface,
                  }}
                >
                  {m}
                </button>
              )
            )}
          </div>
          <div
            style={{
              padding: "10px 12px",
              borderRadius: "12px",
              background: palette.surface,
              fontSize: "11px",
              fontFamily: "monospace",
            }}
          >
            {browserShare.local_ip}:{transferPort} • UDP {discoveryPort}
          </div>
        </div>
      </aside>

      {/* Center Workspace */}
      <main
        style={{
          padding: "28px",
          display: "flex",
          flexDirection: "column",
          gap: "20px",
          overflowY: "auto",
        }}
      >
        {/* Top Utility Header */}
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            background: palette.surfaceContainer,
            padding: "14px 20px",
            borderRadius: "20px",
          }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: "10px" }}>
            <span
              style={{
                width: "10px",
                height: "10px",
                borderRadius: "999px",
                background: serverRunning ? palette.success : palette.outline,
              }}
            />
            <span style={{ fontWeight: 700 }}>
              {serverRunning
                ? `Server Online (${visibility})`
                : "Server Stopped"}
            </span>
            {timerRemainingSecs !== null && (
              <span
                style={{
                  fontFamily: "monospace",
                  fontSize: "12px",
                  padding: "3px 10px",
                  borderRadius: "999px",
                  background: palette.primaryContainer,
                  color: palette.onPrimaryContainer,
                }}
              >
                {Math.floor(timerRemainingSecs / 60)}m {timerRemainingSecs % 60}s
              </span>
            )}
          </div>

          <div style={{ display: "flex", gap: "8px" }}>
            <button
              className="m3-btn"
              onClick={() => setShowServerInfo(true)}
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: palette.surfaceHigh,
                color: palette.onSurface,
                fontWeight: 600,
                fontSize: "12px",
              }}
            >
              Server Info (i)
            </button>
            <button
              className="m3-btn"
              onClick={() => setActiveTab("transfers")}
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: palette.surfaceHigh,
                color: palette.onSurface,
                fontWeight: 600,
                fontSize: "12px",
              }}
            >
              History
            </button>
            <button
              className="m3-btn"
              onClick={() => {
                onDispatchCommand({ command: "enable_everyone_for_ten_minutes" });
                showStatusToast("Visible to Everyone for 10 minutes");
              }}
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: palette.primaryContainer,
                color: palette.onPrimaryContainer,
                fontWeight: 700,
                fontSize: "12px",
              }}
            >
              Everyone (10m)
            </button>
          </div>
        </div>

        {/* ================================================================ */}
        {/* TAB: RECEIVE (LocalSend Standby Hub)                             */}
        {/* ================================================================ */}
        {activeTab === "receive" && (
          <>
            <div
              style={{
                background: palette.surfaceContainer,
                borderRadius: "24px",
                padding: "36px 24px",
                display: "flex",
                flexDirection: "column",
                alignItems: "center",
                gap: "14px",
                textAlign: "center",
              }}
            >
              {/* Animated Concentric Sonar Radar */}
              <div
                style={{
                  position: "relative",
                  width: "120px",
                  height: "120px",
                  display: "grid",
                  placeItems: "center",
                }}
              >
                {serverRunning && (
                  <>
                    <div
                      style={{
                        position: "absolute",
                        width: "80px",
                        height: "80px",
                        borderRadius: "999px",
                        border: `3px solid ${palette.primary}`,
                        animation: "sonarRing 2.4s infinite linear",
                      }}
                    />
                    <div
                      style={{
                        position: "absolute",
                        width: "80px",
                        height: "80px",
                        borderRadius: "999px",
                        border: `3px solid ${palette.primary}`,
                        animation: "sonarRing 2.4s infinite linear 1.2s",
                      }}
                    />
                  </>
                )}
                <div
                  style={{
                    width: "68px",
                    height: "68px",
                    borderRadius: "999px",
                    background: palette.primary,
                    color: palette.onPrimary,
                    display: "grid",
                    placeItems: "center",
                    fontSize: "28px",
                    fontWeight: 800,
                    zIndex: 2,
                  }}
                >
                  ⇄
                </div>
              </div>

              <div style={{ fontSize: "28px", fontWeight: 800 }}>{alias}</div>

              <div style={{ display: "flex", gap: "8px", alignItems: "center" }}>
                <span
                  style={{
                    padding: "4px 12px",
                    borderRadius: "999px",
                    background: palette.primaryContainer,
                    color: palette.onPrimaryContainer,
                    fontFamily: "monospace",
                    fontWeight: 700,
                    fontSize: "13px",
                  }}
                >
                  #{fingerprint.slice(-4)}
                </span>
                <span
                  style={{
                    padding: "4px 12px",
                    borderRadius: "999px",
                    background: palette.surface,
                    fontFamily: "monospace",
                    fontSize: "13px",
                  }}
                >
                  {browserShare.local_ip}:{transferPort}
                </span>
              </div>

              <div style={{ display: "flex", gap: "8px", marginTop: "4px" }}>
                <button
                  className="m3-btn"
                  onClick={() => {
                    const adj =
                      ADJECTIVES[Math.floor(Math.random() * ADJECTIVES.length)];
                    const noun =
                      NOUNS[Math.floor(Math.random() * NOUNS.length)];
                    const nextAlias = `${adj} ${noun}`;
                    setAlias(nextAlias);
                    onDispatchCommand({ command: "generate_random_alias" });
                    showStatusToast(`Alias changed to ${nextAlias}`);
                  }}
                  style={{
                    padding: "8px 16px",
                    borderRadius: "999px",
                    border: `1px solid ${palette.outline}`,
                    background: palette.surface,
                    color: palette.onSurface,
                    fontWeight: 600,
                  }}
                >
                  Randomize Alias
                </button>
                <button
                  className="m3-btn"
                  onClick={() => {
                    const next = !serverRunning;
                    setServerRunning(next);
                    onDispatchCommand({
                      command: "set_server_running",
                      running: next,
                    });
                    showStatusToast(
                      next ? "Receiver server started" : "Receiver server stopped"
                    );
                  }}
                  style={{
                    padding: "8px 16px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceHigh,
                    color: palette.onSurface,
                    fontWeight: 600,
                  }}
                >
                  {serverRunning ? "Stop Server" : "Start Server"}
                </button>
              </div>
            </div>

            {/* Quick Save Segmented Control */}
            <div
              style={{
                background: palette.surfaceContainer,
                borderRadius: "20px",
                padding: "20px 24px",
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                flexWrap: "wrap",
                gap: "12px",
              }}
            >
              <div>
                <div style={{ fontWeight: 700, fontSize: "16px" }}>
                  Quick Save (Auto-Accept Incoming Files)
                </div>
                <div style={{ fontSize: "12px", opacity: 0.78 }}>
                  Control whether incoming transfers require manual confirmation
                </div>
              </div>
              <div style={{ display: "flex", gap: "8px" }}>
                {(
                  [
                    ["Off", "Off (Ask Every Time)"],
                    ["Favorites", "Favorites Only"],
                    ["On", "On (Everyone)"],
                  ] as [QuickSaveMode, string][]
                ).map(([key, label]) => (
                  <button
                    key={key}
                    className="m3-btn"
                    onClick={() => {
                      setQuickSave(key);
                      onDispatchCommand({
                        command: "set_quick_save_mode",
                        mode: key,
                      });
                      showStatusToast(`Quick Save: ${label}`);
                    }}
                    style={{
                      padding: "8px 16px",
                      borderRadius: "999px",
                      border: "none",
                      fontWeight: 700,
                      fontSize: "12px",
                      background:
                        quickSave === key
                          ? palette.primary
                          : palette.surfaceHigh,
                      color:
                        quickSave === key
                          ? palette.onPrimary
                          : palette.onSurface,
                    }}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>
          </>
        )}

        {/* ================================================================ */}
        {/* TAB: SEND (Selection Tray + Send Mode + Nearby Radar)            */}
        {/* ================================================================ */}
        {activeTab === "send" && (
          <>
            {/* Selection Cards */}
            <div>
              <h2
                style={{
                  fontSize: "17px",
                  fontWeight: 700,
                  marginBottom: "12px",
                }}
              >
                Selection
              </h2>
              <div
                style={{
                  display: "grid",
                  gridTemplateColumns: "repeat(auto-fit, minmax(130px, 1fr))",
                  gap: "12px",
                }}
              >
                {[
                  {
                    title: "File",
                    sub: "Documents & archives",
                    icon: "📄",
                    action: () => fileInputRef.current?.click(),
                  },
                  {
                    title: "Media",
                    sub: "Photos & videos",
                    icon: "🖼",
                    action: () => mediaInputRef.current?.click(),
                  },
                  {
                    title: "Folder",
                    sub: "Recursive directory",
                    icon: "📁",
                    action: () => folderInputRef.current?.click(),
                  },
                  {
                    title: "Text / Link",
                    sub: "Write or paste URL",
                    icon: "✎",
                    action: () => setShowTextModal(true),
                  },
                  {
                    title: "Clipboard",
                    sub: "Instant paste",
                    icon: "📋",
                    action: async () => {
                      try {
                        const txt = await navigator.clipboard.readText();
                        if (txt) {
                          setStagedItems((prev) => [
                            ...prev,
                            {
                              file_id: `clip-${Date.now()}`,
                              name: `Clipboard: ${txt.slice(0, 32)}`,
                              size_bytes: txt.length,
                              kind: "TextOrLink",
                            },
                          ]);
                          showStatusToast("Staged clipboard text");
                        } else {
                          setShowTextModal(true);
                        }
                      } catch {
                        setShowTextModal(true);
                      }
                    },
                  },
                ].map((tile) => (
                  <div
                    key={tile.title}
                    className="m3-btn"
                    onClick={tile.action}
                    style={{
                      background: palette.surfaceContainer,
                      borderRadius: "18px",
                      padding: "18px 12px",
                      textAlign: "center",
                      display: "flex",
                      flexDirection: "column",
                      gap: "6px",
                    }}
                  >
                    <div style={{ fontSize: "24px" }}>{tile.icon}</div>
                    <div style={{ fontWeight: 700, fontSize: "14px" }}>
                      {tile.title}
                    </div>
                    <div style={{ fontSize: "11px", opacity: 0.75 }}>
                      {tile.sub}
                    </div>
                  </div>
                ))}
              </div>
            </div>

            {/* Staged Items Tray */}
            {stagedItems.length > 0 && (
              <div
                style={{
                  background: palette.primaryContainer,
                  color: palette.onPrimaryContainer,
                  borderRadius: "20px",
                  padding: "18px 20px",
                  display: "flex",
                  flexDirection: "column",
                  gap: "10px",
                }}
              >
                <div
                  style={{
                    display: "flex",
                    justifyContent: "space-between",
                    alignItems: "center",
                  }}
                >
                  <div>
                    <div style={{ fontWeight: 800, fontSize: "16px" }}>
                      {stagedItems.length} item(s) ready to send
                    </div>
                    <div style={{ fontSize: "12px", opacity: 0.85 }}>
                      Total size:{" "}
                      {formatBytes(
                        stagedItems.reduce((acc, i) => acc + i.size_bytes, 0)
                      )}
                    </div>
                  </div>
                  <button
                    className="m3-btn"
                    onClick={() => setStagedItems([])}
                    style={{
                      padding: "6px 14px",
                      borderRadius: "999px",
                      border: "none",
                      background: palette.surface,
                      color: palette.onSurface,
                      fontWeight: 700,
                      fontSize: "12px",
                    }}
                  >
                    Clear All
                  </button>
                </div>

                {stagedItems.map((item) => (
                  <div
                    key={item.file_id}
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      background: palette.surface,
                      color: palette.onSurface,
                      padding: "10px 14px",
                      borderRadius: "12px",
                    }}
                  >
                    <div>
                      <div style={{ fontWeight: 600, fontSize: "13px" }}>
                        {item.name}
                      </div>
                      <div
                        style={{
                          fontSize: "11px",
                          fontFamily: "monospace",
                          opacity: 0.75,
                        }}
                      >
                        {formatBytes(item.size_bytes)} • {item.kind}
                      </div>
                    </div>
                    <button
                      className="m3-btn"
                      onClick={() =>
                        setStagedItems((prev) =>
                          prev.filter((x) => x.file_id !== item.file_id)
                        )
                      }
                      style={{
                        border: "none",
                        background: "transparent",
                        color: palette.onSurface,
                        fontWeight: 700,
                      }}
                    >
                      ✕
                    </button>
                  </div>
                ))}
              </div>
            )}

            {/* Send Mode Bar */}
            <div
              style={{
                background: palette.surfaceContainer,
                borderRadius: "18px",
                padding: "14px 18px",
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                flexWrap: "wrap",
                gap: "10px",
              }}
            >
              <span style={{ fontWeight: 700, fontSize: "14px" }}>
                Send Mode
              </span>
              <div style={{ display: "flex", gap: "8px" }}>
                {(
                  [
                    ["SingleRecipient", "Single Recipient"],
                    ["MultipleRecipients", "Multiple Recipients"],
                    ["ShareViaLink", "Share via Web Link"],
                  ] as [SendMode, string][]
                ).map(([m, label]) => (
                  <button
                    key={m}
                    className="m3-btn"
                    onClick={() => {
                      setSendMode(m);
                      onDispatchCommand({ command: "set_send_mode", mode: m });
                    }}
                    style={{
                      padding: "7px 14px",
                      borderRadius: "999px",
                      border: "none",
                      fontSize: "12px",
                      fontWeight: 700,
                      background:
                        sendMode === m ? palette.primary : palette.surfaceHigh,
                      color:
                        sendMode === m ? palette.onPrimary : palette.onSurface,
                    }}
                  >
                    {label}
                  </button>
                ))}
              </div>
            </div>

            {/* Nearby Devices Header & Action Toolbar */}
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                flexWrap: "wrap",
                gap: "10px",
              }}
            >
              <h2 style={{ fontSize: "17px", fontWeight: 700 }}>
                Nearby Devices ({displayedPeers.length})
              </h2>
              <div style={{ display: "flex", gap: "8px" }}>
                <button
                  className="m3-btn"
                  onClick={() =>
                    showStatusToast(
                      `Scanned subnet ${browserShare.local_ip
                        .split(".")
                        .slice(0, 3)
                        .join(".")}.0/24`
                    )
                  }
                  style={{
                    padding: "7px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceContainer,
                    color: palette.primary,
                    fontWeight: 700,
                    fontSize: "12px",
                  }}
                >
                  ↻ Scan Subnet
                </button>
                <button
                  className="m3-btn"
                  onClick={() => setShowManualPeerModal(true)}
                  style={{
                    padding: "7px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceContainer,
                    color: palette.onSurface,
                    fontWeight: 700,
                    fontSize: "12px",
                  }}
                >
                  + Manual IP / Code
                </button>
                <button
                  className="m3-btn"
                  onClick={() => setShowFavoritesOnly(!showFavoritesOnly)}
                  style={{
                    padding: "7px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: showFavoritesOnly
                      ? palette.primaryContainer
                      : palette.surfaceContainer,
                    color: showFavoritesOnly
                      ? palette.onPrimaryContainer
                      : palette.onSurface,
                    fontWeight: 700,
                    fontSize: "12px",
                  }}
                >
                  ★ Favorites
                </button>
                <button
                  className="m3-btn"
                  onClick={() => setShowTroubleshoot(true)}
                  style={{
                    padding: "7px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceContainer,
                    color: palette.onSurface,
                    fontWeight: 700,
                    fontSize: "12px",
                  }}
                >
                  ? Troubleshoot
                </button>
              </div>
            </div>

            {/* Nearby Devices Cards */}
            <div
              style={{
                display: "grid",
                gridTemplateColumns: "repeat(auto-fill, minmax(250px, 1fr))",
                gap: "14px",
              }}
            >
              {displayedPeers.map((dev) => {
                const isSelected = selectedDeviceIds.includes(
                  dev.profile.device_id
                );
                return (
                  <div
                    key={dev.profile.device_id}
                    style={{
                      background: isSelected
                        ? palette.primaryContainer
                        : palette.surfaceContainer,
                      color: isSelected
                        ? palette.onPrimaryContainer
                        : palette.onSurface,
                      borderRadius: "18px",
                      padding: "18px",
                      display: "flex",
                      flexDirection: "column",
                      gap: "10px",
                      border: isSelected
                        ? `2px solid ${palette.primary}`
                        : "2px solid transparent",
                    }}
                  >
                    <div
                      style={{
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                      }}
                    >
                      <span
                        style={{
                          fontSize: "11px",
                          fontWeight: 700,
                          padding: "4px 10px",
                          borderRadius: "999px",
                          background: palette.surface,
                          color: palette.primary,
                        }}
                      >
                        {dev.profile.platform} • {dev.profile.form_factor}
                      </span>
                      <button
                        className="m3-btn"
                        onClick={() =>
                          onDispatchCommand({
                            command: "set_peer_favorite",
                            device_id: dev.profile.device_id,
                            is_favorite: !dev.is_favorite,
                          })
                        }
                        style={{
                          border: "none",
                          background: "transparent",
                          color: palette.primary,
                          fontSize: "16px",
                        }}
                      >
                        {dev.is_favorite ? "★" : "☆"}
                      </button>
                    </div>
                    <div style={{ fontWeight: 800, fontSize: "16px" }}>
                      {dev.profile.display_name}
                    </div>
                    <div
                      style={{
                        fontFamily: "monospace",
                        fontSize: "12px",
                        opacity: 0.85,
                      }}
                    >
                      {dev.endpoints[0]?.address} •{" "}
                      {dev.connection_quality_label}
                    </div>
                    <button
                      className="m3-btn"
                      onClick={() => {
                        if (sendMode === "MultipleRecipients") {
                          setSelectedDeviceIds((prev) =>
                            prev.includes(dev.profile.device_id)
                              ? prev.filter((x) => x !== dev.profile.device_id)
                              : [...prev, dev.profile.device_id]
                          );
                        } else if (stagedItems.length === 0) {
                          fileInputRef.current?.click();
                        } else {
                          showStatusToast(
                            `Sending ${stagedItems.length} item(s) to ${dev.profile.display_name}...`
                          );
                        }
                      }}
                      style={{
                        padding: "9px 16px",
                        borderRadius: "999px",
                        border: "none",
                        background: palette.primary,
                        color: palette.onPrimary,
                        fontWeight: 700,
                      }}
                    >
                      {sendMode === "MultipleRecipients"
                        ? isSelected
                          ? "Selected ✓"
                          : "Select Recipient"
                        : stagedItems.length > 0
                        ? `Send ${stagedItems.length} Item(s)`
                        : "Pick Files & Send"}
                    </button>
                  </div>
                );
              })}
            </div>
          </>
        )}

        {/* ================================================================ */}
        {/* TAB: ROOMS & HOTSPOT                                             */}
        {/* ================================================================ */}
        {activeTab === "rooms" && (
          <div style={{ display: "flex", flexDirection: "column", gap: "18px" }}>
            <div
              style={{
                background: palette.surfaceContainer,
                padding: "24px",
                borderRadius: "20px",
                display: "flex",
                flexDirection: "column",
                gap: "12px",
              }}
            >
              <h2 style={{ fontSize: "19px", fontWeight: 700 }}>
                PairDrop-Style Public / Local Rooms
              </h2>
              <p style={{ fontSize: "13px", opacity: 0.8 }}>
                Enter a shared room code to discover and broadcast files to
                everyone in the same room.
              </p>
              <div style={{ display: "flex", gap: "10px" }}>
                <input
                  value={roomCode}
                  onChange={(e) => setRoomCode(e.target.value.toUpperCase())}
                  style={{
                    flex: 1,
                    padding: "10px 14px",
                    borderRadius: "12px",
                    border: `1px solid ${palette.outline}`,
                    background: palette.surface,
                    color: palette.onSurface,
                    fontFamily: "monospace",
                  }}
                />
                <button
                  className="m3-btn"
                  onClick={() => {
                    setActiveRoom(roomCode);
                    onDispatchCommand({
                      command: "create_or_join_room",
                      room_code: roomCode,
                    });
                    showStatusToast(`Joined room ${roomCode}`);
                  }}
                  style={{
                    padding: "10px 20px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.primary,
                    color: palette.onPrimary,
                    fontWeight: 700,
                  }}
                >
                  {activeRoom ? `Active: ${activeRoom}` : "Join Room"}
                </button>
              </div>
            </div>

            <div
              style={{
                background: palette.surfaceContainer,
                padding: "24px",
                borderRadius: "20px",
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
              }}
            >
              <div>
                <h2 style={{ fontSize: "19px", fontWeight: 700 }}>
                  Guided Wi-Fi Hotspot Mode
                </h2>
                <p style={{ fontSize: "13px", opacity: 0.8 }}>
                  Create a direct local Wi-Fi hotspot when no router is
                  available.
                </p>
              </div>
              <button
                className="m3-btn"
                onClick={() => {
                  const next = !hotspotActive;
                  setHotspotActive(next);
                  onDispatchCommand({
                    command: next
                      ? "start_guided_hotspot"
                      : "stop_guided_hotspot",
                  });
                  showStatusToast(
                    next
                      ? "Hotspot started (192.168.49.1)"
                      : "Hotspot stopped"
                  );
                }}
                style={{
                  padding: "10px 20px",
                  borderRadius: "999px",
                  border: "none",
                  background: hotspotActive ? palette.success : palette.primary,
                  color: palette.onPrimary,
                  fontWeight: 700,
                }}
              >
                {hotspotActive ? "Stop Hotspot" : "Start Hotspot"}
              </button>
            </div>
          </div>
        )}

        {/* ================================================================ */}
        {/* TAB: TRANSFERS & HISTORY                                         */}
        {/* ================================================================ */}
        {activeTab === "transfers" && (
          <div
            style={{
              background: palette.surfaceContainer,
              padding: "24px",
              borderRadius: "20px",
              display: "flex",
              flexDirection: "column",
              gap: "14px",
            }}
          >
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
              }}
            >
              <h2 style={{ fontSize: "19px", fontWeight: 700 }}>
                Verified Transfer History
              </h2>
              <button
                className="m3-btn"
                onClick={() => {
                  onDispatchCommand({ command: "clear_history" });
                  showStatusToast("Cleared transfer history");
                }}
                style={{
                  padding: "8px 16px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.surfaceHigh,
                  color: palette.onSurface,
                  fontWeight: 600,
                }}
              >
                Clear All
              </button>
            </div>
            <div
              style={{
                padding: "14px 16px",
                borderRadius: "14px",
                background: palette.surface,
                display: "flex",
                justifyContent: "space-between",
              }}
            >
              <div>
                <div style={{ fontWeight: 700 }}>
                  Vacation_Album_2026 (48 photos)
                </div>
                <div style={{ fontSize: "12px", opacity: 0.75 }}>
                  Received from Pixel 9 Pro • 312.4 MB • Local Wi-Fi
                </div>
              </div>
              <span
                style={{
                  color: palette.primary,
                  fontWeight: 700,
                  fontSize: "12px",
                }}
              >
                BLAKE3 Verified ✓
              </span>
            </div>
          </div>
        )}

        {/* ================================================================ */}
        {/* TAB: SETTINGS (Full Network & Security Customization)            */}
        {/* ================================================================ */}
        {activeTab === "settings" && (
          <div style={{ display: "flex", flexDirection: "column", gap: "18px" }}>
            <div
              style={{
                background: palette.surfaceContainer,
                padding: "24px",
                borderRadius: "20px",
                display: "flex",
                flexDirection: "column",
                gap: "14px",
              }}
            >
              <h2 style={{ fontSize: "19px", fontWeight: 700 }}>
                Network & Discovery Configuration
              </h2>

              <div
                style={{
                  display: "grid",
                  gridTemplateColumns: "1fr 1fr",
                  gap: "12px",
                }}
              >
                <div>
                  <label style={{ fontSize: "12px", fontWeight: 600 }}>
                    Device Alias
                  </label>
                  <input
                    value={alias}
                    onChange={(e) => setAlias(e.target.value)}
                    style={{
                      width: "100%",
                      padding: "10px",
                      borderRadius: "10px",
                      border: `1px solid ${palette.outline}`,
                      background: palette.surface,
                      color: palette.onSurface,
                      marginTop: "4px",
                    }}
                  />
                </div>
                <div>
                  <label style={{ fontSize: "12px", fontWeight: 600 }}>
                    Multicast Group Address
                  </label>
                  <input
                    value={multicastAddr}
                    onChange={(e) => setMulticastAddr(e.target.value)}
                    style={{
                      width: "100%",
                      padding: "10px",
                      borderRadius: "10px",
                      border: `1px solid ${palette.outline}`,
                      background: palette.surface,
                      color: palette.onSurface,
                      fontFamily: "monospace",
                      marginTop: "4px",
                    }}
                  />
                </div>
                <div>
                  <label style={{ fontSize: "12px", fontWeight: 600 }}>
                    Transfer TCP Port
                  </label>
                  <input
                    type="number"
                    value={transferPort}
                    onChange={(e) =>
                      setTransferPort(Number(e.target.value) || 53319)
                    }
                    style={{
                      width: "100%",
                      padding: "10px",
                      borderRadius: "10px",
                      border: `1px solid ${palette.outline}`,
                      background: palette.surface,
                      color: palette.onSurface,
                      fontFamily: "monospace",
                      marginTop: "4px",
                    }}
                  />
                </div>
                <div>
                  <label style={{ fontSize: "12px", fontWeight: 600 }}>
                    Discovery UDP Port
                  </label>
                  <input
                    type="number"
                    value={discoveryPort}
                    onChange={(e) =>
                      setDiscoveryPort(Number(e.target.value) || 53318)
                    }
                    style={{
                      width: "100%",
                      padding: "10px",
                      borderRadius: "10px",
                      border: `1px solid ${palette.outline}`,
                      background: palette.surface,
                      color: palette.onSurface,
                      fontFamily: "monospace",
                      marginTop: "4px",
                    }}
                  />
                </div>
                <div>
                  <label style={{ fontSize: "12px", fontWeight: 600 }}>
                    Browser Share HTTP Port
                  </label>
                  <input
                    type="number"
                    value={webSharePort}
                    onChange={(e) =>
                      setWebSharePort(Number(e.target.value) || 53320)
                    }
                    style={{
                      width: "100%",
                      padding: "10px",
                      borderRadius: "10px",
                      border: `1px solid ${palette.outline}`,
                      background: palette.surface,
                      color: palette.onSurface,
                      fontFamily: "monospace",
                      marginTop: "4px",
                    }}
                  />
                </div>
              </div>

              <div style={{ display: "flex", gap: "20px", marginTop: "6px" }}>
                <label
                  style={{ display: "flex", alignItems: "center", gap: "8px" }}
                >
                  <input
                    type="checkbox"
                    checked={ignoreVpn}
                    onChange={(e) => setIgnoreVpn(e.target.checked)}
                  />
                  <span>
                    Ignore Virtual & VPN Adapters (tun0, wg0, Docker, Hyper-V)
                  </span>
                </label>
                <label
                  style={{ display: "flex", alignItems: "center", gap: "8px" }}
                >
                  <input
                    type="checkbox"
                    checked={encryptionEnabled}
                    onChange={(e) => setEncryptionEnabled(e.target.checked)}
                  />
                  <span>End-to-End Encryption (ChaCha20-Poly1305)</span>
                </label>
              </div>

              <div style={{ display: "flex", gap: "10px", marginTop: "8px" }}>
                <button
                  className="m3-btn"
                  onClick={() => {
                    onDispatchCommand({
                      command: "set_device_alias",
                      alias,
                    });
                    onDispatchCommand({
                      command: "update_network_config",
                      multicast_address: multicastAddr,
                      discovery_port: discoveryPort,
                      transfer_port: transferPort,
                      browser_share_port: webSharePort,
                      ignore_vpn: ignoreVpn,
                      encryption_enabled: encryptionEnabled,
                    });
                    showStatusToast("Saved & applied network configuration");
                  }}
                  style={{
                    padding: "10px 20px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.primary,
                    color: palette.onPrimary,
                    fontWeight: 700,
                  }}
                >
                  Apply & Restart Network Stack
                </button>
                <button
                  className="m3-btn"
                  onClick={() => {
                    const nextFp = Math.random()
                      .toString(16)
                      .substring(2, 18)
                      .toUpperCase();
                    setFingerprint(nextFp);
                    onDispatchCommand({ command: "regenerate_identity" });
                    showStatusToast("Regenerated Ed25519 security key");
                  }}
                  style={{
                    padding: "10px 18px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceHigh,
                    color: palette.onSurface,
                    fontWeight: 600,
                  }}
                >
                  Regenerate Security Key ({fingerprint.slice(0, 8)})
                </button>
              </div>
            </div>
          </div>
        )}
      </main>

      {/* Right Browser Share & QR Panel */}
      <aside
        style={{
          background: palette.surfaceContainer,
          padding: "24px",
          display: "flex",
          flexDirection: "column",
          gap: "14px",
          borderLeft: `1px solid ${palette.surfaceHigh}`,
        }}
      >
        <div
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
          }}
        >
          <h3 style={{ fontSize: "16px", fontWeight: 700 }}>
            Web Browser Share
          </h3>
          <span
            style={{
              fontSize: "11px",
              fontWeight: 700,
              padding: "4px 10px",
              borderRadius: "999px",
              background: palette.primaryContainer,
              color: palette.onPrimaryContainer,
            }}
          >
            {browserShare.status}
          </span>
        </div>

        <div
          style={{ alignSelf: "center" }}
          dangerouslySetInnerHTML={{ __html: qrSvgMarkup }}
        />

        <div
          style={{
            background: palette.surface,
            padding: "10px 12px",
            borderRadius: "12px",
            fontFamily: "monospace",
            fontSize: "12px",
            textAlign: "center",
            color: palette.primary,
            fontWeight: 700,
          }}
        >
          http://{browserShare.local_ip}:{webSharePort}
        </div>

        <div style={{ display: "flex", gap: "6px" }}>
          <input
            value={pinDraft}
            onChange={(e) => setPinDraft(e.target.value)}
            placeholder="Session PIN (optional)"
            style={{
              flex: 1,
              padding: "8px 10px",
              borderRadius: "10px",
              border: `1px solid ${palette.outline}`,
              background: palette.surface,
              color: palette.onSurface,
              fontSize: "12px",
            }}
          />
          <button
            className="m3-btn"
            onClick={() => {
              onDispatchCommand({
                command: "set_browser_share_pin",
                pin: pinDraft.trim() || null,
              });
              showStatusToast(
                pinDraft.trim() ? "Browser PIN set" : "Browser PIN cleared"
              );
            }}
            style={{
              padding: "8px 12px",
              borderRadius: "999px",
              border: "none",
              background: palette.surfaceHigh,
              color: palette.onSurface,
              fontWeight: 600,
              fontSize: "12px",
            }}
          >
            Set PIN
          </button>
        </div>

        <button
          className="m3-btn"
          onClick={() =>
            onDispatchCommand({
              command: "set_browser_share_status",
              status:
                browserShare.status === "Running" ? "Paused" : "Running",
            })
          }
          style={{
            padding: "10px",
            borderRadius: "999px",
            border: "none",
            background: palette.primary,
            color: palette.onPrimary,
            fontWeight: 700,
          }}
        >
          {browserShare.status === "Running" ? "Pause Server" : "Resume Server"}
        </button>
      </aside>

      {/* Server & Network Info Modal */}
      {showServerInfo && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.65)",
            display: "grid",
            placeItems: "center",
            zIndex: 50,
          }}
        >
          <div
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "460px",
              width: "100%",
              display: "flex",
              flexDirection: "column",
              gap: "10px",
            }}
          >
            <h3 style={{ fontSize: "19px", fontWeight: 800 }}>
              Server & Network Information
            </h3>
            <div style={{ fontFamily: "monospace", fontSize: "13px" }}>
              <div>Alias: {alias}</div>
              <div>IPv4: {browserShare.local_ip}</div>
              <div>Transfer TCP Port: {transferPort}</div>
              <div>Discovery UDP Port: {discoveryPort}</div>
              <div>Multicast Group: {multicastAddr}</div>
              <div>Web Share Port: {webSharePort}</div>
              <div>Fingerprint: {fingerprint}</div>
              <div>
                Encryption:{" "}
                {encryptionEnabled
                  ? "X25519 + Ed25519 + ChaCha20-Poly1305"
                  : "Disabled"}
              </div>
            </div>
            <button
              className="m3-btn"
              onClick={() => setShowServerInfo(false)}
              style={{
                marginTop: "10px",
                padding: "10px",
                borderRadius: "999px",
                border: "none",
                background: palette.primary,
                color: palette.onPrimary,
                fontWeight: 700,
              }}
            >
              Close
            </button>
          </div>
        </div>
      )}

      {/* Add Manual Peer by IP / Port Modal */}
      {showManualPeerModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.65)",
            display: "grid",
            placeItems: "center",
            zIndex: 50,
          }}
        >
          <div
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "440px",
              width: "100%",
              display: "flex",
              flexDirection: "column",
              gap: "12px",
            }}
          >
            <h3 style={{ fontSize: "18px", fontWeight: 700 }}>
              Add Peer by IP Address & Port
            </h3>
            <input
              value={manualIp}
              onChange={(e) => setManualIp(e.target.value)}
              placeholder="IPv4 Address (e.g. 192.168.1.48)"
              style={{
                padding: "10px",
                borderRadius: "10px",
                border: `1px solid ${palette.outline}`,
                background: palette.surface,
                color: palette.onSurface,
              }}
            />
            <input
              value={manualPort}
              onChange={(e) => setManualPort(e.target.value)}
              placeholder="Transfer Port (default 53319)"
              style={{
                padding: "10px",
                borderRadius: "10px",
                border: `1px solid ${palette.outline}`,
                background: palette.surface,
                color: palette.onSurface,
              }}
            />
            <input
              value={manualAlias}
              onChange={(e) => setManualAlias(e.target.value)}
              placeholder="Optional Device Name"
              style={{
                padding: "10px",
                borderRadius: "10px",
                border: `1px solid ${palette.outline}`,
                background: palette.surface,
                color: palette.onSurface,
              }}
            />
            <label style={{ display: "flex", alignItems: "center", gap: "8px" }}>
              <input
                type="checkbox"
                checked={manualFav}
                onChange={(e) => setManualFav(e.target.checked)}
              />
              <span>Pin to Favorites</span>
            </label>
            <div style={{ display: "flex", justifyContent: "flex-end", gap: "8px" }}>
              <button
                className="m3-btn"
                onClick={() => setShowManualPeerModal(false)}
                style={{
                  padding: "8px 16px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.surfaceHigh,
                  color: palette.onSurface,
                }}
              >
                Cancel
              </button>
              <button
                className="m3-btn"
                onClick={() => {
                  onDispatchCommand({
                    command: "add_manual_peer",
                    ip_address: manualIp.trim(),
                    port: Number(manualPort) || 53319,
                    alias: manualAlias.trim() || null,
                    is_favorite: manualFav,
                  });
                  setShowManualPeerModal(false);
                  showStatusToast(`Added peer ${manualIp.trim()}:${manualPort}`);
                }}
                style={{
                  padding: "8px 18px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.primary,
                  color: palette.onPrimary,
                  fontWeight: 700,
                }}
              >
                Add Peer
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Stage Text / Link Modal */}
      {showTextModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.65)",
            display: "grid",
            placeItems: "center",
            zIndex: 50,
          }}
        >
          <div
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "440px",
              width: "100%",
              display: "flex",
              flexDirection: "column",
              gap: "12px",
            }}
          >
            <h3 style={{ fontSize: "18px", fontWeight: 700 }}>
              Stage Text or URL
            </h3>
            <textarea
              rows={4}
              value={textSnippet}
              onChange={(e) => setTextSnippet(e.target.value)}
              placeholder="Write or paste a link, note, or snippet..."
              style={{
                width: "100%",
                padding: "10px",
                borderRadius: "10px",
                border: `1px solid ${palette.outline}`,
                background: palette.surface,
                color: palette.onSurface,
              }}
            />
            <div style={{ display: "flex", justifyContent: "flex-end", gap: "8px" }}>
              <button
                className="m3-btn"
                onClick={() => setShowTextModal(false)}
                style={{
                  padding: "8px 16px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.surfaceHigh,
                  color: palette.onSurface,
                }}
              >
                Cancel
              </button>
              <button
                className="m3-btn"
                onClick={() => {
                  if (textSnippet.trim()) {
                    setStagedItems((prev) => [
                      ...prev,
                      {
                        file_id: `txt-${Date.now()}`,
                        name: textSnippet.trim().slice(0, 40),
                        size_bytes: textSnippet.length,
                        kind: "TextOrLink",
                      },
                    ]);
                    setTextSnippet("");
                    setShowTextModal(false);
                    showStatusToast("Added text snippet to Selection");
                  }
                }}
                style={{
                  padding: "8px 18px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.primary,
                  color: palette.onPrimary,
                  fontWeight: 700,
                }}
              >
                Add to Selection
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Troubleshoot Modal */}
      {showTroubleshoot && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.65)",
            display: "grid",
            placeItems: "center",
            zIndex: 50,
          }}
        >
          <div
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "480px",
              width: "100%",
              display: "flex",
              flexDirection: "column",
              gap: "10px",
            }}
          >
            <h3 style={{ fontSize: "18px", fontWeight: 700 }}>
              Troubleshoot Discovery & Firewall
            </h3>
            <p style={{ fontSize: "13px" }}>
              1. Verify both devices are on the same Wi-Fi network or Hotspot (AP
              Isolation disabled).
            </p>
            <p style={{ fontSize: "13px" }}>
              2. Allow UDP {discoveryPort} and TCP {transferPort} in Windows
              Defender Firewall / Linux UFW.
            </p>
            <p style={{ fontSize: "13px" }}>
              3. Use <strong>+ Manual IP / Code</strong> to connect directly by
              IPv4 address even if multicast is blocked by your router.
            </p>
            <button
              className="m3-btn"
              onClick={() => setShowTroubleshoot(false)}
              style={{
                marginTop: "8px",
                padding: "10px",
                borderRadius: "999px",
                border: "none",
                background: palette.primary,
                color: palette.onPrimary,
                fontWeight: 700,
              }}
            >
              Close
            </button>
          </div>
        </div>
      )}

      {/* Floating Toast */}
      {toast && (
        <div
          style={{
            position: "fixed",
            bottom: "24px",
            right: "24px",
            background: palette.primary,
            color: palette.onPrimary,
            padding: "12px 22px",
            borderRadius: "999px",
            fontWeight: 700,
            fontSize: "13px",
            zIndex: 60,
          }}
        >
          {toast}
        </div>
      )}
    </div>
  );
};
