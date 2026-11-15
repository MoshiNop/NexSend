//! Browser Sharing state machine: local web portal metadata, QR payload,
//! PIN verification, outgoing shared items registry, and incoming upload approval.

use crate::error::{CoreError, CoreResult};
use crate::transfer::sanitize_relative_path;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::time::{SystemTime, UNIX_EPOCH};

fn wall_clock_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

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

/// Sanitized item metadata exposed to remote browser visitors (never includes host `local_path`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PublicBrowserSharedItem {
    pub item_id: String,
    pub display_name: String,
    pub size_bytes: u64,
    pub mime_type: String,
    pub is_folder: bool,
}

impl From<&BrowserSharedItem> for PublicBrowserSharedItem {
    fn from(item: &BrowserSharedItem) -> Self {
        Self {
            item_id: item.item_id.clone(),
            display_name: item.display_name.clone(),
            size_bytes: item.size_bytes,
            mime_type: item.mime_type.clone(),
            is_folder: item.is_folder,
        }
    }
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

/// Pending or resolved first-time webpage visitor access request.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BrowserVisitorRequest {
    pub request_id: String,
    pub visitor_label: String,
    pub session_id: String,
    pub approved: Option<bool>,
}

fn default_true() -> bool {
    true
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
    #[serde(default = "default_true")]
    pub require_visitor_approval: bool,
    #[serde(default)]
    pub has_approved_visitor: bool,
    #[serde(default)]
    pub expiry_mode: String,
    #[serde(default)]
    pub expires_at_unix_ms: Option<u64>,
    #[serde(default)]
    pub link_expired: bool,
    pub shared_items: Vec<BrowserSharedItem>,
    pub pending_uploads: Vec<BrowserUploadRequest>,
    #[serde(default)]
    pub pending_visitors: Vec<BrowserVisitorRequest>,
}

/// Controller for Browser Sharing owned by `nexsend-core`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct BrowserShareController {
    pub status: BrowserShareStatus,
    pub local_ip: String,
    pub port: u16,
    pub short_access_code: String,
    pub pin_code: Option<String>,
    pub require_upload_approval: bool,
    #[serde(default = "default_true")]
    pub require_visitor_approval: bool,
    pub expiry_mode: String,
    pub created_unix_ms: u64,
    shared_items: Vec<BrowserSharedItem>,
    download_counts: HashMap<String, u32>,
    trusted_sessions: HashMap<String, u64>,
    pending_uploads: HashMap<String, BrowserUploadRequest>,
    #[serde(default)]
    visitor_sessions: HashMap<String, bool>,
    #[serde(default)]
    pending_visitors: HashMap<String, BrowserVisitorRequest>,
}

impl Default for BrowserShareController {
    fn default() -> Self {
        Self::new("127.0.0.1", DEFAULT_BROWSER_SHARE_PORT, false)
    }
}

impl BrowserShareController {
    /// Initializes the Browser Sharing controller.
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
            require_visitor_approval: true,
            expiry_mode: "24h".to_string(),
            created_unix_ms: wall_clock_unix_ms(),
            shared_items: Vec::new(),
            download_counts: HashMap::new(),
            trusted_sessions: HashMap::new(),
            pending_uploads: HashMap::new(),
            visitor_sessions: HashMap::new(),
            pending_visitors: HashMap::new(),
        }
    }

    /// Updates the bound IP address when the active network interface changes.
    pub fn update_network_address(&mut self, new_ip: impl Into<String>, new_port: Option<u16>) {
        self.local_ip = new_ip.into();
        if let Some(p) = new_port {
            self.port = p;
        }
    }

    pub fn set_status(&mut self, status: BrowserShareStatus) {
        let was_stopped = self.status == BrowserShareStatus::Stopped;
        self.status = status;
        if status == BrowserShareStatus::Stopped {
            self.trusted_sessions.clear();
            self.pending_uploads.clear();
            self.visitor_sessions.clear();
            self.pending_visitors.clear();
        } else if status == BrowserShareStatus::Running && (was_stopped || self.created_unix_ms == 0)
        {
            self.created_unix_ms = wall_clock_unix_ms();
        }
    }

    pub fn set_pin_code(&mut self, pin: Option<String>) -> CoreResult<()> {
        if let Some(ref p) = pin {
            let trimmed_len = p.trim().chars().count();
            if !(4..=32).contains(&trimmed_len) {
                return Err(CoreError::InvalidConfiguration {
                    reason: "Browser Share PIN must be 4 to 32 characters.".to_string(),
                });
            }
        }
        self.pin_code = pin.map(|s| s.trim().to_string());
        Ok(())
    }

    /// Verifies a visitor's PIN if PIN protection is enabled (constant-time comparison).
    pub fn verify_pin(&self, candidate: Option<&str>) -> CoreResult<()> {
        match &self.pin_code {
            None => Ok(()),
            Some(expected) => {
                let candidate_bytes = candidate.map(str::trim).unwrap_or("").as_bytes();
                let expected_bytes = expected.as_bytes();
                let max_len = candidate_bytes.len().max(expected_bytes.len());
                let mut diff = (candidate_bytes.len() ^ expected_bytes.len()) as u8;
                for i in 0..max_len {
                    let a = candidate_bytes.get(i).copied().unwrap_or(0);
                    let b = expected_bytes.get(i).copied().unwrap_or(0);
                    diff |= a ^ b;
                }
                if diff == 0 {
                    Ok(())
                } else {
                    Err(CoreError::InvalidPairingCode)
                }
            }
        }
    }

    /// Adds a file or folder to the "Shared Items" tray available for browser download.
    pub fn add_shared_item(&mut self, item: BrowserSharedItem) {
        if self.created_unix_ms == 0 {
            self.created_unix_ms = wall_clock_unix_ms();
        }
        if !self.shared_items.iter().any(|i| i.item_id == item.item_id) {
            self.shared_items.push(item);
        }
    }

    /// Configures link expiration mode (`1h`, `24h`, `7d`, `one-time`, `unlimited`) and resets timers.
    pub fn set_link_expiry(&mut self, mode: impl Into<String>, now_unix_ms: u64) {
        self.expiry_mode = mode.into();
        self.created_unix_ms = now_unix_ms;
        self.download_counts.clear();
    }

    /// Computes when the link expires in Unix milliseconds, if a time-bound policy is active.
    pub fn expires_at_unix_ms(&self) -> Option<u64> {
        if self.created_unix_ms == 0 {
            return None;
        }
        let duration_ms = match crate::settings::normalize_link_expiry_code(&self.expiry_mode) {
            "1h" => Some(3_600_000),
            "24h" => Some(24 * 3_600_000),
            "7d" => Some(7 * 24 * 3_600_000),
            _ => None,
        }?;
        Some(self.created_unix_ms.saturating_add(duration_ms))
    }

    /// Returns `true` if the link has expired by time or one-time download exhaustion.
    pub fn is_expired(&self, item_id: Option<&str>, now_unix_ms: u64) -> bool {
        if let Some(exp) = self.expires_at_unix_ms() {
            if now_unix_ms > exp {
                return true;
            }
        }
        let is_one_time = crate::settings::normalize_link_expiry_code(&self.expiry_mode) == "one-time";
        if is_one_time {
            if let Some(id) = item_id {
                return self.download_counts.get(id).copied().unwrap_or(0) >= 1;
            }
            if !self.shared_items.is_empty()
                && self
                    .shared_items
                    .iter()
                    .all(|i| self.download_counts.get(&i.item_id).copied().unwrap_or(0) >= 1)
            {
                return true;
            }
        }
        false
    }

    /// Records a completed browser download for one-time link tracking.
    pub fn record_item_downloaded(&mut self, item_id: &str) {
        let count = self.download_counts.entry(item_id.to_string()).or_insert(0);
        *count = count.saturating_add(1);
    }

    /// Atomically verifies non-expiry and reserves download slots before streaming bytes
    /// so concurrent requests cannot race past `"one-time"` download enforcement.
    /// Returns the list of reserved `item_id`s (to roll back via `release_download_reservation` if I/O fails pre-send).
    pub fn try_reserve_download(
        &mut self,
        item_id: Option<&str>,
        now_unix_ms: u64,
    ) -> Result<Vec<String>, &'static str> {
        if self.is_expired(item_id, now_unix_ms) {
            return Err("expired");
        }
        let norm = self.expiry_mode.trim().to_ascii_lowercase();
        let is_one_time = norm == "one-time"
            || norm == "one_time"
            || norm == "onetime"
            || norm == "1-time"
            || norm == "1 download";
        if !is_one_time {
            return Ok(Vec::new());
        }

        match item_id {
            Some(id) => {
                if !self.shared_items.iter().any(|i| i.item_id == id) {
                    return Err("not_found");
                }
                let count = self.download_counts.entry(id.to_string()).or_insert(0);
                if *count >= 1 {
                    return Err("expired");
                }
                *count = count.saturating_add(1);
                Ok(vec![id.to_string()])
            }
            None => {
                if self.shared_items.is_empty() {
                    return Err("not_found");
                }
                let mut reserved = Vec::new();
                for item in &self.shared_items {
                    let count = self.download_counts.entry(item.item_id.clone()).or_insert(0);
                    if *count == 0 {
                        *count = 1;
                        reserved.push(item.item_id.clone());
                    }
                }
                if reserved.is_empty() {
                    return Err("expired");
                }
                Ok(reserved)
            }
        }
    }

    /// Releases previously reserved one-time download slots if streaming fails before transfer begins.
    pub fn release_download_reservation(&mut self, item_ids: &[String]) {
        for id in item_ids {
            if let Some(count) = self.download_counts.get_mut(id) {
                *count = count.saturating_sub(1);
            }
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
            return Err(CoreError::ActionUnavailable {
                message: "Browser sharing is currently paused or stopped.".to_string(),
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
            .is_some_and(|&expiry| now_unix_ms < expiry);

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

    /// Returns whether `session_id` has been approved (`Some(true)`), declined (`Some(false)`), or awaits host consent (`None`).
    pub fn visitor_access_decision(&self, session_id: &str) -> Option<bool> {
        if !self.require_visitor_approval {
            return Some(true);
        }
        self.visitor_sessions.get(session_id).copied()
    }

    /// Registers or fetches the first-time webpage visitor access request for `(session_id, visitor_label)`.
    /// Returns `(request, should_emit_prompt_event)`.
    pub fn check_or_request_visitor_access(
        &mut self,
        request_id: impl Into<String>,
        visitor_label: impl Into<String>,
        session_id: impl Into<String>,
    ) -> CoreResult<(BrowserVisitorRequest, bool)> {
        if self.status != BrowserShareStatus::Running {
            return Err(CoreError::ActionUnavailable {
                message: "Browser sharing is currently paused or stopped.".to_string(),
            });
        }
        let session_str = session_id.into();
        let label_str = visitor_label.into();
        if !self.require_visitor_approval {
            self.visitor_sessions.insert(session_str.clone(), true);
            return Ok((
                BrowserVisitorRequest {
                    request_id: request_id.into(),
                    visitor_label: label_str,
                    session_id: session_str,
                    approved: Some(true),
                },
                false,
            ));
        }
        if let Some(&decision) = self.visitor_sessions.get(&session_str) {
            return Ok((
                BrowserVisitorRequest {
                    request_id: format!("vis-session-{session_str}"),
                    visitor_label: label_str,
                    session_id: session_str,
                    approved: Some(decision),
                },
                false,
            ));
        }
        if let Some(existing) = self
            .pending_visitors
            .values()
            .find(|r| r.session_id == session_str || (r.visitor_label == label_str && r.approved.is_none()))
            .cloned()
        {
            return Ok((existing, false));
        }

        let req = BrowserVisitorRequest {
            request_id: request_id.into(),
            visitor_label: label_str,
            session_id: session_str,
            approved: None,
        };
        self.pending_visitors
            .insert(req.request_id.clone(), req.clone());
        Ok((req, true))
    }

    /// Approves or declines a first-time browser visitor opening the Web Share webpage.
    pub fn respond_to_visitor_access(
        &mut self,
        request_id: &str,
        approve: bool,
        trust_session: bool,
        now_unix_ms: u64,
    ) -> CoreResult<BrowserVisitorRequest> {
        let req = self
            .pending_visitors
            .get_mut(request_id)
            .ok_or_else(|| CoreError::TransferNotFound {
                transfer_id: request_id.to_string(),
            })?;
        req.approved = Some(approve);
        self.visitor_sessions
            .insert(req.session_id.clone(), approve);
        // Also approve any pending requests from the same visitor IP/label so parallel tabs unlock together.
        let target_label = req.visitor_label.clone();
        let mut synced_sessions = vec![req.session_id.clone()];
        let cloned = req.clone();
        for other in self.pending_visitors.values_mut() {
            if other.visitor_label == target_label && other.approved.is_none() {
                other.approved = Some(approve);
                self.visitor_sessions
                    .insert(other.session_id.clone(), approve);
                synced_sessions.push(other.session_id.clone());
            }
        }
        if approve && trust_session {
            for sid in synced_sessions {
                self.trusted_sessions
                    .insert(sid, now_unix_ms + 30 * 60 * 1_000);
            }
        }
        Ok(cloned)
    }

    /// Builds the current `BrowserShareSnapshot` evaluated against the system clock.
    pub fn snapshot(&self) -> BrowserShareSnapshot {
        self.snapshot_at(wall_clock_unix_ms())
    }

    /// Builds the `BrowserShareSnapshot` evaluated at `now_unix_ms`.
    pub fn snapshot_at(&self, now_unix_ms: u64) -> BrowserShareSnapshot {
        let host = if self.local_ip.contains(':') && !self.local_ip.starts_with('[') {
            format!("[{}]", self.local_ip)
        } else {
            self.local_ip.clone()
        };
        let url = format!("http://{}:{}", host, self.port);
        // Web Link QR directly encodes the server URL so any camera opens the webpage in one scan.
        let qr_payload = url.clone();
        let expired = if now_unix_ms > 0 {
            self.is_expired(None, now_unix_ms)
        } else {
            false
        };
        let has_approved_visitor = self.status == BrowserShareStatus::Running
            && self.visitor_sessions.values().any(|&approved| approved);
        BrowserShareSnapshot {
            status: self.status,
            local_ip: self.local_ip.clone(),
            port: self.port,
            url,
            qr_payload,
            short_access_code: self.short_access_code.clone(),
            pin_code: self.pin_code.clone(),
            require_upload_approval: self.require_upload_approval,
            require_visitor_approval: self.require_visitor_approval,
            has_approved_visitor,
            expiry_mode: self.expiry_mode.clone(),
            expires_at_unix_ms: self.expires_at_unix_ms(),
            link_expired: expired,
            shared_items: self.shared_items.clone(),
            pending_uploads: self.pending_uploads.values().cloned().collect(),
            pending_visitors: self.pending_visitors.values().cloned().collect(),
        }
    }
}

