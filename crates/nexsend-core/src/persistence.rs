//! Atomic on-disk state persistence for `AppSettings`, `TrustStore`, `HistoryStore`,
//! and the local Ed25519 device identity seed.

use crate::crypto::TrustStore;
use crate::error::{CoreError, CoreResult};
use crate::history::HistoryStore;
use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
use crate::settings::AppSettings;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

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
        let raw = fs::read(&self.state_file_path).map_err(|e| CoreError::IoError {
            message: format!("Failed to read {}: {e}", self.state_file_path.display()),
        })?;
        let mut persisted: PersistedCoreState =
            serde_json::from_slice(&raw).map_err(|e| CoreError::IoError {
                message: format!("Corrupted state file: {e}"),
            })?;

        if persisted.settings.privacy_no_history_mode {
            persisted.history.clear();
        }

        let secret_vec =
            hex::decode(&persisted.identity_secret_hex).map_err(|_| CoreError::IoError {
                message: "Invalid hex in persisted identity seed".to_string(),
            })?;
        let secret_arr: [u8; 32] = secret_vec.try_into().map_err(|_| CoreError::IoError {
            message: "Invalid length for persisted identity seed".to_string(),
        })?;

        let identity = LocalDeviceIdentity::from_secret_bytes(
            &secret_arr,
            &persisted.settings.device_name,
            &persisted.settings.avatar_icon,
            form_factor,
            platform,
        );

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
        }
        let seq = SAVE_COUNTER.fetch_add(1, Ordering::Relaxed);
        let tmp_name = format!("nexsend-state.{}.{}.json.tmp", std::process::id(), seq);
        let tmp_path = self.state_file_path.with_file_name(tmp_name);
        let bytes = serde_json::to_vec_pretty(&state).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

        let write_res: std::io::Result<()> = (|| {
            let mut file = OpenOptions::new()
                .write(true)
                .create_new(true)
                .open(&tmp_path)?;
            file.write_all(&bytes)?;
            file.sync_all()?;
            Ok(())
        })();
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

