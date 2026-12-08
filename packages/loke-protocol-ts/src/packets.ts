import { LokeProtocolError, type DeviceInfo, type LokeResponse, type PitEntry } from "./types.js";

export const HANDSHAKE_REQUEST = new Uint8Array([0x4f, 0x44, 0x49, 0x4e]); // "ODIN"
export const HANDSHAKE_EXPECTED = new Uint8Array([0x4c, 0x4f, 0x4b, 0x45]); // "LOKE"
export const DVIF_REQUEST = new Uint8Array([0x44, 0x56, 0x49, 0x46]); // "DVIF"

export const LOKE_CONTROL_PACKET_SIZE = 1024;
export const LOKE_RESPONSE_SIZE = 8;
export const LOKE_PIT_CHUNK_SIZE = 500;
export const LOKE_SLICE_ALIGNMENT = 0x20000; // 128 KiB
export const LOKE_MAX_SLICE_SIZE = 30 * 1024 * 1024; // 30 MiB
export const LOKE_PACKET_SIZE_V2 = 0x100000; // 1 MiB
export const LOKE_PACKET_SIZE_LEGACY = 0x20000; // 128 KiB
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
  "SBOOT", "BOOTLOADER", "BL", "CM", "PARAM", "UP_PARAM",
  "EFS", "CPEFS", "SEC_EFS", "NVDATA", "NV_DATA", "PIT",
  "BOTA0", "BOTA1", "BOTA2", "KEYSTORAGE", "UH", "STEADY",
]);

function makeControlPacket(controlType: number, arg1: number, arg2?: number): Uint8Array {
  const buf = new Uint8Array(LOKE_CONTROL_PACKET_SIZE);
  const view = new DataView(buf.buffer);
  view.setUint32(0, controlType >>> 0, true);
  view.setUint32(4, arg1 >>> 0, true);
  if (arg2 !== undefined) {
    view.setUint32(8, arg2 >>> 0, true);
  }
  return buf;
}

export function encodeBeginSession(protocolVersion = 0): Uint8Array {
  return makeControlPacket(
    CONTROL_TYPE_SESSION,
    SESSION_REQ_BEGIN,
    protocolVersion === 0 ? undefined : protocolVersion,
  );
}

export function encodeTotalBytes(totalBytes: number | bigint): Uint8Array {
  const big = BigInt(totalBytes);
  if (big < 0n) throw new RangeError(`Negative totalBytes: ${big}`);
  const buf = new Uint8Array(LOKE_CONTROL_PACKET_SIZE);
  const view = new DataView(buf.buffer);
  view.setUint32(0, CONTROL_TYPE_SESSION, true);
  view.setUint32(4, SESSION_REQ_TOTAL_BYTES, true);
  view.setBigUint64(8, big, true);
  return buf;
}

export function encodePacketSize(size: number): Uint8Array {
  return makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_PACKET_SIZE, size);
}

export function encodePitDumpRequest(): Uint8Array {
  return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_DUMP);
}

export function encodePitPartRequest(partIndex: number): Uint8Array {
  if (!Number.isInteger(partIndex) || partIndex < 0) {
    throw new RangeError(`Invalid PIT partIndex: ${partIndex}`);
  }
  return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_PART, partIndex);
}

export function encodePitEndTransfer(): Uint8Array {
  return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_END_TRANSFER);
}

export function encodeFileTransferStart(): Uint8Array {
  return makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_FLASH);
}

export function alignSliceSize(unalignedSize: number): number {
  if (!Number.isInteger(unalignedSize) || unalignedSize <= 0) {
    throw new RangeError(`Slice size must be positive: ${unalignedSize}`);
  }
  const rem = unalignedSize % LOKE_SLICE_ALIGNMENT;
  return rem === 0 ? unalignedSize : unalignedSize + (LOKE_SLICE_ALIGNMENT - rem);
}

export function encodeFileTransferSlice(unalignedSliceSize: number): Uint8Array {
  return makeControlPacket(
    CONTROL_TYPE_FILE_TRANSFER,
    XFER_REQ_SLICE,
    alignSliceSize(unalignedSliceSize),
  );
}

export function encodeFileTransferEnd(
  unalignedSliceSize: number,
  pitEntry: PitEntry,
  isEndOfFile: boolean,
  protocolVersion: number,
): Uint8Array {
  const buf = new Uint8Array(LOKE_CONTROL_PACKET_SIZE);
  const view = new DataView(buf.buffer);
  view.setUint32(0, CONTROL_TYPE_FILE_TRANSFER, true);
  view.setUint32(4, XFER_REQ_END, true);
  const eof = isEndOfFile ? 1 : 0;
  if (protocolVersion >= 3 || pitEntry.binaryType === 0) {
    view.setUint32(8, 0, true);
    view.setUint32(12, unalignedSliceSize >>> 0, true);
    view.setUint32(16, pitEntry.binaryType >>> 0, true);
    view.setUint32(20, pitEntry.deviceType >>> 0, true);
    view.setUint32(24, pitEntry.identifier >>> 0, true);
    view.setUint32(28, eof, true);
  } else {
    view.setUint32(8, 1, true);
    view.setUint32(12, unalignedSliceSize >>> 0, true);
    view.setUint32(16, pitEntry.binaryType >>> 0, true);
    view.setUint32(20, pitEntry.deviceType >>> 0, true);
    view.setUint32(24, eof, true);
    view.setUint32(28, 0, true);
    view.setUint32(32, pitEntry.identifier >>> 0, true);
  }
  return buf;
}

export function encodeEndSession(rebootDevice: boolean): Uint8Array {
  return makeControlPacket(
    CONTROL_TYPE_END_SESSION,
    rebootDevice ? END_SESSION_REBOOT : END_SESSION_NO_REBOOT,
  );
}

export function decodeResponse(bytes: Uint8Array, expectedType: number): LokeResponse {
  if (bytes.byteLength < LOKE_RESPONSE_SIZE) {
    throw new LokeProtocolError(
      "SHORT_RESPONSE",
      `Expected ${LOKE_RESPONSE_SIZE}-byte Loke response, received ${bytes.byteLength} bytes`,
    );
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  const responseType = view.getUint32(0, true);
  const value = view.getUint32(4, true);
  const signedVal = view.getInt32(4, true);
  if (responseType === LOKE_STATUS_FAIL) {
    throw new LokeProtocolError("DEVICE_FAIL", `Device reported STATUS_FAIL (code=${signedVal})`);
  }
  if (responseType !== expectedType) {
    throw new LokeProtocolError(
      "UNEXPECTED_RESPONSE_TYPE",
      `Expected response type 0x${expectedType.toString(16)}, received 0x${responseType.toString(16)}`,
    );
  }
  return { responseType, value };
}

export function parseDvifResponse(raw: string): DeviceInfo | null {
  const trimmed = raw.trim();
  if (!trimmed || trimmed.toUpperCase().startsWith("FAIL")) return null;
  const idx = trimmed.indexOf("@#");
  const payload = idx >= 0 ? trimmed.slice(idx + 2) : trimmed;
  const rawProperties: Record<string, string> = {};
  for (const part of payload.split(";")) {
    const eq = part.indexOf("=");
    if (eq > 0) {
      const k = part.slice(0, eq).trim().toUpperCase();
      const v = part.slice(eq + 1).trim();
      if (k) rawProperties[k] = v;
    }
  }
  if (Object.keys(rawProperties).length === 0) return null;
  const capa = rawProperties["CAPA"] ? Number.parseInt(rawProperties["CAPA"], 10) : undefined;
  const temp = rawProperties["TEMP"] ? Number.parseInt(rawProperties["TEMP"], 10) : undefined;
  return {
    model: rawProperties["MODEL"] ?? rawProperties["MN"],
    serialNumber: rawProperties["SN"] ?? rawProperties["UN"],
    storageCapacityGb: Number.isFinite(capa) ? capa : undefined,
    salesCode: rawProperties["SALES"] ?? rawProperties["CSC"],
    bootloaderVersion: rawProperties["VER"] ?? rawProperties["BL"],
    temperatureC: Number.isFinite(temp) ? temp : undefined,
    rawProperties,
  };
}
