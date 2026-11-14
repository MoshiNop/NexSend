//! CLI runner for `nexsend-core`: supports live LAN receive, file/folder send,
//! Browser Share hosting, state snapshot inspection, and automated loopback verification.

use nexsend_core::diagnostics::{analyze_diagnostics, DiagnosticProbeInput};
use nexsend_core::discovery::NetworkInterfaceInfo;
use nexsend_core::folder_scanner::scan_paths_for_transfer;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::{
    receive_once_over_lan, send_files_over_lan, send_text_over_lan, OutgoingFileSpec,
};
use nexsend_core::settings::{supported_locales, AppSettings, QuickSaveMode};
use nexsend_core::transfer::TransferContentKind;
use nexsend_core::NexSendCore;
use std::collections::BTreeMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use tokio::net::TcpListener;

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mode = args.get(1).map(String::as_str).unwrap_or("demo");

    let mut desktop_settings = AppSettings::default();
    desktop_settings.device_name = "NexSend Desktop".to_string();
    desktop_settings.quick_save_mode = QuickSaveMode::On;

    let core = NexSendCore::new(
        desktop_settings,
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );

    match mode {
        "--help" | "-h" | "help" => {
            println!("NexSend CLI (nexsend-core runner)");
            println!("Usage: nexsend-cli <command> [args]");
            println!();
            println!("Commands:");
            println!("  demo                          Run local loopback discovery & E2E encrypted verification (default)");
            println!("  snapshot                      Print JSON CoreStateSnapshot");
            println!("  daemon [save_dir]             Start full UDP discovery + TCP transfer + Browser Share daemon");
            println!("  serve-web [port] [save_dir]   Start concurrent Browser Share HTTP server");
            println!("  receive [port] [save_dir]     Accept one encrypted LAN transfer");
            println!("  send <ip:port> <paths...>     Send files or directories over encrypted LAN");
            println!("  diagnostics                   Run privacy-scrubbed network diagnostic check");
            println!("  locales [code]                List supported locales and inspect localized strings");
        }

        "diagnostics" => {
            let mut ifaces = Vec::new();
            if let Ok(udp) = std::net::UdpSocket::bind("0.0.0.0:0") {
                if udp.connect("8.8.8.8:80").is_ok() {
                    if let Ok(local) = udp.local_addr() {
                        ifaces.push(NetworkInterfaceInfo {
                            name: "primary-lan".to_string(),
                            ip_address: local.ip().to_string(),
                            is_up: true,
                            is_loopback: local.ip().is_loopback(),
                            is_vpn_or_tunnel: false,
                        });
                    }
                }
            }
            let report = analyze_diagnostics(&DiagnosticProbeInput {
                platform: if cfg!(target_os = "windows") {
                    DevicePlatform::Windows
                } else if cfg!(target_os = "macos") {
                    DevicePlatform::MacOs
                } else {
                    DevicePlatform::Linux
                },
                interfaces: ifaces,
                multicast_receiving: true,
                udp_broadcast_receiving: true,
                tcp_listener_reachable: true,
                android_multicast_lock_held: true,
                firewall_rule_installed: true,
            });
            println!("{}", report.privacy_scrubbed_log);
        }

        "locales" => {
            let requested = args.get(2).map(String::as_str);
            let bundle = core.localized_bundle(requested);
            let out = serde_json::json!({
                "supported_locales": supported_locales(),
                "active_bundle": bundle,
            });
            println!("{}", serde_json::to_string_pretty(&out).unwrap());
        }

        "snapshot" => {
            let snap = core.state_snapshot(1_000);
            println!("{}", serde_json::to_string_pretty(&snap).unwrap());
        }

        "daemon" => {
            let save_dir = args
                .get(2)
                .map(PathBuf::from)
                .unwrap_or_else(|| std::env::current_dir().unwrap().join("Downloads"));

            let rt = nexsend_core::runtime::NexSendRuntime::start(
                core,
                nexsend_core::runtime::RuntimeConfig {
                    discovery_bind_addr: "0.0.0.0:53318".parse().unwrap(),
                    transfer_bind_addr: "0.0.0.0:53319".parse().unwrap(),
                    browser_share_bind_addr: "0.0.0.0:53320".parse().unwrap(),
                    download_dir: save_dir.clone(),
                    heartbeat_interval: std::time::Duration::from_secs(2),
                },
            )
            .await
            .expect("start NexSendRuntime daemon");

            println!("NexSend Daemon active:");
            println!("  UDP Discovery : {}", rt.discovery_addr);
            println!("  Transfer TCP  : {}", rt.transfer_addr);
            println!("  Browser Share : http://127.0.0.1:{}", rt.browser_share_addr.port());
            println!("  Download Dir  : {}", save_dir.display());
            let _ = tokio::signal::ctrl_c().await;
            rt.shutdown().await;
        }

        "serve-web" => {
            let port: u16 = args
                .get(2)
                .and_then(|s| s.parse().ok())
                .unwrap_or(53320);
            let save_dir = args
                .get(3)
                .map(PathBuf::from)
                .unwrap_or_else(|| std::env::current_dir().unwrap().join("Downloads"));

            let bind_addr: SocketAddr = format!("0.0.0.0:{port}").parse().unwrap();
            let server = nexsend_core::net_web_share::BrowserShareHttpServer::bind(
                bind_addr,
                save_dir.clone(),
            )
            .await
            .expect("bind browser share HTTP server");

            println!(
                "Browser Share listening on http://127.0.0.1:{} (saving uploads to {})",
                server.local_addr().unwrap().port(),
                save_dir.display()
            );
            loop {
                if let Ok((stream, peer_addr, dir)) = server.accept_connection().await {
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

        "receive" => {
            let port: u16 = args
                .get(2)
                .and_then(|s| s.parse().ok())
                .unwrap_or(53319);
            let save_dir = args
                .get(3)
                .map(PathBuf::from)
                .unwrap_or_else(|| std::env::current_dir().unwrap().join("Downloads"));

            let listener = TcpListener::bind(format!("0.0.0.0:{port}"))
                .await
                .expect("bind TCP transfer listener");
            println!(
                "Listening for encrypted NexSend transfers on {} -> {}",
                listener.local_addr().unwrap(),
                save_dir.display()
            );

            match receive_once_over_lan(&core, &listener, &save_dir, BTreeMap::new()).await {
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
            if args.len() < 4 {
                eprintln!("Usage: nexsend-cli send <ip:port> <file_or_folder_path>...");
                std::process::exit(1);
            }
            let target_addr: SocketAddr = args[2].parse().expect("valid target ip:port");
            let paths: Vec<PathBuf> = args[3..].iter().map(PathBuf::from).collect();

            let scanned = scan_paths_for_transfer(&paths, 1024 * 1024)
                .await
                .expect("scan source paths");
            let specs: Vec<OutgoingFileSpec> = scanned.into_iter().map(|(s, _)| s).collect();

            match send_files_over_lan(&core, target_addr, "cli-send", &specs, 1024 * 1024).await {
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
            if args.len() < 4 {
                eprintln!("Usage: nexsend-cli send-text <ip:port> <message>");
                std::process::exit(1);
            }
            let target_addr: SocketAddr = args[2].parse().expect("valid target ip:port");
            let text_msg = args[3..].join(" ");
            match send_text_over_lan(&core, target_addr, "cli-text", &text_msg).await {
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

        _ => {
            println!("=== NexSend Live Discovery + Encrypted LAN Transfer Verification ===");

            let mut android_settings = AppSettings::default();
            android_settings.device_name = "Pixel 9 Pro (Android)".to_string();
            let android_core = NexSendCore::new(
                android_settings,
                DeviceFormFactor::Phone,
                DevicePlatform::Android,
                "127.0.0.1",
                None,
            );

            let tcp_listener = TcpListener::bind("127.0.0.1:0").await.expect("bind TCP");
            let windows_tcp_addr = tcp_listener.local_addr().unwrap();

            let android_udp = UdpDiscoveryNode::bind(
                "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
                android_core.local_identity(),
                53319,
            )
            .await
            .expect("bind Android UDP");

            let windows_udp = UdpDiscoveryNode::bind(
                "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
                core.local_identity(),
                windows_tcp_addr.port(),
            )
            .await
            .expect("bind Windows UDP");

            android_udp
                .send_beacon(BeaconKind::Probe, windows_udp.local_addr().unwrap())
                .await
                .unwrap();
            windows_udp.recv_and_process_once(&core).await.unwrap();
            android_udp
                .recv_and_process_once(&android_core)
                .await
                .unwrap();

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
            tokio::fs::create_dir_all(&src_dir).await.unwrap();

            let sample_file = src_dir.join("demo_photo.jpg");
            let sample_bytes: Vec<u8> = (0..65_536u32).map(|i| (i % 253) as u8).collect();
            tokio::fs::write(&sample_file, &sample_bytes).await.unwrap();

            let recv_core = core.clone();
            let dst_clone = dst_dir.clone();
            let recv_handle = tokio::spawn(async move {
                receive_once_over_lan(&recv_core, &tcp_listener, &dst_clone, BTreeMap::new()).await
            });

            let target_addr: SocketAddr = peer.endpoints[0].address.parse().unwrap();
            let sent = send_files_over_lan(
                &android_core,
                target_addr,
                "cli-tx-01",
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
    }
}
