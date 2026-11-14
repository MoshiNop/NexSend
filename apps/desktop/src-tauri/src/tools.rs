//! Desktop OS utilities for NexSend: encrypted Safe Vault, Trash & Restore,
//! Zip/Unzip archive handling (Zip-Slip & Zip-Bomb protected), Storage Analyzer,
//! and native file/folder dialogs.

use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};
use nexsend_core::transfer::{resolve_name_conflict, sanitize_relative_path, verify_sufficient_storage};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use zeroize::Zeroize;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const VAULT_MAGIC_V1: &[u8; 6] = b"NXVLT1";
const VAULT_MAGIC_V2: &[u8; 6] = b"NXVLT2";
const VAULT_CHUNK_SIZE: usize = 64 * 1024;
const VAULT_PBKDF2_ROUNDS: u32 = 100_000;

const MAX_ZIP_ENTRIES: usize = 10_000;
const MAX_ZIP_ENTRY_BYTES: u64 = 2 * 1024 * 1024 * 1024; // 2 GiB
const MAX_ZIP_TOTAL_BYTES: u64 = 4 * 1024 * 1024 * 1024; // 4 GiB

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultItem {
    pub id: String,
    pub name: String,
    pub size_bytes: u64,
    pub locked_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct VaultMeta {
    salt_hex: String,
    verifier_hex: String,
    #[serde(default)]
    kdf_version: u32,
    #[serde(default)]
    iterations: u32,
    #[serde(default)]
    failed_attempts: u32,
    #[serde(default)]
    locked_until_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultStatus {
    pub initialized: bool,
    pub unlocked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrashItem {
    pub id: String,
    pub name: String,
    pub original_path: String,
    pub size_bytes: u64,
    pub deleted_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DesktopFileEntry {
    pub name: String,
    pub path: String,
    pub size_bytes: u64,
    pub category: String,
    pub modified_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DesktopStorageReport {
    pub total_bytes: u64,
    pub free_bytes: u64,
    pub used_bytes: u64,
    pub downloads_bytes: u64,
    pub junk_bytes: u64,
    pub category_bytes: BTreeMap<String, u64>,
}

/// Manages salted PBKDF2-HMAC-SHA256 + per-file-key ChaCha20-Poly1305 Safe Vault storage inside `data_dir/vault`.
pub struct DesktopVault {
    vault_dir: PathBuf,
    unlocked_key: Option<[u8; 32]>,
    failed_attempts: u32,
    locked_until_ms: u64,
}

impl Drop for DesktopVault {
    fn drop(&mut self) {
        self.lock_vault();
    }
}

impl DesktopVault {
    pub fn new(data_dir: &Path) -> Self {
        let vault_dir = data_dir.join("vault");
        let meta = fs::read_to_string(vault_dir.join("meta.json"))
            .ok()
            .and_then(|s| serde_json::from_str::<VaultMeta>(&s).ok());
        Self {
            vault_dir,
            unlocked_key: None,
            failed_attempts: meta.as_ref().map(|m| m.failed_attempts).unwrap_or(0),
            locked_until_ms: meta.as_ref().map(|m| m.locked_until_ms).unwrap_or(0),
        }
    }

    pub fn status(&self) -> VaultStatus {
        VaultStatus {
            initialized: self.meta_path().exists(),
            unlocked: self.unlocked_key.is_some(),
        }
    }

    pub fn lock_vault(&mut self) {
        if let Some(ref mut key) = self.unlocked_key {
            key.zeroize();
        }
        self.unlocked_key = None;
    }

    pub fn setup_or_unlock(&mut self, pin: &str) -> Result<Vec<VaultItem>, String> {
        let now = now_ms();
        if self.locked_until_ms > now {
            let wait_secs = ((self.locked_until_ms - now) + 999) / 1000;
            return Err(format!(
                "Too many incorrect PIN attempts. Try again in {wait_secs}s."
            ));
        }

        let trimmed = pin.trim();
        if trimmed.len() < 4 {
            return Err("Vault PIN must be at least 4 characters.".to_string());
        }
        fs::create_dir_all(&self.vault_dir).map_err(|e| e.to_string())?;

        if let Ok(raw_meta) = fs::read_to_string(self.meta_path()) {
            let mut meta: VaultMeta = serde_json::from_str(&raw_meta).map_err(|e| e.to_string())?;
            let salt = hex::decode(&meta.salt_hex).map_err(|e| e.to_string())?;
            if salt.len() != 16 {
                return Err("Corrupted Safe Vault metadata (invalid salt length).".to_string());
            }

            let mut key = if meta.kdf_version >= 2 {
                let rounds = meta.iterations.max(10_000);
                derive_vault_key_pbkdf2(trimmed, &salt, rounds)
            } else {
                derive_vault_key_legacy(trimmed, &salt)
            };

            let verifier = compute_verifier(&key);
            if !constant_time_eq_hex(&verifier, &meta.verifier_hex) {
                key.zeroize();
                self.failed_attempts = self.failed_attempts.saturating_add(1);
                if self.failed_attempts >= 3 {
                    let shift = (self.failed_attempts - 3).min(5);
                    let cooldown_ms = (2_000u64 << shift).min(60_000);
                    // Anchor cooldown after key derivation finishes so slow debug KDF does not consume it.
                    self.locked_until_ms = now_ms().saturating_add(cooldown_ms);
                }
                meta.failed_attempts = self.failed_attempts;
                meta.locked_until_ms = self.locked_until_ms;
                if let Ok(encoded) = serde_json::to_string_pretty(&meta) {
                    let _ = atomic_write_bytes(&self.meta_path(), encoded.as_bytes());
                }
                return Err("Incorrect Safe Vault PIN.".to_string());
            }

            self.failed_attempts = 0;
            self.locked_until_ms = 0;
            if meta.failed_attempts != 0 || meta.locked_until_ms != 0 {
                meta.failed_attempts = 0;
                meta.locked_until_ms = 0;
                if let Ok(encoded) = serde_json::to_string_pretty(&meta) {
                    let _ = atomic_write_bytes(&self.meta_path(), encoded.as_bytes());
                }
            }
            self.lock_vault();
            self.unlocked_key = Some(key);
        } else {
            let salt: [u8; 16] = rand::random();
            let key = derive_vault_key_pbkdf2(trimmed, &salt, VAULT_PBKDF2_ROUNDS);
            let meta = VaultMeta {
                salt_hex: hex::encode(salt),
                verifier_hex: compute_verifier(&key),
                kdf_version: 2,
                iterations: VAULT_PBKDF2_ROUNDS,
                failed_attempts: 0,
                locked_until_ms: 0,
            };
            let encoded = serde_json::to_string_pretty(&meta).map_err(|e| e.to_string())?;
            atomic_write_bytes(&self.meta_path(), encoded.as_bytes())?;
            self.lock_vault();
            self.unlocked_key = Some(key);
        }

        Ok(self.list_items())
    }

    pub fn list_items(&self) -> Vec<VaultItem> {
        if self.unlocked_key.is_none() {
            return Vec::new();
        }
        self.read_index()
    }

    fn read_index(&self) -> Vec<VaultItem> {
        fs::read_to_string(self.index_path())
            .ok()
            .and_then(|s| serde_json::from_str::<Vec<VaultItem>>(&s).ok())
            .unwrap_or_default()
    }

    pub fn lock_file(&mut self, source_path: &Path) -> Result<Vec<VaultItem>, String> {
        let key = self
            .unlocked_key
            .ok_or_else(|| "Unlock Safe Vault with your PIN first.".to_string())?;
        reject_if_symlink(source_path)?;
        if !source_path.is_file() {
            return Err("Selected path is not a readable regular file.".to_string());
        }

        let raw_name = source_path
            .file_name()
            .and_then(|n| n.to_str())
            .ok_or_else(|| "Invalid file name".to_string())?;
        let name = sanitize_single_filename(raw_name)?;
        let size_bytes = source_path.metadata().map(|m| m.len()).unwrap_or(0);
        let id = format!("v-{}-{}", now_ms(), rand::random::<u16>());
        let dest = self.vault_dir.join(format!("{id}.nexvault"));

        stream_encrypt_file_v2(&key, source_path, &dest)?;

        let mut items = self.read_index();
        let prev_items = items.clone();
        items.insert(
            0,
            VaultItem {
                id,
                name,
                size_bytes,
                locked_at: format_clock_now(),
            },
        );
        if let Err(e) = self.save_items(&items) {
            let _ = fs::remove_file(&dest);
            return Err(e);
        }
        if let Err(e) = fs::remove_file(source_path) {
            let _ = self.save_items(&prev_items);
            let _ = fs::remove_file(&dest);
            return Err(format!(
                "Encrypted copy created, but failed to remove original file ({e}); rolled back."
            ));
        }

        Ok(items)
    }

    pub fn restore_item(&mut self, id: &str, dest_dir: &Path) -> Result<Vec<VaultItem>, String> {
        let key = self
            .unlocked_key
            .ok_or_else(|| "Unlock Safe Vault with your PIN first.".to_string())?;
        let mut items = self.read_index();
        let pos = items
            .iter()
            .position(|i| i.id == id)
            .ok_or_else(|| "Vault item not found.".to_string())?;
        let item = items.remove(pos);

        fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
        let clean_name = sanitize_single_filename(&item.name).unwrap_or_else(|_| "restored.bin".into());
        let existing = list_dir_names(dest_dir);
        let safe_name = resolve_name_conflict(&clean_name, &existing);
        let safe_id = sanitize_single_filename(&item.id)?;
        let enc_path = self.vault_dir.join(format!("{safe_id}.nexvault"));
        let out_path = dest_dir.join(safe_name);

        stream_decrypt_file(&key, &enc_path, &out_path)?;
        self.save_items(&items)?;
        let _ = fs::remove_file(&enc_path);
        Ok(items)
    }

    fn meta_path(&self) -> PathBuf {
        self.vault_dir.join("meta.json")
    }

    fn index_path(&self) -> PathBuf {
        self.vault_dir.join("index.json")
    }

    fn save_items(&self, items: &[VaultItem]) -> Result<(), String> {
        fs::create_dir_all(&self.vault_dir).map_err(|e| e.to_string())?;
        let encoded = serde_json::to_string_pretty(items).map_err(|e| e.to_string())?;
        atomic_write_bytes(&self.index_path(), encoded.as_bytes())
    }
}

/// Manages real file/folder Trash & Restore inside `data_dir/trash`.
pub struct DesktopTrash {
    trash_dir: PathBuf,
}

impl DesktopTrash {
    pub fn new(data_dir: &Path) -> Self {
        Self {
            trash_dir: data_dir.join("trash"),
        }
    }

    pub fn list(&self) -> Vec<TrashItem> {
        fs::read_to_string(self.index_path())
            .ok()
            .and_then(|s| serde_json::from_str::<Vec<TrashItem>>(&s).ok())
            .unwrap_or_default()
    }

    pub fn move_to_trash(&self, source_path: &Path) -> Result<Vec<TrashItem>, String> {
        reject_if_symlink(source_path)?;
        if !source_path.exists() {
            return Err("Source file no longer exists.".to_string());
        }
        fs::create_dir_all(&self.trash_dir).map_err(|e| e.to_string())?;
        let raw_name = source_path
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("trashed.bin");
        let name = sanitize_single_filename(raw_name).unwrap_or_else(|_| "trashed.bin".into());
        let size_bytes = compute_entry_size(source_path);
        let id = format!("tr-{}-{}", now_ms(), rand::random::<u16>());
        let dest = self.trash_dir.join(format!("{id}_{name}"));

        move_entry_cross_volume(source_path, &dest)?;

        let mut items = self.list();
        items.insert(
            0,
            TrashItem {
                id,
                name,
                original_path: source_path.to_string_lossy().to_string(),
                size_bytes,
                deleted_at: format_clock_now(),
            },
        );
        self.save(&items)?;
        Ok(items)
    }

    pub fn restore(&self, id: &str, fallback_dir: &Path) -> Result<Vec<TrashItem>, String> {
        let mut items = self.list();
        let pos = items
            .iter()
            .position(|i| i.id == id)
            .ok_or_else(|| "Trash item not found.".to_string())?;
        let item = items.remove(pos);

        let src = self.trash_dir.join(format!("{}_{}", item.id, item.name));
        if !src.exists() {
            self.save(&items)?;
            return Err("Trashed payload is missing from disk; removed stale entry.".to_string());
        }

        let target_parent = PathBuf::from(&item.original_path)
            .parent()
            .filter(|p| p.exists())
            .map(Path::to_path_buf)
            .unwrap_or_else(|| fallback_dir.to_path_buf());
        fs::create_dir_all(&target_parent).map_err(|e| e.to_string())?;
        let existing = list_dir_names(&target_parent);
        let clean = sanitize_single_filename(&item.name).unwrap_or_else(|_| "restored.bin".into());
        let final_path = target_parent.join(resolve_name_conflict(&clean, &existing));

        move_entry_cross_volume(&src, &final_path)?;
        self.save(&items)?;
        Ok(items)
    }

    pub fn empty(&self) -> Result<Vec<TrashItem>, String> {
        for item in self.list() {
            let p = self.trash_dir.join(format!("{}_{}", item.id, item.name));
            if p.is_dir() {
                let _ = fs::remove_dir_all(&p);
            } else {
                let _ = fs::remove_file(&p);
            }
        }
        let empty = Vec::new();
        self.save(&empty)?;
        Ok(empty)
    }

    fn index_path(&self) -> PathBuf {
        self.trash_dir.join("index.json")
    }

    fn save(&self, items: &[TrashItem]) -> Result<(), String> {
        fs::create_dir_all(&self.trash_dir).map_err(|e| e.to_string())?;
        let encoded = serde_json::to_string_pretty(items).map_err(|e| e.to_string())?;
        atomic_write_bytes(&self.index_path(), encoded.as_bytes())
    }
}

fn collect_dir_zip_bytes(dir: &Path, total: &mut u64, count: &mut usize) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            collect_dir_zip_bytes(&p, total, count);
        } else if ft.is_file() {
            if let Ok(meta) = entry.metadata() {
                *total = total.saturating_add(meta.len());
                *count += 1;
            }
        }
    }
}

fn compute_zip_input_stats(sources: &[PathBuf]) -> Result<(u64, usize), String> {
    let mut total = 0u64;
    let mut count = 0usize;
    for src in sources {
        reject_if_symlink(src)?;
        if src.is_file() {
            let meta = fs::metadata(src).map_err(|e| e.to_string())?;
            total = total.saturating_add(meta.len());
            count += 1;
        } else if src.is_dir() {
            collect_dir_zip_bytes(src, &mut total, &mut count);
        }
    }
    if count == 0 {
        return Err("No regular files found to compress.".to_string());
    }
    Ok((total, count))
}

/// Compresses selected files/directories into a `.zip` archive in `dest_dir` (skipping symlinks).
pub fn create_zip_archive(
    sources: &[PathBuf],
    dest_dir: &Path,
    archive_name: &str,
) -> Result<PathBuf, String> {
    if sources.is_empty() {
        return Err("Select at least one file or folder to compress.".to_string());
    }
    let (input_bytes, _) = compute_zip_input_stats(sources)?;
    fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
    let (_, avail_bytes) = query_disk_space(dest_dir);
    verify_sufficient_storage(input_bytes, avail_bytes).map_err(|e| e.to_string())?;

    let trimmed_name = archive_name.trim();
    let raw_name = if trimmed_name.is_empty() {
        "NexSend_Archive.zip".to_string()
    } else if trimmed_name.to_ascii_lowercase().ends_with(".zip") {
        trimmed_name.to_string()
    } else {
        format!("{trimmed_name}.zip")
    };
    let clean_name = sanitize_single_filename(&raw_name)?;
    let existing = list_dir_names(dest_dir);
    let final_name = resolve_name_conflict(&clean_name, &existing);
    let out_path = dest_dir.join(&final_name);
    let temp_path = dest_dir.join(format!(".{final_name}.{}.nexsend.tmp", std::process::id()));

    let res = (|| -> Result<(), String> {
        let out_file = File::create(&temp_path).map_err(|e| e.to_string())?;
        let mut writer = ZipWriter::new(out_file);
        let options = SimpleFileOptions::default()
            .compression_method(CompressionMethod::Deflated)
            .large_file(true);
        let mut buf = vec![0u8; 64 * 1024];

        let mut added = 0usize;
        for src in sources {
            reject_if_symlink(src)?;
            if src.is_file() {
                let entry_name = src
                    .file_name()
                    .and_then(|n| n.to_str())
                    .ok_or_else(|| "Invalid source file name".to_string())?;
                write_file_to_zip(&mut writer, src, entry_name, options, &mut buf)?;
                added += 1;
            } else if src.is_dir() {
                let root_name = src
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("Folder");
                added += add_dir_to_zip(&mut writer, src, Path::new(root_name), options, &mut buf)?;
            }
        }
        if added == 0 {
            return Err("No regular files found to compress.".to_string());
        }
        writer.finish().map_err(|e| e.to_string())?;
        fs::rename(&temp_path, &out_path).map_err(|e| e.to_string())?;
        Ok(())
    })();

    if let Err(err) = res {
        let _ = fs::remove_file(&temp_path);
        return Err(err);
    }
    Ok(out_path)
}

/// Extracts a `.zip` archive into a conflict-safe subfolder of `dest_dir` with Zip-Slip,
/// symlink, duplicate-entry, and Zip-Bomb size protections.
pub fn extract_zip_archive(archive_path: &Path, dest_dir: &Path) -> Result<Vec<String>, String> {
    reject_if_symlink(archive_path)?;
    let file = File::open(archive_path).map_err(|e| e.to_string())?;
    let mut archive = ZipArchive::new(file).map_err(|e| e.to_string())?;
    if archive.len() > MAX_ZIP_ENTRIES {
        return Err(format!(
            "Archive contains too many entries ({} > {MAX_ZIP_ENTRIES}).",
            archive.len()
        ));
    }

    fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
    let stem = archive_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Extracted");
    let clean_stem = sanitize_single_filename(stem).unwrap_or_else(|_| "Extracted".into());
    let existing = list_dir_names(dest_dir);
    let folder_name = resolve_name_conflict(&clean_stem, &existing);
    let extract_root = dest_dir.join(folder_name);
    fs::create_dir_all(&extract_root).map_err(|e| e.to_string())?;

    let mut seen_rel = BTreeSet::new();
    let mut total_extracted: u64 = 0;
    let mut extracted = Vec::new();

    let run = (|| -> Result<(), String> {
        for i in 0..archive.len() {
            let entry = archive.by_index(i).map_err(|e| e.to_string())?;
            if entry.is_dir() || entry.is_symlink() {
                continue;
            }
            if entry.size() > MAX_ZIP_ENTRY_BYTES {
                return Err("Archive entry exceeds maximum 2 GiB safety limit.".to_string());
            }
            let Ok(clean_rel) = sanitize_relative_path(entry.name()) else {
                continue;
            };
            #[cfg(any(target_os = "windows", target_os = "macos"))]
            let norm_key = clean_rel.replace('\\', "/").to_ascii_lowercase();
            #[cfg(not(any(target_os = "windows", target_os = "macos")))]
            let norm_key = clean_rel.replace('\\', "/");
            if !seen_rel.insert(norm_key) {
                return Err(format!("Archive contains duplicate path entry: {clean_rel}"));
            }
            let target_path = extract_root.join(&clean_rel);
            if let Some(parent) = target_path.parent() {
                fs::create_dir_all(parent).map_err(|e| e.to_string())?;
            }

            let mut out = File::create(&target_path).map_err(|e| e.to_string())?;
            let remaining = MAX_ZIP_TOTAL_BYTES.saturating_sub(total_extracted);
            let entry_cap = MAX_ZIP_ENTRY_BYTES.min(remaining);
            let mut limited = entry.take(entry_cap.saturating_add(1));
            let written = std::io::copy(&mut limited, &mut out).map_err(|e| e.to_string())?;
            if written > entry_cap {
                return Err(
                    "Archive extraction aborted: uncompressed data exceeds safety limit (possible zip bomb)."
                        .to_string(),
                );
            }
            total_extracted = total_extracted.saturating_add(written);
            extracted.push(target_path.to_string_lossy().to_string());
        }
        Ok(())
    })();

    if let Err(err) = run {
        let _ = fs::remove_dir_all(&extract_root);
        return Err(err);
    }
    Ok(extracted)
}

pub fn list_download_entries(download_dir: &Path) -> Vec<DesktopFileEntry> {
    let mut entries = Vec::new();
    collect_files_recursive(download_dir, &mut entries);
    entries.sort_by(|a, b| b.modified_ms.cmp(&a.modified_ms));
    entries
}

pub fn analyze_desktop_storage(download_dir: &Path) -> DesktopStorageReport {
    let _ = fs::create_dir_all(download_dir);
    let (total_bytes, free_bytes) = query_disk_space(download_dir);
    let used_bytes = total_bytes.saturating_sub(free_bytes);

    let mut category_bytes: BTreeMap<String, u64> = BTreeMap::new();
    let mut downloads_bytes = 0u64;
    let mut junk_bytes = 0u64;
    walk_storage_stats(
        download_dir,
        &mut downloads_bytes,
        &mut junk_bytes,
        &mut category_bytes,
    );

    DesktopStorageReport {
        total_bytes,
        free_bytes,
        used_bytes,
        downloads_bytes,
        junk_bytes,
        category_bytes,
    }
}

pub fn clean_desktop_junk(download_dir: &Path) -> u64 {
    let mut reclaimed = 0u64;
    clean_junk_recursive(download_dir, &mut reclaimed);
    reclaimed
}

pub fn pick_paths_native(pick_folder: bool) -> Vec<String> {
    if pick_folder {
        rfd::FileDialog::new()
            .pick_folder()
            .map(|p| vec![p.to_string_lossy().to_string()])
            .unwrap_or_default()
    } else {
        rfd::FileDialog::new()
            .pick_files()
            .unwrap_or_default()
            .into_iter()
            .map(|p| p.to_string_lossy().to_string())
            .collect()
    }
}

fn reject_if_symlink(path: &Path) -> Result<(), String> {
    let meta = fs::symlink_metadata(path).map_err(|e| format!("Cannot inspect path: {e}"))?;
    if meta.file_type().is_symlink() {
        return Err("Symbolic links are rejected for security.".to_string());
    }
    Ok(())
}

fn sanitize_single_filename(raw: &str) -> Result<String, String> {
    let clean = sanitize_relative_path(raw).map_err(|e| e.user_message())?;
    if clean.contains('/') || clean.contains('\\') {
        return Err("File name must not contain directory separators.".to_string());
    }
    if clean.is_empty() {
        return Err("File name cannot be empty.".to_string());
    }
    Ok(clean)
}

fn atomic_write_bytes(target: &Path, bytes: &[u8]) -> Result<(), String> {
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let tmp = target.with_extension(format!("tmp.{}", rand::random::<u32>()));
    {
        let mut f = File::create(&tmp).map_err(|e| e.to_string())?;
        if let Err(e) = f.write_all(bytes).and_then(|_| f.sync_all()) {
            let _ = fs::remove_file(&tmp);
            return Err(e.to_string());
        }
    }
    if target.exists() {
        let _ = fs::remove_file(target);
    }
    if let Err(e) = fs::rename(&tmp, target) {
        let _ = fs::remove_file(&tmp);
        return Err(e.to_string());
    }
    Ok(())
}

fn compute_entry_size(path: &Path) -> u64 {
    let Ok(meta) = fs::symlink_metadata(path) else {
        return 0;
    };
    if meta.file_type().is_symlink() {
        return 0;
    }
    if meta.is_file() {
        return meta.len();
    }
    if meta.is_dir() {
        let mut total = 0u64;
        if let Ok(rd) = fs::read_dir(path) {
            for e in rd.flatten() {
                total = total.saturating_add(compute_entry_size(&e.path()));
            }
        }
        return total;
    }
    0
}

fn copy_dir_recursive_no_symlinks(src: &Path, dst: &Path) -> Result<(), String> {
    fs::create_dir_all(dst).map_err(|e| e.to_string())?;
    let rd = fs::read_dir(src).map_err(|e| e.to_string())?;
    for entry in rd {
        let entry = entry.map_err(|e| e.to_string())?;
        let p = entry.path();
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let target = dst.join(entry.file_name());
        if ft.is_dir() {
            copy_dir_recursive_no_symlinks(&p, &target)?;
        } else if ft.is_file() {
            fs::copy(&p, &target).map_err(|e| e.to_string())?;
        }
    }
    Ok(())
}

fn move_entry_cross_volume(src: &Path, dst: &Path) -> Result<(), String> {
    if fs::rename(src, dst).is_ok() {
        return Ok(());
    }
    let meta = fs::symlink_metadata(src).map_err(|e| e.to_string())?;
    if meta.is_dir() {
        if let Err(e) = copy_dir_recursive_no_symlinks(src, dst) {
            let _ = fs::remove_dir_all(dst);
            return Err(e);
        }
        fs::remove_dir_all(src).map_err(|e| {
            let _ = fs::remove_dir_all(dst);
            e.to_string()
        })
    } else {
        fs::copy(src, dst).map_err(|e| e.to_string())?;
        fs::remove_file(src).map_err(|e| {
            let _ = fs::remove_file(dst);
            e.to_string()
        })
    }
}

fn write_file_to_zip<W: Write + std::io::Seek>(
    writer: &mut ZipWriter<W>,
    src: &Path,
    entry_name: &str,
    options: SimpleFileOptions,
    buf: &mut [u8],
) -> Result<(), String> {
    writer
        .start_file(entry_name.replace('\\', "/"), options)
        .map_err(|e| e.to_string())?;
    let mut f = File::open(src).map_err(|e| e.to_string())?;
    loop {
        let n = f.read(buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        writer.write_all(&buf[..n]).map_err(|e| e.to_string())?;
    }
    Ok(())
}

fn add_dir_to_zip<W: Write + std::io::Seek>(
    writer: &mut ZipWriter<W>,
    dir: &Path,
    rel_prefix: &Path,
    options: SimpleFileOptions,
    buf: &mut [u8],
) -> Result<usize, String> {
    let Ok(rd) = fs::read_dir(dir) else {
        return Ok(0);
    };
    let mut count = 0usize;
    for entry in rd.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let p = entry.path();
        let rel = rel_prefix.join(entry.file_name());
        if ft.is_dir() {
            count += add_dir_to_zip(writer, &p, &rel, options, buf)?;
        } else if ft.is_file() {
            write_file_to_zip(writer, &p, &rel.to_string_lossy(), options, buf)?;
            count += 1;
        }
    }
    Ok(count)
}

fn collect_files_recursive(dir: &Path, out: &mut Vec<DesktopFileEntry>) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            collect_files_recursive(&p, out);
        } else if ft.is_file() {
            let name = entry.file_name().to_string_lossy().to_string();
            let lower = name.to_ascii_lowercase();
            if is_nexsend_temp_artifact(&lower) {
                continue;
            }
            let meta = entry.metadata().ok();
            let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
            let modified_ms = meta
                .and_then(|m| m.modified().ok())
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or(0);
            out.push(DesktopFileEntry {
                category: classify_file(&name).to_string(),
                name,
                path: p.to_string_lossy().to_string(),
                size_bytes,
                modified_ms,
            });
        }
    }
}

fn is_nexsend_temp_artifact(lower: &str) -> bool {
    lower.ends_with(".nexsend.part")
        || (lower.contains(".nexsend.") && lower.ends_with(".part"))
        || lower.ends_with(".resume.json")
        || lower.ends_with(".nexsend.resume.tmp")
}

fn walk_storage_stats(
    dir: &Path,
    total: &mut u64,
    junk: &mut u64,
    cats: &mut BTreeMap<String, u64>,
) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            walk_storage_stats(&p, total, junk, cats);
        } else if ft.is_file() {
            let name = entry.file_name().to_string_lossy().to_string();
            let lower = name.to_ascii_lowercase();
            let len = entry.metadata().map(|m| m.len()).unwrap_or(0);
            *total = total.saturating_add(len);
            if is_nexsend_temp_artifact(&lower) || lower.ends_with(".tmp") || lower.ends_with(".log")
            {
                *junk = junk.saturating_add(len);
            } else {
                let cat = classify_file(&name).to_string();
                *cats.entry(cat).or_insert(0) += len;
            }
        }
    }
}

fn clean_junk_recursive(dir: &Path, reclaimed: &mut u64) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for entry in rd.flatten() {
        let Ok(ft) = entry.file_type() else {
            continue;
        };
        if ft.is_symlink() {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            clean_junk_recursive(&p, reclaimed);
        } else if ft.is_file() {
            let lower = entry.file_name().to_string_lossy().to_ascii_lowercase();
            if is_nexsend_temp_artifact(&lower) || lower.ends_with(".tmp") {
                let len = entry.metadata().map(|m| m.len()).unwrap_or(0);
                if fs::remove_file(&p).is_ok() {
                    *reclaimed = reclaimed.saturating_add(len);
                }
            }
        }
    }
}

fn classify_file(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    if lower.ends_with(".jpg")
        || lower.ends_with(".jpeg")
        || lower.ends_with(".png")
        || lower.ends_with(".webp")
        || lower.ends_with(".gif")
    {
        "Photos"
    } else if lower.ends_with(".mp4")
        || lower.ends_with(".mkv")
        || lower.ends_with(".mov")
        || lower.ends_with(".webm")
    {
        "Videos"
    } else if lower.ends_with(".mp3")
        || lower.ends_with(".wav")
        || lower.ends_with(".flac")
        || lower.ends_with(".m4a")
    {
        "Audio"
    } else if lower.ends_with(".pdf")
        || lower.ends_with(".doc")
        || lower.ends_with(".docx")
        || lower.ends_with(".txt")
        || lower.ends_with(".md")
    {
        "Documents"
    } else if lower.ends_with(".exe")
        || lower.ends_with(".msi")
        || lower.ends_with(".apk")
        || lower.ends_with(".deb")
        || lower.ends_with(".appimage")
    {
        "Apps"
    } else if lower.ends_with(".zip")
        || lower.ends_with(".7z")
        || lower.ends_with(".tar")
        || lower.ends_with(".gz")
    {
        "Archived"
    } else {
        "Other"
    }
}

fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut padded_key = [0u8; 64];
    if key.len() > 64 {
        let hashed = Sha256::digest(key);
        padded_key[..32].copy_from_slice(&hashed);
    } else {
        padded_key[..key.len()].copy_from_slice(key);
    }

    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= padded_key[i];
        opad[i] ^= padded_key[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let out: [u8; 32] = outer.finalize().into();

    padded_key.zeroize();
    ipad.zeroize();
    opad.zeroize();
    out
}

/// RFC 8018 PBKDF2-HMAC-SHA256 deriving a 256-bit Safe Vault key.
fn derive_vault_key_pbkdf2(pin: &str, salt: &[u8], iterations: u32) -> [u8; 32] {
    let mut msg = Vec::with_capacity(salt.len() + 4);
    msg.extend_from_slice(salt);
    msg.extend_from_slice(&1u32.to_be_bytes());

    let mut u = hmac_sha256(pin.as_bytes(), &msg);
    let mut dk = u;
    for _ in 1..iterations {
        u = hmac_sha256(pin.as_bytes(), &u);
        for (acc, byte) in dk.iter_mut().zip(u.iter()) {
            *acc ^= *byte;
        }
    }
    u.zeroize();
    msg.zeroize();
    dk
}

fn derive_vault_key_legacy(pin: &str, salt: &[u8]) -> [u8; 32] {
    let mut initial = blake3::Hasher::new();
    initial.update(b"NEXSEND-VAULT-KDF-V1");
    initial.update(salt);
    initial.update(pin.as_bytes());
    let mut state: [u8; 32] = initial.finalize().into();
    for _ in 0..50_000 {
        let mut round = blake3::Hasher::new_keyed(&state);
        round.update(salt);
        state = round.finalize().into();
    }
    state
}

fn derive_file_subkey(master_key: &[u8; 32], file_salt: &[u8; 16]) -> [u8; 32] {
    let mut h = blake3::Hasher::new_keyed(master_key);
    h.update(b"NEXSEND-VAULT-FILE-V2");
    h.update(file_salt);
    h.finalize().into()
}

fn compute_verifier(key: &[u8; 32]) -> String {
    let mut h = blake3::Hasher::new_keyed(key);
    h.update(b"NEXSEND-VAULT-VERIFY");
    h.finalize().to_hex().to_string()
}

fn constant_time_eq_hex(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn make_chunk_aad(chunk_idx: u64, is_final: bool) -> [u8; 9] {
    let mut aad = [0u8; 9];
    aad[..8].copy_from_slice(&chunk_idx.to_le_bytes());
    aad[8] = if is_final { 1 } else { 0 };
    aad
}

fn stream_encrypt_file_v2(master_key: &[u8; 32], src: &Path, dst: &Path) -> Result<(), String> {
    let file_salt: [u8; 16] = rand::random();
    let mut subkey = derive_file_subkey(master_key, &file_salt);
    let cipher = ChaCha20Poly1305::new(Key::from_slice(&subkey));
    let nonce_prefix: [u8; 4] = rand::random();
    let tmp_dst = dst.with_extension(format!("nexvault.tmp.{}", rand::random::<u32>()));

    let res = (|| -> Result<(), String> {
        let mut in_f = File::open(src).map_err(|e| e.to_string())?;
        let mut out_f = File::create(&tmp_dst).map_err(|e| e.to_string())?;
        out_f.write_all(VAULT_MAGIC_V2).map_err(|e| e.to_string())?;
        out_f.write_all(&file_salt).map_err(|e| e.to_string())?;
        out_f.write_all(&nonce_prefix).map_err(|e| e.to_string())?;

        let mut buf = vec![0u8; VAULT_CHUNK_SIZE + 1];
        let mut chunk_idx = 0u64;

        // Read first slice; we keep a 1-byte lookahead or emit an explicit final chunk if EOF.
        let mut carry = read_full_or_eof(&mut in_f, &mut buf[..VAULT_CHUNK_SIZE])?;
        loop {
            let mut next_buf = vec![0u8; VAULT_CHUNK_SIZE];
            let next_n = read_full_or_eof(&mut in_f, &mut next_buf)?;
            let is_final = next_n == 0;
            let mut nonce_bytes = [0u8; 12];
            nonce_bytes[..4].copy_from_slice(&nonce_prefix);
            nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());
            let aad = make_chunk_aad(chunk_idx, is_final);
            let ct = cipher
                .encrypt(
                    Nonce::from_slice(&nonce_bytes),
                    Payload {
                        msg: &buf[..carry],
                        aad: &aad,
                    },
                )
                .map_err(|_| "Vault encryption failed".to_string())?;
            out_f
                .write_all(&(ct.len() as u32).to_le_bytes())
                .map_err(|e| e.to_string())?;
            out_f.write_all(&ct).map_err(|e| e.to_string())?;
            chunk_idx += 1;

            if is_final {
                next_buf.zeroize();
                break;
            }
            buf[..next_n].copy_from_slice(&next_buf[..next_n]);
            next_buf.zeroize();
            carry = next_n;
        }
        buf.zeroize();
        out_f.sync_all().map_err(|e| e.to_string())?;
        Ok(())
    })();

    subkey.zeroize();

    if let Err(err) = res {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err);
    }
    if let Err(err) = fs::rename(&tmp_dst, dst) {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err.to_string());
    }
    Ok(())
}

fn read_full_or_eof(reader: &mut File, buf: &mut [u8]) -> Result<usize, String> {
    let mut offset = 0usize;
    while offset < buf.len() {
        let n = reader.read(&mut buf[offset..]).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        offset += n;
    }
    Ok(offset)
}

fn stream_decrypt_file(master_key: &[u8; 32], src: &Path, dst: &Path) -> Result<(), String> {
    let mut in_f = File::open(src).map_err(|e| e.to_string())?;
    let mut magic = [0u8; 6];
    in_f.read_exact(&mut magic).map_err(|e| e.to_string())?;

    let tmp_dst = dst.with_extension(format!("restore.tmp.{}", rand::random::<u32>()));
    let res = if &magic == VAULT_MAGIC_V2 {
        let mut rest_hdr = [0u8; 20];
        in_f.read_exact(&mut rest_hdr).map_err(|e| e.to_string())?;
        let mut file_salt = [0u8; 16];
        file_salt.copy_from_slice(&rest_hdr[..16]);
        let mut nonce_prefix = [0u8; 4];
        nonce_prefix.copy_from_slice(&rest_hdr[16..20]);

        let mut subkey = derive_file_subkey(master_key, &file_salt);
        let r = decrypt_chunks_v2(&subkey, &nonce_prefix, &mut in_f, &tmp_dst);
        subkey.zeroize();
        r
    } else if &magic == VAULT_MAGIC_V1 {
        let mut nonce_prefix = [0u8; 4];
        in_f.read_exact(&mut nonce_prefix)
            .map_err(|e| e.to_string())?;
        decrypt_chunks_v1(master_key, &nonce_prefix, &mut in_f, &tmp_dst)
    } else {
        Err("Corrupted Safe Vault file header.".to_string())
    };

    if let Err(err) = res {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err);
    }
    if let Err(err) = fs::rename(&tmp_dst, dst) {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err.to_string());
    }
    Ok(())
}

fn decrypt_chunks_v2(
    file_key: &[u8; 32],
    nonce_prefix: &[u8; 4],
    in_f: &mut File,
    tmp_dst: &Path,
) -> Result<(), String> {
    let cipher = ChaCha20Poly1305::new(Key::from_slice(file_key));
    let mut out_f = File::create(tmp_dst).map_err(|e| e.to_string())?;
    let mut chunk_idx = 0u64;
    let mut len_buf = [0u8; 4];
    let mut saw_final = false;

    loop {
        match in_f.read_exact(&mut len_buf) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                if saw_final {
                    break;
                }
                return Err("Vault file is truncated or incomplete.".to_string());
            }
            Err(e) => return Err(e.to_string()),
        }
        if saw_final {
            return Err("Unexpected trailing data after final Safe Vault chunk.".to_string());
        }
        let ct_len = u32::from_le_bytes(len_buf) as usize;
        if ct_len > VAULT_CHUNK_SIZE + 1024 {
            return Err("Invalid Safe Vault chunk length.".to_string());
        }
        let mut ct = vec![0u8; ct_len];
        in_f.read_exact(&mut ct).map_err(|e| e.to_string())?;

        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[..4].copy_from_slice(nonce_prefix);
        nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());

        let aad_non_final = make_chunk_aad(chunk_idx, false);
        let aad_final = make_chunk_aad(chunk_idx, true);

        let pt = if let Ok(p) = cipher.decrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: ct.as_slice(),
                aad: &aad_non_final,
            },
        ) {
            p
        } else if let Ok(p) = cipher.decrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: ct.as_slice(),
                aad: &aad_final,
            },
        ) {
            saw_final = true;
            p
        } else {
            return Err("Vault decryption failed — wrong PIN or tampered file.".to_string());
        };
        out_f.write_all(&pt).map_err(|e| e.to_string())?;
        chunk_idx += 1;
    }
    out_f.sync_all().map_err(|e| e.to_string())
}

fn decrypt_chunks_v1(
    master_key: &[u8; 32],
    nonce_prefix: &[u8; 4],
    in_f: &mut File,
    tmp_dst: &Path,
) -> Result<(), String> {
    let cipher = ChaCha20Poly1305::new(Key::from_slice(master_key));
    let mut out_f = File::create(tmp_dst).map_err(|e| e.to_string())?;
    let mut chunk_idx = 0u64;
    let mut len_buf = [0u8; 4];
    loop {
        match in_f.read_exact(&mut len_buf) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.to_string()),
        }
        let ct_len = u32::from_le_bytes(len_buf) as usize;
        if ct_len > VAULT_CHUNK_SIZE + 1024 {
            return Err("Invalid Safe Vault chunk length.".to_string());
        }
        let mut ct = vec![0u8; ct_len];
        in_f.read_exact(&mut ct).map_err(|e| e.to_string())?;
        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[..4].copy_from_slice(nonce_prefix);
        nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());
        let pt = cipher
            .decrypt(Nonce::from_slice(&nonce_bytes), ct.as_slice())
            .map_err(|_| "Vault decryption failed — wrong PIN or tampered file.".to_string())?;
        out_f.write_all(&pt).map_err(|e| e.to_string())?;
        chunk_idx += 1;
    }
    out_f.sync_all().map_err(|e| e.to_string())
}

fn list_dir_names(dir: &Path) -> BTreeSet<String> {
    let mut set = BTreeSet::new();
    if let Ok(rd) = fs::read_dir(dir) {
        for e in rd.flatten() {
            set.insert(e.file_name().to_string_lossy().to_string());
        }
    }
    set
}

#[cfg(target_os = "windows")]
pub fn query_disk_space(path: &Path) -> (u64, u64) {
    use std::os::windows::ffi::OsStrExt;
    extern "system" {
        fn GetDiskFreeSpaceExW(
            lpDirectoryName: *const u16,
            lpFreeBytesAvailableToCaller: *mut u64,
            lpTotalNumberOfBytes: *mut u64,
            lpTotalNumberOfFreeBytes: *mut u64,
        ) -> i32;
    }
    let wide: Vec<u16> = path
        .as_os_str()
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let mut avail = 0u64;
    let mut total = 0u64;
    let mut free = 0u64;
    let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), &mut avail, &mut total, &mut free) };
    if ok != 0 && total > 0 {
        (total, avail)
    } else {
        (256 * 1024 * 1024 * 1024, 64 * 1024 * 1024 * 1024)
    }
}

#[cfg(not(target_os = "windows"))]
pub fn query_disk_space(path: &Path) -> (u64, u64) {
    if let Ok(out) = std::process::Command::new("df")
        .arg("-Pk")
        .arg(path)
        .output()
    {
        let txt = String::from_utf8_lossy(&out.stdout);
        if let Some(line) = txt.lines().nth(1) {
            let cols: Vec<&str> = line.split_whitespace().collect();
            if cols.len() >= 4 {
                if let (Ok(total_kb), Ok(avail_kb)) =
                    (cols[1].parse::<u64>(), cols[3].parse::<u64>())
                {
                    return (total_kb * 1024, avail_kb * 1024);
                }
            }
        }
    }
    (256 * 1024 * 1024 * 1024, 64 * 1024 * 1024 * 1024)
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn format_clock_now() -> String {
    let secs = (now_ms() / 1000) % 86400;
    let h = secs / 3600;
    let m = (secs % 3600) / 60;
    format!("{h:02}:{m:02} UTC")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_vault_rejects_truncation_and_relocks() {
        let dir = std::env::temp_dir().join(format!("nx_v2_test_{}", rand::random::<u32>()));
        let dl = dir.join("dl");
        fs::create_dir_all(&dl).unwrap();

        let src = dl.join("payload.bin");
        let payload = vec![0xABu8; 150_000]; // spans 3 chunks
        fs::write(&src, &payload).unwrap();

        let mut vault = DesktopVault::new(&dir);
        vault.setup_or_unlock("4321").unwrap();
        let locked = vault.lock_file(&src).unwrap();
        assert_eq!(locked.len(), 1);
        assert!(!src.exists());

        // Truncate ciphertext file to verify final-chunk AAD check catches truncation
        let enc_path = dir.join("vault").join(format!("{}.nexvault", locked[0].id));
        let original_ct = fs::read(&enc_path).unwrap();
        fs::write(&enc_path, &original_ct[..original_ct.len() / 2]).unwrap();
        assert!(vault.restore_item(&locked[0].id, &dl).is_err());

        // Restore untouched encrypted bytes and verify exact roundtrip
        fs::write(&enc_path, &original_ct).unwrap();
        vault.lock_vault();
        assert!(!vault.status().unlocked);
        vault.setup_or_unlock("4321").unwrap();
        vault.restore_item(&locked[0].id, &dl).unwrap();
        assert_eq!(fs::read(&src).unwrap(), payload);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_trash_directory_and_zip_duplicate_rejection() {
        let dir = std::env::temp_dir().join(format!("nx_trash_zip_{}", rand::random::<u32>()));
        let dl = dir.join("dl");
        let sub = dl.join("MyFolder");
        fs::create_dir_all(&sub).unwrap();
        fs::write(sub.join("a.txt"), b"hello").unwrap();

        let trash = DesktopTrash::new(&dir);
        let trashed = trash.move_to_trash(&sub).unwrap();
        assert!(!sub.exists());
        trash.restore(&trashed[0].id, &dl).unwrap();
        assert!(sub.join("a.txt").exists());

        // Build a zip with two entries whose normalized relative paths collide.
        let dup_zip = dl.join("dup.zip");
        {
            let f = File::create(&dup_zip).unwrap();
            let mut zw = ZipWriter::new(f);
            let opts = SimpleFileOptions::default();
            zw.start_file("sub/same.txt", opts).unwrap();
            zw.write_all(b"first").unwrap();
            zw.start_file("sub\\same.txt", opts).unwrap();
            zw.write_all(b"second").unwrap();
            zw.finish().unwrap();
        }
        assert!(extract_zip_archive(&dup_zip, &dl).is_err());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_create_zip_archive_atomic_and_storage_preflight() {
        let dir = std::env::temp_dir().join(format!("nx_zip_preflight_{}", rand::random::<u32>()));
        let src_dir = dir.join("src");
        let dst_dir = dir.join("out");
        fs::create_dir_all(&src_dir).unwrap();
        fs::create_dir_all(&dst_dir).unwrap();

        let file_a = src_dir.join("alpha.txt");
        fs::write(&file_a, b"Alpha archive payload").unwrap();

        let (input_bytes, count) = compute_zip_input_stats(std::slice::from_ref(&src_dir)).unwrap();
        assert_eq!(count, 1);
        assert_eq!(input_bytes, 21);

        // Storage preflight rejects huge archive requests exceeding available bytes + 32 MiB margin
        assert!(verify_sufficient_storage(u64::MAX / 2, 64 * 1024).is_err());

        let archive_path = create_zip_archive(&[src_dir], &dst_dir, "bundle").unwrap();
        assert!(archive_path.exists());
        assert!(archive_path.to_string_lossy().ends_with(".zip"));

        // Verify no leftover atomic temp files remain in destination directory
        for entry in fs::read_dir(&dst_dir).unwrap().flatten() {
            let name = entry.file_name().to_string_lossy().to_string();
            assert!(!name.contains(".nexsend.tmp"), "stale temp file found: {name}");
        }

        // Verify archive can be opened and extracted back cleanly
        let extracted = extract_zip_archive(&archive_path, &dst_dir).unwrap();
        assert_eq!(extracted.len(), 1);
        assert_eq!(fs::read(&extracted[0]).unwrap(), b"Alpha archive payload");

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_vault_lockout_persists_across_restarts() {
        let dir = std::env::temp_dir().join(format!("nx_v_lock_{}", rand::random::<u32>()));
        fs::create_dir_all(&dir).unwrap();

        let mut vault = DesktopVault::new(&dir);
        vault.setup_or_unlock("9876").unwrap();
        vault.lock_vault();

        // Fail 3 times -> triggers persisted lockout
        for _ in 0..3 {
            assert!(vault.setup_or_unlock("0000").is_err());
        }
        drop(vault);

        // Recreate DesktopVault from disk (simulating app restart): lockout must still hold
        let mut reopened = DesktopVault::new(&dir);
        let err = reopened.setup_or_unlock("9876").unwrap_err();
        assert!(err.contains("Too many incorrect PIN attempts"), "unexpected err: {err}");

        let _ = fs::remove_dir_all(&dir);
    }
}
