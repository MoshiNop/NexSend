//! Live byte progress for Web Share uploads and downloads.
//!
//! Browser streams are not `TransferSession`s, so without this a host only learns about them once
//! they are over. A [`BrowserTransferMeter`] follows one HTTP stream and reports it as
//! [`CoreEvent::BrowserTransferProgress`], a few times per second at most.

use crate::boundary::CoreEvent;
use crate::engine::NexSendCore;
use crate::transfer::TransferDirection;
use serde::{Deserialize, Serialize};
use std::sync::{Arc, Mutex};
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

struct MeterState {
    progress: BrowserTransferProgress,
    last_emit: Option<Instant>,
    bytes_at_last_emit: u64,
}

/// Counts the bytes of one stream. Dropping it reports the stream as finished.
pub(crate) struct BrowserTransferMeter {
    core: NexSendCore,
    state: Mutex<MeterState>,
}

impl BrowserTransferMeter {
    pub(crate) fn start(core: &NexSendCore, progress: BrowserTransferProgress) -> Arc<Self> {
        let bytes_at_last_emit = progress.bytes_transferred;
        Arc::new(Self {
            core: core.clone(),
            state: Mutex::new(MeterState {
                progress,
                last_emit: None,
                bytes_at_last_emit,
            }),
        })
    }

    pub(crate) fn add(&self, bytes: u64) {
        let now = Instant::now();
        let mut state = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let total = state.progress.total_bytes;
        state.progress.bytes_transferred = state
            .progress
            .bytes_transferred
            .saturating_add(bytes)
            .min(total);
        if let Some(last) = state.last_emit {
            let elapsed = now.duration_since(last);
            if elapsed < EMIT_INTERVAL {
                return;
            }
            let moved = state.progress.bytes_transferred - state.bytes_at_last_emit;
            let current = (moved as f64 / elapsed.as_secs_f64()) as u64;
            let previous = state.progress.bytes_per_sec;
            state.progress.bytes_per_sec = if previous == 0 {
                current
            } else {
                (previous * 7 + current * 3) / 10
            };
        }
        state.last_emit = Some(now);
        state.bytes_at_last_emit = state.progress.bytes_transferred;
        self.core.emit_event(CoreEvent::BrowserTransferProgress {
            progress: state.progress.clone(),
        });
    }
}

impl Drop for BrowserTransferMeter {
    fn drop(&mut self) {
        let state = self.state.get_mut().unwrap_or_else(|e| e.into_inner());
        // Nothing was reported yet, so there is nothing to take back.
        if state.last_emit.is_none() {
            return;
        }
        state.progress.finished = true;
        self.core.emit_event(CoreEvent::BrowserTransferProgress {
            progress: state.progress.clone(),
        });
    }
}

#[cfg(test)]
mod tests {
    use super::BatchPosition;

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
