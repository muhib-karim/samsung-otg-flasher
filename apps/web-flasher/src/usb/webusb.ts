import type { UsbBulkTransport } from "@universal-android-flasher/loke-protocol";
import { SAMSUNG_DOWNLOAD_MODE_PIDS, SUPPORTED_ANDROID_VIDS, classifySamsungUsbDevice, type SamsungUsbMode, type UsbDescriptorLike } from "@universal-android-flasher/mode-switcher";

export interface ConnectedWebUsbSession {
  device: USBDevice; mode: SamsungUsbMode; transport: UsbBulkTransport;
  productName: string; serialNumber: string; close: () => Promise<void>;
}

const EMPTY_ZLP = new Uint8Array(0);

export class WebUsbBulkTransport implements UsbBulkTransport {
  constructor(private readonly device: USBDevice, private readonly inEp: number, private readonly outEp: number, public readonly requiresControlZlp = false) {}

  async bulkOut(data: Uint8Array, _timeoutMs: number): Promise<number> {
    const payload: BufferSource =
      data.buffer instanceof ArrayBuffer ? (data as Uint8Array<ArrayBuffer>) : new Uint8Array(data);
    const res = await this.device.transferOut(this.outEp, payload);
    if (res.status !== "ok") throw new Error(`WebUSB bulkOut failed: ${res.status}`);
    return res.bytesWritten;
  }

  async sendZlp(): Promise<void> {
    try { await this.device.transferOut(this.outEp, EMPTY_ZLP); } catch { /* best-effort Exynos ZLP */ }
  }

  async bulkIn(length: number, _timeoutMs: number): Promise<Uint8Array> {
    const res = await this.device.transferIn(this.inEp, Math.max(length, 512));
    if (res.status !== "ok" || !res.data) throw new Error(`WebUSB bulkIn failed: ${res.status}`);
    return new Uint8Array(res.data.buffer, res.data.byteOffset, res.data.byteLength);
  }
}

export function extractUsbDescriptor(device: USBDevice): UsbDescriptorLike {
  const cfg = device.configuration ?? device.configurations[0];
  return {
    vendorId: device.vendorId, productId: device.productId, productName: device.productName ?? undefined,
    interfaces: (cfg?.interfaces ?? []).flatMap((iface) =>
      iface.alternates.map((a) => ({ interfaceNumber: iface.interfaceNumber, interfaceClass: a.interfaceClass, interfaceSubclass: a.interfaceSubclass, interfaceProtocol: a.interfaceProtocol })),
    ),
  };
}

export const isWebUsbSupported = (): boolean => typeof navigator !== "undefined" && "usb" in navigator && typeof navigator.usb?.requestDevice === "function";

export const buildUniversalWebUsbFilters = (): USBDeviceFilter[] => [
  ...SUPPORTED_ANDROID_VIDS.map((vendorId) => ({ vendorId })),
  { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x01 },
  { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 },
];

export async function connectSamsungWebUsbDevice(device?: USBDevice): Promise<ConnectedWebUsbSession> {
  if (!device) {
    if (!isWebUsbSupported()) throw new Error("WebUSB is not available in this browser. Open in Chrome, Edge, or Brave on Android/Desktop, or try Demo Mode.");
    device = await navigator.usb.requestDevice({ filters: buildUniversalWebUsbFilters() });
  }
  if (!device.opened) await device.open();
  if (!device.configuration && device.configurations.length > 0) await device.selectConfiguration(device.configurations[0]!.configurationValue);
  const mode = classifySamsungUsbDevice(extractUsbDescriptor(device));
  if (mode.kind === "unknown") throw new Error(`Unsupported USB device VID=0x${device.vendorId.toString(16)} PID=0x${device.productId.toString(16)}`);

  await device.claimInterface(mode.interfaceNumber);
  const iface = device.configuration?.interfaces.find((i) => i.interfaceNumber === mode.interfaceNumber);
  const alt = iface?.alternate ?? iface?.alternates[0];
  const inEp = alt?.endpoints.find((e) => e.direction === "in" && e.type === "bulk");
  const outEp = alt?.endpoints.find((e) => e.direction === "out" && e.type === "bulk");
  if (!inEp || !outEp) {
    await device.releaseInterface(mode.interfaceNumber);
    throw new Error(`Could not locate bulk IN/OUT endpoints on USB interface ${mode.interfaceNumber}`);
  }
  const isGadget = mode.kind === "download_mode" && ((device.productName ?? "").toLowerCase().includes("gadget serial") || SAMSUNG_DOWNLOAD_MODE_PIDS.has(device.productId));
  return {
    device, mode, transport: new WebUsbBulkTransport(device, inEp.endpointNumber, outEp.endpointNumber, isGadget),
    productName: device.productName || "Android USB Device", serialNumber: device.serialNumber || "Unknown",
    close: async () => {
      try { await device.releaseInterface(mode.interfaceNumber); } catch { /* ignore */ }
      try { if (device.opened) await device.close(); } catch { /* ignore */ }
    },
  };
}
