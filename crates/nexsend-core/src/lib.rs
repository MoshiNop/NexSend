//! # `nexsend-core` — The Shared Rust Brain of NexSend
//!
//! All device discovery, transport ranking, connection upgrade logic, protocol framing,
//! cryptographic identity & pairing, chunk integrity verification, resume bitmaps,
//! browser sharing, settings, history, and diagnostics live here and are shared across
//! Android, Windows, Linux, and the Browser Sharing web portal.

pub mod boundary;
pub mod compression;
pub mod crypto;
pub mod diagnostics;
pub mod discovery;
pub mod engine;
pub mod error;
pub mod folder_scanner;
pub mod history;
pub mod i18n;
pub mod identity;
pub mod net_discovery;
pub mod net_transport;
pub mod net_web_share;
pub mod persistence;
pub mod protocol;
pub mod qr;
pub mod queue;
pub mod radio_coordinator;
pub mod resume_journal;
pub mod rooms_and_relay;
pub mod runtime;
pub mod settings;
pub mod transfer;
pub mod transport;
pub mod web_share;

pub use boundary::{
    CoreCommand, CoreEvent, CoreStateSnapshot, HotspotCredentials, NoopHardwareAdapter,
    PlatformHardwareAdapter,
};
pub use engine::NexSendCore;
pub use error::{CoreError, CoreResult};

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::{compute_blake3_hex, TrustLevel};
    use crate::diagnostics::{DiagnosticProbeInput, DiagnosticSeverity};
    use crate::discovery::{
        is_safe_local_interface, DiscoveryMethod, ManualConnectTicket, NetworkInterfaceInfo,
        VisibilityMode, TEN_MINUTES_MS,
    };
    use crate::identity::{
        derive_sas_verification, verify_peer_signature, DeviceFormFactor, DevicePlatform,
        LocalDeviceIdentity,
    };
    use crate::protocol::{
        decode_frame, default_capabilities, encode_frame, negotiate_version, ProtocolFrame,
        ReceiverDecisionChoice,
    };
    use crate::settings::AppSettings;
    use crate::transfer::{
        is_executable_or_risky, resolve_name_conflict, sanitize_relative_path,
        TransferContentKind, TransferItemManifest, TransferStatus,
    };
    use crate::transport::{TransportEndpoint, TransportKind, TransportManager};
    use crate::web_share::BrowserShareStatus;
    use std::collections::BTreeSet;

    #[test]
    fn test_identity_signature_and_symmetric_sas() {
        let alice = LocalDeviceIdentity::generate(
            "Alice Pixel 9",
            "phone_teal",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let bob = LocalDeviceIdentity::generate(
            "Bob ThinkPad",
            "laptop_indigo",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        );

        let message = b"nexsend-hello-challenge";
        let sig = alice.sign(message);
        assert!(verify_peer_signature(
            &alice.profile.public_key_hex,
            message,
            &sig
        ));
        assert!(!verify_peer_signature(
            &bob.profile.public_key_hex,
            message,
            &sig
        ));

        // SAS must be identical regardless of who is first vs second
        let sas_a = derive_sas_verification(
            &alice.profile.public_key_hex,
            &bob.profile.public_key_hex,
            b"session-xyz",
        );
        let sas_b = derive_sas_verification(
            &bob.profile.public_key_hex,
            &alice.profile.public_key_hex,
            b"session-xyz",
        );
        assert_eq!(sas_a, sas_b);
        assert_eq!(sas_a.digits.len(), 7); // "NNN NNN"
        assert_eq!(sas_a.emojis.len(), 4);
    }

    #[test]
    fn test_vpn_and_virtual_interface_filtering() {
        let wifi = NetworkInterfaceInfo {
            name: "wlan0".to_string(),
            ip_address: "192.168.1.42".to_string(),
            is_loopback: false,
            is_up: true,
            is_vpn_or_tunnel: false,
        };
        let wireguard = NetworkInterfaceInfo {
            name: "wg0".to_string(),
            ip_address: "10.8.0.2".to_string(),
            is_loopback: false,
            is_up: true,
            is_vpn_or_tunnel: false,
        };
        let tailscale = NetworkInterfaceInfo {
            name: "tailscale0".to_string(),
            ip_address: "100.101.102.103".to_string(),
            is_loopback: false,
            is_up: true,
            is_vpn_or_tunnel: true,
        };

        assert!(is_safe_local_interface(&wifi));
        assert!(!is_safe_local_interface(&wireguard));
        assert!(!is_safe_local_interface(&tailscale));
    }

    #[test]
    fn test_visibility_ten_minute_timer_auto_reverts() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.10",
            None,
        );

        let now = 1_000_000;
        core.dispatch(CoreCommand::EnableEveryoneForTenMinutes, now)
            .unwrap();

        let snap_during = core.state_snapshot(now + 60_000);
        assert_eq!(snap_during.effective_visibility, VisibilityMode::Everyone);
        assert_eq!(snap_during.visibility_timer_remaining_secs, Some(540));

        // After 10 minutes + 1 ms, visibility automatically reverts to ContactsOnly
        let snap_after = core.state_snapshot(now + TEN_MINUTES_MS + 1);
        assert_eq!(
            snap_after.effective_visibility,
            VisibilityMode::ContactsOnly
        );
        assert_eq!(snap_after.visibility_timer_remaining_secs, None);

        // Verify manual pairing ticket structure
        let ticket = ManualConnectTicket {
            profile: snap_after.local_profile.clone(),
            endpoints: vec![],
            short_code: "NEX123".to_string(),
            expires_at_unix_ms: now + 60_000,
        };
        assert_eq!(ticket.short_code, "NEX123");
    }

    #[test]
    fn test_transport_ranking_and_automatic_upgrade() {
        let mgr = TransportManager::default();
        let ble_only = vec![TransportEndpoint {
            kind: TransportKind::Bluetooth,
            address: "AA:BB:CC:DD:EE:FF".to_string(),
            rtt_ms: Some(45),
        }];
        let best_initial = mgr.select_best_endpoint(&ble_only).unwrap();
        assert_eq!(best_initial.kind, TransportKind::Bluetooth);

        // Now Wi-Fi Direct and LAN become available
        let upgraded_candidates = vec![
            TransportEndpoint {
                kind: TransportKind::Bluetooth,
                address: "AA:BB:CC:DD:EE:FF".to_string(),
                rtt_ms: Some(45),
            },
            TransportEndpoint {
                kind: TransportKind::WifiDirect,
                address: "192.168.49.1:53319".to_string(),
                rtt_ms: Some(4),
            },
            TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.55:53319".to_string(),
                rtt_ms: Some(2),
            },
        ];

        let upgrade = mgr
            .should_upgrade(TransportKind::Bluetooth, &upgraded_candidates)
            .expect("should upgrade from Bluetooth to LAN");
        assert_eq!(upgrade.kind, TransportKind::Lan);
    }

    #[test]
    fn test_protocol_version_negotiation_and_frame_roundtrip() {
        assert_eq!(negotiate_version(1, 2).unwrap(), 1);
        assert!(negotiate_version(2, 3).is_err());

        let id = LocalDeviceIdentity::generate(
            "TestHost",
            "icon",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        );
        let frame = ProtocolFrame::Hello {
            min_version: 1,
            max_version: 1,
            profile: id.profile,
            capabilities: default_capabilities(),
            endpoints: vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.20:53319".to_string(),
                rtt_ms: Some(1),
            }],
            nonce_hex: "deadbeef".to_string(),
            signature_hex: "cafebabe".to_string(),
        };

        let bytes = encode_frame(&frame).unwrap();
        let decoded = decode_frame(&bytes).unwrap();
        assert_eq!(frame, decoded);
    }

    #[test]
    fn test_path_sanitization_and_conflict_resolution() {
        assert_eq!(
            sanitize_relative_path("Vacation\\Photos/ beach.jpg ").unwrap(),
            "Vacation/Photos/beach.jpg"
        );
        assert!(sanitize_relative_path("../../etc/passwd").is_err());
        assert!(sanitize_relative_path("/etc/shadow").is_err());
        assert!(sanitize_relative_path("C:\\Windows\\System32\\cmd.exe").is_err());
        assert!(sanitize_relative_path("folder/CON.txt").is_err());
        assert!(sanitize_relative_path("NUL").is_err());

        assert!(is_executable_or_risky("installer.apk"));
        assert!(is_executable_or_risky("setup.exe"));
        assert!(!is_executable_or_risky("family_photo.png"));

        let mut existing = BTreeSet::new();
        existing.insert("report.pdf".to_string());
        existing.insert("report (1).pdf".to_string());
        assert_eq!(
            resolve_name_conflict("report.pdf", &existing),
            "report (2).pdf"
        );
    }

    #[test]
    fn test_end_to_end_transfer_and_browser_sharing_in_core() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "192.168.1.77",
            None,
        );

        // Browser sharing starts automatically by default
        let initial_snap = core.state_snapshot(1_000);
        assert_eq!(
            initial_snap.browser_share.status,
            BrowserShareStatus::Running
        );
        assert_eq!(initial_snap.browser_share.url, "http://192.168.1.77:53320");

        // 2. Network change updates Browser Sharing address and QR automatically
        core.dispatch(
            CoreCommand::NotifyNetworkChanged {
                interfaces: vec![NetworkInterfaceInfo {
                    name: "wlan0".to_string(),
                    ip_address: "192.168.43.1".to_string(),
                    is_loopback: false,
                    is_up: true,
                    is_vpn_or_tunnel: false,
                }],
            },
            2_000,
        )
        .unwrap();
        assert_eq!(
            core.state_snapshot(2_000).browser_share.url,
            "http://192.168.43.1:53320"
        );

        // 3. Incoming transfer offer -> receiver accepts -> chunk verified -> history recorded
        let peer_identity = LocalDeviceIdentity::generate(
            "Windows Desktop",
            "desktop_teal",
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
        );
        core.notify_peer_discovered(
            peer_identity.profile.clone(),
            DiscoveryMethod::Mdns,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.43.22:53319".to_string(),
                rtt_ms: Some(2),
            }],
            2_500,
        );

        let payload = b"Hello from NexSend encrypted transfer engine!";
        let digest = compute_blake3_hex(payload);

        let offer_events = core
            .handle_incoming_transfer_offer(
                "tx-100",
                peer_identity.profile.clone(),
                vec![TransferItemManifest {
                    file_id: "file-1".to_string(),
                    relative_path: "notes/hello.txt".to_string(),
                    size_bytes: payload.len() as u64,
                    mime_type: "text/plain".to_string(),
                    content_kind: TransferContentKind::File,
                    total_chunks: 1,
                    full_file_blake3_hex: digest.clone(),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                }],
                None,
                TransportKind::Lan,
                b"nonce-123",
                3_000,
            )
            .unwrap();
        assert!(matches!(
            offer_events.first(),
            Some(CoreEvent::IncomingTransferRequest { .. })
        ));

        core.dispatch(
            CoreCommand::RespondToIncomingTransfer {
                transfer_id: "tx-100".to_string(),
                decision: ReceiverDecisionChoice::AlwaysAcceptFromDevice,
            },
            3_500,
        )
        .unwrap();

        let chunk_events = core
            .ingest_transfer_chunk("tx-100", "file-1", 0, payload, &digest, 4_000)
            .unwrap();
        assert!(chunk_events
            .iter()
            .any(|e| matches!(e, CoreEvent::TransferCompleted { .. })));

        let final_snap = core.state_snapshot(4_100);
        assert_eq!(final_snap.history.len(), 1);
        assert_eq!(final_snap.history[0].status, TransferStatus::Completed);
        assert_eq!(
            final_snap.trusted_devices[0].trust_level,
            TrustLevel::Trusted
        );

        // 4. Diagnostics detects AP isolation when probes fail
        let diag_events = core
            .dispatch(
                CoreCommand::RunDiagnostics {
                    probe: DiagnosticProbeInput {
                        platform: DevicePlatform::Android,
                        interfaces: vec![NetworkInterfaceInfo {
                            name: "wlan0".to_string(),
                            ip_address: "192.168.43.1".to_string(),
                            is_loopback: false,
                            is_up: true,
                            is_vpn_or_tunnel: false,
                        }],
                        multicast_receiving: false,
                        udp_broadcast_receiving: false,
                        tcp_listener_reachable: false,
                        android_multicast_lock_held: false,
                        firewall_rule_installed: true,
                    },
                },
                5_000,
            )
            .unwrap();

        if let Some(CoreEvent::DiagnosticReportReady { report }) = diag_events.first() {
            assert!(!report.overall_healthy);
            assert!(report
                .findings
                .iter()
                .any(|f| f.check_id == "router.ap_isolation"
                    && f.severity == DiagnosticSeverity::ActionRequired));
        } else {
            panic!("Expected DiagnosticReportReady event");
        }
    }

    #[tokio::test]
    async fn test_live_udp_discovery_and_encrypted_lan_transfer_android_to_windows() {
        use crate::net_discovery::{BeaconKind, UdpDiscoveryNode};
        use crate::net_transport::{
            receive_once_over_lan, send_files_over_lan, OutgoingFileSpec,
        };
        use std::collections::BTreeMap;
        use std::net::SocketAddr;
        use tokio::net::TcpListener;

        // 1. Initialize Android Sender Core & Windows Receiver Core
        let mut android_settings = AppSettings::default();
        android_settings.device_name = "Pixel 9 Pro".to_string();
        android_settings.require_sas_verification_on_first_connect = false;
        let android_core = NexSendCore::new(
            android_settings,
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );

        let mut windows_settings = AppSettings::default();
        windows_settings.device_name = "Surface Studio".to_string();
        windows_settings.quick_save_mode = crate::settings::QuickSaveMode::On;
        windows_settings.require_sas_verification_on_first_connect = false;
        let windows_core = NexSendCore::new(
            windows_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        // 2. Bind Windows TCP transfer listener & UDP discovery nodes on localhost ephemeral ports
        let tcp_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let windows_transfer_addr = tcp_listener.local_addr().unwrap();

        let android_udp = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            android_core.local_identity(),
            53319,
        )
        .await
        .unwrap();
        let windows_udp = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            windows_core.local_identity(),
            windows_transfer_addr.port(),
        )
        .await
        .unwrap();
        let windows_udp_addr = windows_udp.local_addr().unwrap();

        // 3. Android sends a signed Probe to Windows; Windows processes it and replies with signed Presence
        android_udp
            .send_beacon(BeaconKind::Probe, windows_udp_addr)
            .await
            .unwrap();
        let probe_beacon = windows_udp
            .recv_and_process_once(&windows_core)
            .await
            .unwrap()
            .expect("Windows should verify Android's signed Probe beacon");
        assert_eq!(probe_beacon.profile.display_name, "Pixel 9 Pro");

        let presence_reply = android_udp
            .recv_and_process_once(&android_core)
            .await
            .unwrap()
            .expect("Android should verify Windows's signed Presence reply");
        assert_eq!(presence_reply.profile.display_name, "Surface Studio");

        let android_nearby = android_core.state_snapshot(10_000).nearby_devices;
        assert_eq!(android_nearby.len(), 1);
        assert_eq!(android_nearby[0].profile.display_name, "Surface Studio");
        let discovered_endpoint_addr: SocketAddr =
            android_nearby[0].endpoints[0].address.parse().unwrap();
        assert_eq!(discovered_endpoint_addr, windows_transfer_addr);

        // 4. Create temporary source files on disk (multi-chunk binary + nested folder text)
        let temp_root = std::env::temp_dir().join(format!("nexsend_m2_test_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();

        let file1_path = src_dir.join("clip.bin");
        let file2_path = src_dir.join("readme.txt");
        let file1_bytes: Vec<u8> = (0..100_000u32).map(|i| (i % 251) as u8).collect();
        let file2_bytes = b"NexSend nested folder transfer over X25519 + ChaCha20-Poly1305!".to_vec();
        tokio::fs::write(&file1_path, &file1_bytes).await.unwrap();
        tokio::fs::write(&file2_path, &file2_bytes).await.unwrap();

        let outgoing = vec![
            OutgoingFileSpec {
                file_id: "f-clip".to_string(),
                relative_path: "Trip2026/Videos/clip.bin".to_string(),
                local_disk_path: file1_path,
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::PhotoOrVideo,
            },
            OutgoingFileSpec {
                file_id: "f-readme".to_string(),
                relative_path: "Trip2026/Notes/readme.txt".to_string(),
                local_disk_path: file2_path,
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::FolderItem,
            },
        ];

        // 5. Run receiver and sender concurrently over the live encrypted TCP socket (using 16 KiB chunks)
        let recv_core_clone = windows_core.clone();
        let dst_dir_clone = dst_dir.clone();
        let recv_task = tokio::spawn(async move {
            receive_once_over_lan(
                &recv_core_clone,
                &tcp_listener,
                &dst_dir_clone,
                BTreeMap::new(),
            )
            .await
        });

        let send_result = send_files_over_lan(
            &android_core,
            discovered_endpoint_addr,
            "m2-live-tx-1",
            &outgoing,
            16 * 1024, // 16 KiB chunks -> 7 chunks for clip.bin + 1 chunk for readme.txt
        )
        .await
        .unwrap();

        let recv_result = recv_task.await.unwrap().unwrap();

        // 6. Verify both sides derived the exact same SAS code and files arrived byte-for-byte intact
        assert_eq!(send_result.sas, recv_result.sas);
        assert_eq!(
            send_result.total_bytes,
            (file1_bytes.len() + file2_bytes.len()) as u64
        );

        let saved_clip = tokio::fs::read(dst_dir.join("Trip2026/Videos/clip.bin"))
            .await
            .unwrap();
        let saved_readme = tokio::fs::read(dst_dir.join("Trip2026/Notes/readme.txt"))
            .await
            .unwrap();
        assert_eq!(saved_clip, file1_bytes);
        assert_eq!(saved_readme, file2_bytes);

        // 7. Verify Goodbye beacon immediately removes the peer without stale ghosts
        android_udp
            .send_beacon(BeaconKind::Goodbye, windows_udp_addr)
            .await
            .unwrap();
        windows_udp
            .recv_and_process_once(&windows_core)
            .await
            .unwrap();
        assert!(windows_core.state_snapshot(15_000).nearby_devices.is_empty());

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_folder_scanner_compression_queue_and_resume_journal() {
        use crate::compression::{
            compress_if_beneficial, decompress_chunk, should_attempt_compression,
        };
        use crate::folder_scanner::scan_paths_for_transfer;
        use crate::net_transport::{receive_once_over_lan, send_files_over_lan};
        use crate::queue::TransferQueueScheduler;
        use crate::resume_journal::ResumeJournal;
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        // 1. Smart compression rules
        assert!(should_attempt_compression("logs/system.log", "text/plain"));
        assert!(!should_attempt_compression("video.mp4", "video/mp4"));
        assert!(!should_attempt_compression("archive.zip", "application/zip"));

        let repetitive_text = "NexSend fast encrypted transfer line\n".repeat(200);
        let (compressed, did_compress) =
            compress_if_beneficial(repetitive_text.as_bytes(), true);
        assert!(did_compress);
        assert!(compressed.len() < repetitive_text.len());
        let roundtrip = decompress_chunk(&compressed, did_compress).unwrap();
        assert_eq!(roundtrip, repetitive_text.as_bytes());

        // 2. Recursive folder scanner + crash-safe resume over live encrypted socket
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_m3_test_{}", rand::random::<u32>()));
        let folder_root = temp_root.join("ProjectAlpha");
        let sub_src = folder_root.join("src");
        let dst_dir = temp_root.join("received");
        tokio::fs::create_dir_all(&sub_src).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let code_content = "fn main() {\n    println!(\"Hello NexSend!\");\n}\n".repeat(400);
        tokio::fs::write(sub_src.join("main.rs"), code_content.as_bytes())
            .await
            .unwrap();

        let scanned = scan_paths_for_transfer(&[folder_root.clone()], 4096)
            .await
            .unwrap();
        assert_eq!(scanned.len(), 1);
        let (spec, manifest) = &scanned[0];
        assert_eq!(manifest.relative_path, "ProjectAlpha/src/main.rs");
        assert!(manifest.total_chunks >= 3);

        // Simulate a prior interrupted transfer where chunk 0 was already written & journaled on disk
        let part_file = dst_dir.join("ProjectAlpha/src/main.rs.nexsend.tx-resumable-1.part");
        tokio::fs::create_dir_all(part_file.parent().unwrap())
            .await
            .unwrap();
        tokio::fs::write(&part_file, &code_content.as_bytes()[..4096])
            .await
            .unwrap();

        let mut journal = ResumeJournal::new("tx-resumable-1", "PEER-1", 4096);
        journal.record_verified_chunk(&spec.file_id, 0);
        journal.save_to_dir(&dst_dir).await.unwrap();

        let mut sender_settings = AppSettings::default();
        sender_settings.require_sas_verification_on_first_connect = false;
        let sender_core = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let mut recv_settings = AppSettings::default();
        recv_settings.quick_save_mode = crate::settings::QuickSaveMode::On;
        recv_settings.require_sas_verification_on_first_connect = false;
        let receiver_core = NexSendCore::new(
            recv_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let recv_core_clone = receiver_core.clone();
        let dst_clone = dst_dir.clone();
        let recv_handle = tokio::spawn(async move {
            receive_once_over_lan(&recv_core_clone, &listener, &dst_clone, BTreeMap::new()).await
        });

        send_files_over_lan(
            &sender_core,
            addr,
            "tx-resumable-1",
            &[spec.clone()],
            4096,
        )
        .await
        .unwrap();

        let completed = recv_handle.await.unwrap().unwrap();
        let final_file_bytes = tokio::fs::read(&completed.saved_files[0]).await.unwrap();
        assert_eq!(final_file_bytes, code_content.as_bytes());
        assert!(
            ResumeJournal::load_from_dir(&dst_dir, "tx-resumable-1")
                .await
                .is_none(),
            "Resume journal must be cleaned up upon completion"
        );

        // 3. Multi-device fan-out queue scheduler
        let mut scheduler = TransferQueueScheduler::new(2, 1);
        let fanout_ids = scheduler.enqueue_multi_device_fanout(
            "batch-99",
            vec![
                ("DEV-1".to_string(), "Phone 1".to_string(), TransportKind::Lan),
                ("DEV-2".to_string(), "Phone 2".to_string(), TransportKind::Lan),
                ("DEV-3".to_string(), "Laptop 3".to_string(), TransportKind::Lan),
            ],
            vec![manifest.clone()],
        );
        assert_eq!(fanout_ids.len(), 3);
        let jobs = scheduler.jobs();
        assert_eq!(jobs[0].status, TransferStatus::InProgress);
        assert_eq!(jobs[1].status, TransferStatus::InProgress);
        assert_eq!(jobs[2].status, TransferStatus::Queued);

        scheduler.finish_job(&fanout_ids[0], TransferStatus::Completed);
        assert_eq!(scheduler.jobs()[2].status, TransferStatus::InProgress);

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_live_browser_share_http_server_upload_download_and_qr() {
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::web_share::BrowserSharedItem;
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_m5_web_{}", rand::random::<u32>()));
        let shared_dir = temp_root.join("shared");
        let upload_dir = temp_root.join("uploads");
        tokio::fs::create_dir_all(&shared_dir).await.unwrap();
        tokio::fs::create_dir_all(&upload_dir).await.unwrap();

        let shared_file_path = shared_dir.join("guide.txt");
        let shared_content = b"Welcome to NexSend Zero-Install Browser Share!";
        tokio::fs::write(&shared_file_path, shared_content)
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        // Configure PIN, disable host upload prompt for unattended transfer test, and add a shared item
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("2468".to_string()),
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: false,
            },
            1_050,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-guide".to_string(),
                    display_name: "guide.txt".to_string(),
                    local_path: shared_file_path.display().to_string(),
                    size_bytes: shared_content.len() as u64,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_100,
        )
        .unwrap();

        let server = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            upload_dir.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        // Helper to send a raw HTTP request while the server accepts once
        async fn send_http(
            server: &BrowserShareHttpServer,
            core: &NexSendCore,
            addr: SocketAddr,
            raw_req: &[u8],
        ) -> String {
            let core_c = core.clone();
            let req_vec = raw_req.to_vec();
            let client_task = tokio::spawn(async move {
                let mut stream = TcpStream::connect(addr).await.unwrap();
                stream.write_all(&req_vec).await.unwrap();
                let mut resp = Vec::new();
                stream.read_to_end(&mut resp).await.unwrap();
                String::from_utf8_lossy(&resp).to_string()
            });
            server.accept_and_serve_once(&core_c).await.unwrap();
            client_task.await.unwrap()
        }

        // 1. GET / serves the Material 3 web app
        let html_resp = send_http(
            &server,
            &core,
            addr,
            b"GET / HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(html_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(html_resp.contains("NexSend Browser Share"));

        // 2. GET /api/v1/qr.svg requires PIN when configured, and serves the SVG QR matrix once authenticated
        let unauth_qr_resp = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/qr.svg HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(unauth_qr_resp.starts_with("HTTP/1.1 401 Unauthorized"));

        let qr_resp = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/qr.svg HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 2468\r\n\r\n",
        )
        .await;
        assert!(qr_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(qr_resp.contains("<svg"));

        // 3a. GET /api/v1/info without PIN redacts shared_items while indicating pin_required=true
        let unauth_info = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(unauth_info.starts_with("HTTP/1.1 200 OK"));
        let info_body = unauth_info.split("\r\n\r\n").nth(1).unwrap_or("");
        let parsed_unauth: serde_json::Value = serde_json::from_str(info_body).unwrap();
        assert_eq!(parsed_unauth["pin_required"], true);
        assert_eq!(parsed_unauth["authenticated"], false);
        assert_eq!(parsed_unauth["shared_items"].as_array().unwrap().len(), 0);

        // 3b. GET /api/v1/download/item-guide WITHOUT PIN is rejected with 401 Unauthorized
        let unauth_dl = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/item-guide HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(unauth_dl.starts_with("HTTP/1.1 401 Unauthorized"));

        // 3c. GET /api/v1/download/item-guide WITH valid PIN succeeds & issues HMAC cookie
        let dl_resp = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/item-guide HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 2468\r\n\r\n",
        )
        .await;
        assert!(dl_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(dl_resp.contains("Set-Cookie: nexsend_sid="));
        assert!(dl_resp.ends_with("Welcome to NexSend Zero-Install Browser Share!"));

        // Extract session cookie and verify /api/v1/download-all.zip works using the HMAC cookie alone
        let cookie_line = dl_resp
            .lines()
            .find(|l| l.to_ascii_lowercase().starts_with("set-cookie: "))
            .unwrap();
        let sid_pair = cookie_line["Set-Cookie: ".len()..]
            .split(';')
            .next()
            .unwrap()
            .trim();
        let zip_req = format!(
            "GET /api/v1/download-all.zip HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_pair}\r\n\r\n"
        );
        let zip_resp = send_http(&server, &core, addr, zip_req.as_bytes()).await;
        assert!(zip_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(zip_resp.contains("application/zip"));

        // 4. POST /api/v1/upload WITHOUT PIN is rejected with 401 Unauthorized
        let bad_up = send_http(
            &server,
            &core,
            addr,
            b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Filename: test.txt\r\nContent-Length: 5\r\n\r\nhello",
        )
        .await;
        assert!(bad_up.starts_with("HTTP/1.1 401 Unauthorized"));

        // 5. POST /api/v1/upload WITH valid PIN saves file and records BLAKE3 in history
        let body = b"Uploaded from iPhone Safari browser!";
        let req = format!(
            "POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 2468\r\nX-NexSend-Filename: safari_note.txt\r\nContent-Length: {}\r\n\r\n",
            body.len()
        );
        let mut full_req = req.into_bytes();
        full_req.extend_from_slice(body);

        let ok_up = send_http(&server, &core, addr, &full_req).await;
        assert!(ok_up.starts_with("HTTP/1.1 200 OK"));
        let saved_on_disk = tokio::fs::read(upload_dir.join("safari_note.txt"))
            .await
            .unwrap();
        assert_eq!(saved_on_disk, body);

        let snap = core.state_snapshot(5_000);
        assert_eq!(snap.history.len(), 1);
        assert_eq!(snap.history[0].file_names[0], "safari_note.txt");

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_ble_hotspot_relay_rooms_clipboard_and_i18n() {
        use crate::crypto::TrustStore;
        use crate::i18n::get_localized_bundle;
        use crate::radio_coordinator::{start_guided_hotspot_session, BleFastBeacon};
        use crate::rooms_and_relay::{
            ClipboardSyncManager, GroupRoomSession, RelayEnvelope, RoomDroppedItem,
        };
        use std::sync::Arc;

        // 1. BLE 20-byte Fast Beacon roundtrip
        let beacon = BleFastBeacon {
            version: 1,
            platform: DevicePlatform::Android,
            form_factor: DeviceFormFactor::Phone,
            device_id_hex: "90F1571BA43323C2".to_string(),
            supports_lan: true,
            supports_wifi_direct: true,
            supports_hotspot: true,
            short_token: "NX991A".to_string(),
        };
        let raw_ble = beacon.to_bytes().unwrap();
        assert_eq!(raw_ble.len(), 20);
        let parsed_ble = BleFastBeacon::from_bytes(&raw_ble).unwrap();
        assert_eq!(parsed_ble, beacon);

        // 2. Guided Hotspot session QR & endpoint generation
        let hw: Arc<dyn PlatformHardwareAdapter> = Arc::new(NoopHardwareAdapter);
        let hotspot = start_guided_hotspot_session(&hw, 53319, 53320, "884-210").unwrap();
        assert_eq!(hotspot.transfer_endpoint.kind, TransportKind::Hotspot);
        assert!(hotspot.combined_qr_payload.contains("WIFI:T:WPA;"));
        assert!(hotspot.combined_qr_payload.contains("#NEXSEND:ip="));

        // 3. Opt-in Internet Relay E2EE envelope (relay cannot read plaintext)
        let secret = b"ephemeral-shared-dh-key-material";
        let plaintext = b"Private document chunk over untrusted relay";
        let env = RelayEnvelope::seal("ROOM-77", secret, 1, plaintext).unwrap();
        assert!(!env.ciphertext_base64.contains("Private"));
        let opened = env.open(secret).unwrap();
        assert_eq!(opened, plaintext);
        assert!(env.open(b"wrong-secret").is_err());

        // 4. Group Rooms & My-Devices Clipboard Sync
        let host = LocalDeviceIdentity::generate(
            "Host Laptop",
            "icon",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        );
        let guest = LocalDeviceIdentity::generate(
            "Guest Phone",
            "icon",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let mut room = GroupRoomSession::create("TEAM-42", host.profile.clone());
        room.join_member(guest.profile.clone());
        let recipients = room
            .drop_item_for_all(RoomDroppedItem {
                item_id: "item-1".to_string(),
                sender_id: host.profile.device_id.clone(),
                sender_name: host.profile.display_name.clone(),
                title: "slides.pdf".to_string(),
                size_bytes: 42_000,
                blake3_hex: compute_blake3_hex(b"slides"),
            })
            .unwrap();
        assert_eq!(recipients, vec![guest.profile.device_id.clone()]);

        let mut trust_store = TrustStore::new();
        trust_store.upsert_peer(host.profile.clone(), 100);
        trust_store
            .set_trust_level(&host.profile.device_id, TrustLevel::MyDevice)
            .unwrap();
        trust_store.upsert_peer(guest.profile.clone(), 100);

        let mut clip_mgr = ClipboardSyncManager::new(true);
        let targets = clip_mgr.prepare_outgoing_clipboard("https://nexsend.local", &trust_store);
        assert_eq!(targets, vec![host.profile.device_id.clone()]);
        // Duplicate copy is suppressed to prevent sync loops
        assert!(clip_mgr
            .prepare_outgoing_clipboard("https://nexsend.local", &trust_store)
            .is_empty());
        // Incoming clipboard from non-MyDevice is rejected
        assert!(clip_mgr
            .accept_incoming_clipboard(&guest.profile.device_id, "hi", &trust_store)
            .is_err());

        let en = get_localized_bundle("en");
        assert!(!en.is_rtl);
        assert_eq!(en.strings.get("action.send").unwrap(), "Send");
    }

    #[tokio::test]
    async fn test_unified_background_runtime_daemon() {
        use crate::net_discovery::BeaconKind;
        use crate::net_transport::{send_files_over_lan, OutgoingFileSpec};
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use std::time::Duration;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_rt_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dl_dir = temp_root.join("downloads");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dl_dir).await.unwrap();

        let mut host_settings = AppSettings::default();
        host_settings.quick_save_mode = crate::settings::QuickSaveMode::On;
        host_settings.require_sas_verification_on_first_connect = false;
        let host_core = NexSendCore::new(
            host_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let rt = NexSendRuntime::start(
            host_core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dl_dir.clone(),
                heartbeat_interval: Duration::from_millis(500),
            },
        )
        .await
        .unwrap();

        // 1. Verify embedded Browser Share HTTP loop is live on `rt.browser_share_addr`
        let mut web_stream = TcpStream::connect(rt.browser_share_addr).await.unwrap();
        web_stream
            .write_all(b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n")
            .await
            .unwrap();
        let mut web_resp = Vec::new();
        web_stream.read_to_end(&mut web_resp).await.unwrap();
        let web_str = String::from_utf8_lossy(&web_resp);
        assert!(web_str.starts_with("HTTP/1.1 200 OK"));

        // 2. Verify background encrypted transfer listener loop accepts & saves files automatically
        let sample_path = src_dir.join("daemon_test.txt");
        let sample_data = b"Delivered to background NexSendRuntime daemon!";
        tokio::fs::write(&sample_path, sample_data).await.unwrap();

        let mut peer_settings = AppSettings::default();
        peer_settings.require_sas_verification_on_first_connect = false;
        let peer_core = NexSendCore::new(
            peer_settings,
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );

        rt.send_beacon(BeaconKind::Presence, rt.discovery_addr)
            .await
            .unwrap();

        send_files_over_lan(
            &peer_core,
            rt.transfer_addr,
            "rt-tx-1",
            &[OutgoingFileSpec {
                file_id: "rt-f1".to_string(),
                relative_path: "daemon_test.txt".to_string(),
                local_disk_path: sample_path,
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();

        let saved = tokio::fs::read(dl_dir.join("daemon_test.txt"))
            .await
            .unwrap();
        assert_eq!(saved, sample_data);

        rt.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_state_persistence_roundtrip_and_privacy_mode() {
        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_persist_{}", rand::random::<u32>()));

        let mut initial_settings = AppSettings::default();
        initial_settings.device_name = "Workstation Alpha".to_string();

        let core1 = NexSendCore::load_or_init(
            &temp_dir,
            initial_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "192.168.1.99",
            None,
        )
        .unwrap();

        let original_device_id = core1.state_snapshot(1_000).local_profile.device_id;
        core1.record_browser_upload_completed(
            "tx-p1",
            "Safari",
            "doc.pdf".to_string(),
            "/tmp/doc.pdf".to_string(),
            2048,
            TransferContentKind::File,
            1_500,
        );
        core1.save_to_dir(&temp_dir).unwrap();

        // Reload from disk and verify identical cryptographic DeviceId and history
        let core2 = NexSendCore::load_or_init(
            &temp_dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "192.168.1.99",
            None,
        )
        .unwrap();
        let snap2 = core2.state_snapshot(2_000);
        assert_eq!(snap2.local_profile.device_id, original_device_id);
        assert_eq!(snap2.local_profile.display_name, "Workstation Alpha");
        assert_eq!(snap2.history.len(), 1);

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn test_lan_recursive_folder_transfer_and_crash_resume() {
        use crate::net_transport::{
            receive_once_over_lan, send_directory_over_lan, send_files_over_lan, OutgoingFileSpec,
        };
        use crate::resume_journal::ResumeJournal;
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_resume_test_{}", rand::random::<u32>()));
        let folder_src = temp_root.join("Project");
        let folder_dst = temp_root.join("FolderOut");
        let resume_src = temp_root.join("ResumeSrc");
        let resume_dst = temp_root.join("ResumeOut");

        tokio::fs::create_dir_all(folder_src.join("src")).await.unwrap();
        tokio::fs::create_dir_all(folder_src.join("assets")).await.unwrap();
        tokio::fs::create_dir_all(&folder_dst).await.unwrap();
        tokio::fs::create_dir_all(&resume_src).await.unwrap();
        tokio::fs::create_dir_all(&resume_dst).await.unwrap();

        tokio::fs::write(folder_src.join("src/lib.rs"), b"pub fn run() {}")
            .await
            .unwrap();
        tokio::fs::write(folder_src.join("assets/banner.txt"), b"NexSend Asset")
            .await
            .unwrap();

        let mut dir_sender_settings = AppSettings::default();
        dir_sender_settings.require_sas_verification_on_first_connect = false;
        let sender = NexSendCore::new(
            dir_sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let mut recv_settings = AppSettings::default();
        recv_settings.quick_save_mode = crate::settings::QuickSaveMode::On;
        recv_settings.require_sas_verification_on_first_connect = false;
        let receiver = NexSendCore::new(
            recv_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        // 1. Recursive directory transfer over encrypted LAN
        let listener1 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr1 = listener1.local_addr().unwrap();
        let recv_clone1 = receiver.clone();
        let dst_clone1 = folder_dst.clone();
        let recv_task1 = tokio::spawn(async move {
            receive_once_over_lan(&recv_clone1, &listener1, &dst_clone1, BTreeMap::new()).await
        });

        send_directory_over_lan(&sender, addr1, "dir-tx-1", &folder_src, 4096)
            .await
            .unwrap();
        let recv_done1 = recv_task1.await.unwrap().unwrap();
        assert_eq!(recv_done1.saved_files.len(), 2);
        let restored_rs = tokio::fs::read(folder_dst.join("Project/src/lib.rs"))
            .await
            .unwrap();
        assert_eq!(restored_rs, b"pub fn run() {}");

        // 2. Crash-recovery resume from on-disk `.nexsend.part` + `ResumeJournal`
        let full_payload: Vec<u8> = (0..16_384u32).map(|i| ((i * 7) % 251) as u8).collect();
        let src_file = resume_src.join("movie.bin");
        tokio::fs::write(&src_file, &full_payload).await.unwrap();

        // Pre-populate first 2 chunks (8192 bytes) in `.nexsend.part` and `ResumeJournal`
        let part_file = resume_dst.join("movie.bin.nexsend.part");
        tokio::fs::write(&part_file, &full_payload[..8192])
            .await
            .unwrap();
        let mut journal = ResumeJournal::new(
            "resume-tx-99",
            &sender.local_identity().profile.device_id,
            1000,
        );
        journal.record_verified_chunk("f-movie", 0);
        journal.record_verified_chunk("f-movie", 1);
        journal.save_to_dir(&resume_dst).await.unwrap();

        let listener2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr2 = listener2.local_addr().unwrap();
        let recv_clone2 = receiver.clone();
        let dst_clone2 = resume_dst.clone();
        let recv_task2 = tokio::spawn(async move {
            receive_once_over_lan(&recv_clone2, &listener2, &dst_clone2, BTreeMap::new()).await
        });

        send_files_over_lan(
            &sender,
            addr2,
            "resume-tx-99",
            &[OutgoingFileSpec {
                file_id: "f-movie".to_string(),
                relative_path: "movie.bin".to_string(),
                local_disk_path: src_file,
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();

        let recv_done2 = recv_task2.await.unwrap().unwrap();
        assert_eq!(recv_done2.total_bytes, 16_384);
        let final_movie = tokio::fs::read(resume_dst.join("movie.bin")).await.unwrap();
        assert_eq!(final_movie, full_payload);

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_universal_commands_theme_hotspot_rooms_and_text_snippet() {
        use crate::settings::ThemePreference;

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.10",
            None,
        );

        // 1. Dark / Light / System Theme Toggle
        core.dispatch(
            CoreCommand::SetThemePreference {
                theme: ThemePreference::Dark,
            },
            1000,
        )
        .unwrap();
        assert_eq!(core.state_snapshot(1000).settings.theme, ThemePreference::Dark);

        core.dispatch(
            CoreCommand::SetThemePreference {
                theme: ThemePreference::Light,
            },
            1005,
        )
        .unwrap();
        assert_eq!(
            core.state_snapshot(1005).settings.theme,
            ThemePreference::Light
        );

        // 2. Guided Hotspot Mode Start & Stop
        core.dispatch(CoreCommand::StartGuidedHotspot, 1010).unwrap();
        let snap_hs = core.state_snapshot(1010);
        assert!(snap_hs.active_hotspot.is_some());
        assert_eq!(snap_hs.browser_share.local_ip, "192.168.49.1");

        core.dispatch(CoreCommand::StopGuidedHotspot, 1020).unwrap();
        assert!(core.state_snapshot(1020).active_hotspot.is_none());

        // 3. Group Rooms Create, Drop Item & Leave
        core.dispatch(
            CoreCommand::CreateOrJoinRoom {
                room_code: "team-42".to_string(),
            },
            1030,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::DropRoomItem {
                title: "release_notes.md".to_string(),
                size_bytes: 4096,
            },
            1040,
        )
        .unwrap();
        let room_snap = core.state_snapshot(1040).active_room.unwrap();
        assert_eq!(room_snap.room_code, "TEAM-42");
        assert_eq!(room_snap.dropped_items.len(), 1);

        core.dispatch(CoreCommand::LeaveRoom, 1050).unwrap();
        assert!(core.state_snapshot(1050).active_room.is_none());

        // 4. Instant Text / Link / Clipboard Snippet Broadcast
        let peer = LocalDeviceIdentity::generate(
            "Pixel 9 Pro",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        core.notify_peer_discovered(
            peer.profile.clone(),
            DiscoveryMethod::Mdns,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.50:53319".to_string(),
                rtt_ms: Some(2),
            }],
            1060,
        );
        core.dispatch(
            CoreCommand::SendTextSnippet {
                target_device_ids: vec![peer.profile.device_id.clone()],
                text_content: "https://nexsend.local/demo".to_string(),
            },
            1070,
        )
        .unwrap();
        let final_snap = core.state_snapshot(1070);
        assert_eq!(final_snap.history.len(), 1);
        assert_eq!(
            final_snap.history[0].primary_kind,
            TransferContentKind::TextOrLink
        );
    }

    #[test]
    fn test_qr_matrix_encoding_and_svg() {
        use crate::qr::QrMatrix;

        // Version 1 (<=17 bytes)
        let v1 = QrMatrix::encode_text("NEXSEND").unwrap();
        assert_eq!(v1.version, 1);
        assert_eq!(v1.size, 21);
        // Top-left finder outer border + center
        assert!(v1.get(0, 0));
        assert!(v1.get(3, 3));
        assert!(!v1.get(1, 1));
        // Dark module at (4*V + 9, 8) = (13, 8)
        assert!(v1.get(13, 8));

        // Version 2..10 URL/ticket sizes
        let v2 = QrMatrix::encode_text("http://192.168.1.42:53320").unwrap();
        assert_eq!(v2.version, 2);
        assert_eq!(v2.size, 25);

        let v10_payload = "x".repeat(271);
        let v10 = QrMatrix::encode_text(&v10_payload).unwrap();
        assert_eq!(v10.version, 10);
        assert_eq!(v10.size, 57);

        let too_large = "x".repeat(272);
        assert!(QrMatrix::encode_text(&too_large).is_err());

        let svg = v2.to_svg(Some("AB12CD"));
        assert!(svg.contains("<svg"));
        assert!(svg.contains("CODE: AB12CD"));
        assert!(svg.contains("<rect"));
    }

    #[tokio::test]
    async fn test_receiver_consent_decline_and_accept_flow() {
        use crate::net_transport::{receive_stream_over_lan, send_files_over_lan, OutgoingFileSpec};
        use crate::protocol::ReceiverDecisionChoice;
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_consent_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let src_file = src_dir.join("secret.txt");
        tokio::fs::write(&src_file, b"Top secret consent test")
            .await
            .unwrap();

        let sender = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        // Receiver has QuickSaveMode::Off (default) -> MUST ask before saving
        let receiver = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        // 1. Decline branch
        let mut r_rx = receiver.subscribe_events();
        let mut s_rx = sender.subscribe_events();
        let recv_decline = receiver.clone();
        let dst_clone = dst_dir.clone();
        let decline_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let res = receive_stream_over_lan(&recv_decline, stream, &dst_clone, BTreeMap::new())
                .await
                .unwrap();
            assert!(res.is_none());
            listener
        });

        let send_sas = sender.clone();
        let sender_sas_task = tokio::spawn(async move {
            while let Ok(ev) = s_rx.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    send_sas
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: false,
                            },
                            1_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });

        let recv_approver = receiver.clone();
        let approver_task = tokio::spawn(async move {
            while let Ok(ev) = r_rx.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        recv_approver
                            .dispatch(
                                CoreCommand::RespondToSasVerification {
                                    device_id: peer_profile.device_id,
                                    confirmed: true,
                                    trust_device: false,
                                },
                                1_000,
                            )
                            .unwrap();
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, sas, .. } => {
                        assert!(sas.is_some());
                        recv_approver
                            .dispatch(
                                CoreCommand::RespondToIncomingTransfer {
                                    transfer_id,
                                    decision: ReceiverDecisionChoice::Decline,
                                },
                                1_000,
                            )
                            .unwrap();
                        break;
                    }
                    _ => {}
                }
            }
        });

        let send_res = send_files_over_lan(
            &sender,
            addr,
            "tx-consent-decline",
            &[OutgoingFileSpec {
                file_id: "f-sec".to_string(),
                relative_path: "secret.txt".to_string(),
                local_disk_path: src_file.clone(),
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await;
        assert!(send_res.is_err());
        sender_sas_task.await.unwrap();
        approver_task.await.unwrap();
        let listener = decline_task.await.unwrap();
        assert!(!dst_dir.join("secret.txt").exists());

        // 2. Accept branch
        let mut r_rx2 = receiver.subscribe_events();
        let mut s_rx2 = sender.subscribe_events();
        let recv_accept = receiver.clone();
        let dst_clone2 = dst_dir.clone();
        let accept_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&recv_accept, stream, &dst_clone2, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });
        let send_sas2 = sender.clone();
        let sender_sas_task2 = tokio::spawn(async move {
            while let Ok(ev) = s_rx2.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    send_sas2
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: false,
                            },
                            2_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let recv_approver2 = receiver.clone();
        let approver_task2 = tokio::spawn(async move {
            while let Ok(ev) = r_rx2.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        recv_approver2
                            .dispatch(
                                CoreCommand::RespondToSasVerification {
                                    device_id: peer_profile.device_id,
                                    confirmed: true,
                                    trust_device: false,
                                },
                                2_000,
                            )
                            .unwrap();
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, .. } => {
                        recv_approver2
                            .dispatch(
                                CoreCommand::RespondToIncomingTransfer {
                                    transfer_id,
                                    decision: ReceiverDecisionChoice::Accept,
                                },
                                2_000,
                            )
                            .unwrap();
                        break;
                    }
                    _ => {}
                }
            }
        });

        send_files_over_lan(
            &sender,
            addr,
            "tx-consent-accept",
            &[OutgoingFileSpec {
                file_id: "f-sec".to_string(),
                relative_path: "secret.txt".to_string(),
                local_disk_path: src_file,
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();
        sender_sas_task2.await.unwrap();
        approver_task2.await.unwrap();
        let completed = accept_task.await.unwrap();
        assert_eq!(completed.saved_files.len(), 1);
        assert!(dst_dir.join("secret.txt").exists());

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_browser_share_expiry_and_text_to_disk() {
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::web_share::BrowserSharedItem;
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_web_exp_{}", rand::random::<u32>()));
        let shared_dir = temp_root.join("shared");
        let upload_dir = temp_root.join("uploads");
        tokio::fs::create_dir_all(&shared_dir).await.unwrap();
        tokio::fs::create_dir_all(&upload_dir).await.unwrap();

        let shared_path = shared_dir.join("one.txt");
        tokio::fs::write(&shared_path, b"One-time payload")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "one".to_string(),
                    display_name: "one.txt".to_string(),
                    local_path: shared_path.display().to_string(),
                    size_bytes: 16,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetLargeFileLinkOptions {
                expiry: "one-time".to_string(),
                password_enabled: false,
                password: String::new(),
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: false,
            },
            1_000,
        )
        .unwrap();

        let server = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            upload_dir.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        async fn send_req(
            srv: &BrowserShareHttpServer,
            core: &NexSendCore,
            addr: SocketAddr,
            raw: &[u8],
        ) -> String {
            let bytes = raw.to_vec();
            let fut = tokio::spawn(async move {
                let mut s = TcpStream::connect(addr).await.unwrap();
                s.write_all(&bytes).await.unwrap();
                let mut out = Vec::new();
                s.read_to_end(&mut out).await.unwrap();
                String::from_utf8_lossy(&out).to_string()
            });
            srv.accept_and_serve_once(core).await.unwrap();
            fut.await.unwrap()
        }

        // 1. POST /api/v1/text saves a real file to disk & emits IncomingTextReceived
        let mut ev_rx = core.subscribe_events();
        let text_body = b"Hello from Safari browser!";
        let req_txt = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nContent-Length: {}\r\n\r\n",
            text_body.len()
        );
        let mut full_txt = req_txt.into_bytes();
        full_txt.extend_from_slice(text_body);
        let txt_resp = send_req(&server, &core, addr, &full_txt).await;
        assert!(txt_resp.starts_with("HTTP/1.1 200 OK"));
        let mut saw_text_event = false;
        while let Ok(ev) = ev_rx.try_recv() {
            if let CoreEvent::IncomingTextReceived { text_content, saved_path, .. } = ev {
                assert_eq!(text_content, "Hello from Safari browser!");
                assert!(saved_path.is_some());
                assert!(std::path::Path::new(&saved_path.unwrap()).exists());
                saw_text_event = true;
            }
        }
        assert!(saw_text_event);

        // 2. First download in one-time mode succeeds; second download returns 410 Gone
        let first_dl = send_req(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/one HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(first_dl.starts_with("HTTP/1.1 200 OK"));
        assert!(first_dl.ends_with("One-time payload"));

        let second_dl = send_req(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/one HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(second_dl.starts_with("HTTP/1.1 410 Gone"));

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_lz77_bomb_rejected() {
        // Claiming >16 MiB decompressed output in the 4-byte LE header must fail immediately.
        let oversized_len = (16u32 * 1024 * 1024) + 1;
        let mut fake = oversized_len.to_le_bytes().to_vec();
        fake.extend_from_slice(&[0u8, 1, b'A']);
        assert!(crate::compression::decompress_chunk(&fake, true).is_err());

        // Claiming 100 bytes while stream expands past expected_len must fail rather than over-allocate.
        let mut mismatch = 4u32.to_le_bytes().to_vec();
        mismatch.extend_from_slice(&[0u8, 8, b'a', b'b', b'c', b'd', b'e', b'f', b'g', b'h']);
        assert!(crate::compression::decompress_chunk(&mismatch, true).is_err());
    }

    #[test]
    fn test_discovery_beacon_full_profile_and_replay_window() {
        let id = identity::LocalDeviceIdentity::generate(
            "Pixel 9",
            "bolt_blue",
            identity::DeviceFormFactor::Phone,
            identity::DevicePlatform::Android,
        );
        let mut beacon = net_discovery::DiscoveryBeacon::new_signed(
            net_discovery::BeaconKind::Presence,
            &id,
            53319,
            1_000_000,
        );
        assert!(beacon.verify_fresh(1_050_000, 120_000));
        // Outside replay freshness window (>120s skew) must fail verify_fresh
        assert!(!beacon.verify_fresh(1_300_000, 120_000));

        // Tampering avatar_icon / platform after signing must fail signature check
        beacon.profile.avatar_icon = "spoofed_icon".to_string();
        assert!(!beacon.verify());
    }

    #[tokio::test]
    async fn test_lan_nested_folder_conflict_non_overwrite() {
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_nested_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(dst_dir.join("Album/Raw")).await.unwrap();
        tokio::fs::write(dst_dir.join("Album/Raw/shot.jpg"), b"ORIGINAL-IMAGE")
            .await
            .unwrap();

        let src_file = src_dir.join("shot.jpg");
        tokio::fs::write(&src_file, b"NEW-DUPLICATE-IMAGE").await.unwrap();

        let recv_settings = AppSettings {
            quick_save_mode: settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let receiver_core = NexSendCore::new(
            recv_settings,
            identity::DeviceFormFactor::Desktop,
            identity::DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let sender_settings = AppSettings {
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let sender_core = NexSendCore::new(
            sender_settings,
            identity::DeviceFormFactor::Phone,
            identity::DevicePlatform::Android,
            "127.0.0.1",
            None,
        );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let r_core = receiver_core.clone();
        let r_dst = dst_dir.clone();
        let r_task = tokio::spawn(async move {
            net_transport::receive_once_over_lan(&r_core, &listener, &r_dst, std::collections::BTreeMap::new())
                .await
                .unwrap()
        });

        let sent = net_transport::send_files_over_lan(
            &sender_core,
            addr,
            "tx-nested-conflict",
            &[net_transport::OutgoingFileSpec {
                file_id: "f1".to_string(),
                relative_path: "Album/Raw/shot.jpg".to_string(),
                local_disk_path: src_file,
                mime_type: "application/octet-stream".to_string(),
                content_kind: transfer::TransferContentKind::File,
            }],
            64 * 1024,
        )
        .await
        .unwrap();
        assert_eq!(sent.total_bytes, 19);

        let done = r_task.await.unwrap();
        // Original nested file MUST remain untouched and incoming saved as `shot (1).jpg`
        assert_eq!(
            tokio::fs::read(dst_dir.join("Album/Raw/shot.jpg"))
                .await
                .unwrap(),
            b"ORIGINAL-IMAGE"
        );
        assert_eq!(
            tokio::fs::read(dst_dir.join("Album/Raw/shot (1).jpg"))
                .await
                .unwrap(),
            b"NEW-DUPLICATE-IMAGE"
        );
        assert!(done.saved_files[0].ends_with("shot (1).jpg"));

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_web_share_pin_rate_limit_and_cookie_upgrade() {
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_rate_{}", rand::random::<u32>()));
        let share_file = temp_root.join("secret.txt");
        tokio::fs::create_dir_all(&temp_root).await.unwrap();
        tokio::fs::write(&share_file, b"Top Secret Document")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings::default(),
            identity::DeviceFormFactor::Desktop,
            identity::DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("9876".to_string()),
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: web_share::BrowserSharedItem {
                    item_id: "sec".to_string(),
                    display_name: "secret.txt".to_string(),
                    local_path: share_file.display().to_string(),
                    size_bytes: 19,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_001,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: web_share::BrowserShareStatus::Running,
            },
            1_002,
        )
        .unwrap();

        let server = net_web_share::BrowserShareHttpServer::bind(
            "127.0.0.2:0".parse::<std::net::SocketAddr>().unwrap(),
            temp_root.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        async fn req(
            srv: &net_web_share::BrowserShareHttpServer,
            core: &NexSendCore,
            addr: std::net::SocketAddr,
            raw: &[u8],
        ) -> String {
            let v = raw.to_vec();
            let fut = tokio::spawn(async move {
                use tokio::io::{AsyncReadExt, AsyncWriteExt};
                let sock = tokio::net::TcpSocket::new_v4().unwrap();
                sock.bind("127.0.0.2:0".parse().unwrap()).unwrap();
                let mut s = sock.connect(addr).await.unwrap();
                s.write_all(&v).await.unwrap();
                let mut buf = Vec::new();
                s.read_to_end(&mut buf).await.unwrap();
                String::from_utf8_lossy(&buf).to_string()
            });
            srv.accept_and_serve_once(core).await.unwrap();
            fut.await.unwrap()
        }

        // First 4 bad PINs -> 401; 5th bad PIN triggers 429 Too Many Requests
        for attempt in 0..5 {
            let r = req(
                &server,
                &core,
                addr,
                b"GET /api/v1/download/sec HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 0000\r\n\r\n",
            )
            .await;
            if attempt < 4 {
                assert!(r.starts_with("HTTP/1.1 401 Unauthorized"), "got {r}");
            } else {
                assert!(r.starts_with("HTTP/1.1 429 Too Many Requests"), "got {r}");
            }
        }

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_phase5_wired_queue_scheduler_clipboard_sync_and_i18n() {
        let mut settings = AppSettings::default();
        settings.locale_code = "ar-SA".to_string();
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "192.168.1.50",
            None,
        );

        // Multi-locale bundle + RTL flag + core default locale resolution
        let ar = core.localized_bundle(None);
        assert_eq!(ar.locale_code, "ar");
        assert!(ar.is_rtl);
        assert!(ar.strings.contains_key("nav.nearby"));
        let es = core.localized_bundle(Some("es-MX"));
        assert_eq!(es.locale_code, "es");
        assert!(!es.is_rtl);
        assert!(crate::settings::supported_locales().len() >= 5);

        // Register 4 peers so TransferQueueScheduler (max_concurrent_fast_transports = 3) queues the 4th
        let mut peer_ids = Vec::new();
        for idx in 1..=4 {
            let dev = LocalDeviceIdentity::generate(
                &format!("Peer {idx}"),
                "phone",
                DeviceFormFactor::Phone,
                DevicePlatform::Android,
            );
            peer_ids.push(dev.profile.device_id.clone());
            core.notify_peer_discovered(
                dev.profile,
                DiscoveryMethod::UdpBroadcast,
                vec![TransportEndpoint {
                    kind: TransportKind::Lan,
                    address: format!("192.168.1.{}:53319", 60 + idx),
                    rtt_ms: Some(3),
                }],
                1_000,
            );
        }

        let item = TransferItemManifest {
            file_id: "f1".to_string(),
            relative_path: "doc.pdf".to_string(),
            size_bytes: 4_096,
            mime_type: "application/pdf".to_string(),
            content_kind: TransferContentKind::File,
            total_chunks: 4,
            full_file_blake3_hex: compute_blake3_hex(b"sample"),
            thumbnail_base64: None,
            is_executable_warning: false,
        };
        core.dispatch(
            CoreCommand::SendItemsToDevices {
                target_device_ids: peer_ids.clone(),
                items: vec![item],
                text_preview: None,
            },
            1_010,
        )
        .unwrap();

        let jobs = core.queued_jobs();
        assert_eq!(jobs.len(), 4);
        let in_prog = jobs
            .iter()
            .filter(|j| j.status == TransferStatus::InProgress)
            .count();
        let queued = jobs
            .iter()
            .filter(|j| j.status == TransferStatus::Queued)
            .count();
        assert_eq!(in_prog, 3);
        assert_eq!(queued, 1);
        assert!(jobs.iter().all(|j| j.fanout_batch_id.is_some()));

        // Completing one active transfer promotes the 4th queued job automatically
        let first_active_id = jobs
            .iter()
            .find(|j| j.status == TransferStatus::InProgress)
            .unwrap()
            .transfer_id
            .clone();
        core.complete_outgoing_transfer(&first_active_id, 1_020);
        let jobs_after = core.queued_jobs();
        let queued_after = jobs_after
            .iter()
            .filter(|j| j.status == TransferStatus::Queued)
            .count();
        assert_eq!(queued_after, 0);

        // Opt-in ClipboardSyncManager wired through NexSendCore
        assert!(core.prepare_outgoing_clipboard_targets("secret clip").is_empty());
        core.set_clipboard_sync_enabled(true);
        core.dispatch(
            CoreCommand::SetPeerTrust {
                device_id: peer_ids[0].clone(),
                trust_level: TrustLevel::MyDevice,
            },
            1_030,
        )
        .unwrap();
        let targets = core.prepare_outgoing_clipboard_targets("https://example.local");
        assert_eq!(targets, vec![peer_ids[0].clone()]);
        // Consecutive identical text is deduplicated
        assert!(core
            .prepare_outgoing_clipboard_targets("https://example.local")
            .is_empty());
        // Incoming clipboard from non-MyDevice peer is rejected
        assert!(core.accept_incoming_clipboard(&peer_ids[1], "untrusted").is_err());
        assert!(core
            .accept_incoming_clipboard(&peer_ids[0], "fresh clip from my phone")
            .unwrap());
    }

    #[tokio::test]
    async fn test_security_pinning_blocked_and_pre_transfer_sas_pair_verify() {
        use crate::boundary::{CoreCommand, CoreEvent};
        use crate::crypto::TrustLevel;
        use crate::identity::{DeviceFormFactor, DevicePlatform};
        use crate::net_transport::{receive_once_over_lan, send_files_over_lan, OutgoingFileSpec};
        use crate::settings::{AppSettings, QuickSaveMode};
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_sas_pin_test_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();
        let src_file = src_dir.join("verified.txt");
        tokio::fs::write(&src_file, b"authenticated payload").await.unwrap();

        let mut sender_settings = AppSettings::default();
        sender_settings.require_sas_verification_on_first_connect = true;
        let sender = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let mut recv_settings = AppSettings::default();
        recv_settings.quick_save_mode = QuickSaveMode::On;
        recv_settings.require_sas_verification_on_first_connect = true;
        let receiver = NexSendCore::new(
            recv_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        // 1. Pre-transfer SAS mismatch (confirmed = false) aborts BEFORE sending transfer offer/bytes
        let listener1 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr1 = listener1.local_addr().unwrap();
        let mut s_rx = sender.subscribe_events();
        let mut r_rx = receiver.subscribe_events();

        let s_clone = sender.clone();
        let s_responder = tokio::spawn(async move {
            while let Ok(ev) = s_rx.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    s_clone
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: false,
                                trust_device: false,
                            },
                            1_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let r_clone = receiver.clone();
        let r_responder = tokio::spawn(async move {
            while let Ok(ev) = r_rx.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    r_clone
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: false,
                            },
                            1_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let r_core1 = receiver.clone();
        let r_dst1 = dst_dir.clone();
        let recv_task1 = tokio::spawn(async move {
            receive_once_over_lan(&r_core1, &listener1, &r_dst1, BTreeMap::new()).await
        });

        let send_mismatch = send_files_over_lan(
            &sender,
            addr1,
            "tx-sas-mismatch",
            &[OutgoingFileSpec {
                file_id: "f1".to_string(),
                relative_path: "verified.txt".to_string(),
                local_disk_path: src_file.clone(),
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await;
        assert!(send_mismatch.is_err());
        assert!(recv_task1.await.unwrap().is_err());
        s_responder.await.unwrap();
        r_responder.await.unwrap();
        assert!(!dst_dir.join("verified.txt").exists());

        // 2. Confirm SAS & trust device on both sides -> succeeds and pins TrustLevel::Trusted
        let listener2 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr2 = listener2.local_addr().unwrap();
        let mut s_rx2 = sender.subscribe_events();
        let mut r_rx2 = receiver.subscribe_events();
        let s_clone2 = sender.clone();
        let s_ok = tokio::spawn(async move {
            while let Ok(ev) = s_rx2.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    s_clone2
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            2_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let r_clone2 = receiver.clone();
        let r_ok = tokio::spawn(async move {
            while let Ok(ev) = r_rx2.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    r_clone2
                        .dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            2_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let r_core2 = receiver.clone();
        let r_dst2 = dst_dir.clone();
        let recv_task2 = tokio::spawn(async move {
            receive_once_over_lan(&r_core2, &listener2, &r_dst2, BTreeMap::new())
                .await
                .unwrap()
        });
        send_files_over_lan(
            &sender,
            addr2,
            "tx-sas-confirmed",
            &[OutgoingFileSpec {
                file_id: "f1".to_string(),
                relative_path: "verified.txt".to_string(),
                local_disk_path: src_file.clone(),
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();
        s_ok.await.unwrap();
        r_ok.await.unwrap();
        let completed2 = recv_task2.await.unwrap();
        assert_eq!(completed2.saved_files.len(), 1);
        assert!(dst_dir.join("verified.txt").exists());

        // 3. Subsequent transfer to trusted & pinned peer skips SAS prompt automatically!
        let listener3 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr3 = listener3.local_addr().unwrap();
        let r_core3 = receiver.clone();
        let r_dst3 = dst_dir.clone();
        let recv_task3 = tokio::spawn(async move {
            receive_once_over_lan(&r_core3, &listener3, &r_dst3, BTreeMap::new())
                .await
                .unwrap()
        });
        send_files_over_lan(
            &sender,
            addr3,
            "tx-sas-trusted-skip",
            &[OutgoingFileSpec {
                file_id: "f1".to_string(),
                relative_path: "verified.txt".to_string(),
                local_disk_path: src_file.clone(),
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();
        assert_eq!(recv_task3.await.unwrap().saved_files.len(), 1);

        // 4. Key pinning violation: spoofed signing key for known device_id is rejected
        let mut spoofed_profile = sender.local_identity().profile;
        spoofed_profile.public_key_hex = "00".repeat(32);
        assert!(receiver.verify_and_pin_peer_identity(&spoofed_profile, 3_000).is_err());

        // 5. Blocked peer rejection on sender side
        let receiver_id = receiver.local_identity().profile.device_id;
        sender
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: receiver_id,
                    trust_level: TrustLevel::Blocked,
                },
                4_000,
            )
            .unwrap();
        let listener4 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr4 = listener4.local_addr().unwrap();
        let r_core4 = receiver.clone();
        let r_dst4 = dst_dir.clone();
        let recv_task4 = tokio::spawn(async move {
            let _ = tokio::time::timeout(
                std::time::Duration::from_millis(500),
                receive_once_over_lan(&r_core4, &listener4, &r_dst4, BTreeMap::new()),
            )
            .await;
        });
        let blocked_send = send_files_over_lan(
            &sender,
            addr4,
            "tx-blocked",
            &[OutgoingFileSpec {
                file_id: "f1".to_string(),
                relative_path: "verified.txt".to_string(),
                local_disk_path: src_file,
                mime_type: "text/plain".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await;
        assert!(blocked_send.is_err());
        let _ = recv_task4.await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_web_share_hardening_pin_approval_and_atomic_one_time() {
        use crate::boundary::{CoreCommand, CoreEvent};
        use crate::identity::{DeviceFormFactor, DevicePlatform};
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::settings::AppSettings;
        use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        // Default LargeFile link password toggle must be opt-in (false)
        assert!(!AppSettings::default().large_file_link_password_enabled);

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_web_hardening_{}", rand::random::<u32>()));
        let upload_dir = temp_root.join("uploads");
        let shared_dir = temp_root.join("shared");
        tokio::fs::create_dir_all(&upload_dir).await.unwrap();
        tokio::fs::create_dir_all(&shared_dir).await.unwrap();
        let secret_path = shared_dir.join("once.txt");
        tokio::fs::write(&secret_path, b"one-time-payload").await.unwrap();

        let mut settings = AppSettings::default();
        settings.large_file_link_expiry = "one-time".to_string();
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("9876".to_string()),
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: true,
            },
            1_050,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-once".to_string(),
                    display_name: "once.txt".to_string(),
                    local_path: secret_path.display().to_string(),
                    size_bytes: 16,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_100,
        )
        .unwrap();

        let server = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            upload_dir.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        async fn send_raw(
            server: &BrowserShareHttpServer,
            core: &NexSendCore,
            addr: SocketAddr,
            req: &[u8],
        ) -> String {
            let core_c = core.clone();
            let req_vec = req.to_vec();
            let client = tokio::spawn(async move {
                let mut stream = TcpStream::connect(addr).await.unwrap();
                stream.write_all(&req_vec).await.unwrap();
                let mut buf = Vec::new();
                stream.read_to_end(&mut buf).await.unwrap();
                String::from_utf8_lossy(&buf).to_string()
            });
            server.accept_and_serve_once(&core_c).await.unwrap();
            client.await.unwrap()
        }

        // 1. Query-string ?pin=9876 must NOT authenticate
        let query_pin_resp = send_raw(
            &server,
            &core,
            addr,
            b"GET /api/v1/qr.svg?pin=9876 HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(query_pin_resp.starts_with("HTTP/1.1 401 Unauthorized"));

        // 2. Duplicate Content-Length rejected with 400 Bad Request
        let dup_cl = send_raw(
            &server,
            &core,
            addr,
            b"POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\nContent-Length: 5\r\nContent-Length: 10\r\n\r\nhello",
        )
        .await;
        assert!(dup_cl.starts_with("HTTP/1.1 400 Bad Request"));

        // 3. Authenticated /api/v1/info must NOT expose host filesystem `local_path`
        let auth_info = send_raw(
            &server,
            &core,
            addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\n\r\n",
        )
        .await;
        assert!(auth_info.starts_with("HTTP/1.1 200 OK"));
        let info_body = auth_info.split("\r\n\r\n").nth(1).unwrap_or("");
        assert!(!info_body.contains("local_path"));
        assert!(!info_body.contains(&secret_path.display().to_string()));

        // 4. Paused status returns 503 on transfer endpoints and redacts url/short_access_code
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Paused,
            },
            1_200,
        )
        .unwrap();
        let paused_info = send_raw(
            &server,
            &core,
            addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\n\r\n",
        )
        .await;
        let paused_json: serde_json::Value =
            serde_json::from_str(paused_info.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        assert_eq!(paused_json["url"], "");
        assert_eq!(paused_json["short_access_code"], "");
        assert_eq!(paused_json["shared_items"].as_array().unwrap().len(), 0);

        let paused_dl = send_raw(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/item-once HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\n\r\n",
        )
        .await;
        assert!(paused_dl.starts_with("HTTP/1.1 503 Service Unavailable"));

        // Resume Running
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Running,
            },
            1_300,
        )
        .unwrap();

        // 5. PIN + require_upload_approval AND-logic applies to /api/v1/text even with valid PIN
        let mut rx = core.subscribe_events();
        let core_approver = core.clone();
        let approver = tokio::spawn(async move {
            while let Ok(ev) = rx.recv().await {
                if let CoreEvent::BrowserUploadApprovalRequested { request } = ev {
                    core_approver
                        .dispatch(
                            CoreCommand::RespondToBrowserUpload {
                                request_id: request.request_id,
                                approve: true,
                                trust_session: false,
                            },
                            1_400,
                        )
                        .unwrap();
                    break;
                }
            }
        });
        let text_payload = b"hello host with approval";
        let text_req = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\nContent-Length: {}\r\n\r\n",
            text_payload.len()
        );
        let mut full_text_req = text_req.into_bytes();
        full_text_req.extend_from_slice(text_payload);
        let text_resp = send_raw(&server, &core, addr, &full_text_req).await;
        assert!(text_resp.starts_with("HTTP/1.1 200 OK"));
        approver.await.unwrap();

        // 6. Concurrent one-time download race: exactly ONE 200 OK and ONE 410 Gone
        let c1 = tokio::spawn(async move {
            let mut s = TcpStream::connect(addr).await.unwrap();
            s.write_all(
                b"GET /api/v1/download/item-once HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\n\r\n",
            )
            .await
            .unwrap();
            let mut buf = Vec::new();
            s.read_to_end(&mut buf).await.unwrap();
            String::from_utf8_lossy(&buf).to_string()
        });
        let c2 = tokio::spawn(async move {
            let mut s = TcpStream::connect(addr).await.unwrap();
            s.write_all(
                b"GET /api/v1/download/item-once HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 9876\r\n\r\n",
            )
            .await
            .unwrap();
            let mut buf = Vec::new();
            s.read_to_end(&mut buf).await.unwrap();
            String::from_utf8_lossy(&buf).to_string()
        });
        server.accept_and_serve_once(&core).await.unwrap();
        server.accept_and_serve_once(&core).await.unwrap();
        let r1 = c1.await.unwrap();
        let r2 = c2.await.unwrap();
        let ok_count = [r1.as_str(), r2.as_str()]
            .iter()
            .filter(|r| r.starts_with("HTTP/1.1 200 OK"))
            .count();
        let gone_count = [r1.as_str(), r2.as_str()]
            .iter()
            .filter(|r| r.starts_with("HTTP/1.1 410 Gone"))
            .count();
        assert_eq!(ok_count, 1);
        assert_eq!(gone_count, 1);

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_speed_estimator_accuracy_idle_non_decay_and_chunk_size() {
        use crate::settings::AppSettings;
        use crate::transfer::{
            SpeedEstimator, TransferContentKind, TransferDirection, TransferItemManifest,
            TransferSession, TransferStatus,
        };
        use crate::transport::TransportKind;
        use std::collections::BTreeMap;

        // 1. SpeedEstimator must preserve speed across identical idle snapshot polls and freeze when paused
        let mut est = SpeedEstimator::default();
        let (bps1, _) = est.record_sample_with_active(0, 10_000_000, 1_000, true);
        assert_eq!(bps1, 0.0);

        let (bps2, eta2) = est.record_sample_with_active(2_000_000, 10_000_000, 2_000, true);
        assert!(bps2 > 1_500_000.0, "expected ~2 MB/s, got {bps2}");
        assert!(eta2.is_some());

        // Repeated UI polls before next chunk arrives (cumulative bytes unchanged) must NOT decay speed
        let (bps_poll_1, _) = est.record_sample_with_active(2_000_000, 10_000_000, 2_500, true);
        let (bps_poll_2, _) = est.record_sample_with_active(2_000_000, 10_000_000, 3_000, true);
        assert_eq!(bps_poll_1, bps2);
        assert_eq!(bps_poll_2, bps2);

        // Pausing freezes smoothed_bps and clears ETA
        let (bps_paused, eta_paused) =
            est.record_sample_with_active(2_000_000, 10_000_000, 8_000, false);
        assert_eq!(bps_paused, bps2);
        assert!(eta_paused.is_none());

        // 2. Non-default chunk size (64 KiB) computes exact transferred bytes and monotonic IDs
        let manifest = TransferItemManifest {
            file_id: "f1".to_string(),
            relative_path: "sample.bin".to_string(),
            size_bytes: 100 * 1024,
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
            total_chunks: 2,
            full_file_blake3_hex: String::new(),
            thumbnail_base64: None,
            is_executable_warning: false,
        };
        let mut sess = TransferSession::new_with_chunk_size(
            "tx-chunk-test",
            "PEER-1",
            "Peer",
            TransferDirection::Receiving,
            TransportKind::Lan,
            vec![manifest],
            64 * 1024,
        );
        sess.status = TransferStatus::InProgress;
        sess.restore_verified_chunks(&BTreeMap::from([("f1".to_string(), vec![0])]));
        let snap1 = sess.snapshot(10_500);
        assert_eq!(snap1.bytes_transferred, 64 * 1024);

        sess.restore_verified_chunks(&BTreeMap::from([("f1".to_string(), vec![1])]));
        let snap2 = sess.snapshot(11_000);
        assert_eq!(snap2.bytes_transferred, 100 * 1024);

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let id_a = core.next_transfer_id("tx", 5_000);
        let id_b = core.next_transfer_id("tx", 5_000);
        assert_ne!(id_a, id_b);
    }

    #[test]
    fn test_manual_code_and_qr_pairing_uri_resolution() {
        use crate::boundary::CoreCommand;
        use crate::settings::AppSettings;

        let mut rx_settings = AppSettings::default();
        rx_settings.device_name = "Pixel 9 Office".to_string();
        rx_settings.transfer_port = 54321;
        let receiver = NexSendCore::new(
            rx_settings,
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "192.168.10.42",
            None,
        );
        let pairing_uri = receiver.local_pairing_uri();
        assert!(pairing_uri.starts_with("nexsend://pair?"));
        let rx_snap = receiver.state_snapshot(1_000);

        let sender = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.10.10",
            None,
        );

        // 1. Pair using full cryptographic pairing URI
        sender
            .dispatch(
                CoreCommand::ConnectByManualCode {
                    code: pairing_uri.clone(),
                },
                2_000,
            )
            .unwrap();
        let peers = sender.state_snapshot(2_001).nearby_devices;
        assert_eq!(peers.len(), 1);
        assert_eq!(peers[0].profile.device_id, rx_snap.local_profile.device_id);
        assert_eq!(
            peers[0].profile.public_key_hex,
            rx_snap.local_profile.public_key_hex
        );
        assert_eq!(peers[0].endpoints[0].address, "192.168.10.42:54321");

        // 2. Reject forged URI where id != derive_device_id(pk)
        let forged = format!(
            "nexsend://pair?ip=192.168.10.42&port=54321&id=FORGED-ID&pk={}",
            rx_snap.local_profile.public_key_hex
        );
        assert!(sender
            .dispatch(CoreCommand::ConnectByManualCode { code: forged }, 2_002)
            .is_err());

        // 3. Direct IP:Port resolution
        sender
            .dispatch(
                CoreCommand::ConnectByManualCode {
                    code: "192.168.10.99:53319".to_string(),
                },
                2_003,
            )
            .unwrap();
        assert!(sender
            .state_snapshot(2_004)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == "192.168.10.99:53319")));
    }

    #[tokio::test]
    async fn test_wire_pause_resume_and_part_file_isolation() {
        use crate::boundary::{CoreCommand, CoreEvent};
        use crate::net_transport::{
            receive_stream_over_lan, send_files_over_lan, OutgoingFileSpec,
        };
        use crate::protocol::TransferControlAction;
        use crate::transfer::{TransferContentKind, TransferStatus};
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_fix3_wire_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        // Pre-seed another transfer's partial file to ensure active transfers do not clobber it
        let other_part = dst_dir.join("payload.bin.nexsend.tx-other-99.part");
        tokio::fs::write(&other_part, b"OTHER_PARTIAL_BYTES").await.unwrap();

        let src_path = src_dir.join("payload.bin");
        let payload: Vec<u8> = (0..(1_500_000usize))
            .map(|i| (i.wrapping_mul(31) & 0xFF) as u8)
            .collect();
        tokio::fs::write(&src_path, &payload).await.unwrap();

        let mut sender_settings = AppSettings::default();
        sender_settings.device_name = "Sender".to_string();
        sender_settings.require_sas_verification_on_first_connect = false;
        let sender_core = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let mut receiver_settings = AppSettings::default();
        receiver_settings.device_name = "Receiver".to_string();
        receiver_settings.quick_save_mode = crate::settings::QuickSaveMode::On;
        receiver_settings.require_sas_verification_on_first_connect = false;
        let receiver_core = NexSendCore::new(
            receiver_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let mut rx_events = receiver_core.subscribe_events();
        let mut sx_events = sender_core.subscribe_events();

        let rx_core_clone = receiver_core.clone();
        let dst_clone = dst_dir.clone();
        let rx_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&rx_core_clone, stream, &dst_clone, BTreeMap::new()).await
        });

        let spec = OutgoingFileSpec {
            file_id: "payload-1".to_string(),
            relative_path: "payload.bin".to_string(),
            local_disk_path: src_path,
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        };
        let tx_id = sender_core.next_transfer_id("tx-wire", 1_000);
        let sx_core_clone = sender_core.clone();
        let tx_id_clone = tx_id.clone();
        let sx_task = tokio::spawn(async move {
            send_files_over_lan(&sx_core_clone, addr, tx_id_clone, &[spec], 0).await
        });

        // Wait briefly for in-progress frame then pause from receiver side -> sender must observe Pause and Resume cleanly
        let mut paused = false;
        for _ in 0..50 {
            if let Ok(Ok(CoreEvent::TransferProgressUpdated { progress })) =
                tokio::time::timeout(std::time::Duration::from_millis(80), rx_events.recv()).await
            {
                if matches!(progress.status, TransferStatus::InProgress) && !paused {
                    receiver_core
                        .dispatch(
                            CoreCommand::ControlTransfer {
                                transfer_id: progress.transfer_id.clone(),
                                action: TransferControlAction::Pause { file_id: None },
                            },
                            2_000,
                        )
                        .unwrap();
                    paused = true;
                    break;
                }
            }
        }

        // Wait until sender core observes the remote Pause (if transfer hasn't already completed synchronously on loopback)
        if paused {
            let mut saw_remote_pause = false;
            let deadline = tokio::time::Instant::now() + std::time::Duration::from_millis(800);
            while tokio::time::Instant::now() < deadline {
                if let Ok(Ok(CoreEvent::TransferProgressUpdated { progress })) =
                    tokio::time::timeout(std::time::Duration::from_millis(50), sx_events.recv())
                        .await
                {
                    if matches!(progress.status, TransferStatus::Paused) {
                        saw_remote_pause = true;
                        break;
                    }
                    if matches!(progress.status, TransferStatus::Completed) {
                        break;
                    }
                }
            }
            if saw_remote_pause {
                tokio::time::sleep(std::time::Duration::from_millis(80)).await;
                sender_core
                    .dispatch(
                        CoreCommand::ControlTransfer {
                            transfer_id: tx_id.clone(),
                            action: TransferControlAction::Resume { file_id: None },
                        },
                        3_000,
                    )
                    .unwrap();
            } else {
                // Ensure receiver is resumed even if loopback finished sender TX buffer before Pause arrived
                let _ = receiver_core.dispatch(
                    CoreCommand::ResumeAllTransfers,
                    3_000,
                );
            }
        }

        let (rx_res, sx_res) = tokio::join!(rx_task, sx_task);
        let completed_rx = rx_res.unwrap().unwrap().unwrap();
        let completed_sx = sx_res.unwrap().unwrap();
        assert_eq!(completed_sx.total_bytes, payload.len() as u64);
        assert_eq!(completed_rx.total_bytes, payload.len() as u64);
        assert_eq!(
            tokio::fs::read(dst_dir.join("payload.bin")).await.unwrap(),
            payload
        );
        // Distinct transfer ID's partial file must NOT be clobbered or deleted
        assert_eq!(
            tokio::fs::read(&other_part).await.unwrap(),
            b"OTHER_PARTIAL_BYTES"
        );

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn relay_envelope_uses_random_nonces_and_authenticates_aad() {
        use crate::rooms_and_relay::RelayEnvelope;

        let secret = [0x42u8; 32];
        let pt = b"confidential clipboard payload";
        let env1 = RelayEnvelope::seal("team-alpha", &secret, 7, pt).unwrap();
        let env2 = RelayEnvelope::seal("team-alpha", &secret, 7, pt).unwrap();

        assert_eq!(env1.nonce_hex.len(), 24);
        assert_ne!(env1.nonce_hex, env2.nonce_hex);
        assert_ne!(env1.ciphertext_base64, env2.ciphertext_base64);
        assert_eq!(env1.open(&secret).unwrap(), pt);
        assert_eq!(env2.open(&secret).unwrap(), pt);

        // Tampering sequence or room code breaks AEAD AAD authentication
        let mut wrong_seq = env1.clone();
        wrong_seq.sequence = 8;
        assert!(wrong_seq.open(&secret).is_err());

        let mut wrong_room = env1;
        wrong_room.room_code = "TEAM-BETA".to_string();
        assert!(wrong_room.open(&secret).is_err());
    }

    #[test]
    fn settings_pin_expiry_and_history_pruning_sync() {
        use crate::history::HistoryEntry;
        use crate::persistence::StatePersistenceManager;
        use crate::transfer::TransferDirection;
        use std::time::{SystemTime, UNIX_EPOCH};

        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_fix4_settings_{}", rand::random::<u32>()));
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;
        let three_days_ms = 3 * 86_400_000u64;

        let init_core = NexSendCore::load_or_init(
            &temp_dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        )
        .unwrap();
        init_core.save_to_dir(&temp_dir).unwrap();
        drop(init_core);

        let pm = StatePersistenceManager::new(&temp_dir);
        let (_identity, mut persisted) = pm
            .load(DeviceFormFactor::Desktop, DevicePlatform::Windows)
            .unwrap()
            .unwrap();
        persisted.history.record(
            HistoryEntry {
                transfer_id: "old-tx".to_string(),
                peer_device_id: "peer-1".to_string(),
                peer_display_name: "Old Peer".to_string(),
                direction: TransferDirection::Receiving,
                primary_kind: TransferContentKind::File,
                file_names: vec!["old.txt".to_string()],
                saved_paths: vec!["old.txt".to_string()],
                total_bytes: 10,
                status: TransferStatus::Completed,
                timestamp_unix_ms: now_ms - three_days_ms,
            },
            false,
        );
        persisted.history.record(
            HistoryEntry {
                transfer_id: "fresh-tx".to_string(),
                peer_device_id: "peer-1".to_string(),
                peer_display_name: "Fresh Peer".to_string(),
                direction: TransferDirection::Receiving,
                primary_kind: TransferContentKind::File,
                file_names: vec!["fresh.txt".to_string()],
                saved_paths: vec!["fresh.txt".to_string()],
                total_bytes: 20,
                status: TransferStatus::Completed,
                timestamp_unix_ms: now_ms - 1_000,
            },
            false,
        );
        pm.save(persisted).unwrap();

        let core = NexSendCore::load_or_init(
            &temp_dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        )
        .unwrap();

        // SetBrowserSharePin syncs settings PIN fields
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("4242".to_string()),
            },
            now_ms,
        )
        .unwrap();
        let snap1 = core.state_snapshot(now_ms);
        assert_eq!(snap1.browser_share.pin_code.as_deref(), Some("4242"));
        assert_eq!(snap1.settings.browser_share_pin.as_deref(), Some("4242"));
        assert!(snap1.settings.large_file_link_password_enabled);
        assert_eq!(snap1.settings.large_file_link_password, "4242");

        // SetLargeFileLinkOptions clearing password syncs back to browser_share
        core.dispatch(
            CoreCommand::SetLargeFileLinkOptions {
                expiry: "24h".to_string(),
                password_enabled: false,
                password: String::new(),
            },
            now_ms + 10,
        )
        .unwrap();
        let snap2 = core.state_snapshot(now_ms + 10);
        assert_eq!(snap2.settings.large_file_link_expiry, "24h");
        assert!(snap2.browser_share.pin_code.is_none());
        assert!(snap2.settings.browser_share_pin.is_none());

        // UpdateSettings syncs auto_finish, PIN, and prunes history older than auto_clear_history_days
        let mut next_settings = snap2.settings.clone();
        next_settings.auto_close_when_done = true;
        next_settings.auto_clear_history_days = Some(1);
        next_settings.large_file_link_password_enabled = true;
        next_settings.large_file_link_password = "8899".to_string();
        core.dispatch(
            CoreCommand::UpdateSettings {
                settings: next_settings,
            },
            now_ms + 20,
        )
        .unwrap();
        let snap3 = core.state_snapshot(now_ms + 20);
        assert!(snap3.settings.auto_finish_transfers);
        assert_eq!(snap3.browser_share.pin_code.as_deref(), Some("8899"));
        assert_eq!(snap3.settings.browser_share_pin.as_deref(), Some("8899"));

        assert_eq!(snap3.history.len(), 1);
        assert_eq!(snap3.history[0].transfer_id, "fresh-tx");

        let _ = std::fs::remove_dir_all(&temp_dir);
    }

    #[tokio::test]
    async fn web_share_zip64_builder_handles_over_65535_entries() {
        use std::path::PathBuf;

        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_zip64_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_dir).await.unwrap();
        let tiny_file = temp_dir.join("unit.bin");
        tokio::fs::write(&tiny_file, b"").await.unwrap();

        let count: usize = 65_540;
        let sources: Vec<(String, PathBuf)> = (0..count)
            .map(|i| (format!("b/{i:05}.bin"), tiny_file.clone()))
            .collect();

        let (zip_path, zip_size) = crate::net_web_share::build_store_zip_temp_file(&sources)
            .await
            .unwrap();
        assert!(zip_size > 0);
        let bytes = tokio::fs::read(&zip_path).await.unwrap();
        assert_eq!(bytes.len() as u64, zip_size);

        // Tail must contain standard EOCD (22 bytes) with 0xFFFF sentinels, preceded by
        // ZIP64 EOCD Locator (20 bytes, sig 0x07064b50) and ZIP64 EOCD (56 bytes, sig 0x06064b50)
        assert!(bytes.len() >= 22 + 20 + 56);
        let eocd = &bytes[bytes.len() - 22..];
        assert_eq!(&eocd[0..4], &0x0605_4b50u32.to_le_bytes());
        assert_eq!(u16::from_le_bytes([eocd[8], eocd[9]]), 0xFFFF);
        assert_eq!(u16::from_le_bytes([eocd[10], eocd[11]]), 0xFFFF);

        let loc = &bytes[bytes.len() - 42..bytes.len() - 22];
        assert_eq!(&loc[0..4], &0x0706_4b50u32.to_le_bytes());

        let z64 = &bytes[bytes.len() - 98..bytes.len() - 42];
        assert_eq!(&z64[0..4], &0x0606_4b50u32.to_le_bytes());
        let recorded_entries = u64::from_le_bytes(z64[24..32].try_into().unwrap());
        assert_eq!(recorded_entries, count as u64);

        let _ = tokio::fs::remove_file(&zip_path).await;
        let _ = tokio::fs::remove_dir_all(&temp_dir).await;
    }

    #[test]
    fn web_share_brackets_ipv6_urls_cleanly() {
        use crate::web_share::BrowserShareController;

        let ctrl_v6 = BrowserShareController::new("fe80::1", 53320, true);
        let snap_v6 = ctrl_v6.snapshot_at(1_000);
        assert_eq!(snap_v6.url, "http://[fe80::1]:53320");
        assert!(snap_v6.qr_payload.starts_with("http://[fe80::1]:53320/?code="));

        let ctrl_v4 = BrowserShareController::new("192.168.1.42", 53320, true);
        let snap_v4 = ctrl_v4.snapshot_at(1_000);
        assert_eq!(snap_v4.url, "http://192.168.1.42:53320");
    }

    #[tokio::test]
    async fn discovery_probe_reply_tracks_live_transfer_port() {
        use crate::net_discovery::{BeaconKind, UdpDiscoveryNode};

        let host_core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let host_node = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse().unwrap(),
            host_core.local_identity(),
            53319,
        )
        .await
        .unwrap();
        let host_addr = host_node.local_addr().unwrap();

        let peer_core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let peer_node = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse().unwrap(),
            peer_core.local_identity(),
            53319,
        )
        .await
        .unwrap();

        // Update host transfer_port dynamically after UDP socket bind
        let mut next_settings = host_core.state_snapshot(1_000).settings;
        next_settings.transfer_port = 55999;
        host_core
            .dispatch(CoreCommand::UpdateSettings { settings: next_settings }, 1_100)
            .unwrap();
        assert_eq!(host_core.transfer_port(), 55999);
        host_node.set_transfer_port(55999);

        // Peer sends Probe -> Host processes and responds with live transfer_port 55999
        peer_node.send_beacon(BeaconKind::Probe, host_addr).await.unwrap();
        let _ = host_node.recv_and_process_once(&host_core).await.unwrap();
        let reply = peer_node.recv_and_process_once(&peer_core).await.unwrap().unwrap();
        assert_eq!(reply.transfer_port, 55999);
    }

    #[test]
    fn trusted_and_blocked_peers_roundtrip_and_unblock() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let remote = LocalDeviceIdentity::generate(
            "Android Phone",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let remote_id = remote.profile.device_id.clone();

        core.notify_peer_discovered(
            remote.profile.clone(),
            DiscoveryMethod::UdpBroadcast,
            vec![],
            1_000,
        );
        assert_eq!(core.state_snapshot(1_050).nearby_devices.len(), 1);
        assert_eq!(core.state_snapshot(1_050).trusted_devices.len(), 1);

        core.dispatch(
            CoreCommand::SetPeerTrust {
                device_id: remote_id.clone(),
                trust_level: TrustLevel::Blocked,
            },
            1_100,
        )
        .unwrap();
        let snap_blocked = core.state_snapshot(1_150);
        assert!(snap_blocked.nearby_devices.is_empty());
        assert_eq!(snap_blocked.trusted_devices[0].trust_level, TrustLevel::Blocked);

        // Unblocking moves peer back to Unknown and stops dropping future discovery
        core.dispatch(
            CoreCommand::SetPeerTrust {
                device_id: remote_id,
                trust_level: TrustLevel::Unknown,
            },
            1_200,
        )
        .unwrap();
        let snap_unblocked = core.state_snapshot(1_250);
        assert_eq!(snap_unblocked.trusted_devices[0].trust_level, TrustLevel::Unknown);
    }

    #[test]
    fn set_locale_updates_snapshot_bundle_and_rtl() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let en = core.state_snapshot(1_000);
        assert_eq!(en.localized_bundle.locale_code, "en");
        assert!(!en.localized_bundle.is_rtl);

        core.dispatch(
            CoreCommand::SetLocale {
                locale_code: "ar-EG".to_string(),
            },
            1_100,
        )
        .unwrap();
        let ar = core.state_snapshot(1_150);
        assert_eq!(ar.settings.locale_code, "ar");
        assert_eq!(ar.localized_bundle.locale_code, "ar");
        assert!(ar.localized_bundle.is_rtl);
        assert!(ar.localized_bundle.strings.contains_key("nav.nearby"));
    }
}

