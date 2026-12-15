use crate::digest::{crc32_ieee, md5_bytes, sha256_bytes};
use crate::loke::{align_slice_size, is_valid_pit_magic, parse_pit_binary};
use crate::lz4::{decompress_lz4_block, is_lz4_frame};
use crate::sparse::is_android_sparse_image;
use crate::wire::{adb_payload_checksum, classify_fastboot_tag};
use std::slice;

/// Converts `(ptr, len)` to `&[u8]`; returns `&[]` for `len == 0`
/// and `None` when `ptr` is null with `len > 0`.
///
/// # Safety
/// If `len > 0` and `ptr` is non-null, `ptr` must point to at least `len`
/// readable, initialized bytes valid for the duration of the call.
#[inline]
unsafe fn slice_from_raw<'a>(ptr: *const u8, len: usize) -> Option<&'a [u8]> {
    if len == 0 {
        return Some(&[]);
    }
    if ptr.is_null() {
        return None;
    }
    Some(slice::from_raw_parts(ptr, len))
}

/// Computes IEEE 802.3 CRC-32 over `[ptr..ptr + len]`. Returns `0` on null input with `len > 0`.
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_crc32(ptr: *const u8, len: usize) -> u32 {
    match slice_from_raw(ptr, len) {
        Some(data) => crc32_ieee(data),
        None => 0,
    }
}

/// Computes the 32-bit wrapping ADB wire payload byte sum over `[ptr..ptr + len]`.
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_adb_checksum(ptr: *const u8, len: usize) -> u32 {
    match slice_from_raw(ptr, len) {
        Some(data) => adb_payload_checksum(data),
        None => 0,
    }
}

/// Writes the 32-byte SHA-256 digest of `[ptr..ptr + len]` into `out_32`.
/// Returns `0` on success or `-1` on invalid pointer.
///
/// # Safety
/// When `len > 0`, `ptr` must point to `len` readable bytes; `out_32` must
/// point to at least 32 writable bytes (or be null, which returns `-1`).
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_sha256(ptr: *const u8, len: usize, out_32: *mut u8) -> i32 {
    if out_32.is_null() {
        return -1;
    }
    let Some(data) = slice_from_raw(ptr, len) else {
        return -1;
    };
    let digest = sha256_bytes(data);
    slice::from_raw_parts_mut(out_32, 32).copy_from_slice(&digest);
    0
}

/// Writes the 16-byte MD5 digest of `[ptr..ptr + len]` into `out_16`.
/// Returns `0` on success or `-1` on invalid pointer.
///
/// # Safety
/// When `len > 0`, `ptr` must point to `len` readable bytes; `out_16` must
/// point to at least 16 writable bytes (or be null, which returns `-1`).
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_md5(ptr: *const u8, len: usize, out_16: *mut u8) -> i32 {
    if out_16.is_null() {
        return -1;
    }
    let Some(data) = slice_from_raw(ptr, len) else {
        return -1;
    };
    let digest = md5_bytes(data);
    slice::from_raw_parts_mut(out_16, 16).copy_from_slice(&digest);
    0
}

/// Aligns a Samsung Odin/LOKE slice size up to `0x20000` (128 KiB), returning `0` on invalid input.
#[no_mangle]
pub extern "C" fn flasher_fast_align_slice(unaligned: u32) -> u32 {
    align_slice_size(unaligned).unwrap_or(0)
}

/// Returns parsed PIT entry count on a valid binary PIT buffer, or `-1` on invalid/truncated input.
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_pit_entry_count(ptr: *const u8, len: usize) -> i32 {
    let Some(data) = slice_from_raw(ptr, len) else {
        return -1;
    };
    if !is_valid_pit_magic(data) {
        return -1;
    }
    match parse_pit_binary(data) {
        Ok(pit) => pit.entry_count as i32,
        Err(_) => -1,
    }
}

/// Returns `1` if `[ptr..ptr + len]` starts with a valid Android Sparse (`0xED26FF3A`) header, else `0`.
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_is_sparse(ptr: *const u8, len: usize) -> i32 {
    match slice_from_raw(ptr, len) {
        Some(data) => i32::from(is_android_sparse_image(data)),
        None => 0,
    }
}

/// Returns `1` if `[ptr..ptr + len]` starts with a valid LZ4 Frame (`0x184D2204`) magic, else `0`.
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_is_lz4(ptr: *const u8, len: usize) -> i32 {
    match slice_from_raw(ptr, len) {
        Some(data) => i32::from(is_lz4_frame(data)),
        None => 0,
    }
}

/// Decompresses a raw LZ4 block into caller-provided `dst[..dst_cap]`.
/// Returns bytes written (`>= 0`) on success or `-1` on error/overflow.
///
/// # Safety
/// When `src_len > 0`, `src` must point to `src_len` readable bytes.
/// When `dst_cap > 0`, `dst` must point to `dst_cap` writable bytes (non-overlapping with `src`).
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_decompress_lz4_block(
    src: *const u8,
    src_len: usize,
    dst: *mut u8,
    dst_cap: usize,
) -> isize {
    if dst.is_null() && dst_cap > 0 {
        return -1;
    }
    let Some(input) = slice_from_raw(src, src_len) else {
        return -1;
    };
    match decompress_lz4_block(input, dst_cap) {
        Ok(out) => {
            if !out.is_empty() {
                slice::from_raw_parts_mut(dst, out.len()).copy_from_slice(&out);
            }
            out.len() as isize
        }
        Err(_) => -1,
    }
}

/// Classifies a 4-byte Fastboot packet prefix (`1=INFO, 2=TEXT, 3=OKAY, 4=DATA, 5=FAIL, 0=UNKNOWN`).
///
/// # Safety
/// When `len > 0`, `ptr` must either be null or point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn flasher_fast_classify_fastboot_tag(ptr: *const u8, len: usize) -> i32 {
    match slice_from_raw(ptr, len) {
        Some(data) => classify_fastboot_tag(data) as i32,
        None => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ptr;

    #[test]
    fn ffi_handles_nulls_and_valid_buffers_safely() {
        unsafe {
            assert_eq!(flasher_fast_crc32(ptr::null(), 10), 0);
            assert_eq!(flasher_fast_crc32(b"123456789".as_ptr(), 9), 0xcbf4_3926);

            let mut sha = [0u8; 32];
            assert_eq!(flasher_fast_sha256(ptr::null(), 5, sha.as_mut_ptr()), -1);
            assert_eq!(flasher_fast_sha256(b"abc".as_ptr(), 3, ptr::null_mut()), -1);
            assert_eq!(flasher_fast_sha256(b"abc".as_ptr(), 3, sha.as_mut_ptr()), 0);
            assert_eq!(sha[0], 0xba);

            let mut md5 = [0u8; 16];
            assert_eq!(flasher_fast_md5(b"abc".as_ptr(), 3, md5.as_mut_ptr()), 0);
            assert_eq!(md5[0], 0x90);

            assert_eq!(flasher_fast_align_slice(1), 0x20000);
            assert_eq!(flasher_fast_align_slice(0), 0);
            assert_eq!(
                flasher_fast_classify_fastboot_tag(b"OKAYdone".as_ptr(), 8),
                3
            );

            let mut out = [0u8; 32];
            let block = [0x44, b'A', b'B', b'C', b'D', 0x04, 0x00];
            let n = flasher_fast_decompress_lz4_block(
                block.as_ptr(),
                block.len(),
                out.as_mut_ptr(),
                out.len(),
            );
            assert_eq!(n, 12);
            assert_eq!(&out[..12], b"ABCDABCDABCD");
        }
    }
}
