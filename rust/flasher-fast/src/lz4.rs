pub const LZ4_FRAME_MAGIC: u32 = 0x184D_2204;

const PRIME32_1: u32 = 0x9E37_79B1;
const PRIME32_2: u32 = 0x85EB_CA77;
const PRIME32_3: u32 = 0xC2B2_AE3D;
const PRIME32_4: u32 = 0x27D4_EB2F;
const PRIME32_5: u32 = 0x1656_67B1;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Lz4FrameInfo {
    pub valid: bool,
    pub block_independence: bool,
    pub has_block_checksum: bool,
    pub has_content_size: bool,
    pub has_content_checksum: bool,
    pub block_max_size_bytes: u32,
    pub content_size: Option<u64>,
    pub header_size: usize,
    pub header_checksum_ok: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Lz4Error {
    TruncatedInput,
    InvalidOffset,
    OutputLimitExceeded,
}

impl std::fmt::Display for Lz4Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::TruncatedInput => write!(f, "Truncated LZ4 block input"),
            Self::InvalidOffset => write!(f, "Invalid LZ4 back-reference match offset"),
            Self::OutputLimitExceeded => {
                write!(f, "LZ4 decompressed output exceeds max_output limit")
            }
        }
    }
}

impl std::error::Error for Lz4Error {}

/// Standard XXH32 hash (used by LZ4 frame header & content checksums).
pub fn xxh32(input: &[u8], seed: u32) -> u32 {
    let mut h32: u32;
    let mut p = 0usize;
    let len = input.len();

    if len >= 16 {
        let mut v1 = seed.wrapping_add(PRIME32_1).wrapping_add(PRIME32_2);
        let mut v2 = seed.wrapping_add(PRIME32_2);
        let mut v3 = seed;
        let mut v4 = seed.wrapping_sub(PRIME32_1);

        while p + 16 <= len {
            let k1 = u32::from_le_bytes([input[p], input[p + 1], input[p + 2], input[p + 3]]);
            let k2 = u32::from_le_bytes([input[p + 4], input[p + 5], input[p + 6], input[p + 7]]);
            let k3 = u32::from_le_bytes([input[p + 8], input[p + 9], input[p + 10], input[p + 11]]);
            let k4 =
                u32::from_le_bytes([input[p + 12], input[p + 13], input[p + 14], input[p + 15]]);
            v1 = v1
                .wrapping_add(k1.wrapping_mul(PRIME32_2))
                .rotate_left(13)
                .wrapping_mul(PRIME32_1);
            v2 = v2
                .wrapping_add(k2.wrapping_mul(PRIME32_2))
                .rotate_left(13)
                .wrapping_mul(PRIME32_1);
            v3 = v3
                .wrapping_add(k3.wrapping_mul(PRIME32_2))
                .rotate_left(13)
                .wrapping_mul(PRIME32_1);
            v4 = v4
                .wrapping_add(k4.wrapping_mul(PRIME32_2))
                .rotate_left(13)
                .wrapping_mul(PRIME32_1);
            p += 16;
        }

        h32 = v1
            .rotate_left(1)
            .wrapping_add(v2.rotate_left(7))
            .wrapping_add(v3.rotate_left(12))
            .wrapping_add(v4.rotate_left(18));
    } else {
        h32 = seed.wrapping_add(PRIME32_5);
    }

    h32 = h32.wrapping_add(len as u32);

    while p + 4 <= len {
        let k = u32::from_le_bytes([input[p], input[p + 1], input[p + 2], input[p + 3]]);
        h32 = h32
            .wrapping_add(k.wrapping_mul(PRIME32_3))
            .rotate_left(17)
            .wrapping_mul(PRIME32_4);
        p += 4;
    }

    while p < len {
        h32 = h32
            .wrapping_add(u32::from(input[p]).wrapping_mul(PRIME32_5))
            .rotate_left(11)
            .wrapping_mul(PRIME32_1);
        p += 1;
    }

    h32 ^= h32 >> 15;
    h32 = h32.wrapping_mul(PRIME32_2);
    h32 ^= h32 >> 13;
    h32 = h32.wrapping_mul(PRIME32_3);
    h32 ^= h32 >> 16;
    h32
}

#[inline]
pub fn is_lz4_frame(bytes: &[u8]) -> bool {
    bytes.len() >= 7
        && u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) == LZ4_FRAME_MAGIC
}

/// Parses and validates an LZ4 frame descriptor header (Samsung `.img.lz4` firmware images).
pub fn inspect_lz4_frame(bytes: &[u8]) -> Option<Lz4FrameInfo> {
    if bytes.len() < 7 {
        return None;
    }
    let magic = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
    if magic != LZ4_FRAME_MAGIC {
        return None;
    }
    let flg = bytes[4];
    let bd = bytes[5];
    let version = flg >> 6;
    if version != 0b01 {
        return None;
    }
    let block_independence = (flg & 0x20) != 0;
    let has_block_checksum = (flg & 0x10) != 0;
    let has_content_size = (flg & 0x08) != 0;
    let has_content_checksum = (flg & 0x04) != 0;
    let has_dict_id = (flg & 0x01) != 0;

    let block_max_size_bytes = match (bd >> 4) & 0x07 {
        4 => 64 * 1024,
        5 => 256 * 1024,
        6 => 1024 * 1024,
        7 => 4 * 1024 * 1024,
        _ => return None,
    };

    let mut pos = 6usize;
    let content_size = if has_content_size {
        if bytes.len() < pos + 8 + 1 {
            return None;
        }
        let sz = u64::from_le_bytes([
            bytes[pos],
            bytes[pos + 1],
            bytes[pos + 2],
            bytes[pos + 3],
            bytes[pos + 4],
            bytes[pos + 5],
            bytes[pos + 6],
            bytes[pos + 7],
        ]);
        pos += 8;
        Some(sz)
    } else {
        None
    };

    if has_dict_id {
        if bytes.len() < pos + 4 + 1 {
            return None;
        }
        pos += 4;
    }

    if bytes.len() <= pos {
        return None;
    }
    let stored_hc = bytes[pos];
    let computed_hc = ((xxh32(&bytes[4..pos], 0) >> 8) & 0xff) as u8;
    let header_checksum_ok = stored_hc == computed_hc;

    Some(Lz4FrameInfo {
        valid: header_checksum_ok,
        block_independence,
        has_block_checksum,
        has_content_size,
        has_content_checksum,
        block_max_size_bytes,
        content_size,
        header_size: pos + 1,
        header_checksum_ok,
    })
}

/// Decompresses a raw LZ4 block into a freshly allocated `Vec<u8>` capped at
/// `max_output` bytes (preventing decompression-bomb OOM).
pub fn decompress_lz4_block(src: &[u8], max_output: usize) -> Result<Vec<u8>, Lz4Error> {
    let mut out = Vec::with_capacity(src.len().min(max_output));
    let mut ip = 0usize;

    while ip < src.len() {
        let token = src[ip];
        ip += 1;

        let mut lit_len = usize::from(token >> 4);
        if lit_len == 15 {
            loop {
                if ip >= src.len() {
                    return Err(Lz4Error::TruncatedInput);
                }
                let extra = src[ip];
                ip += 1;
                lit_len = lit_len.saturating_add(usize::from(extra));
                if extra != 255 {
                    break;
                }
            }
        }

        if ip + lit_len > src.len() {
            return Err(Lz4Error::TruncatedInput);
        }
        if out.len().saturating_add(lit_len) > max_output {
            return Err(Lz4Error::OutputLimitExceeded);
        }
        out.extend_from_slice(&src[ip..ip + lit_len]);
        ip += lit_len;

        // End of block reached right after literals
        if ip >= src.len() {
            break;
        }

        if ip + 2 > src.len() {
            return Err(Lz4Error::TruncatedInput);
        }
        let offset = usize::from(u16::from_le_bytes([src[ip], src[ip + 1]]));
        ip += 2;
        if offset == 0 || offset > out.len() {
            return Err(Lz4Error::InvalidOffset);
        }

        let mut match_len = usize::from(token & 0x0f) + 4;
        if (token & 0x0f) == 15 {
            loop {
                if ip >= src.len() {
                    return Err(Lz4Error::TruncatedInput);
                }
                let extra = src[ip];
                ip += 1;
                match_len = match_len.saturating_add(usize::from(extra));
                if extra != 255 {
                    break;
                }
            }
        }

        if out.len().saturating_add(match_len) > max_output {
            return Err(Lz4Error::OutputLimitExceeded);
        }

        let start = out.len() - offset;
        if offset >= match_len {
            out.extend_from_within(start..start + match_len);
        } else if offset == 1 {
            let b = out[start];
            out.resize(out.len() + match_len, b);
        } else {
            // Doubling overlapping match copy turns O(N) modulo loops into O(log N) memcpys
            out.reserve(match_len);
            let mut rem = match_len;
            let mut span = offset;
            while rem > 0 {
                let take = rem.min(span);
                let src_start = out.len() - span;
                out.extend_from_within(src_start..src_start + take);
                rem -= take;
                span += take;
            }
        }
    }

    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_lz4_frame_header_and_xxh32() {
        // Minimal LZ4 frame header: magic + FLG(0x68: ver=01, indep=1, content_size=1) + BD(0x70: 4MB) + size(1048576)
        let mut hdr = Vec::new();
        hdr.extend_from_slice(&LZ4_FRAME_MAGIC.to_le_bytes());
        hdr.push(0x68);
        hdr.push(0x70);
        hdr.extend_from_slice(&1_048_576u64.to_le_bytes());
        let hc = ((xxh32(&hdr[4..], 0) >> 8) & 0xff) as u8;
        hdr.push(hc);

        assert!(is_lz4_frame(&hdr));
        let info = inspect_lz4_frame(&hdr).expect("valid lz4 frame");
        assert!(info.valid);
        assert!(info.header_checksum_ok);
        assert!(info.block_independence);
        assert_eq!(info.block_max_size_bytes, 4 * 1024 * 1024);
        assert_eq!(info.content_size, Some(1_048_576));
        assert_eq!(info.header_size, 15);
    }

    #[test]
    fn decompresses_lz4_block_including_overlapping_rle() {
        // Literals "ABCD" (len=4), then match offset=4, len=4+4=8 -> "ABCDABCDABCD"
        // Token: (4 << 4) | 4 = 0x44, literals "ABCD", offset 0x0004
        let block = [0x44, b'A', b'B', b'C', b'D', 0x04, 0x00];
        let out = decompress_lz4_block(&block, 64).expect("decompress");
        assert_eq!(out, b"ABCDABCDABCD");

        // RLE offset=1: literal 'Z', match offset=1, len=10 (token = 0x16)
        let rle = [0x16, b'Z', 0x01, 0x00];
        let out2 = decompress_lz4_block(&rle, 64).expect("rle");
        assert_eq!(out2, vec![b'Z'; 11]);

        // Output limit protection
        assert_eq!(
            decompress_lz4_block(&rle, 5),
            Err(Lz4Error::OutputLimitExceeded)
        );
    }
}
