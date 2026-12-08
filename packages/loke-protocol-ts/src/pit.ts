import { LokeProtocolError, type PitData, type PitEntry } from "./types.js";

export const PIT_MAGIC = 0x12349876;
export const PIT_HEADER_SIZE = 28;
export const PIT_ENTRY_SIZE = 132;
export const PIT_STRING_LEN = 32;
const MAX_PIT_ENTRIES = 1024;

export function pitSectorSizeBytes(deviceType: number): number {
  if (deviceType === 8) return 4096; // UFS
  if (deviceType === 2) return 512; // MMC
  return 0;
}

export function pitPartitionCapacityBytes(entry: PitEntry): number {
  return entry.blockCount * pitSectorSizeBytes(entry.deviceType);
}

function readCString(bytes: Uint8Array, offset: number, maxLen: number): string {
  let end = offset;
  const limit = Math.min(bytes.byteLength, offset + maxLen);
  while (end < limit && bytes[end] !== 0) {
    end++;
  }
  return new TextDecoder("ascii").decode(bytes.subarray(offset, end)).trim();
}

function writeCString(target: Uint8Array, offset: number, maxLen: number, value: string): void {
  const encoded = new TextEncoder().encode(value);
  const len = Math.min(encoded.byteLength, maxLen - 1);
  target.set(encoded.subarray(0, len), offset);
}

export function isValidPitMagic(bytes: Uint8Array): boolean {
  if (bytes.byteLength < PIT_HEADER_SIZE) return false;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  return view.getUint32(0, true) === PIT_MAGIC;
}

export function parsePit(bytes: Uint8Array): PitData {
  if (bytes.byteLength < PIT_HEADER_SIZE) {
    throw new LokeProtocolError(
      "TRUNCATED_PIT",
      `PIT blob too small for 28-byte header (${bytes.byteLength} bytes)`,
    );
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const magic = view.getUint32(0, true);
  if (magic !== PIT_MAGIC) {
    throw new LokeProtocolError(
      "INVALID_PIT_MAGIC",
      `Invalid PIT magic: expected 0x${PIT_MAGIC.toString(16)}, got 0x${magic.toString(16)}`,
    );
  }

  const entryCount = view.getUint32(4, true);
  if (entryCount > MAX_PIT_ENTRIES) {
    throw new LokeProtocolError(
      "INVALID_PIT_ENTRY_COUNT",
      `PIT entryCount ${entryCount} exceeds safe maximum ${MAX_PIT_ENTRIES}`,
    );
  }

  const requiredBytes = PIT_HEADER_SIZE + entryCount * PIT_ENTRY_SIZE;
  if (bytes.byteLength < requiredBytes) {
    throw new LokeProtocolError(
      "TRUNCATED_PIT",
      `PIT blob truncated: need ${requiredBytes} bytes for ${entryCount} entries, got ${bytes.byteLength}`,
    );
  }

  const unknown1 = view.getUint32(8, true);
  const unknown2 = view.getUint32(12, true);
  const entries: PitEntry[] = [];

  for (let i = 0; i < entryCount; i++) {
    const base = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
    entries.push({
      binaryType: view.getUint32(base + 0, true),
      deviceType: view.getUint32(base + 4, true),
      identifier: view.getUint32(base + 8, true),
      attributes: view.getUint32(base + 12, true),
      updateAttributes: view.getUint32(base + 16, true),
      blockSizeOrOffset: view.getUint32(base + 20, true),
      blockCount: view.getUint32(base + 24, true),
      fileOffset: view.getUint32(base + 28, true),
      fileSize: view.getUint32(base + 32, true),
      partitionName: readCString(bytes, base + 36, PIT_STRING_LEN),
      flashFilename: readCString(bytes, base + 68, PIT_STRING_LEN),
      fotaFilename: readCString(bytes, base + 100, PIT_STRING_LEN),
    });
  }

  return { magic, entryCount, unknown1, unknown2, entries };
}

export function buildSyntheticPit(entries: PitEntry[]): Uint8Array {
  const totalSize = PIT_HEADER_SIZE + entries.length * PIT_ENTRY_SIZE;
  const buf = new Uint8Array(totalSize);
  const view = new DataView(buf.buffer);
  view.setUint32(0, PIT_MAGIC, true);
  view.setUint32(4, entries.length >>> 0, true);

  for (let i = 0; i < entries.length; i++) {
    const e = entries[i]!;
    const base = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
    view.setUint32(base + 0, e.binaryType >>> 0, true);
    view.setUint32(base + 4, e.deviceType >>> 0, true);
    view.setUint32(base + 8, e.identifier >>> 0, true);
    view.setUint32(base + 12, e.attributes >>> 0, true);
    view.setUint32(base + 16, e.updateAttributes >>> 0, true);
    view.setUint32(base + 20, e.blockSizeOrOffset >>> 0, true);
    view.setUint32(base + 24, e.blockCount >>> 0, true);
    view.setUint32(base + 28, (e.fileOffset ?? 0) >>> 0, true);
    view.setUint32(base + 32, (e.fileSize ?? 0) >>> 0, true);
    writeCString(buf, base + 36, PIT_STRING_LEN, e.partitionName);
    writeCString(buf, base + 68, PIT_STRING_LEN, e.flashFilename);
    writeCString(buf, base + 100, PIT_STRING_LEN, e.fotaFilename);
  }
  return buf;
}
