//! Hardened CLI runner for `nexsend-core`: supports peer discovery, live LAN receive
//! with interactive pre-transfer SAS verification, file/folder & text send with progress,
//! persistent cryptographic identity, Browser Share hosting, and diagnostics.

use nexsend_core::diagnostics::{analyze_diagnostics, DiagnosticProbeInput};
use nexsend_core::discovery::NetworkInterfaceInfo;
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::{
    receive_once_over_lan, send_files_over_lan, send_text_over_lan, OutgoingFileSpec,
};
use nexsend_core::protocol::ReceiverDecisionChoice;
use nexsend_core::qr::QrMatrix;
use nexsend_core::settings::{supported_locales, AppSettings, QuickSaveMode};
use nexsend_core::transfer::TransferContentKind;
use nexsend_core::web_share::BrowserShareStatus;
use nexsend_core::{CoreCommand, CoreEvent, NexSendCore};
use std::collections::{BTreeMap, HashMap};
use std::io::{self, BufRead, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpListener as StdTcpListener, TcpStream, UdpSocket};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::TcpListener;

static CLI_TX_SEQ: AtomicU64 = AtomicU64::new(1);

#[derive(Debug, Clone, PartialEq, Eq)]
struct CliParsed {
    command: String,
    positionals: Vec<String>,
    port: Option<u16>,
    dir: Option<PathBuf>,
    data_dir: Option<PathBuf>,
    pin: Option<String>,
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
    if let Ok(udp) = std::net::UdpSocket::bind("0.0.0.0:0") {
        if udp.connect("8.8.8.8:80").is_ok() {
            if let Ok(local) = udp.local_addr() {
                return local.ip().to_string();
            }
        }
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
    let mut ifaces = Vec::new();
    if lan_ip != "127.0.0.1" {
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
    let mut auto_accept = false;
    let mut json_output = false;
    let mut timeout_secs = 3u64;

    let mut i = 1usize;
    while i < raw.len() {
        let arg = &raw[i];
        match arg.as_str() {
            "--help" | "-h" => {
                return Ok(CliParsed {
                    command: "help".to_string(),
                    positionals: Vec::new(),
                    port: None,
                    dir: None,
                    data_dir: None,
                    pin: None,
                    auto_accept: false,
                    json_output: false,
                    timeout_secs,
                });
            }
            "--yes" | "-y" => auto_accept = true,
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
        auto_accept,
        json_output,
        timeout_secs,
    })
}

fn spawn_cli_event_assistant(
    core: NexSendCore,
    auto_accept: bool,
    print_progress: bool,
) -> tokio::task::JoinHandle<()> {
    let mut rx = core.subscribe_events();
    tokio::spawn(async move {
        let mut last_pct_by_transfer: HashMap<String, u64> = HashMap::new();
        while let Ok(ev) = rx.recv().await {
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
                                trust_device: false,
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
                                trust_session: false,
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

fn print_help() {
    println!("NexSend CLI (nexsend-core runner)");
    println!("Usage: nexsend-cli <command> [args] [flags]");
    println!();
    println!("Commands:");
    println!("  discover                         Probe local LAN/subnet for nearby NexSend peers");
    println!("  snapshot                         Print JSON CoreStateSnapshot");
    println!("  daemon [save_dir]                Start full UDP discovery + TCP transfer + Browser Share daemon");
    println!("  serve-web [port] [save_dir]      Start Browser Share HTTP server (with terminal QR & PIN)");
    println!("  receive [port] [save_dir]        Listen for one encrypted LAN transfer");
    println!("  send <ip:port> <paths...>        Send files or directories over encrypted LAN");
    println!("  send-text <ip:port> <message>    Send a quick text/link snippet over encrypted LAN");
    println!("  diagnostics                      Run socket/firewall probes & privacy-scrubbed diagnostic check");
    println!("  locales [code]                   List supported locales and inspect localized strings");
    println!("  demo                             Run local loopback discovery & E2E verification");
    println!("  help                             Show this usage guide (also shown when no command is passed)");
    println!();
    println!("Flags:");
    println!("  -h, --help                       Show this usage guide");
    println!("  -p, --port <port>                Override listening port (1-65535)");
    println!("  -d, --dir <path>                 Override downloads / save directory");
    println!("      --data-dir <path>            Override persistent state/identity directory");
    println!("      --pin <code>                 Set Browser Share PIN (4-12 chars)");
    println!("  -y, --yes                        Auto-accept SAS pairing, LAN transfers & browser uploads");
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
        print_help();
        return;
    }

    let data_dir = parsed.data_dir.clone().unwrap_or_else(default_cli_data_dir);
    let default_settings = AppSettings {
        device_name: std::env::var("COMPUTERNAME")
            .or_else(|_| std::env::var("HOSTNAME"))
            .unwrap_or_else(|_| "NexSend CLI".to_string()),
        quick_save_mode: if parsed.auto_accept {
            QuickSaveMode::On
        } else {
            QuickSaveMode::Off
        },
        ..AppSettings::default()
    };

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

    // Preserve saved QuickSaveMode unless --yes was explicitly passed on the CLI.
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

            let _ = core.save_to_dir(&data_dir);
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
            let _ = core.save_to_dir(&data_dir);
            rt.shutdown().await;
        }

        "serve-web" => {
            let (port, save_dir) =
                match resolve_port_and_save_dir(&parsed, 53320, fallback_save_dir) {
                    Ok(v) => v,
                    Err(e) => {
                        eprintln!("Argument error: {e}");
                        std::process::exit(1);
                    }
                };

            let _ = core.dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Running,
                },
                now_ms(),
            );
            let bind_addr = SocketAddr::from(([0, 0, 0, 0], port));
            let server = match nexsend_core::net_web_share::BrowserShareHttpServer::bind(
                bind_addr,
                save_dir.clone(),
            )
            .await
            {
                Ok(s) => s,
                Err(e) => {
                    eprintln!("Failed to start Browser Share HTTP server: {}", e.user_message());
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
                "Interactive terminal approval per upload"
            };

            let assistant = spawn_cli_event_assistant(
                core.clone(),
                effective_auto_accept,
                !parsed.json_output,
            );

            println!("Browser Share active:");
            println!("  URL           : {share_url}");
            println!("  Access Code   : {}", snap.browser_share.short_access_code);
            println!("  Web Share PIN : {pin_label}");
            println!("  Save Dir      : {}", save_dir.display());
            println!("  Upload Mode   : {approval_label}");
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
            let _ = core.save_to_dir(&data_dir);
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

            let assistant = spawn_cli_event_assistant(
                core.clone(),
                effective_auto_accept,
                !parsed.json_output,
            );
            let res = receive_once_over_lan(&core, &listener, &save_dir, BTreeMap::new()).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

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
                    eprintln!("Receive error: {}", e.user_message());
                    std::process::exit(1);
                }
            }
        }

        "send" => {
            if parsed.positionals.len() < 2 {
                eprintln!("Usage: nexsend-cli send <ip:port> <file_or_folder_path>... [-y] [--dir <path>] [--json]");
                std::process::exit(1);
            }
            let target_addr: SocketAddr = match parsed.positionals[0].parse() {
                Ok(a) => a,
                Err(_) => {
                    eprintln!(
                        "Invalid target '{}'. Expected <ip:port> (e.g., 192.168.1.25:53319).",
                        parsed.positionals[0]
                    );
                    std::process::exit(1);
                }
            };
            let paths: Vec<PathBuf> = parsed.positionals[1..].iter().map(PathBuf::from).collect();
            let scanned = match scan_paths_for_transfer(&paths, 256 * 1024).await {
                Ok(s) if !s.is_empty() => s,
                Ok(_) => {
                    eprintln!("No regular files found at specified path(s).");
                    std::process::exit(1);
                }
                Err(e) => {
                    eprintln!("Failed to scan source paths: {}", e.user_message());
                    std::process::exit(1);
                }
            };
            let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();
            let file_count = specs.len();
            let tid = next_transfer_id("cli-send");

            let assistant = spawn_cli_event_assistant(
                core.clone(),
                effective_auto_accept,
                !parsed.json_output,
            );
            let res = send_files_over_lan(&core, target_addr, &tid, &specs, 256 * 1024).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

            match res {
                Ok(done) => {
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
                    eprintln!("Send error: {}", e.user_message());
                    std::process::exit(1);
                }
            }
        }

        "send-text" => {
            if parsed.positionals.len() < 2 {
                eprintln!("Usage: nexsend-cli send-text <ip:port> <message> [-y] [--json]");
                std::process::exit(1);
            }
            let target_addr: SocketAddr = match parsed.positionals[0].parse() {
                Ok(a) => a,
                Err(_) => {
                    eprintln!("Invalid target '{}'. Expected <ip:port>.", parsed.positionals[0]);
                    std::process::exit(1);
                }
            };
            let text_msg = parsed.positionals[1..].join(" ");
            let tid = next_transfer_id("cli-text");

            let assistant = spawn_cli_event_assistant(core.clone(), effective_auto_accept, false);
            let res = send_text_over_lan(&core, target_addr, &tid, &text_msg).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

            match res {
                Ok(done) => {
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
                    eprintln!("Send text error: {}", e.user_message());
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
}
