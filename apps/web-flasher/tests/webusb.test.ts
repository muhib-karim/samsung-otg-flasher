import { describe, it, expect, vi } from "vitest";
import { LokeReadOnlyClient, validateAntiRollback } from "@samsung-otg-flasher/loke-protocol";
import { AdbRebootClient, SAMSUNG_VID } from "@samsung-otg-flasher/mode-switcher";
import { WebUsbBulkTransport, connectSamsungWebUsbDevice } from "../src/usb/webusb.js";
import {
  DEMO_S10_PLUS_BUILD,
  DEMO_S10_PLUS_PIT_ENTRIES,
  createDemoAdbTransport,
  createDemoLokeTransport,
} from "../src/usb/demo.js";

describe("WebUSB adapter & Galaxy S10+ Demo Mode", () => {
  it("opens, claims interface, and performs bulk transfers on mocked USBDevice", async () => {
    const outPayload = new Uint8Array([0x4f, 0x44, 0x49, 0x4e]);
    const inPayload = new Uint8Array([0x4c, 0x4f, 0x4b, 0x45]);

    const mockDevice = {
      vendorId: SAMSUNG_VID,
      productId: 0x685d,
      productName: "SAMSUNG_Android (Download)",
      serialNumber: "R58M46D4HFL",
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

  it("runs complete S10+ Demo Mode flow (ADB reboot -> ODIN/LOKE -> 12-entry PIT -> anti-rollback)", async () => {
    const adb = new AdbRebootClient(createDemoAdbTransport(), {
      signToken: async () => new Uint8Array(256),
      getPublicKeyBytes: async () => new TextEncoder().encode("DEMO_KEY\0"),
    });
    const rebootRes = await adb.reboot("download");
    expect(rebootRes.status).toBe("REBOOT_SENT");
    expect(rebootRes.deviceBanner).toContain("SM-G975F");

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
  });
});
