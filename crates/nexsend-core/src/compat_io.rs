//! Shared file staging, path sanitization, hash verification, and conflict-resolution
//! utilities reused across external interoperability protocol adapters.

use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::net_transport::{ensure_no_symlink_within_root, reserve_unique_destination_file};
use crate::settings::ConflictResolutionPolicy;
use crate::transfer::sanitize_relative_path;
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::path::{Path, PathBuf};
use tokio::fs;
use tokio::io::AsyncReadExt;
use unicode_normalization::UnicodeNormalization;

const HASH_STREAM_BUF_BYTES: usize = 256 * 1024;

/// Prepared temporary `.part` staging metadata for an incoming file from an external protocol.
#[derive(Debug, Clone)]
pub struct StagedIncomingFile {
    pub part_path: PathBuf,
    pub final_parent: PathBuf,
    pub desired_name: String,
    pub effective_base: PathBuf,
}

/// Computes `(size_bytes, sha256_hex, blake3_hex)` by streaming `path` in fixed-size chunks.
pub async fn compute_file_sha256_and_blake3(path: &Path) -> CoreResult<(u64, String, String)> {
    let mut file = fs::File::open(path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let mut sha = Sha256::new();
    let mut b3 = blake3::Hasher::new();
    let mut buf = vec![0u8; HASH_STREAM_BUF_BYTES];
    let mut size = 0u64;
    loop {
        let n = file.read(&mut buf).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        sha.update(&buf[..n]);
        b3.update(&buf[..n]);
        size += n as u64;
    }
    Ok((
        size,
        hex::encode(sha.finalize()),
        b3.finalize().to_hex().to_string(),
    ))
}

/// Sanitizes an untrusted incoming relative path (with Unicode NFC normalization), validates
/// symlink boundaries under `root_save_dir`, ensures target directories exist, and allocates
/// an isolated `.part` path.
pub async fn prepare_incoming_part_file(
    core: &NexSendCore,
    root_save_dir: &Path,
    override_dir: Option<PathBuf>,
    sender_display_name: &str,
    mime_type: &str,
    raw_relative_path: &str,
    protocol_tag: &str,
) -> CoreResult<StagedIncomingFile> {
    let nfc_name: String = raw_relative_path.nfc().collect();
    let clean_rel = sanitize_relative_path(&nfc_name)?;

    let effective_base = match override_dir {
        Some(ov) => {
            ensure_no_symlink_within_root(&ov, &ov).await?;
            ov
        }
        None => {
            let resolved = core.resolve_save_dir(root_save_dir, mime_type, sender_display_name);
            ensure_no_symlink_within_root(root_save_dir, &resolved).await?;
            resolved
        }
    };
    fs::create_dir_all(&effective_base)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

    let rel_path = Path::new(&clean_rel);
    let (parent_rel, desired_name) = match rel_path.parent() {
        Some(p) if !p.as_os_str().is_empty() => (
            Some(p),
            rel_path
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_else(|| clean_rel.clone()),
        ),
        _ => (None, clean_rel),
    };
    let final_parent = match parent_rel {
        Some(p) => effective_base.join(p),
        None => effective_base.clone(),
    };
    ensure_no_symlink_within_root(&effective_base, &final_parent).await?;
    fs::create_dir_all(&final_parent)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

    let part_path = final_parent.join(format!(
        "{desired_name}.nexsend.{protocol_tag}.{}.part",
        rand::random::<u32>()
    ));

    Ok(StagedIncomingFile {
        part_path,
        final_parent,
        desired_name,
        effective_base,
    })
}

/// Promotes a completed `.part` file into its final destination path while enforcing
/// `ConflictResolutionPolicy` (`Rename`, `Overwrite`, or `SkipIdentical`) and symlink guards.
pub async fn finalize_incoming_part_file(
    core: &NexSendCore,
    staged: &StagedIncomingFile,
    received_bytes: u64,
    part_sha256_hex: Option<&str>,
) -> CoreResult<PathBuf> {
    finalize_incoming_part_file_with_mtime(core, staged, received_bytes, part_sha256_hex, None)
        .await
}

/// Promotes a completed `.part` file into its final destination path while enforcing
/// `ConflictResolutionPolicy`, symlink guards, and optional source modification timestamp restoration.
pub async fn finalize_incoming_part_file_with_mtime(
    core: &NexSendCore,
    staged: &StagedIncomingFile,
    received_bytes: u64,
    part_sha256_hex: Option<&str>,
    modified_unix_ms: Option<u64>,
) -> CoreResult<PathBuf> {
    let policy = core.conflict_resolution_policy();
    let candidate = staged.final_parent.join(&staged.desired_name);

    if policy == ConflictResolutionPolicy::SkipIdentical && fs::metadata(&candidate).await.is_ok() {
        let identical = match part_sha256_hex {
            Some(expected_sha) => compute_file_sha256_and_blake3(&candidate)
                .await
                .is_ok_and(|(sz, sha, _)| {
                    sz == received_bytes && sha.eq_ignore_ascii_case(expected_sha)
                }),
            None => {
                if let (Ok((sz_part, sha_part, b3_part)), Ok((sz_cand, sha_cand, b3_cand))) = (
                    compute_file_sha256_and_blake3(&staged.part_path).await,
                    compute_file_sha256_and_blake3(&candidate).await,
                ) {
                    sz_part == sz_cand && b3_part == b3_cand && sha_part == sha_cand
                } else {
                    false
                }
            }
        };
        if identical {
            let _ = fs::remove_file(&staged.part_path).await;
            return Ok(candidate);
        }
    }

    if let Some(ms) = modified_unix_ms.filter(|&ms| ms > 0) {
        if let Some(target_mtime) = std::time::UNIX_EPOCH.checked_add(std::time::Duration::from_millis(ms)) {
            let part_for_mtime = staged.part_path.clone();
            let _ = tokio::task::spawn_blocking(move || {
                if let Ok(f) = std::fs::OpenOptions::new().write(true).open(&part_for_mtime) {
                    let _ = f.set_modified(target_mtime);
                }
            })
            .await;
        }
    }

    if policy == ConflictResolutionPolicy::Overwrite {
        ensure_no_symlink_within_root(&staged.effective_base, &candidate).await?;
        // `rename` replaces the old file in one step. On Windows it fails while another program,
        // such as a virus scanner, has one of the two files open. The old file must stay until the
        // new one is in its place.
        let mut attempts_left = 10;
        while let Err(e) = fs::rename(&staged.part_path, &candidate).await {
            attempts_left -= 1;
            if attempts_left == 0 {
                let _ = fs::remove_file(&staged.part_path).await;
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }
            tokio::time::sleep(std::time::Duration::from_millis(200)).await;
        }
        return Ok(candidate);
    }

    let mut existing = BTreeSet::new();
    if let Ok(mut rd) = fs::read_dir(&staged.final_parent).await {
        while let Ok(Some(ent)) = rd.next_entry().await {
            existing.insert(ent.file_name().to_string_lossy().to_string());
        }
    }
    let unique = reserve_unique_destination_file(
        &staged.effective_base,
        &staged.final_parent,
        &staged.desired_name,
        &mut existing,
    )
    .await;
    let unique = match unique {
        Ok(u) => u,
        Err(e) => {
            let _ = fs::remove_file(&staged.part_path).await;
            return Err(e);
        }
    };
    if fs::rename(&staged.part_path, &unique).await.is_err() {
        let _ = fs::remove_file(&unique).await;
        if let Err(e) = fs::rename(&staged.part_path, &unique).await {
            let _ = fs::remove_file(&staged.part_path).await;
            return Err(CoreError::IoError {
                message: e.to_string(),
            });
        }
    }
    Ok(unique)
}

/// Decodes an HTTP/1.1 `Transfer-Encoding: chunked` body payload into raw bytes.
pub fn decode_http_chunked(input: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while pos < input.len() {
        let Some(rel_end) = input[pos..].windows(2).position(|w| w == b"\r\n") else {
            break;
        };
        let line = String::from_utf8_lossy(&input[pos..pos + rel_end]);
        let size_hex = line.split(';').next().unwrap_or("").trim();
        let Ok(sz) = usize::from_str_radix(size_hex, 16) else {
            break;
        };
        pos += rel_end + 2;
        // `sz` is peer-controlled: a size near `usize::MAX` must not wrap the bounds check.
        let Some(chunk_end) = pos.checked_add(sz).filter(|end| *end <= input.len()) else {
            break;
        };
        if sz == 0 {
            break;
        }
        out.extend_from_slice(&input[pos..chunk_end]);
        pos = chunk_end.saturating_add(2);
    }
    out
}
