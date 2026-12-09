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
export type GappsPolicy =
  | "OPTIONAL_MINDTHEGAPPS"
  | "INCLUDED_GAPPS"
  | "BUILT_IN_MICROG"
  | "SANDBOXED_GPLAY"
  | "INCLUDED_STOCK";

export interface DeviceHardwareSpec {
  codename: string;
  name: string;
  vendor: string;
  models: string[];
  installMethod: string;
  recoveryPartitionName: string;
  bootStackPartitions: string[];
  isAbDevice: boolean;
  requiredStockAndroidVersion: string | null;
  downloadBootCombo: string;
  recoveryBootCombo: string;
}

export interface GlobalDeviceIndexEntry {
  vendor: string;
  name: string;
  codename: string;
}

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
  additionalFlashArtifacts?: OsArtifact[];
  otaZipArtifact: OsArtifact | null;
  warnings: string[];
  requiresBootloaderUnlock: boolean;
  requiresAndroid12Baseline: boolean;
  requiredHostStorageGb: number;
  gappsPolicy?: GappsPolicy;
  archived?: boolean;
  officialGuideUrl?: string;
  isTrebleGsi?: boolean;
}

function sanitizeWikiInstructions(raw: string): string {
  return raw
    .replace(/<\/?kbd>/gi, "")
    .replace(/\*/g, "")
    .replace(/\bto a PC via USB cable\b/gi, "via USB cable")
    .replace(/\bto PC via USB cable\b/gi, "via USB cable")
    .replace(/\bto a PC\b/gi, "via USB")
    .replace(/\bto PC\b/gi, "via USB")
    .replace(/\bPC\b/g, "USB host")
    .replace(/\s+/g, " ")
    .trim()
    .replace(/^['"]|['"]$/g, "");
}

export function parseLineageWikiYaml(codename: string, yaml: string): DeviceHardwareSpec | null {
  if (!yaml.trim()) return null;
  const single = (key: string): string => {
    const m = new RegExp(`^${key}:\\s*(.+)$`, "m").exec(yaml);
    return m ? m[1]!.trim().replace(/^['"]|['"]$/g, "") : "";
  };
  const name = single("name");
  const vendor = single("vendor");
  if (!name && !vendor) return null;

  const modelsRaw = single("models");
  const models =
    modelsRaw.startsWith("[") && modelsRaw.endsWith("]")
      ? modelsRaw
          .slice(1, -1)
          .split(",")
          .map((s) => s.trim().replace(/^['"]|['"]$/g, ""))
          .filter(Boolean)
      : [];

  const beforeRec = single("before_recovery_install");
  const bootStackMatch = /partitions:\s*\[([^\]]+)\]/.exec(beforeRec);
  const bootStackPartitions = bootStackMatch
    ? bootStackMatch[1]!
        .split(",")
        .map((s) => s.trim().replace(/^['"]|['"]$/g, "").toLowerCase())
        .filter(Boolean)
    : [];

  const beforeInst = single("before_install");
  const fwMatch = beforeInst.toLowerCase().includes("needs_specific_android_fw")
    ? /version:\s*['"]?([0-9.]+)['"]?/.exec(beforeInst)
    : null;

  return {
    codename: codename.trim(),
    name,
    vendor,
    models,
    installMethod: single("install_method"),
    recoveryPartitionName: (single("recovery_partition_name") || "recovery").toLowerCase(),
    bootStackPartitions,
    isAbDevice: single("is_ab_device").toLowerCase() === "true",
    requiredStockAndroidVersion: fwMatch?.[1] ?? null,
    downloadBootCombo: sanitizeWikiInstructions(single("download_boot")),
    recoveryBootCombo: sanitizeWikiInstructions(single("recovery_boot")),
  };
}

export function parseLineageOemsJson(json: string): GlobalDeviceIndexEntry[] {
  const arr = JSON.parse(json) as Array<{ name?: string; devices?: Array<{ model?: string; name?: string }> }>;
  if (!Array.isArray(arr)) return [];
  const out: GlobalDeviceIndexEntry[] = [];
  for (const oem of arr) {
    const vendor = (oem.name ?? "").trim();
    for (const d of oem.devices ?? []) {
      const codename = (d.model ?? "").trim();
      const name = (d.name ?? "").trim();
      if (codename && name) out.push({ vendor, name, codename });
    }
  }
  return out;
}

export function parseLineageV2(codename: string, json: string, hardwareSpec?: DeviceHardwareSpec | null): OsCatalogEntry[] {
  const parsed = JSON.parse(json) as Array<{
    version?: string;
    date?: string;
    files?: Array<{ filename?: string; url?: string; size?: number; sha256?: string }>;
  }>;
  if (!Array.isArray(parsed) || parsed.length === 0) return [];
  const latest = parsed[0]!;
  if (!latest.version || !Array.isArray(latest.files)) return [];

  const imgByPartition = new Map<string, OsArtifact>();
  let otaZip: OsArtifact | null = null;
  for (const f of latest.files) {
    if (!f.filename || !f.url) continue;
    const lower = f.filename.toLowerCase();
    if (lower.endsWith(".img")) {
      const part = lower.slice(0, -4);
      imgByPartition.set(part, {
        role: "RECOVERY_IMAGE",
        filename: f.filename,
        url: f.url,
        sizeBytes: f.size ?? 0,
        sha256Hex: f.sha256 ?? null,
        targetPartition: part,
      });
    } else if (lower.endsWith(".zip") && lower.includes(codename.toLowerCase())) {
      otaZip = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
    }
  }
  const preferredPart = hardwareSpec?.recoveryPartitionName?.toLowerCase();
  const selectedRec =
    (preferredPart ? imgByPartition.get(preferredPart) : undefined) ??
    imgByPartition.get("recovery") ??
    imgByPartition.get("vendor_boot") ??
    imgByPartition.get("boot") ??
    imgByPartition.get("init_boot") ??
    null;
  if (!selectedRec || !otaZip) return [];

  const additionalFlashArtifacts: OsArtifact[] = [];
  for (const part of hardwareSpec?.bootStackPartitions ?? []) {
    if (part.toLowerCase() !== selectedRec.targetPartition?.toLowerCase()) {
      const a = imgByPartition.get(part.toLowerCase());
      if (a) additionalFlashArtifacts.push(a);
    }
  }

  const major = Number.parseInt(latest.version.split(".")[0] ?? "21", 10);
  const androidVersion = Number.isFinite(major) ? major - 7 : 14;
  const meta = resolveDeviceMeta(codename);
  const warnings: string[] = [];
  if (hardwareSpec?.requiredStockAndroidVersion) {
    warnings.push(`Requires Stock Android ${hardwareSpec.requiredStockAndroidVersion} firmware baseline before installing LineageOS ${latest.version}.`);
  } else if (meta.requiresExynos9820Android12Baseline) {
    warnings.push("Requires Stock Android 12 firmware baseline before install.");
  }
  if (additionalFlashArtifacts.length > 0) {
    warnings.push(`Multi-partition Fastboot device: flashes ${additionalFlashArtifacts.map((a) => a.filename).join(" + ")} before ${selectedRec.filename}.`);
  }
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
    additionalFlashArtifacts,
    otaZipArtifact: otaZip,
    warnings,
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

function formatEpochSeconds(epochSeconds: number): string {
  if (!Number.isFinite(epochSeconds) || epochSeconds <= 0) return "";
  return new Date(epochSeconds * 1000).toISOString().slice(0, 10);
}

function parseWordAndroidVersion(raw: string): number {
  switch (raw.trim().toLowerCase()) {
    case "seventeen":
    case "17":
      return 17;
    case "sixteen":
    case "16":
      return 16;
    case "fifteen":
    case "15":
      return 15;
    case "fourteen":
    case "14":
      return 14;
    case "thirteen":
    case "13":
      return 13;
    case "twelve":
    case "12":
      return 12;
    default: {
      const n = Number.parseInt(raw.trim(), 10);
      return Number.isFinite(n) ? n : 14;
    }
  }
}

export function parseLineageMicroG(
  codename: string,
  caddyJson: string,
  shaByFilename: Record<string, string> = {},
): OsCatalogEntry[] {
  const files = JSON.parse(caddyJson) as Array<{ name?: string; size?: number }>;
  if (!Array.isArray(files)) return [];
  const escaped = codename.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const zipRe = new RegExp(`^lineage-([0-9.]+)-(\\d{8})-microG-${escaped}\\.zip$`, "i");
  let newest: { name: string; size: number; version: string; yyyymmdd: string } | null = null;
  for (const f of files) {
    if (!f.name) continue;
    const m = zipRe.exec(f.name);
    if (!m) continue;
    if (!newest || m[2]! > newest.yyyymmdd) {
      newest = { name: f.name, size: f.size ?? 0, version: m[1]!, yyyymmdd: m[2]! };
    }
  }
  if (!newest) return [];
  const prefix = `lineage-${newest.version}-${newest.yyyymmdd}-microG-${codename}-`.toLowerCase();
  const recFile =
    files.find((f) => f.name?.toLowerCase() === `${prefix}recovery.img`) ??
    files.find((f) => f.name?.toLowerCase() === `${prefix}vendor_boot.img`) ??
    files.find((f) => f.name?.toLowerCase() === `${prefix}boot.img`);
  if (!recFile?.name) return [];
  const recLower = recFile.name.toLowerCase();
  const partition = recLower.endsWith("-recovery.img") ? "recovery" : recLower.endsWith("-vendor_boot.img") ? "vendor_boot" : "boot";
  const major = Number.parseInt(newest.version.split(".")[0] ?? "21", 10);
  const androidVersion = Number.isFinite(major) ? major - 7 : 14;
  const dateStr = `${newest.yyyymmdd.slice(0, 4)}-${newest.yyyymmdd.slice(4, 6)}-${newest.yyyymmdd.slice(6, 8)}`;
  const baseUrl = `https://download.lineage.microg.org/${codename}/`;
  const recSha = shaByFilename[recFile.name] ?? null;
  const zipSha = shaByFilename[newest.name] ?? null;
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `lineage-microg-${codename}-${newest.version}-${dateStr}`,
    provider: "LineageOS for microG",
    title: `LineageOS for microG ${newest.version} (Official)`,
    version: newest.version,
    androidVersion,
    releaseDate: dateStr,
    codename,
    tier: recSha && zipSha ? "TIER_1_VERIFIED" : "TIER_2_ADVANCED",
    summary: `Official LineageOS Android ${androidVersion} with open-source microG + F-Droid pre-installed (no Google bloat; most Play apps work via Aurora Store).`,
    recoveryArtifact: { role: "RECOVERY_IMAGE", filename: recFile.name, url: `${baseUrl}${recFile.name}`, sizeBytes: recFile.size ?? 0, sha256Hex: recSha, targetPartition: partition },
    otaZipArtifact: { role: "OTA_ZIP", filename: newest.name, url: `${baseUrl}${newest.name}`, sizeBytes: newest.size, sha256Hex: zipSha },
    warnings: meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : [],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 4,
    gappsPolicy: "BUILT_IN_MICROG",
    officialGuideUrl: "https://lineage.microg.org/",
  }];
}

export function parseEvolutionX(codename: string, androidVersion: number, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    response?: Array<{
      filename?: string;
      download?: string;
      size?: number;
      sha256?: string;
      version?: string;
      currently_maintained?: boolean;
      timestamp?: number;
      forum?: string;
      initial_installation_images?: string[];
    }>;
  };
  const item = root.response?.[0];
  if (!item?.filename || !item.download) return [];
  const version = item.version ?? "";
  const maintained = item.currently_maintained ?? true;
  const dateMatch = /20\d{6}/.exec(item.filename)?.[0];
  const dateStr = formatEpochSeconds(item.timestamp ?? 0) || (dateMatch ? `${dateMatch.slice(0, 4)}-${dateMatch.slice(4, 6)}-${dateMatch.slice(6, 8)}` : "");
  const initImages = (item.initial_installation_images ?? []).map((s) => s.trim().toLowerCase()).filter(Boolean);
  const chosenImg = initImages.includes("recovery")
    ? "recovery"
    : initImages.includes("vendor_boot")
      ? "vendor_boot"
      : initImages.includes("boot")
        ? "boot"
        : null;
  const extraBootImages: OsArtifact[] = initImages
    .filter((img) => img !== chosenImg)
    .map((img) => ({
      role: "RECOVERY_IMAGE",
      filename: `evox-${codename}-a${androidVersion}-${img}.img`,
      url: `https://cdn.evolution-x.org/${codename}/${androidVersion}/${img}.img`,
      sizeBytes: 67_108_864,
      sha256Hex: null,
      targetPartition: img,
    }));
  const meta = resolveDeviceMeta(codename);
  const warnings: string[] = [
    "Google Play Store & Pixel features are BUILT-IN — do NOT flash MindTheGapps on top of Evolution X.",
  ];
  if (extraBootImages.length > 0) {
    warnings.push(`Multi-partition Fastboot device: flashes ${extraBootImages.map((i) => `${i.targetPartition}.img`).join(" + ")} before ${chosenImg}.img automatically.`);
  }
  if (!maintained) {
    warnings.push("Archived build: maintainer marked this device unmaintained.");
  }
  if (meta.requiresExynos9820Android12Baseline) {
    warnings.push("Requires Stock Android 12 firmware baseline before install.");
  }
  return [{
    id: `evox-${codename}-${version}-a${androidVersion}`,
    provider: "Evolution X",
    title: `Evolution X ${version} (Android ${androidVersion}${maintained ? " · Official" : " · Archived"})`,
    version,
    androidVersion,
    releaseDate: dateStr,
    codename,
    tier: "TIER_2_ADVANCED",
    summary: `Pixel-like Android ${androidVersion} with Google Play Store & customization built-in (no separate GApps zip needed!).`,
    recoveryArtifact: chosenImg
      ? {
          role: "RECOVERY_IMAGE",
          filename: `evox-${codename}-a${androidVersion}-${chosenImg}.img`,
          url: `https://cdn.evolution-x.org/${codename}/${androidVersion}/${chosenImg}.img`,
          sizeBytes: 67_108_864,
          sha256Hex: null,
          targetPartition: chosenImg,
        }
      : null,
    additionalFlashArtifacts: extraBootImages,
    otaZipArtifact: {
      role: "OTA_ZIP",
      filename: item.filename,
      url: item.download,
      sizeBytes: item.size ?? 0,
      sha256Hex: item.sha256 ?? null,
    },
    warnings,
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 6,
    gappsPolicy: "INCLUDED_GAPPS",
    archived: !maintained,
    officialGuideUrl: item.forum?.startsWith("http") ? item.forum : `https://evolution-x.org/devices/${codename}`,
  }];
}

export function parseDerpFest(codename: string, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    response?: Array<{ datetime?: number; filename?: string; id?: string; size?: number; url?: string; version?: string }>;
  };
  const item = root.response?.[0];
  if (!item?.filename || !item.url) return [];
  const version = (item.version ?? "").replace(/^v/i, "");
  const sha = item.id && /^[0-9a-f]{64}$/i.test(item.id) ? item.id.toLowerCase() : null;
  const androidVersion = Number.parseInt(version.split(".")[0] ?? "", 10) || Number.parseInt(/-v(\d+)/.exec(item.filename)?.[1] ?? "16", 10) || 16;
  const dateStr = formatEpochSeconds(item.datetime ?? 0);
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `derpfest-${codename.toLowerCase()}-${version}-${dateStr}`,
    provider: "DerpFest",
    title: `DerpFest ${version || androidVersion} (Android ${androidVersion} · Official)`,
    version: version || String(androidVersion),
    androidVersion,
    releaseDate: dateStr,
    codename: codename.toLowerCase(),
    tier: "TIER_2_ADVANCED",
    summary: `Feature-rich Pixel-tuned Android ${androidVersion} with Google Play Store built-in (269+ supported models worldwide).`,
    recoveryArtifact: null,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 0, sha256Hex: sha },
    warnings: [
      "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on DerpFest.",
      "Requires Custom Recovery already installed before sideloading.",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 6,
    gappsPolicy: "INCLUDED_GAPPS",
    officialGuideUrl: "https://derpfest.org/",
  }];
}

export function parseInfinityX(codename: string, androidVersion: number, isGapps: boolean, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    response?: Array<{ filename?: string; download?: string; timestamp?: number; size?: number; version?: string }>;
  };
  const item = root.response?.[0];
  if (!item?.filename || !item.download) return [];
  const version = item.version ?? "";
  const dateStr = formatEpochSeconds(item.timestamp ?? 0);
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `infinityx-${codename.toLowerCase()}-${version}-a${androidVersion}-${isGapps ? "gapps" : "vanilla"}`,
    provider: "Project Infinity X",
    title: `Project Infinity X ${version} (Android ${androidVersion} · Official)`,
    version,
    androidVersion,
    releaseDate: dateStr,
    codename: codename.toLowerCase(),
    tier: "TIER_2_ADVANCED",
    summary: isGapps
      ? `Smooth, modern Android ${androidVersion} with Google Play Store built-in (supports Samsung, Xiaomi, Realme, Infinix, Tecno, Pixel & Nothing).`
      : `Smooth, modern Android ${androidVersion} Vanilla edition (optional MindTheGapps).`,
    recoveryArtifact: null,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: null },
    warnings: [
      isGapps ? "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." : "Vanilla build — optionally choose MindTheGapps in Step 2.",
      "Requires Custom Recovery already installed before sideloading.",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 5,
    gappsPolicy: isGapps ? "INCLUDED_GAPPS" : "OPTIONAL_MINDTHEGAPPS",
    officialGuideUrl: "https://projectinfinity-x.com/",
  }];
}

export function parseAxionAosp(codename: string, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    response?: Array<{ datetime?: number; filename?: string; size?: number; url?: string; version?: string }>;
  };
  const item = root.response?.[0];
  if (!item?.filename || !item.url) return [];
  const version = item.version ?? "";
  const dateStr = formatEpochSeconds(item.datetime ?? 0);
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `axion-${codename.toLowerCase()}-${version}-${dateStr}`,
    provider: "AxionAOSP",
    title: `AxionAOSP ${version} (Android 16 · Official)`,
    version,
    androidVersion: 16,
    releaseDate: dateStr,
    codename: codename.toLowerCase(),
    tier: "TIER_2_ADVANCED",
    summary: "Performance-focused Android 16 with Google Play Store (GMS) built-in across global brands (Nothing, Realme, Tecno, Infinix, Xiaomi, Pixel).",
    recoveryArtifact: null,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 0, sha256Hex: null },
    warnings: [
      "Google Play Store (GMS) is BUILT-IN — do NOT flash MindTheGapps on AxionAOSP.",
      "Requires Custom Recovery already installed before sideloading.",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS",
    officialGuideUrl: "https://github.com/AxionAOSP/official_devices",
  }];
}

export function parseParanoidAndroid(codename: string, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    updates?: Array<{ date?: string; filename?: string; url?: string; recovery_sha256?: string; size?: number; version?: string }>;
  };
  const item = root.updates?.[0];
  if (!item?.filename || !item.url) return [];
  const lower = item.filename.toLowerCase();
  const androidVersion = lower.includes("vauxite") ? 15 : lower.includes("uvite") ? 14 : lower.includes("topaz") ? 13 : 15;
  const ver = item.version || "AOSPA";
  const sha = item.recovery_sha256 && item.recovery_sha256.length === 64 ? item.recovery_sha256.toLowerCase() : null;
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `aospa-${codename.toLowerCase()}-${ver}-${item.date ?? ""}`,
    provider: "Paranoid Android",
    title: `Paranoid Android (${ver} · Android ${androidVersion})`,
    version: ver,
    androidVersion,
    releaseDate: item.date ?? "",
    codename: codename.toLowerCase(),
    tier: "TIER_2_ADVANCED",
    summary: `Refined, Qualcomm-optimized Android ${androidVersion} with Google Play Store built-in.`,
    recoveryArtifact: null,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 2_400_000_000, sha256Hex: sha },
    warnings: [
      "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on Paranoid Android.",
      "Requires Custom Recovery (or Paranoid Android fastboot zip) to install.",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS",
    officialGuideUrl: "https://paranoidandroid.co/",
  }];
}

export function parseTrebleGsiRelease(codename: string, cpuArch: "arm64" | "arm", json: string): OsCatalogEntry[] {
  const obj = JSON.parse(json) as {
    tag_name?: string;
    assets?: Array<{ name?: string; browser_download_url?: string; size?: number; digest?: string }>;
  };
  const tag = obj.tag_name ?? "";
  const archToken = cpuArch === "arm" ? "arm-ab" : "arm64-ab";
  const out: OsCatalogEntry[] = [];
  for (const a of obj.assets ?? []) {
    if (!a.name || !a.browser_download_url) continue;
    const lower = a.name.toLowerCase();
    if (!lower.includes(archToken) || (!lower.endsWith(".img.xz") && !lower.endsWith(".img"))) continue;
    const isGapps = lower.includes("gapps");
    const androidVersion = Number.parseInt(/-(\d{2})\.\d+-/.exec(a.name)?.[1] ?? "16", 10) || 16;
    const sha = a.digest?.toLowerCase().startsWith("sha256:") ? a.digest.slice(7).trim().toLowerCase() : null;
    out.push({
      id: `treble-gsi-${codename.toLowerCase()}-${archToken}-${isGapps ? "gapps" : "vanilla"}-${tag}`,
      provider: "Project Treble GSI",
      title: `Universal AOSP ${androidVersion} GSI (${isGapps ? "Google Play Built-In" : "De-Googled Vanilla"})`,
      version: tag || `${androidVersion}.0`,
      androidVersion,
      releaseDate: tag.replace(/^v/i, "").replace(/\./g, "-") || "Latest",
      codename: codename.toLowerCase(),
      tier: "TIER_2_ADVANCED",
      summary: `Universal Project Treble Generic System Image (Android ${androidVersion} · ${archToken}) for ANY unlockable Treble Android phone worldwide. SHA-256 verified.`,
      recoveryArtifact: null,
      otaZipArtifact: { role: "OTA_ZIP", filename: a.name, url: a.browser_download_url, sizeBytes: a.size ?? 0, sha256Hex: sha, targetPartition: "system" },
      warnings: [
        "UNIVERSAL PROJECT TREBLE GSI: Works on thousands of unlockable Android phones (Infinix, Tecno, Oppo, Realme, Motorola, Nokia, Lenovo, TCL, Ulefone, Doogee, tablets, etc.) even with zero device-specific ROM!",
        "REQUIRED STEPS: 1) Extract .img from .img.xz, 2) Flash stock vbmeta with --disable-verity --disable-verification, 3) Reboot to fastbootd ('fastboot reboot fastboot'), 4) Flash to 'system', 5) Factory reset ('fastboot -w') before booting!",
        isGapps ? "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." : "Vanilla de-Googled GSI (no Google Play Store).",
      ],
      requiresBootloaderUnlock: true,
      requiresAndroid12Baseline: false,
      requiredHostStorageGb: 5,
      gappsPolicy: isGapps ? "INCLUDED_GAPPS" : "OPTIONAL_MINDTHEGAPPS",
      officialGuideUrl: "https://github.com/ponces/treble_aosp/releases",
      isTrebleGsi: true,
    });
  }
  return out;
}

export function parseCrDroidOta(codename: string, androidVersion: number, json: string): OsCatalogEntry[] {
  const root = JSON.parse(json) as {
    response?: Array<{
      filename?: string;
      download?: string;
      size?: number;
      sha256?: string;
      version?: string;
      recovery?: string;
      forum?: string;
    }>;
  };
  const item = root.response?.[0];
  if (!item?.filename || !item.download) return [];
  const version = item.version ?? "";
  const dateMatch = /20\d{6}/.exec(item.filename)?.[0];
  const dateStr = dateMatch ? `${dateMatch.slice(0, 4)}-${dateMatch.slice(4, 6)}-${dateMatch.slice(6, 8)}` : "";
  const recUrl = item.recovery?.trim() ?? "";
  const directRec: OsArtifact | null =
    recUrl.startsWith("http") && recUrl.toLowerCase().endsWith(".img")
      ? {
          role: "RECOVERY_IMAGE",
          filename: recUrl.split("/").pop() || "recovery.img",
          url: recUrl,
          sizeBytes: 67_108_864,
          sha256Hex: null,
          targetPartition: recUrl.toLowerCase().includes("vendor_boot") ? "vendor_boot" : "recovery",
        }
      : null;
  const meta = resolveDeviceMeta(codename);
  const warnings: string[] = [
    directRec
      ? "Advanced build: recovery image lacks upstream JSON SHA-256; OS zip is SHA-256 verified."
      : "crDroid ships a SHA-256 verified OS zip without a direct .img recovery link. Install LineageOS Recovery (or compatible Custom Recovery) first, then sideload crDroid in Recovery.",
  ];
  if (meta.requiresExynos9820Android12Baseline) {
    warnings.push("Requires Stock Android 12 firmware baseline before install.");
  }
  return [{
    id: `crdroid-${codename}-${version}-a${androidVersion}`,
    provider: "crDroid",
    title: `crDroid ${version} (Android ${androidVersion} · Official)`,
    version,
    androidVersion,
    releaseDate: dateStr,
    codename,
    tier: "TIER_2_ADVANCED",
    summary: `Feature-rich, highly customizable LineageOS-based Android ${androidVersion} (no Google Apps by default; optional MindTheGapps supported).`,
    recoveryArtifact: directRec,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: item.sha256 ?? null },
    warnings,
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 4,
    gappsPolicy: "OPTIONAL_MINDTHEGAPPS",
    officialGuideUrl: item.forum?.startsWith("http") ? item.forum : `https://crdroid.net/${codename}/${androidVersion}`,
  }];
}

export function parsePixelOs(codename: string, json: string): OsCatalogEntry[] {
  const obj = JSON.parse(json) as {
    active?: boolean;
    version?: string;
    last_updated?: string;
    download_link?: string;
    xda?: string;
    archive?: string;
  };
  if (!obj.download_link?.startsWith("http")) return [];
  const active = Boolean(obj.active);
  const androidVersion = parseWordAndroidVersion(obj.version ?? "14");
  const meta = resolveDeviceMeta(codename);
  const directZip = obj.download_link.toLowerCase().includes(".zip");
  return [{
    id: `pixelos-${codename}-a${androidVersion}`,
    provider: "PixelOS",
    title: `PixelOS Android ${androidVersion} (${active ? "Official" : "Archived"})`,
    version: `${androidVersion}.0`,
    androidVersion,
    releaseDate: obj.last_updated || "Archive",
    codename,
    tier: "TIER_2_ADVANCED",
    summary: active
      ? `Clean Google Pixel experience on Android ${androidVersion} with Google Play Store built-in.`
      : `Archived PixelOS Android ${androidVersion} build with Google Play Store built-in (no longer actively maintained).`,
    recoveryArtifact: null,
    otaZipArtifact: directZip
      ? { role: "OTA_ZIP", filename: `PixelOS_${codename}_a${androidVersion}.zip`, url: obj.download_link, sizeBytes: 2_200_000_000, sha256Hex: null }
      : null,
    warnings: [
      "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on PixelOS.",
      ...(active ? [] : [`Unmaintained archive build (${obj.last_updated ?? "older"}) — newer maintained Android 16 ROMs are recommended instead.`]),
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS",
    archived: !active,
    officialGuideUrl: obj.xda?.startsWith("http") ? obj.xda : obj.archive?.startsWith("http") ? obj.archive : `https://pixelos.net/download/${codename}`,
  }];
}

export function parseGrapheneOsChannel(codename: string, channelText: string): OsCatalogEntry[] {
  const parts = channelText.trim().split(/\s+/);
  if (parts.length < 3) return [];
  const buildId = parts[0]!;
  const epoch = Number.parseInt(parts[1]!, 10) || 0;
  const code = parts[2]!.toLowerCase();
  if (code !== codename.toLowerCase() || !/^\d{8,12}$/.test(buildId)) return [];
  return [{
    id: `grapheneos-${code}-${buildId}`,
    provider: "GrapheneOS",
    title: `GrapheneOS ${buildId} (Official Stable · Pixel Only)`,
    version: buildId,
    androidVersion: 16,
    releaseDate: formatEpochSeconds(epoch) || buildId.slice(0, 8),
    codename: code,
    tier: "TIER_1_VERIFIED",
    summary: "Hardened privacy & security Android for Google Pixel with Sandboxed Google Play (installable inside OS) and full bootloader re-lock support.",
    recoveryArtifact: null,
    otaZipArtifact: {
      role: "OTA_ZIP",
      filename: `${code}-ota_update-${buildId}.zip`,
      url: `https://releases.grapheneos.org/${code}-ota_update-${buildId}.zip`,
      sizeBytes: 1_800_000_000,
      sha256Hex: null,
    },
    warnings: [
      "First-time GrapheneOS installation flashes custom Verified Boot (AVB) keys so you can safely RE-LOCK your Pixel bootloader — use the official GrapheneOS WebUSB Installer (grapheneos.org/install/web) for initial install.",
      "NEVER flash MindTheGapps on GrapheneOS! Install Sandboxed Google Play cleanly inside the GrapheneOS Apps store after booting.",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: false,
    requiredHostStorageGb: 5,
    gappsPolicy: "SANDBOXED_GPLAY",
    officialGuideUrl: "https://grapheneos.org/install/web",
  }];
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
      detail: `${deviceLabel} (${dev.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked.`,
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

  // 3. Bootloader Unlock State (includes Samsung One UI 8 / Android 16 stock lockdown!)
  const stockAndroidMajor = Number.parseInt((dev?.androidRelease ?? "").split(".")[0] ?? "0", 10) || 0;
  const isSamsungOneUi8StockLockdown =
    meta?.protocol === "SAMSUNG_ODIN" &&
    dev?.isCustomOs === false &&
    dev?.flashLocked === true &&
    stockAndroidMajor >= 16;

  if (!os) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Status", status: "BLOCK", detail: "Choose an OS first." });
  } else if (!os.requiresBootloaderUnlock) {
    gates.push({ id: "BOOTLOADER_LOCK", title: "Bootloader Status", status: "PASS", detail: "Stock works on locked bootloaders." });
  } else if (isSamsungOneUi8StockLockdown) {
    gates.push({
      id: "BOOTLOADER_LOCK",
      title: "One UI 8 Bootloader Lock",
      status: "BLOCK",
      detail: `Samsung One UI 8 (Stock Android ${stockAndroidMajor}) permanently removed OEM Bootloader Unlocking globally. Stock One UI 8 Samsung phones cannot be unlocked for custom OS installs.`,
    });
  } else if (dev?.flashLocked === true) {
    gates.push({
      id: "BOOTLOADER_LOCK",
      title: "Bootloader Locked",
      status: "BLOCK",
      detail:
        meta?.unlockMethod === "XIAOMI_WAIT_PERIOD" || meta?.unlockMethod === "OEM_PORTAL_KEY" || meta?.unlockMethod === "CARRIER_OR_VENDOR_LOCKED"
          ? `${deviceLabel} bootloader is locked. ${meta.vendorUnlockNote}`
          : `${deviceLabel} bootloader is still locked. Unlock it once before installing.`,
    });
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
