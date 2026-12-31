import { test } from "node:test";
import assert from "node:assert/strict";
import React from "react";
import {
  renderToStaticMarkup,
} from "react-dom/server";
import jsQR from "jsqr";
import type {
  CoreStateSnapshot,
  DesktopFileEntry,
  DiscoveredDevice,
  HistoryEntry,
  IncomingTransferPrompt,
  TransferItemManifest,
  TrustRecord,
} from "../bridge";
import {
  BrowserVisitorApprovalModal,
  IncomingConsentModal,
  LocalSendPinModal,
  QrConnectModal,
  UtilityModals,
} from "../components/Modals";
import { NexSendDesktopApp } from "../App";
import { deviceKindOf, fileKindOf } from "../components/PaperArt";
import pkg from "../../package.json";
import { TransferDial } from "../components/ShowcaseArtwork";
import { differsOnlyInTransferProgress } from "../utils/snapshotStability";
import {
  BrowseScreen,
  CrossPlatformScreen,
  ScreenSharedProps,
  StartScreen,
  TransferScreen,
  UtilitiesScreen,
} from "../components/Screens";
import { FileDetails } from "../components/screens/Files";
import { savedPathOf } from "../components/screens/Transfers";
import { devicesToSendTo, sendToLabel } from "../components/screens/SendTo";
import {
  ReceiveChoices,
  currentVisibilityChoice,
  historyActions,
  visibilityCommand,
  visibilityOptions,
} from "../components/screens/shared";
import {
  SoftPalette,
  formatBytes,
  formatDateTime,
  formatEta,
  formatTransferSpeed,
  UI_ACCENTS,
  UI_SKINS,
  resolveDesktopTheme,
} from "../theme";
import {
  buildIncomingTransferResponseCommand,
  buildPairedDevicesList,
  bytesPerSecToMbpsInput,
  computeRadarPeerPositions,
  filterBrowseEntries,
  getTransferStatusVisual,
  mbpsInputToBytesPerSec,
  parseQrConnectPayload,
  selectActiveDesktopModal,
  sortBrowseEntries,
  toggleBrowsePathSelection,
  toggleSelectAllBrowsePaths,
} from "../utils/transferHelpers";

function makeMockPeer(idx: number): DiscoveredDevice {
  return {
    profile: {
      device_id: `peer-${idx}`,
      display_name: `Device ${idx} Workstation`,
      avatar_icon: "laptop",
      form_factor: "Laptop",
      platform: idx % 2 === 0 ? "Android" : "Windows",
      public_key_hex: "aa".repeat(32),
    },
    trust_level: "Trusted",
    is_favorite: idx === 1,
    endpoints: [{ kind: "Lan", address: `192.168.1.${20 + idx}:53319`, rtt_ms: 2 }],
    best_transport: "Lan",
    connection_quality_label: "Fast LAN",
    last_seen_unix_ms: 1_794_981_600_000,
  };
}

function makeMockSnapshot(overrides: Partial<CoreStateSnapshot> = {}): CoreStateSnapshot {
  return {
    revision: 1,
    local_profile: {
      device_id: "local-desk-01",
      display_name: "Studio PC",
      avatar_icon: "desktop",
      form_factor: "Desktop",
      platform: "Windows",
      public_key_hex: "11".repeat(32),
    },
    effective_visibility: "Everyone",
    visibility_timer_remaining_secs: 540,
    nearby_devices: [makeMockPeer(1), makeMockPeer(2)],
    active_transfers: [],
    browser_share: {
      status: "Stopped",
      local_ip: "192.168.1.10",
      port: 53320,
      url: "http://192.168.1.10:53320",
      qr_payload: "http://192.168.1.10:53320",
      short_access_code: "748291",
      pin_code: "492817",
      require_upload_approval: true,
      require_visitor_approval: true,
      shared_items: [],
    },
    trusted_devices: [],
    history: [],
    settings: {
      device_name: "Studio PC",
      avatar_icon: "desktop",
      visibility_mode: "Everyone",
      save_rules: {
        default_download_dir: "C:/Users/Alex/Downloads",
        route_images_to_pictures: false,
        route_videos_to_videos: false,
        route_documents_to_documents: false,
        route_audio_to_music: false,
        create_per_sender_subfolder: false,
      },
      ignore_virtual_vpn_interfaces: true,
      discovery_port: 53318,
      transfer_port: 53319,
      multicast_address: "224.0.0.167",
      quick_save_mode: "Off",
      conflict_resolution_policy: "Rename",
      send_mode: "SingleRecipient",
      encryption_enabled: true,
      speed_boost_enabled: true,
      auto_close_when_done: false,
      encrypt_files_before_send: true,
      secure_share_aes256: true,
      large_file_link_expiry: "24h",
      large_file_link_password_enabled: true,
      large_file_link_password: "492817",
      browser_share_port: 53320,
      max_upload_bytes_per_sec: 0,
      max_download_bytes_per_sec: 0,
      theme: "Dark",
    },
    active_hotspot: null,
    active_room: null,
    server_running: true,
    local_ips: ["192.168.1.10"],
    local_pairing_uri: "nexsend://pair?ip=192.168.1.10&port=53319&code=748291",
    staged_send_items: [],
    localized_bundle: {
      locale_code: "en",
      is_rtl: false,
      strings: { "nav.transfers": "Transfers & History" },
    },
    ...overrides,
  };
}

const stagedFile: TransferItemManifest = {
  file_id: "st-9",
  relative_path: "slides.pptx",
  size_bytes: 4096,
  mime_type: "application/octet-stream",
  content_kind: "File",
  total_chunks: 1,
  full_file_blake3_hex: "cc".repeat(32),
  thumbnail_base64: null,
  is_executable_warning: false,
};

function makeScreenProps(
  snapshotOverrides: Partial<CoreStateSnapshot> = {},
  propOverrides: Partial<ScreenSharedProps> = {},
): ScreenSharedProps {
  const snapshot = makeMockSnapshot(snapshotOverrides);
  const noopAsync = async () => {};
  return {
    theme: resolveDesktopTheme("Dark"),
    snapshot,
    qrSvg: "",
    pairingQrSvg: "",
    sections: {},
    retryableTransferIds: ["tx-fail-1"],
    searchQuery: "",
    setSearchQuery: () => {},
    selectedPeerId: "",
    setSelectedPeerId: () => {},
    onSendToDevices: noopAsync,
    downloads: [],
    selectedCategory: "All",
    setSelectedCategory: () => {},
    storageReport: {
      total_bytes: 500 * 1024 * 1024 * 1024,
      free_bytes: 200 * 1024 * 1024 * 1024,
      used_bytes: 300 * 1024 * 1024 * 1024,
      downloads_bytes: 4 * 1024 * 1024 * 1024,
      part_files_bytes: 128 * 1024 * 1024,
      vault_bytes: 0,
      trash_bytes: 0,
      category_bytes: {},
    },
    filesLoadError: null,
    onDispatch: async () => true,
    onOpenModal: () => {},
    onNavigateTab: () => {},
    onPickAndStage: async () => false,
    onStagePaths: noopAsync,
    onShareStagedToWeb: noopAsync,
    onRetryTransfer: noopAsync,
    onShareStagedToRoom: noopAsync,
    onScanNetwork: noopAsync,
    onCopy: () => {},
    onOpenDownloads: noopAsync,
    onOpenFile: noopAsync,
    onRevealInFolder: noopAsync,
    onPickDownloadFolder: noopAsync,
    onUpdateSaveRules: noopAsync,
    onUpdateBandwidthLimits: noopAsync,
    onCleanTempFiles: noopAsync,
    onRunDiagnostics: () => {},
    onVaultLockPath: noopAsync,
    onTrashMovePath: noopAsync,
    onNotify: () => {},
    // Most tests look at everything a screen can show; the basic view has tests of its own.
    showAdvanced: true,
    onSetShowAdvanced: () => {},
    reduceMotion: false,
    onSetReduceMotion: () => {},
    nearbyView: "radar",
    onSetNearbyView: () => {},
    ...propOverrides,
  };
}

/** A Settings page as it looks when its menu entry is open. */
function settingsPage(section: string, props: ScreenSharedProps = makeScreenProps()): string {
  return renderToStaticMarkup(<UtilitiesScreen {...props} sections={{ utilities: section }} />);
}

/** The labels of a screen's menu, in order. */
function menuLabels(html: string): string[] {
  const menu = html.slice(html.indexOf('class="ns-menu"'), html.indexOf("</nav>"));
  return [...menu.matchAll(/<button[^>]*class="ns-menu-btn[^>]*>.*?<span[^>]*>([^<]*)<\/span>/g)].map((m) => m[1]);
}

test("QrConnectModal defaults to Show My QR and renders pairingQrSvg (nexsend://pair) even when Web Share is Stopped", () => {
  const snap = makeMockSnapshot();
  const pairingSvg = '<svg xmlns="http://www.w3.org/2000/svg"><desc>PAIRING_QR_SVG_MARKER</desc></svg>';
  const pairingUri = "nexsend://pair?ip=192.168.1.10&port=53319&code=748291";
  const html = renderToStaticMarkup(
    <QrConnectModal
      theme={resolveDesktopTheme("Dark")}
      snapshot={snap}
      pairingQrSvg={pairingSvg}
      pairingUri={pairingUri}
      onDispatch={async () => true}
      onCopy={() => {}}
      onClose={() => {}}
    />,
  );

  assert.match(html, /Scan with NexSend on the other device/);
  assert.match(html, /PAIRING_QR_SVG_MARKER/);
  assert.match(html, /nexsend:\/\/pair\?ip=192\.168\.1\.10/);
  assert.doesNotMatch(html, /http:\/\/192\.168\.1\.10:53320/);
});

test("parseQrConnectPayload extracts native nexsend://pair URI from #nexsend-pair= Web Share URLs while keeping external URLs external", () => {
  const encodedPair = encodeURIComponent("nexsend://pair?ip=192.168.1.44&port=53319&code=918273");
  const dualUrl = `http://192.168.1.44:53320/#nexsend-pair=${encodedPair}`;
  const parsedDual = parseQrConnectPayload(dualUrl);
  assert.deepEqual(parsedDual, {
    kind: "native_pair",
    code: "nexsend://pair?ip=192.168.1.44&port=53319&code=918273",
    fromDualQrUrl: true,
  });

  const plainHttps = parseQrConnectPayload("https://example.com/download");
  assert.deepEqual(plainHttps, {
    kind: "external_url",
    url: "https://example.com/download",
  });

  const plainPortal = parseQrConnectPayload("http://192.168.1.44:53320/");
  assert.deepEqual(plainPortal, {
    kind: "external_url",
    url: "http://192.168.1.44:53320/",
  });

  // Malicious javascript: inside #nexsend-pair= must NOT be treated as native_pair
  const spoofed = parseQrConnectPayload(
    `http://192.168.1.44:53320/#nexsend-pair=${encodeURIComponent("javascript:alert(1)")}`,
  );
  assert.equal(spoofed.kind, "external_url");
});

test("IncomingConsentModal renders base64 thumbnails, executable warning badges, destination path & >15 file expansion", () => {
  const items = Array.from({ length: 18 }, (_, i) => ({
    file_id: `f-${i + 1}`,
    relative_path: i === 0 ? "vacation_sunset.jpg" : i === 1 ? "setup_installer.exe" : `doc_${i + 1}.pdf`,
    size_bytes: 1024 * (i + 1),
    mime_type: i === 0 ? "image/jpeg" : "application/octet-stream",
    content_kind: "File" as const,
    total_chunks: 1,
    full_file_blake3_hex: "ab".repeat(32),
    thumbnail_base64: i === 0 ? "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=" : null,
    is_executable_warning: i === 1,
  }));

  const prompt: IncomingTransferPrompt = {
    transfer_id: "tx-in-99",
    sender: makeMockPeer(1).profile,
    items,
    total_bytes: 256_000,
    text_preview: null,
    sas: null,
  };

  const collapsedHtml = renderToStaticMarkup(
    <IncomingConsentModal
      theme={resolveDesktopTheme("Dark")}
      prompt={prompt}
      defaultDownloadDir="D:/NexSendInbox"
      freeBytes={80 * 1024 * 1024 * 1024}
    />,
  );

  assert.match(collapsedHtml, /data:image\/jpeg;base64,iVBORw0KGgo/);
  assert.match(collapsedHtml, /Executable Warning/);
  assert.match(collapsedHtml, /D:\/NexSendInbox/);
  assert.match(collapsedHtml, /Change Folder\.\.\./);
  assert.match(collapsedHtml, /Show all 18 files \(\+3 more\)/);
  assert.doesNotMatch(collapsedHtml, /doc_18\.pdf/);

  const expandedHtml = renderToStaticMarkup(
    <IncomingConsentModal
      theme={resolveDesktopTheme("Dark")}
      prompt={prompt}
      defaultDownloadDir="D:/NexSendInbox"
      initialShowAllFiles={true}
    />,
  );
  assert.match(expandedHtml, /doc_18\.pdf/);
  assert.match(expandedHtml, /Collapse file list/);
});

test("buildIncomingTransferResponseCommand constructs standard vs options payload accurately", () => {
  const unchanged = buildIncomingTransferResponseCommand({
    transferId: "tx-10",
    decision: "Accept",
    allFileIds: ["f1", "f2", "f3"],
    acceptedFileIds: ["f1", "f2", "f3"],
    overrideSaveDir: null,
  });
  assert.deepEqual(unchanged, {
    command: "respond_to_incoming_transfer",
    transfer_id: "tx-10",
    decision: "Accept",
  });

  const customized = buildIncomingTransferResponseCommand({
    transferId: "tx-10",
    decision: "AlwaysAcceptFromDevice",
    allFileIds: ["f1", "f2", "f3"],
    acceptedFileIds: ["f3", "f1"],
    overrideSaveDir: "E:/ExternalSSD/Drops",
  });
  assert.deepEqual(customized, {
    command: "respond_to_incoming_transfer_with_options",
    transfer_id: "tx-10",
    decision: "AlwaysAcceptFromPeer",
    override_save_dir: "E:/ExternalSSD/Drops",
    accepted_file_ids: ["f1", "f3"],
  });

  const declinedWithEdits = buildIncomingTransferResponseCommand({
    transferId: "tx-10",
    decision: "Decline",
    allFileIds: ["f1", "f2"],
    acceptedFileIds: ["f1"],
    overrideSaveDir: "E:/ExternalSSD/Drops",
  });
  assert.deepEqual(declinedWithEdits, {
    command: "respond_to_incoming_transfer",
    transfer_id: "tx-10",
    decision: "Decline",
  });
});

test("StartScreen Recent Transfers renders distinct icons for Completed (✓), Failed (✕), and Cancelled (⊘)", () => {
  assert.equal(getTransferStatusVisual("Completed").icon, "✓");
  assert.equal(getTransferStatusVisual({ Failed: { user_reason: "Connection reset" } }).icon, "✕");
  assert.equal(getTransferStatusVisual("Cancelled").icon, "⊘");
  assert.equal(getTransferStatusVisual("Declined").icon, "⊘");

  const props = makeScreenProps({
    history: [
      {
        transfer_id: "h-ok",
        peer_device_id: "peer-1",
        peer_display_name: "Pixel 9",
        direction: "Receiving",
        primary_kind: "File",
        file_names: ["album.zip"],
        saved_paths: ["C:/Users/Alex/Downloads/album.zip"],
        total_bytes: 4096,
        status: "Completed",
        timestamp_unix_ms: 1_794_981_600_000,
      },
      {
        transfer_id: "h-fail",
        peer_device_id: "peer-1",
        peer_display_name: "Pixel 9",
        direction: "Sending",
        primary_kind: "File",
        file_names: ["broken_video.mp4"],
        saved_paths: [],
        total_bytes: 99_000,
        status: { Failed: { user_reason: "Socket dropped" } },
        timestamp_unix_ms: 1_794_981_600_000,
      },
      {
        transfer_id: "h-cancel",
        peer_device_id: "peer-2",
        peer_display_name: "ThinkPad",
        direction: "Sending",
        primary_kind: "File",
        file_names: ["draft.docx"],
        saved_paths: [],
        total_bytes: 12_000,
        status: "Cancelled",
        timestamp_unix_ms: 1_794_981_600_000,
      },
    ],
  });

  const html = renderToStaticMarkup(<StartScreen {...props} />);
  // Each outcome is named for assistive tech and drawn with its own icon.
  const iconFor = (label: string) => {
    const m = html.match(new RegExp(`aria-label="${label}"[^>]*>(<svg.*?</svg>)`));
    assert.ok(m, `status icon for ${label}`);
    return m[1];
  };
  const icons = ["Completed", "Failed", "Cancelled"].map(iconFor);
  assert.equal(new Set(icons).size, 3);
});

test("A recent transfer opens in its folder and offers the actions of the history", () => {
  const received: HistoryEntry = {
    transfer_id: "h-ok",
    peer_device_id: "peer-1",
    peer_display_name: "Pixel 9",
    direction: "Receiving",
    primary_kind: "File",
    file_names: ["album.zip"],
    saved_paths: ["C:/Users/Alex/Downloads/album.zip"],
    total_bytes: 4096,
    status: "Completed",
    timestamp_unix_ms: 1_794_981_600_000,
  };
  const calls: string[] = [];
  const props = makeScreenProps(
    { history: [received] },
    {
      onRevealInFolder: async (path) => void calls.push(`reveal ${path}`),
      onDispatch: async (cmd) => {
        calls.push(cmd.command);
        return true;
      },
    },
  );
  const html = renderToStaticMarkup(<StartScreen {...props} />);
  assert.match(html, /class="ns-recent-main" title="Show in folder"/);
  assert.match(html, /aria-label="Options for album.zip"/);

  const actions = historyActions(props, received);
  assert.deepEqual(actions.map((a) => a.label), ["Open", "Show in folder", "Copy path", "Remove from history"]);
  actions[1].onPick();
  actions[3].onPick();
  assert.deepEqual(calls, ["reveal C:/Users/Alex/Downloads/album.zip", "remove_history_entry"]);

  const failed: HistoryEntry = {
    ...received,
    transfer_id: "tx-fail-1",
    direction: "Sending",
    saved_paths: [],
    status: { Failed: { user_reason: "Network unreachable" } },
  };
  assert.deepEqual(historyActions(props, failed).map((a) => a.label), ["Retry", "Remove from history"]);
});

test("Devices around this one are drawn as a radar or, when chosen, as a list of all of them", () => {
  const nearby_devices = Array.from({ length: 12 }, (_, idx) => makeMockPeer(idx + 1));
  const radar = renderToStaticMarkup(<StartScreen {...makeScreenProps({ nearby_devices })} />);
  assert.doesNotMatch(radar, /Allow in firewall/);
  const blocked = renderToStaticMarkup(
    <StartScreen {...makeScreenProps({ nearby_devices }, { firewallBlocked: true })} />,
  );
  assert.match(blocked, /role="alert"[\s\S]*Your firewall blocks other devices[\s\S]*Allow in firewall/);
  assert.match(radar, /ns-radar-canvas/);
  assert.doesNotMatch(radar, /ns-nearby-list/);
  const list = renderToStaticMarkup(<StartScreen {...makeScreenProps({ nearby_devices }, { nearbyView: "list" })} />);
  assert.doesNotMatch(list, /ns-radar-canvas/);
  const rows = list.slice(list.indexOf("ns-nearby-list"));
  assert.equal([...rows.matchAll(/title="Send to /g)].length, 12);
});

test("Settings can forget one device and clear the rest", () => {
  const record = (id: string, trust_level: TrustRecord["trust_level"]): TrustRecord => ({
    profile: { ...makeMockPeer(1).profile, device_id: id, display_name: id },
    trust_level,
    is_favorite: false,
    auto_accept_max_bytes: null,
    first_seen_unix_ms: 1,
    last_seen_unix_ms: 1,
  });
  const page = settingsPage("devices", makeScreenProps({ trusted_devices: [record("mine", "MyDevice"), record("seen", "Unknown")] }));
  assert.match(page, /Clear devices/);
  assert.match(page, /aria-label="Forget seen"/);
  assert.doesNotMatch(page, /aria-label="Forget mine"/);
  // Only own devices: there is nothing to clear.
  assert.doesNotMatch(settingsPage("devices", makeScreenProps({ trusted_devices: [record("mine", "MyDevice")] })), /Clear devices/);
});

test("Radar positions up to 8 peers without overlapping YOU or each other, and Home sends what waits to one device, several or all", () => {
  const pts = computeRadarPeerPositions(8);
  assert.equal(pts.length, 8);
  for (let i = 0; i < pts.length; i += 1) {
    const distFromCenter = Math.hypot(pts[i].x, pts[i].y);
    assert.ok(distFromCenter >= 80, `peer ${i} too close to center YOU badge: ${distFromCenter}`);
    for (let j = i + 1; j < pts.length; j += 1) {
      const pairDist = Math.hypot(pts[i].x - pts[j].x, pts[i].y - pts[j].y);
      assert.ok(pairDist >= 65, `peers ${i} and ${j} collide on radar: ${pairDist}`);
    }
  }

  const nearby_devices = Array.from({ length: 8 }, (_, idx) => makeMockPeer(idx + 1));
  const waiting = renderToStaticMarkup(<StartScreen {...makeScreenProps({ nearby_devices, staged_send_items: [stagedFile] })} />);
  assert.match(waiting, /aria-haspopup="dialog"[^>]*>.*?Send to…/);
  assert.match(renderToStaticMarkup(<StartScreen {...makeScreenProps({ nearby_devices })} />), /Choose files</);
});

test("The choice of devices names who gets the files, and only a lone device is ticked by itself", () => {
  const [one, two, three] = [makeMockPeer(1), makeMockPeer(2), makeMockPeer(3)];
  const all = [one, two, three];
  const idOf = (d: DiscoveredDevice) => d.profile.device_id;
  assert.equal(sendToLabel(all, []), "Choose a device");
  assert.equal(sendToLabel(all, [idOf(two)]), `Send to ${two.profile.display_name}`);
  assert.equal(sendToLabel(all, [idOf(one), idOf(three)]), "Send to 2 devices");
  assert.equal(sendToLabel(all, all.map(idOf)), "Send to all 3 devices");
  // A device that went away is not counted.
  assert.equal(sendToLabel([one], [idOf(one), idOf(two)]), `Send to ${one.profile.display_name}`);

  const blocked: DiscoveredDevice = { ...three, trust_level: "Blocked" };
  assert.deepEqual(devicesToSendTo(makeMockSnapshot({ nearby_devices: [one, blocked] })).map(idOf), [idOf(one)]);

  const queue = (nearby_devices: DiscoveredDevice[], selectedPeerId = "") =>
    renderToStaticMarkup(
      <TransferScreen
        {...makeScreenProps({ nearby_devices, staged_send_items: [stagedFile] }, { selectedPeerId, sections: { transfer: "queue" } })}
      />,
    );
  const ticked = (html: string) => [...html.matchAll(/role="checkbox" aria-checked="true"/g)].length;
  assert.equal(ticked(queue([one])), 1);
  assert.match(queue([one]), new RegExp(`Send to ${one.profile.display_name}`));
  assert.doesNotMatch(queue([one]), /All devices/);
  assert.equal(ticked(queue(all)), 0);
  assert.match(queue(all), /aria-label="All devices"/);
  assert.match(queue(all), /Send to…/);
  assert.equal(ticked(queue(all, idOf(two))), 1);
});

test("A transfer that has ended can always be dismissed, also when it can be sent again", () => {
  for (const status of ["Cancelled", "Declined", "Completed", { Failed: { user_reason: "Network unreachable" } }] as const) {
    const ended = (transfer_id: string) => ({
      transfer_id,
      peer_device_id: "peer-1",
      peer_display_name: "Pixel 9",
      direction: "Sending" as const,
      status,
      active_transport: "Lan" as const,
      transport_status_text: "Wi-Fi",
      bytes_transferred: 0,
      total_bytes: 50_000,
      smoothed_bytes_per_sec: 0,
      estimated_remaining_secs: null,
      files_completed: 0,
      total_files: 1,
    });
    const html = renderToStaticMarkup(
      <TransferScreen
        {...makeScreenProps(
          { active_transfers: [ended("tx-1"), ended("tx-2")] },
          { sections: { transfer: "active" }, retryableTransferIds: ["tx-1", "tx-2"] },
        )}
      />,
    );
    // The large card and the row under it.
    assert.equal([...html.matchAll(/>Dismiss</g)].length, 2);
    assert.equal([...html.matchAll(/>Retry</g)].length, status === "Completed" ? 0 : 2);
  }
});

test("The picture beside a transferred file comes from the right file, or from none", () => {
  assert.equal(savedPathOf("photo.jpg", ["C:\\In\\photo.jpg"]), "C:\\In\\photo.jpg");
  assert.equal(savedPathOf("photo.jpg", ["/in/photo (2).jpg"]), "/in/photo (2).jpg");
  assert.equal(savedPathOf("photo.jpg", ["/in/photo (2).jpg", "/in/photo.jpg"]), "/in/photo.jpg");
  const trip = ["C:\\In\\Trip\\day1\\a.jpg", "C:\\In\\Trip\\day2\\a.jpg"];
  assert.equal(savedPathOf("Trip/day2/a.jpg", trip), trip[1]);
  assert.equal(savedPathOf("a.jpg", trip), null);
  assert.equal(savedPathOf("other.jpg", ["/in/photo.jpg"]), null);
});

test("TransferScreen opens on what is moving and keeps history, with Retry, in its menu", () => {
  const props = makeScreenProps({
    active_transfers: [
      {
        transfer_id: "tx-queued-1",
        peer_device_id: "peer-1",
        peer_display_name: "Pixel 9",
        direction: "Sending",
        status: "Queued",
        active_transport: "Lan",
        transport_status_text: "Queued behind active transfer",
        bytes_transferred: 0,
        total_bytes: 50_000,
        smoothed_bytes_per_sec: 0,
        estimated_remaining_secs: null,
        files_completed: 0,
        total_files: 1,
      },
    ],
    history: [
      {
        transfer_id: "tx-fail-1",
        peer_device_id: "peer-1",
        peer_display_name: "Pixel 9",
        direction: "Sending",
        primary_kind: "File",
        file_names: ["archive_part1.zst"],
        saved_paths: [],
        total_bytes: 1_048_576,
        status: { Failed: { user_reason: "Network unreachable" } },
        timestamp_unix_ms: 1_794_981_600_000,
      },
      {
        transfer_id: "tx-multi-rx",
        peer_device_id: "peer-2",
        peer_display_name: "MacBook Pro",
        direction: "Receiving",
        primary_kind: "File",
        file_names: ["one.png", "two.png"],
        saved_paths: ["C:/Downloads/one.png", "C:/Downloads/two.png"],
        total_bytes: 2048,
        status: "Completed",
        timestamp_unix_ms: 1_794_981_600_000,
      },
    ],
  });

  // With something on its way the screen opens on it, and history is one click away in the menu.
  const active = renderToStaticMarkup(<TransferScreen {...props} />);
  assert.doesNotMatch(active, /<h1/);
  assert.match(active, /<h2 class="ns-view-title">In progress<\/h2>/);
  assert.match(active, /Send this first/);
  assert.deepEqual(menuLabels(active), [
    "In progress",
    "Ready to send",
    "All history",
    "Sent",
    "Received",
    "Completed",
    "Failed or stopped",
  ]);

  const html = renderToStaticMarkup(<TransferScreen {...props} sections={{ transfer: "all" }} />);
  assert.match(html, /<h2 class="ns-view-title">All history<\/h2>/);
  assert.match(html, /2 transfers/);
  assert.match(html, /Retry/);
  assert.match(html, /Files \(2\)/);
  assert.match(html, /Delete history entry tx-multi-rx/);
});

test("UtilitiesScreen omits Phone Clone and exposes accurate Speed Boost, Bandwidth Limits & Temp Cleaner", () => {
  const speed = settingsPage("speed");
  assert.doesNotMatch(menuLabels(speed).join(), /Phone Clone/i);
  assert.match(speed, /1 MiB instead of 64 KiB/);
  assert.match(speed, /Upload \(MB\/s\)/);
  assert.match(speed, /Download \(MB\/s\)/);
  assert.match(settingsPage("downloads"), /Remove unfinished files/);
});

test("CrossPlatformScreen masks Web Share PIN input and wires Share Staged to Room", () => {
  const props = makeScreenProps({
    active_room: {
      room_code: "TEAM42",
      members: {
        "local-desk-01": makeMockSnapshot().local_profile,
        "peer-1": makeMockPeer(1).profile,
      },
      dropped_items: [],
    },
    staged_send_items: [
      {
        file_id: "st-1",
        relative_path: "slides.pptx",
        size_bytes: 4096,
        mime_type: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        content_kind: "File",
        total_chunks: 1,
        full_file_blake3_hex: "cc".repeat(32),
        thumbnail_base64: null,
        is_executable_warning: false,
      },
    ],
  });

  const web = renderToStaticMarkup(<CrossPlatformScreen {...props} sections={{ connect: "web" }} />);
  assert.match(web, /type="password"[^>]*aria-label="Web share PIN"/);
  assert.match(web, /data-webshare-dropzone="true"/);
  const room = renderToStaticMarkup(<CrossPlatformScreen {...props} sections={{ connect: "room" }} />);
  assert.match(room, /Room TEAM42/);
  assert.match(room, /Send 1 file to the room/);
});

test("BrowseScreen renders Sort controls, YYYY-MM-DD HH:MM timestamps & Archives category", () => {
  const sampleFiles: DesktopFileEntry[] = [
    {
      name: "canon_raw.CR2",
      path: "C:/Users/Alex/Downloads/canon_raw.CR2",
      size_bytes: 24_000_000,
      category: "Photos",
      modified_ms: 1_794_981_600_000,
      modified_display: "2026-11-18 06:00",
    },
    {
      name: "backup_bundle.tar.zst",
      path: "C:/Users/Alex/Downloads/backup_bundle.tar.zst",
      size_bytes: 8_500_000,
      category: "Archives",
      modified_ms: 1_794_900_000_000,
      modified_display: "2026-11-17 07:20",
    },
  ];

  const html = renderToStaticMarkup(
    <BrowseScreen {...makeScreenProps({}, { downloads: sampleFiles })} />,
  );
  assert.match(html, /aria-label="Sort files: Newest first"/);
  assert.match(html, /2026-11-18 06:00/);
  assert.match(html, /Archives/);
  assert.match(html, /Select all/);
});

test("Browse sorting, category filtering, and multi-select batch state helpers work deterministically", () => {
  const entries: DesktopFileEntry[] = [
    { name: "zeta.pdf", path: "/dl/zeta.pdf", size_bytes: 500, category: "Documents", modified_ms: 2000 },
    { name: "alpha.xlsx", path: "/dl/alpha.xlsx", size_bytes: 9000, category: "Documents", modified_ms: 1000 },
    { name: "old_bundle.rar", path: "/dl/old_bundle.rar", size_bytes: 3000, category: "Archived", modified_ms: 3000 },
  ];

  assert.deepEqual(
    sortBrowseEntries(entries, "name_asc").map((e) => e.name),
    ["alpha.xlsx", "old_bundle.rar", "zeta.pdf"],
  );
  assert.deepEqual(
    sortBrowseEntries(entries, "size_desc").map((e) => e.name),
    ["alpha.xlsx", "old_bundle.rar", "zeta.pdf"],
  );
  assert.deepEqual(
    sortBrowseEntries(entries, "date_desc").map((e) => e.name),
    ["old_bundle.rar", "zeta.pdf", "alpha.xlsx"],
  );

  // Legacy "Archived" normalizes into "Archives" filter seamlessly
  const archivesOnly = filterBrowseEntries(entries, "Archives", "");
  assert.equal(archivesOnly.length, 1);
  assert.equal(archivesOnly[0].name, "old_bundle.rar");

  let selected: string[] = [];
  selected = toggleBrowsePathSelection(selected, "/dl/zeta.pdf");
  assert.deepEqual(selected, ["/dl/zeta.pdf"]);
  selected = toggleSelectAllBrowsePaths(selected, entries);
  assert.equal(selected.length, 3);
  selected = toggleSelectAllBrowsePaths(selected, entries);
  assert.equal(selected.length, 0);
});

test("BrowserVisitorApprovalModal renders Decline, Allow Once, and Allow & Trust", () => {
  const html = renderToStaticMarkup(
    <BrowserVisitorApprovalModal
      theme={resolveDesktopTheme("Light")}
      request={{
        request_id: "vis-1",
        visitor_label: "Safari on iPhone (192.168.1.77)",
        session_id: "sess-1",
        approved: null,
      }}
      onRespond={() => {}}
    />,
  );
  assert.match(html, />Decline</);
  assert.match(html, />Allow Once</);
  assert.match(html, />Allow &amp; Trust</);
});

test("selectActiveDesktopModal enforces single active modal priority so backdrops never stack", () => {
  const active = selectActiveDesktopModal({
    closeConfirmOpen: false,
    sasQueue: [
      {
        peer_profile: makeMockPeer(1).profile,
        sas: { digits: "123 456", emojis: ["🔐", "🚀", "🌊", "⚡"] },
      },
    ],
    incomingQueue: [
      {
        transfer_id: "tx-1",
        sender: makeMockPeer(1).profile,
        items: [],
        total_bytes: 100,
        text_preview: null,
        sas: null,
      },
    ],
    browserVisitorQueue: [],
    browserUploadQueue: [],
    incomingText: { senderName: "Bob", textContent: "Hi", savedPath: null },
    utilityModal: { type: "qr_connect" },
  });
  assert.equal(active?.kind, "sas_verification");

  const nextAfterSas = selectActiveDesktopModal({
    closeConfirmOpen: false,
    sasQueue: [],
    incomingQueue: [
      {
        transfer_id: "tx-1",
        sender: makeMockPeer(1).profile,
        items: [],
        total_bytes: 100,
        text_preview: null,
        sas: null,
      },
    ],
    browserVisitorQueue: [],
    browserUploadQueue: [],
    incomingText: { senderName: "Bob", textContent: "Hi", savedPath: null },
    utilityModal: { type: "qr_connect" },
  });
  assert.equal(nextAfterSas?.kind, "incoming_consent");
});

test("Speed, ETA, full timestamp, and Bandwidth MB/s conversion helpers format values accurately", () => {
  assert.equal(formatTransferSpeed(0), "0.0 MB/s");
  assert.equal(formatTransferSpeed(512 * 1024), "512 KB/s");
  assert.equal(formatTransferSpeed(12.5 * 1024 * 1024), "12.5 MB/s");
  assert.equal(formatEta(null, true), "paused");
  assert.equal(formatEta(42, false), "42s remaining");
  assert.equal(formatEta(125, false), "2m 5s remaining");
  assert.equal(formatBytes(1536), "1.5 KB");
  assert.match(formatDateTime(1_794_981_600_000), /^\d{4}-\d{2}-\d{2} \d{2}:\d{2}$/);
  assert.equal(mbpsInputToBytesPerSec("25"), 25 * 1024 * 1024);
  assert.equal(mbpsInputToBytesPerSec(""), 0);
  assert.equal(bytesPerSecToMbpsInput(25 * 1024 * 1024), "25");
  assert.equal(bytesPerSecToMbpsInput(0), "");
});

test("Home lists every device once and opens it with its trust, folder sync and sending for later", () => {
  const relayPeer: DiscoveredDevice = {
    profile: {
      device_id: "peer-relay-phone",
      display_name: "Pixel 9 Pro",
      avatar_icon: "phone",
      form_factor: "Phone",
      platform: "Android",
      public_key_hex: "dd".repeat(32),
    },
    trust_level: "MyDevice",
    is_favorite: true,
    endpoints: [{ kind: "Relay", address: "127.0.0.1:53325", rtt_ms: 18 }],
    best_transport: "Relay",
    connection_quality_label: "Encrypted Relay",
    last_seen_unix_ms: 1_794_981_700_000,
  };

  const props = makeScreenProps({
    nearby_devices: [makeMockPeer(1), relayPeer],
    trusted_devices: [
      {
        profile: relayPeer.profile,
        trust_level: "MyDevice",
        is_favorite: true,
        auto_accept_max_bytes: null,
        first_seen_unix_ms: 1_794_900_000_000,
        last_seen_unix_ms: 1_794_981_700_000,
      },
      {
        profile: {
          device_id: "peer-offline-laptop",
          display_name: "Home Linux Ultrabook",
          avatar_icon: "laptop",
          form_factor: "Laptop",
          platform: "Linux",
          public_key_hex: "ee".repeat(32),
        },
        trust_level: "Trusted",
        is_favorite: false,
        auto_accept_max_bytes: null,
        first_seen_unix_ms: 1_794_800_000_000,
        last_seen_unix_ms: 1_794_950_000_000,
      },
    ],
  });

  const pairedList = buildPairedDevicesList(props.snapshot);
  assert.equal(pairedList.length, 2);
  assert.equal(pairedList[0].trustLevel, "MyDevice");
  assert.equal(pairedList[0].statusLabel, "Online • Relay");
  assert.equal(pairedList[1].trustLevel, "Trusted");
  assert.equal(pairedList[1].statusLabel, "Offline");

  // Every device is in the list once: those on the network, then the paired ones that are away.
  const list = renderToStaticMarkup(<StartScreen {...props} />);
  assert.match(list, /Paired, away now/);
  assert.match(list, /Android · My device/);
  assert.equal((list.match(/class="ns-device"/g) ?? []).length, 3);

  const mine = renderToStaticMarkup(<StartScreen {...props} selectedPeerId="peer-relay-phone" />);
  assert.match(mine, /Online through the relay/);
  assert.match(mine, /aria-label="Trust: My device"/);
  assert.match(mine, /Sync a folder/);
  assert.match(mine, /Choose files to send</);

  const away = renderToStaticMarkup(<StartScreen {...props} selectedPeerId="peer-offline-laptop" />);
  assert.match(away, />Away/);
  assert.match(away, /Choose files to send later/);
});

test("CrossPlatformScreen offers the expiring link and no wormhole controls", () => {
  const base = makeMockSnapshot();
  const props = makeScreenProps({
    browser_share: {
      ...base.browser_share,
      status: "Running",
      share_url_with_slug: "http://192.168.1.10:53320/s/k9x4m2p7q8n3",
    },
    settings: {
      ...base.settings,
      enable_internet_relay_opt_in: true,
      relay_server_url: "127.0.0.1:53325",
    },
  });

  const html = renderToStaticMarkup(<CrossPlatformScreen {...props} sections={{ connect: "web" }} />);
  assert.match(html, /http:\/\/192\.168\.1\.10:53320\/s\/k9x4m2p7q8n3/);
  assert.match(html, /aria-label="Copy: Link that expires"/);
  // The code-based wormhole transfer was removed from the product.
  assert.doesNotMatch(html, /wormhole/i);
});

test("UtilitiesScreen renders Clipboard Sync, LocalSend v2 (:53317) toggle and Relay config, and offers no language choice", () => {
  const base = makeMockSnapshot();
  const props = makeScreenProps({
    settings: {
      ...base.settings,
      enable_clipboard_sync: true,
      enable_localsend_compat: true,
      enable_internet_relay_opt_in: true,
      relay_server_url: "127.0.0.1:53325",
    },
  });

  assert.match(settingsPage("clipboard", props), /Share the clipboard between my devices/);
  assert.match(settingsPage("clipboard", props), /Send clipboard/);
  assert.match(settingsPage("apps", props), /port 53317/);
  const relay = settingsPage("relay", props);
  assert.match(relay, /Use a relay server/);
  assert.match(relay, /aria-label="Relay server URL"[^>]*value="127\.0\.0\.1:53325"/);
  assert.match(relay, /placeholder="relay\.example\.com:53325"/);
  const withStatus = (relay_status: { phase: "connecting" | "connected" | "failed"; reason?: string }) =>
    settingsPage("relay", makeScreenProps({ relay_status }));
  assert.match(withStatus({ phase: "connecting" }), /role="status"[^>]*>Connecting to the relay/);
  assert.match(withStatus({ phase: "connected" }), /role="status"[^>]*>Connected to the relay</);
  assert.match(
    withStatus({ phase: "failed", reason: "No relay server is running at relay.example.com:53325." }),
    /role="status"[^>]*>No relay server is running at relay\.example\.com:53325\.</,
  );
  // English is the only language, so Settings has no language selector.
  for (const label of menuLabels(relay)) assert.doesNotMatch(label, /language/i);
  assert.doesNotMatch(settingsPage("appearance", props), /aria-label="Language"/);
});

test("NexSendDesktopApp lays out left to right even when a snapshot claims a right-to-left language", () => {
  const html = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={makeMockSnapshot()} />);
  assert.match(html, /dir="ltr"[^>]*class="ns-shell"|class="ns-shell"[^>]*dir="ltr"/);

  const staleSnapshot = makeMockSnapshot({
    localized_bundle: { locale_code: "ar", is_rtl: true, strings: {} },
  });
  const staleHtml = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={staleSnapshot} />);
  assert.match(staleHtml, /dir="ltr"[^>]*class="ns-shell"|class="ns-shell"[^>]*dir="ltr"/);
  assert.doesNotMatch(staleHtml, /dir="rtl"/);
});

test("Labels stay as designed when the core sends its own string catalog", () => {
  // The running app always receives the core's catalog; a snapshot without one hid this.
  const withCatalog = makeMockSnapshot({
    localized_bundle: {
      locale_code: "en",
      is_rtl: false,
      strings: {
        "app.tagline": "Fast, private, encrypted file sharing",
        "nav.nearby": "Nearby Devices",
        "nav.files": "Files",
        "nav.browser_share": "Browser Share",
        "nav.transfers": "Transfers & History",
        "nav.settings": "Settings",
        "action.send": "Send",
        "connect.title": "Connect & Share",
        "settings.theme": "Appearance",
      },
    },
  });
  const html = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={withCatalog} />);
  const plain = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={makeMockSnapshot()} />);
  assert.equal(html, plain);
  assert.match(html, />Home</);
  assert.match(html, />Connect</);
  assert.match(html, />Send files</);
  assert.doesNotMatch(html, /Nearby Devices|Browser Share|Fast, private, encrypted file sharing/);

  const connect = renderToStaticMarkup(<CrossPlatformScreen {...makeScreenProps({ localized_bundle: withCatalog.localized_bundle })} />);
  assert.deepEqual(menuLabels(connect), ["Web link", "Pair a device", "Group room"]);
  assert.doesNotMatch(connect, /Connect &amp; Share/);
});

test("Desktop theme has one accent on paper surfaces, readable in light, dark and AMOLED, and has no decorative backdrop DOM", () => {
  assert.equal(SoftPalette.Claret, "#A3423F");
  assert.equal(SoftPalette.ClaretBright, "#E08C82");

  const light = resolveDesktopTheme("Light");
  const dark = resolveDesktopTheme("Dark");
  const amoled = resolveDesktopTheme("Amoled");
  assert.equal(light.bgPage, "#EFECE5");
  assert.equal(light.bgCard, "#FFFEFB");
  assert.equal(light.textPrimary, "#141412");
  assert.equal(light.accentSolid, SoftPalette.Claret);
  assert.equal(dark.bgPage, "#0B0B0A");
  assert.equal(dark.textPrimary, "#F6F4EE");
  assert.equal(dark.accentSolid, SoftPalette.ClaretBright);
  assert.equal(amoled.bgPage, "#000000");
  assert.equal(light.isDark, false);
  assert.equal(dark.isDark, true);
  assert.equal(amoled.isAmoled, true);
  // The older pure-black mode is the dark Snow palette, and a theme keeps its identity.
  assert.equal(amoled, resolveDesktopTheme("Dark", "snow", "claret"));
  assert.equal(light, resolveDesktopTheme("Light", "paper", "claret"));
  // An unknown palette or accent, or the system-colors accent a desktop has no source for, is the default.
  assert.equal(resolveDesktopTheme("Light", "neon", "dynamic"), light);
  assert.equal(resolveDesktopTheme("Light", "MIST", " Azure ").bgPage, "#E9ECF0");
  assert.equal(resolveDesktopTheme("Light", "mist", "azure").accentSolid, "#2C5F8F");
  assert.equal(resolveDesktopTheme("Dark", "sage", "iris").accentSolid, "#A3A4F2");
  assert.equal(resolveDesktopTheme("Dark", "sage", "iris").bgCard, "#1A1F1A");
  assert.deepEqual(UI_SKINS.map((skin) => skin.id), ["paper", "mist", "sage", "snow"]);
  assert.deepEqual(UI_ACCENTS.map((accent) => accent.id), ["claret", "ochre", "pine", "azure", "iris", "mulberry"]);

  // WCAG contrast of text on its surface.
  const luminance = (hex: string) => {
    const [r, g, b] = [1, 3, 5].map((i) => {
      const c = parseInt(hex.slice(i, i + 2), 16) / 255;
      return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  const contrast = (a: string, b: string) => {
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (hi + 0.05) / (lo + 0.05);
  };
  // Every mode, surface palette and accent the user can pick.
  const everyTheme = (["Light", "Dark"] as const).flatMap((mode) =>
    UI_SKINS.flatMap((skin) =>
      UI_ACCENTS.map((accent) => [`${mode}/${skin.id}/${accent.id}`, resolveDesktopTheme(mode, skin.id, accent.id)] as const),
    ),
  );
  assert.equal(everyTheme.length, 2 * 4 * 6);
  assert.equal(new Set(everyTheme.map(([, theme]) => theme)).size, everyTheme.length);
  for (const [name, theme] of everyTheme) {
    assert.ok(contrast(theme.textPrimary, theme.bgCard) >= 7, `primary text on card (${name})`);
    assert.ok(contrast(theme.textMuted, theme.bgCard) >= 4.5, `muted text on card (${name})`);
    assert.ok(contrast(theme.textMuted, theme.bgPage) >= 4.5, `muted text on page (${name})`);
    assert.ok(contrast(theme.accentText, theme.bgCard) >= 4.5, `accent text on card (${name})`);
    assert.ok(contrast(theme.accentText, theme.primaryContainer) >= 4.5, `accent text on the accent surface (${name})`);
    assert.ok(contrast(theme.textPrimary, theme.primaryContainer) >= 7, `text on the accent surface (${name})`);
    assert.ok(contrast(theme.onAccent, theme.accentSolid) >= 4.5, `label on the primary button (${name})`);
    // A tile is the card surface with a little of its accent mixed in: it follows the theme
    // instead of staying pastel in the dark, and stays close enough to the card to read as one.
    for (const tone of Object.values(theme.tones)) {
      assert.notEqual(tone.bg, theme.bgCard);
      assert.ok(contrast(tone.bg, theme.bgCard) < 1.35, "tile tint stays close to the card");
      assert.equal(tone.fg, theme.textPrimary);
      assert.ok(contrast(tone.fg, tone.bg) >= 7, "tile text on tile");
      assert.ok(contrast(tone.accent, tone.bg) >= 4.5, "tile icon on tile");
    }
  }

  const html = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={makeMockSnapshot()} />);
  assert.doesNotMatch(html, /ns-soft-top-glow/);
  assert.doesNotMatch(html, /data-wallpaper=/);
  assert.doesNotMatch(html, /ns-aurora-bg/);
  assert.match(html, /viewBox="0 0 24 24"/);
});

test("Each palette's picture in Settings carries its own wash, in light and in dark", () => {
  for (const mode of ["light", "dark"] as const) {
    const washes = UI_SKINS.map((skin) => skin[mode].wash.toUpperCase());
    assert.equal(new Set(washes).size, UI_SKINS.length, `${mode} washes are distinct`);
  }
  const html = settingsPage("appearance");
  const dark = makeScreenProps().theme.isDark;
  for (const skin of UI_SKINS) {
    const surface = dark ? skin.dark : skin.light;
    assert.ok(
      html.includes(`linear-gradient(135deg, ${surface.wash} 0%, ${surface.canvas} 100%)`),
      `${skin.label} swatch is washed with its own hue`,
    );
  }
});

test("UtilitiesScreen hides LocalSend PIN by default, moves PairDrop settings to dialog, and reveals incoming PIN when configured", () => {
  const base = makeMockSnapshot();
  const pdPeer: DiscoveredDevice = {
    profile: {
      device_id: "PD-ALPHA1",
      display_name: "Silver Otter",
      avatar_icon: "pairdrop_compat",
      form_factor: "Browser",
      platform: "Browser",
      public_key_hex: "",
    },
    trust_level: "Unknown",
    is_favorite: false,
    endpoints: [{ kind: "Relay", address: "pairdrop://peer-alpha-1", rtt_ms: 25 }],
    best_transport: "Relay",
    connection_quality_label: "PairDrop WebRTC",
    protocol_kind: "PairDrop",
    protocol_label: "PairDrop WebRTC",
    last_seen_unix_ms: 1_794_981_600_000,
  };
  const lsPeer: DiscoveredDevice = {
    profile: {
      device_id: "LS-BETA2",
      display_name: "Pixel LocalSend",
      avatar_icon: "localsend_compat",
      form_factor: "Phone",
      platform: "Android",
      public_key_hex: "de".repeat(32),
    },
    trust_level: "Unknown",
    is_favorite: false,
    endpoints: [{ kind: "Lan", address: "192.168.1.77:53317", rtt_ms: 3 }],
    best_transport: "Lan",
    connection_quality_label: "LocalSend HTTPS",
    protocol_kind: "LocalSend",
    protocol_label: "LocalSend 2.2 (Pixel 9)",
    last_seen_unix_ms: 1_794_981_600_000,
  };

  // When localsend_pin is null/unset, the incoming PIN input MUST be hidden in Settings;
  // PairDrop fields MUST NOT expand inline inside Settings.
  const cleanProps = makeScreenProps({
    settings: {
      ...base.settings,
      enable_localsend_compat: true,
      localsend_pin: null,
      enable_pairdrop_compat: true,
      pairdrop_server_url: "http://127.0.0.1:3000",
    },
    pairdrop_status: {
      enabled: true,
      connected: true,
      server_url: "http://127.0.0.1:3000",
      peer_id: "local-pd-1",
      display_name: "Azure Fox",
      device_name: "Windows Edge",
      active_pair_key: "739204",
      public_room_id: "abcde",
      paired_room_count: 2,
      ws_fallback: true,
      last_error: null,
    },
  });

  const cleanHtml = settingsPage("apps", cleanProps);
  assert.match(cleanHtml, /Ask LocalSend senders for a PIN/);
  assert.doesNotMatch(cleanHtml, /aria-label="Incoming LocalSend PIN"/);
  assert.match(cleanHtml, />PairDrop</);
  assert.match(cleanHtml, /Connected to http:\/\/127\.0\.0\.1:3000 as Azure Fox/);
  assert.match(cleanHtml, />PairDrop settings</);
  assert.doesNotMatch(cleanHtml, /aria-label="PairDrop Server URL"/);
  // Connected, but nobody there: say what to do. With a device in the list the advice goes away.
  assert.match(cleanHtml, /No PairDrop device found yet/);
  const found = makeScreenProps({ ...cleanProps.snapshot, nearby_devices: [pdPeer] });
  assert.doesNotMatch(settingsPage("apps", found), /No PairDrop device found yet/);

  // Quick Share sits beside the other apps, off at first; its code is offered once it is on.
  assert.match(cleanHtml, />Quick Share</);
  assert.doesNotMatch(cleanHtml, />Quick Share code</);
  const quickShareOn = makeScreenProps({
    settings: { ...base.settings, enable_quickshare_compat: true },
  });
  assert.match(settingsPage("apps", quickShareOn), />Quick Share code</);

  // When an incoming LocalSend PIN IS configured, the incoming PIN input appears
  const withPinProps = makeScreenProps({
    settings: {
      ...base.settings,
      enable_localsend_compat: true,
      localsend_pin: "4242",
      enable_pairdrop_compat: true,
      pairdrop_server_url: "http://127.0.0.1:3000",
    },
  });
  const withPinHtml = settingsPage("apps", withPinProps);
  assert.match(withPinHtml, /aria-label="Incoming LocalSend PIN"[^>]*value="4242"/);

  // PairDrop Settings floating dialog renders full controls separately from SettingsScreen
  const pdDialogHtml = renderToStaticMarkup(
    <UtilityModals
      modal={{ type: "pairdrop_settings" }}
      theme={resolveDesktopTheme("Dark")}
      snapshot={cleanProps.snapshot}
      qrSvg=""
      pairingQrSvg=""
      pairingUri=""
      downloads={[]}
      storageReport={null}
      vaultStatus={{ initialized: false, unlocked: false }}
      vaultItems={[]}
      trashItems={[]}
      firewallCommand=""
      diagnosticReport={null}
      diagnosticLoading={false}
      onClose={() => {}}
      onDispatch={async () => true}
      onSendText={async () => true}
      onVaultUnlock={async () => ({ ok: true })}
      onVaultLockVault={async () => {}}
      onVaultLockPick={async () => {}}
      onVaultLockPath={async () => {}}
      onVaultRestore={async () => {}}
      onTrashRestore={async () => {}}
      onTrashEmpty={async () => {}}
      onRunDiagnostics={async () => {}}
      onCopy={() => {}}
    />,
  );
  assert.match(pdDialogHtml, /role="dialog"/);
  assert.match(pdDialogHtml, /PairDrop Settings/);
  assert.match(pdDialogHtml, /aria-label="PairDrop Server URL"[^>]*value="http:\/\/127\.0\.0\.1:3000"/);
  assert.match(pdDialogHtml, /Pairing code: 739204/);
  assert.match(pdDialogHtml, /Public Room: abcde/);

  // Dynamic LocalSend PIN modal & modal priority queue
  const pinHtmlInitial = renderToStaticMarkup(
    <LocalSendPinModal
      theme={resolveDesktopTheme("Dark")}
      prompt={{
        transfer_id: "tx-ls-1",
        peer_device_id: "LS-BETA2",
        peer_display_name: "Pixel LocalSend",
        invalid_attempt: false,
      }}
      onRespond={() => {}}
    />,
  );
  assert.match(pinHtmlInitial, /LocalSend PIN for Pixel LocalSend/);
  assert.match(pinHtmlInitial, /aria-label="LocalSend receiver PIN"/);
  assert.doesNotMatch(pinHtmlInitial, /Incorrect PIN rejected/);

  const pinHtmlRetry = renderToStaticMarkup(
    <LocalSendPinModal
      theme={resolveDesktopTheme("Dark")}
      prompt={{
        transfer_id: "tx-ls-1",
        peer_device_id: "LS-BETA2",
        peer_display_name: "Pixel LocalSend",
        invalid_attempt: true,
      }}
      onRespond={() => {}}
    />,
  );
  assert.match(pinHtmlRetry, /Incorrect PIN rejected by receiver/);

  const chosen = selectActiveDesktopModal({
    closeConfirmOpen: false,
    sasQueue: [],
    localSendPinQueue: [
      {
        transfer_id: "tx-ls-1",
        peer_device_id: "LS-BETA2",
        peer_display_name: "Pixel LocalSend",
        invalid_attempt: false,
      },
    ],
    incomingQueue: [],
    browserVisitorQueue: [],
    browserUploadQueue: [],
    incomingText: null,
    utilityModal: { type: "pairdrop_settings" },
  });
  assert.equal(chosen?.kind, "localsend_pin");

  const startProps = makeScreenProps({
    nearby_devices: [makeMockPeer(1), lsPeer, pdPeer],
  });
  const startHtml = renderToStaticMarkup(<StartScreen {...startProps} />);
  assert.match(startHtml, /Device 1 Workstation/);
  assert.match(startHtml, /Pixel LocalSend/);
  assert.match(startHtml, /Silver Otter/);
  assert.match(startHtml, /LocalSend/);
  assert.match(startHtml, /PairDrop/);
});

test("parseQrConnectPayload treats clean Connect tab Web Share URL as external_url while keeping jsQR ready", () => {
  const cleanWebUrl = "http://192.168.0.214:53320";
  const parsed = parseQrConnectPayload(cleanWebUrl);
  assert.deepEqual(parsed, { kind: "external_url", url: cleanWebUrl });
  assert.equal(typeof jsQR, "function");
});

test("Progress reports alone do not count as a snapshot change for screens that draw no progress", () => {
  const transfer = {
    transfer_id: "tx-1",
    peer_device_id: "peer-1",
    peer_display_name: "Pixel 9",
    direction: "Sending" as const,
    status: "InProgress" as const,
    active_transport: "Lan" as const,
    transport_status_text: "Direct LAN",
    bytes_transferred: 1_000,
    total_bytes: 50_000,
    smoothed_bytes_per_sec: 500,
    estimated_remaining_secs: 98,
    files_completed: 0,
    total_files: 1,
  };
  const base = makeMockSnapshot({ active_transfers: [transfer] });

  // What the app does on a progress report: new transfer list, every other field kept.
  const moved: CoreStateSnapshot = {
    ...base,
    active_transfers: [{ ...transfer, bytes_transferred: 9_000, smoothed_bytes_per_sec: 900 }],
  };
  assert.equal(differsOnlyInTransferProgress(base, moved), true);

  // Anything a screen can show must still count as a change.
  const finished: CoreStateSnapshot = { ...base, active_transfers: [{ ...transfer, status: "Completed" }] };
  assert.equal(differsOnlyInTransferProgress(base, finished), false);
  const started: CoreStateSnapshot = {
    ...base,
    active_transfers: [transfer, { ...transfer, transfer_id: "tx-2" }],
  };
  assert.equal(differsOnlyInTransferProgress(base, started), false);
  const removed: CoreStateSnapshot = { ...base, active_transfers: [] };
  assert.equal(differsOnlyInTransferProgress(base, removed), false);
  const staged: CoreStateSnapshot = { ...base, staged_send_items: [...base.staged_send_items] };
  assert.equal(differsOnlyInTransferProgress(base, staged), false);
  const timer: CoreStateSnapshot = { ...base, visibility_timer_remaining_secs: 42 };
  assert.equal(differsOnlyInTransferProgress(base, timer), false);
  // A full refresh from the core builds every field anew.
  assert.equal(differsOnlyInTransferProgress(base, makeMockSnapshot({ active_transfers: [transfer] })), false);
});

test("Basic view keeps everyday controls and leaves the advanced ones behind the option", () => {
  const withView = (showAdvanced: boolean) => makeScreenProps({}, { showAdvanced });

  // Settings: everyday pages are always in the menu; tools and tuning are advanced.
  const everyday = ["Receiving", "My devices", "Downloads", "Appearance", "Startup and tray", "About"];
  const advanced = ["Speed", "Clipboard sync", "Other apps", "Internet relay", "Network", "Security identity"];
  const basicSettings = renderToStaticMarkup(<UtilitiesScreen {...withView(false)} />);
  assert.match(basicSettings, /Show advanced options/);
  assert.deepEqual(menuLabels(basicSettings), everyday);
  const advancedSettings = renderToStaticMarkup(<UtilitiesScreen {...withView(true)} />);
  assert.deepEqual(menuLabels(advancedSettings), [...everyday, ...advanced]);
  assert.match(settingsPage("network"), /Check my network/);
  assert.match(settingsPage("network"), /Ports and firewall/);
  assert.match(settingsPage("identity"), /Create a new identity/);

  // A search finds an advanced page even in the basic view.
  const found = renderToStaticMarkup(<UtilitiesScreen {...withView(false)} searchQuery="firewall" />);
  assert.deepEqual(menuLabels(found), ["Network"]);
  assert.match(found, /Ports and firewall/);

  // Home: folder sync is advanced; visibility and auto-accept are not.
  const basicHome = renderToStaticMarkup(<StartScreen {...withView(false)} />);
  assert.match(basicHome, /aria-label="Visibility: /);
  assert.match(basicHome, /aria-label="Auto-accept: Ask every time"/);
  assert.doesNotMatch(renderToStaticMarkup(<StartScreen {...withView(false)} selectedPeerId="peer-1" />), /Sync a folder/);

  // Transfers: the files, the target and adding a device stay; speed details are advanced.
  const queue = { sections: { transfer: "queue" }, snapshot: makeMockSnapshot({ staged_send_items: [stagedFile] }) };
  const basicQueue = renderToStaticMarkup(<TransferScreen {...withView(false)} {...queue} />);
  assert.match(basicQueue, /Add by code or address/);
  const activePage = { sections: { transfer: "active" } };
  assert.doesNotMatch(renderToStaticMarkup(<TransferScreen {...withView(false)} {...activePage} />), /Change speed settings/);
  assert.match(renderToStaticMarkup(<TransferScreen {...withView(true)} {...activePage} />), /Change speed settings/);

  // Connect: pairing and the web link stay; group rooms are advanced.
  assert.deepEqual(menuLabels(renderToStaticMarkup(<CrossPlatformScreen {...withView(false)} />)), ["Web link", "Pair a device"]);
  assert.match(
    renderToStaticMarkup(<CrossPlatformScreen {...withView(false)} sections={{ connect: "web" }} />),
    /Ask me before a new visitor gets in/,
  );
});

test("Visibility offers every choice, and each one can be picked while the 10-minute timer runs", () => {
  const timed = makeMockSnapshot({ effective_visibility: "Everyone", visibility_timer_remaining_secs: 540 });
  assert.equal(currentVisibilityChoice(timed), "EveryoneTimed");
  const html = renderToStaticMarkup(
    <ReceiveChoices theme={resolveDesktopTheme("Light")} snapshot={timed} onDispatch={async () => true} />,
  );
  for (const label of ["Everyone nearby", "Everyone for 10 minutes", "Paired devices only", "Hidden"]) {
    assert.match(html, new RegExp(`role="radio"[^>]*>.*?${label}`));
  }
  assert.match(html, /9:00 left/);
  // One choice is marked for visibility and one for accepting files.
  assert.equal((html.match(/aria-checked="true"/g) ?? []).length, 2);

  // "Everyone" without a limit is a choice of its own, not the running timer.
  assert.deepEqual(visibilityOptions(timed).map((o) => visibilityCommand(o.value)), [
    { command: "set_visibility_mode", mode: "Everyone" },
    { command: "enable_everyone_for_ten_minutes" },
    { command: "set_visibility_mode", mode: "ContactsOnly" },
    { command: "set_visibility_mode", mode: "Hidden" },
  ]);
  const ended = makeMockSnapshot({ effective_visibility: "Hidden", visibility_timer_remaining_secs: 0 });
  assert.equal(currentVisibilityChoice(ended), "Hidden");
});

test("The menu, the view and the details are separate panes on every screen", () => {
  for (const Screen of [StartScreen, BrowseScreen, TransferScreen, CrossPlatformScreen, UtilitiesScreen]) {
    const html = renderToStaticMarkup(<Screen {...makeScreenProps()} />);
    assert.equal((html.match(/class="ns-pane ns-pane-menu"/g) ?? []).length, 1);
    assert.equal((html.match(/class="ns-pane ns-pane-view"/g) ?? []).length, 1);
  }
});

test("File actions carry names, in the list and in the details", () => {
  const file: DesktopFileEntry = {
    name: "notes.txt",
    path: "C:/Users/Alex/Downloads/notes.txt",
    size_bytes: 2_048,
    category: "Documents",
    modified_ms: 1_794_981_600_000,
    modified_display: "2026-11-18 06:00",
  };
  const html = renderToStaticMarkup(<BrowseScreen {...makeScreenProps({}, { downloads: [file] })} />);
  assert.match(html, /aria-label="Select notes\.txt"/);
  assert.match(html, /aria-label="Send notes\.txt"/);
  assert.match(html, />Safe Vault</);
  assert.match(html, />Trash</);

  const none = () => {};
  const details = renderToStaticMarkup(
    <FileDetails
      theme={resolveDesktopTheme("Light")}
      file={file}
      onClose={none}
      onOpen={none}
      onReveal={none}
      onSend={none}
      onShareToWeb={none}
      onVault={none}
      onTrash={none}
    />,
  );
  for (const name of ["Open", "Send to a device", "Show in folder", "Share as web link", "Move to Safe Vault", "Move to Trash"]) {
    assert.match(details, new RegExp(`>${name}<`));
  }
  assert.match(details, /aria-label="Close details"/);
});

test("The window has one page title, in the header, and screens never repeat it", () => {
  const app = renderToStaticMarkup(<NexSendDesktopApp initialSnapshot={makeMockSnapshot()} />);
  assert.equal((app.match(/<h1/g) ?? []).length, 1);
  assert.match(app, /<header class="ns-topbar">.*<h1 class="ns-page-title[ "].*<\/header>/s);
  for (const Screen of [StartScreen, BrowseScreen, TransferScreen, CrossPlatformScreen, UtilitiesScreen]) {
    assert.doesNotMatch(renderToStaticMarkup(<Screen {...makeScreenProps()} />), /<h1/);
  }
});

test("Settings are grouped lists, and a one-of-many choice marks the chosen option", () => {
  const html = settingsPage("appearance") + settingsPage("downloads");
  for (const heading of ["Appearance", "Downloads"]) {
    assert.match(html, new RegExp(`<h2 class="ns-view-title">${heading}</h2>`));
  }
  const theme = makeMockSnapshot().settings.theme;
  const modeLabel = theme === "System" ? "Auto" : theme;
  assert.match(html, new RegExp(`<button aria-pressed="true"[^>]*><svg.*?</svg>${modeLabel}</button>`));
  assert.equal((html.match(/class="ns-segmented"/g) ?? []).length, 2);
  // Exactly one option of each choice is on.
  for (const group of html.split('class="ns-segmented"').slice(1)) {
    const options = group.slice(0, group.indexOf("</div>"));
    assert.equal((options.match(/aria-pressed="true"/g) ?? []).length, 1);
  }
});

test("Appearance offers a mode, four surface palettes and six accents, and marks the chosen ones", () => {
  const base = makeMockSnapshot();
  const html = settingsPage(
    "appearance",
    makeScreenProps({ settings: { ...base.settings, theme: "Dark", ui_skin: "sage", ui_accent: "azure" } }),
  );
  for (const mode of ["Light", "Dark", "Auto"]) {
    assert.match(html, new RegExp(`<button aria-pressed="(true|false)"[^>]*>(<svg.*?</svg>)?${mode}</button>`));
  }
  assert.match(html, /<button aria-pressed="true"[^>]*><svg.*?<\/svg>Dark<\/button>/);

  const skins = html.slice(html.indexOf('class="ns-skins"'), html.indexOf('class="ns-accents"'));
  assert.equal((skins.match(/<button/g) ?? []).length, 4);
  assert.equal((skins.match(/aria-pressed="true"/g) ?? []).length, 1);
  assert.match(skins, /class="ns-skin is-on" aria-pressed="true" aria-label="Sage theme"/);
  for (const name of ["Paper", "Mist", "Sage", "Snow"]) {
    assert.match(skins, new RegExp(`aria-label="${name} theme"`));
  }

  const accents = html.slice(html.indexOf('class="ns-accents"'));
  const accentRow = accents.slice(0, accents.indexOf("</div>"));
  assert.equal((accentRow.match(/<button/g) ?? []).length, 6);
  assert.equal((accentRow.match(/aria-pressed="true"/g) ?? []).length, 1);
  assert.match(accentRow, /class="ns-accent-dot is-on" aria-pressed="true" aria-label="Azure accent"/);
  for (const name of ["Claret", "Ochre", "Pine", "Azure", "Iris", "Mulberry"]) {
    assert.match(accentRow, new RegExp(`aria-label="${name} accent"`));
  }

  // Settings from before these choices existed show the defaults.
  const legacy = settingsPage("appearance");
  assert.match(legacy, /class="ns-skin is-on" aria-pressed="true" aria-label="Paper theme"/);
  assert.match(legacy, /class="ns-accent-dot is-on" aria-pressed="true" aria-label="Claret accent"/);
});

test("The shell paints in the chosen palette and accent", () => {
  const base = makeMockSnapshot();
  const html = renderToStaticMarkup(
    <NexSendDesktopApp
      initialSnapshot={makeMockSnapshot({
        settings: { ...base.settings, theme: "Light", ui_skin: "mist", ui_accent: "pine" },
      })}
    />,
  );
  assert.match(html, /--ns-page:#E9ECF0/);
  assert.match(html, /--ns-accent:#2F6B52/);
  assert.doesNotMatch(html, /163, 66, 63/);
});

test("Devices and files are drawn as what they are, from their form, platform or name", () => {
  assert.equal(deviceKindOf("Android", "Living room", "Tv"), "Tv");
  assert.equal(deviceKindOf("Android", "Galaxy Tab S9", "Phone"), "Tablet");
  assert.equal(deviceKindOf("Ios", "Nadia's iPhone", "Phone"), "IPhone");
  assert.equal(deviceKindOf("MacOs", "MacBook Pro", "Desktop"), "Laptop");
  assert.equal(deviceKindOf("Windows", "Studio PC", "Desktop"), "Desktop");
  assert.equal(deviceKindOf("Browser", "Purple Otter", "Browser"), "Browser");

  assert.equal(fileKindOf("IMG_1.HEIC"), "Photo");
  assert.equal(fileKindOf("backup.tar.gz"), "Archive");
  assert.equal(fileKindOf("Holiday photos", "Directory"), "Folder");
  assert.equal(fileKindOf("notes"), "Page");
});

test("About shows the version, the licence and where the source code is", () => {
  const html = renderToStaticMarkup(<UtilitiesScreen {...makeScreenProps()} sections={{ utilities: "about" }} />);
  assert.match(html, new RegExp(`Version ${pkg.version.replaceAll(".", "\\.")}`));
  assert.match(html, /MIT License/);
  assert.match(html, /https:\/\/github\.com\/MoshiNop\/NexSend"/);
  assert.match(html, /BLAKE3/);
});

test("Every empty page has a picture of its own", () => {
  const empty = { active_transfers: [], staged_send_items: [], history: [] };
  const pictureOf = (section: string) => {
    const props = makeScreenProps();
    const html = renderToStaticMarkup(
      <TransferScreen {...props} snapshot={{ ...props.snapshot, ...empty }} sections={{ transfer: section }} />,
    );
    return /data-object="(\w+)"/.exec(html)?.[1];
  };
  assert.deepEqual(["active", "queue", "all"].map(pictureOf), ["progress", "send", "history"]);
});

test("Devices are drawn as pictures, never as emoji", () => {
  const html = renderToStaticMarkup(<StartScreen {...makeScreenProps()} />);
  assert.doesNotMatch(html, /\p{Extended_Pictographic}/u);
  assert.match(html, /Nearby devices/);
});

test("The transfer dial lights its ticks in step with the percentage and marks the leading one", () => {
  const theme = resolveDesktopTheme("Light");
  const half = renderToStaticMarkup(<TransferDial percent={50} caption="In progress" theme={theme} />);
  assert.equal((half.match(/<line /g) ?? []).length, 72);
  assert.equal((half.match(/class="is-on/g) ?? []).length, 36);
  assert.equal((half.match(/class="is-on is-head"/g) ?? []).length, 1);
  assert.match(half, /aria-label="50 percent complete"/);
  assert.match(half, /In progress/);

  const empty = renderToStaticMarkup(<TransferDial percent={-5} caption="Queued" theme={theme} />);
  assert.equal((empty.match(/class="is-on/g) ?? []).length, 0);
  assert.match(empty, /aria-label="0 percent complete"/);

  // A finished transfer lights every tick and has no leading tick left to mark.
  const done = renderToStaticMarkup(<TransferDial percent={140} caption="Completed" theme={theme} />);
  assert.equal((done.match(/class="is-on"/g) ?? []).length, 72);
  assert.doesNotMatch(done, /is-head/);
  assert.match(done, /aria-label="100 percent complete"/);
});

test("Files shows disk use as one figure, a labelled bar and the free space", () => {
  const html = renderToStaticMarkup(<BrowseScreen {...makeScreenProps()} />);
  assert.match(html, /role="img" aria-label="\d+ percent of the disk is used"/);
  assert.match(html, /\d+% used/);
  assert.match(html, /title="Other files"/);
  assert.match(html, /200 GB free of 500 GB/);
  assert.match(html, /Clean up 128 MB/);
});
