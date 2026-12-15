pub const ADB_HEADER_SIZE: usize = 24;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FastbootTag {
    Info = 1,
    Text = 2,
    Okay = 3,
    Data = 4,
    Fail = 5,
    Unknown = 0,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FastbootPacket {
    pub tag: FastbootTag,
    pub payload: String,
}

/// Computes the ADB wire payload checksum (32-bit wrapping byte sum) with an
/// 8-way unrolled loop that auto-vectorizes cleanly to SSE2/AVX2/NEON/WASM SIMD.
#[inline]
pub fn adb_payload_checksum(payload: &[u8]) -> u32 {
    let mut s0: u32 = 0;
    let mut s1: u32 = 0;
    let mut s2: u32 = 0;
    let mut s3: u32 = 0;
    let mut s4: u32 = 0;
    let mut s5: u32 = 0;
    let mut s6: u32 = 0;
    let mut s7: u32 = 0;

    let (chunks, rem) = payload.as_chunks::<8>();
    for c in chunks {
        s0 = s0.wrapping_add(u32::from(c[0]));
        s1 = s1.wrapping_add(u32::from(c[1]));
        s2 = s2.wrapping_add(u32::from(c[2]));
        s3 = s3.wrapping_add(u32::from(c[3]));
        s4 = s4.wrapping_add(u32::from(c[4]));
        s5 = s5.wrapping_add(u32::from(c[5]));
        s6 = s6.wrapping_add(u32::from(c[6]));
        s7 = s7.wrapping_add(u32::from(c[7]));
    }
    let mut total = s0
        .wrapping_add(s1)
        .wrapping_add(s2)
        .wrapping_add(s3)
        .wrapping_add(s4)
        .wrapping_add(s5)
        .wrapping_add(s6)
        .wrapping_add(s7);
    for &b in rem {
        total = total.wrapping_add(u32::from(b));
    }
    total
}

pub fn encode_adb_header(
    command: u32,
    arg0: u32,
    arg1: u32,
    payload: &[u8],
) -> [u8; ADB_HEADER_SIZE] {
    let mut hdr = [0u8; ADB_HEADER_SIZE];
    let checksum = adb_payload_checksum(payload);
    let magic = !command;
    hdr[0..4].copy_from_slice(&command.to_le_bytes());
    hdr[4..8].copy_from_slice(&arg0.to_le_bytes());
    hdr[8..12].copy_from_slice(&arg1.to_le_bytes());
    hdr[12..16].copy_from_slice(&(payload.len() as u32).to_le_bytes());
    hdr[16..20].copy_from_slice(&checksum.to_le_bytes());
    hdr[20..24].copy_from_slice(&magic.to_le_bytes());
    hdr
}

pub fn verify_adb_header(header: &[u8]) -> Option<(u32, u32, u32, u32, u32)> {
    if header.len() < ADB_HEADER_SIZE {
        return None;
    }
    let cmd = u32::from_le_bytes([header[0], header[1], header[2], header[3]]);
    let arg0 = u32::from_le_bytes([header[4], header[5], header[6], header[7]]);
    let arg1 = u32::from_le_bytes([header[8], header[9], header[10], header[11]]);
    let data_len = u32::from_le_bytes([header[12], header[13], header[14], header[15]]);
    let data_crc = u32::from_le_bytes([header[16], header[17], header[18], header[19]]);
    let magic = u32::from_le_bytes([header[20], header[21], header[22], header[23]]);
    if !cmd != magic {
        return None;
    }
    Some((cmd, arg0, arg1, data_len, data_crc))
}

#[inline]
pub fn classify_fastboot_tag(raw: &[u8]) -> FastbootTag {
    if raw.len() < 4 {
        return FastbootTag::Unknown;
    }
    match &raw[0..4] {
        b"INFO" => FastbootTag::Info,
        b"TEXT" => FastbootTag::Text,
        b"OKAY" => FastbootTag::Okay,
        b"DATA" => FastbootTag::Data,
        b"FAIL" => FastbootTag::Fail,
        _ => FastbootTag::Unknown,
    }
}

pub fn parse_fastboot_packet(raw: &[u8]) -> Option<FastbootPacket> {
    if raw.len() < 4 {
        return None;
    }
    let tag = classify_fastboot_tag(raw);
    let mut end = raw.len();
    while end > 4 && raw[end - 1] == 0 {
        end -= 1;
    }
    let payload = String::from_utf8_lossy(&raw[4..end]).into_owned();
    Some(FastbootPacket { tag, payload })
}

pub fn parse_fastboot_size(raw: &str) -> Option<u64> {
    let t = raw.trim();
    if t.is_empty() {
        return None;
    }
    if let Some(hex) = t.strip_prefix("0x").or_else(|| t.strip_prefix("0X")) {
        u64::from_str_radix(hex, 16).ok()
    } else {
        t.parse::<u64>().ok()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn adb_checksum_and_header_roundtrip() {
        let payload: Vec<u8> = (0..1031).map(|i| (i % 251) as u8).collect();
        let expected: u32 = payload.iter().map(|&b| u32::from(b)).sum();
        assert_eq!(adb_payload_checksum(&payload), expected);

        let hdr = encode_adb_header(0x4554_5257, 11, 42, &payload);
        let parsed = verify_adb_header(&hdr).expect("valid adb header");
        assert_eq!(parsed, (0x4554_5257, 11, 42, 1031, expected));
    }

    #[test]
    fn fastboot_packet_and_size_parsing() {
        let p = parse_fastboot_packet(b"DATA00100000\0\0").expect("packet");
        assert_eq!(p.tag, FastbootTag::Data);
        assert_eq!(p.payload, "00100000");
        assert_eq!(parse_fastboot_size("0x10000000"), Some(256 * 1024 * 1024));
        assert_eq!(parse_fastboot_size("536870912"), Some(536_870_912));
        assert_eq!(parse_fastboot_size(""), None);
    }
}
