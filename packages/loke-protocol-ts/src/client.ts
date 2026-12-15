import {
  CONTROL_TYPE_END_SESSION, CONTROL_TYPE_FILE_TRANSFER, CONTROL_TYPE_PIT_FILE, CONTROL_TYPE_SESSION,
  CRITICAL_DENYLIST_PARTITIONS, CUSTOM_OS_ALLOWED_PARTITIONS, DVIF_REQUEST, HANDSHAKE_EXPECTED, HANDSHAKE_REQUEST,
  LOKE_DEFAULT_PROTOCOL_VERSION, LOKE_MAX_SLICE_SIZE, LOKE_PACKET_SIZE_LEGACY, LOKE_PACKET_SIZE_V2,
  LOKE_PIT_CHUNK_SIZE, LOKE_STREAMING_CHUNK_ACK, alignSliceSize, decodeResponse, encodeBeginSession,
  encodeEndSession, encodeFileTransferEnd, encodeFileTransferSlice, encodeFileTransferStart, encodePacketSize,
  encodePitDumpRequest, encodePitEndTransfer, encodePitPartRequest, encodeTotalBytes, parseDvifResponse,
} from "./packets.js";
import { parsePit, pitPartitionCapacityBytes, pitSectorSizeBytes } from "./pit.js";
import {
  LokeProtocolError, type DeviceInfo, type FlashPartitionReport, type FlashProgress,
  type LokeResponse, type LokeSessionInfo, type PitData, type PitDumpResult, type UsbBulkTransport,
} from "./types.js";

const DEFAULT_TIMEOUT_MS = 5000;
const SLICE_COMMIT_TIMEOUT_MS = 120_000;
const ASCII = new TextDecoder("ascii");

export class LokeReadOnlyClient {
  constructor(
    protected readonly transport: UsbBulkTransport,
    protected readonly timeoutMs = DEFAULT_TIMEOUT_MS,
    protected readonly sessionSetupDelayMs = 0,
  ) {}

  protected async sendControl(packet: Uint8Array, opTimeoutMs = this.timeoutMs): Promise<void> {
    await this.transport.bulkOut(packet, opTimeoutMs);
    if (this.transport.requiresControlZlp && this.transport.sendZlp) await this.transport.sendZlp(opTimeoutMs);
  }

  protected async readNonEmpty(length = 1024, opTimeoutMs = this.timeoutMs): Promise<Uint8Array> {
    for (let i = 0; i < 3; i++) {
      const reply = await this.transport.bulkIn(length, opTimeoutMs);
      if (reply.byteLength > 0) return reply;
    }
    throw new LokeProtocolError("SHORT_RESPONSE", "Received only 0-byte ZLP packets from Download Mode");
  }

  protected async ctrl(packet: Uint8Array, expectedType: number, t = this.timeoutMs): Promise<LokeResponse> {
    await this.sendControl(packet, t);
    return decodeResponse(await this.readNonEmpty(512, t), expectedType);
  }

  async queryDeviceInfoOptional(): Promise<DeviceInfo | null> {
    try {
      await this.transport.bulkOut(DVIF_REQUEST, 1500);
      const reply = await this.transport.bulkIn(1024, 1500);
      return reply.byteLength > 0 ? parseDvifResponse(ASCII.decode(reply)) : null;
    } catch { return null; }
  }

  async handshake(): Promise<void> {
    await this.transport.bulkOut(HANDSHAKE_REQUEST, this.timeoutMs);
    let last = "";
    for (let i = 0; i < 4; i++) {
      const reply = await this.readNonEmpty(1024, this.timeoutMs);
      last = ASCII.decode(reply);
      if ((reply.byteLength >= 4 && HANDSHAKE_EXPECTED.every((b, idx) => reply[idx] === b)) ||
          (last.toUpperCase().startsWith("FAIL") && last.endsWith("LOKE"))) return;
      if (!last.toUpperCase().startsWith("FAIL")) {
        throw new LokeProtocolError("BAD_HANDSHAKE", `Expected 'LOKE' handshake reply, received '${last}' (${reply.byteLength} B)`);
      }
    }
    throw new LokeProtocolError("BAD_HANDSHAKE", `Expected 'LOKE' after draining FIFO, received '${last}'`);
  }

  async beginSession(requestedProtocolVersion = LOKE_DEFAULT_PROTOCOL_VERSION): Promise<LokeSessionInfo> {
    const { value } = await this.ctrl(encodeBeginSession(requestedProtocolVersion), CONTROL_TYPE_SESSION);
    if (this.sessionSetupDelayMs > 0) await new Promise((r) => setTimeout(r, this.sessionSetupDelayMs));
    return { protocolVersion: value >>> 16, rawResult: value, lz4Supported: (value & 0x8000) !== 0 };
  }

  async dumpPit(onProgress?: (bytesRead: number, totalBytes: number) => void): Promise<PitDumpResult> {
    const { value: pitSize } = await this.ctrl(encodePitDumpRequest(), CONTROL_TYPE_PIT_FILE);
    if (pitSize === 0 || pitSize > 1024 * 1024) throw new LokeProtocolError("TRUNCATED_PIT", `Invalid PIT size: ${pitSize}`);
    const full = new Uint8Array(pitSize);
    let off = 0;
    for (let part = 0; part < Math.ceil(pitSize / LOKE_PIT_CHUNK_SIZE); part++) {
      await this.sendControl(encodePitPartRequest(part));
      const chunk = await this.readNonEmpty(512, this.timeoutMs);
      const len = Math.min(chunk.byteLength, pitSize - off);
      full.set(chunk.subarray(0, len), off);
      off += len;
      onProgress?.(off, pitSize);
    }
    await this.ctrl(encodePitEndTransfer(), CONTROL_TYPE_PIT_FILE);
    return { raw: full, parsed: parsePit(full) };
  }

  async endSession(rebootDevice = false): Promise<void> {
    await this.ctrl(encodeEndSession(false), CONTROL_TYPE_END_SESSION);
    if (rebootDevice) {
      try { await this.sendControl(encodeEndSession(true), 1000); } catch { /* immediate reset */ }
      try { await this.transport.bulkIn(512, 200); } catch { /* ignore pre-reset ACK timeout */ }
    }
  }
}

export class LokeControlledWriter extends LokeReadOnlyClient {
  async flashAllowedPartition(opts: {
    session: LokeSessionInfo; pit: PitData; partitionName: string; imageBytes: Uint8Array;
    allowVbmeta?: boolean; dryRun?: boolean; onProgress?: (p: FlashProgress) => void;
  }): Promise<FlashPartitionReport> {
    const target = opts.partitionName.trim().toUpperCase();
    if (CRITICAL_DENYLIST_PARTITIONS.has(target)) throw new LokeProtocolError("PARTITION_DENYLISTED", `Refusing to write critical partition '${target}' (hard-brick protection).`);
    const allowed = opts.allowVbmeta ? CUSTOM_OS_ALLOWED_PARTITIONS : new Set(["RECOVERY"]);
    if (!allowed.has(target)) throw new LokeProtocolError("PARTITION_NOT_ALLOWLISTED", `Controlled writer only permits [${[...allowed].join(", ")}]; requested '${target}'.`);
    const entry = opts.pit.entries.find((e) => e.partitionName.toUpperCase() === target);
    if (!entry) throw new LokeProtocolError("PARTITION_NOT_IN_PIT", `Partition '${target}' missing from live PIT.`);
    const cap = pitPartitionCapacityBytes(entry);
    if (cap <= 0) throw new LokeProtocolError("UNKNOWN_STORAGE_GEOMETRY", `Unknown sector geometry for '${target}' (deviceType=${entry.deviceType}).`);
    if (opts.imageBytes.byteLength > cap) {
      throw new LokeProtocolError("PARTITION_OVERFLOW", `Image (${opts.imageBytes.byteLength} B) exceeds '${target}' (${cap} B = ${entry.blockCount}*${pitSectorSizeBytes(entry.deviceType)}).`);
    }

    const dryRun = opts.dryRun ?? false;
    const pktSize = opts.session.protocolVersion >= 2 ? LOKE_PACKET_SIZE_V2 : LOKE_PACKET_SIZE_LEGACY;
    const totalSlices = Math.ceil(opts.imageBytes.byteLength / LOKE_MAX_SLICE_SIZE);
    if (!dryRun) {
      if (opts.session.protocolVersion >= 2) await this.ctrl(encodePacketSize(pktSize), CONTROL_TYPE_SESSION);
      await this.ctrl(encodeTotalBytes(opts.imageBytes.byteLength), CONTROL_TYPE_SESSION);
    }

    let offset = 0;
    const chunkBuf = new Uint8Array(pktSize);
    for (let sIdx = 0; sIdx < totalSlices; sIdx++) {
      const len = Math.min(LOKE_MAX_SLICE_SIZE, opts.imageBytes.byteLength - offset);
      const aligned = alignSliceSize(len);
      if (!dryRun) {
        await this.ctrl(encodeFileTransferStart(), CONTROL_TYPE_FILE_TRANSFER);
        await this.ctrl(encodeFileTransferSlice(len), CONTROL_TYPE_FILE_TRANSFER);
        for (let sent = 0, cIdx = 0; sent < aligned; sent += pktSize, cIdx++) {
          const copy = Math.min(pktSize, Math.max(0, len - sent));
          if (copy === pktSize) {
            await this.transport.bulkOut(opts.imageBytes.subarray(offset + sent, offset + sent + pktSize), SLICE_COMMIT_TIMEOUT_MS);
          } else {
            chunkBuf.fill(0);
            if (copy > 0) chunkBuf.set(opts.imageBytes.subarray(offset + sent, offset + sent + copy), 0);
            await this.transport.bulkOut(chunkBuf, SLICE_COMMIT_TIMEOUT_MS);
          }
          const ack = decodeResponse(await this.readNonEmpty(512, SLICE_COMMIT_TIMEOUT_MS), LOKE_STREAMING_CHUNK_ACK);
          if (ack.value !== cIdx) throw new LokeProtocolError("CHUNK_ACK_MISMATCH", `Expected chunk ACK #${cIdx}, got #${ack.value}`);
          opts.onProgress?.({ partitionName: entry.partitionName, bytesSent: Math.min(opts.imageBytes.byteLength, offset + sent + pktSize), totalBytes: opts.imageBytes.byteLength, sliceIndex: sIdx + 1, totalSlices, dryRun: false });
        }
        await this.ctrl(encodeFileTransferEnd(len, entry, offset + len >= opts.imageBytes.byteLength, opts.session.protocolVersion), CONTROL_TYPE_FILE_TRANSFER, SLICE_COMMIT_TIMEOUT_MS);
      } else {
        opts.onProgress?.({ partitionName: entry.partitionName, bytesSent: offset + len, totalBytes: opts.imageBytes.byteLength, sliceIndex: sIdx + 1, totalSlices, dryRun: true });
      }
      offset += len;
    }
    return { partitionName: entry.partitionName, partitionId: entry.identifier, bytesWritten: opts.imageBytes.byteLength, slicesCommitted: totalSlices, dryRun };
  }
}
