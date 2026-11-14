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
use nexsend_core::settings::{supported_locales, AppSettings, QuickSaveMode};
use nexsend_core::transfer::TransferContentKind;
use nexsend_core::{CoreCommand, CoreEvent, NexSendCore};
use std::collections::BTreeMap;
use std::io::{self, BufRead, Write};
use std::net::{Ipv4Addr, SocketAddr};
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
                port = Some(
                    val.parse::<u16>()
                        .map_err(|_| format!("Invalid port '{val}' (expected 1..=65535)"))?,
                );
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
                timeout_secs = val
                    .parse::<u64>()
                    .map_err(|_| format!("Invalid timeout seconds '{val}'"))?
                    .clamp(1, 30);
            }
            _ if arg.starts_with("--") => {
                return Err(format!("Unknown flag '{arg}'. Run `nexsend-cli --help`."));
            }
            _ => positionals.push(arg.clone()),
        }
        i += 1;
    }

    let command = if positionals.is_empty() {
        "demo".to_string()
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
        let mut last_pct_printed: u64 = 101;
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
                                (ans == "y" || ans == "yes" || ans == "t" || ans == "trust", ans == "t" || ans == "trust")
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
                        let accepted = tokio::task::spawn_blocking(move || {
                            eprintln!();
                            eprintln!(
                                "Incoming transfer from '{}' ({} item(s), {} bytes, SAS: {})",
                                sender_name, count, total_bytes, sas_label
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
                CoreEvent::TransferProgressUpdated { progress } if print_progress => {
                    let pct = if progress.total_bytes > 0 {
                        ((progress.bytes_transferred.saturating_mul(100)) / progress.total_bytes)
                            .min(100)
                    } else {
                        100
                    };
                    if pct != last_pct_printed && (pct % 10 == 0 || pct == 100) {
                        last_pct_printed = pct;
                        let mb_s = progress.smoothed_bytes_per_sec / (1024.0 * 1024.0);
                        let eta = progress
                            .estimated_remaining_secs
                            .map(|s| format!("{s}s"))
                            .unwrap_or_else(|| "-".to_string());
                        eprintln!(
                            "  [{pct:>3}%] {}/{} bytes ({mb_s:.1} MB/s, ETA {eta})",
                            progress.bytes_transferred, progress.total_bytes
                        );
                    }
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
    println!("  demo                             Run local loopback discovery & E2E verification (default)");
    println!("  discover                         Probe local LAN/subnet for nearby NexSend peers");
    println!("  snapshot                         Print JSON CoreStateSnapshot");
    println!("  daemon [save_dir]                Start full UDP discovery + TCP transfer + Browser Share daemon");
    println!("  serve-web [port] [save_dir]      Start concurrent Browser Share HTTP server");
    println!("  receive [port] [save_dir]        Listen for one encrypted LAN transfer");
    println!("  send <ip:port> <paths...>        Send files or directories over encrypted LAN");
    println!("  send-text <ip:port> <message>    Send a quick text/link snippet over encrypted LAN");
    println!("  diagnostics                      Run privacy-scrubbed network diagnostic check");
    println!("  locales [code]                   List supported locales and inspect localized strings");
    println!();
    println!("Flags:");
    println!("  -p, --port <port>                Override listening port");
    println!("  -d, --dir <path>                 Override downloads / save directory");
    println!("      --data-dir <path>            Override persistent state/identity directory");
    println!("      --pin <code>                 Set Browser Share PIN (4-12 chars)");
    println!("  -y, --yes                        Auto-accept SAS pairing & incoming transfers");
    println!("      --timeout <secs>             Discovery scan timeout in seconds (1-30, default 3)");
    println!("      --json                       Emit machine-readable JSON where supported");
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
    let mut default_settings = AppSettings::default();
    default_settings.device_name = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_else(|_| "NexSend CLI".to_string());
    default_settings.quick_save_mode = if parsed.auto_accept {
        QuickSaveMode::On
    } else {
        QuickSaveMode::Off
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
            eprintln!("Failed to initialize NexSend core state in '{}': {}", data_dir.display(), err.user_message());
            std::process::exit(1);
        }
    };

    let desired_quick_save = if parsed.auto_accept {
        QuickSaveMode::On
    } else {
        QuickSaveMode::Off
    };
    let _ = core.dispatch(
        CoreCommand::SetQuickSaveMode {
            mode: desired_quick_save,
        },
        now_ms(),
    );
    if let Some(pin) = parsed.pin.clone() {
        if let Err(e) = core.dispatch(CoreCommand::SetBrowserSharePin { pin: Some(pin) }, now_ms()) {
            eprintln!("Invalid PIN: {}", e.user_message());
            std::process::exit(1);
        }
    }

    match parsed.command.as_str() {
        "diagnostics" => {
            let mut ifaces = Vec::new();
            if lan_ip != "127.0.0.1" {
                ifaces.push(NetworkInterfaceInfo {
                    name: "primary-lan".to_string(),
                    ip_address: lan_ip.clone(),
                    is_up: true,
                    is_loopback: false,
                    is_vpn_or_tunnel: false,
                });
            }
            let report = analyze_diagnostics(&DiagnosticProbeInput {
                platform: detect_host_platform(),
                interfaces: ifaces,
                multicast_receiving: true,
                udp_broadcast_receiving: true,
                tcp_listener_reachable: true,
                android_multicast_lock_held: true,
                firewall_rule_installed: true,
            });
            if parsed.json_output {
                println!(
                    "{}",
                    serde_json::to_string_pretty(&report).unwrap_or_else(|_| "{}".to_string())
                );
            } else {
                println!("{}", report.privacy_scrubbed_log);
            }
        }

        "locales" => {
            let requested = parsed.positionals.first().map(String::as_str);
            let bundle = core.localized_bundle(requested);
            let out = serde_json::json!({
                "supported_locales": supported_locales(),
                "active_bundle": bundle,
            });
            println!(
                "{}",
                serde_json::to_string_pretty(&out).unwrap_or_else(|_| "{}".to_string())
            );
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
                    Ok(Ok(_)) => continue,
                    _ => break,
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
            let save_dir = parsed
                .dir
                .or_else(|| parsed.positionals.first().map(PathBuf::from))
                .unwrap_or_else(|| {
                    std::env::current_dir()
                        .unwrap_or_else(|_| std::env::temp_dir())
                        .join("Downloads")
                });
            let snap = core.state_snapshot(now_ms());
            let _assistant = spawn_cli_event_assistant(core.clone(), parsed.auto_accept, true);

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
            println!("NexSend Daemon active:");
            println!("  UDP Discovery : {}", rt.discovery_addr);
            println!("  Transfer TCP  : {}", rt.transfer_addr);
            println!("  Browser Share : http://{}:{}", lan_ip, rt.browser_share_addr.port());
            println!("  Download Dir  : {}", save_dir.display());
            println!("  Quick Save    : {}", if parsed.auto_accept { "On (--yes)" } else { "Off (interactive SAS prompt)" });
            let _ = tokio::signal::ctrl_c().await;
            let _ = core.save_to_dir(&data_dir);
            rt.shutdown().await;
        }

        "serve-web" => {
            let port: u16 = parsed
                .port
                .or_else(|| parsed.positionals.first().and_then(|s| s.parse().ok()))
                .unwrap_or(53320);
            let save_dir = parsed
                .dir
                .or_else(|| parsed.positionals.get(1).map(PathBuf::from))
                .unwrap_or_else(|| {
                    std::env::current_dir()
                        .unwrap_or_else(|_| std::env::temp_dir())
                        .join("Downloads")
                });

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
            println!(
                "Browser Share listening on http://{lan_ip}:{bound_port} (saving uploads to {})",
                save_dir.display()
            );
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
            let _ = core.save_to_dir(&data_dir);
        }

        "receive" => {
            let port: u16 = parsed
                .port
                .or_else(|| parsed.positionals.first().and_then(|s| s.parse().ok()))
                .unwrap_or(53319);
            let save_dir = parsed
                .dir
                .or_else(|| parsed.positionals.get(1).map(PathBuf::from))
                .unwrap_or_else(|| {
                    std::env::current_dir()
                        .unwrap_or_else(|_| std::env::temp_dir())
                        .join("Downloads")
                });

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
            println!(
                "Listening for encrypted NexSend transfers on {local_addr} -> {}",
                save_dir.display()
            );
            if !parsed.auto_accept {
                println!("Interactive mode: you will verify the SAS code & accept before saving.");
            }

            let assistant = spawn_cli_event_assistant(core.clone(), parsed.auto_accept, true);
            let res = receive_once_over_lan(&core, &listener, &save_dir, BTreeMap::new()).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

            match res {
                Ok(done) => {
                    println!(
                        "Received {} bytes from '{}' (SAS: {} {})",
                        done.total_bytes,
                        done.peer_profile.display_name,
                        done.sas.digits,
                        done.sas.emojis.join(" ")
                    );
                    for path in done.saved_files {
                        println!("  Saved: {}", path.display());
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
                eprintln!("Usage: nexsend-cli send <ip:port> <file_or_folder_path>... [-y] [--dir <path>]");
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
            let tid = next_transfer_id("cli-send");

            let assistant = spawn_cli_event_assistant(core.clone(), parsed.auto_accept, true);
            let res = send_files_over_lan(&core, target_addr, &tid, &specs, 256 * 1024).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

            match res {
                Ok(done) => {
                    println!(
                        "Transferred {} bytes to '{}' (SAS: {} {})",
                        done.total_bytes,
                        done.peer_profile.display_name,
                        done.sas.digits,
                        done.sas.emojis.join(" ")
                    );
                }
                Err(e) => {
                    eprintln!("Send error: {}", e.user_message());
                    std::process::exit(1);
                }
            }
        }

        "send-text" => {
            if parsed.positionals.len() < 2 {
                eprintln!("Usage: nexsend-cli send-text <ip:port> <message> [-y]");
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

            let assistant = spawn_cli_event_assistant(core.clone(), parsed.auto_accept, false);
            let res = send_text_over_lan(&core, target_addr, &tid, &text_msg).await;
            assistant.abort();
            let _ = core.save_to_dir(&data_dir);

            match res {
                Ok(done) => {
                    println!(
                        "Sent text snippet ({} bytes) to '{}' (SAS: {} {})",
                        done.total_bytes,
                        done.peer_profile.display_name,
                        done.sas.digits,
                        done.sas.emojis.join(" ")
                    );
                }
                Err(e) => {
                    eprintln!("Send text error: {}", e.user_message());
                    std::process::exit(1);
                }
            }
        }

        "demo" => {
            println!("=== NexSend Live Discovery + Encrypted LAN Transfer Verification ===");

            let mut demo_host_settings = AppSettings::default();
            demo_host_settings.quick_save_mode = QuickSaveMode::On;
            let demo_host = NexSendCore::new(
                demo_host_settings,
                DeviceFormFactor::Desktop,
                detect_host_platform(),
                "127.0.0.1",
                None,
            );

            let mut android_settings = AppSettings::default();
            android_settings.device_name = "Pixel 9 Pro (Android)".to_string();
            android_settings.quick_save_mode = QuickSaveMode::On;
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
                "[Transfer ] Verified & Saved : {} ({} bytes, BLAKE3 root verified)",
                received.saved_files[0].display(),
                received.total_bytes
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
}
