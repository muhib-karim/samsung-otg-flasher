import { describe, it, expect } from "vitest";
import {
  parseLineageV2,
  parseEosV2,
  parseSamsungFotaXml,
  evaluatePreFlightSafety,
  resolveDeviceMeta,
} from "../src/index.js";

describe("Live internet OS catalog parsers & 9-gate safety engine", () => {
  it("parses LineageOS v2, sorts /e/OS Android 15 ahead of Android 13, and parses Samsung FOTA XML", () => {
    const lin = parseLineageV2(
      "beyond2lte",
      JSON.stringify([
        {
          version: "23.2",
          date: "2026-12-05",
          files: [
            { filename: "lineage-23.2-20261205-nightly-beyond2lte-signed.zip", size: 1174840699, sha256: "abc", url: "https://ex/os.zip" },
            { filename: "recovery.img", size: 67633152, sha256: "def", url: "https://ex/recovery.img" },
          ],
        },
      ]),
    );
    expect(lin).toHaveLength(1);
    expect(lin[0]?.androidVersion).toBe(16);

    const eos = parseEosV2(
      "beyond2lte",
      JSON.stringify({
        builds: [
          {
            version: "4.5.1",
            android_version: 13,
            date: "2026-11-20",
            datetime: 1795168572,
            files: [
              { ftype: "OTA", filename: "e-a13.zip", url: "https://ex/a13.zip", size: 1450000000, sha256: "1" },
              { ftype: "recovery", filename: "recovery-a13.img", url: "https://ex/a13.img", size: 67000000, sha256: "2" },
            ],
          },
          {
            version: "4.5.1",
            android_version: 15,
            date: "2026-11-18",
            datetime: 1795035447,
            files: [
              { ftype: "OTA", filename: "e-a15.zip", url: "https://ex/a15.zip", size: 1550000000, sha256: "3" },
              { ftype: "recovery", filename: "recovery-a15.img", url: "https://ex/a15.img", size: 67000000, sha256: "4" },
            ],
          },
        ],
      }),
    );
    expect(eos[0]?.androidVersion).toBe(15);
    expect(eos[1]?.androidVersion).toBe(13);

    const stock = parseSamsungFotaXml(
      "SM-G975F",
      "XSA",
      "<versioninfo><firmware><version><latest o='12'>G975FXXSGHWC1/G975FOXMGHWA3/G975FXXSGHWB3</latest></version></firmware></versioninfo>",
    );
    expect(stock?.modelFilter).toBe("G975F");
    expect(stock?.requiredHostStorageGb).toBe(16);
  });

  it("enforces all 9 safety gates and unlocks only when machine + visual gates pass", () => {
    const os = parseLineageV2(
      "beyond2lte",
      JSON.stringify([
        {
          version: "23.2",
          date: "2026-12-05",
          files: [
            { filename: "lineage-23.2-beyond2lte.zip", size: 1174840699, sha256: "abc", url: "https://ex/os.zip" },
            { filename: "recovery.img", size: 67633152, sha256: "def", url: "https://ex/recovery.img" },
          ],
        },
      ]),
    )[0]!;

    const dev = {
      codename: "beyond2lte",
      model: "SM-G975F",
      bootloaderVersion: "G975FXXSGHWC1",
      androidRelease: "12",
      salesCode: "XSA",
      flashLocked: false,
      knoxWarrantyBit: 0,
      batteryPercent: 80,
      detectedAccountsCount: 0,
      hasDeviceOwner: false,
      isCustomOs: false,
      inspectedViaAdb: true,
      deviceBanner: "device::beyond2lte",
    };

    const needsConsent = evaluatePreFlightSafety({
      device: dev,
      selectedOs: os,
      hostBatteryPercent: 30,
      hostFreeStorageGb: 25,
      recoveryVerifiedSha256: true,
      otaZipVerifiedSha256: true,
      visual: { confirmedKgChecking: false, confirmedOemLockOff: false, confirmedFrpLockOff: false, confirmedKnoxAndWipeConsent: false },
    });
    expect(needsConsent.canFlashRecovery).toBe(false);
    expect(needsConsent.requiresDownloadModeVisualCheck).toBe(false);

    // Passes at 30% host battery with ONLY single erase consent when ADB verified unlocked!
    const green = evaluatePreFlightSafety({
      device: dev,
      selectedOs: os,
      hostBatteryPercent: 30,
      hostFreeStorageGb: 25,
      recoveryVerifiedSha256: true,
      otaZipVerifiedSha256: true,
      visual: { confirmedKgChecking: false, confirmedOemLockOff: false, confirmedFrpLockOff: false, confirmedKnoxAndWipeConsent: true },
    });
    expect(green.canFlashRecovery).toBe(true);
    expect(green.canStartSideload).toBe(true);

    // Universal Fastboot Pixel 8 (`shiba`) resolves cleanly with vendor_boot.img and zero Samsung rules
    const pixelMeta = resolveDeviceMeta("shiba", "Pixel 8", "Google");
    expect(pixelMeta.protocol).toBe("FASTBOOT");
    expect(pixelMeta.displayName).toBe("Google Pixel 8");
    const pixelOs = parseLineageV2(
      "shiba",
      JSON.stringify([{
        version: "23.2",
        date: "2026-12-05",
        files: [
          { filename: "vendor_boot.img", size: 67108864, sha256: "aaa", url: "https://ex/vendor_boot.img" },
          { filename: "lineage-23.2-shiba.zip", size: 1200000000, sha256: "bbb", url: "https://ex/lineage-23.2-shiba.zip" },
        ],
      }]),
    )[0]!;
    expect(pixelOs.recoveryArtifact?.targetPartition).toBe("vendor_boot");
    expect(pixelOs.requiresAndroid12Baseline).toBe(false);
  });
});
