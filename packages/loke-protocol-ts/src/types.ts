export interface UsbBulkTransport {
  bulkOut(data: Uint8Array, timeoutMs: number): Promise<number>;
  bulkIn(length: number, timeoutMs: number): Promise<Uint8Array>;
  requiresControlZlp?: boolean;
  sendZlp?: (timeoutMs: number) => Promise<void>;
}

export class LokeProtocolError extends Error {
  constructor(
    public readonly code:
      | "BAD_HANDSHAKE"
      | "SHORT_RESPONSE"
      | "UNEXPECTED_RESPONSE_TYPE"
      | "DEVICE_FAIL"
      | "INVALID_PIT_MAGIC"
      | "TRUNCATED_PIT"
      | "INVALID_PIT_ENTRY_COUNT"
      | "INVALID_BUILD_STRING"
      | "PARTITION_DENYLISTED"
      | "PARTITION_NOT_ALLOWLISTED"
      | "PARTITION_NOT_IN_PIT"
      | "PARTITION_OVERFLOW"
      | "UNKNOWN_STORAGE_GEOMETRY"
      | "SHA256_MISMATCH"
      | "CHUNK_ACK_MISMATCH",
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
  lz4Supported: boolean;
}

export interface DeviceInfo {
  model?: string;
  serialNumber?: string;
  storageCapacityGb?: number;
  salesCode?: string;
  bootloaderVersion?: string;
  temperatureC?: number;
  rawProperties: Record<string, string>;
}

export interface PitEntry {
  binaryType: number;
  deviceType: number;
  identifier: number;
  attributes: number;
  updateAttributes: number;
  /** On UFS/MMC Samsung PITs, offset +20 is LBA start_block (NOT block size!). */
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

export interface FirmwareBaselineReport {
  meetsBaseline: boolean;
  reasons: string[];
}

export interface StockPackageSafetyReport {
  safe: boolean;
  reasons: string[];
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

export interface FlashProgress {
  partitionName: string;
  bytesSent: number;
  totalBytes: number;
  sliceIndex: number;
  totalSlices: number;
  dryRun: boolean;
}

export interface FlashPartitionReport {
  partitionName: string;
  partitionId: number;
  bytesWritten: number;
  slicesCommitted: number;
  dryRun: boolean;
}
