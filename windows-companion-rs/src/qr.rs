//! Pure-Rust ISO/IEC 18004 QR code generator (Byte mode, ECC L, v1..=10,
//! Mask 0) with ASCII half-block and crisp SVG renderers, plus `flippad://`
//! connect URI builder.

use std::fmt;

const CAPACITY_L_BYTES: [usize; 11] = [0, 17, 32, 53, 78, 106, 134, 154, 192, 230, 271];

/// `(total_codewords, ec_codewords_per_block, num_blocks)` for ECC Level L (v1..=10).
const EC_TABLE_L: [(usize, usize, usize); 11] = [
    (0, 0, 0),
    (26, 7, 1),
    (44, 10, 1),
    (70, 15, 1),
    (100, 20, 1),
    (134, 26, 1),
    (172, 18, 2),
    (196, 20, 2),
    (242, 24, 2),
    (292, 30, 2),
    (346, 18, 4),
];

const ALIGNMENT_POS: [&[usize]; 11] = [
    &[],
    &[],
    &[6, 18],
    &[6, 22],
    &[6, 26],
    &[6, 30],
    &[6, 34],
    &[6, 22, 38],
    &[6, 24, 42],
    &[6, 26, 46],
    &[6, 28, 50],
];

/// Error returned when QR encoding exceeds supported capacity (271 bytes).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrError(pub String);

impl fmt::Display for QrError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for QrError {}

/// Boolean QR module matrix (`true` = dark module).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QrMatrix {
    pub version: u8,
    pub size: usize,
    pub modules: Vec<bool>,
}

impl QrMatrix {
    /// Returns the module value at `(x, y)`, or `false` if out of bounds.
    pub fn get(&self, x: usize, y: usize) -> bool {
        if x >= self.size || y >= self.size {
            return false;
        }
        self.modules
            .get(y * self.size + x)
            .copied()
            .unwrap_or(false)
    }
}

fn gf_mul(x: u8, y: u8) -> u8 {
    let mut z: u16 = 0;
    for i in (0..8).rev() {
        z = (z << 1) ^ ((z >> 7) * 0x11d);
        z ^= u16::from((y >> i) & 1) * u16::from(x);
    }
    z as u8
}

fn rs_generator(degree: usize) -> Vec<u8> {
    let mut poly = vec![0u8; degree];
    if degree == 0 {
        return poly;
    }
    poly[degree - 1] = 1;
    let mut root: u8 = 1;
    for _ in 0..degree {
        for j in 0..degree {
            poly[j] = gf_mul(poly[j], root);
            if j + 1 < degree {
                poly[j] ^= poly[j + 1];
            }
        }
        root = gf_mul(root, 0x02);
    }
    poly
}

fn rs_remainder(data: &[u8], ec_len: usize) -> Vec<u8> {
    let generator = rs_generator(ec_len);
    let mut rem = vec![0u8; ec_len];
    if ec_len == 0 {
        return rem;
    }
    for &byte in data {
        let factor = byte ^ rem[0];
        rem.copy_within(1.., 0);
        rem[ec_len - 1] = 0;
        for i in 0..ec_len {
            rem[i] ^= gf_mul(generator[i], factor);
        }
    }
    rem
}

fn push_bits(bits: &mut Vec<u8>, value: usize, len: usize) {
    for i in (0..len).rev() {
        bits.push(((value >> i) & 1) as u8);
    }
}

fn set_func(
    modules: &mut [bool],
    is_func: &mut [bool],
    size: usize,
    x: isize,
    y: isize,
    dark: bool,
) {
    if x < 0 || y < 0 {
        return;
    }
    let ux = x as usize;
    let uy = y as usize;
    if ux >= size || uy >= size {
        return;
    }
    let idx = uy * size + ux;
    modules[idx] = dark;
    is_func[idx] = true;
}

/// Encodes UTF-8 `text` as an ISO/IEC 18004 QR code (Byte mode, ECC L, v1..=10, Mask 0).
pub fn encode_qr(text: &str) -> Result<QrMatrix, QrError> {
    let bytes = text.as_bytes();
    let mut version = 1usize;
    while version <= 10 && bytes.len() > CAPACITY_L_BYTES[version] {
        version += 1;
    }
    if version > 10 {
        return Err(QrError(format!(
            "QR payload too long ({} bytes, max 271)",
            bytes.len()
        )));
    }

    let (total_cw, ec_per_block, num_blocks) = EC_TABLE_L[version];
    let data_cw = total_cw - ec_per_block * num_blocks;

    // Bit stream: mode 0100 (Byte) + char count (8 bits v1..=9, 16 bits v10) + data + terminator.
    let mut bits = Vec::with_capacity(data_cw * 8);
    push_bits(&mut bits, 0b0100, 4);
    push_bits(&mut bits, bytes.len(), if version >= 10 { 16 } else { 8 });
    for &b in bytes {
        push_bits(&mut bits, usize::from(b), 8);
    }
    let max_data_bits = data_cw * 8;
    for _ in 0..4 {
        if bits.len() >= max_data_bits {
            break;
        }
        bits.push(0);
    }
    while bits.len() % 8 != 0 {
        bits.push(0);
    }

    let mut data_bytes = Vec::with_capacity(data_cw);
    for chunk in bits.as_chunks::<8>().0 {
        let mut val = 0u8;
        for &bit in chunk {
            val = (val << 1) | bit;
        }
        data_bytes.push(val);
    }
    const PAD_BYTES: [u8; 2] = [0xEC, 0x11];
    let mut pad_idx = 0usize;
    while data_bytes.len() < data_cw {
        data_bytes.push(PAD_BYTES[pad_idx % 2]);
        pad_idx += 1;
    }

    // Split into RS blocks and compute ECC blocks.
    let short_len = data_cw / num_blocks;
    let long_blocks = data_cw % num_blocks;
    let mut blocks: Vec<&[u8]> = Vec::with_capacity(num_blocks);
    let mut ecc_blocks: Vec<Vec<u8>> = Vec::with_capacity(num_blocks);
    let mut offset = 0usize;
    for b in 0..num_blocks {
        let len = short_len + usize::from(b >= num_blocks - long_blocks);
        let slice = &data_bytes[offset..offset + len];
        offset += len;
        blocks.push(slice);
        ecc_blocks.push(rs_remainder(slice, ec_per_block));
    }

    // Interleave data codewords, then ECC codewords.
    let mut codewords = Vec::with_capacity(total_cw);
    let max_block_len = short_len + usize::from(long_blocks > 0);
    for i in 0..max_block_len {
        for blk in &blocks {
            if let Some(&b) = blk.get(i) {
                codewords.push(b);
            }
        }
    }
    for i in 0..ec_per_block {
        for ecc in &ecc_blocks {
            if let Some(&b) = ecc.get(i) {
                codewords.push(b);
            }
        }
    }

    let size = version * 4 + 17;
    let mut modules = vec![false; size * size];
    let mut is_func = vec![false; size * size];

    // Finder patterns + separators.
    let size_i = size as isize;
    let finders = [(3isize, 3isize), (size_i - 4, 3), (3, size_i - 4)];
    for (cx, cy) in finders {
        for dy in -4..=4isize {
            for dx in -4..=4isize {
                let dist = dx.abs().max(dy.abs());
                set_func(
                    &mut modules,
                    &mut is_func,
                    size,
                    cx + dx,
                    cy + dy,
                    dist != 2 && dist != 4,
                );
            }
        }
    }

    // Timing patterns.
    for i in 0..size {
        if !is_func[6 * size + i] {
            set_func(&mut modules, &mut is_func, size, i as isize, 6, i % 2 == 0);
        }
        if !is_func[i * size + 6] {
            set_func(&mut modules, &mut is_func, size, 6, i as isize, i % 2 == 0);
        }
    }

    // Alignment patterns.
    let align = ALIGNMENT_POS[version];
    for (i, &cx) in align.iter().enumerate() {
        for (j, &cy) in align.iter().enumerate() {
            if (i == 0 && j == 0)
                || (i == 0 && j == align.len() - 1)
                || (i == align.len() - 1 && j == 0)
            {
                continue;
            }
            for dy in -2..=2isize {
                for dx in -2..=2isize {
                    let dark = dx.abs().max(dy.abs()) != 1;
                    set_func(
                        &mut modules,
                        &mut is_func,
                        size,
                        cx as isize + dx,
                        cy as isize + dy,
                        dark,
                    );
                }
            }
        }
    }

    // Reserve format info + dark module.
    for i in 0..=8 {
        if i != 6 {
            if !is_func[8 * size + i] {
                set_func(&mut modules, &mut is_func, size, i as isize, 8, false);
            }
            if !is_func[i * size + 8] {
                set_func(&mut modules, &mut is_func, size, 8, i as isize, false);
            }
        }
    }
    for i in (size - 8)..size {
        if !is_func[8 * size + i] {
            set_func(&mut modules, &mut is_func, size, i as isize, 8, false);
        }
        if !is_func[i * size + 8] {
            set_func(&mut modules, &mut is_func, size, 8, i as isize, false);
        }
    }
    set_func(&mut modules, &mut is_func, size, 8, size_i - 8, true);

    // Version info for v7..=10.
    if version >= 7 {
        let mut rem = version as u32;
        for _ in 0..12 {
            rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
        }
        let v_bits = ((version as u32) << 12) | rem;
        for i in 0..18usize {
            let bit = ((v_bits >> i) & 1) != 0;
            let a = (size - 11 + (i % 3)) as isize;
            let b = (i / 3) as isize;
            set_func(&mut modules, &mut is_func, size, a, b, bit);
            set_func(&mut modules, &mut is_func, size, b, a, bit);
        }
    }

    // Place data bits in zigzag order.
    let mut bit_idx = 0usize;
    let total_data_bits = codewords.len() * 8;
    let mut right = size_i - 1;
    while right >= 1 {
        if right == 6 {
            right = 5;
        }
        for vert in 0..size {
            for j in 0..2isize {
                let x = (right - j) as usize;
                let upward = ((right + 1) & 2) == 0;
                let y = if upward { size - 1 - vert } else { vert };
                let idx = y * size + x;
                if !is_func[idx] {
                    let dark = if bit_idx < total_data_bits {
                        ((codewords[bit_idx >> 3] >> (7 - (bit_idx & 7))) & 1) != 0
                    } else {
                        false
                    };
                    modules[idx] = dark;
                    bit_idx += 1;
                }
            }
        }
        right -= 2;
    }

    // Apply Mask 0: (x + y) % 2 == 0.
    let mask: u32 = 0;
    for y in 0..size {
        for x in 0..size {
            let idx = y * size + x;
            if !is_func[idx] && (x + y) % 2 == 0 {
                modules[idx] = !modules[idx];
            }
        }
    }

    // Write format info bits (ECC L = 01, mask = 000).
    let fmt_data: u32 = (0b01 << 3) | mask;
    let mut fmt_rem = fmt_data;
    for _ in 0..10 {
        fmt_rem = (fmt_rem << 1) ^ ((fmt_rem >> 9) * 0x537);
    }
    let fmt_bits = ((fmt_data << 10) | fmt_rem) ^ 0x5412;

    for i in 0..=5usize {
        modules[i * size + 8] = ((fmt_bits >> i) & 1) != 0;
    }
    modules[7 * size + 8] = ((fmt_bits >> 6) & 1) != 0;
    modules[8 * size + 8] = ((fmt_bits >> 7) & 1) != 0;
    modules[8 * size + 7] = ((fmt_bits >> 8) & 1) != 0;
    for i in 9..15usize {
        modules[8 * size + (14 - i)] = ((fmt_bits >> i) & 1) != 0;
    }

    for i in 0..8usize {
        modules[8 * size + (size - 1 - i)] = ((fmt_bits >> i) & 1) != 0;
    }
    for i in 8..15usize {
        modules[(size - 15 + i) * size + 8] = ((fmt_bits >> i) & 1) != 0;
    }
    modules[(size - 8) * size + 8] = true;

    Ok(QrMatrix {
        version: version as u8,
        size,
        modules,
    })
}

/// Renders a QR code using Unicode half-blocks inverted for dark terminals.
pub fn render_ascii_qr(text: &str, border: usize) -> Result<String, QrError> {
    let matrix = encode_qr(text)?;
    let border2 = border
        .checked_mul(2)
        .ok_or_else(|| QrError(String::from("QR border overflow")))?;
    let total = matrix
        .size
        .checked_add(border2)
        .ok_or_else(|| QrError(String::from("QR size overflow")))?;
    let at = |x: usize, y: usize| -> bool {
        if x < border || y < border {
            return false;
        }
        let mx = x - border;
        let my = y - border;
        matrix.get(mx, my)
    };

    let mut lines = Vec::with_capacity(total.div_ceil(2));
    let mut y = 0usize;
    while y < total {
        let mut row = String::with_capacity(total);
        for x in 0..total {
            let top = at(x, y);
            let bot = y + 1 < total && at(x, y + 1);
            let ch = match (top, bot) {
                (true, true) => ' ',
                (true, false) => '▄',
                (false, true) => '▀',
                (false, false) => '█',
            };
            row.push(ch);
        }
        lines.push(row);
        y += 2;
    }
    Ok(lines.join("\n"))
}

fn xml_escape_attr(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            _ => out.push(ch),
        }
    }
    out
}

/// Renders a crisp inline SVG QR code with XML-escaped `fg` and `bg` attributes.
pub fn render_svg_qr(text: &str, border: usize, fg: &str, bg: &str) -> Result<String, QrError> {
    let matrix = encode_qr(text)?;
    let border2 = border
        .checked_mul(2)
        .ok_or_else(|| QrError(String::from("QR border overflow")))?;
    let total = matrix
        .size
        .checked_add(border2)
        .ok_or_else(|| QrError(String::from("QR size overflow")))?;
    let mut path_data = String::new();
    for y in 0..matrix.size {
        for x in 0..matrix.size {
            if matrix.get(x, y) {
                let px = x + border;
                let py = y + border;
                path_data.push_str(&format!("M{px},{py}h1v1h-1z"));
            }
        }
    }
    let fg_esc = xml_escape_attr(fg);
    let bg_esc = xml_escape_attr(bg);
    Ok(format!(
        "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 {total} {total}\" shape-rendering=\"crispEdges\"><rect width=\"100%\" height=\"100%\" fill=\"{bg_esc}\"/><path d=\"{path_data}\" fill=\"{fg_esc}\"/></svg>"
    ))
}

/// Encodes a query component using WHATWG `URLSearchParams` rules.
fn form_urlencode(value: &str) -> String {
    let mut out = String::with_capacity(value.len());
    for &b in value.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'*' | b'-' | b'.' | b'_' => {
                out.push(b as char);
            }
            b' ' => out.push('+'),
            _ => {
                const HEX: &[u8; 16] = b"0123456789ABCDEF";
                out.push('%');
                out.push(HEX[(b >> 4) as usize] as char);
                out.push(HEX[(b & 0x0F) as usize] as char);
            }
        }
    }
    out
}

/// Builds a `flippad://connect?...` pairing URI matching `qr-gen.js`.
pub fn build_connect_uri(
    lan_ip: Option<&str>,
    tailscale_ip: Option<&str>,
    port: u16,
    web_port: u16,
    pin: Option<&str>,
    fingerprint: Option<&str>,
    host_name: Option<&str>,
) -> String {
    let mut pairs: Vec<(&str, String)> = Vec::with_capacity(7);
    if let Some(lan) = lan_ip.filter(|s| !s.is_empty()) {
        pairs.push(("lan", form_urlencode(lan)));
    }
    if let Some(ts) = tailscale_ip.filter(|s| !s.is_empty()) {
        pairs.push(("ts", form_urlencode(ts)));
    }
    pairs.push(("port", port.to_string()));
    pairs.push(("web", web_port.to_string()));
    if let Some(p) = pin.filter(|s| !s.is_empty()) {
        pairs.push(("pin", form_urlencode(p)));
    }
    if let Some(fp) = fingerprint.filter(|s| !s.is_empty()) {
        pairs.push(("fp", form_urlencode(fp)));
    }
    if let Some(host) = host_name.filter(|s| !s.is_empty()) {
        let truncated: String = host.chars().take(48).collect();
        pairs.push(("host", form_urlencode(&truncated)));
    }

    let query = pairs
        .into_iter()
        .map(|(k, v)| format!("{k}={v}"))
        .collect::<Vec<_>>()
        .join("&");
    format!("flippad://connect?{query}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn connect_uri_and_qr_renderers_match_js_contract() -> Result<(), QrError> {
        let uri = build_connect_uri(
            Some("192.168.1.42"),
            Some("100.64.0.12"),
            37_284,
            37_285,
            Some("4821"),
            Some("AA:BB:CC:DD:EE:FF:00:11"),
            Some("TEST-PC"),
        );
        assert_eq!(
            uri,
            "flippad://connect?lan=192.168.1.42&ts=100.64.0.12&port=37284&web=37285&pin=4821&fp=AA%3ABB%3ACC%3ADD%3AEE%3AFF%3A00%3A11&host=TEST-PC"
        );

        let matrix = encode_qr(&uri)?;
        assert!((4..=10).contains(&matrix.version));
        assert_eq!(matrix.size, usize::from(matrix.version) * 4 + 17);
        assert_eq!(matrix.modules.len(), matrix.size * matrix.size);
        // Dark module at (8, size - 8) must always be true.
        assert!(matrix.get(8, matrix.size - 8));
        // Out-of-bounds returns false safely.
        assert!(!matrix.get(matrix.size, 0));

        let ascii = render_ascii_qr(&uri, 2)?;
        assert!(ascii.contains('█'));

        let svg = render_svg_qr(&uri, 3, "#FF8C00", "#0B0B0D")?;
        assert!(svg.starts_with("<svg xmlns=\"http://www.w3.org/2000/svg\" "));
        assert!(svg.ends_with("</svg>"));
        assert!(svg.contains("fill=\"#FF8C00\""));
        assert!(svg.contains("fill=\"#0B0B0D\""));
        Ok(())
    }

    #[test]
    fn svg_escapes_color_attributes() -> Result<(), QrError> {
        let svg = render_svg_qr("hi", 1, "#fff\" onclick=\"x", "<bad>&'")?;
        assert!(svg.contains("fill=\"#fff&quot; onclick=&quot;x\""));
        assert!(svg.contains("fill=\"&lt;bad&gt;&amp;&#39;\""));
        Ok(())
    }

    #[test]
    fn capacity_boundary_and_version_info() -> Result<(), QrError> {
        let v1 = encode_qr("A")?;
        assert_eq!(v1.version, 1);
        assert_eq!(v1.size, 21);

        let max_ok = encode_qr(&"B".repeat(271))?;
        assert_eq!(max_ok.version, 10);
        assert_eq!(max_ok.size, 57);

        let too_long = encode_qr(&"C".repeat(272));
        assert!(too_long.is_err());

        // Exercises multi-block RS interleaving and version info placement (v7).
        let v7 = encode_qr(&"D".repeat(154))?;
        assert_eq!(v7.version, 7);
        assert_eq!(v7.size, 45);
        Ok(())
    }

    #[test]
    fn urlencode_handles_spaces_and_unicode() {
        let uri = build_connect_uri(None, None, 1, 2, None, None, Some("My PC ~1"));
        assert_eq!(uri, "flippad://connect?port=1&web=2&host=My+PC+%7E1");
    }
}
