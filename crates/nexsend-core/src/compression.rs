//! Smart compression selector and fast LZ77 sliding-window lossless compressor for text-heavy chunks.
//!
//! Automatically skips already-compressed media and archives (`.jpg`, `.mp4`, `.zip`, `.apk`, etc.)
//! and only sends compressed payloads when they strictly reduce wire size by at least 5%.

use crate::error::{CoreError, CoreResult};
use flate2::read::DeflateDecoder;
use flate2::write::DeflateEncoder;
use flate2::Compression;
use std::borrow::Cow;
use std::io::{Read, Write};

/// Returns `true` if a file's extension or MIME type indicates text/structured data
/// that benefits from wire compression, and `false` for already-compressed media/archives.
pub fn should_attempt_compression(relative_path: &str, mime_type: &str) -> bool {
    let lower = relative_path.to_ascii_lowercase();
    let already_compressed_exts = [
        ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".avif", ".mp4", ".m4v", ".mkv",
        ".mov", ".webm", ".mp3", ".aac", ".ogg", ".flac", ".zip", ".7z", ".rar", ".gz", ".bz2",
        ".xz", ".zst", ".apk", ".aab", ".ipa", ".pdf", ".docx", ".xlsx", ".pptx",
    ];
    if already_compressed_exts.iter().any(|ext| lower.ends_with(ext)) {
        return false;
    }

    if mime_type.starts_with("text/")
        || mime_type == "application/json"
        || mime_type == "application/xml"
        || mime_type == "image/svg+xml"
    {
        return true;
    }

    let text_exts = [
        ".txt", ".md", ".json", ".csv", ".tsv", ".xml", ".html", ".htm", ".css", ".js", ".ts",
        ".tsx", ".rs", ".kt", ".java", ".py", ".c", ".cpp", ".h", ".go", ".toml", ".yaml", ".yml",
        ".ini", ".log", ".sql", ".svg", ".bmp", ".wav", ".tar",
    ];
    text_exts.iter().any(|ext| lower.ends_with(ext))
}

/// Magic header (`"NXLZ"`) identifying a NexSend LZ77-compressed chunk payload.
const MAGIC_HEADER: &[u8; 4] = b"NXLZ";

/// Magic header (`"NXDF"`) identifying a NexSend fast DEFLATE-compressed chunk payload (`"deflate-v1"`).
pub const DEFLATE_MAGIC_HEADER: &[u8; 4] = b"NXDF";

/// Maximum allowed decompressed chunk size (`16 MiB`) guarding against decompression bombs.
pub const MAX_DECOMPRESSED_BYTES: usize = 16 * 1024 * 1024;

/// Compresses `input` if `allow_compression` is true and compression saves at least 5% of bytes.
/// Returns `(payload_bytes, is_compressed)` without cloning `input` when uncompressed.
pub fn compress_if_beneficial(input: &[u8], allow_compression: bool) -> (Cow<'_, [u8]>, bool) {
    compress_if_beneficial_v2(input, allow_compression, false)
}

/// Compresses `input` using fast DEFLATE (`"NXDF"` when `use_deflate == true`) or legacy LZ77 (`"NXLZ"`),
/// returning `(Cow::Borrowed(input), false)` with zero heap copy unless wire size shrinks by >= 5%.
pub fn compress_if_beneficial_v2(
    input: &[u8],
    allow_compression: bool,
    use_deflate: bool,
) -> (Cow<'_, [u8]>, bool) {
    if !allow_compression || input.len() < 64 || input.len() > MAX_DECOMPRESSED_BYTES {
        return (Cow::Borrowed(input), false);
    }

    let compressed = if use_deflate {
        match encode_deflate(input) {
            Ok(bytes) => bytes,
            Err(_) => return (Cow::Borrowed(input), false),
        }
    } else {
        encode_lz77(input)
    };

    // Require at least 5% reduction to justify decompression work on the receiver
    if compressed.len() < (input.len() * 95) / 100 {
        (Cow::Owned(compressed), true)
    } else {
        (Cow::Borrowed(input), false)
    }
}

/// Decompresses a chunk (`"NXDF"` DEFLATE or `"NXLZ"` LZ77) if `compressed == true`,
/// or borrows the slice directly with zero allocation.
pub fn decompress_chunk(payload: &[u8], compressed: bool) -> CoreResult<Cow<'_, [u8]>> {
    if !compressed {
        return Ok(Cow::Borrowed(payload));
    }
    if payload.starts_with(DEFLATE_MAGIC_HEADER) {
        return decode_deflate(payload).map(Cow::Owned);
    }
    decode_lz77(payload).map(Cow::Owned)
}

fn encode_deflate(input: &[u8]) -> CoreResult<Vec<u8>> {
    let orig_len = u32::try_from(input.len()).map_err(|_| CoreError::IoError {
        message: "Chunk exceeds 4 GiB DEFLATE header bound".to_string(),
    })?;
    let mut header = Vec::with_capacity(8 + input.len() / 2);
    header.extend_from_slice(DEFLATE_MAGIC_HEADER);
    header.extend_from_slice(&orig_len.to_be_bytes());
    let mut enc = DeflateEncoder::new(header, Compression::fast());
    enc.write_all(input).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    enc.finish().map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

fn decode_deflate(payload: &[u8]) -> CoreResult<Vec<u8>> {
    if payload.len() < 8 || &payload[0..4] != DEFLATE_MAGIC_HEADER {
        return Err(CoreError::IoError {
            message: "Invalid DEFLATE compressed chunk header".to_string(),
        });
    }
    let expected_len =
        u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    if expected_len > MAX_DECOMPRESSED_BYTES {
        return Err(CoreError::IoError {
            message: format!("DEFLATE decompressed size {expected_len} exceeds safe bound"),
        });
    }
    let mut out = Vec::with_capacity(expected_len.min(256 * 1024));
    let mut bounded_reader =
        DeflateDecoder::new(&payload[8..]).take((expected_len as u64).saturating_add(1));
    bounded_reader
        .read_to_end(&mut out)
        .map_err(|e| CoreError::IoError {
            message: format!("Invalid DEFLATE stream: {e}"),
        })?;
    if out.len() > expected_len {
        return Err(CoreError::IoError {
            message: "DEFLATE output exceeded declared decompressed length".to_string(),
        });
    }
    if out.len() != expected_len {
        return Err(CoreError::IoError {
            message: format!(
                "Decompressed DEFLATE length mismatch: expected {expected_len}, got {}",
                out.len()
            ),
        });
    }
    Ok(out)
}

/// Fast 4-byte hash-table LZ77 encoder.
/// Token stream format after 8-byte header (`"NXLZ"` + u32_be uncompressed length):
/// - Literal run: `0b0LLLLLLL` (`len = (tag & 0x7F) + 1`, `1..=128` literal bytes follow)
/// - Backref match: `0b1LLLLLLL` (`match_len = (tag & 0x7F) + 4`, `4..=131`), followed by `u16_be` distance (`1..=65535`)
fn encode_lz77(input: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(input.len() / 2 + 16);
    out.extend_from_slice(MAGIC_HEADER);
    let orig_len = input.len() as u32;
    out.extend_from_slice(&orig_len.to_be_bytes());

    let mut hash_table = vec![usize::MAX; 4096];
    let mut lit_start = 0usize;
    let mut lit_len = 0usize;
    let mut i = 0usize;

    let flush_literals = |out: &mut Vec<u8>, start: usize, len: usize| {
        let mut rem = len;
        let mut cur = start;
        while rem > 0 {
            let chunk = rem.min(128);
            out.push((chunk - 1) as u8);
            out.extend_from_slice(&input[cur..cur + chunk]);
            cur += chunk;
            rem -= chunk;
        }
    };

    while i < input.len() {
        let mut best_len = 0usize;
        let mut best_dist = 0usize;

        if i + 4 <= input.len() {
            let h = (((input[i] as usize) << 8)
                ^ ((input[i + 1] as usize) << 4)
                ^ ((input[i + 2] as usize) << 2)
                ^ (input[i + 3] as usize))
                & 4095;
            let prev = hash_table[h];
            hash_table[h] = i;

            if prev != usize::MAX && i > prev && (i - prev) <= 65_535 {
                let max_match = (input.len() - i).min(131);
                let mut mlen = 0usize;
                while mlen < max_match && input[prev + mlen] == input[i + mlen] {
                    mlen += 1;
                }
                if mlen >= 4 {
                    best_len = mlen;
                    best_dist = i - prev;
                }
            }
        }

        if best_len >= 4 {
            if lit_len > 0 {
                flush_literals(&mut out, lit_start, lit_len);
                lit_len = 0;
            }
            out.push(0x80 | ((best_len - 4) as u8));
            out.extend_from_slice(&(best_dist as u16).to_be_bytes());
            // Update hash entries inside the matched span
            for step in 1..best_len {
                if i + step + 4 <= input.len() {
                    let h = (((input[i + step] as usize) << 8)
                        ^ ((input[i + step + 1] as usize) << 4)
                        ^ ((input[i + step + 2] as usize) << 2)
                        ^ (input[i + step + 3] as usize))
                        & 4095;
                    hash_table[h] = i + step;
                }
            }
            i += best_len;
            lit_start = i;
        } else {
            if lit_len == 0 {
                lit_start = i;
            }
            lit_len += 1;
            i += 1;
        }
    }

    if lit_len > 0 {
        flush_literals(&mut out, lit_start, lit_len);
    }

    out
}

fn decode_lz77(payload: &[u8]) -> CoreResult<Vec<u8>> {
    if payload.len() < 8 || &payload[0..4] != MAGIC_HEADER {
        return Err(CoreError::IoError {
            message: "Invalid LZ77 compressed chunk header".to_string(),
        });
    }
    let expected_len =
        u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    if expected_len > MAX_DECOMPRESSED_BYTES {
        return Err(CoreError::IoError {
            message: format!("LZ77 decompressed size {expected_len} exceeds safe bound"),
        });
    }
    let mut out = Vec::with_capacity(expected_len);
    let mut pos = 8;

    while pos < payload.len() {
        let tag = payload[pos];
        pos += 1;
        if (tag & 0x80) != 0 {
            let match_len = ((tag & 0x7F) as usize) + 4;
            if pos + 2 > payload.len() {
                return Err(CoreError::IoError {
                    message: "Truncated LZ77 match distance".to_string(),
                });
            }
            let dist = u16::from_be_bytes([payload[pos], payload[pos + 1]]) as usize;
            pos += 2;
            if dist == 0 || dist > out.len() {
                return Err(CoreError::IoError {
                    message: "Invalid LZ77 back-reference distance".to_string(),
                });
            }
            if out.len().saturating_add(match_len) > expected_len {
                return Err(CoreError::IoError {
                    message: "LZ77 output exceeded declared decompressed length".to_string(),
                });
            }
            let copy_start = out.len() - dist;
            for k in 0..match_len {
                let b = out[copy_start + k];
                out.push(b);
            }
        } else {
            let lit_len = (tag as usize) + 1;
            if pos + lit_len > payload.len() {
                return Err(CoreError::IoError {
                    message: "Truncated LZ77 literal block".to_string(),
                });
            }
            if out.len().saturating_add(lit_len) > expected_len {
                return Err(CoreError::IoError {
                    message: "LZ77 output exceeded declared decompressed length".to_string(),
                });
            }
            out.extend_from_slice(&payload[pos..pos + lit_len]);
            pos += lit_len;
        }
    }

    if out.len() != expected_len {
        return Err(CoreError::IoError {
            message: format!(
                "Decompressed LZ77 length mismatch: expected {expected_len}, got {}",
                out.len()
            ),
        });
    }

    Ok(out)
}
