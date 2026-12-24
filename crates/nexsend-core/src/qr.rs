//! Pure-Rust ISO/IEC 18004 QR Code encoder (Versions 1–10, ECC Level L, Byte mode).
//!
//! Used by `net_web_share` (`/api/v1/qr.svg`) and desktop shells so QR codes are genuinely
//! scannable by Android/iOS cameras rather than synthetic placeholders.

use crate::error::{CoreError, CoreResult};

/// Rendered square QR module matrix.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrMatrix {
    pub version: u8,
    pub size: usize,
    pub modules: Vec<bool>,
}

struct VersionSpec {
    version: u8,
    size: usize,
    max_byte_payload: usize,
    ecc_per_block: usize,
    g1_blocks: usize,
    g1_data_cw: usize,
    g2_blocks: usize,
    g2_data_cw: usize,
    align_coords: &'static [usize],
}

const VERSION_SPECS: &[VersionSpec] = &[
    VersionSpec { version: 1, size: 21, max_byte_payload: 17, ecc_per_block: 7, g1_blocks: 1, g1_data_cw: 19, g2_blocks: 0, g2_data_cw: 0, align_coords: &[] },
    VersionSpec { version: 2, size: 25, max_byte_payload: 32, ecc_per_block: 10, g1_blocks: 1, g1_data_cw: 34, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 18] },
    VersionSpec { version: 3, size: 29, max_byte_payload: 53, ecc_per_block: 15, g1_blocks: 1, g1_data_cw: 55, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 22] },
    VersionSpec { version: 4, size: 33, max_byte_payload: 78, ecc_per_block: 20, g1_blocks: 1, g1_data_cw: 80, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 26] },
    VersionSpec { version: 5, size: 37, max_byte_payload: 106, ecc_per_block: 26, g1_blocks: 1, g1_data_cw: 108, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 30] },
    VersionSpec { version: 6, size: 41, max_byte_payload: 134, ecc_per_block: 18, g1_blocks: 2, g1_data_cw: 68, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 34] },
    VersionSpec { version: 7, size: 45, max_byte_payload: 154, ecc_per_block: 20, g1_blocks: 2, g1_data_cw: 78, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 22, 38] },
    VersionSpec { version: 8, size: 49, max_byte_payload: 192, ecc_per_block: 24, g1_blocks: 2, g1_data_cw: 97, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 24, 42] },
    VersionSpec { version: 9, size: 53, max_byte_payload: 230, ecc_per_block: 30, g1_blocks: 2, g1_data_cw: 116, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 26, 46] },
    VersionSpec { version: 10, size: 57, max_byte_payload: 271, ecc_per_block: 18, g1_blocks: 2, g1_data_cw: 68, g2_blocks: 2, g2_data_cw: 69, align_coords: &[6, 28, 50] },
    VersionSpec { version: 11, size: 61, max_byte_payload: 321, ecc_per_block: 20, g1_blocks: 4, g1_data_cw: 81, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 30, 54] },
    VersionSpec { version: 12, size: 65, max_byte_payload: 367, ecc_per_block: 24, g1_blocks: 2, g1_data_cw: 92, g2_blocks: 2, g2_data_cw: 93, align_coords: &[6, 32, 58] },
    VersionSpec { version: 13, size: 69, max_byte_payload: 425, ecc_per_block: 26, g1_blocks: 4, g1_data_cw: 107, g2_blocks: 0, g2_data_cw: 0, align_coords: &[6, 34, 62] },
    VersionSpec { version: 14, size: 73, max_byte_payload: 458, ecc_per_block: 30, g1_blocks: 3, g1_data_cw: 115, g2_blocks: 1, g2_data_cw: 116, align_coords: &[6, 26, 46, 66] },
    VersionSpec { version: 15, size: 77, max_byte_payload: 520, ecc_per_block: 22, g1_blocks: 5, g1_data_cw: 87, g2_blocks: 1, g2_data_cw: 88, align_coords: &[6, 26, 48, 70] },
    VersionSpec { version: 16, size: 81, max_byte_payload: 586, ecc_per_block: 24, g1_blocks: 5, g1_data_cw: 98, g2_blocks: 1, g2_data_cw: 99, align_coords: &[6, 26, 50, 74] },
    VersionSpec { version: 17, size: 85, max_byte_payload: 644, ecc_per_block: 28, g1_blocks: 1, g1_data_cw: 107, g2_blocks: 5, g2_data_cw: 108, align_coords: &[6, 30, 54, 78] },
    VersionSpec { version: 18, size: 89, max_byte_payload: 718, ecc_per_block: 30, g1_blocks: 5, g1_data_cw: 120, g2_blocks: 1, g2_data_cw: 121, align_coords: &[6, 30, 56, 82] },
];

impl QrMatrix {
    /// Returns whether module `(r, c)` is dark.
    pub fn get(&self, r: usize, c: usize) -> bool {
        self.modules[r * self.size + c]
    }

    /// Encodes arbitrary text in ISO 18004 Byte mode (ECC Level L).
    pub fn encode_text(text: &str) -> CoreResult<Self> {
        let payload = text.as_bytes();
        let max_bytes = VERSION_SPECS
            .last()
            .map(|s| s.max_byte_payload)
            .unwrap_or(0);
        let spec = VERSION_SPECS
            .iter()
            .find(|s| payload.len() <= s.max_byte_payload)
            .ok_or_else(|| CoreError::InvalidConfiguration {
                reason: format!("QR payload too large ({} bytes, max {max_bytes})", payload.len()),
            })?;

        let total_data_cw = spec.g1_blocks * spec.g1_data_cw + spec.g2_blocks * spec.g2_data_cw;
        let bit_cap = total_data_cw * 8;
        let mut bits = Vec::with_capacity(bit_cap);

        push_bits(&mut bits, 0b0100, 4); // Byte mode indicator
        let count_bits = if spec.version >= 10 { 16 } else { 8 };
        push_bits(&mut bits, payload.len() as u32, count_bits);
        for &b in payload {
            push_bits(&mut bits, b as u32, 8);
        }
        // Terminator (up to 4 zeros)
        for _ in 0..4 {
            if bits.len() < bit_cap {
                bits.push(0);
            }
        }
        // Pad to byte boundary
        while bits.len() % 8 != 0 {
            bits.push(0);
        }
        // Pad codewords 0xEC, 0x11
        let pad_bytes = [0xECu8, 0x11u8];
        let mut pad_idx = 0usize;
        while bits.len() < bit_cap {
            push_bits(&mut bits, pad_bytes[pad_idx % 2] as u32, 8);
            pad_idx += 1;
        }

        let mut data_cw = Vec::with_capacity(total_data_cw);
        for chunk in bits.as_chunks::<8>().0 {
            let mut v = 0u8;
            for &b in chunk {
                v = (v << 1) | b;
            }
            data_cw.push(v);
        }

        let codewords = interleave_blocks_with_ecc(&data_cw, spec);
        let size = spec.size;
        let mut modules = vec![false; size * size];
        let mut is_function = vec![false; size * size];

        place_function_patterns(spec, &mut modules, &mut is_function);
        place_data_bits(size, &codewords, &mut modules, &is_function);

        // Select optimal mask (0..=7) minimizing penalty
        let mut best_mask = 0u8;
        let mut best_score = u32::MAX;
        let mut best_modules = modules.clone();

        for mask in 0..8u8 {
            let mut candidate = modules.clone();
            apply_mask(size, mask, &mut candidate, &is_function);
            apply_format_info(size, mask, &mut candidate, &mut vec![false; size * size]);
            let score = penalty_score(size, &candidate);
            if score < best_score {
                best_score = score;
                best_mask = mask;
                best_modules = candidate;
            }
        }
        let _ = best_mask;

        Ok(Self {
            version: spec.version,
            size,
            modules: best_modules,
        })
    }

    /// Renders this QR matrix as a crisp self-contained SVG with quiet zone and optional caption.
    pub fn to_svg(&self, caption: Option<&str>) -> String {
        let cell = 6usize;
        let margin = 24usize; // >= 4-module quiet zone
        let total_w = self.size * cell + margin * 2;
        let extra_h = if caption.is_some() { 26 } else { 0 };
        let total_h = total_w + extra_h;

        let mut rects = String::with_capacity(self.size * self.size * 32);
        for r in 0..self.size {
            for c in 0..self.size {
                if self.get(r, c) {
                    let x = margin + c * cell;
                    let y = margin + r * cell;
                    rects.push_str(&format!(
                        r##"<rect x="{x}" y="{y}" width="{cell}" height="{cell}" fill="#1F1C18"/>"##
                    ));
                }
            }
        }

        let caption_svg = if let Some(text) = caption {
            let text_y = total_w + 10;
            let center_x = total_w / 2;
            let escaped = text
                .replace('&', "&amp;")
                .replace('<', "&lt;")
                .replace('>', "&gt;");
            format!(
                r##"<text x="{center_x}" y="{text_y}" text-anchor="middle" font-family="monospace" font-size="13" font-weight="bold" fill="#486D9A">CODE: {escaped}</text>"##
            )
        } else {
            String::new()
        };

        format!(
            r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {total_w} {total_h}" width="{total_w}" height="{total_h}">
  <rect width="{total_w}" height="{total_h}" rx="16" fill="#FFFFFF"/>
  {rects}
  {caption_svg}
</svg>"##
        )
    }
}

fn push_bits(bits: &mut Vec<u8>, value: u32, len: usize) {
    for i in (0..len).rev() {
        bits.push(((value >> i) & 1) as u8);
    }
}

fn gf_mul(mut x: u8, mut y: u8) -> u8 {
    let mut res = 0u8;
    for _ in 0..8 {
        if (y & 1) != 0 {
            res ^= x;
        }
        let hi = x & 0x80;
        x <<= 1;
        if hi != 0 {
            x ^= 0x1D; // 0x11D reduced
        }
        y >>= 1;
    }
    res
}

fn rs_generator(ecc_len: usize) -> Vec<u8> {
    let mut gen = vec![0u8; ecc_len];
    gen[ecc_len - 1] = 1;
    let mut root = 1u8;
    for _ in 0..ecc_len {
        for j in 0..ecc_len {
            gen[j] = gf_mul(gen[j], root);
            if j + 1 < ecc_len {
                gen[j] ^= gen[j + 1];
            }
        }
        root = gf_mul(root, 0x02);
    }
    gen
}

fn rs_remainder(data: &[u8], gen: &[u8]) -> Vec<u8> {
    let ecc_len = gen.len();
    let mut rem = vec![0u8; ecc_len];
    for &b in data {
        let factor = b ^ rem[0];
        rem.copy_within(1.., 0);
        rem[ecc_len - 1] = 0;
        for (i, &g) in gen.iter().enumerate() {
            rem[i] ^= gf_mul(g, factor);
        }
    }
    rem
}

fn interleave_blocks_with_ecc(data_cw: &[u8], spec: &VersionSpec) -> Vec<u8> {
    let gen = rs_generator(spec.ecc_per_block);
    let mut data_blocks: Vec<&[u8]> = Vec::new();
    let mut ecc_blocks: Vec<Vec<u8>> = Vec::new();

    let mut offset = 0usize;
    for _ in 0..spec.g1_blocks {
        let block = &data_cw[offset..offset + spec.g1_data_cw];
        ecc_blocks.push(rs_remainder(block, &gen));
        data_blocks.push(block);
        offset += spec.g1_data_cw;
    }
    for _ in 0..spec.g2_blocks {
        let block = &data_cw[offset..offset + spec.g2_data_cw];
        ecc_blocks.push(rs_remainder(block, &gen));
        data_blocks.push(block);
        offset += spec.g2_data_cw;
    }

    let max_data_len = spec.g1_data_cw.max(spec.g2_data_cw);
    let mut out = Vec::with_capacity(
        data_cw.len() + (spec.g1_blocks + spec.g2_blocks) * spec.ecc_per_block,
    );
    for col in 0..max_data_len {
        for block in &data_blocks {
            if col < block.len() {
                out.push(block[col]);
            }
        }
    }
    for col in 0..spec.ecc_per_block {
        for ecc in &ecc_blocks {
            out.push(ecc[col]);
        }
    }
    out
}

fn set_func(size: usize, modules: &mut [bool], is_func: &mut [bool], r: isize, c: isize, dark: bool) {
    if r >= 0 && (r as usize) < size && c >= 0 && (c as usize) < size {
        let idx = (r as usize) * size + (c as usize);
        modules[idx] = dark;
        is_func[idx] = true;
    }
}

fn place_function_patterns(spec: &VersionSpec, modules: &mut [bool], is_func: &mut [bool]) {
    let size = spec.size;
    let draw_finder = |top_r: isize, left_c: isize, modules: &mut [bool], is_func: &mut [bool]| {
        for dr in -1isize..=7 {
            for dc in -1isize..=7 {
                let in_outer =
                    (0..=6).contains(&dr) && (0..=6).contains(&dc) && (dr == 0 || dr == 6 || dc == 0 || dc == 6);
                let in_inner = (2..=4).contains(&dr) && (2..=4).contains(&dc);
                set_func(size, modules, is_func, top_r + dr, left_c + dc, in_outer || in_inner);
            }
        }
    };

    draw_finder(0, 0, modules, is_func);
    draw_finder(0, (size - 7) as isize, modules, is_func);
    draw_finder((size - 7) as isize, 0, modules, is_func);

    // Timing patterns
    for i in 8..(size - 8) {
        set_func(size, modules, is_func, 6, i as isize, i % 2 == 0);
        set_func(size, modules, is_func, i as isize, 6, i % 2 == 0);
    }

    // Alignment patterns
    for &ar in spec.align_coords {
        for &ac in spec.align_coords {
            if (ar == 6 && (ac == 6 || ac == size - 7)) || (ar == size - 7 && ac == 6) {
                continue;
            }
            for dr in -2isize..=2 {
                for dc in -2isize..=2 {
                    let dark = dr.abs() == 2 || dc.abs() == 2 || (dr == 0 && dc == 0);
                    set_func(
                        size,
                        modules,
                        is_func,
                        ar as isize + dr,
                        ac as isize + dc,
                        dark,
                    );
                }
            }
        }
    }

    // Reserve format info areas & dark module
    let mut dummy = vec![false; size * size];
    apply_format_info(size, 0, &mut dummy, is_func);
    set_func(size, modules, is_func, (size - 8) as isize, 8, true);

    // Version info for versions >= 7
    if spec.version >= 7 {
        let mut rem = spec.version as u32;
        for _ in 0..12 {
            rem = (rem << 1) ^ (((rem >> 11) & 1) * 0x1F25);
        }
        let bits = ((spec.version as u32) << 12) | rem;
        for i in 0..18usize {
            let dark = ((bits >> i) & 1) != 0;
            let a = (size - 11 + i % 3) as isize;
            let b = (i / 3) as isize;
            set_func(size, modules, is_func, a, b, dark);
            set_func(size, modules, is_func, b, a, dark);
        }
    }
}

fn apply_format_info(size: usize, mask: u8, modules: &mut [bool], is_func: &mut [bool]) {
    let data = ((0b01u32) << 3) | (mask as u32); // ECC Level L = 01
    let mut rem = data;
    for _ in 0..10 {
        rem = (rem << 1) ^ (((rem >> 9) & 1) * 0x537);
    }
    let bits = ((data << 10) | rem) ^ 0x5412;

    for i in 0..=5 {
        let d = ((bits >> (14 - i)) & 1) != 0;
        set_func(size, modules, is_func, 8, i as isize, d);
    }
    set_func(size, modules, is_func, 8, 7, ((bits >> 8) & 1) != 0);
    set_func(size, modules, is_func, 8, 8, ((bits >> 7) & 1) != 0);
    set_func(size, modules, is_func, 7, 8, ((bits >> 6) & 1) != 0);
    for i in 9..15 {
        let d = ((bits >> (14 - i)) & 1) != 0;
        set_func(size, modules, is_func, (14 - i) as isize, 8, d);
    }

    for i in 0..7 {
        let d = ((bits >> (14 - i)) & 1) != 0;
        set_func(size, modules, is_func, (size - 1 - i) as isize, 8, d);
    }
    for i in 7..15 {
        let d = ((bits >> (14 - i)) & 1) != 0;
        set_func(size, modules, is_func, 8, (size - 15 + i) as isize, d);
    }
    set_func(size, modules, is_func, (size - 8) as isize, 8, true);
}

fn place_data_bits(size: usize, codewords: &[u8], modules: &mut [bool], is_func: &[bool]) {
    let mut bit_idx = 0usize;
    let total_bits = codewords.len() * 8;
    let mut right = (size - 1) as isize;

    while right >= 1 {
        if right == 6 {
            right = 5;
        }
        let upward = ((size as isize - 1 - right) / 2) % 2 == 0;
        for step in 0..size {
            let r = if upward { size - 1 - step } else { step };
            for dx in 0..2isize {
                let c = (right - dx) as usize;
                let idx = r * size + c;
                if !is_func[idx] {
                    let bit = if bit_idx < total_bits {
                        ((codewords[bit_idx / 8] >> (7 - (bit_idx % 8))) & 1) != 0
                    } else {
                        false
                    };
                    modules[idx] = bit;
                    bit_idx += 1;
                }
            }
        }
        right -= 2;
    }
}

fn apply_mask(size: usize, mask: u8, modules: &mut [bool], is_func: &[bool]) {
    for r in 0..size {
        for c in 0..size {
            let idx = r * size + c;
            if is_func[idx] {
                continue;
            }
            let invert = match mask {
                0 => (r + c) % 2 == 0,
                1 => r % 2 == 0,
                2 => c % 3 == 0,
                3 => (r + c) % 3 == 0,
                4 => (r / 2 + c / 3) % 2 == 0,
                5 => (r * c) % 2 + (r * c) % 3 == 0,
                6 => ((r * c) % 2 + (r * c) % 3) % 2 == 0,
                _ => ((r + c) % 2 + (r * c) % 3) % 2 == 0,
            };
            if invert {
                modules[idx] = !modules[idx];
            }
        }
    }
}

fn penalty_score(size: usize, modules: &[bool]) -> u32 {
    let mut penalty = 0u32;
    // Rule 1: runs of 5+ same-color modules in rows and columns
    for r in 0..size {
        let mut run = 1u32;
        for c in 1..size {
            if modules[r * size + c] == modules[r * size + c - 1] {
                run += 1;
                if run == 5 {
                    penalty += 3;
                } else if run > 5 {
                    penalty += 1;
                }
            } else {
                run = 1;
            }
        }
    }
    for c in 0..size {
        let mut run = 1u32;
        for r in 1..size {
            if modules[r * size + c] == modules[(r - 1) * size + c] {
                run += 1;
                if run == 5 {
                    penalty += 3;
                } else if run > 5 {
                    penalty += 1;
                }
            } else {
                run = 1;
            }
        }
    }
    // Rule 2: 2x2 blocks
    for r in 0..(size - 1) {
        for c in 0..(size - 1) {
            let color = modules[r * size + c];
            if modules[r * size + c + 1] == color
                && modules[(r + 1) * size + c] == color
                && modules[(r + 1) * size + c + 1] == color
            {
                penalty += 3;
            }
        }
    }
    // Rule 4: dark ratio balance
    let dark_count = modules.iter().filter(|&&b| b).count();
    let pct = (dark_count * 100) / (size * size);
    let diff = ((pct as isize - 50).abs() / 5) as u32;
    penalty += diff * 10;
    penalty
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_specs_match_module_and_codeword_capacities() {
        for spec in VERSION_SPECS {
            assert_eq!(spec.size, 17 + 4 * spec.version as usize);
            let mut modules = vec![false; spec.size * spec.size];
            let mut is_func = vec![false; spec.size * spec.size];
            place_function_patterns(spec, &mut modules, &mut is_func);
            let data_module_count = is_func.iter().filter(|&&f| !f).count();
            let total_data_cw =
                spec.g1_blocks * spec.g1_data_cw + spec.g2_blocks * spec.g2_data_cw;
            let total_cw =
                total_data_cw + (spec.g1_blocks + spec.g2_blocks) * spec.ecc_per_block;
            assert_eq!(
                data_module_count / 8,
                total_cw,
                "version {} codeword mismatch",
                spec.version
            );
            let header_bits = if spec.version >= 10 { 20 } else { 12 };
            assert_eq!(
                spec.max_byte_payload,
                (total_data_cw * 8 - header_bits) / 8,
                "version {} byte capacity mismatch",
                spec.version
            );
        }
    }

    #[test]
    fn encodes_large_pairing_uri_past_version_10() {
        let long_uri = format!(
            "nexsend://pair?id=dev-123456&name={}&host=192.168.100.250&port=42731&fp={}",
            "VeryLongFriendlyDeviceNameForTestingQrCapacity".repeat(4),
            "a".repeat(64)
        );
        assert!(long_uri.len() > 271 && long_uri.len() <= 718);
        let qr = QrMatrix::encode_text(&long_uri).expect("large URI should encode cleanly");
        assert!(qr.size >= 61 && qr.size <= 89);
        let svg = qr.to_svg(Some("Pair"));
        assert!(svg.contains("<svg") && svg.contains("Pair"));

        let too_long = "x".repeat(719);
        assert!(QrMatrix::encode_text(&too_long).is_err());
    }

    #[test]
    fn format_info_matches_iso18004_table_c1_across_versions() {
        const VALID_ECC_L_FORMAT_WORDS: [u16; 8] = [
            0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976,
        ];

        let mut samples = vec![
            "http://192.168.1.50:53320".to_string(),
            "nexsend://pair?ip=192.168.1.42&port=53319&id=DEV-1234&pk=0123456789abcdef0123456789abcdef&name=Workstation&code=482-910&pf=windows&ff=desktop".to_string(),
            "http://192.168.1.50:53320/#nexsend-pair=nexsend%3A%2F%2Fpair%3Fip%3D192.168.1.50%26port%3D53319%26id%3DDEV123%26pk%3Daaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa%26name%3DPixel%25209%26code%3D482-910".to_string(),
        ];
        for spec in VERSION_SPECS {
            samples.push("A".repeat(spec.max_byte_payload));
        }

        for payload in samples {
            let qr = QrMatrix::encode_text(&payload).expect("encode payload");
            let s = qr.size;
            let mut copy1 = 0u16;
            let copy1_coords = [
                (8, 0), (8, 1), (8, 2), (8, 3), (8, 4), (8, 5),
                (8, 7), (8, 8), (7, 8),
                (5, 8), (4, 8), (3, 8), (2, 8), (1, 8), (0, 8),
            ];
            for (r, c) in copy1_coords {
                copy1 = (copy1 << 1) | u16::from(qr.get(r, c));
            }

            let mut copy2 = 0u16;
            for i in 0..7 {
                copy2 = (copy2 << 1) | u16::from(qr.get(s - 1 - i, 8));
            }
            for i in 7..15 {
                copy2 = (copy2 << 1) | u16::from(qr.get(8, s - 15 + i));
            }

            assert_eq!(copy1, copy2, "format info copies must match for v{}", qr.version);
            assert!(
                VALID_ECC_L_FORMAT_WORDS.contains(&copy1),
                "format info 0x{copy1:04X} for v{} is invalid under ISO 18004 Table C.1",
                qr.version
            );
            assert!(qr.get(s - 8, 8), "dark module missing for v{}", qr.version);
        }
    }
}
