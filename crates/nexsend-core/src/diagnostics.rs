//! Self-service connection diagnostics, blocker detection, and privacy-scrubbed log export.

use crate::discovery::NetworkInterfaceInfo;
use crate::identity::DevicePlatform;
use serde::{Deserialize, Serialize};

/// Severity of a diagnostic check item.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum DiagnosticSeverity {
    Healthy,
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

/// Runtime probes passed into the diagnostic analyzer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiagnosticProbeInput {
    pub platform: DevicePlatform,
    pub interfaces: Vec<NetworkInterfaceInfo>,
    pub multicast_receiving: bool,
    pub udp_broadcast_receiving: bool,
    pub tcp_listener_reachable: bool,
    pub android_multicast_lock_held: bool,
    pub firewall_rule_installed: bool,
}

/// Full diagnostic report returned to the UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DiagnosticReport {
    pub overall_healthy: bool,
    pub findings: Vec<DiagnosticFinding>,
    pub privacy_scrubbed_log: String,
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
pub fn analyze_diagnostics(probe: &DiagnosticProbeInput) -> DiagnosticReport {
    let mut findings = Vec::new();

    // 1. Check active LAN interfaces & VPN interference
    let active_lan_count = probe
        .interfaces
        .iter()
        .filter(|i| i.is_up && !i.is_loopback && !i.is_vpn_or_tunnel)
        .count();
    let vpn_active = probe
        .interfaces
        .iter()
        .any(|i| i.is_up && i.is_vpn_or_tunnel);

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

    // 4. AP / Client Isolation or Guest Wi-Fi detection
    if active_lan_count > 0
        && !probe.multicast_receiving
        && !probe.udp_broadcast_receiving
        && !probe.tcp_listener_reachable
    {
        findings.push(DiagnosticFinding {
            check_id: "router.ap_isolation".to_string(),
            title: "Wi-Fi router appears to have Client / Guest Isolation enabled".to_string(),
            severity: DiagnosticSeverity::ActionRequired,
            plain_explanation:
                "Your Wi-Fi network prevents connected devices from talking directly to each other (common on hotel, campus, or guest Wi-Fi)."
                    .to_string(),
            suggested_fix: Some(
                "Switch to 'Hotspot Mode' or 'Web Share' in NexSend to connect directly without the router."
                    .to_string(),
            ),
        });
    }

    let overall_healthy = findings
        .iter()
        .all(|f| f.severity == DiagnosticSeverity::Healthy);

    let mut log_lines = Vec::new();
    log_lines.push("=== NexSend Privacy-Safe Diagnostic Report ===".to_string());
    log_lines.push(format!("Platform: {}", platform_label(probe.platform)));
    log_lines.push(format!(
        "Active LAN interfaces: {active_lan_count} (VPN active: {vpn_active})"
    ));
    log_lines.push(format!(
        "Probes: mDNS={}, UDPBroadcast={}, TCPListener={}, FirewallRule={}",
        probe.multicast_receiving,
        probe.udp_broadcast_receiving,
        probe.tcp_listener_reachable,
        probe.firewall_rule_installed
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
        DiagnosticSeverity::Warning => "Warning",
        DiagnosticSeverity::ActionRequired => "Action Required",
    }
}

