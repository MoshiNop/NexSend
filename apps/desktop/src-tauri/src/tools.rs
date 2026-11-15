//! Desktop OS utilities for NexSend: encrypted Safe Vault, Trash & Restore,
//! Storage Analyzer, and native file/folder dialogs.

use nexsend_core::transfer::{resolve_name_conflict, sanitize_relative_path};
use nexsend_core::vault::{
    compute_verifier, constant_time_eq_hex, derive_vault_key_legacy, derive_vault_key_pbkdf2,
    stream_decrypt_file, stream_encrypt_file_v2, VAULT_PBKDF2_ROUNDS,
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use zeroize::Zeroize;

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
            let wait_secs = (self.locked_until_ms - now).div_ceil(1000);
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

pub fn list_download_entries(download_dir: &Path) -> Vec<DesktopFileEntry> {
    let mut entries = Vec::new();
    collect_files_recursive(download_dir, &mut entries);
    entries.sort_by_key(|b| std::cmp::Reverse(b.modified_ms));
    entries
}

pub fn analyze_desktop_storage(download_dir: &Path) -> DesktopStorageReport {
    let _ = fs::create_dir_all(download_dir);
    let (total_bytes, free_bytes) = query_disk_space(download_dir);
    let used_bytes = total_bytes.saturating_sub(free_bytes);

    let mut category_bytes: BTreeMap<String, u64> = BTreeMap::new();
    let mut downloads_bytes = 0u64;
    walk_storage_stats(download_dir, &mut downloads_bytes, &mut category_bytes);

    DesktopStorageReport {
        total_bytes,
        free_bytes,
        used_bytes,
        downloads_bytes,
        category_bytes,
    }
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

fn walk_storage_stats(dir: &Path, total: &mut u64, cats: &mut BTreeMap<String, u64>) {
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
            walk_storage_stats(&p, total, cats);
        } else if ft.is_file() {
            let name = entry.file_name().to_string_lossy().to_string();
            let lower = name.to_ascii_lowercase();
            let len = entry.metadata().map(|m| m.len()).unwrap_or(0);
            *total = total.saturating_add(len);
            if !is_nexsend_temp_artifact(&lower) {
                let cat = classify_file(&name).to_string();
                *cats.entry(cat).or_insert(0) += len;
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

fn list_dir_names(dir: &Path) -> std::collections::BTreeSet<String> {
    let mut set = std::collections::BTreeSet::new();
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
    fn test_trash_directory_restore_roundtrip() {
        let dir = std::env::temp_dir().join(format!("nx_trash_dir_{}", rand::random::<u32>()));
        let dl = dir.join("dl");
        let sub = dl.join("MyFolder");
        fs::create_dir_all(&sub).unwrap();
        fs::write(sub.join("a.txt"), b"hello").unwrap();

        let trash = DesktopTrash::new(&dir);
        let trashed = trash.move_to_trash(&sub).unwrap();
        assert!(!sub.exists());
        trash.restore(&trashed[0].id, &dl).unwrap();
        assert!(sub.join("a.txt").exists());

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
