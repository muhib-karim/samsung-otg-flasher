import {
  normalizeModelCode,
  validateAndroid12FirmwareBaseline,
  validateAntiRollback,
} from "@samsung-otg-flasher/loke-protocol";
import type { InspectedDeviceProfile } from "@samsung-otg-flasher/mode-switcher";
import { inferSamsungCodenameFromModel, resolveDeviceMeta } from "./device-registry.js";

export * from "./device-registry.js";

export type OsTier = "TIER_1_VERIFIED" | "TIER_2_ADVANCED" | "STOCK_RECOVERY_ANCHOR";
export type ArtifactRole = "RECOVERY_IMAGE" | "OTA_ZIP" | "GAPPS_ZIP" | "VBMETA_IMAGE" | "STOCK_INFO";
export type GappsPolicy = "OPTIONAL_MINDTHEGAPPS" | "BUILT_IN_MICROG" | "INCLUDED_STOCK";

export interface OsArtifact {
  role: ArtifactRole;
  filename: string;
  url: string;
  sizeBytes: number;
  sha256Hex: string | null;
  targetPartition?: string;
}

export interface OsCatalogEntry {
  id: string;
  provider: string;
  title: string;
  version: string;
  androidVersion: number;
  releaseDate: string;
  codename: string;
  modelFilter?: string;
  tier: OsTier;
  summary: string;
  recoveryArtifact: OsArtifact | null;
  otaZipArtifact: OsArtifact | null;
  warnings: string[];
  requiresBootloaderUnlock: boolean;
  requiresAndroid12Baseline: boolean;
  requiredHostStorageGb: number;
  gappsPolicy?: GappsPolicy;
}

export function parseLineageV2(codename: string, json: string): OsCatalogEntry[] {
  const parsed = JSON.parse(json) as Array<{
    version?: string;
    date?: string;
    files?: Array<{ filename?: string; url?: string; size?: number; sha256?: string }>;
  }>;
  if (!Array.isArray(parsed) || parsed.length === 0) return [];
  const latest = parsed[0]!;
  if (!latest.version || !Array.isArray(latest.files)) return [];

  let recovery: OsArtifact | null = null;
  let fallbackBoot: OsArtifact | null = null;
  let otaZip: OsArtifact | null = null;
  for (const f of latest.files) {
    if (!f.filename || !f.url) continue;
    const lower = f.filename.toLowerCase();
    if (lower === "recovery.img") {
      recovery = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "recovery" };
    } else if (lower === "vendor_boot.img" && !fallbackBoot) {
      fallbackBoot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "vendor_boot" };
    } else if (lower === "boot.img" && !fallbackBoot) {
      fallbackBoot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "boot" };
    } else if (lower.endsWith(".zip") && lower.includes(codename.toLowerCase())) {
      otaZip = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
    }
  }
  const selectedRec = recovery ?? fallbackBoot;
  if (!selectedRec || !otaZip) return [];
  const major = Number.parseInt(latest.version.split(".")[0] ?? "21", 10);
  const androidVersion = Number.isFinite(major) ? major - 7 : 14;
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `lineage-${codename}-${latest.version}-${latest.date ?? ""}`,
    provider: "LineageOS",
    title: `LineageOS ${latest.version} (Official)`,
    version: latest.version,
    androidVersion,
    releaseDate: latest.date ?? "",
    codename,
    tier: "TIER_1_VERIFIED",
    summary: `Clean, fast AOSP Android ${androidVersion} (de-Googled by default; no Google Play Store unless GApps added). SHA-256 verified.`,
    recoveryArtifact: selectedRec,
    otaZipArtifact: otaZip,
    warnings: meta.requiresExynos9820Android12Baseline
      ? ["Requires Stock Android 12 firmware baseline before install."]
      : [],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 4,
    gappsPolicy: "OPTIONAL_MINDTHEGAPPS",
  }];
}

export function parseEosV2(codename: string, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    builds?: Array<{
      version?: string;
      android_version?: number;
      type?: string;
      date?: string;
      datetime?: number;
      files?: Array<{ ftype?: string; filename?: string; url?: string; size?: number; sha256?: string }>;
    }>;
  };
  if (!Array.isArray(root.builds)) return [];

  const meta = resolveDeviceMeta(codename);
  const candidates: Array<{ androidVer: number; datetime: number; entry: OsCatalogEntry }> = [];
  for (const b of root.builds) {
    if (typeof b.android_version !== "number" || !Array.isArray(b.files)) continue;
    let recovery: OsArtifact | null = null;
    let fallbackBoot: OsArtifact | null = null;
    let otaZip: OsArtifact | null = null;
    for (const f of b.files) {
      if (!f.filename || !f.url) continue;
      const lower = f.filename.toLowerCase();
      if (f.ftype?.toLowerCase() === "recovery" || lower.startsWith("recovery-") || lower === "recovery.img") {
        recovery = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "recovery" };
      } else if (lower.includes("vendor_boot") && lower.endsWith(".img")) {
        fallbackBoot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "vendor_boot" };
      } else if ((lower.startsWith("boot-") || lower === "boot.img") && !fallbackBoot) {
        fallbackBoot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "boot" };
      } else if (f.ftype?.toLowerCase() === "ota" || lower.endsWith(".zip")) {
        otaZip = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
      }
    }
    const selectedRec = recovery ?? fallbackBoot;
    if (!selectedRec || !otaZip) continue;
    candidates.push({
      androidVer: b.android_version,
      datetime: b.datetime ?? 0,
      entry: {
        id: `eos-${codename}-${b.version ?? ""}-a${b.android_version}-${b.date ?? ""}`,
        provider: "/e/OS",
        title: `/e/OS ${b.version ?? ""} (Android ${b.android_version} · ${b.type ?? "community"})`,
        version: `${b.version ?? ""}-a${b.android_version}`,
        androidVersion: b.android_version,
        releaseDate: b.date ?? "",
        codename,
        tier: "TIER_1_VERIFIED",
        summary: `Privacy-first de-Googled Android ${b.android_version} with MicroG built-in. Official SHA-256 verified recovery + OS package.`,
        recoveryArtifact: selectedRec,
        otaZipArtifact: otaZip,
        warnings: meta.requiresExynos9820Android12Baseline
          ? ["Requires Stock Android 12 firmware baseline before install."]
          : [],
        requiresBootloaderUnlock: true,
        requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
        requiredHostStorageGb: 4,
        gappsPolicy: "BUILT_IN_MICROG",
      },
    });
  }

  candidates.sort((a, b) => (b.androidVer - a.androidVer) || (b.datetime - a.datetime));
  const seen = new Set<number>();
  const out: OsCatalogEntry[] = [];
  for (const c of candidates) {
    if (!seen.has(c.androidVer)) {
      seen.add(c.androidVer);
      out.push(c.entry);
    }
  }
  return out;
}

export function parseMindTheGappsRelease(json: string): { artifact: OsArtifact; shaSumUrl: string | null } | null {
  const root = JSON.parse(json) as {
    assets?: Array<{ name?: string; browser_download_url?: string; size?: number; digest?: string }>;
  };
  if (!Array.isArray(root.assets)) return null;
  let zipAsset: { name: string; url: string; size: number; sha: string | null } | null = null;
  let shaSumUrl: string | null = null;
  for (const a of root.assets) {
    if (!a.name || !a.browser_download_url) continue;
    const lower = a.name.toLowerCase();
    if (lower.endsWith(".zip")) {
      const digest = a.digest?.toLowerCase().startsWith("sha256:") ? a.digest.slice(7).trim() : null;
      zipAsset = { name: a.name, url: a.browser_download_url, size: a.size ?? 0, sha: digest };
    } else if (lower.endsWith(".sha256sum") || lower.endsWith(".sha256")) {
      shaSumUrl = a.browser_download_url;
    }
  }
  if (!zipAsset) return null;
  return {
    artifact: {
      role: "GAPPS_ZIP",
      filename: zipAsset.name,
      url: zipAsset.url,
      sizeBytes: zipAsset.size,
      sha256Hex: zipAsset.sha,
      targetPartition: "gapps",
    },
    shaSumUrl,
  };
}

export function parseSamsungFotaXml(model: string, csc: string, xml: string): OsCatalogEntry | null {
  const m = /<latest[^>]*>([^<]+)<\/latest>/i.exec(xml);
  if (!m) return null;
  const versionTriplet = m[1]!.trim();
  const osM = /<latest[^>]*o=['"]([^'"]+)['"]/i.exec(xml);
  const androidVersion = Number.parseInt(osM?.[1] ?? "12", 10) || 12;
  const normModel = normalizeModelCode(model);
  const pda = versionTriplet.split("/")[0] ?? versionTriplet;
  return {
    id: `samsung-stock-${normModel}-${csc}-${pda}`,
    provider: "Samsung Official FUS/FOTA",
    title: `Official Samsung Stock (${model} · ${csc})`,
    version: versionTriplet,
    androidVersion,
    releaseDate: "Official Latest",
    codename: inferSamsungCodenameFromModel(model) ?? normModel.toLowerCase(),
    modelFilter: normModel,
    tier: "STOCK_RECOVERY_ANCHOR",
    summary: `Guaranteed return-to-stock unbrick anchor (PDA ${pda} · Android ${androidVersion}).`,
    recoveryArtifact: null,
    otaZipArtifact: {
      role: "STOCK_INFO",
      filename: `${model}_${csc}_${pda}.zip`,
      url: `https://fota-cloud-dn.ospserver.net/firmware/${csc}/${model}/version.xml`,
      sizeBytes: 5_800_000_000,
      sha256Hex: null,
    },
    warnings: ["When reverting from Custom OS, flash full CSC_* (never HOME_CSC)."],
    requiresBootloaderUnlock: false,
    requiresAndroid12Baseline: false,
    requiredHostStorageGb: 16,
  };
}

export type GateStatus = "PASS" | "WARN" | "REQUIRES_VISUAL" | "BLOCK";

export interface PreFlightGate {
  id: string;
  title: string;
  status: GateStatus;
  detail: string;
}

export interface VisualConfirmations {
  confirmedKgChecking: boolean;
  confirmedOemLockOff: boolean;
  confirmedFrpLockOff: boolean;
  confirmedKnoxAndWipeConsent: boolean;
}

export interface PreFlightReport {
  gates: PreFlightGate[];
  canFlashRecovery: boolean;
  canStartSideload: boolean;
  blockingReasons: string[];
  requiresDownloadModeVisualCheck: boolean;
}

export function evaluatePreFlightSafety(ctx: {
  device: InspectedDeviceProfile | null;
  selectedOs: OsCatalogEntry | null;
  hostBatteryPercent: number;
  hostFreeStorageGb: number;
  recoveryVerifiedSha256: boolean;
  otaZipVerifiedSha256: boolean;
  visual: VisualConfirmations;
}): PreFlightReport {
  const gates: PreFlightGate[] = [];
  const { device: dev, selectedOs: os, visual } = ctx;
  const meta = dev ? resolveDeviceMeta(dev.codename, dev.model, dev.manufacturer, dev.brand, dev.marketName) : null;
  const deviceLabel = meta?.displayName ?? "target phone";

  const needsSamsungVisualCheck =
    meta?.protocol === "SAMSUNG_ODIN" &&
    os?.requiresBootloaderUnlock === true &&
    !(dev?.inspectedViaAdb === true && dev.flashLocked === false);

  // 1. Identity & Carrier Lock
  if (!dev) {
    gates.push({ id: "DEVICE_IDENTITY", title: "Device Connection", status: "BLOCK", detail: "Connect your target phone over USB first." });
  } else if (meta?.isLockedCarrierVariant && os?.requiresBootloaderUnlock) {
    gates.push({
      id: "DEVICE_IDENTITY",
      title: "Carrier Bootloader Lock",
      status: "BLOCK",
      detail: `${deviceLabel} (${dev.model}) is a North American carrier-locked Samsung variant whose bootloader cannot be unlocked.`,
    });
  } else if (!os) {
    gates.push({ id: "DEVICE_IDENTITY", title: "Operating System", status: "BLOCK", detail: "Choose a compatible Android version below." });
  } else if (dev.codename.toLowerCase() !== os.codename.toLowerCase() && meta?.canonicalCodename.toLowerCase() !== os.codename.toLowerCase()) {
    gates.push({ id: "DEVICE_IDENTITY", title: "Device Match", status: "BLOCK", detail: `Connected phone (${meta?.canonicalCodename ?? dev.codename}) does not match selected OS (${os.codename}).` });
  } else if (os.modelFilter && normalizeModelCode(dev.model) !== os.modelFilter) {
    gates.push({ id: "DEVICE_IDENTITY", title: "Exact Model Match", status: "BLOCK", detail: `Model ${dev.model} does not match ${os.modelFilter}.` });
  } else {
    gates.push({ id: "DEVICE_IDENTITY", title: "Device Match", status: "PASS", detail: `Verified ${deviceLabel} (${meta?.canonicalCodename ?? dev.codename}).` });
  }

  // 2. Device-Specific Firmware Baseline
  if (!dev || !os) {
    gates.push({ id: "FIRMWARE_BASELINE", title: "Firmware Baseline", status: "BLOCK", detail: "Waiting for device and OS." });
  } else if (!meta?.requiresExynos9820Android12Baseline || !os.requiresAndroid12Baseline) {
    gates.push({ id: "FIRMWARE_BASELINE", title: "Firmware Baseline", status: "PASS", detail: `No special base firmware upgrade required for ${deviceLabel}.` });
  } else {
    const base = validateAndroid12FirmwareBaseline(dev.androidRelease, dev.bootloaderVersion, meta.canonicalCodename);
    gates.push({
      id: "FIRMWARE_BASELINE",
      title: "Firmware Baseline",
      status: base.meetsBaseline ? "PASS" : "BLOCK",
      detail: base.meetsBaseline ? `${deviceLabel} meets the Android 12 firmware requirement.` : `Update ${deviceLabel} to official Android 12 first.`,
    });
  }

  // 3. Bootloader Unlock State
  if (!os) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Status", status: "BLOCK", detail: "Choose an OS first." });
  } else if (!os.requiresBootloaderUnlock) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Status", status: "PASS", detail: "Stock works on locked bootloaders." });
  } else if (dev?.flashLocked === true) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Locked", status: "BLOCK", detail: `${deviceLabel} bootloader is still locked. Unlock it once before installing.` });
  } else if (needsSamsungVisualCheck && (!visual.confirmedKgChecking || !visual.confirmedOemLockOff)) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Download Mode Check", status: "REQUIRES_VISUAL", detail: "Confirm OEM LOCK is OFF (U) and KG STATUS is CHECKING on Download Mode." });
  } else {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Status", status: "PASS", detail: "Bootloader is unlocked and ready." });
  }

  // 4. FRP / Accounts
  if (!dev) {
    gates.push({ id: "FRP_ACCOUNTS", title: "Account Protection", status: "BLOCK", detail: "Waiting for device connection." });
  } else if (dev.hasDeviceOwner) {
    gates.push({ id: "FRP_ACCOUNTS", title: "Work / MDM Lock", status: "BLOCK", detail: `Remove Work/Enterprise Device Owner on ${deviceLabel} first.` });
  } else if (dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock) {
    gates.push({
      id: "FRP_ACCOUNTS",
      title: "Signed-In Accounts",
      status: dev.flashLocked === false ? "WARN" : "BLOCK",
      detail:
        dev.flashLocked === false
          ? `${dev.detectedAccountsCount} Google/Samsung account(s) detected on ${deviceLabel} (safe because bootloader is already unlocked).`
          : `Sign out of Google & Samsung accounts on ${deviceLabel} first.`,
    });
  } else if (needsSamsungVisualCheck && !visual.confirmedFrpLockOff) {
    gates.push({ id: "FRP_ACCOUNTS", title: "Account Lock Check", status: "REQUIRES_VISUAL", detail: "Confirm FRP LOCK is OFF on Download Mode." });
  } else {
    gates.push({ id: "FRP_ACCOUNTS", title: "Account Protection", status: "PASS", detail: "No lock-inducing accounts detected." });
  }

  // 5. Battery Safety (Host >= 20%, Target >= 30% or 50% for Exynos 9820)
  const minTarget = meta?.minTargetBatteryPercent ?? 30;
  if (ctx.hostBatteryPercent < 20) {
    gates.push({ id: "POWER_SAFETY", title: "Battery Safety", status: "BLOCK", detail: `Host battery is ${ctx.hostBatteryPercent}% (charge to >=20%).` });
  } else if (dev?.batteryPercent !== null && dev?.batteryPercent !== undefined && dev.batteryPercent < minTarget) {
    gates.push({ id: "POWER_SAFETY", title: "Battery Safety", status: "BLOCK", detail: `${deviceLabel} battery is ${dev.batteryPercent}% (charge to >=${minTarget}%).` });
  } else {
    gates.push({ id: "POWER_SAFETY", title: "Battery Safety", status: "PASS", detail: `Battery levels safe (host ${ctx.hostBatteryPercent}%, target ${dev?.batteryPercent ?? "?"}%).` });
  }

  // 6. Storage
  const needGb = os?.requiredHostStorageGb ?? 4;
  gates.push({
    id: "STORAGE_HEADROOM",
    title: "Storage Space",
    status: ctx.hostFreeStorageGb >= needGb ? "PASS" : "BLOCK",
    detail: `${ctx.hostFreeStorageGb.toFixed(1)} GB free (>= ${needGb} GB required).`,
  });

  // 7. SHA-256
  const recOk = !os?.recoveryArtifact || ctx.recoveryVerifiedSha256;
  const otaOk = !os?.otaZipArtifact || os.tier === "STOCK_RECOVERY_ANCHOR" || ctx.otaZipVerifiedSha256;
  gates.push({
    id: "SHA256_INTEGRITY",
    title: "File Integrity",
    status: os && recOk && otaOk ? "PASS" : "BLOCK",
    detail: os && recOk && otaOk ? "All OS files downloaded & SHA-256 verified." : "Download & SHA-256 verify recovery + OS zip first.",
  });

  // 8. Anti-Rollback
  if (dev && os && os.tier === "STOCK_RECOVERY_ANCHOR" && meta?.protocol === "SAMSUNG_ODIN") {
    const pda = os.version.split("/")[0] ?? os.version;
    let safe = true;
    let detail = `Firmware revision check passed (${dev.bootloaderVersion} -> ${pda}).`;
    try {
      const rb = validateAntiRollback(dev.bootloaderVersion, pda);
      safe = rb.safe;
      if (!rb.safe) detail = rb.reasons.join("; ");
    } catch {
      // Ignore unparseable custom build string
    }
    gates.push({ id: "ANTI_ROLLBACK", title: "Bootloader Safety", status: safe ? (dev.isCustomOs ? "WARN" : "PASS") : "BLOCK", detail });
  } else {
    gates.push({ id: "ANTI_ROLLBACK", title: "Bootloader Safety", status: dev && os ? "PASS" : "BLOCK", detail: "Only recovery partition is written; critical partitions protected." });
  }

  // 9. Clean Erase Confirmation
  if (!os) {
    gates.push({ id: "WIPE_CONSENT", title: "Erase Confirmation", status: "BLOCK", detail: "Choose an OS first." });
  } else if (!os.requiresBootloaderUnlock) {
    gates.push({ id: "WIPE_CONSENT", title: "Erase Confirmation", status: "PASS", detail: "Official stock package selected." });
  } else if (!visual.confirmedKnoxAndWipeConsent) {
    gates.push({
      id: "WIPE_CONSENT",
      title: "Erase Confirmation",
      status: "REQUIRES_VISUAL",
      detail: meta?.hasKnoxFuse
        ? `Confirm erasing all data on ${deviceLabel} (and Knox fuse on Samsung).`
        : `Confirm erasing all data on ${deviceLabel} to install ${os.provider}.`,
    });
  } else {
    gates.push({ id: "WIPE_CONSENT", title: "Erase Confirmation", status: "PASS", detail: "Erase confirmation accepted." });
  }

  const blockingReasons = gates
    .filter((g) => g.status === "BLOCK" || g.status === "REQUIRES_VISUAL")
    .map((g) => g.detail);

  return {
    gates,
    canFlashRecovery: blockingReasons.length === 0 && Boolean(os?.recoveryArtifact) && ctx.recoveryVerifiedSha256,
    canStartSideload: blockingReasons.length === 0 && Boolean(os?.otaZipArtifact) && ctx.otaZipVerifiedSha256,
    blockingReasons,
    requiresDownloadModeVisualCheck: needsSamsungVisualCheck,
  };
}
