import type { UsbBulkTransport } from "@universal-android-flasher/loke-protocol";
import {
  ADB_CMD_CLSE, ADB_CMD_OKAY, ADB_CMD_OPEN, ADB_CMD_WRTE,
  AdbTransportSession, BufferedUsbReader, type AdbClientOptions,
} from "./adb.js";

export { BufferedUsbReader };

export interface InspectedDeviceProfile {
  codename: string; rawCodename?: string; model: string; manufacturer?: string; brand?: string; marketName?: string;
  bootloaderVersion: string; androidRelease: string; salesCode: string; flashLocked: boolean | null;
  knoxWarrantyBit: number | null; batteryPercent: number | null; detectedAccountsCount: number;
  hasDeviceOwner: boolean; isCustomOs: boolean; isAbDevice?: boolean; cpuArch?: "arm64" | "arm";
  trebleEnabled?: boolean; vndkVersion?: string; dynamicPartitions?: boolean; boardPlatform?: string;
  inspectedViaAdb?: boolean; deviceBanner: string;
}

export type SideloadOutcome = "AWAITING_VISUAL_STATUS_0" | "FAILED";
export interface SideloadResult { outcome: SideloadOutcome; blocksServed: number; bytesServed: number; earlyCloseObserved: boolean; message: string; }

const ENC = new TextEncoder();
const ASCII = new TextDecoder("ascii");

const GETPROP_KEYS: Array<[string, string]> = [
  ["DEVICE", "ro.product.device"], ["MODEL", "ro.boot.em.model"], ["PROD_MODEL", "ro.product.model"],
  ["MANUFACTURER", "ro.product.manufacturer"], ["BRAND", "ro.product.brand"], ["MARKET_NAME", "ro.product.marketname"],
  ["BOOTLOADER", "ro.boot.bootloader"], ["RELEASE", "ro.build.version.release"], ["CSC", "ro.csc.sales_code"],
  ["FLASH_LOCKED", "ro.boot.flash.locked"], ["VERIFIED_BOOT", "ro.boot.verifiedbootstate"], ["WARRANTY_BIT", "ro.boot.warranty_bit"],
  ["AB_UPDATE", "ro.build.ab_update"], ["CPU_ABI", "ro.product.cpu.abi"], ["TREBLE", "ro.treble.enabled"],
  ["VNDK", "ro.vndk.version"], ["DYNAMIC_PARTS", "ro.boot.dynamic_partitions"], ["BOARD_PLATFORM", "ro.board.platform"],
  ["LINEAGE", "ro.lineage.version"], ["CRD", "ro.crdroid.version"], ["EOS", "ro.e.version"], ["EVOX", "ro.evolution.version"],
  ["DERP", "ro.derpfest.version"], ["INF", "ro.infinity.version"], ["AXION", "ro.axion.version"], ["AOSPA", "ro.aospa.version"],
];

export function canonicalizeSamsungCodename(rawDevice: string, model: string): string {
  const dev = rawDevice.trim().toLowerCase();
  const m = model.trim().toUpperCase().replace(/^SM-/, "");
  const beyond: Array<[string, string, string]> = [["beyond2", "G975", "beyond2lte"], ["beyond1", "G973", "beyond1lte"], ["beyond0", "G970", "beyond0lte"]];
  for (const [b, pfx, canon] of beyond) {
    if ((dev === b || dev === `${b}ltexx`) && (m.startsWith(`${pfx}F`) || m.startsWith(`${pfx}N`))) return canon;
  }
  return dev || "unknown";
}

export function parseDeviceInspectionOutput(raw: string, deviceBanner: string): InspectedDeviceProfile {
  const kv: Record<string, string> = {};
  for (const line of raw.split(/\r?\n/)) {
    const eq = line.indexOf("=");
    if (eq > 0) kv[line.slice(0, eq).trim().toUpperCase()] = line.slice(eq + 1).trim();
  }
  const model = kv["MODEL"] || kv["PROD_MODEL"] || "UNKNOWN";
  const vb = kv["VERIFIED_BOOT"]?.toLowerCase();
  const flashLocked = kv["FLASH_LOCKED"] === "1" ? true : kv["FLASH_LOCKED"] === "0" ? false : vb === "orange" ? false : vb === "green" ? true : null;
  const num = (k: string) => { const n = Number.parseInt(kv[k] ?? "", 10); return Number.isFinite(n) ? n : null; };
  const rawDev = (kv["DEVICE"] || "").trim();
  return {
    codename: canonicalizeSamsungCodename(rawDev, model), rawCodename: rawDev, model,
    manufacturer: kv["MANUFACTURER"] || "", brand: kv["BRAND"] || "", marketName: kv["MARKET_NAME"] || "",
    bootloaderVersion: kv["BOOTLOADER"] || "", androidRelease: kv["RELEASE"] || "", salesCode: kv["CSC"] || "",
    flashLocked, knoxWarrantyBit: num("WARRANTY_BIT"), batteryPercent: num("BATTERY"),
    detectedAccountsCount: num("ACCOUNTS") ?? 0, hasDeviceOwner: (num("DEVOWNER") ?? 0) > 0,
    isCustomOs: ["LINEAGE", "CRD", "EOS", "EVOX", "DERP", "INF", "AXION", "AOSPA"].some((k) => Boolean(kv[k])),
    isAbDevice: kv["AB_UPDATE"]?.toLowerCase() === "true",
    cpuArch: (kv["CPU_ABI"] || "").toLowerCase().startsWith("armeabi") ? "arm" : "arm64",
    trebleEnabled: kv["TREBLE"]?.toLowerCase() === "true", vndkVersion: kv["VNDK"] || "",
    dynamicPartitions: kv["DYNAMIC_PARTS"]?.toLowerCase() === "true", boardPlatform: kv["BOARD_PLATFORM"] || "",
    inspectedViaAdb: true, deviceBanner,
  };
}

export class AdbSideloadClient extends AdbTransportSession {
  private readonly commandTimeoutMs: number;
  private readonly blockSize: number;

  constructor(transport: UsbBulkTransport, options: AdbClientOptions & { blockSize?: number; commandTimeoutMs?: number }) {
    super(transport, options, 45000);
    this.commandTimeoutMs = options.commandTimeoutMs ?? 600_000;
    this.blockSize = options.blockSize ?? 65536;
  }

  async sideload(
    fileSize: number,
    readSlice: (offset: number, length: number) => Promise<Uint8Array>,
    onProgress?: (blocksServed: number, highestOffset: number, totalBytes: number) => void,
  ): Promise<SideloadResult> {
    const { peerMaxData } = await this.connect(6);
    const localId = 11;
    await this.send(ADB_CMD_OPEN, localId, 0, ENC.encode(`sideload-host:${fileSize}:${this.blockSize}\0`));
    let remoteId = 0;
    while (remoteId === 0) {
      const f = await this.recv();
      if (f.command === ADB_CMD_OKAY) remoteId = f.arg0;
      else if (f.command === ADB_CMD_CLSE) return { outcome: "FAILED", blocksServed: 0, bytesServed: 0, earlyCloseObserved: false, message: "Recovery rejected sideload-host stream." };
    }
    let blocksServed = 0, bytesServed = 0, highestOffset = 0;
    const maxWrte = Math.max(4096, Math.min(peerMaxData, this.blockSize));
    // Predictive sequential read-ahead cache: prefetches next blocks while minadbd verifies/writes
    const prefetchCache = new Map<number, Promise<Uint8Array>>();
    const totalBlocks = Math.ceil(fileSize / this.blockSize);
    const PREFETCH_DEPTH = 16;
    const queueBlock = (bIdx: number) => {
      if (bIdx < 0 || bIdx >= totalBlocks || prefetchCache.has(bIdx)) return;
      const off = bIdx * this.blockSize;
      const p = readSlice(off, Math.min(this.blockSize, fileSize - off));
      p.catch(() => {}); // Prevent unhandled rejection on early stream close
      prefetchCache.set(bIdx, p);
    };
    const takeBlock = async (bIdx: number): Promise<Uint8Array> => {
      const cached = prefetchCache.get(bIdx);
      prefetchCache.delete(bIdx);
      // Evict stale entries behind random seeks to bound RAM to ~1-2 MB
      if (prefetchCache.size > PREFETCH_DEPTH * 2) {
        for (const k of prefetchCache.keys()) if (k < bIdx || k > bIdx + PREFETCH_DEPTH) prefetchCache.delete(k);
      }
      for (let i = 1; i <= PREFETCH_DEPTH; i++) queueBlock(bIdx + i);
      if (cached) return cached;
      const off = bIdx * this.blockSize;
      return readSlice(off, Math.min(this.blockSize, fileSize - off));
    };
    while (true) {
      const f = await this.recv(this.commandTimeoutMs);
      if (f.command === ADB_CMD_CLSE) {
        const pct = Math.floor((highestOffset * 100) / fileSize);
        const ok = pct >= 45;
        return { outcome: ok ? "AWAITING_VISUAL_STATUS_0" : "FAILED", blocksServed, bytesServed, earlyCloseObserved: ok, message: ok ? `Sideload stream closed at ~${pct}%. Visually confirm 'Install completed with status 0' on target.` : `Sideload stream closed prematurely at ${pct}%.` };
      }
      if (f.command === ADB_CMD_WRTE) {
        await this.send(ADB_CMD_OKAY, localId, remoteId, new Uint8Array(0));
        const tok = ASCII.decode(f.payload).trim();
        if (tok === "DONEDONE") return { outcome: "AWAITING_VISUAL_STATUS_0", blocksServed, bytesServed, earlyCloseObserved: false, message: "Recovery sent DONEDONE. Visually verify 'Install completed with status 0' before rebooting." };
        if (tok === "FAILFAIL" || tok === "FAIL") return { outcome: "FAILED", blocksServed, bytesServed, earlyCloseObserved: false, message: "Recovery reported FAILFAIL." };
        const idx = Number.parseInt(tok, 10);
        if (!Number.isFinite(idx)) throw new Error(`Invalid sideload block token '${tok}'`);
        const offset = idx * this.blockSize;
        const chunk = await takeBlock(idx);
        if (chunk.byteLength <= maxWrte) {
          await this.send(ADB_CMD_WRTE, localId, remoteId, chunk);
          if ((await this.recv(this.commandTimeoutMs)).command === ADB_CMD_CLSE) {
            return { outcome: "AWAITING_VISUAL_STATUS_0", blocksServed, bytesServed, earlyCloseObserved: true, message: "Recovery closed stream during write. Visually confirm 'status 0'." };
          }
        } else {
          for (let p = 0; p < chunk.byteLength; p += maxWrte) {
            await this.send(ADB_CMD_WRTE, localId, remoteId, chunk.subarray(p, Math.min(chunk.byteLength, p + maxWrte)));
            if ((await this.recv(this.commandTimeoutMs)).command === ADB_CMD_CLSE) {
              return { outcome: "AWAITING_VISUAL_STATUS_0", blocksServed, bytesServed, earlyCloseObserved: true, message: "Recovery closed stream during write. Visually confirm 'status 0'." };
            }
          }
        }
        blocksServed++; bytesServed += chunk.byteLength; highestOffset = Math.max(highestOffset, offset + chunk.byteLength);
        onProgress?.(blocksServed, highestOffset, fileSize);
      }
    }
  }
}

export class AdbDeviceInspectorClient extends AdbTransportSession {
  constructor(transport: UsbBulkTransport, options: AdbClientOptions) { super(transport, options, 30_000); }

  async runShell(command: string): Promise<string> {
    const localId = 9;
    await this.send(ADB_CMD_OPEN, localId, 0, ENC.encode(`shell:${command}\0`));
    const dec = new TextDecoder();
    let out = "", remoteId = 0;
    while (true) {
      const f = await this.recv();
      if (f.command === ADB_CMD_OKAY) remoteId = f.arg0;
      else if (f.command === ADB_CMD_WRTE) { remoteId = f.arg0; out += dec.decode(f.payload, { stream: true }); await this.send(ADB_CMD_OKAY, localId, remoteId, new Uint8Array(0)); }
      else { if (remoteId) { try { await this.send(ADB_CMD_CLSE, localId, remoteId, new Uint8Array(0)); } catch { /* ignore */ } } break; }
    }
    return out;
  }

  async inspect(): Promise<InspectedDeviceProfile> {
    const { banner } = await this.connect(12);
    const cmd = [
      ...GETPROP_KEYS.map(([k, p]) => `echo ${k}=$(getprop ${p})`),
      "echo BATTERY=$(dumpsys battery 2>/dev/null | grep -m1 'level:' | tr -dc '0-9')",
      "echo ACCOUNTS=$(dumpsys account 2>/dev/null | grep -Ec 'Account \\{.*type=(com\\.google|com\\.osp\\.app\\.signin)\\}' || echo 0)",
      "echo DEVOWNER=$(dumpsys device_policy 2>/dev/null | grep -c 'Device Owner:' || echo 0)",
    ].join("; ");
    return parseDeviceInspectionOutput(await this.runShell(cmd), banner);
  }

  async powerOff(): Promise<void> {
    await this.connect(12);
    try { await this.runShell("reboot -p || svc power shutdown"); } catch { /* immediate disconnect */ }
  }
}
