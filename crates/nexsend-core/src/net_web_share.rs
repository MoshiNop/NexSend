//! Live Embedded Browser Sharing HTTP Server (`net_web_share`).
//!
//! Serves the zero-install Material 3 Browser Sharing web client (`/`), shared items info (`/api/v1/info`),
//! ISO 18004 SVG QR code (`/api/v1/qr.svg`), streaming file downloads (`/api/v1/download/<id>`),
//! streaming browser uploads (`/api/v1/upload`), and instant text sharing (`/api/v1/text`).

use crate::boundary::CoreEvent;
use crate::browser_progress::{BatchPosition, BrowserTransferMeter, BrowserTransferProgress};
use crate::crypto::{compute_blake3_hex, hmac_sha256};
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::folder_scanner::guess_mime_type;
use crate::net_transport::{ensure_no_symlink_within_root, reserve_unique_destination_file};
use crate::qr::QrMatrix;
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::transfer::{sanitize_relative_path, TransferContentKind, TransferDirection};
use crate::web_share::{BrowserShareStatus, PublicBrowserSharedItem};
use crate::zip_stream::{
    collect_zip_sources, estimate_zip_bytes, make_zip_names_unique, stream_store_zip64,
    AsyncChunkedAdapter,
};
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
use tokio::net::{TcpListener, TcpSocket, TcpStream};
use tokio::sync::OwnedSemaphorePermit;

/// Compile-time embedded Material 3 Browser Sharing Web Client HTML.
pub const EMBEDDED_WEB_SHARE_HTML: &str =
    include_str!("../../../apps/web-share/index.html");

const HTTP_STREAM_CHUNK_SIZE: usize = 64 * 1024;
const MAX_TEXT_SNIPPET_BYTES: usize = 1024 * 1024;
const MAX_PREPARE_UPLOAD_JSON_BYTES: u64 = 256 * 1024;
const MAX_PREPARE_UPLOAD_FILES: usize = 4096;
const MAX_UPLOAD_BYTES: u64 = 8 * 1024 * 1024 * 1024;
const BATCH_UPLOAD_TOKEN_TTL_MS: u64 = 30 * 60 * 1_000;
const HTTP_HEADER_TIMEOUT: Duration = Duration::from_secs(30);
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(120);
const SESSION_COOKIE_TTL_MS: u64 = 2 * 3_600 * 1_000;
const PIN_RATE_WINDOW_MS: u64 = 60_000;
const PIN_MAX_FAILURES: u32 = 5;
const MAX_CONCURRENT_SSE_STREAMS: usize = 32;
const MAX_SSE_STREAMS_PER_IP: usize = 4;
const MAX_BATCH_UPLOAD_TOKENS_PER_SESSION: usize = 8;
/// Upper bound on how long an in-flight request can outlive the share when nothing signals
/// the change (a link running out, or a status set by the listener sync).
const SHARE_CLOSED_POLL_INTERVAL: Duration = Duration::from_millis(250);
const SSE_CLOSE_NOTICE_TIMEOUT: Duration = Duration::from_secs(2);

/// Public JSON payload returned by `GET /api/v1/info`. It never carries the host `local_path`,
/// the share URLs, the capability slug, or the device pairing code: the portal needs none of them.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserPortalInfoResponse {
    pub device_name: String,
    pub status: BrowserShareStatus,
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
    pub localized_bundle: Option<crate::i18n::LocalizedBundle>,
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

#[derive(Debug, Clone, Deserialize)]
struct PrepareUploadFileSpec {
    name: String,
    size: u64,
}

#[derive(Debug, Clone, Deserialize)]
struct PrepareUploadRequest {
    files: Vec<PrepareUploadFileSpec>,
    #[serde(default)]
    total_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PrepareUploadResponse {
    pub approved: bool,
    pub upload_token: String,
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
        let socket = if bind_addr.is_ipv4() {
            TcpSocket::new_v4()
        } else {
            TcpSocket::new_v6()
        }
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("Failed to create Browser Share socket for {bind_addr}: {e}"),
        })?;
        #[cfg(unix)]
        {
            let _ = socket.set_reuseaddr(true);
        }
        socket.bind(bind_addr).map_err(|e| {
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
        let listener = socket.listen(128).map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to listen on Browser Share server {bind_addr}: {e}"),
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
        handle_http_connection(&mut stream, peer_addr, core, &save_dir, None).await
    }
}

/// Serves an accepted TCP stream cleanly (intended for spawned background tasks).
pub async fn serve_http_stream(
    stream: TcpStream,
    peer_addr: SocketAddr,
    core: NexSendCore,
    save_dir: PathBuf,
) -> CoreResult<()> {
    serve_http_stream_with_permit(stream, peer_addr, core, save_dir, None).await
}

/// Serves an accepted TCP stream while releasing `web_permit` before entering long-lived SSE streams.
pub async fn serve_http_stream_with_permit(
    mut stream: TcpStream,
    peer_addr: SocketAddr,
    core: NexSendCore,
    save_dir: PathBuf,
    web_permit: Option<OwnedSemaphorePermit>,
) -> CoreResult<()> {
    handle_http_connection(&mut stream, peer_addr, &core, &save_dir, web_permit).await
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
    from_cookie: bool,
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

/// Resolves once Browser Share may no longer move bytes for a request it already admitted:
/// the host stopped or paused it, the server was turned off, or (with `or_link_timed_out`)
/// a time-bound link ran out.
async fn wait_until_share_closed(core: &NexSendCore, or_link_timed_out: bool) {
    let mut reconfig_rx = core.subscribe_reconfig();
    loop {
        if !core.is_browser_share_serving()
            || (or_link_timed_out && core.is_browser_share_link_timed_out(now_unix_ms()))
        {
            return;
        }
        // Status commands signal `reconfig`; the interval covers the changes that do not.
        let _ = tokio::time::timeout(SHARE_CLOSED_POLL_INTERVAL, reconfig_rx.changed()).await;
    }
}

/// Runs one step of a request that moves shared bytes or waits for the host, and abandons it
/// as soon as the share closes. The error takes the caller's normal failure path, so a cut
/// transfer is cleaned up like any other failed one and the socket is closed.
async fn stop_when_share_closes<T>(
    core: &NexSendCore,
    step: impl std::future::Future<Output = CoreResult<T>>,
) -> CoreResult<T> {
    tokio::select! {
        biased;
        _ = wait_until_share_closed(core, true) => Err(CoreError::ActionUnavailable {
            message: "Browser sharing was stopped, paused or expired during the request."
                .to_string(),
        }),
        res = step => res,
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
    if approval.approved.is_none()
        && !stop_when_share_closes(core, async {
            Ok(core.wait_for_browser_upload_decision(&req_id).await)
        })
        .await?
    {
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
    mut web_permit: Option<OwnedSemaphorePermit>,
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

    let Some(canonical_host) = is_allowed_web_share_host(req.headers.get("host").map(String::as_str))
    else {
        return write_http_response(
            stream,
            421,
            "Misdirected Request",
            "application/json",
            br#"{"error":"Rejected untrusted Host header (DNS rebinding protection)."}"#,
            None,
        )
        .await;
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
            ("GET", p) if p.starts_with("/s/") => {
                let candidate = p.trim_start_matches("/s/").trim_end_matches('/');
                let slug_ok = snap.browser_share.status != BrowserShareStatus::Stopped
                    && !candidate.is_empty()
                    && !core.is_browser_share_expired(None, now)
                    && ct_eq(
                        candidate.as_bytes(),
                        snap.browser_share.share_slug.as_bytes(),
                    );
                if !slug_ok {
                    return write_http_response(
                        stream,
                        410,
                        "Gone",
                        "application/json",
                        br#"{"error":"This share capability link has expired or been rotated."}"#,
                        None,
                    )
                    .await;
                }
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
                    pin_required: snap.browser_share.pin_code.is_some(),
                    authenticated: false,
                    visitor_approved: false,
                    visitor_approval_pending: false,
                    visitor_declined: false,
                    expiry_mode: snap.browser_share.expiry_mode,
                    link_expired: expired,
                    locale_code: snap.settings.locale_code,
                    localized_bundle: Some(snap.localized_bundle),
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
        ("GET", p) if p.starts_with("/s/") => {
            let candidate = p.trim_start_matches("/s/").trim_end_matches('/');
            let slug_valid = !candidate.is_empty()
                && !core.is_browser_share_expired(None, now)
                && ct_eq(
                    candidate.as_bytes(),
                    snap.browser_share.share_slug.as_bytes(),
                );
            if !slug_valid {
                return write_http_response(
                    stream,
                    410,
                    "Gone",
                    "application/json",
                    br#"{"error":"This share capability link has expired or been rotated."}"#,
                    None,
                )
                .await;
            }
            // The slug only locates the portal. A session cookie is issued solely by
            // `authorize_visitor`, so a configured PIN still has to be presented and an
            // existing session keeps its identity (and its host approval) across reloads.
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
                pin_required: snap.browser_share.pin_code.is_some(),
                authenticated: auth.authenticated,
                visitor_approved,
                visitor_approval_pending,
                visitor_declined,
                expiry_mode: snap.browser_share.expiry_mode,
                link_expired: expired,
                locale_code: snap.settings.locale_code,
                localized_bundle: Some(snap.localized_bundle),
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
            if core.browser_visitor_access_decision(&auth.session_id) == Some(false) {
                return write_http_response(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Web Share access was declined by the host device."}"#,
                    None,
                )
                .await;
            }
            let Some(_sse_guard) = SseSlotGuard::try_acquire(core, peer_addr.ip()) else {
                return write_http_response(
                    stream,
                    429,
                    "Too Many Requests",
                    "application/json",
                    br#"{"error":"Too many open event streams from this address."}"#,
                    None,
                )
                .await;
            };
            // Release the general HTTP request semaphore permit so long-lived SSE streams
            // can never starve regular portal HTTP requests.
            drop(web_permit.take());
            serve_sse_events(stream, core, &auth.session_id, set_cookie_hdr).await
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
            make_zip_names_unique(&mut sources);
            let estimated_bytes = estimate_zip_bytes(&sources).await;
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
            let estimated_bytes = if is_zip {
                if !Path::new(&item.local_path).exists() {
                    return write_http_response(
                        stream,
                        404,
                        "Not Found",
                        "application/json",
                        br#"{"error":"Shared folder is no longer available on the host device."}"#,
                        None,
                    )
                    .await;
                }
                let mut sources = Vec::new();
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
                estimate_zip_bytes(&sources).await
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
            } else {
                item.size_bytes
            };
            let json = serde_json::json!({
                "ok": true,
                "is_zip": is_zip,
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

            let range_hdr = req.headers.get("range").map(String::as_str);
            let cookie_sid = auth.from_cookie.then_some(auth.session_id.as_str());
            let reserved_ids = match core.try_reserve_browser_download_for_session(
                Some(&item_id),
                cookie_sid,
                range_hdr.is_some(),
                now,
            ) {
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
                if !Path::new(&item.local_path).exists() {
                    core.release_browser_download_reservation(&reserved_ids);
                    return write_http_response(
                        stream,
                        404,
                        "Not Found",
                        "application/json",
                        br#"{"error":"Shared folder is no longer available on the host device."}"#,
                        None,
                    )
                    .await;
                }
                let mut sources = Vec::new();
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
                let safe_zip_name = sanitize_content_disposition_filename(&format!(
                    "{}.zip",
                    item.display_name
                ));
                let disposition = build_content_disposition_attachment(&safe_zip_name);
                let progress = browser_download(
                    peer_addr,
                    &item.display_name,
                    zip_sources_len(&sources).await,
                );
                let upload_limiter =
                    metered_download_limiter(core, BrowserTransferMeter::start(core, progress));
                if let Err(e) = stop_when_share_closes(
                    core,
                    stream_zip64_chunked_response(
                        stream,
                        &sources,
                        &disposition,
                        set_cookie_hdr,
                        &upload_limiter,
                    ),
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
                return Ok(());
            }

            let safe_disp_name = sanitize_content_disposition_filename(&item.display_name);
            let disposition = build_content_disposition_attachment(&safe_disp_name);
            let file_len = fs::metadata(&item.local_path).await.map_or(0, |m| m.len());
            // A resumed or partial download starts inside the file.
            let first_byte = match parse_http_range_header(range_hdr, file_len) {
                Ok(Some((start, _))) => start,
                _ => 0,
            };
            let meter = BrowserTransferMeter::start_part(
                core,
                format!("{}/{item_id}/{file_len}", peer_addr.ip()),
                browser_download(peer_addr, &item.display_name, file_len),
                first_byte,
            );
            let upload_limiter = metered_download_limiter(core, meter);
            if let Err(e) = stop_when_share_closes(
                core,
                stream_disk_file_range_response(
                    stream,
                    range_hdr,
                    Path::new(&item.local_path),
                    &item.mime_type,
                    &disposition,
                    set_cookie_hdr,
                    &upload_limiter,
                ),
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
            let cookie_sid = auth.from_cookie.then_some(auth.session_id.as_str());
            let reserved_ids = match core.try_reserve_browser_download_for_session(
                None,
                cookie_sid,
                false,
                now,
            ) {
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

            // In one-time mode only the items this request just reserved may be archived;
            // items another visitor already consumed must not be served a second time.
            let mut sources = Vec::new();
            for item in snap
                .browser_share
                .shared_items
                .iter()
                .filter(|item| !is_one_time || reserved_ids.contains(&item.item_id))
            {
                collect_zip_sources(Path::new(&item.local_path), &item.display_name, &mut sources)
                    .await;
            }
            make_zip_names_unique(&mut sources);
            let progress = browser_download(
                peer_addr,
                "NexSend_Shared_Items.zip",
                zip_sources_len(&sources).await,
            );
            let upload_limiter =
                metered_download_limiter(core, BrowserTransferMeter::start(core, progress));
            if let Err(e) = stop_when_share_closes(
                core,
                stream_zip64_chunked_response(
                    stream,
                    &sources,
                    "attachment; filename=\"NexSend_Shared_Items.zip\"",
                    set_cookie_hdr,
                    &upload_limiter,
                ),
            )
            .await
            {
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

        ("POST", "/api/v1/prepare-upload") => {
            if !validate_same_origin_post(&req.headers, &canonical_host) {
                return write_http_response(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Cross-origin preflight request rejected (CSRF protection)."}"#,
                    None,
                )
                .await;
            }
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
            if req.content_length > MAX_PREPARE_UPLOAD_JSON_BYTES {
                return write_http_response(
                    stream,
                    413,
                    "Payload Too Large",
                    "application/json",
                    br#"{"error":"Prepare-upload manifest exceeds 256 KiB limit"}"#,
                    None,
                )
                .await;
            }

            let raw_body =
                read_bounded_body(stream, &req.initial_body, req.content_length as usize).await?;
            let Ok(parsed) = serde_json::from_slice::<PrepareUploadRequest>(&raw_body) else {
                return write_http_response(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Invalid prepare-upload JSON payload"}"#,
                    None,
                )
                .await;
            };
            if parsed.files.is_empty() || parsed.files.len() > MAX_PREPARE_UPLOAD_FILES {
                return write_http_response(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"error":"Upload batch must contain between 1 and 4096 files"}"#,
                    None,
                )
                .await;
            }

            let mut raw_names = Vec::with_capacity(parsed.files.len());
            let mut approved_files: HashMap<String, Vec<u64>> = HashMap::new();
            let mut sum_bytes = 0u64;
            let mut first_clean_name = String::new();
            for (idx, f) in parsed.files.iter().enumerate() {
                if f.size > MAX_UPLOAD_BYTES {
                    return write_http_response(
                        stream,
                        413,
                        "Payload Too Large",
                        "application/json",
                        br#"{"error":"A file in the batch exceeds maximum allowed size"}"#,
                        None,
                    )
                    .await;
                }
                let Ok(clean) = sanitize_relative_path(&f.name) else {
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
                if idx == 0 {
                    first_clean_name = clean.clone();
                }
                approved_files.entry(clean).or_default().push(f.size);
                raw_names.push(f.name.clone());
                sum_bytes = sum_bytes.saturating_add(f.size);
            }
            let effective_total = sum_bytes.max(parsed.total_bytes);

            let visitor_label = format!("Browser ({})", peer_addr.ip());
            let mime_hint = guess_mime_type(&first_clean_name);
            let target_dir = core.resolve_save_dir(save_dir, &mime_hint, &visitor_label);
            ensure_no_symlink_within_root(save_dir, &target_dir).await?;
            fs::create_dir_all(&target_dir)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

            if core
                .verify_sufficient_storage(&target_dir, effective_total)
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

            if snap.browser_share.require_upload_approval {
                let req_id = format!("web-batch-{now}-{}", rand::random::<u16>());
                let approval = core.check_or_request_browser_upload_batch(
                    &req_id,
                    &visitor_label,
                    &auth.session_id,
                    raw_names,
                    effective_total,
                    now,
                )?;
                if approval.approved.is_none()
                    && !stop_when_share_closes(core, async {
                        Ok(core.wait_for_browser_upload_decision(&req_id).await)
                    })
                    .await?
                {
                    return write_http_response_with_cookie(
                        stream,
                        403,
                        "Forbidden",
                        "application/json",
                        br#"{"approved":false,"error":"Upload declined by host."}"#,
                        None,
                        set_cookie_hdr,
                    )
                    .await;
                }
            }

            let upload_token = if snap.browser_share.require_upload_approval {
                issue_batch_upload_token(
                    &auth.session_id,
                    &snap.browser_share.share_slug,
                    approved_files,
                    now,
                )
            } else {
                // Nothing was approved, so nothing is recorded. Each upload is judged by the
                // approval setting in force when it arrives.
                new_batch_upload_token(
                    &auth.session_id,
                    now.saturating_add(BATCH_UPLOAD_TOKEN_TTL_MS),
                )
            };
            let resp = PrepareUploadResponse {
                approved: true,
                upload_token,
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

        ("POST", "/api/v1/upload") => {
            if !validate_same_origin_post(&req.headers, &canonical_host) {
                return write_http_response(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Cross-origin upload request rejected (CSRF protection)."}"#,
                    None,
                )
                .await;
            }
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

            let token_verdict = match req.headers.get("x-nexsend-upload-token") {
                Some(tok) => check_batch_upload_token(
                    tok,
                    &auth.session_id,
                    &snap.browser_share.share_slug,
                    &clean_rel,
                    req.content_length,
                    now,
                ),
                None => BatchTokenVerdict::NoApproval,
            };
            if matches!(token_verdict, BatchTokenVerdict::NotCovered) {
                return write_http_response_with_cookie(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"This upload does not match the batch approved by the host."}"#,
                    None,
                    set_cookie_hdr,
                )
                .await;
            }

            if !matches!(token_verdict, BatchTokenVerdict::Approved)
                && !await_visitor_approval(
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

            let (safe_name, final_path) =
                reserve_nested_destination(&target_dir, &clean_rel).await?;
            let mut dest_guard = TempFileGuard::new(final_path.clone());

            let part_path = final_path.with_extension(format!(
                "nexsend.part.{}",
                rand::random::<u32>()
            ));
            let mut part_guard = TempFileGuard::new(part_path.clone());
            let core_lim = core.clone();
            let batch = req
                .headers
                .get("x-nexsend-batch")
                .and_then(|h| BatchPosition::parse(h, req.content_length));
            let meter = BrowserTransferMeter::start(
                core,
                BrowserTransferProgress {
                    transfer_id: match batch {
                        Some(b) => {
                            format!("web-up-{}-{}-{}", peer_addr.ip(), b.count, b.bytes_total)
                        }
                        None => format!("web-up-{now}-{}", rand::random::<u32>()),
                    },
                    visitor_label: visitor_label.clone(),
                    direction: TransferDirection::Receiving,
                    file_name: safe_name.clone(),
                    file_index: batch.map_or(1, |b| b.index),
                    file_count: batch.map_or(1, |b| b.count),
                    bytes_transferred: batch.map_or(0, |b| b.bytes_before),
                    total_bytes: batch.map_or(req.content_length, |b| b.bytes_total),
                    bytes_per_sec: 0,
                    finished: false,
                },
            );
            let download_limiter =
                AsyncBandwidthLimiter::new(move || core_lim.max_download_bytes_per_sec())
                    .with_observer(move |bytes| meter.add(bytes));
            let (written, digest) = stop_when_share_closes(
                core,
                stream_body_to_file(
                    stream,
                    &req.initial_body,
                    req.content_length,
                    &part_path,
                    &download_limiter,
                ),
            )
            .await?;

            fs::rename(&part_path, &final_path)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            let _ = part_guard.take();
            let _ = dest_guard.take();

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
            if !validate_same_origin_post(&req.headers, &canonical_host) {
                return write_http_response(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"error":"Cross-origin text request rejected (CSRF protection)."}"#,
                    None,
                )
                .await;
            }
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

            let body = stop_when_share_closes(
                core,
                read_bounded_body(stream, &req.initial_body, req.content_length as usize),
            )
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
            let (note_name, note_path) =
                reserve_nested_destination(&target_dir, &base_note_name).await?;
            let mut dest_guard = TempFileGuard::new(note_path.clone());
            let part_path = note_path.with_extension(format!(
                "nexsend.part.{}",
                rand::random::<u32>()
            ));
            let mut part_guard = TempFileGuard::new(part_path.clone());
            let saved_path_str = if fs::write(&part_path, snippet.as_bytes()).await.is_ok()
                && fs::rename(&part_path, &note_path).await.is_ok()
            {
                let _ = part_guard.take();
                let _ = dest_guard.take();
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

    let mut headers: HashMap<String, String> = HashMap::new();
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
            if key == "cookie" {
                headers
                    .entry(key)
                    .and_modify(|existing: &mut String| {
                        existing.push_str("; ");
                        existing.push_str(&val);
                    })
                    .or_insert(val);
            } else {
                headers.insert(key, val);
            }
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

/// Progress of a browser download of `total_bytes` that has not started yet.
fn browser_download(
    peer_addr: SocketAddr,
    file_name: &str,
    total_bytes: u64,
) -> BrowserTransferProgress {
    BrowserTransferProgress {
        transfer_id: format!("web-down-{}-{}", now_unix_ms(), rand::random::<u32>()),
        visitor_label: format!("Browser ({})", peer_addr.ip()),
        direction: TransferDirection::Sending,
        file_name: file_name.to_string(),
        file_index: 1,
        file_count: 1,
        bytes_transferred: 0,
        total_bytes,
        bytes_per_sec: 0,
        finished: false,
    }
}

/// Upload-capped limiter for one browser download that also reports its progress to the host.
/// The stream counts as ended when the limiter is dropped.
fn metered_download_limiter(
    core: &NexSendCore,
    meter: std::sync::Arc<BrowserTransferMeter>,
) -> AsyncBandwidthLimiter {
    let core_lim = core.clone();
    AsyncBandwidthLimiter::new(move || core_lim.max_upload_bytes_per_sec())
        .with_observer(move |bytes| meter.add(bytes))
}

/// Combined size of the files that go into a ZIP download.
async fn zip_sources_len(sources: &[(String, PathBuf)]) -> u64 {
    let mut total = 0u64;
    for (_, path) in sources {
        total = total.saturating_add(fs::metadata(path).await.map_or(0, |m| m.len()));
    }
    total
}

async fn stream_body_to_file(
    stream: &mut TcpStream,
    initial_body: &[u8],
    content_length: u64,
    dest_path: &Path,
    limiter: &AsyncBandwidthLimiter,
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
        limiter.consume(take as u64).await;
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
        limiter.consume(n as u64).await;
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
    session_id: &str,
    set_cookie: Option<&str>,
) -> CoreResult<()> {
    let mut header = String::from(
        "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream; charset=utf-8\r\nCache-Control: no-cache\r\nConnection: keep-alive\r\nX-Accel-Buffering: no\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n",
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

    let mut last_decision = core.browser_visitor_access_decision(session_id);
    let mut ev_rx = core.subscribe_events();
    let mut keepalive = tokio::time::interval(Duration::from_secs(15));
    keepalive.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    keepalive.tick().await;

    // The stream carries no shared content, so a link that merely ran out leaves it open:
    // the portal page itself stays reachable then, too.
    let share_closed = wait_until_share_closed(core, false);
    tokio::pin!(share_closed);

    loop {
        tokio::select! {
            _ = &mut share_closed => {
                // Let an approved page re-read the portal state before the stream goes away.
                if last_decision == Some(true) {
                    let _ = tokio::time::timeout(SSE_CLOSE_NOTICE_TIMEOUT, async {
                        stream
                            .write_all(b"event: refresh\ndata: {\"updated\":true}\n\n")
                            .await?;
                        stream.flush().await
                    })
                    .await;
                }
                break;
            }
            _ = keepalive.tick() => {
                if core.browser_visitor_access_decision(session_id) == Some(false) {
                    break;
                }
                if stream.write_all(b": keepalive\n\n").await.is_err() {
                    break;
                }
            }
            ev = ev_rx.recv() => {
                match ev {
                    Ok(CoreEvent::BrowserShareUpdated { .. } | CoreEvent::SettingsUpdated { .. })
                    | Err(tokio::sync::broadcast::error::RecvError::Lagged(_)) => {
                        let current_decision = core.browser_visitor_access_decision(session_id);
                        let is_approved = current_decision == Some(true);
                        let decision_changed = current_decision != last_decision;
                        last_decision = current_decision;

                        // Do not leak shared-item update timing to unapproved sessions; only notify
                        // pending visitors when their own approval decision changes.
                        if !is_approved && !decision_changed {
                            continue;
                        }

                        let payload = b"event: refresh\ndata: {\"updated\":true}\n\n";
                        if stream.write_all(payload).await.is_err() {
                            break;
                        }
                        let _ = stream.flush().await;
                        if current_decision == Some(false) {
                            break;
                        }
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
        "HTTP/1.1 {status_code} {status_text}\r\nContent-Type: {content_type}\r\nContent-Length: {content_length}\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n"
    );
    if content_type.starts_with("text/html") {
        header.push_str("Content-Security-Policy: default-src 'self'; img-src 'self' data: blob:; font-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'\r\n");
    }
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

struct SseSlotGuard {
    core: NexSendCore,
    ip: IpAddr,
}

impl SseSlotGuard {
    fn try_acquire(core: &NexSendCore, ip: IpAddr) -> Option<Self> {
        if core.try_acquire_sse_slot(ip, MAX_CONCURRENT_SSE_STREAMS, MAX_SSE_STREAMS_PER_IP) {
            Some(Self {
                core: core.clone(),
                ip,
            })
        } else {
            None
        }
    }
}

impl Drop for SseSlotGuard {
    fn drop(&mut self) {
        self.core.release_sse_slot(self.ip);
    }
}

fn normalize_authority_default_http_port(raw_authority: &str) -> String {
    let lower = raw_authority.trim().to_ascii_lowercase();
    if let Some(stripped) = lower.strip_suffix(":80") {
        // Keep IPv6 hextets intact (`[::1]:80` -> `[::1]`, `localhost:80` -> `localhost`)
        if stripped.ends_with(']') || !stripped.contains(':') {
            return stripped.to_string();
        }
    }
    lower
}

/// Validates the HTTP `Host` header against DNS rebinding attacks: only `localhost`, mDNS `.local`,
/// or literal IPv4/IPv6 addresses are accepted.
fn is_allowed_web_share_host(host_hdr: Option<&str>) -> Option<String> {
    let raw = host_hdr?.trim();
    if raw.is_empty() || raw.len() > 255 || raw.chars().any(|c| c.is_whitespace() || c.is_control()) {
        return None;
    }
    let host_only = if raw.starts_with('[') {
        let end_bracket = raw.find(']')?;
        let after = &raw[end_bracket + 1..];
        if !after.is_empty() {
            let port_s = after.strip_prefix(':')?;
            let port = port_s.parse::<u16>().ok()?;
            if port == 0 {
                return None;
            }
        }
        &raw[1..end_bracket]
    } else if let Some((h, port_s)) = raw.rsplit_once(':') {
        if h.contains(':') {
            return None;
        }
        let port = port_s.parse::<u16>().ok()?;
        if port == 0 {
            return None;
        }
        h
    } else {
        raw
    };

    let allowed = host_only.eq_ignore_ascii_case("localhost")
        || host_only.parse::<IpAddr>().is_ok()
        || (host_only.to_ascii_lowercase().ends_with(".local")
            && host_only.len() > 6
            && host_only[..host_only.len() - 6]
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-'));

    if allowed {
        Some(normalize_authority_default_http_port(raw))
    } else {
        None
    }
}

fn extract_http_origin_authority(raw_url: &str) -> Option<String> {
    let trimmed = raw_url.trim();
    let rest = trimmed
        .strip_prefix("http://")
        .or_else(|| trimmed.strip_prefix("HTTP://"))
        .or_else(|| trimmed.strip_prefix("https://"))
        .or_else(|| trimmed.strip_prefix("HTTPS://"))?;
    let authority = rest.split(&['/', '?', '#'][..]).next()?;
    if authority.is_empty() {
        return None;
    }
    Some(normalize_authority_default_http_port(authority))
}

/// Blocks cross-site and cross-port browser CSRF on state-mutating `POST` routes.
fn validate_same_origin_post(headers: &HashMap<String, String>, canonical_host: &str) -> bool {
    if let Some(sec_site) = headers.get("sec-fetch-site") {
        let s = sec_site.trim();
        if !s.eq_ignore_ascii_case("same-origin") && !s.eq_ignore_ascii_case("none") {
            return false;
        }
    }
    if let Some(origin) = headers.get("origin") {
        if origin.trim().eq_ignore_ascii_case("null") {
            return false;
        }
        let Some(origin_auth) = extract_http_origin_authority(origin) else {
            return false;
        };
        return origin_auth == canonical_host;
    }
    if let Some(referer) = headers.get("referer") {
        let Some(ref_auth) = extract_http_origin_authority(referer) else {
            return false;
        };
        return ref_auth == canonical_host;
    }
    // Cookie-authenticated browser POSTs (without an explicit X-NexSend-Pin header) must present
    // either same-origin metadata above or the custom `X-NexSend-Requested-With: nexsend-web` header,
    // which cross-site HTML `<form>` or `no-cors` fetch requests cannot forge.
    if headers.contains_key("cookie") && !headers.contains_key("x-nexsend-pin") {
        let has_same_origin_fetch = headers
            .get("sec-fetch-site")
            .is_some_and(|s| s.trim().eq_ignore_ascii_case("same-origin"));
        let has_xhr_token = headers
            .get("x-nexsend-requested-with")
            .is_some_and(|v| v.trim().eq_ignore_ascii_case("nexsend-web"));
        return has_same_origin_fetch || has_xhr_token;
    }
    true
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
            from_cookie: true,
        });
    }

    let candidate_pin = req.headers.get("x-nexsend-pin").map(String::as_str);

    if configured_pin.is_none() {
        let (session_id, cookie) = issue_session_cookie(peer_ip, &pin_ctx, now_ms);
        return Ok(AuthDecision {
            authenticated: true,
            session_id,
            set_cookie: Some(cookie),
            from_cookie: false,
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
                from_cookie: false,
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
        from_cookie: false,
    })
}

/// A batch the host approved, held until its files are uploaded or it expires.
struct BatchUploadTokenEntry {
    session_id: String,
    /// Capability slug of the share session the approval was given in. Stopping the share
    /// replaces the slug, which withdraws the approval.
    share_slug: String,
    /// Approved files not uploaded yet: sanitized relative name -> approved sizes, one per
    /// manifest entry, so a name listed twice may be uploaded twice.
    pending_files: HashMap<String, Vec<u64>>,
    expires_ms: u64,
}

/// What a presented batch upload token says about one upload.
enum BatchTokenVerdict {
    /// The file is part of the approved batch and has not been uploaded yet.
    Approved,
    /// The token is live but does not cover this name with this size.
    NotCovered,
    /// Not a live token of this visitor and share session: the upload needs its own approval.
    NoApproval,
}

fn batch_upload_tokens() -> &'static Mutex<HashMap<String, BatchUploadTokenEntry>> {
    static TOKENS: OnceLock<Mutex<HashMap<String, BatchUploadTokenEntry>>> = OnceLock::new();
    TOKENS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn new_batch_upload_token(session_id: &str, expires_ms: u64) -> String {
    let mut nonce = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut nonce);
    let nonce_hex = hex::encode(nonce);
    let mac = hmac_sha256(
        web_share_hmac_key(),
        format!("batch|{session_id}|{expires_ms}|{nonce_hex}").as_bytes(),
    );
    format!("{nonce_hex}.{}", hex::encode(&mac[..16]))
}

/// Records a host-approved batch and returns the token that lets `session_id` upload exactly
/// `approved_files` (sanitized relative name -> approved sizes) during this share session.
fn issue_batch_upload_token(
    session_id: &str,
    share_slug: &str,
    approved_files: HashMap<String, Vec<u64>>,
    now_ms: u64,
) -> String {
    let expires_ms = now_ms.saturating_add(BATCH_UPLOAD_TOKEN_TTL_MS);
    let token = new_batch_upload_token(session_id, expires_ms);

    let mut guard = batch_upload_tokens()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    // An entry holds a whole manifest, so one visitor may keep only a few of them.
    let mut session_tokens: Vec<(u64, String)> = guard
        .iter()
        .filter(|(_, v)| v.session_id == session_id)
        .map(|(k, v)| (v.expires_ms, k.clone()))
        .collect();
    if session_tokens.len() >= MAX_BATCH_UPLOAD_TOKENS_PER_SESSION {
        session_tokens.sort();
        let surplus = session_tokens.len() + 1 - MAX_BATCH_UPLOAD_TOKENS_PER_SESSION;
        for (_, oldest) in session_tokens.into_iter().take(surplus) {
            guard.remove(&oldest);
        }
    }
    if guard.len() >= 1024 {
        guard.retain(|_, v| now_ms < v.expires_ms);
        if guard.len() >= 1024 {
            if let Some(evict) = guard.keys().next().cloned() {
                guard.remove(&evict);
            }
        }
    }
    guard.insert(
        token.clone(),
        BatchUploadTokenEntry {
            session_id: session_id.to_string(),
            share_slug: share_slug.to_string(),
            pending_files: approved_files,
            expires_ms,
        },
    );
    token
}

/// Checks one upload against the batch recorded for `raw_token`. An approved file is taken
/// off the batch, so each manifest entry admits a single upload of exactly its declared size
/// (the portal page declares the byte length it then sends). The uploads under one token can
/// therefore never add up to more than the total the host was shown.
fn check_batch_upload_token(
    raw_token: &str,
    session_id: &str,
    share_slug: &str,
    clean_name: &str,
    file_size: u64,
    now_ms: u64,
) -> BatchTokenVerdict {
    let trimmed = raw_token.trim();
    if trimmed.is_empty() || trimmed.len() > 128 {
        return BatchTokenVerdict::NoApproval;
    }
    let mut guard = batch_upload_tokens()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    let Some(entry) = guard.get_mut(trimmed) else {
        return BatchTokenVerdict::NoApproval;
    };
    if entry.session_id != session_id {
        return BatchTokenVerdict::NoApproval;
    }
    if now_ms >= entry.expires_ms || entry.share_slug != share_slug {
        guard.remove(trimmed);
        return BatchTokenVerdict::NoApproval;
    }
    let Some((nonce_hex, mac_hex)) = trimmed.split_once('.') else {
        return BatchTokenVerdict::NoApproval;
    };
    let expected = hmac_sha256(
        web_share_hmac_key(),
        format!("batch|{session_id}|{}|{nonce_hex}", entry.expires_ms).as_bytes(),
    );
    let expected_hex = hex::encode(&expected[..16]);
    if !ct_eq(mac_hex.as_bytes(), expected_hex.as_bytes()) {
        return BatchTokenVerdict::NoApproval;
    }

    let Some(sizes) = entry.pending_files.get_mut(clean_name) else {
        return BatchTokenVerdict::NotCovered;
    };
    let Some(pos) = sizes.iter().position(|&approved| approved == file_size) else {
        return BatchTokenVerdict::NotCovered;
    };
    sizes.swap_remove(pos);
    if sizes.is_empty() {
        entry.pending_files.remove(clean_name);
    }
    if entry.pending_files.is_empty() {
        guard.remove(trimmed);
    }
    BatchTokenVerdict::Approved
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

/// Formats an RFC 6266 / RFC 5987 `Content-Disposition: attachment` value preserving exact UTF-8 filenames
/// alongside a quoted ASCII fallback (`filename="..."; filename*=UTF-8''...`).
pub(crate) fn build_content_disposition_attachment(name: &str) -> String {
    let clean_name = sanitize_content_disposition_filename(name);
    let ascii_fallback: String = clean_name
        .chars()
        .map(|c| {
            if c.is_ascii() && !c.is_control() && c != '"' && c != '\\' && c != ';' {
                c
            } else {
                '_'
            }
        })
        .collect();
    let ascii_fallback = if ascii_fallback.trim().is_empty() {
        "download.bin".to_string()
    } else {
        ascii_fallback
    };

    let mut encoded_utf8 = String::with_capacity(clean_name.len());
    for &b in clean_name.as_bytes() {
        let is_attr_char = b.is_ascii_alphanumeric()
            || matches!(
                b,
                b'!' | b'#' | b'$' | b'&' | b'+' | b'-' | b'.' | b'^' | b'_' | b'`' | b'|' | b'~'
            );
        if is_attr_char {
            encoded_utf8.push(b as char);
        } else {
            encoded_utf8.push_str(&format!("%{b:02X}"));
        }
    }
    format!("attachment; filename=\"{ascii_fallback}\"; filename*=UTF-8''{encoded_utf8}")
}

/// Flushes HTTP/1.1 `200 OK` (`Transfer-Encoding: chunked`) headers immediately in `< 10 ms`
/// and streams an uncompressed ZIP64 `STORE` archive directly to `stream` with 0 temp disk usage.
async fn stream_zip64_chunked_response(
    stream: &mut TcpStream,
    sources: &[(String, PathBuf)],
    disposition: &str,
    set_cookie: Option<&str>,
    limiter: &AsyncBandwidthLimiter,
) -> CoreResult<()> {
    let mut header = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nTransfer-Encoding: chunked\r\nConnection: close\r\nCache-Control: no-store\r\nContent-Disposition: {disposition}\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nReferrer-Policy: no-referrer\r\n"
    );
    if let Some(cookie) = set_cookie {
        header.push_str(&format!("Set-Cookie: {cookie}\r\n"));
    }
    header.push_str("\r\n");

    tokio::time::timeout(HTTP_IO_TIMEOUT, async {
        stream.write_all(header.as_bytes()).await?;
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::IoError {
        message: "Timed out writing chunked ZIP HTTP headers".to_string(),
    })?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let mut chunked = AsyncChunkedAdapter::new(stream);
    stream_store_zip64(&mut chunked, sources, Some(limiter)).await?;
    chunked.finish(HTTP_IO_TIMEOUT).await
}

async fn reserve_nested_destination(
    base_dir: &Path,
    clean_rel: &str,
) -> CoreResult<(String, PathBuf)> {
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
    ensure_no_symlink_within_root(base_dir, &check_dir).await?;
    fs::create_dir_all(&check_dir)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    let mut existing = BTreeSet::new();
    if let Ok(mut rd) = fs::read_dir(&check_dir).await {
        while let Ok(Some(entry)) = rd.next_entry().await {
            existing.insert(entry.file_name().to_string_lossy().to_string());
        }
    }
    let reserved_path =
        reserve_unique_destination_file(base_dir, &check_dir, &file_name, &mut existing).await?;
    let resolved_name = reserved_path
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or(file_name);
    let rel_saved = match parent_rel {
        Some(p) => format!("{}/{resolved_name}", p.to_string_lossy().replace('\\', "/")),
        None => resolved_name,
    };
    Ok((rel_saved, reserved_path))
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
    limiter: &AsyncBandwidthLimiter,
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
        limiter.consume(n as u64).await;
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

#[cfg(test)]
mod tests {
    use crate::browser_progress::BrowserTransferProgress;
    use crate::transfer::TransferDirection;
    use super::{
        build_content_disposition_attachment, now_unix_ms, serve_http_stream,
        BrowserShareHttpServer,
    };
    use crate::boundary::{CoreCommand, CoreEvent};
    use crate::engine::NexSendCore;
    use crate::identity::{DeviceFormFactor, DevicePlatform};
    use crate::settings::AppSettings;
    use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
    use std::net::SocketAddr;
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;
    use std::time::Duration;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpStream;

    /// How long a test waits for the portal to react. Far below the time the throttled
    /// transfers below would need to finish on their own.
    const REACTION_LIMIT: Duration = Duration::from_secs(8);

    fn temp_root(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "nexsend_ws_{tag}_{}_{}",
            std::process::id(),
            rand::random::<u32>()
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn open_portal_settings() -> AppSettings {
        AppSettings {
            browser_share_require_upload_approval: false,
            browser_share_require_visitor_approval: false,
            ..AppSettings::default()
        }
    }

    fn running_core(settings: AppSettings) -> NexSendCore {
        let core = NexSendCore::new(
            settings,
            DeviceFormFactor::Desktop,
            DevicePlatform::Windows,
            "127.0.0.1",
            None,
        );
        set_status(&core, BrowserShareStatus::Running);
        core
    }

    fn set_status(core: &NexSendCore, status: BrowserShareStatus) {
        core.dispatch(CoreCommand::SetBrowserShareStatus { status }, now_unix_ms())
            .unwrap();
    }

    /// Serves the portal the way the runtime does: one detached task per connection.
    async fn spawn_portal(
        core: &NexSendCore,
        save_dir: &Path,
    ) -> (SocketAddr, tokio::task::JoinHandle<()>) {
        let server =
            BrowserShareHttpServer::bind("127.0.0.1:0".parse().unwrap(), save_dir.to_path_buf())
                .await
                .unwrap();
        let addr = server.local_addr().unwrap();
        let core = core.clone();
        let accept_loop = tokio::spawn(async move {
            while let Ok((stream, peer_addr, dir)) = server.accept_connection().await {
                let core = core.clone();
                tokio::spawn(async move {
                    let _ = serve_http_stream(stream, peer_addr, core, dir).await;
                });
            }
        });
        (addr, accept_loop)
    }

    /// Reads up to the end of the response headers. Returns the header text and any body
    /// bytes that arrived with it.
    async fn read_response_head(stream: &mut TcpStream) -> (String, Vec<u8>) {
        let mut got = Vec::new();
        let mut buf = [0u8; 4096];
        loop {
            let n = tokio::time::timeout(REACTION_LIMIT, stream.read(&mut buf))
                .await
                .expect("timed out waiting for response headers")
                .unwrap();
            assert!(n > 0, "connection closed before response headers");
            got.extend_from_slice(&buf[..n]);
            if let Some(end) = got.windows(4).position(|w| w == b"\r\n\r\n") {
                let body = got[end + 4..].to_vec();
                return (String::from_utf8_lossy(&got[..end]).to_string(), body);
            }
        }
    }

    /// Reads until the server closes or resets the connection. `None` means the connection
    /// was still open after `REACTION_LIMIT`.
    async fn read_until_closed(stream: &mut TcpStream) -> Option<Vec<u8>> {
        let deadline = tokio::time::Instant::now() + REACTION_LIMIT;
        let mut got = Vec::new();
        let mut buf = vec![0u8; 64 * 1024];
        loop {
            match tokio::time::timeout_at(deadline, stream.read(&mut buf)).await {
                Err(_) => return None,
                Ok(Ok(0)) | Ok(Err(_)) => return Some(got),
                Ok(Ok(n)) => got.extend_from_slice(&buf[..n]),
            }
        }
    }

    /// Sends one request and returns the whole response.
    async fn roundtrip(addr: SocketAddr, request: String) -> String {
        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream.write_all(request.as_bytes()).await.unwrap();
        let resp = read_until_closed(&mut stream)
            .await
            .expect("timed out waiting for the response");
        String::from_utf8_lossy(&resp).to_string()
    }

    fn files_under(dir: &Path) -> Vec<PathBuf> {
        let mut found = Vec::new();
        let Ok(entries) = std::fs::read_dir(dir) else {
            return found;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                found.extend(files_under(&path));
            } else {
                found.push(path);
            }
        }
        found
    }

    /// Polls `files_under(dir)` until `done` accepts it or `REACTION_LIMIT` passes.
    async fn wait_for_files(dir: &Path, done: impl Fn(&[PathBuf]) -> bool) -> Vec<PathBuf> {
        let deadline = tokio::time::Instant::now() + REACTION_LIMIT;
        loop {
            let files = files_under(dir);
            if done(&files) || tokio::time::Instant::now() >= deadline {
                return files;
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
    }

    #[derive(Clone, Copy, Debug)]
    enum Closing {
        Stop,
        Pause,
        LinkTimesOut,
    }

    const SLOW_DOWNLOAD_LEN: usize = 4 * 1024 * 1024;

    /// Starts a download throttled to about a minute, closes the share, and expects the
    /// connection to end early. Returns the core and portal for follow-up checks.
    async fn start_download_then_close(
        closing: Closing,
        as_folder: bool,
        expiry_mode: &str,
    ) -> (NexSendCore, SocketAddr, tokio::task::JoinHandle<()>, PathBuf) {
        let root = temp_root("dl");
        let shared_dir = root.join("album");
        std::fs::create_dir_all(&shared_dir).unwrap();
        let shared_file = shared_dir.join("big.bin");
        std::fs::write(&shared_file, vec![7u8; SLOW_DOWNLOAD_LEN]).unwrap();

        let core = running_core(AppSettings {
            max_upload_bytes_per_sec: 64 * 1024,
            ..open_portal_settings()
        });
        let shared_path = if as_folder { &shared_dir } else { &shared_file };
        core.dispatch(
            CoreCommand::AddBrowserSharedItem {
                item: BrowserSharedItem {
                    item_id: "item-1".to_string(),
                    display_name: if as_folder { "album" } else { "big.bin" }.to_string(),
                    local_path: shared_path.display().to_string(),
                    size_bytes: SLOW_DOWNLOAD_LEN as u64,
                    mime_type: "application/octet-stream".to_string(),
                    is_folder: as_folder,
                },
            },
            now_unix_ms(),
        )
        .unwrap();
        // Backdating the start of a one-hour link leaves it 1.5 s to live.
        let link_started_ms = match closing {
            Closing::LinkTimesOut => now_unix_ms() - 3_600_000 + 1_500,
            _ => now_unix_ms(),
        };
        core.dispatch(
            CoreCommand::SetLargeFileLinkOptions {
                expiry: expiry_mode.to_string(),
                password_enabled: false,
                password: String::new(),
            },
            link_started_ms,
        )
        .unwrap();

        let (addr, portal) = spawn_portal(&core, &root).await;
        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream
            .write_all(b"GET /api/v1/download/item-1 HTTP/1.1\r\nHost: localhost\r\n\r\n")
            .await
            .unwrap();
        let (head, mut body) = read_response_head(&mut stream).await;
        assert!(head.starts_with("HTTP/1.1 200 OK"), "{closing:?}: {head}");

        match closing {
            Closing::Stop => set_status(&core, BrowserShareStatus::Stopped),
            Closing::Pause => set_status(&core, BrowserShareStatus::Paused),
            Closing::LinkTimesOut => {}
        }
        let rest = read_until_closed(&mut stream).await.unwrap_or_else(|| {
            panic!("{closing:?} (folder: {as_folder}): download kept streaming after the share closed")
        });
        body.extend_from_slice(&rest);
        assert!(
            body.len() < SLOW_DOWNLOAD_LEN,
            "{closing:?}: the whole file was delivered"
        );
        (core, addr, portal, root)
    }

    #[tokio::test]
    async fn in_flight_file_download_is_cut_on_stop_pause_and_link_timeout() {
        for closing in [Closing::Stop, Closing::Pause, Closing::LinkTimesOut] {
            let (_core, _addr, portal, root) =
                start_download_then_close(closing, false, "1h").await;
            portal.abort();
            let _ = std::fs::remove_dir_all(&root);
        }
    }

    #[tokio::test]
    async fn in_flight_folder_zip_download_is_cut_on_stop_and_pause() {
        for closing in [Closing::Stop, Closing::Pause] {
            let (_core, _addr, portal, root) =
                start_download_then_close(closing, true, "1h").await;
            portal.abort();
            let _ = std::fs::remove_dir_all(&root);
        }
    }

    /// A download cut by the host did not deliver the file, so a one-time link must still
    /// allow it afterwards, exactly as after any other failed stream.
    #[tokio::test]
    async fn cut_download_gives_back_its_one_time_slot() {
        let (core, addr, portal, root) =
            start_download_then_close(Closing::Pause, false, "one-time").await;
        set_status(&core, BrowserShareStatus::Running);

        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream
            .write_all(b"GET /api/v1/download/item-1 HTTP/1.1\r\nHost: localhost\r\n\r\n")
            .await
            .unwrap();
        let (head, _) = read_response_head(&mut stream).await;
        assert!(head.starts_with("HTTP/1.1 200 OK"), "{head}");

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn in_flight_upload_is_cut_and_leaves_no_file_on_stop_and_pause() {
        for status in [BrowserShareStatus::Stopped, BrowserShareStatus::Paused] {
            let root = temp_root("up");
            let core = running_core(open_portal_settings());
            let (addr, portal) = spawn_portal(&core, &root).await;

            // Announce 1 MiB but send only a quarter, so the upload stays in flight.
            let mut stream = TcpStream::connect(addr).await.unwrap();
            stream
                .write_all(
                    b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Filename: clip.bin\r\nContent-Length: 1048576\r\n\r\n",
                )
                .await
                .unwrap();
            stream.write_all(&vec![9u8; 256 * 1024]).await.unwrap();
            let in_progress = wait_for_files(&root, |files| !files.is_empty()).await;
            assert!(!in_progress.is_empty(), "upload never reached the disk");

            set_status(&core, status);
            let resp = read_until_closed(&mut stream)
                .await
                .unwrap_or_else(|| panic!("{status:?}: upload stayed open after the share closed"));
            assert!(
                !String::from_utf8_lossy(&resp).starts_with("HTTP/1.1 200"),
                "{status:?}: a cut upload must not be reported as saved"
            );
            let leftovers = wait_for_files(&root, |files| files.is_empty()).await;
            assert!(leftovers.is_empty(), "{status:?}: left behind {leftovers:?}");
            assert!(core.state_snapshot(now_unix_ms()).history.is_empty());

            portal.abort();
            let _ = std::fs::remove_dir_all(&root);
        }
    }

    /// Collects browser progress until a stream reports that it finished.
    async fn progress_until_finished(
        events: &mut tokio::sync::broadcast::Receiver<CoreEvent>,
    ) -> Vec<BrowserTransferProgress> {
        let mut seen = Vec::new();
        loop {
            let ev = tokio::time::timeout(REACTION_LIMIT, events.recv())
                .await
                .expect("the stream never reported its end")
                .unwrap();
            if let CoreEvent::BrowserTransferProgress { progress } = ev {
                let finished = progress.finished;
                seen.push(progress);
                if finished {
                    return seen;
                }
            }
        }
    }

    #[tokio::test]
    async fn upload_reports_progress_of_the_whole_batch() {
        let root = temp_root("up-progress");
        let core = running_core(open_portal_settings());
        let (addr, portal) = spawn_portal(&core, &root).await;
        let mut events = core.subscribe_events();

        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream
            .write_all(
                b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Filename: b.bin\r\nX-NexSend-Batch: 2/3/1000/5000\r\nContent-Length: 2000\r\n\r\n",
            )
            .await
            .unwrap();
        stream.write_all(&[9u8; 2000]).await.unwrap();
        let resp = read_until_closed(&mut stream).await.unwrap();
        assert!(String::from_utf8_lossy(&resp).starts_with("HTTP/1.1 200"));

        let seen = progress_until_finished(&mut events).await;
        assert!(!seen[0].finished && seen[0].bytes_transferred > 1000);
        let last = seen.last().unwrap();
        assert_eq!(last.direction, TransferDirection::Receiving);
        assert_eq!((last.file_index, last.file_count), (2, 3));
        assert_eq!((last.bytes_transferred, last.total_bytes), (3000, 5000));
        assert_eq!(last.file_name, "b.bin");
        assert!(seen.iter().all(|p| p.transfer_id == last.transfer_id));

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn cut_download_reports_progress_and_then_its_end() {
        for as_folder in [false, true] {
            let (core, addr, portal, root) =
                start_download_then_close(Closing::Pause, as_folder, "1h").await;
            let mut events = core.subscribe_events();
            set_status(&core, BrowserShareStatus::Running);

            let mut stream = TcpStream::connect(addr).await.unwrap();
            stream
                .write_all(b"GET /api/v1/download/item-1 HTTP/1.1\r\nHost: localhost\r\n\r\n")
                .await
                .unwrap();
            let _ = read_response_head(&mut stream).await;
            tokio::time::sleep(Duration::from_millis(600)).await;
            set_status(&core, BrowserShareStatus::Stopped);

            let seen = progress_until_finished(&mut events).await;
            let last = seen.last().unwrap();
            assert_eq!(last.direction, TransferDirection::Sending);
            assert_eq!(last.total_bytes, SLOW_DOWNLOAD_LEN as u64, "folder: {as_folder}");
            assert!(last.bytes_transferred > 0 && last.bytes_transferred < last.total_bytes);

            portal.abort();
            let _ = std::fs::remove_dir_all(&root);
        }
    }

    /// An upload still waiting for the host's answer when the share is paused must not be
    /// saved, even if the host then answers yes.
    #[tokio::test]
    async fn upload_awaiting_approval_is_dropped_when_share_pauses() {
        let root = temp_root("up_wait");
        let core = running_core(AppSettings {
            browser_share_require_upload_approval: true,
            ..open_portal_settings()
        });
        let (addr, portal) = spawn_portal(&core, &root).await;
        let mut events = core.subscribe_events();

        let mut stream = TcpStream::connect(addr).await.unwrap();
        stream
            .write_all(
                b"POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nX-NexSend-Filename: late.txt\r\nContent-Length: 5\r\n\r\nhello",
            )
            .await
            .unwrap();
        let request_id = tokio::time::timeout(REACTION_LIMIT, async {
            loop {
                if let Ok(CoreEvent::BrowserUploadApprovalRequested { request }) =
                    events.recv().await
                {
                    return request.request_id;
                }
            }
        })
        .await
        .expect("host was never asked to approve the upload");

        set_status(&core, BrowserShareStatus::Paused);
        let _ = core.dispatch(
            CoreCommand::RespondToBrowserUpload {
                request_id,
                approve: true,
                trust_session: false,
            },
            now_unix_ms(),
        );
        let resp = read_until_closed(&mut stream)
            .await
            .expect("upload stayed open after the share paused");
        assert!(!String::from_utf8_lossy(&resp).starts_with("HTTP/1.1 200"));
        tokio::time::sleep(Duration::from_millis(200)).await;
        assert!(files_under(&root).is_empty(), "{:?}", files_under(&root));

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[tokio::test]
    async fn event_stream_is_closed_on_stop_and_pause() {
        for status in [BrowserShareStatus::Stopped, BrowserShareStatus::Paused] {
            let root = temp_root("sse");
            let core = running_core(open_portal_settings());
            let (addr, portal) = spawn_portal(&core, &root).await;

            let mut stream = TcpStream::connect(addr).await.unwrap();
            stream
                .write_all(b"GET /api/v1/events HTTP/1.1\r\nHost: localhost\r\n\r\n")
                .await
                .unwrap();
            let (head, mut body) = read_response_head(&mut stream).await;
            assert!(head.starts_with("HTTP/1.1 200 OK"), "{head}");

            set_status(&core, status);
            let rest = read_until_closed(&mut stream)
                .await
                .unwrap_or_else(|| panic!("{status:?}: event stream stayed open"));
            body.extend_from_slice(&rest);
            // The page is told to re-read the portal state before the stream goes away.
            let text = String::from_utf8_lossy(&body);
            assert!(
                text.matches("event: refresh").count() >= 2,
                "{status:?}: {text}"
            );

            portal.abort();
            let _ = std::fs::remove_dir_all(&root);
        }
    }

    /// Fetches the portal info to obtain the session cookie (`nexsend_sid=...`).
    async fn open_session(addr: SocketAddr) -> String {
        let resp = roundtrip(
            addr,
            "GET /api/v1/info HTTP/1.1\r\nHost: localhost\r\n\r\n".to_string(),
        )
        .await;
        resp.lines()
            .find(|l| l.to_ascii_lowercase().starts_with("set-cookie:"))
            .unwrap_or_else(|| panic!("no session cookie in: {resp}"))
            .split(':')
            .nth(1)
            .unwrap()
            .split(';')
            .next()
            .unwrap()
            .trim()
            .to_string()
    }

    /// Posts a batch manifest and returns the upload token from the `200` response.
    async fn prepare_batch(addr: SocketAddr, cookie: &str, manifest: &str) -> String {
        let resp = roundtrip(
            addr,
            format!(
                "POST /api/v1/prepare-upload HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie}\r\nX-NexSend-Requested-With: nexsend-web\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{manifest}",
                manifest.len()
            ),
        )
        .await;
        assert!(resp.starts_with("HTTP/1.1 200 OK"), "{resp}");
        let json: serde_json::Value =
            serde_json::from_str(resp.split("\r\n\r\n").nth(1).unwrap()).unwrap();
        json["upload_token"].as_str().unwrap().to_string()
    }

    /// Uploads `body` as `name` under `token` and returns the response status line.
    async fn upload_with_token(
        addr: SocketAddr,
        cookie: &str,
        token: &str,
        name: &str,
        body: &str,
    ) -> String {
        let resp = roundtrip(
            addr,
            format!(
                "POST /api/v1/upload HTTP/1.1\r\nHost: localhost\r\nCookie: {cookie}\r\nX-NexSend-Requested-With: nexsend-web\r\nX-NexSend-Upload-Token: {token}\r\nX-NexSend-Filename: {name}\r\nContent-Length: {}\r\n\r\n{body}",
                body.len()
            ),
        )
        .await;
        resp.lines().next().unwrap_or_default().to_string()
    }

    /// Answers upload prompts like a host who approves the first one and declines the rest.
    /// Returns the number of prompts seen so far.
    fn spawn_host_approving_first_prompt(core: &NexSendCore) -> Arc<AtomicUsize> {
        let prompts = Arc::new(AtomicUsize::new(0));
        let seen = prompts.clone();
        let core = core.clone();
        let mut events = core.subscribe_events();
        tokio::spawn(async move {
            while let Ok(ev) = events.recv().await {
                if let CoreEvent::BrowserUploadApprovalRequested { request } = ev {
                    let first = seen.fetch_add(1, Ordering::SeqCst) == 0;
                    let _ = core.dispatch(
                        CoreCommand::RespondToBrowserUpload {
                            request_id: request.request_id,
                            approve: first,
                            trust_session: false,
                        },
                        now_unix_ms(),
                    );
                }
            }
        });
        prompts
    }

    fn approval_required_settings() -> AppSettings {
        AppSettings {
            browser_share_require_upload_approval: true,
            ..open_portal_settings()
        }
    }

    #[tokio::test]
    async fn batch_token_only_admits_the_approved_names_and_sizes() {
        let root = temp_root("tok");
        let core = running_core(approval_required_settings());
        let (addr, portal) = spawn_portal(&core, &root).await;
        let prompts = spawn_host_approving_first_prompt(&core);

        let cookie = open_session(addr).await;
        let token = prepare_batch(
            addr,
            &cookie,
            r#"{"files":[{"name":"Trip/a.txt","size":5},{"name":"Trip/b.txt","size":6}],"total_bytes":11}"#,
        )
        .await;
        assert_eq!(prompts.load(Ordering::SeqCst), 1);

        // A name the host never saw.
        let status = upload_with_token(addr, &cookie, &token, "evil.exe", "12345").await;
        assert!(status.starts_with("HTTP/1.1 403"), "unapproved name: {status}");
        // An approved name with a size other than the approved one, still inside the batch total.
        let status = upload_with_token(addr, &cookie, &token, "Trip/a.txt", "123456").await;
        assert!(status.starts_with("HTTP/1.1 403"), "unapproved size: {status}");
        // The rejected attempts did not use up the approval.
        let status = upload_with_token(addr, &cookie, &token, "Trip/a.txt", "hello").await;
        assert!(status.starts_with("HTTP/1.1 200"), "approved file: {status}");
        // Each approved file can be uploaded once.
        let status = upload_with_token(addr, &cookie, &token, "Trip/a.txt", "again").await;
        assert!(status.starts_with("HTTP/1.1 403"), "reused name: {status}");
        let status = upload_with_token(addr, &cookie, &token, "Trip/b.txt", "world!").await;
        assert!(status.starts_with("HTTP/1.1 200"), "approved file: {status}");

        assert_eq!(prompts.load(Ordering::SeqCst), 1, "host was prompted again");
        let mut saved: Vec<String> = files_under(&root)
            .iter()
            .map(|p| p.file_name().unwrap().to_string_lossy().to_string())
            .collect();
        saved.sort();
        assert_eq!(saved, ["a.txt", "b.txt"]);

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn batch_token_entries_are_single_use_and_bound_to_session_share_and_time() {
        use super::{
            check_batch_upload_token, issue_batch_upload_token, BatchTokenVerdict,
            BATCH_UPLOAD_TOKEN_TTL_MS, MAX_BATCH_UPLOAD_TOKENS_PER_SESSION,
        };
        use std::collections::HashMap;

        // Random names keep this test apart from others using the shared token table.
        let session = format!("sess-{}", rand::random::<u64>());
        let slug = format!("slug-{}", rand::random::<u64>());
        let batch = || HashMap::from([("x.txt".to_string(), vec![1u64, 2]), ("y.txt".to_string(), vec![3])]);
        let check = |token: &str, session: &str, slug: &str, name: &str, size: u64, now: u64| {
            check_batch_upload_token(token, session, slug, name, size, now)
        };

        let token = issue_batch_upload_token(&session, &slug, batch(), 1_000);
        assert!(matches!(
            check(&token, "other-session", &slug, "x.txt", 1, 1_001),
            BatchTokenVerdict::NoApproval
        ));
        assert!(matches!(
            check(&token, &session, &slug, "x.txt", 3, 1_001),
            BatchTokenVerdict::NotCovered
        ));
        // A name listed twice is admitted once per listed size.
        assert!(matches!(check(&token, &session, &slug, "x.txt", 2, 1_001), BatchTokenVerdict::Approved));
        assert!(matches!(check(&token, &session, &slug, "x.txt", 2, 1_001), BatchTokenVerdict::NotCovered));
        assert!(matches!(check(&token, &session, &slug, "x.txt", 1, 1_001), BatchTokenVerdict::Approved));
        assert!(matches!(check(&token, &session, &slug, "x.txt", 1, 1_001), BatchTokenVerdict::NotCovered));
        assert!(matches!(check(&token, &session, &slug, "y.txt", 3, 1_001), BatchTokenVerdict::Approved));
        // The batch is used up, so the token is gone.
        assert!(matches!(check(&token, &session, &slug, "y.txt", 3, 1_001), BatchTokenVerdict::NoApproval));

        let expired = issue_batch_upload_token(&session, &slug, batch(), 1_000);
        assert!(matches!(
            check(&expired, &session, &slug, "y.txt", 3, 1_000 + BATCH_UPLOAD_TOKEN_TTL_MS),
            BatchTokenVerdict::NoApproval
        ));
        let other_share = issue_batch_upload_token(&session, &slug, batch(), 1_000);
        assert!(matches!(
            check(&other_share, &session, "rotated-slug", "y.txt", 3, 1_001),
            BatchTokenVerdict::NoApproval
        ));
        // A stale token is dropped when it is seen, not kept for the old share session.
        assert!(matches!(
            check(&other_share, &session, &slug, "y.txt", 3, 1_001),
            BatchTokenVerdict::NoApproval
        ));

        // One visitor keeps only the newest few batches.
        let hoarder = format!("sess-{}", rand::random::<u64>());
        let tokens: Vec<String> = (0..MAX_BATCH_UPLOAD_TOKENS_PER_SESSION as u64 + 1)
            .map(|i| issue_batch_upload_token(&hoarder, &slug, batch(), 2_000 + i))
            .collect();
        assert!(matches!(
            check(&tokens[0], &hoarder, &slug, "y.txt", 3, 3_000),
            BatchTokenVerdict::NoApproval
        ));
        assert!(matches!(
            check(tokens.last().unwrap(), &hoarder, &slug, "y.txt", 3, 3_000),
            BatchTokenVerdict::Approved
        ));
    }

    /// Stopping the share withdraws every approval; a token from before must not carry over
    /// into the next share session.
    #[tokio::test]
    async fn batch_token_does_not_survive_a_stopped_share() {
        let root = temp_root("tok_stop");
        let core = running_core(approval_required_settings());
        let (addr, portal) = spawn_portal(&core, &root).await;
        let prompts = spawn_host_approving_first_prompt(&core);

        let cookie = open_session(addr).await;
        let token =
            prepare_batch(addr, &cookie, r#"{"files":[{"name":"c.txt","size":3}],"total_bytes":3}"#)
                .await;
        set_status(&core, BrowserShareStatus::Stopped);
        set_status(&core, BrowserShareStatus::Running);

        let status = upload_with_token(addr, &cookie, &token, "c.txt", "abc").await;
        assert!(status.starts_with("HTTP/1.1 403"), "{status}");
        assert_eq!(prompts.load(Ordering::SeqCst), 2, "host must be asked again");
        assert!(files_under(&root).is_empty());

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    /// A token handed out while uploads needed no approval is not an approval: once the host
    /// turns approval on, uploads under it are put to the host.
    #[tokio::test]
    async fn token_issued_without_approval_does_not_bypass_approval_enabled_later() {
        let root = temp_root("tok_late");
        let core = running_core(open_portal_settings());
        let (addr, portal) = spawn_portal(&core, &root).await;
        let prompts = Arc::new(AtomicUsize::new(0));
        {
            // This host declines everything.
            let seen = prompts.clone();
            let core = core.clone();
            let mut events = core.subscribe_events();
            tokio::spawn(async move {
                while let Ok(ev) = events.recv().await {
                    if let CoreEvent::BrowserUploadApprovalRequested { request } = ev {
                        seen.fetch_add(1, Ordering::SeqCst);
                        let _ = core.dispatch(
                            CoreCommand::RespondToBrowserUpload {
                                request_id: request.request_id,
                                approve: false,
                                trust_session: false,
                            },
                            now_unix_ms(),
                        );
                    }
                }
            });
        }

        let cookie = open_session(addr).await;
        let token =
            prepare_batch(addr, &cookie, r#"{"files":[{"name":"d.txt","size":3}],"total_bytes":3}"#)
                .await;
        assert_eq!(prompts.load(Ordering::SeqCst), 0);
        core.dispatch(
            CoreCommand::SetBrowserShareRequireApproval {
                require_approval: true,
            },
            now_unix_ms(),
        )
        .unwrap();

        let status = upload_with_token(addr, &cookie, &token, "d.txt", "abc").await;
        assert!(status.starts_with("HTTP/1.1 403"), "{status}");
        assert_eq!(prompts.load(Ordering::SeqCst), 1);
        assert!(files_under(&root).is_empty());

        portal.abort();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn content_disposition_preserves_utf8_and_spaces_via_rfc5987() {
        let ascii = build_content_disposition_attachment("Holiday Report 2026.pdf");
        assert_eq!(
            ascii,
            "attachment; filename=\"Holiday Report 2026.pdf\"; filename*=UTF-8''Holiday%20Report%202026.pdf"
        );

        let unicode = build_content_disposition_attachment("ছবি পাঠান 日本語.jpg");
        assert!(unicode.contains("filename=\""));
        assert!(unicode.contains("filename*=UTF-8''"));
        assert!(unicode.ends_with(".jpg"));
        assert!(!unicode.contains('\r') && !unicode.contains('\n'));
    }
}
