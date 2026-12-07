import { LokeProtocolError, type LokeResponse } from "./types.js";

export const HANDSHAKE_REQUEST = new Uint8Array([0x4f, 0x44, 0x49, 0x4e]); // "ODIN"
export const HANDSHAKE_EXPECTED = new Uint8Array([0x4c, 0x4f, 0x4b, 0x45]); // "LOKE"

export const LOKE_CONTROL_PACKET_SIZE = 1024;
export const LOKE_RESPONSE_SIZE = 8;
export const LOKE_PIT_CHUNK_SIZE = 500;

export const CONTROL_TYPE_SESSION = 0x64;
export const CONTROL_TYPE_PIT_FILE = 0x65;
// 0x66 (FILE_TRANSFER) is intentionally omitted in V1 read-only mode.
export const CONTROL_TYPE_END_SESSION = 0x67;

export const SESSION_REQ_BEGIN = 0x00;
export const PIT_REQ_DUMP = 0x01;
export const PIT_REQ_PART = 0x02;
export const PIT_REQ_END_TRANSFER = 0x03;
export const END_SESSION_NO_REBOOT = 0x00;
export const END_SESSION_REBOOT = 0x01;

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

export function encodeBeginSession(): Uint8Array {
  return makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN);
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
  if (responseType !== expectedType) {
    throw new LokeProtocolError(
      "UNEXPECTED_RESPONSE_TYPE",
      `Expected response type 0x${expectedType.toString(16)}, received 0x${responseType.toString(16)}`,
    );
  }
  return { responseType, value };
}
