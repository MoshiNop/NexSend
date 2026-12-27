//! Live UDP Multicast, Broadcast, and Subnet-Scan Discovery Service.
//!
//! Every discovery beacon is cryptographically signed with the sender's Ed25519 key
//! and its `device_id` is verified against the public key's SHA-256 fingerprint,
//! preventing LAN spoofing.

use crate::boundary::{CoreCommand, CoreEvent};
use crate::diagnostics::Evidence;
#[cfg(any(windows, test))]
use crate::discovery::is_machine_network_name;
use crate::discovery::{
    is_cellular_interface_name, is_hyper_v_adapter_name, is_safe_local_interface,
    is_usable_local_interface, is_virtual_adapter_name, normalize_pairing_code,
    settle_self_assigned_addresses, DiscoveryMethod, DiscoveryRegistry, NetworkInterfaceInfo,
    VisibilityMode, MIN_BEACON_INTERVAL_SECS,
};
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::identity::{
    derive_device_id, verify_peer_signature, DeviceProfile, LocalDeviceIdentity,
};
use crate::local_routes;
use crate::subnet_sweep::{
    sweep_targets, SweepGate, SweepKind, SweepNetwork, FULL_SWEEP_HOSTS, SWEEP_BATCH, SWEEP_PAUSE,
};
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::atomic::{AtomicU16, AtomicU64, Ordering};
use std::sync::Arc;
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

pub(crate) const MAX_BEACON_SKEW_MS: u64 = 120_000;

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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub target_code_hash_hex: Option<String>,
    pub signature_hex: String,
    /// Seconds until the next beacon of this device. Older versions do not send it. Like
    /// `announcement` it is not signed, because older versions would refuse the signature, so
    /// nothing that matters for security may depend on it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub next_beacon_secs: Option<u64>,
    /// Whether this copy was sent to everyone on the network instead of one address.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub announcement: Option<bool>,
}

/// Most trusted contacts named in one rendezvous datagram.
pub const MAX_CONTACT_RENDEZVOUS_TAGS: usize = 64;

/// What a `ContactsOnly` device broadcasts instead of a signed `Presence` beacon.
///
/// It carries no name, device id or key. Each tag is a hash over a fresh nonce, the time, the
/// sender's device id and one trusted contact's device id, so only a device that already knows
/// both ids (the contact itself) can recognise it. A contact that recognises a tag answers
/// with its own signed `Presence`, sent to the sender alone.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ContactRendezvousBeacon {
    pub contact_rendezvous_version: u8,
    pub timestamp_unix_ms: u64,
    pub nonce_hex: String,
    pub tags_hex: Vec<String>,
}

impl ContactRendezvousBeacon {
    pub const VERSION: u8 = 1;

    /// Builds a beacon looking for `trusted_device_ids`; `None` when there is nobody to look for.
    pub fn new(
        local_device_id: &str,
        trusted_device_ids: &[String],
        timestamp_unix_ms: u64,
    ) -> Option<Self> {
        if trusted_device_ids.is_empty() {
            return None;
        }
        let mut nonce = [0u8; 16];
        rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut nonce);
        let nonce_hex = hex::encode(nonce);
        let tags_hex = trusted_device_ids
            .iter()
            .take(MAX_CONTACT_RENDEZVOUS_TAGS)
            .map(|contact_id| {
                contact_rendezvous_tag(&nonce_hex, timestamp_unix_ms, local_device_id, contact_id)
            })
            .collect();
        Some(Self {
            contact_rendezvous_version: Self::VERSION,
            timestamp_unix_ms,
            nonce_hex,
            tags_hex,
        })
    }

    fn is_well_formed(&self) -> bool {
        self.contact_rendezvous_version == Self::VERSION
            && self.nonce_hex.len() == 32
            && self.nonce_hex.bytes().all(|b| b.is_ascii_hexdigit())
            && !self.tags_hex.is_empty()
            && self.tags_hex.len() <= MAX_CONTACT_RENDEZVOUS_TAGS
    }

    /// True when this beacon was sent, within the accepted clock skew, by one of
    /// `trusted_device_ids` and names `local_device_id` as a contact it is looking for.
    pub fn is_from_trusted_contact_looking_for(
        &self,
        local_device_id: &str,
        trusted_device_ids: &[String],
        now_unix_ms: u64,
    ) -> bool {
        if !self.is_well_formed()
            || self.timestamp_unix_ms.abs_diff(now_unix_ms) > MAX_BEACON_SKEW_MS
        {
            return false;
        }
        trusted_device_ids.iter().any(|sender_id| {
            let expected = contact_rendezvous_tag(
                &self.nonce_hex,
                self.timestamp_unix_ms,
                sender_id,
                local_device_id,
            );
            self.tags_hex.iter().any(|tag| tag == &expected)
        })
    }
}

/// Device ids of the contacts a `ContactsOnly` device makes itself visible to.
pub fn trusted_contact_device_ids(records: &[crate::crypto::TrustRecord]) -> Vec<String> {
    records
        .iter()
        .filter(|record| {
            matches!(
                record.trust_level,
                crate::crypto::TrustLevel::Trusted | crate::crypto::TrustLevel::MyDevice
            )
        })
        .map(|record| record.profile.device_id.clone())
        .collect()
}

/// Tag a `ContactsOnly` sender publishes for one trusted contact.
pub fn contact_rendezvous_tag(
    nonce_hex: &str,
    timestamp_unix_ms: u64,
    sender_device_id: &str,
    contact_device_id: &str,
) -> String {
    let mut hasher = Sha256::new();
    hasher.update(b"NEXSEND-CONTACT-RENDEZVOUS-V1:");
    hasher.update(nonce_hex.to_ascii_lowercase().as_bytes());
    hasher.update(b":");
    hasher.update(timestamp_unix_ms.to_be_bytes());
    hasher.update(b":");
    hasher.update(sender_device_id.as_bytes());
    hasher.update(b":");
    hasher.update(contact_device_id.as_bytes());
    hex::encode(&hasher.finalize()[..16])
}

/// Where a `ContactsOnly` device sends its signed `Presence` directly: the discovery port of
/// every trusted native device it can currently see on the LAN.
pub fn contacts_only_presence_targets(
    nearby_devices: &[crate::discovery::DiscoveredDevice],
    discovery_port: u16,
) -> Vec<SocketAddr> {
    let mut seen = BTreeSet::<IpAddr>::new();
    let mut targets = Vec::new();
    for device in nearby_devices {
        if !matches!(
            device.trust_level,
            crate::crypto::TrustLevel::Trusted | crate::crypto::TrustLevel::MyDevice
        ) || device.protocol_kind != crate::discovery::PeerProtocolKind::NexSend
        {
            continue;
        }
        for endpoint in &device.endpoints {
            if endpoint.kind != TransportKind::Lan {
                continue;
            }
            if let Ok(addr) = endpoint.address.parse::<SocketAddr>() {
                if seen.insert(addr.ip()) {
                    targets.push(SocketAddr::new(addr.ip(), discovery_port));
                }
            }
        }
    }
    targets
}

/// Computes the domain-separated SHA-256 probe commitment for a 6-character pairing code
/// (`sha256_hex("NEXSEND-PAIRCODE-PROBE-V1:" + normalized_alnum_upper)`).
pub fn compute_pairing_code_probe_hash(raw_code: &str) -> String {
    let normalized = normalize_pairing_code(raw_code);
    let mut hasher = Sha256::new();
    hasher.update(b"NEXSEND-PAIRCODE-PROBE-V1:");
    hasher.update(normalized.as_bytes());
    hex::encode(hasher.finalize())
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
        Self::new_signed_with_options(
            kind,
            identity,
            transfer_port,
            timestamp_unix_ms,
            active_room_code,
            short_access_code,
            None,
        )
    }

    /// Constructs and signs a `DiscoveryBeacon` with optional Group Room code, short access code,
    /// and targeted pairing-code SHA-256 probe hash (`target_code_hash_hex`).
    pub fn new_signed_with_options(
        kind: BeaconKind,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        timestamp_unix_ms: u64,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
        target_code_hash_hex: Option<String>,
    ) -> Self {
        let clean_target_hash = target_code_hash_hex
            .map(|h| h.trim().to_ascii_lowercase())
            .filter(|h| !h.is_empty());
        let signing_bytes = Self::canonical_signing_bytes(
            kind,
            &identity.profile,
            transfer_port,
            timestamp_unix_ms,
            active_room_code.as_deref(),
            short_access_code.as_deref(),
            clean_target_hash.as_deref(),
        );
        let sig = identity.sign(&signing_bytes);
        Self {
            kind,
            profile: identity.profile.clone(),
            transfer_port,
            timestamp_unix_ms,
            active_room_code,
            short_access_code,
            target_code_hash_hex: clean_target_hash,
            signature_hex: hex::encode(sig),
            next_beacon_secs: None,
            announcement: None,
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
            self.target_code_hash_hex
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty()),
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
        target_code_hash_hex: Option<&str>,
    ) -> Vec<u8> {
        let room = active_room_code.unwrap_or("");
        let code = short_access_code.unwrap_or("").trim();
        let mut base = if code.is_empty() {
            format!(
                "NEXSEND-BEACON-V2:{kind:?}:{}:{}:{}:{:?}:{:?}:{transfer_port}:{timestamp_unix_ms}:{room}",
                profile.device_id,
                profile.display_name,
                profile.avatar_icon,
                profile.form_factor,
                profile.platform,
            )
        } else {
            format!(
                "NEXSEND-BEACON-V2:{kind:?}:{}:{}:{}:{:?}:{:?}:{transfer_port}:{timestamp_unix_ms}:{room}:{code}",
                profile.device_id,
                profile.display_name,
                profile.avatar_icon,
                profile.form_factor,
                profile.platform,
            )
        };
        if let Some(target_hash) = target_code_hash_hex.map(str::trim).filter(|s| !s.is_empty()) {
            base.push_str(":target=");
            base.push_str(&target_hash.to_ascii_lowercase());
        }
        base.into_bytes()
    }
}

/// Live UDP discovery socket handling multicast, broadcast, and unicast subnet probing.
pub struct UdpDiscoveryNode {
    socket: UdpSocket,
    identity: LocalDeviceIdentity,
    transfer_port: AtomicU16,
    last_beacon_ts: AtomicU64,
    /// Network the socket is tied to right now, see `local_routes`.
    tied_network: tokio::sync::Mutex<u64>,
    /// Time between two beacons, stated in each of them.
    beacon_interval_secs: AtomicU64,
    sweeps: SweepGate,
}

impl UdpDiscoveryNode {
    /// Sends one datagram over the local network `target` is on.
    async fn send_datagram(&self, payload: &[u8], target: SocketAddr) -> std::io::Result<usize> {
        let mut tied = self.tied_network.lock().await;
        let wanted = local_routes::network_for(target.ip());
        if *tied != wanted {
            *tied = match local_routes::tie_to_network(&self.socket, wanted) {
                Ok(()) => wanted,
                Err(_) => {
                    let _ = local_routes::tie_to_network(&self.socket, local_routes::SYSTEM_CHOICE);
                    local_routes::SYSTEM_CHOICE
                }
            };
        }
        self.socket.send_to(payload, target).await
    }

    fn next_beacon_timestamp_ms(&self) -> u64 {
        let now = now_unix_ms();
        let mut prev = self.last_beacon_ts.load(Ordering::Relaxed);
        loop {
            let next = now.max(prev.saturating_add(1));
            match self.last_beacon_ts.compare_exchange_weak(
                prev,
                next,
                Ordering::Relaxed,
                Ordering::Relaxed,
            ) {
                Ok(_) => return next,
                Err(actual) => prev = actual,
            }
        }
    }

    /// States in every beacon from now on how long the next one takes.
    pub(crate) fn set_beacon_interval_secs(&self, secs: u64) {
        self.beacon_interval_secs.store(secs, Ordering::Relaxed);
    }

    /// Ends a subnet scan that is under way and starts no other one. For a node that is no longer
    /// needed.
    pub fn stop_sweeps(&self) {
        self.sweeps.close();
    }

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

    /// Binds a UDP discovery socket on `bind_addr` using `socket2` (`SO_REUSEADDR` + broadcast)
    /// and joins `multicast_addr` on non-loopback IPv4 interfaces.
    pub async fn bind_with_multicast(
        bind_addr: SocketAddr,
        multicast_addr: Ipv4Addr,
        identity: LocalDeviceIdentity,
        transfer_port: u16,
    ) -> CoreResult<Self> {
        let domain = socket2::Domain::for_address(bind_addr);
        let raw_sock =
            socket2::Socket::new(domain, socket2::Type::DGRAM, Some(socket2::Protocol::UDP))
                .map_err(|e| CoreError::ConnectionFailed {
                    detail: format!("Failed to create UDP discovery socket: {e}"),
                })?;
        let _ = raw_sock.set_reuse_address(true);
        let _ = raw_sock.set_broadcast(true);
        #[cfg(windows)]
        disable_udp_connreset(&raw_sock);
        raw_sock
            .set_nonblocking(true)
            .map_err(|e| CoreError::ConnectionFailed {
                detail: format!("Failed to configure nonblocking UDP socket: {e}"),
            })?;
        raw_sock
            .bind(&socket2::SockAddr::from(bind_addr))
            .map_err(|e| {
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
        let std_sock: std::net::UdpSocket = raw_sock.into();
        let socket = UdpSocket::from_std(std_sock).map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Failed to register Tokio UDP discovery socket: {e}"),
        })?;
        if let SocketAddr::V4(v4) = bind_addr {
            if !v4.ip().is_loopback() && multicast_addr.is_multicast() {
                // Joining on `0.0.0.0` lets the OS pick the interface, which may be mobile data.
                if !v4.ip().is_unspecified() || default_route_is_local_only() {
                    let _ = socket.join_multicast_v4(multicast_addr, *v4.ip());
                }
                if v4.ip().is_unspecified() {
                    for (iface_ip, _) in enumerate_os_ipv4_broadcast_targets(true) {
                        let _ = socket.join_multicast_v4(multicast_addr, iface_ip);
                    }
                }
            }
        }
        Ok(Self {
            socket,
            identity,
            transfer_port: AtomicU16::new(transfer_port),
            last_beacon_ts: AtomicU64::new(0),
            tied_network: tokio::sync::Mutex::new(local_routes::SYSTEM_CHOICE),
            beacon_interval_secs: AtomicU64::new(MIN_BEACON_INTERVAL_SECS),
            sweeps: SweepGate::default(),
        })
    }

    /// Joins multicast on every non-loopback IPv4 interface address supplied by the host shell
    /// as well as safe OS-enumerated physical IPv4 interfaces.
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
        for (iface_ip, _) in enumerate_os_ipv4_broadcast_targets(true) {
            let _ = self.socket.join_multicast_v4(multicast_addr, iface_ip);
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
        self.send_beacon_with_options(
            kind,
            target,
            identity,
            transfer_port,
            active_room_code,
            short_access_code,
            None,
        )
        .await
    }

    /// Sends a signed beacon with optional Group Room code, 6-character short access code,
    /// and targeted pairing-code SHA-256 hash (`target_code_hash_hex`).
    /// When bound on `0.0.0.0` and targeting IPv4 multicast or `255.255.255.255`, also transmits
    /// out every eligible non-loopback OS IPv4 interface so WSL2/Hyper-V/Docker never hijack egress.
    #[allow(clippy::too_many_arguments)]
    pub async fn send_beacon_with_options(
        &self,
        kind: BeaconKind,
        target: SocketAddr,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
        target_code_hash_hex: Option<String>,
    ) -> CoreResult<()> {
        let mut beacon = DiscoveryBeacon::new_signed_with_options(
            kind,
            identity,
            transfer_port,
            self.next_beacon_timestamp_ms(),
            active_room_code,
            short_access_code,
            target_code_hash_hex,
        );
        beacon.next_beacon_secs = Some(self.beacon_interval_secs.load(Ordering::Relaxed));
        beacon.announcement = Some(is_sent_to_everyone(target.ip()));
        let payload = serde_json::to_vec(&beacon).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        self.send_datagram_on_all_interfaces(&payload, target).await
    }

    /// Sends one datagram to `target`. When bound on `0.0.0.0` and targeting IPv4 multicast or
    /// `255.255.255.255`, it also goes out of every eligible non-loopback OS IPv4 interface.
    ///
    /// The OS picks the interface for the plain send at the end, so that one is left out while
    /// mobile data is up: it would carry the signed device name onto the mobile network.
    async fn send_datagram_on_all_interfaces(
        &self,
        payload: &[u8],
        target: SocketAddr,
    ) -> CoreResult<()> {
        let is_unspecified_v4_bind = self
            .socket
            .local_addr()
            .ok()
            .is_some_and(|a| a.ip() == IpAddr::V4(Ipv4Addr::UNSPECIFIED));

        let mut sent_any = false;
        let mut os_picks_interface = false;
        if is_unspecified_v4_bind {
            if let IpAddr::V4(dst_v4) = target.ip() {
                os_picks_interface = dst_v4.is_multicast() || dst_v4 == Ipv4Addr::BROADCAST;
                if dst_v4.is_multicast() {
                    let targets = enumerate_os_ipv4_broadcast_targets(true);
                    for (iface_ip, _) in &targets {
                        let _ = socket2::SockRef::from(&self.socket).set_multicast_if_v4(iface_ip);
                        if self.send_datagram(payload, target).await.is_ok() {
                            sent_any = true;
                        }
                    }
                    if !targets.is_empty() {
                        let _ = socket2::SockRef::from(&self.socket)
                            .set_multicast_if_v4(&Ipv4Addr::UNSPECIFIED);
                    }
                } else if dst_v4 == Ipv4Addr::BROADCAST {
                    for (_, directed_bcast) in enumerate_os_ipv4_broadcast_targets(true) {
                        let bcast_sock =
                            SocketAddr::V4(SocketAddrV4::new(directed_bcast, target.port()));
                        if self.send_datagram(payload, bcast_sock).await.is_ok() {
                            sent_any = true;
                        }
                    }
                }
            }
        }

        if os_picks_interface && !default_route_is_local_only() {
            return Ok(());
        }
        match self.send_datagram(payload, target).await {
            Ok(_) => Ok(()),
            Err(_) if sent_any => Ok(()),
            Err(e) => Err(CoreError::IoError {
                message: format!("UDP beacon send failed to {target}: {e}"),
            }),
        }
    }

    /// Broadcasts the anonymous rendezvous datagram a `ContactsOnly` device sends in place of
    /// its signed identity. Does nothing when there is no trusted contact to look for.
    pub async fn send_contact_rendezvous(
        &self,
        target: SocketAddr,
        local_device_id: &str,
        trusted_device_ids: &[String],
    ) -> CoreResult<()> {
        let Some(beacon) = ContactRendezvousBeacon::new(
            local_device_id,
            trusted_device_ids,
            now_unix_ms(),
        ) else {
            return Ok(());
        };
        let payload = serde_json::to_vec(&beacon).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        self.send_datagram_on_all_interfaces(&payload, target).await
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
        self.scan_subnet_with_options(
            identity,
            transfer_port,
            base_subnet,
            discovery_port,
            active_room_code,
            short_access_code,
            None,
        )
        .await;
    }

    /// Asks `base_subnet.1..=254`, slowly and only if that is a private network.
    #[allow(clippy::too_many_arguments)]
    pub async fn scan_subnet_with_options(
        &self,
        identity: &LocalDeviceIdentity,
        transfer_port: u16,
        base_subnet: [u8; 3],
        discovery_port: u16,
        active_room_code: Option<String>,
        short_access_code: Option<String>,
        target_code_hash_hex: Option<String>,
    ) {
        let targets = sweep_targets(&subnet_of(base_subnet), &[], &[], FULL_SWEEP_HOSTS);
        self.sweep(SweepKind::UserScan, 0, &targets, discovery_port, || {
            let mut beacon = DiscoveryBeacon::new_signed_with_options(
                BeaconKind::Probe,
                identity,
                transfer_port,
                self.next_beacon_timestamp_ms(),
                active_room_code.clone(),
                short_access_code.clone(),
                target_code_hash_hex.clone(),
            );
            beacon.next_beacon_secs = Some(self.beacon_interval_secs.load(Ordering::Relaxed));
            beacon.announcement = Some(false);
            serde_json::to_vec(&beacon).ok()
        })
        .await;
    }

    /// Sends a datagram to every address in `targets`, unless a more important round runs.
    ///
    /// `payload` is made anew for every batch: devices refuse a beacon that is older than one they
    /// already know, and a round can take several seconds. `None` ends the round.
    async fn sweep(
        &self,
        kind: SweepKind,
        network: u64,
        targets: &[Ipv4Addr],
        discovery_port: u16,
        payload: impl Fn() -> Option<Vec<u8>>,
    ) {
        let Some(turn) = self.sweeps.begin(kind, network) else {
            return;
        };
        for (index, batch) in targets.chunks(SWEEP_BATCH).enumerate() {
            if index > 0 {
                tokio::time::sleep(SWEEP_PAUSE).await;
            }
            if !turn.is_current() {
                return;
            }
            let Some(bytes) = payload() else {
                return;
            };
            for ip in batch {
                let target = SocketAddr::V4(SocketAddrV4::new(*ip, discovery_port));
                let _ = self.send_datagram(&bytes, target).await;
            }
        }
    }

    /// The networks to sweep, and the addresses in them that belong to this device.
    fn local_sweep_networks(&self, core: &NexSendCore) -> (Vec<SweepNetwork>, Vec<Ipv4Addr>) {
        let is_loopback_bound =
            self.socket.local_addr().is_ok_and(|address| address.ip().is_loopback());
        if is_loopback_bound {
            return (Vec::new(), Vec::new());
        }
        let snap = core.state_snapshot(now_unix_ms());
        let ignore_virtual = snap.settings.ignore_virtual_vpn_interfaces;
        let mut networks = Vec::new();
        let mut off_limits = Vec::new();
        for address in enumerate_local_addresses() {
            let Ok(ip) = address.info.ip_address.parse::<Ipv4Addr>() else {
                continue;
            };
            if !is_usable_local_interface(&address.info, ignore_virtual) {
                off_limits.push(ip);
            } else {
                networks.push(SweepNetwork {
                    around: ip,
                    mask: address.mask,
                    gateway: address.gateway,
                });
            }
        }
        // Addresses only the app knows about, such as those of a hotspot it started.
        for ip in snap.local_ips.iter().filter_map(|ip| ip.parse::<Ipv4Addr>().ok()) {
            if !ip.is_loopback()
                && !ip.is_unspecified()
                && !off_limits.contains(&ip)
                && !networks.iter().any(|network| network.around == ip)
            {
                networks.push(SweepNetwork {
                    around: ip,
                    mask: local_routes::mask_of(ip)
                        .unwrap_or_else(|| Ipv4Addr::new(255, 255, 255, 0)),
                    gateway: None,
                });
            }
        }
        let own = networks.iter().map(|network| network.around).collect();
        (networks, own)
    }

    /// Asks the addresses of all local networks, at most `limit` of them.
    ///
    /// The round ends when this device changes its visibility, is switched off or joins another
    /// network, because it was started under other conditions.
    pub(crate) async fn sweep_local_networks(
        &self,
        core: &NexSendCore,
        kind: SweepKind,
        limit: usize,
        target_code_hash_hex: Option<String>,
        extra_subnet: Option<[u8; 3]>,
    ) {
        let network = core.network_generation();
        let (mut networks, own) = self.local_sweep_networks(core);
        if let Some(subnet) = extra_subnet {
            let [first] = subnet_of(subnet);
            let is_covered =
                networks.iter().any(|network| network.around.octets()[..3] == subnet[..]);
            if !is_covered && !is_mobile_data_only_subnet(&enumerate_os_network_interfaces(), subnet)
            {
                networks.push(first);
            }
        }
        let targets = sweep_targets(&networks, &core.known_lan_addresses(), &own, limit);
        let snap = core.state_snapshot(now_unix_ms());
        let started_as = snap.effective_visibility;
        let was_running = snap.server_running;
        self.sweep(kind, network, &targets, snap.settings.discovery_port, || {
            if !core.is_lan_discovery_enabled() || core.network_generation() != network {
                return None;
            }
            let visibility = core.effective_visibility(now_unix_ms());
            if (visibility, core.is_server_running()) != (started_as, was_running)
                && kind != SweepKind::CodeLookup
            {
                return None;
            }
            if kind == SweepKind::Automatic && visibility != VisibilityMode::Everyone {
                // Like the broadcast it replaces, this does not say who is asking.
                let trusted_ids = core.trusted_contact_ids();
                let local_id = core.local_identity().profile.device_id;
                let beacon = ContactRendezvousBeacon::new(&local_id, &trusted_ids, now_unix_ms())?;
                return serde_json::to_vec(&beacon).ok();
            }
            let mut beacon = DiscoveryBeacon::new_signed_with_options(
                BeaconKind::Probe,
                &core.local_identity(),
                self.transfer_port.load(Ordering::Relaxed),
                self.next_beacon_timestamp_ms(),
                core.active_room_code(),
                // A hidden device does not hand out its own code.
                (visibility != VisibilityMode::Hidden).then(|| core.local_short_access_code()),
                target_code_hash_hex.clone(),
            );
            beacon.next_beacon_secs = Some(self.beacon_interval_secs.load(Ordering::Relaxed));
            beacon.announcement = Some(false);
            serde_json::to_vec(&beacon).ok()
        })
        .await;
    }

    /// Asks everyone on the local networks to answer, first with broadcasts and then address by
    /// address. Returns when the last address was asked, which can take several seconds.
    pub async fn probe_local_subnets_for_core(&self, core: &NexSendCore) {
        core.note_scan(now_unix_ms());
        self.broadcast_probe(core, None).await;
        self.sweep_local_networks(core, SweepKind::UserScan, FULL_SWEEP_HOSTS, None, None)
            .await;
    }

    /// Like [`Self::probe_local_subnets_for_core`], but returns once the broadcasts are out.
    /// `extra_subnet` is asked too if no local network covers it. Needs a Tokio runtime.
    pub async fn scan_in_background(
        self: &Arc<Self>,
        core: &NexSendCore,
        extra_subnet: Option<[u8; 3]>,
    ) {
        core.note_scan(now_unix_ms());
        self.broadcast_probe(core, None).await;
        self.spawn_sweep(core, SweepKind::UserScan, FULL_SWEEP_HOSTS, extra_subnet);
    }

    pub(crate) fn spawn_sweep(
        self: &Arc<Self>,
        core: &NexSendCore,
        kind: SweepKind,
        limit: usize,
        extra_subnet: Option<[u8; 3]>,
    ) {
        let node = self.clone();
        let core = core.clone();
        tokio::spawn(async move {
            node.sweep_local_networks(&core, kind, limit, None, extra_subnet).await;
        });
    }

    /// Solicits answers over broadcast, multicast and directed subnet broadcasts, optionally
    /// carrying `target_code_hash_hex` so even a `Hidden` or `ContactsOnly` peer holding that
    /// 6-digit code replies with a unicast `Presence`.
    pub(crate) async fn broadcast_probe(
        &self,
        core: &NexSendCore,
        target_code_hash_hex: Option<String>,
    ) {
        if !core.is_lan_discovery_enabled() {
            return;
        }
        let snap = core.state_snapshot(now_unix_ms());
        let disc_port = snap.settings.discovery_port;
        let mcast_ip: [u8; 4] = snap
            .settings
            .multicast_address
            .parse::<Ipv4Addr>()
            .map(|ip| ip.octets())
            .unwrap_or([224, 0, 0, 167]);
        let is_loopback_bound = self
            .socket
            .local_addr()
            .ok()
            .is_some_and(|a| a.ip().is_loopback());

        let mut targets = Vec::new();
        if is_loopback_bound || snap.local_ips.iter().any(|ip| ip == "127.0.0.1") {
            targets.push(Ipv4Addr::LOCALHOST);
        }
        if !is_loopback_bound {
            targets.push(Ipv4Addr::BROADCAST);
            targets.push(Ipv4Addr::from(mcast_ip));
            let (networks, _) = self.local_sweep_networks(core);
            for network in networks {
                let broadcast = compute_directed_broadcast_ipv4(network.around, network.mask);
                if !targets.contains(&broadcast) {
                    targets.push(broadcast);
                }
            }
        }

        let identity = core.local_identity();
        let tx_port = self.transfer_port.load(Ordering::Relaxed);
        let room = core.active_room_code();
        // Never leak our own short_access_code in outgoing Probes when local visibility is Hidden.
        let short_code = (snap.effective_visibility != VisibilityMode::Hidden)
            .then(|| core.local_short_access_code());
        for target in targets {
            let _ = self
                .send_beacon_with_options(
                    BeaconKind::Probe,
                    SocketAddr::from((target, disc_port)),
                    &identity,
                    tx_port,
                    room.clone(),
                    short_code.clone(),
                    target_code_hash_hex.clone(),
                )
                .await;
        }
    }

    /// Resolves a pairing code, `nexsend://` URI, or `IP:Port`. When given an uncached 6-digit code
    /// and a live `UdpDiscoveryNode`, actively probes the local LAN with a targeted code hash
    /// (reaching even `Hidden` and `ContactsOnly` peers holding that code) and awaits replies.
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
                let target_hash = compute_pairing_code_probe_hash(code);
                core.note_scan(now_unix_ms());
                node.broadcast_probe(core, Some(target_hash.clone())).await;
                let sweep = node.sweep_local_networks(
                    core,
                    SweepKind::CodeLookup,
                    FULL_SWEEP_HOSTS,
                    Some(target_hash),
                    None,
                );
                tokio::pin!(sweep);
                let mut everyone_asked = false;
                // Answers are looked for while the addresses are still being asked, and for a
                // moment after the last one.
                let mut checks_left = 15;
                while checks_left > 0 {
                    tokio::select! {
                        () = &mut sweep, if !everyone_asked => {
                            everyone_asked = true;
                            continue;
                        }
                        () = tokio::time::sleep(Duration::from_millis(50)) => {}
                    }
                    if everyone_asked {
                        checks_left -= 1;
                    }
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

    /// Answers a trusted contact's anonymous rendezvous datagram with a signed `Presence` sent
    /// to that contact alone. Anything else (a stranger, a stale or malformed datagram, a
    /// hidden or stopped local device) gets no answer.
    async fn answer_contact_rendezvous(
        &self,
        core: &NexSendCore,
        rendezvous: &ContactRendezvousBeacon,
        peer_addr: SocketAddr,
    ) {
        if !core.is_lan_discovery_enabled() || !core.is_server_running() {
            return;
        }
        let now = now_unix_ms();
        let snap = core.state_snapshot(now);
        if snap.effective_visibility == VisibilityMode::Hidden {
            return;
        }
        let local_id = core.local_identity();
        let trusted_ids = trusted_contact_device_ids(&snap.trusted_devices);
        if !rendezvous.is_from_trusted_contact_looking_for(
            &local_id.profile.device_id,
            &trusted_ids,
            now,
        ) || arrived_over_mobile_data(&enumerate_os_ipv4_interfaces_with_mask(), peer_addr.ip())
        {
            return;
        }
        let _ = self
            .send_beacon_with_identity_and_code(
                BeaconKind::Presence,
                peer_addr,
                &local_id,
                self.transfer_port.load(Ordering::Relaxed),
                core.active_room_code(),
                Some(core.local_short_access_code()),
            )
            .await;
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
            if let Ok(rendezvous) =
                serde_json::from_slice::<ContactRendezvousBeacon>(&buf[..len])
            {
                core.note_evidence(Evidence::Unclear, peer_addr.ip(), now_unix_ms());
                self.answer_contact_rendezvous(core, &rendezvous, peer_addr).await;
            }
            return Ok(None);
        };
        if !core.is_lan_discovery_enabled() {
            return Ok(None);
        }

        let local_id = core.local_identity();
        // Ignore our own loopback/reflected announcements
        if beacon.profile.device_id == local_id.profile.device_id {
            return Ok(None);
        }

        let now = now_unix_ms();
        // Verify cryptographic signature, fingerprint match, replay window, and monotonic per-peer timestamp
        if !beacon.verify_fresh(now, MAX_BEACON_SKEW_MS) {
            core.note_rejected_beacon(&beacon, now);
            return Ok(None);
        }
        if arrived_over_mobile_data(&enumerate_os_ipv4_interfaces_with_mask(), peer_addr.ip()) {
            return Ok(None);
        }
        if !core.accept_monotonic_beacon_timestamp(
            &beacon.profile.device_id,
            beacon.timestamp_unix_ms,
            beacon.kind == BeaconKind::Goodbye,
        ) {
            return Ok(None);
        }
        core.note_beacon_interval(&beacon.profile.device_id, beacon.next_beacon_secs, now);
        let evidence = match beacon.announcement {
            Some(true) => Evidence::Announcement,
            Some(false) => Evidence::DirectOnly,
            None => Evidence::Unclear,
        };
        core.note_evidence(evidence, peer_addr.ip(), now);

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

                let local_code = core.local_short_access_code();
                let expected_hash = compute_pairing_code_probe_hash(&local_code);
                let is_targeted_code_match = !local_code.trim().is_empty()
                    && beacon
                        .target_code_hash_hex
                        .as_deref()
                        .is_some_and(|h| h.trim().eq_ignore_ascii_case(&expected_hash));

                let should_reply = core.is_server_running()
                    && !core.is_peer_blocked(&beacon.profile.device_id)
                    && (is_targeted_code_match
                        || core.should_respond_to_discovery_probe(
                            Some(&beacon.profile.device_id),
                            now,
                        ));

                if should_reply {
                    let room = core.active_room_code();
                    let live_port = self.transfer_port.load(Ordering::Relaxed);
                    let _ = self
                        .send_beacon_with_identity_and_code(
                            BeaconKind::Presence,
                            peer_addr,
                            &local_id,
                            live_port,
                            room,
                            Some(local_code),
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

/// Whether a datagram to `ip` reaches everyone on the network.
fn is_sent_to_everyone(ip: IpAddr) -> bool {
    matches!(ip, IpAddr::V4(ip) if ip.is_multicast() || ip.octets()[3] == 255)
}

/// The network `subnet.0/24`.
fn subnet_of([a, b, c]: [u8; 3]) -> [SweepNetwork; 1] {
    [SweepNetwork {
        around: Ipv4Addr::new(a, b, c, 0),
        mask: Ipv4Addr::new(255, 255, 255, 0),
        gateway: None,
    }]
}

/// Where to ask silent devices directly whether they are still there.
///
/// A probe names this device, so it only goes to devices that may see it: nobody while hidden, and
/// only paired devices while visible to contacts only.
pub(crate) fn silent_peer_probe_targets(
    silent_peers: &[crate::discovery::DiscoveredDevice],
    visibility: VisibilityMode,
    discovery_port: u16,
) -> Vec<SocketAddr> {
    let mut targets = BTreeSet::new();
    for device in silent_peers {
        let may_see_us = match visibility {
            VisibilityMode::Everyone => true,
            VisibilityMode::ContactsOnly => matches!(
                device.trust_level,
                crate::crypto::TrustLevel::Trusted | crate::crypto::TrustLevel::MyDevice
            ),
            VisibilityMode::Hidden => false,
        };
        if !may_see_us {
            continue;
        }
        targets.extend(
            device
                .endpoints
                .iter()
                .filter(|endpoint| endpoint.kind == TransportKind::Lan)
                .filter_map(|endpoint| endpoint.address.parse::<SocketAddr>().ok())
                .map(|addr| SocketAddr::new(addr.ip(), discovery_port)),
        );
    }
    targets.into_iter().collect()
}

/// Sends a unicast `Probe` (carrying our identity, and our pairing code when not `Hidden`) to any LAN endpoints in `events`.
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
    let short_code = if snap.effective_visibility == VisibilityMode::Hidden {
        None
    } else {
        Some(core.local_short_access_code())
    };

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

/// Computes the directed subnet broadcast IPv4 address for `(ip, netmask)`,
/// falling back to `/24` (`a.b.c.255`) when `netmask` is unspecified, `/32`, or broader than `/8`.
pub fn compute_directed_broadcast_ipv4(ip: Ipv4Addr, netmask: Ipv4Addr) -> Ipv4Addr {
    let ip_u32 = u32::from(ip);
    let mask_u32 = u32::from(netmask);
    let ones = mask_u32.leading_ones();
    let is_contiguous = ones == 32 || (mask_u32 << ones) == 0;
    if is_contiguous && (8..=30).contains(&ones) {
        Ipv4Addr::from(ip_u32 | !mask_u32)
    } else {
        let o = ip.octets();
        Ipv4Addr::new(o[0], o[1], o[2], 255)
    }
}

/// One IPv4 address of this device and the network around it.
#[derive(Debug, Clone)]
pub(crate) struct LocalAddress {
    pub(crate) info: NetworkInterfaceInfo,
    pub(crate) mask: Ipv4Addr,
    /// Known on Windows only.
    pub(crate) gateway: Option<Ipv4Addr>,
}

/// Lists the IPv4 addresses of all adapters that are up, sorted with safe physical LAN interfaces
/// first. Asks the operating system directly, because the output of tools such as `ipconfig.exe`
/// depends on the language.
pub(crate) fn enumerate_local_addresses() -> Vec<LocalAddress> {
    let mut list = enumerate_local_addresses_impl();
    settle_self_assigned_addresses(&mut list, |address| &address.info);
    list.sort_by_key(|address| {
        if is_safe_local_interface(&address.info) {
            0u8
        } else if !address.info.is_loopback {
            1u8
        } else {
            2u8
        }
    });
    list
}

/// The same list as `(NetworkInterfaceInfo, netmask)`.
pub fn enumerate_os_ipv4_interfaces_with_mask() -> Vec<(NetworkInterfaceInfo, Ipv4Addr)> {
    enumerate_local_addresses()
        .into_iter()
        .map(|address| (address.info, address.mask))
        .collect()
}

/// Enumerates active OS IPv4 network interfaces natively across Windows (`GetAdaptersAddresses`)
/// and Unix (`libc::getifaddrs`) without locale-fragile command parsing.
pub fn enumerate_os_network_interfaces() -> Vec<NetworkInterfaceInfo> {
    enumerate_os_ipv4_interfaces_with_mask()
        .into_iter()
        .map(|(info, _)| info)
        .collect()
}

/// Prioritizes interfaces matching `preferred` (by exact/substring interface name or IP address)
/// ahead of other interfaces while preserving relative ordering.
pub fn prioritize_interfaces_by_preference(
    interfaces: &mut [NetworkInterfaceInfo],
    preferred: Option<&str>,
) {
    let Some(pref) = preferred.map(str::trim).filter(|s| !s.is_empty()) else {
        return;
    };
    let needle = pref.to_ascii_lowercase();
    interfaces.sort_by_key(|iface| {
        if iface.name.eq_ignore_ascii_case(pref) || iface.ip_address.eq_ignore_ascii_case(pref) {
            0u8
        } else if iface.name.to_ascii_lowercase().contains(&needle) {
            1u8
        } else {
            2u8
        }
    });
}

/// Returns deduplicated `(local_ipv4, directed_broadcast_ipv4)` pairs for all up, non-loopback
/// local IPv4 interfaces (filtering out VPNs/tunnels/virtual bridges when `ignore_vpn_and_virtual` is `true`).
pub fn enumerate_os_ipv4_broadcast_targets(
    ignore_vpn_and_virtual: bool,
) -> Vec<(Ipv4Addr, Ipv4Addr)> {
    enumerate_os_ipv4_broadcast_targets_preferred(ignore_vpn_and_virtual, None)
}

/// Whether traffic for which the OS picks the interface stays on local networks. While a mobile
/// data interface is up the OS may pick that one, even next to a Wi-Fi without internet.
pub(crate) fn default_route_is_local_only() -> bool {
    !has_mobile_data_interface(&enumerate_os_network_interfaces())
}

fn has_mobile_data_interface(interfaces: &[NetworkInterfaceInfo]) -> bool {
    interfaces
        .iter()
        .any(|iface| iface.is_up && is_cellular_interface_name(&iface.name))
}

/// Whether a packet from `source` can only have come over mobile data: that is on, and `source` is
/// on none of the local networks. Strangers on the same carrier must not learn who this device is.
pub(crate) fn arrived_over_mobile_data(
    interfaces: &[(NetworkInterfaceInfo, Ipv4Addr)],
    source: IpAddr,
) -> bool {
    let IpAddr::V4(source) = source else {
        return false;
    };
    let on_local_network = interfaces.iter().any(|(iface, mask)| {
        iface.is_up
            && !is_cellular_interface_name(&iface.name)
            && iface.ip_address.parse::<Ipv4Addr>().is_ok_and(|ip| {
                u32::from(ip) & u32::from(*mask) == u32::from(source) & u32::from(*mask)
            })
    });
    !on_local_network
        && interfaces
            .iter()
            .any(|(iface, _)| iface.is_up && is_cellular_interface_name(&iface.name))
}

/// Whether `source` is another device on a local network, not this device or a virtual machine.
pub(crate) fn is_other_device_nearby(source: IpAddr) -> bool {
    is_other_device_among(&enumerate_os_ipv4_interfaces_with_mask(), source)
}

pub(crate) fn is_other_device_among(
    interfaces: &[(NetworkInterfaceInfo, Ipv4Addr)],
    source: IpAddr,
) -> bool {
    let IpAddr::V4(source) = source else {
        return false;
    };
    let address_of = |iface: &NetworkInterfaceInfo| iface.ip_address.parse::<Ipv4Addr>();
    let is_own = interfaces.iter().any(|(iface, _)| address_of(iface) == Ok(source));
    !is_own
        && interfaces.iter().any(|(iface, mask)| {
            is_safe_local_interface(iface)
                && address_of(iface).is_ok_and(|ip| {
                    u32::from(ip) & u32::from(*mask) == u32::from(source) & u32::from(*mask)
                })
        })
}

/// Whether the `/24` around `subnet` is only reachable through mobile data.
fn is_mobile_data_only_subnet(interfaces: &[NetworkInterfaceInfo], subnet: [u8; 3]) -> bool {
    let mut mobile = false;
    for iface in interfaces.iter().filter(|iface| iface.is_up) {
        let Ok(ip) = iface.ip_address.parse::<Ipv4Addr>() else {
            continue;
        };
        if ip.octets()[..3] != subnet {
            continue;
        }
        if !is_cellular_interface_name(&iface.name) {
            return false;
        }
        mobile = true;
    }
    mobile
}

/// Same as `enumerate_os_ipv4_broadcast_targets`, promoting any interface matching `preferred` first.
pub fn enumerate_os_ipv4_broadcast_targets_preferred(
    ignore_vpn_and_virtual: bool,
    preferred: Option<&str>,
) -> Vec<(Ipv4Addr, Ipv4Addr)> {
    broadcast_targets_from(
        enumerate_os_ipv4_interfaces_with_mask(),
        ignore_vpn_and_virtual,
        preferred,
    )
}

pub(crate) fn broadcast_targets_from(
    mut list: Vec<(NetworkInterfaceInfo, Ipv4Addr)>,
    ignore_vpn_and_virtual: bool,
    preferred: Option<&str>,
) -> Vec<(Ipv4Addr, Ipv4Addr)> {
    if let Some(pref) = preferred.map(str::trim).filter(|s| !s.is_empty()) {
        let needle = pref.to_ascii_lowercase();
        list.sort_by_key(|(iface, _)| {
            if iface.name.eq_ignore_ascii_case(pref) || iface.ip_address.eq_ignore_ascii_case(pref)
            {
                0u8
            } else if iface.name.to_ascii_lowercase().contains(&needle) {
                1u8
            } else {
                2u8
            }
        });
    }
    let mut seen = BTreeSet::new();
    let mut out = Vec::new();
    for (info, mask) in list {
        if !is_usable_local_interface(&info, ignore_vpn_and_virtual) {
            continue;
        }
        let Ok(ip) = info.ip_address.parse::<Ipv4Addr>() else {
            continue;
        };
        if ip.is_loopback() || ip.is_unspecified() {
            continue;
        }
        if seen.insert(ip) {
            out.push((ip, compute_directed_broadcast_ipv4(ip, mask)));
        }
    }
    out
}

/// Whether an adapter leads to a VPN, a container or a virtual machine instead of a real network.
///
/// `has_gateway` tells Hyper-V adapters apart: one that shares the network card of this computer
/// has a default gateway, while the ones that only reach virtual machines have none.
pub(crate) fn looks_like_vpn_or_virtual_adapter(
    name: &str,
    description: &str,
    has_gateway: bool,
) -> bool {
    const VIRTUAL_DESCRIPTION_PARTS: [&str; 14] = [
        "wireguard",
        "wintun",
        "tap-windows",
        "tap-win32",
        "openvpn",
        "tailscale",
        "zerotier",
        "virtualbox host-only",
        "vmware virtual",
        "anyconnect",
        "fortinet",
        "pangp",
        "protonvpn",
        "nordlynx",
    ];
    if is_virtual_adapter_name(name) {
        return true;
    }
    let description = description.to_ascii_lowercase();
    let is_hyper_v =
        is_hyper_v_adapter_name(name) || description.contains("hyper-v virtual");
    (is_hyper_v && !has_gateway)
        || description.contains("loopback")
        || VIRTUAL_DESCRIPTION_PARTS.iter().any(|part| description.contains(part))
}

/// Stops Windows from reporting an ICMP "port unreachable" answer to an earlier `send_to` as a
/// `WSAECONNRESET` error on a later, unrelated `recv_from`. Discovery probes many hosts that are
/// not listening, so without this a single closed port makes the next receive fail.
#[cfg(windows)]
fn disable_udp_connreset(socket: &socket2::Socket) {
    use std::os::windows::io::AsRawSocket;
    use windows_sys::Win32::Networking::WinSock::{WSAIoctl, SIO_UDP_CONNRESET};

    let report_resets: u32 = 0;
    let mut bytes_returned: u32 = 0;
    // SAFETY: the socket handle is valid for the duration of the call, the input buffer is a live
    // 4-byte BOOL, and no output buffer or overlapped I/O is requested. Failure is non-fatal: the
    // socket then keeps the default behaviour.
    unsafe {
        WSAIoctl(
            socket.as_raw_socket() as usize,
            SIO_UDP_CONNRESET,
            std::ptr::from_ref(&report_resets).cast(),
            std::mem::size_of::<u32>() as u32,
            std::ptr::null_mut(),
            0,
            &mut bytes_returned,
            std::ptr::null_mut(),
            None,
        );
    }
}

#[cfg(windows)]
fn prefix_len_to_netmask(prefix_len: u8) -> Ipv4Addr {
    if prefix_len == 0 || prefix_len > 32 {
        Ipv4Addr::new(255, 255, 255, 0)
    } else if prefix_len == 32 {
        Ipv4Addr::BROADCAST
    } else {
        Ipv4Addr::from(!0u32 << (32 - prefix_len))
    }
}

#[cfg(windows)]
unsafe fn pwstr_to_string(ptr: *const u16) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let mut len = 0usize;
    while len < 512 && *ptr.add(len) != 0 {
        len += 1;
    }
    String::from_utf16_lossy(std::slice::from_raw_parts(ptr, len))
}

#[cfg(windows)]
unsafe fn pstr_to_string(ptr: *const u8) -> String {
    if ptr.is_null() {
        return String::new();
    }
    std::ffi::CStr::from_ptr(ptr.cast())
        .to_string_lossy()
        .into_owned()
}

/// Name under which a mobile broadband adapter is recognised by `is_cellular_interface_name`.
pub fn mobile_adapter_name(name: &str) -> String {
    if is_cellular_interface_name(name) {
        name.to_string()
    } else {
        format!("Cellular ({name})")
    }
}

/// Name under which the network of a virtual machine is recognised by `is_machine_network_name`.
/// Windows calls such an adapter "Ethernet 2" or the like, and only its description tells.
#[cfg(any(windows, test))]
pub(crate) fn machine_adapter_name(name: String, description: &str) -> String {
    let description = description.to_ascii_lowercase();
    let maker = [
        ("virtualbox", "VirtualBox"),
        ("vmware", "VMware"),
        ("hyper-v", "Hyper-V"),
    ]
    .into_iter()
    .find(|(token, _)| description.contains(token));
    match maker {
        Some((_, maker)) if !is_machine_network_name(&name) => format!("{maker} ({name})"),
        _ => name,
    }
}

#[cfg(windows)]
fn enumerate_local_addresses_impl() -> Vec<LocalAddress> {
    use windows_sys::Win32::Foundation::{ERROR_BUFFER_OVERFLOW, NO_ERROR};
    use windows_sys::Win32::NetworkManagement::IpHelper::{
        GetAdaptersAddresses, GAA_FLAG_INCLUDE_GATEWAYS, GAA_FLAG_SKIP_ANYCAST,
        GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, IF_TYPE_PPP,
        IF_TYPE_SOFTWARE_LOOPBACK, IF_TYPE_TUNNEL, IF_TYPE_WWANPP, IF_TYPE_WWANPP2,
        IP_ADAPTER_ADDRESSES_LH,
    };
    use windows_sys::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN, SOCKET_ADDRESS};

    /// # Safety
    /// `address` must come from `GetAdaptersAddresses`, whose buffer must still be alive.
    unsafe fn ipv4_of(address: &SOCKET_ADDRESS) -> Option<Ipv4Addr> {
        let sockaddr = address.lpSockaddr;
        if sockaddr.is_null()
            || (address.iSockaddrLength as usize) < std::mem::size_of::<SOCKADDR_IN>()
            || (*sockaddr).sa_family != AF_INET
        {
            return None;
        }
        let bytes = (*sockaddr.cast::<SOCKADDR_IN>()).sin_addr.S_un.S_un_b;
        let ip = Ipv4Addr::new(bytes.s_b1, bytes.s_b2, bytes.s_b3, bytes.s_b4);
        (!ip.is_unspecified()).then_some(ip)
    }

    let flags = GAA_FLAG_INCLUDE_GATEWAYS
        | GAA_FLAG_SKIP_ANYCAST
        | GAA_FLAG_SKIP_MULTICAST
        | GAA_FLAG_SKIP_DNS_SERVER;
    let mut buf_bytes: u32 = 32 * 1024;
    let mut out = Vec::new();
    for _ in 0..4 {
        let mut aligned_buf = vec![0u64; (buf_bytes as usize).div_ceil(8).max(1)];
        // SAFETY: `aligned_buf` is 8-byte aligned and holds at least `buf_bytes` bytes.
        let ret = unsafe {
            GetAdaptersAddresses(
                u32::from(AF_INET),
                flags,
                std::ptr::null(),
                aligned_buf.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>(),
                &mut buf_bytes,
            )
        };
        if ret == ERROR_BUFFER_OVERFLOW {
            continue;
        }
        if ret != NO_ERROR {
            break;
        }
        let mut cur = aligned_buf.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
        // SAFETY: the linked lists returned by `GetAdaptersAddresses` live inside `aligned_buf`.
        unsafe {
            while !cur.is_null() {
                let adapter = &*cur;
                cur = adapter.Next;
                if adapter.OperStatus != IfOperStatusUp {
                    continue;
                }
                let mut name = pwstr_to_string(adapter.FriendlyName);
                if name.trim().is_empty() {
                    name = pstr_to_string(adapter.AdapterName);
                }
                // The adapter type holds in every language, unlike the name.
                if matches!(adapter.IfType, IF_TYPE_WWANPP | IF_TYPE_WWANPP2) {
                    name = mobile_adapter_name(&name);
                }
                let description = pwstr_to_string(adapter.Description);

                let mut gateway = None;
                let mut next_gateway = adapter.FirstGatewayAddress;
                while !next_gateway.is_null() && gateway.is_none() {
                    gateway = ipv4_of(&(*next_gateway).Address);
                    next_gateway = (*next_gateway).Next;
                }
                let is_virtual = matches!(adapter.IfType, IF_TYPE_TUNNEL | IF_TYPE_PPP)
                    || looks_like_vpn_or_virtual_adapter(&name, &description, gateway.is_some());

                if is_virtual {
                    name = machine_adapter_name(name, &description);
                }

                let mut next_unicast = adapter.FirstUnicastAddress;
                while !next_unicast.is_null() {
                    let unicast = &*next_unicast;
                    next_unicast = unicast.Next;
                    let Some(ip) = ipv4_of(&unicast.Address) else {
                        continue;
                    };
                    let is_loopback =
                        adapter.IfType == IF_TYPE_SOFTWARE_LOOPBACK || ip.is_loopback();
                    out.push(LocalAddress {
                        info: NetworkInterfaceInfo {
                            name: name.clone(),
                            ip_address: ip.to_string(),
                            is_loopback,
                            is_up: true,
                            is_vpn_or_tunnel: is_virtual && !is_loopback,
                        },
                        mask: prefix_len_to_netmask(unicast.OnLinkPrefixLength),
                        gateway,
                    });
                }
            }
        }
        break;
    }
    out
}

#[cfg(unix)]
fn enumerate_local_addresses_impl() -> Vec<LocalAddress> {
    struct IfAddrsGuard(*mut libc::ifaddrs);
    impl Drop for IfAddrsGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                unsafe {
                    libc::freeifaddrs(self.0);
                }
            }
        }
    }

    let mut head: *mut libc::ifaddrs = std::ptr::null_mut();
    // SAFETY: `getifaddrs` initializes `head` on return code 0 and `IfAddrsGuard` frees it on drop.
    if unsafe { libc::getifaddrs(&mut head) } != 0 || head.is_null() {
        return Vec::new();
    }
    let _guard = IfAddrsGuard(head);
    let mut out = Vec::new();

    unsafe {
        let mut cur = head;
        while !cur.is_null() {
            let ifa = &*cur;
            let flags = ifa.ifa_flags as i32;
            let is_up = (flags & libc::IFF_UP) != 0;
            if is_up && !ifa.ifa_addr.is_null() && ((*ifa.ifa_addr).sa_family as i32) == libc::AF_INET
            {
                let name = if ifa.ifa_name.is_null() {
                    String::from("eth0")
                } else {
                    std::ffi::CStr::from_ptr(ifa.ifa_name)
                        .to_string_lossy()
                        .into_owned()
                };
                let sin = &*(ifa.ifa_addr.cast::<libc::sockaddr_in>());
                let ip = Ipv4Addr::from(u32::from_be(sin.sin_addr.s_addr));
                if !ip.is_unspecified() {
                    let netmask = if !ifa.ifa_netmask.is_null()
                        && ((*ifa.ifa_netmask).sa_family as i32) == libc::AF_INET
                    {
                        let msin = &*(ifa.ifa_netmask.cast::<libc::sockaddr_in>());
                        Ipv4Addr::from(u32::from_be(msin.sin_addr.s_addr))
                    } else {
                        Ipv4Addr::new(255, 255, 255, 0)
                    };
                    let is_loopback = (flags & libc::IFF_LOOPBACK) != 0 || ip.is_loopback();
                    let is_p2p = (flags & libc::IFF_POINTOPOINT) != 0;
                    let is_virtual =
                        is_p2p || looks_like_vpn_or_virtual_adapter(&name, "", false);
                    out.push(LocalAddress {
                        info: NetworkInterfaceInfo {
                            name,
                            ip_address: ip.to_string(),
                            is_loopback,
                            is_up: true,
                            is_vpn_or_tunnel: is_virtual && !is_loopback,
                        },
                        mask: netmask,
                        gateway: None,
                    });
                }
            }
            cur = ifa.ifa_next;
        }
    }
    out
}

#[cfg(not(any(windows, unix)))]
fn enumerate_local_addresses_impl() -> Vec<LocalAddress> {
    Vec::new()
}

/// Best-effort bind for RFC 6762 mDNS (`:5353` with `SO_REUSEADDR`/`SO_REUSEPORT` so NexSend
/// coexists cleanly with Bonjour/Avahi/Windows mDNS, falling back to ephemeral port only if blocked).
pub async fn bind_mdns_socket(local_ips: &[String]) -> Option<UdpSocket> {
    let bind_shared_5353 = || -> Option<UdpSocket> {
        let raw_sock = socket2::Socket::new(
            socket2::Domain::IPV4,
            socket2::Type::DGRAM,
            Some(socket2::Protocol::UDP),
        )
        .ok()?;
        let _ = raw_sock.set_reuse_address(true);
        #[cfg(any(
            target_os = "linux",
            target_os = "android",
            target_os = "macos",
            target_os = "ios",
            target_os = "freebsd",
            target_os = "netbsd",
            target_os = "openbsd"
        ))]
        {
            let _ = raw_sock.set_reuse_port(true);
        }
        raw_sock.set_nonblocking(true).ok()?;
        raw_sock
            .bind(&socket2::SockAddr::from(SocketAddr::from((
                [0, 0, 0, 0],
                MDNS_PORT,
            ))))
            .ok()?;
        let std_sock: std::net::UdpSocket = raw_sock.into();
        UdpSocket::from_std(std_sock).ok()
    };

    let sock = match bind_shared_5353() {
        Some(s) => s,
        None => UdpSocket::bind(SocketAddr::from(([0, 0, 0, 0], 0)))
            .await
            .ok()?,
    };
    let _ = sock.set_multicast_loop_v4(false);
    join_mdns_groups(&sock, local_ips);
    Some(sock)
}

fn join_mdns_groups(sock: &UdpSocket, local_ips: &[String]) {
    if default_route_is_local_only() {
        let _ = sock.join_multicast_v4(MDNS_MULTICAST_IPV4, Ipv4Addr::UNSPECIFIED);
    }
    for raw in local_ips {
        if let Ok(ip) = raw.parse::<Ipv4Addr>() {
            if !ip.is_loopback() && !ip.is_multicast() && !ip.is_unspecified() {
                let _ = sock.join_multicast_v4(MDNS_MULTICAST_IPV4, ip);
            }
        }
    }
    for (iface_ip, _) in enumerate_os_ipv4_broadcast_targets(true) {
        let _ = sock.join_multicast_v4(MDNS_MULTICAST_IPV4, iface_ip);
    }
}

/// Whether `sock` can hear normal mDNS traffic, which is only ever sent to port 5353.
pub(crate) fn mdns_socket_hears_announcements(sock: Option<&UdpSocket>) -> bool {
    sock.and_then(|s| s.local_addr().ok())
        .is_some_and(|addr| addr.port() == MDNS_PORT)
}

/// Returns an mDNS socket that has joined the group on the networks this device is on now.
///
/// Group membership belongs to an interface and is lost when that interface goes away, so a
/// network change needs a new socket. This also replaces a socket that could not be bound, or
/// that had to settle for another port, when the runtime started.
pub(crate) async fn refresh_mdns_socket(
    current: Option<UdpSocket>,
    local_ips: &[String],
) -> Option<UdpSocket> {
    let fresh = bind_mdns_socket(local_ips).await;
    if mdns_socket_hears_announcements(current.as_ref())
        && !mdns_socket_hears_announcements(fresh.as_ref())
    {
        if let Some(sock) = current.as_ref() {
            join_mdns_groups(sock, local_ips);
        }
        return current;
    }
    fresh.or(current)
}

pub(crate) fn push_dns_name(buf: &mut Vec<u8>, name: &str) {
    for label in name.trim_end_matches('.').split('.').filter(|l| !l.is_empty()) {
        let bytes = label.as_bytes();
        let len = bytes.len().min(63);
        buf.push(len as u8);
        buf.extend_from_slice(&bytes[..len]);
    }
    buf.push(0);
}

pub(crate) fn decode_dns_name(packet: &[u8], mut pos: usize) -> Option<(String, usize)> {
    let mut labels = Vec::new();
    let mut end_pos = None;
    let mut jumps = 0u8;
    let mut total = 0usize;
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
        // The longest name DNS allows.
        total += slice.len() + 1;
        if total > 255 {
            return None;
        }
        labels.push(String::from_utf8_lossy(slice).to_string());
        pos = stop;
    }
    Some((labels.join("."), end_pos.unwrap_or(pos)))
}

pub(crate) fn push_dns_rr_header(buf: &mut Vec<u8>, name: &str, rtype: u16, class: u16, ttl: u32, rdata: &[u8]) {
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

