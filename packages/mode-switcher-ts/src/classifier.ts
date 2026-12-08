export const SAMSUNG_VID = 0x04e8;
export const GOOGLE_VID = 0x18d1;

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
  productName?: string;
}

export type SamsungUsbMode =
  | { kind: "adb"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "recovery_adb"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "download_mode"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "cdc_acm"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "unknown"; vid: number; pid: number };

export function classifySamsungUsbDevice(desc: UsbDescriptorLike): SamsungUsbMode {
  const adbIf = desc.interfaces.find(
    (i) => i.interfaceClass === 0xff && i.interfaceSubclass === 0x42 && i.interfaceProtocol === 0x01,
  );

  // Custom Recovery (LineageOS / /e/OS / crDroid) enumerates under Google VID 0x18D1, PID 0x4EE7
  if (desc.vendorId === GOOGLE_VID) {
    if (adbIf) {
      return {
        kind: "recovery_adb",
        vid: desc.vendorId,
        pid: desc.productId,
        interfaceNumber: adbIf.interfaceNumber,
      };
    }
    return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
  }

  if (desc.vendorId !== SAMSUNG_VID) {
    return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
  }

  if (adbIf) {
    return {
      kind: "adb",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: adbIf.interfaceNumber,
    };
  }

  if (SAMSUNG_DOWNLOAD_MODE_PIDS.has(desc.productId)) {
    const dataIf = desc.interfaces.find((i) => i.interfaceClass === 0x0a);
    return {
      kind: "download_mode",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: dataIf?.interfaceNumber ?? 1,
    };
  }

  // Samsung Stock CDC-ACM AT commands travel over Class 0x0A (CDC Data bulk endpoints)
  const cdcComm = desc.interfaces.find(
    (i) => i.interfaceClass === 0x02 && i.interfaceSubclass === 0x02,
  );
  if (cdcComm) {
    const cdcData = desc.interfaces.find((i) => i.interfaceClass === 0x0a);
    return {
      kind: "cdc_acm",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: (cdcData ?? cdcComm).interfaceNumber,
    };
  }

  return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
}
