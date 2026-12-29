//! Transfers that break off, are answered late or meet files that are already there.

use crate::boundary::{CoreCommand, CoreEvent};
#[cfg(windows)]
use crate::compat_io::{finalize_incoming_part_file, StagedIncomingFile};
use crate::discovery::{NetworkInterfaceInfo, VisibilityMode};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile, LocalDeviceIdentity};
use crate::protocol::ReceiverDecisionChoice;
use crate::queue::{PendingOfflineDelivery, MAX_OFFLINE_DELIVERY_INTERRUPTIONS};
use crate::settings::{AppSettings, ConflictResolutionPolicy, QuickSaveMode};
use crate::transfer::{TransferContentKind, TransferItemManifest, TransferStatus};
use crate::transport::TransportKind;
use crate::zip_stream::make_zip_names_unique;
use crate::NexSendCore;
use std::collections::BTreeMap;
use std::path::PathBuf;

const T0: u64 = 1_000_000;

fn core() -> NexSendCore {
    NexSendCore::new(
        AppSettings {
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::Off,
            conflict_resolution_policy: ConflictResolutionPolicy::Overwrite,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "192.168.1.20",
        None,
    )
}

fn sender() -> DeviceProfile {
    LocalDeviceIdentity::generate("Sender", "laptop", DeviceFormFactor::Laptop, DevicePlatform::Linux)
        .profile
}

fn offer(core: &NexSendCore, transfer_id: &str) {
    let item = TransferItemManifest {
        file_id: "f1".to_string(),
        relative_path: "photo.jpg".to_string(),
        size_bytes: 10,
        mime_type: "image/jpeg".to_string(),
        content_kind: TransferContentKind::File,
        total_chunks: 2,
        full_file_blake3_hex: "00".repeat(32),
        thumbnail_base64: None,
        is_executable_warning: false,
        modified_unix_ms: None,
    };
    core.handle_incoming_transfer_offer(
        transfer_id,
        sender(),
        vec![item],
        None,
        TransportKind::Lan,
        b"",
        T0,
    )
    .unwrap();
}

fn answer(
    core: &NexSendCore,
    transfer_id: &str,
    decision: ReceiverDecisionChoice,
) -> crate::error::CoreResult<Vec<CoreEvent>> {
    let transfer_id = transfer_id.to_string();
    core.dispatch(CoreCommand::RespondToIncomingTransfer { transfer_id, decision }, T0 + 1)
}

fn status(core: &NexSendCore, transfer_id: &str) -> TransferStatus {
    core.transfer_pause_state(transfer_id, None).expect("the transfer is known").0
}

#[test]
fn an_answer_after_the_end_does_not_bring_a_transfer_back() {
    let core = core();
    offer(&core, "late");
    answer(&core, "late", ReceiverDecisionChoice::Decline).unwrap();
    assert!(answer(&core, "late", ReceiverDecisionChoice::Accept).is_err());
    assert!(answer(&core, "late", ReceiverDecisionChoice::Decline).is_ok());
    assert_eq!(status(&core, "late"), TransferStatus::Declined);

    offer(&core, "in time");
    answer(&core, "in time", ReceiverDecisionChoice::Accept).unwrap();
    assert_eq!(status(&core, "in time"), TransferStatus::InProgress);
}

#[test]
fn a_resumed_transfer_can_still_fail_when_its_files_cannot_be_saved() {
    let core = core();
    offer(&core, "resumed");
    answer(&core, "resumed", ReceiverDecisionChoice::Accept).unwrap();
    let everything = BTreeMap::from([("f1".to_string(), vec![0, 1])]);
    core.restore_verified_chunks("resumed", &everything).unwrap();
    assert_eq!(status(&core, "resumed"), TransferStatus::VerifyingIntegrity);
    core.fail_transfer("resumed", "The file is open in another program.");
    assert!(matches!(status(&core, "resumed"), TransferStatus::Failed { .. }));
}

#[test]
fn an_interrupted_delivery_is_tried_again_under_a_new_id_but_not_for_ever() {
    let core = core();
    let delivery = |queue_id: &str, interruptions| PendingOfflineDelivery {
        queue_id: queue_id.to_string(),
        target_device_id: "DEVICE".to_string(),
        paths: vec!["report.pdf".to_string()],
        created_unix_ms: T0,
        interruptions,
    };
    core.requeue_offline_delivery(delivery("never began", 0));
    let waiting = core.pending_offline_deliveries();
    assert_eq!(waiting, [delivery("never began", 0)]);

    offer(&core, "broke off");
    core.fail_transfer("broke off", "Connection lost");
    core.requeue_offline_delivery(delivery("broke off", 0));
    let again = core.pending_offline_deliveries().pop().unwrap();
    assert_eq!(again.interruptions, 1);
    assert!(!core.is_transfer_stopped(&again.queue_id), "a stopped id would never be sent");

    core.requeue_offline_delivery(delivery("broke off", MAX_OFFLINE_DELIVERY_INTERRUPTIONS));
    offer(&core, "refused");
    answer(&core, "refused", ReceiverDecisionChoice::Decline).unwrap();
    core.requeue_offline_delivery(delivery("refused", 0));
    assert_eq!(core.pending_offline_deliveries().len(), 2);
}

#[test]
fn the_vpn_setting_counts_at_once() {
    let core = core();
    let adapter = |name: &str, ip: &str| NetworkInterfaceInfo {
        name: name.to_string(),
        ip_address: ip.to_string(),
        is_loopback: false,
        is_up: true,
        is_vpn_or_tunnel: name.starts_with("tun"),
    };
    let interfaces = vec![adapter("wlan0", "192.168.1.20"), adapter("tun0", "10.8.0.2")];
    core.dispatch(CoreCommand::NotifyNetworkChanged { interfaces }, T0).unwrap();
    assert_eq!(core.state_snapshot(T0).local_ips, ["192.168.1.20"]);
    let set_ignored = |ignore_vpn| {
        let settings = core.state_snapshot(T0).settings;
        core.dispatch(
            CoreCommand::UpdateNetworkConfig {
                multicast_address: settings.multicast_address,
                discovery_port: settings.discovery_port,
                transfer_port: settings.transfer_port,
                browser_share_port: settings.browser_share_port,
                ignore_vpn,
                encryption_enabled: settings.encryption_enabled,
            },
            T0,
        )
        .unwrap();
        core.state_snapshot(T0).local_ips
    };
    assert_eq!(set_ignored(false), ["192.168.1.20", "10.8.0.2"]);
    assert_eq!(set_ignored(true), ["192.168.1.20"]);
}

#[test]
fn files_of_the_same_name_all_stay_in_the_archive() {
    let names = ["photo.jpg", "Photo.jpg", "photo (1).jpg", "a.b/notes", "a.b/notes", ".env", ".env"];
    let mut sources: Vec<_> = names.map(|name| (name.to_string(), PathBuf::new())).into();
    make_zip_names_unique(&mut sources);
    let names: Vec<_> = sources.iter().map(|(name, _)| name.as_str()).collect();
    assert_eq!(
        names,
        [
            "photo.jpg",
            "Photo (1).jpg",
            "photo (1) (1).jpg",
            "a.b/notes",
            "a.b/notes (1)",
            ".env",
            ".env (1)"
        ]
    );
}

/// Another program has the old file open, which on Windows keeps it from being replaced.
#[cfg(windows)]
#[tokio::test]
async fn a_file_that_cannot_be_replaced_is_not_lost() {
    use std::os::windows::fs::OpenOptionsExt;
    let dir = std::env::temp_dir().join(format!("nexsend_overwrite_{}", rand::random::<u32>()));
    std::fs::create_dir_all(&dir).unwrap();
    let old = dir.join("report.txt");
    let staged = StagedIncomingFile {
        part_path: dir.join("report.part"),
        final_parent: dir.clone(),
        desired_name: "report.txt".to_string(),
        effective_base: dir.clone(),
    };
    std::fs::write(&old, "old").unwrap();
    // Reading and deleting are allowed to others, as virus scanners do, but not replacing.
    let open = || std::fs::OpenOptions::new().read(true).share_mode(1).open(&old).unwrap();

    std::fs::write(&staged.part_path, "new").unwrap();
    let held = open();
    assert!(finalize_incoming_part_file(&core(), &staged, 3, None).await.is_err());
    drop(held);
    assert_eq!(std::fs::read_to_string(&old).unwrap(), "old");

    std::fs::write(&staged.part_path, "new").unwrap();
    let held = open();
    let release = async {
        tokio::time::sleep(std::time::Duration::from_millis(300)).await;
        drop(held);
    };
    let core = core();
    let (saved, ()) = tokio::join!(finalize_incoming_part_file(&core, &staged, 3, None), release);
    assert_eq!(std::fs::read_to_string(saved.unwrap()).unwrap(), "new");
    std::fs::remove_dir_all(&dir).unwrap();
}
