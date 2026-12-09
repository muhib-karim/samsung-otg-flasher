import {
  CONTROL_TYPE_END_SESSION,
  CONTROL_TYPE_PIT_FILE,
  CONTROL_TYPE_SESSION,
  HANDSHAKE_EXPECTED,
  HANDSHAKE_REQUEST,
  LOKE_PIT_CHUNK_SIZE,
  PIT_REQ_DUMP,
  PIT_REQ_END_TRANSFER,
  PIT_REQ_PART,
  buildSyntheticPit,
  type PitEntry,
  type UsbBulkTransport,
} from "@samsung-otg-flasher/loke-protocol";
import {
  ADB_CMD_AUTH,
  ADB_CMD_CNXN,
  ADB_CMD_OKAY,
  ADB_CMD_OPEN,
  encodeAdbMessage,
} from "@samsung-otg-flasher/mode-switcher";

export const DEMO_S10_PLUS_BUILD = "G975FXXSGHWC1";

export const DEMO_S10_PLUS_PIT_ENTRIES: PitEntry[] = [
  { binaryType: 0, deviceType: 8, identifier: 1, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 0, blockCount: 2048, partitionName: "BOTA0", flashFilename: "bota0.bin", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 2, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 2048, blockCount: 16384, partitionName: "EFS", flashFilename: "efs.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 10, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 32768, blockCount: 13824, partitionName: "BOOT", flashFilename: "boot.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 11, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 46592, blockCount: 16384, partitionName: "RECOVERY", flashFilename: "recovery.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 12, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 62976, blockCount: 2048, partitionName: "DTBO", flashFilename: "dtbo.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 13, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 65024, blockCount: 128, partitionName: "VBMETA", flashFilename: "vbmeta.img", fotaFilename: "" },
  { binaryType: 1, deviceType: 8, identifier: 14, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 65152, blockCount: 24576, partitionName: "RADIO", flashFilename: "modem.bin", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 18, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 89728, blockCount: 1310720, partitionName: "SYSTEM", flashFilename: "system.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 19, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 1400448, blockCount: 262144, partitionName: "VENDOR", flashFilename: "vendor.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 20, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 1662592, blockCount: 204800, partitionName: "PRODUCT", flashFilename: "product.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 21, attributes: 5, updateAttributes: 1, blockSizeOrOffset: 1867392, blockCount: 131072, partitionName: "ODM", flashFilename: "odm.img", fotaFilename: "" },
  { binaryType: 0, deviceType: 8, identifier: 25, attributes: 5, updateAttributes: 0, blockSizeOrOffset: 1998464, blockCount: 117440512, partitionName: "USERDATA", flashFilename: "userdata.img", fotaFilename: "" },
];

function u32Resp(type: number, value: number): Uint8Array {
  const b = new Uint8Array(8);
  const v = new DataView(b.buffer);
  v.setUint32(0, type >>> 0, true);
  v.setUint32(4, value >>> 0, true);
  return b;
}

export function createDemoAdbTransport(): UsbBulkTransport {
  const queue: Uint8Array[] = [];
  let stage = 0;

  return {
    async bulkOut(data: Uint8Array) {
      if (data.byteLength === 24) {
        const cmd = new DataView(data.buffer, data.byteOffset, data.byteLength).getUint32(0, true);
        if (cmd === ADB_CMD_CNXN && stage === 0) {
          stage = 1;
          const auth = encodeAdbMessage(ADB_CMD_AUTH, 1, 0, new Uint8Array(20).fill(0x5a));
          queue.push(auth.header, auth.payload);
        } else if (cmd === ADB_CMD_AUTH && stage === 1) {
          stage = 2;
          const cnxn = encodeAdbMessage(
            ADB_CMD_CNXN,
            0x01000001,
            262144,
            new TextEncoder().encode("device::ro.product.model=SM-G975F;ro.product.device=beyond2lte\0"),
          );
          queue.push(cnxn.header, cnxn.payload);
        } else if (cmd === ADB_CMD_OPEN) {
          const okay = encodeAdbMessage(ADB_CMD_OKAY, 42, 1, new Uint8Array(0));
          queue.push(okay.header);
        }
      }
      return data.byteLength;
    },
    async bulkIn() {
      const next = queue.shift();
      if (!next) throw new Error("Demo ADB queue exhausted");
      return next;
    },
  };
}

export function createDemoLokeTransport(): UsbBulkTransport {
  const pitBytes = buildSyntheticPit(DEMO_S10_PLUS_PIT_ENTRIES);
  const queue: Uint8Array[] = [];

  return {
    async bulkOut(data: Uint8Array) {
      if (
        data.byteLength === 4 &&
        HANDSHAKE_REQUEST.every((b, idx) => data[idx] === b)
      ) {
        queue.push(new Uint8Array(HANDSHAKE_EXPECTED));
        return 4;
      }

      const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
      const ctrl = view.getUint32(0, true);
      const req = view.getUint32(4, true);

      if (ctrl === CONTROL_TYPE_SESSION) {
        queue.push(u32Resp(CONTROL_TYPE_SESSION, 0x00030000)); // Loke v3
      } else if (ctrl === CONTROL_TYPE_PIT_FILE) {
        if (req === PIT_REQ_DUMP) {
          queue.push(u32Resp(CONTROL_TYPE_PIT_FILE, pitBytes.byteLength));
        } else if (req === PIT_REQ_PART) {
          const partIndex = view.getUint32(8, true);
          const start = partIndex * LOKE_PIT_CHUNK_SIZE;
          queue.push(pitBytes.slice(start, Math.min(start + LOKE_PIT_CHUNK_SIZE, pitBytes.byteLength)));
        } else if (req === PIT_REQ_END_TRANSFER) {
          queue.push(u32Resp(CONTROL_TYPE_PIT_FILE, 0));
        }
      } else if (ctrl === CONTROL_TYPE_END_SESSION) {
        queue.push(u32Resp(CONTROL_TYPE_END_SESSION, 0));
      }
      return data.byteLength;
    },
    async bulkIn() {
      const next = queue.shift();
      if (!next) throw new Error("Demo Loke queue exhausted");
      return next;
    },
  };
}

export function createDemoFastbootTransport(unlocked = true): UsbBulkTransport {
  const enc = new TextEncoder();
  const dec = new TextDecoder();
  const queue: Uint8Array[] = [];
  let isUnlocked = unlocked;

  return {
    async bulkOut(data: Uint8Array) {
      const text = dec.decode(data);
      if (text.startsWith("getvar:")) {
        const key = text.slice("getvar:".length);
        const map: Record<string, string> = {
          product: "OKAYshiba",
          unlocked: isUnlocked ? "OKAYyes" : "OKAYno",
          "current-slot": "OKAYa",
          "max-download-size": "OKAY0x10000000",
          "version-bootloader": "OKAYripcurrent-15.0",
          "is-userspace": "OKAYno",
          serialno: "DEMO-PIXEL8",
        };
        queue.push(enc.encode(map[key] ?? "FAILunknown"));
      } else if (text === "flashing unlock" || text === "oem unlock") {
        isUnlocked = true;
        queue.push(enc.encode("INFOBootloader unlocked (demo)"), enc.encode("OKAY"));
      } else if (text.startsWith("download:")) {
        queue.push(enc.encode(`DATA${text.slice("download:".length)}`));
      } else if (text.startsWith("flash:")) {
        queue.push(enc.encode("INFOWriting recovery image (demo)..."), enc.encode("OKAY"));
      } else if (text.startsWith("reboot")) {
        queue.push(enc.encode("OKAY"));
      } else {
        queue.push(enc.encode("OKAY"));
      }
      return data.byteLength;
    },
    async bulkIn() {
      const next = queue.shift();
      if (!next) throw new Error("Demo Fastboot queue exhausted");
      return next;
    },
  };
}
