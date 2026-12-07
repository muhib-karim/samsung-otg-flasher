import {
  CONTROL_TYPE_END_SESSION,
  CONTROL_TYPE_PIT_FILE,
  CONTROL_TYPE_SESSION,
  HANDSHAKE_EXPECTED,
  HANDSHAKE_REQUEST,
  LOKE_PIT_CHUNK_SIZE,
  LOKE_RESPONSE_SIZE,
  decodeResponse,
  encodeBeginSession,
  encodeEndSession,
  encodePitDumpRequest,
  encodePitEndTransfer,
  encodePitPartRequest,
} from "./packets.js";
import { parsePit } from "./pit.js";
import {
  LokeProtocolError,
  type LokeSessionInfo,
  type PitDumpResult,
  type UsbBulkTransport,
} from "./types.js";

const DEFAULT_TIMEOUT_MS = 5000;

export class LokeReadOnlyClient {
  constructor(
    private readonly transport: UsbBulkTransport,
    private readonly timeoutMs = DEFAULT_TIMEOUT_MS,
  ) {}

  async handshake(): Promise<void> {
    await this.transport.bulkOut(HANDSHAKE_REQUEST, this.timeoutMs);
    const reply = await this.transport.bulkIn(HANDSHAKE_EXPECTED.byteLength, this.timeoutMs);
    if (
      reply.byteLength < HANDSHAKE_EXPECTED.byteLength ||
      !HANDSHAKE_EXPECTED.every((b, idx) => reply[idx] === b)
    ) {
      const ascii = new TextDecoder("ascii").decode(reply);
      throw new LokeProtocolError(
        "BAD_HANDSHAKE",
        `Expected 'LOKE' handshake reply, received '${ascii}' (${reply.byteLength} bytes)`,
      );
    }
  }

  async beginSession(): Promise<LokeSessionInfo> {
    await this.transport.bulkOut(encodeBeginSession(), this.timeoutMs);
    const reply = await this.transport.bulkIn(LOKE_RESPONSE_SIZE, this.timeoutMs);
    const decoded = decodeResponse(reply, CONTROL_TYPE_SESSION);
    return {
      protocolVersion: decoded.value >>> 16,
      rawResult: decoded.value,
    };
  }

  async dumpPit(onProgress?: (bytesRead: number, totalBytes: number) => void): Promise<PitDumpResult> {
    await this.transport.bulkOut(encodePitDumpRequest(), this.timeoutMs);
    const sizeReply = await this.transport.bulkIn(LOKE_RESPONSE_SIZE, this.timeoutMs);
    const { value: pitSize } = decodeResponse(sizeReply, CONTROL_TYPE_PIT_FILE);

    if (pitSize === 0 || pitSize > 1024 * 1024) {
      throw new LokeProtocolError("TRUNCATED_PIT", `Invalid reported PIT size: ${pitSize} bytes`);
    }

    const partCount = Math.ceil(pitSize / LOKE_PIT_CHUNK_SIZE);
    const fullPit = new Uint8Array(pitSize);
    let offset = 0;

    for (let part = 0; part < partCount; part++) {
      await this.transport.bulkOut(encodePitPartRequest(part), this.timeoutMs);
      const expectedChunkLen = Math.min(LOKE_PIT_CHUNK_SIZE, pitSize - offset);
      const chunk = await this.transport.bulkIn(expectedChunkLen, this.timeoutMs);
      const copyLen = Math.min(chunk.byteLength, pitSize - offset);
      fullPit.set(chunk.subarray(0, copyLen), offset);
      offset += copyLen;
      onProgress?.(offset, pitSize);
    }

    await this.transport.bulkOut(encodePitEndTransfer(), this.timeoutMs);
    const endReply = await this.transport.bulkIn(LOKE_RESPONSE_SIZE, this.timeoutMs);
    decodeResponse(endReply, CONTROL_TYPE_PIT_FILE);

    return {
      raw: fullPit,
      parsed: parsePit(fullPit),
    };
  }

  async endSession(rebootDevice = false): Promise<void> {
    await this.transport.bulkOut(encodeEndSession(rebootDevice), this.timeoutMs);
    const reply = await this.transport.bulkIn(LOKE_RESPONSE_SIZE, this.timeoutMs);
    decodeResponse(reply, CONTROL_TYPE_END_SESSION);
  }
}
