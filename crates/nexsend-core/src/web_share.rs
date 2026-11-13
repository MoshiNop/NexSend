//! Browser Sharing engine (Section 6): automatic local web portal, QR payload,
//! PIN protection, outgoing "Shared Items" registry, and incoming upload approval.

use crate::error::{CoreError, CoreResult};
use crate::transfer::sanitize_relative_path;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

/// Default port for the Browser Sharing server.
pub const DEFAULT_BROWSER_SHARE_PORT: u16 = 53320;

/// State of the embedded Browser Sharing server.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum BrowserShareStatus {
    Running,
    Paused,
    Stopped,
}

/// An item shared out by the NexSend user for browser visitors to download.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserSharedItem {
    pub item_id: String,
    pub display_name: String,
    pub local_path: String,
    pub size_bytes: u64,
    pub mime_type: String,
    pub is_folder: bool,
}

/// Incoming upload request initiated from a web browser.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserUploadRequest {
    pub request_id: String,
    pub visitor_label: String,
    pub session_id: String,
    pub file_names: Vec<String>,
    pub total_bytes: u64,
    pub approved: Option<bool>,
}

/// Snapshot of the Browser Sharing portal rendered in the UI (QR card, URL, PIN, shared files).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserShareSnapshot {
    pub status: BrowserShareStatus,
    pub local_ip: String,
    pub port: u16,
    pub url: String,
    pub qr_payload: String,
    pub short_access_code: String,
    pub pin_code: Option<String>,
    pub require_upload_approval: bool,
    pub shared_items: Vec<BrowserSharedItem>,
    pub pending_uploads: Vec<BrowserUploadRequest>,
}

/// Controller for Browser Sharing owned by `nexsend-core`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserShareController {
    pub status: BrowserShareStatus,
    pub local_ip: String,
    pub port: u16,
    pub short_access_code: String,
    pub pin_code: Option<String>,
    pub require_upload_approval: bool,
    shared_items: Vec<BrowserSharedItem>,
    trusted_sessions: HashMap<String, u64>,
    pending_uploads: HashMap<String, BrowserUploadRequest>,
}

impl BrowserShareController {
    /// Creates and automatically starts the Browser Sharing controller on launch (Section 6).
    pub fn new(initial_ip: impl Into<String>, port: u16, auto_start: bool) -> Self {
        let code_num = rand::random::<u32>() % 900_000 + 100_000;
        Self {
            status: if auto_start {
                BrowserShareStatus::Running
            } else {
                BrowserShareStatus::Stopped
            },
            local_ip: initial_ip.into(),
            port,
            short_access_code: format!("{:03}-{:03}", code_num / 1_000, code_num % 1_000),
            pin_code: None,
            require_upload_approval: true,
            shared_items: Vec::new(),
            trusted_sessions: HashMap::new(),
            pending_uploads: HashMap::new(),
        }
    }

    /// Updates the local IP address when the device changes Wi-Fi or starts a Hotspot,
    /// automatically refreshing the URL and QR code (Section 6).
    pub fn update_network_address(&mut self, new_ip: impl Into<String>, new_port: Option<u16>) {
        self.local_ip = new_ip.into();
        if let Some(p) = new_port {
            self.port = p;
        }
    }

    pub fn set_status(&mut self, status: BrowserShareStatus) {
        self.status = status;
        if status == BrowserShareStatus::Stopped {
            self.trusted_sessions.clear();
            self.pending_uploads.clear();
        }
    }

    pub fn set_pin_code(&mut self, pin: Option<String>) -> CoreResult<()> {
        if let Some(ref p) = pin {
            if p.trim().len() < 4 {
                return Err(CoreError::InvalidConfiguration {
                    reason: "Browser Share PIN must be at least 4 characters.".to_string(),
                });
            }
        }
        self.pin_code = pin.map(|s| s.trim().to_string());
        Ok(())
    }

    /// Verifies a visitor's PIN if PIN protection is enabled.
    pub fn verify_pin(&self, candidate: Option<&str>) -> CoreResult<()> {
        match &self.pin_code {
            None => Ok(()),
            Some(expected) => {
                if candidate.map(str::trim) == Some(expected.as_str()) {
                    Ok(())
                } else {
                    Err(CoreError::InvalidPairingCode)
                }
            }
        }
    }

    /// Adds a file or folder to the "Shared Items" tray available for browser download.
    pub fn add_shared_item(&mut self, item: BrowserSharedItem) {
        if !self.shared_items.iter().any(|i| i.item_id == item.item_id) {
            self.shared_items.push(item);
        }
    }

    /// Removes a file or folder from the "Shared Items" tray.
    pub fn remove_shared_item(&mut self, item_id: &str) {
        self.shared_items.retain(|i| i.item_id != item_id);
    }

    pub fn clear_shared_items(&mut self) {
        self.shared_items.clear();
    }

    /// Registers an incoming upload from a browser visitor, sanitizing every file name.
    pub fn submit_upload_request(
        &mut self,
        request_id: impl Into<String>,
        visitor_label: impl Into<String>,
        session_id: impl Into<String>,
        raw_file_names: Vec<String>,
        total_bytes: u64,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserUploadRequest> {
        if self.status != BrowserShareStatus::Running {
            return Err(CoreError::InvalidConfiguration {
                reason: "Browser sharing is currently paused or stopped.".to_string(),
            });
        }

        let mut clean_names = Vec::with_capacity(raw_file_names.len());
        for raw in &raw_file_names {
            clean_names.push(sanitize_relative_path(raw)?);
        }

        let session_str = session_id.into();
        let is_session_trusted = self
            .trusted_sessions
            .get(&session_str)
            .map_or(false, |&expiry| now_unix_ms < expiry);

        let auto_approved = !self.require_upload_approval || is_session_trusted;
        let req = BrowserUploadRequest {
            request_id: request_id.into(),
            visitor_label: visitor_label.into(),
            session_id: session_str,
            file_names: clean_names,
            total_bytes,
            approved: if auto_approved { Some(true) } else { None },
        };

        self.pending_uploads
            .insert(req.request_id.clone(), req.clone());
        Ok(req)
    }

    /// Approves or declines a pending browser upload, optionally trusting the browser session for 30 minutes.
    pub fn respond_to_upload(
        &mut self,
        request_id: &str,
        approve: bool,
        trust_session: bool,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserUploadRequest> {
        let req = self
            .pending_uploads
            .get_mut(request_id)
            .ok_or_else(|| CoreError::TransferNotFound {
                transfer_id: request_id.to_string(),
            })?;
        req.approved = Some(approve);

        if approve && trust_session {
            self.trusted_sessions
                .insert(req.session_id.clone(), now_unix_ms + 30 * 60 * 1_000);
        }
        Ok(req.clone())
    }

    /// Builds the current `BrowserShareSnapshot` for UI rendering.
    pub fn snapshot(&self) -> BrowserShareSnapshot {
        let url = format!("https://{}:{}", self.local_ip, self.port);
        let qr_payload = format!("{url}/?code={}", self.short_access_code);
        BrowserShareSnapshot {
            status: self.status,
            local_ip: self.local_ip.clone(),
            port: self.port,
            url,
            qr_payload,
            short_access_code: self.short_access_code.clone(),
            pin_code: self.pin_code.clone(),
            require_upload_approval: self.require_upload_approval,
            shared_items: self.shared_items.clone(),
            pending_uploads: self.pending_uploads.values().cloned().collect(),
        }
    }
}

