import { beforeAll, describe, it, expect, vi } from "vitest";
import { LokeReadOnlyClient, initFastWasmNode, validateAntiRollback } from "@universal-android-flasher/loke-protocol";
import {
  AdbRebootClient,
  FastbootClient,
  GOOGLE_VID,
  ONEPLUS_VID,
  SAMSUNG_VID,
} from "@universal-android-flasher/mode-switcher";
import {
  WebUsbBulkTransport,
  buildUniversalWebUsbFilters,
  connectSamsungWebUsbDevice,
} from "../src/usb/webusb.js";
import {
  DEMO_S10_PLUS_BUILD,
  DEMO_S10_PLUS_PIT_ENTRIES,
  createDemoAdbTransport,
  createDemoFastbootTransport,
  createDemoLokeTransport,
} from "../src/usb/demo.js";
import { StreamingSha256 } from "../src/usb/opfs.js";

beforeAll(async () => { await initFastWasmNode(); });

describe("Universal WebUSB adapter (Samsung Odin + Fastboot Android)", () => {
  it("exposes universal vendor IDs plus generic ADB & Fastboot interface filters", () => {
    const filters = buildUniversalWebUsbFilters();
    expect(filters.some((f) => f.vendorId === SAMSUNG_VID)).toBe(true);
    expect(filters.some((f) => f.vendorId === GOOGLE_VID)).toBe(true);
    expect(filters.some((f) => f.vendorId === ONEPLUS_VID)).toBe(true);
    expect(filters.some((f) => f.classCode === 0xff && f.subclassCode === 0x42 && f.protocolCode === 0x01)).toBe(true);
    expect(filters.some((f) => f.classCode === 0xff && f.subclassCode === 0x42 && f.protocolCode === 0x03)).toBe(true);
  });

  it("opens, claims interface, and performs bulk transfers on mocked Samsung Download Mode USBDevice", async () => {
    const outPayload = new Uint8Array([0x4f, 0x44, 0x49, 0x4e]);
    const inPayload = new Uint8Array([0x4c, 0x4f, 0x4b, 0x45]);

    const mockDevice = {
      vendorId: SAMSUNG_VID,
      productId: 0x685d,
      productName: "SAMSUNG_Android (Download)",
      serialNumber: "DEMO-SAMSUNG",
      opened: false,
      configuration: {
        configurationValue: 1,
        interfaces: [
          {
            interfaceNumber: 1,
            alternate: {
              interfaceClass: 0x0a,
              interfaceSubclass: 0x00,
              interfaceProtocol: 0x00,
              endpoints: [
                { endpointNumber: 1, direction: "in", type: "bulk" },
                { endpointNumber: 2, direction: "out", type: "bulk" },
              ],
            },
            alternates: [
              {
                interfaceClass: 0x0a,
                interfaceSubclass: 0x00,
                interfaceProtocol: 0x00,
                endpoints: [
                  { endpointNumber: 1, direction: "in", type: "bulk" },
                  { endpointNumber: 2, direction: "out", type: "bulk" },
                ],
              },
            ],
          },
        ],
      },
      configurations: [],
      open: vi.fn(async function (this: { opened: boolean }) { this.opened = true; }),
      close: vi.fn(async function (this: { opened: boolean }) { this.opened = false; }),
      selectConfiguration: vi.fn(async () => {}),
      claimInterface: vi.fn(async () => {}),
      releaseInterface: vi.fn(async () => {}),
      transferOut: vi.fn(async () => ({ status: "ok", bytesWritten: 4 })),
      transferIn: vi.fn(async () => ({
        status: "ok",
        data: new DataView(inPayload.buffer),
      })),
    } as unknown as USBDevice;

    const session = await connectSamsungWebUsbDevice(mockDevice);
    expect(session.mode.kind).toBe("download_mode");
    expect(session.transport).toBeInstanceOf(WebUsbBulkTransport);

    const written = await session.transport.bulkOut(outPayload, 1000);
    expect(written).toBe(4);
    const reply = await session.transport.bulkIn(4, 1000);
    expect(new TextDecoder().decode(reply)).toBe("LOKE");

    await session.close();
    expect(mockDevice.releaseInterface).toHaveBeenCalledWith(1);
  });

  it("opens and classifies a Fastboot Android phone (Google Pixel 8)", async () => {
    const mockPixel = {
      vendorId: GOOGLE_VID,
      productId: 0x4ee0,
      productName: "Android Fastboot",
      serialNumber: "DEMO-PIXEL8",
      opened: false,
      configuration: {
        configurationValue: 1,
        interfaces: [
          {
            interfaceNumber: 0,
            alternate: {
              interfaceClass: 0xff,
              interfaceSubclass: 0x42,
              interfaceProtocol: 0x03,
              endpoints: [
                { endpointNumber: 1, direction: "in", type: "bulk" },
                { endpointNumber: 2, direction: "out", type: "bulk" },
              ],
            },
            alternates: [
              {
                interfaceClass: 0xff,
                interfaceSubclass: 0x42,
                interfaceProtocol: 0x03,
                endpoints: [
                  { endpointNumber: 1, direction: "in", type: "bulk" },
                  { endpointNumber: 2, direction: "out", type: "bulk" },
                ],
              },
            ],
          },
        ],
      },
      configurations: [],
      open: vi.fn(async function (this: { opened: boolean }) { this.opened = true; }),
      close: vi.fn(async function (this: { opened: boolean }) { this.opened = false; }),
      selectConfiguration: vi.fn(async () => {}),
      claimInterface: vi.fn(async () => {}),
      releaseInterface: vi.fn(async () => {}),
      transferOut: vi.fn(async () => ({ status: "ok", bytesWritten: 4 })),
      transferIn: vi.fn(async () => ({ status: "ok", data: new DataView(new Uint8Array(4).buffer) })),
    } as unknown as USBDevice;

    const session = await connectSamsungWebUsbDevice(mockPixel);
    expect(session.mode.kind).toBe("fastboot");
    await session.close();
    expect(mockPixel.releaseInterface).toHaveBeenCalledWith(0);
  });

  it("runs complete Samsung & Pixel Fastboot Demo Mode protocol suites", async () => {
    const adb = new AdbRebootClient(createDemoAdbTransport(), {
      signToken: async () => new Uint8Array(256),
      getPublicKeyBytes: async () => new TextEncoder().encode("DEMO_KEY\0"),
    });
    const rebootRes = await adb.reboot("download");
    expect(rebootRes.status).toBe("REBOOT_SENT");

    const loke = new LokeReadOnlyClient(createDemoLokeTransport());
    await loke.handshake();
    const sess = await loke.beginSession();
    expect(sess.protocolVersion).toBe(3);

    const pit = await loke.dumpPit();
    expect(pit.parsed.entries).toHaveLength(DEMO_S10_PLUS_PIT_ENTRIES.length);
    expect(pit.parsed.entries.some((e) => e.partitionName === "RECOVERY")).toBe(true);
    await loke.endSession(false);

    const safe = validateAntiRollback(DEMO_S10_PLUS_BUILD, "G975FXXSGHWC2");
    expect(safe.safe).toBe(true);
    const blocked = validateAntiRollback(DEMO_S10_PLUS_BUILD, "G975FXXSFHVA1");
    expect(blocked.safe).toBe(false);

    const fb = new FastbootClient(createDemoFastbootTransport(false));
    const before = await fb.inspectDevice();
    expect(before.product).toBe("shiba");
    expect(before.unlocked).toBe(false);
    await fb.flashingUnlock();
    const after = await fb.inspectDevice();
    expect(after.unlocked).toBe(true);
    const flashed = await fb.flashSafePartition("vendor_boot", new Uint8Array(512).fill(0xcd));
    expect(flashed.partition).toBe("vendor_boot");
  });

  it("matches WebCrypto SHA-256 identically in StreamingSha256 across empty, multi-block, and unaligned buffers", async () => {
    const vectors = [
      new Uint8Array(0),
      new TextEncoder().encode("abc"),
      new Uint8Array(150_000).map((_, i) => (i * 29 + 11) & 0xff),
    ];
    for (const vec of vectors) {
      const hasher = new StreamingSha256();
      for (let off = 0; off < vec.byteLength; off += 4099) {
        hasher.update(vec.subarray(off, Math.min(vec.byteLength, off + 4099)));
      }
      const expected = Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new Uint8Array(vec))), (b) => b.toString(16).padStart(2, "0")).join("");
      expect(hasher.digestHex()).toBe(expected);
    }
  });
});
