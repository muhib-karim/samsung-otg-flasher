#!/usr/bin/env node
/**
 * Reproducible before/after microbenchmark comparing pure-JS fallback vs
 * fat-LTO Rust/WASM (`rust/flasher-fast`) on identical payloads.
 *
 * Usage:
 *   npm run build
 *   (cd rust/flasher-fast && wasm-pack build --release --target nodejs --out-dir pkg-node -- --features wasm)
 *   node scripts/bench-flasher-fast.mjs
 */
import { performance } from "node:perf_hooks";
import {
  buildSyntheticPit,
  createFastStreamingSha256,
  fastAdbPayloadChecksum,
  fastCrc32,
  fastDecompressLz4Block,
  fastInspectSparseImage,
  fastInspectTarArchive,
  fastMd5Hex,
  fastParseFastbootPacket,
  fastParsePit,
  fastSha256HexSync,
  getActiveFastBackend,
  initFastWasmNode,
  setFastBackendMode,
} from "../packages/loke-protocol-ts/dist/index.js";

function median(arr) {
  const s = [...arr].sort((a, b) => a - b);
  return s[Math.floor(s.length / 2)];
}

function measure(fn, runs = 5) {
  // Warmup
  fn();
  const times = [];
  for (let i = 0; i < runs; i++) {
    const t0 = performance.now();
    fn();
    times.push(performance.now() - t0);
  }
  return median(times);
}

// Shared realistic payloads
const payload16M = new Uint8Array(16 * 1024 * 1024);
for (let i = 0; i < payload16M.length; i++) payload16M[i] = (Math.imul(i, 2654435761) >>> 24) & 0xff;

const pit64 = buildSyntheticPit(
  Array.from({ length: 64 }, (_, i) => ({
    binaryType: 0, deviceType: 8, identifier: i + 1, attributes: 5, updateAttributes: 1,
    blockSizeOrOffset: i * 32768, blockCount: 32768,
    partitionName: `PART_${String(i).padStart(2, "0")}`,
    flashFilename: `part_${String(i).padStart(2, "0")}.img`,
    fotaFilename: "",
  })),
);

const tar16 = (() => {
  const parts = [];
  const enc = new TextEncoder();
  for (let i = 0; i < 16; i++) {
    const blk = new Uint8Array(512);
    blk.set(enc.encode(`partition_${String(i).padStart(2, "0")}.img.lz4`), 0);
    blk.set(enc.encode(`${(512).toString(8).padStart(11, "0")}\0`), 124);
    blk.set(enc.encode("ustar\0"), 257);
    blk.fill(0x20, 148, 156);
    let sum = 0;
    for (let k = 0; k < 512; k++) sum += blk[k];
    blk.set(enc.encode(`${sum.toString(8).padStart(6, "0")}\0 `), 148);
    parts.push(blk, new Uint8Array(512).fill(0x42));
  }
  parts.push(new Uint8Array(1024), enc.encode("d41d8cd98f00b204e9800998ecf8427e  AP_TEST.tar\n"));
  const total = parts.reduce((a, b) => a + b.byteLength, 0);
  const out = new Uint8Array(total);
  let p = 0;
  for (const x of parts) { out.set(x, p); p += x.byteLength; }
  return out;
})();

const sparseSample = (() => {
  const out = new Uint8Array(28 + 12 + 4 * 4096 + 16 + 12);
  const dv = new DataView(out.buffer);
  dv.setUint32(0, 0xed26ff3a, true);
  dv.setUint16(4, 1, true); dv.setUint16(6, 0, true);
  dv.setUint16(8, 28, true); dv.setUint16(10, 12, true);
  dv.setUint32(12, 4096, true); dv.setUint32(16, 64, true); dv.setUint32(20, 3, true);
  let p = 28;
  dv.setUint16(p, 0xcac1, true); dv.setUint32(p + 4, 4, true); dv.setUint32(p + 8, 12 + 4 * 4096, true);
  p += 12 + 4 * 4096;
  dv.setUint16(p, 0xcac2, true); dv.setUint32(p + 4, 30, true); dv.setUint32(p + 8, 16, true);
  p += 16;
  dv.setUint16(p, 0xcac3, true); dv.setUint32(p + 4, 30, true); dv.setUint32(p + 8, 12, true);
  return out;
})();

const lz4Block4M = (() => {
  const target = 4 * 1024 * 1024;
  const lit = 64;
  const matchRem = target - lit - 4 - 15;
  const full255 = Math.floor(matchRem / 255);
  const tail = matchRem % 255;
  const src = new Uint8Array(2 + lit + 2 + full255 + 1);
  src[0] = 0xff; src[1] = lit - 15;
  for (let i = 0; i < lit; i++) src[2 + i] = ((i * 37) + 11) & 0xff;
  src[2 + lit] = lit & 0xff; src[3 + lit] = (lit >>> 8) & 0xff;
  src.fill(255, 4 + lit, 4 + lit + full255);
  src[4 + lit + full255] = tail;
  return src;
})();

const fbPkt = new TextEncoder().encode("DATA01000000\0\0");

const cases = [
  ["CRC-32 IEEE (16 MiB)", () => fastCrc32(payload16M)],
  ["ADB payload checksum (16 MiB)", () => fastAdbPayloadChecksum(payload16M)],
  ["MD5 digest (16 MiB)", () => fastMd5Hex(payload16M)],
  ["SHA-256 digest (16 MiB)", () => fastSha256HexSync(payload16M)],
  ["Streaming SHA-256 (16 MiB in 4 MiB slices)", () => {
    const h = createFastStreamingSha256();
    for (let o = 0; o < payload16M.length; o += 4 * 1024 * 1024) h.update(payload16M.subarray(o, o + 4 * 1024 * 1024));
    return h.digestHex();
  }],
  ["LZ4 block decompress (4 MiB × 10)", () => {
    let n = 0;
    for (let i = 0; i < 10; i++) n += fastDecompressLz4Block(lz4Block4M, 8 * 1024 * 1024).byteLength;
    return n;
  }],
  ["TAR USTAR + checksum scan (2,000 × 16 entries)", () => {
    let n = 0;
    for (let i = 0; i < 2000; i++) n += fastInspectTarArchive(tar16).entries.length;
    return n;
  }],
  ["Sparse image validate (20,000 × 3 chunks)", () => {
    let n = 0;
    for (let i = 0; i < 20000; i++) n += fastInspectSparseImage(sparseSample)?.expandedSizeBytes ?? 0;
    return n;
  }],
  ["Odin PIT parse (2,000 × 64 entries)", () => {
    let n = 0;
    for (let i = 0; i < 2000; i++) n += fastParsePit(pit64).entryCount;
    return n;
  }],
  ["Fastboot packet classify (100,000 pkts)", () => {
    let n = 0;
    for (let i = 0; i < 100000; i++) n += fastParseFastbootPacket(fbPkt)?.payload.length ?? 0;
    return n;
  }],
];

await initFastWasmNode();
const hasWasm = getActiveFastBackend() === "wasm";
console.log(`Active WASM available: ${hasWasm}`);
console.log("\n| Workload | Pure-JS (ms) | Rust/WASM (ms) | Speedup |");
console.log("| --- | ---: | ---: | ---: |");

for (const [label, fn] of cases) {
  setFastBackendMode("js");
  const jsResult = fn();
  const jsMs = measure(fn, 5);
  let wasmMs = NaN;
  let speedup = "n/a";
  if (hasWasm) {
    setFastBackendMode("wasm");
    const wasmResult = fn();
    if (JSON.stringify(wasmResult) !== JSON.stringify(jsResult)) {
      throw new Error(`Parity mismatch on ${label}: JS=${jsResult} vs WASM=${wasmResult}`);
    }
    wasmMs = measure(fn, 5);
    speedup = `${(jsMs / wasmMs).toFixed(2)}x`;
  }
  console.log(`| ${label} | ${jsMs.toFixed(3)} | ${Number.isFinite(wasmMs) ? wasmMs.toFixed(3) : "n/a"} | **${speedup}** |`);
}
