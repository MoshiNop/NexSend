import React, { useState } from "react";
import ReactDOM from "react-dom/client";
import { NexSendDesktopApp } from "./App";
import {
  BrowserShareSnapshot,
  CoreCommand,
  DiscoveredDevice,
  VisibilityMode,
} from "./bridge";

const INITIAL_PEERS: DiscoveredDevice[] = [
  {
    profile: {
      device_id: "90F1-571B-A433",
      display_name: "Pixel 9 Pro",
      avatar_icon: "phone_teal",
      form_factor: "Phone",
      platform: "Android",
      public_key_hex: "a1b2c3d4",
    },
    trust_level: "MyDevice",
    is_favorite: true,
    endpoints: [{ kind: "Lan", address: "192.168.1.48:53319", rtt_ms: 2 }],
    best_transport: "Lan",
    connection_quality_label: "Same Wi-Fi • Instant",
    last_seen_unix_ms: Date.now(),
  },
  {
    profile: {
      device_id: "44C8-882A-19EF",
      display_name: "ThinkPad X1 Carbon",
      avatar_icon: "laptop_cyan",
      form_factor: "Laptop",
      platform: "Linux",
      public_key_hex: "e5f60718",
    },
    trust_level: "Trusted",
    is_favorite: false,
    endpoints: [{ kind: "Lan", address: "192.168.1.62:53319", rtt_ms: 3 }],
    best_transport: "Lan",
    connection_quality_label: "Same Wi-Fi • Fast",
    last_seen_unix_ms: Date.now(),
  },
  {
    profile: {
      device_id: "7B12-09DA-CC41",
      display_name: "Galaxy Tab S9 Ultra",
      avatar_icon: "tablet_teal",
      form_factor: "Tablet",
      platform: "Android",
      public_key_hex: "99887766",
    },
    trust_level: "Unknown",
    is_favorite: false,
    endpoints: [{ kind: "WifiDirect", address: "192.168.49.12:53319", rtt_ms: 5 }],
    best_transport: "WifiDirect",
    connection_quality_label: "Direct Wi-Fi • High Speed",
    last_seen_unix_ms: Date.now(),
  },
];

const DEMO_QR_SVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 180 180" width="168" height="168">
  <rect width="180" height="180" rx="16" fill="#FFFFFF"/>
  <rect x="16" y="16" width="44" height="44" rx="8" fill="#006874"/>
  <rect x="24" y="24" width="28" height="28" rx="4" fill="#FFFFFF"/>
  <rect x="30" y="30" width="16" height="16" rx="2" fill="#006874"/>
  <rect x="120" y="16" width="44" height="44" rx="8" fill="#006874"/>
  <rect x="128" y="24" width="28" height="28" rx="4" fill="#FFFFFF"/>
  <rect x="134" y="30" width="16" height="16" rx="2" fill="#006874"/>
  <rect x="16" y="120" width="44" height="44" rx="8" fill="#006874"/>
  <rect x="24" y="128" width="28" height="28" rx="4" fill="#FFFFFF"/>
  <rect x="30" y="134" width="16" height="16" rx="2" fill="#006874"/>
  <rect x="72" y="72" width="36" height="36" rx="8" fill="#006874"/>
  <text x="90" y="95" text-anchor="middle" fill="#FFFFFF" font-family="sans-serif" font-weight="bold" font-size="14">NX</text>
</svg>`;

const DesktopContainer: React.FC = () => {
  const [visibility, setVisibility] = useState<VisibilityMode>("Everyone");
  const [timerSecs, setTimerSecs] = useState<number | null>(null);
  const [peers, setPeers] = useState<DiscoveredDevice[]>(INITIAL_PEERS);
  const [browserShare, setBrowserShare] = useState<BrowserShareSnapshot>({
    status: "Running",
    local_ip: "192.168.1.40",
    port: 53320,
    url: "http://192.168.1.40:53320",
    qr_payload: "http://192.168.1.40:53320/?code=482-910",
    short_access_code: "482-910",
    pin_code: null,
    require_upload_approval: true,
  });

  const handleDispatch = (cmd: CoreCommand) => {
    switch (cmd.command) {
      case "set_visibility_mode":
        setVisibility(cmd.mode);
        setTimerSecs(null);
        break;
      case "enable_everyone_for_ten_minutes":
        setVisibility("Everyone");
        setTimerSecs(600);
        break;
      case "set_browser_share_status":
        setBrowserShare((prev) => ({ ...prev, status: cmd.status }));
        break;
      case "set_browser_share_pin":
        setBrowserShare((prev) => ({ ...prev, pin_code: cmd.pin }));
        break;
      case "connect_by_manual_code":
        setPeers((prev) => [
          {
            profile: {
              device_id: `MAN-${cmd.code.toUpperCase()}`,
              display_name: `Paired Device (${cmd.code.toUpperCase()})`,
              avatar_icon: "phone_teal",
              form_factor: "Phone",
              platform: "Android",
              public_key_hex: "11223344",
            },
            trust_level: "Trusted",
            is_favorite: false,
            endpoints: [{ kind: "Lan", address: "192.168.1.99:53319", rtt_ms: 4 }],
            best_transport: "Lan",
            connection_quality_label: "Direct Code • Verified",
            last_seen_unix_ms: Date.now(),
          },
          ...prev,
        ]);
        break;
      default:
        break;
    }
  };

  return (
    <NexSendDesktopApp
      deviceName="Workstation PC"
      visibility={visibility}
      timerRemainingSecs={timerSecs}
      nearbyDevices={peers}
      browserShare={browserShare}
      qrSvgMarkup={DEMO_QR_SVG}
      onDispatchCommand={handleDispatch}
    />
  );
};

ReactDOM.createRoot(document.getElementById("root") as HTMLElement).render(
  <React.StrictMode>
    <DesktopContainer />
  </React.StrictMode>
);
