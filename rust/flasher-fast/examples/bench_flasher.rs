use flasher_fast::digest::{crc32_ieee, md5_hex, sha256_hex};
use flasher_fast::loke::{parse_pit_binary, PIT_ENTRY_SIZE, PIT_HEADER_SIZE, PIT_MAGIC};
use flasher_fast::lz4::decompress_lz4_block;
use flasher_fast::sparse::{
    inspect_sparse_image, CHUNK_TYPE_DONT_CARE, CHUNK_TYPE_FILL, CHUNK_TYPE_RAW,
    SPARSE_HEADER_MAGIC,
};
use flasher_fast::tar::inspect_tar_archive;
use flasher_fast::wire::{adb_payload_checksum, parse_fastboot_packet};
use std::hint::black_box;
use std::time::Instant;

fn median_ms(mut v: Vec<f64>) -> f64 {
    v.sort_by(|a, b| a.total_cmp(b));
    v[v.len() / 2]
}

fn build_pit_64() -> Vec<u8> {
    let count = 64usize;
    let mut buf = vec![0u8; PIT_HEADER_SIZE + count * PIT_ENTRY_SIZE];
    buf[0..4].copy_from_slice(&PIT_MAGIC.to_le_bytes());
    buf[4..8].copy_from_slice(&(count as u32).to_le_bytes());
    for i in 0..count {
        let b = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
        buf[b + 4..b + 8].copy_from_slice(&8u32.to_le_bytes());
        buf[b + 8..b + 12].copy_from_slice(&(i as u32 + 1).to_le_bytes());
        buf[b + 24..b + 28].copy_from_slice(&32768u32.to_le_bytes());
        let name = format!("PART_{i:02}");
        buf[b + 36..b + 36 + name.len()].copy_from_slice(name.as_bytes());
        let fname = format!("part_{i:02}.img");
        buf[b + 68..b + 68 + fname.len()].copy_from_slice(fname.as_bytes());
    }
    buf
}

fn build_tar_16() -> Vec<u8> {
    let mut out = Vec::new();
    for i in 0..16u64 {
        let mut blk = [0u8; 512];
        let name = format!("partition_{i:02}.img.lz4");
        blk[0..name.len()].copy_from_slice(name.as_bytes());
        let sz_oct = format!("{:011o}\0", 512u64);
        blk[124..136].copy_from_slice(sz_oct.as_bytes());
        blk[257..263].copy_from_slice(b"ustar\0");
        blk[148..156].fill(b' ');
        let sum: u32 = blk.iter().map(|&b| u32::from(b)).sum();
        let cksum = format!("{sum:06o}\0 ");
        blk[148..156].copy_from_slice(cksum.as_bytes());
        out.extend_from_slice(&blk);
        out.extend_from_slice(&[0x42u8; 512]);
    }
    out.extend_from_slice(&[0u8; 1024]);
    out.extend_from_slice(b"d41d8cd98f00b204e9800998ecf8427e  AP_TEST.tar\n");
    out
}

fn build_sparse_sample() -> Vec<u8> {
    let mut buf = Vec::new();
    buf.extend_from_slice(&SPARSE_HEADER_MAGIC.to_le_bytes());
    buf.extend_from_slice(&1u16.to_le_bytes());
    buf.extend_from_slice(&0u16.to_le_bytes());
    buf.extend_from_slice(&28u16.to_le_bytes());
    buf.extend_from_slice(&12u16.to_le_bytes());
    buf.extend_from_slice(&4096u32.to_le_bytes());
    buf.extend_from_slice(&64u32.to_le_bytes());
    buf.extend_from_slice(&3u32.to_le_bytes());
    buf.extend_from_slice(&0u32.to_le_bytes());
    buf.extend_from_slice(&CHUNK_TYPE_RAW.to_le_bytes());
    buf.extend_from_slice(&0u16.to_le_bytes());
    buf.extend_from_slice(&4u32.to_le_bytes());
    buf.extend_from_slice(&(12u32 + 4 * 4096).to_le_bytes());
    buf.extend_from_slice(&vec![0x33u8; 4 * 4096]);
    buf.extend_from_slice(&CHUNK_TYPE_FILL.to_le_bytes());
    buf.extend_from_slice(&0u16.to_le_bytes());
    buf.extend_from_slice(&30u32.to_le_bytes());
    buf.extend_from_slice(&16u32.to_le_bytes());
    buf.extend_from_slice(&0u32.to_le_bytes());
    buf.extend_from_slice(&CHUNK_TYPE_DONT_CARE.to_le_bytes());
    buf.extend_from_slice(&0u16.to_le_bytes());
    buf.extend_from_slice(&30u32.to_le_bytes());
    buf.extend_from_slice(&12u32.to_le_bytes());
    buf
}

fn build_lz4_4mb_block() -> Vec<u8> {
    // 64 bytes of literals followed by repeating 64-byte match up to 4 MiB
    let target = 4 * 1024 * 1024usize;
    let mut src = Vec::new();
    let lit = 64usize;
    let match_total = target - lit;
    let match_rem = match_total - 4 - 15;
    src.push(0xff); // 15 lit + 15 match
    src.push((lit - 15) as u8);
    for i in 0..lit {
        src.push((i as u8).wrapping_mul(37).wrapping_add(11));
    }
    src.extend_from_slice(&(lit as u16).to_le_bytes());
    let full_255 = match_rem / 255;
    let tail = (match_rem % 255) as u8;
    src.resize(src.len() + full_255, 255);
    src.push(tail);
    src
}

fn main() {
    let runs = 5;
    let payload_16m: Vec<u8> = (0u32..16 * 1024 * 1024)
        .map(|i| ((i.wrapping_mul(2_654_435_761)) >> 24) as u8)
        .collect();
    let pit_64 = build_pit_64();
    let tar_16 = build_tar_16();
    let sparse_buf = build_sparse_sample();
    let lz4_blk = build_lz4_4mb_block();
    let fb_pkt = b"DATA01000000\0\0";

    let bench = |name: &str, f: &dyn Fn() -> u64| {
        let mut times = Vec::with_capacity(runs);
        for _ in 0..runs {
            let t0 = Instant::now();
            black_box(f());
            times.push(t0.elapsed().as_secs_f64() * 1000.0);
        }
        println!("{name}: {:.3} ms", median_ms(times));
    };

    println!("=== FLASHER-FAST NATIVE RUST BENCHMARKS (fat LTO release) ===");
    bench("crc32_16mb", &|| {
        u64::from(crc32_ieee(black_box(&payload_16m)))
    });
    bench("adb_checksum_16mb", &|| {
        u64::from(adb_payload_checksum(black_box(&payload_16m)))
    });
    bench("md5_16mb", &|| {
        md5_hex(black_box(&payload_16m)).len() as u64
    });
    bench("sha256_16mb", &|| {
        sha256_hex(black_box(&payload_16m)).len() as u64
    });
    bench("pit_parse_10k_x_64_entries", &|| {
        let mut acc = 0u64;
        for _ in 0..10_000 {
            acc += parse_pit_binary(black_box(&pit_64))
                .map(|p| p.entry_count as u64)
                .unwrap_or(0);
        }
        acc
    });
    bench("tar_inspect_10k_x_16_entries", &|| {
        let mut acc = 0u64;
        for _ in 0..10_000 {
            acc += inspect_tar_archive(black_box(&tar_16)).entries.len() as u64;
        }
        acc
    });
    bench("lz4_decompress_4mb_x_10", &|| {
        let mut acc = 0u64;
        for _ in 0..10 {
            acc += decompress_lz4_block(black_box(&lz4_blk), 8 * 1024 * 1024)
                .map(|v| v.len() as u64)
                .unwrap_or(0);
        }
        acc
    });
    bench("sparse_inspect_100k", &|| {
        let mut acc = 0u64;
        for _ in 0..100_000 {
            acc += inspect_sparse_image(black_box(&sparse_buf))
                .map(|r| r.expanded_size_bytes)
                .unwrap_or(0);
        }
        acc
    });
    bench("fastboot_parse_500k", &|| {
        let mut acc = 0u64;
        for _ in 0..500_000 {
            acc += parse_fastboot_packet(black_box(fb_pkt))
                .map(|p| p.payload.len() as u64)
                .unwrap_or(0);
        }
        acc
    });
}
