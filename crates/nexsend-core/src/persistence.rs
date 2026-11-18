//! Atomic on-disk state persistence for `AppSettings`, `TrustStore`, `HistoryStore`,
//! and the local Ed25519 device identity seed.

use crate::crypto::TrustStore;
use crate::error::{CoreError, CoreResult};
use crate::history::HistoryStore;
use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
use crate::queue::PendingOfflineDelivery;
use crate::settings::AppSettings;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use zeroize::Zeroize;

static SAVE_COUNTER: AtomicU64 = AtomicU64::new(0);

fn path_lock(path: &Path) -> Arc<Mutex<()>> {
    static LOCKS: OnceLock<Mutex<HashMap<PathBuf, Arc<Mutex<()>>>>> = OnceLock::new();
    let map = LOCKS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut guard = map.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .entry(path.to_path_buf())
        .or_insert_with(|| Arc::new(Mutex::new(())))
        .clone()
}

/// Serializable bundle persisted inside the application data directory.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PersistedCoreState {
    pub identity_secret_hex: String,
    pub settings: AppSettings,
    pub trust_store: TrustStore,
    pub history: HistoryStore,
    #[serde(default)]
    pub offline_deliveries: Vec<PendingOfflineDelivery>,
}

impl PersistedCoreState {
    /// Extracts `(settings, trust_store, history)` without cloning while zeroizing `identity_secret_hex` on drop.
    pub fn into_parts(mut self) -> (AppSettings, TrustStore, HistoryStore) {
        let settings = std::mem::take(&mut self.settings);
        let trust_store = std::mem::take(&mut self.trust_store);
        let history = std::mem::take(&mut self.history);
        (settings, trust_store, history)
    }

    /// Extracts `(settings, trust_store, history, offline_deliveries)` while zeroizing `identity_secret_hex` on drop.
    pub fn into_parts_with_offline(
        mut self,
    ) -> (
        AppSettings,
        TrustStore,
        HistoryStore,
        Vec<PendingOfflineDelivery>,
    ) {
        let settings = std::mem::take(&mut self.settings);
        let trust_store = std::mem::take(&mut self.trust_store);
        let history = std::mem::take(&mut self.history);
        let offline = std::mem::take(&mut self.offline_deliveries);
        (settings, trust_store, history, offline)
    }
}

impl Drop for PersistedCoreState {
    fn drop(&mut self) {
        self.identity_secret_hex.zeroize();
    }
}

/// Manages atomic read/write of `nexsend-state.json` on disk.
#[derive(Debug, Clone)]
pub struct StatePersistenceManager {
    state_file_path: PathBuf,
}

impl StatePersistenceManager {
    pub fn new(data_dir: impl AsRef<Path>) -> Self {
        Self {
            state_file_path: data_dir.as_ref().join("nexsend-state.json"),
        }
    }

    pub fn state_file_path(&self) -> &Path {
        &self.state_file_path
    }

    /// Loads persisted state from disk if present, reconstructing the exact `LocalDeviceIdentity`.
    pub fn load(
        &self,
        form_factor: DeviceFormFactor,
        platform: DevicePlatform,
    ) -> CoreResult<Option<(LocalDeviceIdentity, PersistedCoreState)>> {
        let lock = path_lock(&self.state_file_path);
        let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
        if !self.state_file_path.exists() {
            return Ok(None);
        }
        let mut raw = fs::read(&self.state_file_path).map_err(|e| CoreError::IoError {
            message: format!("Failed to read {}: {e}", self.state_file_path.display()),
        })?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&self.state_file_path, fs::Permissions::from_mode(0o600));
        }
        let parse_res: Result<PersistedCoreState, _> = serde_json::from_slice(&raw);
        raw.zeroize();
        let mut persisted = parse_res.map_err(|_| CoreError::CorruptState)?;

        if persisted.settings.privacy_no_history_mode {
            persisted.history.clear();
        }

        let mut secret_vec = match hex::decode(&persisted.identity_secret_hex) {
            Ok(v) => v,
            Err(_) => {
                persisted.identity_secret_hex.zeroize();
                return Err(CoreError::CorruptState);
            }
        };
        if secret_vec.len() != 32 {
            secret_vec.zeroize();
            persisted.identity_secret_hex.zeroize();
            return Err(CoreError::CorruptState);
        }
        let mut secret_arr = [0u8; 32];
        secret_arr.copy_from_slice(&secret_vec);
        secret_vec.zeroize();

        let identity = LocalDeviceIdentity::from_secret_bytes(
            &secret_arr,
            &persisted.settings.device_name,
            &persisted.settings.avatar_icon,
            form_factor,
            platform,
        );
        secret_arr.zeroize();

        Ok(Some((identity, persisted)))
    }

    /// Atomically writes `PersistedCoreState` under a per-path mutex using a unique temporary file.
    pub fn save(&self, mut state: PersistedCoreState) -> CoreResult<()> {
        if state.settings.privacy_no_history_mode {
            state.history.clear();
        }
        let lock = path_lock(&self.state_file_path);
        let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());

        if let Some(parent) = self.state_file_path.parent() {
            fs::create_dir_all(parent).map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
            }
        }
        let seq = SAVE_COUNTER.fetch_add(1, Ordering::Relaxed);
        let tmp_name = format!("nexsend-state.{}.{}.json.tmp", std::process::id(), seq);
        let tmp_path = self.state_file_path.with_file_name(tmp_name);
        let mut bytes = serde_json::to_vec_pretty(&state).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        state.identity_secret_hex.zeroize();

        let write_res: std::io::Result<()> = (|| {
            let mut opts = OpenOptions::new();
            opts.write(true).create_new(true);
            #[cfg(unix)]
            {
                use std::os::unix::fs::OpenOptionsExt;
                opts.mode(0o600);
            }
            let mut file = opts.open(&tmp_path)?;
            file.write_all(&bytes)?;
            file.sync_all()?;
            Ok(())
        })();
        bytes.zeroize();
        if let Err(e) = write_res {
            let _ = fs::remove_file(&tmp_path);
            return Err(CoreError::IoError {
                message: e.to_string(),
            });
        }
        if let Err(e) = fs::rename(&tmp_path, &self.state_file_path) {
            let _ = fs::remove_file(&tmp_path);
            return Err(CoreError::IoError {
                message: e.to_string(),
            });
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&self.state_file_path, fs::Permissions::from_mode(0o600));
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_concurrent_state_persistence_never_corrupts() {
        let dir = std::env::temp_dir().join(format!(
            "nexsend_persist_race_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        let mgr = StatePersistenceManager::new(&dir);
        let identity = LocalDeviceIdentity::generate(
            "Race Test",
            "💻",
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
        );
        let base = PersistedCoreState {
            identity_secret_hex: hex::encode(identity.secret_bytes()),
            settings: AppSettings::default(),
            trust_store: TrustStore::default(),
            history: HistoryStore::default(),
            offline_deliveries: Vec::new(),
        };

        std::thread::scope(|s| {
            for t in 0..8u64 {
                let m = mgr.clone();
                let mut st = base.clone();
                st.settings.device_name = format!("Host-{t}");
                s.spawn(move || {
                    for _ in 0..8 {
                        m.save(st.clone()).expect("concurrent save");
                        let loaded = m
                            .load(DeviceFormFactor::Desktop, DevicePlatform::Windows)
                            .expect("concurrent load");
                        assert!(loaded.is_some());
                    }
                });
            }
        });

        let _ = fs::remove_dir_all(&dir);
    }
}

