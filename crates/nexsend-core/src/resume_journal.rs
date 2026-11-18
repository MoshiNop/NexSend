//! Crash-safe on-disk resume journal (`<transfer_id>.nexsend.resume.json`).
//!
//! Ensures that if the app is killed, network drops, or the device reboots mid-transfer,
//! the receiver can resume from the exact last verified chunk without restarting from zero.

use crate::error::{CoreError, CoreResult};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::path::{Path, PathBuf};
use tokio::fs;

/// Persistent checkpoint stored on disk during an active transfer.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ResumeJournal {
    pub transfer_id: String,
    pub peer_device_id: String,
    pub chunk_size_bytes: u32,
    /// Maps `file_id` -> expected full-file BLAKE3 root digest.
    pub file_hashes: BTreeMap<String, String>,
    /// Maps `file_id` -> sanitized relative destination path so identical-hash sibling files never collide.
    #[serde(default)]
    pub file_paths: BTreeMap<String, String>,
    /// Maps `file_id` -> sorted set of verified chunk indices (`0..total_chunks`).
    pub verified_chunks: BTreeMap<String, BTreeSet<u32>>,
}

impl ResumeJournal {
    pub fn new(
        transfer_id: impl Into<String>,
        peer_device_id: impl Into<String>,
        chunk_size_bytes: u32,
    ) -> Self {
        Self {
            transfer_id: transfer_id.into(),
            peer_device_id: peer_device_id.into(),
            chunk_size_bytes,
            file_hashes: BTreeMap::new(),
            file_paths: BTreeMap::new(),
            verified_chunks: BTreeMap::new(),
        }
    }

    /// Records a verified chunk index for `file_id`.
    pub fn record_verified_chunk(&mut self, file_id: &str, chunk_index: u32) {
        self.verified_chunks
            .entry(file_id.to_string())
            .or_default()
            .insert(chunk_index);
    }

    /// Exports the completed chunk map formatted for `ProtocolFrame::TransferDecision`.
    pub fn to_decision_bitmap(&self) -> BTreeMap<String, Vec<u32>> {
        self.verified_chunks
            .iter()
            .map(|(fid, set)| (fid.clone(), set.iter().copied().collect()))
            .collect()
    }

    pub fn safe_id(transfer_id: &str) -> String {
        transfer_id
            .chars()
            .map(|c| if c.is_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
            .collect()
    }

    /// Path to the `.nexsend.resume.json` file inside `save_dir`.
    pub fn journal_path(save_dir: &Path, transfer_id: &str) -> PathBuf {
        save_dir.join(format!("{}.nexsend.resume.json", Self::safe_id(transfer_id)))
    }

    /// Atomically saves the resume journal to disk.
    pub async fn save_to_dir(&self, save_dir: &Path) -> CoreResult<PathBuf> {
        fs::create_dir_all(save_dir).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        let final_path = Self::journal_path(save_dir, &self.transfer_id);
        let tmp_path = save_dir.join(format!("{}.nexsend.resume.tmp", Self::safe_id(&self.transfer_id)));
        let json = serde_json::to_vec_pretty(self).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        fs::write(&tmp_path, &json).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        fs::rename(&tmp_path, &final_path)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        Ok(final_path)
    }

    /// Loads an existing resume journal from `save_dir` if present.
    pub async fn load_from_dir(save_dir: &Path, transfer_id: &str) -> Option<Self> {
        let path = Self::journal_path(save_dir, transfer_id);
        let bytes = fs::read(&path).await.ok()?;
        serde_json::from_slice(&bytes).ok()
    }

    /// Deletes the resume journal once all files have been verified and finalized.
    pub async fn remove_from_dir(save_dir: &Path, transfer_id: &str) {
        let path = Self::journal_path(save_dir, transfer_id);
        let _ = fs::remove_file(path).await;
    }

    /// Computes a deterministic resume key from `(peer_device_id, chunk_size_bytes, file_hashes)`
    /// so retries that generate a fresh `transfer_id` still match on-disk `.part` and `.resume.json` state.
    pub fn deterministic_key(
        peer_device_id: &str,
        chunk_size_bytes: u32,
        file_hashes: &BTreeMap<String, String>,
    ) -> String {
        let mut hashes: Vec<&str> = file_hashes.values().map(String::as_str).collect();
        hashes.sort_unstable();
        let joined_hashes = hashes.join("|");
        let digest = crate::crypto::compute_blake3_hex(
            format!("{peer_device_id}:{chunk_size_bytes}:{joined_hashes}").as_bytes(),
        );
        format!("res-{}", &digest[..20])
    }
}

fn is_nexsend_incomplete_file_name(name: &str) -> bool {
    name.ends_with(".nexsend.part")
        || (name.contains(".nexsend.") && name.ends_with(".part"))
        || name.contains(".nexsend.part.")
        || name.ends_with(".nexsend.resume.json")
        || name.ends_with(".nexsend.resume.tmp")
}

/// Sweeps stale incomplete `.nexsend*.part` / `.nexsend.resume.json` files inside `download_dir`
/// older than `max_age`, plus orphaned `nexsend_web_dl_*.zip.tmp` files in `temp_dir()` older than
/// `min(max_age, 2 hours)`. Returns the number of stale temporary files removed.
pub async fn sweep_stale_temp_files(download_dir: &Path, max_age: std::time::Duration) -> u64 {
    let now = std::time::SystemTime::now();
    let mut removed = 0u64;

    if let Ok(root_meta) = fs::symlink_metadata(download_dir).await {
        if !root_meta.file_type().is_symlink() && root_meta.is_dir() {
            let mut stack = vec![(download_dir.to_path_buf(), 0usize)];
            while let Some((dir, depth)) = stack.pop() {
                if depth > 16 {
                    continue;
                }
                let Ok(mut rd) = fs::read_dir(&dir).await else {
                    continue;
                };
                while let Ok(Some(entry)) = rd.next_entry().await {
                    let Ok(ft) = entry.file_type().await else {
                        continue;
                    };
                    if ft.is_symlink() {
                        continue;
                    }
                    if ft.is_dir() {
                        stack.push((entry.path(), depth + 1));
                        continue;
                    }
                    if !ft.is_file() {
                        continue;
                    }
                    let fname = entry.file_name();
                    let fname_str = fname.to_string_lossy();
                    if !is_nexsend_incomplete_file_name(&fname_str) {
                        continue;
                    }
                    let Ok(meta) = entry.metadata().await else {
                        continue;
                    };
                    let Ok(modified) = meta.modified() else {
                        continue;
                    };
                    let age = now.duration_since(modified).unwrap_or_default();
                    if age >= max_age && fs::remove_file(entry.path()).await.is_ok() {
                        removed += 1;
                    }
                }
            }
        }
    }

    let zip_tmp_max_age = max_age.min(std::time::Duration::from_secs(2 * 3600));
    let sys_tmp = std::env::temp_dir();
    if let Ok(mut rd) = fs::read_dir(&sys_tmp).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            let fname = entry.file_name();
            let fname_str = fname.to_string_lossy();
            if !(fname_str.starts_with("nexsend_web_dl_") && fname_str.ends_with(".zip.tmp")) {
                continue;
            }
            let Ok(ft) = entry.file_type().await else {
                continue;
            };
            if ft.is_symlink() || !ft.is_file() {
                continue;
            }
            let Ok(meta) = entry.metadata().await else {
                continue;
            };
            let Ok(modified) = meta.modified() else {
                continue;
            };
            let age = now.duration_since(modified).unwrap_or_default();
            if age >= zip_tmp_max_age && fs::remove_file(entry.path()).await.is_ok() {
                removed += 1;
            }
        }
    }

    removed
}
