//! Atomic on-disk state persistence for `AppSettings`, `TrustStore`, `HistoryStore`,
//! and the local Ed25519 device identity seed.

use crate::crypto::TrustStore;
use crate::error::{CoreError, CoreResult};
use crate::history::HistoryStore;
use crate::identity::{DeviceFormFactor, DevicePlatform, LocalDeviceIdentity};
use crate::settings::AppSettings;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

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

    /// Atomically writes `PersistedCoreState` via a temporary file rename.
    pub fn save(&self, mut state: PersistedCoreState) -> CoreResult<()> {
        if state.settings.privacy_no_history_mode {
            state.history.clear();
        }
        if let Some(parent) = self.state_file_path.parent() {
            fs::create_dir_all(parent).map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        }
        let tmp_path = self.state_file_path.with_extension("json.tmp");
        let bytes = serde_json::to_vec_pretty(&state).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        fs::write(&tmp_path, &bytes).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        fs::rename(&tmp_path, &self.state_file_path).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        Ok(())
    }
}

