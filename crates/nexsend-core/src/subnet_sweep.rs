//! Asking the addresses of the local networks one by one, for routers that drop broadcasts.
//!
//! Only private address ranges are asked, the nearest addresses first, slowly enough that a router
//! does not take it for an attack, and never two rounds at a time.

use std::collections::HashSet;
use std::net::Ipv4Addr;
use std::sync::Mutex;
use std::time::Duration;

/// Most addresses asked in one round.
pub(crate) const FULL_SWEEP_HOSTS: usize = 1_024;
/// Addresses asked when the same network is asked again.
pub(crate) const REPEATED_SWEEP_HOSTS: usize = 254;
/// 15 addresses every 100 ms: a common home network of 254 addresses takes under two seconds.
pub(crate) const SWEEP_BATCH: usize = 15;
pub(crate) const SWEEP_PAUSE: Duration = Duration::from_millis(100);

/// A network to ask, given by one address in it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct SweepNetwork {
    pub(crate) around: Ipv4Addr,
    pub(crate) mask: Ipv4Addr,
    pub(crate) gateway: Option<Ipv4Addr>,
}

impl SweepNetwork {
    /// First and last address a device can have.
    fn host_range(&self) -> (u32, u32) {
        let mask = u32::from(self.mask);
        let is_contiguous = mask.leading_ones() + mask.trailing_zeros() == 32;
        // A mask that leaves no room for other devices tells nothing about the network.
        let mask = if is_contiguous && (1..=30).contains(&mask.leading_ones()) {
            mask
        } else {
            u32::from(Ipv4Addr::new(255, 255, 255, 0))
        };
        let network = u32::from(self.around) & mask;
        (network + 1, (network | !mask) - 1)
    }

    /// The gateway, then every other address of the network by its distance from `around`.
    fn hosts(&self) -> impl Iterator<Item = Ipv4Addr> {
        let (first, last) = self.host_range();
        let around = u32::from(self.around);
        let furthest = last.saturating_sub(around).max(around.saturating_sub(first));
        // Routers usually have the first address of a network.
        [self.gateway.map_or(first, u32::from)]
            .into_iter()
            .chain((1..=furthest).flat_map(move |distance| {
                [around.checked_add(distance), around.checked_sub(distance)]
                    .into_iter()
                    .flatten()
            }))
            .filter(move |host| (first..=last).contains(host))
            .map(Ipv4Addr::from)
    }

    fn contains(&self, ip: Ipv4Addr) -> bool {
        let (first, last) = self.host_range();
        (first..=last).contains(&u32::from(ip))
    }
}

/// Whether `ip` may be asked: it is on a private network, never on the internet.
pub(crate) fn is_sweepable(ip: Ipv4Addr) -> bool {
    ip.is_private() || ip.is_loopback()
}

/// The addresses to ask, at most `limit`: `known` ones first, then the networks in turn, so a
/// large network does not keep a small one waiting.
pub(crate) fn sweep_targets(
    networks: &[SweepNetwork],
    known: &[Ipv4Addr],
    own: &[Ipv4Addr],
    limit: usize,
) -> Vec<Ipv4Addr> {
    let networks: Vec<SweepNetwork> =
        networks.iter().copied().filter(|network| is_sweepable(network.around)).collect();
    let mut seen: HashSet<Ipv4Addr> = own.iter().copied().collect();
    let mut targets = Vec::new();
    for &ip in known {
        if targets.len() < limit
            && is_sweepable(ip)
            && networks.iter().any(|network| network.contains(ip))
            && seen.insert(ip)
        {
            targets.push(ip);
        }
    }
    let mut queues: Vec<_> = networks.iter().map(|network| network.hosts()).collect();
    while targets.len() < limit && !queues.is_empty() {
        queues.retain_mut(|hosts| {
            let next = hosts.find(|ip| is_sweepable(*ip) && !seen.contains(ip));
            if let Some(ip) = next.filter(|_| targets.len() < limit) {
                seen.insert(ip);
                targets.push(ip);
            }
            next.is_some()
        });
    }
    targets
}

/// Who asked for a round. A later variant takes over from an earlier one.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub(crate) enum SweepKind {
    Automatic,
    UserScan,
    /// Someone waits for the device that shows a pairing code.
    CodeLookup,
}

/// Lets one round run at a time.
#[derive(Debug, Default)]
pub(crate) struct SweepGate {
    state: Mutex<GateState>,
}

#[derive(Debug, Default)]
struct GateState {
    turn: u64,
    /// The round under way and the network it was started on.
    running: Option<(SweepKind, u64)>,
    closed: bool,
}

impl SweepGate {
    fn state(&self) -> std::sync::MutexGuard<'_, GateState> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Starts a round and ends a less important one or one for a network this device has left.
    /// `None` while a round runs that does the job.
    pub(crate) fn begin(&self, kind: SweepKind, network: u64) -> Option<SweepTurn<'_>> {
        let mut state = self.state();
        if state.closed {
            return None;
        }
        if let Some((running, its_network)) = state.running {
            // Two codes are two different questions, so the newer lookup replaces the older one.
            if its_network == network
                && (kind < running || (kind == running && kind != SweepKind::CodeLookup))
            {
                return None;
            }
        }
        state.turn += 1;
        state.running = Some((kind, network));
        Some(SweepTurn { gate: self, turn: state.turn })
    }

    /// Ends the round that runs now, if any, and lets no other one start.
    pub(crate) fn close(&self) {
        let mut state = self.state();
        state.turn += 1;
        state.running = None;
        state.closed = true;
    }
}

pub(crate) struct SweepTurn<'a> {
    gate: &'a SweepGate,
    turn: u64,
}

impl SweepTurn<'_> {
    /// Whether this round may go on.
    pub(crate) fn is_current(&self) -> bool {
        self.gate.state().turn == self.turn
    }
}

impl Drop for SweepTurn<'_> {
    fn drop(&mut self) {
        let mut state = self.gate.state();
        if state.turn == self.turn {
            state.running = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ip(text: &str) -> Ipv4Addr {
        text.parse().unwrap()
    }

    fn network(around: &str, mask: &str) -> SweepNetwork {
        SweepNetwork { around: ip(around), mask: ip(mask), gateway: None }
    }

    #[test]
    fn a_home_network_is_asked_completely_and_nearest_first() {
        let own = ip("192.168.1.20");
        let home = network("192.168.1.20", "255.255.255.0");
        let targets = sweep_targets(&[home], &[], &[own], FULL_SWEEP_HOSTS);
        assert_eq!(targets[..4], ["192.168.1.1", "192.168.1.21", "192.168.1.19", "192.168.1.22"].map(ip));
        assert_eq!(targets.len(), 253, "every address but this device's own");
        let unique: HashSet<_> = targets.iter().collect();
        assert_eq!(unique.len(), targets.len());
        for wrong in ["192.168.1.0", "192.168.1.255", "192.168.1.20", "192.168.2.1"] {
            assert!(!targets.contains(&ip(wrong)), "{wrong}");
        }
    }

    #[test]
    fn the_real_size_of_the_network_counts() {
        let small = network("192.168.1.130", "255.255.255.240");
        let targets = sweep_targets(&[small], &[], &[small.around], FULL_SWEEP_HOSTS);
        assert_eq!(targets.len(), 13);
        assert!(targets.iter().all(|t| (129..=142).contains(&t.octets()[3])));

        let two_blocks = network("10.0.4.10", "255.255.254.0");
        let targets = sweep_targets(&[two_blocks], &[], &[two_blocks.around], FULL_SWEEP_HOSTS);
        assert_eq!(targets.len(), 509);
        assert!(targets.contains(&ip("10.0.5.254")) && targets.contains(&ip("10.0.4.255")));

        let office = network("10.20.30.40", "255.0.0.0");
        let targets = sweep_targets(&[office], &[], &[office.around], FULL_SWEEP_HOSTS);
        assert_eq!(targets.len(), FULL_SWEEP_HOSTS);
        assert_eq!(targets[..2], ["10.0.0.1", "10.20.30.41"].map(ip));
        assert!(targets[1..].iter().all(|t| u32::from(*t).abs_diff(u32::from(office.around)) <= 512));

        for useless in ["255.255.255.255", "0.0.0.0", "255.255.255.254", "255.0.255.0"] {
            let targets =
                sweep_targets(&[network("192.168.1.20", useless)], &[], &[], FULL_SWEEP_HOSTS);
            assert!(targets.iter().all(|t| t.octets()[..3] == [192, 168, 1]), "{useless}");
            assert!(targets.len() >= 253, "{useless}");
        }
    }

    #[test]
    fn public_addresses_are_never_asked() {
        for around in ["8.8.8.8", "203.0.113.7", "100.64.0.5", "169.254.3.4", "172.32.0.1"] {
            let targets = sweep_targets(
                &[network(around, "255.255.255.0")],
                &[ip("8.8.4.4")],
                &[],
                FULL_SWEEP_HOSTS,
            );
            assert!(targets.is_empty(), "{around}");
        }
        // A mask larger than the private range around the address.
        let wide = network("192.168.0.5", "255.0.0.0");
        let targets = sweep_targets(&[wide], &[ip("192.1.1.1")], &[], FULL_SWEEP_HOSTS);
        assert!(targets.iter().all(|t| t.is_private()));
    }

    #[test]
    fn known_devices_and_the_gateway_come_first_and_networks_take_turns() {
        let office = SweepNetwork {
            gateway: Some(ip("10.0.200.254")),
            ..network("10.0.1.1", "255.255.0.0")
        };
        let hotspot = network("192.168.43.1", "255.255.255.0");
        let known = ["10.0.77.7", "172.16.0.9"].map(ip);
        let own = [office.around, hotspot.around];
        let targets = sweep_targets(&[office, hotspot], &known, &own, REPEATED_SWEEP_HOSTS);
        assert_eq!(
            targets[..5],
            ["10.0.77.7", "10.0.200.254", "192.168.43.2", "10.0.1.2", "192.168.43.3"].map(ip)
        );
        assert_eq!(targets.len(), REPEATED_SWEEP_HOSTS);
        assert_eq!(targets.iter().filter(|t| t.octets()[0] == 192).count(), 126);
    }

    #[test]
    fn one_round_at_a_time_and_a_waiting_person_goes_first() {
        let gate = SweepGate::default();
        let begin = |kind| gate.begin(kind, 1);
        let automatic = begin(SweepKind::Automatic).unwrap();
        assert!(begin(SweepKind::Automatic).is_none());
        let scan = begin(SweepKind::UserScan).unwrap();
        assert!(!automatic.is_current() && scan.is_current());
        drop(automatic);
        assert!(begin(SweepKind::UserScan).is_none(), "the scan still runs");
        let first_code = begin(SweepKind::CodeLookup).unwrap();
        let second_code = begin(SweepKind::CodeLookup).unwrap();
        assert!(!scan.is_current() && !first_code.is_current());
        assert!(begin(SweepKind::UserScan).is_none());

        let next = gate.begin(SweepKind::Automatic, 2).expect("this is another network");
        assert!(!second_code.is_current());
        drop(second_code);
        assert!(next.is_current(), "an ended round does not end the next one");
        drop(next);
        let last = gate.begin(SweepKind::Automatic, 2).unwrap();
        gate.close();
        assert!(!last.is_current());
        assert!(gate.begin(SweepKind::CodeLookup, 3).is_none(), "NexSend has stopped");
    }
}
