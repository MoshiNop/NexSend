//! Finding devices, keeping them listed and reaching them while networks change.

use crate::boundary::{CoreCommand, CoreEvent, RelayConnectionPhase, RelayConnectionStatus};
use crate::crypto::{TrustLevel, TrustStore};
use crate::diagnostics::{
    analyze_diagnostics, DiagnosticFinding, DiagnosticProbeInput, DiagnosticReport,
    DiagnosticSeverity, Evidence, NetworkEvidence, CLOCK_SKEW_MESSAGE,
};
use crate::discovery::{
    is_cellular_interface_name, is_safe_local_interface, is_usable_local_interface,
    settle_self_assigned_addresses, DiscoveryMethod, DiscoveryRegistry, NetworkInterfaceInfo, VisibilityMode,
};
use crate::error::CoreError;
use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
use crate::net_discovery::{
    arrived_over_mobile_data, broadcast_targets_from, is_other_device_among, looks_like_vpn_or_virtual_adapter, machine_adapter_name,
    mdns_socket_hears_announcements,
    refresh_mdns_socket, silent_peer_probe_targets, BeaconKind,
    DiscoveryBeacon, UdpDiscoveryNode,
};
use crate::local_routes::{network_among, LocalRoute, SYSTEM_CHOICE};
use crate::net_transport::{send_files_over_lan, OutgoingFileSpec};
use crate::protocol_adapter::ProtocolRegistry;
use crate::relay_net::RelayServer;
use crate::runtime::{NexSendRuntime, RuntimeConfig, SweepSchedule};
use crate::settings::{AppSettings, QuickSaveMode};
use crate::subnet_sweep::SweepKind;
use crate::transfer::TransferContentKind;
use crate::transport::{TransportEndpoint, TransportKind, TransportManager};
use crate::NexSendCore;
use std::net::{Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::{TcpListener, UdpSocket};

const T0: u64 = 1_000_000;
const DEAD: &str = "10.0.0.5:53319";
const LIVE: &str = "10.0.0.9:53319";

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_millis() as u64
}

fn identity(name: &str) -> LocalDeviceIdentity {
    LocalDeviceIdentity::generate(name, "laptop", DeviceFormFactor::Laptop, DevicePlatform::Windows)
}

fn core_named(name: &str) -> NexSendCore {
    core_with(AppSettings {
        device_name: name.to_string(),
        visibility_mode: VisibilityMode::Everyone,
        quick_save_mode: QuickSaveMode::On,
        require_sas_verification_on_first_connect: false,
        enable_localsend_compat: false,
        enable_pairdrop_compat: false,
        ..AppSettings::default()
    })
}

fn core_with(settings: AppSettings) -> NexSendCore {
    NexSendCore::new(
        settings,
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "192.168.1.20",
        None,
    )
}

fn endpoint(kind: TransportKind, address: &str) -> TransportEndpoint {
    TransportEndpoint { kind, address: address.to_string(), rtt_ms: Some(2) }
}

fn hear(core: &NexSendCore, peer: &LocalDeviceIdentity, kind: TransportKind, addr: &str, now: u64) {
    core.notify_peer_discovered(
        peer.profile.clone(),
        DiscoveryMethod::UdpBroadcast,
        vec![endpoint(kind, addr)],
        now,
    );
}

fn interface(name: &str, ip: &str) -> NetworkInterfaceInfo {
    NetworkInterfaceInfo {
        name: name.to_string(),
        ip_address: ip.to_string(),
        is_loopback: false,
        is_up: true,
        is_vpn_or_tunnel: false,
    }
}

fn loopback_config(dir: PathBuf) -> RuntimeConfig {
    RuntimeConfig {
        discovery_bind_addr: "127.0.0.1:0".parse().unwrap(),
        transfer_bind_addr: "127.0.0.1:0".parse().unwrap(),
        browser_share_bind_addr: "127.0.0.1:0".parse().unwrap(),
        download_dir: dir,
        heartbeat_interval: Duration::from_millis(100),
    }
}

fn temp_dir(prefix: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("{prefix}_{}", rand::random::<u64>()));
    std::fs::create_dir_all(&dir).unwrap();
    dir
}

// --- A1: addresses -------------------------------------------------------------------------

#[test]
fn a_device_that_left_one_of_two_networks_is_reached_on_the_other() {
    for order in [[DEAD, LIVE], [LIVE, DEAD]] {
        let core = core_named("Sender");
        let peer = identity("Peer");
        let id = &peer.profile.device_id;
        for addr in order {
            hear(&core, &peer, TransportKind::Lan, addr, T0);
        }
        // Three beacons on the live address are enough to prefer it.
        for beat in 1..=3 {
            hear(&core, &peer, TransportKind::Lan, LIVE, T0 + beat * 2_000);
        }
        let device = core.discovered_peer(id).unwrap();
        assert_eq!(device.endpoints.len(), 2, "one missed beacon must not cost an address");
        assert_eq!(device.endpoints[0].address, LIVE, "Android takes the first address");
        let best = TransportManager::default();
        assert_eq!(best.select_best_endpoint(&device.endpoints).unwrap().address, LIVE);
        let target = ProtocolRegistry::with_default_adapters()
            .resolve_target_for_device(&core, id)
            .unwrap();
        assert_eq!(target.endpoint, LIVE, "the Windows app takes the resolved target");

        for beat in 4..=6 {
            hear(&core, &peer, TransportKind::Lan, LIVE, T0 + beat * 2_000);
        }
        let device = core.discovered_peer(id).unwrap();
        assert_eq!(device.endpoints.len(), 1, "the dead address is forgotten");
    }
}

#[test]
fn a_device_on_two_networks_does_not_switch_address_with_every_beacon() {
    let core = core_named("Sender");
    let peer = identity("Peer");
    let mut first = Vec::new();
    for beat in 0..10 {
        for (offset, addr) in [(0, LIVE), (900, "192.168.7.3:53319")] {
            hear(&core, &peer, TransportKind::Lan, addr, T0 + beat * 2_000 + offset);
            let device = core.discovered_peer(&peer.profile.device_id).unwrap();
            first.push(device.endpoints[0].address.clone());
        }
    }
    assert!(first.iter().all(|addr| addr == LIVE), "{first:?}");
}

#[test]
fn a_disabled_transport_is_never_the_first_address() {
    let core = core_with(AppSettings {
        enable_lan_wifi: true,
        enable_wifi_direct: false,
        ..AppSettings::default()
    });
    let peer = identity("Peer");
    hear(&core, &peer, TransportKind::WifiDirect, "192.168.49.1:53319", T0);
    hear(&core, &peer, TransportKind::Bluetooth, "AA:BB:CC:DD:EE:FF", T0);
    let device = core.discovered_peer(&peer.profile.device_id).unwrap();
    assert_eq!(device.endpoints[0].kind, TransportKind::Bluetooth);
}

/// A loopback address nothing listens on.
async fn closed_address() -> SocketAddr {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    listener.local_addr().unwrap()
}

fn one_file(dir: &std::path::Path, bytes: &[u8]) -> OutgoingFileSpec {
    let path = dir.join("note.bin");
    std::fs::write(&path, bytes).unwrap();
    OutgoingFileSpec {
        file_id: "f1".to_string(),
        relative_path: "note.bin".to_string(),
        local_disk_path: path,
        mime_type: "application/octet-stream".to_string(),
        content_kind: TransferContentKind::File,
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn files_arrive_when_the_first_address_is_dead() {
    let dir = temp_dir("nexsend_fallback");
    let received = dir.join("received");
    let receiver = core_named("Receiver");
    let runtime = NexSendRuntime::start(receiver.clone(), loopback_config(received.clone()))
        .await
        .unwrap();
    let dead = closed_address().await;
    let sender = core_named("Sender");
    let peer = receiver.local_identity();
    let now = now_ms();
    hear(&sender, &peer, TransportKind::Lan, &dead.to_string(), now);
    hear(&sender, &peer, TransportKind::Lan, &runtime.transfer_addr.to_string(), now);

    let payload = vec![7u8; 300_000];
    let done = send_files_over_lan(&sender, dead, "tx-fallback", &[one_file(&dir, &payload)], 0)
        .await
        .expect("the other address of the device is used");
    assert_eq!(done.peer_profile.device_id, peer.profile.device_id);
    assert_eq!(std::fs::read(received.join("note.bin")).unwrap(), payload);

    runtime.shutdown().await;
    let _ = std::fs::remove_dir_all(&dir);
}

/// Once a connection is up, a failure must not move the transfer to another address.
#[tokio::test]
async fn an_address_that_answered_is_not_replaced_by_another_one() {
    let dir = temp_dir("nexsend_no_replay");
    let answering = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let other = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let first = answering.local_addr().unwrap();
    let other_addr = other.local_addr().unwrap();
    let contacted = Arc::new(AtomicUsize::new(0));
    let counter = contacted.clone();
    tokio::spawn(async move {
        while let Ok((stream, _)) = answering.accept().await {
            drop(stream);
        }
    });
    tokio::spawn(async move {
        while other.accept().await.is_ok() {
            counter.fetch_add(1, Ordering::SeqCst);
        }
    });
    let sender = core_named("Sender");
    let peer = identity("Peer");
    let now = now_ms();
    hear(&sender, &peer, TransportKind::Lan, &first.to_string(), now);
    hear(&sender, &peer, TransportKind::Lan, &other_addr.to_string(), now);

    let result = send_files_over_lan(&sender, first, "tx-cut", &[one_file(&dir, b"x")], 0).await;
    assert!(result.is_err());
    tokio::time::sleep(Duration::from_millis(100)).await;
    assert_eq!(contacted.load(Ordering::SeqCst), 0);
    let _ = std::fs::remove_dir_all(&dir);
}

// --- A2: silence ---------------------------------------------------------------------------

#[test]
fn a_device_that_misses_four_beacons_stays_listed() {
    let core = core_named("Watcher");
    let peer = identity("Peer");
    let mut events = core.subscribe_events();
    hear(&core, &peer, TransportKind::Lan, LIVE, T0);
    for tick in 1..=5 {
        assert!(core.prune_stale_peers(T0 + tick * 2_000 - 50).is_empty());
    }
    hear(&core, &peer, TransportKind::Lan, LIVE, T0 + 10_000);
    while let Ok(event) = events.try_recv() {
        assert!(!matches!(event, CoreEvent::DeviceLost { .. }));
    }
    assert_eq!(core.prune_stale_peers(T0 + 10_000 + 18_001), [peer.profile.device_id]);
}

#[test]
fn a_silent_device_is_asked_directly_unless_that_would_reveal_us() {
    let mut registry = DiscoveryRegistry::new(VisibilityMode::Everyone);
    let mut trust = TrustStore::default();
    let paired = identity("Paired");
    let stranger = identity("Stranger");
    for (peer, addr) in [(&paired, LIVE), (&stranger, DEAD)] {
        registry.record_peer_observation(
            peer.profile.clone(),
            DiscoveryMethod::UdpBroadcast,
            vec![endpoint(TransportKind::Lan, addr)],
            &mut trust,
            T0,
        );
    }
    trust.set_trust_level(&paired.profile.device_id, TrustLevel::Trusted).unwrap();
    registry.record_peer_observation(
        paired.profile.clone(),
        DiscoveryMethod::UdpBroadcast,
        vec![endpoint(TransportKind::Lan, LIVE)],
        &mut trust,
        T0,
    );

    assert!(registry.silent_peers(T0 + 5_999).is_empty());
    let silent = registry.silent_peers(T0 + 6_000);
    let ask = |mode| silent_peer_probe_targets(&silent, mode, 53318);
    let paired_addr: SocketAddr = "10.0.0.9:53318".parse().unwrap();
    let stranger_addr: SocketAddr = "10.0.0.5:53318".parse().unwrap();
    assert_eq!(ask(VisibilityMode::Everyone), [stranger_addr, paired_addr]);
    assert_eq!(ask(VisibilityMode::ContactsOnly), [paired_addr]);
    assert!(ask(VisibilityMode::Hidden).is_empty());
}

// --- A3 and B3: mobile data and lost networks ----------------------------------------------

#[test]
fn mobile_data_is_never_a_local_network() {
    for name in [
        "rmnet_data0", "rmnet0", "ccmni0", "CCMNI1", "pdp_ip0", "wwan0", "wwp0s20f0u6",
        "v4-rmnet_data1", "r_rmnet_data0", "Cellular",
    ] {
        let iface = interface(name, "10.44.1.7");
        assert!(is_cellular_interface_name(name), "{name}");
        assert!(!is_safe_local_interface(&iface), "{name}");
        assert!(!is_usable_local_interface(&iface, false), "{name} with VPNs allowed");
    }
    // Prefixes only: a name that merely contains one of them is a normal network.
    for name in ["wlan0", "eth0", "ap0", "swlan0", "Wi-Fi", "Ethernet 2", "my-ccmni-lab"] {
        assert!(is_safe_local_interface(&interface(name, "192.168.1.7")), "{name}");
    }
}

#[test]
fn every_new_network_is_swept_and_then_only_while_nobody_is_in_view() {
    let ips = ["127.0.0.1".to_string(), "192.168.1.20".to_string()];
    let other = ["192.168.43.1".to_string()];
    let everyone = VisibilityMode::Everyone;
    let mut sweeps = SweepSchedule::default();

    assert_eq!(sweeps.hosts_due(0, 1, &ips[..1], everyone, false), None, "no network");
    assert_eq!(sweeps.hosts_due(0, 1, &ips, VisibilityMode::Hidden, false), None, "hidden");
    let due: Vec<(u64, usize)> = (0..400)
        .map(|tick| tick * 1_000)
        .filter_map(|now| Some((now, sweeps.hosts_due(now, 1, &ips, everyone, false)?)))
        .collect();
    let repeats = [15_000, 45_000, 105_000, 225_000, 345_000].map(|at| (at, 254));
    assert_eq!(due[0], (0, 1_024));
    assert_eq!(due[1..], repeats);

    let mut due = |now, network, ips: &[String], mode, in_view| {
        sweeps.hosts_due(now, network, ips, mode, in_view)
    };
    assert_eq!(due(500_000, 1, &ips, everyone, true), None, "someone is in view");
    assert_eq!(due(514_000, 1, &ips, everyone, false), None);
    assert_eq!(due(515_000, 1, &ips, everyone, false), Some(254), "they left");
    assert_eq!(due(516_000, 1, &other, everyone, true), Some(1_024), "another network");
    assert_eq!(due(517_000, 2, &other, everyone, true), Some(1_024), "same address, new network");
    assert_eq!(due(518_000, 2, &other, VisibilityMode::ContactsOnly, true), Some(1_024));
}

/// On Android a Wi-Fi without internet is not the default network, so sockets are tied to it.
#[test]
fn an_address_is_reached_over_the_network_it_is_on() {
    let routes: Vec<LocalRoute> = serde_json::from_str(
        r#"[{"ip_address":"192.168.43.7","prefix_len":24,"network_handle":433808986125},
            {"ip_address":"192.168.0.9","prefix_len":16,"network_handle":-5},
            {"ip_address":"10.1.1.1","prefix_len":0,"network_handle":9}]"#,
    )
    .unwrap();
    let network = |ip: &str| network_among(&routes, ip.parse().unwrap());
    assert_eq!(network("192.168.43.1"), 433_808_986_125, "the closest match wins");
    assert_eq!(network("192.168.77.1"), -5i64 as u64);
    for outside in ["10.1.1.2", "8.8.8.8", "255.255.255.255", "224.0.0.167", "fe80::1"] {
        assert_eq!(network(outside), SYSTEM_CHOICE, "{outside}");
    }
}

#[test]
fn strangers_on_the_same_carrier_are_not_answered() {
    let class_c = Ipv4Addr::new(255, 255, 255, 0);
    let mobile = (interface("rmnet_data0", "10.44.1.7"), Ipv4Addr::new(255, 255, 255, 252));
    let hotspot = (interface("ap0", "192.168.43.1"), class_c);
    let from = |interfaces: &[_], ip: &str| arrived_over_mobile_data(interfaces, ip.parse().unwrap());

    let sharing = [mobile.clone(), hotspot.clone()];
    assert!(from(&sharing, "10.44.1.6"));
    assert!(from(&sharing, "10.200.3.4"));
    assert!(!from(&sharing, "192.168.43.77"), "a device on the hotspot");
    assert!(!from(&[hotspot], "10.200.3.4"), "a routed network without mobile data");
}

/// A phone that shares its mobile data as a hotspot is found by the devices that joined it.
#[test]
fn a_hotspot_works_while_mobile_data_is_on() {
    for hotspot in ["ap0", "swlan0", "wlan1", "softap0", "ap_br_swlan0"] {
        assert!(!looks_like_vpn_or_virtual_adapter(hotspot, "", false), "{hotspot}");
        let interfaces =
            vec![interface("rmnet_data0", "10.44.1.7"), interface(hotspot, "192.168.43.1")];
        let targets = broadcast_targets_from(
            interfaces.iter().map(|i| (i.clone(), Ipv4Addr::new(255, 255, 255, 0))).collect(),
            true,
            None,
        );
        let expected = (Ipv4Addr::new(192, 168, 43, 1), Ipv4Addr::new(192, 168, 43, 255));
        assert_eq!(targets, [expected], "{hotspot}");

        let core = core_named("Phone");
        core.dispatch(CoreCommand::NotifyNetworkChanged { interfaces }, T0).unwrap();
        let state = core.state_snapshot(T0);
        assert_eq!(state.local_ips, ["192.168.43.1"], "{hotspot}");
        assert!(state.browser_share.url.contains("192.168.43.1"), "{hotspot}");
    }
}

/// A network card shared with Hyper-V moves its address to an adapter of Hyper-V.
#[test]
fn a_network_card_shared_with_virtual_machines_stays_usable() {
    let virtual_switch = "Hyper-V Virtual Ethernet Adapter #2";
    let is_virtual = looks_like_vpn_or_virtual_adapter;
    for name in ["vEthernet (External LAN)", "vEthernet (Hyper-V bridge)", "Office LAN"] {
        assert!(!is_virtual(name, virtual_switch, true), "{name}");
        assert!(is_virtual(name, virtual_switch, false), "{name} without a gateway");
        assert!(is_safe_local_interface(&interface(name, "192.168.1.7")), "{name}");
    }
    for name in ["vEthernet (Default Switch)", "vEthernet (WSL (Hyper-V firewall))"] {
        assert!(is_virtual(name, virtual_switch, true), "{name}");
        assert!(!is_safe_local_interface(&interface(name, "172.27.224.1")), "{name}");
    }
    for name in ["veth12ab", "br-4f1", "docker0", "tun0", "wg0", "ppp0", "VMware Network Adapter VMnet8"] {
        assert!(is_virtual(name, "", true), "{name}");
        assert!(!is_safe_local_interface(&interface(name, "172.17.0.1")), "{name}");
    }
    for (name, description) in [
        ("Ethernet 3", "Npcap Loopback Adapter"),
        ("Work", "WireGuard Tunnel"),
        ("Ethernet 4", "TAP-Windows Adapter V9"),
    ] {
        assert!(is_virtual(name, description, true), "{description}");
    }
    let named = |name: &str, description| machine_adapter_name(name.to_string(), description);
    assert_eq!(
        named("Ethernet 2", "VirtualBox Host-Only Ethernet Adapter"),
        "VirtualBox (Ethernet 2)"
    );
    assert_eq!(named("vEthernet (WSL)", virtual_switch), "vEthernet (WSL)");
    assert_eq!(named("Work", "WireGuard Tunnel"), "Work");
    // A computer that is itself a virtual machine.
    assert!(!is_virtual("Ethernet", "Microsoft Hyper-V Network Adapter", true));
}

/// Two computers joined by a cable give themselves an address.
#[test]
fn a_self_assigned_address_counts_only_where_there_is_no_better_one() {
    let mut list = vec![
        interface("Ethernet", "169.254.10.1"),
        interface("Wi-Fi", "169.254.20.1"),
        interface("Wi-Fi", "192.168.1.7"),
        interface("vEthernet (WSL)", "169.254.30.1"),
    ];
    settle_self_assigned_addresses(&mut list, |iface| iface);
    let order: Vec<_> = list.iter().map(|iface| iface.ip_address.as_str()).collect();
    assert_eq!(order, ["192.168.1.7", "169.254.10.1", "169.254.30.1"]);

    let core = core_named("Laptop");
    let interfaces = vec![interface("Ethernet", "169.254.10.1"), interface("Wi-Fi", "192.168.1.7")];
    core.dispatch(CoreCommand::NotifyNetworkChanged { interfaces }, T0).unwrap();
    let state = core.state_snapshot(T0);
    assert_eq!(state.local_ips, ["192.168.1.7", "169.254.10.1"]);
    assert!(state.browser_share.url.contains("192.168.1.7"));

    let interfaces = vec![interface("Ethernet", "169.254.10.1")];
    core.dispatch(CoreCommand::NotifyNetworkChanged { interfaces }, T0).unwrap();
    assert_eq!(core.state_snapshot(T0).local_ips, ["169.254.10.1"]);
}

#[test]
fn losing_the_local_network_clears_the_old_address() {
    let core = core_named("Phone");
    let change = |interfaces| {
        core.dispatch(CoreCommand::NotifyNetworkChanged { interfaces }, T0).unwrap();
        core.state_snapshot(T0)
    };
    let on_wifi = change(vec![interface("wlan0", "192.168.1.7"), interface("ccmni0", "10.44.1.7")]);
    assert_eq!(on_wifi.local_ips, ["192.168.1.7"]);
    assert!(on_wifi.browser_share.url.contains("192.168.1.7"));

    let on_mobile_data = change(vec![interface("ccmni0", "10.44.1.7")]);
    assert_eq!(on_mobile_data.local_ips, ["127.0.0.1"]);
    for shown in [&on_mobile_data.browser_share.url, &on_mobile_data.local_pairing_uri] {
        assert!(!shown.contains("192.168.1.7") && !shown.contains("10.44.1.7"), "{shown}");
    }
}

// --- A4: clocks ----------------------------------------------------------------------------

#[tokio::test]
async fn a_wrong_clock_is_reported_but_the_device_is_not_added() {
    let core = core_named("Watcher");
    let node = UdpDiscoveryNode::bind("127.0.0.1:0".parse().unwrap(), core.local_identity(), 1)
        .await
        .unwrap();
    let from = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    let mut events = core.subscribe_events();
    let peer = identity("Wrong clock");
    let ten_minutes_ago = now_ms() - 600_000;
    let beacon = DiscoveryBeacon::new_signed_with_options(
        BeaconKind::Presence, &peer, 53319, ten_minutes_ago, None, None, None,
    );
    let mut forged = beacon.clone();
    forged.profile.display_name = "Somebody else".to_string();

    let mut deliver = async |beacon: &DiscoveryBeacon| {
        from.send_to(&serde_json::to_vec(beacon).unwrap(), node.local_addr().unwrap())
            .await
            .unwrap();
        assert!(node.recv_and_process_once(&core).await.unwrap().is_none());
        let mut banners = 0;
        while let Ok(event) = events.try_recv() {
            match event {
                CoreEvent::ErrorBanner { user_message } => {
                    assert_eq!(user_message, CLOCK_SKEW_MESSAGE);
                    banners += 1;
                }
                other => panic!("unexpected {other:?}"),
            }
        }
        tokio::time::sleep(Duration::from_millis(1_050)).await;
        banners
    };
    assert_eq!(deliver(&forged).await, 0, "a bad signature is not worth a word");
    assert_eq!(deliver(&beacon).await, 1);
    assert_eq!(deliver(&beacon).await, 0, "the notice is not repeated");

    let snapshot = core.state_snapshot(now_ms());
    assert!(snapshot.nearby_devices.is_empty());
    assert!(snapshot.trusted_devices.is_empty());

    let events = core
        .dispatch(
            CoreCommand::RunDiagnostics {
                probe: DiagnosticProbeInput {
                    platform: DevicePlatform::Windows,
                    interfaces: vec![interface("Wi-Fi", "192.168.1.7")],
                    tcp_listener_reachable: true,
                    android_multicast_lock_held: true,
                    firewall_rule_installed: true,
                },
            },
            now_ms(),
        )
        .unwrap();
    let Some(CoreEvent::DiagnosticReportReady { report }) = events.first() else {
        panic!("expected a report");
    };
    assert!(!report.overall_healthy);
    assert!(report.findings.iter().any(|f| f.check_id == "network.clock"));
}

// --- Beacons that go out less often ----------------------------------------------------------

#[test]
fn a_device_that_announces_itself_rarely_is_not_forgotten_early() {
    let core = core_named("Watcher");
    let slow = identity("Slow");
    let usual = identity("Usual");
    core.note_beacon_interval(&slow.profile.device_id, Some(10), T0);
    core.note_beacon_interval(&usual.profile.device_id, Some(2), T0);
    for peer in [&slow, &usual] {
        hear(&core, peer, TransportKind::Lan, LIVE, T0);
    }
    let silent = |at: u64| -> Vec<String> {
        core.silent_peers(T0 + at).into_iter().map(|d| d.profile.display_name).collect()
    };
    assert_eq!(silent(6_000), ["Usual"]);
    assert_eq!(silent(14_999), ["Usual"]);
    assert_eq!(silent(15_000).len(), 2);
    assert_eq!(core.prune_stale_peers(T0 + 18_001), [usual.profile.device_id]);
    assert!(core.prune_stale_peers(T0 + 35_000).is_empty());
    assert_eq!(core.prune_stale_peers(T0 + 35_001).len(), 1);

    // Whatever a device claims, it is not kept for ever.
    core.note_beacon_interval(&slow.profile.device_id, Some(u64::MAX), T0);
    hear(&core, &slow, TransportKind::Lan, LIVE, T0);
    assert_eq!(core.prune_stale_peers(T0 + 105_001).len(), 1);
}

#[test]
fn a_rarely_heard_device_on_two_networks_keeps_both_addresses() {
    let core = core_named("Sender");
    let peer = identity("Peer");
    core.note_beacon_interval(&peer.profile.device_id, Some(10), T0);
    for beat in 0..5 {
        for (offset, addr) in [(0, LIVE), (900, "192.168.7.3:53319")] {
            hear(&core, &peer, TransportKind::Lan, addr, T0 + beat * 10_000 + offset);
            let device = core.discovered_peer(&peer.profile.device_id).unwrap();
            assert_eq!(device.endpoints[0].address, LIVE);
        }
    }
    assert_eq!(core.discovered_peer(&peer.profile.device_id).unwrap().endpoints.len(), 2);
}

#[test]
fn beacons_rest_only_when_nobody_needs_them() {
    let core = core_named("Phone");
    let background = |yes| {
        core.dispatch(CoreCommand::SetAppInBackground { in_background: yes }, T0).unwrap();
    };
    assert!(!core.beacons_may_rest(T0), "the app is in front");
    background(true);
    assert!(core.beacons_may_rest(T0));

    core.note_scan(T0);
    assert!(!core.beacons_may_rest(T0 + 59_999), "someone just searched");
    assert!(core.beacons_may_rest(T0 + 60_000));

    let now = T0 + 100_000;
    let peer = identity("Peer");
    core.note_beacon_interval(&peer.profile.device_id, Some(2), now);
    assert!(core.beacons_may_rest(now));
    core.note_beacon_interval(&peer.profile.device_id, None, now);
    assert!(!core.beacons_may_rest(now + 599_999), "an older version may be there, but hidden");
    let now = now + 600_000;
    assert!(core.beacons_may_rest(now));

    background(false);
    assert!(!core.beacons_may_rest(now));
    let command: CoreCommand =
        serde_json::from_str(r#"{"command":"set_app_in_background","in_background":true}"#)
            .expect("the Android app sends this text");
    assert_eq!(command, CoreCommand::SetAppInBackground { in_background: true });
}

#[tokio::test]
async fn beacons_of_old_and_new_versions_understand_each_other() {
    #[derive(serde::Deserialize)]
    struct OldBeacon {
        kind: BeaconKind,
        profile: crate::identity::DeviceProfile,
        signature_hex: String,
    }
    let sender = identity("New");
    let node = UdpDiscoveryNode::bind("127.0.0.1:0".parse().unwrap(), sender.clone(), 1)
        .await
        .unwrap();
    node.set_beacon_interval_secs(10);
    let to = UdpSocket::bind("127.0.0.1:0").await.unwrap();
    node.send_beacon(BeaconKind::Presence, to.local_addr().unwrap()).await.unwrap();
    let mut buf = [0u8; 8192];
    let (len, _) = to.recv_from(&mut buf).await.unwrap();
    let beacon: DiscoveryBeacon = serde_json::from_slice(&buf[..len]).unwrap();
    assert!(beacon.verify());
    assert_eq!((beacon.next_beacon_secs, beacon.announcement), (Some(10), Some(false)));
    let old: OldBeacon = serde_json::from_slice(&buf[..len]).unwrap();
    assert_eq!(old.kind, BeaconKind::Presence);
    assert_eq!(old.profile, sender.profile);
    assert_eq!(old.signature_hex, beacon.signature_hex);

    let from_old = DiscoveryBeacon::new_signed_with_options(
        BeaconKind::Presence, &sender, 1, now_ms(), None, None, None,
    );
    let text = serde_json::to_string(&from_old).unwrap();
    assert!(!text.contains("next_beacon_secs") && !text.contains("announcement"));
    let read: DiscoveryBeacon = serde_json::from_str(&text).unwrap();
    assert!(read.verify() && read.next_beacon_secs.is_none());
}

/// A round of questions is slow, can be stopped, and never sends an outdated beacon.
#[tokio::test]
async fn a_scan_is_paced_and_ends_when_the_device_hides() {
    let core = core_named("Scanner");
    let node = UdpDiscoveryNode::bind("127.0.0.1:0".parse().unwrap(), core.local_identity(), 1)
        .await
        .unwrap();
    let scan = || {
        node.sweep_local_networks(&core, SweepKind::UserScan, 254, None, Some([127, 0, 0]))
    };
    let started = std::time::Instant::now();
    scan().await;
    let took = started.elapsed();
    assert!(took >= Duration::from_millis(1_600), "{took:?}");

    let started = std::time::Instant::now();
    let hide = async {
        tokio::time::sleep(Duration::from_millis(250)).await;
        let mode = VisibilityMode::Hidden;
        core.dispatch(CoreCommand::SetVisibilityMode { mode }, now_ms()).unwrap();
    };
    tokio::join!(scan(), hide);
    assert!(started.elapsed() < Duration::from_millis(1_000), "{:?}", started.elapsed());

    let started = std::time::Instant::now();
    let switch_off = async {
        tokio::time::sleep(Duration::from_millis(250)).await;
        core.dispatch(CoreCommand::SetServerRunning { running: false }, now_ms()).unwrap();
    };
    tokio::join!(scan(), switch_off);
    assert!(started.elapsed() < Duration::from_millis(1_000), "{:?}", started.elapsed());
}

// --- Honest network check ----------------------------------------------------------------------

fn check(evidence: &NetworkEvidence, now: u64, change: impl Fn(&mut DiagnosticProbeInput)) -> DiagnosticReport {
    let mut probe = DiagnosticProbeInput {
        platform: DevicePlatform::Windows,
        interfaces: vec![interface("Wi-Fi", "192.168.1.7")],
        tcp_listener_reachable: true,
        android_multicast_lock_held: true,
        firewall_rule_installed: true,
    };
    change(&mut probe);
    analyze_diagnostics(&probe, evidence, true, now)
}

fn finding<'a>(report: &'a DiagnosticReport, id: &str) -> Option<&'a DiagnosticFinding> {
    report.findings.iter().find(|finding| finding.check_id == id)
}

#[test]
fn the_network_check_claims_only_what_was_seen() {
    let reach = |evidence: &NetworkEvidence, now| {
        let report = check(evidence, now, |_| {});
        let finding = finding(&report, "network.other_devices").unwrap();
        (report.overall_healthy, report.others_heard, finding.severity)
    };
    use DiagnosticSeverity::{Healthy, NotConfirmed, Warning};

    let nothing = NetworkEvidence::default();
    assert_eq!(reach(&nothing, T0), (true, false, NotConfirmed));

    for kind in [Evidence::Announcement, Evidence::Mdns, Evidence::Unclear] {
        let mut evidence = NetworkEvidence::default();
        evidence.note(kind, 1, T0);
        assert_eq!(reach(&evidence, T0 + 1_000), (true, true, Healthy), "{kind:?}");
        assert_eq!(reach(&evidence, T0 + 600_000), (true, false, NotConfirmed), "too old");
        assert_eq!(reach(&evidence.on_network(2), T0), (true, false, NotConfirmed), "elsewhere");
    }

    let mut answers = NetworkEvidence::default();
    for beat in 0..20 {
        answers.note(Evidence::DirectOnly, 1, T0 + beat * 2_000);
    }
    assert_eq!(reach(&answers, T0 + 30_000), (true, true, Healthy), "too early to tell");
    assert_eq!(reach(&answers, T0 + 40_000), (false, true, Warning), "broadcasts are dropped");
    let mut unclear = answers.clone();
    unclear.note(Evidence::Unclear, 1, T0 + 39_000);
    assert_eq!(reach(&unclear, T0 + 40_000), (true, true, Healthy), "may have been a broadcast");
    answers.note(Evidence::Announcement, 1, T0 + 41_000);
    assert_eq!(reach(&answers, T0 + 42_000), (true, true, Healthy));
}

#[test]
fn the_network_check_reports_a_closed_port_and_believes_a_real_connection() {
    let nothing = NetworkEvidence::default();
    let closed = check(&nothing, T0, |probe| probe.tcp_listener_reachable = false);
    assert!(!closed.overall_healthy);
    assert_eq!(
        finding(&closed, "app.receiving").unwrap().severity,
        DiagnosticSeverity::ActionRequired
    );

    let blocked = |probe: &mut DiagnosticProbeInput| probe.firewall_rule_installed = false;
    assert!(finding(&check(&nothing, T0, blocked), "desktop.firewall").is_some());
    let mut connected = NetworkEvidence::default();
    connected.note(Evidence::IncomingConnection, 1, T0);
    let report = check(&connected, T0 + 1_000, blocked);
    assert!(finding(&report, "desktop.firewall").is_none(), "a device got through");
    assert!(report.overall_healthy && report.others_heard);

    // Networks of virtual machines are not a VPN.
    let with = |name: &'static str| {
        let report = check(&nothing, T0, |probe| {
            probe.interfaces.push(NetworkInterfaceInfo {
                is_vpn_or_tunnel: true,
                ..interface(name, "172.20.0.1")
            });
        });
        finding(&report, "network.vpn").is_some()
    };
    assert!(!with("vEthernet (WSL)") && !with("docker0"));
    assert!(with("wg0") && with("Work VPN"));
}

#[test]
fn only_other_devices_on_a_real_network_count_as_evidence() {
    let class_c = Ipv4Addr::new(255, 255, 255, 0);
    let interfaces = [
        (interface("Wi-Fi", "192.168.1.7"), class_c),
        (interface("vEthernet (WSL)", "172.27.224.1"), Ipv4Addr::new(255, 255, 240, 0)),
    ];
    let counts = |ip: &str| is_other_device_among(&interfaces, ip.parse().unwrap());
    assert!(counts("192.168.1.8"));
    for ip in ["192.168.1.7", "172.27.224.1", "172.27.230.9", "10.0.0.8", "127.0.0.1", "fe80::1"] {
        assert!(!counts(ip), "{ip}");
    }
}

// --- A5: mDNS ------------------------------------------------------------------------------

#[tokio::test]
async fn the_mdns_socket_recovers_from_a_failed_start() {
    let after_failure = refresh_mdns_socket(None, &[]).await;
    assert!(after_failure.is_some());
    // Where another program keeps port 5353 to itself there is nothing to recover to.
    if mdns_socket_hears_announcements(after_failure.as_ref()) {
        let other_port = UdpSocket::bind("127.0.0.1:0").await.ok();
        assert!(!mdns_socket_hears_announcements(other_port.as_ref()));
        let recovered = refresh_mdns_socket(other_port, &[]).await;
        assert!(mdns_socket_hears_announcements(recovered.as_ref()));
        let again = refresh_mdns_socket(recovered, &[]).await;
        assert!(mdns_socket_hears_announcements(again.as_ref()));
    }
}

// --- A7: relay address and state -----------------------------------------------------------

async fn wait_for_relay(
    core: &NexSendCore,
    what: &str,
    wanted: impl Fn(&RelayConnectionStatus) -> bool,
) {
    let mut last = RelayConnectionStatus::default();
    for _ in 0..100 {
        last = core.state_snapshot(now_ms()).relay_status;
        if wanted(&last) {
            return;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    panic!("{what}: {last:?}");
}

fn use_relay(core: &NexSendCore, enabled: bool, server: &str) -> Result<(), CoreError> {
    let mut settings = core.state_snapshot(now_ms()).settings;
    settings.enable_internet_relay_opt_in = enabled;
    settings.relay_server_url = server.to_string();
    core.dispatch(CoreCommand::UpdateSettings { settings }, now_ms()).map(|_| ())
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn the_relay_state_follows_the_connection() {
    let dir = temp_dir("nexsend_relay_state");
    let core = core_named("Phone");
    let runtime = NexSendRuntime::start(core.clone(), loopback_config(dir.clone())).await.unwrap();
    use RelayConnectionPhase::{Connected, Failed, Off};

    use_relay(&core, true, "").unwrap();
    wait_for_relay(&core, "no address", |s| s.phase == Failed && s.reason.is_some()).await;

    let relay = RelayServer::bind("127.0.0.1:0".parse().unwrap()).await.unwrap().spawn();
    let port = relay.local_addr.port();
    use_relay(&core, true, &format!("localhost:{port}")).unwrap();
    wait_for_relay(&core, "relay by name", |s| s.phase == Connected && s.reason.is_none()).await;

    relay.shutdown().await;
    wait_for_relay(&core, "relay gone", |s| s.phase == Failed && s.reason.is_some()).await;
    let relay = RelayServer::bind(SocketAddr::from(([127, 0, 0, 1], port))).await.unwrap().spawn();
    wait_for_relay(&core, "relay back", |s| s.phase == Connected).await;

    use_relay(&core, false, &format!("localhost:{port}")).unwrap();
    wait_for_relay(&core, "switched off", |s| s.phase == Off).await;

    relay.shutdown().await;
    runtime.shutdown().await;
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn an_unusable_relay_address_is_refused_when_it_is_saved() {
    let core = core_named("Phone");
    use_relay(&core, false, " relay.example.com:53325 ").unwrap();
    let refused = use_relay(&core, false, "relay.example.com:0");
    assert!(matches!(refused, Err(CoreError::InvalidConfiguration { .. })));
    let saved = core.state_snapshot(T0).settings.relay_server_url;
    assert_eq!(saved, "relay.example.com:53325");

    // One stored by an earlier version must not get in the way of other settings.
    let old = core_with(AppSettings {
        relay_server_url: "not an address".to_string(),
        ..AppSettings::default()
    });
    use_relay(&old, false, "not an address").unwrap();
    use_relay(&old, false, "").unwrap();
}
