//! Headless CLI and live network transfer runner for `nexsend-core`.

use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::net_discovery::{BeaconKind, UdpDiscoveryNode};
use nexsend_core::net_transport::{
    receive_once_over_lan, send_files_over_lan, OutgoingFileSpec,
};
use nexsend_core::settings::AppSettings;
use nexsend_core::transfer::TransferContentKind;
use nexsend_core::NexSendCore;
use std::collections::BTreeMap;
use std::net::SocketAddr;
use tokio::net::TcpListener;

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mode = args.get(1).map(String::as_str).unwrap_or("demo");

    let mut desktop_settings = AppSettings::default();
    desktop_settings.device_name = "NexSend Windows PC".to_string();

    let windows_core = NexSendCore::new(
        desktop_settings,
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );

    if mode == "snapshot" {
        let snap = windows_core.state_snapshot(1_000);
        println!("{}", serde_json::to_string_pretty(&snap).unwrap());
        return;
    }

    if mode == "serve-web" {
        let save_dir = std::env::current_dir()
            .unwrap()
            .join("target")
            .join("browser_uploads");
        let server = nexsend_core::net_web_share::BrowserShareHttpServer::bind(
            "127.0.0.1:53320".parse().unwrap(),
            save_dir.clone(),
        )
        .await
        .expect("bind browser share server on 127.0.0.1:53320");
        println!(
            "NexSend Browser Share running at http://{} (uploads -> {})",
            server.local_addr().unwrap(),
            save_dir.display()
        );
        loop {
            let _ = server.accept_and_serve_once(&windows_core).await;
        }
    }

    println!("=== NexSend Milestone 2: Live Discovery + Encrypted LAN Transfer ===");

    let mut android_settings = AppSettings::default();
    android_settings.device_name = "Pixel 9 Pro (Android)".to_string();
    let android_core = NexSendCore::new(
        android_settings,
        DeviceFormFactor::Phone,
        DevicePlatform::Android,
        "127.0.0.1",
        None,
    );

    // 1. Bind live TCP transfer listener on Windows & UDP discovery sockets on both peers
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
        windows_core.local_identity(),
        windows_tcp_addr.port(),
    )
    .await
    .expect("bind Windows UDP");

    // 2. Signed UDP Probe & Presence exchange
    android_udp
        .send_beacon(BeaconKind::Probe, windows_udp.local_addr().unwrap())
        .await
        .unwrap();
    windows_udp
        .recv_and_process_once(&windows_core)
        .await
        .unwrap();
    android_udp
        .recv_and_process_once(&android_core)
        .await
        .unwrap();

    let android_snap = android_core.state_snapshot(2_000);
    let peer = &android_snap.nearby_devices[0];
    println!(
        "[Discovery] Android found '{}' at {} ({})",
        peer.profile.display_name, peer.endpoints[0].address, peer.connection_quality_label
    );

    // 3. Prepare a multi-chunk file and send it over X25519 + ChaCha20-Poly1305 encrypted TCP
    let temp_dir = std::env::temp_dir().join(format!("nexsend_cli_{}", rand::random::<u32>()));
    let src_dir = temp_dir.join("src");
    let dst_dir = temp_dir.join("dst");
    tokio::fs::create_dir_all(&src_dir).await.unwrap();

    let sample_file = src_dir.join("demo_photo.jpg");
    let sample_bytes: Vec<u8> = (0..65_536u32).map(|i| (i % 253) as u8).collect();
    tokio::fs::write(&sample_file, &sample_bytes).await.unwrap();

    let recv_core = windows_core.clone();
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
