//! Incremental Folder Delta Synchronization.
//!
//! Performs fast metadata-only directory scans (`size_bytes`, `modified_unix_ms`, empty directories)
//! without hashing unchanged multi-gigabyte files upfront, exchanges `FolderSyncQuery` / `FolderSyncPlan`
//! over an authenticated `EncryptedPeerChannel`, and transfers strictly missing or modified entries.

use crate::crypto::compute_blake3_hex;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::{guess_mime_type, stream_hash_file};
use crate::net_transport::{
    build_outgoing_manifests, connect_tcp_cancellable, ensure_no_symlink_within_root,
    initiator_hello_and_sas, resolve_effective_chunk_size, send_files_over_established_channel,
    EncryptedPeerChannel, OutgoingFileSpec,
};
pub use crate::protocol::FolderDeltaEntry;
use crate::protocol::ProtocolFrame;
use crate::transfer::{sanitize_relative_path, TransferContentKind};
use crate::transport::TransportKind;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::fs;
use tokio::net::TcpStream;

fn unix_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0)
}

const DIRECTORY_SENTINEL_HASH: &str = "inode/directory";

/// Summary returned after completing an incremental folder delta synchronization.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct FolderSyncSummary {
    pub transfer_id: String,
    pub root_folder: String,
    pub total_scanned_entries: usize,
    pub transferred_files_count: usize,
    pub skipped_unchanged_count: u32,
    pub transferred_bytes: u64,
    pub needed_relative_paths: Vec<String>,
}

/// Scans `folder_path` metadata (`size_bytes`, `modified_unix_ms`, and empty directories) without
/// reading or hashing file contents upfront.
pub async fn scan_folder_delta_metadata(
    folder_path: &Path,
) -> CoreResult<(String, Vec<(FolderDeltaEntry, OutgoingFileSpec)>)> {
    let root_meta = fs::symlink_metadata(folder_path)
        .await
        .map_err(|e| CoreError::IoError {
            message: format!("Cannot access {}: {e}", folder_path.display()),
        })?;
    if root_meta.file_type().is_symlink() {
        return Err(CoreError::UnsafePathRejected {
            raw_path: folder_path.display().to_string(),
        });
    }
    if !root_meta.is_dir() {
        return Err(CoreError::InvalidConfiguration {
            reason: format!(
                "Folder sync path must be a directory: {}",
                folder_path.display()
            ),
        });
    }

    let root_folder_name = folder_path
        .file_name()
        .and_then(|n| n.to_str())
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| CoreError::UnsafePathRejected {
            raw_path: folder_path.display().to_string(),
        })?
        .to_string();
    let clean_root = sanitize_relative_path(&root_folder_name)?;

    let mut items = Vec::new();
    let mut stack = vec![(folder_path.to_path_buf(), clean_root.clone())];

    while let Some((current_dir, rel_prefix)) = stack.pop() {
        let mut rd = fs::read_dir(&current_dir)
            .await
            .map_err(|e| CoreError::IoError {
                message: format!("Cannot read directory {}: {e}", current_dir.display()),
            })?;
        let mut children = Vec::new();
        while let Some(entry) = rd.next_entry().await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })? {
            children.push(entry);
        }
        children.sort_by_key(|e| e.file_name());

        let mut non_ignored_children = 0usize;
        for entry in children {
            let ft = entry.file_type().await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            if ft.is_symlink() {
                continue;
            }
            let child_path = entry.path();
            let child_name = entry.file_name().to_string_lossy().to_string();
            let raw_rel = format!("{rel_prefix}/{child_name}");
            let clean_rel = sanitize_relative_path(&raw_rel)?;

            if ft.is_dir() {
                non_ignored_children += 1;
                stack.push((child_path, clean_rel));
            } else if ft.is_file() {
                non_ignored_children += 1;
                let meta = entry.metadata().await.map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
                let size_bytes = meta.len();
                let modified_unix_ms = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map(|d| d.as_millis() as u64)
                    .unwrap_or(0);
                let mime_type = guess_mime_type(&clean_rel);
                let file_id = format!(
                    "sync-{}",
                    &compute_blake3_hex(
                        format!("{clean_rel}:{size_bytes}:{modified_unix_ms}").as_bytes()
                    )[..16]
                );
                items.push((
                    FolderDeltaEntry {
                        relative_path: clean_rel.clone(),
                        size_bytes,
                        modified_unix_ms,
                        blake3_hex: None,
                    },
                    OutgoingFileSpec {
                        file_id,
                        relative_path: clean_rel,
                        local_disk_path: child_path,
                        mime_type,
                        content_kind: TransferContentKind::FolderItem,
                    },
                ));
            }
        }

        if non_ignored_children == 0 {
            let clean_rel = sanitize_relative_path(&rel_prefix)?;
            let modified_unix_ms = fs::metadata(&current_dir)
                .await
                .ok()
                .and_then(|m| m.modified().ok())
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or(0);
            let file_id = format!(
                "sync-dir-{}",
                &compute_blake3_hex(format!("dir:{clean_rel}").as_bytes())[..16]
            );
            items.push((
                FolderDeltaEntry {
                    relative_path: clean_rel.clone(),
                    size_bytes: 0,
                    modified_unix_ms,
                    blake3_hex: Some(DIRECTORY_SENTINEL_HASH.to_string()),
                },
                OutgoingFileSpec {
                    file_id,
                    relative_path: clean_rel,
                    local_disk_path: current_dir,
                    mime_type: DIRECTORY_SENTINEL_HASH.to_string(),
                    content_kind: TransferContentKind::Directory,
                },
            ));
        }
    }

    items.sort_by(|a, b| a.0.relative_path.cmp(&b.0.relative_path));
    Ok((clean_root, items))
}

/// Evaluates an incoming `FolderSyncQuery` on the receiver against `save_dir`, returning
/// `(needed_relative_paths, skipped_unchanged_count)`.
pub(crate) async fn evaluate_receiver_folder_delta(
    receiver_core: &NexSendCore,
    save_dir: &Path,
    sender_display_name: &str,
    _root_folder: &str,
    entries: &[FolderDeltaEntry],
) -> CoreResult<(Vec<String>, u32)> {
    let mut needed = Vec::new();
    let mut skipped = 0u32;

    for entry in entries {
        let clean_rel = sanitize_relative_path(&entry.relative_path)?;
        if entry.blake3_hex.as_deref() == Some(DIRECTORY_SENTINEL_HASH) {
            let dest_base =
                receiver_core.resolve_save_dir(save_dir, DIRECTORY_SENTINEL_HASH, sender_display_name);
            if ensure_no_symlink_within_root(save_dir, &dest_base).await.is_err() {
                needed.push(clean_rel);
                continue;
            }
            let dir_target = dest_base.join(&clean_rel);
            if ensure_no_symlink_within_root(save_dir, &dir_target).await.is_ok()
                && fs::symlink_metadata(&dir_target)
                    .await
                    .is_ok_and(|m| m.is_dir())
            {
                skipped = skipped.saturating_add(1);
            } else {
                needed.push(clean_rel);
            }
            continue;
        }

        let mime = guess_mime_type(&clean_rel);
        let dest_base = receiver_core.resolve_save_dir(save_dir, &mime, sender_display_name);
        if ensure_no_symlink_within_root(save_dir, &dest_base).await.is_err() {
            needed.push(clean_rel);
            continue;
        }
        let candidate = PathBuf::from(&dest_base).join(&clean_rel);
        if ensure_no_symlink_within_root(save_dir, &candidate).await.is_err() {
            needed.push(clean_rel);
            continue;
        }

        let Ok(meta) = fs::symlink_metadata(&candidate).await else {
            needed.push(clean_rel);
            continue;
        };
        if !meta.is_file() || meta.len() != entry.size_bytes {
            needed.push(clean_rel);
            continue;
        }

        let is_unchanged = if let Some(ref exp_hash) = entry.blake3_hex {
            stream_hash_file(&candidate)
                .await
                .map(|(_, actual)| actual.eq_ignore_ascii_case(exp_hash))
                .unwrap_or(false)
        } else if entry.modified_unix_ms > 0 {
            let actual_mtime_ms = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64);
            actual_mtime_ms.is_some_and(|m| m.abs_diff(entry.modified_unix_ms) <= 2)
        } else {
            false
        };

        if is_unchanged {
            skipped = skipped.saturating_add(1);
        } else {
            needed.push(clean_rel);
        }
    }

    Ok((needed, skipped))
}

/// Incrementally synchronizes `folder_path` to `target_addr` over an encrypted LAN/Relay socket,
/// hashing and transmitting strictly new or modified entries.
pub async fn sync_folder_delta_over_lan(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    folder_path: &Path,
) -> CoreResult<FolderSyncSummary> {
    let tid = transfer_id.into();
    let transport_kind = sender_core.transport_kind_for_addr(target_addr);
    let mut decision_rx = sender_core.subscribe_decisions();
    let stream =
        connect_tcp_cancellable(sender_core, &tid, target_addr, &mut decision_rx).await?;
    sync_folder_delta_over_stream(sender_core, stream, transport_kind, tid, folder_path).await
}

/// Incrementally synchronizes `folder_path` over an established `TcpStream`.
pub async fn sync_folder_delta_over_stream(
    sender_core: &NexSendCore,
    stream: TcpStream,
    transport_kind: TransportKind,
    transfer_id: impl Into<String>,
    folder_path: &Path,
) -> CoreResult<FolderSyncSummary> {
    let tid = transfer_id.into();
    let (root_folder, scanned_pairs) = scan_folder_delta_metadata(folder_path).await?;
    let total_scanned_entries = scanned_pairs.len();
    let delta_entries: Vec<FolderDeltaEntry> =
        scanned_pairs.iter().map(|(e, _)| e.clone()).collect();

    let local_id = sender_core.local_identity();
    let mut channel = EncryptedPeerChannel::handshake(stream, &local_id, true).await?;
    if sender_core.is_transfer_stopped(&tid) {
        return Err(CoreError::IoError {
            message: "Cancelled by sender".to_string(),
        });
    }
    sender_core.verify_outgoing_peer_identity(&tid, &channel.peer_profile)?;
    let agreed_caps = initiator_hello_and_sas(sender_core, &mut channel, &local_id).await?;

    channel
        .send_frame(&ProtocolFrame::FolderSyncQuery {
            root_folder: root_folder.clone(),
            entries: delta_entries,
        })
        .await?;

    let plan_frame = channel.recv_frame().await?;
    let ProtocolFrame::FolderSyncPlan {
        needed_relative_paths,
        skipped_unchanged_count,
    } = plan_frame
    else {
        sender_core.fail_transfer(&tid, "Expected FolderSyncPlan response from peer");
        return Err(CoreError::IoError {
            message: "Expected FolderSyncPlan response from peer".to_string(),
        });
    };

    if needed_relative_paths.is_empty() {
        // Complete any pre-registered UI session cleanly with 0 transferred bytes.
        sender_core.complete_outgoing_transfer(&tid, unix_ms());
        return Ok(FolderSyncSummary {
            transfer_id: tid,
            root_folder,
            total_scanned_entries,
            transferred_files_count: 0,
            skipped_unchanged_count,
            transferred_bytes: 0,
            needed_relative_paths,
        });
    }

    let needed_set: HashSet<String> = needed_relative_paths
        .iter()
        .filter_map(|p| sanitize_relative_path(p).ok())
        .collect();

    let needed_specs: Vec<OutgoingFileSpec> = scanned_pairs
        .into_iter()
        .filter(|(entry, _)| needed_set.contains(&entry.relative_path))
        .map(|(_, spec)| spec)
        .collect();

    if needed_specs.is_empty() {
        let _ = channel
            .send_frame(&ProtocolFrame::TransferComplete {
                transfer_id: tid.clone(),
            })
            .await;
        sender_core.complete_outgoing_transfer(&tid, unix_ms());
        return Ok(FolderSyncSummary {
            transfer_id: tid,
            root_folder,
            total_scanned_entries,
            transferred_files_count: 0,
            skipped_unchanged_count,
            transferred_bytes: 0,
            needed_relative_paths: Vec::new(),
        });
    }

    let effective_chunk_size = resolve_effective_chunk_size(sender_core, transport_kind, 0);
    let (manifests, total_bytes) =
        build_outgoing_manifests(sender_core, &tid, &needed_specs, effective_chunk_size).await?;

    let transferred_files_count = needed_specs
        .iter()
        .filter(|s| s.content_kind != TransferContentKind::Directory)
        .count();

    let done = send_files_over_established_channel(
        sender_core,
        &mut channel,
        &local_id,
        &agreed_caps,
        transport_kind,
        tid.clone(),
        &needed_specs,
        manifests,
        total_bytes,
        effective_chunk_size,
    )
    .await?;

    Ok(FolderSyncSummary {
        transfer_id: tid,
        root_folder,
        total_scanned_entries,
        transferred_files_count,
        skipped_unchanged_count,
        transferred_bytes: done.total_bytes,
        needed_relative_paths,
    })
}
