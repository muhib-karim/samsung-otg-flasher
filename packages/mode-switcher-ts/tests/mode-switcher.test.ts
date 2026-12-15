import { beforeAll } from "vitest";
import { initFastWasmNode } from "@universal-android-flasher/loke-protocol";
import { describe, it, expect } from "vitest";
import {
  SAMSUNG_VID,
  GOOGLE_VID,
  ONEPLUS_VID,
  SUPPORTED_ANDROID_VIDS,
  classifySamsungUsbDevice,
  canonicalizeSamsungCodename,
  FastbootClient,
  isSparseImage,
  splitToSparseChunks,
  decodeSparseChunks,
  encodeAdbMessage,
  decodeAdbMessage,
  ADB_CMD_CNXN,
  ADB_CMD_AUTH,
  ADB_CMD_OPEN,
  ADB_CMD_OKAY,
  ADB_CMD_WRTE,
  AdbRebootClient,
  AdbSideloadClient,
  parseDeviceInspectionOutput,
  buildAtCommand,
  buildAtRebootDownloadCommand,
  parseAtResponse,
  probeSamsungAtModem,
  type UsbDescriptorLike,
} from "../src/index.js";
import type { UsbBulkTransport } from "@universal-android-flasher/loke-protocol";

beforeAll(async () => { await initFastWasmNode(); });

describe("Samsung USB descriptor classifier", () => {
  it("classifies ADB, Download Mode, CDC-ACM, and unknown devices", () => {
    const adbDev: UsbDescriptorLike = {
      vendorId: SAMSUNG_VID,
      productId: 0x6860,
      interfaces: [{ interfaceNumber: 2, interfaceClass: 0xff, interfaceSubclass: 0x42, interfaceProtocol: 0x01 }],
    };
    expect(classifySamsungUsbDevice(adbDev)).toEqual({
      kind: "adb",
      vid: SAMSUNG_VID,
      pid: 0x6860,
      interfaceNumber: 2,
    });

    const dlDev: UsbDescriptorLike = {
      vendorId: SAMSUNG_VID,
      productId: 0x685d,
      interfaces: [
        { interfaceNumber: 0, interfaceClass: 0x02, interfaceSubclass: 0x02, interfaceProtocol: 0x01 },
        { interfaceNumber: 1, interfaceClass: 0x0a, interfaceSubclass: 0x00, interfaceProtocol: 0x00 },
      ],
    };
    expect(classifySamsungUsbDevice(dlDev)).toEqual({
      kind: "download_mode",
      vid: SAMSUNG_VID,
      pid: 0x685d,
      interfaceNumber: 1,
    });

    const cdcDev: UsbDescriptorLike = {
      vendorId: SAMSUNG_VID,
      productId: 0x6860,
      interfaces: [{ interfaceNumber: 1, interfaceClass: 0x02, interfaceSubclass: 0x02, interfaceProtocol: 0x01 }],
    };
    expect(classifySamsungUsbDevice(cdcDev)).toEqual({
      kind: "cdc_acm",
      vid: SAMSUNG_VID,
      pid: 0x6860,
      interfaceNumber: 1,
    });

    expect(classifySamsungUsbDevice({ vendorId: 0x18d1, productId: 0x4ee7, interfaces: [] }).kind).toBe("unknown");
  });
});

describe("ADB-over-USB packet codec & reboot flow", () => {
  it("encodes and decodes 24-byte ADB headers with checksum and magic", () => {
    const payload = new TextEncoder().encode("reboot:download\0");
    const msg = encodeAdbMessage(ADB_CMD_OPEN, 1, 0, payload);
    expect(msg.header.byteLength).toBe(24);
    const decoded = decodeAdbMessage(msg.header, msg.payload);
    expect(decoded.command).toBe(ADB_CMD_OPEN);
    expect(decoded.arg0).toBe(1);
    expect(decoded.dataLength).toBe(payload.byteLength);
    expect(new TextDecoder().decode(decoded.payload)).toBe("reboot:download\0");
  });

  it("handles AUTH callback and sends OPEN('reboot:download\\0') cleanly", async () => {
    const authToken = new Uint8Array(20).fill(0xaa);
    const authFrame = encodeAdbMessage(ADB_CMD_AUTH, 1, 0, authToken);
    const cnxnFrame = encodeAdbMessage(ADB_CMD_CNXN, 0x01000001, 262144, new TextEncoder().encode("device::SM-G975F\0"));
    const okayFrame = encodeAdbMessage(ADB_CMD_OKAY, 99, 1, new Uint8Array(0));

    const inQueue: Uint8Array[] = [
      authFrame.header,
      authFrame.payload,
      cnxnFrame.header,
      cnxnFrame.payload,
      okayFrame.header,
    ];
    const sentPayloads: string[] = [];

    const transport: UsbBulkTransport = {
      async bulkOut(data) {
        if (data.byteLength !== 24) {
          sentPayloads.push(new TextDecoder().decode(data));
        }
        return data.byteLength;
      },
      async bulkIn() {
        const next = inQueue.shift();
        if (!next) throw new Error("Empty inQueue");
        return next;
      },
    };

    const events: string[] = [];
    const client = new AdbRebootClient(transport, {
      signToken: async () => new Uint8Array(256).fill(0x11),
      getPublicKeyBytes: async () => new TextEncoder().encode("AAAA_TEST_PUBKEY universal-android-flasher\0"),
      onStatus: (s) => events.push(s),
    });

    const result = await client.reboot("download");
    expect(result.status).toBe("REBOOT_SENT");
    expect(result.deviceBanner).toContain("SM-G975F");
    expect(events).toContain("AWAITING_ADB_RSA_CONFIRMATION");
    expect(sentPayloads.some((p) => p.startsWith("reboot:download"))).toBe(true);
  });
});

describe("Samsung CDC-ACM AT probe fallback", () => {
  it("formats AT commands and parses DEVCONINFO + CME ERROR cleanly", async () => {
    expect(new TextDecoder().decode(buildAtCommand("AT+FUS?"))).toBe("AT+FUS?\r\n");
    expect(parseAtResponse("\r\n+CME ERROR: 4\r\n").kind).toBe("AT_COMMAND_REJECTED_CME_ERROR");
    const info = parseAtResponse("\r\n+DEVCONINFO: MN(SM-G975F);VER(G975FXXSGHWC1)\r\nOK\r\n");
    expect(info.kind).toBe("OK");
    expect(info.fields?.MN).toBe("SM-G975F");
    expect(info.fields?.VER).toBe("G975FXXSGHWC1");

    const responses = [
      new TextEncoder().encode("\r\nOK\r\n"),
      new TextEncoder().encode("\r\n+DEVCONINFO: MN(SM-G975F);VER(G975FXXSGHWC1)\r\nOK\r\n"),
      new TextEncoder().encode("\r\n+CME ERROR: 3\r\n"),
    ];
    const transport: UsbBulkTransport = {
      async bulkOut(d) { return d.byteLength; },
      async bulkIn() { return responses.shift()!; },
    };
    const res = await probeSamsungAtModem(transport, true);
    expect(res.model).toBe("SM-G975F");
    expect(res.rebootStatus).toBe("AT_COMMAND_REJECTED_CME_ERROR");
  });

  it("classifies Google 0x18D1 recovery, selects CDC Data 0x0A, parses inspection, and streams sideload-host", async () => {
    expect(new TextDecoder().decode(buildAtRebootDownloadCommand())).toBe("AT+SUDDLMOD=0,0\r");
    expect(
      classifySamsungUsbDevice({
        vendorId: GOOGLE_VID,
        productId: 0x4ee7,
        interfaces: [{ interfaceNumber: 0, interfaceClass: 0xff, interfaceSubclass: 0x42, interfaceProtocol: 0x01 }],
      }).kind,
    ).toBe("recovery_adb");
    expect(
      classifySamsungUsbDevice({
        vendorId: SAMSUNG_VID,
        productId: 0x6860,
        interfaces: [
          { interfaceNumber: 1, interfaceClass: 0x02, interfaceSubclass: 0x02, interfaceProtocol: 0x01 },
          { interfaceNumber: 2, interfaceClass: 0x0a, interfaceSubclass: 0x00, interfaceProtocol: 0x00 },
        ],
      }),
    ).toEqual({ kind: "cdc_acm", vid: SAMSUNG_VID, pid: 0x6860, interfaceNumber: 2 });

    const prof = parseDeviceInspectionOutput("DEVICE=beyond2lte\nMODEL=SM-G975F\nBOOTLOADER=G975FXXSGHWC1\nRELEASE=12\nBATTERY=80\n", "device::");
    expect(prof.codename).toBe("beyond2lte");
    expect(prof.batteryPercent).toBe(80);

    const pkg = new Uint8Array(70_000).fill(0x55);
    const enc = new TextEncoder();
    const cnxn = encodeAdbMessage(ADB_CMD_CNXN, 0x01000001, 32768, enc.encode("sideload::\0"));
    const openOk = encodeAdbMessage(ADB_CMD_OKAY, 42, 11, new Uint8Array(0));
    const req1 = encodeAdbMessage(ADB_CMD_WRTE, 42, 11, enc.encode("00000001"));
    const done = encodeAdbMessage(ADB_CMD_WRTE, 42, 11, enc.encode("DONEDONE"));
    const q: Uint8Array[] = [
      cnxn.header, cnxn.payload,
      openOk.header,
      req1.header, req1.payload,
      openOk.header,
      done.header, done.payload,
    ];
    const sideload = new AdbSideloadClient(
      {
        async bulkOut(d) { return d.byteLength; },
        async bulkIn() { return q.shift()!; },
      },
      {
        signToken: async () => new Uint8Array(256),
        getPublicKeyBytes: async () => enc.encode("PUB\0"),
      },
    );
    const out = await sideload.sideload(pkg.byteLength, async (o, l) => pkg.subarray(o, o + l));
    expect(out.outcome).toBe("AWAITING_VISUAL_STATUS_0");
    expect(out.blocksServed).toBe(1);
    expect(out.bytesServed).toBe(70_000 - 65536);
  });
});

describe("Universal multi-vendor Fastboot & codename canonicalization", () => {
  it("classifies Fastboot and ADB across non-Samsung Android vendors", () => {
    expect(SUPPORTED_ANDROID_VIDS).toContain(GOOGLE_VID);
    expect(SUPPORTED_ANDROID_VIDS).toContain(ONEPLUS_VID);
    expect(
      classifySamsungUsbDevice({
        vendorId: GOOGLE_VID,
        productId: 0x4ee0,
        interfaces: [{ interfaceNumber: 0, interfaceClass: 0xff, interfaceSubclass: 0x42, interfaceProtocol: 0x03 }],
      }),
    ).toEqual({ kind: "fastboot", vid: GOOGLE_VID, pid: 0x4ee0, interfaceNumber: 0 });

    expect(
      classifySamsungUsbDevice({
        vendorId: ONEPLUS_VID,
        productId: 0x9011,
        interfaces: [{ interfaceNumber: 1, interfaceClass: 0xff, interfaceSubclass: 0x42, interfaceProtocol: 0x01 }],
      }),
    ).toEqual({ kind: "adb", vid: ONEPLUS_VID, pid: 0x9011, interfaceNumber: 1 });

    expect(canonicalizeSamsungCodename("beyond2", "SM-G975F")).toBe("beyond2lte");
    expect(canonicalizeSamsungCodename("beyond2q", "SM-G975U")).toBe("beyond2q");
    expect(canonicalizeSamsungCodename("shiba", "Pixel 8")).toBe("shiba");
  });

  it("inspects Fastboot vars, flashes allowlisted recovery, and blocks critical bootloader partition", async () => {
    const enc = new TextEncoder();
    const dec = new TextDecoder();
    const queue: Uint8Array[] = [];
    const sentCmds: string[] = [];

    const transport: UsbBulkTransport = {
      async bulkOut(data) {
        const text = dec.decode(data);
        if (text.startsWith("getvar:")) {
          sentCmds.push(text);
          const v = text.slice("getvar:".length);
          const replies: Record<string, string> = {
            product: "OKAYshiba",
            unlocked: "OKAYyes",
            "current-slot": "OKAYa",
            "max-download-size": "OKAY0x10000000",
            "version-bootloader": "OKAYripcurrent-14.1",
            "is-userspace": "OKAYno",
            serialno: "PIXEL8DEMO",
          };
          queue.push(enc.encode(replies[v] ?? "FAILunknown"));
        } else if (text.startsWith("download:")) {
          sentCmds.push(text);
          queue.push(enc.encode(`DATA${text.slice("download:".length)}`));
        } else if (text.startsWith("flash:")) {
          sentCmds.push(text);
          queue.push(enc.encode("INFOWriting vendor_boot..."), enc.encode("OKAY"));
        } else if (text === "flashing unlock") {
          sentCmds.push(text);
          queue.push(enc.encode("OKAY"));
        } else {
          // Raw image payload upload finished
          queue.push(enc.encode("OKAY"));
        }
        return data.byteLength;
      },
      async bulkIn() {
        const next = queue.shift();
        if (!next) throw new Error("Fastboot mock queue empty");
        return next;
      },
    };

    const infos: string[] = [];
    const fb = new FastbootClient(transport, (m) => infos.push(m));
    const info = await fb.inspectDevice();
    expect(info.product).toBe("shiba");
    expect(info.unlocked).toBe(true);
    expect(info.currentSlot).toBe("a");

    await expect(fb.flashSafePartition("bootloader", new Uint8Array([1, 2, 3, 4]))).rejects.toThrow(/critical/i);
    await expect(fb.flashSafePartition("userdata", new Uint8Array([1, 2, 3, 4]))).rejects.toThrow(/allowlist/i);

    const img = new Uint8Array(1024).fill(0xab);
    const report = await fb.flashSafePartition("vendor_boot", img);
    expect(report.partition).toBe("vendor_boot");
    expect(report.bytesWritten).toBe(1024);
    expect(report.dryRun).toBe(false);
    expect(infos).toContain("Writing vendor_boot...");
    expect(sentCmds).toContain("flash:vendor_boot");
  });

  it("encodes, splits, and round-trip decodes Android Sparse images (0xED26FF3A) and auto-resparse flashes oversized Fastboot partitions", async () => {
    // 160 KB image with large zero regions + non-4K tail -> split under 32 KB maxChunkBytes
    const raw = new Uint8Array(160 * 1024 + 137);
    for (let i = 0; i < 12 * 1024; i++) raw[i] = (i * 31 + 7) & 0xff;
    // Middle 120 KB is pure zeros (compresses via CHUNK_TYPE_FILL)
    for (let i = 132 * 1024; i < raw.byteLength; i++) raw[i] = (i * 17 + 3) & 0xff;

    const chunks = splitToSparseChunks(raw, 32 * 1024);
    expect(chunks.length).toBeGreaterThanOrEqual(2);
    for (const c of chunks) {
      expect(isSparseImage(c)).toBe(true);
      expect(c.byteLength).toBeLessThanOrEqual(32 * 1024);
    }
    const totalWire = chunks.reduce((a, b) => a + b.byteLength, 0);
    expect(totalWire).toBeLessThan(raw.byteLength / 2); // >2x compression from zero runs!

    const decoded = decodeSparseChunks(chunks);
    expect(decoded.subarray(0, raw.byteLength)).toEqual(raw);

    // Verify FastbootClient auto-resparse sends multiple download + flash commands
    const enc = new TextEncoder(), dec = new TextDecoder();
    const queue: Uint8Array[] = [];
    let flashCount = 0;
    const fb = new FastbootClient({
      async bulkOut(data) {
        const text = data.byteLength <= 64 ? dec.decode(data) : "";
        if (text.startsWith("download:")) queue.push(enc.encode(`DATA${text.slice(9)}`));
        else if (text.startsWith("flash:")) { flashCount++; queue.push(enc.encode("OKAY")); }
        else queue.push(enc.encode("OKAY"));
        return data.byteLength;
      },
      async bulkIn() { return queue.shift() ?? enc.encode("OKAY"); },
    });
    const rep = await fb.flashSafePartition("vendor_boot", raw, null, false, undefined, false, 32 * 1024);
    expect(rep.bytesWritten).toBe(raw.byteLength);
    expect(flashCount).toBe(chunks.length);
  });
});
