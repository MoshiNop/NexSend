//! Live UDP Multicast, Broadcast, and Subnet-Scan Discovery Service.
//!
//! Every discovery beacon is cryptographically signed with the sender's Ed25519 key
//! and its `device_id` is verified against the public key's SHA-256 fingerprint,
//! preventing LAN spoofing.

use crate::boundary::{CoreCommand, CoreEvent};
use crate::discovery::{is_safe_local_interface, DiscoveryMethod, DiscoveryRegistry, NetworkInterfaceInfo};
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{
    derive_device_id, verify_peer_signature, DeviceProfile, LocalDeviceIdentity,
};
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::atomic::{AtomicU16, Ordering};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::net::UdpSocket;

/// Multicast group address used by NexSend local discovery (`224.0.0.167`).
pub const NEXSEND_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 167);

/// Standard RFC 6762 mDNS IPv4 multicast address (`224.0.0.251`) and port (`5353`).
pub const MDNS_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 251);
pub const MDNS_PORT: u16 = 5353;
pub const NEXSEND_MDNS_SERVICE: &str = "_nexsend._tcp.local";

/// Lightweight hint parsed from an mDNS `_nexsend._tcp.local.` SRV/TXT packet.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct MdnsPeerHint {
    pub device_id: String,
    pub discovery_port: u16,
    pub transfer_port: u16,
    pub display_name: Option<String>,
}

const MAX_BEACON_SKEW_MS: u64 = 120_000;

/// Type of UDP discovery datagram.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum BeaconKind {
    /// Periodic presence announcement or response to a `Probe`.
    Presence,
    /// Active solicitation asking nearby visible devices to reply immediately.
    Probe,
    /// Sent when a device closes NexSend or switches to `Hidden` mode so peers remove it immediately.
    Goodbye,
}

/// Cryptographically signed UDP discovery datagram.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiscoveryBeacon {
    pub kind: BeaconKind,
    pub profile: DeviceProfile,
    pub transfer_port: u16,
    pub timestamp_unix_ms: u64,
    #[serde(default)]
    pub active_room_code: Option<String>,
    #[serde(default)]
    pub short_access_code: Option<String>,
    pub signature_hex: String,
}

impl DiscoveryBeacon {
    /// Constructs and signs a `DiscoveryBeacon` with the local device's Ed25519 identity.
    pub fn new_signed(
        kind: BeaconKind,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        timestamp_unix_ms: u64,
    ) -> Self {
        Self::new_signed_with_room_and_code(kind, identity, transfer_port, timestamp_unix_ms, None, None)
    }

    /// Constructs and signs a `DiscoveryBeacon` optionally advertising an active Group Room code.
    pub fn new_signed_with_room(
        kind: BeaconKind,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        timestamp_unix_ms: u64,
        active_room_code: Option<String>,
    ) -> Self {
        Self::new_signed_with_room_and_code(
            kind,
            identity,
            transfer_port,
            timestamp_unix_ms,
            active_room_code,
            None,
        )
    }

    /// Constructs and signs a `DiscoveryBeacon` optionally advertising an active Group Room code
    /// and a 6-character short access code so LAN peers can connect by code.
    pub fn new_signed_with_room_and_code(
        kind: BeaconKind,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        timestamp_unix_ms: u64,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
    ) -> Self {
        let signing_bytes = Self::canonical_signing_bytes(
            kind,
            &identity.profile,
            transfer_port,
            timestamp_unix_ms,
            active_room_code.as_deref(),
            short_access_code.as_deref(),
        );
        let sig = identity.sign(&signing_bytes);
        Self {
            kind,
            profile: identity.profile.clone(),
            transfer_port,
            timestamp_unix_ms,
            active_room_code,
            short_access_code,
            signature_hex: hex::encode(sig),
        }
    }

    /// Verifies both the Ed25519 signature and that `profile.device_id` matches the public key fingerprint.
    pub fn verify(&self) -> bool {
        let Ok(pub_vec) = hex::decode(&self.profile.public_key_hex) else {
            return false;
        };
        let Ok(pub_arr): Result<[u8; 32], _> = pub_vec.try_into() else {
            return false;
        };
        if derive_device_id(&pub_arr) != self.profile.device_id {
            return false;
        }
        let Ok(sig_bytes) = hex::decode(&self.signature_hex) else {
            return false;
        };
        let signing_bytes = Self::canonical_signing_bytes(
            self.kind,
            &self.profile,
            self.transfer_port,
            self.timestamp_unix_ms,
            self.active_room_code.as_deref(),
            self.short_access_code.as_deref(),
        );
        verify_peer_signature(&self.profile.public_key_hex, &signing_bytes, &sig_bytes)
    }

    /// Verifies signature and guards against replay outside `max_skew_ms` around `now_unix_ms`.
    pub fn verify_fresh(&self, now_unix_ms: u64, max_skew_ms: u64) -> bool {
        now_unix_ms.abs_diff(self.timestamp_unix_ms) <= max_skew_ms && self.verify()
    }

    fn canonical_signing_bytes(
        kind: BeaconKind,
        profile: &DeviceProfile,
        transfer_port: u16,
        timestamp_unix_ms: u64,
        active_room_code: Option<&str>,
        short_access_code: Option<&str>,
    ) -> Vec<u8> {
        let room = active_room_code.unwrap_or("");
        let code = short_access_code.unwrap_or("").trim();
        if code.is_empty() {
            format!(
                "NEXSEND-BEACON-V2:{kind:?}:{}:{}:{}:{:?}:{:?}:{transfer_port}:{timestamp_unix_ms}:{room}",
                profile.device_id,
                profile.display_name,
                profile.avatar_icon,
                profile.form_factor,
                profile.platform,
            )
            .into_bytes()
        } else {
            format!(
                "NEXSEND-BEACON-V2:{kind:?}:{}:{}:{}:{:?}:{:?}:{transfer_port}:{timestamp_unix_ms}:{room}:{code}",
                profile.device_id,
                profile.display_name,
                profile.avatar_icon,
                profile.form_factor,
                profile.platform,
            )
            .into_bytes()
        }
    }
}

/// Live UDP discovery socket handling multicast, broadcast, and unicast subnet probing.
pub struct UdpDiscoveryNode {
    socket: UdpSocket,
    identity: LocalDeviceIdentity,
    transfer_port: AtomicU16,
}

impl UdpDiscoveryNode {
    /// Updates the advertised TCP LAN transfer port in-place without rebinding the UDP socket.
    pub fn set_transfer_port(&self, port: u16) {
        self.transfer_port.store(port, Ordering::Relaxed);
    }
    /// Binds a UDP discovery socket on `bind_addr` using the default `NEXSEND_MULTICAST_IPV4`.
    pub async fn bind(
        bind_addr: SocketAddr,
        identity: LocalDeviceIdentity,
        transfer_port: u16,
    ) -> CoreResult<Self> {
        Self::bind_with_multicast(bind_addr, NEXSEND_MULTICAST_IPV4, identity, transfer_port).await
    }

    /// Binds a UDP discovery socket on `bind_addr` and joins `multicast_addr` on non-loopback IPv4.
    pub async fn bind_with_multicast(
        bind_addr: SocketAddr,
        multicast_addr: Ipv4Addr,
        identity: LocalDeviceIdentity,
        transfer_port: u16,
    ) -> CoreResult<Self> {
        let socket = UdpSocket::bind(bind_addr).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to bind UDP discovery socket on {bind_addr}: {e}"),
                }
            }
        })?;
        let _ = socket.set_broadcast(true);
        if let SocketAddr::V4(v4) = bind_addr {
            if !v4.ip().is_loopback() && multicast_addr.is_multicast() {
                let _ = socket.join_multicast_v4(multicast_addr, *v4.ip());
            }
        }
        Ok(Self {
            socket,
            identity,
            transfer_port: AtomicU16::new(transfer_port),
        })
    }

    /// Joins multicast on every non-loopback IPv4 interface address supplied by the host shell.
    pub fn join_multicast_on_ips(&self, multicast_addr: Ipv4Addr, ips: &[String]) {
        if !multicast_addr.is_multicast() {
            return;
        }
        for raw_ip in ips {
            if let Ok(ip) = raw_ip.parse::<Ipv4Addr>() {
                if !ip.is_loopback() && !ip.is_unspecified() {
                    let _ = self.socket.join_multicast_v4(multicast_addr, ip);
                }
            }
        }
    }

    /// Returns the local socket address bound by this discovery node.
    pub fn local_addr(&self) -> CoreResult<SocketAddr> {
        self.socket.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
    }

    /// Sends a signed `Presence`, `Probe`, or `Goodbye` beacon to `target`.
    pub async fn send_beacon(&self, kind: BeaconKind, target: SocketAddr) -> CoreResult<()> {
        self.send_beacon_with_room(kind, target, None).await
    }

    /// Sends a signed beacon optionally including the local node's active Group Room code.
    pub async fn send_beacon_with_room(
        &self,
        kind: BeaconKind,
        target: SocketAddr,
        active_room_code: Option<String>,
    ) -> CoreResult<()> {
        self.send_beacon_with_identity(
            kind,
            target,
            &self.identity,
            self.transfer_port.load(Ordering::Relaxed),
            active_room_code,
        )
        .await
    }

    /// Sends a signed beacon using a dynamically supplied current `identity` and `transfer_port`.
    pub async fn send_beacon_with_identity(
        &self,
        kind: BeaconKind,
        target: SocketAddr,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        active_room_code: Option<String>,
    ) -> CoreResult<()> {
        self.send_beacon_with_identity_and_code(
            kind,
            target,
            identity,
            transfer_port,
            active_room_code,
            None,
        )
        .await
    }

    /// Sends a signed beacon with an optional Group Room code and 6-character short access code.
    pub async fn send_beacon_with_identity_and_code(
        &self,
        kind: BeaconKind,
        target: SocketAddr,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
    ) -> CoreResult<()> {
        let beacon = DiscoveryBeacon::new_signed_with_room_and_code(
            kind,
            identity,
            transfer_port,
            now_unix_ms(),
            active_room_code,
            short_access_code,
        );
        let payload = serde_json::to_vec(&beacon).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        self.socket
            .send_to(&payload, target)
            .await
            .map_err(|e| CoreError::IoError {
                message: format!("UDP beacon send failed to {target}: {e}"),
            })?;
        Ok(())
    }

    /// Broadcasts a subnet scan fallback (`Probe` datagrams across `base_subnet.1..=254`)
    /// when multicast/broadcast is filtered by the Wi-Fi router.
    pub async fn scan_subnet_fallback(&self, base_subnet: [u8; 3], discovery_port: u16) {
        self.scan_subnet_with_identity(
            &self.identity,
            self.transfer_port.load(Ordering::Relaxed),
            base_subnet,
            discovery_port,
        )
        .await;
    }

    /// Subnet scan fallback using a live `identity` and `transfer_port`.
    pub async fn scan_subnet_with_identity(
        &self,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        base_subnet: [u8; 3],
        discovery_port: u16,
    ) {
        self.scan_subnet_with_identity_and_code(
            identity,
            transfer_port,
            base_subnet,
            discovery_port,
            None,
            None,
        )
        .await;
    }

    /// Subnet scan fallback using a live `identity`, `transfer_port`, optional room, and pairing code.
    pub async fn scan_subnet_with_identity_and_code(
        &self,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        base_subnet: [u8; 3],
        discovery_port: u16,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
    ) {
        let beacon = DiscoveryBeacon::new_signed_with_room_and_code(
            BeaconKind::Probe,
            identity,
            transfer_port,
            now_unix_ms(),
            active_room_code,
            short_access_code,
        );
        let Ok(payload) = serde_json::to_vec(&beacon) else {
            return;
        };
        for host in 1..=254u8 {
            let target = SocketAddr::V4(SocketAddrV4::new(
                Ipv4Addr::new(base_subnet[0], base_subnet[1], base_subnet[2], host),
                discovery_port,
            ));
            let _ = self.socket.send_to(&payload, target).await;
        }
    }

    /// Actively solicits peers across broadcast, multicast, and all non-loopback `/24` LAN subnets
    /// so `Presence` replies (carrying 6-digit pairing codes) arrive promptly.
    pub async fn probe_local_subnets_for_core(&self, core: &NexSendCore) {
        let snap = core.state_snapshot(now_unix_ms());
        let disc_port = snap.settings.discovery_port;
        let mcast_ip: [u8; 4] = snap
            .settings
            .multicast_address
            .parse::<Ipv4Addr>()
            .map(|ip| ip.octets())
            .unwrap_or([224, 0, 0, 167]);
        let identity = core.local_identity();
        let tx_port = self.transfer_port.load(Ordering::Relaxed);
        let room = core.active_room_code();
        let short_code = Some(core.local_short_access_code());

        let _ = self
            .send_beacon_with_identity_and_code(
                BeaconKind::Probe,
                SocketAddr::from(([255, 255, 255, 255], disc_port)),
                &identity,
                tx_port,
                room.clone(),
                short_code.clone(),
            )
            .await;
        let _ = self
            .send_beacon_with_identity_and_code(
                BeaconKind::Probe,
                SocketAddr::from((mcast_ip, disc_port)),
                &identity,
                tx_port,
                room.clone(),
                short_code.clone(),
            )
            .await;

        let mut prefixes = BTreeSet::<[u8; 3]>::new();
        for raw_ip in &snap.local_ips {
            if let Ok(ip) = raw_ip.parse::<Ipv4Addr>() {
                if !ip.is_loopback() && !ip.is_unspecified() {
                    let info = NetworkInterfaceInfo {
                        name: "local".to_string(),
                        ip_address: raw_ip.clone(),
                        is_loopback: false,
                        is_up: true,
                        is_vpn_or_tunnel: false,
                    };
                    if !snap.settings.ignore_virtual_vpn_interfaces || is_safe_local_interface(&info)
                    {
                        let o = ip.octets();
                        prefixes.insert([o[0], o[1], o[2]]);
                    }
                }
            }
        }

        for prefix in prefixes {
            let subnet_bcast = SocketAddr::from(([prefix[0], prefix[1], prefix[2], 255], disc_port));
            let _ = self
                .send_beacon_with_identity_and_code(
                    BeaconKind::Probe,
                    subnet_bcast,
                    &identity,
                    tx_port,
                    room.clone(),
                    short_code.clone(),
                )
                .await;
            self.scan_subnet_with_identity_and_code(
                &identity,
                tx_port,
                prefix,
                disc_port,
                room.clone(),
                short_code.clone(),
            )
            .await;
        }
    }

    /// Resolves a pairing code, `nexsend://` URI, or `IP:Port`. When given an uncached 6-digit code
    /// and a live `UdpDiscoveryNode`, actively probes the local LAN and retries briefly for replies.
    pub async fn connect_by_manual_code_with_probe(
        core: &NexSendCore,
        udp_node: Option<&UdpDiscoveryNode>,
        code: &str,
        now_ms: fn() -> u64,
    ) -> CoreResult<Vec<CoreEvent>> {
        let initial = core.dispatch(
            CoreCommand::ConnectByManualCode {
                code: code.to_string(),
            },
            now_ms(),
        );
        match initial {
            Ok(events) => {
                if let Some(node) = udp_node {
                    probe_resolved_events(node, core, &events).await;
                }
                Ok(events)
            }
            Err(CoreError::InvalidPairingCode)
                if DiscoveryRegistry::is_short_pairing_code(code) =>
            {
                let Some(node) = udp_node else {
                    return Err(CoreError::InvalidPairingCode);
                };
                node.probe_local_subnets_for_core(core).await;
                for _ in 0..15 {
                    tokio::time::sleep(Duration::from_millis(50)).await;
                    if let Ok(events) = core.dispatch(
                        CoreCommand::ConnectByManualCode {
                            code: code.to_string(),
                        },
                        now_ms(),
                    ) {
                        probe_resolved_events(node, core, &events).await;
                        return Ok(events);
                    }
                }
                Err(CoreError::InvalidPairingCode)
            }
            Err(e) => Err(e),
        }
    }

    /// Receives and processes a single UDP discovery packet, updating `core` and replying to `Probe`s.
    pub async fn recv_and_process_once(
        &self,
        core: &NexSendCore,
    ) -> CoreResult<Option<DiscoveryBeacon>> {
        let mut buf = vec![0u8; 8192];
        let (len, peer_addr) =
            self.socket
                .recv_from(&mut buf)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

        let Ok(beacon) = serde_json::from_slice::<DiscoveryBeacon>(&buf[..len]) else {
            return Ok(None);
        };

        let local_id = core.local_identity();
        // Ignore our own loopback/reflected announcements
        if beacon.profile.device_id == local_id.profile.device_id {
            return Ok(None);
        }

        let now = now_unix_ms();
        // Verify cryptographic signature, fingerprint match, and replay freshness window
        if !beacon.verify_fresh(now, MAX_BEACON_SKEW_MS) {
            return Ok(None);
        }

        match beacon.kind {
            BeaconKind::Presence => {
                let transfer_ep = TransportEndpoint {
                    kind: TransportKind::Lan,
                    address: SocketAddr::new(peer_addr.ip(), beacon.transfer_port).to_string(),
                    rtt_ms: Some(2),
                };
                core.notify_peer_discovered(
                    beacon.profile.clone(),
                    DiscoveryMethod::UdpBroadcast,
                    vec![transfer_ep.clone()],
                    now,
                );
                if let Some(ref code) = beacon.short_access_code {
                    if !code.trim().is_empty() {
                        core.register_manual_ticket(crate::discovery::ManualConnectTicket {
                            profile: beacon.profile.clone(),
                            endpoints: vec![transfer_ep],
                            short_code: code.clone(),
                            expires_at_unix_ms: now.saturating_add(7 * 24 * 3_600_000),
                        });
                    }
                }
                core.sync_peer_room_state(beacon.active_room_code.as_deref(), beacon.profile.clone());
            }
            BeaconKind::Probe => {
                let transfer_ep = TransportEndpoint {
                    kind: TransportKind::Lan,
                    address: SocketAddr::new(peer_addr.ip(), beacon.transfer_port).to_string(),
                    rtt_ms: Some(2),
                };
                core.notify_peer_discovered(
                    beacon.profile.clone(),
                    DiscoveryMethod::SubnetScan,
                    vec![transfer_ep.clone()],
                    now,
                );
                if let Some(ref code) = beacon.short_access_code {
                    if !code.trim().is_empty() {
                        core.register_manual_ticket(crate::discovery::ManualConnectTicket {
                            profile: beacon.profile.clone(),
                            endpoints: vec![transfer_ep],
                            short_code: code.clone(),
                            expires_at_unix_ms: now.saturating_add(7 * 24 * 3_600_000),
                        });
                    }
                }
                core.sync_peer_room_state(beacon.active_room_code.as_deref(), beacon.profile.clone());
                if core.should_respond_to_discovery_probe(Some(&beacon.profile.device_id), now) {
                    let room = core.active_room_code();
                    let live_port = self.transfer_port.load(Ordering::Relaxed);
                    let short_code = Some(core.local_short_access_code());
                    let _ = self
                        .send_beacon_with_identity_and_code(
                            BeaconKind::Presence,
                            peer_addr,
                            &local_id,
                            live_port,
                            room,
                            short_code,
                        )
                        .await;
                }
            }
            BeaconKind::Goodbye => {
                core.sync_peer_room_state(None, beacon.profile.clone());
                core.notify_peer_lost(&beacon.profile.device_id);
            }
        }

        Ok(Some(beacon))
    }
}

/// Sends a unicast `Probe` (carrying our identity & pairing code) to any LAN endpoints in `events`.
pub async fn probe_resolved_events(
    udp_node: &UdpDiscoveryNode,
    core: &NexSendCore,
    events: &[CoreEvent],
) {
    let snap = core.state_snapshot(now_unix_ms());
    let disc_port = snap.settings.discovery_port;
    let identity = core.local_identity();
    let tx_port = udp_node.transfer_port.load(Ordering::Relaxed);
    let room = core.active_room_code();
    let short_code = Some(core.local_short_access_code());

    for ev in events {
        if let CoreEvent::DeviceDiscoveredOrUpdated { device } = ev {
            for ep in &device.endpoints {
                if ep.kind == TransportKind::Lan {
                    if let Ok(sock) = ep.address.parse::<SocketAddr>() {
                        let target = SocketAddr::new(sock.ip(), disc_port);
                        let _ = udp_node
                            .send_beacon_with_identity_and_code(
                                BeaconKind::Probe,
                                target,
                                &identity,
                                tx_port,
                                room.clone(),
                                short_code.clone(),
                            )
                            .await;
                    }
                }
            }
        }
    }
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Best-effort bind for RFC 6762 mDNS (`5353`, falling back to ephemeral QU socket if already held).
pub async fn bind_mdns_socket(local_ips: &[String]) -> Option<UdpSocket> {
    let sock = match UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], MDNS_PORT))).await {
        Ok(s) => s,
        Err(_) => UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], 0)))
            .await
            .ok()?,
    };
    let _ = sock.set_multicast_loop_v4(false);
    let _ = sock.join_multicast_v4(MDNS_MULTICAST_IPV4, Ipv4Addr::UNSPECIFIED);
    for raw in local_ips {
        if let Ok(ip) = raw.parse::<Ipv4Addr>() {
            if !ip.is_loopback() && !ip.is_multicast() {
                let _ = sock.join_multicast_v4(MDNS_MULTICAST_IPV4, ip);
            }
        }
    }
    Some(sock)
}

fn push_dns_name(buf: &mut Vec<u8>, name: &str) {
    for label in name.trim_end_matches('.').split('.').filter(|l| !l.is_empty()) {
        let bytes = label.as_bytes();
        let len = bytes.len().min(63);
        buf.push(len as u8);
        buf.extend_from_slice(&bytes[..len]);
    }
    buf.push(0);
}

fn decode_dns_name(packet: &[u8], mut pos: usize) -> Option<(String, usize)> {
    let mut labels = Vec::new();
    let mut end_pos = None;
    let mut jumps = 0u8;
    loop {
        let len = *packet.get(pos)?;
        if (len & 0xC0) == 0xC0 {
            let b2 = *packet.get(pos + 1)?;
            if end_pos.is_none() {
                end_pos = Some(pos + 2);
            }
            pos = (((len & 0x3F) as usize) << 8) | (b2 as usize);
            jumps += 1;
            if jumps > 16 || pos >= packet.len() {
                return None;
            }
            continue;
        }
        if len == 0 {
            pos += 1;
            break;
        }
        if len > 63 {
            return None;
        }
        let start = pos + 1;
        let stop = start.checked_add(len as usize)?;
        let slice = packet.get(start..stop)?;
        labels.push(String::from_utf8_lossy(slice).to_string());
        pos = stop;
    }
    Some((labels.join("."), end_pos.unwrap_or(pos)))
}

fn push_dns_rr_header(buf: &mut Vec<u8>, name: &str, rtype: u16, class: u16, ttl: u32, rdata: &[u8]) {
    push_dns_name(buf, name);
    buf.extend_from_slice(&rtype.to_be_bytes());
    buf.extend_from_slice(&class.to_be_bytes());
    buf.extend_from_slice(&ttl.to_be_bytes());
    buf.extend_from_slice(&(rdata.len() as u16).to_be_bytes());
    buf.extend_from_slice(rdata);
}

/// Builds a standard RFC 6762 PTR query for `_nexsend._tcp.local.`.
pub fn build_mdns_ptr_query(unicast_response: bool) -> Vec<u8> {
    let mut pkt = Vec::with_capacity(64);
    pkt.extend_from_slice(&[0x00, 0x00, 0x00, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0]);
    push_dns_name(&mut pkt, NEXSEND_MDNS_SERVICE);
    pkt.extend_from_slice(&12u16.to_be_bytes()); // PTR
    let qclass: u16 = if unicast_response { 0x8001 } else { 0x0001 };
    pkt.extend_from_slice(&qclass.to_be_bytes());
    pkt
}

/// Builds an RFC 6762 DNS-SD announcement (`PTR` + `SRV` + `TXT` + optional `A`) for `_nexsend._tcp.local.`.
pub fn build_mdns_announcement(
    device_id: &str,
    display_name: &str,
    transfer_port: u16,
    discovery_port: u16,
    host_ip: Option<Ipv4Addr>,
) -> Vec<u8> {
    let safe_label: String = device_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(32)
        .collect();
    let label = if safe_label.is_empty() {
        "nexsend-node".to_string()
    } else {
        safe_label
    };
    let instance_fqdn = format!("{label}.{NEXSEND_MDNS_SERVICE}");
    let host_fqdn = format!("{label}.local");

    let mut pkt = Vec::with_capacity(256);
    let an_count: u16 = if host_ip.is_some() { 4 } else { 3 };
    pkt.extend_from_slice(&0u16.to_be_bytes()); // ID
    pkt.extend_from_slice(&0x8400u16.to_be_bytes()); // Response + Authoritative
    pkt.extend_from_slice(&0u16.to_be_bytes()); // QDCOUNT
    pkt.extend_from_slice(&an_count.to_be_bytes()); // ANCOUNT
    pkt.extend_from_slice(&0u16.to_be_bytes()); // NSCOUNT
    pkt.extend_from_slice(&0u16.to_be_bytes()); // ARCOUNT

    // 1. PTR _nexsend._tcp.local -> <id>._nexsend._tcp.local
    let mut ptr_rdata = Vec::new();
    push_dns_name(&mut ptr_rdata, &instance_fqdn);
    push_dns_rr_header(&mut pkt, NEXSEND_MDNS_SERVICE, 12, 0x0001, 120, &ptr_rdata);

    // 2. SRV <id>._nexsend._tcp.local -> transfer_port, target <id>.local
    let mut srv_rdata = Vec::new();
    srv_rdata.extend_from_slice(&0u16.to_be_bytes());
    srv_rdata.extend_from_slice(&0u16.to_be_bytes());
    srv_rdata.extend_from_slice(&transfer_port.to_be_bytes());
    push_dns_name(&mut srv_rdata, &host_fqdn);
    push_dns_rr_header(&mut pkt, &instance_fqdn, 33, 0x8001, 120, &srv_rdata);

    // 3. TXT <id>._nexsend._tcp.local -> metadata kv pairs
    let safe_name: String = display_name.chars().take(48).collect();
    let txt_items = [
        format!("id={device_id}"),
        format!("dp={discovery_port}"),
        format!("tp={transfer_port}"),
        format!("n={safe_name}"),
    ];
    let mut txt_rdata = Vec::new();
    for entry in &txt_items {
        let b = entry.as_bytes();
        let len = b.len().min(255);
        txt_rdata.push(len as u8);
        txt_rdata.extend_from_slice(&b[..len]);
    }
    push_dns_rr_header(&mut pkt, &instance_fqdn, 16, 0x8001, 120, &txt_rdata);

    // 4. Optional A record
    if let Some(ip) = host_ip {
        push_dns_rr_header(&mut pkt, &host_fqdn, 1, 0x8001, 120, &ip.octets());
    }

    pkt
}

/// Returns true if an mDNS packet is querying for `_nexsend._tcp.local.` PTR.
pub fn is_mdns_nexsend_ptr_query(packet: &[u8]) -> bool {
    let Some(qd_bytes) = packet.get(4..6) else {
        return false;
    };
    let flags = u16::from_be_bytes([packet[2], packet[3]]);
    if (flags & 0x8000) != 0 {
        return false;
    }
    let qdcount = u16::from_be_bytes([qd_bytes[0], qd_bytes[1]]);
    let mut pos = 12usize;
    for _ in 0..qdcount {
        let Some((name, next)) = decode_dns_name(packet, pos) else {
            return false;
        };
        if packet.get(next..next + 4).is_none() {
            return false;
        }
        let qtype = u16::from_be_bytes([packet[next], packet[next + 1]]);
        pos = next + 4;
        if name.eq_ignore_ascii_case(NEXSEND_MDNS_SERVICE) && (qtype == 12 || qtype == 255) {
            return true;
        }
    }
    false
}

/// Parses mDNS TXT/SRV records for `_nexsend._tcp.local.` instances into peer discovery hints.
pub fn parse_mdns_nexsend_hints(packet: &[u8]) -> Vec<MdnsPeerHint> {
    if packet.len() < 12 {
        return Vec::new();
    }
    let qdcount = u16::from_be_bytes([packet[4], packet[5]]);
    let ancount = u16::from_be_bytes([packet[6], packet[7]]);
    let nscount = u16::from_be_bytes([packet[8], packet[9]]);
    let arcount = u16::from_be_bytes([packet[10], packet[11]]);

    let mut pos = 12usize;
    for _ in 0..qdcount {
        let Some((_, next)) = decode_dns_name(packet, pos) else {
            return Vec::new();
        };
        pos = match next.checked_add(4) {
            Some(v) if v <= packet.len() => v,
            _ => return Vec::new(),
        };
    }

    let total_rrs = (ancount as usize) + (nscount as usize) + (arcount as usize);
    let mut srv_ports: std::collections::HashMap<String, u16> = std::collections::HashMap::new();
    let mut txt_records: Vec<(String, Vec<(String, String)>)> = Vec::new();

    for _ in 0..total_rrs {
        let Some((rr_name, next)) = decode_dns_name(packet, pos) else {
            break;
        };
        let Some(hdr) = packet.get(next..next + 10) else {
            break;
        };
        let rtype = u16::from_be_bytes([hdr[0], hdr[1]]);
        let rdlen = u16::from_be_bytes([hdr[8], hdr[9]]) as usize;
        let rdata_start = next + 10;
        let Some(rdata_end) = rdata_start.checked_add(rdlen) else {
            break;
        };
        if rdata_end > packet.len() {
            break;
        }
        let rdata = &packet[rdata_start..rdata_end];
        let lower_name = rr_name.to_ascii_lowercase();
        if lower_name.ends_with(NEXSEND_MDNS_SERVICE) {
            if rtype == 33 && rdata.len() >= 6 {
                let port = u16::from_be_bytes([rdata[4], rdata[5]]);
                srv_ports.insert(lower_name, port);
            } else if rtype == 16 {
                let mut pairs = Vec::new();
                let mut p = 0usize;
                while p < rdata.len() {
                    let slen = rdata[p] as usize;
                    p += 1;
                    if let Some(chunk) = rdata.get(p..p + slen) {
                        if let Some((k, v)) = String::from_utf8_lossy(chunk).split_once('=') {
                            pairs.push((k.to_string(), v.to_string()));
                        }
                        p += slen;
                    } else {
                        break;
                    }
                }
                txt_records.push((lower_name, pairs));
            }
        }
        pos = rdata_end;
    }

    let mut out = Vec::new();
    for (fqdn, pairs) in txt_records {
        let mut device_id = None;
        let mut discovery_port = crate::discovery::DEFAULT_DISCOVERY_PORT;
        let mut transfer_port = srv_ports
            .get(&fqdn)
            .copied()
            .unwrap_or(crate::discovery::DEFAULT_TRANSFER_PORT);
        let mut display_name = None;
        for (k, v) in pairs {
            match k.as_str() {
                "id" => device_id = Some(v),
                "dp" => {
                    if let Ok(p) = v.parse::<u16>() {
                        if p > 0 {
                            discovery_port = p;
                        }
                    }
                }
                "tp" => {
                    if let Ok(p) = v.parse::<u16>() {
                        if p > 0 {
                            transfer_port = p;
                        }
                    }
                }
                "n" => display_name = Some(v),
                _ => {}
            }
        }
        if let Some(id) = device_id {
            if !id.is_empty() {
                out.push(MdnsPeerHint {
                    device_id: id,
                    discovery_port,
                    transfer_port,
                    display_name,
                });
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn mdns_announcement_and_query_roundtrip() {
        let query = build_mdns_ptr_query(true);
        assert!(is_mdns_nexsend_ptr_query(&query));
        assert!(parse_mdns_nexsend_hints(&query).is_empty());

        let ann = build_mdns_announcement(
            "DEV-ABC123",
            "Workstation",
            53319,
            53318,
            Some(Ipv4Addr::new(192, 168, 1, 50)),
        );
        assert!(!is_mdns_nexsend_ptr_query(&ann));
        let hints = parse_mdns_nexsend_hints(&ann);
        assert_eq!(hints.len(), 1);
        assert_eq!(hints[0].device_id, "DEV-ABC123");
        assert_eq!(hints[0].transfer_port, 53319);
        assert_eq!(hints[0].discovery_port, 53318);
        assert_eq!(hints[0].display_name.as_deref(), Some("Workstation"));

        // Malformed cyclic DNS pointer never panics or loops infinitely
        let mut cyclic = vec![0u8; 20];
        cyclic[5] = 1; // 1 question
        cyclic[12] = 0xC0;
        cyclic[13] = 12; // self-loop pointer
        assert!(!is_mdns_nexsend_ptr_query(&cyclic));
        assert!(parse_mdns_nexsend_hints(&cyclic).is_empty());
    }
}

