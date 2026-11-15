//! Live Embedded Browser Sharing HTTP Server (`net_web_share`).
//!
//! Serves the zero-install Material 3 Browser Sharing web client (`/`), shared items info (`/api/v1/info`),
//! ISO 18004 SVG QR code (`/api/v1/qr.svg`), streaming file downloads (`/api/v1/download/<id>`),
//! streaming browser uploads (`/api/v1/upload`), and instant text sharing (`/api/v1/text`).

use crate::boundary::CoreEvent;
use crate::crypto::compute_blake3_hex;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::guess_mime_type;
use crate::net_transport::ensure_no_symlink_within_root;
use crate::qr::QrMatrix;
use crate::transfer::{resolve_name_conflict, sanitize_relative_path, TransferContentKind};
use crate::web_share::{BrowserShareStatus, PublicBrowserSharedItem};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeSet, HashMap};
use std::net::{IpAddr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use tokio::fs;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

/// Compile-time embedded Material 3 Browser Sharing Web Client HTML.
pub const EMBEDDED_WEB_SHARE_HTML: &str =
    include_str!("../../../apps/web-share/index.html");

const HTTP_STREAM_CHUNK_SIZE: usize = 64 * 1024;
const MAX_TEXT_SNIPPET_BYTES: usize = 1024 * 1024;
const MAX_UPLOAD_BYTES: u64 = 8 * 1024 * 1024 * 1024;
const HTTP_HEADER_TIMEOUT: Duration = Duration::from_secs(30);
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(120);
const SESSION_COOKIE_TTL_MS: u64 = 2 * 3_600 * 1_000;
const PIN_RATE_WINDOW_MS: u64 = 60_000;
const PIN_MAX_FAILURES: u32 = 5;

/// Public JSON payload returned by `GET /api/v1/info` (never leaks host `local_path`).
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserPortalInfoResponse {
    pub device_name: String,
    pub status: BrowserShareStatus,
    pub url: String,
    pub short_access_code: String,
    pub pin_required: bool,
    #[serde(default)]
    pub authenticated: bool,
    #[serde(default)]
    pub visitor_approved: bool,
    #[serde(default)]
    pub visitor_approval_pending: bool,
    #[serde(default)]
    pub visitor_declined: bool,
    pub expiry_mode: String,
    pub link_expired: bool,
    #[serde(default)]
    pub locale_code: String,
    #[serde(default)]
    pub max_upload_bytes: u64,
    pub shared_items: Vec<PublicBrowserSharedItem>,
}

/// JSON response returned by `POST /api/v1/upload` or `POST /api/v1/text`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserUploadResponse {
    pub status: String,
    pub saved_name: String,
    pub size_bytes: u64,
    pub blake3_hex: String,
}

/// Generates a real ISO/IEC 18004 scannable SVG QR code with caption for `url`.
pub fn generate_qr_svg(url: &str, short_code: &str) -> String {
    match QrMatrix::encode_text(url) {
        Ok(matrix) => matrix.to_svg(Some(short_code)),
        Err(_) => format!(
            r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 220 80"><rect width="220" height="80" rx="12" fill="#FFFFFF"/><text x="110" y="45" text-anchor="middle" font-family="monospace" font-size="14" fill="#486D9A">CODE: {short_code}</text></svg>"##
        ),
    }
}

/// Embedded Browser Sharing HTTP server instance.
pub struct BrowserShareHttpServer {
    listener: TcpListener,
    save_dir: PathBuf,
}

impl BrowserShareHttpServer {
    /// Binds the Browser Sharing server on `bind_addr` (`0.0.0.0:53320` or `127.0.0.1:0` in tests).
    pub async fn bind(bind_addr: SocketAddr, save_dir: PathBuf) -> CoreResult<Self> {
        let listener = TcpListener::bind(bind_addr).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to bind Browser Share server on {bind_addr}: {e}"),
                }
            }
        })?;
        Ok(Self { listener, save_dir })
    }

    pub fn local_addr(&self) -> CoreResult<SocketAddr> {
        self.listener.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
    }

    /// Accepts a single incoming TCP stream and peer address for concurrent serving.
    pub async fn accept_connection(&self) -> CoreResult<(TcpStream, SocketAddr, PathBuf)> {
        let (stream, peer_addr) = self.listener.accept().await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        Ok((stream, peer_addr, self.save_dir.clone()))
    }

    /// Accepts and handles a single HTTP request against `core`.
    pub async fn accept_and_serve_once(&self, core: &NexSendCore) -> CoreResult<()> {
        let (mut stream, peer_addr, save_dir) = self.accept_connection().await?;
        handle_http_connection(&mut stream, peer_addr, core, &save_dir).await
    }
}

/// Serves an accepted TCP stream cleanly (intended for spawned background tasks).
pub async fn serve_http_stream(
    mut stream: TcpStream,
    peer_addr: SocketAddr,
    core: NexSendCore,
    save_dir: PathBuf,
) -> CoreResult<()> {
    handle_http_connection(&mut stream, peer_addr, &core, &save_dir).await
}

struct ParsedHttpHeaders {
    method: String,
    path: String,
    headers: HashMap<String, String>,
    content_length: u64,
    has_content_length: bool,
    is_chunked: bool,
    initial_body: Vec<u8>,
}

struct AuthDecision {
    authenticated: bool,
    session_id: String,
    set_cookie: Option<String>,
}

enum AuthReject {
    RateLimited,
    Unauthorized,
}

struct TempFileGuard(Option<PathBuf>);

impl TempFileGuard {
    fn new(path: PathBuf) -> Self {
        Self(Some(path))
    }

    fn path(&self) -> Option<&PathBuf> {
        self.0.as_ref()
    }

    fn take(&mut self) -> Option<PathBuf> {
        self.0.take()
    }
}

impl Drop for TempFileGuard {
    fn drop(&mut self) {
        if let Some(path) = self.0.take() {
            let _ = std::fs::remove_file(path);
        }
    }
}

#[allow(clippy::too_many_arguments)]
async fn await_visitor_approval(
    core: &NexSendCore,
    stream: &mut TcpStream,
    peer_addr: SocketAddr,
    auth: &AuthDecision,
    require_upload_approval: bool,
    label_name: &str,
    content_length: u64,
    now: u64,
) -> CoreResult<bool> {
    if !require_upload_approval {
        return Ok(true);
    }
    let visitor_label = format!("Browser ({})", peer_addr.ip());
    let req_id = format!("web-req-{now}-{}", rand::random::<u16>());
    let approval = core.check_or_request_browser_upload(
        &req_id,
        &visitor_label,
        &auth.session_id,
        label_name,
        content_length,
        now,
    )?;
    if approval.approved.is_none() && !core.wait_for_browser_upload_decision(&req_id).await {
        write_http_response(
            stream,
            403,
            "Forbidden",
            "application/json",
            br#"{"error":"Upload declined by host."}"#,
            None,
        )
        .await?;
        return Ok(false);
    }
    Ok(true)
}

async fn ensure_visitor_approved(
    core: &NexSendCore,
    stream: &mut TcpStream,
    peer_addr: SocketAddr,
    auth: &AuthDecision,
    now: u64,
    set_cookie_hdr: Option<&str>,
) -> CoreResult<bool> {
    match core.browser_visitor_access_decision(&auth.session_id) {
        Some(true) => Ok(true),
        Some(false) => {
            write_http_response_with_cookie(
                stream,
                403,
                "Forbidden",
                "application/json",
                br#"{"error":"Web Share access was declined by the host device."}"#,
                None,
                set_cookie_hdr,
            )
            .await?;
            Ok(false)
        }
        None => {
            let visitor_label = format!("Browser ({})", peer_addr.ip());
            let req_id = format!("vis-req-{now}-{}", rand::random::<u16>());
            let req = core.check_or_request_browser_visitor_access(
                &req_id,
                &visitor_label,
                &auth.session_id,
                now,
            )?;
            if req.approved == Some(true) {
                return Ok(true);
            }
            let body = if req.approved == Some(false) {
                br#"{"error":"Web Share access was declined by the host device."}"#.as_slice()
            } else {
                br#"{"error":"Waiting for host approval on the NexSend device."}"#.as_slice()
            };
            write_http_response_with_cookie(
                stream,
                403,
                "Forbidden",
                "application/json",
                body,
                None,
                set_cookie_hdr,
            )
            .await?;
            Ok(false)
        }
    }
}

async fn handle_http_connection(
    stream: &mut TcpStream,
    peer_addr: SocketAddr,
    core: &NexSendCore,
    save_dir: &Path,
) -> CoreResult<()> {
    let req = match read_http_headers(stream).await {
        Ok(r) => r,
        Err(CoreError::InvalidConfiguration { reason }) => {
            let body = serde_json::json!({ "error": reason }).to_string();
            let _ = write_http_response(
                stream,
                400,
                "Bad Request",
                "application/json",
                body.as_bytes(),
                None,
            )
            .await;
            return Ok(());
        }
        Err(e) => return Err(e),
    };
    let now = now_unix_ms();
    let snap = core.state_snapshot(now);

    if req.is_chunked {
        return write_http_response(
            stream,
            501,
            "Not Implemented",
            "application/json",
            br#"{"error":"Chunked transfer encoding is not supported."}"#,
            None,
        )
        .await;
    }

    if snap.browser_share.status != BrowserShareStatus::Running {
        match (req.method.as_str(), req.path.as_str()) {
            ("GET", "/") | ("GET", "/index.html") => {
                return write_http_response(
                    stream,
                    200,
                    "OK",
                    "text/html; charset=utf-8",
                    EMBEDDED_WEB_SHARE_HTML.as_bytes(),
                    None,
                )
                .await;
            }
            ("GET", "/api/v1/info") => {
                let expired = core.is_browser_share_expired(None, now);
                let info = BrowserPortalInfoResponse {
                    device_name: snap.local_profile.display_name,
                    status: snap.browser_share.status,
                    url: String::new(),
                    short_access_code: String::new(),
                    pin_required: snap.browser_share.pin_code.is_some(),
                    authenticated: false,
                    visitor_approved: false,
                    visitor_approval_pending: false,
                    visitor_declined: false,
                    expiry_mode: snap.browser_share.expiry_mode,
                    link_expired: expired,
                    locale_code: snap.settings.locale_code,
                    max_upload_bytes: MAX_UPLOAD_BYTES,
                    shared_items: Vec::new(),
                };
                let json = serde_json::to_vec(&info).unwrap_or_default();
                return write_http_response(
                    stream,
                    200,
                    "OK",
                    "application/json",
                    &json,
                    None,
                )
                .await;
            }
            _ => {
                return write_http_response(
                    stream,
                    503,
                    "Service Unavailable",
                    "application/json",
                    br#"{"error":"Browser sharing is currently paused by the host."}"#,
                    None,
                )
                .await;
            }
        }
    }

    let auth = match authorize_visitor(
        core,
        &req,
        peer_addr.ip(),
        snap.browser_share.pin_code.as_deref(),
        now,
    ) {
        Ok(decision) => decision,
        Err(AuthReject::RateLimited) => {
            return write_http_response(
                stream,
                429,
                "Too Many Requests",
                "application/json",
                br#"{"error":"Too many invalid PIN attempts. Please wait a minute."}"#,
                None,
            )
            .await;
        }
        Err(AuthReject::Unauthorized) => {
            return write_http_response(
                stream,
                401,
                "Unauthorized",
                "application/json",
                br#"{"error":"Invalid or missing PIN code"}"#,
                None,
            )
            .await;
        }
    };
    let set_cookie_hdr = auth.set_cookie.as_deref();

    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/") | ("GET", "/index.html") => {
            if auth.authenticated && snap.browser_share.status == BrowserShareStatus::Running {
                let visitor_label = format!("Browser ({})", peer_addr.ip());
                let req_id = format!("vis-req-{now}-{}", rand::random::<u16>());
                let _ = core.check_or_request_browser_visitor_access(
                    &req_id,
                    &visitor_label,
                    &auth.session_id,
                    now,
                );
            }
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "text/html; charset=utf-8",
                EMBEDDED_WEB_SHARE_HTML.as_bytes(),
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("GET", "/api/v1/info") => {
            let expired = core.is_browser_share_expired(None, now);
            let (visitor_approved, visitor_approval_pending, visitor_declined) =
                if auth.authenticated && snap.browser_share.status == BrowserShareStatus::Running {
                    let visitor_label = format!("Browser ({})", peer_addr.ip());
                    let req_id = format!("vis-req-{now}-{}", rand::random::<u16>());
                    match core.check_or_request_browser_visitor_access(
                        &req_id,
                        &visitor_label,
                        &auth.session_id,
                        now,
                    ) {
                        Ok(req) => (
                            req.approved == Some(true),
                            req.approved.is_none(),
                            req.approved == Some(false),
                        ),
                        Err(_) => (false, false, false),
                    }
                } else {
                    (false, false, false)
                };
            let show_sensitive = !expired && auth.authenticated && visitor_approved;
            let info = BrowserPortalInfoResponse {
                device_name: snap.local_profile.display_name,
                status: snap.browser_share.status,
                url: if show_sensitive {
                    snap.browser_share.url
                } else {
                    String::new()
                },
                short_access_code: if show_sensitive {
                    snap.browser_share.short_access_code
                } else {
                    String::new()
                },
                pin_required: snap.browser_share.pin_code.is_some(),
                authenticated: auth.authenticated,
                visitor_approved,
                visitor_approval_pending,
                visitor_declined,
                expiry_mode: snap.browser_share.expiry_mode,
                link_expired: expired,
                locale_code: snap.settings.locale_code,
                max_upload_bytes: MAX_UPLOAD_BYTES,
                shared_items: if show_sensitive {
                    snap.browser_share
                        .shared_items
                        .iter()
                        .map(PublicBrowserSharedItem::from)
                        .collect()
                } else {
                    Vec::new()
                },
            };
            let json = serde_json::to_vec(&info).unwrap_or_default();
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "application/json",
                &json,
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("GET", "/api/v1/events") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            serve_sse_events(stream, core, set_cookie_hdr).await
        }

        ("GET", "/api/v1/qr.svg") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            let svg = generate_qr_svg(
                &snap.browser_share.qr_payload,
                &snap.browser_share.short_access_code,
            );
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "image/svg+xml",
                svg.as_bytes(),
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("GET", "/api/v1/download-check-all") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            if snap.browser_share.shared_items.is_empty() {
                return write_http_response(
                    stream,
                    404,
                    "Not Found",
                    "application/json",
                    br#"{"error":"No shared items available for download."}"#,
                    None,
                )
                .await;
            }
            if core.is_browser_share_expired(None, now) {
                return write_http_response(
                    stream,
                    410,
                    "Gone",
                    "application/json",
                    br#"{"error":"This share portal link has expired or reached its one-time download limit."}"#,
                    None,
                )
                .await;
            }
            let mut sources = Vec::new();
            for item in &snap.browser_share.shared_items {
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
            }
            let estimated_bytes = estimate_zip_bytes(&sources).await;
            if core
                .verify_sufficient_storage(&std::env::temp_dir(), estimated_bytes)
                .is_err()
            {
                return write_http_response(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"error":"Insufficient disk space to build ZIP archive"}"#,
                    None,
                )
                .await;
            }
            let json = serde_json::json!({
                "ok": true,
                "is_zip": true,
                "estimated_bytes": estimated_bytes,
            })
            .to_string();
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "application/json",
                json.as_bytes(),
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("GET", p) if p.starts_with("/api/v1/download-check/") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            let item_id = percent_decode(&p["/api/v1/download-check/".len()..]);
            let Some(item) = snap
                .browser_share
                .shared_items
                .iter()
                .find(|i| i.item_id == item_id)
            else {
                return write_http_response(
                    stream,
                    404,
                    "Not Found",
                    "application/json",
                    br#"{"error":"Shared item not found"}"#,
                    None,
                )
                .await;
            };
            if core.is_browser_share_expired(Some(&item_id), now) {
                return write_http_response(
                    stream,
                    410,
                    "Gone",
                    "application/json",
                    br#"{"error":"This share link has expired or reached its one-time download limit."}"#,
                    None,
                )
                .await;
            }
            let is_zip = item.is_folder || Path::new(&item.local_path).is_dir();
            if is_zip {
                let mut sources = Vec::new();
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
                let estimated_bytes = estimate_zip_bytes(&sources).await;
                if core
                    .verify_sufficient_storage(&std::env::temp_dir(), estimated_bytes)
                    .is_err()
                {
                    return write_http_response(
                        stream,
                        507,
                        "Insufficient Storage",
                        "application/json",
                        br#"{"error":"Insufficient disk space to build ZIP archive"}"#,
                        None,
                    )
                    .await;
                }
            } else if !Path::new(&item.local_path).exists() {
                return write_http_response(
                    stream,
                    404,
                    "Not Found",
                    "application/json",
                    br#"{"error":"Shared file is no longer available on the host device."}"#,
                    None,
                )
                .await;
            }
            let json = serde_json::json!({
                "ok": true,
                "is_zip": is_zip,
                "estimated_bytes": item.size_bytes,
            })
            .to_string();
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "application/json",
                json.as_bytes(),
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("GET", p) if p.starts_with("/api/v1/download/") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            let item_id = percent_decode(&p["/api/v1/download/".len()..]);
            let Some(item) = snap
                .browser_share
                .shared_items
                .iter()
                .find(|i| i.item_id == item_id)
            else {
                return write_http_response(
                    stream,
                    404,
                    "Not Found",
                    "application/json",
                    br#"{"error":"Shared item not found"}"#,
                    None,
                )
                .await;
            };

            let reserved_ids = match core.try_reserve_browser_download(Some(&item_id), now) {
                Ok(ids) => ids,
                Err("not_found") => {
                    return write_http_response(
                        stream,
                        404,
                        "Not Found",
                        "application/json",
                        br#"{"error":"Shared item not found"}"#,
                        None,
                    )
                    .await;
                }
                Err(_) => {
                    return write_http_response(
                        stream,
                        410,
                        "Gone",
                        "application/json",
                        br#"{"error":"This share link has expired or reached its one-time download limit."}"#,
                        None,
                    )
                    .await;
                }
            };
            let is_one_time = !reserved_ids.is_empty();

            if item.is_folder || Path::new(&item.local_path).is_dir() {
                let mut sources = Vec::new();
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
                let estimated_bytes = estimate_zip_bytes(&sources).await;
                if core
                    .verify_sufficient_storage(&std::env::temp_dir(), estimated_bytes)
                    .is_err()
                {
                    core.release_browser_download_reservation(&reserved_ids);
                    return write_http_response(
                        stream,
                        507,
                        "Insufficient Storage",
                        "application/json",
                        br#"{"error":"Insufficient disk space to build ZIP archive"}"#,
                        None,
                    )
                    .await;
                }
                let zip_guard = match build_store_zip_temp_file(&sources).await {
                    Ok((path, _)) => TempFileGuard::new(path),
                    Err(e) => {
                        core.release_browser_download_reservation(&reserved_ids);
                        let body = serde_json::json!({ "error": e.user_message() }).to_string();
                        return write_http_response(
                            stream,
                            500,
                            "Internal Server Error",
                            "application/json",
                            body.as_bytes(),
                            None,
                        )
                        .await;
                    }
                };
                let safe_zip_name = sanitize_content_disposition_filename(&format!(
                    "{}.zip",
                    item.display_name
                ));
                let disposition = format!("attachment; filename=\"{safe_zip_name}\"");
                let zip_path = zip_guard.path().unwrap().clone();
                let range_hdr = req.headers.get("range").map(String::as_str);
                let res = stream_disk_file_range_response(
                    stream,
                    range_hdr,
                    &zip_path,
                    "application/zip",
                    &disposition,
                    set_cookie_hdr,
                )
                .await;
                drop(zip_guard);
                if let Err(e) = res {
                    core.release_browser_download_reservation(&reserved_ids);
                    return Err(e);
                }
                if is_one_time {
                    core.notify_browser_share_updated(now_unix_ms());
                } else {
                    core.record_browser_item_downloaded(&item_id);
                }
                return Ok(());
            }

            let safe_disp_name = sanitize_content_disposition_filename(&item.display_name);
            let disposition = format!("attachment; filename=\"{safe_disp_name}\"");
            let range_hdr = req.headers.get("range").map(String::as_str);
            if let Err(e) = stream_disk_file_range_response(
                stream,
                range_hdr,
                Path::new(&item.local_path),
                &item.mime_type,
                &disposition,
                set_cookie_hdr,
            )
            .await
            {
                core.release_browser_download_reservation(&reserved_ids);
                return Err(e);
            }
            if is_one_time {
                core.notify_browser_share_updated(now_unix_ms());
            } else {
                core.record_browser_item_downloaded(&item_id);
            }
            Ok(())
        }

        ("GET", "/api/v1/download-all.zip") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            let reserved_ids = match core.try_reserve_browser_download(None, now) {
                Ok(ids) => ids,
                Err("not_found") => {
                    return write_http_response(
                        stream,
                        404,
                        "Not Found",
                        "application/json",
                        br#"{"error":"No shared items available for download."}"#,
                        None,
                    )
                    .await;
                }
                Err(_) => {
                    return write_http_response(
                        stream,
                        410,
                        "Gone",
                        "application/json",
                        br#"{"error":"This share portal link has expired or reached its one-time download limit."}"#,
                        None,
                    )
                    .await;
                }
            };
            let is_one_time = !reserved_ids.is_empty();

            let mut sources = Vec::new();
            for item in &snap.browser_share.shared_items {
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
            }
            let estimated_bytes = estimate_zip_bytes(&sources).await;
            if core
                .verify_sufficient_storage(&std::env::temp_dir(), estimated_bytes)
                .is_err()
            {
                core.release_browser_download_reservation(&reserved_ids);
                return write_http_response(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"error":"Insufficient disk space to build ZIP archive"}"#,
                    None,
                )
                .await;
            }
            let zip_guard = match build_store_zip_temp_file(&sources).await {
                Ok((path, _)) => TempFileGuard::new(path),
                Err(e) => {
                    core.release_browser_download_reservation(&reserved_ids);
                    let body = serde_json::json!({ "error": e.user_message() }).to_string();
                    return write_http_response(
                        stream,
                        500,
                        "Internal Server Error",
                        "application/json",
                        body.as_bytes(),
                        None,
                    )
                    .await;
                }
            };
            let zip_path = zip_guard.path().unwrap().clone();
            let range_hdr = req.headers.get("range").map(String::as_str);
            let res = stream_disk_file_range_response(
                stream,
                range_hdr,
                &zip_path,
                "application/zip",
                "attachment; filename=\"NexSend_Shared_Items.zip\"",
                set_cookie_hdr,
            )
            .await;
            drop(zip_guard);
            if let Err(e) = res {
                core.release_browser_download_reservation(&reserved_ids);
                return Err(e);
            }
            if is_one_time {
                core.notify_browser_share_updated(now_unix_ms());
            } else {
                for item in &snap.browser_share.shared_items {
                    core.record_browser_item_downloaded(&item.item_id);
                }
            }
            Ok(())
        }

        ("POST", "/api/v1/upload") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            if core.is_browser_share_expired(None, now) {
                return write_http_response(
                    stream,
                    410,
                    "Gone",
                    "application/json",
                    br#"{"error":"This share portal link has expired."}"#,
                    None,
                )
                .await;
            }
            if !req.has_content_length {
                return write_http_response(
                    stream,
                    411,
                    "Length Required",
                    "application/json",
                    br#"{"error":"Explicit Content-Length header is required"}"#,
                    None,
                )
                .await;
            }
            if req.content_length > MAX_UPLOAD_BYTES {
                return write_http_response(
                    stream,
                    413,
                    "Payload Too Large",
                    "application/json",
                    br#"{"error":"Upload exceeds maximum allowed size"}"#,
                    None,
                )
                .await;
            }

            let raw_name = req
                .headers
                .get("x-nexsend-filename")
                .map(|s| percent_decode(s))
                .unwrap_or_else(|| "browser_upload.bin".to_string());
            let Ok(clean_rel) = sanitize_relative_path(&raw_name) else {
                return write_http_response(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Unsafe file name rejected"}"#,
                    None,
                )
                .await;
            };

            if !await_visitor_approval(
                core,
                stream,
                peer_addr,
                &auth,
                snap.browser_share.require_upload_approval,
                &clean_rel,
                req.content_length,
                now,
            )
            .await?
            {
                return Ok(());
            }

            let visitor_label = format!("Browser ({})", peer_addr.ip());
            let mime_hint = guess_mime_type(&clean_rel);
            let target_dir = core.resolve_save_dir(save_dir, &mime_hint, &visitor_label);
            ensure_no_symlink_within_root(save_dir, &target_dir).await?;
            fs::create_dir_all(&target_dir)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

            if core
                .verify_sufficient_storage(&target_dir, req.content_length)
                .is_err()
            {
                return write_http_response(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"error":"Insufficient disk space on receiving device"}"#,
                    None,
                )
                .await;
            }

            let safe_name = resolve_nested_conflict(&target_dir, &clean_rel).await;
            let final_path = target_dir.join(&safe_name);
            ensure_no_symlink_within_root(&target_dir, &final_path).await?;
            if let Some(parent) = final_path.parent() {
                fs::create_dir_all(parent)
                    .await
                    .map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
            }

            let part_path = final_path.with_extension(format!(
                "nexsend.part.{}",
                rand::random::<u32>()
            ));
            let mut part_guard = TempFileGuard::new(part_path.clone());
            let (written, digest) = stream_body_to_file(
                stream,
                &req.initial_body,
                req.content_length,
                &part_path,
            )
            .await?;

            fs::rename(&part_path, &final_path)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            let _ = part_guard.take();

            core.record_browser_upload_completed(
                core.next_transfer_id("web-up", now),
                visitor_label,
                safe_name.clone(),
                final_path.display().to_string(),
                written,
                TransferContentKind::File,
                now,
            );

            let resp = BrowserUploadResponse {
                status: "ok".to_string(),
                saved_name: safe_name,
                size_bytes: written,
                blake3_hex: digest,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "application/json",
                &json,
                None,
                set_cookie_hdr,
            )
            .await
        }

        ("POST", "/api/v1/text") => {
            if !auth.authenticated {
                return write_http_response(
                    stream,
                    401,
                    "Unauthorized",
                    "application/json",
                    br#"{"error":"Invalid or missing PIN code"}"#,
                    None,
                )
                .await;
            }
            if !ensure_visitor_approved(core, stream, peer_addr, &auth, now, set_cookie_hdr).await? {
                return Ok(());
            }
            if core.is_browser_share_expired(None, now) {
                return write_http_response(
                    stream,
                    410,
                    "Gone",
                    "application/json",
                    br#"{"error":"This share portal link has expired."}"#,
                    None,
                )
                .await;
            }
            if !req.has_content_length {
                return write_http_response(
                    stream,
                    411,
                    "Length Required",
                    "application/json",
                    br#"{"error":"Explicit Content-Length header is required"}"#,
                    None,
                )
                .await;
            }

            if req.content_length > MAX_TEXT_SNIPPET_BYTES as u64 {
                return write_http_response(
                    stream,
                    413,
                    "Payload Too Large",
                    "application/json",
                    br#"{"error":"Text snippet exceeds 1 MiB limit"}"#,
                    None,
                )
                .await;
            }

            if !await_visitor_approval(
                core,
                stream,
                peer_addr,
                &auth,
                snap.browser_share.require_upload_approval,
                "Instant_Text_Note.txt",
                req.content_length,
                now,
            )
            .await?
            {
                return Ok(());
            }

            let body = read_bounded_body(stream, &req.initial_body, req.content_length as usize)
                .await?;
            let snippet = String::from_utf8_lossy(&body).to_string();
            let digest = compute_blake3_hex(&body);
            let visitor_label = format!("Browser ({})", peer_addr.ip());

            let target_dir = core.resolve_save_dir(save_dir, "text/plain", &visitor_label);
            ensure_no_symlink_within_root(save_dir, &target_dir).await?;
            fs::create_dir_all(&target_dir)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            if core
                .verify_sufficient_storage(&target_dir, body.len() as u64)
                .is_err()
            {
                return write_http_response(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"error":"Insufficient disk space on receiving device"}"#,
                    None,
                )
                .await;
            }

            let base_note_name = format!("Received_Note_{now}.txt");
            let note_name = resolve_nested_conflict(&target_dir, &base_note_name).await;
            let note_path = target_dir.join(&note_name);
            ensure_no_symlink_within_root(&target_dir, &note_path).await?;
            let part_path = note_path.with_extension(format!(
                "nexsend.part.{}",
                rand::random::<u32>()
            ));
            let mut part_guard = TempFileGuard::new(part_path.clone());
            let saved_path_str = if fs::write(&part_path, snippet.as_bytes()).await.is_ok()
                && fs::rename(&part_path, &note_path).await.is_ok()
            {
                let _ = part_guard.take();
                note_path.display().to_string()
            } else {
                String::new()
            };

            core.record_browser_upload_completed(
                core.next_transfer_id("web-txt", now),
                visitor_label.clone(),
                snippet.chars().take(64).collect(),
                saved_path_str.clone(),
                body.len() as u64,
                TransferContentKind::TextOrLink,
                now,
            );
            core.notify_incoming_text_received(
                visitor_label,
                snippet,
                if saved_path_str.is_empty() {
                    None
                } else {
                    Some(saved_path_str)
                },
                now,
            );

            let resp = BrowserUploadResponse {
                status: "ok".to_string(),
                saved_name: note_name,
                size_bytes: body.len() as u64,
                blake3_hex: digest,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_http_response_with_cookie(
                stream,
                200,
                "OK",
                "application/json",
                &json,
                None,
                set_cookie_hdr,
            )
            .await
        }

        _ => {
            write_http_response(
                stream,
                404,
                "Not Found",
                "application/json",
                br#"{"error":"Endpoint not found"}"#,
                None,
            )
            .await
        }
    }
}

async fn read_http_headers(stream: &mut TcpStream) -> CoreResult<ParsedHttpHeaders> {
    let mut buf = Vec::with_capacity(8192);
    let mut temp = [0u8; 4096];
    let deadline = tokio::time::Instant::now() + HTTP_HEADER_TIMEOUT;
    let header_end = loop {
        let n = tokio::time::timeout_at(deadline, stream.read(&mut temp))
            .await
            .map_err(|_| CoreError::IoError {
                message: "Timed out reading HTTP request headers".to_string(),
            })?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Client closed HTTP connection before headers completed".to_string(),
            });
        }
        buf.extend_from_slice(&temp[..n]);
        if let Some(idx) = find_header_end(&buf) {
            break idx;
        }
        if buf.len() > 64 * 1024 {
            return Err(CoreError::InvalidConfiguration {
                reason: "HTTP headers exceed 64 KiB limit".to_string(),
            });
        }
    };

    let header_str = String::from_utf8_lossy(&buf[..header_end]).to_string();
    let mut lines = header_str.lines();
    let req_line = lines.next().unwrap_or("");
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_uppercase();
    let raw_path = parts.next().unwrap_or("/");
    let path = match raw_path.split_once('?') {
        Some((p, _)) => p.to_string(),
        None => raw_path.to_string(),
    };

    let mut headers = HashMap::new();
    let mut content_length_values: Vec<u64> = Vec::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            let key = k.trim().to_ascii_lowercase();
            let val = v.trim().to_string();
            if key == "content-length" {
                let parsed = val.parse::<u64>().map_err(|_| CoreError::InvalidConfiguration {
                    reason: "Invalid Content-Length header".to_string(),
                })?;
                content_length_values.push(parsed);
            }
            headers.insert(key, val);
        }
    }

    if content_length_values.len() > 1 {
        return Err(CoreError::InvalidConfiguration {
            reason: "Duplicate Content-Length header rejected".to_string(),
        });
    }

    let is_chunked = headers
        .get("transfer-encoding")
        .map(|v| v.to_ascii_lowercase().contains("chunked"))
        .unwrap_or(false);

    let (has_content_length, content_length) = match content_length_values.first().copied() {
        Some(parsed) => (true, parsed),
        None => (false, 0),
    };

    let body_start = header_end + 4;
    let initial_body = if buf.len() > body_start {
        buf[body_start..].to_vec()
    } else {
        Vec::new()
    };

    Ok(ParsedHttpHeaders {
        method,
        path,
        headers,
        content_length,
        has_content_length,
        is_chunked,
        initial_body,
    })
}

async fn stream_body_to_file(
    stream: &mut TcpStream,
    initial_body: &[u8],
    content_length: u64,
    dest_path: &Path,
) -> CoreResult<(u64, String)> {
    let mut file = fs::File::create(dest_path)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let mut hasher = blake3::Hasher::new();
    let mut remaining = content_length;
    let mut written = 0u64;

    if !initial_body.is_empty() && remaining > 0 {
        let take = (initial_body.len() as u64).min(remaining) as usize;
        file.write_all(&initial_body[..take])
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        hasher.update(&initial_body[..take]);
        written += take as u64;
        remaining -= take as u64;
    }

    let mut buf = vec![0u8; HTTP_STREAM_CHUNK_SIZE];
    while remaining > 0 {
        let max_read = (buf.len() as u64).min(remaining) as usize;
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut buf[..max_read]))
            .await
            .map_err(|_| CoreError::IoError {
                message: "Timed out reading HTTP upload body".to_string(),
            })?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: format!(
                    "Unexpected EOF during upload: received {written} of {content_length} bytes"
                ),
            });
        }
        file.write_all(&buf[..n])
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        hasher.update(&buf[..n]);
        written += n as u64;
        remaining -= n as u64;
    }

    file.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    Ok((written, hasher.finalize().to_hex().to_string()))
}

async fn read_bounded_body(
    stream: &mut TcpStream,
    initial_body: &[u8],
    content_len: usize,
) -> CoreResult<Vec<u8>> {
    let mut body = Vec::with_capacity(content_len);
    let take = initial_body.len().min(content_len);
    body.extend_from_slice(&initial_body[..take]);
    let mut temp = [0u8; 4096];
    while body.len() < content_len {
        let max_read = temp.len().min(content_len - body.len());
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut temp[..max_read]))
            .await
            .map_err(|_| CoreError::IoError {
                message: "Timed out reading HTTP request body".to_string(),
            })?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: format!(
                    "Unexpected EOF reading HTTP body: {} of {content_len} bytes",
                    body.len()
                ),
            });
        }
        body.extend_from_slice(&temp[..n]);
    }
    body.truncate(content_len);
    Ok(body)
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

async fn serve_sse_events(
    stream: &mut TcpStream,
    core: &NexSendCore,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    let mut header = String::from(
        "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nX-Accel-Buffering: no\r\n",
    );
    if let Some(cookie) = set_cookie {
        header.push_str(&format!("Set-Cookie: {cookie}\r\n"));
    }
    header.push_str("\r\nevent: refresh\ndata: {\"status\":\"connected\"}\n\n");

    if tokio::time::timeout(HTTP_IO_TIMEOUT, stream.write_all(header.as_bytes()))
        .await
        .is_err()
    {
        return Ok(());
    }
    let _ = stream.flush().await;

    let mut ev_rx = core.subscribe_events();
    let mut keepalive = tokio::time::interval(Duration::from_secs(15));
    keepalive.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    keepalive.tick().await;

    loop {
        tokio::select! {
            _ = keepalive.tick() => {
                if stream.write_all(b": keepalive\n\n").await.is_err() {
                    break;
                }
            }
            ev = ev_rx.recv() => {
                match ev {
                    Ok(CoreEvent::BrowserShareUpdated { .. } | CoreEvent::SettingsUpdated { .. })
                    | Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {
                        let payload = b"event: refresh\ndata: {\"updated\":true}\n\n";
                        if stream.write_all(payload).await.is_err() {
                            break;
                        }
                        let _ = stream.flush().await;
                    }
                    Ok(_) => {}
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                }
            }
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn write_http_headers_with_cookie_and_range(
    stream: &mut TcpStream,
    status_code: u16,
    status_text: &str,
    content_type: &str,
    content_length: u64,
    content_disposition: Option<&str>,
    set_cookie: Option<&str>,
    content_range: Option<&str>,
    accept_ranges: bool,
) -> CoreResult<()> {
    let mut header = format!(
        "HTTP/1.1 {status_code} {status_text}\r\nContent-Type: {content_type}\r\nContent-Length: {content_length}\r\nConnection: close\r\nCache-Control: no-store\r\n"
    );
    if accept_ranges {
        header.push_str("Accept-Ranges: bytes\r\n");
    }
    if let Some(cr) = content_range {
        header.push_str(&format!("Content-Range: {cr}\r\n"));
    }
    if let Some(disp) = content_disposition {
        header.push_str(&format!("Content-Disposition: {disp}\r\n"));
    }
    if let Some(cookie) = set_cookie {
        header.push_str(&format!("Set-Cookie: {cookie}\r\n"));
    }
    header.push_str("\r\n");

    tokio::time::timeout(HTTP_IO_TIMEOUT, stream.write_all(header.as_bytes()))
        .await
        .map_err(|_| CoreError::IoError {
            message: "Timed out writing HTTP response headers".to_string(),
        })?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
}

async fn write_http_headers_with_cookie(
    stream: &mut TcpStream,
    status_code: u16,
    status_text: &str,
    content_type: &str,
    content_length: u64,
    content_disposition: Option<&str>,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    write_http_headers_with_cookie_and_range(
        stream,
        status_code,
        status_text,
        content_type,
        content_length,
        content_disposition,
        set_cookie,
        None,
        false,
    )
    .await
}

async fn write_http_response(
    stream: &mut TcpStream,
    status_code: u16,
    status_text: &str,
    content_type: &str,
    body: &[u8],
    content_disposition: Option<&str>,
) -> CoreResult<()> {
    write_http_response_with_cookie(
        stream,
        status_code,
        status_text,
        content_type,
        body,
        content_disposition,
        None,
    )
    .await
}

async fn write_http_response_with_cookie(
    stream: &mut TcpStream,
    status_code: u16,
    status_text: &str,
    content_type: &str,
    body: &[u8],
    content_disposition: Option<&str>,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    write_http_headers_with_cookie(
        stream,
        status_code,
        status_text,
        content_type,
        body.len() as u64,
        content_disposition,
        set_cookie,
    )
    .await?;
    tokio::time::timeout(HTTP_IO_TIMEOUT, stream.write_all(body))
        .await
        .map_err(|_| CoreError::IoError {
            message: "Timed out writing HTTP response body".to_string(),
        })?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

fn web_share_hmac_key() -> &'static [u8; 32] {
    static KEY: OnceLock<[u8; 32]> = OnceLock::new();
    KEY.get_or_init(|| {
        let mut buf = [0u8; 32];
        rand::thread_rng().fill_bytes(&mut buf);
        buf
    })
}

fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut k_block = [0u8; 64];
    if key.len() > 64 {
        let digest = Sha256::digest(key);
        k_block[..32].copy_from_slice(&digest);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }
    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= k_block[i];
        opad[i] ^= k_block[i];
    }
    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    outer.finalize().into()
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    let max_len = a.len().max(b.len());
    let mut diff = (a.len() ^ b.len()) as u8;
    for i in 0..max_len {
        diff |= a.get(i).copied().unwrap_or(0) ^ b.get(i).copied().unwrap_or(0);
    }
    diff == 0
}

fn pin_context_digest(pin: Option<&str>) -> String {
    match pin {
        Some(p) => {
            let hash = Sha256::digest(format!("pin:{p}").as_bytes());
            hex::encode(&hash[..16])
        }
        None => "open".to_string(),
    }
}

fn issue_session_cookie(peer_ip: IpAddr, pin_ctx: &str, now_ms: u64) -> (String, String) {
    let mut nonce = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut nonce);
    let nonce_hex = hex::encode(nonce);
    let msg = format!("{peer_ip}|{now_ms}|{nonce_hex}|{pin_ctx}");
    let mac = hmac_sha256(web_share_hmac_key(), msg.as_bytes());
    let mac_hex = hex::encode(&mac[..16]);
    let token = format!("{now_ms}.{nonce_hex}.{mac_hex}");
    let cookie_header = format!("nexsend_sid={token}; HttpOnly; SameSite=Lax; Path=/");
    (nonce_hex, cookie_header)
}

fn verify_session_cookie(
    headers: &HashMap<String, String>,
    peer_ip: IpAddr,
    pin_ctx: &str,
    now_ms: u64,
) -> Option<String> {
    let cookie_hdr = headers.get("cookie")?;
    let raw_token = cookie_hdr
        .split(';')
        .map(str::trim)
        .find_map(|pair| pair.strip_prefix("nexsend_sid="))?;
    let mut parts = raw_token.split('.');
    let issued_str = parts.next()?;
    let nonce_hex = parts.next()?;
    let mac_hex = parts.next()?;
    if parts.next().is_some() || nonce_hex.is_empty() || mac_hex.len() != 32 {
        return None;
    }
    let issued_ms: u64 = issued_str.parse().ok()?;
    if now_ms.saturating_sub(issued_ms) > SESSION_COOKIE_TTL_MS {
        return None;
    }
    let msg = format!("{peer_ip}|{issued_ms}|{nonce_hex}|{pin_ctx}");
    let expected = hmac_sha256(web_share_hmac_key(), msg.as_bytes());
    let expected_hex = hex::encode(&expected[..16]);
    if ct_eq(mac_hex.as_bytes(), expected_hex.as_bytes()) {
        Some(nonce_hex.to_string())
    } else {
        None
    }
}

fn pin_failure_tracker() -> &'static Mutex<HashMap<IpAddr, (u32, u64)>> {
    static TRACKER: OnceLock<Mutex<HashMap<IpAddr, (u32, u64)>>> = OnceLock::new();
    TRACKER.get_or_init(|| Mutex::new(HashMap::new()))
}

fn is_pin_rate_limited(ip: IpAddr, now_ms: u64) -> bool {
    let mut guard = pin_failure_tracker().lock().expect("pin limiter poisoned");
    if guard.len() > 1024 {
        guard.retain(|_, (_, start)| now_ms.saturating_sub(*start) <= PIN_RATE_WINDOW_MS);
    }
    if let Some((count, start)) = guard.get(&ip).copied() {
        if now_ms.saturating_sub(start) <= PIN_RATE_WINDOW_MS && count >= PIN_MAX_FAILURES {
            return true;
        }
    }
    false
}

fn record_pin_failure(ip: IpAddr, now_ms: u64) -> bool {
    let mut guard = pin_failure_tracker().lock().expect("pin limiter poisoned");
    let entry = guard.entry(ip).or_insert((0, now_ms));
    if now_ms.saturating_sub(entry.1) > PIN_RATE_WINDOW_MS {
        *entry = (1, now_ms);
    } else {
        entry.0 = entry.0.saturating_add(1);
    }
    entry.0 >= PIN_MAX_FAILURES
}

fn clear_pin_failures(ip: IpAddr) {
    let mut guard = pin_failure_tracker().lock().expect("pin limiter poisoned");
    guard.remove(&ip);
}

fn authorize_visitor(
    core: &NexSendCore,
    req: &ParsedHttpHeaders,
    peer_ip: IpAddr,
    configured_pin: Option<&str>,
    now_ms: u64,
) -> Result<AuthDecision, AuthReject> {
    let pin_ctx = pin_context_digest(configured_pin);
    if let Some(session_id) = verify_session_cookie(&req.headers, peer_ip, &pin_ctx, now_ms) {
        return Ok(AuthDecision {
            authenticated: true,
            session_id,
            set_cookie: None,
        });
    }

    let candidate_pin = req.headers.get("x-nexsend-pin").map(String::as_str);

    if configured_pin.is_none() {
        let (session_id, cookie) = issue_session_cookie(peer_ip, &pin_ctx, now_ms);
        return Ok(AuthDecision {
            authenticated: true,
            session_id,
            set_cookie: Some(cookie),
        });
    }

    if let Some(pin) = candidate_pin {
        if is_pin_rate_limited(peer_ip, now_ms) {
            return Err(AuthReject::RateLimited);
        }
        if core.verify_browser_share_pin(Some(pin)).is_ok() {
            clear_pin_failures(peer_ip);
            let (session_id, cookie) = issue_session_cookie(peer_ip, &pin_ctx, now_ms);
            return Ok(AuthDecision {
                authenticated: true,
                session_id,
                set_cookie: Some(cookie),
            });
        } else if record_pin_failure(peer_ip, now_ms) {
            return Err(AuthReject::RateLimited);
        } else {
            return Err(AuthReject::Unauthorized);
        }
    }

    let (session_id, _) = issue_session_cookie(peer_ip, &pin_ctx, now_ms);
    Ok(AuthDecision {
        authenticated: false,
        session_id,
        set_cookie: None,
    })
}

fn sanitize_content_disposition_filename(name: &str) -> String {
    name.chars()
        .map(|c| match c {
            '"' | '\\' | '\r' | '\n' | '\0' => '_',
            c if c.is_control() => '_',
            other => other,
        })
        .collect()
}

async fn estimate_zip_bytes(sources: &[(String, PathBuf)]) -> u64 {
    let mut total = 22u64; // EOCD
    for (zip_name, path) in sources {
        if let Ok(meta) = fs::symlink_metadata(path).await {
            if !meta.file_type().is_symlink() && meta.is_file() {
                total = total
                    .saturating_add(meta.len())
                    .saturating_add(80)
                    .saturating_add((zip_name.len() as u64).saturating_mul(2));
            }
        }
    }
    total
}

pub(crate) async fn build_store_zip_temp_file(sources: &[(String, PathBuf)]) -> CoreResult<(PathBuf, u64)> {
    let temp_zip = std::env::temp_dir().join(format!(
        "nexsend_web_dl_{}_{}.zip.tmp",
        now_unix_ms(),
        rand::random::<u32>()
    ));
    let mut temp_guard = TempFileGuard::new(temp_zip.clone());
    let mut out_file = fs::File::create(&temp_zip)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

    struct CentralEntry {
        name: Vec<u8>,
        crc32: u32,
        size: u64,
        offset: u64,
    }

    let mut central = Vec::with_capacity(sources.len().min(65_536));
    let mut offset = 0u64;
    let mut buf = vec![0u8; HTTP_STREAM_CHUNK_SIZE];

    for (zip_name, disk_path) in sources {
        let Ok(meta) = fs::symlink_metadata(disk_path).await else {
            continue;
        };
        if meta.file_type().is_symlink() || !meta.is_file() {
            continue;
        }
        let Ok(mut src) = fs::File::open(disk_path).await else {
            continue;
        };
        let normalized_name = zip_name.replace('\\', "/");
        let clean_name = sanitize_relative_path(&normalized_name)?;
        let name_bytes = clean_name.as_bytes();
        let name_len16 = u16::try_from(name_bytes.len()).map_err(|_| CoreError::IoError {
            message: "ZIP member file name exceeds 64 KiB limit".to_string(),
        })?;

        let entry_offset = offset;
        let use_local_zip64 = meta.len() >= u32::MAX as u64;
        let local_extra_len: usize = if use_local_zip64 { 20 } else { 0 };

        // Reserve local file header (30 bytes + name + optional 20-byte ZIP64 extra field)
        let local_header_pos = offset;
        let placeholder = vec![0u8; 30 + name_bytes.len() + local_extra_len];
        out_file
            .write_all(&placeholder)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        offset += placeholder.len() as u64;

        let mut crc = 0u32;
        let mut size = 0u64;
        loop {
            let n = src.read(&mut buf).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            if n == 0 {
                break;
            }
            crc = crc32_ieee(&buf[..n], crc);
            size += n as u64;
            out_file
                .write_all(&buf[..n])
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
        }
        if size >= u32::MAX as u64 && !use_local_zip64 {
            return Err(CoreError::IoError {
                message: "Source file grew beyond 4 GiB during ZIP packaging".to_string(),
            });
        }
        offset += size;

        let version_needed: u16 = if use_local_zip64 { 45 } else { 20 };
        let size32 = if use_local_zip64 {
            u32::MAX
        } else {
            size as u32
        };

        let mut local_hdr = Vec::with_capacity(30 + name_bytes.len() + local_extra_len);
        local_hdr.extend_from_slice(&0x0403_4b50u32.to_le_bytes());
        local_hdr.extend_from_slice(&version_needed.to_le_bytes());
        local_hdr.extend_from_slice(&0x0800u16.to_le_bytes()); // UTF-8 flag
        local_hdr.extend_from_slice(&0u16.to_le_bytes()); // STORE compression
        local_hdr.extend_from_slice(&0u16.to_le_bytes()); // mod time
        local_hdr.extend_from_slice(&0x5421u16.to_le_bytes()); // mod date
        local_hdr.extend_from_slice(&crc.to_le_bytes());
        local_hdr.extend_from_slice(&size32.to_le_bytes());
        local_hdr.extend_from_slice(&size32.to_le_bytes());
        local_hdr.extend_from_slice(&name_len16.to_le_bytes());
        local_hdr.extend_from_slice(&(local_extra_len as u16).to_le_bytes());
        local_hdr.extend_from_slice(name_bytes);
        if use_local_zip64 {
            local_hdr.extend_from_slice(&0x0001u16.to_le_bytes());
            local_hdr.extend_from_slice(&16u16.to_le_bytes());
            local_hdr.extend_from_slice(&size.to_le_bytes());
            local_hdr.extend_from_slice(&size.to_le_bytes());
        }

        use tokio::io::AsyncSeekExt;
        out_file
            .seek(std::io::SeekFrom::Start(local_header_pos))
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        out_file
            .write_all(&local_hdr)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        out_file
            .seek(std::io::SeekFrom::Start(offset))
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;

        central.push(CentralEntry {
            name: name_bytes.to_vec(),
            crc32: crc,
            size,
            offset: entry_offset,
        });
    }

    let cd_offset = offset;
    let mut cd_size = 0u64;
    for entry in &central {
        let need_size64 = entry.size >= u32::MAX as u64;
        let need_offset64 = entry.offset >= u32::MAX as u64;
        let mut extra64 = Vec::new();
        if need_size64 || need_offset64 {
            let payload_len = (if need_size64 { 16u16 } else { 0 })
                + (if need_offset64 { 8u16 } else { 0 });
            extra64.extend_from_slice(&0x0001u16.to_le_bytes());
            extra64.extend_from_slice(&payload_len.to_le_bytes());
            if need_size64 {
                extra64.extend_from_slice(&entry.size.to_le_bytes());
                extra64.extend_from_slice(&entry.size.to_le_bytes());
            }
            if need_offset64 {
                extra64.extend_from_slice(&entry.offset.to_le_bytes());
            }
        }
        let ver_needed: u16 = if extra64.is_empty() { 20 } else { 45 };
        let size32 = if need_size64 { u32::MAX } else { entry.size as u32 };
        let offset32 = if need_offset64 {
            u32::MAX
        } else {
            entry.offset as u32
        };

        let mut cd = Vec::with_capacity(46 + entry.name.len() + extra64.len());
        cd.extend_from_slice(&0x0201_4b50u32.to_le_bytes());
        cd.extend_from_slice(&ver_needed.to_le_bytes());
        cd.extend_from_slice(&ver_needed.to_le_bytes());
        cd.extend_from_slice(&0x0800u16.to_le_bytes());
        cd.extend_from_slice(&0u16.to_le_bytes());
        cd.extend_from_slice(&0u16.to_le_bytes());
        cd.extend_from_slice(&0x5421u16.to_le_bytes());
        cd.extend_from_slice(&entry.crc32.to_le_bytes());
        cd.extend_from_slice(&size32.to_le_bytes());
        cd.extend_from_slice(&size32.to_le_bytes());
        cd.extend_from_slice(&(entry.name.len() as u16).to_le_bytes());
        cd.extend_from_slice(&(extra64.len() as u16).to_le_bytes());
        cd.extend_from_slice(&0u16.to_le_bytes());
        cd.extend_from_slice(&0u16.to_le_bytes());
        cd.extend_from_slice(&0u16.to_le_bytes());
        cd.extend_from_slice(&0u32.to_le_bytes());
        cd.extend_from_slice(&offset32.to_le_bytes());
        cd.extend_from_slice(&entry.name);
        cd.extend_from_slice(&extra64);
        cd_size += cd.len() as u64;
        out_file.write_all(&cd).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    }

    let entry_count = central.len() as u64;
    let needs_zip64_eocd = entry_count >= u16::MAX as u64
        || cd_size >= u32::MAX as u64
        || cd_offset >= u32::MAX as u64;

    let mut tail_bytes = 0u64;
    if needs_zip64_eocd {
        let zip64_eocd_offset = cd_offset + cd_size;
        let mut z64_eocd = Vec::with_capacity(56);
        z64_eocd.extend_from_slice(&0x0606_4b50u32.to_le_bytes());
        z64_eocd.extend_from_slice(&44u64.to_le_bytes()); // size of remaining record
        z64_eocd.extend_from_slice(&45u16.to_le_bytes());
        z64_eocd.extend_from_slice(&45u16.to_le_bytes());
        z64_eocd.extend_from_slice(&0u32.to_le_bytes());
        z64_eocd.extend_from_slice(&0u32.to_le_bytes());
        z64_eocd.extend_from_slice(&entry_count.to_le_bytes());
        z64_eocd.extend_from_slice(&entry_count.to_le_bytes());
        z64_eocd.extend_from_slice(&cd_size.to_le_bytes());
        z64_eocd.extend_from_slice(&cd_offset.to_le_bytes());

        let mut z64_loc = Vec::with_capacity(20);
        z64_loc.extend_from_slice(&0x0706_4b50u32.to_le_bytes());
        z64_loc.extend_from_slice(&0u32.to_le_bytes());
        z64_loc.extend_from_slice(&zip64_eocd_offset.to_le_bytes());
        z64_loc.extend_from_slice(&1u32.to_le_bytes());

        tail_bytes += (z64_eocd.len() + z64_loc.len()) as u64;
        out_file
            .write_all(&z64_eocd)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        out_file
            .write_all(&z64_loc)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
    }

    let count16 = if entry_count >= u16::MAX as u64 {
        u16::MAX
    } else {
        entry_count as u16
    };
    let cd_size32 = if cd_size >= u32::MAX as u64 {
        u32::MAX
    } else {
        cd_size as u32
    };
    let cd_offset32 = if cd_offset >= u32::MAX as u64 {
        u32::MAX
    } else {
        cd_offset as u32
    };

    let mut eocd = Vec::with_capacity(22);
    eocd.extend_from_slice(&0x0605_4b50u32.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    eocd.extend_from_slice(&count16.to_le_bytes());
    eocd.extend_from_slice(&count16.to_le_bytes());
    eocd.extend_from_slice(&cd_size32.to_le_bytes());
    eocd.extend_from_slice(&cd_offset32.to_le_bytes());
    eocd.extend_from_slice(&0u16.to_le_bytes());
    tail_bytes += eocd.len() as u64;

    out_file.write_all(&eocd).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    out_file.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let total_len = cd_offset + cd_size + tail_bytes;
    let final_zip = temp_guard.take().unwrap_or(temp_zip);
    Ok((final_zip, total_len))
}

async fn resolve_nested_conflict(base_dir: &Path, clean_rel: &str) -> String {
    let rel_path = Path::new(clean_rel);
    let (parent_rel, file_name) = match rel_path.parent() {
        Some(p) if !p.as_os_str().is_empty() => (
            Some(p),
            rel_path
                .file_name()
                .map(|n| n.to_string_lossy().to_string())
                .unwrap_or_else(|| clean_rel.to_string()),
        ),
        _ => (None, clean_rel.to_string()),
    };
    let check_dir = match parent_rel {
        Some(p) => base_dir.join(p),
        None => base_dir.to_path_buf(),
    };
    let mut existing = BTreeSet::new();
    if let Ok(mut rd) = fs::read_dir(&check_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            existing.insert(entry.file_name().to_string_lossy().to_string());
        }
    }
    let resolved_name = resolve_name_conflict(&file_name, &existing);
    match parent_rel {
        Some(p) => format!("{}/{resolved_name}", p.to_string_lossy().replace('\\', "/")),
        None => resolved_name,
    }
}

fn crc32_ieee(data: &[u8], initial: u32) -> u32 {
    let mut crc = !initial;
    for &b in data {
        crc ^= b as u32;
        for _ in 0..8 {
            let mask = (crc & 1).wrapping_neg();
            crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
        }
    }
    !crc
}

async fn collect_zip_sources(root: &Path, prefix: &str, out: &mut Vec<(String, PathBuf)>) {
    let Ok(meta) = fs::symlink_metadata(root).await else {
        return;
    };
    if meta.file_type().is_symlink() {
        return;
    }
    if meta.is_file() {
        out.push((prefix.to_string(), root.to_path_buf()));
        return;
    }
    if meta.is_dir() {
        let mut stack = vec![(root.to_path_buf(), prefix.to_string())];
        while let Some((dir, rel_dir)) = stack.pop() {
            let Ok(mut rd) = fs::read_dir(&dir).await else {
                continue;
            };
            while let Ok(Some(entry)) = rd.next_entry().await {
                let path = entry.path();
                let Ok(m) = fs::symlink_metadata(&path).await else {
                    continue;
                };
                if m.file_type().is_symlink() {
                    continue;
                }
                let name = entry.file_name().to_string_lossy().to_string();
                let child_rel = if rel_dir.is_empty() {
                    name
                } else {
                    format!("{rel_dir}/{name}")
                };
                if m.is_dir() {
                    stack.push((path, child_rel));
                } else if m.is_file() {
                    out.push((child_rel, path));
                }
            }
        }
    }
}

/// Parses a single HTTP `Range: bytes=...` byte range against `total_len`.
/// Returns `Ok(None)` when absent or malformed/multi-range (serve full 200),
/// `Ok(Some((start, end_inclusive)))` for valid partial reads, or `Err(())` for unsatisfiable `416`.
fn parse_http_range_header(range_header: Option<&str>, total_len: u64) -> Result<Option<(u64, u64)>, ()> {
    let Some(raw) = range_header else {
        return Ok(None);
    };
    let spec = raw.trim();
    let Some(rest) = spec
        .strip_prefix("bytes=")
        .or_else(|| spec.strip_prefix("BYTES="))
    else {
        return Ok(None);
    };
    // Multi-range requests fall back to full 200 response for simplicity and stream compatibility.
    if rest.contains(',') {
        return Ok(None);
    }
    let Some((start_s, end_s)) = rest.trim().split_once('-') else {
        return Ok(None);
    };
    if total_len == 0 {
        return Err(());
    }
    if start_s.is_empty() {
        let Ok(suffix) = end_s.trim().parse::<u64>() else {
            return Ok(None);
        };
        if suffix == 0 {
            return Err(());
        }
        let start = total_len.saturating_sub(suffix);
        return Ok(Some((start, total_len - 1)));
    }
    let Ok(start) = start_s.trim().parse::<u64>() else {
        return Ok(None);
    };
    if start >= total_len {
        return Err(());
    }
    let end = if end_s.trim().is_empty() {
        total_len - 1
    } else {
        let Ok(e) = end_s.trim().parse::<u64>() else {
            return Ok(None);
        };
        if e < start {
            return Err(());
        }
        e.min(total_len - 1)
    };
    Ok(Some((start, end)))
}

async fn stream_disk_file_range_response(
    stream: &mut TcpStream,
    req_range: Option<&str>,
    file_path: &Path,
    content_type: &str,
    disposition: &str,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    use tokio::io::AsyncSeekExt;

    let meta = fs::symlink_metadata(file_path)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    if meta.file_type().is_symlink() || !meta.is_file() {
        return Err(CoreError::IoError {
            message: "Refusing non-regular or symlink file download".to_string(),
        });
    }
    let total_len = meta.len();
    let parsed_range = match parse_http_range_header(req_range, total_len) {
        Ok(r) => r,
        Err(()) => {
            let content_range = format!("bytes */{total_len}");
            write_http_headers_with_cookie_and_range(
                stream,
                416,
                "Range Not Satisfiable",
                "application/json",
                0,
                None,
                set_cookie,
                Some(&content_range),
                true,
            )
            .await?;
            return stream.flush().await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            });
        }
    };

    let mut file = fs::File::open(file_path)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;

    let (start_offset, mut remaining) = match parsed_range {
        Some((start, end)) => {
            let len = end - start + 1;
            let content_range = format!("bytes {start}-{end}/{total_len}");
            file.seek(std::io::SeekFrom::Start(start))
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            write_http_headers_with_cookie_and_range(
                stream,
                206,
                "Partial Content",
                content_type,
                len,
                Some(disposition),
                set_cookie,
                Some(&content_range),
                true,
            )
            .await?;
            (start, len)
        }
        None => {
            write_http_headers_with_cookie_and_range(
                stream,
                200,
                "OK",
                content_type,
                total_len,
                Some(disposition),
                set_cookie,
                None,
                true,
            )
            .await?;
            (0, total_len)
        }
    };
    let _ = start_offset;

    let mut buf = vec![0u8; HTTP_STREAM_CHUNK_SIZE];
    while remaining > 0 {
        let max_read = (buf.len() as u64).min(remaining) as usize;
        let n = file.read(&mut buf[..max_read]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        tokio::time::timeout(HTTP_IO_TIMEOUT, stream.write_all(&buf[..n]))
            .await
            .map_err(|_| CoreError::IoError {
                message: "Timed out streaming download response".to_string(),
            })?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        remaining -= n as u64;
    }
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

#[allow(dead_code)]
async fn stream_disk_file_response(
    stream: &mut TcpStream,
    file_path: &Path,
    content_type: &str,
    disposition: &str,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    stream_disk_file_range_response(stream, None, file_path, content_type, disposition, set_cookie)
        .await
}

fn percent_decode(input: &str) -> String {
    let mut out = Vec::with_capacity(input.len());
    let bytes = input.as_bytes();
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

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}
