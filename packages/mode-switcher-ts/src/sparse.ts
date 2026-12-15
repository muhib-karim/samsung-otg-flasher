/**
 * AOSP libsparse (0xED26FF3A) encoder, automatic resparse splitter, and decoder.
 *
 * Splits oversized raw partition images (e.g. 1.5–3 GB Project Treble GSI `system.img`)
 * into spec-compliant Android Sparse images within bootloader `max-download-size` limits,
 * compressing contiguous zero 4096-byte blocks into 16-byte CHUNK_TYPE_FILL records.
 */

export const SPARSE_MAGIC = 0xed26ff3a;
export const SPARSE_FILE_HEADER_SIZE = 28;
export const SPARSE_CHUNK_HEADER_SIZE = 12;
export const SPARSE_DEFAULT_BLOCK_SIZE = 4096;

export const CHUNK_TYPE_RAW = 0xcac1;
export const CHUNK_TYPE_FILL = 0xcac2;
export const CHUNK_TYPE_DONT_CARE = 0xcac3;
export const CHUNK_TYPE_CRC32 = 0xcac4;

export function isSparseImage(bytes: Uint8Array): boolean {
  if (bytes.byteLength < SPARSE_FILE_HEADER_SIZE) return false;
  return new DataView(bytes.buffer, bytes.byteOffset, 4).getUint32(0, true) === SPARSE_MAGIC;
}

function isZeroBlock(raw: Uint8Array, offset: number, len: number): boolean {
  let i = offset;
  const end = offset + len;
  const end4 = end - ((end - i) & 3);
  for (; i < end4; i += 4) {
    if ((raw[i]! | raw[i + 1]! | raw[i + 2]! | raw[i + 3]!) !== 0) return false;
  }
  for (; i < end; i++) if (raw[i] !== 0) return false;
  return true;
}

function makeChunkHeader(type: number, blocks: number, payloadBytes: number): Uint8Array {
  const h = new Uint8Array(SPARSE_CHUNK_HEADER_SIZE);
  const v = new DataView(h.buffer);
  v.setUint16(0, type, true);
  v.setUint16(2, 0, true);
  v.setUint32(4, blocks, true);
  v.setUint32(8, SPARSE_CHUNK_HEADER_SIZE + payloadBytes, true);
  return h;
}

export function splitToSparseChunks(
  raw: Uint8Array,
  maxChunkBytes: number,
  blockSize = SPARSE_DEFAULT_BLOCK_SIZE,
): Uint8Array[] {
  if (raw.byteLength === 0) throw new Error("Cannot sparse-encode an empty image");
  if (blockSize < 1024 || blockSize % 4 !== 0) throw new Error(`Invalid sparse block size: ${blockSize}`);
  const minBudget = SPARSE_FILE_HEADER_SIZE + SPARSE_CHUNK_HEADER_SIZE * 3 + blockSize;
  if (maxChunkBytes < minBudget) throw new Error(`maxChunkBytes (${maxChunkBytes}) too small for block size ${blockSize}`);

  const totalBlocks = Math.ceil(raw.byteLength / blockSize);
  const payloadLimit = maxChunkBytes - SPARSE_FILE_HEADER_SIZE - SPARSE_CHUNK_HEADER_SIZE;
  const result: Uint8Array[] = [];
  let blk = 0;

  while (blk < totalBlocks) {
    const parts: Uint8Array[] = [];
    let bodyLen = 0;
    let chunks = 0;
    const pushPart = (p: Uint8Array) => { parts.push(p); bodyLen += p.byteLength; };

    if (blk > 0) { pushPart(makeChunkHeader(CHUNK_TYPE_DONT_CARE, blk, 0)); chunks++; }
    const startBlk = blk;

    while (blk < totalBlocks) {
      const off = blk * blockSize;
      const avail = Math.min(blockSize, raw.byteLength - off);
      if (isZeroBlock(raw, off, avail)) {
        if (bodyLen + SPARSE_CHUNK_HEADER_SIZE + 4 > payloadLimit && blk > startBlk) break;
        let run = 1;
        while (blk + run < totalBlocks) {
          const nOff = (blk + run) * blockSize;
          if (!isZeroBlock(raw, nOff, Math.min(blockSize, raw.byteLength - nOff))) break;
          run++;
        }
        pushPart(makeChunkHeader(CHUNK_TYPE_FILL, run, 4));
        pushPart(new Uint8Array(4));
        chunks++;
        blk += run;
      } else {
        const maxRawBlocks = Math.floor((payloadLimit - bodyLen - SPARSE_CHUNK_HEADER_SIZE) / blockSize);
        if (maxRawBlocks <= 0) {
          if (blk === startBlk) throw new Error("Budget too small for single RAW block");
          break;
        }
        let run = 1;
        while (run < maxRawBlocks && blk + run < totalBlocks) {
          const nOff = (blk + run) * blockSize;
          if (isZeroBlock(raw, nOff, Math.min(blockSize, raw.byteLength - nOff))) break;
          run++;
        }
        pushPart(makeChunkHeader(CHUNK_TYPE_RAW, run, run * blockSize));
        const rOff = blk * blockSize;
        const need = run * blockSize;
        const availRun = Math.min(need, raw.byteLength - rOff);
        if (availRun === need) {
          pushPart(raw.subarray(rOff, rOff + need));
        } else {
          const padded = new Uint8Array(need);
          padded.set(raw.subarray(rOff, rOff + availRun), 0);
          pushPart(padded);
        }
        chunks++;
        blk += run;
      }
    }

    if (blk < totalBlocks) { pushPart(makeChunkHeader(CHUNK_TYPE_DONT_CARE, totalBlocks - blk, 0)); chunks++; }

    const out = new Uint8Array(SPARSE_FILE_HEADER_SIZE + bodyLen);
    const hv = new DataView(out.buffer);
    hv.setUint32(0, SPARSE_MAGIC, true);
    hv.setUint16(4, 1, true);
    hv.setUint16(6, 0, true);
    hv.setUint16(8, SPARSE_FILE_HEADER_SIZE, true);
    hv.setUint16(10, SPARSE_CHUNK_HEADER_SIZE, true);
    hv.setUint32(12, blockSize, true);
    hv.setUint32(16, totalBlocks, true);
    hv.setUint32(20, chunks, true);
    hv.setUint32(24, 0, true);
    let pos = SPARSE_FILE_HEADER_SIZE;
    for (const p of parts) { out.set(p, pos); pos += p.byteLength; }
    result.push(out);
  }
  return result;
}

export function decodeSparseChunks(chunks: Uint8Array[]): Uint8Array {
  if (chunks.length === 0) throw new Error("No sparse chunks provided");
  const first = chunks[0]!;
  const fv = new DataView(first.buffer, first.byteOffset, SPARSE_FILE_HEADER_SIZE);
  if (fv.getUint32(0, true) !== SPARSE_MAGIC) throw new Error("Invalid sparse magic");
  const fileHdrSz = fv.getUint16(8, true);
  const chunkHdrSz = fv.getUint16(10, true);
  const blockSize = fv.getUint32(12, true);
  const totalBlocks = fv.getUint32(16, true);
  const out = new Uint8Array(totalBlocks * blockSize);

  for (const sparse of chunks) {
    const v = new DataView(sparse.buffer, sparse.byteOffset, sparse.byteLength);
    if (v.getUint32(0, true) !== SPARSE_MAGIC) throw new Error("Invalid sparse magic in chunk");
    if (v.getUint32(16, true) !== totalBlocks) throw new Error("Sparse chunk totalBlocks mismatch");
    const nChunks = v.getUint32(20, true);
    let pos = fileHdrSz;
    let outBlk = 0;
    for (let i = 0; i < nChunks; i++) {
      if (pos + chunkHdrSz > sparse.byteLength) throw new Error(`Truncated sparse chunk header #${i}`);
      const cType = v.getUint16(pos, true);
      const cBlks = v.getUint32(pos + 4, true);
      const cTotalSz = v.getUint32(pos + 8, true);
      if (cTotalSz < chunkHdrSz || pos + cTotalSz > sparse.byteLength) throw new Error(`Truncated sparse chunk payload #${i}`);
      if (outBlk + cBlks > totalBlocks) throw new Error(`Sparse chunk #${i} exceeds totalBlocks (${totalBlocks})`);
      const dataOff = pos + chunkHdrSz;
      if (cType === CHUNK_TYPE_RAW) {
        const len = cBlks * blockSize;
        if (dataOff + len > pos + cTotalSz) throw new Error(`RAW chunk #${i} size mismatch`);
        out.set(sparse.subarray(dataOff, dataOff + len), outBlk * blockSize);
      } else if (cType === CHUNK_TYPE_FILL) {
        if (dataOff + 4 > pos + cTotalSz) throw new Error(`FILL chunk #${i} missing 4-byte pattern`);
        const b0 = sparse[dataOff]!, b1 = sparse[dataOff + 1]!, b2 = sparse[dataOff + 2]!, b3 = sparse[dataOff + 3]!;
        if (b0 || b1 || b2 || b3) {
          const start = outBlk * blockSize, end = start + cBlks * blockSize;
          for (let p = start; p < end; p += 4) { out[p] = b0; out[p + 1] = b1; out[p + 2] = b2; out[p + 3] = b3; }
        }
      } else if (cType !== CHUNK_TYPE_DONT_CARE && cType !== CHUNK_TYPE_CRC32) {
        throw new Error(`Unsupported sparse chunk type: 0x${cType.toString(16)}`);
      }
      outBlk += cBlks;
      pos += cTotalSz;
    }
  }
  return out;
}
