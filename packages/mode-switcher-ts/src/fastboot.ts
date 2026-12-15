import type { UsbBulkTransport } from "@universal-android-flasher/loke-protocol";
import { isSparseImage, splitToSparseChunks } from "./sparse.js";

export interface FastbootDeviceInfo {
  product: string; unlocked: boolean | null; currentSlot: string | null;
  maxDownloadSize: number; bootloaderVersion: string; isUserspace: boolean; serialNo: string;
}
export interface FastbootFlashProgress { partition: string; bytesSent: number; totalBytes: number; stage: "SENDING" | "FLASHING" | "DONE" | "DRY_RUN_OK"; }
export interface FastbootFlashReport { partition: string; bytesWritten: number; sha256Hex: string; dryRun: boolean; }

const slotted = (names: string[]) => new Set(names.flatMap((n) => [n, `${n}_a`, `${n}_b`]));

export const FASTBOOT_ALLOWED_PARTITIONS = new Set([
  ...slotted(["recovery", "boot", "vendor_boot", "vendor_kernel_boot", "init_boot", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor"]),
  "super_empty",
]);
export const FASTBOOT_USERSPACE_GSI_PARTITIONS = slotted(["system"]);
export const FASTBOOT_FORBIDDEN_PARTITIONS = new Set([
  ...slotted(["xbl", "abl", "lk"]),
  "bootloader", "sbl1", "tz", "rpm", "modem", "radio", "efs", "persist",
  "modemst1", "modemst2", "fsc", "fsg", "gpt", "partition", "preloader", "nvram", "nvdata", "proinfo",
]);

export function patchVbmetaDisableVerity(vbmetaBytes: Uint8Array): Uint8Array {
  if (vbmetaBytes.byteLength < 256) throw new Error(`vbmeta image too small (${vbmetaBytes.byteLength} B)`);
  if (vbmetaBytes[0] !== 0x41 || vbmetaBytes[1] !== 0x56 || vbmetaBytes[2] !== 0x42 || vbmetaBytes[3] !== 0x30) throw new Error("Not a valid AVB0 vbmeta image");
  const copy = new Uint8Array(vbmetaBytes);
  copy[123] = (copy[123]! | 0x03) & 0xff;
  return copy;
}

async function sha256HexBytes(data: Uint8Array): Promise<string> {
  const src: BufferSource =
    data.buffer instanceof ArrayBuffer
      ? (data as Uint8Array<ArrayBuffer>)
      : new Uint8Array(data);
  const digest = await globalThis.crypto.subtle.digest("SHA-256", src);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

export class FastbootClient {
  private readonly enc = new TextEncoder();
  private readonly dec = new TextDecoder("ascii");

  constructor(private readonly transport: UsbBulkTransport, private readonly onInfo?: (msg: string) => void, private readonly timeoutMs = 30_000) {}

  async sendCommand(command: string, opTimeoutMs = this.timeoutMs, infoSink?: string[]): Promise<{ tag: "OKAY" | "DATA"; payload: string }> {
    const bytes = this.enc.encode(command);
    if (bytes.byteLength > 4096) throw new Error(`Fastboot command too long: ${bytes.byteLength}`);
    await this.transport.bulkOut(bytes, opTimeoutMs);
    return this.readResponse(opTimeoutMs, infoSink);
  }

  private async readResponse(opTimeoutMs: number, infoSink?: string[]): Promise<{ tag: "OKAY" | "DATA"; payload: string }> {
    for (let i = 0; i < 256; i++) {
      const raw = await this.transport.bulkIn(512, opTimeoutMs);
      if (raw.byteLength < 4) throw new Error(`Short Fastboot reply (${raw.byteLength} B)`);
      const prefix = this.dec.decode(raw.subarray(0, 4));
      const payload = raw.byteLength > 4 ? this.dec.decode(raw.subarray(4)).replace(/\0+$/, "") : "";
      if (prefix === "INFO" || prefix === "TEXT") { this.onInfo?.(payload); infoSink?.push(payload.trim()); continue; }
      if (prefix === "OKAY" || prefix === "DATA") return { tag: prefix, payload };
      if (prefix === "FAIL") throw new Error(payload || "Fastboot command rejected by bootloader");
      throw new Error(`Unexpected Fastboot response: ${prefix}${payload}`);
    }
    throw new Error("Exceeded Fastboot INFO frames without terminal response");
  }

  async getVar(name: string): Promise<string | null> {
    try { const p = (await this.sendCommand(`getvar:${name}`, 8_000)).payload.trim(); return p || null; } catch { return null; }
  }

  async inspectDevice(): Promise<FastbootDeviceInfo> {
    const product = (await this.getVar("product")) ?? "unknown";
    const u = (await this.getVar("unlocked"))?.toLowerCase();
    const unlocked = u === "yes" || u === "true" || u === "1" ? true : u === "no" || u === "false" || u === "0" ? false : null;
    const slot = await this.getVar("current-slot");
    const maxRaw = await this.getVar("max-download-size");
    const parsedMax = maxRaw ? (maxRaw.toLowerCase().startsWith("0x") ? Number.parseInt(maxRaw.slice(2), 16) : Number.parseInt(maxRaw, 10)) : NaN;
    return {
      product, unlocked, currentSlot: slot === "a" || slot === "b" ? slot : null,
      maxDownloadSize: Number.isFinite(parsedMax) ? parsedMax : 256 * 1024 * 1024,
      bootloaderVersion: (await this.getVar("version-bootloader")) ?? "",
      isUserspace: (await this.getVar("is-userspace"))?.toLowerCase() === "yes",
      serialNo: (await this.getVar("serialno")) ?? "",
    };
  }

  async flashingUnlock(): Promise<string> {
    try { return (await this.sendCommand("flashing unlock", 60_000)).payload; }
    catch (e) {
      const m = (e instanceof Error ? e.message : String(e)).toLowerCase();
      if (m.includes("unknown") || m.includes("unrecognized")) return (await this.sendCommand("oem unlock", 60_000)).payload;
      throw e;
    }
  }

  async oemGetUnlockData(): Promise<string> {
    const lines: string[] = [];
    const res = await this.sendCommand("oem get_unlock_data", 15_000, lines);
    if (res.payload.trim()) lines.push(res.payload.trim());
    return lines.join("\n");
  }

  async oemUnlockWithKey(unlockKey: string, isSonyHexKey = false): Promise<string> {
    const clean = unlockKey.trim();
    if (!clean) throw new Error("Unlock key must not be blank");
    const arg = isSonyHexKey && !clean.toLowerCase().startsWith("0x") ? `0x${clean}` : clean;
    return (await this.sendCommand(`oem unlock ${arg}`, 60_000)).payload;
  }

  async flashSafePartition(
    partition: string, imageBytes: Uint8Array, expectedSha256Hex?: string | null,
    dryRun = false, onProgress?: (p: FastbootFlashProgress) => void, allowUserspaceSystemGsi = false,
    maxDownloadSizeBytes?: number,
  ): Promise<FastbootFlashReport> {
    const norm = partition.trim().toLowerCase();
    if (FASTBOOT_FORBIDDEN_PARTITIONS.has(norm)) throw new Error(`Refusing to flash critical partition '${norm}'.`);
    const isGsi = allowUserspaceSystemGsi && FASTBOOT_USERSPACE_GSI_PARTITIONS.has(norm);
    if (!FASTBOOT_ALLOWED_PARTITIONS.has(norm) && !isGsi) throw new Error(`Partition '${norm}' is outside the safe recovery/boot-stack allowlist.`);
    if (isGsi && !dryRun && (await this.getVar("is-userspace"))?.toLowerCase() !== "yes") {
      throw new Error(`Flashing '${norm}' (Project Treble GSI) requires userspace fastbootd ('fastboot reboot fastboot') first.`);
    }
    if (imageBytes.byteLength === 0) throw new Error(`Refusing to flash empty image to '${norm}'.`);
    const sha = await sha256HexBytes(imageBytes);
    if (expectedSha256Hex && sha.toLowerCase() !== expectedSha256Hex.trim().toLowerCase()) throw new Error("Image SHA-256 mismatch before Fastboot write (aborted safely).");
    if (dryRun) {
      onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "DRY_RUN_OK" });
      return { partition: norm, bytesWritten: imageBytes.byteLength, sha256Hex: sha, dryRun: true };
    }
    let maxDl = maxDownloadSizeBytes;
    if (!maxDl && imageBytes.byteLength > 64 * 1024 * 1024) {
      const rawMax = await this.getVar("max-download-size");
      const p = rawMax ? (rawMax.toLowerCase().startsWith("0x") ? Number.parseInt(rawMax.slice(2), 16) : Number.parseInt(rawMax, 10)) : NaN;
      if (Number.isFinite(p) && p > 0) maxDl = p;
    }
    const payloads = maxDl && imageBytes.byteLength > maxDl && !isSparseImage(imageBytes)
      ? splitToSparseChunks(imageBytes, maxDl)
      : [imageBytes];
    const totalWire = payloads.reduce((a, b) => a + b.byteLength, 0);
    let wireSent = 0;
    const BULK_CHUNK = 512 * 1024;
    for (const payload of payloads) {
      const hex = payload.byteLength.toString(16).padStart(8, "0");
      const dl = await this.sendCommand(`download:${hex}`, 15_000);
      if (dl.tag !== "DATA") throw new Error(`Expected DATA response for download:${hex}`);
      const accepted = Number.parseInt(dl.payload.trim(), 16);
      if (accepted !== payload.byteLength) throw new Error(`Bootloader expected ${accepted} B for ${payload.byteLength} B image`);
      for (let off = 0; off < payload.byteLength; off += BULK_CHUNK) {
        const slice = payload.subarray(off, Math.min(payload.byteLength, off + BULK_CHUNK));
        await this.transport.bulkOut(slice, 15_000);
        wireSent += slice.byteLength;
        onProgress?.({ partition: norm, bytesSent: Math.min(imageBytes.byteLength, Math.round((wireSent * imageBytes.byteLength) / Math.max(1, totalWire))), totalBytes: imageBytes.byteLength, stage: "SENDING" });
      }
      const done = await this.readResponse(30_000);
      if (done.tag !== "OKAY") throw new Error(`Expected OKAY after image upload, got ${done.tag}`);
      onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "FLASHING" });
      await this.sendCommand(`flash:${norm}`, 120_000);
    }
    onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "DONE" });
    return { partition: norm, bytesWritten: imageBytes.byteLength, sha256Hex: sha, dryRun: false };
  }

  flashVbmetaDisabled = (partition = "vbmeta", vbmetaBytes: Uint8Array, dryRun = false, onProgress?: (p: FastbootFlashProgress) => void) =>
    this.flashSafePartition(partition, patchVbmetaDisableVerity(vbmetaBytes), null, dryRun, onProgress);

  eraseUserdata = async (): Promise<string> => (await this.sendCommand("erase:userdata", 60_000)).payload;
  private async safeReboot(cmd: string): Promise<void> { try { await this.sendCommand(cmd, 10_000); } catch { /* immediate disconnect */ } }
  reboot = () => this.safeReboot("reboot");
  rebootRecovery = () => this.safeReboot("reboot-recovery");
  rebootBootloader = () => this.safeReboot("reboot-bootloader");
  rebootFastbootd = () => this.safeReboot("reboot-fastboot");
}
