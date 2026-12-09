export const SAMSUNG_VID = 0x04e8;
export const GOOGLE_VID = 0x18d1;
export const ONEPLUS_VID = 0x2a70;
export const MOTOROLA_VID = 0x22b8;
export const XIAOMI_VID = 0x2717;
export const FAIRPHONE_VID = 0x2e17;
export const NOTHING_VID = 0x2b4c;
export const SONY_VID = 0x0fce;
export const ASUS_VID = 0x0b05;
export const LENOVO_VID = 0x17ef;
export const OPPO_VID = 0x22d9;
export const VIVO_VID = 0x2d95;
export const HUAWEI_VID = 0x12d1;
export const LG_VID = 0x1004;
export const HTC_VID = 0x0bb4;
export const ZTE_VID = 0x19d2;
export const FOXCONN_NOKIA_VID = 0x0489;
export const HMD_NOKIA_VID = 0x2e04;
export const TCL_VID = 0x1bbb;
export const SHARP_VID = 0x04dd;
export const KYOCERA_VID = 0x0482;
export const MEIZU_VID = 0x2a45;
export const RAZER_VID = 0x1532;
export const NVIDIA_VID = 0x0955;
export const AMAZON_VID = 0x1949;
export const MEDIATEK_VID = 0x0e8d;
export const QUALCOMM_VID = 0x05c6;
export const UNISOC_VID = 0x1782;
export const INTEL_VID = 0x8087;

export const SUPPORTED_ANDROID_VIDS: readonly number[] = [
  SAMSUNG_VID,
  GOOGLE_VID,
  ONEPLUS_VID,
  MOTOROLA_VID,
  XIAOMI_VID,
  FAIRPHONE_VID,
  NOTHING_VID,
  SONY_VID,
  ASUS_VID,
  LENOVO_VID,
  OPPO_VID,
  VIVO_VID,
  HUAWEI_VID,
  LG_VID,
  HTC_VID,
  ZTE_VID,
  FOXCONN_NOKIA_VID,
  HMD_NOKIA_VID,
  TCL_VID,
  SHARP_VID,
  KYOCERA_VID,
  MEIZU_VID,
  RAZER_VID,
  NVIDIA_VID,
  AMAZON_VID,
  MEDIATEK_VID,
  QUALCOMM_VID,
  UNISOC_VID,
  INTEL_VID,
];

export const SAMSUNG_DOWNLOAD_MODE_PIDS = new Set([0x685d, 0x68c3, 0x6601]);
export const GOOGLE_RECOVERY_PIDS = new Set([0x4ee7, 0xd001]);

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
  | { kind: "fastboot"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "download_mode"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "cdc_acm"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "unknown"; vid: number; pid: number };

export function classifySamsungUsbDevice(desc: UsbDescriptorLike): SamsungUsbMode {
  const fastbootIf = desc.interfaces.find(
    (i) => i.interfaceClass === 0xff && i.interfaceSubclass === 0x42 && i.interfaceProtocol === 0x03,
  );
  if (fastbootIf) {
    return {
      kind: "fastboot",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: fastbootIf.interfaceNumber,
    };
  }

  const adbIf = desc.interfaces.find(
    (i) => i.interfaceClass === 0xff && i.interfaceSubclass === 0x42 && i.interfaceProtocol === 0x01,
  );
  if (adbIf) {
    const pname = (desc.productName ?? "").toLowerCase();
    const isRecovery =
      (desc.vendorId === GOOGLE_VID && GOOGLE_RECOVERY_PIDS.has(desc.productId)) ||
      pname.includes("recovery") ||
      pname.includes("sideload");
    if (isRecovery) {
      return {
        kind: "recovery_adb",
        vid: desc.vendorId,
        pid: desc.productId,
        interfaceNumber: adbIf.interfaceNumber,
      };
    }
    return {
      kind: "adb",
      vid: desc.vendorId,
      pid: desc.productId,
      interfaceNumber: adbIf.interfaceNumber,
    };
  }

  if (desc.vendorId !== SAMSUNG_VID) {
    return { kind: "unknown", vid: desc.vendorId, pid: desc.productId };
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
