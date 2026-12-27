//! Self-service connection diagnostics, blocker detection, and privacy-scrubbed log export.

use crate::discovery::{is_machine_network_name, is_safe_local_interface, NetworkInterfaceInfo};
use crate::identity::DevicePlatform;
use serde::{Deserialize, Serialize};

/// Severity of a diagnostic check item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum DiagnosticSeverity {
    Healthy,
    /// Nothing is known to be wrong, but nothing proves that it works either.
    NotConfirmed,
    Warning,
    ActionRequired,
}

/// A single diagnostic finding with plain-language explanation and remediation hint.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiagnosticFinding {
    pub check_id: String,
    pub title: String,
    pub severity: DiagnosticSeverity,
    pub plain_explanation: String,
    pub suggested_fix: Option<String>,
}

/// What the app found out about this device. Whether other devices are heard is not part of it:
/// only the engine knows that.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiagnosticProbeInput {
    pub platform: DevicePlatform,
    pub interfaces: Vec<NetworkInterfaceInfo>,
    pub tcp_listener_reachable: bool,
    pub android_multicast_lock_held: bool,
    pub firewall_rule_installed: bool,
}

/// Full diagnostic report returned to the UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiagnosticReport {
    /// No problem was found. That alone does not prove that other devices can be reached.
    pub overall_healthy: bool,
    /// Another device was heard on this network a short time ago.
    #[serde(default)]
    pub others_heard: bool,
    pub findings: Vec<DiagnosticFinding>,
    pub privacy_scrubbed_log: String,
}

/// How a packet from another device proves that the network carries traffic between devices.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Evidence {
    /// A beacon that was sent to everyone.
    Announcement,
    /// An mDNS packet of any device, a printer for example.
    Mdns,
    /// A packet that does not say whether it was sent to everyone.
    Unclear,
    /// An answer sent to this device alone.
    DirectOnly,
    /// Another device opened a connection to this one.
    IncomingConnection,
}

const EVIDENCE_KINDS: usize = 5;
/// Shortest time between two notes of the same kind.
const EVIDENCE_REFRESH_MS: u64 = 5_000;
/// Shortest time between two looks at where packets of the same kind come from.
const EVIDENCE_CHECK_MS: u64 = 250;
/// Evidence older than this says nothing about the network as it is now.
const EVIDENCE_LIFETIME_MS: u64 = 10 * 60 * 1_000;
/// How long to wait for an announcement of a device that already answered directly.
const ANNOUNCEMENT_PATIENCE_MS: u64 = 35_000;

/// When packets of other devices arrived on the current network.
#[derive(Debug, Clone, Default)]
pub(crate) struct NetworkEvidence {
    network: u64,
    last_ms: [Option<u64>; EVIDENCE_KINDS],
    last_check_ms: [Option<u64>; EVIDENCE_KINDS],
    first_direct_ms: Option<u64>,
}

impl NetworkEvidence {
    /// What is known about `network`. Evidence from another one proves nothing.
    pub(crate) fn on_network(&self, network: u64) -> Self {
        if self.network == network {
            self.clone()
        } else {
            Self { network, ..Self::default() }
        }
    }

    /// Whether it is worth finding out where a packet of this kind came from.
    pub(crate) fn is_due(&mut self, evidence: Evidence, network: u64, now_unix_ms: u64) -> bool {
        if self.network != network {
            *self = self.on_network(network);
        }
        let is_over = |at: Option<u64>, limit_ms| {
            at.is_none_or(|at| now_unix_ms.abs_diff(at) >= limit_ms)
        };
        let kind = evidence as usize;
        let due = is_over(self.last_ms[kind], EVIDENCE_REFRESH_MS)
            && is_over(self.last_check_ms[kind], EVIDENCE_CHECK_MS);
        if due {
            self.last_check_ms[kind] = Some(now_unix_ms);
        }
        due
    }

    pub(crate) fn note(&mut self, evidence: Evidence, network: u64, now_unix_ms: u64) {
        *self = self.on_network(network);
        if evidence == Evidence::DirectOnly && self.age_ms(evidence, now_unix_ms).is_none() {
            self.first_direct_ms = Some(now_unix_ms);
        }
        self.last_ms[evidence as usize] = Some(now_unix_ms);
    }

    /// Time since the last packet of this kind, if that was not too long ago.
    fn age_ms(&self, evidence: Evidence, now_unix_ms: u64) -> Option<u64> {
        self.last_ms[evidence as usize]
            .map(|at| now_unix_ms.saturating_sub(at))
            .filter(|age| *age < EVIDENCE_LIFETIME_MS)
    }

    fn newest_age_ms(&self, kinds: &[Evidence], now_unix_ms: u64) -> Option<u64> {
        kinds.iter().filter_map(|kind| self.age_ms(*kind, now_unix_ms)).min()
    }
}

/// Whether other devices are heard on this network, and how.
fn reach_finding(evidence: &NetworkEvidence, now_unix_ms: u64) -> DiagnosticFinding {
    let check_id = "network.other_devices".to_string();
    let announced = [Evidence::Announcement, Evidence::Mdns];
    if let Some(age_ms) = evidence.newest_age_ms(&announced, now_unix_ms) {
        return DiagnosticFinding {
            check_id,
            title: "Other devices are heard".to_string(),
            severity: DiagnosticSeverity::Healthy,
            plain_explanation: format!(
                "The last announcement of another device arrived {} ago, so this network lets devices find each other.",
                plain_age(age_ms)
            ),
            suggested_fix: None,
        };
    }
    let direct = [Evidence::DirectOnly, Evidence::Unclear, Evidence::IncomingConnection];
    if let Some(age_ms) = evidence.newest_age_ms(&direct, now_unix_ms) {
        let waited_ms =
            evidence.first_direct_ms.map_or(0, |first| now_unix_ms.saturating_sub(first));
        if waited_ms >= ANNOUNCEMENT_PATIENCE_MS
            && evidence.age_ms(Evidence::DirectOnly, now_unix_ms).is_some()
            && evidence.age_ms(Evidence::Unclear, now_unix_ms).is_none()
        {
            return DiagnosticFinding {
                check_id,
                title: "The router seems to drop announcements".to_string(),
                severity: DiagnosticSeverity::Warning,
                plain_explanation:
                    "Other devices answer when NexSend asks them directly, but the announcements they send to everyone do not arrive. Sending works, finding a new device takes longer."
                        .to_string(),
                suggested_fix: Some(
                    "If a device does not appear, scan again or enter its pairing code."
                        .to_string(),
                ),
            };
        }
        return DiagnosticFinding {
            check_id,
            title: "Another device was reached".to_string(),
            severity: DiagnosticSeverity::Healthy,
            plain_explanation: format!(
                "The last packet of another device arrived {} ago.",
                plain_age(age_ms)
            ),
            suggested_fix: None,
        };
    }
    DiagnosticFinding {
        check_id,
        title: "No other device heard so far".to_string(),
        severity: DiagnosticSeverity::NotConfirmed,
        plain_explanation:
            "Nothing has arrived from another device on this network in the last 10 minutes, so it is not confirmed that devices can reach each other here. That is normal when no other device is on."
                .to_string(),
        suggested_fix: Some(
            "Open NexSend on another device on the same network and check again. If it still does not appear, a guest Wi-Fi or a router that keeps devices apart is one possible cause. A hotspot or Web Share works around that."
                .to_string(),
        ),
    }
}

fn plain_age(age_ms: u64) -> String {
    match age_ms / 1_000 {
        0 | 1 => "a second".to_string(),
        secs @ 2..=59 => format!("{secs} seconds"),
        secs @ 60..=119 => format!("a minute and {} seconds", secs - 60),
        secs => format!("{} minutes", secs / 60),
    }
}

/// Shown when a nearby device is refused only because its clock and ours disagree.
pub const CLOCK_SKEW_MESSAGE: &str =
    "A nearby device's clock is different. Check date and time on both devices.";

pub(crate) fn clock_skew_finding() -> DiagnosticFinding {
    DiagnosticFinding {
        check_id: "network.clock".to_string(),
        title: "A nearby device's clock is different".to_string(),
        severity: DiagnosticSeverity::ActionRequired,
        plain_explanation:
            "A device was heard whose time is more than two minutes off. It stays hidden, because a wrong time can also mean an old recording."
                .to_string(),
        suggested_fix: Some(
            "Check date and time on both devices, and turn on automatic time.".to_string(),
        ),
    }
}

/// Evaluates network and platform conditions to detect common discovery and transfer blockers.
///
/// `receiving` is false while the user has switched NexSend off.
pub(crate) fn analyze_diagnostics(
    probe: &DiagnosticProbeInput,
    evidence: &NetworkEvidence,
    receiving: bool,
    now_unix_ms: u64,
) -> DiagnosticReport {
    let mut findings = Vec::new();

    // 1. Check active LAN interfaces & VPN interference
    let active_lan_count = probe
        .interfaces
        .iter()
        .filter(|i| is_safe_local_interface(i))
        .count();
    let vpn_active = probe
        .interfaces
        .iter()
        .any(|i| i.is_up && i.is_vpn_or_tunnel && !is_machine_network_name(&i.name));
    let connected_from_outside =
        evidence.age_ms(Evidence::IncomingConnection, now_unix_ms).is_some();

    if active_lan_count == 0 {
        findings.push(DiagnosticFinding {
            check_id: "network.lan".to_string(),
            title: "No local Wi-Fi or Ethernet connection detected".to_string(),
            severity: DiagnosticSeverity::Warning,
            plain_explanation:
                "Your device is not connected to a Wi-Fi or Ethernet network right now."
                    .to_string(),
            suggested_fix: Some(
                "Join a Wi-Fi network, or tap 'Create Hotspot to Share' in NexSend for direct device-to-device sharing."
                    .to_string(),
            ),
        });
    } else {
        findings.push(DiagnosticFinding {
            check_id: "network.lan".to_string(),
            title: "Local network connection active".to_string(),
            severity: DiagnosticSeverity::Healthy,
            plain_explanation: format!(
                "{active_lan_count} local network interface(s) ready (VPN interfaces automatically excluded)."
            ),
            suggested_fix: None,
        });
    }

    if vpn_active {
        findings.push(DiagnosticFinding {
            check_id: "network.vpn".to_string(),
            title: "VPN detected".to_string(),
            severity: DiagnosticSeverity::Warning,
            plain_explanation:
                "A VPN is running. NexSend never leaks discovery onto your VPN, but some VPNs block local network traffic ('Block LAN' setting)."
                    .to_string(),
            suggested_fix: Some(
                "If nearby devices don't appear, enable 'Allow LAN traffic' in your VPN settings or use NexSend Hotspot / Wi-Fi Direct."
                    .to_string(),
            ),
        });
    }

    // 2. Android multicast power-saving check
    if probe.platform == DevicePlatform::Android && !probe.android_multicast_lock_held {
        findings.push(DiagnosticFinding {
            check_id: "android.multicast_lock".to_string(),
            title: "Android Wi-Fi power saving is filtering discovery".to_string(),
            severity: DiagnosticSeverity::ActionRequired,
            plain_explanation:
                "Android's Wi-Fi chip is dropping nearby device announcements to save battery."
                    .to_string(),
            suggested_fix: Some(
                "Grant Nearby Wi-Fi Devices permission in Android Settings or toggle Discovery off and back on in NexSend."
                    .to_string(),
            ),
        });
    }

    // 3. Desktop Firewall check
    if matches!(
        probe.platform,
        DevicePlatform::Windows | DevicePlatform::Linux | DevicePlatform::MacOs
    ) && !probe.firewall_rule_installed
        && !connected_from_outside
    {
        findings.push(DiagnosticFinding {
            check_id: "desktop.firewall".to_string(),
            title: "System firewall may block incoming connections".to_string(),
            severity: DiagnosticSeverity::ActionRequired,
            plain_explanation: format!(
                "{} Firewall does not let other devices reach NexSend on this network, so they cannot send files to it.",
                platform_label(probe.platform)
            ),
            suggested_fix: Some(
                "In the NexSend app, press 'Allow in firewall' on the Home screen, or run the command shown under Ports and firewall."
                    .to_string(),
            ),
        });
    }

    // 4. Is NexSend itself ready to receive?
    if !receiving {
        findings.push(DiagnosticFinding {
            check_id: "app.receiving".to_string(),
            title: "NexSend is switched off".to_string(),
            severity: DiagnosticSeverity::ActionRequired,
            plain_explanation:
                "While it is off, other devices neither see this one nor send files to it."
                    .to_string(),
            suggested_fix: Some("Switch NexSend on again.".to_string()),
        });
    } else if !probe.tcp_listener_reachable {
        findings.push(DiagnosticFinding {
            check_id: "app.receiving".to_string(),
            title: "NexSend cannot receive files right now".to_string(),
            severity: DiagnosticSeverity::ActionRequired,
            plain_explanation:
                "The port on which files arrive does not answer, not even on this device."
                    .to_string(),
            suggested_fix: Some(
                "Restart NexSend. If that does not help, choose another transfer port in the settings."
                    .to_string(),
            ),
        });
    } else if connected_from_outside {
        findings.push(DiagnosticFinding {
            check_id: "app.receiving".to_string(),
            title: "Other devices can connect".to_string(),
            severity: DiagnosticSeverity::Healthy,
            plain_explanation:
                "Another device opened a connection to this one within the last 10 minutes."
                    .to_string(),
            suggested_fix: None,
        });
    }

    // 5. Do other devices get through on this network?
    let mut others_heard = false;
    if active_lan_count > 0 && receiving {
        let finding = reach_finding(evidence, now_unix_ms);
        others_heard = finding.severity != DiagnosticSeverity::NotConfirmed;
        findings.push(finding);
    }

    let overall_healthy = !findings.iter().any(|f| {
        matches!(f.severity, DiagnosticSeverity::Warning | DiagnosticSeverity::ActionRequired)
    });

    let mut log_lines = Vec::new();
    log_lines.push("=== NexSend Privacy-Safe Diagnostic Report ===".to_string());
    log_lines.push(format!("Platform: {}", platform_label(probe.platform)));
    log_lines.push(format!(
        "Active LAN interfaces: {active_lan_count} (VPN active: {vpn_active})"
    ));
    log_lines.push(format!(
        "Probes: TCPListener={}, FirewallRule={}",
        probe.tcp_listener_reachable, probe.firewall_rule_installed
    ));
    let heard = |kind| evidence.age_ms(kind, now_unix_ms).map_or("never".to_string(), |age| format!("{}s ago", age / 1_000));
    log_lines.push(format!(
        "Heard from other devices: announcement={}, mDNS={}, unclear={}, answer={}, connection={}",
        heard(Evidence::Announcement),
        heard(Evidence::Mdns),
        heard(Evidence::Unclear),
        heard(Evidence::DirectOnly),
        heard(Evidence::IncomingConnection),
    ));
    for f in &findings {
        log_lines.push(format!(
            "[{}] {}: {}",
            severity_label(f.severity),
            f.check_id,
            f.title
        ));
    }
    log_lines.push(
        "(No file names, paths, or personal identifiers are included in this log.)".to_string(),
    );

    DiagnosticReport {
        overall_healthy,
        others_heard,
        findings,
        privacy_scrubbed_log: log_lines.join("\n"),
    }
}

fn platform_label(platform: DevicePlatform) -> &'static str {
    match platform {
        DevicePlatform::Android => "Android",
        DevicePlatform::Windows => "Windows",
        DevicePlatform::Linux => "Linux",
        DevicePlatform::MacOs => "macOS",
        DevicePlatform::Ios => "iOS",
        DevicePlatform::Browser => "Browser",
        DevicePlatform::ChromeOs => "ChromeOS",
    }
}

fn severity_label(severity: DiagnosticSeverity) -> &'static str {
    match severity {
        DiagnosticSeverity::Healthy => "Healthy",
        DiagnosticSeverity::NotConfirmed => "Not Confirmed",
        DiagnosticSeverity::Warning => "Warning",
        DiagnosticSeverity::ActionRequired => "Action Required",
    }
}

