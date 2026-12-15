#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TarEntryInfo {
    pub name: String,
    pub size_bytes: u64,
    pub is_lz4: bool,
    pub checksum_valid: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TarScanReport {
    pub is_valid_ustar: bool,
    pub has_md5_trailer_hint: bool,
    pub entries: Vec<TarEntryInfo>,
}

#[inline]
fn read_ascii_trimmed(blk: &[u8], start: usize, len: usize) -> &str {
    let slice = &blk[start..blk.len().min(start + len)];
    let end = slice.iter().position(|&b| b == 0).unwrap_or(slice.len());
    std::str::from_utf8(&slice[..end]).unwrap_or("").trim()
}

#[inline]
fn parse_octal_u64(s: &str) -> Option<u64> {
    let trimmed = s.trim_matches(|c: char| c.is_ascii_whitespace() || c == '\0');
    if trimmed.is_empty() {
        return Some(0);
    }
    u64::from_str_radix(trimmed, 8).ok()
}

/// Verifies a 512-byte POSIX/USTAR TAR header checksum (unsigned sum with bytes
/// `148..156` treated as ASCII spaces `0x20`).
pub fn verify_tar_header_checksum(blk: &[u8]) -> bool {
    if blk.len() < 512 {
        return false;
    }
    let Some(stored) = parse_octal_u64(read_ascii_trimmed(blk, 148, 8)) else {
        return false;
    };
    let mut sum: u64 = 0;
    for (i, &b) in blk[..512].iter().enumerate() {
        sum += if (148..156).contains(&i) {
            u64::from(b' ')
        } else {
            u64::from(b)
        };
    }
    sum == stored
}

fn has_md5_trailer(bytes: &[u8]) -> bool {
    if bytes.len() < 40 {
        return false;
    }
    let tail_start = bytes.len().saturating_sub(128);
    let tail = &bytes[tail_start..];
    // Scan for 32 lowercase/uppercase hex chars + 1-2 spaces + non-empty token ending in ".tar"
    let n = tail.len();
    for i in 0..n.saturating_sub(37) {
        if tail[i..i + 32].iter().all(u8::is_ascii_hexdigit) {
            let mut j = i + 32;
            let mut spaces = 0usize;
            while j < n && tail[j].is_ascii_whitespace() && spaces < 2 {
                j += 1;
                spaces += 1;
            }
            if spaces == 0 || j >= n {
                continue;
            }
            let name_start = j;
            while j < n && !tail[j].is_ascii_whitespace() && tail[j] != 0 {
                j += 1;
            }
            if j > name_start + 4 {
                let candidate = &tail[name_start..j];
                if candidate.len() >= 4
                    && candidate[candidate.len() - 4..].eq_ignore_ascii_case(b".tar")
                {
                    return true;
                }
            }
        }
    }
    false
}

/// Scans a Samsung `.tar` / `.tar.md5` archive buffer, validating USTAR headers,
/// POSIX checksums, `.lz4` member flags, and trailing Odin MD5 hints.
pub fn inspect_tar_archive(bytes: &[u8]) -> TarScanReport {
    let mut entries = Vec::new();
    let mut is_valid_ustar = false;
    let mut off = 0usize;

    while off + 512 <= bytes.len() {
        let blk = &bytes[off..off + 512];
        if blk.iter().all(|&b| b == 0) {
            off += 512;
            continue;
        }
        let magic = read_ascii_trimmed(blk, 257, 6);
        if !magic.starts_with("ustar") {
            break;
        }
        is_valid_ustar = true;
        let name = read_ascii_trimmed(blk, 0, 100).to_string();
        let Some(size_bytes) = parse_octal_u64(read_ascii_trimmed(blk, 124, 12)) else {
            break;
        };
        let is_lz4 = name.len() >= 4 && name[name.len() - 4..].eq_ignore_ascii_case(".lz4");
        let checksum_valid = verify_tar_header_checksum(blk);
        entries.push(TarEntryInfo {
            name,
            size_bytes,
            is_lz4,
            checksum_valid,
        });

        let padded = size_bytes
            .checked_add(511)
            .map(|v| (v / 512) * 512)
            .unwrap_or(u64::MAX);
        let Some(step) = 512u64
            .checked_add(padded)
            .and_then(|v| usize::try_from(v).ok())
        else {
            break;
        };
        match off.checked_add(step) {
            Some(next) => off = next,
            None => break,
        }
    }

    TarScanReport {
        is_valid_ustar,
        has_md5_trailer_hint: has_md5_trailer(bytes),
        entries,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn make_ustar_header(name: &str, size: u64) -> [u8; 512] {
        let mut blk = [0u8; 512];
        blk[0..name.len()].copy_from_slice(name.as_bytes());
        let size_oct = format!("{size:011o}\0");
        blk[124..136].copy_from_slice(size_oct.as_bytes());
        blk[257..263].copy_from_slice(b"ustar\0");
        blk[148..156].fill(b' ');
        let sum: u32 = blk.iter().map(|&b| u32::from(b)).sum();
        let cksum = format!("{sum:06o}\0 ");
        blk[148..156].copy_from_slice(cksum.as_bytes());
        blk
    }

    #[test]
    fn scans_ustar_lz4_entries_and_md5_trailer() {
        let mut archive = Vec::new();
        archive.extend_from_slice(&make_ustar_header("recovery.img.lz4", 1024));
        archive.extend_from_slice(&vec![0xaa; 1024]);
        archive.extend_from_slice(&make_ustar_header("vbmeta.img", 256));
        archive.extend_from_slice(&vec![0xbb; 512]);
        archive.extend_from_slice(&[0u8; 1024]);
        archive.extend_from_slice(b"0123456789abcdef0123456789abcdef  AP_G975F.tar\n");

        let report = inspect_tar_archive(&archive);
        assert!(report.is_valid_ustar);
        assert!(report.has_md5_trailer_hint);
        assert_eq!(report.entries.len(), 2);
        assert_eq!(report.entries[0].name, "recovery.img.lz4");
        assert!(report.entries[0].is_lz4);
        assert!(report.entries[0].checksum_valid);
        assert_eq!(report.entries[1].name, "vbmeta.img");
        assert!(!report.entries[1].is_lz4);
        assert!(report.entries[1].checksum_valid);
    }
}
