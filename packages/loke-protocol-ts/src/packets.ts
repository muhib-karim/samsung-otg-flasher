import { LokeProtocolError, type DeviceInfo, type LokeResponse, type PitEntry } from "./types.js";

export const HANDSHAKE_REQUEST = new Uint8Array([0x4f, 0x44, 0x49, 0x4e]); // "ODIN"
export const HANDSHAKE_EXPECTED = new Uint8Array([0x4c, 0x4f, 0x4b, 0x45]); // "LOKE"
export const DVIF_REQUEST = new Uint8Array([0x44, 0x56, 0x49, 0x46]); // "DVIF"

export const LOKE_CONTROL_PACKET_SIZE = 1024;
export const LOKE_RESPONSE_SIZE = 8;
export const LOKE_PIT_CHUNK_SIZE = 500;
export const LOKE_SLICE_ALIGNMENT = 0x20000;
export const LOKE_MAX_SLICE_SIZE = 30 * 1024 * 1024;
export const LOKE_PACKET_SIZE_V2 = 0x100000;
export const LOKE_PACKET_SIZE_LEGACY = 0x20000;
export const LOKE_DEFAULT_PROTOCOL_VERSION = 0x05;
export const LOKE_STATUS_FAIL = 0xffffffff;
export const LOKE_STREAMING_CHUNK_ACK = 0x00;

export const CONTROL_TYPE_SESSION = 0x64;
export const CONTROL_TYPE_PIT_FILE = 0x65;
export const CONTROL_TYPE_FILE_TRANSFER = 0x66;
export const CONTROL_TYPE_END_SESSION = 0x67;

export const SESSION_REQ_BEGIN = 0x00;
export const SESSION_REQ_TOTAL_BYTES = 0x02;
export const SESSION_REQ_PACKET_SIZE = 0x05;
export const PIT_REQ_DUMP = 0x01;
export const PIT_REQ_PART = 0x02;
export const PIT_REQ_END_TRANSFER = 0x03;
export const XFER_REQ_FLASH = 0x00;
export const XFER_REQ_SLICE = 0x02;
export const XFER_REQ_END = 0x03;
export const END_SESSION_NO_REBOOT = 0x00;
export const END_SESSION_REBOOT = 0x01;
export const END_SESSION_REBOOT_DOWNLOAD = 0x02;

export const CUSTOM_OS_ALLOWED_PARTITIONS = new Set(["RECOVERY", "VBMETA"]);
export const CRITICAL_DENYLIST_PARTITIONS = new Set([
  "SBOOT", "BOOTLOADER", "BL", "CM", "PARAM", "UP_PARAM", "EFS", "CPEFS",
  "SEC_EFS", "NVDATA", "NV_DATA", "PIT", "BOTA0", "BOTA1", "BOTA2", "KEYSTORAGE", "UH", "STEADY",
]);

function makeControlPacket(...words: number[]): Uint8Array {
  const buf = new Uint8Array(LOKE_CONTROL_PACKET_SIZE);
  const view = new DataView(buf.buffer);
  words.forEach((w, i) => view.setUint32(i * 4, w >>> 0, true));
  return buf;
}

export const encodeBeginSession = (ver = 0): Uint8Array =>
  ver === 0 ? makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN) : makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN, ver);

export function encodeTotalBytes(totalBytes: number | bigint): Uint8Array {
  const big = BigInt(totalBytes);
  if (big < 0n) throw new RangeError(`Negative totalBytes: ${big}`);
  const buf = makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_TOTAL_BYTES);
  new DataView(buf.buffer).setBigUint64(8, big, true);
  return buf;
}

export const encodePacketSize = (size: number) => makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_PACKET_SIZE, size);
export const encodePitDumpRequest = () => makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_DUMP);
export const encodePitEndTransfer = () => makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_END_TRANSFER);
export const encodeFileTransferStart = () => makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_FLASH);
export const encodeEndSession = (reboot: boolean) => makeControlPacket(CONTROL_TYPE_END_SESSION, reboot ? END_SESSION_REBOOT : END_SESSION_NO_REBOOT);

export function encodePitPartRequest(partIndex: number): Uint8Array {
  if (!Number.isInteger(partIndex) || partIndex < 0) throw new RangeError(`Invalid PIT partIndex: ${partIndex}`);
  return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_PART, partIndex);
}

export function alignSliceSize(unalignedSize: number): number {
  if (!Number.isInteger(unalignedSize) || unalignedSize <= 0) throw new RangeError(`Slice size must be positive: ${unalignedSize}`);
  const rem = unalignedSize % LOKE_SLICE_ALIGNMENT;
  return rem === 0 ? unalignedSize : unalignedSize + (LOKE_SLICE_ALIGNMENT - rem);
}

export const encodeFileTransferSlice = (unalignedSize: number) =>
  makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_SLICE, alignSliceSize(unalignedSize));

export function encodeFileTransferEnd(unalignedSliceSize: number, pit: PitEntry, isEof: boolean, protoVer: number): Uint8Array {
  const eof = isEof ? 1 : 0;
  return protoVer >= 3 || pit.binaryType === 0
    ? makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_END, 0, unalignedSliceSize, pit.binaryType, pit.deviceType, pit.identifier, eof)
    : makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_END, 1, unalignedSliceSize, pit.binaryType, pit.deviceType, eof, 0, pit.identifier);
}

export function decodeResponse(bytes: Uint8Array, expectedType: number): LokeResponse {
  if (bytes.byteLength < LOKE_RESPONSE_SIZE) {
    throw new LokeProtocolError("SHORT_RESPONSE", `Expected ${LOKE_RESPONSE_SIZE}-byte Loke response, received ${bytes.byteLength} bytes`);
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const responseType = view.getUint32(0, true);
  const value = view.getUint32(4, true);
  if (responseType === LOKE_STATUS_FAIL) throw new LokeProtocolError("DEVICE_FAIL", `Device reported STATUS_FAIL (code=${view.getInt32(4, true)})`);
  if (responseType !== expectedType) {
    throw new LokeProtocolError("UNEXPECTED_RESPONSE_TYPE", `Expected response type 0x${expectedType.toString(16)}, received 0x${responseType.toString(16)}`);
  }
  return { responseType, value };
}

export function parseDvifResponse(raw: string): DeviceInfo | null {
  const trimmed = raw.trim();
  if (!trimmed || trimmed.toUpperCase().startsWith("FAIL")) return null;
  const idx = trimmed.indexOf("@#");
  const rawProperties: Record<string, string> = {};
  for (const part of (idx >= 0 ? trimmed.slice(idx + 2) : trimmed).split(";")) {
    const eq = part.indexOf("=");
    if (eq > 0) { const k = part.slice(0, eq).trim().toUpperCase(); if (k) rawProperties[k] = part.slice(eq + 1).trim(); }
  }
  if (Object.keys(rawProperties).length === 0) return null;
  const num = (k: string) => { const n = Number.parseInt(rawProperties[k] ?? "", 10); return Number.isFinite(n) ? n : undefined; };
  return {
    model: rawProperties["MODEL"] ?? rawProperties["MN"],
    serialNumber: rawProperties["SN"] ?? rawProperties["UN"],
    storageCapacityGb: num("CAPA"),
    salesCode: rawProperties["SALES"] ?? rawProperties["CSC"],
    bootloaderVersion: rawProperties["VER"] ?? rawProperties["BL"],
    temperatureC: num("TEMP"),
    rawProperties,
  };
}
