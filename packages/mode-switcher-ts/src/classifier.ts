export const SAMSUNG_VID = 0x04e8;

export const SAMSUNG_DOWNLOAD_MODE_PIDS = new Set([0x685d, 0x68c3, 0x6601]);

export interface UsbInterfaceDescriptorLike {
  interfaceNumber: number;
  interfaceClass: number;
  interfaceSubclass: number;
  interfaceProtocol: number;
}

export interface UsbDescriptorLike {
  vendorId: number;
  productId: number;
  interfaces: UsbInterfaceDescriptorLike[];
}

export type SamsungUsbMode =
  | { kind: "adb"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "download_mode"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "cdc_acm"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "unknown"; vid: number; pid: number };

export function classifySamsungUsbDevice(desc: UsbDescriptorLike): SamsungUsbMode {
  if (desc.vendorId !== SAMSUNG_VID) {
    return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
  }

  // Primary check: Android ADB interface (0xFF / 0x42 / 0x01)
  const adbIf = desc.interfaces.find(
    (i) => i.interfaceClass === 0xff && i.interfaceSubclass === 0x42 && i.interfaceProtocol === 0x01,
  );
  if (adbIf) {
    return {
      kind: "adb",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: adbIf.interfaceNumber,
    };
  }

  // Download Mode (Odin/Loke): known PIDs with CDC Data interface (0x0A)
  if (SAMSUNG_DOWNLOAD_MODE_PIDS.has(desc.productId)) {
    const dataIf = desc.interfaces.find((i) => i.interfaceClass === 0x0a);
    return {
      kind: "download_mode",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: dataIf?.interfaceNumber ?? 1,
    };
  }

  // Fallback: Samsung CDC-ACM modem interface (0x02 / 0x02) for AT probe
  const cdcComm = desc.interfaces.find(
    (i) => i.interfaceClass === 0x02 && i.interfaceSubclass === 0x02,
  );
  if (cdcComm) {
    return {
      kind: "cdc_acm",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: cdcComm.interfaceNumber,
    };
  }

  return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
}
