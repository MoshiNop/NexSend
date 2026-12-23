//! Desktop OS utilities for NexSend: OS-protected state persistence (DPAPI / 0600),
//! encrypted Safe Vault (`NXVLT3` 16 MiB memory-hard KDF + AEAD `index.nxvault`),
//! native OS Recycle Bin / FreeDesktop Trash, Storage Analyzer, Clipboard Paste,
//! Autostart management, polite native notifications, and native file/folder dialogs.

use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};
use nexsend_core::error::{CoreError, CoreResult};
use nexsend_core::identity::{DeviceFormFactor, DevicePlatform};
use nexsend_core::persistence::{PersistedCoreState, StatePersistenceManager};
use nexsend_core::settings::AppSettings;
use nexsend_core::transfer::{resolve_name_conflict, sanitize_relative_path};
use nexsend_core::vault::{
    compute_verifier, constant_time_eq_hex, derive_vault_key_legacy, derive_vault_key_pbkdf2,
    stream_decrypt_file, stream_encrypt_file_v2,
};
use nexsend_core::{NexSendCore, PlatformHardwareAdapter};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};
use uuid::Uuid;
use zeroize::Zeroize;

const VAULT_INDEX_MAGIC: &[u8; 7] = b"NXVIDX1";
const VAULT_INDEX_AAD: &[u8] = b"NEXSEND-VAULT-INDEX-AAD-V1";
const VAULT_KDF_V3_MEM_KIB: u32 = 16 * 1024; // 16 MiB
const VAULT_KDF_V3_PASSES: u32 = 3;
pub const DPAPI_SENTINEL: &str = "DPAPI_SEALED";
pub const IDENTITY_DPAPI_FILENAME: &str = "nexsend-identity.dpapi";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultItem {
    pub id: String,
    pub name: String,
    pub size_bytes: u64,
    pub locked_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct VaultEntryInternal {
    id: String,
    name: String,
    size_bytes: u64,
    locked_at: String,
    #[serde(default)]
    storage_file: String,
}

impl VaultEntryInternal {
    fn to_public(&self) -> VaultItem {
        VaultItem {
            id: self.id.clone(),
            name: self.name.clone(),
            size_bytes: self.size_bytes,
            locked_at: self.locked_at.clone(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct VaultMeta {
    salt_hex: String,
    verifier_hex: String,
    #[serde(default)]
    kdf_version: u32,
    #[serde(default)]
    kdf_alg: String,
    #[serde(default)]
    iterations: u32,
    #[serde(default)]
    memory_kib: u32,
    #[serde(default)]
    passes: u32,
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
    #[serde(default)]
    pub modified_display: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct TempCleanupResult {
    pub removed_files: usize,
    pub reclaimed_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DesktopStorageReport {
    pub total_bytes: u64,
    pub free_bytes: u64,
    pub used_bytes: u64,
    pub downloads_bytes: u64,
    #[serde(default)]
    pub part_files_bytes: u64,
    #[serde(default)]
    pub vault_bytes: u64,
    #[serde(default)]
    pub trash_bytes: u64,
    pub category_bytes: BTreeMap<String, u64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum ClipboardPastePayload {
    Files { paths: Vec<String> },
    Image { path: String },
    Text { text: String },
    Empty,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AutostartStatus {
    pub enabled: bool,
    pub minimized: bool,
}

fn state_dir_lock(data_dir: &Path) -> Arc<Mutex<()>> {
    static DIR_LOCKS: OnceLock<Mutex<HashMap<PathBuf, Arc<Mutex<()>>>>> = OnceLock::new();
    let map = DIR_LOCKS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut guard = map.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .entry(data_dir.to_path_buf())
        .or_insert_with(|| Arc::new(Mutex::new(())))
        .clone()
}

// ============================================================================
// OS-Protected Identity Secret at Rest (Windows DPAPI + Unix 0600)
// ============================================================================

#[cfg(windows)]
const DPAPI_ENTROPY: &[u8] = b"NexSend-Desktop-Identity-Secret-v1";

#[cfg(windows)]
pub fn dpapi_protect(plaintext: &[u8]) -> Result<Vec<u8>, String> {
    use windows_sys::Win32::Foundation::LocalFree;
    use windows_sys::Win32::Security::Cryptography::{
        CryptProtectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };

    let in_blob = CRYPT_INTEGER_BLOB {
        cbData: plaintext.len() as u32,
        pbData: plaintext.as_ptr() as *mut u8,
    };
    let entropy_blob = CRYPT_INTEGER_BLOB {
        cbData: DPAPI_ENTROPY.len() as u32,
        pbData: DPAPI_ENTROPY.as_ptr() as *mut u8,
    };
    let mut out_blob = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: std::ptr::null_mut(),
    };

    let ok = unsafe {
        CryptProtectData(
            &in_blob,
            std::ptr::null(),
            &entropy_blob,
            std::ptr::null(),
            std::ptr::null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out_blob,
        )
    };
    if ok == 0 || out_blob.pbData.is_null() {
        return Err("DPAPI CryptProtectData unavailable in current session.".to_string());
    }
    let out_vec =
        unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize).to_vec() };
    unsafe {
        LocalFree(out_blob.pbData as *mut core::ffi::c_void);
    }
    Ok(out_vec)
}

#[cfg(windows)]
pub fn dpapi_unprotect(ciphertext: &[u8]) -> Result<Vec<u8>, String> {
    use windows_sys::Win32::Foundation::LocalFree;
    use windows_sys::Win32::Security::Cryptography::{
        CryptUnprotectData, CRYPTPROTECT_UI_FORBIDDEN, CRYPT_INTEGER_BLOB,
    };

    let in_blob = CRYPT_INTEGER_BLOB {
        cbData: ciphertext.len() as u32,
        pbData: ciphertext.as_ptr() as *mut u8,
    };
    let entropy_blob = CRYPT_INTEGER_BLOB {
        cbData: DPAPI_ENTROPY.len() as u32,
        pbData: DPAPI_ENTROPY.as_ptr() as *mut u8,
    };
    let mut out_blob = CRYPT_INTEGER_BLOB {
        cbData: 0,
        pbData: std::ptr::null_mut(),
    };

    let ok = unsafe {
        CryptUnprotectData(
            &in_blob,
            std::ptr::null_mut(),
            &entropy_blob,
            std::ptr::null(),
            std::ptr::null(),
            CRYPTPROTECT_UI_FORBIDDEN,
            &mut out_blob,
        )
    };
    if ok == 0 || out_blob.pbData.is_null() {
        return Err("DPAPI CryptUnprotectData failed to unseal identity secret.".to_string());
    }
    let slice =
        unsafe { std::slice::from_raw_parts_mut(out_blob.pbData, out_blob.cbData as usize) };
    let out_vec = slice.to_vec();
    slice.zeroize();
    unsafe {
        LocalFree(out_blob.pbData as *mut core::ffi::c_void);
    }
    Ok(out_vec)
}

fn scrub_and_remove_file(path: &Path) {
    if let Ok(meta) = fs::symlink_metadata(path) {
        if meta.is_file() {
            let len = (meta.len() as usize).clamp(64, 1024 * 1024);
            if let Ok(mut f) = OpenOptions::new().write(true).open(path) {
                let zeros = vec![0u8; len];
                let _ = f.write_all(&zeros);
                let _ = f.sync_all();
            }
        }
    }
    let _ = fs::remove_file(path);
}

/// Saves `NexSendCore` state to `data_dir` while sealing `identity_secret_hex` in
/// `nexsend-identity.dpapi` on Windows (with headless CI fallback) and enforcing `0600` on Unix.
pub fn save_protected_core_state(core: &NexSendCore, data_dir: &Path) -> CoreResult<()> {
    let lock = state_dir_lock(data_dir);
    let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());

    fs::create_dir_all(data_dir).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(data_dir, fs::Permissions::from_mode(0o700));
    }

    #[cfg(windows)]
    {
        let stage_dir = data_dir.join(format!(".nx_stage_save_{}", Uuid::new_v4()));
        core.save_to_dir(&stage_dir)?;
        let stage_file = stage_dir.join("nexsend-state.json");
        let mut raw = fs::read(&stage_file).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        scrub_and_remove_file(&stage_file);
        let _ = fs::remove_dir_all(&stage_dir);

        let parsed: Result<PersistedCoreState, _> = serde_json::from_slice(&raw);
        raw.zeroize();
        let mut persisted = parsed.map_err(|_| CoreError::CorruptState)?;

        if let Ok(sealed_blob) = dpapi_protect(persisted.identity_secret_hex.as_bytes()) {
            let dpapi_path = data_dir.join(IDENTITY_DPAPI_FILENAME);
            if atomic_write_bytes_restricted(&dpapi_path, &sealed_blob).is_ok() {
                persisted.identity_secret_hex.zeroize();
                persisted.identity_secret_hex = DPAPI_SENTINEL.to_string();
            }
        }

        let mut json_bytes = serde_json::to_vec_pretty(&persisted).map_err(|e| {
            CoreError::IoError {
                message: e.to_string(),
            }
        })?;
        persisted.identity_secret_hex.zeroize();
        let write_res =
            atomic_write_bytes_restricted(&data_dir.join("nexsend-state.json"), &json_bytes);
        json_bytes.zeroize();
        write_res.map_err(|message| CoreError::IoError { message })
    }

    #[cfg(not(windows))]
    {
        core.save_to_dir(data_dir)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let state_path = data_dir.join("nexsend-state.json");
            let _ = fs::set_permissions(&state_path, fs::Permissions::from_mode(0o600));
        }
        Ok(())
    }
}

/// Loads `NexSendCore` from `data_dir` (unsealing or migrating `nexsend-identity.dpapi` on Windows),
/// or initializes and saves a protected fresh state.
pub fn load_or_init_protected_core_state(
    data_dir: &Path,
    default_settings: AppSettings,
    form_factor: DeviceFormFactor,
    platform: DevicePlatform,
    initial_lan_ip: &str,
    hardware: Option<Arc<dyn PlatformHardwareAdapter>>,
) -> CoreResult<NexSendCore> {
    let state_file = data_dir.join("nexsend-state.json");
    if !state_file.exists() {
        let core = NexSendCore::new(
            default_settings,
            form_factor,
            platform,
            initial_lan_ip,
            hardware,
        );
        save_protected_core_state(&core, data_dir)?;
        return Ok(core);
    }

    #[cfg(windows)]
    {
        let mut needs_migration = false;
        let core = {
            let lock = state_dir_lock(data_dir);
            let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());

            let mut raw = fs::read(&state_file).map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            let parsed: Result<PersistedCoreState, _> = serde_json::from_slice(&raw);
            raw.zeroize();
            let mut persisted = parsed.map_err(|_| CoreError::CorruptState)?;

            let dpapi_path = data_dir.join(IDENTITY_DPAPI_FILENAME);
            if persisted.identity_secret_hex == DPAPI_SENTINEL || dpapi_path.exists() {
                if let Ok(blob) = fs::read(&dpapi_path) {
                    if let Ok(mut secret_utf8) = dpapi_unprotect(&blob) {
                        if let Ok(hex_str) = String::from_utf8(secret_utf8.clone()) {
                            persisted.identity_secret_hex = hex_str;
                        }
                        secret_utf8.zeroize();
                    }
                }
                if persisted.identity_secret_hex == DPAPI_SENTINEL {
                    return Err(CoreError::CorruptState);
                }
            } else {
                needs_migration = true;
            }

            let stage_dir = data_dir.join(format!(".nx_stage_load_{}", Uuid::new_v4()));
            StatePersistenceManager::new(&stage_dir).save(persisted)?;
            let loaded_res = NexSendCore::load_or_init(
                &stage_dir,
                default_settings,
                form_factor,
                platform,
                initial_lan_ip,
                hardware,
            );
            scrub_and_remove_file(&stage_dir.join("nexsend-state.json"));
            let _ = fs::remove_dir_all(&stage_dir);
            loaded_res?
        };

        if needs_migration {
            let _ = save_protected_core_state(&core, data_dir);
        }
        Ok(core)
    }

    #[cfg(not(windows))]
    {
        let lock = state_dir_lock(data_dir);
        let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
        let core = NexSendCore::load_or_init(
            data_dir,
            default_settings,
            form_factor,
            platform,
            initial_lan_ip,
            hardware,
        )?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&state_file, fs::Permissions::from_mode(0o600));
        }
        Ok(core)
    }
}

/// Copies the persisted state files aside as `<name>.unreadable-<unix_ms>` and returns the copies.
///
/// Called when the saved state cannot be loaded (corrupt JSON, an identity blob DPAPI can no
/// longer unseal, a transient read error). The shell then continues with a fresh identity and its
/// next save replaces the originals, so without this copy the device identity, trusted pairings,
/// history, and settings would be lost with no way to recover them.
pub fn preserve_unreadable_state_files(data_dir: &Path, now_unix_ms: u64) -> Vec<PathBuf> {
    let mut preserved = Vec::new();
    for name in ["nexsend-state.json", IDENTITY_DPAPI_FILENAME] {
        let source = data_dir.join(name);
        if !source.is_file() {
            continue;
        }
        let backup = data_dir.join(format!("{name}.unreadable-{now_unix_ms}"));
        if fs::copy(&source, &backup).is_ok() {
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&backup, fs::Permissions::from_mode(0o600));
            }
            preserved.push(backup);
        }
    }
    preserved
}

/// Writes an IPC lock or secret metadata file with strict `0600` owner-only permissions on Unix.
pub fn write_owner_only_file(path: &Path, contents: &[u8]) -> Result<(), String> {
    atomic_write_bytes_restricted(path, contents)
}

// ============================================================================
// Safe Vault (NXVLT3 16 MiB KDF + Encrypted index.nxvault)
// ============================================================================

/// `NXVLT3` 16 MiB / 3-pass BLAKE3 memory-hard matrix KDF with data-dependent block indexing.
pub fn derive_vault_key_memory_hard_v3(
    pin: &str,
    salt: &[u8],
    memory_kib: u32,
    passes: u32,
) -> [u8; 32] {
    const WORDS_PER_BLOCK: usize = 512; // 512 * 8 = 4096 bytes (4 KiB) per block
    let effective_kib = memory_kib.clamp(1024, 65_536) as usize;
    let block_count = (effective_kib * 1024) / (WORDS_PER_BLOCK * 8); // 4096 blocks = 16 MiB
    let effective_passes = passes.clamp(3, 10);

    let mut seed_hasher = blake3::Hasher::new();
    seed_hasher.update(b"NEXSEND-VAULT-KDF-V3-NXVLT3");
    seed_hasher.update(&(effective_kib as u32).to_le_bytes());
    seed_hasher.update(&effective_passes.to_le_bytes());
    seed_hasher.update(&(salt.len() as u32).to_le_bytes());
    seed_hasher.update(salt);
    seed_hasher.update(pin.as_bytes());
    let mut seed_key: [u8; 32] = seed_hasher.finalize().into();

    let total_words = block_count * WORDS_PER_BLOCK;
    let mut matrix = vec![0u64; total_words];

    // Pass 0: Fill the entire 16 MiB matrix using keyed BLAKE3 XOF stream
    {
        let mut init_hasher = blake3::Hasher::new_keyed(&seed_key);
        init_hasher.update(b"NXVLT3-PASS0-EXPAND");
        init_hasher.update(salt);
        let mut xof = init_hasher.finalize_xof();
        // Safe view over `matrix` on little-endian / normalized below
        let byte_len = total_words * 8;
        let mut raw_buf = vec![0u8; 64 * 1024];
        let mut word_offset = 0usize;
        let mut remaining = byte_len;
        while remaining > 0 {
            let chunk = remaining.min(raw_buf.len());
            xof.fill(&mut raw_buf[..chunk]);
            for chunk8 in raw_buf[..chunk].chunks_exact(8) {
                let mut arr = [0u8; 8];
                arr.copy_from_slice(chunk8);
                matrix[word_offset] = u64::from_le_bytes(arr);
                word_offset += 1;
            }
            remaining -= chunk;
        }
        raw_buf.zeroize();
    }

    // Passes 1..effective_passes: Data-dependent Argon2/SipRound-style mixing across 16 MiB
    for pass in 1..effective_passes {
        let mut pass_state = u64::from_le_bytes([
            seed_key[0],
            seed_key[1],
            seed_key[2],
            seed_key[3],
            seed_key[4],
            seed_key[5],
            seed_key[6],
            seed_key[7],
        ]) ^ (pass as u64).wrapping_mul(0x9E37_79B9_7F4A_7C15);

        for blk in 0..block_count {
            let prev_blk = if blk == 0 { block_count - 1 } else { blk - 1 };
            let prev_base = prev_blk * WORDS_PER_BLOCK;
            let cur_base = blk * WORDS_PER_BLOCK;
            let selector = matrix[prev_base]
                .wrapping_add(pass_state)
                .rotate_left(19);
            let ref_blk = (selector as usize) % block_count;
            let ref_base = ref_blk * WORDS_PER_BLOCK;

            for w in 0..WORDS_PER_BLOCK {
                let a = matrix[prev_base + w];
                let b = matrix[ref_base + ((w.wrapping_add(pass as usize * 17)) & (WORDS_PER_BLOCK - 1))];
                let mixed = a
                    .wrapping_add(b)
                    .wrapping_add(pass_state)
                    .rotate_left(13)
                    .wrapping_mul(0xBF58_476D_1CE4_E5B9);
                matrix[cur_base + w] ^= mixed;
                pass_state = pass_state.wrapping_add(matrix[cur_base + w]).rotate_left(7);
            }
        }
    }

    // Finalize: Keyed BLAKE3 digest over the entire 16 MiB mixed matrix
    let mut final_hasher = blake3::Hasher::new_keyed(&seed_key);
    final_hasher.update(b"NXVLT3-FINALIZE");
    final_hasher.update(salt);
    let mut chunk_bytes = [0u8; WORDS_PER_BLOCK * 8];
    for blk in 0..block_count {
        let base = blk * WORDS_PER_BLOCK;
        for w in 0..WORDS_PER_BLOCK {
            let le = matrix[base + w].to_le_bytes();
            chunk_bytes[w * 8..(w + 1) * 8].copy_from_slice(&le);
        }
        final_hasher.update(&chunk_bytes);
    }
    let derived: [u8; 32] = final_hasher.finalize().into();

    chunk_bytes.zeroize();
    matrix.zeroize();
    seed_key.zeroize();
    derived
}

fn derive_index_subkey(master_key: &[u8; 32]) -> [u8; 32] {
    let mut h = blake3::Hasher::new_keyed(master_key);
    h.update(b"NEXSEND-VAULT-INDEX-V3");
    h.finalize().into()
}

/// Manages `NXVLT3` Safe Vault storage with encrypted `index.nxvault` manifest and `<uuid>.nxvault` payloads.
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
        let meta = Self::read_meta_from_dir(&vault_dir);
        Self {
            vault_dir,
            unlocked_key: None,
            failed_attempts: meta.as_ref().map(|m| m.failed_attempts).unwrap_or(0),
            locked_until_ms: meta.as_ref().map(|m| m.locked_until_ms).unwrap_or(0),
        }
    }

    fn read_meta_from_dir(vault_dir: &Path) -> Option<VaultMeta> {
        let config_path = vault_dir.join("config.json");
        let legacy_meta_path = vault_dir.join("meta.json");
        fs::read_to_string(&config_path)
            .or_else(|_| fs::read_to_string(&legacy_meta_path))
            .ok()
            .and_then(|s| serde_json::from_str::<VaultMeta>(&s).ok())
    }

    pub fn status(&self) -> VaultStatus {
        VaultStatus {
            initialized: self.config_path().exists() || self.legacy_meta_path().exists(),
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
        let char_count = trimmed.chars().count();
        let is_initialized = self.config_path().exists() || self.legacy_meta_path().exists();

        if is_initialized {
            // Allow unlocking existing legacy 4-digit vaults so existing users aren't locked out
            if char_count < 4 {
                return Err("Safe Vault passcode must be at least 4 characters.".to_string());
            }
        } else if char_count < 6 {
            return Err("Safe Vault passcode must be at least 6 characters.".to_string());
        }

        fs::create_dir_all(&self.vault_dir).map_err(|e| e.to_string())?;

        if let Some(mut meta) = Self::read_meta_from_dir(&self.vault_dir) {
            let salt = hex::decode(&meta.salt_hex).map_err(|e| e.to_string())?;
            if salt.len() != 16 {
                return Err("Corrupted Safe Vault metadata (invalid salt length).".to_string());
            }

            let mut key = if meta.kdf_version >= 3 {
                derive_vault_key_memory_hard_v3(
                    trimmed,
                    &salt,
                    if meta.memory_kib > 0 {
                        meta.memory_kib
                    } else {
                        VAULT_KDF_V3_MEM_KIB
                    },
                    if meta.passes > 0 {
                        meta.passes
                    } else {
                        VAULT_KDF_V3_PASSES
                    },
                )
            } else if meta.kdf_version == 2 {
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
                    self.locked_until_ms = now_ms().saturating_add(cooldown_ms);
                }
                meta.failed_attempts = self.failed_attempts;
                meta.locked_until_ms = self.locked_until_ms;
                if let Ok(encoded) = serde_json::to_string_pretty(&meta) {
                    let _ = atomic_write_bytes_restricted(&self.config_path(), encoded.as_bytes());
                }
                return Err("Incorrect Safe Vault passcode.".to_string());
            }

            self.failed_attempts = 0;
            self.locked_until_ms = 0;
            let migrated_meta_file = self.legacy_meta_path().exists();
            if meta.failed_attempts != 0 || meta.locked_until_ms != 0 || migrated_meta_file {
                meta.failed_attempts = 0;
                meta.locked_until_ms = 0;
                if let Ok(encoded) = serde_json::to_string_pretty(&meta) {
                    let _ = atomic_write_bytes_restricted(&self.config_path(), encoded.as_bytes());
                }
                if migrated_meta_file && self.config_path().exists() {
                    scrub_and_remove_file(&self.legacy_meta_path());
                }
            }
            self.lock_vault();
            self.unlocked_key = Some(key);
            self.migrate_legacy_plaintext_index_if_present()?;
        } else {
            let salt: [u8; 16] = rand::random();
            let key = derive_vault_key_memory_hard_v3(
                trimmed,
                &salt,
                VAULT_KDF_V3_MEM_KIB,
                VAULT_KDF_V3_PASSES,
            );
            let meta = VaultMeta {
                salt_hex: hex::encode(salt),
                verifier_hex: compute_verifier(&key),
                kdf_version: 3,
                kdf_alg: "NXVLT3".to_string(),
                iterations: 0,
                memory_kib: VAULT_KDF_V3_MEM_KIB,
                passes: VAULT_KDF_V3_PASSES,
                failed_attempts: 0,
                locked_until_ms: 0,
            };
            let encoded = serde_json::to_string_pretty(&meta).map_err(|e| e.to_string())?;
            atomic_write_bytes_restricted(&self.config_path(), encoded.as_bytes())?;
            self.lock_vault();
            self.unlocked_key = Some(key);
            // Initialize an empty encrypted index so index.nxvault is present from setup
            self.save_entries_encrypted(&[])?;
        }

        Ok(self.list_items())
    }

    pub fn list_items(&self) -> Vec<VaultItem> {
        let Some(ref key) = self.unlocked_key else {
            return Vec::new();
        };
        self.read_entries_decrypted(key)
            .unwrap_or_default()
            .into_iter()
            .map(|e| e.to_public())
            .collect()
    }

    fn migrate_legacy_plaintext_index_if_present(&self) -> Result<(), String> {
        let legacy_path = self.legacy_index_path();
        if !legacy_path.exists() {
            return Ok(());
        }
        let mut raw = fs::read(&legacy_path).map_err(|e| e.to_string())?;
        let legacy_items: Vec<VaultItem> = serde_json::from_slice(&raw).unwrap_or_default();
        raw.zeroize();

        let Some(ref key) = self.unlocked_key else {
            return Err("Safe Vault must be unlocked before migrating index.".to_string());
        };
        let mut existing = self.read_entries_decrypted(key).unwrap_or_default();

        for item in legacy_items {
            if existing.iter().any(|e| e.id == item.id) {
                continue;
            }
            let opaque_file = format!("{}.nxvault", Uuid::new_v4());
            let old_nexvault = self.vault_dir.join(format!("{}.nexvault", item.id));
            let old_nxvault = self.vault_dir.join(format!("{}.nxvault", item.id));
            let new_dest = self.vault_dir.join(&opaque_file);
            let final_storage = if old_nexvault.exists() {
                if fs::rename(&old_nexvault, &new_dest).is_ok() {
                    opaque_file
                } else {
                    format!("{}.nexvault", item.id)
                }
            } else if old_nxvault.exists() {
                if fs::rename(&old_nxvault, &new_dest).is_ok() {
                    opaque_file
                } else {
                    format!("{}.nxvault", item.id)
                }
            } else {
                opaque_file
            };

            existing.push(VaultEntryInternal {
                id: item.id,
                name: item.name,
                size_bytes: item.size_bytes,
                locked_at: item.locked_at,
                storage_file: final_storage,
            });
        }

        self.save_entries_encrypted(&existing)?;
        scrub_and_remove_file(&legacy_path);
        Ok(())
    }

    fn read_entries_decrypted(&self, master_key: &[u8; 32]) -> Result<Vec<VaultEntryInternal>, String> {
        let enc_path = self.encrypted_index_path();
        if !enc_path.exists() {
            return Ok(Vec::new());
        }
        let data = fs::read(&enc_path).map_err(|e| e.to_string())?;
        if data.len() < VAULT_INDEX_MAGIC.len() + 12 + 16
            || &data[..VAULT_INDEX_MAGIC.len()] != VAULT_INDEX_MAGIC
        {
            return Err("Corrupted Safe Vault index header.".to_string());
        }
        let nonce_start = VAULT_INDEX_MAGIC.len();
        let nonce_end = nonce_start + 12;
        let nonce = Nonce::from_slice(&data[nonce_start..nonce_end]);
        let ct = &data[nonce_end..];

        let mut subkey = derive_index_subkey(master_key);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&subkey));
        subkey.zeroize();

        let mut pt = cipher
            .decrypt(
                nonce,
                Payload {
                    msg: ct,
                    aad: VAULT_INDEX_AAD,
                },
            )
            .map_err(|_| "Safe Vault index authentication failed.".to_string())?;
        let parsed: Result<Vec<VaultEntryInternal>, _> = serde_json::from_slice(&pt);
        pt.zeroize();
        parsed.map_err(|e| format!("Corrupted Safe Vault index payload: {e}"))
    }

    fn save_entries_encrypted(&self, entries: &[VaultEntryInternal]) -> Result<(), String> {
        let master_key = self
            .unlocked_key
            .as_ref()
            .ok_or_else(|| "Unlock Safe Vault first.".to_string())?;
        fs::create_dir_all(&self.vault_dir).map_err(|e| e.to_string())?;

        let mut pt = serde_json::to_vec(entries).map_err(|e| e.to_string())?;
        let mut subkey = derive_index_subkey(master_key);
        let cipher = ChaCha20Poly1305::new(Key::from_slice(&subkey));
        subkey.zeroize();

        let nonce_bytes: [u8; 12] = rand::random();
        let ct_res = cipher.encrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: pt.as_slice(),
                aad: VAULT_INDEX_AAD,
            },
        );
        pt.zeroize();
        let ct = ct_res.map_err(|_| "Safe Vault index encryption failed.".to_string())?;

        let mut blob = Vec::with_capacity(VAULT_INDEX_MAGIC.len() + 12 + ct.len());
        blob.extend_from_slice(VAULT_INDEX_MAGIC);
        blob.extend_from_slice(&nonce_bytes);
        blob.extend_from_slice(&ct);

        atomic_write_bytes_restricted(&self.encrypted_index_path(), &blob)
    }

    pub fn lock_file(&mut self, source_path: &Path) -> Result<Vec<VaultItem>, String> {
        let key = self
            .unlocked_key
            .ok_or_else(|| "Unlock Safe Vault with your passcode first.".to_string())?;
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
        let id = Uuid::new_v4().to_string();
        let storage_file = format!("{}.nxvault", Uuid::new_v4());
        let dest = self.vault_dir.join(&storage_file);

        stream_encrypt_file_v2(&key, source_path, &dest)?;

        let mut entries = self.read_entries_decrypted(&key)?;
        let prev_entries = entries.clone();
        entries.insert(
            0,
            VaultEntryInternal {
                id,
                name,
                size_bytes,
                locked_at: format_clock_now(),
                storage_file,
            },
        );
        if let Err(e) = self.save_entries_encrypted(&entries) {
            let _ = fs::remove_file(&dest);
            return Err(e);
        }
        if let Err(e) = fs::remove_file(source_path) {
            let _ = self.save_entries_encrypted(&prev_entries);
            let _ = fs::remove_file(&dest);
            return Err(format!(
                "Encrypted copy created, but failed to remove original file ({e}); rolled back."
            ));
        }

        Ok(entries.into_iter().map(|e| e.to_public()).collect())
    }

    pub fn restore_item(&mut self, id: &str, dest_dir: &Path) -> Result<Vec<VaultItem>, String> {
        let key = self
            .unlocked_key
            .ok_or_else(|| "Unlock Safe Vault with your passcode first.".to_string())?;
        let mut entries = self.read_entries_decrypted(&key)?;
        let pos = entries
            .iter()
            .position(|i| i.id == id)
            .ok_or_else(|| "Vault item not found.".to_string())?;
        let entry = entries.remove(pos);

        fs::create_dir_all(dest_dir).map_err(|e| e.to_string())?;
        let clean_name =
            sanitize_single_filename(&entry.name).unwrap_or_else(|_| "restored.bin".into());
        let existing = list_dir_names(dest_dir);
        let safe_name = resolve_name_conflict(&clean_name, &existing);

        let enc_path = if !entry.storage_file.trim().is_empty() {
            let clean_storage = sanitize_single_filename(&entry.storage_file)?;
            self.vault_dir.join(clean_storage)
        } else {
            let safe_id = sanitize_single_filename(&entry.id)?;
            let nx = self.vault_dir.join(format!("{safe_id}.nxvault"));
            if nx.exists() {
                nx
            } else {
                self.vault_dir.join(format!("{safe_id}.nexvault"))
            }
        };
        let out_path = dest_dir.join(safe_name);

        stream_decrypt_file(&key, &enc_path, &out_path)?;
        self.save_entries_encrypted(&entries)?;
        let _ = fs::remove_file(&enc_path);
        Ok(entries.into_iter().map(|e| e.to_public()).collect())
    }

    fn config_path(&self) -> PathBuf {
        self.vault_dir.join("config.json")
    }

    fn legacy_meta_path(&self) -> PathBuf {
        self.vault_dir.join("meta.json")
    }

    fn encrypted_index_path(&self) -> PathBuf {
        self.vault_dir.join("index.nxvault")
    }

    fn legacy_index_path(&self) -> PathBuf {
        self.vault_dir.join("index.json")
    }
}

// ============================================================================
// Native OS Recycle Bin / FreeDesktop Trash + Legacy Restore Support
// ============================================================================

/// Manages native OS Recycle Bin / FreeDesktop Trash in production while keeping
/// local isolated trash mode for unit tests and pre-existing legacy items restorable.
pub struct DesktopTrash {
    trash_dir: PathBuf,
    legacy_dot_trash_dir: PathBuf,
    use_native_os_trash: bool,
}

impl DesktopTrash {
    /// Isolated local-directory trash (used in unit tests so tests never touch the host Recycle Bin).
    pub fn new(data_dir: &Path) -> Self {
        Self {
            trash_dir: data_dir.join("trash"),
            legacy_dot_trash_dir: data_dir.join(".nexsend-trash"),
            use_native_os_trash: false,
        }
    }

    /// Production OS-native Recycle Bin / FreeDesktop Trash manager with legacy item restore support.
    pub fn new_os_native(data_dir: &Path) -> Self {
        Self {
            trash_dir: data_dir.join("trash"),
            legacy_dot_trash_dir: data_dir.join(".nexsend-trash"),
            use_native_os_trash: true,
        }
    }

    pub fn list(&self) -> Vec<TrashItem> {
        let mut items: Vec<TrashItem> = fs::read_to_string(self.index_path())
            .ok()
            .and_then(|s| serde_json::from_str::<Vec<TrashItem>>(&s).ok())
            .unwrap_or_default();

        // Also surface any legacy `.nexsend-trash/index.json` entries if present
        if let Ok(raw_dot) = fs::read_to_string(self.legacy_dot_trash_dir.join("index.json")) {
            if let Ok(dot_items) = serde_json::from_str::<Vec<TrashItem>>(&raw_dot) {
                for di in dot_items {
                    if !items.iter().any(|x| x.id == di.id) {
                        items.push(di);
                    }
                }
            }
        }
        items
    }

    pub fn move_to_trash(&self, source_path: &Path) -> Result<Vec<TrashItem>, String> {
        reject_if_symlink(source_path)?;
        if !source_path.exists() {
            return Err("Source file no longer exists.".to_string());
        }

        if self.use_native_os_trash && move_to_native_os_trash(source_path).is_ok() {
            return Ok(self.list());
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

        let primary_src = self.trash_dir.join(format!("{}_{}", item.id, item.name));
        let legacy_src = self
            .legacy_dot_trash_dir
            .join(format!("{}_{}", item.id, item.name));
        let src = if primary_src.exists() {
            primary_src
        } else if legacy_src.exists() {
            legacy_src
        } else {
            self.save(&items)?;
            return Err("Trashed payload is missing from disk; removed stale entry.".to_string());
        };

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
        if self.legacy_dot_trash_dir.join("index.json").exists() {
            let _ = atomic_write_bytes_restricted(
                &self.legacy_dot_trash_dir.join("index.json"),
                b"[]",
            );
        }
        Ok(items)
    }

    pub fn empty(&self) -> Result<Vec<TrashItem>, String> {
        for item in self.list() {
            for base in [&self.trash_dir, &self.legacy_dot_trash_dir] {
                let p = base.join(format!("{}_{}", item.id, item.name));
                if p.is_dir() {
                    let _ = fs::remove_dir_all(&p);
                } else if p.exists() {
                    let _ = fs::remove_file(&p);
                }
            }
        }
        let empty = Vec::new();
        self.save(&empty)?;
        if self.legacy_dot_trash_dir.join("index.json").exists() {
            let _ = atomic_write_bytes_restricted(
                &self.legacy_dot_trash_dir.join("index.json"),
                b"[]",
            );
        }
        Ok(empty)
    }

    fn index_path(&self) -> PathBuf {
        self.trash_dir.join("index.json")
    }

    fn save(&self, items: &[TrashItem]) -> Result<(), String> {
        fs::create_dir_all(&self.trash_dir).map_err(|e| e.to_string())?;
        let encoded = serde_json::to_string_pretty(items).map_err(|e| e.to_string())?;
        atomic_write_bytes_restricted(&self.index_path(), encoded.as_bytes())
    }
}

#[cfg(windows)]
fn move_to_native_os_trash(source_path: &Path) -> Result<(), String> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::UI::Shell::{
        SHFileOperationW, FOF_ALLOWUNDO, FOF_NOCONFIRMATION, FOF_NOERRORUI, FOF_SILENT, FO_DELETE,
        SHFILEOPSTRUCTW,
    };

    let abs = fs::canonicalize(source_path).unwrap_or_else(|_| source_path.to_path_buf());
    let raw = abs.to_string_lossy();
    // SHFileOperationW requires standard Win32 paths without the `\\?\` verbatim prefix
    let clean = raw
        .strip_prefix(r"\\?\")
        .unwrap_or(&raw)
        .trim_end_matches(['\\', '/']);
    // Double-null-terminated UTF-16 string (`PCZZWSTR`) required by `SHFileOperationW`
    let wide: Vec<u16> = std::ffi::OsStr::new(clean)
        .encode_wide()
        .chain([0u16, 0u16])
        .collect();

    let mut op = SHFILEOPSTRUCTW {
        hwnd: std::ptr::null_mut(),
        wFunc: FO_DELETE,
        pFrom: wide.as_ptr(),
        pTo: std::ptr::null(),
        fFlags: (FOF_ALLOWUNDO | FOF_NOCONFIRMATION | FOF_SILENT | FOF_NOERRORUI) as u16,
        fAnyOperationsAborted: 0,
        hNameMappings: std::ptr::null_mut(),
        lpszProgressTitle: std::ptr::null(),
    };
    let code = unsafe { SHFileOperationW(&mut op) };
    if code != 0 || op.fAnyOperationsAborted != 0 {
        return Err(format!("Windows Recycle Bin operation failed (code {code})."));
    }
    Ok(())
}

#[cfg(target_os = "macos")]
fn move_to_native_os_trash(source_path: &Path) -> Result<(), String> {
    let home = dirs::home_dir().ok_or_else(|| "Could not locate HOME directory.".to_string())?;
    let trash_files = home.join(".Trash");
    fs::create_dir_all(&trash_files).map_err(|e| e.to_string())?;
    let raw_name = source_path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("trashed.bin");
    let clean = sanitize_single_filename(raw_name).unwrap_or_else(|_| "trashed.bin".into());
    let existing = list_dir_names(&trash_files);
    let unique = resolve_name_conflict(&clean, &existing);
    move_entry_cross_volume(source_path, &trash_files.join(unique))
}

#[cfg(all(unix, not(target_os = "macos")))]
fn move_to_native_os_trash(source_path: &Path) -> Result<(), String> {
    let trash_root = if let Ok(xdg) = std::env::var("XDG_DATA_HOME") {
        if !xdg.trim().is_empty() {
            PathBuf::from(xdg).join("Trash")
        } else {
            dirs::home_dir()
                .ok_or_else(|| "Could not locate HOME directory.".to_string())?
                .join(".local/share/Trash")
        }
    } else {
        dirs::home_dir()
            .ok_or_else(|| "Could not locate HOME directory.".to_string())?
            .join(".local/share/Trash")
    };
    move_to_freedesktop_trash_root(source_path, &trash_root)
}

/// Moves `source_path` into a FreeDesktop.org Trash 1.0 directory (`{trash_root}/{files,info}`).
pub fn move_to_freedesktop_trash_root(source_path: &Path, trash_root: &Path) -> Result<(), String> {
    reject_if_symlink(source_path)?;
    let abs = fs::canonicalize(source_path).unwrap_or_else(|_| source_path.to_path_buf());
    let files_dir = trash_root.join("files");
    let info_dir = trash_root.join("info");
    fs::create_dir_all(&files_dir).map_err(|e| e.to_string())?;
    fs::create_dir_all(&info_dir).map_err(|e| e.to_string())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(trash_root, fs::Permissions::from_mode(0o700));
    }

    let raw_name = source_path
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("trashed.bin");
    let clean = sanitize_single_filename(raw_name).unwrap_or_else(|_| "trashed.bin".into());
    let mut occupied = list_dir_names(&files_dir);
    for info_name in list_dir_names(&info_dir) {
        if let Some(stem) = info_name.strip_suffix(".trashinfo") {
            occupied.insert(stem.to_string());
        }
    }
    let chosen_name = resolve_name_conflict(&clean, &occupied);
    let info_path = info_dir.join(format!("{chosen_name}.trashinfo"));
    let dest_path = files_dir.join(&chosen_name);

    let encoded_path = percent_encode_trash_path(&abs.to_string_lossy());
    let deletion_date = format_iso8601_utc_now();
    let trash_info = format!("[Trash Info]\nPath={encoded_path}\nDeletionDate={deletion_date}\n");

    atomic_write_bytes_restricted(&info_path, trash_info.as_bytes())?;
    if let Err(err) = move_entry_cross_volume(source_path, &dest_path) {
        let _ = fs::remove_file(&info_path);
        return Err(err);
    }
    Ok(())
}

fn percent_encode_trash_path(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for &b in raw.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'/' | b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn format_iso8601_utc_now() -> String {
    let total_secs = (now_ms() / 1000) as i64;
    let days = total_secs.div_euclid(86_400);
    let day_secs = total_secs.rem_euclid(86_400);
    let hour = day_secs / 3600;
    let min = (day_secs % 3600) / 60;
    let sec = day_secs % 60;

    // Howard Hinnant civil-from-days algorithm (exact proleptic Gregorian UTC date)
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{min:02}:{sec:02}")
}

// ============================================================================
// Storage Analyzer ( Desktop) & Disk Space
// ============================================================================

pub fn list_download_entries(download_dir: &Path) -> Vec<DesktopFileEntry> {
    let mut entries = Vec::new();
    collect_files_recursive(download_dir, &mut entries);
    entries.sort_by_key(|b| std::cmp::Reverse(b.modified_ms));
    entries
}

pub fn analyze_desktop_storage(download_dir: &Path) -> DesktopStorageReport {
    analyze_desktop_storage_with_data_dir(download_dir, None)
}

pub fn analyze_desktop_storage_with_data_dir(
    download_dir: &Path,
    data_dir: Option<&Path>,
) -> DesktopStorageReport {
    let (total_bytes, free_bytes) = query_disk_space(download_dir);
    let used_bytes = total_bytes.saturating_sub(free_bytes);

    let mut category_bytes: BTreeMap<String, u64> = BTreeMap::new();
    let mut downloads_bytes = 0u64;
    let mut part_files_bytes = 0u64;
    if download_dir.exists() {
        walk_storage_stats(
            download_dir,
            &mut downloads_bytes,
            &mut part_files_bytes,
            &mut category_bytes,
        );
    }
    if part_files_bytes > 0 {
        category_bytes.insert("Incomplete (.part)".to_string(), part_files_bytes);
    }

    let mut vault_bytes = 0u64;
    let mut trash_bytes = compute_entry_size(&download_dir.join(".nexsend-trash"));

    if let Some(dir) = data_dir {
        vault_bytes = compute_entry_size(&dir.join("vault"));
        trash_bytes = trash_bytes
            .saturating_add(compute_entry_size(&dir.join("trash")))
            .saturating_add(compute_entry_size(&dir.join(".nexsend-trash")));
    }

    if vault_bytes > 0 {
        category_bytes.insert("Safe Vault".to_string(), vault_bytes);
    }
    if trash_bytes > 0 {
        category_bytes.insert("Legacy Trash".to_string(), trash_bytes);
    }

    DesktopStorageReport {
        total_bytes,
        free_bytes,
        used_bytes,
        downloads_bytes,
        part_files_bytes,
        vault_bytes,
        trash_bytes,
        category_bytes,
    }
}

pub fn compute_folder_size_bytes(path: &Path) -> u64 {
    compute_entry_size(path)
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

fn resolve_existing_ancestor_dir(path: &Path) -> PathBuf {
    let abs = if path.is_relative() {
        std::env::current_dir()
            .map(|cwd| cwd.join(path))
            .unwrap_or_else(|_| path.to_path_buf())
    } else {
        path.to_path_buf()
    };

    for ancestor in abs.ancestors() {
        if ancestor.as_os_str().is_empty() {
            continue;
        }
        if let Ok(meta) = fs::metadata(ancestor) {
            if meta.is_dir() {
                return ancestor.to_path_buf();
            }
            if let Some(parent) = ancestor.parent() {
                if parent.exists() {
                    return parent.to_path_buf();
                }
            }
        }
    }

    std::env::current_dir().unwrap_or_else(|_| {
        #[cfg(windows)]
        {
            PathBuf::from("C:\\")
        }
        #[cfg(not(windows))]
        {
            PathBuf::from("/")
        }
    })
}

#[cfg(windows)]
pub fn query_disk_space(path: &Path) -> (u64, u64) {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW;

    let target_dir = resolve_existing_ancestor_dir(path);
    let wide: Vec<u16> = target_dir
        .as_os_str()
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let mut avail = 0u64;
    let mut total = 0u64;
    let mut free = 0u64;
    let ok = unsafe { GetDiskFreeSpaceExW(wide.as_ptr(), &mut avail, &mut total, &mut free) };
    if ok != 0 {
        (total, avail)
    } else {
        (0, 0)
    }
}

#[cfg(unix)]
pub fn query_disk_space(path: &Path) -> (u64, u64) {
    use std::ffi::CString;
    use std::os::unix::ffi::OsStrExt;

    let target_dir = resolve_existing_ancestor_dir(path);
    let Ok(c_path) = CString::new(target_dir.as_os_str().as_bytes()) else {
        return (0, 0);
    };
    let mut stat: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(c_path.as_ptr(), &mut stat) } == 0 {
        #[allow(clippy::useless_conversion)]
        let frsize = if stat.f_frsize > 0 {
            u64::from(stat.f_frsize)
        } else {
            u64::from(stat.f_bsize)
        };
        #[allow(clippy::useless_conversion)]
        let total = u64::from(stat.f_blocks).saturating_mul(frsize);
        #[allow(clippy::useless_conversion)]
        let avail = u64::from(stat.f_bavail).saturating_mul(frsize);
        return (total, avail);
    }
    (0, 0)
}

// ============================================================================
// Native Clipboard Paste (Files, Screenshots -> PNG, Text)
// ============================================================================

fn paste_temp_dir() -> Result<PathBuf, String> {
    let dir = std::env::temp_dir().join("nexsend_paste");
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    // Best-effort cleanup of pasted screenshots older than 24 hours
    let cutoff_ms = now_ms().saturating_sub(24 * 3_600 * 1_000);
    if let Ok(rd) = fs::read_dir(&dir) {
        for entry in rd.flatten() {
            if let Ok(meta) = entry.metadata() {
                let mtime = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map(|d| d.as_millis() as u64)
                    .unwrap_or(u64::MAX);
                if mtime < cutoff_ms {
                    let _ = fs::remove_file(entry.path());
                }
            }
        }
    }
    Ok(dir)
}

/// Converts a Windows `CF_DIB` (`BITMAPINFOHEADER` + BGR/BGRA pixels) buffer into a valid PNG image.
pub fn dib_bytes_to_png(dib: &[u8]) -> Result<Vec<u8>, String> {
    if dib.len() < 40 {
        return Err("Clipboard bitmap header is too short.".to_string());
    }
    let bi_size = u32::from_le_bytes([dib[0], dib[1], dib[2], dib[3]]) as usize;
    if bi_size < 40 || bi_size > dib.len() {
        return Err("Invalid DIB header size.".to_string());
    }
    let width_i32 = i32::from_le_bytes([dib[4], dib[5], dib[6], dib[7]]);
    let height_i32 = i32::from_le_bytes([dib[8], dib[9], dib[10], dib[11]]);
    let top_down = height_i32 < 0;
    let width = u32::try_from(width_i32).map_err(|_| "Invalid bitmap width.")?;
    let height = height_i32.unsigned_abs();
    if width == 0 || height == 0 || width > 16_384 || height > 16_384 {
        return Err("Unsupported clipboard bitmap dimensions.".to_string());
    }
    let bit_count = u16::from_le_bytes([dib[14], dib[15]]);
    let compression = u32::from_le_bytes([dib[16], dib[17], dib[18], dib[19]]);
    let clr_used = u32::from_le_bytes([dib[32], dib[33], dib[34], dib[35]]) as usize;

    if bit_count != 24 && bit_count != 32 {
        return Err(format!("Unsupported clipboard bitmap bit depth ({bit_count}-bpp)."));
    }
    // BI_RGB = 0, BI_BITFIELDS = 3
    if compression != 0 && compression != 3 {
        return Err("Unsupported compressed clipboard bitmap.".to_string());
    }

    let extra_masks = if compression == 3 && bi_size == 40 {
        12usize
    } else {
        0usize
    };
    let palette_bytes = clr_used.saturating_mul(4);
    let pixel_offset = bi_size
        .saturating_add(extra_masks)
        .saturating_add(palette_bytes);
    if pixel_offset > dib.len() {
        return Err("Truncated clipboard bitmap palette/header.".to_string());
    }

    let w = width as usize;
    let h = height as usize;
    let row_stride = (w * (bit_count as usize)).div_ceil(32) * 4;
    let required_bytes = row_stride
        .checked_mul(h)
        .ok_or_else(|| "Bitmap size overflow.".to_string())?;
    let pixels = dib
        .get(pixel_offset..pixel_offset + required_bytes)
        .ok_or_else(|| "Clipboard bitmap pixel buffer is truncated.".to_string())?;

    let mut rgba = vec![0u8; w * h * 4];
    let mut any_nonzero_alpha = false;

    for out_y in 0..h {
        let src_y = if top_down { out_y } else { h - 1 - out_y };
        let src_row = &pixels[src_y * row_stride..(src_y + 1) * row_stride];
        let dst_row = &mut rgba[out_y * w * 4..(out_y + 1) * w * 4];

        if bit_count == 32 {
            for x in 0..w {
                let b = src_row[x * 4];
                let g = src_row[x * 4 + 1];
                let r = src_row[x * 4 + 2];
                let a = src_row[x * 4 + 3];
                if a != 0 {
                    any_nonzero_alpha = true;
                }
                dst_row[x * 4] = r;
                dst_row[x * 4 + 1] = g;
                dst_row[x * 4 + 2] = b;
                dst_row[x * 4 + 3] = a;
            }
        } else {
            any_nonzero_alpha = true;
            for x in 0..w {
                let b = src_row[x * 3];
                let g = src_row[x * 3 + 1];
                let r = src_row[x * 3 + 2];
                dst_row[x * 4] = r;
                dst_row[x * 4 + 1] = g;
                dst_row[x * 4 + 2] = b;
                dst_row[x * 4 + 3] = 255;
            }
        }
    }

    // Windows GDI PrintScreen / legacy BitBlt leaves alpha = 0 across all pixels in 32-bpp BI_RGB DIBs
    if !any_nonzero_alpha {
        for px in rgba.chunks_exact_mut(4) {
            px[3] = 255;
        }
    }

    let mut png_bytes = Vec::new();
    {
        let mut encoder = png::Encoder::new(&mut png_bytes, width, height);
        encoder.set_color(png::ColorType::Rgba);
        encoder.set_depth(png::BitDepth::Eight);
        let mut writer = encoder.write_header().map_err(|e| e.to_string())?;
        writer.write_image_data(&rgba).map_err(|e| e.to_string())?;
    }
    Ok(png_bytes)
}

#[cfg(windows)]
pub fn read_os_clipboard() -> Result<ClipboardPastePayload, String> {
    use std::ffi::OsString;
    use std::os::windows::ffi::OsStringExt;
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, GetClipboardData, IsClipboardFormatAvailable, OpenClipboard,
    };
    use windows_sys::Win32::System::Memory::{GlobalLock, GlobalSize, GlobalUnlock};
    use windows_sys::Win32::System::Ole::{CF_DIB, CF_HDROP, CF_UNICODETEXT};
    use windows_sys::Win32::UI::Shell::{DragQueryFileW, HDROP};

    struct ClipboardGuard;
    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            unsafe {
                CloseClipboard();
            }
        }
    }

    struct GlobalLockGuard(*mut core::ffi::c_void);
    impl Drop for GlobalLockGuard {
        fn drop(&mut self) {
            unsafe {
                GlobalUnlock(self.0);
            }
        }
    }

    let mut opened = false;
    for _ in 0..5 {
        if unsafe { OpenClipboard(std::ptr::null_mut()) } != 0 {
            opened = true;
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(12));
    }
    if !opened {
        return Err("Clipboard is currently busy in another application.".to_string());
    }
    let _clip_guard = ClipboardGuard;

    // 1. CF_HDROP: Copied files/folders from Windows Explorer
    if unsafe { IsClipboardFormatAvailable(u32::from(CF_HDROP)) } != 0 {
        let h = unsafe { GetClipboardData(u32::from(CF_HDROP)) };
        if !h.is_null() {
            let hdrop = h as HDROP;
            let count = unsafe { DragQueryFileW(hdrop, 0xFFFF_FFFF, std::ptr::null_mut(), 0) };
            let mut paths = Vec::new();
            for idx in 0..count {
                let len = unsafe { DragQueryFileW(hdrop, idx, std::ptr::null_mut(), 0) };
                if len == 0 {
                    continue;
                }
                let mut buf = vec![0u16; (len + 1) as usize];
                let copied = unsafe { DragQueryFileW(hdrop, idx, buf.as_mut_ptr(), len + 1) };
                if copied > 0 {
                    let pb = PathBuf::from(OsString::from_wide(&buf[..copied as usize]));
                    if pb.exists() {
                        paths.push(pb.to_string_lossy().to_string());
                    }
                }
            }
            if !paths.is_empty() {
                return Ok(ClipboardPastePayload::Files { paths });
            }
        }
    }

    // 2. CF_DIB: Screenshots / copied images
    if unsafe { IsClipboardFormatAvailable(u32::from(CF_DIB)) } != 0 {
        let h = unsafe { GetClipboardData(u32::from(CF_DIB)) };
        if !h.is_null() {
            let size = unsafe { GlobalSize(h) };
            let ptr = unsafe { GlobalLock(h) } as *const u8;
            if !ptr.is_null() && size >= 40 {
                let _lock_guard = GlobalLockGuard(h);
                let slice = unsafe { std::slice::from_raw_parts(ptr, size) };
                let png_bytes = dib_bytes_to_png(slice)?;
                let out_dir = paste_temp_dir()?;
                let out_path = out_dir.join(format!("Screenshot_{}.png", now_ms()));
                atomic_write_bytes_restricted(&out_path, &png_bytes)?;
                return Ok(ClipboardPastePayload::Image {
                    path: out_path.to_string_lossy().to_string(),
                });
            }
        }
    }

    // 3. CF_UNICODETEXT: Copied text / URLs
    if unsafe { IsClipboardFormatAvailable(u32::from(CF_UNICODETEXT)) } != 0 {
        let h = unsafe { GetClipboardData(u32::from(CF_UNICODETEXT)) };
        if !h.is_null() {
            let size_bytes = unsafe { GlobalSize(h) }.min(1024 * 1024 * 2);
            let ptr = unsafe { GlobalLock(h) } as *const u16;
            if !ptr.is_null() && size_bytes >= 2 {
                let _lock_guard = GlobalLockGuard(h);
                let max_words = size_bytes / 2;
                let words = unsafe { std::slice::from_raw_parts(ptr, max_words) };
                let end = words.iter().position(|&c| c == 0).unwrap_or(max_words);
                let text = String::from_utf16_lossy(&words[..end]);
                if !text.trim().is_empty() {
                    return Ok(ClipboardPastePayload::Text { text });
                }
            }
        }
    }

    Ok(ClipboardPastePayload::Empty)
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn read_os_clipboard() -> Result<ClipboardPastePayload, String> {
    let has_wayland = std::env::var("WAYLAND_DISPLAY")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);

    let types_txt = if has_wayland {
        std::process::Command::new("wl-paste")
            .arg("--list-types")
            .output()
            .ok()
            .filter(|o| o.status.success())
            .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
            .unwrap_or_default()
    } else {
        std::process::Command::new("xclip")
            .args(["-selection", "clipboard", "-t", "TARGETS", "-o"])
            .output()
            .ok()
            .filter(|o| o.status.success())
            .map(|o| String::from_utf8_lossy(&o.stdout).to_string())
            .unwrap_or_default()
    };

    if types_txt.contains("text/uri-list") {
        let raw_uris = if has_wayland {
            std::process::Command::new("wl-paste")
                .args(["--no-newline", "--type", "text/uri-list"])
                .output()
                .ok()
        } else {
            std::process::Command::new("xclip")
                .args(["-selection", "clipboard", "-t", "text/uri-list", "-o"])
                .output()
                .ok()
        };
        if let Some(out) = raw_uris.filter(|o| o.status.success()) {
            let paths = parse_uri_list_paths(&String::from_utf8_lossy(&out.stdout));
            if !paths.is_empty() {
                return Ok(ClipboardPastePayload::Files { paths });
            }
        }
    }

    if types_txt.contains("image/png") {
        let raw_png = if has_wayland {
            std::process::Command::new("wl-paste")
                .args(["--no-newline", "--type", "image/png"])
                .output()
                .ok()
        } else {
            std::process::Command::new("xclip")
                .args(["-selection", "clipboard", "-t", "image/png", "-o"])
                .output()
                .ok()
        };
        if let Some(out) = raw_png.filter(|o| o.status.success() && o.stdout.starts_with(b"\x89PNG\r\n\x1a\n")) {
            let out_dir = paste_temp_dir()?;
            let out_path = out_dir.join(format!("Screenshot_{}.png", now_ms()));
            atomic_write_bytes_restricted(&out_path, &out.stdout)?;
            return Ok(ClipboardPastePayload::Image {
                path: out_path.to_string_lossy().to_string(),
            });
        }
    }

    let raw_text = if has_wayland {
        std::process::Command::new("wl-paste")
            .arg("--no-newline")
            .output()
            .ok()
    } else {
        std::process::Command::new("xclip")
            .args(["-selection", "clipboard", "-o"])
            .output()
            .ok()
    };
    if let Some(out) = raw_text.filter(|o| o.status.success()) {
        let text = String::from_utf8_lossy(&out.stdout).to_string();
        if !text.trim().is_empty() {
            return Ok(ClipboardPastePayload::Text { text });
        }
    }

    Ok(ClipboardPastePayload::Empty)
}

#[cfg(target_os = "macos")]
pub fn read_os_clipboard() -> Result<ClipboardPastePayload, String> {
    if let Ok(out) = std::process::Command::new("pbpaste").output() {
        if out.status.success() {
            let text = String::from_utf8_lossy(&out.stdout).to_string();
            if !text.trim().is_empty() {
                return Ok(ClipboardPastePayload::Text { text });
            }
        }
    }
    Ok(ClipboardPastePayload::Empty)
}

#[cfg(all(unix, not(target_os = "macos")))]
fn parse_uri_list_paths(raw: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if let Some(rest) = trimmed.strip_prefix("file://") {
            let path_part = rest.strip_prefix("localhost/").map(|s| format!("/{s}")).unwrap_or_else(|| rest.to_string());
            let decoded = percent_decode_utf8(&path_part);
            let pb = PathBuf::from(&decoded);
            if pb.exists() {
                out.push(pb.to_string_lossy().to_string());
            }
        }
    }
    out
}

#[cfg(all(unix, not(target_os = "macos")))]
fn percent_decode_utf8(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex_str) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex_str, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

// ============================================================================
// Lightweight OS Clipboard Text Read/Write (E2EE MyDevice Sync)
// ============================================================================

const MAX_CLIPBOARD_SYNC_TEXT_BYTES: usize = 2 * 1024 * 1024; // 2 MiB max text payload

/// Reads only plain UTF-8/UTF-16 text from the OS clipboard without decoding DIB bitmaps
/// or writing temporary screenshot files (used by the 1.5s opt-in clipboard poller).
#[cfg(windows)]
pub fn read_os_clipboard_text_only() -> Result<Option<String>, String> {
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, GetClipboardData, IsClipboardFormatAvailable, OpenClipboard,
    };
    use windows_sys::Win32::System::Memory::{GlobalLock, GlobalSize, GlobalUnlock};
    use windows_sys::Win32::System::Ole::CF_UNICODETEXT;

    if unsafe { IsClipboardFormatAvailable(u32::from(CF_UNICODETEXT)) } == 0 {
        return Ok(None);
    }

    struct ClipboardGuard;
    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            unsafe {
                CloseClipboard();
            }
        }
    }

    struct GlobalLockGuard(*mut core::ffi::c_void);
    impl Drop for GlobalLockGuard {
        fn drop(&mut self) {
            unsafe {
                GlobalUnlock(self.0);
            }
        }
    }

    let mut opened = false;
    for _ in 0..3 {
        if unsafe { OpenClipboard(std::ptr::null_mut()) } != 0 {
            opened = true;
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(8));
    }
    if !opened {
        return Ok(None);
    }
    let _clip_guard = ClipboardGuard;

    let h = unsafe { GetClipboardData(u32::from(CF_UNICODETEXT)) };
    if h.is_null() {
        return Ok(None);
    }
    let size_bytes = unsafe { GlobalSize(h) }.min(MAX_CLIPBOARD_SYNC_TEXT_BYTES);
    let ptr = unsafe { GlobalLock(h) } as *const u16;
    if ptr.is_null() || size_bytes < 2 {
        return Ok(None);
    }
    let _lock_guard = GlobalLockGuard(h);
    let max_words = size_bytes / 2;
    let words = unsafe { std::slice::from_raw_parts(ptr, max_words) };
    let end = words.iter().position(|&c| c == 0).unwrap_or(max_words);
    let text = String::from_utf16_lossy(&words[..end]);
    if text.trim().is_empty() {
        Ok(None)
    } else {
        Ok(Some(text))
    }
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn read_os_clipboard_text_only() -> Result<Option<String>, String> {
    let has_wayland = std::env::var("WAYLAND_DISPLAY")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);

    let out_opt = if has_wayland {
        std::process::Command::new("wl-paste")
            .args(["--no-newline", "--type", "text/plain"])
            .output()
            .ok()
    } else {
        std::process::Command::new("xclip")
            .args(["-selection", "clipboard", "-t", "UTF8_STRING", "-o"])
            .output()
            .ok()
            .filter(|o| o.status.success())
            .or_else(|| {
                std::process::Command::new("xclip")
                    .args(["-selection", "clipboard", "-o"])
                    .output()
                    .ok()
            })
    };

    if let Some(out) = out_opt.filter(|o| o.status.success()) {
        if out.stdout.len() <= MAX_CLIPBOARD_SYNC_TEXT_BYTES {
            let text = String::from_utf8_lossy(&out.stdout).to_string();
            if !text.trim().is_empty() {
                return Ok(Some(text));
            }
        }
    }
    Ok(None)
}

#[cfg(target_os = "macos")]
pub fn read_os_clipboard_text_only() -> Result<Option<String>, String> {
    if let Ok(out) = std::process::Command::new("pbpaste").output() {
        if out.status.success() && out.stdout.len() <= MAX_CLIPBOARD_SYNC_TEXT_BYTES {
            let text = String::from_utf8_lossy(&out.stdout).to_string();
            if !text.trim().is_empty() {
                return Ok(Some(text));
            }
        }
    }
    Ok(None)
}

/// Writes UTF-8 text to the OS clipboard (`CF_UNICODETEXT` via `SetClipboardData` on Windows,
/// `wl-copy` / `xclip` on Linux, `pbcopy` on macOS).
#[cfg(windows)]
pub fn write_os_clipboard_text(text: &str) -> Result<(), String> {
    use windows_sys::Win32::Foundation::GlobalFree;
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, EmptyClipboard, OpenClipboard, SetClipboardData,
    };
    use windows_sys::Win32::System::Memory::{
        GlobalAlloc, GlobalLock, GlobalUnlock, GMEM_MOVEABLE,
    };
    use windows_sys::Win32::System::Ole::CF_UNICODETEXT;

    if text.len() > MAX_CLIPBOARD_SYNC_TEXT_BYTES {
        return Err("Clipboard text exceeds maximum allowed size (2 MiB).".to_string());
    }

    struct ClipboardGuard;
    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            unsafe {
                CloseClipboard();
            }
        }
    }

    let mut opened = false;
    for _ in 0..5 {
        if unsafe { OpenClipboard(std::ptr::null_mut()) } != 0 {
            opened = true;
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(12));
    }
    if !opened {
        return Err("Clipboard is currently busy in another application.".to_string());
    }
    let _clip_guard = ClipboardGuard;

    if unsafe { EmptyClipboard() } == 0 {
        return Err("Could not clear OS clipboard before writing.".to_string());
    }

    let wide: Vec<u16> = text.encode_utf16().chain(std::iter::once(0)).collect();
    let byte_len = wide
        .len()
        .checked_mul(std::mem::size_of::<u16>())
        .ok_or_else(|| "Clipboard UTF-16 buffer overflow.".to_string())?;

    let hmem = unsafe { GlobalAlloc(GMEM_MOVEABLE, byte_len) };
    if hmem.is_null() {
        return Err("Could not allocate global clipboard memory.".to_string());
    }

    let ptr = unsafe { GlobalLock(hmem) } as *mut u16;
    if ptr.is_null() {
        unsafe {
            GlobalFree(hmem);
        }
        return Err("Could not lock global clipboard memory.".to_string());
    }

    unsafe {
        std::ptr::copy_nonoverlapping(wide.as_ptr(), ptr, wide.len());
        GlobalUnlock(hmem);
    }

    // Ownership of `hmem` transfers to the OS if and only if `SetClipboardData` succeeds.
    let res = unsafe { SetClipboardData(u32::from(CF_UNICODETEXT), hmem) };
    if res.is_null() {
        unsafe {
            GlobalFree(hmem);
        }
        return Err("SetClipboardData failed to publish CF_UNICODETEXT.".to_string());
    }

    Ok(())
}

#[cfg(all(unix, not(target_os = "macos")))]
pub fn write_os_clipboard_text(text: &str) -> Result<(), String> {
    use std::process::{Command, Stdio};

    if text.len() > MAX_CLIPBOARD_SYNC_TEXT_BYTES {
        return Err("Clipboard text exceeds maximum allowed size (2 MiB).".to_string());
    }

    let has_wayland = std::env::var("WAYLAND_DISPLAY")
        .map(|v| !v.trim().is_empty())
        .unwrap_or(false);

    let try_pipe_cmd = |program: &str, args: &[&str]| -> bool {
        let Ok(mut child) = Command::new(program)
            .args(args)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        else {
            return false;
        };
        if let Some(mut stdin) = child.stdin.take() {
            if stdin.write_all(text.as_bytes()).is_err() {
                return false;
            }
        }
        child.wait().map(|s| s.success()).unwrap_or(false)
    };

    if has_wayland && try_pipe_cmd("wl-copy", &[]) {
        return Ok(());
    }
    if try_pipe_cmd("xclip", &["-selection", "clipboard", "-i"]) {
        return Ok(());
    }
    if try_pipe_cmd("xsel", &["--clipboard", "--input"]) {
        return Ok(());
    }
    if !has_wayland && try_pipe_cmd("wl-copy", &[]) {
        return Ok(());
    }

    Err("Could not write to clipboard (install wl-copy on Wayland or xclip/xsel on X11).".to_string())
}

#[cfg(target_os = "macos")]
pub fn write_os_clipboard_text(text: &str) -> Result<(), String> {
    use std::process::{Command, Stdio};

    if text.len() > MAX_CLIPBOARD_SYNC_TEXT_BYTES {
        return Err("Clipboard text exceeds maximum allowed size (2 MiB).".to_string());
    }

    let mut child = Command::new("pbcopy")
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("Could not spawn pbcopy: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(text.as_bytes())
            .map_err(|e| format!("Failed writing to pbcopy: {e}"))?;
    }
    let status = child.wait().map_err(|e| e.to_string())?;
    if status.success() {
        Ok(())
    } else {
        Err("pbcopy exited with an error.".to_string())
    }
}

// ============================================================================
// OS Login Autostart (Windows HKCU Run / Linux XDG Autostart)
// ============================================================================

#[cfg(windows)]
const WIN_RUN_SUBKEY: &str = "Software\\Microsoft\\Windows\\CurrentVersion\\Run";
#[cfg(windows)]
const WIN_RUN_VALUE_NAME: &str = "NexSend";

#[cfg(windows)]
pub fn get_os_autostart() -> AutostartStatus {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegOpenKeyExW, RegQueryValueExW, HKEY, HKEY_CURRENT_USER, KEY_READ, REG_SZ,
    };

    let subkey_w: Vec<u16> = std::ffi::OsStr::new(WIN_RUN_SUBKEY)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let val_w: Vec<u16> = std::ffi::OsStr::new(WIN_RUN_VALUE_NAME)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();

    let mut hkey: HKEY = std::ptr::null_mut();
    let status = unsafe {
        RegOpenKeyExW(
            HKEY_CURRENT_USER,
            subkey_w.as_ptr(),
            0,
            KEY_READ,
            &mut hkey,
        )
    };
    if status != 0 || hkey.is_null() {
        return AutostartStatus {
            enabled: false,
            minimized: false,
        };
    }

    let mut reg_type = 0u32;
    let mut byte_len = 0u32;
    let q1 = unsafe {
        RegQueryValueExW(
            hkey,
            val_w.as_ptr(),
            std::ptr::null(),
            &mut reg_type,
            std::ptr::null_mut(),
            &mut byte_len,
        )
    };
    if q1 != 0 || reg_type != REG_SZ || byte_len < 2 {
        unsafe {
            RegCloseKey(hkey);
        }
        return AutostartStatus {
            enabled: false,
            minimized: false,
        };
    }

    let mut buf = vec![0u16; (byte_len as usize).div_ceil(2)];
    let q2 = unsafe {
        RegQueryValueExW(
            hkey,
            val_w.as_ptr(),
            std::ptr::null(),
            &mut reg_type,
            buf.as_mut_ptr() as *mut u8,
            &mut byte_len,
        )
    };
    unsafe {
        RegCloseKey(hkey);
    }
    if q2 != 0 {
        return AutostartStatus {
            enabled: false,
            minimized: false,
        };
    }
    let end = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    let cmd = String::from_utf16_lossy(&buf[..end]);
    if cmd.trim().is_empty() {
        AutostartStatus {
            enabled: false,
            minimized: false,
        }
    } else {
        AutostartStatus {
            enabled: true,
            minimized: cmd.contains("--minimized"),
        }
    }
}

#[cfg(windows)]
pub fn set_os_autostart(enabled: bool, minimized: bool, exe_path: &Path) -> Result<AutostartStatus, String> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Foundation::ERROR_FILE_NOT_FOUND;
    use windows_sys::Win32::System::Registry::{
        RegCloseKey, RegCreateKeyExW, RegDeleteValueW, RegSetValueExW, HKEY, HKEY_CURRENT_USER,
        KEY_SET_VALUE, REG_SZ,
    };

    let subkey_w: Vec<u16> = std::ffi::OsStr::new(WIN_RUN_SUBKEY)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();
    let val_w: Vec<u16> = std::ffi::OsStr::new(WIN_RUN_VALUE_NAME)
        .encode_wide()
        .chain(std::iter::once(0))
        .collect();

    let mut hkey: HKEY = std::ptr::null_mut();
    let open_res = unsafe {
        RegCreateKeyExW(
            HKEY_CURRENT_USER,
            subkey_w.as_ptr(),
            0,
            std::ptr::null(),
            0,
            KEY_SET_VALUE,
            std::ptr::null(),
            &mut hkey,
            std::ptr::null_mut(),
        )
    };
    if open_res != 0 || hkey.is_null() {
        return Err(format!("Could not open HKCU Run registry key (code {open_res})."));
    }

    if enabled {
        let raw_exe = exe_path.to_string_lossy();
        let clean_exe = raw_exe.strip_prefix(r"\\?\").unwrap_or(&raw_exe);
        let cmd = if minimized {
            format!("\"{clean_exe}\" --minimized")
        } else {
            format!("\"{clean_exe}\"")
        };
        let cmd_w: Vec<u16> = std::ffi::OsStr::new(&cmd)
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let set_res = unsafe {
            RegSetValueExW(
                hkey,
                val_w.as_ptr(),
                0,
                REG_SZ,
                cmd_w.as_ptr() as *const u8,
                (cmd_w.len() * 2) as u32,
            )
        };
        unsafe {
            RegCloseKey(hkey);
        }
        if set_res != 0 {
            return Err(format!("Failed to write HKCU Run autostart entry (code {set_res})."));
        }
        Ok(AutostartStatus { enabled: true, minimized })
    } else {
        let del_res = unsafe { RegDeleteValueW(hkey, val_w.as_ptr()) };
        unsafe {
            RegCloseKey(hkey);
        }
        if del_res != 0 && del_res != ERROR_FILE_NOT_FOUND {
            return Err(format!("Failed to remove HKCU Run autostart entry (code {del_res})."));
        }
        Ok(AutostartStatus {
            enabled: false,
            minimized: false,
        })
    }
}

#[cfg(not(windows))]
fn linux_autostart_desktop_path() -> Option<PathBuf> {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        if !xdg.trim().is_empty() {
            return Some(PathBuf::from(xdg).join("autostart/app.nexsend.desktop"));
        }
    }
    dirs::home_dir().map(|h| h.join(".config/autostart/app.nexsend.desktop"))
}

#[cfg(not(windows))]
pub fn get_os_autostart() -> AutostartStatus {
    let Some(path) = linux_autostart_desktop_path() else {
        return AutostartStatus {
            enabled: false,
            minimized: false,
        };
    };
    let Ok(txt) = fs::read_to_string(&path) else {
        return AutostartStatus {
            enabled: false,
            minimized: false,
        };
    };
    let disabled = txt.lines().any(|l| {
        let t = l.trim();
        t.eq_ignore_ascii_case("Hidden=true")
            || t.eq_ignore_ascii_case("X-GNOME-Autostart-enabled=false")
    });
    if disabled {
        AutostartStatus {
            enabled: false,
            minimized: false,
        }
    } else {
        AutostartStatus {
            enabled: true,
            minimized: txt.contains("--minimized"),
        }
    }
}

#[cfg(not(windows))]
pub fn set_os_autostart(enabled: bool, minimized: bool, exe_path: &Path) -> Result<AutostartStatus, String> {
    let path = linux_autostart_desktop_path()
        .ok_or_else(|| "Could not determine XDG autostart directory.".to_string())?;
    if enabled {
        let escaped_exe = exe_path.to_string_lossy().replace('"', "\\\"");
        let exec_line = if minimized {
            format!("\"{escaped_exe}\" --minimized")
        } else {
            format!("\"{escaped_exe}\"")
        };
        let entry = format!(
            "[Desktop Entry]\nType=Application\nName=NexSend\nComment=Fast, encrypted cross-platform file and folder sharing\nExec={exec_line}\nIcon=app.nexsend.desktop\nTerminal=false\nStartupWMClass=nexsend-desktop\nX-GNOME-Autostart-enabled=true\n"
        );
        atomic_write_bytes_restricted(&path, entry.as_bytes())?;
        Ok(AutostartStatus { enabled: true, minimized })
    } else {
        if path.exists() {
            fs::remove_file(&path).map_err(|e| e.to_string())?;
        }
        Ok(AutostartStatus {
            enabled: false,
            minimized: false,
        })
    }
}

// ============================================================================
// Polite Native OS Notifications (Injection-Safe, Non-Focus-Stealing)
// ============================================================================

pub fn send_polite_os_notification(title: &str, body: &str) {
    let clean_title: String = title
        .chars()
        .filter(|c| !c.is_control())
        .take(96)
        .collect();
    let clean_body: String = body
        .chars()
        .filter(|c| !c.is_control())
        .take(220)
        .collect();
    if clean_title.trim().is_empty() {
        return;
    }

    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        // Static constant script reading env vars — zero string interpolation of peer text
        const TOAST_SCRIPT: &str = r#"
$ErrorActionPreference = 'SilentlyContinue'
$t = [System.Security.SecurityElement]::Escape($env:NEXSEND_NOTIFY_TITLE)
$b = [System.Security.SecurityElement]::Escape($env:NEXSEND_NOTIFY_BODY)
[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
[Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
$xml = New-Object Windows.Data.Xml.Dom.XmlDocument
$xml.LoadXml("<toast><visual><binding template='ToastGeneric'><text>$t</text><text>$b</text></binding></visual></toast>")
$toast = [Windows.UI.Notifications.ToastNotification]::new($xml)
[Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('app.nexsend.desktop').Show($toast)
"#;
        let _ = std::process::Command::new("powershell")
            .args([
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle",
                "Hidden",
                "-Command",
                TOAST_SCRIPT,
            ])
            .env("NEXSEND_NOTIFY_TITLE", &clean_title)
            .env("NEXSEND_NOTIFY_BODY", &clean_body)
            .creation_flags(CREATE_NO_WINDOW)
            .spawn();
    }

    #[cfg(all(unix, not(target_os = "macos")))]
    {
        let _ = std::process::Command::new("notify-send")
            .args([
                "--app-name=NexSend",
                "--icon=app.nexsend.desktop",
                "--",
                &clean_title,
                &clean_body,
            ])
            .spawn();
    }

    #[cfg(target_os = "macos")]
    {
        let _ = std::process::Command::new("osascript")
            .args([
                "-e",
                "on run argv\ndisplay notification (item 2 of argv) with title (item 1 of argv)\nend run",
                "--",
                &clean_title,
                &clean_body,
            ])
            .spawn();
    }
}

// ============================================================================
// Shared Filesystem Helpers
// ============================================================================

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

fn atomic_write_bytes_restricted(target: &Path, bytes: &[u8]) -> Result<(), String> {
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
        }
    }
    let tmp = target.with_extension(format!("tmp.{}", rand::random::<u32>()));
    {
        let mut opts = OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            opts.mode(0o600);
        }
        let mut f = opts.open(&tmp).map_err(|e| e.to_string())?;
        if let Err(e) = f.write_all(bytes).and_then(|_| f.sync_all()) {
            let _ = fs::remove_file(&tmp);
            return Err(e.to_string());
        }
    }
    // `fs::rename` replaces an existing target on every supported platform (on Windows through
    // `MOVEFILE_REPLACE_EXISTING`). Deleting the target first would open a window in which a
    // failed rename leaves neither the old nor the new contents on disk.
    if let Err(e) = fs::rename(&tmp, target) {
        let _ = fs::remove_file(&tmp);
        return Err(e.to_string());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(target, fs::Permissions::from_mode(0o600));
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
        let name = entry.file_name().to_string_lossy().to_string();
        if name == ".nexsend-trash" {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            collect_files_recursive(&p, out);
        } else if ft.is_file() {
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
                modified_display: format_timestamp_ymd_hm(modified_ms),
            });
        }
    }
}

/// Matches only file names that NexSend itself creates. The sweep runs over the user's download
/// folder, so a looser pattern (such as any `*.resume.json`) would delete unrelated user files.
pub fn is_nexsend_temp_artifact(lower: &str) -> bool {
    lower.ends_with(".nexsend.part")
        || (lower.contains(".nexsend.") && lower.ends_with(".part"))
        || lower.ends_with(".nexsend.resume.json")
        || lower.ends_with(".nexsend.resume.tmp")
        || lower.ends_with(".nexsend.tmp")
        || (lower.starts_with("nexsend_web_dl_") && lower.ends_with(".tmp"))
}

fn sanitize_transfer_token(tid: &str) -> String {
    tid.chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .collect()
}

fn matches_active_transfer_artifact(lower_name: &str, active_tokens: &[String]) -> bool {
    active_tokens
        .iter()
        .any(|tok| !tok.is_empty() && lower_name.contains(tok.as_str()))
}

fn sweep_temp_artifacts_in_dir(
    dir: &Path,
    active_tokens: &[String],
    protected_canon: &std::collections::BTreeSet<PathBuf>,
    res: &mut TempCleanupResult,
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
        let name = entry.file_name().to_string_lossy().to_string();
        if name == ".nexsend-trash" || name == "vault" || name == "trash" {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            sweep_temp_artifacts_in_dir(&p, active_tokens, protected_canon, res);
        } else if ft.is_file() {
            let lower = name.to_ascii_lowercase();
            if !is_nexsend_temp_artifact(&lower) {
                continue;
            }
            if matches_active_transfer_artifact(&lower, active_tokens) {
                continue;
            }
            if let Ok(canon) = fs::canonicalize(&p) {
                if protected_canon.contains(&canon) {
                    continue;
                }
            }
            let bytes = entry.metadata().map(|m| m.len()).unwrap_or(0);
            if fs::remove_file(&p).is_ok() {
                res.removed_files = res.removed_files.saturating_add(1);
                res.reclaimed_bytes = res.reclaimed_bytes.saturating_add(bytes);
            }
        }
    }
}

/// Sweeps orphaned `.nexsend*.part`, `.nexsend.resume.json`, `nexsend_web_dl_*.tmp`,
/// stage scratch directories, and unreferenced `nexsend_paste` clipboard temp files.
pub fn clean_desktop_temp_files(
    download_dir: &Path,
    data_dir: Option<&Path>,
    paste_dir: Option<&Path>,
    active_transfer_ids: &std::collections::BTreeSet<String>,
    protected_paths: &std::collections::BTreeSet<PathBuf>,
) -> TempCleanupResult {
    let mut res = TempCleanupResult {
        removed_files: 0,
        reclaimed_bytes: 0,
    };
    let mut active_tokens: Vec<String> = Vec::new();
    for tid in active_transfer_ids {
        let raw_lower = tid.to_ascii_lowercase();
        if !raw_lower.is_empty() {
            active_tokens.push(raw_lower);
        }
        let safe = sanitize_transfer_token(tid);
        if !safe.is_empty() && !active_tokens.contains(&safe) {
            active_tokens.push(safe);
        }
    }

    let mut protected_canon = std::collections::BTreeSet::new();
    for p in protected_paths {
        if let Ok(c) = fs::canonicalize(p) {
            protected_canon.insert(c);
        }
        protected_canon.insert(p.clone());
    }

    if download_dir.exists() {
        sweep_temp_artifacts_in_dir(download_dir, &active_tokens, &protected_canon, &mut res);
    }

    if let Some(d_dir) = data_dir {
        if let Ok(rd) = fs::read_dir(d_dir) {
            for entry in rd.flatten() {
                let Ok(ft) = entry.file_type() else {
                    continue;
                };
                if ft.is_symlink() {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().to_string();
                let lower = name.to_ascii_lowercase();
                let p = entry.path();
                if ft.is_dir()
                    && (lower.starts_with(".nx_stage_save_") || lower.starts_with(".nx_stage_load_"))
                {
                    let bytes = compute_entry_size(&p);
                    if fs::remove_dir_all(&p).is_ok() {
                        res.removed_files = res.removed_files.saturating_add(1);
                        res.reclaimed_bytes = res.reclaimed_bytes.saturating_add(bytes);
                    }
                } else if ft.is_file()
                    && is_nexsend_temp_artifact(&lower)
                    && !matches_active_transfer_artifact(&lower, &active_tokens)
                {
                    let bytes = entry.metadata().map(|m| m.len()).unwrap_or(0);
                    if fs::remove_file(&p).is_ok() {
                        res.removed_files = res.removed_files.saturating_add(1);
                        res.reclaimed_bytes = res.reclaimed_bytes.saturating_add(bytes);
                    }
                }
            }
        }
    }

    let effective_paste_dir = paste_dir
        .map(Path::to_path_buf)
        .unwrap_or_else(|| std::env::temp_dir().join("nexsend_paste"));
    if effective_paste_dir.exists() {
        if let Ok(rd) = fs::read_dir(&effective_paste_dir) {
            for entry in rd.flatten() {
                let Ok(ft) = entry.file_type() else {
                    continue;
                };
                if ft.is_symlink() || !ft.is_file() {
                    continue;
                }
                let p = entry.path();
                let is_protected = protected_canon.contains(&p)
                    || fs::canonicalize(&p)
                        .map(|c| protected_canon.contains(&c))
                        .unwrap_or(false);
                if is_protected {
                    continue;
                }
                let bytes = entry.metadata().map(|m| m.len()).unwrap_or(0);
                if fs::remove_file(&p).is_ok() {
                    res.removed_files = res.removed_files.saturating_add(1);
                    res.reclaimed_bytes = res.reclaimed_bytes.saturating_add(bytes);
                }
            }
        }
    }

    res
}

/// Encodes binary bytes as standard RFC 4648 Base64 without external crate dependencies.
pub fn encode_base64_standard(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let b0 = chunk[0];
        let b1 = *chunk.get(1).unwrap_or(&0);
        let b2 = *chunk.get(2).unwrap_or(&0);
        out.push(TABLE[(b0 >> 2) as usize] as char);
        out.push(TABLE[(((b0 & 0x03) << 4) | (b1 >> 4)) as usize] as char);
        if chunk.len() > 1 {
            out.push(TABLE[(((b1 & 0x0F) << 2) | (b2 >> 6)) as usize] as char);
        } else {
            out.push('=');
        }
        if chunk.len() > 2 {
            out.push(TABLE[(b2 & 0x3F) as usize] as char);
        } else {
            out.push('=');
        }
    }
    out
}

/// Reads a bounded (`<= 4 MiB`) safe raster image and returns a `data:image/...;base64,...` URL
/// suitable for inline thumbnail previews under Tauri's `img-src 'self' data: blob:` CSP.
pub fn read_image_preview_data_url(path: &Path) -> Option<String> {
    const MAX_PREVIEW_FILE_BYTES: u64 = 4 * 1024 * 1024;
    let meta = fs::symlink_metadata(path).ok()?;
    if meta.file_type().is_symlink() || !meta.is_file() {
        return None;
    }
    let len = meta.len();
    if len == 0 || len > MAX_PREVIEW_FILE_BYTES {
        return None;
    }
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())?;
    let mime = match ext.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "bmp" => "image/bmp",
        "ico" => "image/x-icon",
        "avif" => "image/avif",
        _ => return None,
    };
    let raw = fs::read(path).ok()?;
    Some(format!("data:{mime};base64,{}", encode_base64_standard(&raw)))
}

fn walk_storage_stats(
    dir: &Path,
    total: &mut u64,
    part_bytes: &mut u64,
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
        let name = entry.file_name().to_string_lossy().to_string();
        if name == ".nexsend-trash" {
            continue;
        }
        let p = entry.path();
        if ft.is_dir() {
            walk_storage_stats(&p, total, part_bytes, cats);
        } else if ft.is_file() {
            let lower = name.to_ascii_lowercase();
            let len = entry.metadata().map(|m| m.len()).unwrap_or(0);
            *total = total.saturating_add(len);
            if is_nexsend_temp_artifact(&lower) {
                *part_bytes = part_bytes.saturating_add(len);
            } else {
                let cat = classify_file(&name).to_string();
                *cats.entry(cat).or_insert(0) += len;
            }
        }
    }
}

pub fn classify_file(name: &str) -> &'static str {
    let lower = name.to_ascii_lowercase();
    let ext = lower
        .rsplit_once('.')
        .map(|(_, e)| e)
        .unwrap_or("");
    match ext {
        "jpg" | "jpeg" | "png" | "webp" | "gif" | "heic" | "heif" | "avif" | "bmp" | "svg"
        | "ico" | "tif" | "tiff" | "raw" | "dng" | "cr2" | "nef" | "arw" => "Photos",
        "mp4" | "mkv" | "mov" | "webm" | "avi" | "flv" | "m4v" | "wmv" | "mpeg" | "mpg"
        | "3gp" => "Videos",
        "mp3" | "wav" | "flac" | "m4a" | "ogg" | "opus" | "aac" | "wma" | "aiff" | "alac" => {
            "Audio"
        }
        "pdf" | "doc" | "docx" | "txt" | "md" | "xlsx" | "xls" | "pptx" | "ppt" | "csv"
        | "tsv" | "odt" | "ods" | "odp" | "rtf" | "epub" | "json" | "xml" => "Documents",
        "exe" | "msi" | "apk" | "apks" | "deb" | "rpm" | "appimage" | "dmg" | "pkg" => "Apps",
        "zip" | "7z" | "tar" | "gz" | "tgz" | "rar" | "zst" | "bz2" | "xz" | "iso" => "Archives",
        _ => "Other",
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

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// Formats a Unix millisecond timestamp as `YYYY-MM-DD HH:MM` (proleptic Gregorian UTC).
pub fn format_timestamp_ymd_hm(unix_ms: u64) -> String {
    if unix_ms == 0 {
        return "1970-01-01 00:00".to_string();
    }
    let total_secs = (unix_ms / 1000) as i64;
    let days = total_secs.div_euclid(86_400);
    let day_secs = total_secs.rem_euclid(86_400);
    let hour = day_secs / 3600;
    let min = (day_secs % 3600) / 60;

    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02} {hour:02}:{min:02}")
}

fn format_clock_now() -> String {
    format_timestamp_ymd_hm(now_ms())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_vault_encrypted_index_no_plaintext_leak_and_truncation_rejected() {
        let dir = std::env::temp_dir().join(format!("nx_v3_test_{}", rand::random::<u32>()));
        let dl = dir.join("dl");
        fs::create_dir_all(&dl).unwrap();

        let src = dl.join("TopSecret_Financial_2026.pdf");
        let payload = vec![0xABu8; 150_000];
        fs::write(&src, &payload).unwrap();

        let mut vault = DesktopVault::new(&dir);
        // New vault rejects 4-char PIN; requires >= 6 chars
        assert!(vault.setup_or_unlock("4321").is_err());
        vault.setup_or_unlock("432198").unwrap();

        let locked = vault.lock_file(&src).unwrap();
        assert_eq!(locked.len(), 1);
        assert!(!src.exists());

        // Plaintext index.json MUST NOT exist on disk, and index.nxvault MUST NOT leak filename
        let vault_dir = dir.join("vault");
        assert!(!vault_dir.join("index.json").exists());
        assert!(vault_dir.join("index.nxvault").exists());
        let raw_idx = fs::read(vault_dir.join("index.nxvault")).unwrap();
        let raw_idx_lossy = String::from_utf8_lossy(&raw_idx);
        assert!(!raw_idx_lossy.contains("TopSecret_Financial_2026"));

        // Locate the opaque `<uuid>.nxvault` payload file
        let nxvault_files: Vec<PathBuf> = fs::read_dir(&vault_dir)
            .unwrap()
            .flatten()
            .map(|e| e.path())
            .filter(|p| {
                p.file_name()
                    .and_then(|n| n.to_str())
                    .map(|n| n.ends_with(".nxvault") && n != "index.nxvault")
                    .unwrap_or(false)
            })
            .collect();
        assert_eq!(nxvault_files.len(), 1);
        let enc_path = &nxvault_files[0];

        // Truncate ciphertext file to verify final-chunk AAD check catches truncation
        let original_ct = fs::read(enc_path).unwrap();
        fs::write(enc_path, &original_ct[..original_ct.len() / 2]).unwrap();
        assert!(vault.restore_item(&locked[0].id, &dl).is_err());

        // Restore untouched encrypted bytes and verify exact roundtrip
        fs::write(enc_path, &original_ct).unwrap();
        vault.lock_vault();
        assert!(!vault.status().unlocked);
        vault.setup_or_unlock("432198").unwrap();
        vault.restore_item(&locked[0].id, &dl).unwrap();
        assert_eq!(fs::read(&src).unwrap(), payload);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_vault_legacy_4digit_and_plaintext_index_migration() {
        let dir = std::env::temp_dir().join(format!("nx_v_legacy_{}", rand::random::<u32>()));
        let vault_dir = dir.join("vault");
        let dl = dir.join("dl");
        fs::create_dir_all(&vault_dir).unwrap();
        fs::create_dir_all(&dl).unwrap();

        // Simulate legacy v2 vault with 4-digit PIN ("4321"), meta.json, plaintext index.json, and .nexvault
        let salt: [u8; 16] = [7u8; 16];
        let legacy_key = derive_vault_key_pbkdf2("4321", &salt, 10_000);
        let legacy_meta = serde_json::json!({
            "salt_hex": hex::encode(salt),
            "verifier_hex": compute_verifier(&legacy_key),
            "kdf_version": 2,
            "iterations": 10_000,
            "failed_attempts": 0,
            "locked_until_ms": 0
        });
        fs::write(
            vault_dir.join("meta.json"),
            serde_json::to_vec_pretty(&legacy_meta).unwrap(),
        )
        .unwrap();

        let src_plain = dl.join("legacy_doc.txt");
        fs::write(&src_plain, b"legacy vault content").unwrap();
        let legacy_enc = vault_dir.join("v-1000-1.nexvault");
        stream_encrypt_file_v2(&legacy_key, &src_plain, &legacy_enc).unwrap();
        fs::remove_file(&src_plain).unwrap();

        let legacy_index = vec![VaultItem {
            id: "v-1000-1".to_string(),
            name: "legacy_doc.txt".to_string(),
            size_bytes: 20,
            locked_at: "12:00 UTC".to_string(),
        }];
        fs::write(
            vault_dir.join("index.json"),
            serde_json::to_vec_pretty(&legacy_index).unwrap(),
        )
        .unwrap();

        let mut vault = DesktopVault::new(&dir);
        assert!(vault.status().initialized);
        // Existing 4-digit PIN still unlocks and migrates plaintext index.json -> index.nxvault
        let items = vault.setup_or_unlock("4321").unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].name, "legacy_doc.txt");
        assert!(!vault_dir.join("index.json").exists());
        assert!(vault_dir.join("index.nxvault").exists());
        assert!(!legacy_enc.exists());

        vault.restore_item("v-1000-1", &dl).unwrap();
        assert_eq!(fs::read(&src_plain).unwrap(), b"legacy vault content");

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_trash_directory_restore_and_freedesktop_spec() {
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

        // Also verify FreeDesktop Trash 1.0 `.trashinfo` + `files/` spec
        let fd_file = dl.join("hello world.txt");
        fs::write(&fd_file, b"xdg trash payload").unwrap();
        let xdg_trash = dir.join("xdg_trash");
        move_to_freedesktop_trash_root(&fd_file, &xdg_trash).unwrap();
        assert!(!fd_file.exists());
        assert!(xdg_trash.join("files/hello world.txt").exists());
        let info_txt = fs::read_to_string(xdg_trash.join("info/hello world.txt.trashinfo")).unwrap();
        assert!(info_txt.starts_with("[Trash Info]\nPath="));
        assert!(info_txt.contains("hello%20world.txt"));
        assert!(info_txt.contains("DeletionDate="));

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_vault_lockout_persists_across_restarts() {
        let dir = std::env::temp_dir().join(format!("nx_v_lock_{}", rand::random::<u32>()));
        fs::create_dir_all(&dir).unwrap();

        let mut vault = DesktopVault::new(&dir);
        vault.setup_or_unlock("987654").unwrap();
        vault.lock_vault();

        for _ in 0..3 {
            assert!(vault.setup_or_unlock("000000").is_err());
        }
        drop(vault);

        let mut reopened = DesktopVault::new(&dir);
        let err = reopened.setup_or_unlock("987654").unwrap_err();
        assert!(
            err.contains("Too many incorrect PIN attempts"),
            "unexpected err: {err}"
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn test_query_disk_space_walks_nonexistent_ancestors_and_storage_breakdown() {
        let base = std::env::temp_dir().join(format!("nx_disk_anc_{}", rand::random::<u32>()));
        let deep_uncreated = base.join("a").join("b").join("c").join("uncreated_downloads");
        assert!(!deep_uncreated.exists());

        let (total, avail) = query_disk_space(&deep_uncreated);
        assert!(total > 0, "expected real disk total > 0, got {total}");
        assert!(avail > 0 && avail <= total);
        // Verify it is not the old fake 256 GiB / 64 GiB pair unless the drive actually happens to match
        assert!(!deep_uncreated.exists());

        // Verify storage report includes .part files, Vault size, and legacy Trash size
        let dl = base.join("Downloads");
        fs::create_dir_all(&dl).unwrap();
        fs::write(dl.join("movie.nexsend.part"), vec![1u8; 4096]).unwrap();
        fs::write(dl.join("photo.png"), vec![2u8; 2048]).unwrap();
        fs::create_dir_all(base.join("vault")).unwrap();
        fs::write(base.join("vault/blob.nxvault"), vec![3u8; 1024]).unwrap();
        fs::create_dir_all(base.join("trash")).unwrap();
        fs::write(base.join("trash/old.bin"), vec![4u8; 512]).unwrap();

        let report = analyze_desktop_storage_with_data_dir(&dl, Some(&base));
        assert_eq!(report.part_files_bytes, 4096);
        assert_eq!(report.vault_bytes, 1024);
        assert_eq!(report.trash_bytes, 512);
        assert_eq!(report.category_bytes.get("Incomplete (.part)"), Some(&4096));
        assert_eq!(report.category_bytes.get("Safe Vault"), Some(&1024));
        assert_eq!(report.category_bytes.get("Legacy Trash"), Some(&512));

        let _ = fs::remove_dir_all(&base);
    }

    #[test]
    fn test_dib_bytes_to_png_converts_32bpp_zero_alpha_screenshot() {
        // 2x2 32-bpp BI_RGB DIB with alpha = 0 (simulating Windows PrintScreen)
        let mut dib = vec![0u8; 40 + 16];
        dib[0..4].copy_from_slice(&40u32.to_le_bytes()); // biSize
        dib[4..8].copy_from_slice(&2i32.to_le_bytes()); // width = 2
        dib[8..12].copy_from_slice(&2i32.to_le_bytes()); // height = 2
        dib[12..14].copy_from_slice(&1u16.to_le_bytes()); // planes = 1
        dib[14..16].copy_from_slice(&32u16.to_le_bytes()); // bitCount = 32
        for px in dib[40..].chunks_exact_mut(4) {
            px.copy_from_slice(&[0xFF, 0x80, 0x20, 0x00]); // B, G, R, A=0
        }
        let png = dib_bytes_to_png(&dib).unwrap();
        assert!(png.starts_with(b"\x89PNG\r\n\x1a\n"));
    }

    #[test]
    fn test_classify_file_extended_categories_and_ymd_timestamp() {
        for photo in [
            "IMG_01.HEIC",
            "cover.avif",
            "sprite.bmp",
            "logo.svg",
            "app.ico",
            "shot.raw",
            "frame.dng",
            "canon.CR2",
            "nikon.nef",
            "sony.arw",
        ] {
            assert_eq!(classify_file(photo), "Photos", "expected Photos for {photo}");
        }
        for doc in [
            "budget.xlsx",
            "legacy.xls",
            "deck.pptx",
            "slides.ppt",
            "table.csv",
            "export.tsv",
            "letter.odt",
            "sheet.ods",
            "talk.odp",
            "notes.rtf",
            "book.epub",
        ] {
            assert_eq!(classify_file(doc), "Documents", "expected Documents for {doc}");
        }
        for arch in ["backup.rar", "dump.tar.zst", "pkg.bz2", "kernel.xz", "ubuntu.iso"] {
            assert_eq!(classify_file(arch), "Archives", "expected Archives for {arch}");
        }
        for audio in ["voice.ogg", "call.opus", "track.aac", "podcast.m4a", "clip.wma", "master.aiff"] {
            assert_eq!(classify_file(audio), "Audio", "expected Audio for {audio}");
        }
        for video in ["film.mkv", "capture.avi", "stream.flv", "episode.m4v", "clip.wmv"] {
            assert_eq!(classify_file(video), "Videos", "expected Videos for {video}");
        }

        // 2026-11-18 06:00:00 UTC = 1794981600000 ms
        assert_eq!(format_timestamp_ymd_hm(1_794_981_600_000), "2026-11-18 06:00");
    }

    #[test]
    fn test_clean_desktop_temp_files_sweeps_orphans_and_preserves_active_and_protected() {
        let base = std::env::temp_dir().join(format!("nx_clean_tmp_{}", rand::random::<u32>()));
        let dl = base.join("Downloads");
        let data = base.join("Data");
        let paste = base.join("Paste");
        fs::create_dir_all(&dl).unwrap();
        fs::create_dir_all(&data).unwrap();
        fs::create_dir_all(&paste).unwrap();

        let orphan_part = dl.join("video.mp4.nexsend.tx-old.part");
        let orphan_resume = dl.join("tx-old.nexsend.resume.json");
        let active_part = dl.join("big.iso.nexsend.tx-live-99.part");
        let real_download = dl.join("keep_me.pdf");
        // A user file that merely looks similar to a resume journal must never be swept.
        let user_resume_doc = dl.join("jane.resume.json");
        fs::write(&user_resume_doc, b"{}").unwrap();
        let orphan_paste = paste.join("Screenshot_100.png");
        let staged_paste = paste.join("Screenshot_staged.png");

        fs::write(&orphan_part, vec![1u8; 2000]).unwrap();
        fs::write(&orphan_resume, vec![2u8; 300]).unwrap();
        fs::write(&active_part, vec![3u8; 5000]).unwrap();
        fs::write(&real_download, vec![4u8; 1024]).unwrap();
        fs::write(&orphan_paste, vec![5u8; 700]).unwrap();
        fs::write(&staged_paste, vec![6u8; 800]).unwrap();

        let mut active_ids = std::collections::BTreeSet::new();
        active_ids.insert("tx-live-99".to_string());
        let mut protected = std::collections::BTreeSet::new();
        protected.insert(staged_paste.clone());

        let cleaned = clean_desktop_temp_files(
            &dl,
            Some(&data),
            Some(&paste),
            &active_ids,
            &protected,
        );
        assert_eq!(cleaned.removed_files, 3);
        assert_eq!(cleaned.reclaimed_bytes, 2000 + 300 + 700);
        assert!(!orphan_part.exists());
        assert!(!orphan_resume.exists());
        assert!(!orphan_paste.exists());
        assert!(user_resume_doc.exists());
        assert!(active_part.exists());
        assert!(real_download.exists());
        assert!(staged_paste.exists());

        // Also test bounded base64 data URL preview reader
        let tiny_png = dib_bytes_to_png(&{
            let mut dib = vec![0u8; 40 + 4];
            dib[0..4].copy_from_slice(&40u32.to_le_bytes());
            dib[4..8].copy_from_slice(&1i32.to_le_bytes());
            dib[8..12].copy_from_slice(&1i32.to_le_bytes());
            dib[12..14].copy_from_slice(&1u16.to_le_bytes());
            dib[14..16].copy_from_slice(&32u16.to_le_bytes());
            dib[40..44].copy_from_slice(&[0x10, 0x20, 0x30, 0xFF]);
            dib
        })
        .unwrap();
        let preview_file = dl.join("thumb.png");
        fs::write(&preview_file, &tiny_png).unwrap();
        let data_url = read_image_preview_data_url(&preview_file).unwrap();
        assert!(data_url.starts_with("data:image/png;base64,"));
        assert!(read_image_preview_data_url(&real_download).is_none());

        let _ = fs::remove_dir_all(&base);
    }
}
