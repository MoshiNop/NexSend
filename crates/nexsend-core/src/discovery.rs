//! Multi-method device discovery, visibility timers, VPN/interface filtering, and QR/code pairing.

use crate::crypto::{TrustLevel, TrustStore};
use crate::error::{CoreError, CoreResult};
use crate::identity::{
    derive_device_id, DeviceFormFactor, DeviceId, DevicePlatform, DeviceProfile,
};
use crate::quickshare_compat::QUICKSHARE_STALE_TIMEOUT_MS;
use crate::transport::{TransportEndpoint, TransportKind};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};

/// Default UDP broadcast/multicast discovery port.
pub const DEFAULT_DISCOVERY_PORT: u16 = 53318;

/// Default transfer & protocol port.
pub const DEFAULT_TRANSFER_PORT: u16 = 53319;

/// Duration of the "Visible to everyone for 10 minutes" mode in milliseconds.
pub const TEN_MINUTES_MS: u64 = 10 * 60 * 1_000;

/// Stale device timeout in milliseconds (native NexSend devices silent longer than 18s are pruned).
/// Beacons go out every 2s, and phones on power-saving Wi-Fi miss several in a row.
pub const STALE_DEVICE_TIMEOUT_MS: u64 = 18_000;

/// Silence after which a native device is asked directly whether it is still there.
pub const SILENT_DEVICE_PROBE_AFTER_MS: u64 = 6_000;

/// How long an address of a visible device is kept once only its other addresses are heard from.
pub const STALE_ENDPOINT_TIMEOUT_MS: u64 = 10_000;

/// Addresses heard within this time of the newest one count as equally recent, so a device that
/// is really reachable on two networks does not switch between them with every beacon.
const ENDPOINT_RECENCY_TOLERANCE_MS: u64 = 3_000;

/// Shortest and longest time a device may announce between two of its beacons.
pub(crate) const MIN_BEACON_INTERVAL_SECS: u64 = 2;
pub(crate) const MAX_BEACON_INTERVAL_SECS: u64 = 30;

/// Longer refresh window for LocalSend peers (which announce in bursts rather than 2s heartbeats).
pub const LOCALSEND_STALE_TIMEOUT_MS: u64 = 120_000;

/// Underlying interoperability protocol spoken by a discovered peer.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize)]
pub enum PeerProtocolKind {
    #[default]
    NexSend,
    LocalSend,
    PairDrop,
    QuickShare,
}

/// The address of a Quick Share device among `endpoints`.
fn quick_share_ip(endpoints: &[TransportEndpoint]) -> Option<IpAddr> {
    endpoints.iter().find_map(|ep| crate::quickshare_compat::parse_endpoint(&ep.address)).map(|a| a.ip())
}

/// User-controlled discovery visibility modes.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum VisibilityMode {
    /// Visible to every nearby NexSend device.
    Everyone,
    /// Visible only to remembered/trusted devices.
    ContactsOnly,
    /// Invisible to automatic discovery; only accepts connections via QR code or pairing code.
    Hidden,
}

/// How a nearby device was discovered.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum DiscoveryMethod {
    Mdns,
    UdpBroadcast,
    SubnetScan,
    BluetoothLe,
    ManualCodeOrQr,
    PairDrop,
}

/// Network interface metadata supplied by the OS / runtime.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NetworkInterfaceInfo {
    pub name: String,
    pub ip_address: String,
    pub is_loopback: bool,
    pub is_up: bool,
    pub is_vpn_or_tunnel: bool,
}

/// Whether `name` belongs to a mobile data interface. Matched as a prefix, because these names are
/// assigned by the modem driver (`rmnet_data0`, `ccmni1`, `pdp_ip0`, `wwan0`, `wwp0s20f0u6`).
pub fn is_cellular_interface_name(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    // `v4-` is the IPv4 side Android adds on top of an IPv6-only mobile network.
    let base = lower.strip_prefix("v4-").unwrap_or(&lower);
    [
        "rmnet",
        "r_rmnet",
        "rev_rmnet",
        "ccmni",
        "pdp",
        "wwan",
        "wwp",
        "cellular",
        "mobile broadband",
    ]
    .iter()
    .any(|prefix| base.starts_with(prefix))
}

/// Whether `name` is a phone's own hotspot. `softap0` would otherwise match the VPN pattern `tap`.
pub(crate) fn is_hotspot_interface_name(name: &str) -> bool {
    name.trim().to_ascii_lowercase().starts_with("softap")
}

/// Name parts of virtual machine and container networks that only exist inside this computer.
const MACHINE_NETWORK_NAME_PARTS: [&str; 9] = [
    "docker",
    "wsl",
    "hyper-v",
    "virtualbox",
    "virbr",
    "br-",
    "vmnet",
    "vmware",
    "vbox",
];

/// Name parts of VPNs and tunnels.
const VPN_NAME_PARTS: [&str; 9] = [
    "tun",
    "tap",
    "wg",
    "tailscale",
    "zerotier",
    "proton",
    "nordlynx",
    "ppp",
    "loopback",
];

/// Whether `name` is an adapter of Hyper-V. A network card that Hyper-V shares with its virtual
/// machines moves its address to such an adapter, so the name alone does not make it virtual.
pub(crate) fn is_hyper_v_adapter_name(name: &str) -> bool {
    name.trim().to_ascii_lowercase().starts_with("vethernet")
}

/// Whether `name` belongs to a virtual machine or container network, which is not a VPN.
pub(crate) fn is_machine_network_name(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    if lower.starts_with("veth") {
        return true;
    }
    MACHINE_NETWORK_NAME_PARTS.iter().any(|part| lower.contains(part))
}

/// Whether `name` alone tells that an adapter leads to a VPN, a container or a virtual machine.
pub(crate) fn is_virtual_adapter_name(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    if is_hotspot_interface_name(&lower) {
        return false;
    }
    if is_hyper_v_adapter_name(&lower) {
        return lower.contains("wsl") || lower.contains("default switch");
    }
    is_machine_network_name(&lower) || VPN_NAME_PARTS.iter().any(|part| lower.contains(part))
}

/// Whether `address` is one a device gave itself because nothing on the network handed one out,
/// as on a cable between two computers.
pub(crate) fn is_self_assigned_address(address: &str) -> bool {
    address.starts_with("169.254.")
}

/// Drops self-assigned addresses of adapters that also have a real one, and moves the remaining
/// ones to the end, so a real network is always preferred.
pub(crate) fn settle_self_assigned_addresses<T>(
    list: &mut Vec<T>,
    info: impl Fn(&T) -> &NetworkInterfaceInfo,
) {
    let with_real_address: HashSet<String> = list
        .iter()
        .map(&info)
        .filter(|iface| iface.is_up && !is_self_assigned_address(&iface.ip_address))
        .map(|iface| iface.name.clone())
        .collect();
    list.retain(|item| {
        let iface = info(item);
        !is_self_assigned_address(&iface.ip_address) || !with_real_address.contains(&iface.name)
    });
    list.sort_by_key(|item| is_self_assigned_address(&info(item).ip_address));
}

/// Whether discovery may use `iface`. Mobile data is refused even when the user chose to use VPN
/// and virtual interfaces too.
pub fn is_usable_local_interface(
    iface: &NetworkInterfaceInfo,
    ignore_vpn_and_virtual: bool,
) -> bool {
    if ignore_vpn_and_virtual {
        return is_safe_local_interface(iface);
    }
    iface.is_up
        && !iface.is_loopback
        && !iface.ip_address.is_empty()
        && !is_cellular_interface_name(&iface.name)
}

/// Filters out loopback, down, mobile data, VPN, and virtual tunnel interfaces so discovery never
/// leaks onto a mobile network, a public VPN or a container bridge.
pub fn is_safe_local_interface(iface: &NetworkInterfaceInfo) -> bool {
    if !iface.is_up || iface.is_loopback || iface.is_vpn_or_tunnel {
        return false;
    }
    !is_cellular_interface_name(&iface.name)
        && !is_virtual_adapter_name(&iface.name)
        && !iface.ip_address.starts_with("127.")
}

/// Representation of a nearby device surfaced to the UI (native NexSend or compatible peer).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiscoveredDevice {
    pub profile: DeviceProfile,
    pub trust_level: TrustLevel,
    pub is_favorite: bool,
    pub discovery_methods: HashSet<DiscoveryMethod>,
    pub endpoints: Vec<TransportEndpoint>,
    pub best_transport: Option<TransportKind>,
    pub connection_quality_label: String,
    pub last_seen_unix_ms: u64,
    #[serde(default)]
    pub protocol_kind: PeerProtocolKind,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub protocol_label: Option<String>,
    #[serde(default)]
    pub capabilities: crate::protocol_adapter::ProtocolCapabilities,
}

/// Payload encoded inside a manual QR code or short pairing ticket when multicast discovery is blocked.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ManualConnectTicket {
    pub profile: DeviceProfile,
    pub endpoints: Vec<TransportEndpoint>,
    pub short_code: String,
    pub expires_at_unix_ms: u64,
}

/// Upper bound on cached pairing-code tickets (one per nearby device is the normal case).
const MAX_SHORT_CODE_TICKETS: usize = 512;

/// Manages visibility state, temporary 10-minute timer, and the live table of nearby devices.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiscoveryRegistry {
    base_visibility: VisibilityMode,
    temporary_everyone_until_ms: Option<u64>,
    peers: HashMap<DeviceId, DiscoveredDevice>,
    short_code_tickets: HashMap<String, ManualConnectTicket>,
    #[serde(skip)]
    last_beacon_ts_by_peer: HashMap<DeviceId, u64>,
    /// When each address of each peer was last heard from.
    #[serde(skip)]
    endpoint_seen_ms: HashMap<DeviceId, HashMap<EndpointKey, u64>>,
    /// Time between two beacons of each device that states it. Older versions do not, and send
    /// one every 2 seconds.
    #[serde(skip)]
    beacon_interval_ms: HashMap<DeviceId, u64>,
}

type EndpointKey = (TransportKind, String);

fn endpoint_key(endpoint: &TransportEndpoint) -> EndpointKey {
    (endpoint.kind, endpoint.address.clone())
}

/// Merges newly heard `heard` addresses into `known`, drops addresses that went silent, and orders
/// the rest best first: fastest transport, then most recently heard, then lowest latency.
///
/// `keep_silent_ms` is `None` for protocols that manage the lifetime of their addresses themselves.
/// Addresses heard within `tolerance_ms` of the newest one count as equally recent.
fn merge_endpoints(
    known: &mut Vec<TransportEndpoint>,
    seen_ms: &mut HashMap<EndpointKey, u64>,
    heard: Vec<TransportEndpoint>,
    keep_silent_ms: Option<u64>,
    tolerance_ms: u64,
    now_unix_ms: u64,
) {
    let heard_something = !heard.is_empty();
    for endpoint in heard {
        seen_ms.insert(endpoint_key(&endpoint), now_unix_ms);
        match known
            .iter_mut()
            .find(|k| k.kind == endpoint.kind && k.address == endpoint.address)
        {
            Some(existing) => existing.rtt_ms = endpoint.rtt_ms.or(existing.rtt_ms),
            None => known.push(endpoint),
        }
    }
    let last_seen = |seen_ms: &HashMap<EndpointKey, u64>, endpoint: &TransportEndpoint| {
        seen_ms.get(&endpoint_key(endpoint)).copied().unwrap_or(0)
    };
    if let Some(keep_ms) = keep_silent_ms.filter(|_| heard_something) {
        let cutoff = now_unix_ms.saturating_sub(keep_ms);
        known.retain(|endpoint| last_seen(seen_ms, endpoint) >= cutoff);
    }
    let newest = known
        .iter()
        .map(|endpoint| last_seen(seen_ms, endpoint))
        .max()
        .unwrap_or(0);
    // Stable, so equally good addresses keep the order they had.
    known.sort_by_key(|endpoint| {
        let silent_ms = newest.saturating_sub(last_seen(seen_ms, endpoint));
        (
            std::cmp::Reverse(endpoint.kind.speed_rank()),
            if silent_ms <= tolerance_ms { 0 } else { silent_ms },
            endpoint.rtt_ms.unwrap_or(u32::MAX),
        )
    });
    seen_ms.retain(|(kind, address), _| {
        known.iter().any(|k| k.kind == *kind && k.address == *address)
    });
}

impl Default for DiscoveryRegistry {
    fn default() -> Self {
        Self {
            base_visibility: VisibilityMode::Everyone,
            temporary_everyone_until_ms: None,
            peers: HashMap::new(),
            short_code_tickets: HashMap::new(),
            last_beacon_ts_by_peer: HashMap::new(),
            endpoint_seen_ms: HashMap::new(),
            beacon_interval_ms: HashMap::new(),
        }
    }
}

impl DiscoveryRegistry {
    pub fn new(base_visibility: VisibilityMode) -> Self {
        Self {
            base_visibility,
            ..Self::default()
        }
    }

    /// Sets the permanent visibility mode and clears any active 10-minute timer.
    pub fn set_visibility_mode(&mut self, mode: VisibilityMode) {
        self.base_visibility = mode;
        self.temporary_everyone_until_ms = None;
    }

    /// The mode that applies when no 10-minute timer is running.
    pub fn base_visibility(&self) -> VisibilityMode {
        self.base_visibility
    }

    /// Enables "Everyone nearby for 10 minutes". Afterward the device returns to the mode it had
    /// before, so a hidden device is hidden again. From `Everyone` it falls back to `ContactsOnly`,
    /// because asking for a limited time means the device should not stay open.
    pub fn enable_everyone_for_ten_minutes(&mut self, now_unix_ms: u64) {
        if self.base_visibility == VisibilityMode::Everyone {
            self.base_visibility = VisibilityMode::ContactsOnly;
        }
        self.temporary_everyone_until_ms = Some(now_unix_ms + TEN_MINUTES_MS);
    }

    /// Returns the effective visibility mode at `now_unix_ms`, expiring the 10-minute timer if needed.
    pub fn effective_visibility(&mut self, now_unix_ms: u64) -> VisibilityMode {
        if let Some(deadline) = self.temporary_everyone_until_ms {
            if now_unix_ms < deadline {
                return VisibilityMode::Everyone;
            }
            self.temporary_everyone_until_ms = None;
        }
        self.base_visibility
    }

    /// Remaining seconds on the 10-minute temporary visibility timer, if active.
    pub fn temporary_timer_remaining_secs(&self, now_unix_ms: u64) -> Option<u64> {
        self.temporary_everyone_until_ms.and_then(|deadline| {
            if deadline > now_unix_ms {
                Some((deadline - now_unix_ms) / 1_000)
            } else {
                None
            }
        })
    }

    /// Determines whether we should respond to an incoming discovery probe from `peer_device_id`.
    pub fn should_announce_to_peer(
        &mut self,
        peer_device_id: Option<&str>,
        trust_store: &TrustStore,
        now_unix_ms: u64,
    ) -> bool {
        if let Some(id) = peer_device_id {
            if trust_store.is_blocked(id) {
                return false;
            }
        }
        match self.effective_visibility(now_unix_ms) {
            VisibilityMode::Everyone => true,
            VisibilityMode::ContactsOnly => peer_device_id
                .map(|id| {
                    matches!(
                        trust_store.trust_level(id),
                        TrustLevel::Trusted | TrustLevel::MyDevice
                    )
                })
                .unwrap_or(false),
            VisibilityMode::Hidden => false,
        }
    }

    /// Records or updates a discovered native NexSend peer, computing its best transport and quality label.
    pub fn record_peer_observation(
        &mut self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        let dev = self.record_compat_peer_observation(
            profile,
            method,
            endpoints,
            PeerProtocolKind::NexSend,
            None,
            trust_store,
            now_unix_ms,
        )?;
        // Deduplicate: if a native NexSend peer announces at IP X, drop any redundant LocalSend mirror
        // originating from another NexSend instance at the same IP.
        let ips: HashSet<IpAddr> = dev
            .endpoints
            .iter()
            .filter_map(|ep| ep.address.parse::<SocketAddr>().ok().map(|sa| sa.ip()))
            .collect();
        if !ips.is_empty() {
            let dup_ids: Vec<DeviceId> = self
                .peers
                .iter()
                .filter_map(|(id, d)| {
                    if d.protocol_kind == PeerProtocolKind::QuickShare {
                        return (quick_share_ip(&d.endpoints).is_some_and(|ip| ips.contains(&ip))
                            && !d.discovery_methods.contains(&DiscoveryMethod::ManualCodeOrQr))
                        .then(|| id.clone());
                    }
                    if d.protocol_kind == PeerProtocolKind::LocalSend
                        && d.protocol_label
                            .as_deref()
                            .is_some_and(|lbl| lbl.contains("NexSend"))
                        && d.endpoints.iter().any(|ep| {
                            ep.address
                                .parse::<SocketAddr>()
                                .ok()
                                .is_some_and(|sa| ips.contains(&sa.ip()))
                        })
                    {
                        Some(id.clone())
                    } else {
                        None
                    }
                })
                .collect();
            for dup_id in dup_ids {
                self.peers.remove(&dup_id);
                self.endpoint_seen_ms.remove(&dup_id);
            }
        }
        Some(dev)
    }

    /// Records or updates a discovered peer for a specific protocol.
    #[allow(clippy::too_many_arguments)]
    pub fn record_compat_peer_observation(
        &mut self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        protocol_kind: PeerProtocolKind,
        protocol_label: Option<String>,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        if trust_store.is_blocked(&profile.device_id) {
            return None;
        }
        // Skip duplicate LocalSend entries for hosts already discovered via native NexSend protocol.
        if protocol_kind == PeerProtocolKind::LocalSend
            && protocol_label
                .as_deref()
                .is_some_and(|lbl| lbl.contains("NexSend"))
        {
            let incoming_ips: HashSet<IpAddr> = endpoints
                .iter()
                .filter_map(|ep| ep.address.parse::<SocketAddr>().ok().map(|sa| sa.ip()))
                .collect();
            let already_native = self.peers.values().any(|d| {
                d.protocol_kind == PeerProtocolKind::NexSend
                    && d.endpoints.iter().any(|ep| {
                        ep.address
                            .parse::<SocketAddr>()
                            .ok()
                            .is_some_and(|sa| incoming_ips.contains(&sa.ip()))
                    })
            });
            if already_native {
                return None;
            }
        }

        // A device that runs NexSend is listed once, as the better of the two. Only a phone that
        // was asked for by showing it a QR code is listed in any case.
        if protocol_kind == PeerProtocolKind::QuickShare && method != DiscoveryMethod::ManualCodeOrQr {
            let is_native = quick_share_ip(&endpoints).is_some_and(|ip| {
                self.peers.values().any(|d| {
                    d.protocol_kind == PeerProtocolKind::NexSend
                        && d.endpoints
                            .iter()
                            .any(|ep| ep.address.parse::<SocketAddr>().is_ok_and(|a| a.ip() == ip))
                })
            });
            if is_native {
                return None;
            }
        }

        let Ok(trust_rec) = trust_store.try_upsert_peer(profile.clone(), now_unix_ms) else {
            // Reject unauthenticated discovery announcements attempting to substitute a pinned public key.
            return None;
        };
        let trust_level = trust_rec.trust_level;
        let is_favorite = trust_rec.is_favorite;

        let entry = self
            .peers
            .entry(profile.device_id.clone())
            .or_insert_with(|| DiscoveredDevice {
                profile: profile.clone(),
                trust_level,
                is_favorite,
                discovery_methods: HashSet::new(),
                endpoints: Vec::new(),
                best_transport: None,
                connection_quality_label: String::new(),
                last_seen_unix_ms: now_unix_ms,
                protocol_kind,
                protocol_label: protocol_label.clone(),
                capabilities: crate::protocol_adapter::ProtocolCapabilities::for_protocol(protocol_kind),
            });

        entry.profile = profile;
        entry.trust_level = trust_level;
        entry.is_favorite = is_favorite;
        entry.protocol_kind = protocol_kind;
        entry.capabilities = crate::protocol_adapter::ProtocolCapabilities::for_protocol(protocol_kind);
        if protocol_label.is_some() {
            entry.protocol_label = protocol_label;
        }
        entry.discovery_methods.insert(method);
        let interval_ms = self
            .beacon_interval_ms
            .get(&entry.profile.device_id)
            .copied()
            .unwrap_or(0);
        merge_endpoints(
            &mut entry.endpoints,
            self.endpoint_seen_ms
                .entry(entry.profile.device_id.clone())
                .or_default(),
            endpoints,
            match protocol_kind {
                PeerProtocolKind::NexSend => {
                    Some(STALE_ENDPOINT_TIMEOUT_MS.max(interval_ms * 5 / 2))
                }
                PeerProtocolKind::LocalSend => Some(LOCALSEND_STALE_TIMEOUT_MS),
                PeerProtocolKind::PairDrop => None,
                PeerProtocolKind::QuickShare => Some(QUICKSHARE_STALE_TIMEOUT_MS),
            },
            ENDPOINT_RECENCY_TOLERANCE_MS.max(interval_ms + 1_000),
            now_unix_ms,
        );
        entry.best_transport = entry.endpoints.first().map(|ep| ep.kind);
        entry.connection_quality_label = match entry.protocol_kind {
            PeerProtocolKind::LocalSend => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "LocalSend".to_string()),
            PeerProtocolKind::PairDrop => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "PairDrop".to_string()),
            PeerProtocolKind::QuickShare => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "Quick Share".to_string()),
            PeerProtocolKind::NexSend => match entry.best_transport {
                Some(kind) => kind.plain_status_description(false),
                None => "Nearby — negotiating connection".to_string(),
            },
        };
        entry.last_seen_unix_ms = now_unix_ms;

        Some(entry.clone())
    }

    /// Re-evaluates a discovered peer's `best_transport` against `TransportManager::enabled_transports`
    /// and returns `(updated_device, upgraded_endpoint)` when `TransportManager::should_upgrade` triggers
    /// over `previous_best`.
    pub fn apply_transport_manager(
        &mut self,
        device_id: &str,
        previous_best: Option<TransportKind>,
        transport_manager: &crate::transport::TransportManager,
    ) -> Option<(DiscoveredDevice, Option<TransportEndpoint>)> {
        let entry = self.peers.get_mut(device_id)?;
        let upgraded = previous_best
            .and_then(|prev| transport_manager.should_upgrade(prev, &entry.endpoints))
            .cloned();
        // The first address is the one every app connects to, so it must be one that may be used.
        entry.endpoints.sort_by_key(|ep| {
            !transport_manager.enabled_transports.contains(&ep.kind)
        });
        entry.best_transport = transport_manager
            .select_best_endpoint(&entry.endpoints)
            .ok()
            .map(|ep| ep.kind);
        let is_upgrading_from_slow = previous_best
            .is_some_and(|prev| matches!(prev, TransportKind::Bluetooth | TransportKind::Relay))
            && upgraded.is_some();
        entry.connection_quality_label = match entry.protocol_kind {
            PeerProtocolKind::LocalSend => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "LocalSend".to_string()),
            PeerProtocolKind::PairDrop => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "PairDrop".to_string()),
            PeerProtocolKind::QuickShare => entry
                .protocol_label
                .clone()
                .unwrap_or_else(|| "Quick Share".to_string()),
            PeerProtocolKind::NexSend => match entry.best_transport {
                Some(kind) => kind.plain_status_description(is_upgrading_from_slow),
                None => "No enabled transport available".to_string(),
            },
        };
        Some((entry.clone(), upgraded))
    }

    /// Removes a peer immediately (e.g., when it broadcasts a `Goodbye` packet or gets blocked),
    /// also evicting any cached short-code tickets belonging to that `DeviceId`.
    pub fn remove_peer(&mut self, device_id: &str) -> Option<DiscoveredDevice> {
        self.short_code_tickets
            .retain(|_, ticket| ticket.profile.device_id != device_id);
        self.endpoint_seen_ms.remove(device_id);
        self.peers.remove(device_id)
    }

    /// Remembers how often a device says it sends a beacon. `None` comes from an older version,
    /// which sends one every 2 seconds.
    pub(crate) fn note_beacon_interval(&mut self, device_id: &str, interval_secs: Option<u64>) {
        match interval_secs {
            Some(secs) => {
                let secs = secs.clamp(MIN_BEACON_INTERVAL_SECS, MAX_BEACON_INTERVAL_SECS);
                self.beacon_interval_ms.insert(device_id.to_string(), secs * 1_000);
            }
            None => {
                self.beacon_interval_ms.remove(device_id);
            }
        }
    }

    /// Time between two beacons of a device that sends them less often than usual.
    fn slow_beacon_interval_ms(&self, device_id: &str) -> Option<u64> {
        self.beacon_interval_ms
            .get(device_id)
            .copied()
            .filter(|ms| *ms > MIN_BEACON_INTERVAL_SECS * 1_000)
    }

    /// Native devices that have been silent for a while but are not pruned yet.
    pub fn silent_peers(&self, now_unix_ms: u64) -> Vec<DiscoveredDevice> {
        self.peers
            .values()
            .filter(|dev| {
                let expected_ms = self.slow_beacon_interval_ms(&dev.profile.device_id);
                let patience_ms =
                    expected_ms.map_or(SILENT_DEVICE_PROBE_AFTER_MS, |ms| ms + 5_000);
                dev.protocol_kind == PeerProtocolKind::NexSend
                    && dev.last_seen_unix_ms <= now_unix_ms.saturating_sub(patience_ms)
            })
            .cloned()
            .collect()
    }

    /// Shows a device that is nearby right now as one nothing is remembered about.
    pub fn reset_peer_trust(&mut self, device_id: &str) {
        if let Some(peer) = self.peers.get_mut(device_id) {
            peer.trust_level = TrustLevel::Unknown;
            peer.is_favorite = false;
        }
    }

    /// Enforces per-peer monotonic beacon timestamps so captured `Goodbye` or `Presence` datagrams
    /// cannot be replayed inside the clock-skew window to evict or spoof a peer.
    pub fn check_and_record_beacon_timestamp(
        &mut self,
        device_id: &str,
        timestamp_unix_ms: u64,
        is_goodbye: bool,
    ) -> bool {
        if self.last_beacon_ts_by_peer.len() >= 4096
            && !self.last_beacon_ts_by_peer.contains_key(device_id)
        {
            self.last_beacon_ts_by_peer.clear();
        }
        if let Some(&prev_ts) = self.last_beacon_ts_by_peer.get(device_id) {
            if is_goodbye {
                if timestamp_unix_ms <= prev_ts {
                    return false;
                }
            } else if timestamp_unix_ms < prev_ts {
                return false;
            }
        }
        self.last_beacon_ts_by_peer
            .insert(device_id.to_string(), timestamp_unix_ms);
        true
    }

    /// Evicts stale peers based on their protocol's heartbeat semantics:
    /// - Native `NexSend` peers prune after `STALE_DEVICE_TIMEOUT_MS` (18s).
    /// - `LocalSend` peers prune after `LOCALSEND_STALE_TIMEOUT_MS` (120s without refresh).
    /// - `QuickShare` peers prune after `QUICKSHARE_STALE_TIMEOUT_MS`.
    /// - `PairDrop` peers are lifecycle-managed by WebSocket presence and never UDP-timeout pruned.
    pub fn prune_stale_peers(&mut self, now_unix_ms: u64) -> Vec<DeviceId> {
        let localsend_cutoff = now_unix_ms.saturating_sub(LOCALSEND_STALE_TIMEOUT_MS);
        let stale_ids: Vec<DeviceId> = self
            .peers
            .iter()
            .filter_map(|(id, dev)| {
                let expired = match dev.protocol_kind {
                    PeerProtocolKind::NexSend => {
                        let interval_ms = self.slow_beacon_interval_ms(id).unwrap_or(0);
                        let timeout_ms = STALE_DEVICE_TIMEOUT_MS.max(interval_ms * 7 / 2);
                        dev.last_seen_unix_ms < now_unix_ms.saturating_sub(timeout_ms)
                    }
                    PeerProtocolKind::LocalSend => dev.last_seen_unix_ms < localsend_cutoff,
                    PeerProtocolKind::PairDrop => false,
                    PeerProtocolKind::QuickShare => {
                        dev.last_seen_unix_ms
                            < now_unix_ms.saturating_sub(QUICKSHARE_STALE_TIMEOUT_MS)
                    }
                };
                if expired {
                    Some(id.clone())
                } else {
                    None
                }
            })
            .collect();

        for id in &stale_ids {
            self.peers.remove(id);
            self.endpoint_seen_ms.remove(id);
        }
        self.beacon_interval_ms.retain(|id, _| self.peers.contains_key(id));
        if !stale_ids.is_empty() {
            // A code must stop resolving once the device that announced it is gone.
            self.short_code_tickets
                .retain(|_, ticket| !stale_ids.contains(&ticket.profile.device_id));
        }
        stale_ids
    }

    /// Returns all currently visible peers sorted with favorites and trusted devices pinned first.
    pub fn sorted_peers(&self) -> Vec<DiscoveredDevice> {
        let mut list: Vec<DiscoveredDevice> = self.peers.values().cloned().collect();
        list.sort_by(|a, b| {
            b.is_favorite
                .cmp(&a.is_favorite)
                .then_with(|| {
                    let rank_a = matches!(a.trust_level, TrustLevel::MyDevice | TrustLevel::Trusted);
                    let rank_b = matches!(b.trust_level, TrustLevel::MyDevice | TrustLevel::Trusted);
                    rank_b.cmp(&rank_a)
                })
                .then_with(|| a.profile.display_name.cmp(&b.profile.display_name))
        });
        list
    }

    pub fn get_peer(&self, device_id: &str) -> Option<&DiscoveredDevice> {
        self.peers.get(device_id)
    }

    /// Registers a manual connection ticket (for QR scan or 6-character code entry).
    ///
    /// Short codes arrive in unauthenticated-by-content beacons: any device may claim any code.
    /// To keep a later announcer from redirecting a code that is already in use, a live ticket
    /// held by one device is never replaced by a different device. Malformed codes are ignored
    /// and the table is bounded so a beacon flood cannot grow it without limit.
    pub fn register_manual_ticket(&mut self, ticket: ManualConnectTicket, now_unix_ms: u64) {
        if !Self::is_short_pairing_code(&ticket.short_code) {
            return;
        }
        let key = ticket.short_code.to_uppercase();
        if let Some(existing) = self.short_code_tickets.get(&key) {
            let held_by_other_live_device = existing.profile.device_id != ticket.profile.device_id
                && existing.expires_at_unix_ms > now_unix_ms
                && self.peers.contains_key(&existing.profile.device_id);
            if held_by_other_live_device {
                return;
            }
        } else if self.short_code_tickets.len() >= MAX_SHORT_CODE_TICKETS {
            self.short_code_tickets
                .retain(|_, t| t.expires_at_unix_ms > now_unix_ms);
            if self.short_code_tickets.len() >= MAX_SHORT_CODE_TICKETS {
                return;
            }
        }
        // A device announces a single code: forget any earlier one it held so a rotated code
        // stops resolving (and stops reserving that code against other devices).
        let device_id = ticket.profile.device_id.clone();
        self.short_code_tickets
            .retain(|code, held| *code == key || held.profile.device_id != device_id);
        self.short_code_tickets.insert(key, ticket);
    }

    /// Returns `true` when `raw` looks like a 6-character device pairing code (e.g. `482-910` or `482910`).
    pub fn is_short_pairing_code(raw: &str) -> bool {
        let trimmed = raw.trim();
        if trimmed.is_empty()
            || trimmed.contains("://")
            || trimmed.contains(':')
            || trimmed.contains('.')
        {
            return false;
        }
        let mut count = 0usize;
        for ch in trimmed.chars() {
            if ch == '-' || ch.is_whitespace() {
                continue;
            }
            if !ch.is_ascii_alphanumeric() {
                return false;
            }
            count += 1;
        }
        count == 6
    }

    /// Resolves a manual pairing code, `nexsend://` URI, or `IP:Port` endpoint and adds the peer
    /// to the discovery registry.
    pub fn connect_by_short_code(
        &mut self,
        short_code: &str,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> CoreResult<DiscoveredDevice> {
        self.connect_by_short_code_checked(
            short_code,
            "",
            "",
            &[],
            0,
            trust_store,
            now_unix_ms,
        )
        .map(|(dev, _)| dev)
    }

    /// Resolves a manual pairing code, `nexsend://` URI, or `IP:Port` while blocking self-pairing
    /// against this device's own code, `DeviceId`, or listening `(local_ips, transfer_port)`.
    /// Returns `(device, maybe_tcp_probe_target)` when an unverified manual `IP:Port` placeholder needs TCP identity probing.
    #[allow(clippy::too_many_arguments, clippy::type_complexity)]
    pub fn connect_by_short_code_checked(
        &mut self,
        short_code: &str,
        local_device_id: &str,
        local_short_code: &str,
        local_ips: &[String],
        local_transfer_port: u16,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> CoreResult<(
        DiscoveredDevice,
        Option<(SocketAddr, String, Option<String>, bool)>,
    )> {
        let trimmed = short_code.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidPairingCode);
        }

        // 1. Parse `nexsend://...` URIs or Smart Dual-Purpose Web Share QRs (`http(s)://...#nexsend-pair=...`)
        if is_pairing_or_smart_qr_uri(trimmed) {
            let parsed = parse_pairing_uri(trimmed, now_unix_ms)?;
            if !local_device_id.is_empty()
                && parsed
                    .device_id
                    .as_deref()
                    .is_some_and(|id| id.eq_ignore_ascii_case(local_device_id))
            {
                return Err(self_pairing_error());
            }
            if !local_short_code.is_empty()
                && parsed.short_code.as_deref().is_some_and(|c| {
                    let norm_c = normalize_pairing_code(c);
                    !norm_c.is_empty() && norm_c == normalize_pairing_code(local_short_code)
                })
            {
                return Err(self_pairing_error());
            }
            if parsed.device_id.is_none()
                && is_self_endpoint(parsed.ip, parsed.port, local_ips, local_transfer_port)
            {
                return Err(self_pairing_error());
            }
            return self.connect_manual_endpoint_with_meta(
                parsed.ip,
                parsed.port,
                parsed.device_id,
                parsed.public_key_hex,
                parsed.display_name,
                parsed.platform,
                parsed.form_factor,
                false,
                trust_store,
                now_unix_ms,
            );
        }

        // 2. Reject own 6-digit pairing code immediately before checking tickets
        let compact_upper = normalize_pairing_code(trimmed);
        if Self::is_short_pairing_code(trimmed)
            && !local_short_code.is_empty()
            && compact_upper == normalize_pairing_code(local_short_code)
        {
            return Err(self_pairing_error());
        }

        // 3. Match registered short-code tickets (accepting with or without hyphens/spaces)
        let exact_upper = trimmed.to_ascii_uppercase();
        let matched_key = if self.short_code_tickets.contains_key(&exact_upper) {
            Some(exact_upper)
        } else {
            self.short_code_tickets
                .keys()
                .find(|k| normalize_pairing_code(k) == compact_upper)
                .cloned()
        };

        if let Some(key) = matched_key {
            let ticket = self
                .short_code_tickets
                .get(&key)
                .cloned()
                .ok_or(CoreError::InvalidPairingCode)?;
            if now_unix_ms > ticket.expires_at_unix_ms {
                self.short_code_tickets.remove(&key);
                return Err(CoreError::InvalidPairingCode);
            }
            if !local_device_id.is_empty()
                && ticket.profile.device_id.eq_ignore_ascii_case(local_device_id)
            {
                self.short_code_tickets.remove(&key);
                return Err(self_pairing_error());
            }
            let dev = self
                .record_peer_observation(
                    ticket.profile.clone(),
                    DiscoveryMethod::ManualCodeOrQr,
                    ticket.endpoints,
                    trust_store,
                    now_unix_ms,
                )
                .ok_or(CoreError::DeviceBlocked {
                    device_id: ticket.profile.device_id,
                })?;
            return Ok((dev, None));
        }

        // 4. Direct `IP:Port` or bare `IpAddr` fallback (insert unverified placeholder without polluting TrustStore)
        if let Ok(sock) = trimmed.parse::<SocketAddr>() {
            if sock.port() == 0 {
                return Err(CoreError::InvalidPairingCode);
            }
            if is_self_endpoint(sock.ip(), sock.port(), local_ips, local_transfer_port) {
                return Err(self_pairing_error());
            }
            return self.connect_manual_endpoint_with_meta(
                sock.ip(),
                sock.port(),
                None,
                None,
                None,
                DevicePlatform::Linux,
                DeviceFormFactor::Desktop,
                false,
                trust_store,
                now_unix_ms,
            );
        }
        if let Ok(ip) = trimmed
            .trim_start_matches('[')
            .trim_end_matches(']')
            .parse::<IpAddr>()
        {
            if is_self_endpoint(ip, DEFAULT_TRANSFER_PORT, local_ips, local_transfer_port) {
                return Err(self_pairing_error());
            }
            return self.connect_manual_endpoint_with_meta(
                ip,
                DEFAULT_TRANSFER_PORT,
                None,
                None,
                None,
                DevicePlatform::Linux,
                DeviceFormFactor::Desktop,
                false,
                trust_store,
                now_unix_ms,
            );
        }

        Err(CoreError::InvalidPairingCode)
    }

    /// Inserts an unverified manual `IP:Port` placeholder into `nearby_devices` without polluting
    /// `TrustStore` with synthetic Ed25519 keys, returning `(device, target_addr, placeholder_id)`.
    pub fn insert_unverified_manual_placeholder(
        &mut self,
        ip: IpAddr,
        port: u16,
        alias: Option<String>,
        is_favorite: bool,
        now_unix_ms: u64,
    ) -> (DiscoveredDevice, SocketAddr, String) {
        let sock = SocketAddr::new(ip, port);
        let ep_addr = sock.to_string();
        let placeholder_id = format!("PENDING-{ep_addr}");
        let display = alias
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| format!("Peer ({ep_addr})"));
        let mut methods = HashSet::new();
        methods.insert(DiscoveryMethod::ManualCodeOrQr);
        let ep = TransportEndpoint {
            kind: TransportKind::Lan,
            address: ep_addr,
            rtt_ms: Some(3),
        };
        let dev = DiscoveredDevice {
            profile: DeviceProfile {
                device_id: placeholder_id.clone(),
                display_name: display,
                avatar_icon: "radar_teal".to_string(),
                form_factor: DeviceFormFactor::Desktop,
                platform: DevicePlatform::Linux,
                public_key_hex: String::new(),
            },
            trust_level: TrustLevel::Unknown,
            is_favorite,
            discovery_methods: methods,
            endpoints: vec![ep],
            best_transport: Some(TransportKind::Lan),
            connection_quality_label: TransportKind::Lan.plain_status_description(false),
            last_seen_unix_ms: now_unix_ms,
            protocol_kind: PeerProtocolKind::NexSend,
            protocol_label: None,
            capabilities: crate::protocol_adapter::ProtocolCapabilities::for_protocol(
                PeerProtocolKind::NexSend,
            ),
        };
        self.peers.insert(placeholder_id.clone(), dev.clone());
        (dev, sock, placeholder_id)
    }

    #[allow(clippy::too_many_arguments, clippy::type_complexity)]
    fn connect_manual_endpoint_with_meta(
        &mut self,
        ip: IpAddr,
        port: u16,
        peer_id: Option<String>,
        public_key_hex: Option<String>,
        name: Option<String>,
        platform: DevicePlatform,
        form_factor: DeviceFormFactor,
        is_favorite: bool,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> CoreResult<(
        DiscoveredDevice,
        Option<(SocketAddr, String, Option<String>, bool)>,
    )> {
        let sock = SocketAddr::new(ip, port);
        let ep_addr = sock.to_string();

        match (peer_id, public_key_hex) {
            (Some(id), Some(pk)) => {
                let pub_vec = hex::decode(&pk).map_err(|_| CoreError::InvalidPairingCode)?;
                let pub_arr: [u8; 32] =
                    pub_vec.try_into().map_err(|_| CoreError::InvalidPairingCode)?;
                if derive_device_id(&pub_arr) != id {
                    return Err(CoreError::InvalidPairingCode);
                }
                let display = name
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| format!("Peer ({ep_addr})"));
                let profile = DeviceProfile {
                    device_id: id.clone(),
                    display_name: display,
                    avatar_icon: "radar_teal".to_string(),
                    form_factor,
                    platform,
                    public_key_hex: pk,
                };
                let mut dev = self
                    .record_peer_observation(
                        profile,
                        DiscoveryMethod::ManualCodeOrQr,
                        vec![TransportEndpoint {
                            kind: TransportKind::Lan,
                            address: ep_addr,
                            rtt_ms: Some(3),
                        }],
                        trust_store,
                        now_unix_ms,
                    )
                    .ok_or(CoreError::DeviceBlocked { device_id: id.clone() })?;
                if is_favorite {
                    let _ = trust_store.set_favorite(&id, true);
                    dev.is_favorite = true;
                    if let Some(existing) = self.peers.get_mut(&id) {
                        existing.is_favorite = true;
                    }
                }
                Ok((dev, None))
            }
            _ => {
                let clean_alias = name.filter(|s| !s.trim().is_empty());
                let (dev, target_sock, placeholder_id) = self.insert_unverified_manual_placeholder(
                    ip,
                    port,
                    clean_alias.clone(),
                    is_favorite,
                    now_unix_ms,
                );
                Ok((dev, Some((target_sock, placeholder_id, clean_alias, is_favorite))))
            }
        }
    }
}

/// Normalizes a human pairing code by stripping spaces/hyphens and uppercasing ASCII alphanumerics.
pub fn normalize_pairing_code(raw: &str) -> String {
    raw.chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_uppercase())
        .collect()
}

/// Parsed fields of a `nexsend://pair?...` QR / link URI.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedPairingUri {
    pub ip: IpAddr,
    pub port: u16,
    pub device_id: Option<String>,
    pub public_key_hex: Option<String>,
    pub display_name: Option<String>,
    pub short_code: Option<String>,
    pub platform: DevicePlatform,
    pub form_factor: DeviceFormFactor,
}

/// Parses a `nexsend://pair?...`, `nexsend://<ip>:<port>?...`, or Smart Dual-Purpose Web Share QR
/// (`http://<ip>:<port>/#nexsend-pair=<percent_encoded_pairing_uri>`) URI, preserving `pf` (`DevicePlatform`)
/// and `ff` (`DeviceFormFactor`) with full backwards compatibility when omitted.
pub fn parse_pairing_uri(uri: &str, now_unix_ms: u64) -> CoreResult<ParsedPairingUri> {
    let trimmed = uri.trim();
    if let Some(embedded) = extract_smart_qr_pairing_uri(trimmed) {
        return parse_nexsend_scheme_uri(&embedded, now_unix_ms);
    }
    parse_nexsend_scheme_uri(trimmed, now_unix_ms)
}

fn is_pairing_or_smart_qr_uri(trimmed: &str) -> bool {
    if trimmed.starts_with("nexsend://") || trimmed.starts_with("NEXSEND://") {
        return true;
    }
    extract_smart_qr_pairing_uri(trimmed).is_some()
}

fn extract_smart_qr_pairing_uri(trimmed: &str) -> Option<String> {
    let is_http = trimmed.starts_with("http://")
        || trimmed.starts_with("HTTP://")
        || trimmed.starts_with("https://")
        || trimmed.starts_with("HTTPS://");
    if !is_http {
        return None;
    }
    let (_, fragment) = trimmed.split_once('#')?;
    for part in fragment.split('&') {
        let Some((k, v)) = part.split_once('=') else {
            continue;
        };
        if k.trim().eq_ignore_ascii_case("nexsend-pair") {
            let v_trim = v.trim();
            if v_trim.is_empty() {
                return None;
            }
            if v_trim.starts_with("nexsend://") || v_trim.starts_with("NEXSEND://") {
                return Some(v_trim.to_string());
            }
            let decoded = percent_decode_raw(v_trim);
            if decoded.starts_with("nexsend://") || decoded.starts_with("NEXSEND://") {
                return Some(decoded);
            }
            return None;
        }
    }
    None
}

fn parse_nexsend_scheme_uri(uri: &str, now_unix_ms: u64) -> CoreResult<ParsedPairingUri> {
    let trimmed = uri.trim();
    let after_scheme = trimmed
        .strip_prefix("nexsend://")
        .or_else(|| trimmed.strip_prefix("NEXSEND://"))
        .ok_or(CoreError::InvalidPairingCode)?;

    let (authority_and_path, query) = match after_scheme.split_once('?') {
        Some((a, q)) => (a, Some(q)),
        None => (after_scheme, None),
    };
    let authority = authority_and_path.trim_end_matches('/');

    let mut ip_param: Option<String> = None;
    let mut port_param: Option<u16> = None;
    let mut id_param: Option<String> = None;
    let mut pk_param: Option<String> = None;
    let mut name_param: Option<String> = None;
    let mut code_param: Option<String> = None;
    let mut exp_param: Option<u64> = None;
    let mut pf_param: Option<DevicePlatform> = None;
    let mut ff_param: Option<DeviceFormFactor> = None;

    if let Some(q) = query {
        for pair in q.split('&') {
            let Some((k, v)) = pair.split_once('=') else {
                continue;
            };
            let decoded_v = percent_decode_lossy(v);
            match k.trim().to_ascii_lowercase().as_str() {
                "ip" | "host" => ip_param = Some(decoded_v),
                "port" => {
                    if let Ok(p) = decoded_v.parse::<u16>() {
                        port_param = Some(p);
                    }
                }
                "id" => id_param = Some(decoded_v),
                "pk" | "pub" => pk_param = Some(decoded_v),
                "name" | "alias" => name_param = Some(decoded_v),
                "code" => code_param = Some(decoded_v),
                "pf" | "platform" => pf_param = DevicePlatform::from_uri_slug(&decoded_v),
                "ff" | "form_factor" | "formfactor" => {
                    ff_param = DeviceFormFactor::from_uri_slug(&decoded_v)
                }
                "exp" | "expires" => {
                    if let Ok(ts) = decoded_v.parse::<u64>() {
                        exp_param = Some(ts);
                    }
                }
                _ => {}
            }
        }
    }

    if let Some(exp_ms) = exp_param {
        if now_unix_ms > exp_ms {
            return Err(CoreError::InvalidConfiguration {
                reason: "This pairing QR code has expired. Generate a fresh QR code on the other device.".to_string(),
            });
        }
    }

    // Handle both `nexsend://pair?ip=...&port=...` and `nexsend://192.168.1.5:53319?id=...`
    if !authority.is_empty() && !authority.eq_ignore_ascii_case("pair") {
        if let Ok(sock) = authority.parse::<SocketAddr>() {
            if ip_param.is_none() {
                ip_param = Some(sock.ip().to_string());
            }
            if port_param.is_none() {
                port_param = Some(sock.port());
            }
        } else if let Ok(ip) = authority
            .trim_start_matches('[')
            .trim_end_matches(']')
            .parse::<IpAddr>()
        {
            if ip_param.is_none() {
                ip_param = Some(ip.to_string());
            }
        }
    }

    let ip_str = ip_param.ok_or(CoreError::InvalidPairingCode)?;
    let parsed_ip: IpAddr = ip_str
        .trim_start_matches('[')
        .trim_end_matches(']')
        .parse()
        .map_err(|_| CoreError::InvalidPairingCode)?;
    let port = port_param.unwrap_or(DEFAULT_TRANSFER_PORT);
    if port == 0 {
        return Err(CoreError::InvalidPairingCode);
    }

    let platform = pf_param.unwrap_or(DevicePlatform::Linux);
    let form_factor = ff_param.unwrap_or_else(|| {
        if let Some(pf) = pf_param {
            pf.default_form_factor()
        } else {
            DeviceFormFactor::Desktop
        }
    });

    Ok(ParsedPairingUri {
        ip: parsed_ip,
        port,
        device_id: id_param,
        public_key_hex: pk_param,
        display_name: name_param,
        short_code: code_param,
        platform,
        form_factor,
    })
}

pub(crate) fn is_self_endpoint(
    target_ip: IpAddr,
    target_port: u16,
    local_ips: &[String],
    local_transfer_port: u16,
) -> bool {
    if local_transfer_port == 0 || target_port != local_transfer_port {
        return false;
    }
    if target_ip.is_loopback() {
        return true;
    }
    local_ips
        .iter()
        .any(|lip| lip.parse::<IpAddr>().ok() == Some(target_ip))
}

pub(crate) fn self_pairing_error() -> CoreError {
    CoreError::ActionUnavailable {
        message: "Cannot pair with this device itself.".to_string(),
    }
}

fn percent_decode_raw(input: &str) -> String {
    let mut bytes = Vec::with_capacity(input.len());
    let raw = input.as_bytes();
    let mut i = 0usize;
    while i < raw.len() {
        if raw[i] == b'%' && i + 2 < raw.len() {
            if let (Some(hi), Some(lo)) = (hex_nibble(raw[i + 1]), hex_nibble(raw[i + 2])) {
                bytes.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        bytes.push(raw[i]);
        i += 1;
    }
    String::from_utf8_lossy(&bytes).into_owned()
}

fn percent_decode_lossy(input: &str) -> String {
    let mut bytes = Vec::with_capacity(input.len());
    let raw = input.as_bytes();
    let mut i = 0usize;
    while i < raw.len() {
        match raw[i] {
            b'+' => {
                bytes.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < raw.len() => {
                if let (Some(hi), Some(lo)) = (hex_nibble(raw[i + 1]), hex_nibble(raw[i + 2])) {
                    bytes.push((hi << 4) | lo);
                    i += 3;
                } else {
                    bytes.push(raw[i]);
                    i += 1;
                }
            }
            b => {
                bytes.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&bytes).into_owned()
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

