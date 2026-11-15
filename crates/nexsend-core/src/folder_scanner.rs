//! Recursive directory & file scanner that preserves nested folder structures
//! and streams BLAKE3 hashing without loading large files into RAM.

use crate::error::{CoreError, CoreResult};
use crate::net_transport::OutgoingFileSpec;
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, TransferContentKind, TransferItemManifest,
};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::UNIX_EPOCH;
use tokio::fs;
use tokio::io::AsyncReadExt;

static NEXT_ITEM_SEQ: AtomicU64 = AtomicU64::new(1);
type FileHashCacheKey = (PathBuf, u64, u128);
static FILE_HASH_CACHE: OnceLock<Mutex<HashMap<FileHashCacheKey, String>>> = OnceLock::new();

fn next_item_id() -> String {
    format!("item-{}", NEXT_ITEM_SEQ.fetch_add(1, Ordering::Relaxed))
}

/// Scans a list of root paths (files or directories) and returns a flat list of
/// `(OutgoingFileSpec, TransferItemManifest)` preserving relative folder structure.
pub async fn scan_paths_for_transfer(
    paths: &[PathBuf],
    chunk_size_bytes: u32,
) -> CoreResult<Vec<(OutgoingFileSpec, TransferItemManifest)>> {
    scan_paths_for_transfer_cancellable(paths, chunk_size_bytes, || false).await
}

/// Scans `paths` identically to `scan_paths_for_transfer`, aborting promptly if `should_cancel()` returns `true`.
pub async fn scan_paths_for_transfer_cancellable<F>(
    paths: &[PathBuf],
    chunk_size_bytes: u32,
    should_cancel: F,
) -> CoreResult<Vec<(OutgoingFileSpec, TransferItemManifest)>>
where
    F: Fn() -> bool + Copy,
{
    let chunk_size_bytes = chunk_size_bytes.max(1024);
    let mut results = Vec::new();

    for root in paths {
        if should_cancel() {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
        let meta = fs::symlink_metadata(root).await.map_err(|e| CoreError::IoError {
            message: format!("Cannot access {}: {e}", root.display()),
        })?;
        if meta.file_type().is_symlink() {
            return Err(CoreError::UnsafePathRejected {
                raw_path: root.display().to_string(),
            });
        }

        if meta.is_file() {
            let file_name = root
                .file_name()
                .and_then(|n| n.to_str())
                .ok_or_else(|| CoreError::UnsafePathRejected {
                    raw_path: root.display().to_string(),
                })?;
            let clean_rel = sanitize_relative_path(file_name)?;
            let pair = build_file_entry(
                next_item_id(),
                clean_rel,
                root.clone(),
                false,
                chunk_size_bytes,
                should_cancel,
            )
            .await?;
            results.push(pair);
        } else if meta.is_dir() {
            let root_folder_name = root
                .file_name()
                .and_then(|n| n.to_str())
                .ok_or_else(|| CoreError::UnsafePathRejected {
                    raw_path: root.display().to_string(),
                })?;
            let mut stack = vec![(root.clone(), root_folder_name.to_string())];

            while let Some((current_dir, rel_prefix)) = stack.pop() {
                if should_cancel() {
                    return Err(CoreError::IoError {
                        message: "Cancelled by sender".to_string(),
                    });
                }
                let mut entries =
                    fs::read_dir(&current_dir)
                        .await
                        .map_err(|e| CoreError::IoError {
                            message: format!("Cannot read directory {}: {e}", current_dir.display()),
                        })?;

                let mut dir_children = Vec::new();
                while let Some(entry) = entries.next_entry().await.map_err(|e| {
                    CoreError::IoError {
                        message: e.to_string(),
                    }
                })? {
                    dir_children.push(entry);
                }
                // Deterministic alphabetical ordering across platforms
                dir_children.sort_by_key(|e| e.file_name());

                for entry in dir_children {
                    if should_cancel() {
                        return Err(CoreError::IoError {
                            message: "Cancelled by sender".to_string(),
                        });
                    }
                    let child_path = entry.path();
                    let child_name = entry.file_name().to_string_lossy().to_string();
                    let child_rel = format!("{rel_prefix}/{child_name}");
                    let ft = entry.file_type().await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;

                    if ft.is_dir() {
                        stack.push((child_path, child_rel));
                    } else if ft.is_file() {
                        let clean_rel = sanitize_relative_path(&child_rel)?;
                        let pair = build_file_entry(
                            next_item_id(),
                            clean_rel,
                            child_path,
                            true,
                            chunk_size_bytes,
                            should_cancel,
                        )
                        .await?;
                        results.push(pair);
                    }
                }
            }
        }
    }

    Ok(results)
}

async fn build_file_entry<F>(
    file_id: String,
    relative_path: String,
    local_disk_path: PathBuf,
    inside_folder: bool,
    chunk_size_bytes: u32,
    should_cancel: F,
) -> CoreResult<(OutgoingFileSpec, TransferItemManifest)>
where
    F: Fn() -> bool,
{
    let (size_bytes, full_file_blake3_hex) =
        stream_hash_file_cancellable(&local_disk_path, should_cancel).await?;
    let mime_type = guess_mime_type(&relative_path);
    let content_kind = if inside_folder {
        TransferContentKind::FolderItem
    } else if mime_type.starts_with("image/") || mime_type.starts_with("video/") {
        TransferContentKind::PhotoOrVideo
    } else {
        TransferContentKind::File
    };

    let total_chunks = if size_bytes == 0 {
        1
    } else {
        size_bytes.div_ceil(chunk_size_bytes as u64) as u32
    };

    let is_exec = is_executable_or_risky(&relative_path);
    let file_id = if file_id.starts_with("item-") {
        format!(
            "item-{}",
            &crate::crypto::compute_blake3_hex(
                format!("{relative_path}:{size_bytes}:{full_file_blake3_hex}").as_bytes()
            )[..16]
        )
    } else {
        file_id
    };

    let spec = OutgoingFileSpec {
        file_id: file_id.clone(),
        relative_path: relative_path.clone(),
        local_disk_path,
        mime_type: mime_type.clone(),
        content_kind,
    };

    let manifest = TransferItemManifest {
        file_id,
        relative_path,
        size_bytes,
        mime_type,
        content_kind,
        total_chunks,
        full_file_blake3_hex,
        thumbnail_base64: None,
        is_executable_warning: is_exec,
    };

    Ok((spec, manifest))
}

/// Streams a file in 64 KiB blocks through BLAKE3 so multi-gigabyte files use constant (<128 KiB) RAM.
/// Reuses cached digests keyed by `(path, size, mtime_ns)` for unchanged source files.
pub async fn stream_hash_file(path: &Path) -> CoreResult<(u64, String)> {
    stream_hash_file_cancellable(path, || false).await
}

/// Streams a file in 64 KiB blocks through BLAKE3, checking `should_cancel()` each block
/// so large multi-gigabyte pre-flight hashes abort immediately when cancelled by the user.
pub async fn stream_hash_file_cancellable<F>(
    path: &Path,
    should_cancel: F,
) -> CoreResult<(u64, String)>
where
    F: Fn() -> bool,
{
    if should_cancel() {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }
    let is_part = path.to_string_lossy().ends_with(".part");
    let cache_key = if !is_part {
        if let Ok(meta) = fs::metadata(path).await {
            let size = meta.len();
            let mtime_ns = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_nanos())
                .unwrap_or(0);
            if mtime_ns > 0 {
                let key = (path.to_path_buf(), size, mtime_ns);
                let map = FILE_HASH_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
                if let Ok(guard) = map.lock() {
                    if let Some(cached_hex) = guard.get(&key) {
                        return Ok((size, cached_hex.clone()));
                    }
                }
                Some(key)
            } else {
                None
            }
        } else {
            None
        }
    } else {
        None
    };

    let mut file = fs::File::open(path).await.map_err(|e| CoreError::IoError {
        message: format!("Failed to open {}: {e}", path.display()),
    })?;
    let mut hasher = blake3::Hasher::new();
    let mut buf = vec![0u8; 64 * 1024];
    let mut total_bytes = 0u64;

    loop {
        if should_cancel() {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
        let n = file.read(&mut buf).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
        total_bytes += n as u64;
    }

    let digest = hasher.finalize().to_hex().to_string();
    if let Some((key_path, expected_size, mtime_ns)) = cache_key {
        if total_bytes == expected_size {
            let map = FILE_HASH_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
            if let Ok(mut guard) = map.lock() {
                if guard.len() >= 2048 {
                    guard.clear();
                }
                guard.insert((key_path, total_bytes, mtime_ns), digest.clone());
            }
        }
    }

    Ok((total_bytes, digest))
}

/// Infers a standard MIME type from a file extension without external database overhead.
pub fn guess_mime_type(path: &str) -> String {
    let lower = path.to_ascii_lowercase();
    if lower.ends_with(".jpg") || lower.ends_with(".jpeg") {
        "image/jpeg".to_string()
    } else if lower.ends_with(".png") {
        "image/png".to_string()
    } else if lower.ends_with(".webp") {
        "image/webp".to_string()
    } else if lower.ends_with(".gif") {
        "image/gif".to_string()
    } else if lower.ends_with(".mp4") || lower.ends_with(".m4v") {
        "video/mp4".to_string()
    } else if lower.ends_with(".mkv") {
        "video/x-matroska".to_string()
    } else if lower.ends_with(".mp3") {
        "audio/mpeg".to_string()
    } else if lower.ends_with(".wav") {
        "audio/wav".to_string()
    } else if lower.ends_with(".pdf") {
        "application/pdf".to_string()
    } else if lower.ends_with(".zip") {
        "application/zip".to_string()
    } else if lower.ends_with(".apk") {
        "application/vnd.android.package-archive".to_string()
    } else if lower.ends_with(".txt")
        || lower.ends_with(".md")
        || lower.ends_with(".log")
        || lower.ends_with(".rs")
        || lower.ends_with(".kt")
        || lower.ends_with(".ts")
    {
        "text/plain".to_string()
    } else if lower.ends_with(".json") {
        "application/json".to_string()
    } else {
        "application/octet-stream".to_string()
    }
}
