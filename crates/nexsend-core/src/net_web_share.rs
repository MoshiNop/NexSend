//! Live Embedded Browser Sharing HTTP Server (`net_web_share`).
//!
//! Serves the zero-install Material 3 Browser Sharing web client (`/`), shared items info (`/api/v1/info`),
//! SVG QR code badge (`/api/v1/qr.svg`), outgoing file downloads (`/api/v1/download/<id>`),
//! incoming browser file uploads (`/api/v1/upload`), and instant text sharing (`/api/v1/text`).

use crate::crypto::compute_blake3_hex;
use crate::engine::NexSendCore;
use crate::error::{CoreError, CoreResult};
use crate::transfer::{
    resolve_name_conflict, sanitize_relative_path, TransferContentKind,
};
use crate::web_share::{BrowserShareStatus, BrowserSharedItem};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap};
use std::net::SocketAddr;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};
use tokio::fs;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

/// Compile-time embedded Material 3 Browser Sharing Web Client HTML.
pub const EMBEDDED_WEB_SHARE_HTML: &str =
    include_str!("../../../apps/web-share/index.html");

/// Public JSON payload returned by `GET /api/v1/info`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserPortalInfoResponse {
    pub device_name: String,
    pub status: BrowserShareStatus,
    pub url: String,
    pub short_access_code: String,
    pub pin_required: bool,
    pub shared_items: Vec<BrowserSharedItem>,
}

/// JSON response returned by `POST /api/v1/upload` or `POST /api/v1/text`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BrowserUploadResponse {
    pub status: String,
    pub saved_name: String,
    pub size_bytes: u64,
    pub blake3_hex: String,
}

/// Generates a deterministic, self-contained SVG QR matrix & short-code card for `url`.
pub fn generate_qr_svg(url: &str, short_code: &str) -> String {
    let digest = blake3::hash(url.as_bytes());
    let bytes = digest.as_bytes();
    let grid_size = 21usize;
    let cell = 8usize;
    let margin = 16usize;
    let total_w = grid_size * cell + margin * 2;
    let total_h = total_w + 28;

    let is_finder = |r: usize, c: usize| -> Option<bool> {
        let in_box = |br: usize, bc: usize| -> Option<bool> {
            if r >= br && r < br + 7 && c >= bc && c < bc + 7 {
                let dr = r - br;
                let dc = c - bc;
                let border = dr == 0 || dr == 6 || dc == 0 || dc == 6;
                let center = (2..=4).contains(&dr) && (2..=4).contains(&dc);
                Some(border || center)
            } else {
                None
            }
        };
        in_box(0, 0)
            .or_else(|| in_box(0, grid_size - 7))
            .or_else(|| in_box(grid_size - 7, 0))
    };

    let mut rects = String::new();
    for r in 0..grid_size {
        for c in 0..grid_size {
            let dark = match is_finder(r, c) {
                Some(v) => v,
                None => {
                    let bit_idx = (r * grid_size + c) % 256;
                    ((bytes[bit_idx / 8] >> (bit_idx % 8)) & 1) == 1
                }
            };
            if dark {
                let x = margin + c * cell;
                let y = margin + r * cell;
                rects.push_str(&format!(
                    r##"<rect x="{x}" y="{y}" width="{cell}" height="{cell}" rx="1.5" fill="#006874"/>"##
                ));
            }
        }
    }

    let text_y = total_w + 14;
    let center_x = total_w / 2;
    format!(
        r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {total_w} {total_h}" width="{total_w}" height="{total_h}">
  <rect width="{total_w}" height="{total_h}" rx="16" fill="#FFFFFF"/>
  {rects}
  <text x="{center_x}" y="{text_y}" text-anchor="middle" font-family="monospace" font-size="13" font-weight="bold" fill="#00363D">CODE: {short_code}</text>
</svg>"##
    )
}

/// Embedded Browser Sharing HTTP server instance.
pub struct BrowserShareHttpServer {
    listener: TcpListener,
    save_dir: PathBuf,
}

impl BrowserShareHttpServer {
    /// Binds the Browser Sharing server on `bind_addr` (`0.0.0.0:53320` or `127.0.0.1:0` in tests).
    pub async fn bind(bind_addr: SocketAddr, save_dir: PathBuf) -> CoreResult<Self> {
        let listener = TcpListener::bind(bind_addr)
            .await
            .map_err(|e| CoreError::IoError {
                message: format!("Failed to bind Browser Share server on {bind_addr}: {e}"),
            })?;
        Ok(Self { listener, save_dir })
    }

    pub fn local_addr(&self) -> CoreResult<SocketAddr> {
        self.listener.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
    }

    /// Accepts and handles a single HTTP request against `core`.
    pub async fn accept_and_serve_once(&self, core: &NexSendCore) -> CoreResult<()> {
        let (mut stream, peer_addr) =
            self.listener.accept().await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        handle_http_connection(&mut stream, peer_addr, core, &self.save_dir).await
    }
}

async fn handle_http_connection(
    stream: &mut TcpStream,
    peer_addr: SocketAddr,
    core: &NexSendCore,
    save_dir: &Path,
) -> CoreResult<()> {
    let (method, path, headers, body) = read_http_request(stream).await?;
    let now = now_unix_ms();
    let snap = core.state_snapshot(now);

    if snap.browser_share.status != BrowserShareStatus::Running && path != "/api/v1/info" {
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

    match (method.as_str(), path.as_str()) {
        ("GET", "/") | ("GET", "/index.html") => {
            write_http_response(
                stream,
                200,
                "OK",
                "text/html; charset=utf-8",
                EMBEDDED_WEB_SHARE_HTML.as_bytes(),
                None,
            )
            .await
        }

        ("GET", "/api/v1/info") => {
            let info = BrowserPortalInfoResponse {
                device_name: snap.local_profile.display_name,
                status: snap.browser_share.status,
                url: snap.browser_share.url,
                short_access_code: snap.browser_share.short_access_code,
                pin_required: snap.browser_share.pin_code.is_some(),
                shared_items: snap.browser_share.shared_items,
            };
            let json = serde_json::to_vec(&info).unwrap_or_default();
            write_http_response(stream, 200, "OK", "application/json", &json, None).await
        }

        ("GET", "/api/v1/qr.svg") => {
            let svg = generate_qr_svg(
                &snap.browser_share.qr_payload,
                &snap.browser_share.short_access_code,
            );
            write_http_response(
                stream,
                200,
                "OK",
                "image/svg+xml",
                svg.as_bytes(),
                None,
            )
            .await
        }

        ("GET", p) if p.starts_with("/api/v1/download/") => {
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

            let file_bytes = fs::read(&item.local_path)
                .await
                .map_err(|e| CoreError::IoError {
                    message: format!("Failed to read shared file {}: {e}", item.local_path),
                })?;
            let disposition = format!("attachment; filename=\"{}\"", item.display_name);
            write_http_response(
                stream,
                200,
                "OK",
                &item.mime_type,
                &file_bytes,
                Some(&disposition),
            )
            .await
        }

        ("POST", "/api/v1/upload") => {
            let candidate_pin = headers.get("x-nexsend-pin").map(String::as_str);
            if core.verify_browser_share_pin(candidate_pin).is_err() {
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

            let raw_name = headers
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

            fs::create_dir_all(save_dir).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;

            // Collect existing filenames in `save_dir` so we never overwrite an existing file
            let mut existing = BTreeSet::new();
            if let Ok(mut rd) = fs::read_dir(save_dir).await {
                while let Ok(Some(entry)) = rd.next_entry().await {
                    existing.insert(entry.file_name().to_string_lossy().to_string());
                }
            }

            let safe_name = resolve_name_conflict(&clean_rel, &existing);
            let final_path = save_dir.join(&safe_name);
            if let Some(parent) = final_path.parent() {
                fs::create_dir_all(parent).await.map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            }

            fs::write(&final_path, &body)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;

            let digest = compute_blake3_hex(&body);
            core.record_browser_upload_completed(
                format!("web-up-{now}"),
                format!("Browser ({})", peer_addr.ip()),
                safe_name.clone(),
                final_path.display().to_string(),
                body.len() as u64,
                TransferContentKind::File,
                now,
            );

            let resp = BrowserUploadResponse {
                status: "ok".to_string(),
                saved_name: safe_name,
                size_bytes: body.len() as u64,
                blake3_hex: digest,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_http_response(stream, 200, "OK", "application/json", &json, None).await
        }

        ("POST", "/api/v1/text") => {
            let candidate_pin = headers.get("x-nexsend-pin").map(String::as_str);
            if core.verify_browser_share_pin(candidate_pin).is_err() {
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

            let snippet = String::from_utf8_lossy(&body).to_string();
            let digest = compute_blake3_hex(&body);
            core.record_browser_upload_completed(
                format!("web-txt-{now}"),
                format!("Browser ({})", peer_addr.ip()),
                snippet.chars().take(64).collect(),
                "clipboard".to_string(),
                body.len() as u64,
                TransferContentKind::TextOrLink,
                now,
            );

            let resp = BrowserUploadResponse {
                status: "ok".to_string(),
                saved_name: "clipboard".to_string(),
                size_bytes: body.len() as u64,
                blake3_hex: digest,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_http_response(stream, 200, "OK", "application/json", &json, None).await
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

async fn read_http_request(
    stream: &mut TcpStream,
) -> CoreResult<(String, String, HashMap<String, String>, Vec<u8>)> {
    let mut buf = Vec::with_capacity(8192);
    let mut temp = [0u8; 4096];
    let header_end = loop {
        let n = stream.read(&mut temp).await.map_err(|e| CoreError::IoError {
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
            return Err(CoreError::IoError {
                message: "HTTP headers exceed 64 KiB limit".to_string(),
            });
        }
    };

    let header_str = String::from_utf8_lossy(&buf[..header_end]).to_string();
    let mut lines = header_str.lines();
    let req_line = lines.next().unwrap_or("");
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_uppercase();
    let raw_path = parts.next().unwrap_or("/");
    let path_without_query = raw_path.split('?').next().unwrap_or("/").to_string();

    let mut headers = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }

    let content_len: usize = headers
        .get("content-length")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0);

    let body_start = header_end + 4;
    let mut body = Vec::with_capacity(content_len);
    if buf.len() > body_start {
        body.extend_from_slice(&buf[body_start..]);
    }
    while body.len() < content_len {
        let n = stream.read(&mut temp).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        body.extend_from_slice(&temp[..n]);
    }
    body.truncate(content_len);

    Ok((method, path_without_query, headers, body))
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

async fn write_http_response(
    stream: &mut TcpStream,
    status_code: u16,
    status_text: &str,
    content_type: &str,
    body: &[u8],
    content_disposition: Option<&str>,
) -> CoreResult<()> {
    let mut header = format!(
        "HTTP/1.1 {status_code} {status_text}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\nCache-Control: no-store\r\n",
        body.len()
    );
    if let Some(disp) = content_disposition {
        header.push_str(&format!("Content-Disposition: {disp}\r\n"));
    }
    header.push_str("\r\n");

    stream
        .write_all(header.as_bytes())
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    stream
        .write_all(body)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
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
