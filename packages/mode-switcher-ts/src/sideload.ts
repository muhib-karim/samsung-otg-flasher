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
  model: string;
  bootloaderVersion: string;
  androidRelease: string;
  salesCode: string;
  flashLocked: boolean | null;
  knoxWarrantyBit: number | null;
  batteryPercent: number | null;
  detectedAccountsCount: number;
  hasDeviceOwner: boolean;
  isCustomOs: boolean;
  deviceBanner: string;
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
  const flashLocked = kv["FLASH_LOCKED"] === "1" ? true : kv["FLASH_LOCKED"] === "0" ? false : null;
  const parseIntOrNull = (v?: string): number | null => {
    if (!v) return null;
    const n = Number.parseInt(v, 10);
    return Number.isFinite(n) ? n : null;
  };
  return {
    codename: kv["DEVICE"] || "unknown",
    model,
    bootloaderVersion: kv["BOOTLOADER"] || "",
    androidRelease: kv["RELEASE"] || "",
    salesCode: kv["CSC"] || "",
    flashLocked,
    knoxWarrantyBit: parseIntOrNull(kv["WARRANTY_BIT"]),
    batteryPercent: parseIntOrNull(kv["BATTERY"]),
    detectedAccountsCount: parseIntOrNull(kv["ACCOUNTS"]) ?? 0,
    hasDeviceOwner: (parseIntOrNull(kv["DEVOWNER"]) ?? 0) > 0,
    isCustomOs: Boolean(kv["LINEAGE"] || kv["CRD"] || kv["EOS"]),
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
