pub const SPARSE_HEADER_MAGIC: u32 = 0xED26_FF3A;
pub const SPARSE_HEADER_SIZE: usize = 28;
pub const SPARSE_CHUNK_HEADER_SIZE: usize = 12;

pub const CHUNK_TYPE_RAW: u16 = 0xCAC1;
pub const CHUNK_TYPE_FILL: u16 = 0xCAC2;
pub const CHUNK_TYPE_DONT_CARE: u16 = 0xCAC3;
pub const CHUNK_TYPE_CRC32: u16 = 0xCAC4;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SparseImageReport {
    pub major_version: u16,
    pub minor_version: u16,
    pub block_size: u32,
    pub total_blocks: u32,
    pub total_chunks: u32,
    pub image_checksum: u32,
    pub expanded_size_bytes: u64,
    pub raw_chunks: u32,
    pub fill_chunks: u32,
    pub dont_care_chunks: u32,
    pub crc32_chunks: u32,
    pub valid: bool,
    pub error: Option<String>,
}

#[inline]
fn u16_le(b: &[u8], off: usize) -> u16 {
    u16::from_le_bytes([b[off], b[off + 1]])
}

#[inline]
fn u32_le(b: &[u8], off: usize) -> u32 {
    u32::from_le_bytes([b[off], b[off + 1], b[off + 2], b[off + 3]])
}

#[inline]
pub fn is_android_sparse_image(bytes: &[u8]) -> bool {
    bytes.len() >= SPARSE_HEADER_SIZE && u32_le(bytes, 0) == SPARSE_HEADER_MAGIC
}

/// Validates an Android Sparse image (`simg`, magic `0xED26FF3A`) header and walks
/// every chunk descriptor (`RAW`, `FILL`, `DONT_CARE`, `CRC32`) to verify integrity
/// and compute exact expanded output size.
pub fn inspect_sparse_image(bytes: &[u8]) -> Option<SparseImageReport> {
    if !is_android_sparse_image(bytes) {
        return None;
    }

    let major_version = u16_le(bytes, 4);
    let minor_version = u16_le(bytes, 6);
    let file_hdr_sz = usize::from(u16_le(bytes, 8));
    let chunk_hdr_sz = usize::from(u16_le(bytes, 10));
    let block_size = u32_le(bytes, 12);
    let total_blocks = u32_le(bytes, 16);
    let total_chunks = u32_le(bytes, 20);
    let image_checksum = u32_le(bytes, 24);
    let expanded_size_bytes = u64::from(total_blocks) * u64::from(block_size);

    let mut report = SparseImageReport {
        major_version,
        minor_version,
        block_size,
        total_blocks,
        total_chunks,
        image_checksum,
        expanded_size_bytes,
        raw_chunks: 0,
        fill_chunks: 0,
        dont_care_chunks: 0,
        crc32_chunks: 0,
        valid: false,
        error: None,
    };

    if major_version != 1
        || file_hdr_sz < SPARSE_HEADER_SIZE
        || chunk_hdr_sz < SPARSE_CHUNK_HEADER_SIZE
    {
        report.error = Some("Unsupported sparse header version or header size".to_string());
        return Some(report);
    }
    if block_size == 0 || !block_size.is_multiple_of(4) {
        report.error = Some(format!("Invalid sparse block_size: {block_size}"));
        return Some(report);
    }
    if bytes.len() < file_hdr_sz {
        report.error = Some("Truncated sparse file header".to_string());
        return Some(report);
    }

    let mut off = file_hdr_sz;
    let mut blocks_accounted: u64 = 0;

    for idx in 0..total_chunks {
        if off + chunk_hdr_sz > bytes.len() {
            report.error = Some(format!("Truncated sparse chunk header #{idx}"));
            return Some(report);
        }
        let chunk_type = u16_le(bytes, off);
        let chunk_sz_blocks = u32_le(bytes, off + 4);
        let total_sz = u32_le(bytes, off + 8) as usize;
        if total_sz < chunk_hdr_sz || off + total_sz > bytes.len() {
            report.error = Some(format!("Truncated sparse chunk payload #{idx}"));
            return Some(report);
        }
        let data_sz = total_sz - chunk_hdr_sz;
        let expected_raw_bytes = u64::from(chunk_sz_blocks) * u64::from(block_size);

        match chunk_type {
            CHUNK_TYPE_RAW => {
                if data_sz as u64 != expected_raw_bytes {
                    report.error = Some(format!("RAW chunk #{idx} byte length mismatch"));
                    return Some(report);
                }
                report.raw_chunks += 1;
                blocks_accounted += u64::from(chunk_sz_blocks);
            }
            CHUNK_TYPE_FILL => {
                if data_sz != 4 {
                    report.error = Some(format!("FILL chunk #{idx} must have 4-byte pattern"));
                    return Some(report);
                }
                report.fill_chunks += 1;
                blocks_accounted += u64::from(chunk_sz_blocks);
            }
            CHUNK_TYPE_DONT_CARE => {
                if data_sz != 0 {
                    report.error = Some(format!("DONT_CARE chunk #{idx} must have 0-byte payload"));
                    return Some(report);
                }
                report.dont_care_chunks += 1;
                blocks_accounted += u64::from(chunk_sz_blocks);
            }
            CHUNK_TYPE_CRC32 => {
                if data_sz != 4 || chunk_sz_blocks != 0 {
                    report.error = Some(format!("CRC32 chunk #{idx} malformed"));
                    return Some(report);
                }
                report.crc32_chunks += 1;
            }
            other => {
                report.error = Some(format!("Unknown sparse chunk type 0x{other:04x}"));
                return Some(report);
            }
        }

        off += total_sz;
    }

    if blocks_accounted != u64::from(total_blocks) {
        report.error = Some(format!(
            "Sparse block count mismatch: chunks account for {blocks_accounted}, header says {total_blocks}"
        ));
        return Some(report);
    }

    report.valid = true;
    Some(report)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_valid_sparse() -> Vec<u8> {
        let mut buf = Vec::new();
        // Header: 28 B, blk_sz=4096, total_blks=4, total_chunks=4
        buf.extend_from_slice(&SPARSE_HEADER_MAGIC.to_le_bytes());
        buf.extend_from_slice(&1u16.to_le_bytes()); // major
        buf.extend_from_slice(&0u16.to_le_bytes()); // minor
        buf.extend_from_slice(&28u16.to_le_bytes());
        buf.extend_from_slice(&12u16.to_le_bytes());
        buf.extend_from_slice(&4096u32.to_le_bytes());
        buf.extend_from_slice(&4u32.to_le_bytes());
        buf.extend_from_slice(&4u32.to_le_bytes());
        buf.extend_from_slice(&0u32.to_le_bytes());

        // Chunk 0: RAW (1 block = 4096B)
        buf.extend_from_slice(&CHUNK_TYPE_RAW.to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes());
        buf.extend_from_slice(&1u32.to_le_bytes());
        buf.extend_from_slice(&(12u32 + 4096).to_le_bytes());
        buf.extend_from_slice(&vec![0x55; 4096]);

        // Chunk 1: FILL (2 blocks, 4-byte pattern)
        buf.extend_from_slice(&CHUNK_TYPE_FILL.to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes());
        buf.extend_from_slice(&2u32.to_le_bytes());
        buf.extend_from_slice(&16u32.to_le_bytes());
        buf.extend_from_slice(&0xDEAD_BEEFu32.to_le_bytes());

        // Chunk 2: DONT_CARE (1 block)
        buf.extend_from_slice(&CHUNK_TYPE_DONT_CARE.to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes());
        buf.extend_from_slice(&1u32.to_le_bytes());
        buf.extend_from_slice(&12u32.to_le_bytes());

        // Chunk 3: CRC32 (0 blocks, 4-byte CRC)
        buf.extend_from_slice(&CHUNK_TYPE_CRC32.to_le_bytes());
        buf.extend_from_slice(&0u16.to_le_bytes());
        buf.extend_from_slice(&0u32.to_le_bytes());
        buf.extend_from_slice(&16u32.to_le_bytes());
        buf.extend_from_slice(&0x1234_5678u32.to_le_bytes());
        buf
    }

    #[test]
    fn validates_all_four_sparse_chunk_types() {
        let img = build_valid_sparse();
        assert!(is_android_sparse_image(&img));
        let r = inspect_sparse_image(&img).expect("sparse report");
        assert!(r.valid, "unexpected error: {:?}", r.error);
        assert_eq!(r.expanded_size_bytes, 4 * 4096);
        assert_eq!(r.raw_chunks, 1);
        assert_eq!(r.fill_chunks, 1);
        assert_eq!(r.dont_care_chunks, 1);
        assert_eq!(r.crc32_chunks, 1);
    }

    #[test]
    fn rejects_truncated_sparse_chunk() {
        let mut img = build_valid_sparse();
        img.truncate(img.len() - 10);
        let r = inspect_sparse_image(&img).expect("sparse report");
        assert!(!r.valid);
        assert!(r.error.is_some());
    }
}
