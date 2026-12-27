//! End-to-end wire-level compatibility integration tests for LocalSend v2.2 and PairDrop v1.11.2.

use crate::boundary::{CoreCommand, CoreEvent};
use crate::discovery::{
    DiscoveryMethod, DiscoveryRegistry, PeerProtocolKind, VisibilityMode, LOCALSEND_STALE_TIMEOUT_MS,
    STALE_DEVICE_TIMEOUT_MS,
};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile};
use crate::localsend_compat::{
    connect_localsend_client_stream, note_missed_localsend_check, register_localsend_endpoint_meta,
    send_localsend_request_once, send_text_to_localsend_peer, send_to_localsend_v2_peer, LocalSendEndpointMeta,
    LocalSendHttpServer, LocalSendPeerDto, LocalSendTlsIdentity,
};
use crate::net_transport::OutgoingFileSpec;
use crate::pairdrop_compat::{
    cyrb53, pairdrop_connection_hash, send_files_to_pairdrop_peer, send_text_to_pairdrop_peer,
    spawn_runtime_pairdrop_loop, PAIRDROP_CHUNK_SIZE, PAIRDROP_PARTITION_SIZE,
};
use crate::runtime::{NexSendRuntime, RuntimeConfig};
use crate::settings::{AppSettings, QuickSaveMode};
use crate::transfer::{TransferContentKind, TransferItemManifest};
use crate::transport::{TransportEndpoint, TransportKind};
use crate::web_share::BrowserSharedItem;
use crate::NexSendCore;
use base64::Engine as _;
use futures_util::{SinkExt, StreamExt};
use rand::RngCore;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use str0m::change::SdpOffer;
use str0m::channel::ChannelId;
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event as RtcEvent, Input, Output, Rtc};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, UdpSocket};
use tokio::sync::{mpsc, watch};
use tokio_tungstenite::tungstenite::Message as WsMessage;

fn temp_test_dir(prefix: &str) -> PathBuf {
    let mut r = [0u8; 6];
    rand::rngs::OsRng.fill_bytes(&mut r);
    let p = std::env::temp_dir().join(format!("{prefix}_{}", hex::encode(r)));
    std::fs::create_dir_all(&p).unwrap();
    p
}

fn make_test_core(name: &str, platform: DevicePlatform) -> NexSendCore {
    let settings = AppSettings {
        device_name: name.to_string(),
        visibility_mode: VisibilityMode::Everyone,
        quick_save_mode: QuickSaveMode::On,
        enable_localsend_compat: true,
        enable_pairdrop_compat: true,
        ..AppSettings::default()
    };
    NexSendCore::new(settings, DeviceFormFactor::Desktop, platform, "127.0.0.1", None)
}

#[tokio::test]
async fn test_localsend_https_mtls_pin_chunked_422_retry_and_cancel() {
    let rx_dir = temp_test_dir("nexsend_ls_rx");
    let core = make_test_core("NexSend Receiver", DevicePlatform::Windows);
    core.dispatch(
        CoreCommand::SetLocalSendCompat {
            enabled: true,
            pin: Some("4242".to_string()),
        },
        1_000,
    )
    .unwrap();

    let server = Arc::new(
        LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone())
            .await
            .expect("bind localsend HTTPS server"),
    );
    let addr = server.local_addr();
    let fp = server.fingerprint().expect("TLS fingerprint").to_string();
    assert_eq!(fp.len(), 64);

    let core_srv = core.clone();
    let srv_ref = server.clone();
    let srv_task = tokio::spawn(async move {
        loop {
            if srv_ref.accept_and_serve_once(&core_srv).await.is_err() {
                break;
            }
        }
    });

    // 1. Verify /info over TLS and fingerprint match
    let (code, body, seen_fp) = send_localsend_request_once(
        addr,
        "GET",
        "/api/localsend/v2/info",
        "application/json",
        b"",
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(code, 200);
    assert_eq!(seen_fp.as_deref(), Some(fp.as_str()));
    let info_json: serde_json::Value = serde_json::from_slice(&body).unwrap();
    assert_eq!(info_json["fingerprint"], fp);

    // 2. PIN enforcement: absent PIN -> 401 without exhausting attempts; wrong PIN x3 -> 4th is 429
    let payload = serde_json::json!({
        "info": {
            "alias": "LocalSend Phone",
            "version": "2.2",
            "deviceModel": "Pixel 9 (Android)",
            "deviceType": "mobile",
            "fingerprint": "AABBCCDDEEFF",
            "download": false
        },
        "files": {
            "f1": {
                "id": "f1",
                "fileName": "nested/folder/hello.txt",
                "size": 17,
                "fileType": "text/plain",
                "sha256": format!("{:x}", Sha256::digest(b"hello localsend!\n")).to_ascii_uppercase()
            }
        }
    });
    let payload_bytes = serde_json::to_vec(&payload).unwrap();

    // Missing PIN -> 401 ("PIN required")
    let (c0, _, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(c0, 401);

    // Wrong PIN x3 -> 401, 4th -> 429
    for attempt in 0..4 {
        let (c, _, _) = send_localsend_request_once(
            addr,
            "POST",
            "/api/localsend/v2/prepare-upload?pin=0000",
            "application/json",
            &payload_bytes,
            true,
            Some(fp.clone()),
            Duration::from_secs(5),
        )
        .await
        .unwrap();
        if attempt < 3 {
            assert_eq!(c, 401, "attempt {attempt}");
        } else {
            assert_eq!(c, 429, "4th wrong PIN attempt should return 429 Too Many Requests");
        }
    }

    // Clear PIN for clean upload + chunked + 422 retry verification
    core.dispatch(
        CoreCommand::SetLocalSendCompat {
            enabled: true,
            pin: None,
        },
        1_100,
    )
    .unwrap();

    let (prep_code, prep_body, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(prep_code, 200);
    let prep_json: serde_json::Value = serde_json::from_slice(&prep_body).unwrap();
    let sid = prep_json["sessionId"].as_str().unwrap().to_string();
    let tok = prep_json["files"]["f1"].as_str().unwrap().to_string();

    // Concurrent prepare-upload while session is active -> 409 Conflict
    let (conflict_code, _, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(conflict_code, 409);

    // Upload bad bytes first with Transfer-Encoding: chunked -> 422 checksum mismatch!
    let send_chunked = |bad_or_good: &'static [u8]| {
        let sid_c = sid.clone();
        let tok_c = tok.clone();
        let fp_c = fp.clone();
        async move {
            let (mut s, _) =
                connect_localsend_client_stream(addr, true, Some(fp_c), Duration::from_secs(5))
                    .await
                    .unwrap();
            let req_head = format!(
                "POST /api/localsend/v2/upload?sessionId={sid_c}&fileId=f1&token={tok_c} HTTP/1.1\r\nHost: {addr}\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
            );
            s.write_all(req_head.as_bytes()).await.unwrap();
            let chunk_frame = format!("{:X}\r\n", bad_or_good.len());
            s.write_all(chunk_frame.as_bytes()).await.unwrap();
            s.write_all(bad_or_good).await.unwrap();
            s.write_all(b"\r\n0\r\n\r\n").await.unwrap();
            s.flush().await.unwrap();
            let mut raw = Vec::new();
            s.read_to_end(&mut raw).await.unwrap();
            String::from_utf8_lossy(&raw).to_string()
        }
    };

    let bad_resp = send_chunked(b"wrong localsend!!").await;
    assert!(bad_resp.starts_with("HTTP/1.1 422 "), "got {bad_resp}");

    // Retry with valid bytes -> 200 OK & file saved inside subfolder
    let good_resp = send_chunked(b"hello localsend!\n").await;
    assert!(good_resp.starts_with("HTTP/1.1 200 OK"), "got {good_resp}");
    let expected_file = rx_dir.join("nested").join("folder").join("hello.txt");
    assert_eq!(tokio::fs::read(&expected_file).await.unwrap(), b"hello localsend!\n");

    // Verify /cancel clears active session cleanly and allows a fresh session immediately
    let (p2_code, p2_body, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(p2_code, 200);
    let sid2 = serde_json::from_slice::<serde_json::Value>(&p2_body).unwrap()["sessionId"]
        .as_str()
        .unwrap()
        .to_string();
    let (can_code, _, _) = send_localsend_request_once(
        addr,
        "POST",
        &format!("/api/localsend/v2/cancel?sessionId={sid2}"),
        "application/json",
        b"",
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(can_code, 200);

    // Session cleared -> new prepare-upload is NOT blocked by 409!
    let (p3_code, _, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(p3_code, 200);

    srv_task.abort();
    let _ = LocalSendTlsIdentity::global();
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
}

#[tokio::test]
async fn test_localsend_text_204_prepare_download_and_client_sender() {
    let rx_dir = temp_test_dir("nexsend_ls_rx2");
    let src_dir = temp_test_dir("nexsend_ls_src2");
    let receiver = make_test_core("LS Receiver", DevicePlatform::Linux);
    let sender = make_test_core("LS Sender", DevicePlatform::Windows);

    let mut events = receiver.subscribe_events();
    let server = Arc::new(
        LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone())
            .await
            .unwrap(),
    );
    let addr = server.local_addr();
    let fp = server.fingerprint().unwrap().to_string();

    let rx_srv = receiver.clone();
    let srv_ref = server.clone();
    let srv_task = tokio::spawn(async move {
        loop {
            if srv_ref.accept_and_serve_once(&rx_srv).await.is_err() {
                break;
            }
        }
    });

    // Register remote peer metadata (HTTPS pinned)
    register_localsend_endpoint_meta(LocalSendEndpointMeta {
        addr,
        protocol: "https".to_string(),
        fingerprint: Some(fp.clone()),
        version: "2.2".to_string(),
        download: true,
        device_id: "LS-TEST-RX".to_string(),
        last_seen_unix_ms: 1_000,
    });

    // 1. Outbound NexSend -> LocalSend text snippet (returns 204 No Content directly on prepare-upload)
    let text_summary = send_text_to_localsend_peer(&sender, addr, "tx-ls-text-1", "Quick note 42")
        .await
        .unwrap();
    assert_eq!(text_summary.total_bytes, b"Quick note 42".len() as u64);

    let mut got_text = None;
    for _ in 0..8 {
        if let Ok(Ok(CoreEvent::IncomingTextReceived { text_content, .. })) =
            tokio::time::timeout(Duration::from_millis(300), events.recv()).await
        {
            got_text = Some(text_content);
            break;
        }
    }
    assert_eq!(got_text.as_deref(), Some("Quick note 42"));

    // 2. Outbound NexSend -> LocalSend multi-file folder transfer
    let nested_src = src_dir.join("album");
    std::fs::create_dir_all(&nested_src).unwrap();
    let f1 = nested_src.join("track.bin");
    let data1 = vec![0x5Au8; 300_000];
    std::fs::write(&f1, &data1).unwrap();

    let tx_id = sender.next_transfer_id("tx-ls-files", 1_000);
    let specs = vec![OutgoingFileSpec {
        file_id: "item-1".to_string(),
        relative_path: "album/track.bin".to_string(),
        local_disk_path: f1.clone(),
        mime_type: "application/octet-stream".to_string(),
        content_kind: TransferContentKind::FolderItem,
    }];
    let done = send_to_localsend_v2_peer(&sender, addr, &tx_id, &specs)
        .await
        .unwrap();
    assert_eq!(done.total_bytes, 300_000);
    assert_eq!(
        tokio::fs::read(rx_dir.join("album").join("track.bin"))
            .await
            .unwrap(),
        data1
    );

    // 3. Reverse download API: stage item on receiver & download via /prepare-download + /download
    receiver
        .dispatch(
            CoreCommand::StageSendItem {
                item: TransferItemManifest {
                    file_id: "dl-1".to_string(),
                    relative_path: "track.bin".to_string(),
                    size_bytes: 300_000,
                    mime_type: "application/octet-stream".to_string(),
                    content_kind: TransferContentKind::File,
                    total_chunks: 1,
                    full_file_blake3_hex: String::new(),
                    thumbnail_base64: None,
                    is_executable_warning: false,
                    modified_unix_ms: None,
                },
            },
            1_500,
        )
        .unwrap();
    receiver
        .dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "dl-1".to_string(),
                    display_name: "track.bin".to_string(),
                    local_path: f1.display().to_string(),
                    size_bytes: 300_000,
                    mime_type: "application/octet-stream".to_string(),
                    is_folder: false,
                },
            },
            1_501,
        )
        .unwrap();

    // Regression: while Browser Share is stopped, or gated by visitor approval with no LocalSend
    // PIN, the LocalSend download route must not expose the shared items.
    for make_reachable in [false, true] {
        if make_reachable {
            receiver
                .dispatch(
                    CoreCommand::SetBrowserShareStatus {
                        status: crate::web_share::BrowserShareStatus::Running,
                    },
                    1_502,
                )
                .unwrap();
        }
        let (gated_code, _, _) = send_localsend_request_once(
            addr,
            "POST",
            "/api/localsend/v2/prepare-download",
            "application/json",
            b"",
            true,
            Some(fp.clone()),
            Duration::from_secs(5),
        )
        .await
        .unwrap();
        assert_eq!(gated_code, 403);
    }
    receiver
        .dispatch(
            CoreCommand::SetBrowserShareRequireVisitorApproval {
                require_approval: false,
            },
            1_503,
        )
        .unwrap();

    let (dl_pcode, dl_pbody, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-download",
        "application/json",
        b"",
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(dl_pcode, 200);
    let dl_sid = serde_json::from_slice::<serde_json::Value>(&dl_pbody).unwrap()["sessionId"]
        .as_str()
        .unwrap()
        .to_string();

    let (dl_code, dl_bytes, _) = send_localsend_request_once(
        addr,
        "GET",
        &format!("/api/localsend/v2/download?sessionId={dl_sid}&fileId=dl-1"),
        "application/octet-stream",
        b"",
        true,
        Some(fp),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(dl_code, 200);
    assert_eq!(dl_bytes, data1);

    // 4. DiscoveryRegistry dedup + LocalSend 120s stale window
    let mut reg = DiscoveryRegistry::new(VisibilityMode::Everyone);
    let mut trust_store = crate::crypto::TrustStore::default();
    let native_prof = DeviceProfile {
        device_id: "NATIVE11".to_string(),
        display_name: "Workstation".to_string(),
        avatar_icon: "devices".to_string(),
        form_factor: DeviceFormFactor::Desktop,
        platform: DevicePlatform::Linux,
        public_key_hex: "11".repeat(32),
    };
    reg.record_peer_observation(
        native_prof,
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: "192.168.1.25:53319".to_string(),
            rtt_ms: Some(1),
        }],
        &mut trust_store,
        10_000,
    );
    // Same IP + "NexSend ..." alias -> deduplicated (returns None)
    let mirror_ls = DeviceProfile {
        device_id: "LS-MIRROR".to_string(),
        display_name: "NexSend Workstation".to_string(),
        avatar_icon: "localsend_compat".to_string(),
        form_factor: DeviceFormFactor::Desktop,
        platform: DevicePlatform::Linux,
        public_key_hex: "22".repeat(32),
    };
    assert!(reg
        .record_compat_peer_observation(
            mirror_ls,
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.25:53317".to_string(),
                rtt_ms: Some(1),
            }],
            PeerProtocolKind::LocalSend,
            Some("LocalSend 2.2 (NexSend Desktop)".to_string()),
            &mut trust_store,
            10_100,
        )
        .is_none());

    // Genuine LocalSend peer persists past NexSend's native timeout up to 120s
    let real_ls = DeviceProfile {
        device_id: "LS-REAL1".to_string(),
        display_name: "Official LocalSend App".to_string(),
        avatar_icon: "localsend_compat".to_string(),
        form_factor: DeviceFormFactor::Phone,
        platform: DevicePlatform::Android,
        public_key_hex: "33".repeat(32),
    };
    assert!(reg
        .record_compat_peer_observation(
            real_ls,
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.99:53317".to_string(),
                rtt_ms: Some(2),
            }],
            PeerProtocolKind::LocalSend,
            Some("LocalSend 2.2 (Pixel 9)".to_string()),
            &mut trust_store,
            10_100,
        )
        .is_some());

    let evicted_at_12s = reg.prune_stale_peers(10_100 + STALE_DEVICE_TIMEOUT_MS + 1_000);
    assert!(evicted_at_12s.contains(&"NATIVE11".to_string()));
    assert!(!evicted_at_12s.contains(&"LS-REAL1".to_string()));

    let evicted_at_125s = reg.prune_stale_peers(10_100 + LOCALSEND_STALE_TIMEOUT_MS + 1_000);
    assert!(evicted_at_125s.contains(&"LS-REAL1".to_string()));

    srv_task.abort();
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
}

#[test]
fn test_pairdrop_cyrb53_and_dtls_fingerprint_hash_symmetry() {
    assert_eq!(cyrb53("", 0), 3_338_908_027_751_811);
    let sdp_a = "v=0\r\na=fingerprint:sha-256 AA:BB:CC:DD\r\n";
    let sdp_b = "v=0\r\na=fingerprint:sha-256 11:22:33:44\r\n";
    let hash_caller = pairdrop_connection_hash(true, sdp_a, sdp_b);
    let hash_callee = pairdrop_connection_hash(false, sdp_b, sdp_a);
    assert_eq!(hash_caller.len(), 16);
    assert_eq!(hash_caller, hash_callee);
}

#[tokio::test]
async fn test_pairdrop_signaling_pairing_webrtc_datachannel_and_ws_fallback() {
    let rx_dir = temp_test_dir("nexsend_pd_rx");
    let src_dir = temp_test_dir("nexsend_pd_src");

    // 1. Boot embedded faithful PairDrop HTTP (/config) + WebSocket (/server) signaling mock
    let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], 0)))
        .await
        .unwrap();
    let sig_addr = listener.local_addr().unwrap();

    #[derive(Default)]
    struct MockPairDropHub {
        clients: HashMap<String, (bool, serde_json::Value, mpsc::UnboundedSender<String>)>,
        rooms: HashMap<String, Vec<(String, String)>>, // roomId -> [(peer_id, roomType)]
        pair_keys: HashMap<String, (String, String)>,  // key -> (creator_id, room_secret)
    }

    let hub = Arc::new(Mutex::new(MockPairDropHub::default()));
    let hub_srv = hub.clone();

    let server_task = tokio::spawn(async move {
        loop {
            let Ok((mut tcp, _)) = listener.accept().await else {
                break;
            };
            let hub_c = hub_srv.clone();
            tokio::spawn(async move {
                let mut peek = [0u8; 512];
                let Ok(n) = tcp.peek(&mut peek).await else {
                    return;
                };
                let head = String::from_utf8_lossy(&peek[..n]);
                if head.starts_with("GET /config") {
                    let mut drain = [0u8; 1024];
                    let _ = tcp.read(&mut drain).await;
                    let json = format!(
                        r#"{{"signalingServer":"{sig_addr}/","buttons":[]}}"#
                    );
                    let resp = format!(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                        json.len(),
                        json
                    );
                    let _ = tcp.write_all(resp.as_bytes()).await;
                    let _ = tcp.flush().await;
                    return;
                }

                let mut query_rtc = true;
                #[allow(clippy::result_large_err)]
                let cb = |req: &tokio_tungstenite::tungstenite::handshake::server::Request,
                          resp: tokio_tungstenite::tungstenite::handshake::server::Response| {
                    let q = req.uri().query().unwrap_or("");
                    query_rtc = !q.contains("webrtc_supported=false");
                    Ok(resp)
                };
                let Ok(ws) = tokio_tungstenite::accept_hdr_async(tcp, cb).await else {
                    return;
                };
                let mut id_bytes = [0u8; 16];
                rand::rngs::OsRng.fill_bytes(&mut id_bytes);
                let client_id = format!(
                    "{:08x}-{:04x}-4{:03x}-8{:03x}-{:012x}",
                    u32::from_be_bytes([id_bytes[0], id_bytes[1], id_bytes[2], id_bytes[3]]),
                    u16::from_be_bytes([id_bytes[4], id_bytes[5]]),
                    u16::from_be_bytes([id_bytes[6], id_bytes[7]]) & 0x0fff,
                    u16::from_be_bytes([id_bytes[8], id_bytes[9]]) & 0x0fff,
                    (u64::from_be_bytes([
                        0, 0, id_bytes[10], id_bytes[11], id_bytes[12], id_bytes[13],
                        id_bytes[14], id_bytes[15],
                    ])),
                );

                let (mut ws_tx, mut ws_rx) = ws.split();
                let (out_tx, mut out_rx) = mpsc::unbounded_channel::<String>();

                let peer_info = serde_json::json!({
                    "id": client_id,
                    "name": {
                        "os": "Linux",
                        "browser": "Chrome",
                        "deviceName": if query_rtc { "PairDrop Web Peer" } else { "PairDrop WS Peer" },
                        "displayName": if query_rtc { "Azure Fox" } else { "Amber Owl" },
                    },
                    "rtcSupported": query_rtc,
                });

                {
                    let mut g = hub_c.lock().unwrap();
                    g.clients
                        .insert(client_id.clone(), (query_rtc, peer_info.clone(), out_tx.clone()));
                }

                let _ = out_tx.send(
                    serde_json::json!({
                        "type": "ws-config",
                        "wsConfig": {
                            "rtcConfig": { "iceServers": [] },
                            "wsFallback": true
                        }
                    })
                    .to_string(),
                );
                let _ = out_tx.send(
                    serde_json::json!({
                        "type": "display-name",
                        "displayName": peer_info["name"]["displayName"],
                        "deviceName": peer_info["name"]["deviceName"],
                        "peerId": client_id,
                        "peerIdHash": "test-hash-1234",
                    })
                    .to_string(),
                );

                let cid_send = client_id.clone();
                let writer = tokio::spawn(async move {
                    while let Some(txt) = out_rx.recv().await {
                        if ws_tx.send(WsMessage::Text(txt.into())).await.is_err() {
                            break;
                        }
                    }
                });

                let join_room = |hub: &Arc<Mutex<MockPairDropHub>>,
                                 cid: &str,
                                 room_type: &str,
                                 room_id: &str| {
                    let mut g = hub.lock().unwrap();
                    let my_info = g.clients[cid].1.clone();
                    let existing_ids: Vec<String> = {
                        let members = g.rooms.entry(room_id.to_string()).or_default();
                        let list = members
                            .iter()
                            .filter(|(id, _)| id != cid)
                            .map(|(id, _)| id.clone())
                            .collect();
                        if !members.iter().any(|(id, _)| id == cid) {
                            members.push((cid.to_string(), room_type.to_string()));
                        }
                        list
                    };
                    let mut existing_infos = Vec::new();
                    for other_id in &existing_ids {
                        if let Some((_, oinfo, otx)) = g.clients.get(other_id) {
                            existing_infos.push(oinfo.clone());
                            let _ = otx.send(
                                serde_json::json!({
                                    "type": "peer-joined",
                                    "peer": my_info,
                                    "roomType": room_type,
                                    "roomId": room_id,
                                })
                                .to_string(),
                            );
                        }
                    }
                    let _ = g.clients[cid].2.send(
                        serde_json::json!({
                            "type": "peers",
                            "peers": existing_infos,
                            "roomType": room_type,
                            "roomId": room_id,
                        })
                        .to_string(),
                    );
                };

                while let Some(Ok(msg)) = ws_rx.next().await {
                    let WsMessage::Text(txt) = msg else { continue };
                    let Ok(mut val) = serde_json::from_str::<serde_json::Value>(&txt) else {
                        continue;
                    };
                    let mtype = val["type"].as_str().unwrap_or("").to_string();
                    match mtype.as_str() {
                        "disconnect" => break,
                        "join-ip-room" => join_room(&hub_c, &cid_send, "ip", "127.0.0.1"),
                        "pair-device-initiate" => {
                            let secret = "S".repeat(256);
                            let key = "739204".to_string();
                            {
                                let mut g = hub_c.lock().unwrap();
                                g.pair_keys
                                    .insert(key.clone(), (cid_send.clone(), secret.clone()));
                            }
                            let _ = out_tx.send(
                                serde_json::json!({
                                    "type": "pair-device-initiated",
                                    "roomSecret": secret,
                                    "pairKey": key,
                                })
                                .to_string(),
                            );
                            join_room(&hub_c, &cid_send, "secret", &secret);
                        }
                        "pair-device-join" => {
                            let key = val["pairKey"].as_str().unwrap_or("");
                            let found = hub_c.lock().unwrap().pair_keys.remove(key);
                            if let Some((creator_id, secret)) = found {
                                if let Some((_, _, ctx)) = hub_c.lock().unwrap().clients.get(&creator_id) {
                                    let _ = ctx.send(
                                        serde_json::json!({
                                            "type": "pair-device-joined",
                                            "roomSecret": secret,
                                            "peerId": cid_send,
                                        })
                                        .to_string(),
                                    );
                                }
                                let _ = out_tx.send(
                                    serde_json::json!({
                                        "type": "pair-device-joined",
                                        "roomSecret": secret,
                                        "peerId": creator_id,
                                    })
                                    .to_string(),
                                );
                                join_room(&hub_c, &cid_send, "secret", &secret);
                            }
                        }
                        "create-public-room" => {
                            let rid = "abcde".to_string();
                            let _ = out_tx.send(
                                serde_json::json!({
                                    "type": "public-room-created",
                                    "roomId": rid,
                                })
                                .to_string(),
                            );
                            join_room(&hub_c, &cid_send, "public-id", &rid);
                        }
                        "join-public-room" => {
                            let rid = val["publicRoomId"].as_str().unwrap_or("").to_string();
                            join_room(&hub_c, &cid_send, "public-id", &rid);
                        }
                        "signal"
                        | "request"
                        | "header"
                        | "partition"
                        | "partition-received"
                        | "progress"
                        | "files-transfer-response"
                        | "file-transfer-complete"
                        | "message-transfer-complete"
                        | "text"
                        | "display-name-changed"
                        | "ws-chunk" => {
                            let to = val["to"].as_str().unwrap_or("").to_string();
                            if let Some(obj) = val.as_object_mut() {
                                obj.remove("to");
                                obj.insert(
                                    "sender".to_string(),
                                    serde_json::json!({
                                        "id": cid_send,
                                        "rtcSupported": query_rtc,
                                    }),
                                );
                            }
                            let relay_txt = val.to_string();
                            let g = hub_c.lock().unwrap();
                            if let Some((_, _, target_tx)) = g.clients.get(&to) {
                                let _ = target_tx.send(relay_txt);
                            }
                        }
                        _ => {}
                    }
                }
                writer.abort();
            });
        }
    });

    // 2. Start NexSend runtime PairDrop client loop pointing at http://{sig_addr}
    let nx_core = make_test_core("NexSend Desktop", DevicePlatform::Windows);
    nx_core
        .dispatch(
            CoreCommand::SetPairDropCompat {
                enabled: true,
                server_url: Some(format!("http://{sig_addr}")),
            },
            1_000,
        )
        .unwrap();

    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let pd_handle = spawn_runtime_pairdrop_loop(
        nx_core.clone(),
        std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
        rx_dir.clone(),
        shutdown_rx,
        nx_core.subscribe_reconfig(),
    );

    // Wait for NexSend WebSocket client to connect & receive display-name
    for _ in 0..40 {
        if nx_core.state_snapshot(2_000).pairdrop_status.connected
            && nx_core.state_snapshot(2_000).pairdrop_status.peer_id.is_some()
        {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let pd_st = nx_core.state_snapshot(2_100).pairdrop_status;
    assert!(pd_st.connected);
    let nx_ws_peer_id = pd_st.peer_id.clone().unwrap();

    // Test 6-digit pairing initiation + join + 5-char public room!
    crate::pairdrop_compat::dispatch_pairdrop_control(
        &nx_core,
        crate::engine::PairDropControlAction::InitiatePair,
    );
    for _ in 0..30 {
        if nx_core.state_snapshot(2_200).pairdrop_status.active_pair_key.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(40)).await;
    }
    let pair_key = nx_core
        .state_snapshot(2_250)
        .pairdrop_status
        .active_pair_key
        .expect("6-digit active pair key");
    assert_eq!(pair_key.len(), 6);

    crate::pairdrop_compat::dispatch_pairdrop_control(
        &nx_core,
        crate::engine::PairDropControlAction::JoinPublicRoom(None),
    );
    for _ in 0..30 {
        if nx_core.state_snapshot(2_300).pairdrop_status.public_room_id.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(40)).await;
    }
    assert_eq!(
        nx_core.state_snapshot(2_350).pairdrop_status.public_room_id.as_deref(),
        Some("abcde")
    );

    // 3. Connect a real str0m WebRTC responder peer (simulating PairDrop browser in IP room)
    let ws_url_rtc = format!("ws://{sig_addr}/server?webrtc_supported=true");
    let (ws_rtc, _) = tokio_tungstenite::connect_async(&ws_url_rtc).await.unwrap();
    let (mut rtc_sink, mut rtc_read) = ws_rtc.split();

    let mut remote_rtc_peer_id = String::new();
    for _ in 0..10 {
        if let Some(Ok(WsMessage::Text(txt))) = rtc_read.next().await {
            let v: serde_json::Value = serde_json::from_str(&txt).unwrap();
            if v["type"] == "display-name" {
                remote_rtc_peer_id = v["peerId"].as_str().unwrap().to_string();
                break;
            }
        }
    }
    assert!(!remote_rtc_peer_id.is_empty());

    let peer_udp = UdpSocket::bind(SocketAddr::from(([127, 0, 0, 1], 0))).await.unwrap();
    let peer_udp_addr = peer_udp.local_addr().unwrap();
    let mut peer_rtc = Rtc::builder().build(Instant::now());
    peer_rtc.add_local_candidate(Candidate::host(peer_udp_addr, "udp").unwrap());

    rtc_sink
        .send(WsMessage::Text(r#"{"type":"join-ip-room"}"#.into()))
        .await
        .unwrap();

    // Wait for NexSend's DiscoveryRegistry to register remote PairDrop WebRTC peer
    for _ in 0..40 {
        let has_peer = nx_core
            .state_snapshot(2_500)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == format!("pairdrop://{remote_rtc_peer_id}")));
        if has_peer {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert!(nx_core
        .state_snapshot(2_600)
        .nearby_devices
        .iter()
        .any(|d| d.endpoints.iter().any(|e| e.address == format!("pairdrop://{remote_rtc_peer_id}"))));

    // Drive simulated WebRTC peer (joined second => PairDrop caller): create "data-channel", send SDP offer + ICE,
    // complete DTLS+SCTP DataChannel handshake, accept PairDrop `request`, collect chunks across >1MB partition
    // (`partition` -> `partition-received`), emit `file-transfer-complete` & `message-transfer-complete`!
    let (res_tx, res_rx) = tokio::sync::oneshot::channel::<(Vec<u8>, String, usize)>();
    let (open_tx, open_rx) = tokio::sync::oneshot::channel::<()>();
    let nx_id_for_peer = nx_ws_peer_id.clone();
    tokio::spawn(async move {
        let mut changes = peer_rtc.sdp_api();
        changes.add_channel("data-channel".to_string());
        let (offer, pending_offer) = changes.apply().unwrap();
        let mut pending_opt = Some(pending_offer);
        let offer_msg = serde_json::json!({
            "type": "signal",
            "to": nx_id_for_peer,
            "roomType": "ip",
            "roomId": "127.0.0.1",
            "sdp": { "type": "offer", "sdp": offer.to_sdp_string() }
        })
        .to_string();
        let _ = rtc_sink.send(WsMessage::Text(offer_msg.into())).await;
        let cand_msg = serde_json::json!({
            "type": "signal",
            "to": nx_id_for_peer,
            "roomType": "ip",
            "roomId": "127.0.0.1",
            "ice": {
                "candidate": Candidate::host(peer_udp_addr, "udp").unwrap().to_sdp_string(),
                "sdpMid": "0",
                "sdpMLineIndex": 0
            }
        })
        .to_string();
        let _ = rtc_sink.send(WsMessage::Text(cand_msg.into())).await;

        let mut ch_id: Option<ChannelId> = None;
        let mut open_sig = Some(open_tx);
        let mut received_bytes = Vec::new();
        let mut received_text = String::new();
        let mut partitions_acked = 0usize;
        let mut expected_file_size = 0u64;
        let mut udp_buf = vec![0u8; 65535];

        let deadline = tokio::time::Instant::now() + Duration::from_secs(12);
        while tokio::time::Instant::now() < deadline {
            let next_t = loop {
                match peer_rtc.poll_output().unwrap() {
                    Output::Timeout(t) => break t,
                    Output::Transmit(tx) => {
                        let _ = peer_udp.send_to(&tx.contents, tx.destination).await;
                    }
                    Output::Event(ev) => match ev {
                        RtcEvent::ChannelOpen(cid, label) => {
                            assert_eq!(label, "data-channel");
                            ch_id = Some(cid);
                            if let Some(tx) = open_sig.take() {
                                let _ = tx.send(());
                            }
                        }
                        RtcEvent::ChannelData(cd) => {
                            if cd.binary {
                                received_bytes.extend_from_slice(&cd.data);
                                if expected_file_size > 0 && received_bytes.len() as u64 >= expected_file_size {
                                    if let Some(mut ch) = ch_id.and_then(|c| peer_rtc.channel(c)) {
                                        let done = serde_json::json!({"type": "file-transfer-complete"}).to_string();
                                        let _ = ch.write(false, done.as_bytes());
                                    }
                                }
                            } else if let Ok(v) = serde_json::from_slice::<serde_json::Value>(&cd.data) {
                                match v["type"].as_str().unwrap_or("") {
                                    "request" => {
                                        expected_file_size = v["totalSize"].as_u64().unwrap_or(0);
                                        if let Some(mut ch) = ch_id.and_then(|c| peer_rtc.channel(c)) {
                                            let ok = serde_json::json!({"type":"files-transfer-response","accepted":true}).to_string();
                                            let _ = ch.write(false, ok.as_bytes());
                                        }
                                    }
                                    "partition" => {
                                        partitions_acked += 1;
                                        if let Some(mut ch) = ch_id.and_then(|c| peer_rtc.channel(c)) {
                                            let ack = serde_json::json!({"type":"partition-received","offset":v["offset"]}).to_string();
                                            let _ = ch.write(false, ack.as_bytes());
                                        }
                                    }
                                    "text" => {
                                        if let Some(b64) = v["text"].as_str() {
                                            let raw = base64::engine::general_purpose::STANDARD.decode(b64).unwrap();
                                            received_text = String::from_utf8(raw).unwrap();
                                            if let Some(mut ch) = ch_id.and_then(|c| peer_rtc.channel(c)) {
                                                let ok = serde_json::json!({"type":"message-transfer-complete"}).to_string();
                                                let _ = ch.write(false, ok.as_bytes());
                                            }
                                        }
                                    }
                                    _ => {}
                                }
                            }
                        }
                        _ => {}
                    },
                }
            };

            if !received_text.is_empty() && expected_file_size > 0 && received_bytes.len() as u64 >= expected_file_size {
                // Drain final SCTP ACKs briefly before finishing
                tokio::time::sleep(Duration::from_millis(80)).await;
                let _ = peer_rtc.handle_input(Input::Timeout(Instant::now()));
                while let Ok(Output::Transmit(tx)) = peer_rtc.poll_output() {
                    let _ = peer_udp.send_to(&tx.contents, tx.destination).await;
                }
                break;
            }

            let wait = next_t
                .saturating_duration_since(Instant::now())
                .clamp(Duration::from_millis(1), Duration::from_millis(50));

            tokio::select! {
                _ = tokio::time::sleep(wait) => {
                    let _ = peer_rtc.handle_input(Input::Timeout(Instant::now()));
                }
                Ok((n, src)) = peer_udp.recv_from(&mut udp_buf) => {
                    if let Ok(contents) = (&udp_buf[..n]).try_into() {
                        let _ = peer_rtc.handle_input(Input::Receive(
                            Instant::now(),
                            Receive {
                                proto: Protocol::Udp,
                                source: src,
                                destination: peer_udp_addr,
                                contents,
                            },
                        ));
                    }
                }
                Some(Ok(WsMessage::Text(txt))) = rtc_read.next() => {
                    if let Ok(v) = serde_json::from_str::<serde_json::Value>(&txt) {
                        if v["type"] == "signal" {
                            if let Some(sdp) = v.pointer("/sdp/sdp").and_then(|s| s.as_str()) {
                                let stype = v.pointer("/sdp/type").and_then(|t| t.as_str()).unwrap_or("");
                                if stype == "answer" {
                                    if let Some(pending) = pending_opt.take() {
                                        let ans = str0m::change::SdpAnswer::from_sdp_string(sdp).unwrap();
                                        peer_rtc.sdp_api().accept_answer(pending, ans).unwrap();
                                    }
                                } else if stype == "offer" {
                                    let offer = SdpOffer::from_sdp_string(sdp).unwrap();
                                    let ans = peer_rtc.sdp_api().accept_offer(offer).unwrap();
                                    let ans_msg = serde_json::json!({
                                        "type": "signal",
                                        "to": nx_id_for_peer,
                                        "roomType": "ip",
                                        "roomId": "127.0.0.1",
                                        "sdp": { "type": "answer", "sdp": ans.to_sdp_string() }
                                    }).to_string();
                                    let _ = rtc_sink.send(WsMessage::Text(ans_msg.into())).await;
                                }
                            } else if let Some(cand_s) = v.pointer("/ice/candidate").and_then(|s| s.as_str()) {
                                if let Ok(c) = Candidate::from_sdp_string(cand_s) {
                                    peer_rtc.add_remote_candidate(c);
                                }
                            }
                        }
                    }
                }
            }
        }
        let _ = res_tx.send((received_bytes, received_text, partitions_acked));
    });

    // Send a 1.35 MiB file (> 1,000,000 byte partition threshold -> proves chunk + partition ACK!)
    let big_len = PAIRDROP_PARTITION_SIZE as usize + 350_000;
    let big_file = src_dir.join("pairdrop_1350kb.bin");
    let big_data: Vec<u8> = (0..big_len).map(|i| (i % 251) as u8).collect();
    std::fs::write(&big_file, &big_data).unwrap();

    // Wait for DTLS+SCTP DataChannel open
    tokio::time::timeout(Duration::from_secs(10), open_rx)
        .await
        .expect("timed out waiting for WebRTC DataChannel open")
        .expect("open channel dropped");
    tokio::time::sleep(Duration::from_millis(50)).await;
    assert_eq!(PAIRDROP_CHUNK_SIZE, 64_000);

    let done_rtc = tokio::time::timeout(
        Duration::from_secs(15),
        send_files_to_pairdrop_peer(
            &nx_core,
            &remote_rtc_peer_id,
            "pd-rtc-tx-1",
            &[OutgoingFileSpec {
                file_id: "pd-big".to_string(),
                relative_path: "pairdrop_1350kb.bin".to_string(),
                local_disk_path: big_file,
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
        ),
    )
    .await
    .expect("timed out sending files over PairDrop WebRTC DataChannel")
    .expect("WebRTC DataChannel transfer should succeed");
    assert_eq!(done_rtc.total_bytes, big_len as u64);

    tokio::time::timeout(
        Duration::from_secs(10),
        send_text_to_pairdrop_peer(&nx_core, &remote_rtc_peer_id, "pd-rtc-txt-1", "Hello PairDrop 🚀"),
    )
    .await
    .expect("timed out sending text over PairDrop WebRTC DataChannel")
    .expect("WebRTC DataChannel text transfer should succeed");

    let (got_bytes, got_txt, parts_acked) =
        tokio::time::timeout(Duration::from_secs(10), res_rx)
            .await
            .expect("timed out waiting for WebRTC receiver")
            .unwrap();
    assert_eq!(got_bytes, big_data);
    assert_eq!(got_txt, "Hello PairDrop 🚀");
    assert!(parts_acked >= 1, "expected >=1 partition ACK, got {parts_acked}");

    // 4. Test WSPeer (`webrtc_supported=false` -> ws-chunk fallback inbound -> NexSend file saved!)
    let ws_url_fallback = format!("ws://{sig_addr}/server?webrtc_supported=false");
    let (ws_fb, _) = tokio_tungstenite::connect_async(&ws_url_fallback).await.unwrap();
    let (mut fb_sink, mut fb_read) = ws_fb.split();
    let mut fb_peer_id = String::new();
    for _ in 0..10 {
        if let Some(Ok(WsMessage::Text(t))) = fb_read.next().await {
            let v: serde_json::Value = serde_json::from_str(&t).unwrap();
            if v["type"] == "display-name" {
                fb_peer_id = v["peerId"].as_str().unwrap().to_string();
                break;
            }
        }
    }
    fb_sink
        .send(WsMessage::Text(r#"{"type":"join-ip-room"}"#.into()))
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(120)).await;

    // WSPeer sends a file via ws-chunk to NexSend
    let fb_payload = b"PairDrop WS Fallback Payload 2026!";
    fb_sink
        .send(WsMessage::Text(
            serde_json::json!({
                "type": "request",
                "to": nx_ws_peer_id,
                "roomType": "ip",
                "roomId": "127.0.0.1",
                "header": [{ "name": "fallback_note.bin", "mime": "application/octet-stream", "size": fb_payload.len() }],
                "totalSize": fb_payload.len(),
                "imagesOnly": false,
                "thumbnailDataUrl": ""
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();

    // Wait for `files-transfer-response { accepted: true }` from NexSend (QuickSave::On)
    let mut accepted = false;
    for _ in 0..20 {
        if let Ok(Some(Ok(WsMessage::Text(t)))) =
            tokio::time::timeout(Duration::from_millis(250), fb_read.next()).await
        {
            let v: serde_json::Value = serde_json::from_str(&t).unwrap();
            if v["type"] == "files-transfer-response" && v["accepted"] == true {
                accepted = true;
                break;
            }
        }
    }
    assert!(accepted, "NexSend did not auto-accept incoming PairDrop WSPeer request");

    fb_sink
        .send(WsMessage::Text(
            serde_json::json!({
                "type": "header",
                "to": nx_ws_peer_id,
                "roomType": "ip",
                "roomId": "127.0.0.1",
                "name": "fallback_note.bin",
                "mime": "application/octet-stream",
                "size": fb_payload.len()
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();
    fb_sink
        .send(WsMessage::Text(
            serde_json::json!({
                "type": "ws-chunk",
                "to": nx_ws_peer_id,
                "roomType": "ip",
                "roomId": "127.0.0.1",
                "chunk": base64::engine::general_purpose::STANDARD.encode(fb_payload)
            })
            .to_string()
            .into(),
        ))
        .await
        .unwrap();

    let mut got_complete = false;
    for _ in 0..20 {
        if let Ok(Some(Ok(WsMessage::Text(t)))) =
            tokio::time::timeout(Duration::from_millis(250), fb_read.next()).await
        {
            let v: serde_json::Value = serde_json::from_str(&t).unwrap();
            if v["type"] == "file-transfer-complete" {
                got_complete = true;
                break;
            }
        }
    }
    assert!(got_complete, "Expected file-transfer-complete from NexSend WSPeer receiver");
    assert_eq!(
        tokio::fs::read(rx_dir.join("fallback_note.bin")).await.unwrap(),
        fb_payload
    );
    let _ = fb_peer_id;

    let _ = shutdown_tx.send(true);
    let _ = pd_handle.await;
    server_task.abort();
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
}

#[test]
fn test_compat_wire_json_serde_contracts_and_legacy_aliases() {
    use crate::boundary::PairDropStatusSnapshot;

    let cmds = [
        (
            r#"{"command":"set_localsend_compat","enabled":true,"pin":"4242"}"#,
            "set_localsend_compat",
        ),
        (
            r#"{"command":"set_local_send_compat","enabled":false,"pin":null}"#,
            "set_local_send_compat",
        ),
        (
            r#"{"command":"set_pairdrop_compat","enabled":true,"server_url":"https://pairdrop.net"}"#,
            "set_pairdrop_compat",
        ),
        (
            r#"{"command":"set_pair_drop_compat","enabled":false,"server_url":null}"#,
            "set_pair_drop_compat",
        ),
        (
            r#"{"command":"set_quickshare_compat","enabled":true}"#,
            "set_quickshare_compat",
        ),
        (
            r#"{"command":"quickshare_show_qr"}"#,
            "quickshare_show_qr",
        ),
        (
            r#"{"command":"pairdrop_initiate_pair"}"#,
            "pairdrop_initiate_pair",
        ),
        (
            r#"{"command":"pair_drop_initiate_pair"}"#,
            "pair_drop_initiate_pair",
        ),
        (
            r#"{"command":"pairdrop_join_pair_key","pair_key":"739204"}"#,
            "pairdrop_join_pair_key",
        ),
        (
            r#"{"command":"pair_drop_join_pair_key","pair_key":"739204"}"#,
            "pair_drop_join_pair_key",
        ),
        (
            r#"{"command":"pairdrop_cancel_pair"}"#,
            "pairdrop_cancel_pair",
        ),
        (
            r#"{"command":"pairdrop_join_public_room","room_id":"abcde"}"#,
            "pairdrop_join_public_room",
        ),
        (
            r#"{"command":"pair_drop_join_public_room","room_id":null}"#,
            "pair_drop_join_public_room",
        ),
        (
            r#"{"command":"pairdrop_leave_public_room"}"#,
            "pairdrop_leave_public_room",
        ),
        (
            r#"{"command":"pairdrop_unpair_secret","room_secret":"sec-1"}"#,
            "pairdrop_unpair_secret",
        ),
        (
            r#"{"command":"scan_compat_peers"}"#,
            "scan_compat_peers",
        ),
    ];
    for (raw, label) in cmds {
        let val: serde_json::Value = serde_json::from_str(raw).unwrap();
        let direct: CoreCommand = serde_json::from_value(val)
            .unwrap_or_else(|e| panic!("CoreCommand failed for {label}: {e}"));
        let roundtrip: CoreCommand =
            serde_json::from_value(serde_json::to_value(&direct).unwrap()).unwrap();
        assert_eq!(roundtrip, direct);
    }

    let ev = CoreEvent::PairDropStatusUpdated {
        status: PairDropStatusSnapshot {
            enabled: true,
            connected: true,
            server_url: "https://pairdrop.net".to_string(),
            peer_id: Some("peer-1".to_string()),
            display_name: Some("Azure Fox".to_string()),
            device_name: Some("Linux Chrome".to_string()),
            active_pair_key: Some("123456".to_string()),
            public_room_id: Some("abcde".to_string()),
            paired_room_count: 1,
            ws_fallback: true,
            last_error: None,
        },
    };
    let ev_json = serde_json::to_value(&ev).unwrap();
    assert_eq!(ev_json["event"], "pairdrop_status_updated");
    assert_eq!(ev_json["status"]["active_pair_key"], "123456");
}

#[tokio::test]
async fn test_protocol_registry_isolation_and_custom_adapter_extensibility() {
    use crate::net_transport::CompletedLanTransfer;
    use crate::protocol_adapter::{
        AdapterFuture, PeerTransferTarget, ProtocolAdapter, ProtocolAdapterContext,
        ProtocolCapabilities, ProtocolRegistry,
    };
    use std::sync::atomic::{AtomicUsize, Ordering};

    // 1. Default registry isolates Native NexSend when compat toggles are off
    let native_only_core = NexSendCore::new(
        AppSettings {
            enable_localsend_compat: false,
            enable_pairdrop_compat: false,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Linux,
        "127.0.0.1",
        None,
    );
    let reg = ProtocolRegistry::with_default_adapters();
    assert!(reg
        .adapter_for(PeerProtocolKind::NexSend)
        .unwrap()
        .is_enabled(&native_only_core.state_snapshot(1_000).settings));
    assert!(!reg
        .adapter_for(PeerProtocolKind::LocalSend)
        .unwrap()
        .is_enabled(&native_only_core.state_snapshot(1_000).settings));
    assert!(!reg
        .adapter_for(PeerProtocolKind::PairDrop)
        .unwrap()
        .is_enabled(&native_only_core.state_snapshot(1_000).settings));

    let sock_target = reg
        .resolve_target_for_endpoint(&native_only_core, "127.0.0.1:53319")
        .unwrap();
    assert_eq!(sock_target.protocol, PeerProtocolKind::NexSend);
    assert!(sock_target.capabilities.encrypted_transport);
    assert!(sock_target.capabilities.supports_resume);

    let pd_target = reg
        .resolve_target_for_endpoint(&native_only_core, "pairdrop://12345")
        .unwrap();
    assert_eq!(pd_target.protocol, PeerProtocolKind::PairDrop);
    assert!(pd_target.capabilities.supports_pairing);
    assert!(!pd_target.capabilities.send_folders);

    // 2. Pluggable mock adapter proves ProtocolRegistry enforces capabilities & routes without core changes
    struct MockAdapter {
        send_count: Arc<AtomicUsize>,
        allow_text: bool,
    }
    impl ProtocolAdapter for MockAdapter {
        fn protocol_kind(&self) -> PeerProtocolKind {
            PeerProtocolKind::NexSend
        }
        fn name(&self) -> &'static str {
            "Mock Custom Adapter"
        }
        fn capabilities(&self) -> ProtocolCapabilities {
            ProtocolCapabilities {
                send_files: true,
                receive_files: true,
                send_folders: false,
                send_text: self.allow_text,
                encrypted_transport: true,
                supports_pin: false,
                supports_pairing: false,
                supports_public_rooms: false,
                supports_resume: false,
            }
        }
        fn is_enabled(&self, _settings: &AppSettings) -> bool {
            true
        }
        fn matches_endpoint(&self, endpoint: &str) -> bool {
            endpoint.starts_with("mock://")
        }
        fn spawn_service(&self, _ctx: ProtocolAdapterContext) -> Option<tokio::task::JoinHandle<()>> {
            None
        }
        fn send_files<'a>(
            &'a self,
            _core: &'a NexSendCore,
            _target: &'a PeerTransferTarget,
            transfer_id: &'a str,
            files: &'a [OutgoingFileSpec],
            _chunk_size_bytes: u32,
        ) -> AdapterFuture<'a, crate::error::CoreResult<CompletedLanTransfer>> {
            let cnt = self.send_count.clone();
            let tid = transfer_id.to_string();
            let paths = files.iter().map(|f| f.local_disk_path.clone()).collect();
            Box::pin(async move {
                cnt.fetch_add(1, Ordering::Relaxed);
                Ok(CompletedLanTransfer {
                    transfer_id: tid,
                    peer_profile: DeviceProfile {
                        device_id: "MOCK1".to_string(),
                        display_name: "Mock Peer".to_string(),
                        avatar_icon: "devices".to_string(),
                        form_factor: DeviceFormFactor::Desktop,
                        platform: DevicePlatform::Linux,
                        public_key_hex: String::new(),
                    },
                    sas: crate::identity::SasVerification {
                        digits: "000 000".to_string(),
                        emojis: ["🔑".to_string(), "📡".to_string(), "🛡".to_string(), "⚡".to_string()],
                    },
                    saved_files: paths,
                    total_bytes: 7,
                })
            })
        }
        fn send_text<'a>(
            &'a self,
            _core: &'a NexSendCore,
            _target: &'a PeerTransferTarget,
            transfer_id: &'a str,
            text_content: &'a str,
        ) -> AdapterFuture<'a, crate::error::CoreResult<CompletedLanTransfer>> {
            let cnt = self.send_count.clone();
            let tid = transfer_id.to_string();
            let len = text_content.len() as u64;
            Box::pin(async move {
                cnt.fetch_add(1, Ordering::Relaxed);
                Ok(CompletedLanTransfer {
                    transfer_id: tid,
                    peer_profile: DeviceProfile {
                        device_id: "MOCK1".to_string(),
                        display_name: "Mock Peer".to_string(),
                        avatar_icon: "devices".to_string(),
                        form_factor: DeviceFormFactor::Desktop,
                        platform: DevicePlatform::Linux,
                        public_key_hex: String::new(),
                    },
                    sas: crate::identity::SasVerification {
                        digits: "000 000".to_string(),
                        emojis: ["🔑".to_string(), "📡".to_string(), "🛡".to_string(), "⚡".to_string()],
                    },
                    saved_files: Vec::new(),
                    total_bytes: len,
                })
            })
        }
    }

    let count = Arc::new(AtomicUsize::new(0));
    let mut custom_reg = ProtocolRegistry::new();
    custom_reg.register(Arc::new(MockAdapter {
        send_count: count.clone(),
        allow_text: false,
    }));
    let target = PeerTransferTarget {
        protocol: PeerProtocolKind::NexSend,
        device_id: Some("MOCK1".to_string()),
        display_name: Some("Mock Peer".to_string()),
        endpoint: "mock://peer-1".to_string(),
        capabilities: custom_reg.adapter_for(PeerProtocolKind::NexSend).unwrap().capabilities(),
    };
    let text_err = custom_reg
        .send_text_to_target(&native_only_core, &target, "tx-m-1", "hi")
        .await;
    assert!(text_err.is_err(), "capability gate should reject unsupported text");
    assert_eq!(count.load(Ordering::Relaxed), 0);

    custom_reg.register(Arc::new(MockAdapter {
        send_count: count.clone(),
        allow_text: true,
    }));
    let ok = custom_reg
        .send_text_to_target(
            &native_only_core,
            &PeerTransferTarget {
                capabilities: custom_reg.adapter_for(PeerProtocolKind::NexSend).unwrap().capabilities(),
                ..target
            },
            "tx-m-2",
            "hello",
        )
        .await
        .unwrap();
    assert_eq!(ok.total_bytes, 5);
    assert_eq!(count.load(Ordering::Relaxed), 1);
}

#[tokio::test]
async fn test_full_matrix_large_multifile_unicode_and_concurrent_transfers() {
    use crate::compat_io::compute_file_sha256_and_blake3;
    use crate::protocol_adapter::ProtocolRegistry;
    use crate::runtime::{NexSendRuntime, RuntimeConfig};

    let src_dir = temp_test_dir("nx_matrix_src");
    let nx_rx_dir = temp_test_dir("nx_matrix_native_rx");
    let ls_rx_dir = temp_test_dir("nx_matrix_ls_rx");

    let large_len = 2 * 1024 * 1024 + 262_144; // > 2.25 MiB
    let large_data: Vec<u8> = (0..large_len).map(|i| ((i * 31) % 251) as u8).collect();
    let unicode_data = "Hello 日本語 — résumé [final] #2 🚀\n".repeat(400).into_bytes();

    let src_large = src_dir.join("large_archive.bin");
    let unicode_name = "日本語_résumé (1) [final] #2.txt";
    let src_unicode = src_dir.join(unicode_name);
    tokio::fs::write(&src_large, &large_data).await.unwrap();
    tokio::fs::write(&src_unicode, &unicode_data).await.unwrap();

    let (_, expect_large_sha, expect_large_b3) = compute_file_sha256_and_blake3(&src_large).await.unwrap();
    let (_, expect_uni_sha, expect_uni_b3) = compute_file_sha256_and_blake3(&src_unicode).await.unwrap();

    // 1. Live Native NexSend Runtime receiver
    let nx_receiver = NexSendCore::new(
        AppSettings {
            device_name: "Native Receiver".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            enable_localsend_compat: true,
            enable_pairdrop_compat: true,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );
    let nx_runtime = NexSendRuntime::start(
        nx_receiver.clone(),
        RuntimeConfig {
            discovery_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            transfer_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            browser_share_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            download_dir: nx_rx_dir.clone(),
            heartbeat_interval: Duration::from_secs(30),
        },
    )
    .await
    .unwrap();
    let nx_addr = nx_runtime.transfer_addr;

    // 2. Live LocalSend v2.2 HTTPS server receiver
    let ls_receiver = make_test_core("LocalSend Peer", DevicePlatform::Linux);
    let ls_server = Arc::new(
        LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), ls_rx_dir.clone())
            .await
            .unwrap(),
    );
    let ls_addr = ls_server.local_addr();
    let ls_fp = ls_server.fingerprint().unwrap().to_string();
    let ls_rx_srv = ls_receiver.clone();
    let ls_srv_ref = ls_server.clone();
    let ls_task = tokio::spawn(async move {
        loop {
            if ls_srv_ref.accept_and_serve_once(&ls_rx_srv).await.is_err() {
                break;
            }
        }
    });

    // 3. Shared NexSend sender core sending SIMULTANEOUSLY via Native & LocalSend adapters
    let sender = NexSendCore::new(
        AppSettings {
            device_name: "Sender Unified".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            require_sas_verification_on_first_connect: false,
            enable_localsend_compat: true,
            enable_pairdrop_compat: true,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );
    let _ = sender.resolve_probed_manual_peer(
        "PENDING-NX",
        nx_receiver.local_identity().profile,
        nx_addr,
        Some("Native Rx".to_string()),
        false,
        1_000,
    );
    register_localsend_endpoint_meta(LocalSendEndpointMeta {
        addr: ls_addr,
        protocol: "https".to_string(),
        fingerprint: Some(ls_fp),
        version: "2.2".to_string(),
        download: false,
        device_id: "LS-MATRIX-RX".to_string(),
        last_seen_unix_ms: 1_000,
    });
    sender.notify_compat_peer_discovered(
        DeviceProfile {
            device_id: "LS-MATRIX-RX".to_string(),
            display_name: "LocalSend Matrix Rx".to_string(),
            avatar_icon: "localsend_compat".to_string(),
            form_factor: DeviceFormFactor::Desktop,
            platform: DevicePlatform::Linux,
            public_key_hex: "aa".repeat(32),
        },
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: ls_addr.to_string(),
            rtt_ms: Some(2),
        }],
        PeerProtocolKind::LocalSend,
        Some("LocalSend 2.2".to_string()),
        1_000,
    );

    let specs = vec![
        OutgoingFileSpec {
            file_id: "f-large".to_string(),
            relative_path: "large_archive.bin".to_string(),
            local_disk_path: src_large.clone(),
            mime_type: "application/octet-stream".to_string(),
            content_kind: TransferContentKind::File,
        },
        OutgoingFileSpec {
            file_id: "f-unicode".to_string(),
            relative_path: unicode_name.to_string(),
            local_disk_path: src_unicode.clone(),
            mime_type: "text/plain".to_string(),
            content_kind: TransferContentKind::File,
        },
    ];

    let reg = ProtocolRegistry::with_default_adapters();
    let nx_target = reg
        .resolve_target_for_device(&sender, &nx_receiver.local_identity().profile.device_id)
        .unwrap();
    let ls_target = reg.resolve_target_for_device(&sender, "LS-MATRIX-RX").unwrap();
    assert_eq!(nx_target.protocol, PeerProtocolKind::NexSend);
    assert_eq!(ls_target.protocol, PeerProtocolKind::LocalSend);

    let (nx_res, ls_res) = tokio::join!(
        reg.send_files_to_target(&sender, &nx_target, "tx-simult-nx", &specs, 0),
        reg.send_files_to_target(&sender, &ls_target, "tx-simult-ls", &specs, 0),
    );
    nx_res.expect("simultaneous Native NexSend -> NexSend transfer failed");
    ls_res.expect("simultaneous NexSend -> LocalSend transfer failed");

    for dir in [&nx_rx_dir, &ls_rx_dir] {
        let (_, got_l_sha, got_l_b3) =
            compute_file_sha256_and_blake3(&dir.join("large_archive.bin"))
                .await
                .unwrap();
        assert_eq!(got_l_sha, expect_large_sha);
        assert_eq!(got_l_b3, expect_large_b3);

        let (_, got_u_sha, got_u_b3) = compute_file_sha256_and_blake3(&dir.join(unicode_name))
            .await
            .unwrap();
        assert_eq!(got_u_sha, expect_uni_sha);
        assert_eq!(got_u_b3, expect_uni_b3);
    }

    // 4. Verify HTTP chunked response decoder used by read_http_client_response
    let chunked_raw = b"7\r\n{\"ok\":1\r\n1\r\n}\r\n0\r\n\r\n";
    let decoded = crate::compat_io::decode_http_chunked(chunked_raw);
    assert_eq!(decoded, br#"{"ok":1}"#);
    // Regression: a hostile chunk size near `usize::MAX` must stop decoding, not overflow.
    let hostile = b"2\r\nok\r\nffffffffffffffff\r\nxx\r\n0\r\n\r\n";
    assert_eq!(crate::compat_io::decode_http_chunked(hostile), b"ok");

    ls_task.abort();
    nx_runtime.shutdown().await;
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
    let _ = tokio::fs::remove_dir_all(&nx_rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&ls_rx_dir).await;
}

#[tokio::test]
async fn test_localsend_decline_403_and_midtransfer_cancel_cleanup() {
    let rx_dir = temp_test_dir("nexsend_ls_decline_cancel");
    let receiver = NexSendCore::new(
        AppSettings {
            device_name: "LS Decline Receiver".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::Off,
            enable_localsend_compat: true,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );

    let mut events = receiver.subscribe_events();
    let rx_responder = receiver.clone();
    let decline_responder = tokio::spawn(async move {
        while let Ok(ev) = events.recv().await {
            if let CoreEvent::IncomingTransferRequest { transfer_id, .. } = ev {
                let _ = rx_responder.dispatch(
                    CoreCommand::RespondToIncomingTransfer {
                        transfer_id,
                        decision: crate::protocol::ReceiverDecisionChoice::Decline,
                    },
                    2_000,
                );
                break;
            }
        }
    });

    let server = Arc::new(
        LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone())
            .await
            .unwrap(),
    );
    let addr = server.local_addr();
    let fp = server.fingerprint().unwrap().to_string();
    let rx_srv = receiver.clone();
    let srv_ref = server.clone();
    let srv_task = tokio::spawn(async move {
        loop {
            if srv_ref.accept_and_serve_once(&rx_srv).await.is_err() {
                break;
            }
        }
    });

    let payload = serde_json::json!({
        "info": {
            "alias": "Decline Sender",
            "version": "2.2",
            "fingerprint": "11223344",
            "download": false
        },
        "files": {
            "f1": {
                "id": "f1",
                "fileName": "secret_doc.pdf",
                "size": 100,
                "fileType": "application/pdf",
                "sha256": format!("{:x}", Sha256::digest([0u8; 100])).to_ascii_uppercase()
            }
        }
    });
    let payload_bytes = serde_json::to_vec(&payload).unwrap();

    let (decline_code, _, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &payload_bytes,
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(decline_code, 403, "Declining LocalSend offer should return HTTP 403");
    let _ = decline_responder.await;

    // Now enable QuickSave::On, prepare 2 files, cancel mid-session -> verify no .part leaks
    receiver
        .dispatch(
            CoreCommand::SetQuickSaveMode {
                mode: QuickSaveMode::On,
            },
            2_500,
        )
        .unwrap();
    let multi_payload = serde_json::json!({
        "info": {
            "alias": "MidCancel Sender",
            "version": "2.2",
            "fingerprint": "55667788",
            "download": false
        },
        "files": {
            "f1": { "id": "f1", "fileName": "part_one.bin", "size": 5, "fileType": "application/octet-stream" },
            "f2": { "id": "f2", "fileName": "part_two.bin", "size": 500, "fileType": "application/octet-stream" }
        }
    });
    let (p_code, p_body, _) = send_localsend_request_once(
        addr,
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &serde_json::to_vec(&multi_payload).unwrap(),
        true,
        Some(fp.clone()),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(p_code, 200);
    let sid = serde_json::from_slice::<serde_json::Value>(&p_body).unwrap()["sessionId"]
        .as_str()
        .unwrap()
        .to_string();

    let (can_code, _, _) = send_localsend_request_once(
        addr,
        "POST",
        &format!("/api/localsend/v2/cancel?sessionId={sid}"),
        "application/json",
        b"",
        true,
        Some(fp),
        Duration::from_secs(5),
    )
    .await
    .unwrap();
    assert_eq!(can_code, 200);

    let leftover_parts: Vec<_> = std::fs::read_dir(&rx_dir)
        .unwrap()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_name().to_string_lossy().contains(".part"))
        .collect();
    assert!(leftover_parts.is_empty(), "No dangling .part files allowed after cancel");

    // Ended on this side, the transfer must not keep the next sender out.
    for _ in 0..2 {
        let (code, body, _) = send_localsend_request_once(
            addr,
            "POST",
            "/api/localsend/v2/prepare-upload",
            "application/json",
            &serde_json::to_vec(&multi_payload).unwrap(),
            true,
            Some(server.fingerprint().unwrap().to_string()),
            Duration::from_secs(5),
        )
        .await
        .unwrap();
        assert_eq!(code, 200);
        let answer: serde_json::Value = serde_json::from_slice(&body).unwrap();
        receiver.fail_transfer(answer["sessionId"].as_str().unwrap(), "Disk full");
    }

    srv_task.abort();
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
}

#[tokio::test]
async fn test_compat_persistence_reload_cycles_and_network_change_dedup() {
    use crate::discovery::NetworkInterfaceInfo;

    let data_dir = temp_test_dir("nx_compat_persist");
    let core = NexSendCore::new(
        AppSettings {
            device_name: "Persist Desk".to_string(),
            enable_localsend_compat: true,
            localsend_pin: Some("8080".to_string()),
            enable_pairdrop_compat: true,
            pairdrop_server_url: "http://127.0.0.1:41234".to_string(),
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "192.168.1.40",
        None,
    );
    core.add_pairdrop_room_secret("S".repeat(128));
    core.save_to_dir(&data_dir).unwrap();

    let reloaded = NexSendCore::load_or_init(
        &data_dir,
        AppSettings::default(),
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "192.168.1.40",
        None,
    )
    .unwrap();
    let snap = reloaded.state_snapshot(1_000);
    assert!(snap.settings.enable_localsend_compat);
    assert_eq!(snap.settings.localsend_pin.as_deref(), Some("8080"));
    assert!(snap.settings.enable_pairdrop_compat);
    assert_eq!(snap.settings.pairdrop_server_url, "http://127.0.0.1:41234");
    assert_eq!(snap.settings.pairdrop_room_secrets, vec!["S".repeat(128)]);
    assert_eq!(snap.pairdrop_status.paired_room_count, 1);

    // Repeated enable/disable cycles evict compat peers cleanly while keeping native peers intact
    let native_prof = DeviceProfile {
        device_id: "NATIVE_KEEP".to_string(),
        display_name: "Native Peer".to_string(),
        avatar_icon: "devices".to_string(),
        form_factor: DeviceFormFactor::Laptop,
        platform: DevicePlatform::Linux,
        public_key_hex: "99".repeat(32),
    };
    reloaded.notify_compat_peer_discovered(
        native_prof,
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: "192.168.1.50:53319".to_string(),
            rtt_ms: Some(1),
        }],
        PeerProtocolKind::NexSend,
        None,
        1_100,
    );

    for cycle in 0..3u64 {
        reloaded
            .dispatch(
                CoreCommand::SetLocalSendCompat {
                    enabled: true,
                    pin: Some("1234".to_string()),
                },
                2_000 + cycle * 100,
            )
            .unwrap();
        reloaded
            .dispatch(
                CoreCommand::SetPairDropCompat {
                    enabled: true,
                    server_url: Some("https://pairdrop.net".to_string()),
                },
                2_010 + cycle * 100,
            )
            .unwrap();
        reloaded.notify_compat_peer_discovered(
            DeviceProfile {
                device_id: "LS-CYC".to_string(),
                display_name: "LS Peer".to_string(),
                avatar_icon: "localsend_compat".to_string(),
                form_factor: DeviceFormFactor::Phone,
                platform: DevicePlatform::Android,
                public_key_hex: "aa".repeat(32),
            },
            DiscoveryMethod::UdpBroadcast,
            vec![TransportEndpoint {
                kind: TransportKind::Lan,
                address: "192.168.1.88:53317".to_string(),
                rtt_ms: Some(3),
            }],
            PeerProtocolKind::LocalSend,
            Some("LocalSend".to_string()),
            2_020 + cycle * 100,
        );
        reloaded.notify_compat_peer_discovered(
            DeviceProfile {
                device_id: "PD-CYC".to_string(),
                display_name: "PD Peer".to_string(),
                avatar_icon: "pairdrop_compat".to_string(),
                form_factor: DeviceFormFactor::Browser,
                platform: DevicePlatform::Browser,
                public_key_hex: "bb".repeat(32),
            },
            DiscoveryMethod::PairDrop,
            vec![TransportEndpoint {
                kind: TransportKind::Relay,
                address: "pairdrop://abc".to_string(),
                rtt_ms: Some(25),
            }],
            PeerProtocolKind::PairDrop,
            Some("PairDrop".to_string()),
            2_025 + cycle * 100,
        );
        assert_eq!(reloaded.state_snapshot(2_030 + cycle * 100).nearby_devices.len(), 3);

        reloaded
            .dispatch(
                CoreCommand::SetLocalSendCompat {
                    enabled: false,
                    pin: None,
                },
                2_040 + cycle * 100,
            )
            .unwrap();
        reloaded
            .dispatch(
                CoreCommand::SetPairDropCompat {
                    enabled: false,
                    server_url: None,
                },
                2_050 + cycle * 100,
            )
            .unwrap();
        let after_disable = reloaded.state_snapshot(2_060 + cycle * 100);
        assert!(!after_disable.settings.enable_localsend_compat);
        assert!(!after_disable.settings.enable_pairdrop_compat);
        assert!(!after_disable.pairdrop_status.connected);
        assert_eq!(after_disable.nearby_devices.len(), 1);
        assert_eq!(after_disable.nearby_devices[0].profile.device_id, "NATIVE_KEEP");
    }

    // Network change updates local_ips & wakes reconfig watchers
    let reconfig_rx = reloaded.subscribe_reconfig();
    reloaded
        .dispatch(
            CoreCommand::NotifyNetworkChanged {
                interfaces: vec![NetworkInterfaceInfo {
                    name: "wlan0".to_string(),
                    ip_address: "10.0.42.15".to_string(),
                    is_loopback: false,
                    is_up: true,
                    is_vpn_or_tunnel: false,
                }],
            },
            3_000,
        )
        .unwrap();
    assert!(reconfig_rx.has_changed().unwrap_or(true));
    assert_eq!(reloaded.state_snapshot(3_001).local_ips, vec!["10.0.42.15".to_string()]);

    let _ = tokio::fs::remove_dir_all(&data_dir).await;
}

#[tokio::test]
#[ignore = "Requires live PairDrop Node.js server via NEXSEND_REAL_PAIRDROP_URL env var"]
async fn test_real_pairdrop_nodejs_server_bidirectional_interop() {
    use crate::compat_io::compute_file_sha256_and_blake3;
    use crate::engine::PairDropControlAction;
    use crate::pairdrop_compat::dispatch_pairdrop_control;
    use crate::protocol_adapter::{ProtocolAdapterContext, ProtocolRegistry};

    let server_url = std::env::var("NEXSEND_REAL_PAIRDROP_URL")
        .expect("NEXSEND_REAL_PAIRDROP_URL must point to running PairDrop server (e.g. http://127.0.0.1:38123)");

    // 1. Verify GET /config against real PairDrop server
    let trimmed_addr = server_url
        .trim_start_matches("http://")
        .trim_end_matches('/');
    let mut http_tcp = tokio::net::TcpStream::connect(trimmed_addr).await.unwrap();
    http_tcp
        .write_all(format!("GET /config HTTP/1.1\r\nHost: {trimmed_addr}\r\nConnection: close\r\n\r\n").as_bytes())
        .await
        .unwrap();
    let mut cfg_raw = Vec::new();
    http_tcp.read_to_end(&mut cfg_raw).await.unwrap();
    let cfg_str = String::from_utf8_lossy(&cfg_raw);
    assert!(cfg_str.starts_with("HTTP/1.1 200 "), "bad /config response: {cfg_str}");
    assert!(cfg_str.contains("signalingServer"), "expected signalingServer in /config");

    let alpha_rx_dir = temp_test_dir("nx_real_pd_alpha_rx");
    let beta_rx_dir = temp_test_dir("nx_real_pd_beta_rx");
    let src_dir = temp_test_dir("nx_real_pd_src");

    let alpha_core = NexSendCore::new(
        AppSettings {
            device_name: "Alpha NexSend".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            enable_localsend_compat: false,
            enable_pairdrop_compat: true,
            pairdrop_server_url: server_url.clone(),
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );
    let beta_core = NexSendCore::new(
        AppSettings {
            device_name: "Beta NexSend".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            enable_localsend_compat: false,
            enable_pairdrop_compat: true,
            pairdrop_server_url: server_url.clone(),
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Linux,
        "127.0.0.1",
        None,
    );

    let (shutdown_tx, shutdown_rx_a) = watch::channel(false);
    let (_scan_tx, scan_rx_a) = watch::channel(0u64);
    let reg = ProtocolRegistry::with_default_adapters();
    let pd_adapter = reg.adapter_for(PeerProtocolKind::PairDrop).unwrap();

    let jh_a = pd_adapter
        .spawn_service(ProtocolAdapterContext {
            core: alpha_core.clone(),
            base_bind_ip: std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            download_dir: alpha_rx_dir.clone(),
            heartbeat_interval: Duration::from_secs(2),
            shutdown_rx: shutdown_rx_a,
            reconfig_rx: alpha_core.subscribe_reconfig(),
            scan_rx: scan_rx_a,
        })
        .unwrap();

    // Wait for Alpha to connect & join IP room first so roles (callee vs caller) are deterministic
    for _ in 0..80 {
        let st = alpha_core.state_snapshot(1_000).pairdrop_status;
        if st.connected && st.peer_id.is_some() && st.display_name.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let alpha_st = alpha_core.state_snapshot(1_500).pairdrop_status;
    assert!(alpha_st.connected, "Alpha failed to connect to real PairDrop server: {:?}", alpha_st.last_error);
    let alpha_ws_id = alpha_st.peer_id.clone().unwrap();

    let (_scan_tx_b, scan_rx_b) = watch::channel(0u64);
    let jh_b = pd_adapter
        .spawn_service(ProtocolAdapterContext {
            core: beta_core.clone(),
            base_bind_ip: std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
            download_dir: beta_rx_dir.clone(),
            heartbeat_interval: Duration::from_secs(2),
            shutdown_rx: shutdown_tx.subscribe(),
            reconfig_rx: beta_core.subscribe_reconfig(),
            scan_rx: scan_rx_b,
        })
        .unwrap();

    for _ in 0..80 {
        let st = beta_core.state_snapshot(2_000).pairdrop_status;
        if st.connected && st.peer_id.is_some() && st.display_name.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let beta_st = beta_core.state_snapshot(2_500).pairdrop_status;
    assert!(beta_st.connected, "Beta failed to connect to real PairDrop server: {:?}", beta_st.last_error);
    let beta_ws_id = beta_st.peer_id.clone().unwrap();

    // Wait for mutual IP-room discovery
    let mut alpha_dev_on_beta = None;
    let mut beta_dev_on_alpha = None;
    for _ in 0..80 {
        alpha_dev_on_beta = beta_core
            .state_snapshot(3_000)
            .nearby_devices
            .into_iter()
            .find(|d| d.endpoints.iter().any(|e| e.address == format!("pairdrop://{alpha_ws_id}")))
            .map(|d| d.profile.device_id);
        beta_dev_on_alpha = alpha_core
            .state_snapshot(3_000)
            .nearby_devices
            .into_iter()
            .find(|d| d.endpoints.iter().any(|e| e.address == format!("pairdrop://{beta_ws_id}")))
            .map(|d| d.profile.device_id);
        if alpha_dev_on_beta.is_some() && beta_dev_on_alpha.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let alpha_dev_id = alpha_dev_on_beta.expect("Beta did not discover Alpha in real PairDrop IP room");
    let beta_dev_id = beta_dev_on_alpha.expect("Alpha did not discover Beta in real PairDrop IP room");

    // 2. Test real 6-digit pairing between Alpha & Beta via Node.js server
    dispatch_pairdrop_control(&alpha_core, PairDropControlAction::InitiatePair);
    let mut pair_key = None;
    for _ in 0..40 {
        pair_key = alpha_core.state_snapshot(3_500).pairdrop_status.active_pair_key;
        if pair_key.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    let pair_key = pair_key.expect("Real PairDrop server did not issue 6-digit pair key");
    assert_eq!(pair_key.len(), 6);
    dispatch_pairdrop_control(&beta_core, PairDropControlAction::JoinPairKey(pair_key));
    for _ in 0..40 {
        if alpha_core.state_snapshot(3_800).pairdrop_status.paired_room_count >= 1
            && beta_core.state_snapshot(3_800).pairdrop_status.paired_room_count >= 1
        {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert!(alpha_core.state_snapshot(3_900).pairdrop_status.paired_room_count >= 1);
    assert!(beta_core.state_snapshot(3_900).pairdrop_status.paired_room_count >= 1);

    // 3. Test public room creation against real PairDrop server
    dispatch_pairdrop_control(&alpha_core, PairDropControlAction::JoinPublicRoom(None));
    for _ in 0..40 {
        if alpha_core.state_snapshot(4_000).pairdrop_status.public_room_id.is_some() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert_eq!(
        alpha_core.state_snapshot(4_100).pairdrop_status.public_room_id.as_ref().map(|s| s.len()),
        Some(5)
    );

    // Give WebRTC DTLS/SCTP DataChannel a moment to establish cleanly over loopback
    tokio::time::sleep(Duration::from_millis(500)).await;

    // 4. Bidirectional file (>1.5 MiB crossing partition boundary) & text transfer via ProtocolRegistry
    let f_ab_path = src_dir.join("alpha_to_beta_1600k.bin");
    let f_ba_path = src_dir.join("beta_to_alpha_日本語.bin");
    let data_ab: Vec<u8> = (0..1_600_000usize).map(|i| (i % 251) as u8).collect();
    let data_ba: Vec<u8> = (0..1_200_000usize).map(|i| ((i * 7) % 241) as u8).collect();
    tokio::fs::write(&f_ab_path, &data_ab).await.unwrap();
    tokio::fs::write(&f_ba_path, &data_ba).await.unwrap();
    let (_, sha_ab, b3_ab) = compute_file_sha256_and_blake3(&f_ab_path).await.unwrap();
    let (_, sha_ba, b3_ba) = compute_file_sha256_and_blake3(&f_ba_path).await.unwrap();

    let mut beta_events = beta_core.subscribe_events();
    let mut alpha_events = alpha_core.subscribe_events();

    let tx_ab_res = tokio::time::timeout(
        Duration::from_secs(20),
        reg.send_files_to_target(
            &alpha_core,
            &reg.resolve_target_for_device(&alpha_core, &beta_dev_id).unwrap(),
            "real-pd-ab-file",
            &[OutgoingFileSpec {
                file_id: "ab-1".to_string(),
                relative_path: "alpha_to_beta_1600k.bin".to_string(),
                local_disk_path: f_ab_path.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
            0,
        ),
    )
    .await
    .expect("Alpha -> Beta real PairDrop file transfer timed out")
    .expect("Alpha -> Beta real PairDrop file transfer failed");
    assert_eq!(tx_ab_res.total_bytes, 1_600_000);

    tokio::time::timeout(
        Duration::from_secs(10),
        reg.send_text_to_target(
            &alpha_core,
            &reg.resolve_target_for_device(&alpha_core, &beta_dev_id).unwrap(),
            "real-pd-ab-txt",
            "Real PairDrop v1.11.2 ✓ 🚀",
        ),
    )
    .await
    .expect("Alpha -> Beta text timed out")
    .expect("Alpha -> Beta text failed");

    let tx_ba_res = tokio::time::timeout(
        Duration::from_secs(20),
        reg.send_files_to_target(
            &beta_core,
            &reg.resolve_target_for_device(&beta_core, &alpha_dev_id).unwrap(),
            "real-pd-ba-file",
            &[OutgoingFileSpec {
                file_id: "ba-1".to_string(),
                relative_path: "beta_to_alpha_日本語.bin".to_string(),
                local_disk_path: f_ba_path.clone(),
                mime_type: "application/octet-stream".to_string(),
                content_kind: TransferContentKind::File,
            }],
            0,
        ),
    )
    .await
    .expect("Beta -> Alpha real PairDrop file transfer timed out")
    .expect("Beta -> Alpha real PairDrop file transfer failed");
    assert_eq!(tx_ba_res.total_bytes, 1_200_000);

    tokio::time::timeout(
        Duration::from_secs(10),
        reg.send_text_to_target(
            &beta_core,
            &reg.resolve_target_for_device(&beta_core, &alpha_dev_id).unwrap(),
            "real-pd-ba-txt",
            "Reverse PairDrop -> NexSend ✓ 🎉",
        ),
    )
    .await
    .expect("Beta -> Alpha text timed out")
    .expect("Beta -> Alpha text failed");

    // Verify saved files and incoming text events on BOTH sides
    tokio::time::sleep(Duration::from_millis(250)).await;
    let (_, got_sha_ab, got_b3_ab) =
        compute_file_sha256_and_blake3(&beta_rx_dir.join("alpha_to_beta_1600k.bin"))
            .await
            .unwrap();
    assert_eq!(got_sha_ab, sha_ab);
    assert_eq!(got_b3_ab, b3_ab);

    let (_, got_sha_ba, got_b3_ba) =
        compute_file_sha256_and_blake3(&alpha_rx_dir.join("beta_to_alpha_日本語.bin"))
            .await
            .unwrap();
    assert_eq!(got_sha_ba, sha_ba);
    assert_eq!(got_b3_ba, b3_ba);

    let mut beta_got_txt = false;
    while let Ok(Ok(ev)) = tokio::time::timeout(Duration::from_millis(200), beta_events.recv()).await {
        if let CoreEvent::IncomingTextReceived { text_content, .. } = ev {
            if text_content == "Real PairDrop v1.11.2 ✓ 🚀" {
                beta_got_txt = true;
                break;
            }
        }
    }
    assert!(beta_got_txt, "Beta did not receive IncomingTextReceived");

    let mut alpha_got_txt = false;
    while let Ok(Ok(ev)) = tokio::time::timeout(Duration::from_millis(200), alpha_events.recv()).await {
        if let CoreEvent::IncomingTextReceived { text_content, .. } = ev {
            if text_content == "Reverse PairDrop -> NexSend ✓ 🎉" {
                alpha_got_txt = true;
                break;
            }
        }
    }
    assert!(alpha_got_txt, "Alpha did not receive IncomingTextReceived");

    let _ = shutdown_tx.send(true);
    let _ = jh_a.await;
    let _ = jh_b.await;
    let _ = tokio::fs::remove_dir_all(&alpha_rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&beta_rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
}

#[tokio::test]
async fn test_pairdrop_decline_and_multiroom_peer_left_fallback() {
    let rx_dir = temp_test_dir("nx_pd_decline_rx");
    let src_dir = temp_test_dir("nx_pd_decline_src");
    let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], 0)))
        .await
        .unwrap();
    let sig_addr = listener.local_addr().unwrap();

    let observed_rooms = Arc::new(Mutex::new(Vec::<(String, String)>::new()));
    let observed_rooms_srv = observed_rooms.clone();
    let (ctrl_tx, mut ctrl_rx) = mpsc::unbounded_channel::<serde_json::Value>();

    let srv_task = tokio::spawn(async move {
        let Ok((mut tcp, _)) = listener.accept().await else {
            return;
        };
        let mut peek = [0u8; 256];
        let n = tcp.peek(&mut peek).await.unwrap_or(0);
        if String::from_utf8_lossy(&peek[..n]).starts_with("GET /config") {
            let mut drain = [0u8; 1024];
            let _ = tcp.read(&mut drain).await;
            let json = r#"{"signalingServer":false,"buttons":[]}"#;
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                json.len(),
                json
            );
            let _ = tcp.write_all(resp.as_bytes()).await;
            let _ = tcp.flush().await;
            drop(tcp);
            let Ok((t2, _)) = listener.accept().await else {
                return;
            };
            tcp = t2;
        }

        let ws = tokio_tungstenite::accept_async(tcp).await.unwrap();
        let (mut sink, mut read) = ws.split();
        let _ = sink
            .send(WsMessage::Text(
                r#"{"type":"ws-config","wsConfig":{"rtcConfig":{"iceServers":[]},"wsFallback":true}}"#
                    .into(),
            ))
            .await;
        let _ = sink
            .send(WsMessage::Text(
                r#"{"type":"display-name","displayName":"Local Test","deviceName":"Win","peerId":"nx-local","peerIdHash":123456}"#
                    .into(),
            ))
            .await;

        let remote_peer_json = serde_json::json!({
            "id": "pd-multi-1",
            "name": { "os": "Linux", "browser": "Firefox", "deviceName": "Linux Firefox", "displayName": "Cobalt Jay" },
            "rtcSupported": false
        });

        loop {
            tokio::select! {
                Some(ctrl) = ctrl_rx.recv() => {
                    if sink.send(WsMessage::Text(ctrl.to_string().into())).await.is_err() {
                        break;
                    }
                }
                maybe_msg = read.next() => {
                    let Some(Ok(WsMessage::Text(txt))) = maybe_msg else {
                        break;
                    };
                    let Ok(val) = serde_json::from_str::<serde_json::Value>(&txt) else { continue; };
                    match val["type"].as_str().unwrap_or("") {
                        "join-ip-room" => {
                            let _ = sink
                                .send(WsMessage::Text(
                                    serde_json::json!({
                                        "type": "peers",
                                        "roomType": "ip",
                                        "roomId": "127.0.0.1",
                                        "peers": [remote_peer_json],
                                    })
                                    .to_string()
                                    .into(),
                                ))
                                .await;
                        }
                        "request" => {
                            let rt = val["roomType"].as_str().unwrap_or("").to_string();
                            let rid = val["roomId"].as_str().unwrap_or("").to_string();
                            observed_rooms_srv.lock().unwrap().push((rt.clone(), rid.clone()));
                            let _ = sink
                                .send(WsMessage::Text(
                                    serde_json::json!({
                                        "type": "files-transfer-response",
                                        "sender": { "id": "pd-multi-1", "rtcSupported": false },
                                        "roomType": rt,
                                        "roomId": rid,
                                        "accepted": false,
                                        "reason": "Declined by remote test peer"
                                    })
                                    .to_string()
                                    .into(),
                                ))
                                .await;
                        }
                        _ => {}
                    }
                }
            }
        }
    });

    let nx = make_test_core("MultiRoom Node", DevicePlatform::Windows);
    nx.dispatch(
        CoreCommand::SetPairDropCompat {
            enabled: true,
            server_url: Some(format!("http://{sig_addr}")),
        },
        1_000,
    )
    .unwrap();
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let pd_handle = spawn_runtime_pairdrop_loop(
        nx.clone(),
        std::net::IpAddr::V4(std::net::Ipv4Addr::LOCALHOST),
        rx_dir.clone(),
        shutdown_rx,
        nx.subscribe_reconfig(),
    );

    for _ in 0..40 {
        if nx
            .state_snapshot(2_000)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == "pairdrop://pd-multi-1"))
        {
            break;
        }
        tokio::time::sleep(Duration::from_millis(40)).await;
    }

    let sample = src_dir.join("declined.bin");
    tokio::fs::write(&sample, b"decline test").await.unwrap();
    let spec = OutgoingFileSpec {
        file_id: "dec-1".to_string(),
        relative_path: "declined.bin".to_string(),
        local_disk_path: sample,
        mime_type: "application/octet-stream".to_string(),
        content_kind: TransferContentKind::File,
    };

    // 1. Transfer 1 while in IP room -> declined cleanly
    let err = send_files_to_pairdrop_peer(&nx, "pd-multi-1", "pd-dec-1", std::slice::from_ref(&spec))
        .await
        .unwrap_err();
    assert!(err.user_message().contains("declined"), "unexpected err: {err}");

    // 2. Peer also joins public-id room, then leaves IP room -> stays alive and switches shared_room!
    let _ = ctrl_tx.send(serde_json::json!({
        "type": "peer-joined",
        "roomType": "public-id",
        "roomId": "roomx",
        "peer": {
            "id": "pd-multi-1",
            "name": { "os": "Linux", "browser": "Firefox", "deviceName": "Linux Firefox", "displayName": "Cobalt Jay" },
            "rtcSupported": false
        }
    }));
    tokio::time::sleep(Duration::from_millis(60)).await;
    let _ = ctrl_tx.send(serde_json::json!({
        "type": "peer-left",
        "peerId": "pd-multi-1",
        "roomType": "ip"
    }));
    tokio::time::sleep(Duration::from_millis(80)).await;

    assert!(
        nx.state_snapshot(3_000)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == "pairdrop://pd-multi-1")),
        "Peer must remain reachable via public-id after leaving ip room"
    );

    let _ = send_files_to_pairdrop_peer(&nx, "pd-multi-1", "pd-dec-2", std::slice::from_ref(&spec)).await;
    {
        let rooms = observed_rooms.lock().unwrap();
        assert_eq!(rooms.len(), 2);
        assert_eq!(rooms[0], ("ip".to_string(), "127.0.0.1".to_string()));
        assert_eq!(rooms[1], ("public-id".to_string(), "roomx".to_string()));
    }

    // 3. Peer leaves final room -> evicted cleanly
    let _ = ctrl_tx.send(serde_json::json!({
        "type": "peer-left",
        "peerId": "pd-multi-1",
        "roomType": "public-id"
    }));
    for _ in 0..20 {
        if !nx
            .state_snapshot(3_500)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == "pairdrop://pd-multi-1"))
        {
            break;
        }
        tokio::time::sleep(Duration::from_millis(30)).await;
    }
    assert!(
        !nx.state_snapshot(4_000)
            .nearby_devices
            .iter()
            .any(|d| d.endpoints.iter().any(|e| e.address == "pairdrop://pd-multi-1")),
        "Peer must be evicted after leaving all PairDrop rooms"
    );

    let _ = shutdown_tx.send(true);
    let _ = pd_handle.await;
    srv_task.abort();
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
}

#[tokio::test]
async fn test_compat_defaults_and_preserves_explicit_false() {
    let defaults = AppSettings::default();
    assert!(
        defaults.enable_localsend_compat,
        "LocalSend compatibility must be enabled by default on new installs"
    );
    assert!(
        !defaults.enable_pairdrop_compat,
        "PairDrop compatibility contacts an outside signalling server, so it must be opt-in"
    );
    assert!(defaults.enable_quickshare_compat, "Quick Share must be enabled by default");
    assert!(defaults.localsend_pin.is_none());

    // Legacy JSON without the compat fields: LocalSend (local network only) defaults on,
    // PairDrop (outside signalling server) defaults off.
    let legacy_settings: AppSettings = serde_json::from_str("{}").unwrap();
    assert!(legacy_settings.enable_localsend_compat);
    assert!(!legacy_settings.enable_pairdrop_compat);
    assert!(legacy_settings.enable_quickshare_compat);
    let opted_out: AppSettings =
        serde_json::from_str(r#"{"enable_quickshare_compat":false}"#).unwrap();
    assert!(!opted_out.enable_quickshare_compat);

    // An explicit opt-in survives a round trip.
    let opted_in: AppSettings =
        serde_json::from_str(r#"{"enable_pairdrop_compat":true}"#).unwrap();
    assert!(opted_in.enable_pairdrop_compat);

    // Persisted explicit false preferences must NEVER be overwritten on reload
    let dir = temp_test_dir("nx_compat_defaults_preserve");
    let custom = NexSendCore::new(
        AppSettings {
            device_name: "Custom Off".to_string(),
            enable_localsend_compat: false,
            enable_pairdrop_compat: false,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );
    custom.save_to_dir(&dir).unwrap();

    let reloaded = NexSendCore::load_or_init(
        &dir,
        AppSettings::default(),
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    )
    .unwrap();
    let snap = reloaded.state_snapshot(1_000);
    assert!(
        !snap.settings.enable_localsend_compat,
        "Explicitly disabled LocalSend compat must remain disabled on reload"
    );
    assert!(
        !snap.settings.enable_pairdrop_compat,
        "Explicitly disabled PairDrop compat must remain disabled on reload"
    );

    let _ = tokio::fs::remove_dir_all(&dir).await;
}

#[tokio::test]
async fn test_localsend_dynamic_pin_prompt_retry_cancel_and_text() {
    let src_dir = temp_test_dir("nx_ls_dyn_pin_src");
    let rx_dir = temp_test_dir("nx_ls_dyn_pin_rx");
    let file_path = src_dir.join("Confidential Report (2026).txt");
    let payload = b"Verified LocalSend dynamic PIN transfer payload!";
    tokio::fs::write(&file_path, payload).await.unwrap();

    let rx_core = NexSendCore::new(
        AppSettings {
            device_name: "PIN Receiver".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            enable_localsend_compat: true,
            localsend_pin: Some("7391".to_string()),
            ..AppSettings::default()
        },
        DeviceFormFactor::Phone,
        DevicePlatform::Android,
        "127.0.0.1",
        None,
    );
    // Give sender a DIFFERENT local incoming PIN to prove outbound transfers never send local settings.localsend_pin.
    let tx_core = NexSendCore::new(
        AppSettings {
            device_name: "PIN Sender".to_string(),
            visibility_mode: VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::On,
            enable_localsend_compat: true,
            localsend_pin: Some("9999".to_string()),
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );

    let server = LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone())
        .await
        .unwrap();
    let addr = server.local_addr();
    let srv_core = rx_core.clone();
    let srv_task = tokio::spawn(async move {
        while server.accept_and_serve_once(&srv_core).await.is_ok() {}
    });

    tx_core.notify_compat_peer_discovered(
        rx_core.local_identity().profile,
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: addr.to_string(),
            rtt_ms: Some(2),
        }],
        PeerProtocolKind::LocalSend,
        Some("LocalSend 2.2".to_string()),
        1_000,
    );

    let mut tx_events = tx_core.subscribe_events();
    let mut rx_events = rx_core.subscribe_events();
    let spec = OutgoingFileSpec {
        file_id: "dyn-f1".to_string(),
        relative_path: "Confidential Report (2026).txt".to_string(),
        local_disk_path: file_path.clone(),
        mime_type: "text/plain".to_string(),
        content_kind: TransferContentKind::File,
    };

    // 1. Wrong PIN -> invalid_attempt=true -> Correct PIN -> File arrives intact
    let tx_cl = tx_core.clone();
    let spec_cl = spec.clone();
    let file_send_fut =
        tokio::spawn(async move { send_to_localsend_v2_peer(&tx_cl, addr, "dyn-pin-file-1", &[spec_cl]).await });

    let first_prompt = tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            if let Ok(CoreEvent::LocalSendPinRequired {
                transfer_id,
                invalid_attempt,
                peer_display_name,
                ..
            }) = tx_events.recv().await
            {
                break (transfer_id, invalid_attempt, peer_display_name);
            }
        }
    })
    .await
    .expect("Timed out waiting for initial LocalSendPinRequired event");
    assert_eq!(first_prompt.0, "dyn-pin-file-1");
    assert!(!first_prompt.1, "Initial 401 prompt must not flag invalid_attempt");
    assert_eq!(first_prompt.2, "PIN Receiver");

    let snap_mid = tx_core.state_snapshot(1_500);
    assert_eq!(snap_mid.pending_localsend_pin_prompts.len(), 1);
    assert_eq!(
        snap_mid.pending_localsend_pin_prompts[0].transfer_id,
        "dyn-pin-file-1"
    );

    tx_core
        .dispatch(
            CoreCommand::RespondToLocalSendPin {
                transfer_id: "dyn-pin-file-1".to_string(),
                pin: Some("0000".to_string()),
            },
            1_600,
        )
        .unwrap();

    let second_prompt = tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            if let Ok(CoreEvent::LocalSendPinRequired {
                transfer_id,
                invalid_attempt,
                ..
            }) = tx_events.recv().await
            {
                break (transfer_id, invalid_attempt);
            }
        }
    })
    .await
    .expect("Timed out waiting for retry LocalSendPinRequired event");
    assert_eq!(second_prompt.0, "dyn-pin-file-1");
    assert!(second_prompt.1, "Second prompt after wrong PIN must flag invalid_attempt=true");

    tx_core
        .dispatch(
            CoreCommand::RespondToLocalSendPin {
                transfer_id: "dyn-pin-file-1".to_string(),
                pin: Some("7391".to_string()),
            },
            1_700,
        )
        .unwrap();

    let summary = file_send_fut
        .await
        .unwrap()
        .expect("LocalSend upload after dynamic PIN entry should succeed");
    assert_eq!(summary.uploaded_files_count, 1);
    let saved = tokio::fs::read(rx_dir.join("Confidential Report (2026).txt"))
        .await
        .unwrap();
    assert_eq!(saved, payload);
    assert!(tx_core
        .state_snapshot(1_800)
        .pending_localsend_pin_prompts
        .is_empty());
    assert_eq!(
        tx_core.state_snapshot(1_800).settings.localsend_pin.as_deref(),
        Some("9999"),
        "Outbound dynamic PIN entry must not overwrite local receiver PIN setting"
    );

    // 2. Dynamic PIN works for text snippets too
    let tx_cl2 = tx_core.clone();
    let text_send_fut = tokio::spawn(async move {
        send_text_to_localsend_peer(&tx_cl2, addr, "dyn-pin-txt-1", "Dynamic PIN text ✓").await
    });
    tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            if let Ok(CoreEvent::LocalSendPinRequired { transfer_id, .. }) = tx_events.recv().await
            {
                if transfer_id == "dyn-pin-txt-1" {
                    break;
                }
            }
        }
    })
    .await
    .expect("Timed out waiting for text LocalSendPinRequired");
    tx_core
        .dispatch(
            CoreCommand::RespondToLocalSendPin {
                transfer_id: "dyn-pin-txt-1".to_string(),
                pin: Some("7391".to_string()),
            },
            1_900,
        )
        .unwrap();
    text_send_fut
        .await
        .unwrap()
        .expect("LocalSend text transfer with dynamic PIN should succeed");
    let got_txt = tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            if let Ok(CoreEvent::IncomingTextReceived { text_content, .. }) = rx_events.recv().await
            {
                if text_content == "Dynamic PIN text ✓" {
                    return true;
                }
            }
        }
    })
    .await
    .unwrap_or(false);
    assert!(got_txt);

    // 3. Cancelling PIN prompt aborts cleanly without leaving stale pending prompts
    let tx_cl3 = tx_core.clone();
    let spec_cl3 = spec.clone();
    let cancel_fut =
        tokio::spawn(async move { send_to_localsend_v2_peer(&tx_cl3, addr, "dyn-pin-cancel", &[spec_cl3]).await });
    tokio::time::timeout(Duration::from_secs(5), async {
        loop {
            if let Ok(CoreEvent::LocalSendPinRequired { transfer_id, .. }) = tx_events.recv().await
            {
                if transfer_id == "dyn-pin-cancel" {
                    break;
                }
            }
        }
    })
    .await
    .expect("Timed out waiting for cancel prompt");
    tx_core
        .dispatch(
            CoreCommand::RespondToLocalSendPin {
                transfer_id: "dyn-pin-cancel".to_string(),
                pin: None,
            },
            2_000,
        )
        .unwrap();
    let cancel_res = cancel_fut.await.unwrap();
    assert!(matches!(cancel_res, Err(crate::error::CoreError::AuthenticationFailed)));
    assert!(tx_core
        .state_snapshot(2_100)
        .pending_localsend_pin_prompts
        .is_empty());

    srv_task.abort();
    let _ = tokio::fs::remove_dir_all(&src_dir).await;
    let _ = tokio::fs::remove_dir_all(&rx_dir).await;
}

/// Regression test for LocalSend tests that failed at random with a TLS handshake timeout.
///
/// The endpoint registry is shared by the whole process. Every running core used to send
/// keepalive probes to every endpoint in it, and to wipe all of it when its own LocalSend
/// compatibility was turned off. With several cores in one process, as in this test suite, a
/// core probed listeners that only another core knew about and kept them busy while their
/// own client waited.
#[test]
fn test_localsend_endpoint_registry_keeps_each_core_to_the_endpoints_it_found() {
    use crate::localsend_compat::{
        clear_localsend_endpoints_found_by, get_localsend_endpoint_meta,
        localsend_endpoints_found_by, register_localsend_endpoint_meta_for,
    };

    let first = make_test_core("Registry First", DevicePlatform::Linux);
    let second = make_test_core("Registry Second", DevicePlatform::Windows);
    assert_eq!(first.instance_token(), first.clone().instance_token());
    assert_ne!(first.instance_token(), second.instance_token());

    // Documentation-only addresses (RFC 5737), so no other test shares these entries.
    let meta = |last_octet: u8| LocalSendEndpointMeta {
        addr: SocketAddr::from(([203, 0, 113, last_octet], 53317)),
        protocol: "https".to_string(),
        fingerprint: Some("AB".repeat(32)),
        version: "2.1".to_string(),
        download: false,
        device_id: format!("LS-REGISTRY-{last_octet}"),
        last_seen_unix_ms: 1_000,
    };
    let only_first = meta(1);
    let shared = meta(2);
    let nobody = meta(3);
    register_localsend_endpoint_meta_for(&first, only_first.clone());
    register_localsend_endpoint_meta_for(&first, shared.clone());
    register_localsend_endpoint_meta_for(&second, shared.clone());
    register_localsend_endpoint_meta(nobody.clone());

    let found_by = |core: &NexSendCore| {
        let mut addrs: Vec<SocketAddr> = localsend_endpoints_found_by(core.instance_token())
            .into_iter()
            .map(|m| m.addr)
            .collect();
        addrs.sort();
        addrs
    };
    // A core keeps alive what it found itself, and nothing else.
    assert_eq!(found_by(&first), vec![only_first.addr, shared.addr]);
    assert_eq!(found_by(&second), vec![shared.addr]);
    // Lookups by address stay open to every core.
    assert_eq!(get_localsend_endpoint_meta(nobody.addr), Some(nobody.clone()));

    // New metadata for a known endpoint does not take it away from the core that found it.
    register_localsend_endpoint_meta(only_first.clone());
    assert_eq!(found_by(&first), vec![only_first.addr, shared.addr]);

    // Turning LocalSend compatibility off in one core forgets only that core's endpoints.
    clear_localsend_endpoints_found_by(second.instance_token());
    assert_eq!(found_by(&second), Vec::<SocketAddr>::new());
    assert_eq!(found_by(&first), vec![only_first.addr, shared.addr]);
    assert!(get_localsend_endpoint_meta(shared.addr).is_some());
    assert!(get_localsend_endpoint_meta(nobody.addr).is_some());

    clear_localsend_endpoints_found_by(first.instance_token());
    assert!(get_localsend_endpoint_meta(only_first.addr).is_none());
    assert!(get_localsend_endpoint_meta(shared.addr).is_none());
    assert!(get_localsend_endpoint_meta(nobody.addr).is_some());
}

/// A LocalSend sender is who its TLS client certificate says it is. A fingerprint that is only
/// written in the request body must not inherit the trust of the device it names.
#[tokio::test]
async fn test_localsend_sender_identity_comes_from_the_client_certificate() {
    let rx_dir = temp_test_dir("nx_ls_sender_identity");
    let receiver = NexSendCore::new(
        AppSettings {
            device_name: "Identity Receiver".to_string(),
            visibility_mode: crate::discovery::VisibilityMode::Everyone,
            quick_save_mode: QuickSaveMode::Favorites,
            auto_accept_trusted_devices: true,
            enable_localsend_compat: true,
            ..AppSettings::default()
        },
        DeviceFormFactor::Desktop,
        DevicePlatform::Windows,
        "127.0.0.1",
        None,
    );

    let https_server = Arc::new(
        LocalSendHttpServer::bind(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone())
            .await
            .unwrap(),
    );
    let http_server = Arc::new(
        LocalSendHttpServer::bind_with_tls(SocketAddr::from(([127, 0, 0, 1], 0)), rx_dir.clone(), false)
            .await
            .unwrap(),
    );
    let mut server_tasks = Vec::new();
    for server in [https_server.clone(), http_server.clone()] {
        let core = receiver.clone();
        server_tasks.push(tokio::spawn(async move {
            while server.accept_and_serve_once(&core).await.is_ok() {}
        }));
    }

    // Tests share one process-wide TLS identity, so the certificate this client presents has
    // the same fingerprint as the server's own.
    let trusted_fp = https_server.fingerprint().unwrap().to_string();
    let info = |fingerprint: &str| {
        serde_json::json!({
            "alias": "Office Laptop",
            "version": "2.2",
            "deviceModel": "Windows",
            "deviceType": "desktop",
            "fingerprint": fingerprint,
            "port": 53317,
            "protocol": "https",
            "download": false
        })
    };
    let trusted_profile = serde_json::from_value::<LocalSendPeerDto>(info(&trusted_fp))
        .unwrap()
        .to_device_profile();
    receiver.notify_compat_peer_discovered(
        trusted_profile.clone(),
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: "127.0.0.1:53317".to_string(),
            rtt_ms: Some(1),
        }],
        PeerProtocolKind::LocalSend,
        Some("LocalSend 2.2".to_string()),
        1_000,
    );
    receiver
        .dispatch(
            CoreCommand::SetPeerTrust {
                device_id: trusted_profile.device_id.clone(),
                trust_level: crate::crypto::TrustLevel::Trusted,
            },
            1_010,
        )
        .unwrap();

    let prepare_body = |fingerprint: &str| {
        serde_json::to_vec(&serde_json::json!({
            "info": info(fingerprint),
            "files": {
                "f1": {
                    "id": "f1",
                    "fileName": "notes.txt",
                    "size": 5,
                    "fileType": "application/octet-stream",
                    "sha256": format!("{:x}", Sha256::digest(b"hello")).to_ascii_uppercase()
                }
            }
        }))
        .unwrap()
    };

    // 1. Plain HTTP carries no proof. The request names the trusted device, yet the receiver
    //    must ask instead of accepting on that device's standing.
    let mut events = receiver.subscribe_events();
    let responder_core = receiver.clone();
    let asked = tokio::spawn(async move {
        while let Ok(ev) = events.recv().await {
            if let CoreEvent::IncomingTransferRequest { transfer_id, .. } = ev {
                let _ = responder_core.dispatch(
                    CoreCommand::RespondToIncomingTransfer {
                        transfer_id,
                        decision: crate::protocol::ReceiverDecisionChoice::Decline,
                    },
                    2_000,
                );
                return true;
            }
        }
        false
    });
    let (spoof_code, _, _) = send_localsend_request_once(
        http_server.local_addr(),
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &prepare_body(&trusted_fp),
        false,
        None,
        Duration::from_secs(10),
    )
    .await
    .unwrap();
    assert_eq!(spoof_code, 403, "an unproven sender must wait for the user, who declined here");
    assert!(
        tokio::time::timeout(Duration::from_secs(5), asked).await.unwrap().unwrap(),
        "the receiver must have been asked about the unproven sender"
    );
    let still_trusted = receiver
        .state_snapshot(3_000)
        .trusted_devices
        .into_iter()
        .find(|r| r.profile.device_id == trusted_profile.device_id)
        .expect("the trusted record must survive the spoofed offer");
    assert_eq!(still_trusted.trust_level, crate::crypto::TrustLevel::Trusted);

    // 2. Over TLS the client certificate decides. The body names somebody else; the
    //    certificate belongs to the trusted device, so the offer is accepted without a prompt.
    let (proven_code, proven_body, _) = send_localsend_request_once(
        https_server.local_addr(),
        "POST",
        "/api/localsend/v2/prepare-upload",
        "application/json",
        &prepare_body("0000SOMEBODYELSE0000"),
        true,
        Some(trusted_fp.clone()),
        Duration::from_secs(10),
    )
    .await
    .unwrap();
    assert_eq!(proven_code, 200, "a sender proven by its certificate keeps its trust");
    let accepted: serde_json::Value = serde_json::from_slice(&proven_body).unwrap();
    assert!(accepted["files"]["f1"].is_string(), "an upload token must be issued: {accepted}");
    let senders: Vec<String> = receiver
        .state_snapshot(4_000)
        .active_transfers
        .into_iter()
        .map(|t| t.peer_device_id)
        .collect();
    assert!(
        senders.contains(&trusted_profile.device_id),
        "the accepted transfer must be recorded under the certificate's identity, got {senders:?}"
    );

    for task in server_tasks {
        task.abort();
    }
    let _ = std::fs::remove_dir_all(&rx_dir);
}

fn nearby_ids(core: &NexSendCore) -> Vec<String> {
    core.state_snapshot(0)
        .nearby_devices
        .iter()
        .map(|d| d.profile.device_id.clone())
        .collect()
}

fn see_peer(core: &NexSendCore, id: &str, address: SocketAddr, protocol: PeerProtocolKind) {
    see_peer_since(core, id, address, protocol, Duration::ZERO);
}

/// Records a device that was last heard from `silent_for` ago.
fn see_peer_since(
    core: &NexSendCore,
    id: &str,
    address: SocketAddr,
    protocol: PeerProtocolKind,
    silent_for: Duration,
) {
    let now = (SystemTime::now() - silent_for)
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64;
    core.notify_compat_peer_discovered(
        DeviceProfile {
            device_id: id.to_string(),
            display_name: id.to_string(),
            avatar_icon: "phone".to_string(),
            form_factor: DeviceFormFactor::Phone,
            platform: DevicePlatform::Android,
            public_key_hex: "44".repeat(32),
        },
        DiscoveryMethod::UdpBroadcast,
        vec![TransportEndpoint {
            kind: TransportKind::Lan,
            address: address.to_string(),
            rtt_ms: Some(2),
        }],
        protocol,
        None,
        now,
    )
    .expect("peer is recorded");
}

/// A device that is switched off says no goodbye. The running discovery loop must notice its
/// silence by itself and tell the app.
#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn test_switched_off_device_leaves_the_nearby_list_by_itself() {
    let dir = temp_test_dir("nexsend_gone");
    let core = make_test_core("Watcher", DevicePlatform::Windows);
    let runtime = NexSendRuntime::start(
        core.clone(),
        RuntimeConfig {
            discovery_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            transfer_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            browser_share_bind_addr: SocketAddr::from(([127, 0, 0, 1], 0)),
            download_dir: dir.clone(),
            heartbeat_interval: Duration::from_secs(2),
        },
    )
    .await
    .unwrap();
    let mut events = core.subscribe_events();
    see_peer_since(
        &core,
        "SWITCHED-OFF",
        SocketAddr::from(([127, 0, 0, 1], 9)),
        PeerProtocolKind::NexSend,
        Duration::from_millis(STALE_DEVICE_TIMEOUT_MS - 5_000),
    );
    assert_eq!(nearby_ids(&core), ["SWITCHED-OFF"]);

    let lost = tokio::time::timeout(Duration::from_secs(10), async {
        loop {
            if let Ok(CoreEvent::DeviceLost { device_id }) = events.recv().await {
                return device_id;
            }
        }
    })
    .await
    .expect("the device is reported as gone within ten seconds");
    assert_eq!(lost, "SWITCHED-OFF");
    assert!(nearby_ids(&core).is_empty());

    runtime.shutdown().await;
    let _ = tokio::fs::remove_dir_all(&dir).await;
}

#[test]
fn test_localsend_device_that_stops_answering_is_taken_off_the_list() {
    let core = make_test_core("Watcher", DevicePlatform::Windows);
    let addr = SocketAddr::from(([127, 0, 0, 1], 9));
    let meta = LocalSendEndpointMeta {
        addr,
        protocol: "https".to_string(),
        fingerprint: None,
        version: "2.1".to_string(),
        download: false,
        device_id: "LS-OFF".to_string(),
        last_seen_unix_ms: 0,
    };
    let missed = Mutex::new(HashMap::new());
    see_peer(&core, "LS-OFF", addr, PeerProtocolKind::LocalSend);

    // One missed check may be a slow device.
    note_missed_localsend_check(&core, &missed, &meta);
    assert_eq!(nearby_ids(&core), ["LS-OFF"]);
    note_missed_localsend_check(&core, &missed, &meta);
    assert!(nearby_ids(&core).is_empty());

    // It comes back, and the count starts afresh.
    see_peer(&core, "LS-OFF", addr, PeerProtocolKind::LocalSend);
    note_missed_localsend_check(&core, &missed, &meta);
    assert_eq!(nearby_ids(&core), ["LS-OFF"]);
}
