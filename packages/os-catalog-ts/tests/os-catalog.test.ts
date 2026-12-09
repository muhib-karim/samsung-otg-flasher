import { describe, it, expect } from "vitest";
import {
  parseLineageV2,
  parseLineageMicroG,
  parseEosV2,
  parseEvolutionX,
  parseCrDroidOta,
  parsePixelOs,
  parseGrapheneOsChannel,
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

  it("parses LineageOS for microG, Evolution X, crDroid, PixelOS, GrapheneOS & regional vendor/One UI 8 rules", () => {
    const mg = parseLineageMicroG(
      "beyond2lte",
      JSON.stringify([
        { name: "lineage-23.2-20261122-microG-beyond2lte-recovery.img", size: 67633152 },
        { name: "lineage-23.2-20261122-microG-beyond2lte.zip", size: 1269256933 },
      ]),
      {
        "lineage-23.2-20261122-microG-beyond2lte-recovery.img": "a".repeat(64),
        "lineage-23.2-20261122-microG-beyond2lte.zip": "b".repeat(64),
      },
    );
    expect(mg).toHaveLength(1);
    expect(mg[0]?.tier).toBe("TIER_1_VERIFIED");
    expect(mg[0]?.gappsPolicy).toBe("BUILT_IN_MICROG");

    const evox = parseEvolutionX(
      "beyond2lte",
      16,
      JSON.stringify({
        response: [
          {
            currently_maintained: true,
            filename: "EvolutionX-16.0-20260917-beyond2lte-11.11-Official.zip",
            download: "https://cdn.evolution-x.org/beyond2lte/16/EvolutionX-16.0-20260917-beyond2lte-11.11-Official.zip/download",
            sha256: "0cdd",
            size: 3059834400,
            version: "11.11",
            timestamp: 1789624000,
            initial_installation_images: ["recovery"],
          },
        ],
      }),
    );
    expect(evox).toHaveLength(1);
    expect(evox[0]?.gappsPolicy).toBe("INCLUDED_GAPPS");
    expect(evox[0]?.recoveryArtifact?.url).toBe("https://cdn.evolution-x.org/beyond2lte/16/recovery.img");

    const crd = parseCrDroidOta(
      "beyond2lte",
      16,
      JSON.stringify({ response: [{ filename: "crDroidAndroid-16.0-20260426-beyond2lte-v12.9.zip", download: "https://sf/cr.zip", sha256: "abc", size: 1400000000, version: "12.9" }] }),
    );
    expect(crd).toHaveLength(1);
    expect(crd[0]?.gappsPolicy).toBe("OPTIONAL_MINDTHEGAPPS");

    const pos = parsePixelOs(
      "beyond2lte",
      JSON.stringify({ active: false, version: "fourteen", last_updated: "19 October 2024", download_link: "https://sf/pixelos" }),
    );
    expect(pos[0]?.archived).toBe(true);
    expect(pos[0]?.gappsPolicy).toBe("INCLUDED_GAPPS");

    const gph = parseGrapheneOsChannel("shiba", "2026120600 1796535492 shiba stable");
    expect(gph[0]?.gappsPolicy).toBe("SANDBOXED_GPLAY");

    // Regional locks & vendor unlock rules
    expect(resolveDeviceMeta("beyond2q", "SC-04L", "samsung").isLockedCarrierVariant).toBe(true);
    expect(resolveDeviceMeta("beyond2q", "SM-G975J", "samsung").isLockedCarrierVariant).toBe(true);
    expect(resolveDeviceMeta("beyond2qlte", "SM-G9750", "samsung").isChinaHkSnapdragonSamsung).toBe(true);
    expect(resolveDeviceMeta("beyond2qlte", "SM-G9750", "samsung").isLockedCarrierVariant).toBe(false);
    expect(resolveDeviceMeta("marble", "23049PCD8G", "Xiaomi").unlockMethod).toBe("XIAOMI_WAIT_PERIOD");
    expect(resolveDeviceMeta("ai2302", "ASUS_AI2302", "ASUS").unlockMethod).toBe("CARRIER_OR_VENDOR_LOCKED");

    // Samsung One UI 8 (Stock Android 16) lockdown guard
    const oneUi8 = evaluatePreFlightSafety({
      device: {
        codename: "dm3q",
        model: "SM-S918B",
        manufacturer: "samsung",
        bootloaderVersion: "S918BXXU8EYI1",
        androidRelease: "16",
        salesCode: "XSA",
        flashLocked: true,
        knoxWarrantyBit: 0,
        batteryPercent: 85,
        detectedAccountsCount: 0,
        hasDeviceOwner: false,
        isCustomOs: false,
        inspectedViaAdb: true,
        deviceBanner: "device::dm3q",
      },
      selectedOs: { ...evox[0]!, codename: "dm3q" },
      hostBatteryPercent: 80,
      hostFreeStorageGb: 30,
      recoveryVerifiedSha256: true,
      otaZipVerifiedSha256: true,
      visual: { confirmedKgChecking: true, confirmedOemLockOff: true, confirmedFrpLockOff: true, confirmedKnoxAndWipeConsent: true },
    });
    expect(oneUi8.canFlashRecovery).toBe(false);
    expect(oneUi8.blockingReasons.some((r) => r.includes("One UI 8"))).toBe(true);
  });
});
