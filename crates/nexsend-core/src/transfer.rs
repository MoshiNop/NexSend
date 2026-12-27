//! Transfer engine logic: file/folder manifests, chunk resume bitmaps, smoothed speed/ETA,
//! path sanitization, executable detection, and conflict-safe filename resolution.

use crate::crypto::verify_blake3_hex;
use crate::error::{CoreError, CoreResult};
use crate::transport::TransportKind;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// Type of content being transferred.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TransferContentKind {
    File,
    FolderItem,
    Directory,
    PhotoOrVideo,
    TextOrLink,
    Clipboard,
}

/// Direction of a transfer relative to the local device.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TransferDirection {
    Sending,
    Receiving,
}

/// High-level lifecycle status of a transfer or individual file.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum TransferStatus {
    Queued,
    AwaitingReceiverApproval,
    InProgress,
    Paused,
    VerifyingIntegrity,
    Completed,
    Declined,
    Cancelled,
    Failed { user_reason: String },
}

/// Fine-grained status for an individual file inside a transfer session.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum TransferItemStatus {
    Waiting,
    Transferring,
    Verifying,
    Paused,
    Completed,
    Failed,
    Cancelled,
}

/// Real-time per-file progress state exposed to UI shells.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransferItemProgress {
    pub file_id: String,
    pub relative_path: String,
    pub bytes_transferred: u64,
    pub total_bytes: u64,
    pub percent_complete: f64,
    pub status: TransferItemStatus,
}

/// Metadata for a single item inside a transfer batch.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct TransferItemManifest {
    pub file_id: String,
    /// Relative path inside the transfer (preserves nested folder structure, e.g. `"Vacation/day1/img01.jpg"`).
    pub relative_path: String,
    pub size_bytes: u64,
    pub mime_type: String,
    pub content_kind: TransferContentKind,
    pub total_chunks: u32,
    pub full_file_blake3_hex: String,
    pub thumbnail_base64: Option<String>,
    pub is_executable_warning: bool,
    #[serde(default)]
    pub modified_unix_ms: Option<u64>,
}

/// Progress snapshot for an active or queued transfer session.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct TransferProgressSnapshot {
    pub transfer_id: String,
    pub peer_device_id: String,
    pub peer_display_name: String,
    pub direction: TransferDirection,
    pub status: TransferStatus,
    pub active_transport: TransportKind,
    pub transport_status_text: String,
    pub bytes_transferred: u64,
    pub total_bytes: u64,
    pub smoothed_bytes_per_sec: f64,
    pub estimated_remaining_secs: Option<u64>,
    pub files_completed: usize,
    pub total_files: usize,
    #[serde(default)]
    pub items: Vec<TransferItemProgress>,
    /// A code that the other device shows too, for the user to compare.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub verification_code: Option<String>,
}

/// Exponentially Weighted Moving Average (EWMA) speed and ETA calculator so UI numbers stay smooth.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SpeedEstimator {
    alpha: f64,
    smoothed_bps: f64,
    last_sample_ms: Option<u64>,
    last_bytes: u64,
}

impl Default for SpeedEstimator {
    fn default() -> Self {
        Self::new(0.25)
    }
}

impl SpeedEstimator {
    pub fn new(alpha: f64) -> Self {
        Self {
            alpha: alpha.clamp(0.05, 1.0),
            smoothed_bps: 0.0,
            last_sample_ms: None,
            last_bytes: 0,
        }
    }

    /// Feeds a new cumulative byte count at `now_unix_ms` and returns `(smoothed_bytes_per_sec, eta_secs)`.
    pub fn record_sample(
        &mut self,
        cumulative_bytes: u64,
        total_bytes: u64,
        now_unix_ms: u64,
    ) -> (f64, Option<u64>) {
        self.record_sample_with_active(cumulative_bytes, total_bytes, now_unix_ms, true)
    }

    /// Feeds cumulative progress while distinguishing active streaming from paused/idle UI polls
    /// so repeated `state_snapshot()` polls do not decay smoothed speed toward zero.
    pub fn record_sample_with_active(
        &mut self,
        cumulative_bytes: u64,
        total_bytes: u64,
        now_unix_ms: u64,
        is_active: bool,
    ) -> (f64, Option<u64>) {
        if !is_active {
            // Reset time baseline while paused/waiting so resuming does not average idle time.
            self.last_sample_ms = Some(now_unix_ms);
            self.last_bytes = cumulative_bytes;
            return (self.smoothed_bps, None);
        }

        match self.last_sample_ms {
            None => {
                self.last_sample_ms = Some(now_unix_ms);
                self.last_bytes = cumulative_bytes;
            }
            Some(prev_ms) => {
                if cumulative_bytes > self.last_bytes {
                    let dt_ms = now_unix_ms.saturating_sub(prev_ms).max(1);
                    let delta_bytes = (cumulative_bytes - self.last_bytes) as f64;
                    let instant_bps = (delta_bytes * 1000.0) / (dt_ms as f64);
                    if self.smoothed_bps <= 0.0 {
                        self.smoothed_bps = instant_bps;
                    } else {
                        self.smoothed_bps =
                            self.alpha * instant_bps + (1.0 - self.alpha) * self.smoothed_bps;
                    }
                    self.last_sample_ms = Some(now_unix_ms);
                    self.last_bytes = cumulative_bytes;
                } else if cumulative_bytes < self.last_bytes {
                    self.last_sample_ms = Some(now_unix_ms);
                    self.last_bytes = cumulative_bytes;
                }
                // When cumulative_bytes == self.last_bytes during an active transfer, leave
                // `last_sample_ms` and `smoothed_bps` intact so UI polling preserves accurate rate.
            }
        }

        let remaining_bytes = total_bytes.saturating_sub(cumulative_bytes);
        let eta = if self.smoothed_bps > 1.0 && remaining_bytes > 0 {
            Some((remaining_bytes as f64 / self.smoothed_bps).ceil() as u64)
        } else if remaining_bytes == 0 {
            Some(0)
        } else {
            None
        };

        (self.smoothed_bps, eta)
    }
}

/// Active state of a multi-file transfer with chunk-level resume tracking.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TransferSession {
    pub transfer_id: String,
    pub peer_device_id: String,
    pub peer_display_name: String,
    pub direction: TransferDirection,
    pub status: TransferStatus,
    pub active_transport: TransportKind,
    pub items: Vec<TransferItemManifest>,
    pub total_bytes: u64,
    pub chunk_size_bytes: u32,
    /// Maps `file_id` -> set of verified chunk indices (`0..total_chunks`).
    pub verified_chunks: BTreeMap<String, BTreeSet<u32>>,
    pub paused_files: BTreeSet<String>,
    pub speed_estimator: SpeedEstimator,
    #[serde(default)]
    pub live_bytes_by_file: BTreeMap<String, u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub override_save_dir: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accepted_file_ids: Option<Vec<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub verification_code: Option<String>,
}

impl TransferSession {
    pub fn new(
        transfer_id: impl Into<String>,
        peer_device_id: impl Into<String>,
        peer_display_name: impl Into<String>,
        direction: TransferDirection,
        active_transport: TransportKind,
        items: Vec<TransferItemManifest>,
    ) -> Self {
        Self::new_with_chunk_size(
            transfer_id,
            peer_device_id,
            peer_display_name,
            direction,
            active_transport,
            items,
            active_transport.recommended_chunk_bytes(),
        )
    }

    pub fn new_with_chunk_size(
        transfer_id: impl Into<String>,
        peer_device_id: impl Into<String>,
        peer_display_name: impl Into<String>,
        direction: TransferDirection,
        active_transport: TransportKind,
        items: Vec<TransferItemManifest>,
        chunk_size_bytes: u32,
    ) -> Self {
        // Sizes can be peer-declared; a plain `sum()` would overflow (and panic in debug builds).
        let total_bytes = items
            .iter()
            .fold(0u64, |acc, i| acc.saturating_add(i.size_bytes));
        let effective_chunk = chunk_size_bytes.max(1);
        let mut verified_chunks = BTreeMap::new();
        for item in &items {
            verified_chunks.insert(item.file_id.clone(), BTreeSet::new());
        }

        Self {
            transfer_id: transfer_id.into(),
            peer_device_id: peer_device_id.into(),
            peer_display_name: peer_display_name.into(),
            direction,
            status: TransferStatus::AwaitingReceiverApproval,
            active_transport,
            items,
            total_bytes,
            chunk_size_bytes: effective_chunk,
            verified_chunks,
            paused_files: BTreeSet::new(),
            speed_estimator: SpeedEstimator::default(),
            live_bytes_by_file: BTreeMap::new(),
            override_save_dir: None,
            accepted_file_ids: None,
            verification_code: None,
        }
    }

    /// Updates stream-level byte progress for protocols (LocalSend, PairDrop) that transfer byte streams
    /// rather than discrete BLAKE3-verified fixed chunks.
    pub fn set_live_bytes(&mut self, file_id: &str, transferred_bytes: u64) {
        let cap = self
            .items
            .iter()
            .find(|i| i.file_id == file_id)
            .map(|i| i.size_bytes)
            .unwrap_or(transferred_bytes);
        let entry = self
            .live_bytes_by_file
            .entry(file_id.to_string())
            .or_insert(0);
        *entry = (*entry).max(transferred_bytes.min(cap));
    }

    /// Marks an incoming chunk whose BLAKE3 digest was already verified by the caller.
    pub fn mark_preverified_chunk(&mut self, file_id: &str, chunk_index: u32) {
        let set = self
            .verified_chunks
            .entry(file_id.to_string())
            .or_default();
        set.insert(chunk_index);

        if self.is_all_chunks_verified() {
            self.status = TransferStatus::Completed;
        }
    }

    /// Verifies and records an incoming or acknowledged chunk.
    pub fn verify_and_mark_chunk(
        &mut self,
        file_id: &str,
        chunk_index: u32,
        chunk_bytes: &[u8],
        expected_blake3_hex: &str,
    ) -> CoreResult<()> {
        if !verify_blake3_hex(chunk_bytes, expected_blake3_hex) {
            return Err(CoreError::ChunkIntegrityMismatch {
                file_id: file_id.to_string(),
                chunk_index,
            });
        }
        let set = self
            .verified_chunks
            .entry(file_id.to_string())
            .or_default();
        set.insert(chunk_index);

        if self.is_all_chunks_verified() {
            self.status = TransferStatus::Completed;
        }
        Ok(())
    }

    /// Restores pre-verified chunk indices from a persistent `ResumeJournal` bitmap.
    pub fn restore_verified_chunks(&mut self, bitmap: &BTreeMap<String, Vec<u32>>) {
        for (file_id, indices) in bitmap {
            let set = self.verified_chunks.entry(file_id.clone()).or_default();
            for &idx in indices {
                set.insert(idx);
            }
        }
        if self.is_all_chunks_verified() {
            self.status = TransferStatus::Completed;
        }
    }

    /// Exports the resume map (`file_id -> Vec<u32>`) so an interrupted transfer can resume
    /// from the exact unverified chunks without re-sending already verified data.
    pub fn export_resume_bitmap(&self) -> BTreeMap<String, Vec<u32>> {
        self.verified_chunks
            .iter()
            .map(|(file_id, indices)| (file_id.clone(), indices.iter().copied().collect()))
            .collect()
    }

    /// Returns missing chunk indices for a specific file so the sender only transmits what is left.
    pub fn missing_chunks_for_file(&self, file_id: &str) -> Vec<u32> {
        let Some(manifest) = self.items.iter().find(|i| i.file_id == file_id) else {
            return Vec::new();
        };
        let done = self.verified_chunks.get(file_id);
        (0..manifest.total_chunks)
            .filter(|idx| done.is_none_or(|set| !set.contains(idx)))
            .collect()
    }

    /// Computes total verified or streamed bytes across all items in the session.
    pub fn bytes_transferred(&self) -> u64 {
        let mut sum = 0u64;
        for item in &self.items {
            let done_count = self
                .verified_chunks
                .get(&item.file_id)
                .map_or(0, |s| s.len() as u32);
            let live_bytes = self
                .live_bytes_by_file
                .get(&item.file_id)
                .copied()
                .unwrap_or(0)
                .min(item.size_bytes);
            if done_count >= item.total_chunks {
                sum += item.size_bytes;
            } else {
                let approx = (done_count as u64) * (self.chunk_size_bytes as u64);
                sum += approx.max(live_bytes).min(item.size_bytes);
            }
        }
        sum
    }

    pub fn files_completed(&self) -> usize {
        self.items
            .iter()
            .filter(|item| {
                self.verified_chunks
                    .get(&item.file_id)
                    .is_some_and(|s| s.len() as u32 >= item.total_chunks)
            })
            .count()
    }

    pub fn is_all_chunks_verified(&self) -> bool {
        self.files_completed() == self.items.len()
    }

    /// Produces a live UI progress snapshot at `now_unix_ms`.
    pub fn snapshot(&mut self, now_unix_ms: u64) -> TransferProgressSnapshot {
        let transferred = self.bytes_transferred();
        let is_active = matches!(
            self.status,
            TransferStatus::InProgress | TransferStatus::VerifyingIntegrity
        );
        let (bps, eta) = self.speed_estimator.record_sample_with_active(
            transferred,
            self.total_bytes,
            now_unix_ms,
            is_active,
        );

        let mut item_progress = Vec::with_capacity(self.items.len());
        let mut active_item_assigned = false;
        let session_completed = self.status == TransferStatus::Completed;
        let session_cancelled = matches!(
            self.status,
            TransferStatus::Cancelled | TransferStatus::Declined
        );
        let session_failed = matches!(self.status, TransferStatus::Failed { .. });
        let session_paused = self.status == TransferStatus::Paused;
        let session_verifying = self.status == TransferStatus::VerifyingIntegrity;
        let session_in_progress = self.status == TransferStatus::InProgress;

        for item in &self.items {
            let done_chunks = self
                .verified_chunks
                .get(&item.file_id)
                .map_or(0, |s| s.len() as u32);
            let live_bytes = self
                .live_bytes_by_file
                .get(&item.file_id)
                .copied()
                .unwrap_or(0)
                .min(item.size_bytes);
            let is_item_done = session_completed
                || (item.total_chunks > 0 && done_chunks >= item.total_chunks)
                || (item.total_chunks == 0
                    && (done_chunks > 0 || item.content_kind == TransferContentKind::Directory));
            let bytes_done = if is_item_done {
                item.size_bytes
            } else {
                ((done_chunks as u64) * (self.chunk_size_bytes as u64))
                    .max(live_bytes)
                    .min(item.size_bytes)
            };
            let pct = if is_item_done {
                100.0
            } else if item.size_bytes > 0 {
                ((bytes_done as f64) / (item.size_bytes as f64) * 100.0).clamp(0.0, 99.9)
            } else {
                0.0
            };

            let item_status = if is_item_done {
                if session_verifying && !session_completed {
                    TransferItemStatus::Verifying
                } else {
                    TransferItemStatus::Completed
                }
            } else if session_cancelled {
                TransferItemStatus::Cancelled
            } else if session_failed {
                TransferItemStatus::Failed
            } else if session_paused || self.paused_files.contains(&item.file_id) {
                TransferItemStatus::Paused
            } else if session_verifying {
                TransferItemStatus::Verifying
            } else if done_chunks > 0
                || live_bytes > 0
                || (session_in_progress && !active_item_assigned)
            {
                active_item_assigned = true;
                TransferItemStatus::Transferring
            } else {
                TransferItemStatus::Waiting
            };

            item_progress.push(TransferItemProgress {
                file_id: item.file_id.clone(),
                relative_path: item.relative_path.clone(),
                bytes_transferred: bytes_done,
                total_bytes: item.size_bytes,
                percent_complete: pct,
                status: item_status,
            });
        }

        TransferProgressSnapshot {
            transfer_id: self.transfer_id.clone(),
            peer_device_id: self.peer_device_id.clone(),
            peer_display_name: self.peer_display_name.clone(),
            direction: self.direction,
            status: self.status.clone(),
            active_transport: self.active_transport,
            transport_status_text: self.active_transport.plain_status_description(false),
            bytes_transferred: transferred,
            total_bytes: self.total_bytes,
            smoothed_bytes_per_sec: bps,
            estimated_remaining_secs: eta,
            files_completed: self.files_completed(),
            total_files: self.items.len(),
            items: item_progress,
            verification_code: self.verification_code.clone(),
        }
    }
}

/// Checks whether enough free disk space exists (including a 32 MiB safety buffer).
pub fn verify_sufficient_storage(required_bytes: u64, available_bytes: u64) -> CoreResult<()> {
    const SAFETY_MARGIN_BYTES: u64 = 32 * 1024 * 1024; // 32 MiB buffer
    let needed_with_margin = required_bytes.saturating_add(SAFETY_MARGIN_BYTES);
    if available_bytes < needed_with_margin {
        return Err(CoreError::InsufficientStorage {
            required_bytes,
            available_bytes,
        });
    }
    Ok(())
}

/// Strictly sanitizes an incoming relative file/folder path.
///
/// Rejects:
/// - Empty strings, NUL bytes, control characters
/// - Absolute paths (`/etc/passwd`, `\Windows`, `C:\...`)
/// - Parent directory traversal (`..`)
/// - Windows reserved device names (`CON`, `PRN`, `AUX`, `NUL`, `COM1`..`COM9`, `LPT1`..`LPT9`)
pub fn sanitize_relative_path(raw_path: &str) -> CoreResult<String> {
    const MAX_RELATIVE_PATH_BYTES: usize = 1024;
    const MAX_SEGMENT_BYTES: usize = 200;
    const MAX_PATH_DEPTH: usize = 32;

    let trimmed = raw_path.trim();
    if trimmed.is_empty()
        || trimmed.len() > MAX_RELATIVE_PATH_BYTES
        || trimmed.chars().any(|c| c.is_control())
    {
        return Err(CoreError::UnsafePathRejected {
            raw_path: raw_path.to_string(),
        });
    }

    // Reject leading slash/backslash or Windows drive prefix (`C:`)
    if trimmed.starts_with('/')
        || trimmed.starts_with('\\')
        || (trimmed.len() >= 2 && trimmed.as_bytes()[1] == b':')
    {
        return Err(CoreError::UnsafePathRejected {
            raw_path: raw_path.to_string(),
        });
    }

    let normalized = trimmed.replace('\\', "/");
    let mut safe_segments = Vec::new();

    for segment in normalized.split('/') {
        let ws_trimmed = segment.trim();
        if ws_trimmed.is_empty() || ws_trimmed == "." || ws_trimmed == ".." {
            return Err(CoreError::UnsafePathRejected {
                raw_path: raw_path.to_string(),
            });
        }

        // Iteratively strip trailing dots and trailing whitespace so inputs like `"report. ."`
        // never leave trailing spaces or dots on Windows filesystems.
        let mut seg = ws_trimmed;
        while let Some(stripped) = seg.strip_suffix(|c: char| c == '.' || c.is_whitespace()) {
            seg = stripped;
        }
        seg = seg.trim_start();

        if seg.is_empty()
            || seg == "."
            || seg == ".."
            || seg.len() > MAX_SEGMENT_BYTES
            || safe_segments.len() >= MAX_PATH_DEPTH
        {
            return Err(CoreError::UnsafePathRejected {
                raw_path: raw_path.to_string(),
            });
        }
        if seg
            .chars()
            .any(|c| matches!(c, '<' | '>' | ':' | '"' | '|' | '?' | '*'))
        {
            return Err(CoreError::UnsafePathRejected {
                raw_path: raw_path.to_string(),
            });
        }

        // Check Windows reserved device names (case-insensitive, with or without extension)
        let stem = seg
            .split('.')
            .next()
            .unwrap_or(seg)
            .trim()
            .to_ascii_uppercase();
        let reserved = [
            "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7",
            "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
        ];
        if reserved.contains(&stem.as_str()) {
            return Err(CoreError::UnsafePathRejected {
                raw_path: raw_path.to_string(),
            });
        }

        safe_segments.push(seg.to_string());
    }

    Ok(safe_segments.join("/"))
}

/// Checks if a filename has an executable, script, shortcut, or installer extension requiring a security notice.
pub fn is_executable_or_risky(path: &str) -> bool {
    let lower = path.to_ascii_lowercase();
    let risky_exts = [
        ".exe",
        ".msi",
        ".msp",
        ".bat",
        ".cmd",
        ".ps1",
        ".vbs",
        ".vbe",
        ".js",
        ".jse",
        ".wsf",
        ".wsh",
        ".hta",
        ".scr",
        ".com",
        ".pif",
        ".cpl",
        ".reg",
        ".lnk",
        ".jar",
        ".apk",
        ".apks",
        ".sh",
        ".run",
        ".command",
        ".tool",
        ".appimage",
        ".deb",
        ".rpm",
        ".dmg",
        ".pkg",
    ];
    risky_exts.iter().any(|ext| lower.ends_with(ext))
}

/// Resolves filename collisions safely without overwriting existing files.
///
/// Example: if `"photo.jpg"` exists in `existing_names`, returns `"photo (1).jpg"`.
pub fn resolve_name_conflict(desired_name: &str, existing_names: &BTreeSet<String>) -> String {
    let exists_ci = |candidate: &str| {
        let cand_lower = candidate.to_lowercase();
        existing_names.iter().any(|e| e.to_lowercase() == cand_lower)
    };

    if !exists_ci(desired_name) {
        return desired_name.to_string();
    }

    let (stem, ext) = match desired_name.rfind('.') {
        Some(idx) if idx > 0 => (&desired_name[..idx], &desired_name[idx..]),
        _ => (desired_name, ""),
    };

    for counter in 1..=10_000 {
        let candidate = format!("{stem} ({counter}){ext}");
        if !exists_ci(&candidate) {
            return candidate;
        }
    }

    format!("{stem}-{}{ext}", rand::random::<u32>())
}

