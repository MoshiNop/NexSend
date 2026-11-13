import React, { useState } from "react";
import {
  BrowserShareSnapshot,
  CoreCommand,
  DiscoveredDevice,
  SasVerification,
  VisibilityMode,
} from "./bridge";

type NavTab = "nearby" | "browser" | "transfers" | "settings" | "diagnostics";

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
  const [selectedDeviceIds, setSelectedDeviceIds] = useState<string[]>([]);
  const [manualCode, setManualCode] = useState("");
  const [pinDraft, setPinDraft] = useState(browserShare.pin_code ?? "");
  const [activeSas, setActiveSas] = useState<SasVerification | null>(null);

  const toggleSelectDevice = (id: string) => {
    setSelectedDeviceIds((prev) =>
      prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]
    );
  };

  return (
    <div
      style={{
        display: "grid",
        gridTemplateColumns: "240px 1fr 340px",
        minHeight: "100vh",
        background: "var(--surface, #0E1415)",
        color: "var(--on-surface, #DEE3E5)",
        fontFamily: "'Inter', 'Roboto', system-ui, sans-serif",
      }}
    >
      <aside
        style={{
          background: "var(--surface-container, #1A2122)",
          padding: "24px 16px",
          display: "flex",
          flexDirection: "column",
          justifyContent: "space-between",
        }}
      >
        <div style={{ display: "flex", flexDirection: "column", gap: "8px" }}>
          <div style={{ padding: "8px 12px", marginBottom: "16px" }}>
            <div style={{ fontSize: "20px", fontWeight: 700, color: "#4FD8EB" }}>
              NexSend
            </div>
            <div style={{ fontSize: "12px", opacity: 0.75 }}>{deviceName}</div>
          </div>

          {(
            [
              ["nearby", "Nearby Devices"],
              ["browser", "Browser Share"],
              ["transfers", "Transfers & History"],
              ["settings", "Settings"],
              ["diagnostics", "Diagnostics"],
            ] as [NavTab, string][]
          ).map(([key, label]) => (
            <button
              key={key}
              onClick={() => setActiveTab(key)}
              style={{
                textAlign: "left",
                padding: "12px 16px",
                borderRadius: "999px",
                border: "none",
                cursor: "pointer",
                fontWeight: 600,
                background: activeTab === key ? "#004F58" : "transparent",
                color: activeTab === key ? "#97F0FF" : "inherit",
              }}
            >
              {label}
            </button>
          ))}
        </div>
      </aside>

      <main style={{ padding: "28px", display: "flex", flexDirection: "column", gap: "24px" }}>
        {activeTab === "nearby" && (
          <>
            <div
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                background: "#1A2122",
                padding: "14px 20px",
                borderRadius: "16px",
              }}
            >
              <div>
                <span style={{ fontWeight: 600 }}>Visibility: {visibility}</span>
                {timerRemainingSecs !== null && (
                  <span style={{ marginLeft: "10px", fontFamily: "monospace", color: "#4FD8EB" }}>
                    ({Math.floor(timerRemainingSecs / 60)}m {timerRemainingSecs % 60}s left)
                  </span>
                )}
              </div>
              <div style={{ display: "flex", gap: "8px" }}>
                <button
                  onClick={() =>
                    onDispatchCommand({ command: "enable_everyone_for_ten_minutes" })
                  }
                  style={{
                    padding: "8px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: "#006874",
                    color: "#FFFFFF",
                    cursor: "pointer",
                    fontWeight: 600,
                  }}
                >
                  Visible to Everyone (10m)
                </button>
                <button
                  onClick={() =>
                    onDispatchCommand({
                      command: "set_visibility_mode",
                      mode: "ContactsOnly",
                    })
                  }
                  style={{
                    padding: "8px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: "#252B2C",
                    color: "inherit",
                    cursor: "pointer",
                  }}
                >
                  Contacts Only
                </button>
                <button
                  onClick={() =>
                    onDispatchCommand({ command: "set_visibility_mode", mode: "Hidden" })
                  }
                  style={{
                    padding: "8px 14px",
                    borderRadius: "999px",
                    border: "none",
                    background: "#252B2C",
                    color: "inherit",
                    cursor: "pointer",
                  }}
                >
                  Hidden
                </button>
              </div>
            </div>

            <div
              style={{
                border: "2px dashed #4FD8EB",
                borderRadius: "16px",
                padding: "32px",
                textAlign: "center",
                background: "rgba(0, 104, 116, 0.12)",
              }}
            >
              <div style={{ fontSize: "17px", fontWeight: 600 }}>
                Drop files or folders here, or click to select
              </div>
              <div style={{ fontSize: "13px", opacity: 0.75, marginTop: "6px" }}>
                Multi-gigabyte files, nested folders, photos, videos & clipboard text
              </div>
            </div>

            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <h2 style={{ fontSize: "18px", fontWeight: 700 }}>Nearby Devices</h2>
              <div style={{ display: "flex", gap: "8px" }}>
                <input
                  value={manualCode}
                  onChange={(e) => setManualCode(e.target.value)}
                  placeholder="Enter 6-digit code or IP"
                  style={{
                    padding: "8px 12px",
                    borderRadius: "10px",
                    border: "1px solid #4A6267",
                    background: "#0E1415",
                    color: "inherit",
                  }}
                />
                <button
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
                    padding: "8px 14px",
                    borderRadius: "10px",
                    border: "none",
                    background: "#4FD8EB",
                    color: "#00363D",
                    fontWeight: 600,
                    cursor: "pointer",
                  }}
                >
                  Connect
                </button>
              </div>
            </div>

            <div
              style={{
                display: "grid",
                gridTemplateColumns: "repeat(auto-fill, minmax(240px, 1fr))",
                gap: "16px",
              }}
            >
              {nearbyDevices.map((dev) => {
                const selected = selectedDeviceIds.includes(dev.profile.device_id);
                return (
                  <div
                    key={dev.profile.device_id}
                    onClick={() => toggleSelectDevice(dev.profile.device_id)}
                    style={{
                      padding: "18px",
                      borderRadius: "16px",
                      background: selected ? "#004F58" : "#1A2122",
                      border: selected ? "2px solid #4FD8EB" : "2px solid transparent",
                      cursor: "pointer",
                    }}
                  >
                    <div style={{ display: "flex", justifyContent: "space-between" }}>
                      <span style={{ fontWeight: 700, fontSize: "16px" }}>
                        {dev.profile.display_name}
                      </span>
                      <span style={{ fontSize: "12px", opacity: 0.8 }}>
                        {dev.profile.platform} • {dev.profile.form_factor}
                      </span>
                    </div>
                    <div style={{ fontSize: "13px", color: "#6DD58C", marginTop: "8px" }}>
                      {dev.connection_quality_label}
                    </div>
                  </div>
                );
              })}
            </div>
          </>
        )}

        {activeTab === "browser" && (
          <div
            style={{
              background: "#1A2122",
              padding: "24px",
              borderRadius: "16px",
              display: "flex",
              flexDirection: "column",
              gap: "16px",
            }}
          >
            <h2 style={{ fontSize: "18px", fontWeight: 700 }}>
              Browser Share Configuration
            </h2>
            <p style={{ fontSize: "14px", opacity: 0.85 }}>
              Any device on the same network can open <code>{browserShare.url}</code> to send or download files without installing NexSend.
            </p>
            <div style={{ display: "flex", gap: "10px", alignItems: "center" }}>
              <input
                type="password"
                value={pinDraft}
                onChange={(e) => setPinDraft(e.target.value)}
                placeholder="Optional 4+ digit PIN"
                style={{
                  padding: "10px 14px",
                  borderRadius: "10px",
                  border: "1px solid #4A6267",
                  background: "#0E1415",
                  color: "inherit",
                }}
              />
              <button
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
                  background: "#4FD8EB",
                  color: "#00363D",
                  fontWeight: 600,
                  cursor: "pointer",
                }}
              >
                Save PIN
              </button>
            </div>
          </div>
        )}

        {activeTab === "transfers" && (
          <div
            style={{
              background: "#1A2122",
              padding: "24px",
              borderRadius: "16px",
              display: "flex",
              flexDirection: "column",
              gap: "16px",
            }}
          >
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <h2 style={{ fontSize: "18px", fontWeight: 700 }}>Transfers & History</h2>
              <button
                onClick={() => onDispatchCommand({ command: "clear_history" })}
                style={{
                  padding: "8px 16px",
                  borderRadius: "999px",
                  border: "none",
                  background: "#252B2C",
                  color: "inherit",
                  cursor: "pointer",
                }}
              >
                Clear History
              </button>
            </div>
            <p style={{ fontSize: "14px", opacity: 0.75 }}>
              All completed and active transfers are verified chunk-by-chunk with BLAKE3.
            </p>
          </div>
        )}

        {activeTab === "settings" && (
          <div
            style={{
              background: "#1A2122",
              padding: "24px",
              borderRadius: "16px",
              display: "flex",
              flexDirection: "column",
              gap: "12px",
            }}
          >
            <h2 style={{ fontSize: "18px", fontWeight: 700 }}>Settings</h2>
            <div>Device Name: <strong>{deviceName}</strong></div>
            <div>Active Transports: LAN (QUIC/TCP), Wi-Fi Direct, Hotspot, Bluetooth LE</div>
            <div>Encryption: Mutual Ed25519 + Ephemeral X25519 + ChaCha20-Poly1305 AEAD</div>
          </div>
        )}

        {activeTab === "diagnostics" && (
          <div
            style={{
              background: "#1A2122",
              padding: "24px",
              borderRadius: "16px",
              display: "flex",
              flexDirection: "column",
              gap: "12px",
            }}
          >
            <h2 style={{ fontSize: "18px", fontWeight: 700 }}>Connection Diagnostics</h2>
            <p style={{ fontSize: "14px", opacity: 0.85 }}>
              Checks local LAN interfaces, VPN exclusions, multicast reachability, and OS firewall rules (ports 53318–53320).
            </p>
          </div>
        )}

        {activeSas && (
          <div
            style={{
              padding: "20px",
              borderRadius: "16px",
              background: "#004F58",
              display: "flex",
              justifyContent: "space-between",
              alignItems: "center",
            }}
          >
            <div>
              <div style={{ fontWeight: 700 }}>Verify First-Time Pairing Code</div>
              <div style={{ fontFamily: "monospace", fontSize: "22px", marginTop: "4px" }}>
                {activeSas.digits} &nbsp; {activeSas.emojis.join(" ")}
              </div>
            </div>
            <button
              onClick={() => setActiveSas(null)}
              style={{
                padding: "10px 18px",
                borderRadius: "999px",
                border: "none",
                background: "#4FD8EB",
                color: "#00363D",
                fontWeight: 700,
              }}
            >
              Confirm Match
            </button>
          </div>
        )}
      </main>

      <aside
        style={{
          background: "#1A2122",
          padding: "24px",
          display: "flex",
          flexDirection: "column",
          gap: "16px",
          borderLeft: "1px solid #252B2C",
        }}
      >
        <div style={{ fontWeight: 700, fontSize: "16px" }}>
          Browser Portal Active — Scan QR on Any Phone/PC
        </div>
        <div
          style={{
            display: "grid",
            placeItems: "center",
            padding: "12px",
            background: "#fff",
            borderRadius: "16px",
          }}
          dangerouslySetInnerHTML={{ __html: qrSvgMarkup }}
        />
        <div
          style={{
            fontFamily: "monospace",
            padding: "10px 12px",
            borderRadius: "10px",
            background: "#0E1415",
            fontSize: "13px",
            wordBreak: "break-all",
          }}
        >
          {browserShare.url}
        </div>
        <button
          onClick={() =>
            onDispatchCommand({
              command: "set_browser_share_status",
              status: browserShare.status === "Running" ? "Paused" : "Running",
            })
          }
          style={{
            padding: "10px 16px",
            borderRadius: "999px",
            border: "none",
            background: browserShare.status === "Running" ? "#7C5800" : "#006874",
            color: "#FFFFFF",
            fontWeight: 600,
            cursor: "pointer",
          }}
        >
          {browserShare.status === "Running" ? "Pause Portal" : "Resume Portal"}
        </button>
      </aside>
    </div>
  );
};
