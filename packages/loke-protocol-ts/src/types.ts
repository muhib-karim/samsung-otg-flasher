export interface UsbBulkTransport {
  bulkOut(data: Uint8Array, timeoutMs: number): Promise<number>;
  bulkIn(length: number, timeoutMs: number): Promise<Uint8Array>;
}

export class LokeProtocolError extends Error {
  constructor(
    public readonly code:
      | "BAD_HANDSHAKE"
      | "SHORT_RESPONSE"
      | "UNEXPECTED_RESPONSE_TYPE"
      | "INVALID_PIT_MAGIC"
      | "TRUNCATED_PIT"
      | "INVALID_PIT_ENTRY_COUNT"
      | "INVALID_BUILD_STRING",
    message: string,
  ) {
    super(message);
    this.name = "LokeProtocolError";
  }
}

export interface LokeResponse {
  responseType: number;
  value: number;
}

export interface LokeSessionInfo {
  protocolVersion: number;
  rawResult: number;
}

export interface PitEntry {
  binaryType: number;
  deviceType: number;
  identifier: number;
  attributes: number;
  updateAttributes: number;
  blockSizeOrOffset: number;
  blockCount: number;
  fileOffset?: number;
  fileSize?: number;
  partitionName: string;
  flashFilename: string;
  fotaFilename: string;
}

export interface PitData {
  magic: number;
  entryCount: number;
  unknown1: number;
  unknown2: number;
  entries: PitEntry[];
}

export interface PitDumpResult {
  raw: Uint8Array;
  parsed: PitData;
}

export interface SamsungBuildInfo {
  raw: string;
  modelPrefix: string;
  binaryRevisionChar: string;
  binaryRevision: number;
}

export interface AntiRollbackReport {
  safe: boolean;
  reasons: string[];
  device: SamsungBuildInfo;
  firmware: SamsungBuildInfo;
}

export interface TarHeaderEntry {
  name: string;
  sizeBytes: number;
  isLz4: boolean;
  matchedPartition: string | null;
}

export interface TarInspectionReport {
  isValidUstar: boolean;
  hasMd5TrailerHint: boolean;
  entries: TarHeaderEntry[];
  unmatchedFiles: string[];
}
