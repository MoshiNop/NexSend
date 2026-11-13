//! Headless CLI & diagnostic verification tool for `nexsend-core`.

use nexsend_core::crypto::compute_blake3_hex;
use nexsend_core::discovery::DiscoveryMethod;
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
use nexsend_core::protocol::ReceiverDecisionChoice;
use nexsend_core::settings::AppSettings;
use nexsend_core::transfer::{TransferContentKind, TransferItemManifest};
use nexsend_core::transport::{TransportEndpoint, TransportKind};
use nexsend_core::{CoreCommand, NexSendCore};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mode = args.get(1).map(String::as_str).unwrap_or("demo");

    let mut settings = AppSettings::default();
    settings.device_name = "NexSend Desktop Host".to_string();

    let core = NexSendCore::new(
        settings,
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "192.168.1.50",
        None,
    );

    match mode {
        "snapshot" => {
            let snap = core.state_snapshot(1_000);
            println!("{}", serde_json::to_string_pretty(&snap).unwrap());
        }
        _ => {
            println!("=== NexSend Milestone 1 Foundation Verification ===");
            let initial = core.state_snapshot(1_000);
            println!(
                "Local Device   : {} (ID: {})",
                initial.local_profile.display_name, initial.local_profile.device_id
            );
            println!(
                "Browser Share  : {:?} -> {} (Code: {})",
                initial.browser_share.status,
                initial.browser_share.url,
                initial.browser_share.short_access_code
            );

            // Simulate discovering an Android phone on the same Wi-Fi + Bluetooth LE
            let android_peer = LocalDeviceIdentity::generate(
                "Pixel 9 Pro",
                "phone_teal",
                DeviceFormFactor::Phone,
                DevicePlatform::Android,
            );
            let discovered = core
                .notify_peer_discovered(
                    android_peer.profile.clone(),
                    DiscoveryMethod::Mdns,
                    vec![
                        TransportEndpoint {
                            kind: TransportKind::Bluetooth,
                            address: "AA:BB:CC:11:22:33".to_string(),
                            rtt_ms: Some(40),
                        },
                        TransportEndpoint {
                            kind: TransportKind::Lan,
                            address: "192.168.1.88:53319".to_string(),
                            rtt_ms: Some(2),
                        },
                    ],
                    2_000,
                )
                .expect("peer discovered");

            println!(
                "Discovered Peer: {} ({:?}) -> {}",
                discovered.profile.display_name,
                discovered.best_transport.unwrap(),
                discovered.connection_quality_label
            );

            // Simulate an incoming file offer and BLAKE3 chunk verification
            let payload = b"NexSend Milestone 1 verified payload";
            let hash = compute_blake3_hex(payload);

            core.handle_incoming_transfer_offer(
                "demo-tx-1",
                android_peer.profile,
                vec![TransferItemManifest {
                    file_id: "f1".to_string(),
                    relative_path: "Photos/DSC_0001.jpg".to_string(),
                    size_bytes: payload.len() as u64,
                    mime_type: "image/jpeg".to_string(),
                    content_kind: TransferContentKind::PhotoOrVideo,
                    total_chunks: 1,
                    full_file_blake3_hex: hash.clone(),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                }],
                None,
                TransportKind::Lan,
                b"demo-session-nonce",
                3_000,
            )
            .expect("incoming offer processed");

            core.dispatch(
                CoreCommand::RespondToIncomingTransfer {
                    transfer_id: "demo-tx-1".to_string(),
                    decision: ReceiverDecisionChoice::Accept,
                },
                3_100,
            )
            .expect("transfer accepted");

            core.ingest_transfer_chunk("demo-tx-1", "f1", 0, payload, &hash, 3_500)
                .expect("chunk verified");

            let final_snap = core.state_snapshot(4_000);
            println!(
                "Transfer Status: {:?} (History entries: {})",
                final_snap.history[0].status,
                final_snap.history.len()
            );
        }
    }
}

