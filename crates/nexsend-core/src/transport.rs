//! Transport ranking, capability negotiation, connection upgrade policy, and plain-language status.

use crate::error::{CoreError, CoreResult};
use serde::{Deserialize, Serialize};
use std::collections::HashSet;

/// Supported transport types in NexSend (Section 5).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum TransportKind {
    /// Same Wi-Fi / LAN / Ethernet (QUIC / TLS 1.3).
    Lan,
    /// Wi-Fi Direct peer-to-peer high-speed link.
    WifiDirect,
    /// Direct Hotspot created by one of the peers.
    Hotspot,
    /// End-to-end encrypted Internet Relay / NAT traversal (opt-in).
    Relay,
    /// Bluetooth Classic / BLE fallback & wake-up channel.
    Bluetooth,
}

impl TransportKind {
    /// Preference score used by the Transport Manager to select the fastest transport automatically.
    pub const fn speed_rank(self) -> u8 {
        match self {
            Self::Lan => 100,
            Self::WifiDirect => 90,
            Self::Hotspot => 85,
            Self::Relay => 40,
            Self::Bluetooth => 15,
        }
    }

    /// Optimal chunk size in bytes for this transport.
    pub const fn recommended_chunk_bytes(self) -> u32 {
        match self {
            Self::Lan | Self::WifiDirect => 1024 * 1024, // 1 MiB
            Self::Hotspot => 512 * 1024,                 // 512 KiB
            Self::Relay => 256 * 1024,                   // 256 KiB
            Self::Bluetooth => 32 * 1024,                // 32 KiB
        }
    }

    /// Recommended number of parallel data streams to saturate link bandwidth.
    pub const fn recommended_parallel_streams(self) -> u8 {
        match self {
            Self::Lan => 4,
            Self::WifiDirect => 4,
            Self::Hotspot => 2,
            Self::Relay => 2,
            Self::Bluetooth => 1,
        }
    }

    /// Simple, non-jargon description for the user interface (Section 5 & Section 12).
    pub fn plain_status_description(self, upgrading: bool) -> String {
        match (self, upgrading) {
            (Self::Lan, _) => "Connected over local Wi-Fi / LAN — very fast".to_string(),
            (Self::WifiDirect, _) => "Connected over Wi-Fi Direct — very fast".to_string(),
            (Self::Hotspot, _) => "Connected over NexSend Hotspot — fast".to_string(),
            (Self::Relay, _) => {
                "Connected over encrypted Internet Relay — speed depends on internet".to_string()
            }
            (Self::Bluetooth, true) => {
                "Using Bluetooth — slow, switching to a faster Wi-Fi connection...".to_string()
            }
            (Self::Bluetooth, false) => {
                "Using Bluetooth — slower transfer (turn on Wi-Fi or Hotspot for high speed)"
                    .to_string()
            }
        }
    }
}

/// Concrete reachable address for a specific transport.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TransportEndpoint {
    pub kind: TransportKind,
    /// IP:port, BLE MAC/UUID, or Relay Room ID.
    pub address: String,
    /// Estimated round-trip latency in milliseconds, if measured.
    pub rtt_ms: Option<u32>,
}

/// Manages transport preferences and automatic selection/upgrade logic.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TransportManager {
    pub enabled_transports: HashSet<TransportKind>,
}

impl Default for TransportManager {
    fn default() -> Self {
        let mut enabled = HashSet::new();
        enabled.insert(TransportKind::Lan);
        enabled.insert(TransportKind::WifiDirect);
        enabled.insert(TransportKind::Hotspot);
        enabled.insert(TransportKind::Bluetooth);
        // Internet Relay is strictly opt-in (off by default per Section 5 & 8).
        Self {
            enabled_transports: enabled,
        }
    }
}

impl TransportManager {
    /// Picks the fastest mutually enabled transport endpoint from a peer's advertised candidates.
    pub fn select_best_endpoint<'a>(
        &self,
        candidates: &'a [TransportEndpoint],
    ) -> CoreResult<&'a TransportEndpoint> {
        candidates
            .iter()
            .filter(|ep| self.enabled_transports.contains(&ep.kind))
            .max_by(|a, b| {
                a.kind.speed_rank().cmp(&b.kind.speed_rank()).then_with(|| {
                    let rtt_a = a.rtt_ms.unwrap_or(u32::MAX);
                    let rtt_b = b.rtt_ms.unwrap_or(u32::MAX);
                    rtt_b.cmp(&rtt_a) // lower RTT wins ties
                })
            })
            .ok_or(CoreError::NoTransportAvailable)
    }

    /// Determines if a newly discovered endpoint is strictly faster than the active transport
    /// and therefore warrants a seamless mid-transfer connection upgrade.
    pub fn should_upgrade<'a>(
        &self,
        current: TransportKind,
        new_candidates: &'a [TransportEndpoint],
    ) -> Option<&'a TransportEndpoint> {
        let best = self.select_best_endpoint(new_candidates).ok()?;
        if best.kind.speed_rank() > current.speed_rank() {
            Some(best)
        } else {
            None
        }
    }
}

