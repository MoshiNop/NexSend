import React, { useEffect, useState } from "react";
import { AutostartStatus, RelayConnectionStatus, ThemePreference, desktopApi, isTauriRuntime } from "../../bridge";
import {
  UI,
  UI_ACCENTS,
  UI_SKINS,
  formatBytes,
  microLabel,
  normalizeUiAccent,
  normalizeUiSkin,
} from "../../theme";
import { bytesPerSecToMbpsInput, mbpsInputToBytesPerSec, resolveLivePeerStatus } from "../../utils/transferHelpers";
import {
  LucideArrowDownLeft,
  LucideCheck,
  LucideChevronRight,
  LucideClipboardPaste,
  LucideCompass,
  LucideEye,
  LucideFolder,
  LucideFolderOpen,
  LucideGlobe,
  LucideKeyRound,
  LucideMonitor,
  LucidePencil,
  LucideShieldCheck,
  LucideSlidersHorizontal,
  LucideSun,
  LucideTabletSmartphone,
  LucideTrash2,
  LucideUserRound,
  LucideZap,
} from "../LucideIcons";
import { DeviceAvatar, NexSendLogoMark } from "../ShowcaseArtwork";
import {
  AUTO_ACCEPT_OPTIONS,
  ChoiceMenu,
  ChoiceOption,
  EmptyState,
  PaneMenu,
  ScreenSharedProps,
  StatusChip,
  SwitchToggle,
  TrustMenu,
  ViewHeader,
  btnStyle,
  clampLines,
  countOf,
  currentVisibilityChoice,
  iconBtnStyle,
  platformLabel,
  trustLabel,
  visibilityCommand,
  visibilityOptions,
} from "./shared";

export type SettingsSection =
  | "receiving"
  | "devices"
  | "downloads"
  | "appearance"
  | "window"
  | "speed"
  | "clipboard"
  | "apps"
  | "relay"
  | "network"
  | "identity"
  | "about";

/** The menu of the Settings screen. `words` is what a search for the section can also match. */
const SECTIONS: readonly {
  id: SettingsSection;
  label: string;
  icon: React.ReactNode;
  advanced?: boolean;
  words: string;
}[] = [
  { id: "receiving", label: "Receiving", icon: <LucideArrowDownLeft size={17} />, words: "name visibility hidden visible everyone auto accept ask notifications size limit 10 minutes" },
  { id: "devices", label: "My devices", icon: <LucideTabletSmartphone size={17} />, words: "paired trust block unblock" },
  { id: "downloads", label: "Downloads", icon: <LucideFolder size={17} />, words: "folder save location duplicate rename overwrite replace clean unfinished sender subfolder" },
  { id: "appearance", label: "Appearance", icon: <LucideSun size={17} />, words: "dark light mode theme palette accent color motion animation" },
  { id: "window", label: "Startup and tray", icon: <LucideMonitor size={17} />, words: "autostart windows login minimized close background" },
  { id: "speed", label: "Speed", icon: <LucideZap size={17} />, advanced: true, words: "bandwidth limit upload download boost encryption" },
  { id: "clipboard", label: "Clipboard sync", icon: <LucideClipboardPaste size={17} />, advanced: true, words: "copy paste text" },
  { id: "apps", label: "Other apps", icon: <LucideUserRound size={17} />, advanced: true, words: "localsend pairdrop compatibility pin" },
  { id: "relay", label: "Internet relay", icon: <LucideGlobe size={17} />, advanced: true, words: "server remote over the internet" },
  { id: "network", label: "Network", icon: <LucideSlidersHorizontal size={17} />, advanced: true, words: "port firewall lan diagnostics ip multicast vpn" },
  { id: "identity", label: "Security identity", icon: <LucideKeyRound size={17} />, advanced: true, words: "key regenerate id" },
  { id: "about", label: "About", icon: <LucideShieldCheck size={17} />, words: "version nexsend encryption" },
];

const SIZE_LIMITS: readonly ChoiceOption<string>[] = [
  { value: "100", label: "100 MB" },
  { value: "500", label: "500 MB" },
  { value: "2048", label: "2 GB" },
  { value: "10240", label: "10 GB" },
  { value: "102400", label: "100 GB" },
];

/** How far the connection to the relay server got, next to the address it belongs to. */
function RelayStatusLine({
  theme,
  status,
}: {
  theme: ScreenSharedProps["theme"];
  status: RelayConnectionStatus | null | undefined;
}) {
  const phase = status?.phase ?? "off";
  const text = {
    off: "",
    connecting: "Connecting to the relay\u2026",
    connected: "Connected to the relay",
    failed: status?.reason || "The relay server could not be reached.",
  }[phase];
  return (
    <span
      role="status"
      style={{ fontSize: 12.5, lineHeight: 1.4, color: phase === "failed" ? theme.dangerText : theme.textMuted }}
    >
      {text}
    </span>
  );
}

export function UtilitiesScreen(p: ScreenSharedProps) {
  const { theme, snapshot } = p;
  // Mode, surface palette and accent: the three appearance choices.
  const modes: readonly (readonly [ThemePreference, string])[] = [
    ["Light", "Light"],
    ["Dark", "Dark"],
    ["System", "Auto"],
  ];
  const activeSkin = normalizeUiSkin(snapshot.settings.ui_skin);
  const activeAccent = normalizeUiAccent(snapshot.settings.ui_accent);
  const [confirmRegenId, setConfirmRegenId] = useState(false);
  const [confirmBlockPeerId, setConfirmBlockPeerId] = useState<string | null>(null);
  const [uploadLimitMbps, setUploadLimitMbps] = useState(() =>
    bytesPerSecToMbpsInput(snapshot.settings.max_upload_bytes_per_sec),
  );
  const [downloadLimitMbps, setDownloadLimitMbps] = useState(() =>
    bytesPerSecToMbpsInput(snapshot.settings.max_download_bytes_per_sec),
  );
  const [relayUrlInput, setRelayUrlInput] = useState(
    () => snapshot.settings.relay_server_url ?? "",
  );
  const [lsPinInput, setLsPinInput] = useState(
    () => snapshot.settings.localsend_pin ?? "",
  );
  const [requireIncomingLsPin, setRequireIncomingLsPin] = useState(
    () => Boolean(snapshot.settings.localsend_pin),
  );
  const [showLsPin, setShowLsPin] = useState(false);

  useEffect(() => {
    setUploadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_upload_bytes_per_sec));
    setDownloadLimitMbps(bytesPerSecToMbpsInput(snapshot.settings.max_download_bytes_per_sec));
  }, [snapshot.settings.max_upload_bytes_per_sec, snapshot.settings.max_download_bytes_per_sec]);

  useEffect(() => {
    setRelayUrlInput(snapshot.settings.relay_server_url ?? "");
  }, [snapshot.settings.relay_server_url]);

  useEffect(() => {
    setLsPinInput(snapshot.settings.localsend_pin ?? "");
    if (snapshot.settings.localsend_pin) {
      setRequireIncomingLsPin(true);
    }
  }, [snapshot.settings.localsend_pin]);
  const [autostart, setAutostart] = useState<AutostartStatus | null>(null);
  const [clearingDevices, setClearingDevices] = useState(false);

  const saveRules = snapshot.settings.save_rules;
  const q = p.searchQuery.trim().toLowerCase();
  const relayDirty = relayUrlInput.trim() !== (snapshot.settings.relay_server_url ?? "").trim();
  const nearbyById = new Map(snapshot.nearby_devices.map((d) => [d.profile.device_id, d]));
  const filteredPeers = (snapshot.trusted_devices ?? []).filter((rec) => {
    if (!q) return true;
    return (
      rec.profile.display_name.toLowerCase().includes(q) ||
      rec.profile.platform.toLowerCase().includes(q) ||
      trustLabel(rec.trust_level).toLowerCase().includes(q) ||
      rec.profile.device_id.toLowerCase().includes(q)
    );
  });

  // A search looks through every section, the advanced ones too.
  const matching = q
    ? SECTIONS.filter(
        (s) => s.label.toLowerCase().includes(q) || s.words.includes(q) || (s.id === "devices" && filteredPeers.length > 0),
      )
    : SECTIONS.filter((s) => p.showAdvanced || !s.advanced || s.id === p.sections.utilities);
  const shownSections = matching.length > 0 ? matching : SECTIONS.filter((s) => p.showAdvanced || !s.advanced);
  const wanted = p.sections.utilities as SettingsSection | undefined;
  const section: SettingsSection = shownSections.find((s) => s.id === wanted)?.id ?? shownSections[0].id;
  // The search that led here is for the menu; the list of devices narrows only when it matches one.
  const listedPeers = filteredPeers.length > 0 ? filteredPeers : snapshot.trusted_devices ?? [];

  // Your own devices and the blocked ones are not cleared together with the rest.
  const clearable = (snapshot.trusted_devices ?? []).filter(
    (rec) => rec.trust_level !== "MyDevice" && rec.trust_level !== "Blocked",
  );
  const clearDevices = (include_paired: boolean) => {
    setClearingDevices(false);
    void p.onDispatch({ command: "clear_known_devices", include_paired });
  };

  useEffect(() => {
    if (section !== "window" || !isTauriRuntime()) return;
    let live = true;
    desktopApi
      .getAutostart()
      .then((status) => {
        if (live) setAutostart(status);
      })
      .catch(() => {});
    return () => {
      live = false;
    };
  }, [section]);

  const changeAutostart = async (enabled: boolean, minimized: boolean) => {
    const before = autostart;
    setAutostart({ enabled, minimized });
    try {
      setAutostart(await desktopApi.setAutostart(enabled, minimized));
    } catch (err) {
      setAutostart(before);
      p.onNotify(err instanceof Error ? err.message : String(err));
    }
  };

  const pendingUpBytes = mbpsInputToBytesPerSec(uploadLimitMbps);
  const pendingDownBytes = mbpsInputToBytesPerSec(downloadLimitMbps);
  const limitsDirty =
    pendingUpBytes !== (snapshot.settings.max_upload_bytes_per_sec ?? 0) ||
    pendingDownBytes !== (snapshot.settings.max_download_bytes_per_sec ?? 0);

  const fieldStyle: React.CSSProperties = {
    minHeight: 40,
    borderRadius: UI.radiusControl,
    border: `1px solid ${theme.outline}`,
    background: theme.bgCard,
    color: theme.textPrimary,
    padding: "0 14px",
    fontSize: 13.5,
    fontWeight: 400,
    minWidth: 0,
  };
  const rowTitle: React.CSSProperties = { fontSize: 13.5, fontWeight: 500, color: theme.textPrimary };
  const rowHint: React.CSSProperties = { fontSize: 12.5, fontWeight: 400, color: theme.textMuted, marginTop: 2, lineHeight: 1.45 };

  /** A set of choices where exactly one is on: joined buttons, the chosen one filled. */
  const segmented = <T extends string>(
    options: readonly (readonly [T, string])[],
    current: T,
    onPick: (value: T) => void,
  ) => (
    <div
      className="ns-segmented"
      style={
        {
          "--ns-seg-n": options.length,
          "--ns-seg-i": Math.max(0, options.findIndex(([value]) => value === current)),
        } as React.CSSProperties
      }
    >
      <span className="ns-segmented-thumb" aria-hidden="true" />
      {options.map(([value, label]) => {
        const active = current === value;
        return (
          <button key={value} aria-pressed={active} onClick={() => onPick(value)}>
            {active && <LucideCheck size={13} />}
            {label}
          </button>
        );
      })}
    </div>
  );


  const linkRow = (icon: React.ReactNode, title: string, hint: React.ReactNode, onClick: () => void) => (
    <button type="button" className="ns-row ns-row-hover ns-row-btn" onClick={onClick}>
      <span aria-hidden="true" style={{ color: theme.textMuted, display: "inline-flex" }}>{icon}</span>
      <span style={{ flex: 1, minWidth: 0 }}>
        <span style={{ display: "block", ...rowTitle }}>{title}</span>
        <span style={{ display: "block", ...rowHint }}>{hint}</span>
      </span>
      <LucideChevronRight size={18} color={theme.textMuted} />
    </button>
  );

  const sizeLimit = String(snapshot.settings.auto_accept_max_size_mb ?? 2048);
  const sizeOptions = SIZE_LIMITS.some((option) => option.value === sizeLimit)
    ? SIZE_LIMITS
    : [...SIZE_LIMITS, { value: sizeLimit, label: `${sizeLimit} MB` }];

  const views: Record<SettingsSection, { hint?: string; body: () => React.ReactNode }> = {
    receiving: {
      hint: "Who can find this computer, and what happens when files arrive.",
      body: () => (
        <>
          <div className="ns-list">
            {linkRow(<LucidePencil size={18} />, "Device name", snapshot.local_profile.display_name, () =>
              p.onOpenModal({ type: "alias_edit", currentAlias: snapshot.local_profile.display_name }),
            )}
            <ChoiceMenu
              theme={theme}
              row
              label="Visibility"
              icon={<LucideEye size={18} />}
              options={visibilityOptions(snapshot)}
              value={currentVisibilityChoice(snapshot)}
              onPick={(choice) => void p.onDispatch(visibilityCommand(choice))}
            />
            <ChoiceMenu
              theme={theme}
              row
              label="Auto-accept"
              icon={<LucideShieldCheck size={18} />}
              options={AUTO_ACCEPT_OPTIONS}
              value={snapshot.settings.quick_save_mode}
              onPick={(mode) => void p.onDispatch({ command: "set_quick_save_mode", mode })}
            />
            {snapshot.settings.quick_save_mode !== "Off" && (
              <ChoiceMenu
                theme={theme}
                row
                label="Always ask above"
                options={sizeOptions}
                value={sizeLimit}
                onPick={(limit) => void p.onUpdateDesktopOptions?.({ autoAcceptMaxSizeMb: Number(limit) })}
              />
            )}
          </div>
          <div className="ns-list">
            <SwitchToggle
              theme={theme}
              label="Notifications"
              hint="Tell me about files and requests while the window is in the background"
              checked={snapshot.settings.enable_notifications ?? true}
              onChange={(checked) => void p.onUpdateDesktopOptions?.({ enableNotifications: checked })}
            />
          </div>
        </>
      ),
    },
    devices: {
      hint: "Devices this app has met. It remembers the last 100; your own devices do not count and are never forgotten. They can share the clipboard and keep files waiting for each other.",
      body: () =>
        listedPeers.length === 0 ? (
          <EmptyState
            theme={theme}
            title="No paired devices yet"
            actions={
              <button className="ns-pressable" style={btnStyle(theme, "primary")} onClick={() => p.onNavigateTab("connect", "pair")}>
                Pair a device
              </button>
            }
          >
            Pair a device to find it in paired-only mode and to receive its files without asking.
          </EmptyState>
        ) : (
          <>
            {clearable.length > 0 && (
              <div style={{ display: "flex", flexWrap: "wrap", alignItems: "center", justifyContent: "flex-end", gap: 8 }}>
                {clearingDevices ? (
                  <>
                    <span style={{ ...rowHint, flex: "1 1 220px" }}>
                      Forget which devices? Your own and blocked devices stay either way.
                    </span>
                    {clearable.some((rec) => rec.trust_level === "Unknown" && !rec.is_favorite) && (
                      <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => clearDevices(false)}>
                        Not paired
                      </button>
                    )}
                    {clearable.some((rec) => rec.trust_level !== "Unknown" || rec.is_favorite) && (
                      <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => clearDevices(true)}>
                        {clearable.some((rec) => rec.trust_level === "Unknown" && !rec.is_favorite)
                          ? "Paired and favorites too"
                          : "Paired and favorites"}
                      </button>
                    )}
                    <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => setClearingDevices(false)}>
                      Keep
                    </button>
                  </>
                ) : (
                  <button className="ns-pressable" style={btnStyle(theme, "danger")} onClick={() => setClearingDevices(true)}>
                    Clear devices
                  </button>
                )}
              </div>
            )}
            <div className="ns-list">
              {listedPeers.map((rec) => {
                const id = rec.profile.device_id;
                const live = resolveLivePeerStatus(nearbyById.get(id));
                return (
                  <div key={id} className="ns-row" style={{ flexWrap: "wrap", rowGap: 8 }}>
                    <DeviceAvatar platform={rec.profile.platform} seed={rec.profile.display_name} theme={theme} size={40} />
                    <div style={{ minWidth: 0, flex: "1 1 160px" }}>
                      <div style={{ ...rowTitle, ...clampLines(2) }}>{rec.profile.display_name}</div>
                      <div style={rowHint}>
                        {platformLabel(rec.profile.platform)}
                        {rec.trust_level !== "Blocked" ? ` · ${live.isOnline ? "Online" : "Offline"}` : ""}
                        {p.showAdvanced ? ` · ${id.slice(0, 12)}` : ""}
                      </div>
                    </div>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => {
                        p.setSelectedPeerId(id);
                        p.onNavigateTab("start");
                      }}
                    >
                      Open
                    </button>
                    <TrustMenu theme={theme} deviceId={id} trust={rec.trust_level} onDispatch={p.onDispatch} />
                    {rec.trust_level !== "MyDevice" && (
                      <button
                        type="button"
                        className="ns-pressable ns-icon-btn"
                        style={iconBtnStyle(theme)}
                        aria-label={`Forget ${rec.profile.display_name}`}
                        title="Forget this device"
                        onClick={() => void p.onDispatch({ command: "remove_trust_record", device_id: id })}
                      >
                        <LucideTrash2 size={17} color={theme.dangerText} />
                      </button>
                    )}
                  </div>
                );
              })}
          </div>
          </>
        ),
    },
    downloads: {
      hint: "Where received files are saved, and how they are sorted.",
      body: () => (
        <div className="ns-list">
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ display: "flex", alignItems: "center", gap: 12, minWidth: 0, flex: "1 1 200px" }}>
                  <LucideFolderOpen size={19} color={theme.textMuted} />
                  <span style={{ ...rowTitle, wordBreak: "break-all" }}>{saveRules.default_download_dir}</span>
                </div>
                <button className="ns-pressable" style={btnStyle(theme, "soft")} onClick={p.onPickDownloadFolder}>
                  Change folder
                </button>
              </div>
              <SwitchToggle
                theme={theme}
                label="Photos in their own Pictures folder"
                checked={saveRules.route_images_to_pictures}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_images_to_pictures: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Videos in their own Videos folder"
                checked={saveRules.route_videos_to_videos}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_videos_to_videos: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Documents in their own Documents folder"
                checked={saveRules.route_documents_to_documents}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_documents_to_documents: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="Music in its own Music folder"
                checked={saveRules.route_audio_to_music}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, route_audio_to_music: checked })}
              />
              <SwitchToggle
                theme={theme}
                label="A folder for each sender"
                checked={saveRules.create_per_sender_subfolder}
                onChange={(checked) => void p.onUpdateSaveRules({ ...saveRules, create_per_sender_subfolder: checked })}
              />
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={rowTitle}>When a file already exists</div>
                {segmented(
                  [
                    ["Rename", "Keep both"],
                    ["Overwrite", "Replace"],
                    ["SkipIdentical", "Skip if identical"],
                  ] as const,
                  (snapshot.settings.conflict_resolution_policy ?? "Rename") as "Rename" | "Overwrite" | "SkipIdentical",
                  (policy) => void p.onDispatch({ command: "set_conflict_resolution_policy", policy }),
                )}
              </div>
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ minWidth: 0, flex: "1 1 200px" }}>
                  <div style={rowTitle}>Remove unfinished files</div>
                  <div style={rowHint}>
                    What interrupted transfers left behind
                    {p.storageReport?.part_files_bytes
                      ? ` (${formatBytes(p.storageReport.part_files_bytes)})`
                      : ""}
                  </div>
                </div>
                <button className="ns-pressable" style={btnStyle(theme, "text")} onClick={() => void p.onCleanTempFiles()}>
                  Remove
                </button>
              </div>
        </div>
      ),
    },
    appearance: {
      body: () => (
        <div className="ns-list">
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={rowTitle}>Mode</div>
                {segmented(modes, snapshot.settings.theme, (t) =>
                  void p.onDispatch({ command: "set_theme_preference", theme: t }),
                )}
              </div>
              <div className="ns-row" style={{ flexDirection: "column", alignItems: "stretch", gap: 12 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
                  <div style={rowTitle}>Theme</div>
                  <span style={microLabel(theme.textMuted)}>
                    {UI_SKINS.find((skin) => skin.id === activeSkin)?.label}
                  </span>
                </div>
                <div className="ns-skins" role="group" aria-label="Theme">
                  {UI_SKINS.map((skin) => {
                    const surface = theme.isDark ? skin.dark : skin.light;
                    const active = skin.id === activeSkin;
                    return (
                      <button
                        key={skin.id}
                        type="button"
                        className={active ? "ns-skin is-on" : "ns-skin"}
                        aria-pressed={active}
                        aria-label={`${skin.label} theme`}
                        onClick={() => void p.onDispatch({ command: "set_appearance", skin: skin.id })}
                      >
                        <i style={{ background: `linear-gradient(135deg, ${surface.wash} 0%, ${surface.canvas} 100%)` }} aria-hidden="true">
                          <b style={{ background: surface.card }} />
                          <u style={{ background: theme.accentSolid }} />
                        </i>
                        <span>{skin.label}</span>
                      </button>
                    );
                  })}
                </div>
              </div>
              <div className="ns-row" style={{ flexDirection: "column", alignItems: "stretch", gap: 12 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
                  <div style={rowTitle}>Accent</div>
                  <span style={microLabel(theme.textMuted)}>
                    {UI_ACCENTS.find((accent) => accent.id === activeAccent)?.label}
                  </span>
                </div>
                <div className="ns-accents" role="group" aria-label="Accent">
                  {UI_ACCENTS.map((accent) => {
                    const active = accent.id === activeAccent;
                    return (
                      <button
                        key={accent.id}
                        type="button"
                        className={active ? "ns-accent-dot is-on" : "ns-accent-dot"}
                        aria-pressed={active}
                        aria-label={`${accent.label} accent`}
                        title={accent.label}
                        style={
                          {
                            "--ns-dot": theme.isDark ? accent.dark : accent.light,
                            color: theme.onAccent,
                          } as React.CSSProperties
                        }
                        onClick={() => void p.onDispatch({ command: "set_appearance", accent: accent.id })}
                      >
                        <LucideCheck size={16} />
                      </button>
                    );
                  })}
                </div>
              </div>
              <SwitchToggle
                theme={theme}
                checked={p.reduceMotion}
                onChange={p.onSetReduceMotion}
                label="Reduce motion"
                hint="Turn off interface animations"
              />
        </div>
      ),
    },
    window: {
      hint: "Keep NexSend ready in the background, so other devices can always reach this computer.",
      body: () => (
        <div className="ns-list">
          <SwitchToggle
            theme={theme}
            label="Start when I sign in"
            checked={autostart?.enabled ?? false}
            onChange={(checked) => void changeAutostart(checked, autostart?.minimized ?? true)}
          />
          {autostart?.enabled && (
            <SwitchToggle
              theme={theme}
              label="Start without a window"
              hint="NexSend waits in the tray until you open it"
              checked={autostart.minimized}
              onChange={(checked) => void changeAutostart(true, checked)}
            />
          )}
          <SwitchToggle
            theme={theme}
            label="Keep running when I close the window"
            hint="NexSend stays in the tray and can still receive. When this is off, closing quits it, unless the web link is on; it asks first while files are moving."
            checked={snapshot.settings.close_to_tray ?? true}
            onChange={(checked) => void p.onUpdateDesktopOptions?.({ closeToTray: checked })}
          />
        </div>
      ),
    },
    speed: {
      body: () => (
        <div className="ns-list">
                <SwitchToggle
                  theme={theme}
                  label="Speed Boost"
                  hint="Sends in larger pieces (1 MiB instead of 64 KiB). Turn off on a weak connection."
                  checked={snapshot.settings.speed_boost_enabled}
                  onChange={(checked) =>
                    void p.onDispatch({
                      command: "set_transfer_options",
                      speed_boost_enabled: checked,
                      auto_close_when_done: snapshot.settings.auto_close_when_done,
                    })
                  }
                />

                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    void p.onUpdateBandwidthLimits(pendingUpBytes, pendingDownBytes);
                  }}
                  style={{ padding: "14px 16px", display: "grid", gap: 12 }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline", gap: 8, flexWrap: "wrap" }}>
                    <div style={rowTitle}>Speed limits</div>
                    <span style={{ ...rowHint, marginTop: 0 }}>Empty means no limit</span>
                  </div>
                  <div className="ns-split-2col">
                    <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                      <span>Upload (MB/s)</span>
                      <input
                        type="number"
                        min="0"
                        step="0.5"
                        className="ns-input"
                        aria-label="Max Upload MB/s"
                        placeholder="No limit"
                        value={uploadLimitMbps}
                        onChange={(e) => setUploadLimitMbps(e.target.value)}
                        style={fieldStyle}
                      />
                    </label>
                    <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                      <span>Download (MB/s)</span>
                      <input
                        type="number"
                        min="0"
                        step="0.5"
                        className="ns-input"
                        aria-label="Max Download MB/s"
                        placeholder="No limit"
                        value={downloadLimitMbps}
                        onChange={(e) => setDownloadLimitMbps(e.target.value)}
                        style={fieldStyle}
                      />
                    </label>
                  </div>
                  <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => {
                        setUploadLimitMbps("");
                        setDownloadLimitMbps("");
                        void p.onUpdateBandwidthLimits(0, 0);
                      }}
                    >
                      Remove limits
                    </button>
                    <button
                      type="submit"
                      className="ns-pressable"
                      style={btnStyle(theme, limitsDirty ? "primary" : "soft")}
                    >
                      {limitsDirty ? "Save limits" : "Saved"}
                    </button>
                  </div>
                </form>
        </div>
      ),
    },
    clipboard: {
      hint: "Text you copy on one of your own devices can be pasted on the others.",
      body: () => (
        <div className="ns-list">
          <SwitchToggle
            theme={theme}
            label="Share the clipboard between my devices"
            hint="Only devices marked as My device, encrypted, and text only"
            checked={Boolean(snapshot.settings.enable_clipboard_sync)}
            onChange={(checked) => void p.onDispatch({ command: "set_clipboard_sync_enabled", enabled: checked })}
          />
          <div className="ns-row" style={{ flexWrap: "wrap" }}>
            <span style={{ ...rowTitle, flex: "1 1 200px" }}>Send what I copied now</span>
            <button type="button" className="ns-pressable" style={btnStyle(theme, "soft")} onClick={() => void p.onPushClipboardNow?.()}>
              Send clipboard
            </button>
          </div>
        </div>
      ),
    },
    apps: {
      hint: "Share with people who use another app instead of NexSend.",
      body: () => (
        <div className="ns-list">
                <SwitchToggle
                  theme={theme}
                  label="LocalSend"
                  hint="Find and exchange files with devices that run LocalSend (port 53317)"
                  checked={Boolean(snapshot.settings.enable_localsend_compat)}
                  onChange={(checked) =>
                    void p.onDispatch({
                      command: "set_localsend_compat",
                      enabled: checked,
                      pin: requireIncomingLsPin ? lsPinInput.trim() || null : null,
                    })
                  }
                />

                {snapshot.settings.enable_localsend_compat && (
                  <SwitchToggle
                    theme={theme}
                    label="Ask LocalSend senders for a PIN"
                    hint="When a receiver asks for a PIN, you are asked to type it"
                    checked={requireIncomingLsPin || Boolean(snapshot.settings.localsend_pin)}
                    onChange={(checked) => {
                      setRequireIncomingLsPin(checked);
                      if (!checked) {
                        setLsPinInput("");
                        void p.onDispatch({
                          command: "set_localsend_compat",
                          enabled: true,
                          pin: null,
                        });
                      }
                    }}
                  />
                )}
                {snapshot.settings.enable_localsend_compat &&
                  (requireIncomingLsPin || Boolean(snapshot.settings.localsend_pin)) && (
                    <div className="ns-row" style={{ flexWrap: "wrap", gap: 8 }}>
                      <input
                        type={showLsPin ? "text" : "password"}
                        className="ns-input"
                        aria-label="Incoming LocalSend PIN"
                        placeholder="PIN"
                        value={lsPinInput}
                        onChange={(e) => setLsPinInput(e.target.value.slice(0, 32))}
                        style={{ ...fieldStyle, flex: "1 1 140px" }}
                      />
                      <button
                        type="button"
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "text"), minHeight: 40 }}
                        onClick={() => setShowLsPin((v) => !v)}
                      >
                        {showLsPin ? "Hide" : "Show"}
                      </button>
                      <button
                        type="button"
                        className="ns-pressable"
                        style={{ ...btnStyle(theme, "soft", !lsPinInput.trim()), minHeight: 40 }}
                        disabled={!lsPinInput.trim()}
                        onClick={() =>
                          void p.onDispatch({
                            command: "set_localsend_compat",
                            enabled: true,
                            pin: lsPinInput.trim() || null,
                          })
                        }
                      >
                        Save PIN
                      </button>
                    </div>
                  )}

                <SwitchToggle
                  theme={theme}
                  label="PairDrop"
                  hint={
                    snapshot.pairdrop_status?.connected
                      ? `Connected to ${snapshot.pairdrop_status.server_url}${
                          snapshot.pairdrop_status.display_name
                            ? ` as ${snapshot.pairdrop_status.display_name}`
                            : ""
                        }${
                          snapshot.pairdrop_status.public_room_id
                            ? `, room ${snapshot.pairdrop_status.public_room_id}`
                            : ""
                        }`
                      : "Exchange files and text with people who use the PairDrop website"
                  }
                  checked={Boolean(snapshot.settings.enable_pairdrop_compat)}
                  onChange={(checked) => {
                    void p.onDispatch({
                      command: "set_pairdrop_compat",
                      enabled: checked,
                      server_url: snapshot.settings.pairdrop_server_url ?? "https://pairdrop.net",
                    });
                    if (checked) {
                      p.onOpenModal({ type: "pairdrop_settings" });
                    }
                  }}
                />
                {snapshot.settings.enable_pairdrop_compat && (
                  <div className="ns-row" style={{ justifyContent: "flex-end", minHeight: 48 }}>
                    {snapshot.pairdrop_status?.connected &&
                      !snapshot.nearby_devices.some((d) => d.protocol_kind === "PairDrop") && (
                        <div style={{ ...rowHint, flex: 1 }}>
                          No PairDrop device found yet. Open the page on the other device. If it still
                          does not appear, pair it once with a 6-digit key in PairDrop settings.
                        </div>
                      )}
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => p.onOpenModal({ type: "pairdrop_settings" })}
                    >
                      PairDrop settings
                    </button>
                  </div>
                )}

                <SwitchToggle
                  theme={theme}
                  label="Quick Share"
                  hint="Find and exchange files with Android phones that use Quick Share"
                  checked={Boolean(snapshot.settings.enable_quickshare_compat)}
                  onChange={(checked) =>
                    void p.onDispatch({ command: "set_quickshare_compat", enabled: checked })
                  }
                />
                {snapshot.settings.enable_quickshare_compat && (
                  <div className="ns-row" style={{ justifyContent: "flex-end", minHeight: 48 }}>
                    <button
                      type="button"
                      className="ns-pressable"
                      style={btnStyle(theme, "text")}
                      onClick={() => {
                        void p.onDispatch({ command: "quickshare_show_qr" });
                        p.onOpenModal({ type: "quickshare_code" });
                      }}
                    >
                      Quick Share code
                    </button>
                  </div>
                )}
        </div>
      ),
    },
    relay: {
      body: () => (
        <div className="ns-list">
                <SwitchToggle
                  theme={theme}
                  label="Use a relay server"
                  hint="Reach your paired devices over the internet when they are on another network. The relay cannot read your files."
                  checked={Boolean(snapshot.settings.enable_internet_relay_opt_in)}
                  onChange={(checked) =>
                    void p.onUpdateRelayConfig?.(checked, relayUrlInput)
                  }
                />

                <form
                  onSubmit={(e) => {
                    e.preventDefault();
                    void p.onUpdateRelayConfig?.(
                      Boolean(snapshot.settings.enable_internet_relay_opt_in),
                      relayUrlInput,
                    );
                  }}
                  style={{ padding: "14px 16px", display: "grid", gap: 12 }}
                >
                  <label style={{ display: "grid", gap: 6, fontSize: 12.5, color: theme.textMuted, fontWeight: 500 }}>
                    <span>Relay server address</span>
                    <input
                      className="ns-input"
                      aria-label="Relay server URL"
                      placeholder="relay.example.com:53325"
                      value={relayUrlInput}
                      onChange={(e) => setRelayUrlInput(e.target.value)}
                      style={{ ...fieldStyle, borderColor: relayDirty ? theme.accentSolid : theme.outline }}
                    />
                  </label>
                  <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 12 }}>
                    <RelayStatusLine theme={theme} status={snapshot.relay_status} />
                    <button
                      type="submit"
                      className="ns-pressable"
                      style={btnStyle(theme, relayDirty ? "primary" : "soft")}
                    >
                      {relayDirty ? "Save address" : "Saved"}
                    </button>
                  </div>
                </form>
        </div>
      ),
    },
    network: {
      hint: "For when devices do not find each other.",
      body: () => (
        <div className="ns-list">
          {linkRow(
            <LucideCompass size={18} />,
            "Check my network",
            "Finds out what keeps other devices from reaching this one",
            p.onRunDiagnostics,
          )}
          {linkRow(
            <LucideSlidersHorizontal size={18} />,
            "Ports and firewall",
            `Ports ${snapshot.settings.discovery_port} and ${snapshot.settings.transfer_port}`,
            () => p.onOpenModal({ type: "lan_config" }),
          )}
        </div>
      ),
    },
    identity: {
      hint: "The key other devices recognize this computer by.",
      body: () => (
        <div className="ns-list">
              <div className="ns-row" style={{ justifyContent: "space-between", flexWrap: "wrap" }}>
                <div style={{ minWidth: 0 }}>
                  <div style={rowTitle}>Security identity</div>
                  <div style={{ ...rowHint, fontFamily: "var(--ns-mono)" }}>
                    {snapshot.local_profile.device_id.slice(0, 14)}…
                  </div>
                  <div style={rowHint}>A new identity makes this a new device to the others. You pair with them again.</div>
                </div>
                <div style={{ display: "flex", gap: 4 }}>
                  {confirmRegenId ? (
                    <>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "danger")}
                        onClick={() => {
                          setConfirmRegenId(false);
                          void p.onDispatch({ command: "regenerate_identity" });
                        }}
                      >
                        Create a new one
                      </button>
                      <button
                        className="ns-pressable"
                        style={btnStyle(theme, "text")}
                        onClick={() => setConfirmRegenId(false)}
                      >
                        Cancel
                      </button>
                    </>
                  ) : (
                    <button
                      className="ns-pressable"
                      style={{ ...btnStyle(theme, "text"), color: theme.dangerText }}
                      onClick={() => setConfirmRegenId(true)}
                    >
                      Create a new identity
                    </button>
                  )}
                </div>
              </div>
        </div>
      ),
    },
    about: {
      body: () => (
        <>
          <div style={{ display: "flex", alignItems: "center", gap: 16 }}>
            <NexSendLogoMark size={56} />
            <div>
              <div style={{ fontSize: 20, fontWeight: 500, letterSpacing: "-0.03em" }}>NexSend</div>
              <div style={rowHint}>Version 0.1.1</div>
            </div>
          </div>
          <div className="ns-list">
            <div className="ns-row">
              <div style={{ flex: 1, minWidth: 0 }}>
                <div style={rowTitle}>Encryption</div>
                <div style={rowHint}>Transfers between NexSend devices are encrypted end to end with ChaCha20-Poly1305</div>
              </div>
              <StatusChip theme={theme} tone="ok">Always on</StatusChip>
            </div>
            <div className="ns-row">
              <div style={{ flex: 1, minWidth: 0 }}>
                <div style={rowTitle}>Device identity</div>
                <div style={rowHint}>Ed25519 keys, kept on this computer. No account.</div>
              </div>
            </div>
          </div>
        </>
      ),
    },
  };

  const toItem = ({ id, label, icon }: (typeof SECTIONS)[number]) => ({
    id,
    label,
    icon,
    badge: id === "devices" ? snapshot.trusted_devices?.length : undefined,
  });
  const basic = shownSections.filter((s) => !s.advanced);
  const advanced = shownSections.filter((s) => s.advanced);

  return (
    <div className="ns-panes">
      <PaneMenu
        label="Settings"
        current={section}
        onPick={(id) => p.onNavigateTab("utilities", id)}
        groups={[
          ...(basic.length > 0 ? [{ items: basic.map(toItem) }] : []),
          ...(advanced.length > 0 ? [{ title: "Advanced", items: advanced.map(toItem) }] : []),
        ]}
        footer={
          <SwitchToggle theme={theme} checked={p.showAdvanced} onChange={p.onSetShowAdvanced} label="Show advanced options" />
        }
      />
      <section className="ns-pane ns-pane-view" aria-label="Settings">
        <div key={section} className="ns-view-body ns-view-narrow ns-reveal">
          <ViewHeader theme={theme} title={SECTIONS.find((s) => s.id === section)?.label} subtitle={views[section].hint} />
          {views[section].body()}
        </div>
      </section>
    </div>
  );
}
