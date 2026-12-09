import type { UsbBulkTransport } from "@samsung-otg-flasher/loke-protocol";

export interface FastbootDeviceInfo {
  product: string;
  unlocked: boolean | null;
  currentSlot: string | null;
  maxDownloadSize: number;
  bootloaderVersion: string;
  isUserspace: boolean;
  serialNo: string;
}

export interface FastbootFlashProgress {
  partition: string;
  bytesSent: number;
  totalBytes: number;
  stage: "SENDING" | "FLASHING" | "DONE" | "DRY_RUN_OK";
}

export interface FastbootFlashReport {
  partition: string;
  bytesWritten: number;
  sha256Hex: string;
  dryRun: boolean;
}

export const FASTBOOT_ALLOWED_PARTITIONS = new Set([
  "recovery",
  "recovery_a",
  "recovery_b",
  "boot",
  "boot_a",
  "boot_b",
  "vendor_boot",
  "vendor_boot_a",
  "vendor_boot_b",
  "vendor_kernel_boot",
  "vendor_kernel_boot_a",
  "vendor_kernel_boot_b",
  "init_boot",
  "init_boot_a",
  "init_boot_b",
  "dtbo",
  "dtbo_a",
  "dtbo_b",
  "vbmeta",
  "vbmeta_a",
  "vbmeta_b",
  "vbmeta_system",
  "vbmeta_system_a",
  "vbmeta_system_b",
  "vbmeta_vendor",
  "vbmeta_vendor_a",
  "vbmeta_vendor_b",
  "super_empty",
]);

export const FASTBOOT_USERSPACE_GSI_PARTITIONS = new Set(["system", "system_a", "system_b"]);

export const FASTBOOT_FORBIDDEN_PARTITIONS = new Set([
  "bootloader",
  "xbl",
  "xbl_a",
  "xbl_b",
  "abl",
  "abl_a",
  "abl_b",
  "sbl1",
  "tz",
  "rpm",
  "modem",
  "radio",
  "efs",
  "persist",
  "modemst1",
  "modemst2",
  "fsc",
  "fsg",
  "gpt",
  "partition",
  "preloader",
  "lk",
  "lk_a",
  "lk_b",
  "nvram",
  "nvdata",
  "proinfo",
]);

export function patchVbmetaDisableVerity(vbmetaBytes: Uint8Array): Uint8Array {
  if (vbmetaBytes.byteLength < 256) throw new Error(`vbmeta image too small (${vbmetaBytes.byteLength} B)`);
  if (vbmetaBytes[0] !== 0x41 || vbmetaBytes[1] !== 0x56 || vbmetaBytes[2] !== 0x42 || vbmetaBytes[3] !== 0x30) {
    throw new Error("Not a valid AVB0 vbmeta image");
  }
  const copy = new Uint8Array(vbmetaBytes);
  copy[123] = (copy[123]! | 0x03) & 0xff;
  return copy;
}

async function sha256HexBytes(data: Uint8Array): Promise<string> {
  const copy = new Uint8Array(data.byteLength);
  copy.set(data);
  const digest = await globalThis.crypto.subtle.digest("SHA-256", copy);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

export class FastbootClient {
  private readonly encoder = new TextEncoder();
  private readonly decoder = new TextDecoder("ascii");

  constructor(
    private readonly transport: UsbBulkTransport,
    private readonly onInfo?: (msg: string) => void,
    private readonly timeoutMs = 30_000,
  ) {}

  async sendCommand(command: string, opTimeoutMs = this.timeoutMs): Promise<{ tag: "OKAY" | "DATA"; payload: string }> {
    const bytes = this.encoder.encode(command);
    if (bytes.byteLength > 4096) throw new Error(`Fastboot command too long: ${bytes.byteLength}`);
    await this.transport.bulkOut(bytes, opTimeoutMs);
    return this.readResponse(opTimeoutMs);
  }

  private async readResponse(opTimeoutMs: number): Promise<{ tag: "OKAY" | "DATA"; payload: string }> {
    for (let i = 0; i < 256; i++) {
      const raw = await this.transport.bulkIn(512, opTimeoutMs);
      if (raw.byteLength < 4) throw new Error(`Short Fastboot reply (${raw.byteLength} B)`);
      const prefix = this.decoder.decode(raw.subarray(0, 4));
      const payload = raw.byteLength > 4 ? this.decoder.decode(raw.subarray(4)).replace(/\0+$/, "") : "";
      if (prefix === "INFO" || prefix === "TEXT") {
        this.onInfo?.(payload);
        continue;
      }
      if (prefix === "OKAY") return { tag: "OKAY", payload };
      if (prefix === "DATA") return { tag: "DATA", payload };
      if (prefix === "FAIL") throw new Error(payload || "Fastboot command rejected by bootloader");
      throw new Error(`Unexpected Fastboot response: ${prefix}${payload}`);
    }
    throw new Error("Exceeded Fastboot INFO frames without terminal response");
  }

  async getVar(name: string): Promise<string | null> {
    try {
      const { payload } = await this.sendCommand(`getvar:${name}`, 8_000);
      const trimmed = payload.trim();
      return trimmed.length > 0 ? trimmed : null;
    } catch {
      return null;
    }
  }

  async inspectDevice(): Promise<FastbootDeviceInfo> {
    const product = (await this.getVar("product")) ?? "unknown";
    const unlockedRaw = (await this.getVar("unlocked"))?.toLowerCase();
    const unlocked =
      unlockedRaw === "yes" || unlockedRaw === "true" || unlockedRaw === "1"
        ? true
        : unlockedRaw === "no" || unlockedRaw === "false" || unlockedRaw === "0"
          ? false
          : null;
    const slotRaw = await this.getVar("current-slot");
    const currentSlot = slotRaw === "a" || slotRaw === "b" ? slotRaw : null;
    const maxDlRaw = await this.getVar("max-download-size");
    const maxDownloadSize = maxDlRaw
      ? maxDlRaw.toLowerCase().startsWith("0x")
        ? Number.parseInt(maxDlRaw.slice(2), 16)
        : Number.parseInt(maxDlRaw, 10)
      : 256 * 1024 * 1024;
    const bootloaderVersion = (await this.getVar("version-bootloader")) ?? "";
    const isUserspace = (await this.getVar("is-userspace"))?.toLowerCase() === "yes";
    const serialNo = (await this.getVar("serialno")) ?? "";
    return {
      product,
      unlocked,
      currentSlot,
      maxDownloadSize: Number.isFinite(maxDownloadSize) ? maxDownloadSize : 256 * 1024 * 1024,
      bootloaderVersion,
      isUserspace,
      serialNo,
    };
  }

  async flashingUnlock(): Promise<string> {
    try {
      const res = await this.sendCommand("flashing unlock", 60_000);
      return res.payload;
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      if (msg.toLowerCase().includes("unknown") || msg.toLowerCase().includes("unrecognized")) {
        const res = await this.sendCommand("oem unlock", 60_000);
        return res.payload;
      }
      throw e;
    }
  }

  async oemGetUnlockData(): Promise<string> {
    const lines: string[] = [];
    await this.transport.bulkOut(this.encoder.encode("oem get_unlock_data"), 15_000);
    for (let i = 0; i < 64; i++) {
      const raw = await this.transport.bulkIn(512, 15_000);
      if (raw.byteLength < 4) throw new Error(`Short Fastboot reply (${raw.byteLength} B)`);
      const prefix = this.decoder.decode(raw.subarray(0, 4));
      const payload = raw.byteLength > 4 ? this.decoder.decode(raw.subarray(4)).replace(/\0+$/, "") : "";
      if (prefix === "INFO" || prefix === "TEXT") {
        this.onInfo?.(payload);
        lines.push(payload.trim());
      } else if (prefix === "OKAY") {
        if (payload.trim()) lines.push(payload.trim());
        return lines.join("\n");
      } else if (prefix === "FAIL") {
        throw new Error(payload || "oem get_unlock_data not supported");
      }
    }
    return lines.join("\n");
  }

  async oemUnlockWithKey(unlockKey: string, isSonyHexKey = false): Promise<string> {
    const clean = unlockKey.trim();
    if (!clean) throw new Error("Unlock key must not be blank");
    const arg = isSonyHexKey && !clean.toLowerCase().startsWith("0x") ? `0x${clean}` : clean;
    const res = await this.sendCommand(`oem unlock ${arg}`, 60_000);
    return res.payload;
  }

  async flashSafePartition(
    partition: string,
    imageBytes: Uint8Array,
    expectedSha256Hex?: string | null,
    dryRun = false,
    onProgress?: (p: FastbootFlashProgress) => void,
    allowUserspaceSystemGsi = false,
  ): Promise<FastbootFlashReport> {
    const norm = partition.trim().toLowerCase();
    if (FASTBOOT_FORBIDDEN_PARTITIONS.has(norm)) {
      throw new Error(`Refusing to flash critical partition '${norm}'.`);
    }
    const isGsiTarget = allowUserspaceSystemGsi && FASTBOOT_USERSPACE_GSI_PARTITIONS.has(norm);
    if (!FASTBOOT_ALLOWED_PARTITIONS.has(norm) && !isGsiTarget) {
      throw new Error(`Partition '${norm}' is outside the safe recovery/boot-stack allowlist.`);
    }
    if (isGsiTarget && !dryRun) {
      const userspace = (await this.getVar("is-userspace"))?.toLowerCase() === "yes";
      if (!userspace) {
        throw new Error(`Flashing '${norm}' (Project Treble GSI) requires userspace fastbootd ('fastboot reboot fastboot') first.`);
      }
    }
    if (imageBytes.byteLength === 0) throw new Error(`Refusing to flash empty image to '${norm}'.`);

    const actualSha = await sha256HexBytes(imageBytes);
    if (expectedSha256Hex && actualSha.toLowerCase() !== expectedSha256Hex.trim().toLowerCase()) {
      throw new Error("Image SHA-256 mismatch before Fastboot write (aborted safely).");
    }

    if (dryRun) {
      onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "DRY_RUN_OK" });
      return { partition: norm, bytesWritten: imageBytes.byteLength, sha256Hex: actualSha, dryRun: true };
    }

    const sizeHex = imageBytes.byteLength.toString(16).padStart(8, "0");
    const dl = await this.sendCommand(`download:${sizeHex}`, 15_000);
    if (dl.tag !== "DATA") throw new Error(`Expected DATA response for download:${sizeHex}`);
    const accepted = Number.parseInt(dl.payload.trim(), 16);
    if (accepted !== imageBytes.byteLength) {
      throw new Error(`Bootloader expected ${accepted} B for ${imageBytes.byteLength} B image`);
    }

    const chunkSize = 64 * 1024;
    for (let offset = 0; offset < imageBytes.byteLength; offset += chunkSize) {
      const slice = imageBytes.subarray(offset, Math.min(imageBytes.byteLength, offset + chunkSize));
      await this.transport.bulkOut(slice, 15_000);
      onProgress?.({ partition: norm, bytesSent: offset + slice.byteLength, totalBytes: imageBytes.byteLength, stage: "SENDING" });
    }
    const done = await this.readResponse(30_000);
    if (done.tag !== "OKAY") throw new Error(`Expected OKAY after image upload, got ${done.tag}`);

    onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "FLASHING" });
    await this.sendCommand(`flash:${norm}`, 120_000);
    onProgress?.({ partition: norm, bytesSent: imageBytes.byteLength, totalBytes: imageBytes.byteLength, stage: "DONE" });
    return { partition: norm, bytesWritten: imageBytes.byteLength, sha256Hex: actualSha, dryRun: false };
  }

  async flashVbmetaDisabled(
    partition = "vbmeta",
    vbmetaBytes: Uint8Array,
    dryRun = false,
    onProgress?: (p: FastbootFlashProgress) => void,
  ): Promise<FastbootFlashReport> {
    return this.flashSafePartition(partition, patchVbmetaDisableVerity(vbmetaBytes), null, dryRun, onProgress);
  }

  async eraseUserdata(): Promise<string> {
    const res = await this.sendCommand("erase:userdata", 60_000);
    return res.payload;
  }

  async reboot(): Promise<void> {
    try {
      await this.sendCommand("reboot", 10_000);
    } catch {
      // Device disconnects immediately on reboot
    }
  }

  async rebootRecovery(): Promise<void> {
    try {
      await this.sendCommand("reboot-recovery", 10_000);
    } catch {
      // Device disconnects immediately on reboot
    }
  }

  async rebootBootloader(): Promise<void> {
    try {
      await this.sendCommand("reboot-bootloader", 10_000);
    } catch {
      // Device disconnects immediately on reboot
    }
  }

  async rebootFastbootd(): Promise<void> {
    try {
      await this.sendCommand("reboot-fastboot", 10_000);
    } catch {
      // Device disconnects immediately on reboot
    }
  }
}
