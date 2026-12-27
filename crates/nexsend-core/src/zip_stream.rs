//! Zero-temp-file streaming ZIP / ZIP64 `STORE` (`method = 0`) archive writer (`zip_stream`).
//!
//! Streams uncompressed files directly to any `AsyncWrite` (including HTTP `Transfer-Encoding: chunked`
//! over `TcpStream` or `tokio::io::sink()`) in a single 64 KiB read pass per file using general-purpose
//! bit 3 (`0x0808` = data descriptor + UTF-8), 24-byte ZIP64 data descriptors (`0x08074b50`), hardware-accelerated
//! `crc32fast::Hasher`, and a trailing ZIP64 Central Directory + ZIP64 EOCD — writing **0 bytes** to `temp_dir()`.

use crate::error::{CoreError, CoreResult};
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::transfer::sanitize_relative_path;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::task::{Context, Poll};
use std::time::Duration;
use tokio::fs;
use tokio::io::{AsyncReadExt, AsyncWrite, AsyncWriteExt};

const STREAM_BUF_BYTES: usize = 64 * 1024;
const ZIP_VERSION_ZIP64: u16 = 45;
/// Bit 3 (`0x0008`: CRC32 & sizes in data descriptor) | Bit 11 (`0x0800`: UTF-8 filename).
pub const ZIP_STREAM_GP_FLAGS: u16 = 0x0808;
const ZIP_MOD_DATE_DEFAULT: u16 = 0x5421;

/// Recorded metadata for a streamed ZIP64 archive member used to emit the Central Directory at EOF.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Zip64CentralEntry {
    pub name: Vec<u8>,
    pub crc32: u32,
    pub size: u64,
    pub offset: u64,
}

/// Encodes a streaming ZIP64 Local File Header (`0x04034b50`) with general-purpose flags `0x0808`
/// and a 20-byte ZIP64 Extended Information Extra Field (`0x0001`) signaling a 24-byte ZIP64 Data Descriptor.
pub fn encode_zip64_streaming_local_header(clean_name: &str) -> CoreResult<Vec<u8>> {
    let name_bytes = clean_name.as_bytes();
    let name_len16 = u16::try_from(name_bytes.len()).map_err(|_| CoreError::IoError {
        message: "ZIP member file name exceeds 64 KiB limit".to_string(),
    })?;
    let extra_len: u16 = 20;
    let mut hdr = Vec::with_capacity(30 + name_bytes.len() + extra_len as usize);
    hdr.extend_from_slice(&0x0403_4b50u32.to_le_bytes()); // Local file header signature
    hdr.extend_from_slice(&ZIP_VERSION_ZIP64.to_le_bytes()); // Version needed (4.5)
    hdr.extend_from_slice(&ZIP_STREAM_GP_FLAGS.to_le_bytes()); // Bit 3 (data descriptor) + Bit 11 (UTF-8)
    hdr.extend_from_slice(&0u16.to_le_bytes()); // Compression method 0 (STORE)
    hdr.extend_from_slice(&0u16.to_le_bytes()); // Mod time
    hdr.extend_from_slice(&ZIP_MOD_DATE_DEFAULT.to_le_bytes()); // Mod date
    hdr.extend_from_slice(&0u32.to_le_bytes()); // CRC-32 deferred to data descriptor
    hdr.extend_from_slice(&u32::MAX.to_le_bytes()); // Compressed size -> ZIP64
    hdr.extend_from_slice(&u32::MAX.to_le_bytes()); // Uncompressed size -> ZIP64
    hdr.extend_from_slice(&name_len16.to_le_bytes());
    hdr.extend_from_slice(&extra_len.to_le_bytes());
    hdr.extend_from_slice(name_bytes);
    // ZIP64 Extended Information Extra Field (0x0001): sizes deferred to 24-byte Data Descriptor per APPNOTE 4.3.9.2
    hdr.extend_from_slice(&0x0001u16.to_le_bytes());
    hdr.extend_from_slice(&16u16.to_le_bytes());
    hdr.extend_from_slice(&0u64.to_le_bytes());
    hdr.extend_from_slice(&0u64.to_le_bytes());
    Ok(hdr)
}

/// Encodes a 24-byte ZIP64 Data Descriptor (`0x08074b50` + `crc32` + 64-bit compressed & uncompressed sizes).
#[inline]
pub fn encode_zip64_data_descriptor(crc32: u32, size: u64) -> [u8; 24] {
    let mut dd = [0u8; 24];
    dd[0..4].copy_from_slice(&0x0807_4b50u32.to_le_bytes());
    dd[4..8].copy_from_slice(&crc32.to_le_bytes());
    dd[8..16].copy_from_slice(&size.to_le_bytes());
    dd[16..24].copy_from_slice(&size.to_le_bytes());
    dd
}

/// Writes the Central Directory, ZIP64 EOCD Record (`0x06064b50`), ZIP64 EOCD Locator (`0x07064b50`),
/// and standard EOCD (`0x06054b50`) for `entries` starting at `cd_offset`, returning total archive byte size.
pub async fn write_zip64_central_directory_and_eocd<W>(
    out: &mut W,
    entries: &[Zip64CentralEntry],
    cd_offset: u64,
) -> CoreResult<u64>
where
    W: AsyncWrite + Unpin,
{
    let mut cd_size = 0u64;
    let mut batch_buf = Vec::with_capacity(STREAM_BUF_BYTES);

    for entry in entries {
        let need_size64 = entry.size >= u32::MAX as u64;
        let need_offset64 = entry.offset >= u32::MAX as u64;
        let mut extra64 = Vec::with_capacity(28);
        if need_size64 || need_offset64 {
            let payload_len =
                (if need_size64 { 16u16 } else { 0 }) + (if need_offset64 { 8u16 } else { 0 });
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

        let size32 = if need_size64 {
            u32::MAX
        } else {
            entry.size as u32
        };
        let offset32 = if need_offset64 {
            u32::MAX
        } else {
            entry.offset as u32
        };

        let rec_len = 46 + entry.name.len() + extra64.len();
        if batch_buf.len() + rec_len > STREAM_BUF_BYTES && !batch_buf.is_empty() {
            out.write_all(&batch_buf)
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            batch_buf.clear();
        }

        batch_buf.extend_from_slice(&0x0201_4b50u32.to_le_bytes()); // Central directory file header signature
        batch_buf.extend_from_slice(&ZIP_VERSION_ZIP64.to_le_bytes()); // Version made by
        batch_buf.extend_from_slice(&ZIP_VERSION_ZIP64.to_le_bytes()); // Version needed to extract
        batch_buf.extend_from_slice(&ZIP_STREAM_GP_FLAGS.to_le_bytes()); // General purpose bit flags
        batch_buf.extend_from_slice(&0u16.to_le_bytes()); // Compression method (STORE)
        batch_buf.extend_from_slice(&0u16.to_le_bytes()); // Mod time
        batch_buf.extend_from_slice(&ZIP_MOD_DATE_DEFAULT.to_le_bytes()); // Mod date
        batch_buf.extend_from_slice(&entry.crc32.to_le_bytes());
        batch_buf.extend_from_slice(&size32.to_le_bytes());
        batch_buf.extend_from_slice(&size32.to_le_bytes());
        batch_buf.extend_from_slice(&(entry.name.len() as u16).to_le_bytes());
        batch_buf.extend_from_slice(&(extra64.len() as u16).to_le_bytes());
        batch_buf.extend_from_slice(&0u16.to_le_bytes()); // File comment length
        batch_buf.extend_from_slice(&0u16.to_le_bytes()); // Disk number start
        batch_buf.extend_from_slice(&0u16.to_le_bytes()); // Internal file attributes
        batch_buf.extend_from_slice(&0u32.to_le_bytes()); // External file attributes
        batch_buf.extend_from_slice(&offset32.to_le_bytes());
        batch_buf.extend_from_slice(&entry.name);
        batch_buf.extend_from_slice(&extra64);

        cd_size = cd_size.saturating_add(rec_len as u64);
    }

    if !batch_buf.is_empty() {
        out.write_all(&batch_buf)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        batch_buf.clear();
    }

    let entry_count = entries.len() as u64;
    let zip64_eocd_offset = cd_offset.saturating_add(cd_size);

    // Always emit ZIP64 EOCD (56B) + ZIP64 EOCD Locator (20B) + standard EOCD (22B) for full ZIP64 compliance.
    let mut tail = Vec::with_capacity(56 + 20 + 22);
    tail.extend_from_slice(&0x0606_4b50u32.to_le_bytes());
    tail.extend_from_slice(&44u64.to_le_bytes()); // Remaining size of ZIP64 EOCD record
    tail.extend_from_slice(&ZIP_VERSION_ZIP64.to_le_bytes());
    tail.extend_from_slice(&ZIP_VERSION_ZIP64.to_le_bytes());
    tail.extend_from_slice(&0u32.to_le_bytes()); // Number of this disk
    tail.extend_from_slice(&0u32.to_le_bytes()); // Disk with start of central directory
    tail.extend_from_slice(&entry_count.to_le_bytes());
    tail.extend_from_slice(&entry_count.to_le_bytes());
    tail.extend_from_slice(&cd_size.to_le_bytes());
    tail.extend_from_slice(&cd_offset.to_le_bytes());

    tail.extend_from_slice(&0x0706_4b50u32.to_le_bytes()); // ZIP64 EOCD Locator
    tail.extend_from_slice(&0u32.to_le_bytes()); // Disk with ZIP64 EOCD
    tail.extend_from_slice(&zip64_eocd_offset.to_le_bytes());
    tail.extend_from_slice(&1u32.to_le_bytes()); // Total number of disks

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

    tail.extend_from_slice(&0x0605_4b50u32.to_le_bytes()); // Standard EOCD
    tail.extend_from_slice(&0u16.to_le_bytes());
    tail.extend_from_slice(&0u16.to_le_bytes());
    tail.extend_from_slice(&count16.to_le_bytes());
    tail.extend_from_slice(&count16.to_le_bytes());
    tail.extend_from_slice(&cd_size32.to_le_bytes());
    tail.extend_from_slice(&cd_offset32.to_le_bytes());
    tail.extend_from_slice(&0u16.to_le_bytes()); // Comment length

    out.write_all(&tail)
        .await
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    out.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    Ok(zip64_eocd_offset.saturating_add(tail.len() as u64))
}

/// Streams uncompressed `STORE` files directly to `out` in a single 64 KiB read pass per file
/// using `crc32fast::Hasher` and 24-byte ZIP64 data descriptors, writing 0 temporary bytes to disk.
pub async fn stream_store_zip64<W>(
    out: &mut W,
    sources: &[(String, PathBuf)],
    limiter: Option<&AsyncBandwidthLimiter>,
) -> CoreResult<u64>
where
    W: AsyncWrite + Unpin,
{
    let mut central = Vec::with_capacity(sources.len().min(65_536));
    let mut offset = 0u64;
    let mut buf = vec![0u8; STREAM_BUF_BYTES];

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
        // An entry that cannot be named safely is left out, like an unreadable one above.
        // Failing here would end the response mid-stream (the HTTP headers are already sent),
        // leaving the visitor with a truncated archive that holds none of the other files.
        let Ok(clean_name) = sanitize_relative_path(&normalized_name) else {
            continue;
        };
        let Ok(local_hdr) = encode_zip64_streaming_local_header(&clean_name) else {
            continue;
        };
        let entry_offset = offset;

        out.write_all(&local_hdr)
            .await
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        offset = offset.saturating_add(local_hdr.len() as u64);

        let mut crc_hasher = crc32fast::Hasher::new();
        let mut size = 0u64;
        loop {
            let n = src.read(&mut buf).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            if n == 0 {
                break;
            }
            if let Some(lim) = limiter {
                lim.consume(n as u64).await;
            }
            crc_hasher.update(&buf[..n]);
            out.write_all(&buf[..n])
                .await
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            size = size.saturating_add(n as u64);
        }
        offset = offset.saturating_add(size);

        let crc32 = crc_hasher.finalize();
        let dd = encode_zip64_data_descriptor(crc32, size);
        out.write_all(&dd).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        offset = offset.saturating_add(dd.len() as u64);

        central.push(Zip64CentralEntry {
            name: clean_name.into_bytes(),
            crc32,
            size,
            offset: entry_offset,
        });
    }

    write_zip64_central_directory_and_eocd(out, &central, offset).await
}

/// `AsyncWrite` adapter emitting HTTP/1.1 chunked frames (`<hex_len>\r\n<data>\r\n`) directly on poll,
/// allowing `stream_store_zip64` to stream directly over an HTTP `Transfer-Encoding: chunked` socket.
pub struct AsyncChunkedAdapter<'a, W: AsyncWrite + Unpin> {
    inner: &'a mut W,
    framed_buf: Vec<u8>,
    written_pos: usize,
}

impl<'a, W: AsyncWrite + Unpin> AsyncChunkedAdapter<'a, W> {
    pub fn new(inner: &'a mut W) -> Self {
        Self {
            inner,
            framed_buf: Vec::with_capacity(STREAM_BUF_BYTES + 32),
            written_pos: 0,
        }
    }

    fn drain_pending(&mut self, cx: &mut Context<'_>) -> Poll<std::io::Result<()>> {
        while self.written_pos < self.framed_buf.len() {
            let n = match Pin::new(&mut *self.inner)
                .poll_write(cx, &self.framed_buf[self.written_pos..])
            {
                Poll::Ready(Ok(0)) => {
                    return Poll::Ready(Err(std::io::Error::new(
                        std::io::ErrorKind::WriteZero,
                        "HTTP chunked stream closed early",
                    )));
                }
                Poll::Ready(Ok(n)) => n,
                Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
                Poll::Pending => return Poll::Pending,
            };
            self.written_pos += n;
        }
        self.framed_buf.clear();
        self.written_pos = 0;
        Poll::Ready(Ok(()))
    }

    /// Flushes any pending chunk bytes and writes the terminal `0\r\n\r\n` marker.
    pub async fn finish(mut self, io_timeout: Duration) -> CoreResult<()> {
        tokio::time::timeout(io_timeout, async {
            if self.written_pos < self.framed_buf.len() {
                self.inner
                    .write_all(&self.framed_buf[self.written_pos..])
                    .await?;
                self.framed_buf.clear();
                self.written_pos = 0;
            }
            self.inner.write_all(b"0\r\n\r\n").await?;
            self.inner.flush().await
        })
        .await
        .map_err(|_| CoreError::IoError {
            message: "Timed out finalizing chunked HTTP ZIP stream".to_string(),
        })?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })
    }
}

impl<W: AsyncWrite + Unpin> AsyncWrite for AsyncChunkedAdapter<'_, W> {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<std::io::Result<usize>> {
        if buf.is_empty() {
            return Poll::Ready(Ok(0));
        }
        match self.drain_pending(cx) {
            Poll::Ready(Ok(())) => {}
            Poll::Ready(Err(e)) => return Poll::Ready(Err(e)),
            Poll::Pending => return Poll::Pending,
        }
        let take = buf.len().min(STREAM_BUF_BYTES);
        let hdr = format!("{take:X}\r\n");
        self.framed_buf.extend_from_slice(hdr.as_bytes());
        self.framed_buf.extend_from_slice(&buf[..take]);
        self.framed_buf.extend_from_slice(b"\r\n");
        if let Poll::Ready(Err(e)) = self.drain_pending(cx) {
            return Poll::Ready(Err(e));
        }
        Poll::Ready(Ok(take))
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<std::io::Result<()>> {
        match self.drain_pending(cx) {
            Poll::Ready(Ok(())) => Pin::new(&mut *self.inner).poll_flush(cx),
            other => other,
        }
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<std::io::Result<()>> {
        match self.drain_pending(cx) {
            Poll::Ready(Ok(())) => Pin::new(&mut *self.inner).poll_shutdown(cx),
            other => other,
        }
    }
}

/// Recursively collects regular non-symlink files under `root` preserving relative archive paths.
pub async fn collect_zip_sources(root: &Path, prefix: &str, out: &mut Vec<(String, PathBuf)>) {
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
            let mut entries = Vec::new();
            while let Ok(Some(entry)) = rd.next_entry().await {
                entries.push(entry);
            }
            entries.sort_by_key(|e| e.file_name());
            for entry in entries {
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

/// Gives every entry a name of its own. Two shared files or folders may have the same name, and
/// unpacking would then keep only one of them. Upper and lower case count as the same, as on
/// Windows.
pub fn make_zip_names_unique(sources: &mut [(String, PathBuf)]) {
    let mut taken = std::collections::HashSet::new();
    for (name, _) in sources {
        if taken.insert(name.to_lowercase()) {
            continue;
        }
        let file_start = name.rfind('/').map_or(0, |slash| slash + 1);
        let file_end = match name.rfind('.') {
            Some(dot) if dot > file_start => dot,
            _ => name.len(),
        };
        let (stem, extension) = name.split_at(file_end);
        let unique = (1u32..)
            .map(|number| format!("{stem} ({number}){extension}"))
            .find(|candidate| taken.insert(candidate.to_lowercase()));
        *name = unique.expect("there are more numbers than files");
    }
}

/// Estimates the resulting ZIP64 archive byte size from `sources` without reading file contents.
pub async fn estimate_zip_bytes(sources: &[(String, PathBuf)]) -> u64 {
    let mut total = 98u64; // ZIP64 EOCD + Locator + EOCD
    for (zip_name, path) in sources {
        if let Ok(meta) = fs::symlink_metadata(path).await {
            if !meta.file_type().is_symlink() && meta.is_file() {
                total = total
                    .saturating_add(meta.len())
                    .saturating_add(120)
                    .saturating_add((zip_name.len() as u64).saturating_mul(2));
            }
        }
    }
    total
}
