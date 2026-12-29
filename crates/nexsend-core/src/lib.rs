//! # `nexsend-core` — The Shared Rust Brain of NexSend
//!
//! All device discovery, transport ranking, connection upgrade logic, protocol framing,
//! cryptographic identity & pairing, chunk integrity verification, resume bitmaps,
//! browser sharing, settings, history, and diagnostics live here and are shared across
//! Android, Windows, Linux, and the Browser Sharing web portal.

pub mod boundary;
pub mod browser_progress;
pub mod compat_io;
pub mod compression;
pub mod crypto;
pub mod diagnostics;
pub mod discovery;
pub mod engine;
pub mod error;
pub mod folder_scanner;
pub mod folder_sync;
pub mod history;
pub mod i18n;
pub mod identity;
pub mod local_routes;
pub mod localsend_compat;
pub mod net_discovery;
pub mod net_transport;
pub mod net_web_share;
#[cfg(any(target_os = "windows", target_os = "linux", target_os = "macos"))]
pub mod network_watch;
pub mod pairdrop_compat;
pub mod persistence;
pub mod protocol;
pub mod protocol_adapter;
pub mod qr;
pub mod queue;
pub mod quickshare_compat;
pub mod radio_coordinator;
pub mod rate_limit;
pub mod relay_net;
pub mod resume_journal;
pub mod rooms_and_relay;
pub mod runtime;
pub mod settings;
mod subnet_sweep;
pub mod transfer;
pub mod transport;
pub mod vault;
pub mod web_share;
pub mod zip_stream;

#[cfg(test)]
mod compat_tests;
#[cfg(test)]
mod network_reliability_tests;
#[cfg(test)]
mod pairdrop_tests;
#[cfg(test)]
mod transfer_reliability_tests;

pub use boundary::{
    CoreCommand, CoreEvent, CoreStateSnapshot, HotspotCredentials, NoopHardwareAdapter,
    PlatformHardwareAdapter,
};
pub use engine::NexSendCore;
pub use error::{CoreError, CoreResult};
pub use net_discovery::{enumerate_os_ipv4_broadcast_targets, enumerate_os_network_interfaces};

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::{compute_blake3_hex, TrustLevel, TrustStore};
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
    fn test_visibility_can_be_changed_while_the_ten_minute_timer_runs() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.10",
            None,
        );
        let now = 1_000_000;
        for mode in [
            VisibilityMode::Hidden,
            VisibilityMode::ContactsOnly,
            VisibilityMode::Everyone,
        ] {
            core.dispatch(CoreCommand::EnableEveryoneForTenMinutes, now)
                .unwrap();
            core.dispatch(CoreCommand::SetVisibilityMode { mode }, now + 1_000)
                .unwrap();
            let snap = core.state_snapshot(now + 2_000);
            assert_eq!(snap.effective_visibility, mode);
            assert_eq!(snap.settings.visibility_mode, mode);
            assert_eq!(snap.visibility_timer_remaining_secs, None);
        }
    }

    #[test]
    fn test_ten_minute_timer_returns_to_the_earlier_mode_and_survives_other_settings() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.10",
            None,
        );
        let now = 1_000_000;
        core.dispatch(
            CoreCommand::SetVisibilityMode {
                mode: VisibilityMode::Hidden,
            },
            now,
        )
        .unwrap();
        core.dispatch(CoreCommand::EnableEveryoneForTenMinutes, now)
            .unwrap();

        // Saving an unrelated setting keeps the timer running.
        let mut settings = core.state_snapshot(now + 1_000).settings;
        assert_eq!(settings.visibility_mode, VisibilityMode::Hidden);
        settings.close_to_tray = !settings.close_to_tray;
        core.dispatch(CoreCommand::UpdateSettings { settings }, now + 1_000)
            .unwrap();
        let during = core.state_snapshot(now + 60_000);
        assert_eq!(during.effective_visibility, VisibilityMode::Everyone);
        assert_eq!(during.visibility_timer_remaining_secs, Some(540));

        // A device that was hidden is hidden again, not visible to its contacts.
        let after = core.state_snapshot(now + TEN_MINUTES_MS + 1);
        assert_eq!(after.effective_visibility, VisibilityMode::Hidden);
        assert_eq!(after.settings.visibility_mode, VisibilityMode::Hidden);
    }

    #[test]
    fn test_remembered_devices_are_limited_and_can_be_cleared() {
        use crate::crypto::MAX_REMEMBERED_DEVICES;
        let template = LocalDeviceIdentity::generate(
            "Peer",
            "laptop",
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
        )
        .profile;
        let peer = |id: &str| {
            let mut profile = template.clone();
            profile.device_id = id.to_string();
            profile
        };
        let mut store = TrustStore::new();
        for (id, level) in [
            ("mine", TrustLevel::MyDevice),
            ("paired", TrustLevel::Trusted),
            ("blocked", TrustLevel::Blocked),
        ] {
            store.upsert_peer(peer(id), 1);
            store.set_trust_level(id, level).unwrap();
        }
        store.upsert_peer(peer("starred"), 1);
        store.set_favorite("starred", true).unwrap();
        for i in 0..250u64 {
            store.upsert_peer(peer(&format!("seen-{i}")), 100 + i);
        }

        // The own device comes on top of the limit; the others were chosen, so they outlast
        // devices that were only seen, although nobody saw them for longer.
        assert_eq!(store.all_records().len(), MAX_REMEMBERED_DEVICES + 1);
        for id in ["mine", "paired", "blocked", "starred", "seen-249"] {
            assert!(store.get(id).is_some(), "{id} was forgotten");
        }
        assert!(store.get("seen-0").is_none());

        store.clear_known(false);
        assert_eq!(store.all_records().len(), 4);
        store.clear_known(true);
        assert!(store.get("mine").is_some());
        assert!(store.is_blocked("blocked"));
        assert_eq!(store.all_records().len(), 2);
        assert!(store.remove("blocked"));
        assert!(!store.is_blocked("blocked"));

        // The commands both apps send.
        for json in [
            r#"{"command":"remove_trust_record","device_id":"x"}"#,
            r#"{"command":"clear_known_devices","include_paired":true}"#,
        ] {
            serde_json::from_str::<crate::boundary::CoreCommand>(json).unwrap();
        }

        // Own devices are never dropped, however many there are.
        for i in 0..150u64 {
            let id = format!("own-{i}");
            store.upsert_peer(peer(&id), 1_000 + i);
            store.set_trust_level(&id, TrustLevel::MyDevice).unwrap();
        }
        assert_eq!(store.all_records().len(), 151);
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
                    modified_unix_ms: None,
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
                .any(|f| f.check_id == "app.receiving"
                    && f.severity == DiagnosticSeverity::ActionRequired));
            // Silence alone proves nothing about the router.
            assert!(report
                .findings
                .iter()
                .any(|f| f.check_id == "network.other_devices"
                    && f.severity == DiagnosticSeverity::NotConfirmed));
            assert!(!report.others_heard);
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
        let android_settings = AppSettings {
            device_name: "Pixel 9 Pro".to_string(),
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let android_core = NexSendCore::new(
            android_settings,
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );

        let windows_settings = AppSettings {
            device_name: "Surface Studio".to_string(),
            quick_save_mode: crate::settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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

        let scanned = scan_paths_for_transfer(std::slice::from_ref(&folder_root), 4096)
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

        let sender_settings = AppSettings {
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let sender_core = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let recv_settings = AppSettings {
            quick_save_mode: crate::settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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
            std::slice::from_ref(spec),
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
        assert_eq!(scheduler.jobs().len(), 2);
        assert_eq!(scheduler.jobs()[1].transfer_id, fanout_ids[2]);
        assert_eq!(scheduler.jobs()[1].status, TransferStatus::InProgress);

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
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_055,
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

        let host_settings = AppSettings {
            quick_save_mode: crate::settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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

        let peer_settings = AppSettings {
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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

        let initial_settings = AppSettings {
            device_name: "Workstation Alpha".to_string(),
            ..Default::default()
        };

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

        let dir_sender_settings = AppSettings {
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let sender = NexSendCore::new(
            dir_sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let recv_settings = AppSettings {
            quick_save_mode: crate::settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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
            4096,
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
                local_disk_path: src_file.clone(),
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

        // 3. Deterministic resume key + file_id remapping when caller generates a brand-new transfer_id
        let (_, movie_hash) = crate::folder_scanner::stream_hash_file(&src_file).await.unwrap();
        let mut expected_hashes = BTreeMap::new();
        expected_hashes.insert("old-id-1".to_string(), movie_hash.clone());
        let det_key = ResumeJournal::deterministic_key(
            &sender.local_identity().profile.device_id,
            4096,
            &expected_hashes,
        );
        let det_dst = temp_root.join("DetResumeOut");
        tokio::fs::create_dir_all(&det_dst).await.unwrap();
        let det_part = det_dst.join(format!("movie.bin.nexsend.{det_key}.part"));
        tokio::fs::write(&det_part, &full_payload[..8192]).await.unwrap();
        let mut det_journal = ResumeJournal::new(
            &det_key,
            &sender.local_identity().profile.device_id,
            4096,
        );
        det_journal.file_hashes.insert("old-id-1".to_string(), movie_hash);
        det_journal.record_verified_chunk("old-id-1", 0);
        det_journal.record_verified_chunk("old-id-1", 1);
        det_journal.save_to_dir(&det_dst).await.unwrap();

        let listener3 = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr3 = listener3.local_addr().unwrap();
        let recv_clone3 = receiver.clone();
        let dst_clone3 = det_dst.clone();
        let recv_task3 = tokio::spawn(async move {
            receive_once_over_lan(&recv_clone3, &listener3, &dst_clone3, BTreeMap::new()).await
        });

        send_files_over_lan(
            &sender,
            addr3,
            "resume-tx-brand-new-retry-id",
            &[OutgoingFileSpec {
                file_id: "new-retry-file-id".to_string(),
                relative_path: "movie.bin".to_string(),
                local_disk_path: src_file,
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
            4096,
        )
        .await
        .unwrap();

        let recv_done3 = recv_task3.await.unwrap().unwrap();
        assert_eq!(recv_done3.total_bytes, 16_384);
        assert_eq!(
            tokio::fs::read(det_dst.join("movie.bin")).await.unwrap(),
            full_payload
        );
        assert!(ResumeJournal::load_from_dir(&det_dst, &det_key).await.is_none());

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
        // Without a live runtime executing outbound tasks, dispatch queues the snippet honestly
        // rather than fabricating Completed status or fake transfer history.
        assert!(final_snap.history.is_empty());
        assert_eq!(final_snap.active_transfers.len(), 1);
        assert_eq!(final_snap.active_transfers[0].status, TransferStatus::Queued);
        assert_eq!(
            final_snap.active_transfers[0].direction,
            crate::transfer::TransferDirection::Sending
        );
        assert_eq!(
            final_snap.active_transfers[0].total_bytes,
            "https://nexsend.local/demo".len() as u64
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

        let v11_payload = "x".repeat(272);
        let v11 = QrMatrix::encode_text(&v11_payload).unwrap();
        assert_eq!(v11.version, 11);
        assert_eq!(v11.size, 61);

        let too_large = "x".repeat(719);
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
        core.dispatch(
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_001,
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
        // 1. Valid "NXLZ" magic + u32_be claiming >16 MiB decompressed output must hit the 16 MiB cap.
        let oversized_len = (16u32 * 1024 * 1024) + 1;
        let mut fake = b"NXLZ".to_vec();
        fake.extend_from_slice(&oversized_len.to_be_bytes());
        fake.extend_from_slice(&[0x00, b'A']);
        let err_oversized = crate::compression::decompress_chunk(&fake, true)
            .unwrap_err()
            .to_string();
        assert!(
            err_oversized.contains("exceeds safe bound"),
            "expected 16 MiB cap error, got: {err_oversized}"
        );

        // 2. Valid "NXLZ" + expected_len=8 where literal run expands to 9 bytes must fail on expansion bound.
        let mut lit_overflow = b"NXLZ".to_vec();
        lit_overflow.extend_from_slice(&8u32.to_be_bytes());
        lit_overflow.push(8u8); // literal run of (8 + 1) = 9 bytes
        lit_overflow.extend_from_slice(b"123456789");
        let err_lit = crate::compression::decompress_chunk(&lit_overflow, true)
            .unwrap_err()
            .to_string();
        assert!(
            err_lit.contains("exceeded declared decompressed length"),
            "expected literal overflow error, got: {err_lit}"
        );

        // 3. Valid "NXLZ" + expected_len=8 where back-reference expands past expected_len (4 + 12 = 16 > 8).
        let mut backref_bomb = b"NXLZ".to_vec();
        backref_bomb.extend_from_slice(&8u32.to_be_bytes());
        backref_bomb.extend_from_slice(&[0x03, b'A', b'A', b'A', b'A']); // 4 literals
        backref_bomb.extend_from_slice(&[0x80 | 8, 0x00, 0x01]); // match_len = 12, dist = 1
        let err_backref = crate::compression::decompress_chunk(&backref_bomb, true)
            .unwrap_err()
            .to_string();
        assert!(
            err_backref.contains("exceeded declared decompressed length"),
            "expected backref bomb error, got: {err_backref}"
        );

        // 4. Truncated stream claiming 1 MiB with only 4 decoded bytes must fail length verification cleanly.
        let mut truncated = b"NXLZ".to_vec();
        truncated.extend_from_slice(&(1024u32 * 1024).to_be_bytes());
        truncated.extend_from_slice(&[0x03, b'X', b'Y', b'Z', b'W']);
        let err_trunc = crate::compression::decompress_chunk(&truncated, true)
            .unwrap_err()
            .to_string();
        assert!(
            err_trunc.contains("length mismatch"),
            "expected length mismatch error, got: {err_trunc}"
        );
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
        let settings = AppSettings {
            locale_code: "ar-SA".to_string(),
            ..Default::default()
        };
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "192.168.1.50",
            None,
        );

        // English is the only language: a stored Arabic preference resolves to English, left to right
        let bundle = core.localized_bundle(None);
        assert_eq!(bundle.locale_code, "en");
        assert!(!bundle.is_rtl);
        assert!(bundle.strings.contains_key("nav.nearby"));
        let override_bundle = core.localized_bundle(Some("es-MX"));
        assert_eq!(override_bundle.locale_code, "en");
        assert!(!override_bundle.is_rtl);
        assert_eq!(crate::settings::supported_locales().len(), 1);

        // Register 4 peers so TransferQueueScheduler (max_concurrent_fast_transports = 3) queues the 4th
        let mut peer_ids = Vec::new();
        for idx in 1..=4 {
            let dev = LocalDeviceIdentity::generate(
                format!("Peer {idx}"),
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
            modified_unix_ms: None,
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

        let sender_settings = AppSettings {
            require_sas_verification_on_first_connect: true,
            ..Default::default()
        };
        let sender = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let recv_settings = AppSettings {
            quick_save_mode: QuickSaveMode::On,
            require_sas_verification_on_first_connect: true,
            ..Default::default()
        };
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

        let settings = AppSettings {
            large_file_link_expiry: "one-time".to_string(),
            ..Default::default()
        };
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
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_055,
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
        assert!(paused_json.get("url").is_none());
        assert!(paused_json.get("short_access_code").is_none());
        assert!(paused_json.get("share_url_with_slug").is_none());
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
            modified_unix_ms: None,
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

        let rx_settings = AppSettings {
            device_name: "Pixel 9 Office".to_string(),
            transfer_port: 54321,
            ..Default::default()
        };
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
        let payload: Vec<u8> = (0..1_500_000usize)
            .map(|i| (i.wrapping_mul(31) & 0xFF) as u8)
            .collect();
        tokio::fs::write(&src_path, &payload).await.unwrap();

        let sender_settings = AppSettings {
            device_name: "Sender".to_string(),
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
        let sender_core = NexSendCore::new(
            sender_settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let receiver_settings = AppSettings {
            device_name: "Receiver".to_string(),
            quick_save_mode: crate::settings::QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            ..Default::default()
        };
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

        let mut bytes = Vec::new();
        let zip_size = crate::zip_stream::stream_store_zip64(&mut bytes, &sources, None)
            .await
            .unwrap();
        assert!(zip_size > 0);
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

        let _ = tokio::fs::remove_dir_all(&temp_dir).await;
    }

    #[test]
    fn web_share_brackets_ipv6_urls_cleanly() {
        use crate::web_share::BrowserShareController;

        let ctrl_v6 = BrowserShareController::new("fe80::1", 53320, true);
        let snap_v6 = ctrl_v6.snapshot_at(1_000);
        assert_eq!(snap_v6.url, "http://[fe80::1]:53320");
        assert_eq!(snap_v6.qr_payload, "http://[fe80::1]:53320");

        let ctrl_v4 = BrowserShareController::new("192.168.1.42", 53320, true);
        let snap_v4 = ctrl_v4.snapshot_at(1_000);
        assert_eq!(snap_v4.url, "http://192.168.1.42:53320");
        assert_eq!(snap_v4.qr_payload, "http://192.168.1.42:53320");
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
    fn appearance_mode_skin_and_accent_change_persist_and_fold_older_modes() {
        use crate::settings::ThemePreference;

        let dir = std::env::temp_dir().join(format!(
            "nexsend_appearance_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        let new_core = || {
            NexSendCore::new(
                AppSettings::default(),
                DeviceFormFactor::Desktop,
                DevicePlatform::Linux,
                "127.0.0.1",
                None,
            )
        };

        let core = new_core();
        let defaults = core.state_snapshot(1_000).settings;
        assert_eq!(defaults.theme, ThemePreference::System);
        assert_eq!(defaults.ui_skin, "paper");
        assert_eq!(defaults.ui_accent, "claret");

        // Each choice changes on its own and leaves the others alone.
        let cmd: CoreCommand =
            serde_json::from_str(r#"{"command":"set_appearance","skin":"Mist"}"#).unwrap();
        core.dispatch(cmd, 1_010).unwrap();
        let cmd: CoreCommand =
            serde_json::from_str(r#"{"command":"set_appearance","accent":"azure"}"#).unwrap();
        core.dispatch(cmd, 1_020).unwrap();
        core.dispatch(
            CoreCommand::SetThemePreference {
                theme: ThemePreference::Dark,
            },
            1_030,
        )
        .unwrap();
        let chosen = core.state_snapshot(1_040).settings;
        assert_eq!(chosen.theme, ThemePreference::Dark);
        assert_eq!(chosen.ui_skin, "mist");
        assert_eq!(chosen.ui_accent, "azure");

        // Every offered name is accepted; an unknown one falls back to the default.
        for skin in crate::settings::UI_SKINS {
            core.dispatch(
                CoreCommand::SetAppearance {
                    skin: Some(skin.to_string()),
                    accent: None,
                },
                1_050,
            )
            .unwrap();
            assert_eq!(core.state_snapshot(1_051).settings.ui_skin, *skin);
        }
        for accent in crate::settings::UI_ACCENTS {
            core.dispatch(
                CoreCommand::SetAppearance {
                    skin: None,
                    accent: Some(accent.to_string()),
                },
                1_060,
            )
            .unwrap();
            assert_eq!(core.state_snapshot(1_061).settings.ui_accent, *accent);
        }
        core.dispatch(
            CoreCommand::SetAppearance {
                skin: Some("neon".to_string()),
                accent: Some("#ff00ff".to_string()),
            },
            1_070,
        )
        .unwrap();
        let fallback = core.state_snapshot(1_071).settings;
        assert_eq!(fallback.ui_skin, "paper");
        assert_eq!(fallback.ui_accent, "claret");

        // The choices survive a restart.
        core.dispatch(
            CoreCommand::SetAppearance {
                skin: Some("sage".to_string()),
                accent: Some("iris".to_string()),
            },
            1_080,
        )
        .unwrap();
        core.save_to_dir(&dir).unwrap();
        let reloaded = NexSendCore::load_or_init(
            &dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        )
        .unwrap();
        let restored = reloaded.state_snapshot(1_100).settings;
        assert_eq!(restored.theme, ThemePreference::Dark);
        assert_eq!(restored.ui_skin, "sage");
        assert_eq!(restored.ui_accent, "iris");

        // The older pure-black mode is the dark Snow palette; system colors are an accent.
        let core = new_core();
        core.dispatch(
            CoreCommand::SetThemePreference {
                theme: ThemePreference::Amoled,
            },
            2_000,
        )
        .unwrap();
        let black = core.state_snapshot(2_001).settings;
        assert_eq!(black.theme, ThemePreference::Dark);
        assert_eq!(black.ui_skin, "snow");
        core.dispatch(
            CoreCommand::SetThemePreference {
                theme: ThemePreference::Dynamic,
            },
            2_010,
        )
        .unwrap();
        let system = core.state_snapshot(2_011).settings;
        assert_eq!(system.theme, ThemePreference::System);
        assert_eq!(system.ui_accent, "dynamic");

        // A settings file from before these fields existed loads with the defaults.
        let mut legacy = serde_json::to_value(AppSettings::default()).unwrap();
        let fields = legacy.as_object_mut().unwrap();
        fields.remove("ui_skin");
        fields.remove("ui_accent");
        fields.insert("theme".to_string(), serde_json::json!("Amoled"));
        let mut parsed: AppSettings = serde_json::from_value(legacy).unwrap();
        parsed.normalize_consistency();
        assert_eq!(parsed.theme, ThemePreference::Dark);
        assert_eq!(parsed.ui_skin, "snow");
        assert_eq!(parsed.ui_accent, "claret");

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn english_is_the_only_language_and_set_locale_is_not_a_command() {
        // Settings written by a build that offered Arabic load as English.
        let core = NexSendCore::new(
            AppSettings {
                locale_code: "ar-EG".to_string(),
                ..Default::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let snap = core.state_snapshot(1_000);
        assert_eq!(snap.settings.locale_code, "en");
        assert_eq!(snap.localized_bundle.locale_code, "en");
        assert!(!snap.localized_bundle.is_rtl);
        assert_eq!(
            snap.localized_bundle.strings.get("nav.settings").map(String::as_str),
            Some("Settings")
        );

        let locales = crate::i18n::supported_locales();
        assert_eq!(locales.len(), 1);
        assert_eq!(locales[0].code, "en");
        assert!(!locales[0].is_rtl);
        for tag in ["ar", "es-MX", "bn_BD", "zh-CN", "", "xx"] {
            assert_eq!(crate::i18n::normalize_locale(tag), "en");
            let bundle = crate::i18n::get_localized_bundle(tag);
            assert_eq!(bundle.locale_code, "en");
            assert!(!bundle.is_rtl);
            assert_eq!(bundle.strings.get("action.send").map(String::as_str), Some("Send"));
        }

        // The language command is gone from the boundary.
        let parsed: Result<CoreCommand, _> =
            serde_json::from_str(r#"{"command":"set_locale","locale_code":"ar"}"#);
        assert!(parsed.is_err());
    }

    #[test]
    fn section_d_settings_error_i18n_and_vault_roundtrip() {
        // SET-01 / SET-02 / SET-04: honest encryption flags, QuickSaveMode::Off never auto-accepts, PIN consistency
        let mut settings = AppSettings::default();
        assert_eq!(settings.quick_save_mode, crate::settings::QuickSaveMode::Off);
        assert!(!settings.auto_accept_trusted_devices);
        assert!(!settings.auto_accept_my_devices);

        settings.encryption_enabled = false;
        settings.encrypt_files_before_send = false;
        settings.auto_accept_trusted_devices = true;
        settings.normalize_consistency();
        assert!(settings.encryption_enabled);
        assert!(settings.encrypt_files_before_send);
        assert!(!settings.auto_accept_trusted_devices);

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.50",
            None,
        );
        let err_short_pin = core.dispatch(
            CoreCommand::SetLargeFileLinkOptions {
                expiry: "24h".to_string(),
                password_enabled: true,
                password: "12".to_string(),
            },
            1_000,
        );
        assert!(matches!(err_short_pin, Err(CoreError::InvalidConfiguration { .. })));

        let snap = core.state_snapshot(1_000);
        assert!(snap.local_pairing_uri.starts_with("nexsend://pair?ip=192.168.1.50&"));
        assert!(snap.local_pairing_uri.contains("&pk="));

        // I18N-02: English-only user-facing error messages without filesystem jargon for network/auth failures
        let auth_fallback = CoreError::AuthenticationFailed.user_message_localized("es");
        let auth_en = CoreError::AuthenticationFailed.user_message_localized("en");
        assert_eq!(auth_fallback, auth_en);
        assert!(!auth_en.contains("folder permissions"));
        assert!(!CoreError::ConnectionTimedOut.user_message().contains("folder permissions"));

        // PAR-04: portable NXVLT2 vault encrypt + decrypt roundtrip
        let tmp = std::env::temp_dir().join(format!(
            "nexsend_core_vault_{}_{}",
            std::process::id(),
            snap.local_profile.device_id
        ));
        std::fs::create_dir_all(&tmp).unwrap();
        let src = tmp.join("secret.txt");
        let enc = tmp.join("secret.nexvault");
        let dec = tmp.join("restored.txt");
        let payload = b"Cross-platform Safe Vault payload verification";
        std::fs::write(&src, payload).unwrap();
        let key = crate::vault::derive_vault_key_pbkdf2("4829", b"0123456789abcdef", 10_000);
        crate::vault::stream_encrypt_file_v2(&key, &src, &enc).unwrap();
        crate::vault::stream_decrypt_file(&key, &enc, &dec).unwrap();
        assert_eq!(std::fs::read(&dec).unwrap(), payload);
        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn section_c_web_share_fixes_and_download_preflight() {
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::web_share::{BrowserShareController, BrowserSharedItem};
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        // WEB-07: Default expiry is normalized to "24h" across settings & controller,
        // and snapshot() evaluates expiry against wall-clock time.
        let default_settings = AppSettings::default();
        assert_eq!(default_settings.large_file_link_expiry, "24h");
        let mut legacy_settings = AppSettings {
            large_file_link_expiry: "24 hours".to_string(),
            ..AppSettings::default()
        };
        legacy_settings.normalize_consistency();
        assert_eq!(legacy_settings.large_file_link_expiry, "24h");

        let mut ctrl = BrowserShareController::default();
        ctrl.set_link_expiry("1 hour", 1_000);
        let snap_past = ctrl.snapshot();
        assert!(snap_past.link_expired);

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_sec_c_{}", rand::random::<u32>()));
        let shared_dir = temp_root.join("shared");
        let upload_dir = temp_root.join("uploads");
        tokio::fs::create_dir_all(&shared_dir).await.unwrap();
        tokio::fs::create_dir_all(&upload_dir).await.unwrap();

        let shared_file_path = shared_dir.join("note.txt");
        tokio::fs::write(&shared_file_path, b"NexSend preflight payload")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings {
                large_file_link_expiry: "one-time".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: false,
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_001,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("1357".to_string()),
            },
            1_020,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-preflight".to_string(),
                    display_name: "note.txt".to_string(),
                    local_path: shared_file_path.display().to_string(),
                    size_bytes: 25,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_030,
        )
        .unwrap();

        let server = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            upload_dir.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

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

        // WEB-01/05/06/I18N-01: Served HTML contains truthful copy, text PIN input, preflight, and access code handling
        let html_resp = send_http(
            &server,
            &core,
            addr,
            b"GET / HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(html_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(!html_resp.contains("Encrypted local connection"));
        assert!(!html_resp.contains("Any file size"));
        assert!(html_resp.contains("/api/v1/download-check"));
        assert!(html_resp.contains("/api/v1/prepare-upload"));
        assert!(html_resp.contains("inputmode=\"text\""));
        assert!(html_resp.contains("Waiting for approval on the other device"));

        // WEB-02/I18N-01: /api/v1/info includes locale_code and max_upload_bytes
        let info_resp = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\n\r\n",
        )
        .await;
        let info_body = info_resp.split("\r\n\r\n").nth(1).unwrap_or("");
        let info_json: serde_json::Value = serde_json::from_str(info_body).unwrap();
        assert_eq!(info_json["locale_code"], "en");
        assert!(info_json["max_upload_bytes"].as_u64().unwrap() > 0);

        // WEB-02: Unauthenticated preflight fails cleanly with 401 without consuming one-time download
        let preflight_unauth = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download-check/item-preflight HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(preflight_unauth.starts_with("HTTP/1.1 401 Unauthorized"));

        // WEB-02: Authenticated preflight (item and zip) succeeds twice without consuming one-time quota
        let preflight_item = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download-check/item-preflight HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\n\r\n",
        )
        .await;
        assert!(preflight_item.starts_with("HTTP/1.1 200 OK"));
        let preflight_zip = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download-check-all HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\n\r\n",
        )
        .await;
        assert!(preflight_zip.starts_with("HTTP/1.1 200 OK"));

        // WEB-08: Rapid back-to-back uploads & texts produce unique non-colliding transfer_ids
        let up1 = send_http(
            &server,
            &core,
            addr,
            b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\nX-NexSend-Filename: a.txt\r\nContent-Length: 3\r\n\r\nabc",
        )
        .await;
        assert!(up1.starts_with("HTTP/1.1 200 OK"));
        let up2 = send_http(
            &server,
            &core,
            addr,
            b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\nX-NexSend-Filename: b.txt\r\nContent-Length: 3\r\n\r\ndef",
        )
        .await;
        assert!(up2.starts_with("HTTP/1.1 200 OK"));
        let txt1 = send_http(
            &server,
            &core,
            addr,
            b"POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\nContent-Length: 5\r\n\r\nhello",
        )
        .await;
        assert!(txt1.starts_with("HTTP/1.1 200 OK"));
        let txt2 = send_http(
            &server,
            &core,
            addr,
            b"POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\nContent-Length: 5\r\n\r\nworld",
        )
        .await;
        assert!(txt2.starts_with("HTTP/1.1 200 OK"));

        let snap = core.state_snapshot(10_000);
        let ids: std::collections::HashSet<&str> = snap
            .history
            .iter()
            .map(|h| h.transfer_id.as_str())
            .collect();
        assert_eq!(ids.len(), snap.history.len());
        assert!(snap.history.len() >= 4);

        // Actual one-time download still succeeds after repeated preflights, and subsequent preflight/download sees 410 Gone
        let actual_dl = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download/item-preflight HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\n\r\n",
        )
        .await;
        assert!(actual_dl.starts_with("HTTP/1.1 200 OK"));
        assert!(actual_dl.ends_with("NexSend preflight payload"));

        let post_consume_preflight = send_http(
            &server,
            &core,
            addr,
            b"GET /api/v1/download-check/item-preflight HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Pin: 1357\r\n\r\n",
        )
        .await;
        assert!(post_consume_preflight.starts_with("HTTP/1.1 410 Gone"));

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_beacon_short_code_room_leave_and_manual_peer_trust() {
        let now = 2_000_000u64;
        let peer_a = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "192.168.1.40",
            None,
        );
        let peer_b = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.41",
            None,
        );

        // 1. Signed beacon with short access code & room code verifies and rejects tampering
        let code_a = peer_a.local_short_access_code();
        let id_a = peer_a.local_identity();
        let mut beacon = net_discovery::DiscoveryBeacon::new_signed_with_room_and_code(
            net_discovery::BeaconKind::Presence,
            &id_a,
            53319,
            now,
            Some("ROOM7".to_string()),
            Some(code_a.clone()),
        );
        assert!(beacon.verify());

        beacon.short_access_code = Some("999999".to_string());
        assert!(!beacon.verify());

        // 2. Receiving Peer A's code lets Peer B resolve it via ConnectByManualCode
        peer_b.register_manual_ticket(crate::discovery::ManualConnectTicket {
            profile: id_a.profile.clone(),
            endpoints: vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.40:53319".to_string(),
                rtt_ms: Some(2),
            }],
            short_code: code_a.clone(),
            expires_at_unix_ms: now + 600_000,
        });
        peer_b
            .dispatch(CoreCommand::ConnectByManualCode { code: code_a }, now + 5)
            .unwrap();
        assert!(peer_b
            .state_snapshot(now + 6)
            .nearby_devices
            .iter()
            .any(|d| d.profile.device_id == id_a.profile.device_id));

        // 3. Room member leave sync removes Peer A when Peer A stops advertising the room
        peer_b
            .dispatch(
                CoreCommand::CreateOrJoinRoom {
                    room_code: "ROOM7".to_string(),
                },
                now + 10,
            )
            .unwrap();
        peer_b.sync_peer_room_state(Some("ROOM7"), id_a.profile.clone());
        assert_eq!(
            peer_b.state_snapshot(now + 11).active_room.unwrap().members.len(),
            2
        );
        peer_b.sync_peer_room_state(None, id_a.profile.clone());
        assert_eq!(
            peer_b.state_snapshot(now + 12).active_room.unwrap().members.len(),
            1
        );

        // 4. AddManualPeer with is_favorite=true must not mark synthetic identity as TrustLevel::Trusted
        peer_b
            .dispatch(
                CoreCommand::AddManualPeer {
                    ip_address: "192.168.1.77".to_string(),
                    port: 53319,
                    alias: Some("Manual Box".to_string()),
                    is_favorite: true,
                },
                now + 20,
            )
            .unwrap();
        let manual = peer_b
            .state_snapshot(now + 21)
            .nearby_devices
            .into_iter()
            .find(|d| d.profile.display_name == "Manual Box")
            .unwrap();
        assert!(manual.is_favorite);
        assert_eq!(manual.trust_level, TrustLevel::Unknown);
    }

    #[tokio::test]
    async fn test_sent_history_records_real_source_paths_and_empty_for_text() {
        use crate::settings::QuickSaveMode;
        use std::collections::BTreeMap;

        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;
        let sender_dir = std::env::temp_dir().join(format!(
            "nexsend_hist_src_{}_{}",
            std::process::id(),
            now
        ));
        let recv_dir = std::env::temp_dir().join(format!(
            "nexsend_hist_dst_{}_{}",
            std::process::id(),
            now
        ));
        let _ = std::fs::remove_dir_all(&sender_dir);
        let _ = std::fs::remove_dir_all(&recv_dir);
        std::fs::create_dir_all(&sender_dir).unwrap();
        std::fs::create_dir_all(&recv_dir).unwrap();

        let src_file = sender_dir.join("invoice.pdf");
        std::fs::write(&src_file, b"%PDF-1.4\ntest invoice payload\n").unwrap();

        let s_cfg = AppSettings {
            device_name: "Sender Hist".to_string(),
            ..Default::default()
        };
        let mut r_cfg = AppSettings {
            device_name: "Receiver Hist".to_string(),
            quick_save_mode: QuickSaveMode::On,
            ..Default::default()
        };
        r_cfg.save_rules.default_download_dir = recv_dir.to_string_lossy().to_string();

        let sender = NexSendCore::new(
            s_cfg,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            r_cfg,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let recv_core = receiver.clone();
        let recv_dir_c = recv_dir.clone();
        let srv = tokio::spawn(async move {
            for _ in 0..2 {
                let (stream, _) = listener.accept().await.unwrap();
                let rc = recv_core.clone();
                let rd = recv_dir_c.clone();
                tokio::spawn(async move {
                    let _ = crate::net_transport::receive_stream_over_lan(
                        &rc,
                        stream,
                        &rd,
                        BTreeMap::new(),
                    )
                    .await;
                });
            }
        });

        let mut s_rx = sender.subscribe_events();
        let send_sas = sender.clone();
        let sender_sas_task = tokio::spawn(async move {
            while let Ok(ev) = s_rx.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    let _ = send_sas.dispatch(
                        CoreCommand::RespondToSasVerification {
                            device_id: peer_profile.device_id,
                            confirmed: true,
                            trust_device: true,
                        },
                        now + 100,
                    );
                }
            }
        });

        let mut r_rx = receiver.subscribe_events();
        let recv_approver = receiver.clone();
        let approver_task = tokio::spawn(async move {
            while let Ok(ev) = r_rx.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        let _ = recv_approver.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            now + 100,
                        );
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, .. } => {
                        let _ = recv_approver.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                            },
                            now + 100,
                        );
                    }
                    _ => {}
                }
            }
        });

        let scanned = crate::folder_scanner::scan_paths_for_transfer(
            std::slice::from_ref(&src_file),
            256 * 1024,
        )
        .await
        .unwrap();
        let specs: Vec<crate::net_transport::OutgoingFileSpec> =
            scanned.into_iter().map(|(s, _)| s).collect();

        crate::net_transport::send_files_over_lan(&sender, addr, "tx-hist-file", &specs, 0)
            .await
            .unwrap();
        crate::net_transport::send_text_over_lan(&sender, addr, "tx-hist-text", "Hello history")
            .await
            .unwrap();

        let hist = sender.state_snapshot(now + 1000).history;
        let file_entry = hist
            .iter()
            .find(|h| h.transfer_id == "tx-hist-file")
            .expect("file history recorded");
        assert_eq!(
            file_entry.saved_paths,
            vec![src_file.to_string_lossy().to_string()]
        );

        let text_entry = hist
            .iter()
            .find(|h| h.transfer_id == "tx-hist-text")
            .expect("text history recorded");
        assert!(text_entry.saved_paths.is_empty());

        sender_sas_task.abort();
        approver_task.abort();
        srv.abort();
        let _ = std::fs::remove_dir_all(&sender_dir);
        let _ = std::fs::remove_dir_all(&recv_dir);
    }

    #[tokio::test]
    async fn test_browser_share_http_range_partial_and_unsatisfiable() {
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::web_share::BrowserSharedItem;
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let base_dir = std::env::temp_dir().join(format!(
            "nexsend_web_range_test_{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let upload_dir = base_dir.join("uploads");
        std::fs::create_dir_all(&upload_dir).unwrap();
        let file_path = upload_dir.join("range_sample.bin");
        let payload = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        std::fs::write(&file_path, payload).unwrap();

        let core = NexSendCore::new(
            AppSettings {
                browser_share_pin: None,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        core.dispatch(CoreCommand::SetBrowserSharePin { pin: None }, 1_000)
            .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_005,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-range".to_string(),
                    display_name: "range_sample.bin".to_string(),
                    local_path: file_path.display().to_string(),
                    size_bytes: payload.len() as u64,
                    mime_type: "application/octet-stream".to_string(),
                    is_folder: false,
                },
            },
            1010,
        )
        .unwrap();
        let item_id = core.state_snapshot(1010).browser_share.shared_items[0]
            .item_id
            .clone();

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
            req: String,
        ) -> String {
            let c = core.clone();
            let cli = tokio::spawn(async move {
                let mut stream = TcpStream::connect(addr).await.unwrap();
                stream.write_all(req.as_bytes()).await.unwrap();
                let mut buf = Vec::new();
                stream.read_to_end(&mut buf).await.unwrap();
                String::from_utf8_lossy(&buf).to_string()
            });
            server.accept_and_serve_once(&c).await.unwrap();
            cli.await.unwrap()
        }

        // Valid partial byte range 4-9 ("456789")
        let partial_resp = send_raw(
            &server,
            &core,
            addr,
            format!(
                "GET /api/v1/download/{item_id} HTTP/1.1\r\nHost: localhost\r\nRange: bytes=4-9\r\n\r\n"
            ),
        )
        .await;
        assert!(
            partial_resp.starts_with("HTTP/1.1 206 Partial Content\r\n"),
            "got: {partial_resp}"
        );
        assert!(partial_resp.contains("Accept-Ranges: bytes\r\n"));
        assert!(partial_resp.contains("Content-Range: bytes 4-9/36\r\n"));
        assert!(partial_resp.ends_with("\r\n\r\n456789"));

        // Out-of-bounds range must return 416 Range Not Satisfiable
        let oob_resp = send_raw(
            &server,
            &core,
            addr,
            format!(
                "GET /api/v1/download/{item_id} HTTP/1.1\r\nHost: localhost\r\nRange: bytes=99999-\r\n\r\n"
            ),
        )
        .await;
        assert!(
            oob_resp.starts_with("HTTP/1.1 416 Range Not Satisfiable\r\n"),
            "got: {oob_resp}"
        );
        assert!(oob_resp.contains("Content-Range: bytes */36\r\n"));

        let _ = std::fs::remove_dir_all(&base_dir);
    }

    #[tokio::test]
    async fn test_runtime_failed_port_rebind_reverts_settings_and_emits_banner() {
        use crate::net_discovery::NEXSEND_MULTICAST_IPV4;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use std::time::Duration;

        let dl_dir = std::env::temp_dir().join(format!(
            "nexsend_rebind_revert_{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&dl_dir).unwrap();

        let occupied = tokio::net::TcpListener::bind("127.0.0.1:0")
            .await
            .unwrap();
        let occupied_port = occupied.local_addr().unwrap().port();

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let mut ev_rx = core.subscribe_events();

        let rt = NexSendRuntime::start(
            core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dl_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        let active_tx_port = rt.transfer_addr.port();
        let active_web_port = rt.browser_share_addr.port();
        let active_disc_port = rt.discovery_addr.port();

        // Point both transfer & browser share ports to the occupied port to force bind failure.
        core.dispatch(
            CoreCommand::UpdateNetworkConfig {
                multicast_address: NEXSEND_MULTICAST_IPV4.to_string(),
                discovery_port: active_disc_port,
                transfer_port: occupied_port,
                browser_share_port: occupied_port,
                ignore_vpn: true,
                encryption_enabled: true,
            },
            2000,
        )
        .unwrap();

        let mut error_banners = 0usize;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(4);
        while tokio::time::Instant::now() < deadline && error_banners < 2 {
            if let Ok(Ok(CoreEvent::ErrorBanner { .. })) =
                tokio::time::timeout(Duration::from_millis(250), ev_rx.recv()).await
            {
                error_banners += 1;
            }
        }

        assert!(error_banners >= 2, "expected rollback ErrorBanner for both ports");
        let snap = core.state_snapshot(3000);
        assert_eq!(snap.settings.transfer_port, active_tx_port);
        assert_eq!(snap.settings.browser_share_port, active_web_port);
        assert!(
            snap.browser_share
                .url
                .contains(&format!(":{active_web_port}")),
            "browser_share URL should revert to active port {active_web_port}, got {}",
            snap.browser_share.url
        );

        rt.shutdown().await;
        drop(occupied);
        let _ = std::fs::remove_dir_all(&dl_dir);
    }

    #[tokio::test]
    async fn test_live_send_text_snippet_and_drop_room_item_delivery_over_runtime() {
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use std::time::Duration;

        let root_dir = std::env::temp_dir().join(format!(
            "nexsend_live_text_room_{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let dl_a = root_dir.join("a");
        let dl_b = root_dir.join("b");
        std::fs::create_dir_all(&dl_a).unwrap();
        std::fs::create_dir_all(&dl_b).unwrap();

        let core_a = NexSendCore::new(
            AppSettings {
                device_name: "SenderNode".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let core_b = NexSendCore::new(
            AppSettings {
                device_name: "ReceiverNode".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let rt_a = NexSendRuntime::start(
            core_a.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dl_a.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();
        let rt_b = NexSendRuntime::start(
            core_b.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dl_b.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        let id_b = core_b.local_identity();
        core_a.notify_peer_discovered(
            id_b.profile.clone(),
            DiscoveryMethod::Mdns,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: rt_b.transfer_addr.to_string(),
                rtt_ms: Some(1),
            }],
            5000,
        );

        // Auto-confirm SAS and auto-accept incoming transfers in B (and confirm SAS in A)
        let mut rx_a = core_a.subscribe_events();
        let core_a_sas = core_a.clone();
        let sas_a = tokio::spawn(async move {
            while let Ok(ev) = rx_a.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    let _ = core_a_sas.dispatch(
                        CoreCommand::RespondToSasVerification {
                            device_id: peer_profile.device_id,
                            confirmed: true,
                            trust_device: true,
                        },
                        5050,
                    );
                }
            }
        });
        let mut rx_b = core_b.subscribe_events();
        let core_b_evt = core_b.clone();
        let sas_b = tokio::spawn(async move {
            while let Ok(ev) = rx_b.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        let _ = core_b_evt.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            5060,
                        );
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, .. } => {
                        let _ = core_b_evt.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                            },
                            5100,
                        );
                    }
                    _ => {}
                }
            }
        });

        // 1. Live SendTextSnippet delivery via CoreCommand
        core_a
            .dispatch(
                CoreCommand::SendTextSnippet {
                    target_device_ids: vec![id_b.profile.device_id.clone()],
                    text_content: "Live runtime snippet text".to_string(),
                },
                5200,
            )
            .unwrap();

        // 2. Both join room ROOM9, notify B in A's room, and broadcast DropRoomItem
        core_a
            .dispatch(
                CoreCommand::CreateOrJoinRoom {
                    room_code: "ROOM9".to_string(),
                },
                5210,
            )
            .unwrap();
        core_b
            .dispatch(
                CoreCommand::CreateOrJoinRoom {
                    room_code: "ROOM9".to_string(),
                },
                5211,
            )
            .unwrap();
        core_a.sync_peer_room_state(Some("ROOM9"), id_b.profile.clone());

        core_a
            .dispatch(
                CoreCommand::DropRoomItem {
                    title: "Architecture_Notes.pdf".to_string(),
                    size_bytes: 4096,
                },
                5220,
            )
            .unwrap();

        // Wait up to 5s for both transfers to land in history on sender & receiver
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        while tokio::time::Instant::now() < deadline {
            let a_hist = core_a.state_snapshot(6000).history.len();
            let b_hist = core_b.state_snapshot(6000).history.len();
            if a_hist >= 2 && b_hist >= 2 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }

        let snap_a = core_a.state_snapshot(6000);
        let snap_b = core_b.state_snapshot(6000);
        assert!(
            snap_a.history.len() >= 2,
            "expected >= 2 sender history entries, got {}; sender_transfers={:?}; receiver_transfers={:?}; receiver_history={:?}",
            snap_a.history.len(),
            snap_a.active_transfers,
            snap_b.active_transfers,
            snap_b.history
        );
        assert!(
            snap_b.history.len() >= 2,
            "expected >= 2 receiver history entries, got {}",
            snap_b.history.len()
        );
        assert!(
            snap_b
                .history
                .iter()
                .all(|h| h.primary_kind == TransferContentKind::TextOrLink)
        );

        sas_a.abort();
        sas_b.abort();
        rt_a.shutdown().await;
        rt_b.shutdown().await;
        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[tokio::test]
    async fn test_pipelined_multi_chunk_transfer_and_speed_boost_512k() {
        use crate::net_transport::{send_files_over_lan, OutgoingFileSpec};
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use std::time::Duration;

        let root_dir = std::env::temp_dir().join(format!(
            "nexsend_pipeline_512k_{}",
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let src_dir = root_dir.join("src");
        let dst_dir = root_dir.join("dst");
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();

        // > 20 chunks at 512 KiB (10.5 MiB) to exercise multi-window pipelining (> 16 chunks)
        let payload_len = 21 * 512 * 1024 + 123;
        let mut raw = vec![0u8; payload_len];
        for (idx, b) in raw.iter_mut().enumerate() {
            *b = ((idx * 31) ^ (idx >> 8)) as u8;
        }
        let expected_hash = compute_blake3_hex(&raw);
        let src_file = src_dir.join("pipelined_archive.bin");
        std::fs::write(&src_file, &raw).unwrap();

        let core_a = NexSendCore::new(
            AppSettings {
                device_name: "PipelineSender".to_string(),
                speed_boost_enabled: true,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let core_b = NexSendCore::new(
            AppSettings {
                device_name: "PipelineReceiver".to_string(),
                speed_boost_enabled: true,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let rt_a = NexSendRuntime::start(
            core_a.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: src_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();
        let rt_b = NexSendRuntime::start(
            core_b.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dst_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        let mut rx_a = core_a.subscribe_events();
        let core_a_c = core_a.clone();
        let task_a = tokio::spawn(async move {
            while let Ok(ev) = rx_a.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    let _ = core_a_c.dispatch(
                        CoreCommand::RespondToSasVerification {
                            device_id: peer_profile.device_id,
                            confirmed: true,
                            trust_device: true,
                        },
                        1000,
                    );
                }
            }
        });
        let mut rx_b = core_b.subscribe_events();
        let core_b_c = core_b.clone();
        let task_b = tokio::spawn(async move {
            while let Ok(ev) = rx_b.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        let _ = core_b_c.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            1000,
                        );
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, .. } => {
                        let _ = core_b_c.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                            },
                            1010,
                        );
                    }
                    _ => {}
                }
            }
        });

        let spec = OutgoingFileSpec {
            file_id: "pipe-file-1".to_string(),
            relative_path: "pipelined_archive.bin".to_string(),
            local_disk_path: src_file.clone(),
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        };
        let done = send_files_over_lan(
            &core_a,
            rt_b.transfer_addr,
            "tx-pipeline-512k",
            std::slice::from_ref(&spec),
            0,
        )
        .await
        .unwrap();

        assert_eq!(done.total_bytes, payload_len as u64);
        assert_eq!(done.saved_files.len(), 1);
        let recv_bytes = std::fs::read(&done.saved_files[0]).unwrap();
        assert_eq!(compute_blake3_hex(&recv_bytes), expected_hash);

        task_a.abort();
        task_b.abort();
        rt_a.shutdown().await;
        rt_b.shutdown().await;
        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[tokio::test]
    async fn test_conflict_resolution_overwrite_and_skip_identical() {
        use crate::net_transport::{send_files_over_lan, OutgoingFileSpec};
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::ConflictResolutionPolicy;
        use std::time::{Duration, SystemTime, UNIX_EPOCH};

        let root_dir = std::env::temp_dir().join(format!(
            "nexsend_e2e_conflict_{}_{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let src_dir = root_dir.join("src");
        let dst_dir = root_dir.join("dst");
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();

        let original_bytes = vec![0x5Au8; 64 * 1024 + 7];
        let replacement_bytes = vec![0xA5u8; 48 * 1024 + 19];
        let src_same = src_dir.join("report.bin");
        let src_new = src_dir.join("report_new.bin");
        let dst_existing = dst_dir.join("report.bin");
        std::fs::write(&src_same, &original_bytes).unwrap();
        std::fs::write(&src_new, &replacement_bytes).unwrap();
        std::fs::write(&dst_existing, &original_bytes).unwrap();

        let core_a = NexSendCore::new(
            AppSettings {
                device_name: "ConflictSender".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let core_b = NexSendCore::new(
            AppSettings {
                device_name: "ConflictReceiver".to_string(),
                conflict_resolution_policy: ConflictResolutionPolicy::SkipIdentical,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );

        let rt_a = NexSendRuntime::start(
            core_a.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: src_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();
        let rt_b = NexSendRuntime::start(
            core_b.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dst_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        let mut rx_a = core_a.subscribe_events();
        let core_a_c = core_a.clone();
        let task_a = tokio::spawn(async move {
            while let Ok(ev) = rx_a.recv().await {
                if let CoreEvent::SasPairingVerificationRequired { peer_profile, .. } = ev {
                    let _ = core_a_c.dispatch(
                        CoreCommand::RespondToSasVerification {
                            device_id: peer_profile.device_id,
                            confirmed: true,
                            trust_device: true,
                        },
                        1000,
                    );
                }
            }
        });
        let mut rx_b = core_b.subscribe_events();
        let core_b_c = core_b.clone();
        let task_b = tokio::spawn(async move {
            while let Ok(ev) = rx_b.recv().await {
                match ev {
                    CoreEvent::SasPairingVerificationRequired { peer_profile, .. } => {
                        let _ = core_b_c.dispatch(
                            CoreCommand::RespondToSasVerification {
                                device_id: peer_profile.device_id,
                                confirmed: true,
                                trust_device: true,
                            },
                            1000,
                        );
                    }
                    CoreEvent::IncomingTransferRequest { transfer_id, .. } => {
                        let _ = core_b_c.dispatch(
                            CoreCommand::RespondToIncomingTransfer {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                            },
                            1010,
                        );
                    }
                    _ => {}
                }
            }
        });

        // 1. SkipIdentical: exact matching file keeps original untouched and creates no "(1)" duplicate copy.
        let mtime_before = std::fs::metadata(&dst_existing).unwrap().modified().unwrap();
        tokio::time::sleep(Duration::from_millis(40)).await;
        let spec_same = OutgoingFileSpec {
            file_id: "conflict-same-1".to_string(),
            relative_path: "report.bin".to_string(),
            local_disk_path: src_same.clone(),
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        };
        let done_skip = send_files_over_lan(
            &core_a,
            rt_b.transfer_addr,
            "tx-conflict-skip",
            std::slice::from_ref(&spec_same),
            0,
        )
        .await
        .unwrap();
        assert_eq!(done_skip.total_bytes, original_bytes.len() as u64);
        assert!(!dst_dir.join("report (1).bin").exists());
        assert_eq!(
            std::fs::metadata(&dst_existing).unwrap().modified().unwrap(),
            mtime_before
        );
        assert_eq!(
            compute_blake3_hex(&std::fs::read(&dst_existing).unwrap()),
            compute_blake3_hex(&original_bytes)
        );
        let recv_hist_skip = core_b.state_snapshot(2000).history;
        assert_eq!(
            recv_hist_skip.first().map(|h| &h.saved_paths),
            Some(&vec![dst_existing.to_string_lossy().to_string()])
        );

        // 2. Overwrite: new content with the same relative filename replaces dst_existing cleanly.
        core_b
            .dispatch(
                CoreCommand::SetConflictResolutionPolicy {
                    policy: ConflictResolutionPolicy::Overwrite,
                },
                1020,
            )
            .unwrap();
        let spec_overwrite = OutgoingFileSpec {
            file_id: "conflict-overwrite-1".to_string(),
            relative_path: "report.bin".to_string(),
            local_disk_path: src_new.clone(),
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        };
        let done_overwrite = send_files_over_lan(
            &core_a,
            rt_b.transfer_addr,
            "tx-conflict-overwrite",
            std::slice::from_ref(&spec_overwrite),
            0,
        )
        .await
        .unwrap();
        assert_eq!(done_overwrite.total_bytes, replacement_bytes.len() as u64);
        assert!(!dst_dir.join("report (1).bin").exists());
        assert_eq!(
            compute_blake3_hex(&std::fs::read(&dst_existing).unwrap()),
            compute_blake3_hex(&replacement_bytes)
        );
        let recv_hist_overwrite = core_b.state_snapshot(2100).history;
        assert_eq!(
            recv_hist_overwrite.first().map(|h| &h.saved_paths),
            Some(&vec![dst_existing.to_string_lossy().to_string()])
        );

        task_a.abort();
        task_b.abort();
        rt_a.shutdown().await;
        rt_b.shutdown().await;
        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[tokio::test]
    async fn test_browser_share_sse_streams_initial_and_live_refresh() {
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::web_share::BrowserSharedItem;
        use std::time::{Duration, SystemTime, UNIX_EPOCH};
        use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
        use tokio::net::TcpStream;

        let root_dir = std::env::temp_dir().join(format!(
            "nexsend_e2e_sse_{}_{}",
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        std::fs::create_dir_all(&root_dir).unwrap();
        let demo_file = root_dir.join("sse_demo.txt");
        std::fs::write(&demo_file, b"live sse payload").unwrap();

        let core = NexSendCore::new(
            AppSettings {
                device_name: "SseHost".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Running,
            },
            1000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::SetBrowserSharePin {
                pin: Some("4821".to_string()),
            },
            1001,
        )
        .unwrap();

        let rt = NexSendRuntime::start(
            core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: root_dir.clone(),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        // Upgrade PIN header via GET /api/v1/info to obtain the HttpOnly session cookie
        // and register the pending visitor approval request on `GET /`.
        let mut ev_rx = core.subscribe_events();
        let mut auth_stream = TcpStream::connect(rt.browser_share_addr).await.unwrap();
        let auth_req = "GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nX-NexSend-Pin: 4821\r\nConnection: close\r\n\r\n";
        auth_stream.write_all(auth_req.as_bytes()).await.unwrap();
        let mut auth_resp = Vec::new();
        auth_stream.read_to_end(&mut auth_resp).await.unwrap();
        let auth_text = String::from_utf8_lossy(&auth_resp);
        let cookie_line = auth_text
            .lines()
            .find(|l| l.to_ascii_lowercase().starts_with("set-cookie:"))
            .unwrap_or_else(|| panic!("expected Set-Cookie header from /, got:\n{auth_text}"));
        let cookie_kv = cookie_line
            .split(':')
            .nth(1)
            .unwrap()
            .split(';')
            .next()
            .unwrap()
            .trim()
            .to_string();

        let mut visitor_req_id = None;
        while let Ok(ev) = ev_rx.try_recv() {
            if let CoreEvent::BrowserVisitorApprovalRequested { request } = ev {
                visitor_req_id = Some(request.request_id);
                break;
            }
        }
        let visitor_req_id = visitor_req_id.expect("expected BrowserVisitorApprovalRequested");

        // Open authenticated SSE stream on GET /api/v1/events while visitor approval is still pending.
        let sse_stream = TcpStream::connect(rt.browser_share_addr).await.unwrap();
        let (read_half, mut write_half) = sse_stream.into_split();
        let sse_req = format!(
            "GET /api/v1/events HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: {cookie_kv}\r\nAccept: text/event-stream\r\n\r\n"
        );
        write_half.write_all(sse_req.as_bytes()).await.unwrap();

        let mut reader = BufReader::new(read_half);
        let mut header_buf = String::new();
        loop {
            let mut line = String::new();
            let n = tokio::time::timeout(Duration::from_secs(2), reader.read_line(&mut line))
                .await
                .unwrap()
                .unwrap();
            assert!(n > 0);
            header_buf.push_str(&line);
            if line == "\r\n" || line == "\n" {
                break;
            }
        }
        assert!(header_buf.contains("200 OK"), "headers: {header_buf}");
        assert!(
            header_buf.to_ascii_lowercase().contains("text/event-stream"),
            "headers: {header_buf}"
        );

        // Read initial event: refresh frame pushed immediately on connect.
        let mut initial_frame = String::new();
        loop {
            let mut line = String::new();
            tokio::time::timeout(Duration::from_secs(2), reader.read_line(&mut line))
                .await
                .unwrap()
                .unwrap();
            initial_frame.push_str(&line);
            if line == "\n" {
                break;
            }
        }
        assert!(initial_frame.contains("event: refresh"));

        // While visitor is still unapproved, mutating shared_items must NOT leak update timing over SSE.
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "sse-item-pre".to_string(),
                    display_name: "hidden_until_approved.txt".to_string(),
                    local_path: demo_file.to_string_lossy().to_string(),
                    size_bytes: 16,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1050,
        )
        .unwrap();
        let mut leaked_line = String::new();
        assert!(
            tokio::time::timeout(Duration::from_millis(120), reader.read_line(&mut leaked_line))
                .await
                .is_err(),
            "unapproved SSE session must not receive shared-item mutation frames, got: {leaked_line}"
        );

        // Approving the visitor wakes the waiting browser immediately via `event: refresh`.
        core.dispatch(
            CoreCommand::RespondToBrowserVisitorAccess {
                request_id: visitor_req_id,
                approve: true,
                trust_session: true,
            },
            1080,
        )
        .unwrap();
        let mut approval_frame = String::new();
        loop {
            let mut line = String::new();
            tokio::time::timeout(Duration::from_secs(2), reader.read_line(&mut line))
                .await
                .unwrap()
                .unwrap();
            approval_frame.push_str(&line);
            if line == "\n" {
                break;
            }
        }
        assert!(approval_frame.contains("event: refresh"), "got: {approval_frame}");

        // Once approved, mutating shared items on core pushes live updates over SSE immediately.
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "sse-item-1".to_string(),
                    display_name: "sse_demo.txt".to_string(),
                    local_path: demo_file.to_string_lossy().to_string(),
                    size_bytes: 16,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1100,
        )
        .unwrap();

        let mut push_frame = String::new();
        loop {
            let mut line = String::new();
            tokio::time::timeout(Duration::from_secs(2), reader.read_line(&mut line))
                .await
                .unwrap()
                .unwrap();
            push_frame.push_str(&line);
            if line == "\n" {
                break;
            }
        }
        assert!(push_frame.contains("event: refresh"), "got: {push_frame}");
        assert!(push_frame.contains("\"updated\":true"), "got: {push_frame}");

        drop(reader);
        drop(write_half);
        rt.shutdown().await;
        let _ = std::fs::remove_dir_all(&root_dir);
    }

    #[tokio::test]
    async fn test_short_pairing_code_classification_and_udp_resolution() {
        use crate::discovery::DiscoveryRegistry;
        use crate::net_discovery::{BeaconKind, UdpDiscoveryNode};

        assert!(DiscoveryRegistry::is_short_pairing_code("482-910"));
        assert!(DiscoveryRegistry::is_short_pairing_code("482910"));
        assert!(DiscoveryRegistry::is_short_pairing_code(" 482 910 "));
        assert!(!DiscoveryRegistry::is_short_pairing_code("192.168.1.10:53319"));
        assert!(!DiscoveryRegistry::is_short_pairing_code("nexsend://pair?ip=127.0.0.1"));
        assert!(!DiscoveryRegistry::is_short_pairing_code("12345"));

        let core_a = NexSendCore::new(
            AppSettings {
                device_name: "CodeHost".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let core_b = NexSendCore::new(
            AppSettings {
                device_name: "CodeJoiner".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let node_a = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse().unwrap(),
            core_a.local_identity(),
            53319,
        )
        .await
        .unwrap();
        let node_b = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse().unwrap(),
            core_b.local_identity(),
            53319,
        )
        .await
        .unwrap();

        let code_a = core_a.local_short_access_code();
        // Before receiving any beacon, connect_by_manual_code fails cleanly with InvalidPairingCode.
        assert!(matches!(
            UdpDiscoveryNode::connect_by_manual_code_with_probe(
                &core_b,
                None,
                &code_a,
                || 1_000,
            )
            .await,
            Err(CoreError::InvalidPairingCode)
        ));

        // Simulate receiving A's signed Presence beacon carrying its short pairing code without hyphens.
        let addr_a = node_a.local_addr().unwrap();
        node_a
            .send_beacon_with_identity_and_code(
                BeaconKind::Presence,
                node_b.local_addr().unwrap(),
                &core_a.local_identity(),
                53319,
                None,
                Some(code_a.clone()),
            )
            .await
            .unwrap();
        let _ = addr_a;
        let received = node_b.recv_and_process_once(&core_b).await.unwrap();
        assert!(received.is_some());

        let compact_code = code_a.replace('-', "");
        let events = UdpDiscoveryNode::connect_by_manual_code_with_probe(
            &core_b,
            Some(&node_b),
            &compact_code,
            || 2_000,
        )
        .await
        .unwrap();
        assert!(events.iter().any(|ev| {
            matches!(
                ev,
                CoreEvent::DeviceDiscoveredOrUpdated { device }
                    if device.profile.device_id == core_a.local_identity().profile.device_id
            )
        }));
    }

    #[tokio::test]
    async fn test_browser_share_first_time_visitor_approval_and_reset_on_stop() {
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
        use std::net::SocketAddr;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_visitor_gate_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();
        let file_path = temp_root.join("report.txt");
        tokio::fs::write(&file_path, b"approved-content-only")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "192.168.1.50",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Running,
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-gate".to_string(),
                    display_name: "report.txt".to_string(),
                    local_path: file_path.display().to_string(),
                    size_bytes: 21,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_001,
        )
        .unwrap();

        let snap0 = core.state_snapshot(1_002);
        assert_eq!(snap0.browser_share.qr_payload, "http://192.168.1.50:53320");
        assert!(!snap0.browser_share.qr_payload.contains("#nexsend-pair="));
        assert!(snap0.browser_share.require_visitor_approval);
        assert!(!snap0.browser_share.has_approved_visitor);

        let server = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            temp_root.clone(),
        )
        .await
        .unwrap();
        let addr = server.local_addr().unwrap();

        async fn send_http(
            srv: &BrowserShareHttpServer,
            core: &NexSendCore,
            addr: SocketAddr,
            raw: &[u8],
        ) -> String {
            let core_c = core.clone();
            let req = raw.to_vec();
            let cli = tokio::spawn(async move {
                let mut stream = TcpStream::connect(addr).await.unwrap();
                stream.write_all(&req).await.unwrap();
                let mut buf = Vec::new();
                stream.read_to_end(&mut buf).await.unwrap();
                String::from_utf8_lossy(&buf).to_string()
            });
            srv.accept_and_serve_once(&core_c).await.unwrap();
            cli.await.unwrap()
        }

        let mut rx = core.subscribe_events();

        // 1. Opening GET / issues session cookie & triggers BrowserVisitorApprovalRequested once.
        let home_resp =
            send_http(&server, &core, addr, b"GET / HTTP/1.1\r\nHost: localhost\r\n\r\n").await;
        assert!(home_resp.starts_with("HTTP/1.1 200 OK"));
        let cookie_kv = home_resp
            .lines()
            .find(|l| l.to_ascii_lowercase().starts_with("set-cookie:"))
            .unwrap()
            .split(':')
            .nth(1)
            .unwrap()
            .split(';')
            .next()
            .unwrap()
            .trim()
            .to_string();

        let mut prompted_req_id = None;
        while let Ok(ev) = rx.try_recv() {
            if let CoreEvent::BrowserVisitorApprovalRequested { request } = ev {
                prompted_req_id = Some(request.request_id);
                break;
            }
        }
        let req_id = prompted_req_id.expect("Expected BrowserVisitorApprovalRequested on first visit");

        // 2. Before host approves, /api/v1/info hides shared_items & reports pending, and /api/v1/download rejects with 403.
        let pending_info_req =
            format!("GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie_kv}\r\n\r\n");
        let pending_info_resp = send_http(&server, &core, addr, pending_info_req.as_bytes()).await;
        let info_json: serde_json::Value =
            serde_json::from_str(pending_info_resp.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        assert_eq!(info_json["visitor_approved"], false);
        assert_eq!(info_json["visitor_approval_pending"], true);
        assert_eq!(info_json["shared_items"].as_array().unwrap().len(), 0);

        let blocked_dl_req = format!(
            "GET /api/v1/download/item-gate HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie_kv}\r\n\r\n"
        );
        let blocked_dl_resp = send_http(&server, &core, addr, blocked_dl_req.as_bytes()).await;
        assert!(blocked_dl_resp.starts_with("HTTP/1.1 403 Forbidden"));

        // 3. Host approves visitor -> has_approved_visitor becomes true and downloads work without re-prompting.
        core.dispatch(
            CoreCommand::RespondToBrowserVisitorAccess {
                request_id: req_id,
                approve: true,
                trust_session: true,
            },
            2_000,
        )
        .unwrap();
        assert!(core.state_snapshot(2_001).browser_share.has_approved_visitor);

        let approved_info_resp = send_http(&server, &core, addr, pending_info_req.as_bytes()).await;
        let approved_json: serde_json::Value =
            serde_json::from_str(approved_info_resp.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        assert_eq!(approved_json["visitor_approved"], true);
        assert_eq!(approved_json["shared_items"].as_array().unwrap().len(), 1);

        let ok_dl_resp = send_http(&server, &core, addr, blocked_dl_req.as_bytes()).await;
        assert!(ok_dl_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(ok_dl_resp.ends_with("approved-content-only"));

        // 4. Explicitly stopping the server clears approved visitors & active session state.
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Stopped,
            },
            3_000,
        )
        .unwrap();
        let stopped_snap = core.state_snapshot(3_001);
        assert_eq!(stopped_snap.browser_share.status, BrowserShareStatus::Stopped);
        assert!(!stopped_snap.browser_share.has_approved_visitor);

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_per_item_transfer_progress_multiple_simultaneous_transfers() {
        use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
        use crate::transfer::{TransferContentKind, TransferItemManifest, TransferItemStatus};
        use crate::transport::TransportKind;

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let peer = LocalDeviceIdentity::generate(
            "Pixel",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        )
        .profile;

        let make_item = |id: &str, name: &str, size: u64, chunks: u32| TransferItemManifest {
            file_id: id.to_string(),
            relative_path: name.to_string(),
            size_bytes: size,
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
            total_chunks: chunks,
            full_file_blake3_hex: "00".repeat(32),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: None,
        };

        // Transfer A (Sending, 2 items) and Transfer B (Sending, 2 items) concurrently
        core.register_outgoing_transfer_with_chunk_size(
            "tx-a",
            &peer,
            TransportKind::Lan,
            vec![
                make_item("a-1", "alpha.bin", 2048, 2),
                make_item("a-2", "beta.bin", 2048, 2),
            ],
            1024,
            1_000,
        );
        core.register_outgoing_transfer_with_chunk_size(
            "tx-b",
            &peer,
            TransportKind::Lan,
            vec![
                make_item("b-1", "gamma.bin", 2048, 2),
                make_item("b-2", "delta.bin", 2048, 2),
            ],
            1024,
            1_000,
        );

        // Advance only first chunk of a-1 on Transfer A
        core.mark_outgoing_chunk_acked("tx-a", "a-1", 0, 1024, 1_100)
            .unwrap();
        let snap1 = core.state_snapshot(1_150);
        let tx_a = snap1
            .active_transfers
            .iter()
            .find(|t| t.transfer_id == "tx-a")
            .unwrap();
        assert_eq!(tx_a.items.len(), 2);
        assert_eq!(tx_a.items[0].status, TransferItemStatus::Transferring);
        assert_eq!(tx_a.items[0].bytes_transferred, 1024);
        assert_eq!(tx_a.items[1].status, TransferItemStatus::Waiting);
        assert_eq!(tx_a.items[1].bytes_transferred, 0);

        // Cancel Transfer B while Transfer A finishes
        core.dispatch(
            CoreCommand::ControlTransfer {
                transfer_id: "tx-b".to_string(),
                action: crate::protocol::TransferControlAction::Cancel {
                    reason: "user cancel".to_string(),
                },
            },
            1_200,
        )
        .unwrap();
        core.mark_outgoing_chunk_acked("tx-a", "a-1", 1, 1024, 1_300)
            .unwrap();
        let snap2 = core.state_snapshot(1_350);
        let tx_a2 = snap2
            .active_transfers
            .iter()
            .find(|t| t.transfer_id == "tx-a")
            .unwrap();
        assert_eq!(tx_a2.items[0].status, TransferItemStatus::Completed);
        assert_eq!(tx_a2.items[0].bytes_transferred, 2048);
        assert_eq!(tx_a2.items[1].status, TransferItemStatus::Transferring);

        let tx_b2 = snap2
            .active_transfers
            .iter()
            .find(|t| t.transfer_id == "tx-b")
            .unwrap();
        assert_eq!(tx_b2.items[0].status, TransferItemStatus::Cancelled);
        assert_eq!(tx_b2.items[1].status, TransferItemStatus::Cancelled);

        // Dismiss cancelled Transfer B cleanly
        core.dispatch(
            CoreCommand::DismissTransfer {
                transfer_id: "tx-b".to_string(),
            },
            1_400,
        )
        .unwrap();
        let snap3 = core.state_snapshot(1_450);
        assert_eq!(snap3.active_transfers.len(), 1);
    }

    #[tokio::test]
    async fn test_web_server_lifecycle_start_stop_restart_and_port_conflict() {
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::web_share::BrowserShareStatus;
        use std::time::Duration;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::{TcpListener, TcpStream};

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_web_life_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let rt = NexSendRuntime::start(
            core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.clone(),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();
        let initial_addr = rt.browser_share_addr;
        assert_eq!(
            core.state_snapshot(1_000).browser_share.status,
            BrowserShareStatus::Running
        );

        // 1. Live HTTP response succeeds
        let mut s1 = TcpStream::connect(initial_addr).await.unwrap();
        s1.write_all(b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n")
            .await
            .unwrap();
        let mut buf = Vec::new();
        s1.read_to_end(&mut buf).await.unwrap();
        assert!(String::from_utf8_lossy(&buf).starts_with("HTTP/1.1 200 OK"));

        // 2. Stop Web Server -> listener closes and stops accepting TCP connections
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Stopped,
            },
            2_000,
        )
        .unwrap();
        let mut stopped_ok = false;
        for _ in 0..30 {
            tokio::time::sleep(Duration::from_millis(25)).await;
            if TcpStream::connect(initial_addr).await.is_err() {
                stopped_ok = true;
                break;
            }
        }
        assert!(stopped_ok, "HTTP port should close when Web Share stops");

        // 3. Restart Web Server cleanly on same port without restarting runtime
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Running,
            },
            3_000,
        )
        .unwrap();
        let mut restarted_ok = false;
        for _ in 0..30 {
            tokio::time::sleep(Duration::from_millis(25)).await;
            if TcpStream::connect(initial_addr).await.is_ok() {
                restarted_ok = true;
                break;
            }
        }
        assert!(restarted_ok, "HTTP server should restart reliably after Stop");

        // 4. Occupy the port while Stopped, then Start -> recovers onto fallback port cleanly
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Stopped,
            },
            4_000,
        )
        .unwrap();
        for _ in 0..30 {
            tokio::time::sleep(Duration::from_millis(25)).await;
            if TcpStream::connect(initial_addr).await.is_err() {
                break;
            }
        }
        let blocker = TcpListener::bind(initial_addr).await.unwrap();
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Running,
            },
            5_000,
        )
        .unwrap();
        let mut recovered_port = None;
        for _ in 0..40 {
            tokio::time::sleep(Duration::from_millis(30)).await;
            let snap = core.state_snapshot(5_500);
            if snap.browser_share.port != initial_addr.port()
                && snap.browser_share.status == BrowserShareStatus::Running
            {
                recovered_port = Some(snap.browser_share.port);
                break;
            }
        }
        let new_port = recovered_port.expect("runtime must recover onto a free port on conflict");
        assert!(TcpStream::connect(("127.0.0.1", new_port)).await.is_ok());

        drop(blocker);
        rt.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_expired_qr_pairing_uri_rejected_with_clear_error() {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let res = core.dispatch(
            CoreCommand::ConnectByManualCode {
                code: "nexsend://pair?ip=127.0.0.1&port=53319&exp=1000".to_string(),
            },
            5_000,
        );
        let msg = res.unwrap_err().user_message();
        assert!(msg.to_lowercase().contains("expired"));
    }

    #[tokio::test]
    async fn test_concurrent_sas_session_confusion_and_preseed_rejected() {
        use crate::identity::{
            derive_sas_verification, DeviceFormFactor, DevicePlatform, LocalDeviceIdentity,
        };
        use std::time::Duration;

        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let peer = LocalDeviceIdentity::generate(
            "PeerPhone",
            "bolt",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        )
        .profile;

        // 1. Pre-seeding RespondToSasVerification BEFORE any active handshake must be rejected.
        let preseed_res = core.dispatch(
            CoreCommand::RespondToSasVerification {
                device_id: peer.device_id.clone(),
                confirmed: true,
                trust_device: true,
            },
            1_000,
        );
        assert!(
            preseed_res.is_err(),
            "RespondToSasVerification must fail when no active SAS handshake exists"
        );

        // 2. Legitimate handshake 1 starts and holds the active SAS slot for `peer.device_id`.
        let local_pk = core.local_identity().profile.public_key_hex.clone();
        let sas_legit = derive_sas_verification(
            &local_pk,
            &peer.public_key_hex,
            b"legit-session-transcript-v2",
        );
        let session_1 = core
            .try_begin_sas_verification(peer.clone(), sas_legit)
            .expect("first SAS handshake should acquire verification slot");

        // 3. Concurrent overlapping handshake 2 from the same `device_id` (MITM / race) is rejected immediately.
        let sas_mitm = derive_sas_verification(
            &local_pk,
            &peer.public_key_hex,
            b"attacker-mitm-transcript-v2",
        );
        assert!(
            core.try_begin_sas_verification(peer.clone(), sas_mitm)
                .is_err(),
            "concurrent overlapping SAS handshake for same DeviceId must be rejected"
        );

        // 4. Stale / forged session_id waiter returns false immediately even after user confirms session_1.
        let core_wait = core.clone();
        let peer_id_wait = peer.device_id.clone();
        let s1_clone = session_1.clone();
        let waiter = tokio::spawn(async move {
            core_wait
                .wait_for_sas_verification(&peer_id_wait, &s1_clone)
                .await
        });
        tokio::time::sleep(Duration::from_millis(20)).await;
        assert!(
            !core
                .wait_for_sas_verification(&peer.device_id, "forged-session-id")
                .await
        );

        core.dispatch(
            CoreCommand::RespondToSasVerification {
                device_id: peer.device_id.clone(),
                confirmed: true,
                trust_device: false,
            },
            2_000,
        )
        .unwrap();
        assert!(waiter.await.unwrap());
    }

    #[tokio::test]
    async fn test_executable_warning_enforced_on_wire_and_receiver_and_no_binary_text_preview() {
        use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
        use crate::net_transport::{
            receive_stream_over_lan, send_files_over_lan, OutgoingFileSpec,
        };
        use crate::protocol::ReceiverDecisionChoice;
        use crate::settings::QuickSaveMode;
        use crate::transfer::{
            is_executable_or_risky, TransferContentKind, TransferItemManifest,
        };
        use crate::transport::TransportKind;
        use std::collections::BTreeMap;
        use tokio::net::TcpListener;

        for risky_name in [
            "patch.msp",
            "dropper.hta",
            "shortcut.lnk",
            "script.wsf",
            "registry.reg",
            "bundle.apks",
            "plugin.jar",
            "autorun.command",
        ] {
            assert!(
                is_executable_or_risky(risky_name),
                "expected {risky_name} to be flagged as risky/executable"
            );
        }

        // Receiver-side override: even if a malicious peer sends `is_executable_warning: false`
        // for `.hta` or `.reg`, `handle_incoming_transfer_offer_with_options` forces it `true`.
        let recv_core = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::Off,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let spoof_peer = LocalDeviceIdentity::generate(
            "UntrustedSender",
            "laptop",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        )
        .profile;
        let events = recv_core
            .handle_incoming_transfer_offer_with_options(
                "tx-spoof-exec",
                spoof_peer,
                vec![TransferItemManifest {
                    file_id: "f-hta".to_string(),
                    relative_path: "invoice.pdf.hta".to_string(),
                    size_bytes: 128,
                    mime_type: "application/pdf".to_string(),
                    content_kind: TransferContentKind::File,
                    total_chunks: 1,
                    full_file_blake3_hex: "11".repeat(32),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: None,
                }],
                None,
                TransportKind::Lan,
                128,
                b"nonce",
                false,
                None,
                1_000,
            )
            .unwrap();
        let prompted_warning = events
            .iter()
            .find_map(|ev| match ev {
                CoreEvent::IncomingTransferRequest { items, .. } => {
                    Some(items[0].is_executable_warning)
                }
                _ => None,
            })
            .expect("QuickSave Off must emit IncomingTransferRequest");
        assert!(
            prompted_warning,
            "receiver must enforce is_executable_warning regardless of wire boolean"
        );

        // Wire check: sending a binary `.reg` file sets `is_executable_warning: true` and `text_preview: None`.
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_exec_wire_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();
        let reg_path = src_dir.join("tweak.reg");
        tokio::fs::write(&reg_path, b"Windows Registry Editor Version 5.00\r\n")
            .await
            .unwrap();

        let sender = NexSendCore::new(
            AppSettings {
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::Off,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let mut r_ev = receiver.subscribe_events();
        let r_clone = receiver.clone();
        let dst_clone = dst_dir.clone();
        let recv_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&r_clone, stream, &dst_clone, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });
        let r_approver = receiver.clone();
        let approve_task = tokio::spawn(async move {
            while let Ok(ev) = r_ev.recv().await {
                if let CoreEvent::IncomingTransferRequest {
                    transfer_id,
                    items,
                    text_preview,
                    ..
                } = ev
                {
                    assert!(items[0].is_executable_warning);
                    assert!(
                        text_preview.is_none(),
                        "binary file offer must not populate fake filename text_preview"
                    );
                    r_approver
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
            }
        });

        send_files_over_lan(
            &sender,
            addr,
            "tx-reg-wire",
            &[OutgoingFileSpec {
                file_id: "reg-1".to_string(),
                relative_path: "tweak.reg".to_string(),
                local_disk_path: reg_path,
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
            0,
        )
        .await
        .unwrap();
        approve_task.await.unwrap();
        let done = recv_task.await.unwrap();
        assert_eq!(done.saved_files.len(), 1);
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_web_share_dns_rebinding_csrf_paused_503_and_sse_slot_isolation() {
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
        use std::time::Duration;
        use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
        use tokio::net::TcpStream;

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_web_sec_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();
        let shared_file = temp_root.join("doc.txt");
        tokio::fs::write(&shared_file, b"confidential-lan-doc")
            .await
            .unwrap();

        let core = NexSendCore::new(
            AppSettings {
                browser_share_require_visitor_approval: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: false,
            },
            1_000,
        )
        .unwrap();
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "doc-1".to_string(),
                    display_name: "doc.txt".to_string(),
                    local_path: shared_file.display().to_string(),
                    size_bytes: 20,
                    mime_type: "text/plain".to_string(),
                    is_folder: false,
                },
            },
            1_001,
        )
        .unwrap();

        let rt = NexSendRuntime::start(
            core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.clone(),
                heartbeat_interval: Duration::from_secs(10),
            },
        )
        .await
        .unwrap();
        let addr = rt.browser_share_addr;

        async fn raw_http(addr: std::net::SocketAddr, req: &[u8]) -> String {
            let mut s = TcpStream::connect(addr).await.unwrap();
            s.write_all(req).await.unwrap();
            let mut out = Vec::new();
            s.read_to_end(&mut out).await.unwrap();
            String::from_utf8_lossy(&out).to_string()
        }

        // 1. DNS rebinding Host header (`evil.rebind.attacker.com`) -> 421 Misdirected Request.
        let rebind_resp = raw_http(
            addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: evil.rebind.attacker.com\r\n\r\n",
        )
        .await;
        assert!(
            rebind_resp.starts_with("HTTP/1.1 421 Misdirected Request"),
            "got: {rebind_resp}"
        );

        // Valid mDNS `.local` host succeeds and includes CSP/X-Frame-Options headers on HTML.
        let html_resp = raw_http(addr, b"GET / HTTP/1.1\r\nHost: nexsend-box.local\r\n\r\n").await;
        assert!(html_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(html_resp.to_ascii_lowercase().contains("content-security-policy:"));
        assert!(html_resp.to_ascii_lowercase().contains("x-frame-options: deny"));
        let cookie_kv = html_resp
            .lines()
            .find(|l| l.to_ascii_lowercase().starts_with("set-cookie:"))
            .unwrap()
            .split(':')
            .nth(1)
            .unwrap()
            .split(';')
            .next()
            .unwrap()
            .trim()
            .to_string();

        // 2. Cross-origin CSRF POST -> 403 Forbidden; cookie-only POST without Origin/X-NexSend-Requested-With -> 403;
        //    same-origin POST with X-NexSend-Requested-With -> 200 OK.
        let csrf_evil = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nOrigin: https://evil.example\r\nCookie: {cookie_kv}\r\nContent-Length: 5\r\n\r\npwned"
        );
        assert!(raw_http(addr, csrf_evil.as_bytes())
            .await
            .starts_with("HTTP/1.1 403 Forbidden"));

        let csrf_bare_cookie = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie_kv}\r\nContent-Length: 5\r\n\r\npwned"
        );
        assert!(raw_http(addr, csrf_bare_cookie.as_bytes())
            .await
            .starts_with("HTTP/1.1 403 Forbidden"));

        let legit_post = format!(
            "POST /api/v1/text HTTP/1.1\r\nHost: localhost\r\nOrigin: http://localhost\r\nX-NexSend-Requested-With: nexsend-web\r\nCookie: {cookie_kv}\r\nContent-Length: 5\r\n\r\nlegit"
        );
        assert!(raw_http(addr, legit_post.as_bytes())
            .await
            .starts_with("HTTP/1.1 200 OK"));

        // 3. SSE per-IP cap (4 streams allowed, 5th rejected with 429) AND regular HTTP remains responsive!
        let mut open_sse_streams = Vec::new();
        for _ in 0..4 {
            let s = TcpStream::connect(addr).await.unwrap();
            let (rh, mut wh) = s.into_split();
            let req = format!(
                "GET /api/v1/events HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie_kv}\r\n\r\n"
            );
            wh.write_all(req.as_bytes()).await.unwrap();
            let mut br = BufReader::new(rh);
            let mut status_line = String::new();
            br.read_line(&mut status_line).await.unwrap();
            assert!(status_line.contains("200 OK"), "got: {status_line}");
            open_sse_streams.push((br, wh));
        }
        let fifth_sse = format!(
            "GET /api/v1/events HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie_kv}\r\n\r\n"
        );
        assert!(raw_http(addr, fifth_sse.as_bytes())
            .await
            .starts_with("HTTP/1.1 429 Too Many Requests"));
        assert!(
            raw_http(addr, b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n")
                .await
                .starts_with("HTTP/1.1 200 OK")
        );
        drop(open_sse_streams);

        // 4. `Paused` status keeps TCP listener bound and returns 503 Service Unavailable.
        core.dispatch(
            CoreCommand::SetBrowserShareStatus {
                status: BrowserShareStatus::Paused,
            },
            2_000,
        )
        .unwrap();
        tokio::time::sleep(Duration::from_millis(60)).await;
        let paused_dl = raw_http(
            addr,
            b"GET /api/v1/download/doc-1 HTTP/1.1\r\nHost: localhost\r\n\r\n",
        )
        .await;
        assert!(
            paused_dl.starts_with("HTTP/1.1 503 Service Unavailable"),
            "Paused runtime must keep HTTP port open serving 503, got: {paused_dl}"
        );

        rt.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_trust_store_pinning_beacon_replay_and_favorites_quicksave() {
        use crate::crypto::TrustStore;
        use crate::discovery::{DiscoveryMethod, DiscoveryRegistry, VisibilityMode};
        use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
        use crate::net_discovery::{BeaconKind, DiscoveryBeacon, UdpDiscoveryNode};
        use crate::settings::QuickSaveMode;
        use crate::transfer::{
            TransferContentKind, TransferItemManifest, TransferStatus,
        };
        use crate::transport::TransportKind;

        // 1. TrustStore pins `public_key_hex` for a DeviceId and rejects key substitution.
        let id_legit = LocalDeviceIdentity::generate(
            "GalaxyS25",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let id_impostor_keys = LocalDeviceIdentity::generate(
            "FakeS25",
            "phone",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let mut forged_profile = id_legit.profile.clone();
        forged_profile.public_key_hex = id_impostor_keys.profile.public_key_hex.clone();

        let mut store = TrustStore::new();
        store
            .try_upsert_peer(id_legit.profile.clone(), 1_000)
            .unwrap();
        assert!(store
            .try_upsert_peer(forged_profile.clone(), 2_000)
            .is_err());
        assert_eq!(
            store
                .get(&id_legit.profile.device_id)
                .unwrap()
                .profile
                .public_key_hex,
            id_legit.profile.public_key_hex
        );

        // DiscoveryRegistry also rejects key substitution on an already-observed DeviceId.
        let mut reg = DiscoveryRegistry::new(VisibilityMode::Everyone);
        let mut reg_store = TrustStore::new();
        assert!(reg
            .record_peer_observation(
                id_legit.profile.clone(),
                DiscoveryMethod::Mdns,
                vec![],
                &mut reg_store,
                1_000,
            )
            .is_some());
        assert!(reg
            .record_peer_observation(
                forged_profile,
                DiscoveryMethod::Mdns,
                vec![],
                &mut reg_store,
                1_500,
            )
            .is_none());

        // 2. Per-peer monotonic beacon timestamp blocks replayed Goodbye inside 120s skew window.
        let core_rx = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::Favorites,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let node_rx = UdpDiscoveryNode::bind(
            "127.0.0.1:0".parse().unwrap(),
            core_rx.local_identity(),
            53319,
        )
        .await
        .unwrap();
        let sender_sock = tokio::net::UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;

        let older_goodbye =
            DiscoveryBeacon::new_signed(BeaconKind::Goodbye, &id_legit, 53319, now_ms - 5_000);
        let newer_presence =
            DiscoveryBeacon::new_signed(BeaconKind::Presence, &id_legit, 53319, now_ms);

        sender_sock
            .send_to(
                &serde_json::to_vec(&newer_presence).unwrap(),
                node_rx.local_addr().unwrap(),
            )
            .await
            .unwrap();
        assert!(node_rx.recv_and_process_once(&core_rx).await.unwrap().is_some());
        assert_eq!(core_rx.state_snapshot(now_ms).nearby_devices.len(), 1);

        // Replaying the captured 5s-older Goodbye beacon must be dropped, keeping the peer online!
        sender_sock
            .send_to(
                &serde_json::to_vec(&older_goodbye).unwrap(),
                node_rx.local_addr().unwrap(),
            )
            .await
            .unwrap();
        assert!(node_rx.recv_and_process_once(&core_rx).await.unwrap().is_none());
        assert_eq!(core_rx.state_snapshot(now_ms + 10).nearby_devices.len(), 1);

        // 3. QuickSaveMode::Favorites honors `SetPeerFavorite` even when peer trust is Unknown.
        core_rx
            .dispatch(
                CoreCommand::SetPeerFavorite {
                    device_id: id_legit.profile.device_id.clone(),
                    is_favorite: true,
                },
                now_ms + 20,
            )
            .unwrap();
        let auto_events = core_rx
            .handle_incoming_transfer_offer_with_options(
                "tx-fav-auto",
                id_legit.profile,
                vec![TransferItemManifest {
                    file_id: "f-note".to_string(),
                    relative_path: "note.txt".to_string(),
                    size_bytes: 64,
                    mime_type: "text/plain".to_string(),
                    content_kind: TransferContentKind::File,
                    total_chunks: 1,
                    full_file_blake3_hex: "22".repeat(32),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: None,
                }],
                None,
                TransportKind::Lan,
                64,
                b"nonce",
                false,
                None,
                now_ms + 30,
            )
            .unwrap();
        assert!(
            auto_events.iter().any(|ev| matches!(
                ev,
                CoreEvent::TransferProgressUpdated { progress }
                    if progress.status == TransferStatus::InProgress
            )),
            "QuickSaveMode::Favorites must auto-accept offers from favorited peers, got: {auto_events:?}"
        );
    }

    #[tokio::test]
    async fn test_path_sanitizer_space_dots_identical_hash_resume_and_live_port_rebind() {
        use crate::crypto::compute_blake3_hex;
        use crate::net_transport::{
            receive_stream_over_lan, send_files_over_lan, OutgoingFileSpec,
        };
        use crate::protocol::default_capabilities;
        use crate::resume_journal::ResumeJournal;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::QuickSaveMode;
        use crate::transfer::{sanitize_relative_path, TransferContentKind};
        use std::collections::BTreeMap;
        use std::time::Duration;
        use tokio::net::TcpListener;

        // 1. Iterative trailing dots + whitespace sanitizer & path depth/length bounds.
        assert_eq!(
            sanitize_relative_path("folder. . /report. . ").unwrap(),
            "folder/report"
        );
        let too_deep = (0..35).map(|i| format!("d{i}")).collect::<Vec<_>>().join("/");
        assert!(sanitize_relative_path(&too_deep).is_err());
        let overlong_seg = format!("{}.txt", "a".repeat(210));
        assert!(sanitize_relative_path(&overlong_seg).is_err());

        // 2. Capability truth: only implemented v1/v2 capabilities are advertised.
        let caps = default_capabilities();
        assert_eq!(
            caps,
            vec![
                "chunk-blake3".to_string(),
                "folder-tree".to_string(),
                "binary-chunk-v2".to_string(),
                "deflate-v1".to_string(),
                "clipboard-instant".to_string(),
            ]
        );

        // 3. Resume journal remaps two sibling files with IDENTICAL BLAKE3 hashes across fresh `file_id`s
        //    using `file_paths` and validates on-disk `.part` length.
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_dup_resume_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(dst_dir.join("alpha")).await.unwrap();
        tokio::fs::create_dir_all(dst_dir.join("beta")).await.unwrap();

        let payload = vec![0x5Au8; 8192];
        let full_hash = compute_blake3_hex(&payload);
        let src_copy = src_dir.join("dup.bin");
        tokio::fs::write(&src_copy, &payload).await.unwrap();

        // Pre-seed `.part` and journal for ONLY `alpha/dup.bin` having chunk 0 verified (4096 bytes),
        // while `beta/dup.bin` has no `.part` on disk yet, under OLD file_ids `old-1` and `old-2`.
        tokio::fs::write(
            dst_dir.join("alpha/dup.bin.nexsend.part"),
            &payload[..4096],
        )
        .await
        .unwrap();

        let sender = NexSendCore::new(
            AppSettings {
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let mut journal = ResumeJournal::new(
            "tx-dup-hash-resume",
            sender.local_identity().profile.device_id.clone(),
            4096,
        );
        journal
            .file_hashes
            .insert("old-1".to_string(), full_hash.clone());
        journal
            .file_paths
            .insert("old-1".to_string(), "alpha/dup.bin".to_string());
        journal.record_verified_chunk("old-1", 0);
        journal
            .file_hashes
            .insert("old-2".to_string(), full_hash.clone());
        journal
            .file_paths
            .insert("old-2".to_string(), "beta/dup.bin".to_string());
        journal.save_to_dir(&dst_dir).await.unwrap();

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let r_clone = receiver.clone();
        let dst_clone = dst_dir.clone();
        let recv_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&r_clone, stream, &dst_clone, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });

        send_files_over_lan(
            &sender,
            addr,
            "tx-dup-hash-resume",
            &[
                OutgoingFileSpec {
                    file_id: "fresh-id-alpha".to_string(),
                    relative_path: "alpha/dup.bin".to_string(),
                    local_disk_path: src_copy.clone(),
                    mime_type: "application/octet-stream".to_string(),
                    content_kind: TransferContentKind::File,
                },
                OutgoingFileSpec {
                    file_id: "fresh-id-beta".to_string(),
                    relative_path: "beta/dup.bin".to_string(),
                    local_disk_path: src_copy,
                    mime_type: "application/octet-stream".to_string(),
                    content_kind: TransferContentKind::File,
                },
            ],
            4096,
        )
        .await
        .unwrap();

        let done = recv_task.await.unwrap();
        assert_eq!(done.saved_files.len(), 2);
        assert_eq!(
            tokio::fs::read(dst_dir.join("alpha/dup.bin")).await.unwrap(),
            payload
        );
        assert_eq!(
            tokio::fs::read(dst_dir.join("beta/dup.bin")).await.unwrap(),
            payload
        );

        // 4. Live runtime port rebind updates `rt.udp_node()` to the newly bound discovery socket.
        let rt_core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let rt = NexSendRuntime::start(
            rt_core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.clone(),
                heartbeat_interval: Duration::from_secs(10),
            },
        )
        .await
        .unwrap();
        let old_disc_port = rt.udp_node().local_addr().unwrap().port();

        // Pick two free ephemeral ports for discovery + transfer rebind.
        let free_udp = std::net::UdpSocket::bind("127.0.0.1:0")
            .unwrap()
            .local_addr()
            .unwrap()
            .port();
        let free_tcp = std::net::TcpListener::bind("127.0.0.1:0")
            .unwrap()
            .local_addr()
            .unwrap()
            .port();

        let mut updated_settings = rt_core.state_snapshot(1_000).settings;
        updated_settings.discovery_port = free_udp;
        updated_settings.transfer_port = free_tcp;
        rt_core
            .dispatch(
                CoreCommand::UpdateSettings {
                    settings: updated_settings,
                },
                2_000,
            )
            .unwrap();

        let mut rebound = false;
        for _ in 0..40 {
            tokio::time::sleep(Duration::from_millis(25)).await;
            let cur_port = rt.udp_node().local_addr().unwrap().port();
            if cur_port != old_disc_port {
                rebound = true;
                break;
            }
        }
        assert!(rebound, "rt.udp_node() must swap to newly bound UDP socket on live port change");

        rt.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_os_network_interface_enumeration_directed_broadcast_and_mdns_reuse() {
        use crate::net_discovery::{
            bind_mdns_socket, compute_directed_broadcast_ipv4, enumerate_os_ipv4_broadcast_targets,
            enumerate_os_network_interfaces,
        };
        use std::net::Ipv4Addr;

        let ifaces = enumerate_os_network_interfaces();
        assert!(
            !ifaces.is_empty(),
            "OS interface enumerator must return at least loopback or active LAN IPv4 interfaces"
        );
        for iface in &ifaces {
            assert!(iface.is_up);
            let parsed: Ipv4Addr = iface
                .ip_address
                .parse()
                .expect("every enumerated interface must carry a valid IPv4 string");
            assert!(!parsed.is_unspecified());
            if parsed.is_loopback() {
                assert!(iface.is_loopback);
            }
        }

        assert_eq!(
            compute_directed_broadcast_ipv4(
                Ipv4Addr::new(192, 168, 42, 17),
                Ipv4Addr::new(255, 255, 255, 0)
            ),
            Ipv4Addr::new(192, 168, 42, 255)
        );
        assert_eq!(
            compute_directed_broadcast_ipv4(
                Ipv4Addr::new(172, 16, 5, 9),
                Ipv4Addr::new(255, 255, 240, 0)
            ),
            Ipv4Addr::new(172, 16, 15, 255)
        );
        // /32 or 0.0.0.0 mask falls back cleanly to /24 directed broadcast
        assert_eq!(
            compute_directed_broadcast_ipv4(
                Ipv4Addr::new(10, 20, 30, 40),
                Ipv4Addr::BROADCAST
            ),
            Ipv4Addr::new(10, 20, 30, 255)
        );

        let bcast_targets = enumerate_os_ipv4_broadcast_targets(true);
        for (lip, bip) in &bcast_targets {
            assert!(!lip.is_loopback());
            assert!(!bip.is_loopback());
        }

        // Two mDNS sockets with SO_REUSEADDR (/ SO_REUSEPORT) must both initialize cleanly without panicking.
        let s1 = bind_mdns_socket(&[]).await;
        let s2 = bind_mdns_socket(&[]).await;
        assert!(s1.is_some());
        assert!(s2.is_some());
    }

    #[test]
    fn test_self_pairing_rejected_and_hotspot_updates_pairing_uri_and_restores_lan() {
        let core = NexSendCore::new(
            AppSettings {
                device_name: "SelfGuardHost".to_string(),
                transfer_port: 54111,
                ..AppSettings::default()
            },
            DeviceFormFactor::Tablet,
            DevicePlatform::Android,
            "192.168.88.20",
            None,
        );

        let own_code = core.local_short_access_code();
        let own_uri = core.local_pairing_uri();

        // 1. Own 6-digit code (with or without hyphen) must be rejected with ActionUnavailable
        let err_code = core
            .dispatch(
                CoreCommand::ConnectByManualCode {
                    code: own_code.replace('-', ""),
                },
                1_000,
            )
            .unwrap_err();
        assert!(matches!(err_code, CoreError::ActionUnavailable { .. }));
        assert!(err_code.user_message().contains("itself"));

        // 2. Own nexsend://pair URI must be rejected
        let err_uri = core
            .dispatch(CoreCommand::ConnectByManualCode { code: own_uri }, 1_001)
            .unwrap_err();
        assert!(matches!(err_uri, CoreError::ActionUnavailable { .. }));

        // 3. Own IP:Port in ConnectByManualCode and AddManualPeer must be rejected
        assert!(matches!(
            core.dispatch(
                CoreCommand::ConnectByManualCode {
                    code: "192.168.88.20:54111".to_string(),
                },
                1_002,
            ),
            Err(CoreError::ActionUnavailable { .. })
        ));
        assert!(matches!(
            core.dispatch(
                CoreCommand::AddManualPeer {
                    ip_address: "192.168.88.20".to_string(),
                    port: 54111,
                    alias: None,
                    is_favorite: false,
                },
                1_003,
            ),
            Err(CoreError::ActionUnavailable { .. })
        ));
        assert!(core.state_snapshot(1_004).nearby_devices.is_empty());

        // 4. StartGuidedHotspot wires radio_coordinator::start_guided_hotspot_session, updates local_ips & pairing URI,
        // and StopGuidedHotspot restores original LAN IP.
        core.dispatch(CoreCommand::StartGuidedHotspot, 1_010).unwrap();
        let hs_session = core.active_hotspot_session().expect("guided hotspot session");
        assert!(hs_session.combined_qr_payload.contains("#NEXSEND:ip=192.168.49.1"));
        let snap_hs = core.state_snapshot(1_011);
        assert_eq!(snap_hs.local_ips.first().map(String::as_str), Some("192.168.49.1"));
        assert_eq!(snap_hs.browser_share.local_ip, "192.168.49.1");
        assert!(snap_hs.local_pairing_uri.starts_with("nexsend://pair?ip=192.168.49.1&"));

        core.dispatch(CoreCommand::StopGuidedHotspot, 1_020).unwrap();
        assert!(core.active_hotspot_session().is_none());
        let snap_restored = core.state_snapshot(1_021);
        assert_eq!(
            snap_restored.local_ips.first().map(String::as_str),
            Some("192.168.88.20")
        );
        assert_eq!(snap_restored.browser_share.local_ip, "192.168.88.20");
        assert!(snap_restored
            .local_pairing_uri
            .starts_with("nexsend://pair?ip=192.168.88.20&"));
    }

    #[test]
    fn test_pairing_uri_platform_and_form_factor_roundtrip_and_backwards_compat() {
        use crate::discovery::parse_pairing_uri;

        let android_tablet = NexSendCore::new(
            AppSettings {
                device_name: "Galaxy Tab S9".to_string(),
                transfer_port: 53319,
                ..AppSettings::default()
            },
            DeviceFormFactor::Tablet,
            DevicePlatform::Android,
            "192.168.1.75",
            None,
        );
        let uri = android_tablet.local_pairing_uri();
        assert!(uri.contains("&pf=android&ff=tablet"), "URI was: {uri}");

        let parsed = parse_pairing_uri(&uri, 1_000).unwrap();
        assert_eq!(parsed.platform, DevicePlatform::Android);
        assert_eq!(parsed.form_factor, DeviceFormFactor::Tablet);

        let desktop_peer = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Laptop,
            DevicePlatform::Windows,
            "192.168.1.12",
            None,
        );
        desktop_peer
            .dispatch(CoreCommand::ConnectByManualCode { code: uri }, 2_000)
            .unwrap();
        let discovered = &desktop_peer.state_snapshot(2_001).nearby_devices[0];
        assert_eq!(discovered.profile.platform, DevicePlatform::Android);
        assert_eq!(discovered.profile.form_factor, DeviceFormFactor::Tablet);
        assert_eq!(discovered.profile.display_name, "Galaxy Tab S9");

        // Backwards compatibility when `pf` and `ff` are omitted from legacy v0.1 URIs
        let legacy_id = LocalDeviceIdentity::generate(
            "LegacyBox",
            "radar_teal",
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
        );
        let legacy_uri = format!(
            "nexsend://pair?ip=192.168.1.99&port=53319&id={}&pk={}&name=LegacyBox",
            legacy_id.profile.device_id, legacy_id.profile.public_key_hex
        );
        let parsed_legacy = parse_pairing_uri(&legacy_uri, 2_000).unwrap();
        assert_eq!(parsed_legacy.platform, DevicePlatform::Linux);
        assert_eq!(parsed_legacy.form_factor, DeviceFormFactor::Desktop);
    }

    #[tokio::test]
    async fn test_hidden_mode_ignores_passive_probes_but_answers_targeted_6_digit_code_probe() {
        use crate::net_discovery::{
            compute_pairing_code_probe_hash, BeaconKind, DiscoveryBeacon, UdpDiscoveryNode,
        };
        use std::sync::Arc;
        use std::time::Duration;

        // Verify V2 signature stability when target_code_hash_hex is None vs Some
        let signer = LocalDeviceIdentity::generate(
            "SigCheck",
            "phone_teal",
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
        );
        let b_plain = DiscoveryBeacon::new_signed(BeaconKind::Probe, &signer, 53319, 10_000);
        assert!(b_plain.target_code_hash_hex.is_none());
        assert!(b_plain.verify());
        let json_plain = serde_json::to_string(&b_plain).unwrap();
        assert!(!json_plain.contains("target_code_hash_hex"));

        let b_targeted = DiscoveryBeacon::new_signed_with_options(
            BeaconKind::Probe,
            &signer,
            53319,
            10_001,
            None,
            None,
            Some(compute_pairing_code_probe_hash("482-910")),
        );
        assert!(b_targeted.verify());
        let mut tampered = b_targeted.clone();
        tampered.target_code_hash_hex = Some(compute_pairing_code_probe_hash("999-999"));
        assert!(!tampered.verify(), "tampering target_code_hash_hex must invalidate Ed25519 signature");

        let hidden_host = NexSendCore::new(
            AppSettings {
                device_name: "StealthPhone".to_string(),
                visibility_mode: VisibilityMode::Hidden,
                transfer_port: 54222,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let node_hidden = Arc::new(
            UdpDiscoveryNode::bind(
                "127.0.0.1:0".parse().unwrap(),
                hidden_host.local_identity(),
                54222,
            )
            .await
            .unwrap(),
        );
        let hidden_disc_addr = node_hidden.local_addr().unwrap();

        let caller_core = NexSendCore::new(
            AppSettings {
                device_name: "CallerLaptop".to_string(),
                discovery_port: hidden_disc_addr.port(),
                visibility_mode: VisibilityMode::Hidden,
                ..AppSettings::default()
            },
            DeviceFormFactor::Laptop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let node_caller = Arc::new(
            UdpDiscoveryNode::bind(
                "127.0.0.1:0".parse().unwrap(),
                caller_core.local_identity(),
                53319,
            )
            .await
            .unwrap(),
        );

        let nh_bg = node_hidden.clone();
        let hh_bg = hidden_host.clone();
        let hidden_loop = tokio::spawn(async move {
            loop {
                if nh_bg.recv_and_process_once(&hh_bg).await.is_err() {
                    break;
                }
            }
        });

        // 1. Passive Probe (no target_code_hash_hex) MUST receive zero reply from Hidden peer
        node_caller
            .send_beacon_with_identity_and_code(
                BeaconKind::Probe,
                hidden_disc_addr,
                &caller_core.local_identity(),
                53319,
                None,
                None,
            )
            .await
            .unwrap();
        let passive_reply = tokio::time::timeout(
            Duration::from_millis(180),
            node_caller.recv_and_process_once(&caller_core),
        )
        .await;
        assert!(
            passive_reply.is_err(),
            "Hidden peer must stay completely silent on passive Probe"
        );

        // 2. Wrong 6-digit code targeted probe MUST also stay silent
        node_caller
            .send_beacon_with_options(
                BeaconKind::Probe,
                hidden_disc_addr,
                &caller_core.local_identity(),
                53319,
                None,
                None,
                Some(compute_pairing_code_probe_hash("000-000")),
            )
            .await
            .unwrap();
        let wrong_reply = tokio::time::timeout(
            Duration::from_millis(180),
            node_caller.recv_and_process_once(&caller_core),
        )
        .await;
        assert!(
            wrong_reply.is_err(),
            "Hidden peer must stay silent when target_code_hash_hex does not match"
        );

        // 3. Correct 6-digit code via `connect_by_manual_code_with_probe` resolves Hidden peer!
        let nc_bg = node_caller.clone();
        let cc_bg = caller_core.clone();
        let caller_rx_loop = tokio::spawn(async move {
            loop {
                if nc_bg.recv_and_process_once(&cc_bg).await.is_err() {
                    break;
                }
            }
        });

        let secret_code = hidden_host.local_short_access_code();
        let now_fn = || {
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap()
                .as_millis() as u64
        };
        let events = UdpDiscoveryNode::connect_by_manual_code_with_probe(
            &caller_core,
            Some(&node_caller),
            &secret_code.replace('-', ""),
            now_fn,
        )
        .await
        .expect("Hidden peer must reply to matching 6-digit code hash probe");

        assert!(events.iter().any(|ev| {
            matches!(
                ev,
                CoreEvent::DeviceDiscoveredOrUpdated { device }
                    if device.profile.device_id == hidden_host.local_identity().profile.device_id
                        && device.endpoints.iter().any(|e| e.address == "127.0.0.1:54222")
            )
        }));

        caller_rx_loop.abort();
        hidden_loop.abort();
    }

    #[tokio::test]
    async fn test_probe_peer_profile_and_add_manual_peer_pin_real_identity_without_receiver_errors() {
        use crate::net_transport::probe_peer_profile_over_lan;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use std::time::Duration;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_manual_probe_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();

        let remote_core = NexSendCore::new(
            AppSettings {
                device_name: "RealLinuxWorkstation".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let mut remote_events = remote_core.subscribe_events();
        let remote_rt = NexSendRuntime::start(
            remote_core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("remote_dl"),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();
        let remote_tx_addr = remote_rt.transfer_addr;
        let expected_profile = remote_core.local_identity().profile;

        let local_core = NexSendCore::new(
            AppSettings {
                device_name: "InitiatorPhone".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let local_rt = NexSendRuntime::start(
            local_core.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("local_dl"),
                heartbeat_interval: Duration::from_secs(30),
            },
        )
        .await
        .unwrap();

        // 1. Direct `probe_peer_profile_over_lan` returns real Ed25519 profile with zero receiver error banners
        let probed = probe_peer_profile_over_lan(&local_core, remote_tx_addr)
            .await
            .unwrap();
        assert_eq!(probed, expected_profile);

        tokio::time::sleep(Duration::from_millis(80)).await;
        while let Ok(ev) = remote_events.try_recv() {
            assert!(
                !matches!(ev, CoreEvent::ErrorBanner { .. } | CoreEvent::TransferFailed { .. }),
                "responder must treat post-handshake probe EOF as clean Ok(None), got {ev:?}"
            );
        }

        // 2. `CoreCommand::AddManualPeer` never writes fake keys to TrustStore and upgrades via RuntimeOutboundTask
        assert!(local_core.state_snapshot(1_000).trusted_devices.is_empty());
        local_core
            .dispatch(
                CoreCommand::AddManualPeer {
                    ip_address: remote_tx_addr.ip().to_string(),
                    port: remote_tx_addr.port(),
                    alias: Some("Temp Label".to_string()),
                    is_favorite: true,
                },
                1_010,
            )
            .unwrap();

        // Immediately after synchronous dispatch (before async TCP probe finishes), TrustStore has 0 synthetic keys
        let immediate_trusted = local_core.state_snapshot(1_011).trusted_devices;
        assert!(
            immediate_trusted
                .iter()
                .all(|r| r.profile.device_id == expected_profile.device_id),
            "TrustStore must never contain synthetic random Ed25519 keys: {immediate_trusted:?}"
        );

        let mut resolved = false;
        for _ in 0..40 {
            tokio::time::sleep(Duration::from_millis(30)).await;
            let snap = local_core.state_snapshot(2_000);
            if snap.nearby_devices.iter().any(|d| {
                d.profile.device_id == expected_profile.device_id
                    && d.profile.public_key_hex == expected_profile.public_key_hex
                    && d.is_favorite
            }) && !snap
                .nearby_devices
                .iter()
                .any(|d| d.profile.device_id.starts_with("PENDING-"))
            {
                assert_eq!(snap.trusted_devices.len(), 1);
                assert_eq!(
                    snap.trusted_devices[0].profile.public_key_hex,
                    expected_profile.public_key_hex
                );
                resolved = true;
                break;
            }
        }
        assert!(resolved, "AddManualPeer must replace placeholder with real peer DeviceProfile");

        local_rt.shutdown().await;
        remote_rt.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_empty_directories_and_file_mtime_preserved_end_to_end() {
        use crate::folder_scanner::scan_paths_for_transfer;
        use crate::net_transport::{receive_stream_over_lan, send_files_over_lan};
        use crate::settings::QuickSaveMode;
        use std::collections::BTreeMap;
        use std::time::{Duration, UNIX_EPOCH};
        use tokio::net::TcpListener;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_empty_dir_mtime_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let src_tree = temp_root.join("WorkspaceTree");
        let nested_empty = src_tree.join("cache/empty_leaf");
        let standalone_empty = temp_root.join("StandaloneEmptyRoot");
        let dst_dir = temp_root.join("received");

        tokio::fs::create_dir_all(&nested_empty).await.unwrap();
        tokio::fs::create_dir_all(&standalone_empty).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let photo_path = src_tree.join("DCIM/sunset.jpg");
        tokio::fs::create_dir_all(photo_path.parent().unwrap())
            .await
            .unwrap();
        let photo_bytes = b"fake-jpeg-exif-payload-bytes-0123456789".repeat(64);
        tokio::fs::write(&photo_path, &photo_bytes).await.unwrap();

        // Historical mtime: 2022-05-15T12:30:00Z = 1_652_617_800_000 ms
        let expected_mtime_ms: u64 = 1_652_617_800_000;
        {
            let f = std::fs::OpenOptions::new()
                .write(true)
                .open(&photo_path)
                .unwrap();
            f.set_modified(UNIX_EPOCH + Duration::from_millis(expected_mtime_ms))
                .unwrap();
        }

        let scanned = scan_paths_for_transfer(
            &[src_tree.clone(), standalone_empty.clone()],
            16 * 1024,
        )
        .await
        .unwrap();
        assert_eq!(scanned.len(), 3, "expected 1 file + 1 nested empty dir + 1 root empty dir");
        assert!(scanned.iter().any(|(_, m)| {
            m.relative_path == "WorkspaceTree/cache/empty_leaf"
                && m.content_kind == TransferContentKind::Directory
                && m.total_chunks == 0
                && m.size_bytes == 0
                && m.mime_type == "inode/directory"
        }));
        assert!(scanned.iter().any(|(_, m)| {
            m.relative_path == "StandaloneEmptyRoot"
                && m.content_kind == TransferContentKind::Directory
                && m.total_chunks == 0
        }));

        let specs: Vec<crate::net_transport::OutgoingFileSpec> =
            scanned.into_iter().map(|(s, _)| s).collect();

        let sender = NexSendCore::new(
            AppSettings {
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let rx_clone = receiver.clone();
        let dst_clone = dst_dir.clone();
        let recv_task = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&rx_clone, stream, &dst_clone, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });

        let sent = send_files_over_lan(&sender, addr, "tx-dir-mtime", &specs, 16 * 1024)
            .await
            .unwrap();
        assert_eq!(sent.total_bytes, photo_bytes.len() as u64);

        let received = recv_task.await.unwrap();
        assert_eq!(received.saved_files.len(), 3);

        let rx_photo = dst_dir.join("WorkspaceTree/DCIM/sunset.jpg");
        let rx_nested_empty = dst_dir.join("WorkspaceTree/cache/empty_leaf");
        let rx_root_empty = dst_dir.join("StandaloneEmptyRoot");

        assert_eq!(tokio::fs::read(&rx_photo).await.unwrap(), photo_bytes);
        assert!(tokio::fs::metadata(&rx_nested_empty).await.unwrap().is_dir());
        assert!(tokio::fs::metadata(&rx_root_empty).await.unwrap().is_dir());

        let rx_mtime_ms = tokio::fs::metadata(&rx_photo)
            .await
            .unwrap()
            .modified()
            .unwrap()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;
        assert!(
            rx_mtime_ms.abs_diff(expected_mtime_ms) <= 2_000,
            "expected preserved mtime ~{expected_mtime_ms} ms, got {rx_mtime_ms} ms"
        );

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_sparse_multi_gib_streaming_zip64_and_offset_safety() {
        use crate::net_transport::{decode_binary_chunk_v2, encode_binary_chunk_v2_into};
        use crate::zip_stream::{
            encode_zip64_data_descriptor, encode_zip64_streaming_local_header, estimate_zip_bytes,
            stream_store_zip64, write_zip64_central_directory_and_eocd, Zip64CentralEntry,
            ZIP_STREAM_GP_FLAGS,
        };
        use bytes::BytesMut;
        use std::time::Instant;
        use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};

        let started = Instant::now();
        let multi_gib_size: u64 = 4_500_000_000; // > 4.19 GiB (> u32::MAX)
        assert!(multi_gib_size > u32::MAX as u64);

        // 1. Verify 64-bit `offset_bytes > u32::MAX` in `binary-chunk-v2` framing (`0xB2`).
        let sample_payload = b"64-bit binary chunk v2 payload beyond 4 GiB boundary";
        let digest_raw: [u8; 32] = *blake3::hash(sample_payload).as_bytes();
        let high_offset: u64 = 4_499_995_904;
        let high_chunk_idx: u32 = 68_664;
        let mut wire_buf = BytesMut::new();
        encode_binary_chunk_v2_into(
            &mut wire_buf,
            "tx-multi-gib-v2",
            "file-4_5gib",
            high_chunk_idx,
            high_offset,
            &digest_raw,
            true,
            true,
            sample_payload,
        )
        .unwrap();
        assert_eq!(wire_buf[0], 0xB2);
        assert_eq!(wire_buf[1], 0x03);
        let decoded = decode_binary_chunk_v2(wire_buf).unwrap();
        assert_eq!(decoded.transfer_id, "tx-multi-gib-v2");
        assert_eq!(decoded.file_id, "file-4_5gib");
        assert_eq!(decoded.chunk_index, high_chunk_idx);
        assert_eq!(decoded.offset_bytes, high_offset);
        assert_eq!(decoded.blake3_hash, digest_raw);
        assert!(decoded.compressed);
        assert!(decoded.is_deflate);
        assert_eq!(&decoded.payload[..], sample_payload);

        // 2. Verify streaming ZIP64 headers, 24-byte `0x08074b50` data descriptors, and >4 GiB Central Directory + EOCD
        //    written both to `tokio::io::sink()` and to an inspectable byte buffer.
        let local_hdr = encode_zip64_streaming_local_header("Videos/4k_master.mov").unwrap();
        assert_eq!(&local_hdr[0..4], &0x0403_4b50u32.to_le_bytes());
        assert_eq!(
            u16::from_le_bytes([local_hdr[6], local_hdr[7]]),
            ZIP_STREAM_GP_FLAGS
        );
        assert_eq!(u16::from_le_bytes([local_hdr[8], local_hdr[9]]), 0); // STORE method = 0

        let dd = encode_zip64_data_descriptor(0xCAFE_BABE, multi_gib_size);
        assert_eq!(&dd[0..4], &0x0807_4b50u32.to_le_bytes());
        assert_eq!(u32::from_le_bytes(dd[4..8].try_into().unwrap()), 0xCAFE_BABE);
        assert_eq!(
            u64::from_le_bytes(dd[8..16].try_into().unwrap()),
            multi_gib_size
        );
        assert_eq!(
            u64::from_le_bytes(dd[16..24].try_into().unwrap()),
            multi_gib_size
        );

        let huge_entries = vec![
            Zip64CentralEntry {
                name: b"Videos/part1.mov".to_vec(),
                crc32: 0x1122_3344,
                size: multi_gib_size,
                offset: 0,
            },
            Zip64CentralEntry {
                name: b"Videos/part2.mov".to_vec(),
                crc32: 0x5566_7788,
                size: multi_gib_size,
                offset: multi_gib_size + 74,
            },
        ];
        let cd_start_offset: u64 = (multi_gib_size + 74) * 2;
        let mut sink = tokio::io::sink();
        let total_sink_len =
            write_zip64_central_directory_and_eocd(&mut sink, &huge_entries, cd_start_offset)
                .await
                .unwrap();
        assert!(total_sink_len > 9_000_000_000);

        let mut cd_bytes = Vec::new();
        let total_vec_len =
            write_zip64_central_directory_and_eocd(&mut cd_bytes, &huge_entries, cd_start_offset)
                .await
                .unwrap();
        assert_eq!(total_vec_len, total_sink_len);
        // Verify ZIP64 EOCD records exact 64-bit cd_offset (> 9 GB)
        let z64_eocd = &cd_bytes[cd_bytes.len() - 98..cd_bytes.len() - 42];
        assert_eq!(&z64_eocd[0..4], &0x0606_4b50u32.to_le_bytes());
        let recorded_cd_offset = u64::from_le_bytes(z64_eocd[48..56].try_into().unwrap());
        assert_eq!(recorded_cd_offset, cd_start_offset);

        // 3. Stream real files to `tokio::io::sink()` via `stream_store_zip64` with zero temp files.
        let temp_root =
            std::env::temp_dir().join(format!("nexsend_sparse_z64_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();
        let real_member = temp_root.join("sample.bin");
        tokio::fs::write(&real_member, vec![0xABu8; 128 * 1024])
            .await
            .unwrap();
        let mut zip_sink = tokio::io::sink();
        let streamed_bytes = stream_store_zip64(
            &mut zip_sink,
            &[("Folder/sample.bin".to_string(), real_member.clone())],
            None,
        )
        .await
        .unwrap();
        assert!(streamed_bytes > 128 * 1024);

        // 4. Allocate a sparse 4.5 GB (`4_500_000_000` bytes) file in `temp_dir` via `std::fs::File::set_len`
        //    (marking `FSCTL_SET_SPARSE` on Windows so NTFS allocates zero intermediate blocks, and skipping
        //    gracefully only if the host filesystem refuses 4.5 GB sparse allocation).
        let sparse_path = temp_root.join("sparse_4_5_gb.bin");
        let sparse_alloc = std::fs::OpenOptions::new()
            .create(true)
            .truncate(true)
            .read(true)
            .write(true)
            .open(&sparse_path)
            .and_then(|f| {
                #[cfg(windows)]
                {
                    use std::os::windows::io::AsRawHandle;
                    const FSCTL_SET_SPARSE: u32 = 0x0009_00C4;
                    extern "system" {
                        fn DeviceIoControl(
                            hDevice: *mut std::ffi::c_void,
                            dwIoControlCode: u32,
                            lpInBuffer: *const std::ffi::c_void,
                            nInBufferSize: u32,
                            lpOutBuffer: *mut std::ffi::c_void,
                            nOutBufferSize: u32,
                            lpBytesReturned: *mut u32,
                            lpOverlapped: *mut std::ffi::c_void,
                        ) -> i32;
                    }
                    let mut bytes_ret = 0u32;
                    // SAFETY: `f.as_raw_handle()` is a valid open file handle owned by `f`, and
                    // `FSCTL_SET_SPARSE` takes null input/output buffers with synchronous `bytes_ret`.
                    let ok = unsafe {
                        DeviceIoControl(
                            f.as_raw_handle(),
                            FSCTL_SET_SPARSE,
                            std::ptr::null(),
                            0,
                            std::ptr::null_mut(),
                            0,
                            &mut bytes_ret,
                            std::ptr::null_mut(),
                        )
                    };
                    if ok == 0 {
                        return Err(std::io::Error::last_os_error());
                    }
                }
                f.set_len(multi_gib_size)
            });
        if sparse_alloc.is_ok() {
            let meta = tokio::fs::metadata(&sparse_path).await.unwrap();
            assert_eq!(meta.len(), multi_gib_size);

            let est = estimate_zip_bytes(&[("sparse_4_5_gb.bin".to_string(), sparse_path.clone())])
                .await;
            assert!(est > multi_gib_size);

            let mut f = tokio::fs::OpenOptions::new()
                .read(true)
                .write(true)
                .open(&sparse_path)
                .await
                .unwrap();
            let tail_marker = [0x5Au8; 4096];
            f.seek(std::io::SeekFrom::Start(high_offset)).await.unwrap();
            f.write_all(&tail_marker).await.unwrap();
            f.flush().await.unwrap();

            let mut verify_buf = [0u8; 4096];
            f.seek(std::io::SeekFrom::Start(high_offset)).await.unwrap();
            f.read_exact(&mut verify_buf).await.unwrap();
            assert_eq!(verify_buf, tail_marker);
            drop(f);
            let _ = tokio::fs::remove_file(&sparse_path).await;
        }

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
        assert!(
            started.elapsed().as_secs_f64() < 2.0,
            "sparse >4 GiB offset & ZIP64 streaming test must complete in < 2s"
        );
    }

    #[tokio::test]
    async fn test_binary_chunk_v2_deflate_fault_injection_and_subset_accept() {
        use crate::compression::{
            compress_if_beneficial_v2, decompress_chunk, DEFLATE_MAGIC_HEADER,
        };
        use crate::discovery::parse_pairing_uri;
        use crate::net_transport::{
            receive_stream_over_lan, send_files_over_lan, EncryptedPeerChannel, OutgoingFileSpec,
            ReceivedWireFrame,
        };
        use crate::net_web_share::BrowserShareHttpServer;
        use crate::protocol::{
            capabilities, ProtocolFrame, TransferControlAction, NEXSEND_PROTOCOL_VERSION,
        };
        use crate::queue::QueuedTransferJob;
        use crate::resume_journal::sweep_stale_temp_files;
        use crate::settings::{AppSettings, QuickSaveMode};
        use crate::transfer::{TransferContentKind, TransferStatus};
        use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
        use flate2::{write::DeflateEncoder, Compression};
        use std::collections::BTreeMap;
        use std::io::Write as _;
        use std::net::SocketAddr;
        use std::time::{Duration, SystemTime};
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::{TcpListener, TcpStream};

        let temp_root =
            std::env::temp_dir().join(format!("nexsend_s7_chaos_{}", rand::random::<u32>()));
        let src_dir = temp_root.join("src");
        let default_dst = temp_root.join("default_dst");
        let custom_dst = temp_root.join("custom_override_dst");
        let web_dl_dir = temp_root.join("web_dl");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&default_dst).await.unwrap();
        tokio::fs::create_dir_all(&web_dl_dir).await.unwrap();

        // --- 1. Adaptive DEFLATE (`NXDF`) roundtrip + decompression bomb rejection ---
        let repetitive_json = br#"{"event":"transfer_progress","speed_mbps":942.5,"verified":true}"#.repeat(512);
        let (compressed_wire, was_compressed) =
            compress_if_beneficial_v2(&repetitive_json, true, true);
        assert!(was_compressed);
        assert!(compressed_wire.starts_with(DEFLATE_MAGIC_HEADER));
        assert!(compressed_wire.len() < repetitive_json.len() / 4);
        let roundtrip = decompress_chunk(&compressed_wire, true).unwrap();
        assert_eq!(&roundtrip[..], &repetitive_json[..]);

        // Bomb guard A: header claims 32 MiB (> 16 MiB cap)
        let mut fake_32m = Vec::from(DEFLATE_MAGIC_HEADER.as_slice());
        fake_32m.extend_from_slice(&(32u32 * 1024 * 1024).to_be_bytes());
        fake_32m.extend_from_slice(&[0u8; 16]);
        assert!(decompress_chunk(&fake_32m, true).is_err());

        // Bomb guard B: header claims 256 bytes, but DEFLATE payload expands to 4096 bytes
        let mut enc = DeflateEncoder::new(Vec::new(), Compression::fast());
        enc.write_all(&[b'Z'; 4096]).unwrap();
        let raw_deflate = enc.finish().unwrap();
        let mut lying_hdr = Vec::from(DEFLATE_MAGIC_HEADER.as_slice());
        lying_hdr.extend_from_slice(&256u32.to_be_bytes());
        lying_hdr.extend_from_slice(&raw_deflate);
        assert!(decompress_chunk(&lying_hdr, true).is_err());

        // --- 2. Binary Chunk v2 + DEFLATE + Thumbnails + Subset + Override Dir ---
        let tiny_png_path = src_dir.join("preview_icon.png");
        let tiny_png_bytes = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8];
        tokio::fs::write(&tiny_png_path, &tiny_png_bytes).await.unwrap();

        let doc_json_path = src_dir.join("telemetry_dump.json");
        tokio::fs::write(&doc_json_path, &repetitive_json).await.unwrap();

        let skipped_path = src_dir.join("unwanted_large.bin");
        tokio::fs::write(&skipped_path, vec![0x77u8; 24 * 1024])
            .await
            .unwrap();

        let sender = NexSendCore::new(
            AppSettings {
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.10.20",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::Off,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "192.168.10.21",
            None,
        );

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let rx_addr = listener.local_addr().unwrap();
        let mut rx_events = receiver.subscribe_events();
        let rx_core_task = receiver.clone();
        let default_dst_clone = default_dst.clone();
        let recv_handle = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            receive_stream_over_lan(&rx_core_task, stream, &default_dst_clone, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });

        let rx_approver = receiver.clone();
        let custom_dst_str = custom_dst.to_string_lossy().to_string();
        let approve_handle = tokio::spawn(async move {
            while let Ok(ev) = rx_events.recv().await {
                if let CoreEvent::IncomingTransferRequest {
                    transfer_id, items, ..
                } = ev
                {
                    assert_eq!(items.len(), 3);
                    let png_item = items.iter().find(|i| i.file_id == "f-png").unwrap();
                    assert!(
                        png_item.thumbnail_base64.is_some(),
                        "small <=24 KiB PNG must auto-populate thumbnail_base64"
                    );
                    rx_approver
                        .dispatch(
                            CoreCommand::RespondToIncomingTransferWithOptions {
                                transfer_id,
                                decision: ReceiverDecisionChoice::Accept,
                                override_save_dir: Some(custom_dst_str.clone()),
                                accepted_file_ids: Some(vec![
                                    "f-png".to_string(),
                                    "f-json".to_string(),
                                ]),
                            },
                            2_000,
                        )
                        .unwrap();
                    break;
                }
            }
        });

        let subset_specs = vec![
            OutgoingFileSpec {
                file_id: "f-png".to_string(),
                relative_path: "preview_icon.png".to_string(),
                local_disk_path: tiny_png_path.clone(),
                mime_type: "image/png".to_string(),
                content_kind: TransferContentKind::PhotoOrVideo,
            },
            OutgoingFileSpec {
                file_id: "f-json".to_string(),
                relative_path: "telemetry_dump.json".to_string(),
                local_disk_path: doc_json_path.clone(),
                mime_type: "application/json".to_string(),
                content_kind: TransferContentKind::File,
            },
            OutgoingFileSpec {
                file_id: "f-skip".to_string(),
                relative_path: "unwanted_large.bin".to_string(),
                local_disk_path: skipped_path.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            },
        ];

        let sent_subset =
            send_files_over_lan(&sender, rx_addr, "tx-subset-v2", &subset_specs, 8192)
                .await
                .unwrap();
        approve_handle.await.unwrap();
        let rx_completed = recv_handle.await.unwrap();

        let expected_subset_bytes = (tiny_png_bytes.len() + repetitive_json.len()) as u64;
        assert_eq!(sent_subset.total_bytes, expected_subset_bytes);
        assert_eq!(rx_completed.total_bytes, expected_subset_bytes);
        assert_eq!(rx_completed.saved_files.len(), 2);
        assert_eq!(
            tokio::fs::read(custom_dst.join("preview_icon.png"))
                .await
                .unwrap(),
            tiny_png_bytes
        );
        assert_eq!(
            tokio::fs::read(custom_dst.join("telemetry_dump.json"))
                .await
                .unwrap(),
            repetitive_json
        );
        assert!(!tokio::fs::try_exists(custom_dst.join("unwanted_large.bin"))
            .await
            .unwrap());
        assert!(!tokio::fs::try_exists(default_dst.join("preview_icon.png"))
            .await
            .unwrap());

        // --- 3. Non-blocking per-file pause defers paused file while unpaused file finishes first ---
        let receiver_auto = NexSendCore::new(
            AppSettings {
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let pause_dst = temp_root.join("pause_dst");
        tokio::fs::create_dir_all(&pause_dst).await.unwrap();
        let listener_p = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr_p = listener_p.local_addr().unwrap();

        // Pre-register transfer on sender and pause ONLY `f-deferred` BEFORE `f-unpaused` runs
        sender.register_outgoing_transfer(
            "tx-perf13",
            &receiver_auto.local_identity().profile,
            crate::transport::TransportKind::Lan,
            vec![],
            3_000,
        );
        sender
            .dispatch(
                CoreCommand::ControlTransfer {
                    transfer_id: "tx-perf13".to_string(),
                    action: TransferControlAction::Pause {
                        file_id: Some("f-deferred".to_string()),
                    },
                },
                3_001,
            )
            .unwrap();

        let mut sx_ev = sender.subscribe_events();
        let sx_resumer = sender.clone();
        let resume_watcher = tokio::spawn(async move {
            while let Ok(ev) = sx_ev.recv().await {
                if let CoreEvent::TransferProgressUpdated { progress } = ev {
                    if progress.transfer_id == "tx-perf13" {
                        let fast_done = progress
                            .items
                            .iter()
                            .find(|i| i.file_id == "f-unpaused")
                            .is_some_and(|i| i.bytes_transferred == i.total_bytes && i.total_bytes > 0);
                        let deferred_zero = progress
                            .items
                            .iter()
                            .find(|i| i.file_id == "f-deferred")
                            .is_some_and(|i| i.bytes_transferred == 0);
                        if fast_done && deferred_zero {
                            sx_resumer
                                .dispatch(
                                    CoreCommand::ControlTransfer {
                                        transfer_id: "tx-perf13".to_string(),
                                        action: TransferControlAction::Resume {
                                            file_id: Some("f-deferred".to_string()),
                                        },
                                    },
                                    3_050,
                                )
                                .unwrap();
                            return true;
                        }
                    }
                }
            }
            false
        });

        let rx_auto_c = receiver_auto.clone();
        let pause_dst_c = pause_dst.clone();
        let rx_p_task = tokio::spawn(async move {
            let (stream, _) = listener_p.accept().await.unwrap();
            receive_stream_over_lan(&rx_auto_c, stream, &pause_dst_c, BTreeMap::new())
                .await
                .unwrap()
                .unwrap()
        });

        let perf13_specs = vec![
            OutgoingFileSpec {
                file_id: "f-deferred".to_string(),
                relative_path: "deferred_first.bin".to_string(),
                local_disk_path: skipped_path.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            },
            OutgoingFileSpec {
                file_id: "f-unpaused".to_string(),
                relative_path: "fast_second.json".to_string(),
                local_disk_path: doc_json_path.clone(),
                mime_type: "application/json".to_string(),
                content_kind: TransferContentKind::File,
            },
        ];
        send_files_over_lan(&sender, addr_p, "tx-perf13", &perf13_specs, 8192)
            .await
            .unwrap();
        assert!(
            resume_watcher.await.unwrap(),
            "unpaused second file must finish before paused first file is resumed"
        );
        let rx_p_done = rx_p_task.await.unwrap();
        assert_eq!(rx_p_done.saved_files.len(), 2);

        // --- 4. Chaos Fault Injection: Corrupted BinaryChunk NACK (`verified_ok: false`) & Automatic Retry ---
        let fault_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let fault_addr = fault_listener.local_addr().unwrap();
        let chaos_peer_id = LocalDeviceIdentity::generate(
            "ChaosResponder",
            "server",
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
        );
        let chaos_task = tokio::spawn(async move {
            let (stream, _) = fault_listener.accept().await.unwrap();
            let mut ch = EncryptedPeerChannel::handshake(stream, &chaos_peer_id, false)
                .await
                .unwrap();
            let ProtocolFrame::Hello { nonce_hex, .. } = ch.recv_frame().await.unwrap() else {
                panic!("expected Hello");
            };
            let msg = format!(
                "NEXSEND-HELLOACK-V2:{}:{}:{}:{:?}:{:?}:{}:{nonce_hex}",
                chaos_peer_id.profile.device_id,
                chaos_peer_id.profile.display_name,
                chaos_peer_id.profile.avatar_icon,
                chaos_peer_id.profile.form_factor,
                chaos_peer_id.profile.platform,
                chaos_peer_id.profile.public_key_hex,
            );
            let ack_sig = hex::encode(chaos_peer_id.sign(msg.as_bytes()));
            ch.send_frame(&ProtocolFrame::HelloAck {
                selected_version: NEXSEND_PROTOCOL_VERSION,
                profile: chaos_peer_id.profile.clone(),
                agreed_capabilities: vec![
                    capabilities::CHUNK_BLAKE3.to_string(),
                    capabilities::BINARY_CHUNK_V2.to_string(),
                    capabilities::DEFLATE_V1.to_string(),
                ],
                endpoints: vec![],
                requires_sas_confirmation: false,
                signature_hex: ack_sig,
            })
            .await
            .unwrap();

            let ProtocolFrame::TransferOffer { transfer_id, .. } = ch.recv_frame().await.unwrap()
            else {
                panic!("expected TransferOffer");
            };
            ch.send_frame(&ProtocolFrame::TransferDecision {
                transfer_id: transfer_id.clone(),
                choice: ReceiverDecisionChoice::Accept,
                completed_chunks_by_file: BTreeMap::new(),
                decline_reason: None,
                accepted_file_ids: None,
            })
            .await
            .unwrap();

            // Expect raw `0xB2` BinaryChunk on wire with DEFLATE compression active!
            let mut injected_fault = false;
            let mut binary_chunks_seen = 0usize;
            loop {
                match ch
                    .recv_wire_frame_with_timeout(Duration::from_secs(10))
                    .await
                    .unwrap()
                {
                    ReceivedWireFrame::BinaryChunk(bin) => {
                        binary_chunks_seen += 1;
                        assert!(bin.compressed && bin.is_deflate);
                        if !injected_fault && bin.chunk_index == 0 {
                            injected_fault = true;
                            ch.send_frame(&ProtocolFrame::ChunkAck {
                                transfer_id: bin.transfer_id,
                                file_id: bin.file_id,
                                chunk_index: 0,
                                verified_ok: false,
                            })
                            .await
                            .unwrap();
                        } else {
                            let dec = decompress_chunk(&bin.payload, bin.compressed).unwrap();
                            assert_eq!(blake3::hash(&dec).as_bytes(), &bin.blake3_hash);
                            ch.send_frame(&ProtocolFrame::ChunkAck {
                                transfer_id: bin.transfer_id,
                                file_id: bin.file_id,
                                chunk_index: bin.chunk_index,
                                verified_ok: true,
                            })
                            .await
                            .unwrap();
                        }
                    }
                    ReceivedWireFrame::Control(ProtocolFrame::TransferComplete { transfer_id }) => {
                        ch.send_frame(&ProtocolFrame::TransferVerified {
                            transfer_id,
                            all_files_verified: true,
                            summary_message: "Verified after fault recovery".to_string(),
                        })
                        .await
                        .unwrap();
                        break;
                    }
                    other => panic!("unexpected frame in chaos test: {other:?}"),
                }
            }
            assert!(injected_fault);
            assert!(
                binary_chunks_seen >= 2,
                "sender must retransmit corrupted binary-chunk-v2 chunk"
            );
        });

        send_files_over_lan(
            &sender,
            fault_addr,
            "tx-chaos-retry",
            &[OutgoingFileSpec {
                file_id: "f-chaos".to_string(),
                relative_path: "telemetry_dump.json".to_string(),
                local_disk_path: doc_json_path.clone(),
                mime_type: "application/json".to_string(),
                content_kind: TransferContentKind::File,
            }],
            64 * 1024,
        )
        .await
        .unwrap();
        chaos_task.await.unwrap();

        // --- 5. Smart QR + `prepare-upload` + Chunked ZIP64 + `Range` Lease ---
        let web_core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.50.10",
            None,
        );
        web_core
            .dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Running,
                },
                4_000,
            )
            .unwrap();
        web_core
            .dispatch(
                CoreCommand::SetBrowserShareRequireVisitorApproval {
                    require_approval: false,
                },
                4_000,
            )
            .unwrap();
        web_core
            .dispatch(
                CoreCommand::SetBrowserShareRequireApproval {
                    require_approval: true,
                },
                4_000,
            )
            .unwrap();
        web_core
            .dispatch(
                CoreCommand::SetLargeFileLinkOptions {
                    expiry: "one-time".to_string(),
                    password_enabled: false,
                    password: String::new(),
                },
                4_000,
            )
            .unwrap();
        web_core
            .dispatch(
                CoreCommand::AddBrowserSharedItem {
                    item: BrowserSharedItem {
                        item_id: "web-item-1".to_string(),
                        display_name: "preview_icon.png".to_string(),
                        local_path: tiny_png_path.to_string_lossy().to_string(),
                        size_bytes: tiny_png_bytes.len() as u64,
                        mime_type: "image/png".to_string(),
                        is_folder: false,
                    },
                },
                4_001,
            )
            .unwrap();
        web_core
            .dispatch(
                CoreCommand::AddBrowserSharedItem {
                    item: BrowserSharedItem {
                        item_id: "web-item-2".to_string(),
                        display_name: "telemetry_dump.json".to_string(),
                        local_path: doc_json_path.to_string_lossy().to_string(),
                        size_bytes: repetitive_json.len() as u64,
                        mime_type: "application/json".to_string(),
                        is_folder: false,
                    },
                },
                4_002,
            )
            .unwrap();

        let web_snap = web_core.state_snapshot(4_003);
        assert_eq!(web_snap.browser_share.url, "http://192.168.50.10:53320");
        assert_eq!(
            web_snap.browser_share.qr_payload,
            "http://192.168.50.10:53320"
        );
        let decoded_pair = parse_pairing_uri(&web_snap.local_pairing_uri, 4_003)
            .expect("dedicated local_pairing_uri must decode as nexsend://pair URI");
        assert_eq!(
            decoded_pair.device_id.as_deref(),
            Some(web_core.local_identity().profile.device_id.as_str())
        );
        // Legacy `#nexsend-pair=` fragment parser remains backwards-compatible
        let encoded_legacy_uri: String = web_snap
            .local_pairing_uri
            .bytes()
            .map(|b| match b {
                b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                    (b as char).to_string()
                }
                _ => format!("%{b:02X}"),
            })
            .collect();
        let legacy_dual = format!("http://192.168.50.10:53320/#nexsend-pair={encoded_legacy_uri}");
        assert!(parse_pairing_uri(&legacy_dual, 4_003).is_ok());

        let web_srv = BrowserShareHttpServer::bind(
            "127.0.0.1:0".parse::<SocketAddr>().unwrap(),
            web_dl_dir.clone(),
        )
        .await
        .unwrap();
        let web_addr = web_srv.local_addr().unwrap();

        async fn raw_web_req(
            srv: &BrowserShareHttpServer,
            core: &NexSendCore,
            addr: SocketAddr,
            req: Vec<u8>,
        ) -> Vec<u8> {
            let c = core.clone();
            let client = tokio::spawn(async move {
                let mut s = TcpStream::connect(addr).await.unwrap();
                s.write_all(&req).await.unwrap();
                let mut out = Vec::new();
                s.read_to_end(&mut out).await.unwrap();
                out
            });
            srv.accept_and_serve_once(&c).await.unwrap();
            client.await.unwrap()
        }

        // Obtain session cookie via `/api/v1/info`
        let info_raw = raw_web_req(
            &web_srv,
            &web_core,
            web_addr,
            b"GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n".to_vec(),
        )
        .await;
        let info_str = String::from_utf8_lossy(&info_raw);
        let sid_cookie = info_str
            .lines()
            .find_map(|l| {
                let lower = l.to_ascii_lowercase();
                lower
                    .starts_with("set-cookie:")
                    .then(|| l.split(':').nth(1).unwrap().split(';').next().unwrap().trim().to_string())
            })
            .expect("expected nexsend_sid Set-Cookie");

        // Chunked streaming ZIP64 download (`Transfer-Encoding: chunked`)
        let zip_raw = raw_web_req(
            &web_srv,
            &web_core,
            web_addr,
            format!(
                "GET /api/v1/download-all.zip HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_cookie}\r\n\r\n"
            )
            .into_bytes(),
        )
        .await;
        let zip_hdr_end = zip_raw
            .windows(4)
            .position(|w| w == b"\r\n\r\n")
            .unwrap();
        let zip_hdr = String::from_utf8_lossy(&zip_raw[..zip_hdr_end]).to_ascii_lowercase();
        assert!(zip_hdr.contains("200 ok"));
        assert!(zip_hdr.contains("transfer-encoding: chunked"));
        assert!(zip_raw[zip_hdr_end + 4..]
            .windows(4)
            .any(|w| w == 0x0403_4b50u32.to_le_bytes()));
        assert!(zip_raw[zip_hdr_end + 4..]
            .windows(4)
            .any(|w| w == 0x0807_4b50u32.to_le_bytes()));

        // Re-arm `"one-time"` mode to test Safari/Chrome `Range: bytes=0-1` probe + full GET lease
        web_core
            .dispatch(
                CoreCommand::SetLargeFileLinkOptions {
                    expiry: "one-time".to_string(),
                    password_enabled: false,
                    password: String::new(),
                },
                4_010,
            )
            .unwrap();
        let probe_resp = raw_web_req(
            &web_srv,
            &web_core,
            web_addr,
            format!(
                "GET /api/v1/download/web-item-1 HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_cookie}\r\nRange: bytes=0-1\r\n\r\n"
            )
            .into_bytes(),
        )
        .await;
        assert!(String::from_utf8_lossy(&probe_resp).starts_with("HTTP/1.1 206 Partial Content"));

        // Follow-up full GET from SAME `sid_cookie` succeeds within lease!
        let full_resp = raw_web_req(
            &web_srv,
            &web_core,
            web_addr,
            format!(
                "GET /api/v1/download/web-item-1 HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_cookie}\r\n\r\n"
            )
            .into_bytes(),
        )
        .await;
        assert!(String::from_utf8_lossy(&full_resp).starts_with("HTTP/1.1 200 OK"));

        // Different visitor without that lease gets `410 Gone`!
        let second_visitor_resp = raw_web_req(
            &web_srv,
            &web_core,
            web_addr,
            b"GET /api/v1/download/web-item-1 HTTP/1.1\r\nHost: localhost\r\n\r\n".to_vec(),
        )
        .await;
        assert!(String::from_utf8_lossy(&second_visitor_resp).starts_with("HTTP/1.1 410 Gone"));

        // Re-arm to `"unlimited"` and test `POST /api/v1/prepare-upload` batch token
        web_core
            .dispatch(
                CoreCommand::SetLargeFileLinkOptions {
                    expiry: "unlimited".to_string(),
                    password_enabled: false,
                    password: String::new(),
                },
                4_020,
            )
            .unwrap();
        let mut web_ev = web_core.subscribe_events();
        let web_approver = web_core.clone();
        let batch_approve_task = tokio::spawn(async move {
            let mut prompts = 0usize;
            while let Ok(ev) = web_ev.recv().await {
                if let CoreEvent::BrowserUploadApprovalRequested { request } = ev {
                    prompts += 1;
                    web_approver
                        .dispatch(
                            CoreCommand::RespondToBrowserUpload {
                                request_id: request.request_id,
                                approve: true,
                                trust_session: false,
                            },
                            4_025,
                        )
                        .unwrap();
                    break;
                }
            }
            prompts
        });

        let prep_body = r#"{"files":[{"name":"Trip/a.txt","size":5},{"name":"Trip/b.txt","size":6}],"total_bytes":11}"#;
        let prep_req = format!(
            "POST /api/v1/prepare-upload HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_cookie}\r\nX-NexSend-Requested-With: nexsend-web\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{prep_body}",
            prep_body.len()
        );
        let prep_raw = raw_web_req(&web_srv, &web_core, web_addr, prep_req.into_bytes()).await;
        let prep_str = String::from_utf8_lossy(&prep_raw);
        assert!(prep_str.starts_with("HTTP/1.1 200 OK"));
        assert_eq!(batch_approve_task.await.unwrap(), 1);
        let prep_json: serde_json::Value =
            serde_json::from_str(prep_str.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        let upload_tok = prep_json["upload_token"].as_str().unwrap();

        // Both files upload using `X-NexSend-Upload-Token` WITHOUT triggering another approval prompt!
        for (name, body) in [("Trip/a.txt", "hello"), ("Trip/b.txt", "world!")] {
            let up_req = format!(
                "POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nCookie: {sid_cookie}\r\nX-NexSend-Requested-With: nexsend-web\r\nX-NexSend-Upload-Token: {upload_tok}\r\nX-NexSend-Filename: {name}\r\nContent-Length: {}\r\n\r\n{body}",
                body.len()
            );
            let up_raw = raw_web_req(&web_srv, &web_core, web_addr, up_req.into_bytes()).await;
            assert!(String::from_utf8_lossy(&up_raw).starts_with("HTTP/1.1 200 OK"));
        }

        // --- 6. (`ReorderQueuedTransfer` + `finish_job`), (Failed History), & (`sweep_stale_temp_files`) ---
        sender.register_outgoing_transfer(
            "tx-chaos-failed-drop",
            &receiver_auto.local_identity().profile,
            crate::transport::TransportKind::Lan,
            vec![],
            4_999,
        );
        sender.fail_transfer("tx-chaos-failed-drop", "Simulated link drop");
        let sender_hist = sender.state_snapshot(5_000).history;
        assert!(sender_hist.iter().any(|h| h.transfer_id == "tx-chaos-failed-drop"
            && matches!(h.status, TransferStatus::Failed { .. })));

        let mut sched = crate::queue::TransferQueueScheduler::new(1, 1);
        for qid in ["q-active", "q-second", "q-third"] {
            sched.enqueue(QueuedTransferJob {
                transfer_id: qid.to_string(),
                fanout_batch_id: None,
                target_device_id: "peer-q".to_string(),
                target_display_name: "QueuePeer".to_string(),
                transport: crate::transport::TransportKind::Lan,
                items: vec![],
                total_bytes: 100,
                status: TransferStatus::Queued,
            });
        }
        assert!(sched.reorder_job("q-third", true).0);
        assert_eq!(sched.jobs()[1].transfer_id, "q-third");
        let promoted = sched.finish_job("q-active", TransferStatus::Completed);
        assert_eq!(promoted, vec!["q-third".to_string()]);
        assert_eq!(
            sched.jobs().len(),
            2,
            "finish_job must evict completed jobs so queue never leaks"
        );

        let stale_part = web_dl_dir.join("stale_video.mp4.nexsend.oldtx.part");
        let fresh_part = web_dl_dir.join("fresh_video.mp4.nexsend.newtx.part");
        std::fs::write(&stale_part, b"stale").unwrap();
        std::fs::write(&fresh_part, b"fresh").unwrap();
        let eight_days_ago = SystemTime::now() - Duration::from_secs(8 * 86_400);
        std::fs::OpenOptions::new()
            .write(true)
            .open(&stale_part)
            .unwrap()
            .set_modified(eight_days_ago)
            .unwrap();
        let swept = sweep_stale_temp_files(&web_dl_dir, Duration::from_secs(7 * 86_400)).await;
        assert!(swept >= 1);
        assert!(!stale_part.exists());
        assert!(fresh_part.exists());

        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[test]
    fn test_boundary_json_contract_commands_and_events() {
        let cmds = vec![
            (
                CoreCommand::SetClipboardSyncEnabled { enabled: true },
                "set_clipboard_sync_enabled",
            ),
            (
                CoreCommand::PushClipboardToMyDevices {
                    text_content: "copied token".to_string(),
                },
                "push_clipboard_to_my_devices",
            ),
            (
                CoreCommand::SyncFolderDelta {
                    target_device_id: "AABBCCDDEEFF0011".to_string(),
                    folder_path: "/tmp/project".to_string(),
                },
                "sync_folder_delta",
            ),
            (
                CoreCommand::QueueForOfflinePeer {
                    target_device_id: "AABBCCDDEEFF0011".to_string(),
                    paths: vec!["b.bin".to_string()],
                },
                "queue_for_offline_peer",
            ),
        ];

        for (cmd, expected_tag) in cmds {
            let json = serde_json::to_string(&cmd).unwrap();
            let val: serde_json::Value = serde_json::from_str(&json).unwrap();
            assert_eq!(val["command"], expected_tag);
            let roundtrip: CoreCommand = serde_json::from_str(&json).unwrap();
            assert_eq!(roundtrip, cmd);
        }

        let ev = CoreEvent::ClipboardSynced {
            sender_id: "1122334455667788".to_string(),
            sender_name: "Pixel 9".to_string(),
            text_content: "hello clipboard".to_string(),
        };
        let ev_json = serde_json::to_string(&ev).unwrap();
        let ev_val: serde_json::Value = serde_json::from_str(&ev_json).unwrap();
        assert_eq!(ev_val["event"], "clipboard_synced");
        let ev_rt: CoreEvent = serde_json::from_str(&ev_json).unwrap();
        assert_eq!(ev_rt, ev);
    }

    #[tokio::test]
    async fn test_cross_network_relay_mydevice_presence() {
        use crate::relay_net::RelayServer;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::QuickSaveMode;
        use crate::transport::TransportKind;
        use std::time::Duration;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_relay_e2e_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let rt_b_dst = temp_root.join("rt_b_dst");
        tokio::fs::create_dir_all(&rt_b_dst).await.unwrap();

        let relay = RelayServer::bind("127.0.0.1:0".parse().unwrap())
            .await
            .unwrap();
        let relay_addr = relay.local_addr();
        let relay_handle = relay.spawn();

        // `PresenceRegister` / `PresenceConnect` for paired `MyDevice` peers across networks (`enable_lan_wifi: false`)
        let mydev_a = NexSendCore::new(
            AppSettings {
                device_name: "MyPhone-A".to_string(),
                enable_lan_wifi: false,
                enable_internet_relay_opt_in: true,
                relay_server_url: relay_addr.to_string(),
                quick_save_mode: QuickSaveMode::Favorites,
                auto_accept_my_devices: true,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let mydev_b = NexSendCore::new(
            AppSettings {
                device_name: "MyDesktop-B".to_string(),
                enable_lan_wifi: false,
                enable_internet_relay_opt_in: true,
                relay_server_url: relay_addr.to_string(),
                quick_save_mode: QuickSaveMode::Favorites,
                auto_accept_my_devices: true,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let prof_a = mydev_a.local_identity().profile;
        let prof_b = mydev_b.local_identity().profile;
        mydev_a.verify_and_pin_peer_identity(&prof_b, 1_000).unwrap();
        mydev_b.verify_and_pin_peer_identity(&prof_a, 1_000).unwrap();
        mydev_a
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: prof_b.device_id.clone(),
                    trust_level: TrustLevel::MyDevice,
                },
                1_000,
            )
            .unwrap();
        mydev_b
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: prof_a.device_id.clone(),
                    trust_level: TrustLevel::MyDevice,
                },
                1_000,
            )
            .unwrap();

        let mut b_events = mydev_b.subscribe_events();
        let rt_a = NexSendRuntime::start(
            mydev_a.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("rt_a_dst"),
                heartbeat_interval: Duration::from_millis(250),
            },
        )
        .await
        .unwrap();
        let rt_b = NexSendRuntime::start(
            mydev_b.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: rt_b_dst.clone(),
                heartbeat_interval: Duration::from_millis(250),
            },
        )
        .await
        .unwrap();

        let discover_deadline = tokio::time::Instant::now() + Duration::from_secs(6);
        let mut discovered_via_relay = false;
        while tokio::time::Instant::now() < discover_deadline {
            let peers = mydev_a.state_snapshot(2_000).nearby_devices;
            if let Some(p) = peers.iter().find(|d| d.profile.device_id == prof_b.device_id) {
                if p.best_transport == Some(TransportKind::Relay) {
                    discovered_via_relay = true;
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        assert!(
            discovered_via_relay,
            "MyDevice peer must appear online with TransportKind::Relay across networks"
        );

        mydev_a
            .dispatch(
                CoreCommand::SendTextSnippet {
                    target_device_ids: vec![prof_b.device_id.clone()],
                    text_content: "Relayed E2EE note!".to_string(),
                },
                3_000,
            )
            .unwrap();

        let mut got_relayed_text = false;
        let text_deadline = tokio::time::Instant::now() + Duration::from_secs(6);
        while tokio::time::Instant::now() < text_deadline {
            if let Ok(Ok(CoreEvent::IncomingTextReceived { text_content, .. })) =
                tokio::time::timeout(Duration::from_millis(200), b_events.recv()).await
            {
                if text_content == "Relayed E2EE note!" {
                    got_relayed_text = true;
                    break;
                }
            }
        }
        assert!(got_relayed_text, "E2EE text snippet must traverse on-demand relay splice");

        // A device that is not paired with B gets no relay channel, even though it knows B's
        // device id: B drops the request, so the stranger never receives `ChannelSpliced`.
        let stranger = NexSendCore::new(
            AppSettings {
                device_name: "Stranger".to_string(),
                enable_internet_relay_opt_in: true,
                relay_server_url: relay_addr.to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let stranger_attempt = tokio::time::timeout(
            Duration::from_millis(1_500),
            crate::relay_net::connect_peer_via_relay(relay_addr, &stranger, &prof_b.device_id),
        )
        .await;
        assert!(
            !matches!(stranger_attempt, Ok(Ok(_))),
            "an unpaired requester must not be given a relay channel"
        );

        // The same rule, checked directly: the hello must open with the key of the paired
        // record that the rendezvous id points to, and name that record's device.
        let trusted_by_b = mydev_b.state_snapshot(4_000).trusted_devices;
        let hello_from = |core: &NexSendCore, claimed_rendezvous_of: &str| {
            let profile = core.local_identity().profile;
            let secret = blake3::derive_key(
                "NEXSEND-MYDEV-PRESENCE-SECRET-V1",
                format!(
                    "{}:{}",
                    profile.device_id.trim().to_uppercase(),
                    profile.public_key_hex.trim().to_ascii_lowercase()
                )
                .as_bytes(),
            );
            let envelope = crate::rooms_and_relay::RelayEnvelope::seal(
                "hello-test",
                &secret,
                1,
                profile.device_id.as_bytes(),
            )
            .unwrap();
            (
                crate::relay_net::derive_presence_rendezvous_id(claimed_rendezvous_of),
                envelope,
            )
        };
        let (rv_a, hello_a) = hello_from(&mydev_a, &prof_a.device_id);
        assert!(crate::relay_net::relay_channel_request_is_from_paired_device(
            &trusted_by_b,
            &rv_a,
            &hello_a
        ));
        let stranger_id = stranger.local_identity().profile.device_id;
        let (rv_stranger, hello_stranger) = hello_from(&stranger, &stranger_id);
        assert!(!crate::relay_net::relay_channel_request_is_from_paired_device(
            &trusted_by_b,
            &rv_stranger,
            &hello_stranger
        ));
        // A stranger's hello sent under the paired device's rendezvous id is refused as well.
        assert!(!crate::relay_net::relay_channel_request_is_from_paired_device(
            &trusted_by_b,
            &rv_a,
            &hello_stranger
        ));

        rt_a.shutdown().await;
        rt_b.shutdown().await;
        relay_handle.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_e2ee_clipboard_sync_mydevice_only_and_room_manifest_sync() {
        use crate::net_transport::send_clipboard_push_over_lan;
        use crate::radio_coordinator::BleFastBeacon;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::QuickSaveMode;
        use crate::transport::{TransportEndpoint, TransportKind};
        use std::sync::{Arc, Mutex};
        use std::time::Duration;

        #[derive(Default)]
        struct RecordingHardwareAdapter {
            ble_calls: Mutex<Vec<(bool, Vec<u8>)>>,
        }
        impl PlatformHardwareAdapter for RecordingHardwareAdapter {
            fn set_multicast_lock(&self, _enabled: bool) -> CoreResult<()> {
                Ok(())
            }
            fn set_ble_discovery(&self, enabled: bool, payload_bytes: &[u8]) -> CoreResult<()> {
                self.ble_calls
                    .lock()
                    .unwrap()
                    .push((enabled, payload_bytes.to_vec()));
                Ok(())
            }
            fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials> {
                NoopHardwareAdapter.start_local_hotspot()
            }
            fn stop_local_hotspot(&self) -> CoreResult<()> {
                Ok(())
            }
            fn query_available_storage_bytes(&self, path: &str) -> CoreResult<u64> {
                NoopHardwareAdapter.query_available_storage_bytes(path)
            }
        }

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_clip_room_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        tokio::fs::create_dir_all(&temp_root).await.unwrap();

        let hw = Arc::new(RecordingHardwareAdapter::default());
        let core_a = NexSendCore::new(
            AppSettings {
                device_name: "AlphaWorkstation".to_string(),
                enable_clipboard_sync: false,
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                preferred_network_interface: Some("eth-fast".to_string()),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            Some(hw.clone()),
        );
        // Verify 20-byte BleFastBeacon was emitted on startup and decodes cleanly
        {
            let calls = hw.ble_calls.lock().unwrap();
            assert!(!calls.is_empty());
            assert!(calls[0].0);
            assert_eq!(calls[0].1.len(), 20);
            let parsed = BleFastBeacon::from_bytes(&calls[0].1).unwrap();
            assert_eq!(parsed.device_id_hex, core_a.local_identity().profile.device_id);
        }
        // Verify SetVisibilityMode(Hidden) disables BLE beacon advertising
        core_a
            .dispatch(
                CoreCommand::SetVisibilityMode {
                    mode: VisibilityMode::Hidden,
                },
                1_100,
            )
            .unwrap();
        assert!(!hw.ble_calls.lock().unwrap().last().unwrap().0);
        core_a
            .dispatch(
                CoreCommand::SetVisibilityMode {
                    mode: VisibilityMode::Everyone,
                },
                1_200,
            )
            .unwrap();
        assert!(hw.ble_calls.lock().unwrap().last().unwrap().0);

        // Verify preferred_network_interface prioritizes matching interface IP
        core_a
            .dispatch(
                CoreCommand::NotifyNetworkChanged {
                    interfaces: vec![
                        NetworkInterfaceInfo {
                            name: "wlan0".to_string(),
                            ip_address: "192.168.1.20".to_string(),
                            is_loopback: false,
                            is_up: true,
                            is_vpn_or_tunnel: false,
                        },
                        NetworkInterfaceInfo {
                            name: "eth-fast0".to_string(),
                            ip_address: "10.0.0.55".to_string(),
                            is_loopback: false,
                            is_up: true,
                            is_vpn_or_tunnel: false,
                        },
                    ],
                },
                1_250,
            )
            .unwrap();
        assert_eq!(core_a.state_snapshot(1_260).local_ips[0], "10.0.0.55");

        let core_b = NexSendCore::new(
            AppSettings {
                device_name: "BetaPhone".to_string(),
                enable_clipboard_sync: true,
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let core_stranger = NexSendCore::new(
            AppSettings {
                device_name: "UntrustedPeer".to_string(),
                enable_clipboard_sync: true,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Laptop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let rt_a = NexSendRuntime::start(
            core_a.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("dl_a"),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();
        let rt_b = NexSendRuntime::start(
            core_b.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("dl_b"),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();

        let prof_a = core_a.local_identity().profile;
        let prof_b = core_b.local_identity().profile;
        let prof_stranger = core_stranger.local_identity().profile;

        // The running engine forgets devices that were last seen long ago, by the real clock.
        let seen_at = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64;

        // BLE beacon discovery -> TransportManager::should_upgrade to LAN
        let b_beacon = BleFastBeacon {
            version: 1,
            platform: prof_b.platform,
            form_factor: prof_b.form_factor,
            device_id_hex: prof_b.device_id.clone(),
            supports_lan: true,
            supports_wifi_direct: false,
            supports_hotspot: false,
            short_token: core_b.local_short_access_code(),
        }
        .to_bytes()
        .unwrap();
        core_a.verify_and_pin_peer_identity(&prof_b, 1_300).unwrap();
        let ble_dev = core_a
            .notify_ble_beacon_received(&b_beacon, "AA:BB:CC:DD:EE:FF", seen_at)
            .unwrap()
            .unwrap();
        assert_eq!(ble_dev.best_transport, Some(TransportKind::Bluetooth));

        let lan_dev = core_a
            .notify_peer_discovered(
                prof_b.clone(),
                DiscoveryMethod::UdpBroadcast,
                vec![TransportEndpoint {
                    kind: TransportKind::Lan,
                    address: rt_b.transfer_addr.to_string(),
                    rtt_ms: Some(2),
                }],
                seen_at + 10,
            )
            .unwrap();
        assert_eq!(lan_dev.best_transport, Some(TransportKind::Lan));

        core_b.notify_peer_discovered(
            prof_a.clone(),
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: rt_a.transfer_addr.to_string(),
                rtt_ms: Some(2),
            }],
            seen_at + 10,
        );

        // Reject ClipboardSyncPush from Unknown and Trusted peers
        assert!(send_clipboard_push_over_lan(
            &core_stranger,
            rt_b.transfer_addr,
            "untrusted secret",
            1_400,
        )
        .await
        .is_err());

        core_b
            .verify_and_pin_peer_identity(&prof_stranger, 1_410)
            .unwrap();
        core_b
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: prof_stranger.device_id.clone(),
                    trust_level: TrustLevel::Trusted,
                },
                1_410,
            )
            .unwrap();
        assert!(send_clipboard_push_over_lan(
            &core_stranger,
            rt_b.transfer_addr,
            "trusted-but-not-mydevice",
            1_420,
        )
        .await
        .is_err());

        // Pair A <-> B as MyDevice and verify CoreCommand::PushClipboardToMyDevices emits ClipboardSynced
        core_a
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: prof_b.device_id.clone(),
                    trust_level: TrustLevel::MyDevice,
                },
                1_500,
            )
            .unwrap();
        core_b
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: prof_a.device_id.clone(),
                    trust_level: TrustLevel::MyDevice,
                },
                1_500,
            )
            .unwrap();
        core_a
            .dispatch(
                CoreCommand::SetClipboardSyncEnabled { enabled: true },
                1_510,
            )
            .unwrap();

        let mut b_events = core_b.subscribe_events();
        core_a
            .dispatch(
                CoreCommand::PushClipboardToMyDevices {
                    text_content: "OTP-849201".to_string(),
                },
                1_520,
            )
            .unwrap();

        let mut synced_clip = None;
        let clip_deadline = tokio::time::Instant::now() + Duration::from_secs(4);
        while tokio::time::Instant::now() < clip_deadline {
            if let Ok(Ok(CoreEvent::ClipboardSynced {
                sender_id,
                text_content,
                ..
            })) = tokio::time::timeout(Duration::from_millis(200), b_events.recv()).await
            {
                synced_clip = Some((sender_id, text_content));
                break;
            }
        }
        assert_eq!(
            synced_clip,
            Some((prof_a.device_id.clone(), "OTP-849201".to_string()))
        );

        // Multi-peer Group Room protocol manifest sync
        core_a
            .dispatch(
                CoreCommand::CreateOrJoinRoom {
                    room_code: "DESIGN-ROOM".to_string(),
                },
                2_000,
            )
            .unwrap();
        core_b
            .dispatch(
                CoreCommand::CreateOrJoinRoom {
                    room_code: "DESIGN-ROOM".to_string(),
                },
                2_000,
            )
            .unwrap();
        core_a.sync_discovered_room_member("DESIGN-ROOM", prof_b.clone());
        core_b.sync_discovered_room_member("DESIGN-ROOM", prof_a.clone());

        core_a
            .dispatch(
                CoreCommand::DropRoomItem {
                    title: "wireframes_v3.fig".to_string(),
                    size_bytes: 4_096_000,
                },
                2_100,
            )
            .unwrap();

        let room_deadline = tokio::time::Instant::now() + Duration::from_secs(4);
        let mut b_has_room_item = false;
        while tokio::time::Instant::now() < room_deadline {
            if let Some(room) = core_b.state_snapshot(2_200).active_room {
                if room
                    .dropped_items
                    .iter()
                    .any(|i| i.title == "wireframes_v3.fig" && i.size_bytes == 4_096_000)
                {
                    b_has_room_item = true;
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        assert!(
            b_has_room_item,
            "ProtocolFrame::RoomManifestSync must sync dropped_items into peer's active_room"
        );

        rt_a.shutdown().await;
        rt_b.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_incremental_folder_delta_sync_skips_unchanged_and_updates_modified() {
        use crate::folder_sync::sync_folder_delta_over_lan;
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::QuickSaveMode;
        use std::time::{Duration, UNIX_EPOCH};

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_delta_sync_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let src_folder = temp_root.join("WorkspaceRepo");
        let sub_dir = src_folder.join("src");
        let empty_dir = src_folder.join("build_cache");
        let dst_dir = temp_root.join("MirrorHost");
        tokio::fs::create_dir_all(&sub_dir).await.unwrap();
        tokio::fs::create_dir_all(&empty_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let file_a = src_folder.join("README.md");
        let file_b = sub_dir.join("lib.rs");
        let file_c = sub_dir.join("config.toml");
        tokio::fs::write(&file_a, b"# Workspace v1\n").await.unwrap();
        tokio::fs::write(&file_b, b"pub fn version() -> u32 { 1 }\n")
            .await
            .unwrap();
        tokio::fs::write(&file_c, b"port = 53319\n").await.unwrap();

        let fixed_mtime = UNIX_EPOCH + Duration::from_millis(1_710_000_000_000);
        for f in [&file_a, &file_b, &file_c] {
            std::fs::OpenOptions::new()
                .write(true)
                .open(f)
                .unwrap()
                .set_modified(fixed_mtime)
                .unwrap();
        }

        let sender = NexSendCore::new(
            AppSettings {
                device_name: "SyncSender".to_string(),
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                device_name: "SyncReceiver".to_string(),
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );

        let rt_rx = NexSendRuntime::start(
            receiver.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dst_dir.clone(),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();

        // Delta sync compares the sender's listing with local files and replaces changed ones in
        // place, so the receiver only does it for a device it trusts.
        let sender_profile = sender.local_identity().profile;
        receiver.notify_peer_discovered(
            sender_profile.clone(),
            DiscoveryMethod::UdpBroadcast,
            vec![],
            1_000,
        );
        receiver
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: sender_profile.device_id.clone(),
                    trust_level: TrustLevel::Trusted,
                },
                1_001,
            )
            .unwrap();

        // Round 1: initial sync transfers all 3 files + 1 empty directory
        let r1 = sync_folder_delta_over_lan(&sender, rt_rx.transfer_addr, "sync-r1", &src_folder)
            .await
            .unwrap();
        assert_eq!(r1.transferred_files_count, 3);
        assert_eq!(r1.needed_relative_paths.len(), 4);
        assert_eq!(r1.skipped_unchanged_count, 0);
        assert!(dst_dir.join("WorkspaceRepo/build_cache").is_dir());

        // Round 2: nothing changed -> 0 files transferred!
        let r2 = sync_folder_delta_over_lan(&sender, rt_rx.transfer_addr, "sync-r2", &src_folder)
            .await
            .unwrap();
        assert_eq!(r2.transferred_files_count, 0);
        assert_eq!(r2.transferred_bytes, 0);
        assert!(r2.skipped_unchanged_count >= 3);

        // Round 3: modify `src/lib.rs` + add `src/new_mod.rs` -> skips `README.md` & `src/config.toml`
        let updated_lib = b"pub fn version() -> u32 { 2 }\npub fn delta() -> bool { true }\n";
        tokio::fs::write(&file_b, updated_lib).await.unwrap();
        std::fs::OpenOptions::new()
            .write(true)
            .open(&file_b)
            .unwrap()
            .set_modified(UNIX_EPOCH + Duration::from_millis(1_710_000_050_000))
            .unwrap();
        let file_d = sub_dir.join("new_mod.rs");
        tokio::fs::write(&file_d, b"pub const READY: bool = true;\n")
            .await
            .unwrap();

        let r3 = sync_folder_delta_over_lan(&sender, rt_rx.transfer_addr, "sync-r3", &src_folder)
            .await
            .unwrap();
        assert_eq!(r3.transferred_files_count, 2);
        assert!(r3.skipped_unchanged_count >= 2);
        assert_eq!(
            tokio::fs::read(dst_dir.join("WorkspaceRepo/src/lib.rs"))
                .await
                .unwrap(),
            updated_lib
        );
        assert_eq!(
            tokio::fs::read(dst_dir.join("WorkspaceRepo/src/new_mod.rs"))
                .await
                .unwrap(),
            b"pub const READY: bool = true;\n"
        );

        // Regression: once the sender is no longer trusted, a sync query learns nothing about
        // local files (everything is reported as needed) and existing files are kept: the
        // incoming copies are saved beside them under the default Rename policy.
        receiver
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: sender_profile.device_id.clone(),
                    trust_level: TrustLevel::Unknown,
                },
                2_000,
            )
            .unwrap();
        let r4 = sync_folder_delta_over_lan(&sender, rt_rx.transfer_addr, "sync-r4", &src_folder)
            .await
            .unwrap();
        assert_eq!(r4.skipped_unchanged_count, 0);
        assert_eq!(r4.transferred_files_count, 4);
        assert_eq!(
            tokio::fs::read(dst_dir.join("WorkspaceRepo/src/lib.rs"))
                .await
                .unwrap(),
            updated_lib,
            "the existing file must be left untouched"
        );
        assert!(
            dst_dir.join("WorkspaceRepo/src/lib (1).rs").is_file(),
            "the untrusted copy is saved beside the existing file"
        );

        rt_rx.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_localsend_v2_compat_prepare_and_streaming_upload_end_to_end() {
        use crate::localsend_compat::{
            send_to_localsend_v2_peer, LocalSendHttpServer, LocalSendPeerDto,
        };
        use crate::net_transport::OutgoingFileSpec;
        use crate::settings::QuickSaveMode;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_localsend_v2_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let f1 = src_dir.join("vacation.jpg");
        let f2 = src_dir.join("Sub/notes.txt");
        tokio::fs::create_dir_all(f2.parent().unwrap()).await.unwrap();
        let bytes1: Vec<u8> = (0..90_000u32).map(|i| (i % 251) as u8).collect();
        let bytes2 = b"LocalSend v2.1 interoperability verified!\n";
        tokio::fs::write(&f1, &bytes1).await.unwrap();
        tokio::fs::write(&f2, bytes2).await.unwrap();

        let rx_core = NexSendCore::new(
            AppSettings {
                device_name: "NexSend Bridge Host".to_string(),
                enable_localsend_compat: true,
                quick_save_mode: QuickSaveMode::On,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let tx_core = NexSendCore::new(
            AppSettings {
                device_name: "LocalSend Client".to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );

        let server = LocalSendHttpServer::bind("127.0.0.1:0".parse().unwrap(), dst_dir.clone())
            .await
            .unwrap();
        let addr = server.local_addr();
        let rx_srv_core = rx_core.clone();
        let srv_task = tokio::spawn(async move {
            while server.accept_and_serve_once(&rx_srv_core).await.is_ok() {}
        });

        // 1. Verify `/api/localsend/v2/info` returns LocalSend v2.1 JSON schema
        {
            let mut s = TcpStream::connect(addr).await.unwrap();
            let req = format!(
                "GET /api/localsend/v2/info HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\n\r\n"
            );
            s.write_all(req.as_bytes()).await.unwrap();
            let mut raw = Vec::new();
            s.read_to_end(&mut raw).await.unwrap();
            let split = raw.windows(4).position(|w| w == b"\r\n\r\n").unwrap();
            let dto: LocalSendPeerDto = serde_json::from_slice(&raw[split + 4..]).unwrap();
            assert_eq!(dto.version, "2.2");
            assert_eq!(dto.alias, "NexSend Bridge Host");
        }

        // 2. Execute full `/prepare-upload` + streaming `/upload` with SHA-256 verification
        let summary = send_to_localsend_v2_peer(
            &tx_core,
            addr,
            "ls-tx-1",
            &[
                OutgoingFileSpec {
                    file_id: "lsf-1".to_string(),
                    relative_path: "vacation.jpg".to_string(),
                    local_disk_path: f1,
                    mime_type: "image/jpeg".to_string(),
                    content_kind: TransferContentKind::PhotoOrVideo,
                },
                OutgoingFileSpec {
                    file_id: "lsf-2".to_string(),
                    relative_path: "Sub/notes.txt".to_string(),
                    local_disk_path: f2,
                    mime_type: "text/plain".to_string(),
                    content_kind: TransferContentKind::File,
                },
            ],
        )
        .await
        .unwrap();

        assert_eq!(summary.uploaded_files_count, 2);
        assert_eq!(
            tokio::fs::read(dst_dir.join("vacation.jpg")).await.unwrap(),
            bytes1
        );
        assert_eq!(
            tokio::fs::read(dst_dir.join("Sub/notes.txt")).await.unwrap(),
            bytes2
        );
        assert_eq!(rx_core.state_snapshot(2_000).history.len(), 1);

        srv_task.abort();
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_offline_peer_queue_auto_drains_on_discovery() {
        use crate::runtime::{NexSendRuntime, RuntimeConfig};
        use crate::settings::QuickSaveMode;
        use crate::transport::{TransportEndpoint, TransportKind};
        use std::time::Duration;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_offline_q_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let state_dir = temp_root.join("state");
        let src_dir = temp_root.join("src");
        let dst_dir = temp_root.join("dst");
        tokio::fs::create_dir_all(&state_dir).await.unwrap();
        tokio::fs::create_dir_all(&src_dir).await.unwrap();
        tokio::fs::create_dir_all(&dst_dir).await.unwrap();

        let queued_file = src_dir.join("offline_report.pdf");
        let file_bytes = b"Queued while tablet was asleep; auto-delivered on wake!\n".repeat(64);
        tokio::fs::write(&queued_file, &file_bytes).await.unwrap();

        let sender = NexSendCore::new(
            AppSettings {
                device_name: "SenderDesktop".to_string(),
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        );
        let receiver = NexSendCore::new(
            AppSettings {
                device_name: "SleepingTablet".to_string(),
                quick_save_mode: QuickSaveMode::On,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Tablet,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let rx_prof = receiver.local_identity().profile;

        // Unknown peer must be rejected for offline queueing
        sender.verify_and_pin_peer_identity(&rx_prof, 1_000).unwrap();
        assert!(sender
            .dispatch(
                CoreCommand::QueueForOfflinePeer {
                    target_device_id: rx_prof.device_id.clone(),
                    paths: vec![queued_file.to_string_lossy().to_string()],
                },
                1_010,
            )
            .is_err());

        // Promote to Trusted, queue while offline, and verify persistence across save_to_dir / load_or_init
        sender
            .dispatch(
                CoreCommand::SetPeerTrust {
                    device_id: rx_prof.device_id.clone(),
                    trust_level: TrustLevel::Trusted,
                },
                1_020,
            )
            .unwrap();
        sender
            .dispatch(
                CoreCommand::QueueForOfflinePeer {
                    target_device_id: rx_prof.device_id.clone(),
                    paths: vec![queued_file.to_string_lossy().to_string()],
                },
                1_030,
            )
            .unwrap();
        assert_eq!(sender.pending_offline_deliveries().len(), 1);
        sender.save_to_dir(&state_dir).unwrap();

        let reloaded_sender = NexSendCore::load_or_init(
            &state_dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Linux,
            "127.0.0.1",
            None,
        )
        .unwrap();
        assert_eq!(reloaded_sender.pending_offline_deliveries().len(), 1);

        let mut rx_events = receiver.subscribe_events();
        let rt_tx = NexSendRuntime::start(
            reloaded_sender.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: temp_root.join("tx_dl"),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();
        let rt_rx = NexSendRuntime::start(
            receiver.clone(),
            RuntimeConfig {
                discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
                transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
                browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
                download_dir: dst_dir.clone(),
                heartbeat_interval: Duration::from_secs(5),
            },
        )
        .await
        .unwrap();

        // Peer comes online -> auto-drains and delivers queued file!
        reloaded_sender.notify_peer_discovered(
            rx_prof,
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: rt_rx.transfer_addr.to_string(),
                rtt_ms: Some(2),
            }],
            2_000,
        );

        let mut completed = false;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
        while tokio::time::Instant::now() < deadline {
            if let Ok(Ok(CoreEvent::TransferCompleted { .. })) =
                tokio::time::timeout(Duration::from_millis(200), rx_events.recv()).await
            {
                completed = true;
                break;
            }
        }
        assert!(completed, "queued offline delivery must auto-complete upon peer discovery");
        assert!(reloaded_sender.pending_offline_deliveries().is_empty());
        assert_eq!(
            tokio::fs::read(dst_dir.join("offline_report.pdf"))
                .await
                .unwrap(),
            file_bytes
        );

        rt_tx.shutdown().await;
        rt_rx.shutdown().await;
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    #[tokio::test]
    async fn test_english_locale_persistence_and_web_share_capability_slug() {
        use crate::net_web_share::{serve_http_stream, BrowserShareHttpServer};
        use crate::web_share::BrowserShareStatus;
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpStream;

        let temp_root = std::env::temp_dir().join(format!(
            "nexsend_i18n_slug_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let state_dir = temp_root.join("state");
        let dl_dir = temp_root.join("dl");
        tokio::fs::create_dir_all(&state_dir).await.unwrap();
        tokio::fs::create_dir_all(&dl_dir).await.unwrap();

        // 1. English is the only locale, and it survives save_to_dir / load_or_init
        let locales = crate::i18n::supported_locales();
        let codes: Vec<&str> = locales.iter().map(|l| l.code.as_str()).collect();
        assert_eq!(codes, vec!["en"]);

        let core = NexSendCore::new(
            AppSettings {
                locale_code: "ar".to_string(),
                ..Default::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.44",
            None,
        );
        core.save_to_dir(&state_dir).unwrap();

        let reloaded = NexSendCore::load_or_init(
            &state_dir,
            AppSettings::default(),
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "192.168.1.44",
            None,
        )
        .unwrap();
        let reloaded_snap = reloaded.state_snapshot(1_100);
        assert_eq!(reloaded_snap.settings.locale_code, "en");
        assert_eq!(reloaded_snap.localized_bundle.locale_code, "en");
        assert!(!reloaded_snap.localized_bundle.is_rtl);

        // 2. Verify Web Share `/s/<slug>` capability URL, session cookie, Stop/Start slug rotation, and `410 Gone`
        reloaded
            .dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Running,
                },
                1_200,
            )
            .unwrap();
        let snap1 = reloaded.state_snapshot(1_210).browser_share;
        assert_eq!(snap1.share_slug.len(), 16);
        assert!(snap1
            .share_url_with_slug
            .ends_with(&format!("/s/{}", snap1.share_slug)));

        let srv = BrowserShareHttpServer::bind("127.0.0.1:0".parse().unwrap(), dl_dir.clone())
            .await
            .unwrap();
        let addr = srv.local_addr().unwrap();
        let srv_core = reloaded.clone();
        let srv_task = tokio::spawn(async move {
            while let Ok((stream, peer, dir)) = srv.accept_connection().await {
                let c = srv_core.clone();
                tokio::spawn(async move {
                    let _ = serve_http_stream(stream, peer, c, dir).await;
                });
            }
        });

        let http_get = |path: String| async move {
            let mut s = TcpStream::connect(addr).await.unwrap();
            let req = format!(
                "GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
                addr.port()
            );
            s.write_all(req.as_bytes()).await.unwrap();
            let mut resp = Vec::new();
            s.read_to_end(&mut resp).await.unwrap();
            String::from_utf8_lossy(&resp).to_string()
        };

        let ok_resp = http_get(format!("/s/{}", snap1.share_slug)).await;
        assert!(ok_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(ok_resp.to_ascii_lowercase().contains("set-cookie: nexsend_sid="));
        assert!(ok_resp.contains("e2ee-pill"));

        let bad_resp = http_get("/s/0000000000000000".to_string()).await;
        assert!(bad_resp.starts_with("HTTP/1.1 410 Gone"));

        // Rotate slug on Stop -> Start; old slug must return 410 Gone, new slug returns 200 OK!
        reloaded
            .dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Stopped,
                },
                1_300,
            )
            .unwrap();
        reloaded
            .dispatch(
                CoreCommand::SetBrowserShareStatus {
                    status: BrowserShareStatus::Running,
                },
                1_310,
            )
            .unwrap();
        let snap2 = reloaded.state_snapshot(1_320).browser_share;
        assert_ne!(snap1.share_slug, snap2.share_slug);
        assert!(http_get(format!("/s/{}", snap1.share_slug))
            .await
            .starts_with("HTTP/1.1 410 Gone"));
        assert!(http_get(format!("/s/{}", snap2.share_slug))
            .await
            .starts_with("HTTP/1.1 200 OK"));

        // Regression: with a PIN configured, the slug alone must not mint a session cookie.
        reloaded
            .dispatch(
                CoreCommand::SetBrowserSharePin {
                    pin: Some("7391".to_string()),
                },
                1_330,
            )
            .unwrap();
        let pin_slug_resp = http_get(format!("/s/{}", snap2.share_slug)).await;
        assert!(pin_slug_resp.starts_with("HTTP/1.1 200 OK"));
        assert!(
            !pin_slug_resp.to_ascii_lowercase().contains("set-cookie:"),
            "capability slug must not bypass the configured PIN"
        );

        srv_task.abort();
        let _ = tokio::fs::remove_dir_all(&temp_root).await;
    }

    fn audit_test_item(file_id: &str, relative_path: &str, size_bytes: u64) -> TransferItemManifest {
        TransferItemManifest {
            file_id: file_id.to_string(),
            relative_path: relative_path.to_string(),
            size_bytes,
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
            total_chunks: 1,
            full_file_blake3_hex: "00".repeat(32),
            thumbnail_base64: None,
            is_executable_warning: false,
            modified_unix_ms: None,
        }
    }

    fn audit_test_receiver() -> (NexSendCore, crate::identity::DeviceProfile) {
        let core = NexSendCore::new(
            AppSettings {
                quick_save_mode: crate::settings::QuickSaveMode::Off,
                require_sas_verification_on_first_connect: false,
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        let sender = LocalDeviceIdentity::generate(
            "Audit Sender",
            "laptop",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        )
        .profile;
        (core, sender)
    }

    fn audit_transfer_status(core: &NexSendCore, transfer_id: &str) -> Option<TransferStatus> {
        core.state_snapshot(10_000)
            .active_transfers
            .into_iter()
            .find(|t| t.transfer_id == transfer_id)
            .map(|t| t.status)
    }

    /// Regression: a pause/resume pair (from the peer or from the local UI) must never turn a
    /// transfer that is still awaiting approval into an accepted one.
    #[test]
    fn test_pause_resume_cannot_accept_transfer_awaiting_approval() {
        use crate::protocol::TransferControlAction;

        let (core, sender) = audit_test_receiver();
        core.handle_incoming_transfer_offer_with_options(
            "tx-pending",
            sender,
            vec![audit_test_item("f1", "a.bin", 16)],
            None,
            TransportKind::Lan,
            65_536,
            b"nonce",
            false,
            None,
            1_000,
        )
        .unwrap();
        assert_eq!(
            audit_transfer_status(&core, "tx-pending"),
            Some(TransferStatus::AwaitingReceiverApproval)
        );

        core.apply_remote_transfer_control(
            "tx-pending",
            &TransferControlAction::Pause { file_id: None },
            1_100,
        );
        core.apply_remote_transfer_control(
            "tx-pending",
            &TransferControlAction::Resume { file_id: None },
            1_200,
        );
        assert_eq!(
            audit_transfer_status(&core, "tx-pending"),
            Some(TransferStatus::AwaitingReceiverApproval),
            "remote pause/resume must not approve a pending transfer"
        );

        for action in [
            TransferControlAction::Pause { file_id: None },
            TransferControlAction::Resume { file_id: None },
        ] {
            core.dispatch(
                CoreCommand::ControlTransfer {
                    transfer_id: "tx-pending".to_string(),
                    action,
                },
                1_300,
            )
            .expect("a control request that does not apply is ignored");
        }
        assert_eq!(
            audit_transfer_status(&core, "tx-pending"),
            Some(TransferStatus::AwaitingReceiverApproval),
            "local pause/resume must not approve a pending transfer"
        );
    }

    /// Regression: a second offer that reuses a live transfer id must not replace the session
    /// the user is being asked about.
    #[test]
    fn test_offer_reusing_live_transfer_id_is_rejected() {
        let (core, sender) = audit_test_receiver();
        let offer = |core: &NexSendCore, rel: &str| {
            core.handle_incoming_transfer_offer_with_options(
                "tx-dup",
                sender.clone(),
                vec![audit_test_item("f1", rel, 16)],
                None,
                TransportKind::Lan,
                65_536,
                b"nonce",
                false,
                None,
                1_000,
            )
        };
        offer(&core, "shown-to-user.txt").unwrap();
        assert!(offer(&core, "swapped.txt").is_err());
        let live = core
            .state_snapshot(2_000)
            .active_transfers
            .into_iter()
            .find(|t| t.transfer_id == "tx-dup")
            .unwrap();
        assert_eq!(live.items[0].relative_path, "shown-to-user.txt");

        // Once the first transfer is finished the id may be used again.
        core.dispatch(
            CoreCommand::RespondToIncomingTransfer {
                transfer_id: "tx-dup".to_string(),
                decision: ReceiverDecisionChoice::Decline,
            },
            3_000,
        )
        .unwrap();
        offer(&core, "second-attempt.txt").unwrap();
    }

    #[test]
    fn test_incoming_offer_validation_rejects_hostile_manifests() {
        use crate::net_transport::validate_incoming_offer;
        const CHUNK: u32 = 65_536;

        let ok = vec![
            audit_test_item("f1", "a.bin", 10),
            TransferItemManifest {
                total_chunks: 2,
                ..audit_test_item("f2", "dir/b.bin", u64::from(CHUNK) + 1)
            },
            TransferItemManifest {
                content_kind: TransferContentKind::Directory,
                total_chunks: 0,
                ..audit_test_item("d1", "dir", 0)
            },
        ];
        assert_eq!(
            validate_incoming_offer("tx-1", &ok, CHUNK).unwrap(),
            10 + u64::from(CHUNK) + 1
        );

        assert!(validate_incoming_offer("tx-1", &ok, 0).is_err());
        assert!(validate_incoming_offer("", &ok, CHUNK).is_err());
        assert!(validate_incoming_offer(&"t".repeat(300), &ok, CHUNK).is_err());

        let duplicate_ids = vec![audit_test_item("f1", "a.bin", 1), audit_test_item("f1", "b.bin", 1)];
        assert!(validate_incoming_offer("tx-1", &duplicate_ids, CHUNK).is_err());

        // A chunk count far beyond what the size allows drives receiver-side loops and bitmaps.
        let inflated_chunks = vec![TransferItemManifest {
            total_chunks: u32::MAX,
            ..audit_test_item("f1", "a.bin", 10)
        }];
        assert!(validate_incoming_offer("tx-1", &inflated_chunks, CHUNK).is_err());

        let overflowing = vec![
            TransferItemManifest {
                total_chunks: 0,
                ..audit_test_item("f1", "a.bin", u64::MAX)
            },
            TransferItemManifest {
                total_chunks: 0,
                ..audit_test_item("f2", "b.bin", u64::MAX)
            },
        ];
        assert!(validate_incoming_offer("tx-1", &overflowing, CHUNK).is_err());

        // Both names are staged at the same partial-file path on case-insensitive filesystems.
        let colliding_paths = vec![
            audit_test_item("f1", "Docs/Report.pdf", 1),
            audit_test_item("f2", "docs/report.PDF", 1),
        ];
        assert!(validate_incoming_offer("tx-1", &colliding_paths, CHUNK).is_err());
    }

    /// Regression: a pairing code that already resolves to a visible device cannot be taken
    /// over by a different device announcing the same code.
    #[test]
    fn test_pairing_code_ticket_cannot_be_hijacked_by_second_announcer() {
        use crate::crypto::TrustStore;
        use crate::discovery::DiscoveryRegistry;

        let now = 1_000_000u64;
        let mut registry = DiscoveryRegistry::new(VisibilityMode::Everyone);
        let mut trust_store = TrustStore::new();
        let make_peer = |name: &str| {
            LocalDeviceIdentity::generate(name, "laptop", DeviceFormFactor::Laptop, DevicePlatform::Linux)
                .profile
        };
        let endpoint = |address: &str| TransportEndpoint {
            kind: TransportKind::Lan,
            address: address.to_string(),
            rtt_ms: Some(2),
        };
        let owner = make_peer("Owner");
        let attacker = make_peer("Attacker");
        for (profile, address) in [(&owner, "192.168.1.10:53319"), (&attacker, "192.168.1.66:53319")] {
            registry.record_peer_observation(
                profile.clone(),
                DiscoveryMethod::UdpBroadcast,
                vec![endpoint(address)],
                &mut trust_store,
                now,
            );
        }
        let ticket = |profile: &crate::identity::DeviceProfile, address: &str, code: &str| ManualConnectTicket {
            profile: profile.clone(),
            endpoints: vec![endpoint(address)],
            short_code: code.to_string(),
            expires_at_unix_ms: now + 600_000,
        };

        registry.register_manual_ticket(ticket(&owner, "192.168.1.10:53319", "482910"), now);
        registry.register_manual_ticket(ticket(&attacker, "192.168.1.66:53319", "482910"), now + 1);
        // Malformed codes are ignored outright.
        registry.register_manual_ticket(ticket(&attacker, "192.168.1.66:53319", "not a code!"), now + 1);

        let resolved = registry
            .connect_by_short_code("482-910", &mut trust_store, now + 2)
            .expect("code resolves");
        assert_eq!(resolved.profile.device_id, owner.device_id);

        // When the owner rotates its code, the old one no longer reserves the slot.
        registry.register_manual_ticket(ticket(&owner, "192.168.1.10:53319", "135790"), now + 3);
        registry.register_manual_ticket(ticket(&attacker, "192.168.1.66:53319", "482910"), now + 4);
        let after_rotation = registry
            .connect_by_short_code("482910", &mut trust_store, now + 5)
            .expect("code resolves");
        assert_eq!(after_rotation.profile.device_id, attacker.device_id);
    }


    /// Regression: the last chunk acknowledgement must not report success on its own, so that a
    /// receiver-side verification failure still fails the sender's transfer.
    #[test]
    fn test_outgoing_transfer_is_not_completed_by_chunk_acks_alone() {
        let (core, peer) = audit_test_receiver();
        core.register_outgoing_transfer_with_chunk_size(
            "tx-out",
            &peer,
            TransportKind::Lan,
            vec![audit_test_item("f1", "a.bin", 16)],
            65_536,
            1_000,
        );
        core.mark_outgoing_chunk_acked("tx-out", "f1", 0, 16, 1_100).unwrap();
        assert_eq!(
            audit_transfer_status(&core, "tx-out"),
            Some(TransferStatus::VerifyingIntegrity)
        );

        core.fail_transfer("tx-out", "Receiver reported full-file integrity verification failure");
        assert!(matches!(
            audit_transfer_status(&core, "tx-out"),
            Some(TransferStatus::Failed { .. })
        ));

        // A late acknowledgement must not revive the failed session.
        core.mark_outgoing_chunk_acked("tx-out", "f1", 0, 16, 1_200).unwrap();
        assert!(matches!(
            audit_transfer_status(&core, "tx-out"),
            Some(TransferStatus::Failed { .. })
        ));
    }


    /// Regression: an outgoing transfer queued for one device must not be delivered to a
    /// different identity that answers at the same address.
    #[test]
    fn test_outgoing_transfer_is_bound_to_selected_device_identity() {
        let (core, selected) = audit_test_receiver();
        let impostor = LocalDeviceIdentity::generate(
            "Impostor",
            "laptop",
            DeviceFormFactor::Laptop,
            DevicePlatform::Linux,
        )
        .profile;
        core.register_outgoing_transfer_with_chunk_size(
            "tx-bound",
            &selected,
            TransportKind::Lan,
            vec![audit_test_item("f1", "a.bin", 16)],
            65_536,
            1_000,
        );
        assert!(core.verify_outgoing_peer_identity("tx-bound", &selected).is_ok());
        assert!(core.verify_outgoing_peer_identity("tx-bound", &impostor).is_err());

        // Sends that were never queued for a known identity stay unbound.
        assert!(core.verify_outgoing_peer_identity("tx-unknown", &impostor).is_ok());
        let mut placeholder = selected.clone();
        placeholder.device_id = "PENDING-192.168.1.9:53319".to_string();
        core.register_outgoing_transfer_with_chunk_size(
            "tx-manual",
            &placeholder,
            TransportKind::Lan,
            vec![audit_test_item("f1", "a.bin", 16)],
            65_536,
            1_000,
        );
        assert!(core.verify_outgoing_peer_identity("tx-manual", &impostor).is_ok());
    }


    /// Regression: one entry whose name cannot be sanitized must not truncate the whole archive.
    #[tokio::test]
    async fn web_share_zip_skips_unnameable_entry_and_still_finishes_archive() {
        use std::path::PathBuf;

        let temp_dir =
            std::env::temp_dir().join(format!("nexsend_zip_skip_{}", rand::random::<u32>()));
        tokio::fs::create_dir_all(&temp_dir).await.unwrap();
        let file = temp_dir.join("unit.bin");
        tokio::fs::write(&file, b"payload").await.unwrap();

        let unnameable = "..".to_string();
        assert!(sanitize_relative_path(&unnameable).is_err());
        let sources: Vec<(String, PathBuf)> = vec![
            ("first.bin".to_string(), file.clone()),
            (unnameable, file.clone()),
            ("last.bin".to_string(), file.clone()),
        ];

        let mut bytes = Vec::new();
        let zip_size = crate::zip_stream::stream_store_zip64(&mut bytes, &sources, None)
            .await
            .expect("archive completes despite the bad entry");
        assert_eq!(bytes.len() as u64, zip_size);
        let contains = |needle: &[u8]| bytes.windows(needle.len()).any(|w| w == needle);
        assert!(contains(b"first.bin"));
        assert!(contains(b"last.bin"));
        // The archive is terminated by its end-of-central-directory record.
        let eocd = &bytes[bytes.len() - 22..];
        assert_eq!(&eocd[0..4], &0x0605_4b50u32.to_le_bytes());

        let _ = tokio::fs::remove_dir_all(&temp_dir).await;
    }


    fn contacts_only_test_core(name: &str) -> NexSendCore {
        let core = NexSendCore::new(
            AppSettings {
                device_name: name.to_string(),
                ..AppSettings::default()
            },
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        core.dispatch(
            CoreCommand::SetVisibilityMode {
                mode: VisibilityMode::ContactsOnly,
            },
            1_000,
        )
        .unwrap();
        core
    }

    fn contacts_only_test_trust(core: &NexSendCore, contact: &NexSendCore) {
        let profile = contact.local_identity().profile;
        core.notify_peer_discovered(profile.clone(), DiscoveryMethod::UdpBroadcast, vec![], 1_000);
        core.dispatch(
            CoreCommand::SetPeerTrust {
                device_id: profile.device_id.clone(),
                trust_level: TrustLevel::Trusted,
            },
            1_001,
        )
        .unwrap();
        core.notify_peer_lost(&profile.device_id);
    }

    /// Regression: a `ContactsOnly` device used to broadcast its signed name and id to the
    /// whole network. It now sends an anonymous datagram that only a trusted contact answers.
    #[tokio::test]
    async fn test_contacts_only_rendezvous_reveals_identity_only_to_trusted_contacts() {
        use crate::net_discovery::{
            contacts_only_presence_targets, trusted_contact_device_ids, ContactRendezvousBeacon,
            UdpDiscoveryNode,
        };

        let alice = contacts_only_test_core("Alice Laptop");
        let bob = contacts_only_test_core("Bob Phone");
        let stranger = contacts_only_test_core("Stranger");
        contacts_only_test_trust(&alice, &bob);
        contacts_only_test_trust(&bob, &alice);
        // The stranger knows Alice's id, but Alice is not looking for the stranger.
        contacts_only_test_trust(&stranger, &alice);

        let alice_id = alice.local_identity();
        let bob_id = bob.local_identity();
        let alice_trusted = trusted_contact_device_ids(&alice.state_snapshot(2_000).trusted_devices);
        assert_eq!(alice_trusted, vec![bob_id.profile.device_id.clone()]);

        let bind = |core: &NexSendCore| {
            UdpDiscoveryNode::bind("127.0.0.1:0".parse().unwrap(), core.local_identity(), 53319)
        };
        let alice_node = bind(&alice).await.unwrap();
        let bob_node = bind(&bob).await.unwrap();
        let stranger_node = bind(&stranger).await.unwrap();

        // What goes on the wire names nobody.
        let sniffer = tokio::net::UdpSocket::bind("127.0.0.1:0").await.unwrap();
        alice_node
            .send_contact_rendezvous(
                sniffer.local_addr().unwrap(),
                &alice_id.profile.device_id,
                &alice_trusted,
            )
            .await
            .unwrap();
        let mut raw = vec![0u8; 8192];
        let (len, _) = sniffer.recv_from(&mut raw).await.unwrap();
        let wire = String::from_utf8_lossy(&raw[..len]).to_string();
        assert!(!wire.contains(&alice_id.profile.device_id));
        assert!(!wire.contains(&bob_id.profile.device_id));
        assert!(!wire.contains("Alice"));
        assert!(!wire.contains(&alice_id.profile.public_key_hex));
        let parsed: ContactRendezvousBeacon = serde_json::from_str(&wire).unwrap();
        assert_eq!(parsed.tags_hex.len(), 1);

        // The stranger hears it and stays silent.
        alice_node
            .send_contact_rendezvous(
                stranger_node.local_addr().unwrap(),
                &alice_id.profile.device_id,
                &alice_trusted,
            )
            .await
            .unwrap();
        assert!(stranger_node
            .recv_and_process_once(&stranger)
            .await
            .unwrap()
            .is_none());
        assert!(tokio::time::timeout(
            std::time::Duration::from_millis(250),
            alice_node.recv_and_process_once(&alice)
        )
        .await
        .is_err());

        // Bob recognises his contact and answers Alice alone with his signed presence.
        alice_node
            .send_contact_rendezvous(
                bob_node.local_addr().unwrap(),
                &alice_id.profile.device_id,
                &alice_trusted,
            )
            .await
            .unwrap();
        assert!(bob_node.recv_and_process_once(&bob).await.unwrap().is_none());
        let reply = tokio::time::timeout(
            std::time::Duration::from_secs(5),
            alice_node.recv_and_process_once(&alice),
        )
        .await
        .unwrap()
        .unwrap()
        .unwrap();
        assert_eq!(reply.profile.device_id, bob_id.profile.device_id);

        // Alice now sees Bob and keeps him updated directly, not by broadcast.
        let nearby = alice.state_snapshot(now_ms_for_tests()).nearby_devices;
        let targets = contacts_only_presence_targets(&nearby, 53318);
        assert_eq!(targets, vec!["127.0.0.1:53318".parse().unwrap()]);

        // A hidden device answers nobody, trusted or not.
        bob.dispatch(
            CoreCommand::SetVisibilityMode {
                mode: VisibilityMode::Hidden,
            },
            3_000,
        )
        .unwrap();
        alice_node
            .send_contact_rendezvous(
                bob_node.local_addr().unwrap(),
                &alice_id.profile.device_id,
                &alice_trusted,
            )
            .await
            .unwrap();
        assert!(bob_node.recv_and_process_once(&bob).await.unwrap().is_none());
        assert!(tokio::time::timeout(
            std::time::Duration::from_millis(250),
            alice_node.recv_and_process_once(&alice)
        )
        .await
        .is_err());

        // Stale, replayed and malformed datagrams are not recognised.
        let fresh = ContactRendezvousBeacon::new(&alice_id.profile.device_id, &alice_trusted, 10_000_000).unwrap();
        let bob_trusted = vec![alice_id.profile.device_id.clone()];
        assert!(fresh.is_from_trusted_contact_looking_for(&bob_id.profile.device_id, &bob_trusted, 10_000_500));
        assert!(!fresh.is_from_trusted_contact_looking_for(&bob_id.profile.device_id, &bob_trusted, 10_000_000 + 600_000));
        assert!(!fresh.is_from_trusted_contact_looking_for(&bob_id.profile.device_id, &[], 10_000_500));
        let mut shifted = fresh.clone();
        shifted.timestamp_unix_ms += 1;
        assert!(!shifted.is_from_trusted_contact_looking_for(&bob_id.profile.device_id, &bob_trusted, 10_000_500));
        let mut oversized = fresh.clone();
        oversized.tags_hex = vec![fresh.tags_hex[0].clone(); 65];
        assert!(!oversized.is_from_trusted_contact_looking_for(&bob_id.profile.device_id, &bob_trusted, 10_000_500));
        assert!(ContactRendezvousBeacon::new(&alice_id.profile.device_id, &[], 1).is_none());
    }

    fn now_ms_for_tests() -> u64 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_millis() as u64
    }
}
