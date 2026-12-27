//! Live byte progress for Web Share uploads and downloads.
//!
//! Browser streams are not `TransferSession`s, so without this a host only learns about them once
//! they are over. A [`BrowserTransferMeter`] follows one HTTP stream and reports it as
//! [`CoreEvent::BrowserTransferProgress`], a few times per second at most.

use crate::boundary::CoreEvent;
use crate::engine::NexSendCore;
use crate::transfer::TransferDirection;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

const EMIT_INTERVAL: Duration = Duration::from_millis(250);

/// Progress of one browser upload or download, seen from this device.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserTransferProgress {
    /// Stays the same for every file of one upload batch.
    pub transfer_id: String,
    pub visitor_label: String,
    pub direction: TransferDirection,
    pub file_name: String,
    /// 1-based position of `file_name` among `file_count` files.
    pub file_index: u32,
    pub file_count: u32,
    pub bytes_transferred: u64,
    pub total_bytes: u64,
    pub bytes_per_sec: u64,
    /// The stream ended, whether it was complete, cancelled or cut.
    pub finished: bool,
}

/// Position of a file inside an upload batch, as announced by the web page in
/// `X-NexSend-Batch: <index>/<count>/<bytes before this file>/<batch bytes>`.
///
/// It only shapes what is displayed; approval and size limits never depend on it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct BatchPosition {
    pub index: u32,
    pub count: u32,
    pub bytes_before: u64,
    pub bytes_total: u64,
}

impl BatchPosition {
    /// Returns `None` unless the numbers agree with each other and with `file_bytes`.
    pub(crate) fn parse(header: &str, file_bytes: u64) -> Option<Self> {
        let mut parts = header.trim().split('/');
        let position = Self {
            index: parts.next()?.parse().ok()?,
            count: parts.next()?.parse().ok()?,
            bytes_before: parts.next()?.parse().ok()?,
            bytes_total: parts.next()?.parse().ok()?,
        };
        let fits = position.bytes_before.checked_add(file_bytes)? <= position.bytes_total;
        (parts.next().is_none() && position.index >= 1 && position.index <= position.count && fits)
            .then_some(position)
    }
}

/// How long a split download may pause between two parts and still count as the same download.
const DOWNLOAD_GAP: Duration = Duration::from_secs(20);

/// Split downloads in progress, by visitor and file.
pub(crate) type BrowserDownloads = HashMap<String, Arc<Mutex<TransferState>>>;

/// One upload or download, which may arrive over several streams at once.
pub(crate) struct TransferState {
    progress: BrowserTransferProgress,
    /// Bytes each stream has moved, as `start..end` positions in the whole transfer.
    spans: Vec<(u64, u64)>,
    open_streams: usize,
    last_activity: Instant,
    last_emit: Option<Instant>,
    bytes_at_last_emit: u64,
}

impl TransferState {
    fn new(progress: BrowserTransferProgress) -> Self {
        Self {
            bytes_at_last_emit: progress.bytes_transferred,
            progress,
            spans: Vec::new(),
            open_streams: 0,
            last_activity: Instant::now(),
            last_emit: None,
        }
    }

    /// Bytes the other side has by now. Whatever comes before the first position any stream asked
    /// for was fetched earlier: that is how a browser resumes a download.
    fn bytes_present(&self) -> u64 {
        let mut spans = self.spans.clone();
        spans.sort_unstable();
        let mut present = spans.first().map_or(0, |(start, _)| *start);
        let mut reached = present;
        for (start, end) in spans {
            present += end.saturating_sub(start.max(reached));
            reached = reached.max(end);
        }
        present.min(self.progress.total_bytes)
    }
}

/// Counts the bytes of one stream. Dropping it reports the transfer as finished once no other
/// stream of the same transfer is open.
pub(crate) struct BrowserTransferMeter {
    core: NexSendCore,
    transfer: Arc<Mutex<TransferState>>,
    span: usize,
}

impl BrowserTransferMeter {
    /// Follows a transfer that consists of a single stream.
    pub(crate) fn start(core: &NexSendCore, progress: BrowserTransferProgress) -> Arc<Self> {
        let first_byte = progress.bytes_transferred;
        let transfer = Arc::new(Mutex::new(TransferState::new(progress)));
        Self::attach(core, transfer, first_byte)
    }

    /// Follows one part of a download. Browsers fetch large files in several parts at once, and
    /// those belong together: `key` names the visitor and the file, `progress` describes the whole
    /// file, and this part begins at `first_byte`.
    pub(crate) fn start_part(
        core: &NexSendCore,
        key: String,
        progress: BrowserTransferProgress,
        first_byte: u64,
    ) -> Arc<Self> {
        let mut downloads = core.browser_downloads();
        downloads.retain(|_, transfer| {
            let state = transfer.lock().unwrap_or_else(|e| e.into_inner());
            state.open_streams > 0
                || (state.last_activity.elapsed() < DOWNLOAD_GAP
                    && state.bytes_present() < state.progress.total_bytes)
        });
        let transfer = downloads
            .entry(key)
            .or_insert_with(|| Arc::new(Mutex::new(TransferState::new(progress))))
            .clone();
        // `downloads` stays locked until the stream is counted in.
        Self::attach(core, transfer, first_byte)
    }

    fn attach(
        core: &NexSendCore,
        transfer: Arc<Mutex<TransferState>>,
        first_byte: u64,
    ) -> Arc<Self> {
        let span = {
            let mut state = transfer.lock().unwrap_or_else(|e| e.into_inner());
            state.open_streams += 1;
            state.progress.finished = false;
            state.last_activity = Instant::now();
            state.spans.push((first_byte, first_byte));
            state.spans.len() - 1
        };
        Arc::new(Self {
            core: core.clone(),
            transfer,
            span,
        })
    }

    fn lock(&self) -> MutexGuard<'_, TransferState> {
        self.transfer.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub(crate) fn add(&self, bytes: u64) {
        let now = Instant::now();
        let mut state = self.lock();
        let end = &mut state.spans[self.span].1;
        *end = end.saturating_add(bytes);
        state.last_activity = now;
        if let Some(last) = state.last_emit {
            let elapsed = now.duration_since(last);
            if elapsed < EMIT_INTERVAL {
                return;
            }
            let present = state.bytes_present();
            let moved = present.saturating_sub(state.bytes_at_last_emit);
            let current = (moved as f64 / elapsed.as_secs_f64()) as u64;
            let previous = state.progress.bytes_per_sec;
            state.progress.bytes_per_sec = if previous == 0 {
                current
            } else {
                (previous * 7 + current * 3) / 10
            };
        }
        state.progress.bytes_transferred = state.bytes_present();
        state.last_emit = Some(now);
        state.bytes_at_last_emit = state.progress.bytes_transferred;
        let progress = state.progress.clone();
        drop(state);
        self.core
            .emit_event(CoreEvent::BrowserTransferProgress { progress });
    }
}

impl Drop for BrowserTransferMeter {
    fn drop(&mut self) {
        let mut state = self.lock();
        state.open_streams = state.open_streams.saturating_sub(1);
        state.last_activity = Instant::now();
        // Nothing was reported yet, so there is nothing to take back.
        if state.open_streams > 0 || state.last_emit.is_none() {
            return;
        }
        state.progress.bytes_transferred = state.bytes_present();
        state.bytes_at_last_emit = state.progress.bytes_transferred;
        state.progress.finished = true;
        let progress = state.progress.clone();
        drop(state);
        self.core
            .emit_event(CoreEvent::BrowserTransferProgress { progress });
    }
}

#[cfg(test)]
mod tests {
    use super::{BatchPosition, BrowserTransferMeter, BrowserTransferProgress};
    use crate::boundary::CoreEvent;
    use crate::engine::NexSendCore;
    use crate::identity::{DeviceFormFactor, DevicePlatform};
    use crate::settings::AppSettings;
    use crate::transfer::TransferDirection;
    use tokio::sync::broadcast::Receiver;

    fn whole_file(id: &str) -> BrowserTransferProgress {
        BrowserTransferProgress {
            transfer_id: id.to_string(),
            visitor_label: "Browser".to_string(),
            direction: TransferDirection::Sending,
            file_name: "film.mp4".to_string(),
            file_index: 1,
            file_count: 1,
            bytes_transferred: 0,
            total_bytes: 1_000,
            bytes_per_sec: 0,
            finished: false,
        }
    }

    fn core_with_events() -> (NexSendCore, Receiver<CoreEvent>) {
        let core = NexSendCore::new(
            AppSettings::default(),
            DeviceFormFactor::Phone,
            DevicePlatform::Android,
            "127.0.0.1",
            None,
        );
        let events = core.subscribe_events();
        (core, events)
    }

    fn reported(events: &mut Receiver<CoreEvent>) -> Vec<(String, u64, u64, bool)> {
        let mut seen = Vec::new();
        while let Ok(event) = events.try_recv() {
            if let CoreEvent::BrowserTransferProgress { progress: p } = event {
                seen.push((p.transfer_id, p.bytes_transferred, p.total_bytes, p.finished));
            }
        }
        seen
    }

    /// A browser that fetches a file in several parts at once is one download, whose total is the
    /// file and which ends when its last part does.
    #[test]
    fn parts_of_a_split_download_are_counted_together() {
        let (core, mut events) = core_with_events();
        let part = |id: &str, first| {
            BrowserTransferMeter::start_part(&core, "visitor/film".into(), whole_file(id), first)
        };
        let first = part("a", 0);
        first.add(100);
        let second = part("b", 500);
        second.add(500);
        first.add(300);
        drop(first);
        assert!(reported(&mut events).iter().all(|(_, _, _, finished)| !finished));

        // The missing middle part comes after a pause and overlaps what is already there.
        drop(second);
        assert_eq!(reported(&mut events), [("a".to_string(), 900, 1_000, true)]);
        let third = part("c", 300);
        third.add(200);
        drop(third);
        assert_eq!(
            reported(&mut events).last(),
            Some(&("a".to_string(), 1_000, 1_000, true))
        );

        // Fetching the complete file again is a new download.
        let again = part("d", 0);
        again.add(10);
        assert_eq!(reported(&mut events), [("d".to_string(), 10, 1_000, false)]);
    }

    #[test]
    fn a_resumed_download_counts_what_the_browser_already_had() {
        let (core, mut events) = core_with_events();
        let rest =
            BrowserTransferMeter::start_part(&core, "visitor/film".into(), whole_file("a"), 700);
        rest.add(100);
        assert_eq!(reported(&mut events), [("a".to_string(), 800, 1_000, false)]);
    }

    #[test]
    fn batch_position_accepts_only_numbers_that_agree() {
        assert_eq!(
            BatchPosition::parse("2/3/100/400", 50),
            Some(BatchPosition { index: 2, count: 3, bytes_before: 100, bytes_total: 400 })
        );
        for bad in [
            "", "1", "1/1/0", "0/3/0/50", "4/3/0/50", "1/1/0/49", "1/1/0/50/9", "a/1/0/50",
            "1/1/-1/50", "1/2/18446744073709551615/50",
        ] {
            assert_eq!(BatchPosition::parse(bad, 50), None, "{bad:?}");
        }
    }
}
