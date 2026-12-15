import { describe, expect, it, beforeAll, afterAll } from "vitest";
import {
  buildSyntheticPit,
  createFastStreamingSha256,
  fastAdbPayloadChecksum,
  fastCrc32,
  fastDecompressLz4Block,
  fastInspectLz4Frame,
  fastInspectSparseImage,
  fastInspectTarArchive,
  fastMd5Hex,
  fastParseFastbootPacket,
  fastParsePit,
  fastSha256HexSync,
  fastXxh32,
  getActiveFastBackend,
  initFastWasmNode,
  jsAdbPayloadChecksum,
  jsCrc32,
  jsDecompressLz4Block,
  jsInspectLz4Frame,
  jsInspectSparseImage,
  jsInspectTarArchive,
  jsMd5Hex,
  jsParseFastbootPacket,
  jsSha256Hex,
  jsXxh32,
  parsePit,
  setFastBackendMode,
} from "../src/index.js";

function buildTarFixture(): Uint8Array {
  const mkHdr = (name: string, size: number) => {
    const blk = new Uint8Array(512);
    const enc = new TextEncoder();
    blk.set(enc.encode(name), 0);
    blk.set(enc.encode(`${size.toString(8).padStart(11, "0")}\0`), 124);
    blk.set(enc.encode("ustar\0"), 257);
    blk.fill(0x20, 148, 156);
    let sum = 0;
    for (let i = 0; i < 512; i++) sum += blk[i]!;
    blk.set(enc.encode(`${sum.toString(8).padStart(6, "0")}\0 `), 148);
    return blk;
  };
  const h1 = mkHdr("recovery.img.lz4", 512);
  const d1 = new Uint8Array(512).fill(0xaa);
  const h2 = mkHdr("vbmeta.img", 256);
  const d2 = new Uint8Array(512).fill(0xbb);
  const eof = new Uint8Array(1024);
  const md5 = new TextEncoder().encode("0123456789abcdef0123456789abcdef  AP_G975F.tar\n");
  const out = new Uint8Array(h1.length + d1.length + h2.length + d2.length + eof.length + md5.length);
  let p = 0;
  for (const part of [h1, d1, h2, d2, eof, md5]) { out.set(part, p); p += part.length; }
  return out;
}

function buildSparseFixture(): Uint8Array {
  const out = new Uint8Array(28 + 12 + 4096 + 16 + 12 + 16);
  const dv = new DataView(out.buffer);
  dv.setUint32(0, 0xed26ff3a, true);
  dv.setUint16(4, 1, true); dv.setUint16(6, 0, true);
  dv.setUint16(8, 28, true); dv.setUint16(10, 12, true);
  dv.setUint32(12, 4096, true); dv.setUint32(16, 4, true); dv.setUint32(20, 4, true); dv.setUint32(24, 0, true);
  let p = 28;
  dv.setUint16(p, 0xcac1, true); dv.setUint32(p + 4, 1, true); dv.setUint32(p + 8, 12 + 4096, true);
  out.fill(0x55, p + 12, p + 12 + 4096); p += 12 + 4096;
  dv.setUint16(p, 0xcac2, true); dv.setUint32(p + 4, 2, true); dv.setUint32(p + 8, 16, true);
  dv.setUint32(p + 12, 0xdeadbeef, true); p += 16;
  dv.setUint16(p, 0xcac3, true); dv.setUint32(p + 4, 1, true); dv.setUint32(p + 8, 12, true); p += 12;
  dv.setUint16(p, 0xcac4, true); dv.setUint32(p + 4, 0, true); dv.setUint32(p + 8, 16, true);
  dv.setUint32(p + 12, 0x12345678, true);
  return out;
}

function buildLz4FrameFixture(): Uint8Array {
  const hdr = new Uint8Array(15);
  const dv = new DataView(hdr.buffer);
  dv.setUint32(0, 0x184d2204, true);
  hdr[4] = 0x68; hdr[5] = 0x70;
  dv.setBigUint64(6, 1048576n, true);
  hdr[14] = (jsXxh32(hdr.subarray(4, 14), 0) >>> 8) & 0xff;
  return hdr;
}

describe("flasher-fast dual-mode (Rust/WASM + 100%-parity pure-JS fallback)", () => {
  beforeAll(async () => {
    await initFastWasmNode();
  });

  afterAll(() => {
    setFastBackendMode(null);
  });

  it("honors explicit backend mode toggle and matches RFC digest vectors", () => {
    const enc = new TextEncoder();
    const empty = new Uint8Array(0);
    const abc = enc.encode("abc");
    const digits = enc.encode("123456789");

    const envBackend = process.env.FLASHER_FAST_BACKEND?.toLowerCase();
    if (envBackend === "js") expect(getActiveFastBackend()).toBe("js");
    if (envBackend === "wasm") expect(getActiveFastBackend()).toBe("wasm");

    expect(fastCrc32(digits)).toBe(0xcbf43926);
    expect(fastCrc32(empty)).toBe(0);
    expect(fastMd5Hex(empty)).toBe("d41d8cd98f00b204e9800998ecf8427e");
    expect(fastMd5Hex(abc)).toBe("900150983cd24fb0d6963f7d28e17f72");
    expect(fastSha256HexSync(empty)).toBe("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    expect(fastSha256HexSync(abc)).toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

    const stream = createFastStreamingSha256();
    stream.update(enc.encode("a"));
    stream.update(enc.encode("bc"));
    expect(stream.digestHex()).toBe("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  });

  it("maintains bit-exact parity between active backend and pure-JS fallback across all protocol parsers", () => {
    const payload = new Uint8Array(4099);
    for (let i = 0; i < payload.length; i++) payload[i] = (i * 131 + 17) & 0xff;

    expect(fastCrc32(payload)).toBe(jsCrc32(payload));
    expect(fastMd5Hex(payload)).toBe(jsMd5Hex(payload));
    expect(fastSha256HexSync(payload)).toBe(jsSha256Hex(payload));
    expect(fastAdbPayloadChecksum(payload)).toBe(jsAdbPayloadChecksum(payload));
    expect(fastXxh32(payload, 0)).toBe(jsXxh32(payload, 0));

    // PIT binary parser parity
    const pitRaw = buildSyntheticPit([
      { binaryType: 0, deviceType: 8, identifier: 15, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 0, blockCount: 16384, partitionName: "RECOVERY", flashFilename: "recovery.img", fotaFilename: "" },
      { binaryType: 0, deviceType: 8, identifier: 16, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 16384, blockCount: 2048, partitionName: "VBMETA", flashFilename: "vbmeta.img", fotaFilename: "" },
    ]);
    expect(fastParsePit(pitRaw)).toEqual(parsePit(pitRaw));

    // TAR USTAR + checksum + MD5 trailer parity
    const tarRaw = buildTarFixture();
    const tarRes = fastInspectTarArchive(tarRaw);
    expect(tarRes).toEqual(jsInspectTarArchive(tarRaw));
    expect(tarRes.isValidUstar).toBe(true);
    expect(tarRes.hasMd5TrailerHint).toBe(true);
    expect(tarRes.entries[0]?.checksumValid).toBe(true);

    // Sparse image inspection parity
    const sparseRaw = buildSparseFixture();
    const spRes = fastInspectSparseImage(sparseRaw);
    expect(spRes).toEqual(jsInspectSparseImage(sparseRaw));
    expect(spRes?.valid).toBe(true);
    expect(spRes?.crc32Chunks).toBe(1);

    // LZ4 frame header + block decompression parity
    const lz4Hdr = buildLz4FrameFixture();
    expect(fastInspectLz4Frame(lz4Hdr)).toEqual(jsInspectLz4Frame(lz4Hdr));
    const lz4Block = new Uint8Array([0x44, 0x41, 0x42, 0x43, 0x44, 0x04, 0x00]);
    expect(Array.from(fastDecompressLz4Block(lz4Block, 64))).toEqual(Array.from(jsDecompressLz4Block(lz4Block, 64)));
    expect(new TextDecoder().decode(fastDecompressLz4Block(lz4Block, 64))).toBe("ABCDABCDABCD");

    // Fastboot packet classifier parity
    const fbRaw = new TextEncoder().encode("DATA01000000\0\0");
    expect(fastParseFastbootPacket(fbRaw)).toEqual(jsParseFastbootPacket(fbRaw));
  });

  it("can switch dynamically to pure-JS fallback at runtime", () => {
    const prev = getActiveFastBackend();
    setFastBackendMode("js");
    expect(getActiveFastBackend()).toBe("js");
    expect(fastCrc32(new TextEncoder().encode("123456789"))).toBe(0xcbf43926);
    expect(createFastStreamingSha256().backend).toBe("js");
    setFastBackendMode(null);
    expect(getActiveFastBackend()).toBe(prev);
  });

  it("honors FLASHER_FORCE_JS=1 to force pure-JS parity fallback", () => {
    const prevForce = process.env.FLASHER_FORCE_JS;
    const prevBackend = process.env.FLASHER_FAST_BACKEND;
    try {
      setFastBackendMode(null);
      process.env.FLASHER_FORCE_JS = "1";
      process.env.FLASHER_FAST_BACKEND = "wasm";
      expect(getActiveFastBackend()).toBe("js");
      expect(fastCrc32(new TextEncoder().encode("123456789"))).toBe(0xcbf43926);
    } finally {
      if (prevForce === undefined) delete process.env.FLASHER_FORCE_JS;
      else process.env.FLASHER_FORCE_JS = prevForce;
      if (prevBackend === undefined) delete process.env.FLASHER_FAST_BACKEND;
      else process.env.FLASHER_FAST_BACKEND = prevBackend;
      setFastBackendMode(null);
    }
  });
});
