//! Portable Safe Vault (`NXVLT2`) cryptographic streaming format shared across Desktop and Mobile.
//! Uses RFC 8018 PBKDF2-HMAC-SHA256 for master key derivation and per-file subkeys with
//! chunked ChaCha20-Poly1305 AEAD (`chunk_index_le || is_final_flag` authenticated AAD).

use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Key, Nonce,
};
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::Path;
use zeroize::Zeroize;

pub const VAULT_MAGIC_V1: &[u8; 6] = b"NXVLT1";
pub const VAULT_MAGIC_V2: &[u8; 6] = b"NXVLT2";
pub const VAULT_CHUNK_SIZE: usize = 64 * 1024;
pub const VAULT_PBKDF2_ROUNDS: u32 = 100_000;

pub fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut padded_key = [0u8; 64];
    if key.len() > 64 {
        let hashed = Sha256::digest(key);
        padded_key[..32].copy_from_slice(&hashed);
    } else {
        padded_key[..key.len()].copy_from_slice(key);
    }

    let mut ipad = [0x36u8; 64];
    let mut opad = [0x5cu8; 64];
    for i in 0..64 {
        ipad[i] ^= padded_key[i];
        opad[i] ^= padded_key[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let inner_hash = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_hash);
    let out: [u8; 32] = outer.finalize().into();

    padded_key.zeroize();
    ipad.zeroize();
    opad.zeroize();
    out
}

/// RFC 8018 PBKDF2-HMAC-SHA256 deriving a 256-bit Safe Vault key.
pub fn derive_vault_key_pbkdf2(pin: &str, salt: &[u8], iterations: u32) -> [u8; 32] {
    let rounds = iterations.max(1);
    let mut msg = Vec::with_capacity(salt.len() + 4);
    msg.extend_from_slice(salt);
    msg.extend_from_slice(&1u32.to_be_bytes());

    let mut u = hmac_sha256(pin.as_bytes(), &msg);
    let mut dk = u;
    for _ in 1..rounds {
        u = hmac_sha256(pin.as_bytes(), &u);
        for (acc, byte) in dk.iter_mut().zip(u.iter()) {
            *acc ^= *byte;
        }
    }
    u.zeroize();
    msg.zeroize();
    dk
}

/// Legacy v1 KDF retained solely for migrating/reading older vaults.
pub fn derive_vault_key_legacy(pin: &str, salt: &[u8]) -> [u8; 32] {
    let mut initial = blake3::Hasher::new();
    initial.update(b"NEXSEND-VAULT-KDF-V1");
    initial.update(salt);
    initial.update(pin.as_bytes());
    let mut state: [u8; 32] = initial.finalize().into();
    for _ in 0..50_000 {
        let mut round = blake3::Hasher::new_keyed(&state);
        round.update(salt);
        state = round.finalize().into();
    }
    state
}

pub fn derive_file_subkey(master_key: &[u8; 32], file_salt: &[u8; 16]) -> [u8; 32] {
    let mut h = blake3::Hasher::new_keyed(master_key);
    h.update(b"NEXSEND-VAULT-FILE-V2");
    h.update(file_salt);
    h.finalize().into()
}

pub fn compute_verifier(key: &[u8; 32]) -> String {
    let mut h = blake3::Hasher::new_keyed(key);
    h.update(b"NEXSEND-VAULT-VERIFY");
    h.finalize().to_hex().to_string()
}

pub fn constant_time_eq_hex(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn make_chunk_aad(chunk_idx: u64, is_final: bool) -> [u8; 9] {
    let mut aad = [0u8; 9];
    aad[..8].copy_from_slice(&chunk_idx.to_le_bytes());
    aad[8] = if is_final { 1 } else { 0 };
    aad
}

fn read_full_or_eof(reader: &mut File, buf: &mut [u8]) -> Result<usize, String> {
    let mut offset = 0usize;
    while offset < buf.len() {
        let n = reader.read(&mut buf[offset..]).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        offset += n;
    }
    Ok(offset)
}

/// Streams `src` into an authenticated `NXVLT2` ChaCha20-Poly1305 vault file at `dst`.
pub fn stream_encrypt_file_v2(
    master_key: &[u8; 32],
    src: &Path,
    dst: &Path,
) -> Result<(), String> {
    let file_salt: [u8; 16] = rand::random();
    let mut subkey = derive_file_subkey(master_key, &file_salt);
    let cipher = ChaCha20Poly1305::new(Key::from_slice(&subkey));
    let nonce_prefix: [u8; 4] = rand::random();
    let tmp_dst = dst.with_extension(format!("nexvault.tmp.{}", rand::random::<u32>()));

    let res = (|| -> Result<(), String> {
        if let Some(parent) = tmp_dst.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        let mut in_f = File::open(src).map_err(|e| e.to_string())?;
        let mut out_f = File::create(&tmp_dst).map_err(|e| e.to_string())?;
        out_f.write_all(VAULT_MAGIC_V2).map_err(|e| e.to_string())?;
        out_f.write_all(&file_salt).map_err(|e| e.to_string())?;
        out_f.write_all(&nonce_prefix).map_err(|e| e.to_string())?;

        let mut buf = vec![0u8; VAULT_CHUNK_SIZE + 1];
        let mut chunk_idx = 0u64;

        let mut carry = read_full_or_eof(&mut in_f, &mut buf[..VAULT_CHUNK_SIZE])?;
        loop {
            let mut next_buf = vec![0u8; VAULT_CHUNK_SIZE];
            let next_n = read_full_or_eof(&mut in_f, &mut next_buf)?;
            let is_final = next_n == 0;
            let mut nonce_bytes = [0u8; 12];
            nonce_bytes[..4].copy_from_slice(&nonce_prefix);
            nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());
            let aad = make_chunk_aad(chunk_idx, is_final);
            let ct = cipher
                .encrypt(
                    Nonce::from_slice(&nonce_bytes),
                    Payload {
                        msg: &buf[..carry],
                        aad: &aad,
                    },
                )
                .map_err(|_| "Vault encryption failed".to_string())?;
            out_f
                .write_all(&(ct.len() as u32).to_le_bytes())
                .map_err(|e| e.to_string())?;
            out_f.write_all(&ct).map_err(|e| e.to_string())?;
            chunk_idx += 1;

            if is_final {
                next_buf.zeroize();
                break;
            }
            buf[..next_n].copy_from_slice(&next_buf[..next_n]);
            next_buf.zeroize();
            carry = next_n;
        }
        buf.zeroize();
        out_f.sync_all().map_err(|e| e.to_string())?;
        Ok(())
    })();

    subkey.zeroize();

    if let Err(err) = res {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err);
    }
    if let Err(err) = fs::rename(&tmp_dst, dst) {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err.to_string());
    }
    Ok(())
}

/// Decrypts an `NXVLT2` (or legacy `NXVLT1`) vault file at `src` into `dst`.
pub fn stream_decrypt_file(
    master_key: &[u8; 32],
    src: &Path,
    dst: &Path,
) -> Result<(), String> {
    let mut in_f = File::open(src).map_err(|e| e.to_string())?;
    let mut magic = [0u8; 6];
    in_f.read_exact(&mut magic).map_err(|e| e.to_string())?;

    let tmp_dst = dst.with_extension(format!("restore.tmp.{}", rand::random::<u32>()));
    if let Some(parent) = tmp_dst.parent() {
        fs::create_dir_all(parent).map_err(|e| e.to_string())?;
    }
    let res = if &magic == VAULT_MAGIC_V2 {
        let mut rest_hdr = [0u8; 20];
        in_f.read_exact(&mut rest_hdr).map_err(|e| e.to_string())?;
        let mut file_salt = [0u8; 16];
        file_salt.copy_from_slice(&rest_hdr[..16]);
        let mut nonce_prefix = [0u8; 4];
        nonce_prefix.copy_from_slice(&rest_hdr[16..20]);

        let mut subkey = derive_file_subkey(master_key, &file_salt);
        let r = decrypt_chunks_v2(&subkey, &nonce_prefix, &mut in_f, &tmp_dst);
        subkey.zeroize();
        r
    } else if &magic == VAULT_MAGIC_V1 {
        let mut nonce_prefix = [0u8; 4];
        in_f.read_exact(&mut nonce_prefix)
            .map_err(|e| e.to_string())?;
        decrypt_chunks_v1(master_key, &nonce_prefix, &mut in_f, &tmp_dst)
    } else {
        Err("Corrupted Safe Vault file header.".to_string())
    };

    if let Err(err) = res {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err);
    }
    if let Err(err) = fs::rename(&tmp_dst, dst) {
        let _ = fs::remove_file(&tmp_dst);
        return Err(err.to_string());
    }
    Ok(())
}

fn decrypt_chunks_v2(
    file_key: &[u8; 32],
    nonce_prefix: &[u8; 4],
    in_f: &mut File,
    tmp_dst: &Path,
) -> Result<(), String> {
    let cipher = ChaCha20Poly1305::new(Key::from_slice(file_key));
    let mut out_f = File::create(tmp_dst).map_err(|e| e.to_string())?;
    let mut chunk_idx = 0u64;
    let mut len_buf = [0u8; 4];
    let mut saw_final = false;

    loop {
        match in_f.read_exact(&mut len_buf) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                if saw_final {
                    break;
                }
                return Err("Vault file is truncated or incomplete.".to_string());
            }
            Err(e) => return Err(e.to_string()),
        }
        if saw_final {
            return Err("Unexpected trailing data after final Safe Vault chunk.".to_string());
        }
        let ct_len = u32::from_le_bytes(len_buf) as usize;
        if ct_len > VAULT_CHUNK_SIZE + 1024 {
            return Err("Invalid Safe Vault chunk length.".to_string());
        }
        let mut ct = vec![0u8; ct_len];
        in_f.read_exact(&mut ct).map_err(|e| e.to_string())?;

        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[..4].copy_from_slice(nonce_prefix);
        nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());

        let aad_non_final = make_chunk_aad(chunk_idx, false);
        let aad_final = make_chunk_aad(chunk_idx, true);

        let pt = if let Ok(p) = cipher.decrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: ct.as_slice(),
                aad: &aad_non_final,
            },
        ) {
            p
        } else if let Ok(p) = cipher.decrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: ct.as_slice(),
                aad: &aad_final,
            },
        ) {
            saw_final = true;
            p
        } else {
            return Err("Vault decryption failed — wrong PIN or tampered file.".to_string());
        };
        out_f.write_all(&pt).map_err(|e| e.to_string())?;
        chunk_idx += 1;
    }
    out_f.sync_all().map_err(|e| e.to_string())
}

fn decrypt_chunks_v1(
    master_key: &[u8; 32],
    nonce_prefix: &[u8; 4],
    in_f: &mut File,
    tmp_dst: &Path,
) -> Result<(), String> {
    let cipher = ChaCha20Poly1305::new(Key::from_slice(master_key));
    let mut out_f = File::create(tmp_dst).map_err(|e| e.to_string())?;
    let mut chunk_idx = 0u64;
    let mut len_buf = [0u8; 4];
    loop {
        match in_f.read_exact(&mut len_buf) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.to_string()),
        }
        let ct_len = u32::from_le_bytes(len_buf) as usize;
        if ct_len > VAULT_CHUNK_SIZE + 1024 {
            return Err("Invalid Safe Vault chunk length.".to_string());
        }
        let mut ct = vec![0u8; ct_len];
        in_f.read_exact(&mut ct).map_err(|e| e.to_string())?;
        let mut nonce_bytes = [0u8; 12];
        nonce_bytes[..4].copy_from_slice(nonce_prefix);
        nonce_bytes[4..12].copy_from_slice(&chunk_idx.to_le_bytes());
        let pt = cipher
            .decrypt(Nonce::from_slice(&nonce_bytes), ct.as_slice())
            .map_err(|_| "Vault decryption failed — wrong PIN or tampered file.".to_string())?;
        out_f.write_all(&pt).map_err(|e| e.to_string())?;
        chunk_idx += 1;
    }
    out_f.sync_all().map_err(|e| e.to_string())
}
