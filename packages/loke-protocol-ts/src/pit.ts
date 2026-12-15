import { LokeProtocolError, type PitData, type PitEntry } from "./types.js";

export const PIT_MAGIC = 0x12349876;
export const PIT_HEADER_SIZE = 28;
export const PIT_ENTRY_SIZE = 132;
export const PIT_STRING_LEN = 32;
const MAX_PIT_ENTRIES = 1024;
const ASCII = new TextDecoder("ascii");
const UTF8 = new TextEncoder();

export const pitSectorSizeBytes = (deviceType: number): number => (deviceType === 8 ? 4096 : deviceType === 2 ? 512 : 0);
export const pitPartitionCapacityBytes = (entry: PitEntry): number => entry.blockCount * pitSectorSizeBytes(entry.deviceType);

function readCStr(bytes: Uint8Array, off: number, max: number): string {
  let end = off;
  const lim = Math.min(bytes.byteLength, off + max);
  while (end < lim && bytes[end] !== 0) end++;
  return ASCII.decode(bytes.subarray(off, end)).trim();
}

function writeCStr(target: Uint8Array, off: number, max: number, val: string): void {
  const enc = UTF8.encode(val);
  target.set(enc.subarray(0, Math.min(enc.byteLength, max - 1)), off);
}

export const isValidPitMagic = (bytes: Uint8Array): boolean =>
  bytes.byteLength >= PIT_HEADER_SIZE && new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength).getUint32(0, true) === PIT_MAGIC;

export function parsePit(bytes: Uint8Array): PitData {
  if (bytes.byteLength < PIT_HEADER_SIZE) throw new LokeProtocolError("TRUNCATED_PIT", `PIT blob too small (${bytes.byteLength} B)`);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const magic = view.getUint32(0, true);
  if (magic !== PIT_MAGIC) throw new LokeProtocolError("INVALID_PIT_MAGIC", `Invalid PIT magic: 0x${magic.toString(16)}`);
  const entryCount = view.getUint32(4, true);
  if (entryCount > MAX_PIT_ENTRIES) throw new LokeProtocolError("INVALID_PIT_ENTRY_COUNT", `PIT entryCount ${entryCount} exceeds ${MAX_PIT_ENTRIES}`);
  const need = PIT_HEADER_SIZE + entryCount * PIT_ENTRY_SIZE;
  if (bytes.byteLength < need) throw new LokeProtocolError("TRUNCATED_PIT", `PIT truncated: need ${need} B, got ${bytes.byteLength}`);

  const entries: PitEntry[] = [];
  for (let i = 0; i < entryCount; i++) {
    const b = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
    const u = (o: number) => view.getUint32(b + o, true);
    entries.push({
      binaryType: u(0), deviceType: u(4), identifier: u(8), attributes: u(12), updateAttributes: u(16),
      blockSizeOrOffset: u(20), blockCount: u(24), fileOffset: u(28), fileSize: u(32),
      partitionName: readCStr(bytes, b + 36, PIT_STRING_LEN),
      flashFilename: readCStr(bytes, b + 68, PIT_STRING_LEN),
      fotaFilename: readCStr(bytes, b + 100, PIT_STRING_LEN),
    });
  }
  return { magic, entryCount, unknown1: view.getUint32(8, true), unknown2: view.getUint32(12, true), entries };
}

export function buildSyntheticPit(entries: PitEntry[]): Uint8Array {
  const buf = new Uint8Array(PIT_HEADER_SIZE + entries.length * PIT_ENTRY_SIZE);
  const view = new DataView(buf.buffer);
  view.setUint32(0, PIT_MAGIC, true);
  view.setUint32(4, entries.length >>> 0, true);
  entries.forEach((e, i) => {
    const b = PIT_HEADER_SIZE + i * PIT_ENTRY_SIZE;
    [e.binaryType, e.deviceType, e.identifier, e.attributes, e.updateAttributes, e.blockSizeOrOffset, e.blockCount, e.fileOffset ?? 0, e.fileSize ?? 0]
      .forEach((v, idx) => view.setUint32(b + idx * 4, v >>> 0, true));
    writeCStr(buf, b + 36, PIT_STRING_LEN, e.partitionName);
    writeCStr(buf, b + 68, PIT_STRING_LEN, e.flashFilename);
    writeCStr(buf, b + 100, PIT_STRING_LEN, e.fotaFilename);
  });
  return buf;
}
