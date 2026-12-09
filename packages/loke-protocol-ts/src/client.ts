import {
  CONTROL_TYPE_END_SESSION,
  CONTROL_TYPE_FILE_TRANSFER,
  CONTROL_TYPE_PIT_FILE,
  CONTROL_TYPE_SESSION,
  CRITICAL_DENYLIST_PARTITIONS,
  CUSTOM_OS_ALLOWED_PARTITIONS,
  DVIF_REQUEST,
  HANDSHAKE_EXPECTED,
  HANDSHAKE_REQUEST,
  LOKE_DEFAULT_PROTOCOL_VERSION,
  LOKE_MAX_SLICE_SIZE,
  LOKE_PACKET_SIZE_LEGACY,
  LOKE_PACKET_SIZE_V2,
  LOKE_PIT_CHUNK_SIZE,
  LOKE_STREAMING_CHUNK_ACK,
  alignSliceSize,
  decodeResponse,
  encodeBeginSession,
  encodeEndSession,
  encodeFileTransferEnd,
  encodeFileTransferSlice,
  encodeFileTransferStart,
  encodePacketSize,
  encodePitDumpRequest,
  encodePitEndTransfer,
  encodePitPartRequest,
  encodeTotalBytes,
  parseDvifResponse,
} from "./packets.js";
import { parsePit, pitPartitionCapacityBytes, pitSectorSizeBytes } from "./pit.js";
import {
  LokeProtocolError,
  type DeviceInfo,
  type FlashPartitionReport,
  type FlashProgress,
  type LokeSessionInfo,
  type PitData,
  type PitDumpResult,
  type UsbBulkTransport,
} from "./types.js";

const DEFAULT_TIMEOUT_MS = 5000;
const SLICE_COMMIT_TIMEOUT_MS = 120_000;

export class LokeReadOnlyClient {
  constructor(
    protected readonly transport: UsbBulkTransport,
    protected readonly timeoutMs = DEFAULT_TIMEOUT_MS,
    protected readonly sessionSetupDelayMs = 0,
  ) {}

  protected async sendControl(packet: Uint8Array, opTimeoutMs = this.timeoutMs): Promise<void> {
    await this.transport.bulkOut(packet, opTimeoutMs);
    if (this.transport.requiresControlZlp && this.transport.sendZlp) {
      await this.transport.sendZlp(opTimeoutMs);
    }
  }

  protected async readNonEmpty(length = 1024, opTimeoutMs = this.timeoutMs): Promise<Uint8Array> {
    for (let attempt = 0; attempt < 3; attempt++) {
      const reply = await this.transport.bulkIn(length, opTimeoutMs);
      if (reply.byteLength > 0) return reply;
    }
    throw new LokeProtocolError("SHORT_RESPONSE", "Received only 0-byte ZLP packets from Download Mode");
  }

  async queryDeviceInfoOptional(): Promise<DeviceInfo | null> {
    try {
      await this.transport.bulkOut(DVIF_REQUEST, 1500);
      const reply = await this.transport.bulkIn(1024, 1500);
      if (reply.byteLength === 0) return null;
      return parseDvifResponse(new TextDecoder("ascii").decode(reply));
    } catch {
      return null;
    }
  }

  async handshake(): Promise<void> {
    await this.transport.bulkOut(HANDSHAKE_REQUEST, this.timeoutMs);
    let lastAscii = "";
    for (let attempt = 0; attempt < 4; attempt++) {
      const reply = await this.readNonEmpty(1024, this.timeoutMs);
      lastAscii = new TextDecoder("ascii").decode(reply);
      if (
        (reply.byteLength >= HANDSHAKE_EXPECTED.byteLength &&
          HANDSHAKE_EXPECTED.every((b, idx) => reply[idx] === b)) ||
        (lastAscii.toUpperCase().startsWith("FAIL") && lastAscii.endsWith("LOKE"))
      ) {
        return;
      }
      if (!lastAscii.toUpperCase().startsWith("FAIL")) {
        throw new LokeProtocolError(
          "BAD_HANDSHAKE",
          `Expected 'LOKE' handshake reply, received '${lastAscii}' (${reply.byteLength} bytes)`,
        );
      }
    }
    throw new LokeProtocolError(
      "BAD_HANDSHAKE",
      `Expected 'LOKE' after draining stale FIFO, received '${lastAscii}'`,
    );
  }

  async beginSession(requestedProtocolVersion = LOKE_DEFAULT_PROTOCOL_VERSION): Promise<LokeSessionInfo> {
    await this.sendControl(encodeBeginSession(requestedProtocolVersion));
    const reply = await this.readNonEmpty(512, this.timeoutMs);
    const decoded = decodeResponse(reply, CONTROL_TYPE_SESSION);
    if (this.sessionSetupDelayMs > 0) {
      await new Promise((r) => setTimeout(r, this.sessionSetupDelayMs));
    }
    return {
      protocolVersion: decoded.value >>> 16,
      rawResult: decoded.value,
      lz4Supported: (decoded.value & 0x8000) !== 0,
    };
  }

  async dumpPit(onProgress?: (bytesRead: number, totalBytes: number) => void): Promise<PitDumpResult> {
    await this.sendControl(encodePitDumpRequest());
    const sizeReply = await this.readNonEmpty(512, this.timeoutMs);
    const { value: pitSize } = decodeResponse(sizeReply, CONTROL_TYPE_PIT_FILE);

    if (pitSize === 0 || pitSize > 1024 * 1024) {
      throw new LokeProtocolError("TRUNCATED_PIT", `Invalid reported PIT size: ${pitSize} bytes`);
    }

    const partCount = Math.ceil(pitSize / LOKE_PIT_CHUNK_SIZE);
    const fullPit = new Uint8Array(pitSize);
    let offset = 0;

    for (let part = 0; part < partCount; part++) {
      await this.sendControl(encodePitPartRequest(part));
      const chunk = await this.readNonEmpty(512, this.timeoutMs);
      const copyLen = Math.min(chunk.byteLength, pitSize - offset);
      fullPit.set(chunk.subarray(0, copyLen), offset);
      offset += copyLen;
      onProgress?.(offset, pitSize);
    }

    await this.sendControl(encodePitEndTransfer());
    const endReply = await this.readNonEmpty(512, this.timeoutMs);
    decodeResponse(endReply, CONTROL_TYPE_PIT_FILE);

    return {
      raw: fullPit,
      parsed: parsePit(fullPit),
    };
  }

  async endSession(rebootDevice = false): Promise<void> {
    // Per Samsung LOKE / odin4 / samloader-rs: ALWAYS send (0x67, 0x00) CloseConnection first
    // to clear Samsung's dirty-flash flag, then send (0x67, 0x01) RebootDevice.
    await this.sendControl(encodeEndSession(false));
    const reply = await this.readNonEmpty(512, this.timeoutMs);
    decodeResponse(reply, CONTROL_TYPE_END_SESSION);
    if (rebootDevice) {
      try {
        await this.sendControl(encodeEndSession(true), 1000);
      } catch {
        // Device resets immediately
      }
      try {
        await this.transport.bulkIn(512, 200);
      } catch {
        // Ignore optional pre-reset ACK timeout
      }
    }
  }
}

export class LokeControlledWriter extends LokeReadOnlyClient {
  async flashAllowedPartition(options: {
    session: LokeSessionInfo;
    pit: PitData;
    partitionName: string;
    imageBytes: Uint8Array;
    allowVbmeta?: boolean;
    dryRun?: boolean;
    onProgress?: (p: FlashProgress) => void;
  }): Promise<FlashPartitionReport> {
    const targetUpper = options.partitionName.trim().toUpperCase();
    if (CRITICAL_DENYLIST_PARTITIONS.has(targetUpper)) {
      throw new LokeProtocolError(
        "PARTITION_DENYLISTED",
        `Refusing to write critical partition '${targetUpper}' (hard-brick protection).`,
      );
    }
    const allowed = options.allowVbmeta ? CUSTOM_OS_ALLOWED_PARTITIONS : new Set(["RECOVERY"]);
    if (!allowed.has(targetUpper)) {
      throw new LokeProtocolError(
        "PARTITION_NOT_ALLOWLISTED",
        `Controlled writer only permits [${Array.from(allowed).join(", ")}]; requested '${targetUpper}'.`,
      );
    }
    const entry = options.pit.entries.find((e) => e.partitionName.toUpperCase() === targetUpper);
    if (!entry) {
      throw new LokeProtocolError("PARTITION_NOT_IN_PIT", `Partition '${targetUpper}' missing from live PIT.`);
    }
    const capacity = pitPartitionCapacityBytes(entry);
    if (capacity <= 0) {
      throw new LokeProtocolError(
        "UNKNOWN_STORAGE_GEOMETRY",
        `Unknown sector geometry for '${targetUpper}' (deviceType=${entry.deviceType}).`,
      );
    }
    if (options.imageBytes.byteLength > capacity) {
      throw new LokeProtocolError(
        "PARTITION_OVERFLOW",
        `Image (${options.imageBytes.byteLength} B) exceeds '${targetUpper}' capacity (${capacity} B = ${entry.blockCount} * ${pitSectorSizeBytes(entry.deviceType)} B).`,
      );
    }

    const dryRun = options.dryRun ?? false;
    const packetSize =
      options.session.protocolVersion >= 2 ? LOKE_PACKET_SIZE_V2 : LOKE_PACKET_SIZE_LEGACY;
    const totalSlices = Math.ceil(options.imageBytes.byteLength / LOKE_MAX_SLICE_SIZE);

    if (!dryRun) {
      if (options.session.protocolVersion >= 2) {
        await this.sendControl(encodePacketSize(packetSize));
        decodeResponse(await this.readNonEmpty(512, this.timeoutMs), CONTROL_TYPE_SESSION);
      }
      await this.sendControl(encodeTotalBytes(options.imageBytes.byteLength));
      decodeResponse(await this.readNonEmpty(512, this.timeoutMs), CONTROL_TYPE_SESSION);
    }

    let offset = 0;
    for (let sliceIdx = 0; sliceIdx < totalSlices; sliceIdx++) {
      const unalignedLen = Math.min(LOKE_MAX_SLICE_SIZE, options.imageBytes.byteLength - offset);
      const alignedLen = alignSliceSize(unalignedLen);
      const isLastSlice = offset + unalignedLen >= options.imageBytes.byteLength;

      if (!dryRun) {
        // Per odin4 / samloader-rs: (0x66, 0x00) TransmitCommand::Flash MUST precede EVERY slice!
        await this.sendControl(encodeFileTransferStart());
        decodeResponse(await this.readNonEmpty(512, this.timeoutMs), CONTROL_TYPE_FILE_TRANSFER);

        await this.sendControl(encodeFileTransferSlice(unalignedLen));
        decodeResponse(await this.readNonEmpty(512, this.timeoutMs), CONTROL_TYPE_FILE_TRANSFER);

        let sliceSent = 0;
        let chunkIdx = 0;
        while (sliceSent < alignedLen) {
          const chunkBuf = new Uint8Array(packetSize);
          const remaining = Math.max(0, unalignedLen - sliceSent);
          const copyLen = Math.min(packetSize, remaining);
          if (copyLen > 0) {
            chunkBuf.set(options.imageBytes.subarray(offset + sliceSent, offset + sliceSent + copyLen), 0);
          }
          await this.transport.bulkOut(chunkBuf, SLICE_COMMIT_TIMEOUT_MS);
          const ack = decodeResponse(
            await this.readNonEmpty(512, SLICE_COMMIT_TIMEOUT_MS),
            LOKE_STREAMING_CHUNK_ACK,
          );
          if (ack.value !== chunkIdx) {
            throw new LokeProtocolError(
              "CHUNK_ACK_MISMATCH",
              `Expected chunk ACK #${chunkIdx}, received #${ack.value}`,
            );
          }
          sliceSent += packetSize;
          chunkIdx++;
          options.onProgress?.({
            partitionName: entry.partitionName,
            bytesSent: Math.min(options.imageBytes.byteLength, offset + sliceSent),
            totalBytes: options.imageBytes.byteLength,
            sliceIndex: sliceIdx + 1,
            totalSlices,
            dryRun: false,
          });
        }

        await this.sendControl(
          encodeFileTransferEnd(unalignedLen, entry, isLastSlice, options.session.protocolVersion),
          SLICE_COMMIT_TIMEOUT_MS,
        );
        decodeResponse(
          await this.readNonEmpty(512, SLICE_COMMIT_TIMEOUT_MS),
          CONTROL_TYPE_FILE_TRANSFER,
        );
      } else {
        options.onProgress?.({
          partitionName: entry.partitionName,
          bytesSent: offset + unalignedLen,
          totalBytes: options.imageBytes.byteLength,
          sliceIndex: sliceIdx + 1,
          totalSlices,
          dryRun: true,
        });
      }
      offset += unalignedLen;
    }

    return {
      partitionName: entry.partitionName,
      partitionId: entry.identifier,
      bytesWritten: options.imageBytes.byteLength,
      slicesCommitted: totalSlices,
      dryRun,
    };
  }
}
