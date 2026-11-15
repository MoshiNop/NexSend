//! Multi-method device discovery, visibility timers, VPN/interface filtering, and QR/code pairing.

use crate::crypto::{TrustLevel, TrustStore};
use crate::error::{CoreError, CoreResult};
use crate::identity::{
    derive_device_id, DeviceFormFactor, DeviceId, DevicePlatform, DeviceProfile,
    LocalDeviceIdentity,
};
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

/// Stale device timeout in milliseconds (devices silent longer than 6s are pruned).
pub const STALE_DEVICE_TIMEOUT_MS: u64 = 6_000;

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

/// Filters out loopback, down, VPN, and virtual tunnel interfaces so discovery never leaks
/// onto a public VPN or container bridge.
pub fn is_safe_local_interface(iface: &NetworkInterfaceInfo) -> bool {
    if !iface.is_up || iface.is_loopback || iface.is_vpn_or_tunnel {
        return false;
    }

    let lower = iface.name.to_ascii_lowercase();
    let blocked_prefixes = [
        "tun",
        "tap",
        "wg",
        "utun",
        "tailscale",
        "zerotier",
        "proton",
        "nordlynx",
        "docker",
        "veth",
        "virbr",
        "br-",
        "vmnet",
        "vboxnet",
    ];
    if blocked_prefixes.iter().any(|p| lower.starts_with(p) || lower.contains(p)) {
        return false;
    }

    // Reject link-local 169.254.x.x auto-configuration addresses when evaluating primary LAN interfaces.
    if iface.ip_address.starts_with("169.254.") || iface.ip_address.starts_with("127.") {
        return false;
    }

    true
}

/// Representation of a nearby NexSend device surfaced to the UI.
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
}

/// Payload encoded inside a manual QR code or short pairing ticket when multicast discovery is blocked.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ManualConnectTicket {
    pub profile: DeviceProfile,
    pub endpoints: Vec<TransportEndpoint>,
    pub short_code: String,
    pub expires_at_unix_ms: u64,
}

/// Manages visibility state, temporary 10-minute timer, and the live table of nearby devices.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiscoveryRegistry {
    base_visibility: VisibilityMode,
    temporary_everyone_until_ms: Option<u64>,
    peers: HashMap<DeviceId, DiscoveredDevice>,
    short_code_tickets: HashMap<String, ManualConnectTicket>,
}

impl Default for DiscoveryRegistry {
    fn default() -> Self {
        Self {
            base_visibility: VisibilityMode::Everyone,
            temporary_everyone_until_ms: None,
            peers: HashMap::new(),
            short_code_tickets: HashMap::new(),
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

    /// Enables "Everyone nearby for 10 minutes", automatically reverting to `ContactsOnly` afterward.
    pub fn enable_everyone_for_ten_minutes(&mut self, now_unix_ms: u64) {
        self.base_visibility = VisibilityMode::ContactsOnly;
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

    /// Records or updates a discovered peer, computing its best transport and UI quality label.
    pub fn record_peer_observation(
        &mut self,
        profile: DeviceProfile,
        method: DiscoveryMethod,
        endpoints: Vec<TransportEndpoint>,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> Option<DiscoveredDevice> {
        if trust_store.is_blocked(&profile.device_id) {
            return None;
        }

        let trust_rec = trust_store.upsert_peer(profile.clone(), now_unix_ms);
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
            });

        entry.profile = profile;
        entry.trust_level = trust_level;
        entry.is_favorite = is_favorite;
        entry.discovery_methods.insert(method);
        for ep in endpoints {
            if !entry.endpoints.contains(&ep) {
                entry.endpoints.push(ep);
            }
        }
        entry.endpoints.sort_by_key(|b| std::cmp::Reverse(b.kind.speed_rank()));
        entry.best_transport = entry.endpoints.first().map(|ep| ep.kind);
        entry.connection_quality_label = match entry.best_transport {
            Some(kind) => kind.plain_status_description(false),
            None => "Nearby — negotiating connection".to_string(),
        };
        entry.last_seen_unix_ms = now_unix_ms;

        Some(entry.clone())
    }

    /// Removes a peer immediately (e.g., when it broadcasts a `Goodbye` packet or gets blocked).
    pub fn remove_peer(&mut self, device_id: &str) -> Option<DiscoveredDevice> {
        self.peers.remove(device_id)
    }

    /// Evicts stale peers that have not sent a heartbeat within `STALE_DEVICE_TIMEOUT_MS`.
    /// Returns the list of evicted device IDs so the core can emit `DeviceLost` events.
    pub fn prune_stale_peers(&mut self, now_unix_ms: u64) -> Vec<DeviceId> {
        let cutoff = now_unix_ms.saturating_sub(STALE_DEVICE_TIMEOUT_MS);
        let stale_ids: Vec<DeviceId> = self
            .peers
            .iter()
            .filter_map(|(id, dev)| {
                if dev.last_seen_unix_ms < cutoff {
                    Some(id.clone())
                } else {
                    None
                }
            })
            .collect();

        for id in &stale_ids {
            self.peers.remove(id);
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
    pub fn register_manual_ticket(&mut self, ticket: ManualConnectTicket) {
        self.short_code_tickets
            .insert(ticket.short_code.to_uppercase(), ticket);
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
        let trimmed = short_code.trim();
        if trimmed.is_empty() {
            return Err(CoreError::InvalidPairingCode);
        }

        // 1. Parse `nexsend://...` URIs (`nexsend://pair?ip=...&port=...` or `nexsend://ip:port?id=...`)
        if let Some(rest) = trimmed
            .strip_prefix("nexsend://")
            .or_else(|| trimmed.strip_prefix("NEXSEND://"))
        {
            return self.connect_by_pairing_uri(rest, trust_store, now_unix_ms);
        }

        // 2. Match registered short-code tickets (accepting with or without hyphens/spaces)
        let compact_upper: String = trimmed
            .chars()
            .filter(|c| c.is_ascii_alphanumeric())
            .collect::<String>()
            .to_ascii_uppercase();
        let exact_upper = trimmed.to_ascii_uppercase();
        let matched_key = if self.short_code_tickets.contains_key(&exact_upper) {
            Some(exact_upper)
        } else {
            self.short_code_tickets
                .keys()
                .find(|k| {
                    k.chars()
                        .filter(|c| c.is_ascii_alphanumeric())
                        .collect::<String>()
                        .eq_ignore_ascii_case(&compact_upper)
                })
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
            return self
                .record_peer_observation(
                    ticket.profile.clone(),
                    DiscoveryMethod::ManualCodeOrQr,
                    ticket.endpoints,
                    trust_store,
                    now_unix_ms,
                )
                .ok_or(CoreError::DeviceBlocked {
                    device_id: ticket.profile.device_id,
                });
        }

        // 3. Direct `IP:Port` or bare `IpAddr` fallback
        if let Ok(sock) = trimmed.parse::<SocketAddr>() {
            return self.connect_manual_endpoint(
                &sock.ip().to_string(),
                sock.port(),
                None,
                None,
                None,
                trust_store,
                now_unix_ms,
            );
        }
        if let Ok(ip) = trimmed
            .trim_start_matches('[')
            .trim_end_matches(']')
            .parse::<IpAddr>()
        {
            return self.connect_manual_endpoint(
                &ip.to_string(),
                DEFAULT_TRANSFER_PORT,
                None,
                None,
                None,
                trust_store,
                now_unix_ms,
            );
        }

        Err(CoreError::InvalidPairingCode)
    }

    fn connect_by_pairing_uri(
        &mut self,
        after_scheme: &str,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> CoreResult<DiscoveredDevice> {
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
                    _ => {}
                }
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

        self.connect_manual_endpoint(
            &parsed_ip.to_string(),
            port,
            id_param,
            pk_param,
            name_param,
            trust_store,
            now_unix_ms,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn connect_manual_endpoint(
        &mut self,
        ip: &str,
        port: u16,
        peer_id: Option<String>,
        public_key_hex: Option<String>,
        name: Option<String>,
        trust_store: &mut TrustStore,
        now_unix_ms: u64,
    ) -> CoreResult<DiscoveredDevice> {
        let ep_addr = if ip.contains(':') {
            format!("[{ip}]:{port}")
        } else {
            format!("{ip}:{port}")
        };
        let display = name
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| format!("Peer ({ep_addr})"));

        let profile = match (peer_id, public_key_hex) {
            (Some(id), Some(pk)) => {
                let pub_vec = hex::decode(&pk).map_err(|_| CoreError::InvalidPairingCode)?;
                let pub_arr: [u8; 32] =
                    pub_vec.try_into().map_err(|_| CoreError::InvalidPairingCode)?;
                if derive_device_id(&pub_arr) != id {
                    return Err(CoreError::InvalidPairingCode);
                }
                DeviceProfile {
                    device_id: id,
                    display_name: display,
                    avatar_icon: "radar_teal".to_string(),
                    form_factor: DeviceFormFactor::Desktop,
                    platform: DevicePlatform::Linux,
                    public_key_hex: pk,
                }
            }
            _ => {
                LocalDeviceIdentity::generate(
                    &display,
                    "radar_teal",
                    DeviceFormFactor::Desktop,
                    DevicePlatform::Linux,
                )
                .profile
            }
        };

        let target_id = profile.device_id.clone();
        self.record_peer_observation(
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
        .ok_or(CoreError::DeviceBlocked {
            device_id: target_id,
        })
    }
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

