//! Hardened CLI runner for `nexsend-core`: supports peer discovery, live LAN receive
//! with interactive pre-transfer SAS verification, file/folder & text send with progress,
//! persistent cryptographic identity, Browser Share hosting, and diagnostics.

use nexsend_core::diagnostics::{analyze_diagnostics, DiagnosticProbeInput};
use nexsend_core::discovery::{
    is_safe_local_interface, DiscoveredDevice, DiscoveryRegistry, NetworkInterfaceInfo,
    DEFAULT_TRANSFER_PORT,
};
use nexsend_core::folder_scanner::{guess_mime_type, scan_paths_for_transfer};
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{
    enumerate_os_network_interfaces, BeaconKind, UdpDiscoveryNode,
};
use nexsend_core::net_transport::{
    CompletedLanTransfer, OutgoingFileSpec, receive_once_over_lan, send_files_over_lan,
    send_text_over_lan,
};
use nexsend_core::net_web_share::BrowserShareHttpServer;
use nexsend_core::protocol::ReceiverDecisionChoice;
use nexsend_core::qr::QrMatrix;
use nexsend_core::settings::{supported_locales, AppSettings, QuickSaveMode};
use nexsend_core::transfer::TransferContentKind;
use nexsend_core::transport::TransportKind;
use nexsend_core::web_share::{BrowserShareStatus, BrowserSharedItem};
use nexsend_core::{CoreCommand, CoreEvent, NexSendCore};
use std::collections::{BTreeMap, HashMap};
use std::io::{self, BufRead, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener as StdTcpListener, TcpStream, UdpSocket};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;

static CLI_TX_SEQ: AtomicU64 = AtomicU64::new(1);

/// Set by `--trust-senders`: with `--yes`, a device whose pairing is auto-confirmed is also
/// saved as trusted. Trusted devices may run incremental folder sync against existing files.
static CLI_TRUST_PAIRED_DEVICES: AtomicBool = AtomicBool::new(false);

#[derive(Debug, Clone, PartialEq, Eq)]
struct CliParsed {
    command: String,
    positionals: Vec<String>,
    port: Option<u16>,
    dir: Option<PathBuf>,
    data_dir: Option<PathBuf>,
    pin: Option<String>,
    relay: Option<String>,
    code: Option<String>,
    auto_accept: bool,
    json_output: bool,
    timeout_secs: u64,
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn next_transfer_id(prefix: &str) -> String {
    let seq = CLI_TX_SEQ.fetch_add(1, Ordering::Relaxed);
    format!("{prefix}-{}-{seq}", now_ms())
}

fn detect_host_platform() -> DevicePlatform {
    if cfg!(target_os = "windows") {
        DevicePlatform::Windows
    } else if cfg!(target_os = "macos") {
        DevicePlatform::MacOs
    } else {
        DevicePlatform::Linux
    }
}

fn default_cli_data_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    if let Some(dir) = std::env::var_os("LOCALAPPDATA") {
        return PathBuf::from(dir).join("NexSend");
    }
    if let Some(xdg) = std::env::var_os("XDG_DATA_HOME") {
        return PathBuf::from(xdg).join("nexsend");
    }
    if let Some(home) = std::env::var_os("HOME").or_else(|| std::env::var_os("USERPROFILE")) {
        return PathBuf::from(home).join(".nexsend");
    }
    std::env::temp_dir().join("nexsend-cli")
}

fn detect_primary_lan_ip() -> String {
    let os_ifaces = enumerate_os_network_interfaces();
    // When internet routing exists, prefer the safe local interface matching the OS default route.
    if let Ok(udp) = std::net::UdpSocket::bind("0.0.0.0:0") {
        if udp.connect("8.8.8.8:80").is_ok() {
            if let Ok(local) = udp.local_addr() {
                let routed_ip = local.ip().to_string();
                if os_ifaces
                    .iter()
                    .any(|i| i.ip_address == routed_ip && is_safe_local_interface(i))
                {
                    return routed_ip;
                }
            }
        }
    }
    // Offline Wi-Fi router / local SoftAP hotspot fallback: pick the first safe physical interface.
    if let Some(safe) = os_ifaces.iter().find(|i| is_safe_local_interface(i)) {
        return safe.ip_address.clone();
    }
    if let Some(any_up) = os_ifaces
        .iter()
        .find(|i| i.is_up && !i.is_loopback && !i.ip_address.is_empty())
    {
        return any_up.ip_address.clone();
    }
    "127.0.0.1".to_string()
}

fn format_human_bytes(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    const MB: f64 = KB * 1024.0;
    const GB: f64 = MB * 1024.0;
    let b = bytes as f64;
    if bytes < 1024 {
        format!("{bytes} B")
    } else if b < MB {
        format!("{:.1} KB", b / KB)
    } else if b < GB {
        format!("{:.1} MB", b / MB)
    } else {
        format!("{:.2} GB", b / GB)
    }
}

fn render_terminal_qr(payload: &str) -> Option<String> {
    let qr = QrMatrix::encode_text(payload).ok()?;
    let size = qr.size;
    // Include a 1-module quiet zone around the QR matrix using half-block glyphs.
    let quiet = 1usize;
    let total = size + quiet * 2;
    let is_dark = |r: usize, c: usize| -> bool {
        if r < quiet || c < quiet || r >= size + quiet || c >= size + quiet {
            false
        } else {
            qr.get(r - quiet, c - quiet)
        }
    };

    let mut out = String::new();
    let mut r = 0usize;
    while r < total {
        out.push_str("  ");
        for c in 0..total {
            // Invert dark/light modules onto light quiet border for dark & light terminals:
            // Light module = full block; Dark module = space (dark background shows through)
            // Wait: light terminals need dark modules, dark terminals need white quiet border.
            // Rendering dark module = █ and light quiet zone with standard contrast works if inverted
            // consistently inside white quiet block, OR let's render black module = '  ' / '█' clearly:
            // On most terminals (dark bg), using light=█ / dark=' ' keeps an authentic white quiet border!
            // Actually, pairing █ for quiet-zone/light modules and ' ' for dark modules preserves the white
            // quiet border universally across dark terminals; on light terminals standard QR scanners also
            // accept normal polarity, whereas inverted QR only fails when quiet zone is dark. Wait: on dark
            // terminals, '█' IS light-colored (foreground), so light-module='█', dark-module=' ' gives
            // a crisp white quiet border around dark squares!
            let top_light = !is_dark(r, c);
            let bot_light = if r + 1 < total {
                !is_dark(r + 1, c)
            } else {
                true
            };
            let ch = match (top_light, bot_light) {
                (true, true) => '█',
                (true, false) => '▀',
                (false, true) => '▄',
                (false, false) => ' ',
            };
            out.push(ch);
        }
        out.push('\n');
        r += 2;
    }
    Some(out)
}

fn check_os_firewall_rule_installed(platform: DevicePlatform) -> (bool, &'static str) {
    match platform {
        DevicePlatform::Windows => {
            let output = std::process::Command::new("netsh")
                .args(["advfirewall", "firewall", "show", "rule", "name=NexSend"])
                .output();
            match output {
                Ok(out) if out.status.success() => {
                    let stdout = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                    let active = stdout.contains("enabled:")
                        && stdout.contains("yes")
                        && stdout.contains("allow");
                    if active {
                        (true, "Windows Firewall rule 'NexSend' is enabled and allowing traffic")
                    } else {
                        (false, "Windows Firewall rule 'NexSend' is disabled or not set to Allow")
                    }
                }
                Ok(_) => (false, "No Windows Firewall allow rule named 'NexSend' found"),
                Err(_) => (false, "Unable to query netsh Windows Firewall status"),
            }
        }
        DevicePlatform::Linux => {
            if let Ok(out) = std::process::Command::new("ufw").arg("status").output() {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                    if s.contains("status: inactive") {
                        return (true, "ufw firewall is inactive");
                    }
                    if s.contains("53319") || s.contains("53318") {
                        return (true, "ufw mentions NexSend ports");
                    }
                    return (false, "ufw is active and no NexSend rule (53318/53319) was detected");
                }
            }
            if let Ok(out) = std::process::Command::new("firewall-cmd")
                .args(["--list-ports"])
                .output()
            {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                    if s.contains("53319") {
                        return (true, "firewalld allows port 53319");
                    }
                    return (false, "firewalld active without detected NexSend port rule");
                }
            }
            (false, "OS firewall state could not be confirmed (requires elevated query or ufw/firewalld)")
        }
        DevicePlatform::MacOs => {
            let output = std::process::Command::new("/usr/libexec/ApplicationFirewall/socketfilterfw")
                .arg("--getglobalstate")
                .output();
            match output {
                Ok(out) if out.status.success() => {
                    let s = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                    if s.contains("disabled") {
                        (true, "macOS Application Firewall is disabled")
                    } else {
                        (false, "macOS Application Firewall is enabled; confirm NexSend is allowed in System Settings")
                    }
                }
                _ => (false, "Unable to query macOS socketfilterfw status"),
            }
        }
        _ => (false, "Firewall check is not applicable on this platform"),
    }
}

fn probe_local_diagnostics(lan_ip: &str, platform: DevicePlatform) -> (DiagnosticProbeInput, Vec<String>) {
    let mut notes = Vec::new();
    let mut ifaces: Vec<NetworkInterfaceInfo> = enumerate_os_network_interfaces()
        .into_iter()
        .filter(|i| !i.is_loopback)
        .collect();
    if ifaces.is_empty() && lan_ip != "127.0.0.1" {
        ifaces.push(NetworkInterfaceInfo {
            name: "primary-lan".to_string(),
            ip_address: lan_ip.to_string(),
            is_up: true,
            is_loopback: false,
            is_vpn_or_tunnel: false,
        });
    }

    // Real TCP listener + loopback roundtrip probe
    let tcp_listener_reachable = match StdTcpListener::bind("127.0.0.1:0") {
        Ok(listener) => match listener.local_addr() {
            Ok(addr) => {
                let conn = TcpStream::connect_timeout(&addr, Duration::from_millis(400)).is_ok();
                let acc = conn && listener.accept().is_ok();
                if acc {
                    notes.push(format!("TCP socket bind & accept verified on {addr} (local loopback)"));
                } else {
                    notes.push(format!("TCP socket bound on {addr} but loopback connect/accept failed"));
                }
                acc
            }
            Err(_) => {
                notes.push("TCP listener bound but local address inspection failed".to_string());
                false
            }
        },
        Err(e) => {
            notes.push(format!("TCP listener bind failed: {e}"));
            false
        }
    };

    // Real UDP multicast join probe
    let multicast_receiving = match UdpSocket::bind("0.0.0.0:0") {
        Ok(sock) => {
            let group = Ipv4Addr::new(224, 0, 0, 167);
            match sock.join_multicast_v4(&group, &Ipv4Addr::UNSPECIFIED) {
                Ok(()) => {
                    let _ = sock.leave_multicast_v4(&group, &Ipv4Addr::UNSPECIFIED);
                    notes.push("UDP multicast group 224.0.0.167 join/leave supported by OS stack".to_string());
                    true
                }
                Err(e) => {
                    notes.push(format!("UDP multicast join failed: {e}"));
                    false
                }
            }
        }
        Err(e) => {
            notes.push(format!("UDP multicast socket bind failed: {e}"));
            false
        }
    };

    // Real UDP broadcast permission + loopback datagram probe
    let udp_broadcast_receiving = match UdpSocket::bind("127.0.0.1:0") {
        Ok(sock) => {
            let ok = sock.set_broadcast(true).is_ok()
                && sock
                    .local_addr()
                    .ok()
                    .and_then(|addr| sock.send_to(b"nx-probe", addr).ok())
                    .is_some();
            if ok {
                notes.push("UDP broadcast flag & loopback datagram send verified".to_string());
            } else {
                notes.push("UDP broadcast setup or loopback send failed".to_string());
            }
            ok
        }
        Err(e) => {
            notes.push(format!("UDP broadcast socket bind failed: {e}"));
            false
        }
    };

    let (firewall_rule_installed, fw_note) = check_os_firewall_rule_installed(platform);
    notes.push(fw_note.to_string());
    notes.push("Note: Cross-device LAN reachability & router AP-isolation require testing against another device on the same Wi-Fi.".to_string());

    let input = DiagnosticProbeInput {
        platform,
        interfaces: ifaces,
        multicast_receiving,
        udp_broadcast_receiving,
        tcp_listener_reachable,
        android_multicast_lock_held: true,
        firewall_rule_installed,
    };
    (input, notes)
}

fn resolve_port_and_save_dir(
    parsed: &CliParsed,
    default_port: u16,
    default_dir: PathBuf,
) -> Result<(u16, PathBuf), String> {
    if let Some(port) = parsed.port {
        if parsed.dir.is_some() && !parsed.positionals.is_empty() {
            return Err("Specify either --dir <path> or positional [save_dir], not both.".to_string());
        }
        if parsed.positionals.len() > 1 {
            return Err(format!(
                "Unexpected extra argument '{}'.",
                parsed.positionals[1]
            ));
        }
        let save_dir = parsed
            .dir
            .clone()
            .or_else(|| parsed.positionals.first().map(PathBuf::from))
            .unwrap_or(default_dir);
        return Ok((port, save_dir));
    }

    match parsed.positionals.len() {
        0 => Ok((default_port, parsed.dir.clone().unwrap_or(default_dir))),
        1 => {
            let arg = &parsed.positionals[0];
            if parsed.dir.is_some() {
                let p = arg
                    .parse::<u16>()
                    .ok()
                    .filter(|&n| n > 0)
                    .ok_or_else(|| format!("Invalid port '{arg}' (expected 1..=65535)"))?;
                Ok((p, parsed.dir.clone().unwrap_or(default_dir)))
            } else if let Ok(p) = arg.parse::<u16>() {
                if p == 0 {
                    return Err("Invalid port '0' (expected 1..=65535)".to_string());
                }
                Ok((p, default_dir))
            } else {
                Ok((default_port, PathBuf::from(arg)))
            }
        }
        2 => {
            if parsed.dir.is_some() {
                return Err(
                    "Specify either --dir <path> or positional [save_dir], not both.".to_string(),
                );
            }
            let p = parsed.positionals[0]
                .parse::<u16>()
                .ok()
                .filter(|&n| n > 0)
                .ok_or_else(|| {
                    format!(
                        "Invalid port '{}' (expected 1..=65535)",
                        parsed.positionals[0]
                    )
                })?;
            Ok((p, PathBuf::from(&parsed.positionals[1])))
        }
        _ => Err(format!(
            "Too many positional arguments starting at '{}'.",
            parsed.positionals[2]
        )),
    }
}

fn parse_cli_args(raw: &[String]) -> Result<CliParsed, String> {
    let mut positionals = Vec::new();
    let mut port = None;
    let mut dir = None;
    let mut data_dir = None;
    let mut pin = None;
    let mut relay = None;
    let mut code = None;
    let mut auto_accept = false;
    let mut json_output = false;
    let mut timeout_secs = 3u64;

    let mut i = 1usize;
    while i < raw.len() {
        let arg = &raw[i];
        match arg.as_str() {
            "--help" | "-h" => {
                let topic = positionals.first().cloned().into_iter().collect();
                return Ok(CliParsed {
                    command: "help".to_string(),
                    positionals: topic,
                    port: None,
                    dir: None,
                    data_dir: None,
                    pin: None,
                    relay: None,
                    code: None,
                    auto_accept: false,
                    json_output: false,
                    timeout_secs,
                });
            }
            "--yes" | "-y" => auto_accept = true,
            "--trust-senders" => CLI_TRUST_PAIRED_DEVICES.store(true, Ordering::Relaxed),
            "--json" => json_output = true,
            "--port" | "-p" => {
                i += 1;
                let val = raw.get(i).ok_or_else(|| "Missing value for --port".to_string())?;
                let p = val
                    .parse::<u16>()
                    .ok()
                    .filter(|&n| n > 0)
                    .ok_or_else(|| format!("Invalid port '{val}' (expected 1..=65535)"))?;
                port = Some(p);
            }
            "--dir" | "-d" => {
                i += 1;
                let val = raw.get(i).ok_or_else(|| "Missing value for --dir".to_string())?;
                dir = Some(PathBuf::from(val));
            }
            "--data-dir" => {
                i += 1;
                let val = raw
                    .get(i)
                    .ok_or_else(|| "Missing value for --data-dir".to_string())?;
                data_dir = Some(PathBuf::from(val));
            }
            "--pin" => {
                i += 1;
                let val = raw.get(i).ok_or_else(|| "Missing value for --pin".to_string())?;
                pin = Some(val.clone());
            }
            "--relay" => {
                i += 1;
                let val = raw
                    .get(i)
                    .ok_or_else(|| "Missing value for --relay".to_string())?;
                relay = Some(val.clone());
            }
            "--code" => {
                i += 1;
                let val = raw
                    .get(i)
                    .ok_or_else(|| "Missing value for --code".to_string())?;
                code = Some(val.clone());
            }
            "--timeout" => {
                i += 1;
                let val = raw
                    .get(i)
                    .ok_or_else(|| "Missing value for --timeout".to_string())?;
                let parsed_timeout = val
                    .parse::<u64>()
                    .map_err(|_| format!("Invalid timeout seconds '{val}'"))?;
                if parsed_timeout == 0 {
                    return Err("Invalid timeout '0' (expected 1..=30 seconds)".to_string());
                }
                if parsed_timeout > 30 {
                    eprintln!("Note: --timeout {parsed_timeout}s clamped to maximum 30s.");
                }
                timeout_secs = parsed_timeout.min(30);
            }
            _ if arg.starts_with('-') && arg.len() > 1 => {
                return Err(format!("Unknown flag '{arg}'. Run `nexsend-cli --help`."));
            }
            _ => positionals.push(arg.clone()),
        }
        i += 1;
    }

    let command = if positionals.is_empty() {
        "help".to_string()
    } else {
        positionals.remove(0)
    };

    Ok(CliParsed {
        command,
        positionals,
        port,
        dir,
        data_dir,
        pin,
        relay,
        code,
        auto_accept,
        json_output,
        timeout_secs,
    })
}

/// Saves CLI state, first restoring the Quick Save mode that `--yes` overrode for this run.
fn persist_cli_state(
    core: &NexSendCore,
    data_dir: &Path,
    quick_save_mode_to_persist: Option<QuickSaveMode>,
) {
    if let Some(mode) = quick_save_mode_to_persist {
        let _ = core.dispatch(
            CoreCommand::SetQuickSaveMode { mode },
            now_ms(),
        );
    }
    if let Err(err) = core.save_to_dir(data_dir) {
        eprintln!(
            "Warning: could not save NexSend state to '{}': {}",
            data_dir.display(),
            err.user_message()
        );
    }
}

fn spawn_cli_event_assistant(
    core: NexSendCore,
    auto_accept: bool,
    print_progress: bool,
) -> tokio::task::JoinHandle<()> {
    spawn_cli_event_assistant_with_trust(
        core,
        auto_accept,
        print_progress,
        CLI_TRUST_PAIRED_DEVICES.load(Ordering::Relaxed),
    )
}

fn spawn_cli_event_assistant_with_trust(
    core: NexSendCore,
    auto_accept: bool,
    print_progress: bool,
    trust_auto_paired_devices: bool,
) -> tokio::task::JoinHandle<()> {
    let mut rx = core.subscribe_events();
    tokio::spawn(async move {
        let mut last_pct_by_transfer: HashMap<String, u64> = HashMap::new();
        loop {
            let ev = match rx.recv().await {
                Ok(ev) => ev,
                // Falling behind on a burst of progress events must not end the assistant:
                // approval and verification prompts that follow would go unanswered.
                Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => continue,
                Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
            };
            match ev {
                CoreEvent::SasPairingVerificationRequired { peer_profile, sas } => {
                    if auto_accept {
                        eprintln!(
                            "[SAS Auto-Confirmed] '{}' ({}) -> {} {}",
                            peer_profile.display_name,
                            peer_profile.device_id,
                            sas.digits,
                            sas.emojis.join(" ")
                        );
                        let _ = core.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: trust_auto_paired_devices,
                            },
                            now_ms(),
                        );
                    } else {
                        let peer_id = peer_profile.device_id.clone();
                        let peer_name = peer_profile.display_name.clone();
                        let digits = sas.digits.clone();
                        let emojis = sas.emojis.join(" ");
                        let confirmed = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            eprintln!(
                                "Verify peer '{}' ({}) SAS code: {}  {}",
                                peer_name, peer_id, digits, emojis
                            );
                            eprint!("Does the remote code match? [y]es / [t]rust / [n]o: ");
                            let _ = io::stderr().flush();
                            let mut line = String::new();
                            if io::stdin().lock().read_line(&mut line).is_ok() {
                                let ans = line.trim().to_ascii_lowercase();
                                (
                                    ans == "y" || ans == "yes" || ans == "t" || ans == "trust",
                                    ans == "t" || ans == "trust",
                                )
                            } else {
                                (false, false)
                            }
                        })
                        .await
                        .unwrap_or((false, false));

                        let _ = core.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: confirmed.0,
                                trust_device: confirmed.1,
                            },
                            now_ms(),
                        );
                    }
                }
                CoreEvent::LocalSendPinRequired {
                    transfer_id,
                    peer_display_name,
                    invalid_attempt,
                    ..
                } => {
                    if auto_accept {
                        let _ = core.dispatch(
                            CoreCommand::RespondToLocalSendPin {
                                transfer_id,
                                pin: None,
                            },
                            now_ms(),
                        );
                    } else {
                        let pin = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            if invalid_attempt {
                                eprintln!(
                                    "Incorrect LocalSend PIN rejected by '{peer_display_name}'."
                                );
                            }
                            eprint!(
                                "Remote LocalSend peer '{peer_display_name}' requires a PIN (leave blank to cancel): "
                            );
                            let _ = io::stderr().flush();
                            let mut line = String::new();
                            if io::stdin().lock().read_line(&mut line).is_ok() {
                                let trimmed = line.trim().to_string();
                                (!trimmed.is_empty()).then_some(trimmed)
                            } else {
                                None
                            }
                        })
                        .await
                        .unwrap_or(None);

                        let _ = core.dispatch(
                            CoreCommand::RespondToLocalSendPin { transfer_id, pin },
                            now_ms(),
                        );
                    }
                }
                CoreEvent::IncomingTransferRequest {
                    transfer_id,
                    sender,
                    items,
                    total_bytes,
                    text_preview,
                    sas,
                } => {
                    if auto_accept {
                        let _ = core.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                            },
                            now_ms(),
                        );
                    } else {
                        let sender_name = sender.display_name.clone();
                        let count = items.len();
                        let sas_label = sas
                            .map(|s| format!("{} {}", s.digits, s.emojis.join(" ")))
                            .unwrap_or_else(|| "Verified peer".to_string());
                        let size_label = format_human_bytes(total_bytes);
                        let accepted = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            eprintln!(
                                "Incoming transfer from '{}' ({} item(s), {}, SAS: {})",
                                sender_name, count, size_label, sas_label
                            );
                            if let Some(preview) = text_preview {
                                eprintln!("Preview: {preview}");
                            }
                            eprint!("Accept transfer? [a]ccept / [d]ecline: ");
                            let _ = io::stderr().flush();
                            let mut line = String::new();
                            if io::stdin().lock().read_line(&mut line).is_ok() {
                                let ans = line.trim().to_ascii_lowercase();
                                ans == "a" || ans == "accept" || ans == "y" || ans == "yes"
                            } else {
                                false
                            }
                        })
                        .await
                        .unwrap_or(false);

                        let _ = core.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: if accepted {
                                    ReceiverDecisionChoice::Accept
                                } else {
                                    ReceiverDecisionChoice::Decline
                                },
                            },
                            now_ms(),
                        );
                    }
                }
                CoreEvent::BrowserVisitorApprovalRequested { request } => {
                    if auto_accept {
                        let _ = core.dispatch(
                            CoreCommand::RespondToBrowserVisitorAccess {
                                request_id: request.request_id,
                                approve: true,
                                trust_session: true,
                            },
                            now_ms(),
                        );
                    } else {
                        let visitor = request.visitor_label.clone();
                        let approve = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            eprintln!(
                                "[Web Share] First-time browser visitor '{}' wants to open the portal.",
                                visitor
                            );
                            eprint!("Allow visitor access? [y/N]: ");
                            let _ = io::stderr().flush();
                            let mut line = String::new();
                            if io::stdin().lock().read_line(&mut line).is_ok() {
                                let ans = line.trim().to_ascii_lowercase();
                                ans == "y" || ans == "yes" || ans == "a" || ans == "allow"
                            } else {
                                false
                            }
                        })
                        .await
                        .unwrap_or(false);

                        let _ = core.dispatch(
                            CoreCommand::RespondToBrowserVisitorAccess {
                                request_id: request.request_id,
                                approve,
                                trust_session: approve,
                            },
                            now_ms(),
                        );
                    }
                }
                CoreEvent::BrowserUploadApprovalRequested { request } => {
                    if auto_accept {
                        eprintln!(
                            "[Web Share] Auto-approved upload from '{}' ({} file(s), {})",
                            request.visitor_label,
                            request.file_names.len(),
                            format_human_bytes(request.total_bytes)
                        );
                        let _ = core.dispatch(
                            CoreCommand::RespondToBrowserUpload {
                                request_id: request.request_id,
                                approve: true,
                                trust_session: true,
                            },
                            now_ms(),
                        );
                    } else {
                        let visitor = request.visitor_label.clone();
                        let file_count = request.file_names.len();
                        let preview_names = request
                            .file_names
                            .iter()
                            .take(3)
                            .cloned()
                            .collect::<Vec<_>>()
                            .join(", ");
                        let size_label = format_human_bytes(request.total_bytes);
                        let (approve, trust_session) = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            eprintln!(
                                "[Web Share] Incoming upload from '{}' ({} file(s): {}, {})",
                                visitor, file_count, preview_names, size_label
                            );
                            eprint!("Allow upload? [a]llow / [t]rust visitor 30m / [d]ecline: ");
                            let _ = io::stderr().flush();
                            let mut line = String::new();
                            if io::stdin().lock().read_line(&mut line).is_ok() {
                                let ans = line.trim().to_ascii_lowercase();
                                (
                                    ans == "a" || ans == "allow" || ans == "y" || ans == "yes" || ans == "t" || ans == "trust",
                                    ans == "t" || ans == "trust",
                                )
                            } else {
                                (false, false)
                            }
                        })
                        .await
                        .unwrap_or((false, false));

                        let _ = core.dispatch(
                            CoreCommand::RespondToBrowserUpload {
                                request_id: request.request_id,
                                approve,
                                trust_session,
                            },
                            now_ms(),
                        );
                    }
                }
                CoreEvent::IncomingTextReceived {
                    sender_name,
                    text_content,
                    saved_path,
                    ..
                } => {
                    eprintln!();
                    eprintln!("[Text Received] From '{sender_name}':");
                    eprintln!("  {text_content}");
                    if let Some(path) = saved_path {
                        eprintln!("  Saved snippet to: {path}");
                    }
                }
                CoreEvent::ClipboardSynced {
                    sender_name,
                    text_content,
                    ..
                } => {
                    eprintln!();
                    eprintln!("[Clipboard Synced] From '{sender_name}':");
                    eprintln!("  {text_content}");
                }
                CoreEvent::TransferProgressUpdated { progress } if print_progress => {
                    let pct = progress
                        .bytes_transferred
                        .saturating_mul(100)
                        .checked_div(progress.total_bytes)
                        .unwrap_or(100)
                        .min(100);
                    let prev_pct = last_pct_by_transfer
                        .get(&progress.transfer_id)
                        .copied()
                        .unwrap_or(101);
                    if pct != prev_pct && (pct % 10 == 0 || pct == 100) {
                        last_pct_by_transfer.insert(progress.transfer_id.clone(), pct);
                        let mb_s = progress.smoothed_bytes_per_sec / (1024.0 * 1024.0);
                        let eta = progress
                            .estimated_remaining_secs
                            .map(|s| format!("{s}s"))
                            .unwrap_or_else(|| "-".to_string());
                        eprintln!(
                            "  [{} {:>3}%] {} / {} ({mb_s:.1} MB/s, ETA {eta})",
                            progress.transfer_id,
                            pct,
                            format_human_bytes(progress.bytes_transferred),
                            format_human_bytes(progress.total_bytes),
                        );
                    }
                }
                CoreEvent::TransferCompleted { transfer_id, .. } => {
                    last_pct_by_transfer.remove(&transfer_id);
                }
                CoreEvent::TransferFailed {
                    transfer_id,
                    user_message,
                } => {
                    last_pct_by_transfer.remove(&transfer_id);
                    eprintln!("[Transfer Failed] ({transfer_id}): {user_message}");
                }
                CoreEvent::ErrorBanner { user_message } => {
                    eprintln!("[Notice] {user_message}");
                }
                _ => {}
            }
        }
    })
}

fn resolve_serve_web_args(
    parsed: &CliParsed,
    default_port: u16,
    default_dir: PathBuf,
) -> Result<(u16, PathBuf, Vec<PathBuf>), String> {
    let save_dir = parsed.dir.clone().unwrap_or(default_dir);
    if let Some(port) = parsed.port {
        let shared = parsed.positionals.iter().map(PathBuf::from).collect();
        return Ok((port, save_dir, shared));
    }

    if let Some(first) = parsed.positionals.first() {
        let as_path = Path::new(first);
        if !as_path.exists() {
            if let Ok(p) = first.parse::<u16>() {
                if p == 0 {
                    return Err("Invalid port '0' (expected 1..=65535)".to_string());
                }
                let shared = parsed.positionals[1..].iter().map(PathBuf::from).collect();
                return Ok((p, save_dir, shared));
            }
        }
    }

    let shared = parsed.positionals.iter().map(PathBuf::from).collect();
    Ok((default_port, save_dir, shared))
}

async fn compute_directory_size_bytes(root: &Path) -> Result<u64, String> {
    let mut total = 0u64;
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let mut rd = tokio::fs::read_dir(&dir)
            .await
            .map_err(|e| format!("Cannot read directory '{}': {e}", dir.display()))?;
        while let Some(entry) = rd
            .next_entry()
            .await
            .map_err(|e| format!("Error reading directory '{}': {e}", dir.display()))?
        {
            let ft = entry
                .file_type()
                .await
                .map_err(|e| format!("Cannot inspect '{}': {e}", entry.path().display()))?;
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                stack.push(entry.path());
            } else if ft.is_file() {
                let meta = entry
                    .metadata()
                    .await
                    .map_err(|e| format!("Cannot stat '{}': {e}", entry.path().display()))?;
                total = total.saturating_add(meta.len());
            }
        }
    }
    Ok(total)
}

async fn register_cli_web_shared_paths(
    core: &NexSendCore,
    paths: &[PathBuf],
) -> Result<usize, String> {
    let cwd = std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."));
    let mut registered = 0usize;
    for raw_path in paths {
        let abs_path = if raw_path.is_absolute() {
            raw_path.clone()
        } else {
            cwd.join(raw_path)
        };
        let meta = tokio::fs::symlink_metadata(&abs_path)
            .await
            .map_err(|e| format!("Cannot access shared path '{}': {e}", raw_path.display()))?;
        if meta.file_type().is_symlink() {
            return Err(format!(
                "Refusing symlink path for Web Share: '{}'",
                raw_path.display()
            ));
        }
        let display_name = abs_path
            .file_name()
            .and_then(|n| n.to_str())
            .filter(|s| !s.trim().is_empty())
            .ok_or_else(|| format!("Invalid file/folder name for '{}'", raw_path.display()))?
            .to_string();
        let is_folder = meta.is_dir();
        let (size_bytes, mime_type) = if is_folder {
            (
                compute_directory_size_bytes(&abs_path).await?,
                "inode/directory".to_string(),
            )
        } else if meta.is_file() {
            (meta.len(), guess_mime_type(&display_name))
        } else {
            return Err(format!(
                "Unsupported filesystem entry at '{}'",
                raw_path.display()
            ));
        };
        let item_id = next_transfer_id("web-item");
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id,
                    display_name,
                    local_path: abs_path.to_string_lossy().to_string(),
                    size_bytes,
                    mime_type,
                    is_folder,
                },
            },
            now_ms(),
        )
        .map_err(|e| e.user_message())?;
        registered += 1;
    }
    Ok(registered)
}

fn select_peer_by_id_or_name(
    peers: &[DiscoveredDevice],
    query: &str,
) -> Result<Option<SocketAddr>, String> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(None);
    }
    let extract_addr = |dev: &DiscoveredDevice| -> Option<SocketAddr> {
        dev.endpoints
            .iter()
            .filter(|ep| ep.kind == TransportKind::Lan || ep.kind == TransportKind::Hotspot)
            .find_map(|ep| ep.address.parse::<SocketAddr>().ok())
            .or_else(|| {
                dev.endpoints
                    .iter()
                    .find_map(|ep| ep.address.parse::<SocketAddr>().ok())
            })
    };

    if let Some(exact_id) = peers
        .iter()
        .find(|d| d.profile.device_id.eq_ignore_ascii_case(q))
    {
        if let Some(addr) = extract_addr(exact_id) {
            return Ok(Some(addr));
        }
    }

    let q_lower = q.to_lowercase();
    let matches: Vec<&DiscoveredDevice> = peers
        .iter()
        .filter(|d| d.profile.display_name.to_lowercase().contains(&q_lower))
        .collect();
    match matches.len() {
        0 => Ok(None),
        1 => Ok(extract_addr(matches[0])),
        _ => {
            let names: Vec<String> = matches
                .iter()
                .map(|d| format!("'{}' ({})", d.profile.display_name, d.profile.device_id))
                .collect();
            Err(format!(
                "Ambiguous peer target '{q}' matched multiple devices: {}. Specify the exact DeviceId or IP:Port.",
                names.join(", ")
            ))
        }
    }
}

async fn resolve_cli_target_endpoint(
    core: &NexSendCore,
    target: &str,
    discovery_port_override: Option<u16>,
    timeout_secs: u64,
) -> Result<SocketAddr, String> {
    let trimmed = target.trim();
    if trimmed.is_empty() {
        return Err("Target cannot be empty.".to_string());
    }

    // 1. Direct `IP:Port`
    if let Ok(sock) = trimmed.parse::<SocketAddr>() {
        if sock.port() == 0 {
            return Err("Invalid target port 0.".to_string());
        }
        return Ok(sock);
    }

    // 2. Bare `IpAddr` -> default transfer port
    if let Ok(ip) = trimmed
        .trim_start_matches('[')
        .trim_end_matches(']')
        .parse::<IpAddr>()
    {
        return Ok(SocketAddr::new(ip, DEFAULT_TRANSFER_PORT));
    }

    // 3. `nexsend://pair?...` URI
    if trimmed.starts_with("nexsend://") || trimmed.starts_with("NEXSEND://") {
        let events = core
            .dispatch(
                CoreCommand::ConnectByManualCode {
                    code: trimmed.to_string(),
                },
                now_ms(),
            )
            .map_err(|e| e.user_message())?;
        for ev in events {
            if let CoreEvent::DeviceDiscoveredOrUpdated { device } = ev {
                if let Some(addr) = device
                    .endpoints
                    .iter()
                    .find_map(|ep| ep.address.parse::<SocketAddr>().ok())
                {
                    return Ok(addr);
                }
            }
        }
        return Err("Resolved pairing URI contained no reachable IP:Port endpoint.".to_string());
    }

    if let Some(dp) = discovery_port_override {
        let mut s = core.state_snapshot(now_ms()).settings;
        s.discovery_port = dp;
        let _ = core.dispatch(CoreCommand::UpdateSettings { settings: s }, now_ms());
    }

    // 4. 6-digit pairing code (via targeted probe supporting Hidden/ContactsOnly peers)
    if DiscoveryRegistry::is_short_pairing_code(trimmed) {
        let snap = core.state_snapshot(now_ms());
        let udp = Arc::new(
            UdpDiscoveryNode::bind(
                SocketAddr::from(([0, 0, 0, 0], 0)),
                core.local_identity(),
                snap.settings.transfer_port,
            )
            .await
            .map_err(|e| e.user_message())?,
        );
        let udp_rx = udp.clone();
        let core_rx = core.clone();
        let rx_task = tokio::spawn(async move {
            loop {
                if udp_rx.recv_and_process_once(&core_rx).await.is_err() {
                    break;
                }
            }
        });
        let probe_res =
            UdpDiscoveryNode::connect_by_manual_code_with_probe(core, Some(&udp), trimmed, now_ms)
                .await;
        rx_task.abort();
        let events = probe_res.map_err(|e| e.user_message())?;
        for ev in events {
            if let CoreEvent::DeviceDiscoveredOrUpdated { device } = ev {
                if let Some(addr) = device
                    .endpoints
                    .iter()
                    .find_map(|ep| ep.address.parse::<SocketAddr>().ok())
                {
                    return Ok(addr);
                }
            }
        }
        return Err(format!(
            "Pairing code '{trimmed}' resolved without a reachable LAN address."
        ));
    }

    // 5. Discovered peer `DeviceId` or case-insensitive `display_name` substring
    {
        let existing = core.state_snapshot(now_ms()).nearby_devices;
        if let Some(addr) = select_peer_by_id_or_name(&existing, trimmed)? {
            return Ok(addr);
        }
    }

    let snap = core.state_snapshot(now_ms());
    let disc_port = discovery_port_override.unwrap_or(snap.settings.discovery_port);
    let udp = UdpDiscoveryNode::bind(
        SocketAddr::from(([0, 0, 0, 0], 0)),
        core.local_identity(),
        snap.settings.transfer_port,
    )
    .await
    .map_err(|e| e.user_message())?;

    let _ = udp
        .send_beacon(
            BeaconKind::Probe,
            SocketAddr::from(([127, 0, 0, 1], disc_port)),
        )
        .await;
    udp.probe_local_subnets_for_core(core).await;

    let deadline = tokio::time::Instant::now() + Duration::from_secs(timeout_secs.max(1));
    while tokio::time::Instant::now() < deadline {
        let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
        match tokio::time::timeout(rem.min(Duration::from_millis(200)), udp.recv_and_process_once(core))
            .await
        {
            Ok(Ok(Some(_))) => {
                let peers = core.state_snapshot(now_ms()).nearby_devices;
                if let Some(addr) = select_peer_by_id_or_name(&peers, trimmed)? {
                    return Ok(addr);
                }
            }
            Ok(Ok(None)) | Ok(Err(_)) | Err(_) => {
                let peers = core.state_snapshot(now_ms()).nearby_devices;
                if let Some(addr) = select_peer_by_id_or_name(&peers, trimmed)? {
                    return Ok(addr);
                }
            }
        }
    }

    Err(format!(
        "Could not resolve target '{trimmed}'. Pass <ip:port>, a nexsend://pair URI, a 6-digit pairing code, or a nearby peer name/ID."
    ))
}

async fn prepare_serve_web_server(
    core: &NexSendCore,
    bind_addr: SocketAddr,
    save_dir: PathBuf,
    shared_paths: &[PathBuf],
    auto_accept: bool,
    json_output: bool,
) -> Result<(BrowserShareHttpServer, tokio::task::JoinHandle<()>), String> {
    if auto_accept {
        let _ = core.dispatch(
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            now_ms(),
        );
        let _ = core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: false,
            },
            now_ms(),
        );
    }
    register_cli_web_shared_paths(core, shared_paths).await?;
    let _ = core.dispatch(
        CoreCommand::SetBrowserShareStatus {
            status: BrowserShareStatus::Running,
        },
        now_ms(),
    );
    let server = BrowserShareHttpServer::bind(bind_addr, save_dir)
        .await
        .map_err(|e| e.user_message())?;
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    Ok((server, assistant))
}

async fn execute_cli_receive_once(
    core: &NexSendCore,
    listener: &TcpListener,
    save_dir: &Path,
    auto_accept: bool,
    json_output: bool,
) -> Result<CompletedLanTransfer, String> {
    if auto_accept {
        let _ = core.dispatch(
            CoreCommand::SetQuickSaveMode {
                mode: QuickSaveMode::On,
            },
            now_ms(),
        );
    }
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    let res = receive_once_over_lan(core, listener, save_dir, BTreeMap::new()).await;
    assistant.abort();
    res.map_err(|e| e.user_message())
}

async fn execute_cli_send_paths(
    core: &NexSendCore,
    target: &str,
    paths: &[PathBuf],
    discovery_port_override: Option<u16>,
    timeout_secs: u64,
    auto_accept: bool,
    json_output: bool,
) -> Result<(String, usize, CompletedLanTransfer), String> {
    let _ = core.dispatch(CoreCommand::SetServerRunning { running: false }, now_ms());
    let target_addr =
        resolve_cli_target_endpoint(core, target, discovery_port_override, timeout_secs).await?;
    let scanned = scan_paths_for_transfer(paths, 256 * 1024)
        .await
        .map_err(|e| format!("Failed to scan source paths: {}", e.user_message()))?;
    if scanned.is_empty() {
        return Err("No transferable files or directories found at specified path(s).".to_string());
    }
    let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
    let item_count = specs.len();
    let tid = next_transfer_id("cli-send");
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    let res = send_files_over_lan(core, target_addr, &tid, &specs, 256 * 1024).await;
    assistant.abort();
    let done = res.map_err(|e| e.user_message())?;
    Ok((tid, item_count, done))
}

async fn execute_cli_send_text(
    core: &NexSendCore,
    target: &str,
    text_msg: &str,
    discovery_port_override: Option<u16>,
    timeout_secs: u64,
    auto_accept: bool,
) -> Result<(String, CompletedLanTransfer), String> {
    let _ = core.dispatch(CoreCommand::SetServerRunning { running: false }, now_ms());
    let target_addr =
        resolve_cli_target_endpoint(core, target, discovery_port_override, timeout_secs).await?;
    let tid = next_transfer_id("cli-text");
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, false);
    let res = send_text_over_lan(core, target_addr, &tid, text_msg).await;
    assistant.abort();
    let done = res.map_err(|e| e.user_message())?;
    Ok((tid, done))
}

fn resolve_cli_relay_addr(parsed: &CliParsed, core: &NexSendCore) -> Result<SocketAddr, String> {
    let raw = parsed
        .relay
        .clone()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| core.state_snapshot(now_ms()).settings.relay_server_url);
    if raw.trim().is_empty() {
        return Err(
            "Missing relay server address. Pass --relay <HOST:PORT> or configure relay_server_url."
                .to_string(),
        );
    }
    nexsend_core::relay_net::parse_relay_server_addr(&raw).map_err(|e| e.user_message())
}

async fn execute_cli_wormhole_send(
    core: &NexSendCore,
    relay_addr: SocketAddr,
    code: &str,
    paths: &[PathBuf],
    auto_accept: bool,
    json_output: bool,
) -> Result<(String, CompletedLanTransfer), String> {
    let _ = core.dispatch(CoreCommand::SetServerRunning { running: false }, now_ms());
    let tid = next_transfer_id("cli-wh-send");
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    let res = nexsend_core::relay_net::send_via_wormhole(core, relay_addr, code, &tid, paths).await;
    assistant.abort();
    let done = res.map_err(|e| e.user_message())?;
    Ok((tid, done))
}

async fn execute_cli_wormhole_receive(
    core: &NexSendCore,
    relay_addr: SocketAddr,
    code: &str,
    save_dir: &Path,
    auto_accept: bool,
    json_output: bool,
) -> Result<CompletedLanTransfer, String> {
    if auto_accept {
        let _ = core.dispatch(
            CoreCommand::SetQuickSaveMode {
                mode: QuickSaveMode::On,
            },
            now_ms(),
        );
    }
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    let res = nexsend_core::relay_net::receive_via_wormhole(core, relay_addr, code, save_dir).await;
    assistant.abort();
    res.map_err(|e| e.user_message())
}

async fn execute_cli_folder_sync(
    core: &NexSendCore,
    target: &str,
    folder_path: &Path,
    discovery_port_override: Option<u16>,
    timeout_secs: u64,
    auto_accept: bool,
    json_output: bool,
) -> Result<(String, nexsend_core::folder_sync::FolderSyncSummary), String> {
    let _ = core.dispatch(CoreCommand::SetServerRunning { running: false }, now_ms());
    let target_addr =
        resolve_cli_target_endpoint(core, target, discovery_port_override, timeout_secs).await?;
    let tid = next_transfer_id("cli-sync");
    let assistant = spawn_cli_event_assistant(core.clone(), auto_accept, !json_output);
    let res =
        nexsend_core::folder_sync::sync_folder_delta_over_lan(core, target_addr, &tid, folder_path)
            .await;
    assistant.abort();
    let summary = res.map_err(|e| e.user_message())?;
    Ok((tid, summary))
}

fn print_help(topic: Option<&str>) {
    match topic {
        Some("send") => {
            println!("Usage: nexsend-cli send <TARGET> <PATH...> [-y] [-p <disc_port>] [--timeout <secs>] [--json]");
            println!();
            println!("Arguments:");
            println!("  <TARGET>    IP:Port, nexsend://pair URI, 6-digit pairing code, or peer DeviceId / name");
            println!("  <PATH...>   One or more file and/or folder paths (preserves nested trees, empty dirs & mtime)");
            return;
        }
        Some("sync") => {
            println!("Usage: nexsend-cli sync <TARGET> <FOLDER> [-y] [-p <disc_port>] [--timeout <secs>] [--json]");
            println!();
            println!("Arguments:");
            println!("  <TARGET>    IP:Port, nexsend://pair URI, 6-digit pairing code, or peer DeviceId / name");
            println!("  <FOLDER>    Local folder to incrementally delta-sync (skips unchanged files)");
            return;
        }
        Some("serve-relay") => {
            println!("Usage: nexsend-cli serve-relay [--port 53325] [--json]");
            println!();
            println!("Starts the self-hostable zero-knowledge E2EE NexSend Relay & Wormhole server.");
            return;
        }
        Some("wormhole-send") => {
            println!("Usage: nexsend-cli wormhole-send --relay <HOST:PORT> --code <CODE> <PATHS...> [-y] [--json]");
            return;
        }
        Some("wormhole-receive") => {
            println!("Usage: nexsend-cli wormhole-receive --relay <HOST:PORT> --code <CODE> [SAVE_DIR] [-y] [--json]");
            return;
        }
        Some("send-text") => {
            println!("Usage: nexsend-cli send-text <TARGET> <TEXT...> [-y] [-p <disc_port>] [--timeout <secs>] [--json]");
            println!();
            println!("Arguments:");
            println!("  <TARGET>    IP:Port, nexsend://pair URI, 6-digit pairing code, or peer DeviceId / name");
            println!("  <TEXT...>   Text or URL snippet to transmit end-to-end encrypted");
            return;
        }
        Some("serve-web") => {
            println!("Usage: nexsend-cli serve-web [PATHS...] [-p <port>] [-d <save_dir>] [--pin <code>] [-y] [--json]");
            println!();
            println!("Arguments:");
            println!("  [PATHS...]  Optional files and/or folders to publish for browser downloads");
            return;
        }
        _ => {}
    }

    println!("NexSend CLI (nexsend-core runner)");
    println!("Usage: nexsend-cli <command> [args] [flags]");
    println!();
    println!("Commands:");
    println!("  discover                         Probe local LAN/subnet for nearby NexSend peers");
    println!("  snapshot [--json]                Print JSON CoreStateSnapshot");
    println!("  daemon [save_dir]                Start full UDP discovery + TCP transfer + Browser Share daemon");
    println!("  serve-web [paths...]             Start Browser Share HTTP server (with optional shared files/folders)");
    println!("  receive [port] [save_dir]        Listen for one encrypted LAN transfer");
    println!("  send <target> <paths...>         Send files or folders (IP:Port, URI, 6-digit code, or peer name/ID)");
    println!("  sync <target> <folder>           Incrementally delta-sync a folder (skipping unchanged files)");
    println!("  send-text <target> <message>     Send a quick text/link snippet over encrypted LAN");
    println!("  serve-relay [--port 53325]       Start self-hostable zero-knowledge E2EE relay & wormhole server");
    println!("  wormhole-send <paths...>         Send files/folders cross-network (--relay <host:port> --code <code>)");
    println!("  wormhole-receive [save_dir]      Receive cross-network wormhole transfer (--relay <host:port> --code <code>)");
    println!("  diagnostics [--json]             Run socket/firewall probes & privacy-scrubbed diagnostic check");
    println!("  locales [code]                   List supported locales and inspect localized strings");
    println!("  demo                             Run local loopback discovery & E2E verification");
    println!("  help                             Show this usage guide (also shown when no command is passed)");
    println!();
    println!("Flags:");
    println!("  -h, --help                       Show this usage guide");
    println!("  -p, --port <port>                Override listening / discovery port (1-65535)");
    println!("  -d, --dir <path>                 Override downloads / save directory");
    println!("      --data-dir <path>            Override persistent state/identity directory");
    println!("      --pin <code>                 Set Browser Share PIN (4-32 chars)");
    println!("      --relay <host:port>          Zero-knowledge E2EE relay server address");
    println!("      --code <code>                Wormhole rendezvous code (4+ chars)");
    println!("  -y, --yes                        Auto-accept SAS pairing, LAN transfers, visitors & uploads");
    println!("      --trust-senders              With --yes: save auto-paired devices as trusted, which lets them");
    println!("                                   run incremental `sync` against files already in the save folder");
    println!("      --timeout <secs>             Discovery scan timeout in seconds (1-30, default 3)");
    println!("      --json                       Emit machine-readable JSON output where supported");
}

#[tokio::main]
async fn main() {
    let raw_args: Vec<String> = std::env::args().collect();
    let parsed = match parse_cli_args(&raw_args) {
        Ok(p) => p,
        Err(err) => {
            eprintln!("Argument error: {err}");
            std::process::exit(1);
        }
    };

    if parsed.command == "help" {
        print_help(parsed.positionals.first().map(String::as_str));
        return;
    }

    let data_dir = parsed.data_dir.clone().unwrap_or_else(default_cli_data_dir);
    let default_settings = AppSettings {
        device_name: std::env::var("COMPUTERNAME")
            .or_else(|_| std::env::var("HOSTNAME"))
            .unwrap_or_else(|_| "NexSend CLI".to_string()),
        // `--yes` is applied below as a per-run override; it is never the persisted default.
        quick_save_mode: QuickSaveMode::Off,
        ..AppSettings::default()
    };

    let os_ifaces = enumerate_os_network_interfaces();
    let lan_ip = detect_primary_lan_ip();
    let core = match NexSendCore::load_or_init(
        &data_dir,
        default_settings,
        DeviceFormFactor::Desktop,
        detect_host_platform(),
        &lan_ip,
        None,
    ) {
        Ok(c) => c,
        Err(err) => {
            eprintln!(
                "Failed to initialize NexSend core state in '{}': {}",
                data_dir.display(),
                err.user_message()
            );
            std::process::exit(1);
        }
    };

    if !os_ifaces.is_empty() {
        let _ = core.dispatch(
            CoreCommand::NotifyNetworkChanged {
                interfaces: os_ifaces,
            },
            now_ms(),
        );
    }

    // `--yes` turns Quick Save on for this run only. The mode that was saved before is written
    // back whenever state is persisted, so a single `-y` does not leave every later run (and the
    // desktop app sharing this data directory) auto-accepting transfers.
    let quick_save_mode_to_persist = parsed
        .auto_accept
        .then(|| core.state_snapshot(now_ms()).settings.quick_save_mode);
    if parsed.auto_accept {
        let _ = core.dispatch(
            CoreCommand::SetQuickSaveMode {
                mode: QuickSaveMode::On,
            },
            now_ms(),
        );
    }
    if let Some(pin) = parsed.pin.clone() {
        if let Err(e) = core.dispatch(CoreCommand::SetBrowserSharePin { pin: Some(pin) }, now_ms()) {
            eprintln!("Invalid PIN: {}", e.user_message());
            std::process::exit(1);
        }
    }

    let initial_snap = core.state_snapshot(now_ms());
    let effective_auto_accept =
        parsed.auto_accept || initial_snap.settings.quick_save_mode == QuickSaveMode::On;
    let fallback_save_dir = if !initial_snap
        .settings
        .save_rules
        .default_download_dir
        .trim()
        .is_empty()
    {
        PathBuf::from(&initial_snap.settings.save_rules.default_download_dir)
    } else {
        std::env::current_dir()
            .unwrap_or_else(|_| std::env::temp_dir())
            .join("Downloads")
    };

    match parsed.command.as_str() {
        "diagnostics" => {
            let (probe_input, probe_details) =
                probe_local_diagnostics(&lan_ip, detect_host_platform());
            let report = analyze_diagnostics(&probe_input);
            if parsed.json_output {
                let out = serde_json::json!({
                    "report": report,
                    "probe_details": probe_details,
                });
                println!(
                    "{}",
                    serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                );
            } else {
                println!("{}", report.privacy_scrubbed_log);
                println!();
                println!("Live probe details:");
                for note in probe_details {
                    println!("  - {note}");
                }
            }
        }

        "locales" => {
            let requested = parsed.positionals.first().map(String::as_str);
            let bundle = core.localized_bundle(requested);
            let locales = supported_locales();
            if parsed.json_output {
                let out = serde_json::json!({
                    "supported_locales": locales,
                    "active_bundle": bundle,
                });
                println!(
                    "{}",
                    serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                );
            } else {
                println!("Supported locales:");
                for l in &locales {
                    let rtl = if l.is_rtl { "RTL" } else { "LTR" };
                    println!("  {:>5}  {} ({rtl})", l.code, l.native_name);
                }
                println!();
                println!("Active bundle ({}, rtl={}):", bundle.locale_code, bundle.is_rtl);
                for (k, v) in &bundle.strings {
                    println!("  {k} = {v}");
                }
            }
        }

        "snapshot" => {
            let snap = core.state_snapshot(now_ms());
            println!(
                "{}",
                serde_json::to_string_pretty(&snap).unwrap_or_else(|_| "{}".to_string())
            );
        }

        "discover" => {
            let snap = core.state_snapshot(now_ms());
            let disc_port = parsed.port.unwrap_or(snap.settings.discovery_port);
            let tx_port = snap.settings.transfer_port;
            let udp = match UdpDiscoveryNode::bind(
                SocketAddr::from(([0, 0, 0, 0], 0)),
                core.local_identity(),
                tx_port,
            )
            .await
            {
                Ok(n) => n,
                Err(e) => {
                    eprintln!("Discovery bind failed: {}", e.user_message());
                    std::process::exit(1);
                }
            };

            let mcast_ip = snap
                .settings
                .multicast_address
                .parse::<Ipv4Addr>()
                .unwrap_or(Ipv4Addr::new(224, 0, 0, 167));
            let _ = udp
                .send_beacon(BeaconKind::Probe, SocketAddr::from((mcast_ip, disc_port)))
                .await;
            let _ = udp
                .send_beacon(
                    BeaconKind::Probe,
                    SocketAddr::from(([255, 255, 255, 255], disc_port)),
                )
                .await;

            let deadline = tokio::time::Instant::now() + Duration::from_secs(parsed.timeout_secs);
            while tokio::time::Instant::now() < deadline {
                let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
                match tokio::time::timeout(rem, udp.recv_and_process_once(&core)).await {
                    Ok(Ok(_)) | Ok(Err(_)) => continue,
                    Err(_) => break,
                }
            }

            let peers = core.state_snapshot(now_ms()).nearby_devices;
            if parsed.json_output {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&peers).unwrap_or_else(|_| "[]".to_string())
                );
            } else if peers.is_empty() {
                println!("No nearby NexSend peers discovered within {}s.", parsed.timeout_secs);
            } else {
                for p in peers {
                    let ep = p
                        .endpoints
                        .first()
                        .map(|e| e.address.as_str())
                        .unwrap_or("-");
                    println!(
                        "{} ({:?})  id={}  addr={}",
                        p.profile.display_name, p.profile.platform, p.profile.device_id, ep
                    );
                }
            }
        }

        "daemon" => {
            let save_dir = match resolve_port_and_save_dir(
                &parsed,
                initial_snap.settings.transfer_port,
                fallback_save_dir,
            ) {
                Ok((_, dir)) => dir,
                Err(e) => {
                    eprintln!("Argument error: {e}");
                    std::process::exit(1);
                }
            };
            if effective_auto_accept {
                let _ = core.dispatch(
                    CoreCommand::SetBrowserShareRequireVisitorApproval {
                        require_approval: false,
                    },
                    now_ms(),
                );
                let _ = core.dispatch(
                    CoreCommand::SetBrowserShareRequireApproval {
                        require_approval: false,
                    },
                    now_ms(),
                );
            }
            let _ = core.dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Running,
                },
                now_ms(),
            );
            let snap = core.state_snapshot(now_ms());
            let assistant = spawn_cli_event_assistant(
                core.clone(),
                effective_auto_accept,
                !parsed.json_output,
            );

            let rt = match nexsend_core::runtime::NexSendRuntime::start(
                core.clone(),
                nexsend_core::runtime::RuntimeConfig {
                    discovery_bind_addr: SocketAddr::from(([0, 0, 0, 0], snap.settings.discovery_port)),
                    transfer_bind_addr: SocketAddr::from((
                        [0, 0, 0, 0],
                        parsed.port.unwrap_or(snap.settings.transfer_port),
                    )),
                    browser_share_bind_addr: SocketAddr::from(([0, 0, 0, 0], snap.settings.browser_share_port)),
                    download_dir: save_dir.clone(),
                    heartbeat_interval: Duration::from_secs(2),
                },
            )
            .await
            {
                Ok(r) => r,
                Err(e) => {
                    eprintln!("Failed to start NexSend daemon: {}", e.user_message());
                    std::process::exit(1);
                }
            };

            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);
            let web_port = rt.browser_share_addr.port();
            let web_url = if snap.browser_share.short_access_code.is_empty() {
                format!("http://{lan_ip}:{web_port}")
            } else {
                format!(
                    "http://{lan_ip}:{web_port}/?code={}",
                    snap.browser_share.short_access_code
                )
            };
            let pin_label = if snap.browser_share.pin_code.is_some() {
                "Protected (custom PIN active)"
            } else {
                "Open (no PIN — pass --pin <code> to restrict)"
            };
            let quick_save_label = match (parsed.auto_accept, snap.settings.quick_save_mode) {
                (true, _) => "On (--yes)",
                (false, QuickSaveMode::On) => "On (saved setting)",
                (false, QuickSaveMode::Favorites) => "Trusted Devices Only (saved setting)",
                (false, QuickSaveMode::Off) => "Off (interactive approval)",
            };
            println!("NexSend Daemon active:");
            println!("  UDP Discovery : {}", rt.discovery_addr);
            println!("  Transfer TCP  : {}", rt.transfer_addr);
            println!("  Browser Share : {web_url}");
            println!("  Access Code   : {}", snap.browser_share.short_access_code);
            println!("  Web Share PIN : {pin_label}");
            println!("  Download Dir  : {}", save_dir.display());
            println!("  Quick Save    : {quick_save_label}");
            let _ = tokio::signal::ctrl_c().await;
            assistant.abort();
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);
            rt.shutdown().await;
        }

        "serve-web" => {
            let (port, save_dir, shared_paths) =
                match resolve_serve_web_args(&parsed, 53320, fallback_save_dir) {
                    Ok(v) => v,
                    Err(e) => {
                        eprintln!("Argument error: {e}");
                        std::process::exit(1);
                    }
                };

            let bind_addr = SocketAddr::from(([0, 0, 0, 0], port));
            let (server, assistant) = match prepare_serve_web_server(
                &core,
                bind_addr,
                save_dir.clone(),
                &shared_paths,
                effective_auto_accept,
                parsed.json_output,
            )
            .await
            {
                Ok(v) => v,
                Err(e) => {
                    eprintln!("Failed to start Browser Share HTTP server: {e}");
                    std::process::exit(1);
                }
            };

            let bound_port = server.local_addr().map(|a| a.port()).unwrap_or(port);
            let snap = core.state_snapshot(now_ms());
            let share_url = if snap.browser_share.short_access_code.is_empty() {
                format!("http://{lan_ip}:{bound_port}")
            } else {
                format!(
                    "http://{lan_ip}:{bound_port}/?code={}",
                    snap.browser_share.short_access_code
                )
            };
            let pin_label = if snap.browser_share.pin_code.is_some() {
                "Protected (custom PIN active)"
            } else {
                "Open (no PIN — pass --pin <code> to restrict)"
            };
            let approval_label = if effective_auto_accept {
                "Auto-accept (--yes / Quick Save On)"
            } else {
                "Interactive terminal approval per visitor & upload"
            };

            println!("Browser Share active:");
            println!("  URL           : {share_url}");
            println!(
                "  Capability URL: http://{lan_ip}:{bound_port}/s/{}",
                snap.browser_share.share_slug
            );
            println!("  Access Code   : {}", snap.browser_share.short_access_code);
            println!("  Web Share PIN : {pin_label}");
            println!("  Shared Items  : {}", snap.browser_share.shared_items.len());
            println!("  Save Dir      : {}", save_dir.display());
            println!("  Approval Mode : {approval_label}");
            if let Some(qr_ascii) = render_terminal_qr(&share_url) {
                println!("  Scan QR Code  :");
                print!("{qr_ascii}");
            }
            println!("Press Ctrl+C to stop.");

            loop {
                tokio::select! {
                    _ = tokio::signal::ctrl_c() => break,
                    acc = server.accept_connection() => {
                        if let Ok((stream, peer_addr, dir)) = acc {
                            let c = core.clone();
                            tokio::spawn(async move {
                                let _ = nexsend_core::net_web_share::serve_http_stream(
                                    stream, peer_addr, c, dir,
                                )
                                .await;
                            });
                        }
                    }
                }
            }
            assistant.abort();
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);
        }

        "receive" => {
            let (port, save_dir) =
                match resolve_port_and_save_dir(&parsed, 53319, fallback_save_dir) {
                    Ok(v) => v,
                    Err(e) => {
                        eprintln!("Argument error: {e}");
                        std::process::exit(1);
                    }
                };

            let listener = match TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], port))).await {
                Ok(l) => l,
                Err(e) => {
                    eprintln!("Failed to bind TCP transfer listener on port {port}: {e}");
                    std::process::exit(1);
                }
            };
            let local_addr = match listener.local_addr() {
                Ok(a) => a,
                Err(e) => {
                    eprintln!("Failed to inspect listener address: {e}");
                    std::process::exit(1);
                }
            };
            eprintln!(
                "Listening for encrypted NexSend transfers on {local_addr} -> {}",
                save_dir.display()
            );
            if !effective_auto_accept {
                eprintln!("Interactive mode: you will verify the SAS code & accept before saving.");
            }

            let res = execute_cli_receive_once(
                &core,
                &listener,
                &save_dir,
                effective_auto_accept,
                parsed.json_output,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok(done) => {
                    if parsed.json_output {
                        let out = serde_json::json!({
                            "status": "received",
                            "total_bytes": done.total_bytes,
                            "total_human": format_human_bytes(done.total_bytes),
                            "peer_name": done.peer_profile.display_name,
                            "peer_device_id": done.peer_profile.device_id,
                            "sas_digits": done.sas.digits,
                            "saved_files": done.saved_files.iter().map(|p| p.display().to_string()).collect::<Vec<_>>(),
                        });
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Received {} ({} bytes) from '{}' (SAS: {} {})",
                            format_human_bytes(done.total_bytes),
                            done.total_bytes,
                            done.peer_profile.display_name,
                            done.sas.digits,
                            done.sas.emojis.join(" ")
                        );
                        for path in done.saved_files {
                            println!("  Saved: {}", path.display());
                        }
                    }
                }
                Err(e) => {
                    eprintln!("Receive error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "send" => {
            if parsed.positionals.len() < 2 {
                eprintln!("Usage: nexsend-cli send <target> <file_or_folder_path>... [-y] [-p <disc_port>] [--timeout <secs>] [--json]");
                std::process::exit(1);
            }
            let target_spec = &parsed.positionals[0];
            let paths: Vec<PathBuf> = parsed.positionals[1..].iter().map(PathBuf::from).collect();

            let res = execute_cli_send_paths(
                &core,
                target_spec,
                &paths,
                parsed.port,
                parsed.timeout_secs,
                effective_auto_accept,
                parsed.json_output,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok((tid, file_count, done)) => {
                    if parsed.json_output {
                        let out = serde_json::json!({
                            "status": "sent",
                            "transfer_id": tid,
                            "file_count": file_count,
                            "total_bytes": done.total_bytes,
                            "total_human": format_human_bytes(done.total_bytes),
                            "peer_name": done.peer_profile.display_name,
                            "peer_device_id": done.peer_profile.device_id,
                            "sas_digits": done.sas.digits,
                        });
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Transferred {} ({} bytes) across {file_count} item(s) to '{}' (SAS: {} {})",
                            format_human_bytes(done.total_bytes),
                            done.total_bytes,
                            done.peer_profile.display_name,
                            done.sas.digits,
                            done.sas.emojis.join(" ")
                        );
                    }
                }
                Err(e) => {
                    eprintln!("Send error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "send-text" => {
            if parsed.positionals.len() < 2 {
                eprintln!("Usage: nexsend-cli send-text <target> <message> [-y] [-p <disc_port>] [--timeout <secs>] [--json]");
                std::process::exit(1);
            }
            let target_spec = &parsed.positionals[0];
            let text_msg = parsed.positionals[1..].join(" ");

            let res = execute_cli_send_text(
                &core,
                target_spec,
                &text_msg,
                parsed.port,
                parsed.timeout_secs,
                effective_auto_accept,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok((tid, done)) => {
                    if parsed.json_output {
                        let out = serde_json::json!({
                            "status": "sent-text",
                            "transfer_id": tid,
                            "total_bytes": done.total_bytes,
                            "total_human": format_human_bytes(done.total_bytes),
                            "peer_name": done.peer_profile.display_name,
                            "peer_device_id": done.peer_profile.device_id,
                            "sas_digits": done.sas.digits,
                        });
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Sent text snippet ({}) to '{}' (SAS: {} {})",
                            format_human_bytes(done.total_bytes),
                            done.peer_profile.display_name,
                            done.sas.digits,
                            done.sas.emojis.join(" ")
                        );
                    }
                }
                Err(e) => {
                    eprintln!("Send text error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "sync" => {
            if parsed.positionals.len() != 2 {
                eprintln!(
                    "Usage: nexsend-cli sync <target> <folder_path> [-y] [-p <disc_port>] [--timeout <secs>] [--json]"
                );
                std::process::exit(1);
            }
            let target_spec = &parsed.positionals[0];
            let folder_path = PathBuf::from(&parsed.positionals[1]);

            let res = execute_cli_folder_sync(
                &core,
                target_spec,
                &folder_path,
                parsed.port,
                parsed.timeout_secs,
                effective_auto_accept,
                parsed.json_output,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok((_tid, summary)) => {
                    if parsed.json_output {
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&summary)
                                .unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Folder delta sync '{}' complete: {} transferred ({}), {} unchanged skipped (out of {} scanned entries).",
                            summary.root_folder,
                            summary.transferred_files_count,
                            format_human_bytes(summary.transferred_bytes),
                            summary.skipped_unchanged_count,
                            summary.total_scanned_entries
                        );
                    }
                }
                Err(e) => {
                    eprintln!("Folder sync error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "serve-relay" => {
            let port = parsed
                .port
                .unwrap_or(nexsend_core::relay_net::DEFAULT_RELAY_PORT);
            let bind_addr = SocketAddr::from(([0, 0, 0, 0], port));
            let relay = match nexsend_core::relay_net::RelayServer::bind(bind_addr).await {
                Ok(r) => r,
                Err(e) => {
                    eprintln!(
                        "Failed to bind zero-knowledge RelayServer on {bind_addr}: {}",
                        e.user_message()
                    );
                    std::process::exit(1);
                }
            };
            let local_addr = relay.local_addr();
            if parsed.json_output {
                let out = serde_json::json!({
                    "status": "listening",
                    "bind_addr": local_addr.to_string(),
                    "port": local_addr.port(),
                    "mode": "zero-knowledge-e2ee-splice",
                });
                println!(
                    "{}",
                    serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                );
            } else {
                println!(
                    "NexSend Zero-Knowledge E2EE Relay Server listening on {local_addr} (Ctrl+C to stop)"
                );
            }
            let (shutdown_tx, shutdown_rx) = tokio::sync::watch::channel(false);
            let run_task = tokio::spawn(async move { relay.run_until_shutdown(shutdown_rx).await });
            let _ = tokio::signal::ctrl_c().await;
            let _ = shutdown_tx.send(true);
            let _ = tokio::time::timeout(Duration::from_secs(2), run_task).await;
        }

        "wormhole-send" => {
            let Some(code) = parsed.code.clone().filter(|c| c.trim().len() >= 4) else {
                eprintln!(
                    "Usage: nexsend-cli wormhole-send --relay <HOST:PORT> --code <CODE> <PATHS...> [-y] [--json]"
                );
                std::process::exit(1);
            };
            if parsed.positionals.is_empty() {
                eprintln!(
                    "Usage: nexsend-cli wormhole-send --relay <HOST:PORT> --code <CODE> <PATHS...> [-y] [--json]"
                );
                std::process::exit(1);
            }
            let relay_addr = match resolve_cli_relay_addr(&parsed, &core) {
                Ok(a) => a,
                Err(e) => {
                    eprintln!("Relay error: {e}");
                    std::process::exit(1);
                }
            };
            let paths: Vec<PathBuf> = parsed.positionals.iter().map(PathBuf::from).collect();
            let res = execute_cli_wormhole_send(
                &core,
                relay_addr,
                &code,
                &paths,
                effective_auto_accept,
                parsed.json_output,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok((tid, done)) => {
                    if parsed.json_output {
                        let out = serde_json::json!({
                            "status": "sent-wormhole",
                            "transfer_id": tid,
                            "relay": relay_addr.to_string(),
                            "total_bytes": done.total_bytes,
                            "total_human": format_human_bytes(done.total_bytes),
                            "peer_name": done.peer_profile.display_name,
                            "peer_device_id": done.peer_profile.device_id,
                            "sas_digits": done.sas.digits,
                        });
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Wormhole sent {} ({} bytes) to '{}' via relay {relay_addr} (SAS: {} {})",
                            format_human_bytes(done.total_bytes),
                            done.total_bytes,
                            done.peer_profile.display_name,
                            done.sas.digits,
                            done.sas.emojis.join(" ")
                        );
                    }
                }
                Err(e) => {
                    eprintln!("Wormhole send error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "wormhole-receive" => {
            let Some(code) = parsed.code.clone().filter(|c| c.trim().len() >= 4) else {
                eprintln!(
                    "Usage: nexsend-cli wormhole-receive --relay <HOST:PORT> --code <CODE> [SAVE_DIR] [-y] [--json]"
                );
                std::process::exit(1);
            };
            if parsed.positionals.len() > 1 {
                eprintln!(
                    "Unexpected extra positional argument '{}'.",
                    parsed.positionals[1]
                );
                std::process::exit(1);
            }
            let relay_addr = match resolve_cli_relay_addr(&parsed, &core) {
                Ok(a) => a,
                Err(e) => {
                    eprintln!("Relay error: {e}");
                    std::process::exit(1);
                }
            };
            let save_dir = parsed
                .dir
                .clone()
                .or_else(|| parsed.positionals.first().map(PathBuf::from))
                .unwrap_or(fallback_save_dir);

            let res = execute_cli_wormhole_receive(
                &core,
                relay_addr,
                &code,
                &save_dir,
                effective_auto_accept,
                parsed.json_output,
            )
            .await;
            persist_cli_state(&core, &data_dir, quick_save_mode_to_persist);

            match res {
                Ok(done) => {
                    if parsed.json_output {
                        let out = serde_json::json!({
                            "status": "received-wormhole",
                            "relay": relay_addr.to_string(),
                            "total_bytes": done.total_bytes,
                            "total_human": format_human_bytes(done.total_bytes),
                            "peer_name": done.peer_profile.display_name,
                            "peer_device_id": done.peer_profile.device_id,
                            "sas_digits": done.sas.digits,
                            "saved_files": done.saved_files.iter().map(|p| p.display().to_string()).collect::<Vec<_>>(),
                        });
                        println!(
                            "{}",
                            serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
                        );
                    } else {
                        println!(
                            "Wormhole received {} ({} bytes) from '{}' (SAS: {} {})",
                            format_human_bytes(done.total_bytes),
                            done.total_bytes,
                            done.peer_profile.display_name,
                            done.sas.digits,
                            done.sas.emojis.join(" ")
                        );
                        for path in done.saved_files {
                            println!("  Saved: {}", path.display());
                        }
                    }
                }
                Err(e) => {
                    eprintln!("Wormhole receive error: {e}");
                    std::process::exit(1);
                }
            }
        }

        "demo" => {
            println!("=== NexSend Live Discovery + Encrypted LAN Transfer Verification ===");

            let demo_host_settings = AppSettings {
                quick_save_mode: QuickSaveMode::On,
                ..AppSettings::default()
            };
            let demo_host = NexSendCore::new(
                demo_host_settings,
                DeviceFormFactor::Desktop,
                detect_host_platform(),
                "127.0.0.1",
                None,
            );

            let android_settings = AppSettings {
                device_name: "Pixel 9 Pro (Android)".to_string(),
                quick_save_mode: QuickSaveMode::On,
                ..AppSettings::default()
            };
            let android_core = NexSendCore::new(
                android_settings,
                DeviceFormFactor::Phone,
                DevicePlatform::Android,
                "127.0.0.1",
                None,
            );

            let Ok(tcp_listener) = TcpListener::bind("127.0.0.1:0").await else {
                eprintln!("Demo failed: unable to bind loopback TCP listener.");
                std::process::exit(1);
            };
            let windows_tcp_addr = match tcp_listener.local_addr() {
                Ok(a) => a,
                Err(e) => {
                    eprintln!("Demo failed: {e}");
                    std::process::exit(1);
                }
            };

            let android_udp = UdpDiscoveryNode::bind(
                SocketAddr::from(([127, 0, 0, 1], 0)),
                android_core.local_identity(),
                53319,
            )
            .await
            .expect("bind Android UDP");

            let windows_udp = UdpDiscoveryNode::bind(
                SocketAddr::from(([127, 0, 0, 1], 0)),
                demo_host.local_identity(),
                windows_tcp_addr.port(),
            )
            .await
            .expect("bind Desktop UDP");

            if let Ok(target) = windows_udp.local_addr() {
                let _ = android_udp.send_beacon(BeaconKind::Probe, target).await;
            }
            let _ = windows_udp.recv_and_process_once(&demo_host).await;
            let _ = android_udp.recv_and_process_once(&android_core).await;

            let android_snap = android_core.state_snapshot(2_000);
            let peer = &android_snap.nearby_devices[0];
            println!(
                "[Discovery] Android found '{}' at {} ({})",
                peer.profile.display_name,
                peer.endpoints[0].address,
                peer.connection_quality_label
            );

            let temp_dir =
                std::env::temp_dir().join(format!("nexsend_cli_{}", rand::random::<u32>()));
            let src_dir = temp_dir.join("src");
            let dst_dir = temp_dir.join("dst");
            let _ = tokio::fs::create_dir_all(&src_dir).await;

            let sample_file = src_dir.join("demo_photo.jpg");
            let sample_bytes: Vec<u8> = (0..65_536u32).map(|i| (i % 253) as u8).collect();
            let _ = tokio::fs::write(&sample_file, &sample_bytes).await;

            let _recv_sas = spawn_cli_event_assistant(demo_host.clone(), true, false);
            let _send_sas = spawn_cli_event_assistant(android_core.clone(), true, false);

            let recv_core = demo_host.clone();
            let dst_clone = dst_dir.clone();
            let recv_handle = tokio::spawn(async move {
                receive_once_over_lan(&recv_core, &tcp_listener, &dst_clone, BTreeMap::new()).await
            });

            let target_addr: SocketAddr = peer.endpoints[0].address.parse().expect("valid demo addr");
            let sent = send_files_over_lan(
                &android_core,
                target_addr,
                &next_transfer_id("cli-demo"),
                &[OutgoingFileSpec {
                    file_id: "img-1".to_string(),
                    relative_path: "Camera/demo_photo.jpg".to_string(),
                    local_disk_path: sample_file,
                    mime_type: "image/jpeg".to_string(),
                    content_kind: TransferContentKind::PhotoOrVideo,
                }],
                16 * 1024,
            )
            .await
            .expect("encrypted send succeeded");

            let received = recv_handle
                .await
                .unwrap()
                .expect("encrypted receive succeeded");

            println!(
                "[Security ] SAS Code Matched : {}  {} {} {} {}",
                sent.sas.digits,
                sent.sas.emojis[0],
                sent.sas.emojis[1],
                sent.sas.emojis[2],
                sent.sas.emojis[3]
            );
            println!(
                "[Transfer ] Verified & Saved : {} ({}, BLAKE3 root verified)",
                received.saved_files[0].display(),
                format_human_bytes(received.total_bytes)
            );

            let _ = tokio::fs::remove_dir_all(&temp_dir).await;
        }

        other => {
            eprintln!("Unknown command '{other}'. Run `nexsend-cli --help` for usage.");
            std::process::exit(1);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cli_flag_parser_extracts_options_and_rejects_bad_ports() {
        let args: Vec<String> = [
            "nexsend-cli",
            "send",
            "192.168.1.5:53319",
            "file1.txt",
            "file2.txt",
            "--yes",
            "--pin",
            "4321",
            "--dir",
            "/tmp/out",
            "--port",
            "54000",
            "--json",
        ]
        .iter()
        .map(|s| s.to_string())
        .collect();

        let parsed = parse_cli_args(&args).unwrap();
        assert_eq!(parsed.command, "send");
        assert_eq!(
            parsed.positionals,
            vec!["192.168.1.5:53319", "file1.txt", "file2.txt"]
        );
        assert!(parsed.auto_accept);
        assert!(parsed.json_output);
        assert_eq!(parsed.pin.as_deref(), Some("4321"));
        assert_eq!(parsed.dir, Some(PathBuf::from("/tmp/out")));
        assert_eq!(parsed.port, Some(54000));

        let bad: Vec<String> = ["nexsend-cli", "receive", "--port", "not_a_port"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        assert!(parse_cli_args(&bad).is_err());
    }

    #[test]
    fn cli_transfer_ids_are_unique() {
        let id1 = next_transfer_id("cli-send");
        let id2 = next_transfer_id("cli-send");
        assert_ne!(id1, id2);
        assert!(id1.starts_with("cli-send-"));
    }

    #[test]
    fn cli_bare_invocation_defaults_to_help_and_rejects_unknown_flags() {
        let bare = ["nexsend-cli".to_string()];
        assert_eq!(parse_cli_args(&bare).unwrap().command, "help");

        let help_short = ["nexsend-cli".to_string(), "-h".to_string()];
        assert_eq!(parse_cli_args(&help_short).unwrap().command, "help");

        let unknown_short = ["nexsend-cli".to_string(), "-z".to_string()];
        assert!(parse_cli_args(&unknown_short).is_err());

        let zero_port = [
            "nexsend-cli".to_string(),
            "receive".to_string(),
            "--port".to_string(),
            "0".to_string(),
        ];
        assert!(parse_cli_args(&zero_port).is_err());

        let zero_timeout = [
            "nexsend-cli".to_string(),
            "discover".to_string(),
            "--timeout".to_string(),
            "0".to_string(),
        ];
        assert!(parse_cli_args(&zero_timeout).is_err());

        let clamped_timeout = [
            "nexsend-cli".to_string(),
            "discover".to_string(),
            "--timeout".to_string(),
            "90".to_string(),
        ];
        assert_eq!(parse_cli_args(&clamped_timeout).unwrap().timeout_secs, 30);
    }

    #[test]
    fn cli_resolve_port_and_save_dir_handles_port_flag_and_positionals() {
        let fallback = PathBuf::from("./Downloads");

        // receive --port 54000 ./out
        let p1 = parse_cli_args(&[
            "nexsend-cli".into(),
            "receive".into(),
            "--port".into(),
            "54000".into(),
            "./out".into(),
        ])
        .unwrap();
        let (port1, dir1) = resolve_port_and_save_dir(&p1, 53319, fallback.clone()).unwrap();
        assert_eq!(port1, 54000);
        assert_eq!(dir1, PathBuf::from("./out"));

        // serve-web ./custom_dir (without port)
        let p2 = parse_cli_args(&["nexsend-cli".into(), "serve-web".into(), "./custom_dir".into()])
            .unwrap();
        let (port2, dir2) = resolve_port_and_save_dir(&p2, 53320, fallback.clone()).unwrap();
        assert_eq!(port2, 53320);
        assert_eq!(dir2, PathBuf::from("./custom_dir"));

        // receive 54123 ./inbox
        let p3 = parse_cli_args(&[
            "nexsend-cli".into(),
            "receive".into(),
            "54123".into(),
            "./inbox".into(),
        ])
        .unwrap();
        let (port3, dir3) = resolve_port_and_save_dir(&p3, 53319, fallback.clone()).unwrap();
        assert_eq!(port3, 54123);
        assert_eq!(dir3, PathBuf::from("./inbox"));

        // receive 54123
        let p4 = parse_cli_args(&["nexsend-cli".into(), "receive".into(), "54123".into()]).unwrap();
        let (port4, dir4) = resolve_port_and_save_dir(&p4, 53319, fallback.clone()).unwrap();
        assert_eq!(port4, 54123);
        assert_eq!(dir4, fallback);
    }

    #[test]
    fn cli_format_human_bytes_qr_and_local_probes() {
        assert_eq!(format_human_bytes(512), "512 B");
        assert_eq!(format_human_bytes(2048), "2.0 KB");
        assert_eq!(format_human_bytes(5 * 1024 * 1024), "5.0 MB");

        let qr = render_terminal_qr("http://192.168.1.25:53320/?code=123456").unwrap();
        assert!(qr.contains('█'));

        let (probe, details) = probe_local_diagnostics("127.0.0.1", detect_host_platform());
        assert!(probe.tcp_listener_reachable);
        assert!(probe.udp_broadcast_receiving);
        assert!(!details.is_empty());
    }

    async fn send_raw_http_request(addr: SocketAddr, raw_req: &[u8]) -> (u16, String, Vec<u8>) {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let mut stream = tokio::net::TcpStream::connect(addr).await.unwrap();
        stream.write_all(raw_req).await.unwrap();
        stream.flush().await.unwrap();
        let mut resp = Vec::new();
        stream.read_to_end(&mut resp).await.unwrap();
        let split_idx = resp
            .windows(4)
            .position(|w| w == b"\r\n\r\n")
            .expect("valid HTTP response headers");
        let headers = String::from_utf8_lossy(&resp[..split_idx]).to_string();
        let status = headers
            .lines()
            .next()
            .and_then(|l| l.split_whitespace().nth(1))
            .and_then(|s| s.parse::<u16>().ok())
            .expect("HTTP status code");
        (status, headers, resp[split_idx + 4..].to_vec())
    }

    #[tokio::test]
    async fn cli_serve_web_yes_end_to_end_info_download_and_text_post() {
        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_cli_web_e2e_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let share_dir = temp_root.join("shared");
        let save_dir = temp_root.join("downloads");
        tokio::fs::create_dir_all(&share_dir).await.unwrap();
        tokio::fs::create_dir_all(&save_dir).await.unwrap();

        let shared_file = share_dir.join("release_bundle.txt");
        let expected_bytes = b"NexSend headless serve-web integration payload!\n";
        tokio::fs::write(&shared_file, expected_bytes).await.unwrap();

        let shared_sub = share_dir.join("docs_folder");
        tokio::fs::create_dir_all(&shared_sub).await.unwrap();
        tokio::fs::write(shared_sub.join("readme.md"), b"# Folder Share\n")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::On,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );
        let mut ev_rx = core.subscribe_events();

        let (server, assistant) = prepare_serve_web_server(
            &core,
            "127.0.0.1:0".parse().unwrap(),
            save_dir.clone(),
            &[shared_file.clone(), shared_sub.clone()],
            true,
            true,
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        let core_srv = core.clone();
        let accept_loop = tokio::spawn(async move {
            while let Ok((stream, peer_addr, dir)) = server.accept_connection().await {
                let c = core_srv.clone();
                tokio::spawn(async move {
                    let _ = nexsend_core::net_web_share::serve_http_stream(stream, peer_addr, c, dir)
                        .await;
                });
            }
        });

        // 1. Fetch `/api/v1/info` without hanging at 403 visitor approval
        let info_req = format!(
            "GET /api/v1/info HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
            addr.port()
        );
        let (status, _hdrs, body) = send_raw_http_request(addr, info_req.as_bytes()).await;
        assert_eq!(status, 200);
        let info: nexsend_core::net_web_share::BrowserPortalInfoResponse =
            serde_json::from_slice(&body).unwrap();
        assert!(info.visitor_approved);
        assert_eq!(info.shared_items.len(), 2);
        let file_item = info
            .shared_items
            .iter()
            .find(|i| !i.is_folder)
            .expect("shared file item");
        let folder_item = info
            .shared_items
            .iter()
            .find(|i| i.is_folder)
            .expect("shared folder item");
        assert_eq!(folder_item.size_bytes, b"# Folder Share\n".len() as u64);

        // 2. Download the shared file directly without hanging at 403
        let dl_req = format!(
            "GET /api/v1/download/{} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
            file_item.item_id,
            addr.port()
        );
        let (dl_status, _, dl_body) = send_raw_http_request(addr, dl_req.as_bytes()).await;
        assert_eq!(dl_status, 200);
        assert_eq!(dl_body, expected_bytes);

        // 3. POST `/api/v1/text` snippet with same-origin header
        let text_payload = "Hello from CLI Web Share test!";
        let post_req = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: 127.0.0.1:{0}\r\nOrigin: http://127.0.0.1:{0}\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: {1}\r\nConnection: close\r\n\r\n{2}",
            addr.port(),
            text_payload.len(),
            text_payload
        );
        let (post_status, _, post_body) = send_raw_http_request(addr, post_req.as_bytes()).await;
        assert_eq!(
            post_status,
            200,
            "unexpected POST /api/v1/text response: {}",
            String::from_utf8_lossy(&post_body)
        );

        let mut saw_text_event = false;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
        while tokio::time::Instant::now() < deadline {
            if let Ok(Ok(CoreEvent::IncomingTextReceived { text_content, .. })) =
                tokio::time::timeout(Duration::from_millis(200), ev_rx.recv()).await
            {
                if text_content == text_payload {
                    saw_text_event = true;
                    break;
                }
            }
        }
        assert!(saw_text_event, "expected IncomingTextReceived event from POST /api/v1/text");

        accept_loop.abort();
        assistant.abort();
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn cli_receive_and_send_nested_folder_preserves_empty_dirs_and_mtime() {
        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_cli_send_recv_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let src_project = temp_root.join("SampleProject");
        let nested_docs = src_project.join("docs");
        let empty_leaf = src_project.join("empty_artifacts");
        let dst_dir = temp_root.join("inbox");
        tokio::fs::create_dir_all(&nested_docs).await.unwrap();
        tokio::fs::create_dir_all(&empty_leaf).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let src_file = nested_docs.join("spec.md");
        let file_bytes = b"CLI E2E folder + mtime + empty-dir test\n".repeat(128);
        tokio::fs::write(&src_file, &file_bytes).await.unwrap();

        // Set a deterministic historical modification timestamp (2023-11-14T22:13:20Z = 1_700_000_000_000 ms)
        let target_mtime_ms: u64 = 1_700_000_000_000;
        let target_mtime = UNIX_EPOCH + Duration::from_millis(target_mtime_ms);
        {
            let f = std::fs::OpenOptions::new()
                .write(true)
                .open(&src_file)
                .unwrap();
            f.set_modified(target_mtime).unwrap();
        }

        let receiver_core = NexSendCore::new(
            AppSettings {
                device_name: "CLI Receiver".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );
        let sender_core = NexSendCore::new(
            AppSettings {
                device_name: "CLI Sender".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let recv_addr = listener.local_addr().unwrap();

        let rx_core = receiver_core.clone();
        let rx_dst = dst_dir.clone();
        let recv_handle = tokio::spawn(async move {
            execute_cli_receive_once(&rx_core, &listener, &rx_dst, true, true).await
        });

        let (_tid, item_count, sent_done) = execute_cli_send_paths(
            &sender_core,
            &recv_addr.to_string(),
            std::slice::from_ref(&src_project),
            None,
            2,
            true,
            true,
        )
        .await
        .unwrap();
        assert_eq!(item_count, 2, "expected 1 file + 1 empty directory manifest");
        assert_eq!(sent_done.total_bytes, file_bytes.len() as u64);

        let recv_done = recv_handle.await.unwrap().unwrap();
        assert_eq!(recv_done.total_bytes, file_bytes.len() as u64);

        let received_file = dst_dir.join("SampleProject/docs/spec.md");
        let received_empty_dir = dst_dir.join("SampleProject/empty_artifacts");
        assert_eq!(
            tokio::fs::read(&received_file).await.unwrap(),
            file_bytes
        );
        assert!(
            tokio::fs::metadata(&received_empty_dir)
                .await
                .unwrap()
                .is_dir(),
            "empty subdirectory must be created on receiver"
        );

        let actual_mtime_ms = tokio::fs::metadata(&received_file)
            .await
            .unwrap()
            .modified()
            .unwrap()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;
        assert!(
            actual_mtime_ms.abs_diff(target_mtime_ms) <= 2_000,
            "expected preserved mtime ~{target_mtime_ms} ms, got {actual_mtime_ms} ms"
        );

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn cli_send_text_resolves_pairing_uri_and_peer_name_over_loopback() {
        use nexsend_core::discovery::VisibilityMode;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_cli_target_res_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tx_port = listener.local_addr().unwrap().port();

        let receiver_core = NexSendCore::new(
            AppSettings {
                device_name: "HiddenVaultHost".to_string(),
                transfer_port: tx_port,
                visibility_mode: VisibilityMode::Hidden,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let udp_rx = Arc::new(
            UdpDiscoveryNode::bind(
                "127.0.0.1:0".parse().unwrap(),
                receiver_core.local_identity(),
                tx_port,
            )
            .await
            .unwrap(),
        );
        let disc_port = udp_rx.local_addr().unwrap().port();
        let udp_rx_bg = udp_rx.clone();
        let rx_core_bg = receiver_core.clone();
        let udp_loop = tokio::spawn(async move {
            loop {
                if udp_rx_bg.recv_and_process_once(&rx_core_bg).await.is_err() {
                    break;
                }
            }
        });

        let sender_core = NexSendCore::new(
            AppSettings {
                device_name: "CliTextSender".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );

        let rx_core_for_tcp = receiver_core.clone();
        let dst_clone = temp_root.clone();
        let recv_handle = tokio::spawn(async move {
            execute_cli_receive_once(&rx_core_for_tcp, &listener, &dst_clone, true, true).await
        });

        let hidden_code = receiver_core.local_short_access_code();
        let (_tid, done) = execute_cli_send_text(
            &sender_core,
            &hidden_code,
            "Secret note via Hidden 6-digit code",
            Some(disc_port),
            2,
            true,
        )
        .await
        .unwrap();
        assert_eq!(done.peer_profile.display_name, "HiddenVaultHost");

        let rx_done = recv_handle.await.unwrap().unwrap();
        assert_eq!(
            rx_done.total_bytes,
            "Secret note via Hidden 6-digit code".len() as u64
        );

        udp_loop.abort();
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn cli_parses_relay_wormhole_and_sync_flags_and_subcommands() {
        let wh_send: Vec<String> = [
            "nexsend-cli",
            "wormhole-send",
            "--relay",
            "127.0.0.1:53325",
            "--code",
            "ALPHA-9921",
            "report.pdf",
            "--yes",
            "--json",
        ]
        .iter()
        .map(|s| s.to_string())
        .collect();
        let parsed = parse_cli_args(&wh_send).unwrap();
        assert_eq!(parsed.command, "wormhole-send");
        assert_eq!(parsed.relay.as_deref(), Some("127.0.0.1:53325"));
        assert_eq!(parsed.code.as_deref(), Some("ALPHA-9921"));
        assert_eq!(parsed.positionals, vec!["report.pdf"]);
        assert!(parsed.auto_accept);
        assert!(parsed.json_output);

        let relay_srv: Vec<String> = ["nexsend-cli", "serve-relay", "--port", "53325"]
            .iter()
            .map(|s| s.to_string())
            .collect();
        let parsed_srv = parse_cli_args(&relay_srv).unwrap();
        assert_eq!(parsed_srv.command, "serve-relay");
        assert_eq!(parsed_srv.port, Some(53325));
    }

    #[tokio::test]
    async fn cli_wormhole_send_receive_and_incremental_sync_end_to_end() {
        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_cli_wh_sync_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let src_folder = temp_root.join("ProjectSync");
        let wormhole_inbox = temp_root.join("wh_inbox");
        let sync_inbox = temp_root.join("sync_inbox");
        tokio::fs::create_dir_all(&src_folder).await.unwrap();
        tokio::fs::create_dir_all(&wormhole_inbox).await.unwrap();
        tokio::fs::create_dir_all(&sync_inbox).await.unwrap();

        let f1 = src_folder.join("notes.txt");
        tokio::fs::write(&f1, b"Cross-network wormhole + CLI sync payload\n")
            .await
            .unwrap();

        // 1. Live self-hosted RelayServer + CLI wormhole-send / wormhole-receive
        let relay = nexsend_core::relay_net::RelayServer::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap();
        let relay_addr = relay.local_addr();
        let relay_handle = relay.spawn();

        let wh_sender = NexSendCore::new(
            AppSettings {
                device_name: "CLI Wormhole Sender".to_string(),
                enable_lan_wifi: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );
        let wh_receiver = NexSendCore::new(
            AppSettings {
                device_name: "CLI Wormhole Receiver".to_string(),
                enable_lan_wifi: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );

        let rx_core = wh_receiver.clone();
        let rx_dir = wormhole_inbox.clone();
        let rx_join = tokio::spawn(async move {
            execute_cli_wormhole_receive(&rx_core, relay_addr, "CLI-WH-7742", &rx_dir, true, true)
                .await
        });

        let (_wh_tid, wh_sent) = execute_cli_wormhole_send(
            &wh_sender,
            relay_addr,
            "CLI-WH-7742",
            std::slice::from_ref(&f1),
            true,
            true,
        )
        .await
        .unwrap();
        let wh_received = rx_join.await.unwrap().unwrap();
        assert_eq!(wh_sent.sas.digits, wh_received.sas.digits);
        assert_eq!(
            tokio::fs::read(wormhole_inbox.join("notes.txt"))
                .await
                .unwrap(),
            b"Cross-network wormhole + CLI sync payload\n"
        );
        relay_handle.shutdown().await;

        // 2. CLI incremental `sync <TARGET> <FOLDER>`: Round 1 transfers 1 file, Round 2 transfers 0 files
        let sync_rx_core = NexSendCore::new(
            AppSettings {
                device_name: "CLI Sync Host".to_string(),
                quick_save_mode: QuickSaveMode::On,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );
        let sync_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let sync_addr = sync_listener.local_addr().unwrap();
        let sync_rx_bg = sync_rx_core.clone();
        let sync_dst_bg = sync_inbox.clone();
        let sync_srv = tokio::spawn(async move {
            while let Ok((stream, _)) = sync_listener.accept().await {
                let c = sync_rx_bg.clone();
                let d = sync_dst_bg.clone();
                // Incremental sync compares against existing files, so the receiving host
                // has to trust the sender: `receive --yes --trust-senders`.
                let _a = spawn_cli_event_assistant_with_trust(c.clone(), true, false, true);
                let _ = nexsend_core::net_transport::receive_stream_over_lan(
                    &c,
                    stream,
                    &d,
                    BTreeMap::new(),
                )
                .await;
            }
        });

        let sync_tx_core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            detect_host_platform(),
            "127.0.0.1",
            None,
        );

        let (_tid1, sum1) = execute_cli_folder_sync(
            &sync_tx_core,
            &sync_addr.to_string(),
            &src_folder,
            None,
            2,
            true,
            true,
        )
        .await
        .unwrap();
        assert_eq!(sum1.transferred_files_count, 1);
        assert_eq!(sum1.skipped_unchanged_count, 0);

        let (_tid2, sum2) = execute_cli_folder_sync(
            &sync_tx_core,
            &sync_addr.to_string(),
            &src_folder,
            None,
            2,
            true,
            true,
        )
        .await
        .unwrap();
        assert_eq!(sum2.transferred_files_count, 0);
        assert_eq!(sum2.skipped_unchanged_count, 1);

        sync_srv.abort();
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }
}
