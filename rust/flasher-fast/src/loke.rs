pub const PIT_MAGIC: u32 = 0x1234_9876;
pub const PIT_HEADER_SIZE: usize = 28;
pub const PIT_ENTRY_SIZE: usize = 132;
pub const PIT_STRING_LEN: usize = 32;
pub const MAX_PIT_ENTRIES: usize = 1024;

pub const LOKE_CONTROL_PACKET_SIZE: usize = 1024;
pub const LOKE_RESPONSE_SIZE: usize = 8;
pub const LOKE_SLICE_ALIGNMENT: u32 = 0x20000;
pub const LOKE_STATUS_FAIL: u32 = 0xffff_ffff;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PitEntry {
    pub binary_type: u32,
    pub device_type: u32,
    pub identifier: u32,
    pub attributes: u32,
    pub update_attributes: u32,
    pub block_size_or_offset: u32,
    pub block_count: u32,
    pub file_offset: u32,
    pub file_size: u32,
    pub partition_name: String,
    pub flash_filename: String,
    pub fota_filename: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PitData {
    pub magic: u32,
    pub entry_count: u32,
    pub unknown1: u32,
    pub unknown2: u32,
    pub entries: Vec<PitEntry>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LokeResponse {
    pub response_type: u32,
    pub value: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LokeError {
    TruncatedPit { needed: usize, actual: usize },
    InvalidPitMagic(u32),
    InvalidPitEntryCount(u32),
    ShortResponse(usize),
    DeviceFail(i32),
    UnexpectedResponseType { expected: u32, actual: u32 },
    InvalidSliceSize(u32),
}

impl std::fmt::Display for LokeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::TruncatedPit { needed, actual } => {
                write!(f, "PIT truncated: need {needed} B, got {actual} B")
            }
            Self::InvalidPitMagic(m) => write!(f, "Invalid PIT magic: 0x{m:08x}"),
            Self::InvalidPitEntryCount(n) => {
                write!(f, "PIT entryCount {n} exceeds {MAX_PIT_ENTRIES}")
            }
            Self::ShortResponse(n) => {
                write!(
                    f,
                    "Expected {LOKE_RESPONSE_SIZE}-byte Loke response, got {n} B"
                )
            }
            Self::DeviceFail(code) => write!(f, "Device reported STATUS_FAIL (code={code})"),
            Self::UnexpectedResponseType { expected, actual } => {
                write!(f, "Expected response type 0x{expected:x}, got 0x{actual:x}")
            }
            Self::InvalidSliceSize(sz) => write!(f, "Invalid slice size: {sz}"),
        }
    }
}

impl std::error::Error for LokeError {}

#[inline]
fn read_u32_le(bytes: &[u8], off: usize) -> u32 {
    u32::from_le_bytes([bytes[off], bytes[off + 1], bytes[off + 2], bytes[off + 3]])
}

#[inline]
fn read_cstr_ascii(bytes: &[u8], off: usize, max_len: usize) -> String {
    let lim = bytes.len().min(off + max_len);
    let slice = &bytes[off..lim];
    let end = slice.iter().position(|&b| b == 0).unwrap_or(slice.len());
    String::from_utf8_lossy(&slice[..end]).trim().to_string()
}

#[inline]
pub fn pit_sector_size_bytes(device_type: u32) -> u64 {
    match device_type {
        8 => 4096,
        2 => 512,
        _ => 0,
    }
}

#[inline]
pub fn pit_partition_capacity_bytes(device_type: u32, block_count: u32) -> u64 {
    u64::from(block_count) * pit_sector_size_bytes(device_type)
}

#[inline]
pub fn is_valid_pit_magic(bytes: &[u8]) -> bool {
    bytes.len() >= PIT_HEADER_SIZE && read_u32_le(bytes, 0) == PIT_MAGIC
}

pub fn parse_pit_binary(bytes: &[u8]) -> Result<PitData, LokeError> {
    if bytes.len() < PIT_HEADER_SIZE {
        return Err(LokeError::TruncatedPit {
            needed: PIT_HEADER_SIZE,
            actual: bytes.len(),
        });
    }
    let magic = read_u32_le(bytes, 0);
    if magic != PIT_MAGIC {
        return Err(LokeError::InvalidPitMagic(magic));
    }
    let entry_count = read_u32_le(bytes, 4);
    if entry_count as usize > MAX_PIT_ENTRIES {
        return Err(LokeError::InvalidPitEntryCount(entry_count));
    }
    let needed = PIT_HEADER_SIZE + (entry_count as usize) * PIT_ENTRY_SIZE;
    if bytes.len() < needed {
        return Err(LokeError::TruncatedPit {
            needed,
            actual: bytes.len(),
        });
    }

    let mut entries = Vec::with_capacity(entry_count as usize);
    for i in 0..entry_count as usize {
        let b = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
        entries.push(PitEntry {
            binary_type: read_u32_le(bytes, b),
            device_type: read_u32_le(bytes, b + 4),
            identifier: read_u32_le(bytes, b + 8),
            attributes: read_u32_le(bytes, b + 12),
            update_attributes: read_u32_le(bytes, b + 16),
            block_size_or_offset: read_u32_le(bytes, b + 20),
            block_count: read_u32_le(bytes, b + 24),
            file_offset: read_u32_le(bytes, b + 28),
            file_size: read_u32_le(bytes, b + 32),
            partition_name: read_cstr_ascii(bytes, b + 36, PIT_STRING_LEN),
            flash_filename: read_cstr_ascii(bytes, b + 68, PIT_STRING_LEN),
            fota_filename: read_cstr_ascii(bytes, b + 100, PIT_STRING_LEN),
        });
    }

    Ok(PitData {
        magic,
        entry_count,
        unknown1: read_u32_le(bytes, 8),
        unknown2: read_u32_le(bytes, 12),
        entries,
    })
}

pub fn align_slice_size(unaligned_size: u32) -> Result<u32, LokeError> {
    if unaligned_size == 0 {
        return Err(LokeError::InvalidSliceSize(0));
    }
    let rem = unaligned_size % LOKE_SLICE_ALIGNMENT;
    if rem == 0 {
        Ok(unaligned_size)
    } else {
        unaligned_size
            .checked_add(LOKE_SLICE_ALIGNMENT - rem)
            .ok_or(LokeError::InvalidSliceSize(unaligned_size))
    }
}

pub fn encode_loke_control_packet(words: &[u32]) -> [u8; LOKE_CONTROL_PACKET_SIZE] {
    let mut pkt = [0u8; LOKE_CONTROL_PACKET_SIZE];
    for (i, &w) in words.iter().take(LOKE_CONTROL_PACKET_SIZE / 4).enumerate() {
        pkt[i * 4..i * 4 + 4].copy_from_slice(&w.to_le_bytes());
    }
    pkt
}

pub fn decode_loke_response(bytes: &[u8], expected_type: u32) -> Result<LokeResponse, LokeError> {
    if bytes.len() < LOKE_RESPONSE_SIZE {
        return Err(LokeError::ShortResponse(bytes.len()));
    }
    let response_type = read_u32_le(bytes, 0);
    let value = read_u32_le(bytes, 4);
    if response_type == LOKE_STATUS_FAIL {
        return Err(LokeError::DeviceFail(value as i32));
    }
    if response_type != expected_type {
        return Err(LokeError::UnexpectedResponseType {
            expected: expected_type,
            actual: response_type,
        });
    }
    Ok(LokeResponse {
        response_type,
        value,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_sample_pit(count: usize) -> Vec<u8> {
        let mut buf = vec![0u8; PIT_HEADER_SIZE + count * PIT_ENTRY_SIZE];
        buf[0..4].copy_from_slice(&PIT_MAGIC.to_le_bytes());
        buf[4..8].copy_from_slice(&(count as u32).to_le_bytes());
        for i in 0..count {
            let b = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
            buf[b + 4..b + 8].copy_from_slice(&8u32.to_le_bytes()); // UFS 4096B
            buf[b + 8..b + 12].copy_from_slice(&(i as u32 + 1).to_le_bytes());
            buf[b + 24..b + 28].copy_from_slice(&16384u32.to_le_bytes());
            let name = if i == 0 { "RECOVERY" } else { "BOOT" };
            buf[b + 36..b + 36 + name.len()].copy_from_slice(name.as_bytes());
            let fname = if i == 0 { "recovery.img" } else { "boot.img" };
            buf[b + 68..b + 68 + fname.len()].copy_from_slice(fname.as_bytes());
        }
        buf
    }

    #[test]
    fn pit_roundtrip_and_capacity() {
        let raw = build_sample_pit(2);
        assert!(is_valid_pit_magic(&raw));
        let pit = parse_pit_binary(&raw).expect("valid pit");
        assert_eq!(pit.entry_count, 2);
        assert_eq!(pit.entries[0].partition_name, "RECOVERY");
        assert_eq!(pit.entries[0].flash_filename, "recovery.img");
        assert_eq!(
            pit_partition_capacity_bytes(pit.entries[0].device_type, pit.entries[0].block_count),
            16384 * 4096
        );
    }

    #[test]
    fn loke_alignment_and_response() {
        assert_eq!(align_slice_size(1).expect("align"), 0x20000);
        assert_eq!(align_slice_size(0x20000).expect("align"), 0x20000);
        assert_eq!(align_slice_size(0x20001).expect("align"), 0x40000);
        assert!(align_slice_size(0).is_err());

        let ok_bytes = [0x64, 0x00, 0x00, 0x00, 0x00, 0x80, 0x03, 0x00];
        let resp = decode_loke_response(&ok_bytes, 0x64).expect("decode");
        assert_eq!(resp.value, 0x0003_8000);

        let fail_bytes = [0xff, 0xff, 0xff, 0xff, 0xfb, 0xff, 0xff, 0xff];
        assert!(matches!(
            decode_loke_response(&fail_bytes, 0x64),
            Err(LokeError::DeviceFail(-5))
        ));
    }
}
