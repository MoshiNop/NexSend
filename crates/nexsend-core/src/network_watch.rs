//! Noticing on a computer that it joined, left or switched a network.
//!
//! The operating system reports every change of an address. Joining a network causes several in a
//! row, so the addresses are read when the first report arrives and again once it has been quiet
//! for a moment. A slow check remains for changes that are not reported. The Android app has its
//! own source for this, `ConnectivityManager`, and does not use this module.

use crate::discovery::NetworkInterfaceInfo;
use crate::net_discovery::enumerate_os_network_interfaces;
use std::time::Duration;
use tokio::sync::mpsc;

/// How the watcher spaces its checks.
#[derive(Debug, Clone, Copy)]
struct Pace {
    /// Quiet time after which a series of reports counts as finished.
    quiet: Duration,
    /// Longest wait for that, for an adapter that never calms down.
    longest_series: Duration,
    /// Time between two checks without any report.
    recheck: Duration,
}

const WITH_REPORTS: Pace = Pace {
    quiet: Duration::from_secs(1),
    longest_series: Duration::from_secs(10),
    recheck: Duration::from_secs(60),
};

/// For a system that reports nothing.
const WITHOUT_REPORTS: Pace = Pace { recheck: Duration::from_secs(5), ..WITH_REPORTS };

/// Calls `on_change` with the addresses of this device, once at the start and then whenever they
/// changed. An empty list counts too. Ends when `on_change` returns `false`.
pub async fn watch_local_networks(
    on_change: impl FnMut(Vec<NetworkInterfaceInfo>) -> bool + Send,
) {
    // One waiting report is enough: it only says that it is time to look.
    let (report, reports) = mpsc::channel(1);
    let started = tokio::task::spawn_blocking(move || start_reports(report)).await;
    // Reports end when this is dropped.
    let source = started.ok().flatten();
    let pace = if source.is_some() { WITH_REPORTS } else { WITHOUT_REPORTS };
    let read = || async { tokio::task::spawn_blocking(enumerate_os_network_interfaces).await.ok() };
    follow_reports(reports, pace, read, on_change).await;
    let _ = tokio::task::spawn_blocking(move || drop(source)).await;
}

fn start_reports(report: mpsc::Sender<()>) -> Option<netwatcher::WatchHandle> {
    netwatcher::watch_interfaces_with_callback(move |_| {
        let _ = report.try_send(());
    })
    .inspect_err(|e| tracing::warn!("Network changes are not reported, checking instead: {e}"))
    .ok()
}

async fn follow_reports<F>(
    mut reports: mpsc::Receiver<()>,
    pace: Pace,
    read: impl Fn() -> F,
    mut on_change: impl FnMut(Vec<NetworkInterfaceInfo>) -> bool,
) where
    F: std::future::Future<Output = Option<Vec<NetworkInterfaceInfo>>>,
{
    let mut known = None;
    let mut can_report = true;
    loop {
        if !tell_if_changed(&mut known, read().await, &mut on_change) {
            return;
        }
        let reported = tokio::select! {
            report = reports.recv(), if can_report => {
                can_report = report.is_some();
                can_report
            }
            () = tokio::time::sleep(pace.recheck) => false,
        };
        if !reported {
            continue;
        }
        // Tell at once that the old address is gone; the loop reads again when all is quiet.
        if !tell_if_changed(&mut known, read().await, &mut on_change) {
            return;
        }
        let deadline = tokio::time::Instant::now() + pace.longest_series;
        while tokio::time::Instant::now() < deadline {
            match tokio::time::timeout(pace.quiet, reports.recv()).await {
                Ok(Some(())) => {}
                Ok(None) => {
                    can_report = false;
                    break;
                }
                Err(_) => break,
            }
        }
    }
}

fn tell_if_changed(
    known: &mut Option<Vec<NetworkInterfaceInfo>>,
    read: Option<Vec<NetworkInterfaceInfo>>,
    on_change: &mut impl FnMut(Vec<NetworkInterfaceInfo>) -> bool,
) -> bool {
    match read {
        Some(now) if known.as_ref() != Some(&now) => {
            *known = Some(now.clone());
            on_change(now)
        }
        _ => true,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{Arc, Mutex};

    const FAST: Pace = Pace {
        quiet: Duration::from_millis(80),
        longest_series: Duration::from_millis(400),
        recheck: Duration::from_secs(30),
    };

    fn network(ip: &str) -> Vec<NetworkInterfaceInfo> {
        vec![NetworkInterfaceInfo {
            name: "Wi-Fi".to_string(),
            ip_address: ip.to_string(),
            is_loopback: false,
            is_up: true,
            is_vpn_or_tunnel: false,
        }]
    }

    struct Watched {
        current: Arc<Mutex<Vec<NetworkInterfaceInfo>>>,
        told: Arc<Mutex<Vec<Vec<NetworkInterfaceInfo>>>>,
        reads: Arc<Mutex<usize>>,
        report: mpsc::Sender<()>,
    }

    impl Watched {
        fn start(pace: Pace) -> Self {
            let (report, reports) = mpsc::channel(1);
            let watched = Self {
                current: Arc::new(Mutex::new(network("192.168.1.5"))),
                told: Arc::default(),
                reads: Arc::default(),
                report,
            };
            let (current, told) = (watched.current.clone(), watched.told.clone());
            let reads = watched.reads.clone();
            tokio::spawn(async move {
                let read = || {
                    *reads.lock().unwrap() += 1;
                    let now = current.lock().unwrap().clone();
                    async move { Some(now) }
                };
                follow_reports(reports, pace, read, |now| {
                    told.lock().unwrap().push(now);
                    true
                })
                .await;
            });
            watched
        }

        async fn change_to(&self, now: Vec<NetworkInterfaceInfo>) {
            *self.current.lock().unwrap() = now;
            let _ = self.report.try_send(());
            tokio::time::sleep(Duration::from_millis(20)).await;
        }

        fn told(&self) -> Vec<Vec<NetworkInterfaceInfo>> {
            self.told.lock().unwrap().clone()
        }
    }

    #[tokio::test]
    async fn a_lost_network_is_told_at_once_and_the_new_one_when_it_is_ready() {
        let watched = Watched::start(FAST);
        tokio::time::sleep(Duration::from_millis(20)).await;
        assert_eq!(watched.told(), [network("192.168.1.5")]);

        watched.change_to(Vec::new()).await;
        assert_eq!(watched.told().len(), 2, "the old address must not stay");
        watched.change_to(network("169.254.7.7")).await;
        watched.change_to(network("192.168.1.5")).await;
        assert_eq!(watched.told().len(), 2, "still changing");
        tokio::time::sleep(Duration::from_millis(150)).await;
        let expected = [network("192.168.1.5"), Vec::new(), network("192.168.1.5")];
        assert_eq!(watched.told(), expected, "the same address on another network counts");
    }

    #[tokio::test]
    async fn reports_without_a_change_cause_little_work_and_no_news() {
        let watched = Watched::start(FAST);
        let started = tokio::time::Instant::now();
        for _ in 0..100 {
            let _ = watched.report.try_send(());
            tokio::time::sleep(Duration::from_millis(3)).await;
        }
        tokio::time::sleep(Duration::from_millis(200)).await;
        assert_eq!(watched.told().len(), 1);
        // Two reads for each series, however many reports it has.
        let series = started.elapsed().as_millis() / FAST.longest_series.as_millis() + 1;
        let reads = *watched.reads.lock().unwrap();
        assert!(reads as u128 <= 2 * series + 1, "{reads} reads in {series} series");
    }

    #[tokio::test]
    async fn changes_nobody_reports_are_found_by_checking() {
        let watched = Watched::start(Pace { recheck: Duration::from_millis(60), ..FAST });
        tokio::time::sleep(Duration::from_millis(20)).await;
        *watched.current.lock().unwrap() = Vec::new();
        tokio::time::sleep(Duration::from_millis(150)).await;
        assert_eq!(watched.told(), [network("192.168.1.5"), Vec::new()]);
    }

    #[tokio::test]
    async fn the_real_source_starts_and_stops() {
        let (told, mut news) = mpsc::unbounded_channel();
        let watching = watch_local_networks(move |now| {
            let _ = told.send(now);
            false
        });
        tokio::time::timeout(Duration::from_secs(10), watching).await.unwrap();
        assert!(news.recv().await.is_some());
    }
}
