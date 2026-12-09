import type { UsbBulkTransport } from "@samsung-otg-flasher/loke-protocol";
import {
  SAMSUNG_DOWNLOAD_MODE_PIDS,
  SUPPORTED_ANDROID_VIDS,
  classifySamsungUsbDevice,
  type SamsungUsbMode,
  type UsbDescriptorLike,
} from "@samsung-otg-flasher/mode-switcher";

export interface ConnectedWebUsbSession {
  device: USBDevice;
  mode: SamsungUsbMode;
  transport: UsbBulkTransport;
  productName: string;
  serialNumber: string;
  close: () => Promise<void>;
}

export class WebUsbBulkTransport implements UsbBulkTransport {
  constructor(
    private readonly device: USBDevice,
    private readonly inEndpoint: number,
    private readonly outEndpoint: number,
    public readonly requiresControlZlp = false,
  ) {}

  async bulkOut(data: Uint8Array, _timeoutMs: number): Promise<number> {
    const copy = new Uint8Array(data.byteLength);
    copy.set(data);
    const res = await this.device.transferOut(this.outEndpoint, copy);
    if (res.status !== "ok") {
      throw new Error(`WebUSB bulkOut failed: ${res.status}`);
    }
    return res.bytesWritten;
  }

  async sendZlp(_timeoutMs: number): Promise<void> {
    try {
      await this.device.transferOut(this.outEndpoint, new Uint8Array(0));
    } catch {
      // Best-effort trailing ZLP for Exynos S10 ("Gadget Serial") control commands
    }
  }

  async bulkIn(length: number, _timeoutMs: number): Promise<Uint8Array> {
    const safeLen = Math.max(length, 512);
    const res = await this.device.transferIn(this.inEndpoint, safeLen);
    if (res.status !== "ok" || !res.data) {
      throw new Error(`WebUSB bulkIn failed: ${res.status}`);
    }
    return new Uint8Array(res.data.buffer, res.data.byteOffset, res.data.byteLength);
  }
}

export function extractUsbDescriptor(device: USBDevice): UsbDescriptorLike {
  const config = device.configuration ?? device.configurations[0];
  const interfaces = (config?.interfaces ?? []).flatMap((iface) =>
    iface.alternates.map((alt) => ({
      interfaceNumber: iface.interfaceNumber,
      interfaceClass: alt.interfaceClass,
      interfaceSubclass: alt.interfaceSubclass,
      interfaceProtocol: alt.interfaceProtocol,
    })),
  );
  return {
    vendorId: device.vendorId,
    productId: device.productId,
    interfaces,
    productName: device.productName ?? undefined,
  };
}

export function isWebUsbSupported(): boolean {
  return typeof navigator !== "undefined" && "usb" in navigator && typeof navigator.usb?.requestDevice === "function";
}

export function buildUniversalWebUsbFilters(): USBDeviceFilter[] {
  return [
    ...SUPPORTED_ANDROID_VIDS.map((vendorId) => ({ vendorId })),
    { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x01 }, // Universal Android ADB
    { classCode: 0xff, subclassCode: 0x42, protocolCode: 0x03 }, // Universal Android Fastboot
  ];
}

export async function connectSamsungWebUsbDevice(
  device?: USBDevice,
): Promise<ConnectedWebUsbSession> {
  if (!device) {
    if (!isWebUsbSupported()) {
      throw new Error("WebUSB is not available in this browser. Open in Chrome, Edge, or Brave on Android/Desktop, or try Demo Mode.");
    }
    device = await navigator.usb.requestDevice({
      filters: buildUniversalWebUsbFilters(),
    });
  }

  if (!device.opened) {
    await device.open();
  }
  if (!device.configuration && device.configurations.length > 0) {
    await device.selectConfiguration(device.configurations[0]!.configurationValue);
  }

  const desc = extractUsbDescriptor(device);
  const mode = classifySamsungUsbDevice(desc);
  if (mode.kind === "unknown") {
    throw new Error(
      `Unsupported USB device VID=0x${device.vendorId.toString(16)} PID=0x${device.productId.toString(16)}`,
    );
  }

  await device.claimInterface(mode.interfaceNumber);
  const iface = device.configuration?.interfaces.find((i) => i.interfaceNumber === mode.interfaceNumber);
  const alt = iface?.alternate ?? iface?.alternates[0];
  const inEp = alt?.endpoints.find((e) => e.direction === "in" && e.type === "bulk");
  const outEp = alt?.endpoints.find((e) => e.direction === "out" && e.type === "bulk");

  if (!inEp || !outEp) {
    await device.releaseInterface(mode.interfaceNumber);
    throw new Error(`Could not locate bulk IN/OUT endpoints on USB interface ${mode.interfaceNumber}`);
  }

  const isGadgetSerial =
    mode.kind === "download_mode" &&
    ((device.productName ?? "").toLowerCase().includes("gadget serial") ||
      SAMSUNG_DOWNLOAD_MODE_PIDS.has(device.productId));

  const transport = new WebUsbBulkTransport(
    device,
    inEp.endpointNumber,
    outEp.endpointNumber,
    isGadgetSerial,
  );

  return {
    device,
    mode,
    transport,
    productName: device.productName || "Android USB Device",
    serialNumber: device.serialNumber || "Unknown",
    close: async () => {
      try {
        await device.releaseInterface(mode.interfaceNumber);
      } catch {
        // Ignore if device already disconnected on reboot
      }
      try {
        if (device.opened) await device.close();
      } catch {
        // Ignore
      }
    },
  };
}
