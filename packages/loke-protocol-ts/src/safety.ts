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
const ASCII = new TextDecoder("ascii");

export function decodeBase36Bit(ch: string): number {
  const up = ch.toUpperCase();
  const val = parseInt(up, 36);
  if (Number.isNaN(val) || up.length !== 1) throw new LokeProtocolError("INVALID_BUILD_STRING", `Invalid Samsung binary revision char: '${ch}'`);
  return val;
}

export const normalizeModelCode = (model: string): string => model.trim().toUpperCase().replace(/^SM-/, "").split("/")[0] ?? "";

export function parseSamsungBuild(buildString: string): SamsungBuildInfo {
  const cleaned = buildString.trim().toUpperCase().replace(/^SM-/, "");
  const m = BUILD_PATTERN.exec(cleaned);
  if (m) return { raw: cleaned, modelPrefix: m[1]!, binaryRevisionChar: m[3]!, binaryRevision: decodeBase36Bit(m[3]!) };
  if (cleaned.length < 10) throw new LokeProtocolError("INVALID_BUILD_STRING", `Unrecognized Samsung build string '${buildString}'`);
  const rev = cleaned[cleaned.length - 5]!;
  return { raw: cleaned, modelPrefix: cleaned.slice(0, cleaned.length - 8), binaryRevisionChar: rev, binaryRevision: decodeBase36Bit(rev) };
}

export function validateAntiRollback(deviceBuild: string, firmwareBuild: string): AntiRollbackReport {
  const device = parseSamsungBuild(deviceBuild);
  const firmware = parseSamsungBuild(firmwareBuild);
  const reasons: string[] = [];
  if (device.modelPrefix !== firmware.modelPrefix) reasons.push(`Model mismatch: device is '${device.modelPrefix}' but firmware targets '${firmware.modelPrefix}'`);
  if (firmware.binaryRevision < device.binaryRevision) {
    reasons.push(`Bootloader anti-rollback violation: firmware bit '${firmware.binaryRevisionChar}' (${firmware.binaryRevision}) < device bit '${device.binaryRevisionChar}' (${device.binaryRevision})`);
  }
  return { safe: reasons.length === 0, reasons, device, firmware };
}

export function validateAndroid12FirmwareBaseline(androidRelease: string, bootloaderVersion: string, deviceCodename: string): FirmwareBaselineReport {
  const reasons: string[] = [];
  const major = Number.parseInt(androidRelease.trim().split(".")[0] ?? "", 10);
  let bl: SamsungBuildInfo | null = null;
  try { bl = parseSamsungBuild(bootloaderVersion); } catch { bl = null; }
  if (Number.isFinite(major) && major < 12) reasons.push(`Device is on Android ${major} — Exynos 9820 custom ROMs strictly require Stock Android 12 firmware first.`);
  if (deviceCodename.toLowerCase() === "beyond2lte" && bl && bl.binaryRevision < 14) reasons.push(`Bootloader '${bootloaderVersion}' (bit ${bl.binaryRevisionChar}) is older than Stock Android 12 baseline.`);
  if (!Number.isFinite(major) && !bl) reasons.push(`Unable to verify Android 12 firmware baseline (release='${androidRelease}', bl='${bootloaderVersion}').`);
  return { meetsBaseline: reasons.length === 0, reasons };
}

export function validateStockRestorePackage(filenames: string[], revertingFromCustomOs: boolean): StockPackageSafetyReport {
  const up = filenames.map((f) => f.toUpperCase());
  const hasHome = up.some((f) => f.includes("HOME_CSC"));
  const hasFull = up.some((f) => f.startsWith("CSC_") || (f.includes("CSC_") && !f.includes("HOME_CSC")));
  const reasons = revertingFromCustomOs && hasHome && !hasFull
    ? ["HOME_CSC is blocked when reverting from Custom OS (causes omr/metadata bootloop). Use full CSC_*."] : [];
  return { safe: reasons.length === 0, reasons };
}

function readAscii(buf: Uint8Array, start: number, len: number): string {
  let end = start;
  const lim = Math.min(buf.byteLength, start + len);
  while (end < lim && buf[end] !== 0) end++;
  return ASCII.decode(buf.subarray(start, end)).trim();
}

export function inspectTarHeader(bytes: Uint8Array, pit?: PitData): TarInspectionReport {
  const entries: TarHeaderEntry[] = [];
  const unmatchedFiles: string[] = [];
  let isValidUstar = false;
  const pitByFile = new Map((pit?.entries ?? []).filter((e) => e.flashFilename).map((e) => [e.flashFilename.toLowerCase(), e.partitionName]));

  for (let off = 0; off + 512 <= bytes.byteLength; ) {
    const blk = bytes.subarray(off, off + 512);
    if (blk.every((b) => b === 0)) { off += 512; continue; }
    if (!readAscii(blk, 257, 6).startsWith("ustar")) break;
    isValidUstar = true;
    const name = readAscii(blk, 0, 100);
    const sizeBytes = parseInt(readAscii(blk, 124, 12) || "0", 8);
    if (Number.isNaN(sizeBytes) || sizeBytes < 0) break;
    const isLz4 = name.toLowerCase().endsWith(".lz4");
    const base = (isLz4 ? name.slice(0, -4) : name).split("/").pop()?.toLowerCase() ?? "";
    const matchedPartition = pitByFile.get(base) ?? null;
    if (pit && !matchedPartition && name) unmatchedFiles.push(name);
    entries.push({ name, sizeBytes, isLz4, matchedPartition });
    off += 512 + Math.ceil(sizeBytes / 512) * 512;
  }

  const hasMd5TrailerHint = bytes.byteLength >= 40 &&
    /[0-9a-f]{32}\s{1,2}\S+\.tar/i.test(ASCII.decode(bytes.subarray(Math.max(0, bytes.byteLength - 128))));
  return { isValidUstar, hasMd5TrailerHint, entries, unmatchedFiles };
}
