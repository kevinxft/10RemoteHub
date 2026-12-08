//! Pure-Rust ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..=10) with SVG output.

/// Version descriptor for ECC Level M (15% error correction).
struct VersionSpec {
    version: usize,
    total_codewords: usize,
    ec_per_block: usize,
    g1_blocks: usize,
    g1_data: usize,
    g2_blocks: usize,
    g2_data: usize,
    alignment: &'static [usize],
}

// Standard ISO/IEC 18004 Table 9 (ECC Level M) for Versions 1..=10.
const VERSIONS_M: [VersionSpec; 10] = [
    VersionSpec { version: 1, total_codewords: 26, ec_per_block: 10, g1_blocks: 1, g1_data: 16, g2_blocks: 0, g2_data: 0, alignment: &[] },
    VersionSpec { version: 2, total_codewords: 44, ec_per_block: 16, g1_blocks: 1, g1_data: 28, g2_blocks: 0, g2_data: 0, alignment: &[6, 18] },
    VersionSpec { version: 3, total_codewords: 70, ec_per_block: 26, g1_blocks: 1, g1_data: 44, g2_blocks: 0, g2_data: 0, alignment: &[6, 22] },
    VersionSpec { version: 4, total_codewords: 100, ec_per_block: 18, g1_blocks: 2, g1_data: 32, g2_blocks: 0, g2_data: 0, alignment: &[6, 26] },
    VersionSpec { version: 5, total_codewords: 134, ec_per_block: 24, g1_blocks: 2, g1_data: 43, g2_blocks: 0, g2_data: 0, alignment: &[6, 30] },
    VersionSpec { version: 6, total_codewords: 172, ec_per_block: 16, g1_blocks: 4, g1_data: 27, g2_blocks: 0, g2_data: 0, alignment: &[6, 34] },
    VersionSpec { version: 7, total_codewords: 196, ec_per_block: 18, g1_blocks: 4, g1_data: 31, g2_blocks: 0, g2_data: 0, alignment: &[6, 22, 38] },
    VersionSpec { version: 8, total_codewords: 242, ec_per_block: 22, g1_blocks: 2, g1_data: 38, g2_blocks: 2, g2_data: 39, alignment: &[6, 24, 42] },
    VersionSpec { version: 9, total_codewords: 292, ec_per_block: 22, g1_blocks: 3, g1_data: 36, g2_blocks: 2, g2_data: 37, alignment: &[6, 26, 46] },
    VersionSpec { version: 10, total_codewords: 346, ec_per_block: 26, g1_blocks: 4, g1_data: 43, g2_blocks: 1, g2_data: 44, alignment: &[6, 28, 50] },
];

fn gf_mul(mut a: u8, mut b: u8) -> u8 {
    let mut res = 0u8;
    for _ in 0..8 {
        if (b & 1) != 0 {
            res ^= a;
        }
        let hi = (a & 0x80) != 0;
        a <<= 1;
        if hi {
            a ^= 0x1D; // primitive poly x^8 + x^4 + x^3 + x^2 + 1 (0x11D)
        }
        b >>= 1;
    }
    res
}

fn rs_generator_poly(degree: usize) -> Vec<u8> {
    let mut poly = vec![1u8];
    let mut root = 1u8;
    for _ in 0..degree {
        let mut next = vec![0u8; poly.len() + 1];
        for (i, &c) in poly.iter().enumerate() {
            next[i] ^= c;
            next[i + 1] ^= gf_mul(c, root);
        }
        poly = next;
        root = gf_mul(root, 2);
    }
    poly
}

fn rs_remainder(data: &[u8], ec_len: usize) -> Vec<u8> {
    let poly = rs_generator_poly(ec_len);
    let mut rem = vec![0u8; ec_len];
    for &b in data {
        let factor = b ^ rem[0];
        rem.rotate_left(1);
        rem[ec_len - 1] = 0;
        for (r, &g) in rem.iter_mut().zip(poly.iter().skip(1)) {
            *r ^= gf_mul(g, factor);
        }
    }
    rem
}

fn push_bits(bits: &mut Vec<bool>, val: u32, count: usize) {
    for i in (0..count).rev() {
        bits.push(((val >> i) & 1) != 0);
    }
}

fn pick_version(byte_len: usize) -> Option<&'static VersionSpec> {
    for spec in &VERSIONS_M {
        let total_data = spec.g1_blocks * spec.g1_data + spec.g2_blocks * spec.g2_data;
        let count_bits = if spec.version <= 9 { 8 } else { 16 };
        let needed_bits = 4 + count_bits + byte_len * 8;
        if needed_bits <= total_data * 8 {
            return Some(spec);
        }
    }
    None
}

fn build_codewords(payload: &[u8], spec: &VersionSpec) -> Vec<u8> {
    let total_data = spec.g1_blocks * spec.g1_data + spec.g2_blocks * spec.g2_data;
    let count_bits = if spec.version <= 9 { 8 } else { 16 };

    let mut bits = Vec::with_capacity(total_data * 8);
    push_bits(&mut bits, 0b0100, 4); // Byte mode
    push_bits(&mut bits, payload.len() as u32, count_bits);
    for &b in payload {
        push_bits(&mut bits, u32::from(b), 8);
    }
    // Terminator (up to 4 zero bits)
    let rem = (total_data * 8).saturating_sub(bits.len());
    bits.extend(std::iter::repeat_n(false, rem.min(4)));
    // Pad to byte boundary
    while bits.len() % 8 != 0 {
        bits.push(false);
    }
    let mut data = Vec::with_capacity(total_data);
    for chunk in bits.chunks_exact(8) {
        let mut b = 0u8;
        for &bit in chunk {
            b = (b << 1) | u8::from(bit);
        }
        data.push(b);
    }
    let pad = [0xECu8, 0x11u8];
    let mut pi = 0usize;
    while data.len() < total_data {
        data.push(pad[pi & 1]);
        pi += 1;
    }

    // Split into RS blocks & interleave
    let mut data_blocks: Vec<&[u8]> = Vec::new();
    let mut ec_blocks: Vec<Vec<u8>> = Vec::new();
    let mut offset = 0usize;
    for _ in 0..spec.g1_blocks {
        let blk = &data[offset..offset + spec.g1_data];
        offset += spec.g1_data;
        ec_blocks.push(rs_remainder(blk, spec.ec_per_block));
        data_blocks.push(blk);
    }
    for _ in 0..spec.g2_blocks {
        let blk = &data[offset..offset + spec.g2_data];
        offset += spec.g2_data;
        ec_blocks.push(rs_remainder(blk, spec.ec_per_block));
        data_blocks.push(blk);
    }

    let max_data = spec.g1_data.max(spec.g2_data);
    let mut out = Vec::with_capacity(spec.total_codewords);
    for i in 0..max_data {
        for blk in &data_blocks {
            if i < blk.len() {
                out.push(blk[i]);
            }
        }
    }
    for i in 0..spec.ec_per_block {
        for ec in &ec_blocks {
            out.push(ec[i]);
        }
    }
    out
}

fn format_bits_m(mask: u32) -> u32 {
    // ECC Level M format indicator = 00
    let data = mask & 0b111;
    let mut rem = data << 10;
    for i in (0..5).rev() {
        if ((rem >> (i + 10)) & 1) != 0 {
            rem ^= 0b101_0011_0111 << i;
        }
    }
    ((data << 10) | rem) ^ 0b101_0100_0001_0010
}

fn version_bits(version: usize) -> u32 {
    let mut rem = (version as u32) << 12;
    for i in (0..6).rev() {
        if ((rem >> (i + 12)) & 1) != 0 {
            rem ^= 0b1_1111_0010_0101 << i;
        }
    }
    ((version as u32) << 12) | rem
}

fn set_function(modules: &mut [bool], is_func: &mut [bool], size: usize, r: usize, c: usize, dark: bool) {
    modules[r * size + c] = dark;
    is_func[r * size + c] = true;
}

fn place_finder(modules: &mut [bool], is_func: &mut [bool], size: usize, top: usize, left: usize) {
    for dr in -1isize..=7 {
        for dc in -1isize..=7 {
            let rr = top as isize + dr;
            let cc = left as isize + dc;
            if rr < 0 || cc < 0 || rr >= size as isize || cc >= size as isize {
                continue;
            }
            let dark = if (0..=6).contains(&dr) && (0..=6).contains(&dc) {
                let d = (dr - 3).abs().max((dc - 3).abs());
                d != 2
            } else {
                false
            };
            set_function(modules, is_func, size, rr as usize, cc as usize, dark);
        }
    }
}

fn place_alignment(modules: &mut [bool], is_func: &mut [bool], size: usize, cr: usize, cc: usize) {
    for dr in -2isize..=2 {
        for dc in -2isize..=2 {
            let d = dr.abs().max(dc.abs());
            set_function(
                modules,
                is_func,
                size,
                (cr as isize + dr) as usize,
                (cc as isize + dc) as usize,
                d != 1,
            );
        }
    }
}

fn draw_format(modules: &mut [bool], is_func: &mut [bool], size: usize, mask: u32) {
    let bits = format_bits_m(mask);
    // Copy 1: around top-left finder
    for i in 0..=5 {
        set_function(modules, is_func, size, 8, i, ((bits >> (14 - i)) & 1) != 0);
    }
    set_function(modules, is_func, size, 8, 7, ((bits >> 8) & 1) != 0);
    set_function(modules, is_func, size, 8, 8, ((bits >> 7) & 1) != 0);
    set_function(modules, is_func, size, 7, 8, ((bits >> 6) & 1) != 0);
    for i in 0..=5 {
        set_function(modules, is_func, size, 5 - i, 8, ((bits >> (5 - i)) & 1) != 0);
    }
    // Copy 2: bottom-left & top-right
    for i in 0..7 {
        set_function(modules, is_func, size, size - 1 - i, 8, ((bits >> (14 - i)) & 1) != 0);
    }
    for i in 0..8 {
        set_function(modules, is_func, size, 8, size - 8 + i, ((bits >> (7 - i)) & 1) != 0);
    }
    // Dark module
    set_function(modules, is_func, size, size - 8, 8, true);
}

fn draw_version_info(modules: &mut [bool], is_func: &mut [bool], size: usize, version: usize) {
    if version < 7 {
        return;
    }
    let bits = version_bits(version);
    for i in 0..18 {
        let dark = ((bits >> i) & 1) != 0;
        let a = size - 11 + (i % 3);
        let b = i / 3;
        set_function(modules, is_func, size, a, b, dark);
        set_function(modules, is_func, size, b, a, dark);
    }
}

fn mask_condition(mask: u32, r: usize, c: usize) -> bool {
    match mask {
        0 => (r + c) % 2 == 0,
        1 => r % 2 == 0,
        2 => c % 3 == 0,
        3 => (r + c) % 3 == 0,
        4 => ((r / 2) + (c / 3)) % 2 == 0,
        5 => ((r * c) % 2) + ((r * c) % 3) == 0,
        6 => (((r * c) % 2) + ((r * c) % 3)) % 2 == 0,
        _ => (((r + c) % 2) + ((r * c) % 3)) % 2 == 0,
    }
}

fn penalty_score(modules: &[bool], size: usize) -> u32 {
    let mut score = 0u32;
    // N1: adjacent same-color runs >= 5 in rows and cols
    for r in 0..size {
        let mut run = 1u32;
        for c in 1..size {
            if modules[r * size + c] == modules[r * size + c - 1] {
                run += 1;
            } else {
                if run >= 5 {
                    score += 3 + (run - 5);
                }
                run = 1;
            }
        }
        if run >= 5 {
            score += 3 + (run - 5);
        }
    }
    for c in 0..size {
        let mut run = 1u32;
        for r in 1..size {
            if modules[r * size + c] == modules[(r - 1) * size + c] {
                run += 1;
            } else {
                if run >= 5 {
                    score += 3 + (run - 5);
                }
                run = 1;
            }
        }
        if run >= 5 {
            score += 3 + (run - 5);
        }
    }
    // N2: 2x2 blocks of same color
    for r in 0..(size - 1) {
        for c in 0..(size - 1) {
            let v = modules[r * size + c];
            if v == modules[r * size + c + 1]
                && v == modules[(r + 1) * size + c]
                && v == modules[(r + 1) * size + c + 1]
            {
                score += 3;
            }
        }
    }
    // N4: dark/light balance
    let dark = modules.iter().filter(|&&b| b).count();
    let total = modules.len();
    let pct = (dark * 100) / total;
    let diff = pct.abs_diff(50) / 5;
    score += (diff as u32) * 10;
    score
}

/// Encode `text` into a QR matrix (`size`, row-major `Vec<bool>` where `true` = dark module).
pub fn encode_qr_matrix(text: &str) -> Result<(usize, Vec<bool>), String> {
    let payload = text.as_bytes();
    let spec = pick_version(payload.len())
        .ok_or_else(|| "二维码内容过长，超出当前版本容量".to_string())?;
    let size = spec.version * 4 + 17;
    let mut base_modules = vec![false; size * size];
    let mut is_func = vec![false; size * size];

    // Timing patterns
    for i in 0..size {
        set_function(&mut base_modules, &mut is_func, size, 6, i, i % 2 == 0);
        set_function(&mut base_modules, &mut is_func, size, i, 6, i % 2 == 0);
    }
    // Finder patterns
    place_finder(&mut base_modules, &mut is_func, size, 0, 0);
    place_finder(&mut base_modules, &mut is_func, size, 0, size - 7);
    place_finder(&mut base_modules, &mut is_func, size, size - 7, 0);
    // Alignment patterns
    // 只跳过与三个定位角重叠的位置；落在时序线上的对齐图形（版本 7 起出现）必须照放，
    // 否则版本 ≥7 的二维码扫不出来。
    let last = spec.alignment.len().saturating_sub(1);
    for (i, &r) in spec.alignment.iter().enumerate() {
        for (j, &c) in spec.alignment.iter().enumerate() {
            let at_finder = (i == 0 && j == 0) || (i == 0 && j == last) || (i == last && j == 0);
            if at_finder {
                continue;
            }
            place_alignment(&mut base_modules, &mut is_func, size, r, c);
        }
    }
    // Reserve format & version info areas before placing data bits
    draw_format(&mut base_modules, &mut is_func, size, 0);
    draw_version_info(&mut base_modules, &mut is_func, size, spec.version);

    // Place codeword bits in zigzag columns right-to-left
    let codewords = build_codewords(payload, spec);
    let mut bit_idx = 0usize;
    let total_bits = codewords.len() * 8;
    let mut right = (size as isize) - 1;
    let mut upward = true;
    while right >= 1 {
        if right == 6 {
            right -= 1; // skip vertical timing column
        }
        for vert in 0..size {
            let r = if upward { size - 1 - vert } else { vert };
            for dx in 0..2 {
                let c = (right - dx) as usize;
                if !is_func[r * size + c] {
                    let dark = if bit_idx < total_bits {
                        let cw = codewords[bit_idx >> 3];
                        ((cw >> (7 - (bit_idx & 7))) & 1) != 0
                    } else {
                        false
                    };
                    base_modules[r * size + c] = dark;
                    bit_idx += 1;
                }
            }
        }
        upward = !upward;
        right -= 2;
    }

    // Choose lowest-penalty mask among 0..8
    let mut best_score = u32::MAX;
    let mut best_modules = base_modules.clone();
    for mask in 0..8u32 {
        let mut cand = base_modules.clone();
        for r in 0..size {
            for c in 0..size {
                if !is_func[r * size + c] && mask_condition(mask, r, c) {
                    cand[r * size + c] = !cand[r * size + c];
                }
            }
        }
        let mut dummy_func = is_func.clone();
        draw_format(&mut cand, &mut dummy_func, size, mask);
        let score = penalty_score(&cand, size);
        if score < best_score {
            best_score = score;
            best_modules = cand;
        }
    }

    Ok((size, best_modules))
}

/// Render `text` as a crisp, self-contained SVG QR code with a 4-module quiet zone.
pub fn encode_qr_svg(text: &str) -> Result<String, String> {
    let (size, modules) = encode_qr_matrix(text)?;
    let quiet = 4usize;
    let dim = size + quiet * 2;
    let mut path = String::with_capacity(modules.len() * 4);
    for r in 0..size {
        for c in 0..size {
            if modules[r * size + c] {
                use std::fmt::Write as _;
                let _ = write!(path, "M{},{}h1v1h-1z", c + quiet, r + quiet);
            }
        }
    }
    Ok(format!(
        r##"<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {dim} {dim}" shape-rendering="crispEdges"><rect width="{dim}" height="{dim}" fill="#ffffff"/><path d="{path}" fill="#111827"/></svg>"##
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generates_valid_svg_for_pairing_uri() {
        let uri = "squirrelremote://192.168.1.25:8765?token=ab12cd34ef567890";
        let (size, modules) = encode_qr_matrix(uri).unwrap();
        assert_eq!(size, 33); // Version 4 (58 bytes <= 64 data bytes for V4-M)
        assert_eq!(modules.len(), 33 * 33);
        // Top-left finder corners must be dark
        assert!(modules[0]);
        assert!(modules[6]);
        assert!(modules[6 * size]);
        assert!(modules[6 * size + 6]);
        // Dark module at (size - 8, 8)
        assert!(modules[(size - 8) * size + 8]);

        let svg = encode_qr_svg(uri).unwrap();
        assert!(svg.starts_with("<svg "));
        assert!(svg.contains("viewBox=\"0 0 41 41\""));
        assert!(svg.ends_with("</svg>"));
    }

    #[test]
    fn format_bits_for_level_m_mask_0_matches_iso18004() {
        // ISO/IEC 18004 Annex C: Level M (00), Mask 0 (000) -> data=00000, BCH=0, XOR 101010000010010
        assert_eq!(format_bits_m(0), 0b101_0100_0001_0010);
    }

    #[test]
    fn version7_places_alignment_patterns_on_timing_lines() {
        let text = "x".repeat(110);
        let (size, m) = encode_qr_matrix(&text).unwrap();
        assert_eq!(size, 45, "110 字节应落在版本 7");
        // 版本 7 对齐图形中心 (6,22)：中心深色、四周一圈浅色。
        assert!(m[6 * size + 22]);
        assert!(!m[6 * size + 21] && !m[6 * size + 23] && !m[5 * size + 22] && !m[7 * size + 22]);
        assert!(m[4 * size + 20] && m[8 * size + 24]);
    }
}
