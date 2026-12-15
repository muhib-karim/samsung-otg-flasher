import {
  CONTROL_TYPE_END_SESSION, CONTROL_TYPE_PIT_FILE, CONTROL_TYPE_SESSION, HANDSHAKE_EXPECTED, HANDSHAKE_REQUEST,
  LOKE_PIT_CHUNK_SIZE, PIT_REQ_DUMP, PIT_REQ_END_TRANSFER, PIT_REQ_PART, buildSyntheticPit,
  type PitEntry, type UsbBulkTransport,
} from "@universal-android-flasher/loke-protocol";
import { ADB_CMD_AUTH, ADB_CMD_CNXN, ADB_CMD_OKAY, ADB_CMD_OPEN, encodeAdbMessage } from "@universal-android-flasher/mode-switcher";

export const DEMO_S10_PLUS_BUILD = "G975FXXSGHWC1";

export const DEMO_S10_PLUS_PIT_ENTRIES: PitEntry[] = (
  [
    [0, 1, 1, 0, 2048, "BOTA0", "bota0.bin"], [0, 2, 1, 2048, 16384, "EFS", "efs.img"],
    [0, 10, 1, 32768, 13824, "BOOT", "boot.img"], [0, 11, 1, 46592, 16384, "RECOVERY", "recovery.img"],
    [0, 12, 1, 62976, 2048, "DTBO", "dtbo.img"], [0, 13, 1, 65024, 128, "VBMETA", "vbmeta.img"],
    [1, 14, 1, 65152, 24576, "RADIO", "modem.bin"], [0, 18, 1, 89728, 1310720, "SYSTEM", "system.img"],
    [0, 19, 1, 1400448, 262144, "VENDOR", "vendor.img"], [0, 20, 1, 1662592, 204800, "PRODUCT", "product.img"],
    [0, 21, 1, 1867392, 131072, "ODM", "odm.img"], [0, 25, 0, 1998464, 117440512, "USERDATA", "userdata.img"],
  ] as const
).map(([binaryType, identifier, updateAttributes, blockSizeOrOffset, blockCount, partitionName, flashFilename]) => ({
  binaryType, deviceType: 8, identifier, attributes: 5, updateAttributes, blockSizeOrOffset, blockCount, partitionName, flashFilename, fotaFilename: "",
}));

const u32Resp = (type: number, val: number) => {
  const b = new Uint8Array(8), v = new DataView(b.buffer);
  v.setUint32(0, type >>> 0, true); v.setUint32(4, val >>> 0, true); return b;
};

const queuedTransport = (label: string, onOut: (data: Uint8Array, q: Uint8Array[]) => number | void): UsbBulkTransport => {
  const q: Uint8Array[] = [];
  return {
    async bulkOut(data) { return onOut(data, q) ?? data.byteLength; },
    async bulkIn() { const n = q.shift(); if (!n) throw new Error(`Demo ${label} queue exhausted`); return n; },
  };
};

export function createDemoAdbTransport(): UsbBulkTransport {
  let stage = 0;
  return queuedTransport("ADB", (data, q) => {
    if (data.byteLength !== 24) return;
    const cmd = new DataView(data.buffer, data.byteOffset, data.byteLength).getUint32(0, true);
    if (cmd === ADB_CMD_CNXN && stage === 0) { stage = 1; const a = encodeAdbMessage(ADB_CMD_AUTH, 1, 0, new Uint8Array(20).fill(0x5a)); q.push(a.header, a.payload); }
    else if (cmd === ADB_CMD_AUTH && stage === 1) { stage = 2; const c = encodeAdbMessage(ADB_CMD_CNXN, 0x01000001, 262144, new TextEncoder().encode("device::ro.product.model=SM-G975F;ro.product.device=beyond2lte\0")); q.push(c.header, c.payload); }
    else if (cmd === ADB_CMD_OPEN) q.push(encodeAdbMessage(ADB_CMD_OKAY, 42, 1, new Uint8Array(0)).header);
  });
}

export function createDemoLokeTransport(): UsbBulkTransport {
  const pit = buildSyntheticPit(DEMO_S10_PLUS_PIT_ENTRIES);
  return queuedTransport("Loke", (data, q) => {
    if (data.byteLength === 4 && HANDSHAKE_REQUEST.every((b, i) => data[i] === b)) { q.push(new Uint8Array(HANDSHAKE_EXPECTED)); return 4; }
    const v = new DataView(data.buffer, data.byteOffset, data.byteLength), ctrl = v.getUint32(0, true), req = v.getUint32(4, true);
    if (ctrl === CONTROL_TYPE_SESSION) q.push(u32Resp(CONTROL_TYPE_SESSION, 0x00030000));
    else if (ctrl === CONTROL_TYPE_PIT_FILE) {
      if (req === PIT_REQ_DUMP) q.push(u32Resp(CONTROL_TYPE_PIT_FILE, pit.byteLength));
      else if (req === PIT_REQ_PART) { const s = v.getUint32(8, true) * LOKE_PIT_CHUNK_SIZE; q.push(pit.slice(s, Math.min(s + LOKE_PIT_CHUNK_SIZE, pit.byteLength))); }
      else if (req === PIT_REQ_END_TRANSFER) q.push(u32Resp(CONTROL_TYPE_PIT_FILE, 0));
    } else if (ctrl === CONTROL_TYPE_END_SESSION) q.push(u32Resp(CONTROL_TYPE_END_SESSION, 0));
  });
}

export function createDemoFastbootTransport(unlocked = true): UsbBulkTransport {
  const enc = new TextEncoder(), dec = new TextDecoder();
  let isUnlocked = unlocked;
  return queuedTransport("Fastboot", (data, q) => {
    const t = dec.decode(data);
    if (t.startsWith("getvar:")) {
      const map: Record<string, string> = { product: "OKAYshiba", unlocked: isUnlocked ? "OKAYyes" : "OKAYno", "current-slot": "OKAYa", "max-download-size": "OKAY0x10000000", "version-bootloader": "OKAYripcurrent-15.0", "is-userspace": "OKAYno", serialno: "DEMO-PIXEL8" };
      q.push(enc.encode(map[t.slice(7)] ?? "FAILunknown"));
    } else if (t === "flashing unlock" || t === "oem unlock") { isUnlocked = true; q.push(enc.encode("INFOBootloader unlocked (demo)"), enc.encode("OKAY")); }
    else if (t.startsWith("download:")) q.push(enc.encode(`DATA${t.slice(9)}`));
    else if (t.startsWith("flash:")) q.push(enc.encode("INFOWriting recovery image (demo)..."), enc.encode("OKAY"));
    else q.push(enc.encode("OKAY"));
  });
}
