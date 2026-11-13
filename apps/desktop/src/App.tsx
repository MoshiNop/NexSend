import React, { useEffect, useState } from "react";
import {
  BrowserShareSnapshot,
  CoreCommand,
  DiscoveredDevice,
  SasVerification,
  ThemePreference,
  VisibilityMode,
} from "./bridge";

type NavTab = "nearby" | "rooms" | "browser" | "transfers" | "settings" | "diagnostics";
type HistoryFilterKind = "all" | "files" | "media" | "text";

interface DesktopAppProps {
  deviceName: string;
  visibility: VisibilityMode;
  timerRemainingSecs: number | null;
  nearbyDevices: DiscoveredDevice[];
  browserShare: BrowserShareSnapshot;
  qrSvgMarkup: string;
  onDispatchCommand: (cmd: CoreCommand) => void;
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
  const [activeTab, setActiveTab] = useState<NavTab>("nearby");
  const [themePref, setThemePref] = useState<ThemePreference>("Dark");
  const [selectedDeviceIds, setSelectedDeviceIds] = useState<string[]>([]);
  const [manualCode, setManualCode] = useState("");
  const [pinDraft, setPinDraft] = useState(browserShare.pin_code ?? "");
  const [activeSas, setActiveSas] = useState<SasVerification | null>(null);
  const [isDraggingOver, setIsDraggingOver] = useState(false);

  // Instant text / URL / clipboard modal state
  const [showTextModal, setShowTextModal] = useState(false);
  const [textSnippet, setTextSnippet] = useState("");

  // Guided Hotspot state
  const [hotspotActive, setHotspotActive] = useState(false);

  // Group Rooms state
  const [roomCodeInput, setRoomCodeInput] = useState("TEAM-42");
  const [activeRoomCode, setActiveRoomCode] = useState<string | null>("TEAM-42");
  const [roomItems, setRoomItems] = useState<
    { id: string; title: string; sender: string; size: string; time: string }[]
  >([
    {
      id: "r1",
      title: "Architecture_Diagram_v2.pdf",
      sender: deviceName,
      size: "4.8 MB",
      time: "Just now",
    },
  ]);

  // Transfers & History search/filter state
  const [historyFilter, setHistoryFilter] = useState<HistoryFilterKind>("all");
  const [historySearch, setHistorySearch] = useState("");

  // Resolve effective Light or Dark palette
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

  const isDark =
    themePref === "Dark" || (themePref === "System" && systemPrefersDark);

  const cycleTheme = () => {
    const order: ThemePreference[] = ["Dark", "Light", "System"];
    const next = order[(order.indexOf(themePref) + 1) % order.length];
    setThemePref(next);
    onDispatchCommand({ command: "set_theme_preference", theme: next });
  };

  const toggleSelectDevice = (id: string) => {
    setSelectedDeviceIds((prev) =>
      prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]
    );
  };

  const palette = isDark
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
        warning: "#FFBA38",
        error: "#FFB4AB",
      }
    : {
        surface: "#F5FAFB",
        onSurface: "#171D1E",
        surfaceContainer: "#E9EFF0",
        surfaceHigh: "#DEE4E5",
        primary: "#006874",
        onPrimary: "#FFFFFF",
        primaryContainer: "#97F0FF",
        onPrimaryContainer: "#001F24",
        outline: "#6F797B",
        success: "#1B6D36",
        warning: "#7C5800",
        error: "#BA1A1A",
      };

  const historyEntries = [
    {
      id: "h1",
      name: "Vacation_Album_2026 (48 photos)",
      peer: "Pixel 9 Pro",
      size: "312.4 MB",
      kind: "media" as HistoryFilterKind,
      direction: "Received",
      verified: "BLAKE3 Verified",
    },
    {
      id: "h2",
      name: "release-build-linux-x64.tar.zst",
      peer: "ThinkPad X1 Carbon",
      size: "1.42 GB",
      kind: "files" as HistoryFilterKind,
      direction: "Sent",
      verified: "BLAKE3 Verified",
    },
    {
      id: "h3",
      name: "https://nexsend.local/design-specs",
      peer: "Galaxy Tab S9",
      size: "34 B",
      kind: "text" as HistoryFilterKind,
      direction: "Received",
      verified: "Instant Link",
    },
  ].filter(
    (item) =>
      (historyFilter === "all" || item.kind === historyFilter) &&
      (item.name.toLowerCase().includes(historySearch.toLowerCase()) ||
        item.peer.toLowerCase().includes(historySearch.toLowerCase()))
  );

  return (
    <div
      onDragOver={(e) => {
        e.preventDefault();
        setIsDraggingOver(true);
      }}
      onDragLeave={() => setIsDraggingOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setIsDraggingOver(false);
      }}
      style={{
        display: "grid",
        gridTemplateColumns: "248px 1fr 340px",
        minHeight: "100vh",
        background: palette.surface,
        color: palette.onSurface,
        fontFamily: "'Inter', 'Roboto', system-ui, sans-serif",
        transition: "background-color 0.25s cubic-bezier(0.2, 0, 0, 1), color 0.25s ease",
      }}
    >
      <style>{`
        @keyframes nexsendRadarPulse {
          0% { box-shadow: 0 0 0 0 rgba(79, 216, 235, 0.5); }
          70% { box-shadow: 0 0 0 14px rgba(79, 216, 235, 0); }
          100% { box-shadow: 0 0 0 0 rgba(79, 216, 235, 0); }
        }
        @keyframes nexsendFadeUp {
          from { opacity: 0; transform: translateY(8px); }
          to { opacity: 1; transform: translateY(0); }
        }
        .m3-card {
          animation: nexsendFadeUp 0.28s cubic-bezier(0.2, 0, 0, 1);
          transition: transform 0.2s cubic-bezier(0.2, 0, 0, 1), box-shadow 0.2s ease, background-color 0.25s ease;
        }
        .m3-card:hover {
          transform: translateY(-2px);
        }
        .m3-btn {
          transition: transform 0.15s cubic-bezier(0.2, 0, 0, 1), opacity 0.15s ease;
        }
        .m3-btn:hover { opacity: 0.92; transform: translateY(-1px); }
        .m3-btn:active { transform: scale(0.97); }
      `}</style>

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
                animation:
                  visibility !== "Hidden"
                    ? "nexsendRadarPulse 2.4s infinite"
                    : "none",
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
                  letterSpacing: "-0.3px",
                }}
              >
                NexSend
              </div>
              <div style={{ fontSize: "12px", opacity: 0.78 }}>{deviceName}</div>
            </div>
          </div>

          {(
            [
              ["nearby", "Nearby Devices"],
              ["rooms", "Group Rooms"],
              ["browser", "Browser Share"],
              ["transfers", "Transfers & History"],
              ["settings", "Settings"],
              ["diagnostics", "Diagnostics"],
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
                cursor: "pointer",
                fontWeight: 600,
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

        {/* Bottom Theme Mode & Security Badge */}
        <div style={{ display: "flex", flexDirection: "column", gap: "10px" }}>
          <button
            className="m3-btn"
            onClick={cycleTheme}
            style={{
              padding: "10px 14px",
              borderRadius: "999px",
              border: `1px solid ${palette.outline}`,
              background: palette.surface,
              color: palette.onSurface,
              cursor: "pointer",
              fontWeight: 600,
              fontSize: "13px",
              display: "flex",
              justifyContent: "space-between",
              alignItems: "center",
            }}
          >
            <span>Appearance</span>
            <span style={{ color: palette.primary }}>
              {themePref === "Dark"
                ? "Dark"
                : themePref === "Light"
                ? "Light"
                : "Auto"}
            </span>
          </button>
          <div
            style={{
              padding: "10px 14px",
              borderRadius: "14px",
              background: palette.surface,
              fontSize: "11px",
              opacity: 0.8,
            }}
          >
            Protocol: nexsend/1 • X25519 + ChaCha20-Poly1305 • BLAKE3
          </div>
        </div>
      </aside>

      {/* Center Workspace */}
      <main
        style={{
          padding: "28px",
          display: "flex",
          flexDirection: "column",
          gap: "22px",
          overflowY: "auto",
        }}
      >
        {/* Top Bar with Visibility Pill, Quick Theme Toggle, and Guided Hotspot */}
        <div
          className="m3-card"
          style={{
            display: "flex",
            justifyContent: "space-between",
            alignItems: "center",
            flexWrap: "wrap",
            gap: "12px",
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
                background:
                  visibility === "Hidden" ? palette.outline : palette.success,
              }}
            />
            <span style={{ fontWeight: 700 }}>Visibility: {visibility}</span>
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
                {Math.floor(timerRemainingSecs / 60)}m {timerRemainingSecs % 60}s left
              </span>
            )}
          </div>

          <div style={{ display: "flex", gap: "8px", flexWrap: "wrap" }}>
            <button
              className="m3-btn"
              onClick={() =>
                onDispatchCommand({ command: "enable_everyone_for_ten_minutes" })
              }
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: palette.primaryContainer,
                color: palette.onPrimaryContainer,
                cursor: "pointer",
                fontWeight: 600,
                fontSize: "12px",
              }}
            >
              Everyone (10m)
            </button>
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
              }}
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: hotspotActive
                  ? palette.success
                  : palette.surfaceHigh,
                color: hotspotActive ? "#00210B" : palette.onSurface,
                cursor: "pointer",
                fontWeight: 600,
                fontSize: "12px",
              }}
            >
              {hotspotActive ? "Hotspot Active (192.168.49.1)" : "Start Hotspot"}
            </button>
            <button
              className="m3-btn"
              onClick={cycleTheme}
              style={{
                padding: "8px 14px",
                borderRadius: "999px",
                border: "none",
                background: palette.surfaceHigh,
                color: palette.onSurface,
                cursor: "pointer",
                fontWeight: 600,
                fontSize: "12px",
              }}
            >
              {isDark ? "Light Mode" : "Dark Mode"}
            </button>
          </div>
        </div>

        {activeTab === "nearby" && (
          <>
            {/* Universal Drop Zone + Quick Action Bar */}
            <div
              className="m3-card"
              style={{
                border: `2px dashed ${
                  isDraggingOver ? palette.primary : palette.outline
                }`,
                borderRadius: "22px",
                padding: "28px 24px",
                textAlign: "center",
                background: isDraggingOver
                  ? palette.primaryContainer
                  : palette.surfaceContainer,
                color: isDraggingOver
                  ? palette.onPrimaryContainer
                  : palette.onSurface,
              }}
            >
              <div style={{ fontSize: "18px", fontWeight: 700 }}>
                Drop Files, Folders, Photos, or Paste Clipboard Here
              </div>
              <div
                style={{
                  fontSize: "13px",
                  opacity: 0.78,
                  marginTop: "6px",
                  marginBottom: "18px",
                }}
              >
                {selectedDeviceIds.length > 0
                  ? `Ready to broadcast to ${selectedDeviceIds.length} selected device(s) simultaneously`
                  : "Select one or multiple nearby devices below to send files, folders, or links"}
              </div>
              <div
                style={{
                  display: "flex",
                  justifyContent: "center",
                  gap: "10px",
                  flexWrap: "wrap",
                }}
              >
                <button
                  className="m3-btn"
                  style={{
                    padding: "10px 18px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.primary,
                    color: palette.onPrimary,
                    fontWeight: 700,
                    cursor: "pointer",
                  }}
                >
                  Send Files
                </button>
                <button
                  className="m3-btn"
                  style={{
                    padding: "10px 18px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceHigh,
                    color: palette.onSurface,
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  Send Folder
                </button>
                <button
                  className="m3-btn"
                  onClick={() => setShowTextModal(true)}
                  style={{
                    padding: "10px 18px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceHigh,
                    color: palette.onSurface,
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  Send Text / Link
                </button>
                <button
                  className="m3-btn"
                  onClick={() =>
                    setActiveSas({
                      digits: "4829",
                      emojis: ["🐬", "🌻", "🚀", "🎸"],
                    })
                  }
                  style={{
                    padding: "10px 18px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceHigh,
                    color: palette.onSurface,
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  Verify SAS Prompt
                </button>
              </div>
            </div>

            {/* Nearby Devices Header & Select-All Controls */}
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
              }}
            >
              <h2 style={{ fontSize: "18px", fontWeight: 700 }}>
                Nearby Devices ({nearbyDevices.length})
              </h2>
              <div style={{ display: "flex", gap: "8px" }}>
                <button
                  className="m3-btn"
                  onClick={() =>
                    setSelectedDeviceIds(
                      selectedDeviceIds.length === nearbyDevices.length
                        ? []
                        : nearbyDevices.map((d) => d.profile.device_id)
                    )
                  }
                  style={{
                    padding: "6px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.surfaceContainer,
                    color: palette.primary,
                    cursor: "pointer",
                    fontWeight: 600,
                    fontSize: "12px",
                  }}
                >
                  {selectedDeviceIds.length === nearbyDevices.length &&
                  nearbyDevices.length > 0
                    ? "Clear Selection"
                    : "Select All for Multi-Send"}
                </button>
              </div>
            </div>

            {/* Nearby Devices Grid */}
            <div
              style={{
                display: "grid",
                gridTemplateColumns: "repeat(auto-fill, minmax(230px, 1fr))",
                gap: "16px",
              }}
            >
              {nearbyDevices.map((dev) => {
                const isSelected = selectedDeviceIds.includes(
                  dev.profile.device_id
                );
                return (
                  <div
                    key={dev.profile.device_id}
                    className="m3-card"
                    onClick={() => toggleSelectDevice(dev.profile.device_id)}
                    style={{
                      background: isSelected
                        ? palette.primaryContainer
                        : palette.surfaceContainer,
                      color: isSelected
                        ? palette.onPrimaryContainer
                        : palette.onSurface,
                      borderRadius: "18px",
                      padding: "18px",
                      cursor: "pointer",
                      border: isSelected
                        ? `2px solid ${palette.primary}`
                        : `2px solid transparent`,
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
                      <span style={{ fontSize: "12px", fontWeight: 700 }}>
                        {dev.is_favorite ? "★ Pinned" : ""}
                      </span>
                    </div>
                    <div style={{ fontWeight: 700, fontSize: "16px" }}>
                      {dev.profile.display_name}
                    </div>
                    <div style={{ fontSize: "12px", opacity: 0.85 }}>
                      {dev.connection_quality_label} • {dev.trust_level}
                    </div>
                    <div
                      style={{
                        fontFamily: "monospace",
                        fontSize: "11px",
                        opacity: 0.65,
                      }}
                    >
                      ID: {dev.profile.device_id}
                    </div>
                  </div>
                );
              })}
            </div>

            {/* Manual Pairing Code / Direct IP Bar */}
            <div
              className="m3-card"
              style={{
                display: "flex",
                gap: "10px",
                alignItems: "center",
                background: palette.surfaceContainer,
                padding: "16px 20px",
                borderRadius: "18px",
              }}
            >
              <input
                value={manualCode}
                onChange={(e) => setManualCode(e.target.value)}
                placeholder="Enter 6-character pairing code (e.g. NX991A) or IP:Port"
                style={{
                  flex: 1,
                  padding: "11px 14px",
                  borderRadius: "12px",
                  border: `1px solid ${palette.outline}`,
                  background: palette.surface,
                  color: palette.onSurface,
                }}
              />
              <button
                className="m3-btn"
                onClick={() => {
                  if (manualCode.trim()) {
                    onDispatchCommand({
                      command: "connect_by_manual_code",
                      code: manualCode.trim(),
                    });
                    setManualCode("");
                  }
                }}
                style={{
                  padding: "11px 22px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.primary,
                  color: palette.onPrimary,
                  fontWeight: 700,
                  cursor: "pointer",
                }}
              >
                Connect
              </button>
            </div>
          </>
        )}

        {activeTab === "rooms" && (
          <div style={{ display: "flex", flexDirection: "column", gap: "18px" }}>
            <div
              className="m3-card"
              style={{
                background: palette.surfaceContainer,
                padding: "24px",
                borderRadius: "20px",
                display: "flex",
                flexDirection: "column",
                gap: "14px",
              }}
            >
              <h2 style={{ fontSize: "20px", fontWeight: 700 }}>
                Group Sharing Rooms
              </h2>
              <p style={{ fontSize: "13px", opacity: 0.8 }}>
                Create or join a temporary room code so everyone in a meeting or
                classroom can drop files for the whole group.
              </p>
              <div style={{ display: "flex", gap: "10px" }}>
                <input
                  value={roomCodeInput}
                  onChange={(e) => setRoomCodeInput(e.target.value.toUpperCase())}
                  placeholder="Room code (e.g. TEAM-42)"
                  style={{
                    flex: 1,
                    padding: "11px 14px",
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
                    if (roomCodeInput.trim()) {
                      setActiveRoomCode(roomCodeInput.trim());
                      onDispatchCommand({
                        command: "create_or_join_room",
                        room_code: roomCodeInput.trim(),
                      });
                    }
                  }}
                  style={{
                    padding: "11px 20px",
                    borderRadius: "999px",
                    border: "none",
                    background: palette.primary,
                    color: palette.onPrimary,
                    fontWeight: 700,
                    cursor: "pointer",
                  }}
                >
                  Create / Join Room
                </button>
                {activeRoomCode && (
                  <button
                    className="m3-btn"
                    onClick={() => {
                      setActiveRoomCode(null);
                      onDispatchCommand({ command: "leave_room" });
                    }}
                    style={{
                      padding: "11px 18px",
                      borderRadius: "999px",
                      border: "none",
                      background: palette.surfaceHigh,
                      color: palette.onSurface,
                      fontWeight: 600,
                      cursor: "pointer",
                    }}
                  >
                    Leave
                  </button>
                )}
              </div>
            </div>

            {activeRoomCode && (
              <div
                className="m3-card"
                style={{
                  background: palette.surfaceContainer,
                  padding: "24px",
                  borderRadius: "20px",
                  display: "flex",
                  flexDirection: "column",
                  gap: "16px",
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
                    <div style={{ fontSize: "17px", fontWeight: 700 }}>
                      Active Room: {activeRoomCode}
                    </div>
                    <div style={{ fontSize: "12px", opacity: 0.75 }}>
                      Members connected: {nearbyDevices.length + 1} devices
                    </div>
                  </div>
                  <button
                    className="m3-btn"
                    onClick={() => {
                      const title = `Shared_Bundle_${roomItems.length + 1}.zip`;
                      setRoomItems((prev) => [
                        {
                          id: `r-${Date.now()}`,
                          title,
                          sender: deviceName,
                          size: "12.4 MB",
                          time: "Just now",
                        },
                        ...prev,
                      ]);
                      onDispatchCommand({
                        command: "drop_room_item",
                        title,
                        size_bytes: 12_400_000,
                      });
                    }}
                    style={{
                      padding: "10px 18px",
                      borderRadius: "999px",
                      border: "none",
                      background: palette.primary,
                      color: palette.onPrimary,
                      fontWeight: 700,
                      cursor: "pointer",
                    }}
                  >
                    + Drop File to Room
                  </button>
                </div>

                {roomItems.map((item) => (
                  <div
                    key={item.id}
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                      padding: "14px 16px",
                      borderRadius: "14px",
                      background: palette.surface,
                    }}
                  >
                    <div>
                      <div style={{ fontWeight: 600 }}>{item.title}</div>
                      <div style={{ fontSize: "12px", opacity: 0.75 }}>
                        Shared by {item.sender} • {item.size} • {item.time}
                      </div>
                    </div>
                    <span
                      style={{
                        fontSize: "12px",
                        fontWeight: 600,
                        color: palette.primary,
                      }}
                    >
                      BLAKE3 Verified
                    </span>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}

        {activeTab === "browser" && (
          <div
            className="m3-card"
            style={{
              background: palette.surfaceContainer,
              padding: "24px",
              borderRadius: "20px",
              display: "flex",
              flexDirection: "column",
              gap: "16px",
            }}
          >
            <h2 style={{ fontSize: "20px", fontWeight: 700 }}>
              Browser Share Control Center
            </h2>
            <p style={{ fontSize: "14px", opacity: 0.82 }}>
              Any iPhone, iPad, Mac, or guest PC on the same Wi-Fi or Hotspot can
              send and receive files at{" "}
              <strong style={{ fontFamily: "monospace", color: palette.primary }}>
                {browserShare.url}
              </strong>{" "}
              with zero app installation.
            </p>
            <div style={{ display: "flex", gap: "10px", alignItems: "center" }}>
              <input
                value={pinDraft}
                onChange={(e) => setPinDraft(e.target.value)}
                placeholder="Optional 4–8 digit session PIN"
                style={{
                  padding: "10px 14px",
                  borderRadius: "12px",
                  border: `1px solid ${palette.outline}`,
                  background: palette.surface,
                  color: palette.onSurface,
                }}
              />
              <button
                className="m3-btn"
                onClick={() =>
                  onDispatchCommand({
                    command: "set_browser_share_pin",
                    pin: pinDraft.trim() ? pinDraft.trim() : null,
                  })
                }
                style={{
                  padding: "10px 18px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.primary,
                  color: palette.onPrimary,
                  fontWeight: 700,
                  cursor: "pointer",
                }}
              >
                Save PIN
              </button>
            </div>
          </div>
        )}

        {activeTab === "transfers" && (
          <div style={{ display: "flex", flexDirection: "column", gap: "16px" }}>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                flexWrap: "wrap",
                gap: "10px",
              }}
            >
              <h2 style={{ fontSize: "20px", fontWeight: 700 }}>
                Transfers & Verified History
              </h2>
              <button
                className="m3-btn"
                onClick={() => onDispatchCommand({ command: "clear_history" })}
                style={{
                  padding: "8px 16px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.surfaceContainer,
                  color: palette.onSurface,
                  cursor: "pointer",
                  fontWeight: 600,
                }}
              >
                Clear History
              </button>
            </div>

            {/* Search & Category Filter Chips */}
            <div
              style={{
                display: "flex",
                gap: "10px",
                alignItems: "center",
                flexWrap: "wrap",
              }}
            >
              <input
                value={historySearch}
                onChange={(e) => setHistorySearch(e.target.value)}
                placeholder="Search files, links, or device names..."
                style={{
                  flex: 1,
                  minWidth: "200px",
                  padding: "10px 14px",
                  borderRadius: "12px",
                  border: `1px solid ${palette.outline}`,
                  background: palette.surfaceContainer,
                  color: palette.onSurface,
                }}
              />
              {(
                [
                  ["all", "All"],
                  ["files", "Files & Archives"],
                  ["media", "Photos & Videos"],
                  ["text", "Text & Links"],
                ] as [HistoryFilterKind, string][]
              ).map(([kind, label]) => (
                <button
                  key={kind}
                  className="m3-btn"
                  onClick={() => setHistoryFilter(kind)}
                  style={{
                    padding: "8px 14px",
                    borderRadius: "999px",
                    border: "none",
                    cursor: "pointer",
                    fontWeight: 600,
                    fontSize: "12px",
                    background:
                      historyFilter === kind
                        ? palette.primaryContainer
                        : palette.surfaceContainer,
                    color:
                      historyFilter === kind
                        ? palette.onPrimaryContainer
                        : palette.onSurface,
                  }}
                >
                  {label}
                </button>
              ))}
            </div>

            {/* Active Resumable Transfer Card */}
            <div
              className="m3-card"
              style={{
                background: palette.surfaceContainer,
                padding: "18px 20px",
                borderRadius: "18px",
                display: "flex",
                flexDirection: "column",
                gap: "10px",
              }}
            >
              <div style={{ display: "flex", justifyContent: "space-between" }}>
                <span style={{ fontWeight: 700 }}>
                  Project_Assets_4K.zip → Pixel 9 Pro
                </span>
                <span
                  style={{
                    fontFamily: "monospace",
                    color: palette.primary,
                    fontWeight: 700,
                  }}
                >
                  118.4 MB/s • Local Wi-Fi
                </span>
              </div>
              <div
                style={{
                  height: "8px",
                  borderRadius: "999px",
                  background: palette.surfaceHigh,
                  overflow: "hidden",
                }}
              >
                <div
                  style={{
                    width: "100%",
                    height: "100%",
                    background: palette.primary,
                  }}
                />
              </div>
              <div style={{ fontSize: "12px", opacity: 0.8 }}>
                Completed • 100% BLAKE3 chunk & full-file verified • Resumable
                journal clean
              </div>
            </div>

            {/* Filtered History Items */}
            {historyEntries.map((entry) => (
              <div
                key={entry.id}
                className="m3-card"
                style={{
                  background: palette.surfaceContainer,
                  padding: "16px 20px",
                  borderRadius: "16px",
                  display: "flex",
                  justifyContent: "space-between",
                  alignItems: "center",
                }}
              >
                <div>
                  <div style={{ fontWeight: 600 }}>{entry.name}</div>
                  <div style={{ fontSize: "12px", opacity: 0.75 }}>
                    {entry.direction} • {entry.peer} • {entry.size}
                  </div>
                </div>
                <span
                  style={{
                    fontSize: "12px",
                    fontWeight: 600,
                    padding: "4px 12px",
                    borderRadius: "999px",
                    background: palette.surface,
                    color: palette.primary,
                  }}
                >
                  {entry.verified}
                </span>
              </div>
            ))}
          </div>
        )}

        {activeTab === "settings" && (
          <div
            className="m3-card"
            style={{
              background: palette.surfaceContainer,
              padding: "24px",
              borderRadius: "20px",
              display: "flex",
              flexDirection: "column",
              gap: "16px",
            }}
          >
            <h2 style={{ fontSize: "20px", fontWeight: 700 }}>
              Settings & Privacy
            </h2>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                padding: "12px 0",
                borderBottom: `1px solid ${palette.surfaceHigh}`,
              }}
            >
              <div>
                <div style={{ fontWeight: 600 }}>Theme Mode</div>
                <div style={{ fontSize: "12px", opacity: 0.75 }}>
                  Material 3 Dark, Light, or System adaptive palette
                </div>
              </div>
              <div style={{ display: "flex", gap: "6px" }}>
                {(["Dark", "Light", "System"] as ThemePreference[]).map((mode) => (
                  <button
                    key={mode}
                    className="m3-btn"
                    onClick={() => {
                      setThemePref(mode);
                      onDispatchCommand({
                        command: "set_theme_preference",
                        theme: mode,
                      });
                    }}
                    style={{
                      padding: "6px 14px",
                      borderRadius: "999px",
                      border: "none",
                      cursor: "pointer",
                      fontWeight: 600,
                      fontSize: "12px",
                      background:
                        themePref === mode
                          ? palette.primary
                          : palette.surfaceHigh,
                      color:
                        themePref === mode
                          ? palette.onPrimary
                          : palette.onSurface,
                    }}
                  >
                    {mode}
                  </button>
                ))}
              </div>
            </div>
            <div style={{ fontSize: "14px" }}>
              <strong>Device Name:</strong> {deviceName}
            </div>
            <div style={{ fontSize: "14px" }}>
              <strong>Download Folder:</strong> Downloads/NexSend (Media
              auto-routing & per-sender subfolder rules supported)
            </div>
            <div style={{ fontSize: "14px" }}>
              <strong>Transports Enabled:</strong> Local Wi-Fi / LAN, Wi-Fi
              Direct, Guided Hotspot, Bluetooth LE Beacon, Opt-in E2EE Relay
            </div>
          </div>
        )}

        {activeTab === "diagnostics" && (
          <div
            className="m3-card"
            style={{
              background: palette.surfaceContainer,
              padding: "24px",
              borderRadius: "20px",
              display: "flex",
              flexDirection: "column",
              gap: "12px",
            }}
          >
            <h2 style={{ fontSize: "20px", fontWeight: 700 }}>
              Why Can't I See the Other Device?
            </h2>
            <div style={{ fontSize: "13px", color: palette.success }}>
              ✓ UDP Multicast & Broadcast (Port 53318): Healthy
            </div>
            <div style={{ fontSize: "13px", color: palette.success }}>
              ✓ Encrypted Transfer Listener (Port 53319): Healthy
            </div>
            <div style={{ fontSize: "13px", color: palette.success }}>
              ✓ VPN / Docker / Hyper-V Virtual Adapter Bypass: Active
            </div>
            <div style={{ fontSize: "13px", color: palette.success }}>
              ✓ Windows / Linux Private Network Firewall Rule: Verified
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
          gap: "16px",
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
          <h3 style={{ fontSize: "16px", fontWeight: 700 }}>Browser Share</h3>
          <span
            style={{
              fontSize: "11px",
              fontWeight: 700,
              padding: "4px 10px",
              borderRadius: "999px",
              background:
                browserShare.status === "Running"
                  ? palette.primaryContainer
                  : palette.surfaceHigh,
              color:
                browserShare.status === "Running"
                  ? palette.onPrimaryContainer
                  : palette.onSurface,
            }}
          >
            {browserShare.status}
          </span>
        </div>

        <p style={{ fontSize: "12px", opacity: 0.8 }}>
          Scan with any phone camera to send or download files in Safari/Chrome
          without installing an app.
        </p>

        <div
          style={{ alignSelf: "center" }}
          dangerouslySetInnerHTML={{ __html: qrSvgMarkup }}
        />

        <div
          style={{
            background: palette.surface,
            padding: "12px",
            borderRadius: "12px",
            fontFamily: "monospace",
            fontSize: "12px",
            wordBreak: "break-all",
          }}
        >
          {browserShare.url}
        </div>

        <div style={{ display: "flex", gap: "8px" }}>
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
              flex: 1,
              padding: "10px",
              borderRadius: "999px",
              border: "none",
              background: palette.primary,
              color: palette.onPrimary,
              fontWeight: 700,
              cursor: "pointer",
            }}
          >
            {browserShare.status === "Running" ? "Pause Server" : "Resume Server"}
          </button>
        </div>
      </aside>

      {/* Send Instant Text / Link / Clipboard Modal */}
      {showTextModal && (
        <div
          style={{
            position: "fixed",
            inset: 0,
            background: "rgba(0,0,0,0.65)",
            display: "grid",
            placeItems: "center",
            zIndex: 40,
          }}
        >
          <div
            className="m3-card"
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "460px",
              width: "100%",
              display: "flex",
              flexDirection: "column",
              gap: "14px",
            }}
          >
            <h3 style={{ fontSize: "18px", fontWeight: 700 }}>
              Send Instant Text, URL, or Clipboard
            </h3>
            <textarea
              rows={4}
              value={textSnippet}
              onChange={(e) => setTextSnippet(e.target.value)}
              placeholder="Paste a URL, command, or note..."
              style={{
                width: "100%",
                padding: "12px",
                borderRadius: "12px",
                border: `1px solid ${palette.outline}`,
                background: palette.surface,
                color: palette.onSurface,
                fontFamily: "inherit",
              }}
            />
            <div
              style={{
                display: "flex",
                justifyContent: "flex-end",
                gap: "10px",
              }}
            >
              <button
                className="m3-btn"
                onClick={() => setShowTextModal(false)}
                style={{
                  padding: "10px 18px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.surfaceHigh,
                  color: palette.onSurface,
                  cursor: "pointer",
                  fontWeight: 600,
                }}
              >
                Cancel
              </button>
              <button
                className="m3-btn"
                onClick={() => {
                  if (textSnippet.trim()) {
                    const targets =
                      selectedDeviceIds.length > 0
                        ? selectedDeviceIds
                        : nearbyDevices.map((d) => d.profile.device_id);
                    onDispatchCommand({
                      command: "send_text_snippet",
                      target_device_ids: targets,
                      text_content: textSnippet.trim(),
                    });
                    setTextSnippet("");
                    setShowTextModal(false);
                  }
                }}
                style={{
                  padding: "10px 20px",
                  borderRadius: "999px",
                  border: "none",
                  background: palette.primary,
                  color: palette.onPrimary,
                  cursor: "pointer",
                  fontWeight: 700,
                }}
              >
                Send Now
              </button>
            </div>
          </div>
        </div>
      )}

      {/* SAS Security Verification Modal */}
      {activeSas && (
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
            className="m3-card"
            style={{
              background: palette.surfaceContainer,
              color: palette.onSurface,
              padding: "28px",
              borderRadius: "24px",
              maxWidth: "420px",
              textAlign: "center",
            }}
          >
            <h3 style={{ fontSize: "18px", marginBottom: "8px", fontWeight: 700 }}>
              Confirm Security Code (SAS)
            </h3>
            <p style={{ fontSize: "13px", opacity: 0.8, marginBottom: "16px" }}>
              Verify that these 4 digits and 4 emojis match on both devices:
            </p>
            <div
              style={{
                fontSize: "28px",
                fontWeight: 800,
                fontFamily: "monospace",
                letterSpacing: "4px",
                marginBottom: "8px",
                color: palette.primary,
              }}
            >
              {activeSas.digits}
            </div>
            <div style={{ fontSize: "30px", marginBottom: "20px" }}>
              {activeSas.emojis.join("  ")}
            </div>
            <button
              className="m3-btn"
              onClick={() => setActiveSas(null)}
              style={{
                padding: "10px 24px",
                borderRadius: "999px",
                border: "none",
                background: palette.primary,
                color: palette.onPrimary,
                fontWeight: 700,
                cursor: "pointer",
              }}
            >
              Matches & Trust Device
            </button>
          </div>
        </div>
      )}
    </div>
  );
};
