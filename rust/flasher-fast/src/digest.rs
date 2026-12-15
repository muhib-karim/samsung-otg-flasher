use md5::{Digest as _, Md5};
use sha2::Sha256;

const HEX: &[u8; 16] = b"0123456789abcdef";

#[inline]
pub fn to_hex_lower(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

/// Computes IEEE 802.3 CRC-32 (hardware-accelerated via `crc32fast`).
#[inline]
pub fn crc32_ieee(data: &[u8]) -> u32 {
    crc32fast::hash(data)
}

/// Computes the 16-byte raw MD5 digest (used for Samsung `.tar.md5` verification).
#[inline]
pub fn md5_bytes(data: &[u8]) -> [u8; 16] {
    let mut hasher = Md5::new();
    hasher.update(data);
    hasher.finalize().into()
}

/// Computes lowercase hex MD5 digest (32 hex chars).
#[inline]
pub fn md5_hex(data: &[u8]) -> String {
    to_hex_lower(&md5_bytes(data))
}

/// Computes the 32-byte raw SHA-256 digest.
#[inline]
pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher.finalize().into()
}

/// Computes lowercase hex SHA-256 digest (64 hex chars).
#[inline]
pub fn sha256_hex(data: &[u8]) -> String {
    to_hex_lower(&sha256_bytes(data))
}

/// Incremental streaming SHA-256 hasher (constant memory for multi-GB ROM images).
pub struct StreamingSha256 {
    inner: Sha256,
}

impl StreamingSha256 {
    #[inline]
    pub fn new() -> Self {
        Self {
            inner: Sha256::new(),
        }
    }

    #[inline]
    pub fn update(&mut self, data: &[u8]) {
        self.inner.update(data);
    }

    #[inline]
    pub fn finalize_hex(self) -> String {
        let digest: [u8; 32] = self.inner.finalize().into();
        to_hex_lower(&digest)
    }
}

impl Default for StreamingSha256 {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rfc_test_vectors_match() {
        assert_eq!(crc32_ieee(b"123456789"), 0xcbf4_3926);
        assert_eq!(crc32_ieee(b""), 0x0000_0000);
        assert_eq!(md5_hex(b""), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(md5_hex(b"abc"), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(
            sha256_hex(b""),
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        );
        assert_eq!(
            sha256_hex(b"abc"),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        let mut s = StreamingSha256::new();
        s.update(b"a");
        s.update(b"bc");
        assert_eq!(s.finalize_hex(), sha256_hex(b"abc"));
    }
}
