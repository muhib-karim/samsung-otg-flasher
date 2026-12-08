import {
  LokeProtocolError,
  type AntiRollbackReport,
  type FirmwareBaselineReport,
  type PitData,
  type SamsungBuildInfo,
  type StockPackageSafetyReport,
  type TarHeaderEntry,
  type TarInspectionReport,
} from "./types.js";

const BUILD_PATTERN = /^([A-Z0-9]{4,7})(XX|OXM|UE|SQ|ZC|ZH|JP|KD|OV|WV|BR|UB)[A-Z]([0-9A-Z])([A-Z0-9]{4})$/i;

export function decodeBase36Bit(ch: string): number {
  const upper = ch.toUpperCase();
  const val = parseInt(upper, 36);
  if (Number.isNaN(val) || upper.length !== 1) {
    throw new LokeProtocolError("INVALID_BUILD_STRING", `Invalid Samsung binary revision character: '${ch}'`);
  }
  return val;
}

export function normalizeModelCode(model: string): string {
  return model.trim().toUpperCase().replace(/^SM-/, "").split("/")[0] ?? "";
}

export function parseSamsungBuild(buildString: string): SamsungBuildInfo {
  const cleaned = buildString.trim().toUpperCase().replace(/^SM-/, "");
  const match = BUILD_PATTERN.exec(cleaned);
  if (match) {
    const modelPrefix = match[1]!;
    const revChar = match[3]!;
    return {
      raw: cleaned,
      modelPrefix,
      binaryRevisionChar: revChar,
      binaryRevision: decodeBase36Bit(revChar),
    };
  }
  // Fallback heuristic for unusual regional codes: 5th char from end is the bootloader SW revision bit
  if (cleaned.length < 10) {
    throw new LokeProtocolError(
      "INVALID_BUILD_STRING",
      `Unrecognized Samsung build string '${buildString}' (too short)`,
    );
  }
  const revChar = cleaned[cleaned.length - 5]!;
  const modelPrefix = cleaned.slice(0, cleaned.length - 8);
  return {
    raw: cleaned,
    modelPrefix,
    binaryRevisionChar: revChar,
    binaryRevision: decodeBase36Bit(revChar),
  };
}

export function validateAntiRollback(deviceBuild: string, firmwareBuild: string): AntiRollbackReport {
  const device = parseSamsungBuild(deviceBuild);
  const firmware = parseSamsungBuild(firmwareBuild);
  const reasons: string[] = [];

  if (device.modelPrefix !== firmware.modelPrefix) {
    reasons.push(
      `Model mismatch: device is '${device.modelPrefix}' but firmware targets '${firmware.modelPrefix}'`,
    );
  }
  if (firmware.binaryRevision < device.binaryRevision) {
    reasons.push(
      `Bootloader anti-rollback violation: firmware binary bit '${firmware.binaryRevisionChar}' (${firmware.binaryRevision}) < device bit '${device.binaryRevisionChar}' (${device.binaryRevision})`,
    );
  }

  return {
    safe: reasons.length === 0,
    reasons,
    device,
    firmware,
  };
}

export function validateAndroid12FirmwareBaseline(
  androidRelease: string,
  bootloaderVersion: string,
  deviceCodename: string,
): FirmwareBaselineReport {
  const reasons: string[] = [];
  const major = Number.parseInt(androidRelease.trim().split(".")[0] ?? "", 10);
  let blParsed: SamsungBuildInfo | null = null;
  try {
    blParsed = parseSamsungBuild(bootloaderVersion);
  } catch {
    blParsed = null;
  }

  if (Number.isFinite(major) && major < 12) {
    reasons.push(`Device is on Android ${major} — Exynos 9820 custom ROMs strictly require Stock Android 12 firmware first.`);
  }
  if (deviceCodename.toLowerCase() === "beyond2lte" && blParsed && blParsed.binaryRevision < 14) {
    reasons.push(`Bootloader '${bootloaderVersion}' (bit ${blParsed.binaryRevisionChar}) is older than Stock Android 12 baseline.`);
  }
  if (!Number.isFinite(major) && !blParsed) {
    reasons.push(`Unable to verify Android 12 firmware baseline (release='${androidRelease}', bl='${bootloaderVersion}').`);
  }
  return { meetsBaseline: reasons.length === 0, reasons };
}

export function validateStockRestorePackage(
  filenames: string[],
  revertingFromCustomOs: boolean,
): StockPackageSafetyReport {
  const reasons: string[] = [];
  const upper = filenames.map((f) => f.toUpperCase());
  const hasHomeCsc = upper.some((f) => f.includes("HOME_CSC"));
  const hasFullCsc = upper.some((f) => f.startsWith("CSC_") || (f.includes("CSC_") && !f.includes("HOME_CSC")));
  if (revertingFromCustomOs && hasHomeCsc && !hasFullCsc) {
    reasons.push("HOME_CSC is blocked when reverting from Custom OS (causes omr/metadata bootloop). Use full CSC_*.");
  }
  return { safe: reasons.length === 0, reasons };
}

function readAscii(buf: Uint8Array, start: number, len: number): string {
  let end = start;
  const limit = Math.min(buf.byteLength, start + len);
  while (end < limit && buf[end] !== 0) end++;
  return new TextDecoder("ascii").decode(buf.subarray(start, end)).trim();
}

export function inspectTarHeader(bytes: Uint8Array, pit?: PitData): TarInspectionReport {
  const entries: TarHeaderEntry[] = [];
  const unmatchedFiles: string[] = [];
  let isValidUstar = false;
  let offset = 0;

  const pitByFilename = new Map<string, string>();
  if (pit) {
    for (const e of pit.entries) {
      if (e.flashFilename) {
        pitByFilename.set(e.flashFilename.toLowerCase(), e.partitionName);
      }
    }
  }

  while (offset + 512 <= bytes.byteLength) {
    const block = bytes.subarray(offset, offset + 512);
    // Two zero blocks mark end of archive
    if (block.every((b) => b === 0)) {
      offset += 512;
      continue;
    }

    const magic = readAscii(block, 257, 6);
    if (!magic.startsWith("ustar")) {
      break;
    }
    isValidUstar = true;

    const name = readAscii(block, 0, 100);
    const sizeOctal = readAscii(block, 124, 12);
    const sizeBytes = parseInt(sizeOctal || "0", 8);
    if (Number.isNaN(sizeBytes) || sizeBytes < 0) break;

    const isLz4 = name.toLowerCase().endsWith(".lz4");
    const stripped = isLz4 ? name.slice(0, -4) : name;
    const baseName = stripped.split("/").pop()?.toLowerCase() ?? stripped.toLowerCase();
    const matchedPartition = pitByFilename.get(baseName) ?? null;
    if (pit && !matchedPartition && name.length > 0) {
      unmatchedFiles.push(name);
    }

    entries.push({ name, sizeBytes, isLz4, matchedPartition });
    const dataBlocks = Math.ceil(sizeBytes / 512) * 512;
    offset += 512 + dataBlocks;
  }

  // Detect standard .tar.md5 trailing hex checksum line if entire file tail is provided
  let hasMd5TrailerHint = false;
  if (bytes.byteLength >= 40) {
    const tail = new TextDecoder("ascii").decode(bytes.subarray(Math.max(0, bytes.byteLength - 128)));
    hasMd5TrailerHint = /[0-9a-f]{32}\s{1,2}\S+\.tar/i.test(tail);
  }

  return { isValidUstar, hasMd5TrailerHint, entries, unmatchedFiles };
}
