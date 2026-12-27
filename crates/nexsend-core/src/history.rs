//! Transfer history management with search, multi-facet filtering, and privacy mode.

use crate::transfer::{TransferContentKind, TransferDirection, TransferStatus};
use serde::{Deserialize, Serialize};

/// A completed, cancelled, or failed transfer entry recorded in History.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryEntry {
    pub transfer_id: String,
    pub peer_device_id: String,
    pub peer_display_name: String,
    pub direction: TransferDirection,
    pub primary_kind: TransferContentKind,
    pub file_names: Vec<String>,
    pub saved_paths: Vec<String>,
    pub total_bytes: u64,
    pub status: TransferStatus,
    pub timestamp_unix_ms: u64,
}

/// Filter criteria for querying transfer history from the UI.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryQuery {
    pub search_text: Option<String>,
    pub peer_device_id: Option<String>,
    pub direction: Option<TransferDirection>,
    pub content_kind: Option<TransferContentKind>,
    pub from_unix_ms: Option<u64>,
    pub to_unix_ms: Option<u64>,
}

/// How many past transfers are kept, sent and received together.
pub const MAX_HISTORY_ENTRIES: usize = 200;

/// Manages transfer history while respecting Privacy Mode (no-history mode).
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct HistoryStore {
    entries: Vec<HistoryEntry>,
}

impl HistoryStore {
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds the newest entry unless `privacy_no_history_mode` is active. The oldest entries
    /// beyond [`MAX_HISTORY_ENTRIES`] are dropped; the files they name are not touched.
    pub fn record(&mut self, entry: HistoryEntry, privacy_no_history_mode: bool) {
        if privacy_no_history_mode {
            return;
        }
        self.entries.insert(0, entry);
        self.drop_oldest_beyond_limit();
    }

    /// Shortens a history saved before there was a limit.
    pub fn drop_oldest_beyond_limit(&mut self) {
        self.entries.truncate(MAX_HISTORY_ENTRIES);
    }

    /// Returns `true` if `transfer_id` is already recorded in history.
    pub fn contains_transfer(&self, transfer_id: &str) -> bool {
        self.entries.iter().any(|e| e.transfer_id == transfer_id)
    }

    /// Deletes a specific entry from history by `transfer_id`.
    pub fn remove(&mut self, transfer_id: &str) -> bool {
        let len_before = self.entries.len();
        self.entries.retain(|e| e.transfer_id != transfer_id);
        self.entries.len() != len_before
    }

    /// Clears all history entries.
    pub fn clear(&mut self) {
        self.entries.clear();
    }

    /// Prunes entries older than `max_age_days`.
    pub fn prune_older_than(&mut self, max_age_days: u32, now_unix_ms: u64) {
        let max_age_ms = (max_age_days as u64) * 24 * 60 * 60 * 1_000;
        let cutoff = now_unix_ms.saturating_sub(max_age_ms);
        self.entries.retain(|e| e.timestamp_unix_ms >= cutoff);
    }

    /// Queries history entries with search and multi-facet filtering.
    pub fn query(&self, filter: &HistoryQuery) -> Vec<HistoryEntry> {
        let search_lower = filter
            .search_text
            .as_ref()
            .map(|s| s.trim().to_lowercase())
            .filter(|s| !s.is_empty());

        self.entries
            .iter()
            .filter(|entry| {
                if let Some(ref peer_id) = filter.peer_device_id {
                    if &entry.peer_device_id != peer_id {
                        return false;
                    }
                }
                if let Some(dir) = filter.direction {
                    if entry.direction != dir {
                        return false;
                    }
                }
                if let Some(kind) = filter.content_kind {
                    if entry.primary_kind != kind {
                        return false;
                    }
                }
                if let Some(from_ms) = filter.from_unix_ms {
                    if entry.timestamp_unix_ms < from_ms {
                        return false;
                    }
                }
                if let Some(to_ms) = filter.to_unix_ms {
                    if entry.timestamp_unix_ms > to_ms {
                        return false;
                    }
                }
                if let Some(ref needle) = search_lower {
                    let name_match = entry.peer_display_name.to_lowercase().contains(needle);
                    let file_match = entry
                        .file_names
                        .iter()
                        .any(|f| f.to_lowercase().contains(needle));
                    if !name_match && !file_match {
                        return false;
                    }
                }
                true
            })
            .cloned()
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(n: usize) -> HistoryEntry {
        HistoryEntry {
            transfer_id: format!("tx-{n}"),
            peer_device_id: "peer".to_string(),
            peer_display_name: "Peer".to_string(),
            direction: TransferDirection::Receiving,
            primary_kind: TransferContentKind::File,
            file_names: vec![format!("{n}.txt")],
            saved_paths: Vec::new(),
            total_bytes: 1,
            status: TransferStatus::Completed,
            timestamp_unix_ms: n as u64,
        }
    }

    #[test]
    fn keeps_only_the_newest_entries() {
        let mut store = HistoryStore::new();
        for n in 0..MAX_HISTORY_ENTRIES + 5 {
            store.record(entry(n), false);
        }
        let kept = store.query(&HistoryQuery::default());
        assert_eq!(kept.len(), MAX_HISTORY_ENTRIES);
        assert_eq!(
            kept[0].transfer_id,
            format!("tx-{}", MAX_HISTORY_ENTRIES + 4)
        );
        assert!(!store.contains_transfer("tx-4"));
        assert!(store.contains_transfer("tx-5"));
    }

    #[test]
    fn a_longer_saved_history_is_shortened() {
        let mut store = HistoryStore {
            entries: (0..MAX_HISTORY_ENTRIES + 50).rev().map(entry).collect(),
        };
        store.drop_oldest_beyond_limit();
        assert_eq!(store.entries.len(), MAX_HISTORY_ENTRIES);
        assert!(store.contains_transfer(&format!("tx-{}", MAX_HISTORY_ENTRIES + 49)));
        assert!(!store.contains_transfer("tx-49"));
    }
}
