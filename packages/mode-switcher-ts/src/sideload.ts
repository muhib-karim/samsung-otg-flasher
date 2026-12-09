import type { UsbBulkTransport } from "@samsung-otg-flasher/loke-protocol";
import {
  ADB_CMD_AUTH,
  ADB_CMD_CLSE,
  ADB_CMD_CNXN,
  ADB_CMD_OKAY,
  ADB_CMD_OPEN,
  ADB_CMD_WRTE,
  ADB_HEADER_SIZE,
  ADB_MAXDATA,
  ADB_VERSION,
  ADB_AUTH_RSAPUBLICKEY,
  ADB_AUTH_SIGNATURE,
  ADB_AUTH_TOKEN,
  decodeAdbMessage,
  encodeAdbMessage,
  type AdbClientOptions,
  type AdbMessage,
} from "./adb.js";

export interface InspectedDeviceProfile {
  codename: string;
  rawCodename?: string;
  model: string;
  manufacturer?: string;
  brand?: string;
  marketName?: string;
  bootloaderVersion: string;
  androidRelease: string;
  salesCode: string;
  flashLocked: boolean | null;
  knoxWarrantyBit: number | null;
  batteryPercent: number | null;
  detectedAccountsCount: number;
  hasDeviceOwner: boolean;
  isCustomOs: boolean;
  isAbDevice?: boolean;
  cpuArch?: "arm64" | "arm";
  trebleEnabled?: boolean;
  vndkVersion?: string;
  dynamicPartitions?: boolean;
  boardPlatform?: string;
  inspectedViaAdb?: boolean;
  deviceBanner: string;
}

export function canonicalizeSamsungCodename(rawDevice: string, model: string): string {
  const dev = rawDevice.trim().toLowerCase();
  const normModel = model.trim().toUpperCase().replace(/^SM-/, "");
  if ((dev === "beyond2" || dev === "beyond2ltexx") && (normModel.startsWith("G975F") || normModel.startsWith("G975N"))) {
    return "beyond2lte";
  }
  if ((dev === "beyond1" || dev === "beyond1ltexx") && (normModel.startsWith("G973F") || normModel.startsWith("G973N"))) {
    return "beyond1lte";
  }
  if ((dev === "beyond0" || dev === "beyond0ltexx") && (normModel.startsWith("G970F") || normModel.startsWith("G970N"))) {
    return "beyond0lte";
  }
  return dev || "unknown";
}

export class BufferedUsbReader {
  private buf: Uint8Array = new Uint8Array(0);
  private offset = 0;

  constructor(private readonly transport: UsbBulkTransport) {}

  async readExact(length: number, timeoutMs: number): Promise<Uint8Array> {
    if (length === 0) return new Uint8Array(0);
    const out = new Uint8Array(length);
    let filled = 0;
    while (filled < length) {
      const avail = this.buf.byteLength - this.offset;
      if (avail > 0) {
        const take = Math.min(avail, length - filled);
        out.set(this.buf.subarray(this.offset, this.offset + take), filled);
        this.offset += take;
        filled += take;
      } else {
        const reqLen = Math.max(512, length - filled);
        const chunk = await this.transport.bulkIn(reqLen, timeoutMs);
        if (chunk.byteLength === 0) continue;
        this.buf = chunk;
        this.offset = 0;
      }
    }
    return out;
  }
}

export function parseDeviceInspectionOutput(raw: string, deviceBanner: string): InspectedDeviceProfile {
  const kv: Record<string, string> = {};
  for (const line of raw.split(/\r?\n/)) {
    const eq = line.indexOf("=");
    if (eq > 0) kv[line.slice(0, eq).trim().toUpperCase()] = line.slice(eq + 1).trim();
  }
  const model = kv["MODEL"] || kv["PROD_MODEL"] || "UNKNOWN";
  const flashLocked =
    kv["FLASH_LOCKED"] === "1"
      ? true
      : kv["FLASH_LOCKED"] === "0"
        ? false
        : kv["VERIFIED_BOOT"]?.toLowerCase() === "orange"
          ? false
          : kv["VERIFIED_BOOT"]?.toLowerCase() === "green"
            ? true
            : null;
  const parseIntOrNull = (v?: string): number | null => {
    if (!v) return null;
    const n = Number.parseInt(v, 10);
    return Number.isFinite(n) ? n : null;
  };
  const rawDeviceProp = (kv["DEVICE"] || "").trim();
  return {
    codename: canonicalizeSamsungCodename(rawDeviceProp, model),
    rawCodename: rawDeviceProp,
    model,
    manufacturer: kv["MANUFACTURER"] || "",
    brand: kv["BRAND"] || "",
    marketName: kv["MARKET_NAME"] || "",
    bootloaderVersion: kv["BOOTLOADER"] || "",
    androidRelease: kv["RELEASE"] || "",
    salesCode: kv["CSC"] || "",
    flashLocked,
    knoxWarrantyBit: parseIntOrNull(kv["WARRANTY_BIT"]),
    batteryPercent: parseIntOrNull(kv["BATTERY"]),
    detectedAccountsCount: parseIntOrNull(kv["ACCOUNTS"]) ?? 0,
    hasDeviceOwner: (parseIntOrNull(kv["DEVOWNER"]) ?? 0) > 0,
    isCustomOs: Boolean(
      kv["LINEAGE"] || kv["CRD"] || kv["EOS"] || kv["EVOX"] || kv["DERP"] || kv["INF"] || kv["AXION"] || kv["AOSPA"],
    ),
    isAbDevice: kv["AB_UPDATE"]?.toLowerCase() === "true",
    cpuArch: (kv["CPU_ABI"] || "").toLowerCase().startsWith("armeabi") ? "arm" : "arm64",
    trebleEnabled: kv["TREBLE"]?.toLowerCase() === "true",
    vndkVersion: kv["VNDK"] || "",
    dynamicPartitions: kv["DYNAMIC_PARTS"]?.toLowerCase() === "true",
    boardPlatform: kv["BOARD_PLATFORM"] || "",
    inspectedViaAdb: true,
    deviceBanner,
  };
}

export type SideloadOutcome = "AWAITING_VISUAL_STATUS_0" | "FAILED";

export interface SideloadResult {
  outcome: SideloadOutcome;
  blocksServed: number;
  bytesServed: number;
  earlyCloseObserved: boolean;
  message: string;
}

export class AdbSideloadClient {
  private readonly reader: BufferedUsbReader;
  private readonly timeoutMs: number;
  private readonly commandTimeoutMs: number;
  private readonly blockSize: number;

  constructor(
    private readonly transport: UsbBulkTransport,
    private readonly options: AdbClientOptions & { blockSize?: number; commandTimeoutMs?: number },
  ) {
    this.reader = new BufferedUsbReader(transport);
    this.timeoutMs = options.timeoutMs ?? 45000;
    this.commandTimeoutMs = options.commandTimeoutMs ?? 600_000;
    this.blockSize = options.blockSize ?? 65536;
  }

  private async send(cmd: number, arg0: number, arg1: number, payload: Uint8Array, t = this.timeoutMs): Promise<void> {
    const f = encodeAdbMessage(cmd, arg0, arg1, payload);
    await this.transport.bulkOut(f.header, t);
    if (f.payload.byteLength > 0) await this.transport.bulkOut(f.payload, t);
  }

  private async recv(t = this.timeoutMs): Promise<AdbMessage> {
    const hdr = await this.reader.readExact(ADB_HEADER_SIZE, t);
    const len = new DataView(hdr.buffer, hdr.byteOffset, hdr.byteLength).getUint32(12, true);
    const payload = len > 0 ? await this.reader.readExact(len, t) : new Uint8Array(0);
    return decodeAdbMessage(hdr, payload);
  }

  private async connect(): Promise<{ banner: string; peerMaxData: number }> {
    this.options.onStatus?.("CONNECTING");
    await this.send(ADB_CMD_CNXN, ADB_VERSION, ADB_MAXDATA, new TextEncoder().encode("host::features=stat_v2,shell_v2\0"));
    let signed = false;
    for (let i = 0; i < 6; i++) {
      const m = await this.recv();
      if (m.command === ADB_CMD_CNXN) {
        const banner = new TextDecoder("ascii").decode(m.payload).replace(/\0+$/, "");
        const peerMaxData = m.arg1 >= 4096 && m.arg1 <= ADB_MAXDATA ? m.arg1 : 4096;
        this.options.onStatus?.("CONNECTED");
        return { banner, peerMaxData };
      }
      if (m.command === ADB_CMD_AUTH && m.arg0 === ADB_AUTH_TOKEN) {
        this.options.onStatus?.("AWAITING_ADB_RSA_CONFIRMATION");
        if (!signed) {
          signed = true;
          await this.send(ADB_CMD_AUTH, ADB_AUTH_SIGNATURE, 0, await this.options.signToken(m.payload));
        } else {
          await this.send(ADB_CMD_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, await this.options.getPublicKeyBytes());
        }
      }
    }
    throw new Error("ADB sideload handshake did not return CNXN");
  }

  async sideload(
    fileSize: number,
    readSlice: (offset: number, length: number) => Promise<Uint8Array>,
    onProgress?: (blocksServed: number, highestOffset: number, totalBytes: number) => void,
  ): Promise<SideloadResult> {
    const { peerMaxData } = await this.connect();
    const localId = 11;
    await this.send(ADB_CMD_OPEN, localId, 0, new TextEncoder().encode(`sideload-host:${fileSize}:${this.blockSize}\0`));

    let remoteId = 0;
    while (remoteId === 0) {
      const f = await this.recv();
      if (f.command === ADB_CMD_OKAY) remoteId = f.arg0;
      else if (f.command === ADB_CMD_CLSE) {
        return { outcome: "FAILED", blocksServed: 0, bytesServed: 0, earlyCloseObserved: false, message: "Recovery rejected sideload-host stream." };
      }
    }

    let blocksServed = 0;
    let bytesServed = 0;
    let highestOffset = 0;
    const maxWrte = Math.max(4096, Math.min(peerMaxData, this.blockSize));

    while (true) {
      const frame = await this.recv(this.commandTimeoutMs);
      if (frame.command === ADB_CMD_CLSE) {
        const pct = Math.floor((highestOffset * 100) / fileSize);
        const okEarly = pct >= 45;
        return {
          outcome: okEarly ? "AWAITING_VISUAL_STATUS_0" : "FAILED",
          blocksServed,
          bytesServed,
          earlyCloseObserved: okEarly,
          message: okEarly
            ? `Sideload stream closed at ~${pct}%. Visually confirm 'Install completed with status 0' on target.`
            : `Sideload stream closed prematurely at ${pct}%.`,
        };
      }
      if (frame.command === ADB_CMD_WRTE) {
        await this.send(ADB_CMD_OKAY, localId, remoteId, new Uint8Array(0));
        const token = new TextDecoder("ascii").decode(frame.payload).trim();
        if (token === "DONEDONE") {
          return {
            outcome: "AWAITING_VISUAL_STATUS_0",
            blocksServed,
            bytesServed,
            earlyCloseObserved: false,
            message: "Recovery sent DONEDONE. Visually verify 'Install completed with status 0' before rebooting.",
          };
        }
        if (token === "FAILFAIL" || token === "FAIL") {
          return { outcome: "FAILED", blocksServed, bytesServed, earlyCloseObserved: false, message: "Recovery reported FAILFAIL." };
        }
        const blockIdx = Number.parseInt(token, 10);
        if (!Number.isFinite(blockIdx)) throw new Error(`Invalid sideload block token '${token}'`);
        const offset = blockIdx * this.blockSize;
        const want = Math.min(this.blockSize, fileSize - offset);
        const chunk = await readSlice(offset, want);
        for (let pos = 0; pos < chunk.byteLength; pos += maxWrte) {
          const slice = chunk.subarray(pos, Math.min(chunk.byteLength, pos + maxWrte));
          await this.send(ADB_CMD_WRTE, localId, remoteId, slice);
          const ack = await this.recv(this.commandTimeoutMs);
          if (ack.command === ADB_CMD_CLSE) {
            return {
              outcome: "AWAITING_VISUAL_STATUS_0",
              blocksServed,
              bytesServed,
              earlyCloseObserved: true,
              message: "Recovery closed stream during write. Visually confirm 'status 0'.",
            };
          }
        }
        blocksServed++;
        bytesServed += chunk.byteLength;
        highestOffset = Math.max(highestOffset, offset + chunk.byteLength);
        onProgress?.(blocksServed, highestOffset, fileSize);
      }
    }
  }
}

export class AdbDeviceInspectorClient {
  private readonly reader: BufferedUsbReader;
  private readonly timeoutMs: number;

  constructor(
    private readonly transport: UsbBulkTransport,
    private readonly options: AdbClientOptions,
  ) {
    this.reader = new BufferedUsbReader(transport);
    this.timeoutMs = options.timeoutMs ?? 30_000;
  }

  private async send(cmd: number, arg0: number, arg1: number, payload: Uint8Array, t = this.timeoutMs): Promise<void> {
    const frame = encodeAdbMessage(cmd, arg0, arg1, payload);
    await this.transport.bulkOut(frame.header, t);
    if (frame.payload.byteLength > 0) {
      await this.transport.bulkOut(frame.payload, t);
      if (frame.payload.byteLength % 512 === 0 && this.transport.sendZlp) {
        await this.transport.sendZlp(t);
      }
    }
  }

  private async recv(t = this.timeoutMs): Promise<AdbMessage> {
    const hdr = await this.reader.readExact(ADB_HEADER_SIZE, t);
    const view = new DataView(hdr.buffer, hdr.byteOffset, hdr.byteLength);
    const len = view.getUint32(12, true);
    const payload = len > 0 ? await this.reader.readExact(len, t) : new Uint8Array(0);
    return decodeAdbMessage(hdr, payload);
  }

  private async connect(): Promise<string> {
    this.options.onStatus?.("CONNECTING");
    await this.send(ADB_CMD_CNXN, ADB_VERSION, ADB_MAXDATA, new TextEncoder().encode("host::features=stat_v2\0"));
    let signed = false;
    for (let i = 0; i < 12; i++) {
      const frame = await this.recv();
      if (frame.command === ADB_CMD_CNXN) {
        this.options.onStatus?.("CONNECTED");
        return new TextDecoder().decode(frame.payload).replace(/\0+$/, "");
      }
      if (frame.command === ADB_CMD_AUTH && frame.arg0 === ADB_AUTH_TOKEN) {
        this.options.onStatus?.("AWAITING_ADB_RSA_CONFIRMATION");
        if (!signed) {
          signed = true;
          await this.send(ADB_CMD_AUTH, ADB_AUTH_SIGNATURE, 0, await this.options.signToken(frame.payload));
        } else {
          await this.send(ADB_CMD_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, await this.options.getPublicKeyBytes());
        }
      }
    }
    throw new Error("ADB handshake did not return CNXN");
  }

  async runShell(command: string): Promise<string> {
    const localId = 9;
    await this.send(ADB_CMD_OPEN, localId, 0, new TextEncoder().encode(`shell:${command}\0`));
    const decoder = new TextDecoder();
    let out = "";
    let remoteId = 0;
    while (true) {
      const frame = await this.recv();
      if (frame.command === ADB_CMD_OKAY) {
        remoteId = frame.arg0;
      } else if (frame.command === ADB_CMD_WRTE) {
        remoteId = frame.arg0;
        out += decoder.decode(frame.payload, { stream: true });
        await this.send(ADB_CMD_OKAY, localId, remoteId, new Uint8Array(0));
      } else {
        if (remoteId !== 0) {
          try {
            await this.send(ADB_CMD_CLSE, localId, remoteId, new Uint8Array(0));
          } catch {
            // ignore
          }
        }
        break;
      }
    }
    return out;
  }

  async inspect(): Promise<InspectedDeviceProfile> {
    const banner = await this.connect();
    const cmd = [
      "echo DEVICE=$(getprop ro.product.device)",
      "echo MODEL=$(getprop ro.boot.em.model)",
      "echo PROD_MODEL=$(getprop ro.product.model)",
      "echo MANUFACTURER=$(getprop ro.product.manufacturer)",
      "echo BRAND=$(getprop ro.product.brand)",
      "echo MARKET_NAME=$(getprop ro.product.marketname)",
      "echo BOOTLOADER=$(getprop ro.boot.bootloader)",
      "echo RELEASE=$(getprop ro.build.version.release)",
      "echo CSC=$(getprop ro.csc.sales_code)",
      "echo FLASH_LOCKED=$(getprop ro.boot.flash.locked)",
      "echo VERIFIED_BOOT=$(getprop ro.boot.verifiedbootstate)",
      "echo WARRANTY_BIT=$(getprop ro.boot.warranty_bit)",
      "echo AB_UPDATE=$(getprop ro.build.ab_update)",
      "echo CPU_ABI=$(getprop ro.product.cpu.abi)",
      "echo TREBLE=$(getprop ro.treble.enabled)",
      "echo VNDK=$(getprop ro.vndk.version)",
      "echo DYNAMIC_PARTS=$(getprop ro.boot.dynamic_partitions)",
      "echo BOARD_PLATFORM=$(getprop ro.board.platform)",
      "echo LINEAGE=$(getprop ro.lineage.version)",
      "echo CRD=$(getprop ro.crdroid.version)",
      "echo EOS=$(getprop ro.e.version)",
      "echo EVOX=$(getprop ro.evolution.version)",
      "echo DERP=$(getprop ro.derpfest.version)",
      "echo INF=$(getprop ro.infinity.version)",
      "echo AXION=$(getprop ro.axion.version)",
      "echo AOSPA=$(getprop ro.aospa.version)",
      "echo BATTERY=$(dumpsys battery 2>/dev/null | grep -m1 'level:' | tr -dc '0-9')",
      "echo ACCOUNTS=$(dumpsys account 2>/dev/null | grep -Ec 'Account \\{.*type=(com\\.google|com\\.osp\\.app\\.signin)\\}' || echo 0)",
      "echo DEVOWNER=$(dumpsys device_policy 2>/dev/null | grep -c 'Device Owner:' || echo 0)",
    ].join("; ");
    const output = await this.runShell(cmd);
    return parseDeviceInspectionOutput(output, banner);
  }

  async powerOff(): Promise<void> {
    await this.connect();
    try {
      await this.runShell("reboot -p || svc power shutdown");
    } catch {
      // disconnects immediately
    }
  }
}
