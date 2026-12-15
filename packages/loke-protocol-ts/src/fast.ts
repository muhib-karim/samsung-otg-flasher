import { parsePit } from "./pit.js";
import type { PitData } from "./types.js";

export type FastBackendMode = "auto" | "wasm" | "js";
export type ActiveFastBackend = "wasm" | "js";

export interface TarArchiveEntry {
  name: string;
  sizeBytes: number;
  isLz4: boolean;
  checksumValid: boolean;
}

export interface TarArchiveReport {
  isValidUstar: boolean;
  hasMd5TrailerHint: boolean;
  entries: TarArchiveEntry[];
}

export interface SparseImageInspection {
  majorVersion: number;
  minorVersion: number;
  blockSize: number;
  totalBlocks: number;
  totalChunks: number;
  imageChecksum: number;
  expandedSizeBytes: number;
  rawChunks: number;
  fillChunks: number;
  dontCareChunks: number;
  crc32Chunks: number;
  valid: boolean;
  error: string | null;
}

export interface Lz4FrameInspection {
  valid: boolean;
  blockIndependence: boolean;
  hasBlockChecksum: boolean;
  hasContentSize: boolean;
  hasContentChecksum: boolean;
  blockMaxSizeBytes: number;
  contentSize: number | null;
  headerSize: number;
  headerChecksumOk: boolean;
}

export interface FastbootPacketParsed {
  tag: "INFO" | "TEXT" | "OKAY" | "DATA" | "FAIL" | "UNKNOWN";
  payload: string;
}

export interface FastStreamingSha256 {
  readonly backend: ActiveFastBackend;
  update(data: Uint8Array): void;
  digestHex(): string;
}

export interface FlasherFastWasmExports {
  wasm_crc32(data: Uint8Array): number;
  wasm_md5_hex(data: Uint8Array): string;
  wasm_sha256_hex(data: Uint8Array): string;
  wasm_adb_checksum(data: Uint8Array): number;
  wasm_xxh32(data: Uint8Array, seed: number): number;
  wasm_align_slice_size(unaligned: number): number;
  wasm_is_valid_pit_magic(data: Uint8Array): boolean;
  wasm_parse_pit_json(data: Uint8Array): string;
  wasm_inspect_tar_json(data: Uint8Array): string;
  wasm_inspect_sparse_json(data: Uint8Array): string | undefined;
  wasm_inspect_lz4_frame_json(data: Uint8Array): string | undefined;
  wasm_decompress_lz4_block(src: Uint8Array, maxOutput: number): Uint8Array;
  wasm_parse_fastboot_json(raw: Uint8Array): string | undefined;
  WasmStreamingSha256?: new () => { update(data: Uint8Array): void; digestHex(): string; free?: () => void };
}

let explicitMode: FastBackendMode | null = null;
let wasmModule: FlasherFastWasmExports | null = null;

function readEnvMode(): FastBackendMode {
  if (explicitMode) return explicitMode;
  const g = globalThis as Record<string, unknown>;
  const gMode = g.__FLASHER_FAST_MODE__;
  if (gMode === "wasm" || gMode === "js" || gMode === "auto") return gMode;
  const proc = g.process as { env?: Record<string, string | undefined> } | undefined;
  const forceJs = proc?.env?.FLASHER_FORCE_JS?.trim().toLowerCase();
  if (forceJs === "1" || forceJs === "true" || forceJs === "yes") return "js";
  const envVal = proc?.env?.FLASHER_FAST_BACKEND?.trim().toLowerCase();
  if (envVal === "wasm" || envVal === "js" || envVal === "auto") return envVal;
  return "auto";
}

export function setFastBackendMode(mode: FastBackendMode | null): void {
  explicitMode = mode;
}

export function registerFastWasmModule(mod: FlasherFastWasmExports | null): void {
  wasmModule = mod;
}

export function getActiveFastBackend(): ActiveFastBackend {
  const mode = readEnvMode();
  if (mode === "js") return "js";
  return wasmModule ? "wasm" : "js";
}

function activeWasm(): FlasherFastWasmExports | null {
  const mode = readEnvMode();
  if (mode === "js") return null;
  if (mode === "wasm" && !wasmModule) {
    throw new Error("FLASHER_FAST_BACKEND=wasm requested, but Rust/WASM module is not loaded. Call initFastWasmNode() or registerFastWasmModule().");
  }
  return wasmModule;
}

let pendingNodeInit: Promise<ActiveFastBackend> | null = null;

/**
 * Loads `rust/flasher-fast/pkg-node/flasher_fast.js` in Node.js environments when built,
 * while remaining completely tree-shakeable, CSP-safe (zero eval/Function), and browser-safe in Vite WebUSB builds.
 */
export async function initFastWasmNode(customPkgPath?: string): Promise<ActiveFastBackend> {
  if (readEnvMode() === "js") return "js";
  if (wasmModule) return "wasm";
  if (!customPkgPath && pendingNodeInit) return pendingNodeInit;

  const loader = (async (): Promise<ActiveFastBackend> => {
    const g = globalThis as Record<string, unknown>;
    const proc = g.process as { versions?: { node?: string }; cwd?: () => string } | undefined;
    if (!proc?.versions?.node) return "js";
    try {
      const dynImport = (p: string): Promise<Record<string, unknown>> => import(/* @vite-ignore */ p);
      const modPkg = await dynImport(["node", "module"].join(":"));
      const pathPkg = await dynImport(["node", "path"].join(":"));
      const urlPkg = await dynImport(["node", "url"].join(":"));
      const fsPkg = await dynImport(["node", "fs"].join(":"));
      const createRequire = modPkg.createRequire as (url: string) => (id: string) => unknown;
      const resolve = pathPkg.resolve as (...p: string[]) => string;
      const dirname = pathPkg.dirname as (p: string) => string;
      const existsSync = fsPkg.existsSync as (p: string) => boolean;
      const fileURLToPath = urlPkg.fileURLToPath as (u: string) => string;
      const pathToFileURL = urlPkg.pathToFileURL as (p: string) => { href: string };

      const metaUrl = import.meta.url;
      const here = dirname(metaUrl.startsWith("file:") ? fileURLToPath(metaUrl) : metaUrl);
      const cwd = typeof proc.cwd === "function" ? proc.cwd() : here;
      const candidates = customPkgPath
        ? [customPkgPath]
        : [
            resolve(here, "../../../rust/flasher-fast/pkg-node/flasher_fast.js"),
            resolve(here, "../../../../rust/flasher-fast/pkg-node/flasher_fast.js"),
            resolve(cwd, "rust/flasher-fast/pkg-node/flasher_fast.js"),
            resolve(cwd, "../rust/flasher-fast/pkg-node/flasher_fast.js"),
            resolve(cwd, "../../rust/flasher-fast/pkg-node/flasher_fast.js"),
          ];
      const target = candidates.find((p) => existsSync(p));
      if (!target) return getActiveFastBackend();
      const req = createRequire(pathToFileURL(target).href);
      const loaded = req(target) as FlasherFastWasmExports;
      if (loaded && typeof loaded.wasm_crc32 === "function") {
        wasmModule = loaded;
      }
    } catch {
      // Pure-JS fallback remains active when WASM pkg-node is not built
    }
    return getActiveFastBackend();
  })();

  if (!customPkgPath) pendingNodeInit = loader;
  try {
    return await loader;
  } finally {
    if (!customPkgPath) pendingNodeInit = null;
  }
}

// ---------------------------------------------------------------------------
// 100%-Parity Pure-JS Implementations
// ---------------------------------------------------------------------------

const ASCII = new TextDecoder("ascii");

const CRC32_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[i] = c >>> 0;
  }
  return t;
})();

export function jsCrc32(data: Uint8Array): number {
  let crc = 0xffffffff;
  for (let i = 0; i < data.byteLength; i++) {
    crc = CRC32_TABLE[(crc ^ data[i]!) & 0xff]! ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}

export function jsAdbPayloadChecksum(data: Uint8Array): number {
  let s0 = 0, s1 = 0, s2 = 0, s3 = 0;
  const len = data.byteLength;
  const lim = len - (len & 3);
  let i = 0;
  for (; i < lim; i += 4) {
    s0 = (s0 + data[i]!) >>> 0;
    s1 = (s1 + data[i + 1]!) >>> 0;
    s2 = (s2 + data[i + 2]!) >>> 0;
    s3 = (s3 + data[i + 3]!) >>> 0;
  }
  let sum = (s0 + s1 + s2 + s3) >>> 0;
  for (; i < len; i++) sum = (sum + data[i]!) >>> 0;
  return sum;
}

const MD5_S = new Uint8Array([
  7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
  5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
  4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
  6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
]);
const MD5_K = (() => {
  const k = new Uint32Array(64);
  for (let i = 0; i < 64; i++) k[i] = Math.floor(Math.abs(Math.sin(i + 1)) * 0x100000000) >>> 0;
  return k;
})();

export function jsMd5Hex(data: Uint8Array): string {
  const origLen = data.byteLength;
  const paddedLen = (((origLen + 8) >> 6) + 1) << 6;
  const buf = new Uint8Array(paddedLen);
  buf.set(data, 0);
  buf[origLen] = 0x80;
  const dv = new DataView(buf.buffer);
  const bitLenLo = (origLen << 3) >>> 0;
  const bitLenHi = Math.floor(origLen / 0x20000000) >>> 0;
  dv.setUint32(paddedLen - 8, bitLenLo, true);
  dv.setUint32(paddedLen - 4, bitLenHi, true);

  let a0 = 0x67452301, b0 = 0xefcdab89, c0 = 0x98badcfe, d0 = 0x10325476;
  const m = new Uint32Array(16);
  for (let off = 0; off < paddedLen; off += 64) {
    for (let j = 0; j < 16; j++) m[j] = dv.getUint32(off + j * 4, true);
    let a = a0, b = b0, c = c0, d = d0;
    for (let i = 0; i < 64; i++) {
      let f = 0, g = 0;
      if (i < 16) { f = (b & c) | (~b & d); g = i; }
      else if (i < 32) { f = (d & b) | (~d & c); g = (5 * i + 1) & 15; }
      else if (i < 48) { f = b ^ c ^ d; g = (3 * i + 5) & 15; }
      else { f = c ^ (b | ~d); g = (7 * i) & 15; }
      const tmp = d;
      d = c; c = b;
      const x = (a + f + MD5_K[i]! + m[g]!) >>> 0;
      const s = MD5_S[i]!;
      b = (b + (((x << s) | (x >>> (32 - s))) >>> 0)) >>> 0;
      a = tmp;
    }
    a0 = (a0 + a) >>> 0; b0 = (b0 + b) >>> 0; c0 = (c0 + c) >>> 0; d0 = (d0 + d) >>> 0;
  }
  const out = new Uint8Array(16);
  const ov = new DataView(out.buffer);
  ov.setUint32(0, a0, true); ov.setUint32(4, b0, true); ov.setUint32(8, c0, true); ov.setUint32(12, d0, true);
  let hex = "";
  for (let i = 0; i < 16; i++) hex += out[i]!.toString(16).padStart(2, "0");
  return hex;
}

const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

export class JsStreamingSha256 implements FastStreamingSha256 {
  readonly backend: ActiveFastBackend = "js";
  private h0 = 0x6a09e667; private h1 = 0xbb67ae85; private h2 = 0x3c6ef372; private h3 = 0xa54ff53a;
  private h4 = 0x510e527f; private h5 = 0x9b05688c; private h6 = 0x1f83d9ab; private h7 = 0x5be0cd19;
  private readonly buf = new Uint8Array(64);
  private readonly w = new Uint32Array(64);
  private bufLen = 0;
  private totalBytes = 0;

  private compress(block: Uint8Array, off: number): void {
    const w = this.w;
    for (let i = 0; i < 16; i++) {
      const j = off + i * 4;
      w[i] = ((block[j]! << 24) | (block[j + 1]! << 16) | (block[j + 2]! << 8) | block[j + 3]!) >>> 0;
    }
    for (let i = 16; i < 64; i++) {
      const a = w[i - 15]!, b = w[i - 2]!;
      const s0 = ((a >>> 7) | (a << 25)) ^ ((a >>> 18) | (a << 14)) ^ (a >>> 3);
      const s1 = ((b >>> 17) | (b << 15)) ^ ((b >>> 19) | (b << 13)) ^ (b >>> 10);
      w[i] = (w[i - 16]! + s0 + w[i - 7]! + s1) >>> 0;
    }
    let a = this.h0, b = this.h1, c = this.h2, d = this.h3;
    let e = this.h4, f = this.h5, g = this.h6, h = this.h7;
    for (let i = 0; i < 64; i++) {
      const S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
      const ch = (e & f) ^ (~e & g);
      const t1 = (h + S1 + ch + SHA256_K[i]! + w[i]!) >>> 0;
      const S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const t2 = (S0 + maj) >>> 0;
      h = g; g = f; f = e; e = (d + t1) >>> 0;
      d = c; c = b; b = a; a = (t1 + t2) >>> 0;
    }
    this.h0 = (this.h0 + a) >>> 0; this.h1 = (this.h1 + b) >>> 0;
    this.h2 = (this.h2 + c) >>> 0; this.h3 = (this.h3 + d) >>> 0;
    this.h4 = (this.h4 + e) >>> 0; this.h5 = (this.h5 + f) >>> 0;
    this.h6 = (this.h6 + g) >>> 0; this.h7 = (this.h7 + h) >>> 0;
  }

  update(data: Uint8Array): void {
    this.totalBytes += data.byteLength;
    let off = 0;
    if (this.bufLen > 0) {
      const need = Math.min(64 - this.bufLen, data.byteLength);
      this.buf.set(data.subarray(0, need), this.bufLen);
      this.bufLen += need; off += need;
      if (this.bufLen === 64) { this.compress(this.buf, 0); this.bufLen = 0; }
    }
    while (off + 64 <= data.byteLength) { this.compress(data, off); off += 64; }
    if (off < data.byteLength) {
      this.buf.set(data.subarray(off), 0);
      this.bufLen = data.byteLength - off;
    }
  }

  digestHex(): string {
    const bitsHi = Math.floor(this.totalBytes / 0x20000000);
    const bitsLo = (this.totalBytes * 8) >>> 0;
    this.buf[this.bufLen++] = 0x80;
    if (this.bufLen > 56) {
      this.buf.fill(0, this.bufLen, 64);
      this.compress(this.buf, 0);
      this.bufLen = 0;
    }
    this.buf.fill(0, this.bufLen, 56);
    const dv = new DataView(this.buf.buffer);
    dv.setUint32(56, bitsHi, false);
    dv.setUint32(60, bitsLo, false);
    this.compress(this.buf, 0);
    return [this.h0, this.h1, this.h2, this.h3, this.h4, this.h5, this.h6, this.h7]
      .map((x) => x.toString(16).padStart(8, "0")).join("");
  }
}

export function jsSha256Hex(data: Uint8Array): string {
  const h = new JsStreamingSha256();
  h.update(data);
  return h.digestHex();
}

const PRIME32_1 = 0x9e3779b1, PRIME32_2 = 0x85ebca77, PRIME32_3 = 0xc2b2ae3d, PRIME32_4 = 0x27d4eb2f, PRIME32_5 = 0x165667b1;
const rotl32 = (v: number, r: number) => ((v << r) | (v >>> (32 - r))) >>> 0;

export function jsXxh32(input: Uint8Array, seed = 0): number {
  const len = input.byteLength;
  let p = 0;
  let h32: number;
  const u32 = (o: number) => (input[o]! | (input[o + 1]! << 8) | (input[o + 2]! << 16) | (input[o + 3]! << 24)) >>> 0;
  if (len >= 16) {
    let v1 = (seed + PRIME32_1 + PRIME32_2) >>> 0;
    let v2 = (seed + PRIME32_2) >>> 0;
    let v3 = seed >>> 0;
    let v4 = (seed - PRIME32_1) >>> 0;
    while (p + 16 <= len) {
      v1 = Math.imul(rotl32((v1 + Math.imul(u32(p), PRIME32_2)) >>> 0, 13), PRIME32_1) >>> 0;
      v2 = Math.imul(rotl32((v2 + Math.imul(u32(p + 4), PRIME32_2)) >>> 0, 13), PRIME32_1) >>> 0;
      v3 = Math.imul(rotl32((v3 + Math.imul(u32(p + 8), PRIME32_2)) >>> 0, 13), PRIME32_1) >>> 0;
      v4 = Math.imul(rotl32((v4 + Math.imul(u32(p + 12), PRIME32_2)) >>> 0, 13), PRIME32_1) >>> 0;
      p += 16;
    }
    h32 = (rotl32(v1, 1) + rotl32(v2, 7) + rotl32(v3, 12) + rotl32(v4, 18)) >>> 0;
  } else {
    h32 = (seed + PRIME32_5) >>> 0;
  }
  h32 = (h32 + len) >>> 0;
  while (p + 4 <= len) {
    h32 = Math.imul(rotl32((h32 + Math.imul(u32(p), PRIME32_3)) >>> 0, 17), PRIME32_4) >>> 0;
    p += 4;
  }
  while (p < len) {
    h32 = Math.imul(rotl32((h32 + Math.imul(input[p]!, PRIME32_5)) >>> 0, 11), PRIME32_1) >>> 0;
    p++;
  }
  h32 = (h32 ^ (h32 >>> 15)) >>> 0;
  h32 = Math.imul(h32, PRIME32_2) >>> 0;
  h32 = (h32 ^ (h32 >>> 13)) >>> 0;
  h32 = Math.imul(h32, PRIME32_3) >>> 0;
  return (h32 ^ (h32 >>> 16)) >>> 0;
}

export function jsInspectLz4Frame(bytes: Uint8Array): Lz4FrameInspection | null {
  if (bytes.byteLength < 7) return null;
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (dv.getUint32(0, true) !== 0x184d2204) return null;
  const flg = bytes[4]!, bd = bytes[5]!;
  if ((flg >>> 6) !== 1) return null;
  const blockMaxSizes: Record<number, number> = { 4: 65536, 5: 262144, 6: 1048576, 7: 4194304 };
  const blockMaxSizeBytes = blockMaxSizes[(bd >>> 4) & 7];
  if (!blockMaxSizeBytes) return null;
  const blockIndependence = (flg & 0x20) !== 0;
  const hasBlockChecksum = (flg & 0x10) !== 0;
  const hasContentSize = (flg & 0x08) !== 0;
  const hasContentChecksum = (flg & 0x04) !== 0;
  const hasDictId = (flg & 0x01) !== 0;
  let pos = 6;
  let contentSize: number | null = null;
  if (hasContentSize) {
    if (bytes.byteLength < pos + 9) return null;
    contentSize = Number(dv.getBigUint64(pos, true));
    pos += 8;
  }
  if (hasDictId) {
    if (bytes.byteLength < pos + 5) return null;
    pos += 4;
  }
  if (bytes.byteLength <= pos) return null;
  const computed = (jsXxh32(bytes.subarray(4, pos), 0) >>> 8) & 0xff;
  const headerChecksumOk = bytes[pos] === computed;
  return {
    valid: headerChecksumOk, blockIndependence, hasBlockChecksum, hasContentSize, hasContentChecksum,
    blockMaxSizeBytes, contentSize, headerSize: pos + 1, headerChecksumOk,
  };
}

export function jsDecompressLz4Block(src: Uint8Array, maxOutput: number): Uint8Array {
  let out = new Uint8Array(Math.min(Math.max(src.byteLength * 2, 64), maxOutput));
  let op = 0, ip = 0;
  const ensure = (need: number) => {
    if (op + need > maxOutput) throw new Error("LZ4 decompressed output exceeds max_output limit");
    if (op + need > out.byteLength) {
      const next = new Uint8Array(Math.min(maxOutput, Math.max(out.byteLength * 2, op + need)));
      next.set(out.subarray(0, op), 0);
      out = next;
    }
  };
  while (ip < src.byteLength) {
    const token = src[ip++]!;
    let litLen = token >>> 4;
    if (litLen === 15) {
      while (true) {
        if (ip >= src.byteLength) throw new Error("Truncated LZ4 block input");
        const ex = src[ip++]!;
        litLen += ex;
        if (ex !== 255) break;
      }
    }
    if (ip + litLen > src.byteLength) throw new Error("Truncated LZ4 block input");
    ensure(litLen);
    out.set(src.subarray(ip, ip + litLen), op);
    ip += litLen; op += litLen;
    if (ip >= src.byteLength) break;
    if (ip + 2 > src.byteLength) throw new Error("Truncated LZ4 block input");
    const offset = src[ip]! | (src[ip + 1]! << 8);
    ip += 2;
    if (offset === 0 || offset > op) throw new Error("Invalid LZ4 back-reference match offset");
    let matchLen = (token & 0x0f) + 4;
    if ((token & 0x0f) === 15) {
      while (true) {
        if (ip >= src.byteLength) throw new Error("Truncated LZ4 block input");
        const ex = src[ip++]!;
        matchLen += ex;
        if (ex !== 255) break;
      }
    }
    ensure(matchLen);
    const start = op - offset;
    if (offset >= matchLen) {
      out.set(out.subarray(start, start + matchLen), op);
      op += matchLen;
    } else {
      for (let i = 0; i < matchLen; i++) out[op++] = out[start + (i % offset)]!;
    }
  }
  return out.subarray(0, op);
}

export function jsInspectSparseImage(bytes: Uint8Array): SparseImageInspection | null {
  if (bytes.byteLength < 28) return null;
  const dv = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (dv.getUint32(0, true) !== 0xed26ff3a) return null;
  const majorVersion = dv.getUint16(4, true), minorVersion = dv.getUint16(6, true);
  const fileHdrSz = dv.getUint16(8, true), chunkHdrSz = dv.getUint16(10, true);
  const blockSize = dv.getUint32(12, true), totalBlocks = dv.getUint32(16, true);
  const totalChunks = dv.getUint32(20, true), imageChecksum = dv.getUint32(24, true);
  const report: SparseImageInspection = {
    majorVersion, minorVersion, blockSize, totalBlocks, totalChunks, imageChecksum,
    expandedSizeBytes: totalBlocks * blockSize,
    rawChunks: 0, fillChunks: 0, dontCareChunks: 0, crc32Chunks: 0, valid: false, error: null,
  };
  if (majorVersion !== 1 || fileHdrSz < 28 || chunkHdrSz < 12) { report.error = "Unsupported sparse header version or header size"; return report; }
  if (blockSize === 0 || blockSize % 4 !== 0) { report.error = `Invalid sparse block_size: ${blockSize}`; return report; }
  if (bytes.byteLength < fileHdrSz) { report.error = "Truncated sparse file header"; return report; }
  let off = fileHdrSz, accounted = 0;
  for (let i = 0; i < totalChunks; i++) {
    if (off + chunkHdrSz > bytes.byteLength) { report.error = `Truncated sparse chunk header #${i}`; return report; }
    const cType = dv.getUint16(off, true);
    const cBlks = dv.getUint32(off + 4, true);
    const totalSz = dv.getUint32(off + 8, true);
    if (totalSz < chunkHdrSz || off + totalSz > bytes.byteLength) { report.error = `Truncated sparse chunk payload #${i}`; return report; }
    const dataSz = totalSz - chunkHdrSz;
    if (cType === 0xcac1) {
      if (dataSz !== cBlks * blockSize) { report.error = `RAW chunk #${i} byte length mismatch`; return report; }
      report.rawChunks++; accounted += cBlks;
    } else if (cType === 0xcac2) {
      if (dataSz !== 4) { report.error = `FILL chunk #${i} must have 4-byte pattern`; return report; }
      report.fillChunks++; accounted += cBlks;
    } else if (cType === 0xcac3) {
      if (dataSz !== 0) { report.error = `DONT_CARE chunk #${i} must have 0-byte payload`; return report; }
      report.dontCareChunks++; accounted += cBlks;
    } else if (cType === 0xcac4) {
      if (dataSz !== 4 || cBlks !== 0) { report.error = `CRC32 chunk #${i} malformed`; return report; }
      report.crc32Chunks++;
    } else {
      report.error = `Unknown sparse chunk type 0x${cType.toString(16)}`; return report;
    }
    off += totalSz;
  }
  if (accounted !== totalBlocks) { report.error = `Sparse block count mismatch: chunks account for ${accounted}, header says ${totalBlocks}`; return report; }
  report.valid = true;
  return report;
}

function readAsciiField(buf: Uint8Array, start: number, len: number): string {
  let end = start;
  const lim = Math.min(buf.byteLength, start + len);
  while (end < lim && buf[end] !== 0) end++;
  return ASCII.decode(buf.subarray(start, end)).trim();
}

export function jsInspectTarArchive(bytes: Uint8Array): TarArchiveReport {
  const entries: TarArchiveEntry[] = [];
  let isValidUstar = false;
  for (let off = 0; off + 512 <= bytes.byteLength; ) {
    const blk = bytes.subarray(off, off + 512);
    let allZero = true;
    for (let i = 0; i < 512; i++) if (blk[i] !== 0) { allZero = false; break; }
    if (allZero) { off += 512; continue; }
    if (!readAsciiField(blk, 257, 6).startsWith("ustar")) break;
    isValidUstar = true;
    const name = readAsciiField(blk, 0, 100);
    const sizeBytes = Number.parseInt(readAsciiField(blk, 124, 12) || "0", 8);
    if (Number.isNaN(sizeBytes) || sizeBytes < 0) break;
    const storedSum = Number.parseInt(readAsciiField(blk, 148, 8) || "0", 8);
    let sum = 0;
    for (let i = 0; i < 512; i++) sum += i >= 148 && i < 156 ? 32 : blk[i]!;
    entries.push({ name, sizeBytes, isLz4: name.toLowerCase().endsWith(".lz4"), checksumValid: !Number.isNaN(storedSum) && sum === storedSum });
    off += 512 + Math.ceil(sizeBytes / 512) * 512;
  }
  const hasMd5TrailerHint = bytes.byteLength >= 40 &&
    /[0-9a-f]{32}\s{1,2}\S+\.tar/i.test(ASCII.decode(bytes.subarray(Math.max(0, bytes.byteLength - 128))));
  return { isValidUstar, hasMd5TrailerHint, entries };
}

export function jsParseFastbootPacket(raw: Uint8Array): FastbootPacketParsed | null {
  if (raw.byteLength < 4) return null;
  const pfx = ASCII.decode(raw.subarray(0, 4));
  const tag: FastbootPacketParsed["tag"] =
    pfx === "INFO" || pfx === "TEXT" || pfx === "OKAY" || pfx === "DATA" || pfx === "FAIL" ? pfx : "UNKNOWN";
  let end = raw.byteLength;
  while (end > 4 && raw[end - 1] === 0) end--;
  return { tag, payload: ASCII.decode(raw.subarray(4, end)) };
}

// ---------------------------------------------------------------------------
// Public Dual-Mode Accelerator API (Rust/WASM primary, 100%-parity JS fallback)
// ---------------------------------------------------------------------------

export function fastCrc32(data: Uint8Array): number {
  const w = activeWasm();
  return w ? (w.wasm_crc32(data) >>> 0) : jsCrc32(data);
}

export function fastMd5Hex(data: Uint8Array): string {
  const w = activeWasm();
  return w ? w.wasm_md5_hex(data) : jsMd5Hex(data);
}

export function fastSha256HexSync(data: Uint8Array): string {
  const w = activeWasm();
  return w ? w.wasm_sha256_hex(data) : jsSha256Hex(data);
}

export function createFastStreamingSha256(): FastStreamingSha256 {
  const w = activeWasm();
  if (w?.WasmStreamingSha256) {
    const inner = new w.WasmStreamingSha256();
    return {
      backend: "wasm",
      update: (data: Uint8Array) => inner.update(data),
      digestHex: () => {
        const hex = inner.digestHex();
        inner.free?.();
        return hex;
      },
    };
  }
  return new JsStreamingSha256();
}

export function fastAdbPayloadChecksum(data: Uint8Array): number {
  const w = activeWasm();
  return w ? (w.wasm_adb_checksum(data) >>> 0) : jsAdbPayloadChecksum(data);
}

export function fastXxh32(data: Uint8Array, seed = 0): number {
  const w = activeWasm();
  return w ? (w.wasm_xxh32(data, seed >>> 0) >>> 0) : jsXxh32(data, seed);
}

export function fastParsePit(bytes: Uint8Array): PitData {
  const w = readEnvMode() === "wasm" ? activeWasm() : null;
  if (w) return JSON.parse(w.wasm_parse_pit_json(bytes)) as PitData;
  return parsePit(bytes);
}

export function fastInspectTarArchive(bytes: Uint8Array): TarArchiveReport {
  const w = activeWasm();
  if (w) return JSON.parse(w.wasm_inspect_tar_json(bytes)) as TarArchiveReport;
  return jsInspectTarArchive(bytes);
}

export function fastInspectSparseImage(bytes: Uint8Array): SparseImageInspection | null {
  const w = readEnvMode() === "wasm" ? activeWasm() : null;
  if (w) {
    const json = w.wasm_inspect_sparse_json(bytes);
    return json ? (JSON.parse(json) as SparseImageInspection) : null;
  }
  return jsInspectSparseImage(bytes);
}

export function fastInspectLz4Frame(bytes: Uint8Array): Lz4FrameInspection | null {
  const w = activeWasm();
  if (w) {
    const json = w.wasm_inspect_lz4_frame_json(bytes);
    return json ? (JSON.parse(json) as Lz4FrameInspection) : null;
  }
  return jsInspectLz4Frame(bytes);
}

export function fastDecompressLz4Block(src: Uint8Array, maxOutput: number): Uint8Array {
  const w = activeWasm();
  return w ? w.wasm_decompress_lz4_block(src, maxOutput) : jsDecompressLz4Block(src, maxOutput);
}

export function fastParseFastbootPacket(raw: Uint8Array): FastbootPacketParsed | null {
  const w = readEnvMode() === "wasm" ? activeWasm() : null;
  if (w) {
    const json = w.wasm_parse_fastboot_json(raw);
    return json ? (JSON.parse(json) as FastbootPacketParsed) : null;
  }
  return jsParseFastbootPacket(raw);
}
