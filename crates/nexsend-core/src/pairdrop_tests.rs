//! PairDrop rooms: being found over IPv4 and IPv6, and getting a lost connection back. The server
//! and the page here behave as pairdrop.net does.

use crate::boundary::CoreCommand;
use crate::identity::{DeviceFormFactor, DevicePlatform};
use crate::pairdrop_compat::{send_text_to_pairdrop_peer, spawn_runtime_pairdrop_loop};
use crate::settings::AppSettings;
use crate::NexSendCore;
use futures_util::{SinkExt, StreamExt};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use str0m::change::SdpOffer;
use str0m::net::{Protocol, Receive};
use str0m::{Candidate, Event as RtcEvent, Input, Output, Rtc};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{mpsc, watch};
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::handshake::server::{Request, Response};
use tokio_tungstenite::tungstenite::Message as WsMessage;

/// Makes the server drop a client.
const HANG_UP: &str = "hang up";

#[derive(Default)]
struct Rooms {
    clients: HashMap<String, mpsc::UnboundedSender<String>>,
    /// Room name to the ids in it.
    members: HashMap<String, Vec<String>>,
    joins: usize,
}

impl Rooms {
    fn tell(&self, id: &str, message: Value) {
        if let Some(client) = self.clients.get(id) {
            let _ = client.send(message.to_string());
        }
    }

    fn leave(&mut self, id: &str, room: &str) {
        let members = self.members.entry(room.to_string()).or_default();
        if !members.iter().any(|member| member == id) {
            return;
        }
        members.retain(|member| member != id);
        for other in self.members[room].clone() {
            self.tell(&other, json!({
                "type": "peer-left", "peerId": id, "roomType": "ip", "roomId": room, "disconnect": false,
            }));
        }
    }

    /// A device that died without the server noticing. Returns its id.
    fn add_dead(&mut self, room: &str) -> String {
        let id = format!("{:032x}", rand::random::<u128>());
        self.members.entry(room.to_string()).or_default().push(id.clone());
        id
    }

    /// Joining a room one is in already means leaving it first, for the others.
    fn join(&mut self, id: &str, room: &str) {
        self.joins += 1;
        self.leave(id, room);
        let peer = |id: &str| {
            json!({
                "id": id,
                "name": { "os": "Linux", "browser": "Chrome", "deviceName": "Linux Chrome", "displayName": "Blue Fox" },
                "rtcSupported": true,
            })
        };
        let others = self.members.get(room).cloned().unwrap_or_default();
        for other in &others {
            self.tell(other, json!({
                "type": "peer-joined", "peer": peer(id), "roomType": "ip", "roomId": room,
            }));
        }
        let list: Vec<Value> = others.iter().map(|other| peer(other)).collect();
        self.tell(id, json!({ "type": "peers", "peers": list, "roomType": "ip", "roomId": room }));
        self.members.get_mut(room).unwrap().push(id.to_string());
    }
}

struct Server {
    port: u16,
    rooms: Arc<Mutex<Rooms>>,
    tasks: Vec<JoinHandle<()>>,
}

impl Drop for Server {
    fn drop(&mut self) {
        self.tasks.iter().for_each(JoinHandle::abort);
    }
}

/// Starts a server on the loopback addresses of both families. `None` without IPv6.
async fn start_server(one_room_for_all: bool) -> Option<Server> {
    let v4 = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
    let port = v4.local_addr().unwrap().port();
    let v6 = TcpListener::bind(("::1", port)).await.ok()?;
    let families: HashSet<bool> =
        tokio::net::lookup_host(("localhost", port)).await.ok()?.map(|a| a.is_ipv4()).collect();
    if families.len() < 2 {
        return None;
    }
    let rooms = Arc::new(Mutex::new(Rooms::default()));
    let tasks = [v4, v6]
        .map(|listener| {
            let rooms = rooms.clone();
            tokio::spawn(async move {
                while let Ok((tcp, from)) = listener.accept().await {
                    let room = if one_room_for_all { "shared".to_string() } else { from.ip().to_string() };
                    tokio::spawn(serve(tcp, room, rooms.clone()));
                }
            })
        })
        .into();
    Some(Server { port, rooms, tasks })
}

#[allow(clippy::result_large_err)] // The library fixes the type of the answer.
async fn serve(mut tcp: TcpStream, room: String, rooms: Arc<Mutex<Rooms>>) {
    let mut head = [0u8; 64];
    let Ok(read) = tcp.peek(&mut head).await else { return };
    if head[..read].starts_with(b"GET /config") {
        let mut request = [0u8; 1024];
        let _ = tcp.read(&mut request).await;
        let answer = "HTTP/1.1 200 OK\r\nContent-Length: 25\r\nConnection: close\r\n\r\n{\"signalingServer\":false}\n";
        let _ = tcp.write_all(answer.as_bytes()).await;
        return;
    }
    // Whoever names an earlier id gets it again.
    let mut asked_id = None;
    let Ok(ws) = tokio_tungstenite::accept_hdr_async(tcp, |request: &Request, response: Response| {
        asked_id = request.uri().query().and_then(|query| {
            query.split('&').find_map(|part| part.strip_prefix("peer_id=")).map(ToString::to_string)
        });
        Ok(response)
    })
    .await
    else {
        return;
    };
    let (mut sink, mut read) = ws.split();
    let (out, mut out_rx) = mpsc::unbounded_channel::<String>();
    let id = asked_id.unwrap_or_else(|| format!("{:032x}", rand::random::<u128>()));
    let _ = out.send(json!({ "type": "ws-config", "wsConfig": { "rtcConfig": { "iceServers": [] }, "wsFallback": false } }).to_string());
    let _ = out.send(json!({ "type": "display-name", "displayName": "Red Owl", "deviceName": "x", "peerId": id, "peerIdHash": "h" }).to_string());
    rooms.lock().unwrap().clients.insert(id.clone(), out);
    loop {
        tokio::select! {
            Some(text) = out_rx.recv() => {
                if text == HANG_UP { break }
                if sink.send(WsMessage::Text(text.into())).await.is_err() { break }
            }
            message = read.next() => {
                let Some(Ok(WsMessage::Text(text))) = message else { break };
                let mut message: Value = serde_json::from_str(&text).unwrap();
                match message["type"].as_str().unwrap_or("") {
                    "disconnect" => break,
                    "join-ip-room" => rooms.lock().unwrap().join(&id, &room),
                    "signal" => {
                        let to = message["to"].as_str().unwrap_or("").to_string();
                        message["sender"] = json!({ "id": id, "rtcSupported": true });
                        rooms.lock().unwrap().tell(&to, message);
                    }
                    _ => {}
                }
            }
        }
    }
    let mut rooms = rooms.lock().unwrap();
    rooms.leave(&id, &room);
    rooms.clients.remove(&id);
}

struct Page {
    id: String,
    /// Devices the page shows.
    shown: Arc<Mutex<HashSet<String>>>,
    texts: mpsc::UnboundedReceiver<String>,
    connections: Arc<Mutex<usize>>,
    drop_connection: mpsc::UnboundedSender<()>,
    task: JoinHandle<()>,
}

impl Drop for Page {
    fn drop(&mut self) {
        self.task.abort();
    }
}

/// Opens a page that is in the room before NexSend, so that NexSend calls it.
async fn open_page(server: IpAddr, port: u16) -> Page {
    let url = format!("ws://{}/server?webrtc_supported=true", SocketAddr::new(server, port));
    let (ws, _) = tokio_tungstenite::connect_async(url).await.unwrap();
    let (mut sink, mut read) = ws.split();
    let id = loop {
        let Some(Ok(WsMessage::Text(text))) = read.next().await else { panic!("no display name") };
        let message: Value = serde_json::from_str(&text).unwrap();
        if message["type"] == "display-name" {
            break message["peerId"].as_str().unwrap().to_string();
        }
    };
    sink.send(WsMessage::Text(r#"{"type":"join-ip-room"}"#.into())).await.unwrap();
    let shown = Arc::new(Mutex::new(HashSet::new()));
    let connections = Arc::new(Mutex::new(0));
    let (text_tx, texts) = mpsc::unbounded_channel();
    let (drop_connection, mut drop_rx) = mpsc::unbounded_channel();
    let (known, opened) = (shown.clone(), connections.clone());
    let task = tokio::spawn(async move {
        let udp = UdpSocket::bind(("127.0.0.1", 0)).await.unwrap();
        let own = udp.local_addr().unwrap();
        let mut rtc: Option<Rtc> = None;
        let mut channel = None;
        let mut buffer = vec![0u8; 65535];
        loop {
            while let Some(connection) = rtc.as_mut() {
                match connection.poll_output().unwrap() {
                    Output::Timeout(_) => break,
                    Output::Transmit(packet) => {
                        let _ = udp.send_to(&packet.contents, packet.destination).await;
                    }
                    Output::Event(RtcEvent::ChannelOpen(id, _)) => {
                        channel = Some(id);
                        *opened.lock().unwrap() += 1;
                    }
                    Output::Event(RtcEvent::ChannelData(data)) => {
                        let message: Value = serde_json::from_slice(&data.data).unwrap();
                        if message["type"] == "text" {
                            let _ = text_tx.send(message["text"].as_str().unwrap().to_string());
                            let done = json!({ "type": "message-transfer-complete" }).to_string();
                            let _ = connection.channel(channel.unwrap()).unwrap().write(false, done.as_bytes());
                        }
                    }
                    Output::Event(_) => {}
                }
            }
            tokio::select! {
                _ = tokio::time::sleep(Duration::from_millis(10)) => {
                    if let Some(connection) = rtc.as_mut() {
                        let _ = connection.handle_input(Input::Timeout(Instant::now()));
                    }
                }
                Some(()) = drop_rx.recv() => {
                    // As the page does when its connection breaks: it forgets the device.
                    known.lock().unwrap().clear();
                    if let (Some(connection), Some(id)) = (rtc.as_mut(), channel.take()) {
                        connection.direct_api().close_data_channel(id);
                    }
                }
                Ok((length, source)) = udp.recv_from(&mut buffer) => {
                    if let (Some(connection), Ok(contents)) = (rtc.as_mut(), (&buffer[..length]).try_into()) {
                        let packet = Receive { proto: Protocol::Udp, source, destination: own, contents };
                        let _ = connection.handle_input(Input::Receive(Instant::now(), packet));
                    }
                }
                message = read.next() => {
                    let Some(Ok(WsMessage::Text(text))) = message else { break };
                    let message: Value = serde_json::from_str(&text).unwrap();
                    match message["type"].as_str().unwrap_or("") {
                        "peer-joined" => {
                            known.lock().unwrap().insert(message["peer"]["id"].as_str().unwrap().to_string());
                        }
                        "peer-left" => {
                            known.lock().unwrap().remove(message["peerId"].as_str().unwrap());
                            rtc = None;
                        }
                        "signal" => {
                            let from = message["sender"]["id"].as_str().unwrap();
                            // The page has nobody to give the message to.
                            if !known.lock().unwrap().contains(from) { continue }
                            if message["sdp"]["type"] == "offer" {
                                let mut connection = Rtc::builder().build(Instant::now());
                                let candidate = Candidate::host(own, "udp").unwrap();
                                connection.add_local_candidate(candidate.clone());
                                let offer = SdpOffer::from_sdp_string(message["sdp"]["sdp"].as_str().unwrap()).unwrap();
                                let answer = connection.sdp_api().accept_offer(offer).unwrap();
                                rtc = Some(connection);
                                for part in [
                                    json!({ "sdp": { "type": "answer", "sdp": answer.to_sdp_string() } }),
                                    json!({ "ice": { "candidate": candidate.to_sdp_string() } }),
                                ] {
                                    let mut signal = part;
                                    signal["type"] = "signal".into();
                                    signal["to"] = from.into();
                                    sink.send(WsMessage::Text(signal.to_string().into())).await.unwrap();
                                }
                            } else if let (Some(connection), Some(ice)) =
                                (rtc.as_mut(), message["ice"]["candidate"].as_str())
                            {
                                connection.add_remote_candidate(Candidate::from_sdp_string(ice).unwrap());
                            }
                        }
                        _ => {}
                    }
                }
            }
        }
    });
    Page { id, shown, texts, connections, drop_connection, task }
}

struct Device {
    core: NexSendCore,
    stop: watch::Sender<bool>,
    task: JoinHandle<()>,
}

impl Device {
    async fn start(port: u16) -> Self {
        let settings = AppSettings {
            device_name: "Phone".to_string(),
            enable_pairdrop_compat: true,
            ..AppSettings::default()
        };
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let server_url = Some(format!("http://localhost:{port}"));
        core.dispatch(CoreCommand::SetPairDropCompat { enabled: true, server_url }, 1_000).unwrap();
        let (stop, stopped) = watch::channel(false);
        let task = spawn_runtime_pairdrop_loop(
            core.clone(),
            IpAddr::from([127, 0, 0, 1]),
            std::env::temp_dir(),
            stopped,
            core.subscribe_reconfig(),
        );
        Self { core, stop, task }
    }

    /// The PairDrop devices NexSend shows.
    fn sees(&self) -> HashSet<String> {
        self.core
            .state_snapshot(2_000)
            .nearby_devices
            .iter()
            .flat_map(|device| &device.endpoints)
            .filter_map(|endpoint| endpoint.address.strip_prefix("pairdrop://"))
            .map(ToString::to_string)
            .collect()
    }

    async fn text(&self, page: &Page, transfer_id: &str) {
        let send = send_text_to_pairdrop_peer(&self.core, &page.id, transfer_id, "hello");
        tokio::time::timeout(Duration::from_secs(25), send)
            .await
            .expect("sending never ended")
            .expect("the text did not arrive");
    }

    async fn stop(self) {
        let _ = self.stop.send(true);
        let _ = self.task.await;
    }
}

async fn eventually(what: &str, check: impl Fn() -> bool) {
    for _ in 0..200 {
        if check() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    panic!("{what}");
}

macro_rules! server_or_skip {
    ($one_room:expr) => {
        match start_server($one_room).await {
            Some(server) => server,
            None => {
                eprintln!("skipped: this computer has no IPv6 loopback");
                return;
            }
        }
    };
}

#[tokio::test]
async fn pages_on_both_public_addresses_find_this_device_once() {
    let server = server_or_skip!(false);
    let mut over_v4 = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let mut over_v6 = open_page("::1".parse().unwrap(), server.port).await;
    let device = Device::start(server.port).await;
    let both = HashSet::from([over_v4.id.clone(), over_v6.id.clone()]);
    eventually("NexSend does not see both pages", || device.sees() == both).await;
    device.text(&over_v4, "t1").await;
    device.text(&over_v6, "t2").await;
    assert!(over_v4.texts.recv().await.is_some() && over_v6.texts.recv().await.is_some());
    assert_eq!(over_v4.shown.lock().unwrap().len(), 1);
    assert_eq!(over_v6.shown.lock().unwrap().len(), 1);
    device.stop().await;
    eventually("the device stays in a room", || {
        over_v4.shown.lock().unwrap().is_empty() && over_v6.shown.lock().unwrap().is_empty()
    })
    .await;
}

#[tokio::test]
async fn one_public_address_shows_this_device_once_and_not_to_itself() {
    let server = server_or_skip!(true);
    let page = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let device = Device::start(server.port).await;
    // The page, and this device through both doors.
    eventually("the second connection was not tried", || server.rooms.lock().unwrap().joins == 3).await;
    eventually("the second connection stays", || server.rooms.lock().unwrap().clients.len() == 2).await;
    eventually("the page lists the device twice", || page.shown.lock().unwrap().len() == 1).await;
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert_eq!(device.sees(), HashSet::from([page.id.clone()]));
    device.stop().await;
}

#[tokio::test]
async fn a_lost_connection_is_built_again() {
    let server = server_or_skip!(false);
    let mut page = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let device = Device::start(server.port).await;
    eventually("no first connection", || *page.connections.lock().unwrap() == 1).await;
    device.text(&page, "t1").await;
    assert!(page.texts.recv().await.is_some());

    // By itself, without anything to send.
    page.drop_connection.send(()).unwrap();
    eventually("the connection does not come back", || *page.connections.lock().unwrap() == 2).await;
    device.text(&page, "t2").await;
    assert!(page.texts.recv().await.is_some());

    // And for a send that starts while it is broken.
    page.drop_connection.send(()).unwrap();
    tokio::time::sleep(Duration::from_millis(400)).await;
    device.text(&page, "t3").await;
    assert!(page.texts.recv().await.is_some());
    device.stop().await;
}

#[tokio::test]
async fn searching_again_keeps_working_connections() {
    let server = server_or_skip!(false);
    let page = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let device = Device::start(server.port).await;
    eventually("no connection", || *page.connections.lock().unwrap() == 1).await;
    tokio::time::sleep(Duration::from_millis(200)).await;
    let refresh = crate::engine::PairDropControlAction::RefreshRooms;
    crate::pairdrop_compat::dispatch_pairdrop_control(&device.core, refresh);
    tokio::time::sleep(Duration::from_millis(800)).await;
    assert_eq!(*page.connections.lock().unwrap(), 1);
    device.text(&page, "t1").await;
    assert_eq!(*page.connections.lock().unwrap(), 1);
    device.stop().await;
}

/// The server goes on naming devices that are long gone. They never answer, so they are not
/// shown, unlike one that was there before too, and one that comes later.
#[tokio::test]
async fn devices_that_are_gone_are_not_shown() {
    let server = server_or_skip!(false);
    for room in ["127.0.0.1", "127.0.0.1", "::1"] {
        server.rooms.lock().unwrap().add_dead(room);
    }
    let before = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let device = Device::start(server.port).await;
    eventually("the page is not shown", || device.sees() == HashSet::from([before.id.clone()])).await;
    let after = open_page("127.0.0.1".parse().unwrap(), server.port).await;
    let both = HashSet::from([before.id.clone(), after.id.clone()]);
    eventually("the later page is not shown", || device.sees() == both).await;
    // Joining again names the dead ones once more.
    crate::pairdrop_compat::dispatch_pairdrop_control(
        &device.core,
        crate::engine::PairDropControlAction::RefreshRooms,
    );
    tokio::time::sleep(Duration::from_millis(1_500)).await;
    assert_eq!(device.sees(), both);
    device.stop().await;
}

/// See `build_ws_endpoint_url`: an id that is used twice leaves a dead device in a room.
#[tokio::test]
async fn every_connection_has_an_id_of_its_own() {
    let server = server_or_skip!(false);
    let device = Device::start(server.port).await;
    let ids = || server.rooms.lock().unwrap().clients.keys().cloned().collect::<HashSet<_>>();
    eventually("not on both addresses", || server.rooms.lock().unwrap().joins == 2).await;
    let first = ids();
    assert_eq!(first.len(), 2);
    for client in server.rooms.lock().unwrap().clients.values() {
        let _ = client.send(HANG_UP.to_string());
    }
    eventually("no new connections", || server.rooms.lock().unwrap().joins == 4).await;
    let second = ids();
    assert_eq!(second.len(), 2);
    assert!(first.is_disjoint(&second), "an id was used again");
    device.stop().await;
}
