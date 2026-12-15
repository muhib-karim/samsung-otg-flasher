/**
 * Browser Origin Private File System (OPFS) zero-RAM streaming cache for WebUSB.
 *
 * Streams multi-gigabyte OS packages directly to OPFS (using <4 MB RAM instead of
 * buffering 2x the file size in JS heap) and caches verified artifacts across sessions.
 */

import { createFastStreamingSha256 } from "@universal-android-flasher/loke-protocol";

export interface OpfsCacheEntry {
  name: string;
  sizeBytes: number;
}

export function isOpfsSupported(): boolean {
  return typeof navigator !== "undefined" && typeof navigator.storage?.getDirectory === "function";
}

async function getCacheDir(): Promise<FileSystemDirectoryHandle | null> {
  if (!isOpfsSupported()) return null;
  try {
    const root = await navigator.storage.getDirectory();
    return await root.getDirectoryHandle("uaf-cache-v2", { create: true });
  } catch {
    return null;
  }
}

export async function getCachedOpfsFile(name: string): Promise<File | null> {
  const dir = await getCacheDir();
  if (!dir) return null;
  try {
    const fh = await dir.getFileHandle(name);
    const f = await fh.getFile();
    return f.size > 0 ? f : null;
  } catch {
    return null;
  }
}

export async function deleteCachedOpfsFile(name: string): Promise<void> {
  const dir = await getCacheDir();
  if (!dir) return;
  try { await dir.removeEntry(name); } catch { /* ignore */ }
}

export async function listOpfsCache(): Promise<OpfsCacheEntry[]> {
  const dir = await getCacheDir();
  if (!dir) return [];
  const entries: OpfsCacheEntry[] = [];
  try {
    const iter = (dir as unknown as { values?: () => AsyncIterable<FileSystemHandle> }).values?.();
    if (!iter) return [];
    for await (const h of iter) {
      if (h.kind === "file") {
        const f = await (h as FileSystemFileHandle).getFile();
        entries.push({ name: h.name, sizeBytes: f.size });
      }
    }
  } catch { /* ignore */ }
  return entries.sort((a, b) => b.sizeBytes - a.sizeBytes);
}

export async function clearOpfsCache(): Promise<void> {
  const dir = await getCacheDir();
  if (!dir) return;
  const list = await listOpfsCache();
  await Promise.all(list.map((e) => deleteCachedOpfsFile(e.name)));
}

/**
 * Streams an HTTP Response directly into OPFS without holding the full file in RAM.
 * Returns a standard `File` handle ready for zero-RAM `File.slice()` sideloading.
 * Falls back to `null` if OPFS writable streams are unavailable in the current browser.
 */
export async function streamResponseToOpfs(
  name: string,
  resp: Response,
  onProgress?: (loadedBytes: number, totalBytes: number) => void,
): Promise<File | null> {
  const dir = await getCacheDir();
  if (!dir || !resp.body) return null;
  const total = Number(resp.headers.get("content-length") || "0");
  let fh: FileSystemFileHandle;
  try {
    fh = await dir.getFileHandle(name, { create: true });
    if (typeof fh.createWritable !== "function") return null;
  } catch {
    return null;
  }
  const writable = await fh.createWritable();
  const reader = resp.body.getReader();
  let loaded = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        const chunk: Uint8Array<ArrayBuffer> =
          value.buffer instanceof ArrayBuffer ? (value as Uint8Array<ArrayBuffer>) : new Uint8Array(value);
        await writable.write(chunk);
        loaded += value.byteLength;
        onProgress?.(loaded, total);
      }
    }
    await writable.close();
    return await fh.getFile();
  } catch (e) {
    try { await writable.abort(); } catch { /* ignore */ }
    await deleteCachedOpfsFile(name);
    throw e;
  }
}

/** Computes SHA-256 of a File/Blob or Uint8Array using subtle crypto (chunks via arrayBuffer when <=150MB, or pure incremental JS fallback if needed). */
export async function hashFileSha256(file: File): Promise<string> {
  // For files <= 256 MB, native C++ WebCrypto digest is ultra-fast (~500 MB/s).
  // For larger files (>256 MB), use incremental streaming pure-TS SHA-256 in 4 MB slices (constant 4 MB RAM!).
  if (file.size <= 256 * 1024 * 1024) {
    const buf = await file.arrayBuffer();
    const digest = await crypto.subtle.digest("SHA-256", buf);
    return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
  }
  const hasher = createFastStreamingSha256();
  const SLICE = 4 * 1024 * 1024;
  for (let off = 0; off < file.size; off += SLICE) {
    const chunk = new Uint8Array(await file.slice(off, Math.min(file.size, off + SLICE)).arrayBuffer());
    hasher.update(chunk);
  }
  return hasher.digestHex();
}

const K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

/** Zero-dependency constant-RAM streaming SHA-256 for multi-GB OPFS files. */
export class StreamingSha256 {
  private h0 = 0x6a09e667; private h1 = 0xbb67ae85; private h2 = 0x3c6ef372; private h3 = 0xa54ff53a;
  private h4 = 0x510e527f; private h5 = 0x9b05688c; private h6 = 0x1f83d9ab; private h7 = 0x5be0cd19;
  private readonly buf = new Uint8Array(64);
  private readonly w = new Uint32Array(64);
  private bufLen = 0;
  private totalBytes = 0;

  private compress(block: Uint8Array, off: number) {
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
      const t1 = (h + S1 + ch + K[i]! + w[i]!) >>> 0;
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

  update(data: Uint8Array) {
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
