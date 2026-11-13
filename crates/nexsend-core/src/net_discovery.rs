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
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::net::UdpSocket;

/// Multicast group address used by NexSend local discovery (`239.255.53.18`).
pub const NEXSEND_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(239, 255, 53, 18);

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
        let signing_bytes = Self::canonical_signing_bytes(
            kind,
            &identity.profile.device_id,
            &identity.profile.display_name,
            transfer_port,
            timestamp_unix_ms,
        );
        let sig = identity.sign(&signing_bytes);
        Self {
            kind,
            profile: identity.profile.clone(),
            transfer_port,
            timestamp_unix_ms,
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
            &self.profile.device_id,
            &self.profile.display_name,
            self.transfer_port,
            self.timestamp_unix_ms,
        );
        verify_peer_signature(&self.profile.public_key_hex, &signing_bytes, &sig_bytes)
    }

    fn canonical_signing_bytes(
        kind: BeaconKind,
        device_id: &str,
        display_name: &str,
        transfer_port: u16,
        timestamp_unix_ms: u64,
    ) -> Vec<u8> {
        format!(
            "NEXSEND-BEACON-V1:{kind:?}:{device_id}:{display_name}:{transfer_port}:{timestamp_unix_ms}"
        )
        .into_bytes()
    }
}

/// Live UDP discovery socket handling multicast, broadcast, and unicast subnet probing.
pub struct UdpDiscoveryNode {
    socket: UdpSocket,
    identity: LocalDeviceIdentity,
    transfer_port: u16,
}

impl UdpDiscoveryNode {
    /// Binds a UDP discovery socket on `bind_addr` (e.g. `0.0.0.0:53318` or `127.0.0.1:0` in tests).
    pub async fn bind(
        bind_addr: SocketAddr,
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
            if !v4.ip().is_loopback() {
                let _ = socket.join_multicast_v4(NEXSEND_MULTICAST_IPV4, *v4.ip());
            }
        }
        Ok(Self {
            socket,
            identity,
            transfer_port,
        })
    }

    /// Returns the local socket address bound by this discovery node.
    pub fn local_addr(&self) -> CoreResult<SocketAddr> {
        self.socket.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
    }

    /// Sends a signed `Presence`, `Probe`, or `Goodbye` beacon to `target`.
    pub async fn send_beacon(&self, kind: BeaconKind, target: SocketAddr) -> CoreResult<()> {
        let beacon = DiscoveryBeacon::new_signed(
            kind,
            &self.identity,
            self.transfer_port,
            now_unix_ms(),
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
    /// when multicast/broadcast is filtered by the Wi-Fi router (Section 4).
    pub async fn scan_subnet_fallback(&self, base_subnet: [u8; 3], discovery_port: u16) {
        let beacon = DiscoveryBeacon::new_signed(
            BeaconKind::Probe,
            &self.identity,
            self.transfer_port,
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

        // Ignore our own loopback/reflected announcements
        if beacon.profile.device_id == self.identity.profile.device_id {
            return Ok(None);
        }

        // Verify cryptographic signature and fingerprint match
        if !beacon.verify() {
            return Ok(None);
        }

        let now = now_unix_ms();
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
                if core.should_respond_to_discovery_probe(Some(&beacon.profile.device_id), now) {
                    let _ = self.send_beacon(BeaconKind::Presence, peer_addr).await;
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

