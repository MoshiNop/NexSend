//! Live UDP Multicast, Broadcast, and Subnet-Scan Discovery Service.
//!
//! Every discovery beacon is cryptographically signed with the sender's Ed25519 key
//! and its `device_id` is verified against the public key's SHA-256 fingerprint,
//! preventing LAN spoofing.

use crate::discovery::DiscoveryMethod;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{
    derive_device_id, verify_peer_signature, DeviceProfile, LocalDeviceIdentity,
};
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::atomic::{AtomicU16, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::net::UdpSocket;

/// Multicast group address used by NexSend local discovery (`224.0.0.167`).
pub const NEXSEND_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 167);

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
        Self::new_signed_with_room(kind, identity, transfer_port, timestamp_unix_ms, None)
    }

    /// Constructs and signs a `DiscoveryBeacon` optionally advertising an active Group Room code.
    pub fn new_signed_with_room(
        kind: BeaconKind,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        timestamp_unix_ms: u64,
        active_room_code: Option<String>,
    ) -> Self {
        let signing_bytes = Self::canonical_signing_bytes(
            kind,
            &identity.profile,
            transfer_port,
            timestamp_unix_ms,
            active_room_code.as_deref(),
        );
        let sig = identity.sign(&signing_bytes);
        Self {
            kind,
            profile: identity.profile.clone(),
            transfer_port,
            timestamp_unix_ms,
            active_room_code,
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
    ) -> Vec<u8> {
        let room = active_room_code.unwrap_or("");
        format!(
            "NEXSEND-BEACON-V2:{kind:?}:{}:{}:{}:{:?}:{:?}:{transfer_port}:{timestamp_unix_ms}:{room}",
            profile.device_id,
            profile.display_name,
            profile.avatar_icon,
            profile.form_factor,
            profile.platform,
        )
        .into_bytes()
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
        let socket = UdpSocket::bind(bind_addr)
            .await
            .map_err(|e| CoreError::IoError {
                message: format!("Failed to bind UDP discovery socket on {bind_addr}: {e}"),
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
        let beacon = DiscoveryBeacon::new_signed_with_room(
            kind,
            identity,
            transfer_port,
            now_unix_ms(),
            active_room_code,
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
        let beacon = DiscoveryBeacon::new_signed(
            BeaconKind::Probe,
            identity,
            transfer_port,
            now_unix_ms(),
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
                    vec![transfer_ep],
                    now,
                );
                if let Some(ref room_code) = beacon.active_room_code {
                    core.sync_discovered_room_member(room_code, beacon.profile.clone());
                }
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
                    vec![transfer_ep],
                    now,
                );
                if let Some(ref room_code) = beacon.active_room_code {
                    core.sync_discovered_room_member(room_code, beacon.profile.clone());
                }
                if core.should_respond_to_discovery_probe(Some(&beacon.profile.device_id), now) {
                    let room = core.active_room_code();
                    let live_port = self.transfer_port.load(Ordering::Relaxed);
                    let _ = self
                        .send_beacon_with_identity(
                            BeaconKind::Presence,
                            peer_addr,
                            &local_id,
                            live_port,
                            room,
                        )
                        .await;
                }
            }
            BeaconKind::Goodbye => {
                core.notify_peer_lost(&beacon.profile.device_id);
            }
        }

        Ok(Some(beacon))
    }
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

