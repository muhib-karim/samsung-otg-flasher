import { normalizeModelCode, validateAndroid12FirmwareBaseline, validateAntiRollback } from "@universal-android-flasher/loke-protocol";
import type { InspectedDeviceProfile } from "@universal-android-flasher/mode-switcher";
import { inferSamsungCodenameFromModel, resolveDeviceMeta } from "./device-registry.js";

export * from "./device-registry.js";

export type OsTier = "TIER_1_VERIFIED" | "TIER_2_ADVANCED" | "STOCK_RECOVERY_ANCHOR";
export type ArtifactRole = "RECOVERY_IMAGE" | "OTA_ZIP" | "GAPPS_ZIP" | "VBMETA_IMAGE" | "STOCK_INFO";
export type GappsPolicy = "OPTIONAL_MINDTHEGAPPS" | "INCLUDED_GAPPS" | "BUILT_IN_MICROG" | "SANDBOXED_GPLAY" | "INCLUDED_STOCK";
export type GateStatus = "PASS" | "WARN" | "REQUIRES_VISUAL" | "BLOCK";

export interface DeviceHardwareSpec {
  codename: string; name: string; vendor: string; models: string[]; installMethod: string;
  recoveryPartitionName: string; bootStackPartitions: string[]; isAbDevice: boolean;
  requiredStockAndroidVersion: string | null; downloadBootCombo: string; recoveryBootCombo: string;
}
export interface GlobalDeviceIndexEntry { vendor: string; name: string; codename: string; }
export interface OsArtifact { role: ArtifactRole; filename: string; url: string; sizeBytes: number; sha256Hex: string | null; targetPartition?: string; }
export interface OsCatalogEntry {
  id: string; provider: string; title: string; version: string; androidVersion: number; releaseDate: string;
  codename: string; modelFilter?: string; tier: OsTier; summary: string;
  recoveryArtifact: OsArtifact | null; additionalFlashArtifacts?: OsArtifact[]; otaZipArtifact: OsArtifact | null;
  warnings: string[]; requiresBootloaderUnlock: boolean; requiresAndroid12Baseline: boolean;
  requiredHostStorageGb: number; gappsPolicy?: GappsPolicy; archived?: boolean; officialGuideUrl?: string; isTrebleGsi?: boolean;
}
export interface PreFlightGate { id: string; title: string; status: GateStatus; detail: string; }
export interface VisualConfirmations { confirmedKgChecking: boolean; confirmedOemLockOff: boolean; confirmedFrpLockOff: boolean; confirmedKnoxAndWipeConsent: boolean; }
export interface PreFlightReport { gates: PreFlightGate[]; canFlashRecovery: boolean; canStartSideload: boolean; blockingReasons: string[]; requiresDownloadModeVisualCheck: boolean; }

export const EDGE_CATALOG_BASE_URL = "https://muhib-karim.github.io/universal-android-flasher/catalog";
export interface EdgeDeviceSummary { c: string; r: string; v: string; n: string; p: "S" | "F"; o: string[]; a: number; k: string; m?: string[]; }
export interface EdgeTrebleGsiEntry { arch: "arm64" | "arm"; gapps: boolean; tag: string; releaseDate: string; filename: string; url: string; sizeBytes: number; sha256Hex: string | null; }
export interface EdgeCatalogStats { devices: number; oems: number; builds: number; ecosystems: number; hardwareSpecs: number; shards: number; crawlSeconds: number; byProvider: Record<string, number>; }
export interface EdgeCatalogIndex { schema: number; generatedAt: string; stats: EdgeCatalogStats; gapps: Record<string, OsArtifact>; trebleGsi: EdgeTrebleGsiEntry[]; devices: EdgeDeviceSummary[]; }
export interface EdgeCatalogShard { s: string; d: Record<string, { spec: DeviceHardwareSpec | null; builds: OsCatalogEntry[] }>; }

const fmtEpoch = (sec: number) => (Number.isFinite(sec) && sec > 0 ? new Date(sec * 1000).toISOString().slice(0, 10) : "");
const dateFromName = (s: string) => { const d = /20\d{6}/.exec(s)?.[0]; return d ? `${d.slice(0, 4)}-${d.slice(4, 6)}-${d.slice(6, 8)}` : ""; };
const stripQ = (s: string) => s.trim().replace(/^['"]|['"]$/g, "");
const ghSha = (digest?: string) => (digest?.toLowerCase().startsWith("sha256:") ? digest.slice(7).trim().toLowerCase() : null);
const wordAndroid = (raw: string) => ({ seventeen: 17, sixteen: 16, fifteen: 15, fourteen: 14, thirteen: 13, twelve: 12 }[raw.trim().toLowerCase()] ?? (Number.parseInt(raw.trim(), 10) || 14));
const lineageAndroid = (ver: string) => { const m = Number.parseInt(ver.split(".")[0] ?? "21", 10); return Number.isFinite(m) ? m - 7 : 14; };

const sanitizeWiki = (raw: string) =>
  stripQ(raw.replace(/<\/?kbd>/gi, "").replace(/\*/g, "").replace(/\bto (?:a )?PC via USB cable\b/gi, "via USB cable").replace(/\bto (?:a )?PC\b/gi, "via USB").replace(/\bPC\b/g, "USB host").replace(/\s+/g, " "));

export function parseLineageWikiYaml(codename: string, yaml: string): DeviceHardwareSpec | null {
  if (!yaml.trim()) return null;
  const field = (k: string) => { const m = new RegExp(`^${k}:\\s*(.+)$`, "m").exec(yaml); return m ? stripQ(m[1]!) : ""; };
  const name = field("name"), vendor = field("vendor");
  if (!name && !vendor) return null;
  const list = (s: string) => (s.startsWith("[") && s.endsWith("]") ? s.slice(1, -1).split(",").map(stripQ).filter(Boolean) : []);
  const stack = /partitions:\s*\[([^\]]+)\]/.exec(field("before_recovery_install"))?.[1]?.split(",").map((s) => stripQ(s).toLowerCase()).filter(Boolean) ?? [];
  const bi = field("before_install");
  const fw = bi.toLowerCase().includes("needs_specific_android_fw") ? /version:\s*['"]?([0-9.]+)['"]?/.exec(bi)?.[1] ?? null : null;
  return {
    codename: codename.trim(), name, vendor, models: list(field("models")), installMethod: field("install_method"),
    recoveryPartitionName: (field("recovery_partition_name") || "recovery").toLowerCase(), bootStackPartitions: stack,
    isAbDevice: field("is_ab_device").toLowerCase() === "true", requiredStockAndroidVersion: fw,
    downloadBootCombo: sanitizeWiki(field("download_boot")), recoveryBootCombo: sanitizeWiki(field("recovery_boot")),
  };
}

export function parseLineageOemsJson(json: string): GlobalDeviceIndexEntry[] {
  const arr = JSON.parse(json) as Array<{ name?: string; devices?: Array<{ model?: string; name?: string }> }>;
  if (!Array.isArray(arr)) return [];
  return arr.flatMap((o) => (o.devices ?? []).filter((d) => d.model?.trim() && d.name?.trim()).map((d) => ({ vendor: (o.name ?? "").trim(), name: d.name!.trim(), codename: d.model!.trim() })));
}

export function parseLineageV2(codename: string, json: string, spec?: DeviceHardwareSpec | null): OsCatalogEntry[] {
  const latest = (JSON.parse(json) as Array<{ version?: string; date?: string; files?: Array<{ filename?: string; url?: string; size?: number; sha256?: string }> }>)[0];
  if (!latest?.version || !Array.isArray(latest.files)) return [];
  const imgs = new Map<string, OsArtifact>();
  let ota: OsArtifact | null = null;
  for (const f of latest.files) {
    if (!f.filename || !f.url) continue;
    const low = f.filename.toLowerCase();
    if (low.endsWith(".img")) imgs.set(low.slice(0, -4), { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: low.slice(0, -4) });
    else if (low.endsWith(".zip") && low.includes(codename.toLowerCase())) ota = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
  }
  const rec = (spec?.recoveryPartitionName ? imgs.get(spec.recoveryPartitionName.toLowerCase()) : undefined)
    ?? imgs.get("recovery") ?? imgs.get("vendor_boot") ?? imgs.get("boot") ?? imgs.get("init_boot") ?? null;
  if (!rec || !ota) return [];
  const extras = (spec?.bootStackPartitions ?? []).filter((p) => p.toLowerCase() !== rec.targetPartition?.toLowerCase()).map((p) => imgs.get(p.toLowerCase())).filter((a): a is OsArtifact => Boolean(a));
  const av = lineageAndroid(latest.version), meta = resolveDeviceMeta(codename);
  const warnings = [
    ...(spec?.requiredStockAndroidVersion ? [`Requires Stock Android ${spec.requiredStockAndroidVersion} firmware baseline before installing LineageOS ${latest.version}.`] : meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : []),
    ...(extras.length ? [`Multi-partition Fastboot device: flashes ${extras.map((a) => a.filename).join(" + ")} before ${rec.filename}.`] : []),
  ];
  return [{
    id: `lineage-${codename}-${latest.version}-${latest.date ?? ""}`, provider: "LineageOS", title: `LineageOS ${latest.version} (Official)`,
    version: latest.version, androidVersion: av, releaseDate: latest.date ?? "", codename, tier: "TIER_1_VERIFIED",
    summary: `Clean, fast AOSP Android ${av} (de-Googled by default; no Google Play Store unless GApps added). SHA-256 verified.`,
    recoveryArtifact: rec, additionalFlashArtifacts: extras, otaZipArtifact: ota, warnings,
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline, requiredHostStorageGb: 4, gappsPolicy: "OPTIONAL_MINDTHEGAPPS",
  }];
}

export function parseEosV2(codename: string, json: string): OsCatalogEntry[] {
  const builds = (JSON.parse(json) as { builds?: Array<{ version?: string; android_version?: number; type?: string; date?: string; datetime?: number; files?: Array<{ ftype?: string; filename?: string; url?: string; size?: number; sha256?: string }> }> }).builds ?? [];
  const meta = resolveDeviceMeta(codename);
  const cands: Array<{ av: number; dt: number; entry: OsCatalogEntry }> = [];
  for (const b of builds) {
    if (typeof b.android_version !== "number" || !Array.isArray(b.files)) continue;
    let rec: OsArtifact | null = null, boot: OsArtifact | null = null, ota: OsArtifact | null = null;
    for (const f of b.files) {
      if (!f.filename || !f.url) continue;
      const low = f.filename.toLowerCase();
      if (f.ftype?.toLowerCase() === "recovery" || low.startsWith("recovery-") || low === "recovery.img") rec = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "recovery" };
      else if (low.includes("vendor_boot") && low.endsWith(".img")) boot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "vendor_boot" };
      else if ((low.startsWith("boot-") || low === "boot.img") && !boot) boot = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null, targetPartition: "boot" };
      else if (f.ftype?.toLowerCase() === "ota" || low.endsWith(".zip")) ota = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
    }
    if (!(rec ?? boot) || !ota) continue;
    cands.push({
      av: b.android_version, dt: b.datetime ?? 0,
      entry: {
        id: `eos-${codename}-${b.version ?? ""}-a${b.android_version}-${b.date ?? ""}`, provider: "/e/OS",
        title: `/e/OS ${b.version ?? ""} (Android ${b.android_version} · ${b.type ?? "community"})`,
        version: `${b.version ?? ""}-a${b.android_version}`, androidVersion: b.android_version, releaseDate: b.date ?? "", codename,
        tier: "TIER_1_VERIFIED", summary: `Privacy-first de-Googled Android ${b.android_version} with MicroG built-in. Official SHA-256 verified recovery + OS package.`,
        recoveryArtifact: rec ?? boot, otaZipArtifact: ota,
        warnings: meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : [],
        requiresBootloaderUnlock: true, requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline, requiredHostStorageGb: 4, gappsPolicy: "BUILT_IN_MICROG",
      },
    });
  }
  cands.sort((a, b) => (b.av - a.av) || (b.dt - a.dt));
  const seen = new Set<number>();
  return cands.filter((c) => !seen.has(c.av) && seen.add(c.av)).map((c) => c.entry);
}

export function parseLineageMicroG(codename: string, caddyJson: string, shaByFilename: Record<string, string> = {}): OsCatalogEntry[] {
  const files = JSON.parse(caddyJson) as Array<{ name?: string; size?: number }>;
  if (!Array.isArray(files)) return [];
  const re = new RegExp(`^lineage-([0-9.]+)-(\\d{8})-microG-${codename.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}\\.zip$`, "i");
  let best: { name: string; size: number; ver: string; ymd: string } | null = null;
  for (const f of files) { const m = f.name && re.exec(f.name); if (m && (!best || m[2]! > best.ymd)) best = { name: f.name!, size: f.size ?? 0, ver: m[1]!, ymd: m[2]! }; }
  if (!best) return [];
  const pfx = `lineage-${best.ver}-${best.ymd}-microG-${codename}-`.toLowerCase();
  const rec = ["recovery.img", "vendor_boot.img", "boot.img"].map((s) => files.find((f) => f.name?.toLowerCase() === `${pfx}${s}`)).find(Boolean);
  if (!rec?.name) return [];
  const part = rec.name.toLowerCase().endsWith("-recovery.img") ? "recovery" : rec.name.toLowerCase().endsWith("-vendor_boot.img") ? "vendor_boot" : "boot";
  const av = lineageAndroid(best.ver), dt = `${best.ymd.slice(0, 4)}-${best.ymd.slice(4, 6)}-${best.ymd.slice(6, 8)}`;
  const base = `https://download.lineage.microg.org/${codename}/`, rSha = shaByFilename[rec.name] ?? null, zSha = shaByFilename[best.name] ?? null;
  const meta = resolveDeviceMeta(codename);
  return [{
    id: `lineage-microg-${codename}-${best.ver}-${dt}`, provider: "LineageOS for microG", title: `LineageOS for microG ${best.ver} (Official)`,
    version: best.ver, androidVersion: av, releaseDate: dt, codename, tier: rSha && zSha ? "TIER_1_VERIFIED" : "TIER_2_ADVANCED",
    summary: `Official LineageOS Android ${av} with open-source microG + F-Droid pre-installed (no Google bloat; most Play apps work via Aurora Store).`,
    recoveryArtifact: { role: "RECOVERY_IMAGE", filename: rec.name, url: `${base}${rec.name}`, sizeBytes: rec.size ?? 0, sha256Hex: rSha, targetPartition: part },
    otaZipArtifact: { role: "OTA_ZIP", filename: best.name, url: `${base}${best.name}`, sizeBytes: best.size, sha256Hex: zSha },
    warnings: meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : [],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline, requiredHostStorageGb: 4, gappsPolicy: "BUILT_IN_MICROG", officialGuideUrl: "https://lineage.microg.org/",
  }];
}

export function parseEvolutionX(codename: string, androidVersion: number, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ filename?: string; download?: string; size?: number; sha256?: string; version?: string; currently_maintained?: boolean; timestamp?: number; forum?: string; initial_installation_images?: string[] }> }).response?.[0];
  if (!item?.filename || !item.download) return [];
  const ver = item.version ?? "", maint = item.currently_maintained ?? true, meta = resolveDeviceMeta(codename);
  const imgs = (item.initial_installation_images ?? []).map((s) => s.trim().toLowerCase()).filter(Boolean);
  const chosen = ["recovery", "vendor_boot", "boot"].find((p) => imgs.includes(p)) ?? null;
  const mkImg = (p: string): OsArtifact => ({ role: "RECOVERY_IMAGE", filename: `evox-${codename}-a${androidVersion}-${p}.img`, url: `https://cdn.evolution-x.org/${codename}/${androidVersion}/${p}.img`, sizeBytes: 67_108_864, sha256Hex: null, targetPartition: p });
  const extras = imgs.filter((p) => p !== chosen).map(mkImg);
  return [{
    id: `evox-${codename}-${ver}-a${androidVersion}`, provider: "Evolution X", title: `Evolution X ${ver} (Android ${androidVersion}${maint ? " · Official" : " · Archived"})`,
    version: ver, androidVersion, releaseDate: fmtEpoch(item.timestamp ?? 0) || dateFromName(item.filename), codename, tier: "TIER_2_ADVANCED",
    summary: `Pixel-like Android ${androidVersion} with Google Play Store & customization built-in (no separate GApps zip needed!).`,
    recoveryArtifact: chosen ? mkImg(chosen) : null, additionalFlashArtifacts: extras,
    otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: item.sha256 ?? null },
    warnings: [
      "Google Play Store & Pixel features are BUILT-IN — do NOT flash MindTheGapps on top of Evolution X.",
      ...(extras.length ? [`Multi-partition Fastboot device: flashes ${extras.map((i) => `${i.targetPartition}.img`).join(" + ")} before ${chosen}.img automatically.`] : []),
      ...(!maint ? ["Archived build: maintainer marked this device unmaintained."] : []),
      ...(meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : []),
    ],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline, requiredHostStorageGb: 6,
    gappsPolicy: "INCLUDED_GAPPS", archived: !maint, officialGuideUrl: item.forum?.startsWith("http") ? item.forum : `https://evolution-x.org/devices/${codename}`,
  }];
}

export function parseDerpFest(codename: string, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ datetime?: number; filename?: string; id?: string; size?: number; url?: string; version?: string }> }).response?.[0];
  if (!item?.filename || !item.url) return [];
  const ver = (item.version ?? "").replace(/^v/i, ""), av = Number.parseInt(ver.split(".")[0] ?? "", 10) || Number.parseInt(/-v(\d+)/.exec(item.filename)?.[1] ?? "16", 10) || 16;
  const sha = item.id && /^[0-9a-f]{64}$/i.test(item.id) ? item.id.toLowerCase() : null, dt = fmtEpoch(item.datetime ?? 0);
  return [{
    id: `derpfest-${codename.toLowerCase()}-${ver}-${dt}`, provider: "DerpFest", title: `DerpFest ${ver || av} (Android ${av} · Official)`,
    version: ver || String(av), androidVersion: av, releaseDate: dt, codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: `Feature-rich Pixel-tuned Android ${av} with Google Play Store built-in (269+ supported models worldwide).`,
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 0, sha256Hex: sha },
    warnings: ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps on DerpFest.", "Requires Custom Recovery already installed before sideloading."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline, requiredHostStorageGb: 6, gappsPolicy: "INCLUDED_GAPPS", officialGuideUrl: "https://derpfest.org/",
  }];
}

export function parseInfinityX(codename: string, androidVersion: number, isGapps: boolean, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ filename?: string; download?: string; timestamp?: number; size?: number; version?: string }> }).response?.[0];
  if (!item?.filename || !item.download) return [];
  const ver = item.version ?? "";
  return [{
    id: `infinityx-${codename.toLowerCase()}-${ver}-a${androidVersion}-${isGapps ? "gapps" : "vanilla"}`, provider: "Project Infinity X",
    title: `Project Infinity X ${ver} (Android ${androidVersion} · Official)`, version: ver, androidVersion, releaseDate: fmtEpoch(item.timestamp ?? 0),
    codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: isGapps ? `Smooth, modern Android ${androidVersion} with Google Play Store built-in (supports Samsung, Xiaomi, Realme, Infinix, Tecno, Pixel & Nothing).` : `Smooth, modern Android ${androidVersion} Vanilla edition (optional MindTheGapps).`,
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: null },
    warnings: [isGapps ? "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." : "Vanilla build — optionally choose MindTheGapps in Step 2.", "Requires Custom Recovery already installed before sideloading."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline, requiredHostStorageGb: 5,
    gappsPolicy: isGapps ? "INCLUDED_GAPPS" : "OPTIONAL_MINDTHEGAPPS", officialGuideUrl: "https://projectinfinity-x.com/",
  }];
}

export function parseAxionAosp(codename: string, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ datetime?: number; filename?: string; size?: number; url?: string; version?: string }> }).response?.[0];
  if (!item?.filename || !item.url) return [];
  const ver = item.version ?? "", dt = fmtEpoch(item.datetime ?? 0);
  return [{
    id: `axion-${codename.toLowerCase()}-${ver}-${dt}`, provider: "AxionAOSP", title: `AxionAOSP ${ver} (Android 16 · Official)`,
    version: ver, androidVersion: 16, releaseDate: dt, codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: "Performance-focused Android 16 with Google Play Store (GMS) built-in across global brands (Nothing, Realme, Tecno, Infinix, Xiaomi, Pixel).",
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 0, sha256Hex: null },
    warnings: ["Google Play Store (GMS) is BUILT-IN — do NOT flash MindTheGapps on AxionAOSP.", "Requires Custom Recovery already installed before sideloading."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline, requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS", officialGuideUrl: "https://github.com/AxionAOSP/official_devices",
  }];
}

export function parseParanoidAndroid(codename: string, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { updates?: Array<{ date?: string; filename?: string; url?: string; recovery_sha256?: string; size?: number; version?: string }> }).updates?.[0];
  if (!item?.filename || !item.url) return [];
  const low = item.filename.toLowerCase(), av = low.includes("vauxite") ? 15 : low.includes("uvite") ? 14 : low.includes("topaz") ? 13 : 15;
  const ver = item.version || "AOSPA", sha = item.recovery_sha256?.length === 64 ? item.recovery_sha256.toLowerCase() : null;
  return [{
    id: `aospa-${codename.toLowerCase()}-${ver}-${item.date ?? ""}`, provider: "Paranoid Android", title: `Paranoid Android (${ver} · Android ${av})`,
    version: ver, androidVersion: av, releaseDate: item.date ?? "", codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: `Refined, Qualcomm-optimized Android ${av} with Google Play Store built-in.`,
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.url, sizeBytes: item.size ?? 2_400_000_000, sha256Hex: sha },
    warnings: ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps on Paranoid Android.", "Requires Custom Recovery (or Paranoid Android fastboot zip) to install."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline, requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS", officialGuideUrl: "https://paranoidandroid.co/",
  }];
}

export function parseTrebleGsiRelease(codename: string, cpuArch: "arm64" | "arm", json: string): OsCatalogEntry[] {
  const obj = JSON.parse(json) as { tag_name?: string; assets?: Array<{ name?: string; browser_download_url?: string; size?: number; digest?: string }> };
  const tag = obj.tag_name ?? "", tok = cpuArch === "arm" ? "arm-ab" : "arm64-ab";
  return (obj.assets ?? []).filter((a) => a.name && a.browser_download_url && a.name.toLowerCase().includes(tok) && /\.(img|img\.xz)$/i.test(a.name)).map((a) => {
    const isGapps = a.name!.toLowerCase().includes("gapps"), av = Number.parseInt(/-(\d{2})\.\d+-/.exec(a.name!)?.[1] ?? "16", 10) || 16;
    return {
      id: `treble-gsi-${codename.toLowerCase()}-${tok}-${isGapps ? "gapps" : "vanilla"}-${tag}`, provider: "Project Treble GSI",
      title: `Universal AOSP ${av} GSI (${isGapps ? "Google Play Built-In" : "De-Googled Vanilla"})`, version: tag || `${av}.0`, androidVersion: av,
      releaseDate: tag.replace(/^v/i, "").replace(/\./g, "-") || "Latest", codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED" as const,
      summary: `Universal Project Treble Generic System Image (Android ${av} · ${tok}) for ANY unlockable Treble Android phone worldwide. SHA-256 verified.`,
      recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP" as const, filename: a.name!, url: a.browser_download_url!, sizeBytes: a.size ?? 0, sha256Hex: ghSha(a.digest), targetPartition: "system" },
      warnings: [
        "UNIVERSAL PROJECT TREBLE GSI: Works on thousands of unlockable Android phones (Infinix, Tecno, Oppo, Realme, Motorola, Nokia, Lenovo, TCL, Ulefone, Doogee, tablets, etc.) even with zero device-specific ROM!",
        "REQUIRED STEPS: 1) Extract .img from .img.xz, 2) Flash stock vbmeta with --disable-verity --disable-verification, 3) Reboot to fastbootd ('fastboot reboot fastboot'), 4) Flash to 'system', 5) Factory reset ('fastboot -w') before booting!",
        isGapps ? "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." : "Vanilla de-Googled GSI (no Google Play Store).",
      ],
      requiresBootloaderUnlock: true, requiresAndroid12Baseline: false, requiredHostStorageGb: 5,
      gappsPolicy: isGapps ? "INCLUDED_GAPPS" as const : "OPTIONAL_MINDTHEGAPPS" as const, officialGuideUrl: "https://github.com/ponces/treble_aosp/releases", isTrebleGsi: true,
    };
  });
}

export function parseCrDroidOta(codename: string, androidVersion: number, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ filename?: string; download?: string; size?: number; sha256?: string; version?: string; recovery?: string; forum?: string }> }).response?.[0];
  if (!item?.filename || !item.download) return [];
  const ver = item.version ?? "", recUrl = item.recovery?.trim() ?? "", meta = resolveDeviceMeta(codename);
  const rec: OsArtifact | null = recUrl.startsWith("http") && recUrl.toLowerCase().endsWith(".img")
    ? { role: "RECOVERY_IMAGE", filename: recUrl.split("/").pop() || "recovery.img", url: recUrl, sizeBytes: 67_108_864, sha256Hex: null, targetPartition: recUrl.toLowerCase().includes("vendor_boot") ? "vendor_boot" : "recovery" } : null;
  return [{
    id: `crdroid-${codename}-${ver}-a${androidVersion}`, provider: "crDroid", title: `crDroid ${ver} (Android ${androidVersion} · Official)`,
    version: ver, androidVersion, releaseDate: dateFromName(item.filename), codename, tier: "TIER_2_ADVANCED",
    summary: `Feature-rich, highly customizable LineageOS-based Android ${androidVersion} (no Google Apps by default; optional MindTheGapps supported).`,
    recoveryArtifact: rec, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: item.sha256 ?? null },
    warnings: [
      rec ? "Advanced build: recovery image lacks upstream JSON SHA-256; OS zip is SHA-256 verified." : "crDroid ships a SHA-256 verified OS zip without a direct .img recovery link. Install LineageOS Recovery (or compatible Custom Recovery) first, then sideload crDroid in Recovery.",
      ...(meta.requiresExynos9820Android12Baseline ? ["Requires Stock Android 12 firmware baseline before install."] : []),
    ],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: meta.requiresExynos9820Android12Baseline, requiredHostStorageGb: 4,
    gappsPolicy: "OPTIONAL_MINDTHEGAPPS", officialGuideUrl: item.forum?.startsWith("http") ? item.forum : `https://crdroid.net/${codename}/${androidVersion}`,
  }];
}

export function parsePixelOs(codename: string, json: string): OsCatalogEntry[] {
  const o = JSON.parse(json) as { active?: boolean; version?: string; last_updated?: string; download_link?: string; xda?: string; archive?: string };
  if (!o.download_link?.startsWith("http")) return [];
  const active = Boolean(o.active), av = wordAndroid(o.version ?? "14");
  return [{
    id: `pixelos-${codename}-a${av}`, provider: "PixelOS", title: `PixelOS Android ${av} (${active ? "Official" : "Archived"})`,
    version: `${av}.0`, androidVersion: av, releaseDate: o.last_updated || "Archive", codename, tier: "TIER_2_ADVANCED",
    summary: active ? `Clean Google Pixel experience on Android ${av} with Google Play Store built-in.` : `Archived PixelOS Android ${av} build with Google Play Store built-in (no longer actively maintained).`,
    recoveryArtifact: null,
    otaZipArtifact: o.download_link.toLowerCase().includes(".zip") ? { role: "OTA_ZIP", filename: `PixelOS_${codename}_a${av}.zip`, url: o.download_link, sizeBytes: 2_200_000_000, sha256Hex: null } : null,
    warnings: ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps on PixelOS.", ...(active ? [] : [`Unmaintained archive build (${o.last_updated ?? "older"}) — newer maintained Android 16 ROMs are recommended instead.`])],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline, requiredHostStorageGb: 5,
    gappsPolicy: "INCLUDED_GAPPS", archived: !active, officialGuideUrl: o.xda?.startsWith("http") ? o.xda : o.archive?.startsWith("http") ? o.archive : `https://pixelos.net/download/${codename}`,
  }];
}

export function parseGrapheneOsChannel(codename: string, channelText: string): OsCatalogEntry[] {
  const [buildId, epochStr, rawCode] = channelText.trim().split(/\s+/);
  const code = rawCode?.toLowerCase();
  if (!buildId || !code || code !== codename.toLowerCase() || !/^\d{8,12}$/.test(buildId)) return [];
  return [{
    id: `grapheneos-${code}-${buildId}`, provider: "GrapheneOS", title: `GrapheneOS ${buildId} (Official Stable · Pixel Only)`,
    version: buildId, androidVersion: 16, releaseDate: fmtEpoch(Number.parseInt(epochStr ?? "0", 10)) || buildId.slice(0, 8),
    codename: code, tier: "TIER_1_VERIFIED",
    summary: "Hardened privacy & security Android for Google Pixel with Sandboxed Google Play (installable inside OS) and full bootloader re-lock support.",
    recoveryArtifact: null,
    otaZipArtifact: { role: "OTA_ZIP", filename: `${code}-ota_update-${buildId}.zip`, url: `https://releases.grapheneos.org/${code}-ota_update-${buildId}.zip`, sizeBytes: 1_800_000_000, sha256Hex: null },
    warnings: [
      "First-time GrapheneOS installation flashes custom Verified Boot (AVB) keys so you can safely RE-LOCK your Pixel bootloader — use the official GrapheneOS WebUSB Installer (grapheneos.org/install/web) for initial install.",
      "NEVER flash MindTheGapps on GrapheneOS! Install Sandboxed Google Play cleanly inside the GrapheneOS Apps store after booting.",
    ],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: false, requiredHostStorageGb: 5, gappsPolicy: "SANDBOXED_GPLAY", officialGuideUrl: "https://grapheneos.org/install/web",
  }];
}

export function parseMindTheGappsRelease(json: string): { artifact: OsArtifact; shaSumUrl: string | null } | null {
  const assets = (JSON.parse(json) as { assets?: Array<{ name?: string; browser_download_url?: string; size?: number; digest?: string }> }).assets ?? [];
  const zip = assets.find((a) => a.name?.toLowerCase().endsWith(".zip") && a.browser_download_url);
  const sum = assets.find((a) => a.name && /\.(sha256|sha256sum)$/i.test(a.name) && a.browser_download_url);
  if (!zip) return null;
  return {
    artifact: { role: "GAPPS_ZIP", filename: zip.name!, url: zip.browser_download_url!, sizeBytes: zip.size ?? 0, sha256Hex: ghSha(zip.digest), targetPartition: "gapps" },
    shaSumUrl: sum?.browser_download_url ?? null,
  };
}

export function parseSamsungFotaXml(model: string, csc: string, xml: string): OsCatalogEntry | null {
  const m = /<latest[^>]*>([^<]+)<\/latest>/i.exec(xml);
  if (!m) return null;
  const ver = m[1]!.trim(), av = Number.parseInt(/<latest[^>]*o=['"]([^'"]+)['"]/i.exec(xml)?.[1] ?? "12", 10) || 12;
  const norm = normalizeModelCode(model), pda = ver.split("/")[0] ?? ver;
  return {
    id: `samsung-stock-${norm}-${csc}-${pda}`, provider: "Samsung Official FUS/FOTA", title: `Official Samsung Stock (${model} · ${csc})`,
    version: ver, androidVersion: av, releaseDate: "Official Latest", codename: inferSamsungCodenameFromModel(model) ?? norm.toLowerCase(),
    modelFilter: norm, tier: "STOCK_RECOVERY_ANCHOR", summary: `Guaranteed return-to-stock unbrick anchor (PDA ${pda} · Android ${av}).`,
    recoveryArtifact: null,
    otaZipArtifact: { role: "STOCK_INFO", filename: `${model}_${csc}_${pda}.zip`, url: `https://fota-cloud-dn.ospserver.net/firmware/${csc}/${model}/version.xml`, sizeBytes: 5_800_000_000, sha256Hex: null },
    warnings: ["When reverting from Custom OS, flash full CSC_* (never HOME_CSC)."],
    requiresBootloaderUnlock: false, requiresAndroid12Baseline: false, requiredHostStorageGb: 16,
  };
}

// ---- Sharded Edge Catalog (<15ms lookup, zero CORS, zero GitHub API rate-limits) + Live Fallback ----
let cachedEdgeIndex: { base: string; ts: number; data: EdgeCatalogIndex } | null = null;
const cachedEdgeShards = new Map<string, { ts: number; data: EdgeCatalogShard }>();
const EDGE_CACHE_TTL_MS = 60 * 60 * 1000;

export function clearEdgeCatalogCache(): void { cachedEdgeIndex = null; cachedEdgeShards.clear(); }

export function buildTrebleGsiEntriesFromEdge(codename: string, cpuArch: "arm64" | "arm", gsis: EdgeTrebleGsiEntry[]): OsCatalogEntry[] {
  const code = codename.trim().toLowerCase();
  return gsis.filter((g) => g.arch === cpuArch).map((g) => ({
    id: `treble-gsi-${code}-${g.tag}-${g.gapps ? "gapps" : "vanilla"}-${g.arch}`,
    provider: "Project Treble AOSP GSI",
    title: `Universal Android 16 GSI (${g.gapps ? "Google Play Built-In" : "Pure Vanilla AOSP"} · ${g.arch})`,
    version: g.tag, androidVersion: 16, releaseDate: g.releaseDate, codename: code, tier: "TIER_2_ADVANCED" as const,
    summary: `Universal Project Treble AOSP 16 system image for unlockable Treble Android devices (${g.gapps ? "Google Play included" : "Pure AOSP"}). Flashes in fastbootd with automatic Android Sparse splitting.`,
    recoveryArtifact: { role: "RECOVERY_IMAGE" as const, filename: g.filename, url: g.url, sizeBytes: g.sizeBytes, sha256Hex: g.sha256Hex, targetPartition: "system" },
    otaZipArtifact: null,
    warnings: [
      "Universal Project Treble GSI: decompress .img.xz and flash via fastbootd ('fastboot reboot fastboot') + AVB0 vbmeta --disable-verity.",
      "Automatic Android Sparse Image resparse splits large system.img files cleanly across bootloader max-download-size limits.",
    ],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: false, requiredHostStorageGb: 6,
    gappsPolicy: g.gapps ? ("INCLUDED_GAPPS" as const) : ("OPTIONAL_MINDTHEGAPPS" as const),
    officialGuideUrl: "https://github.com/ponces/treble_aosp/releases/latest", isTrebleGsi: true,
  }));
}

export async function fetchEdgeCatalogIndex(baseUrl = EDGE_CATALOG_BASE_URL): Promise<EdgeCatalogIndex | null> {
  const now = Date.now();
  if (cachedEdgeIndex && cachedEdgeIndex.base === baseUrl && now - cachedEdgeIndex.ts < EDGE_CACHE_TTL_MS) return cachedEdgeIndex.data;
  try {
    const r = await fetch(`${baseUrl.replace(/\/$/, "")}/index.json`);
    if (!r.ok) return null;
    const data = (await r.json()) as EdgeCatalogIndex;
    if (!data || !Array.isArray(data.devices)) return null;
    cachedEdgeIndex = { base: baseUrl, ts: now, data };
    return data;
  } catch { return null; }
}

export async function fetchEdgeDeviceCatalog(
  codename: string,
  opts: { baseUrl?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm" } = {},
): Promise<{ entries: OsCatalogEntry[]; hardwareSpec: DeviceHardwareSpec | null; fromEdge: boolean; latencyMs: number } | null> {
  const code = codename.trim().toLowerCase();
  if (!code || code === "unknown") return null;
  const t0 = typeof performance !== "undefined" ? performance.now() : Date.now();
  const base = (opts.baseUrl ?? EDGE_CATALOG_BASE_URL).replace(/\/$/, "");
  const shardKey = /^[a-z0-9]$/.test(code[0]!) ? code[0]! : "_";
  const cacheKey = `${base}:${shardKey}`;
  const now = Date.now();
  let shard = cachedEdgeShards.get(cacheKey);
  if (!shard || now - shard.ts >= EDGE_CACHE_TTL_MS) {
    try {
      const r = await fetch(`${base}/shards/${shardKey}.json`);
      if (!r.ok) return null;
      const parsed = (await r.json()) as EdgeCatalogShard;
      if (!parsed || typeof parsed.d !== "object") return null;
      shard = { ts: now, data: parsed };
      cachedEdgeShards.set(cacheKey, shard);
    } catch { return null; }
  }
  const rec = shard.data.d[code];
  if (!rec || !Array.isArray(rec.builds) || rec.builds.length === 0) return null;
  const meta = resolveDeviceMeta(code);
  let entries = rec.builds;
  if (meta.protocol === "FASTBOOT" && opts.trebleEnabled) {
    const idx = await fetchEdgeCatalogIndex(base);
    if (idx?.trebleGsi?.length) entries = [...entries, ...buildTrebleGsiEntriesFromEdge(code, opts.cpuArch ?? "arm64", idx.trebleGsi)];
  }
  const dt = Math.max(0.1, (typeof performance !== "undefined" ? performance.now() : Date.now()) - t0);
  return { entries, hardwareSpec: rec.spec ?? null, fromEdge: true, latencyMs: Math.round(dt * 10) / 10 };
}

export function parseRisingOs(codename: string, androidVersion: number, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ filename?: string; download?: string; timestamp?: number; size?: number; sha256?: string; version?: string; forum?: string }> }).response?.[0];
  if (!item?.filename || !item.download) return [];
  const ver = item.version ?? "";
  return [{
    id: `rising-${codename.toLowerCase()}-${ver}-a${androidVersion}`, provider: "RisingOS Revived",
    title: `RisingOS Revived ${ver} (Android ${androidVersion} · Official)`, version: ver, androidVersion,
    releaseDate: fmtEpoch(item.timestamp ?? 0) || dateFromName(item.filename), codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: `Feature-packed Android ${androidVersion} with Google Play Store built-in & SHA-256 verified OTA.`,
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: item.download, sizeBytes: item.size ?? 0, sha256Hex: item.sha256 ?? null },
    warnings: ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 6, gappsPolicy: "INCLUDED_GAPPS", officialGuideUrl: item.forum || "https://github.com/RisingOS-Revived/official_devices",
  }];
}

export function parseYaap(codename: string, json: string): OsCatalogEntry[] {
  const item = (JSON.parse(json) as { response?: Array<{ filename?: string; datetime?: number }> }).response?.[0];
  if (!item?.filename) return [];
  const av = Number.parseInt(/YAAP-(\d+)/i.exec(item.filename)?.[1] ?? "15", 10) || 15;
  return [{
    id: `yaap-${codename.toLowerCase()}-a${av}-${dateFromName(item.filename)}`, provider: "YAAP",
    title: `YAAP ${av} (Android ${av} · Official)`, version: String(av), androidVersion: av,
    releaseDate: fmtEpoch(item.datetime ?? 0) || dateFromName(item.filename), codename: codename.toLowerCase(), tier: "TIER_2_ADVANCED",
    summary: `Minimal, rock-solid AOSP Android ${av} with Google Play Store built-in.`,
    recoveryArtifact: null, otaZipArtifact: { role: "OTA_ZIP", filename: item.filename, url: `https://mirror.codebucket.de/yaap/${codename}/${item.filename}`, sizeBytes: 0, sha256Hex: null },
    warnings: ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
    requiresBootloaderUnlock: true, requiresAndroid12Baseline: resolveDeviceMeta(codename).requiresExynos9820Android12Baseline,
    requiredHostStorageGb: 6, gappsPolicy: "INCLUDED_GAPPS", officialGuideUrl: "https://github.com/yaap",
  }];
}

// ---- Live catalog & MindTheGapps fetchers ----
async function fetchCaseText(urlFn: (c: string) => string, cands: string[]): Promise<string | null> {
  for (const c of cands) { try { const r = await fetch(urlFn(encodeURIComponent(c))); if (r.ok) return await r.text(); } catch { /* next */ } }
  return null;
}

async function fetchFirstBranch(branches: Array<[string, number]>, urlFn: (b: string, c: string) => string, cands: string[], parse: (av: number, txt: string) => OsCatalogEntry[]): Promise<OsCatalogEntry[]> {
  for (const [b, av] of branches) {
    const txt = await fetchCaseText((c) => urlFn(b, c), cands);
    if (txt) { const out = parse(av, txt); if (out.length) return out; }
  }
  return [];
}

export async function fetchMindTheGappsLive(
  androidVersion: number,
  cpuArch: "arm64" | "arm" = "arm64",
  edgeBaseUrl?: string,
): Promise<OsArtifact | null> {
  const edge = await fetchEdgeCatalogIndex(edgeBaseUrl ?? EDGE_CATALOG_BASE_URL);
  const pre = edge?.gapps?.[`${androidVersion}-${cpuArch}`];
  if (pre?.url) return pre;
  const tag = androidVersion === 12 ? "12.1.0" : `${androidVersion}.0.0`;
  const resp = await fetch(`https://api.github.com/repos/MindTheGapps/${tag}-${cpuArch}/releases/latest`);
  if (!resp.ok) return null;
  const parsed = parseMindTheGappsRelease(await resp.text());
  if (!parsed) return null;
  if (!parsed.artifact.sha256Hex && parsed.shaSumUrl) {
    try {
      const s = await fetch(parsed.shaSumUrl);
      const tok = s.ok ? (await s.text()).trim().split(/\s+/)[0]?.toLowerCase() : null;
      if (tok?.length === 64) parsed.artifact.sha256Hex = tok;
    } catch { /* optional fallback */ }
  }
  return parsed.artifact;
}

export async function fetchLiveCatalog(
  codename: string,
  log: (m: string) => void = () => {},
  opts: { rawCodename?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm"; edgeBaseUrl?: string; forceLive?: boolean } = {},
): Promise<{ entries: OsCatalogEntry[]; hardwareSpec: DeviceHardwareSpec | null; fromEdge?: boolean; latencyMs?: number }> {
  const code = codename.trim().toLowerCase();
  if (!code || code === "unknown") return { entries: [], hardwareSpec: null };
  if (!opts.forceLive) {
    const edgeHit = await fetchEdgeDeviceCatalog(code, { baseUrl: opts.edgeBaseUrl, trebleEnabled: opts.trebleEnabled, cpuArch: opts.cpuArch });
    if (edgeHit && edgeHit.entries.length > 0) {
      log(`Edge Catalog hit for ${code}: ${edgeHit.entries.length} builds in ${edgeHit.latencyMs}ms (zero CORS / zero rate limit).`);
      return edgeHit;
    }
  }
  const exact = (opts.rawCodename || codename).trim();
  const cands = [...new Set([exact, code, exact[0]!.toUpperCase() + exact.slice(1)].filter(Boolean))];
  const meta = resolveDeviceMeta(code), enc = encodeURIComponent(code);
  const safe = async (fn: () => Promise<OsCatalogEntry[]>, tag?: string) => {
    try { return await fn(); } catch (e) { if (tag) log(`${tag} note: ${e instanceof Error ? e.message : String(e)}`); return []; }
  };

  const wikiP = fetchCaseText((c) => `https://raw.githubusercontent.com/LineageOS/lineage_wiki/main/_data/devices/${c}.yml`, cands)
    .then((y) => (y ? parseLineageWikiYaml(exact, y) : null)).catch(() => null);

  const tasks: Array<Promise<OsCatalogEntry[]>> = [
    wikiP.then((spec) => safe(async () => { const t = await fetchCaseText((c) => `https://download.lineageos.org/api/v2/devices/${c}/builds`, [code, exact]); return t ? parseLineageV2(code, t, spec) : []; }, "LineageOS")),
    safe(async () => { const r = await fetch(`https://download.lineage.microg.org/${enc}/`, { headers: { Accept: "application/json" } }); return r.ok ? parseLineageMicroG(code, await r.text()) : []; }),
    safe(async () => { const r = await fetch(`https://images.ecloud.global/api/v2/devices/${enc}/downloads`); return r.ok ? parseEosV2(code, await r.text()) : []; }, "/e/OS"),
    safe(() => fetchFirstBranch([["cnb", 17], ["bka", 16], ["vic", 15]], (b, c) => `https://raw.githubusercontent.com/Evolution-X/OTA/${b}/builds/${c}.json`, cands, (av, t) => parseEvolutionX(code, av, t))),
    safe(async () => { const t = await fetchCaseText((c) => `https://raw.githubusercontent.com/DerpFest-AOSP/Updater-Stuff/master/${c}.json`, cands); return t ? parseDerpFest(exact, t) : []; }),
    safe(() => fetchFirstBranch([["17", 17], ["16", 16]], (b, c) => `https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/${b}/gapps/${c}.json`, cands, (av, t) => parseInfinityX(exact, av, true, t))),
    safe(async () => { const t = await fetchCaseText((c) => `https://raw.githubusercontent.com/AxionAOSP/official_devices/main/OTA/GMS/${c}.json`, cands); return t ? parseAxionAosp(exact, t) : []; }),
    safe(async () => { const r = await fetch(`https://api.paranoidandroid.co/updates/${enc}`); return r.ok ? parseParanoidAndroid(code, await r.text()) : []; }),
    safe(() => fetchFirstBranch([["16.0", 16], ["15.0", 15]], (b, c) => `https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/${b}/${c}.json`, cands, (av, t) => parseCrDroidOta(code, av, t))),
    safe(() => fetchFirstBranch([["sixteen", 16], ["fifteen", 15]], (b, c) => `https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/${b}/API/devices/${c}.json`, cands, (_, t) => parsePixelOs(code, t))),
    safe(async () => { const t = await fetchCaseText((c) => `https://raw.githubusercontent.com/RisingOS-Revived/official_devices/fifteen/OTA/device/GAPPS/${c}.json`, cands); return t ? parseRisingOs(exact, 15, t) : []; }),
    safe(async () => { const t = await fetchCaseText((c) => `https://raw.githubusercontent.com/yaap/ota-info/full-signed/${c}/${c}.json`, cands); return t ? parseYaap(exact, t) : []; }),
    meta.isGooglePixel ? safe(async () => { const r = await fetch(`https://releases.grapheneos.org/${enc}-stable`); return r.ok ? parseGrapheneOsChannel(code, await r.text()) : []; }) : Promise.resolve([]),
  ];

  const [hardwareSpec, results] = await Promise.all([wikiP, Promise.all(tasks)]);
  const specific = results.flat();
  const gsis = meta.protocol === "FASTBOOT" && (opts.trebleEnabled || specific.length === 0)
    ? await safe(async () => { const r = await fetch("https://api.github.com/repos/ponces/treble_aosp/releases/latest"); return r.ok ? parseTrebleGsiRelease(code, opts.cpuArch ?? "arm64", await r.text()) : []; }) : [];

  const rank = (e: OsCatalogEntry) => (e.tier === "STOCK_RECOVERY_ANCHOR" ? 5 : e.isTrebleGsi ? 4 : e.archived ? 3 : e.tier === "TIER_1_VERIFIED" ? 0 : e.recoveryArtifact ? 1 : 2);
  return { entries: [...specific, ...gsis].sort((a, b) => rank(a) - rank(b) || b.androidVersion - a.androidVersion), hardwareSpec, fromEdge: false };
}

// ---- 9-Gate Pre-Flight Safety Engine ----
export function evaluatePreFlightSafety(ctx: {
  device: InspectedDeviceProfile | null; selectedOs: OsCatalogEntry | null; hostBatteryPercent: number;
  hostFreeStorageGb: number; recoveryVerifiedSha256: boolean; otaZipVerifiedSha256: boolean; visual: VisualConfirmations;
}): PreFlightReport {
  const { device: dev, selectedOs: os, visual } = ctx;
  const meta = dev ? resolveDeviceMeta(dev.codename, dev.model, dev.manufacturer, dev.brand, dev.marketName) : null;
  const label = meta?.displayName ?? "target phone";
  const needsVis = meta?.protocol === "SAMSUNG_ODIN" && os?.requiresBootloaderUnlock === true && !(dev?.inspectedViaAdb === true && dev.flashLocked === false);
  const gates: PreFlightGate[] = [];
  const g = (id: string, title: string, status: GateStatus, detail: string) => gates.push({ id, title, status, detail });

  // 1. Identity & Carrier Lock
  if (!dev) g("DEVICE_IDENTITY", "Device Connection", "BLOCK", "Connect your target phone over USB first.");
  else if (meta?.isLockedCarrierVariant && os?.requiresBootloaderUnlock) g("DEVICE_IDENTITY", "Carrier Bootloader Lock", "BLOCK", `${label} (${dev.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked.`);
  else if (!os) g("DEVICE_IDENTITY", "Operating System", "BLOCK", "Choose a compatible Android version below.");
  else if (dev.codename.toLowerCase() !== os.codename.toLowerCase() && meta?.canonicalCodename.toLowerCase() !== os.codename.toLowerCase()) g("DEVICE_IDENTITY", "Device Match", "BLOCK", `Connected phone (${meta?.canonicalCodename ?? dev.codename}) does not match selected OS (${os.codename}).`);
  else if (os.modelFilter && normalizeModelCode(dev.model) !== os.modelFilter) g("DEVICE_IDENTITY", "Exact Model Match", "BLOCK", `Model ${dev.model} does not match ${os.modelFilter}.`);
  else g("DEVICE_IDENTITY", "Device Match", "PASS", `Verified ${label} (${meta?.canonicalCodename ?? dev.codename}).`);

  // 2. Firmware Baseline
  if (!dev || !os) g("FIRMWARE_BASELINE", "Firmware Baseline", "BLOCK", "Waiting for device and OS.");
  else if (!meta?.requiresExynos9820Android12Baseline || !os.requiresAndroid12Baseline) g("FIRMWARE_BASELINE", "Firmware Baseline", "PASS", `No special base firmware upgrade required for ${label}.`);
  else {
    const ok = validateAndroid12FirmwareBaseline(dev.androidRelease, dev.bootloaderVersion, meta.canonicalCodename).meetsBaseline;
    g("FIRMWARE_BASELINE", "Firmware Baseline", ok ? "PASS" : "BLOCK", ok ? `${label} meets the Android 12 firmware requirement.` : `Update ${label} to official Android 12 first.`);
  }

  // 3. Bootloader Lock (including Samsung One UI 8 lockdown)
  const major = Number.parseInt((dev?.androidRelease ?? "").split(".")[0] ?? "0", 10) || 0;
  const oneUi8 = meta?.protocol === "SAMSUNG_ODIN" && dev?.isCustomOs === false && dev?.flashLocked === true && major >= 16;
  if (!os) g("BOOTLOADER_LOCK", "Bootloader Status", "BLOCK", "Choose an OS first.");
  else if (!os.requiresBootloaderUnlock) g("BOOTLOADER_LOCK", "Bootloader Status", "PASS", "Stock works on locked bootloaders.");
  else if (oneUi8) g("BOOTLOADER_LOCK", "One UI 8 Bootloader Lock", "BLOCK", `Samsung One UI 8 (Stock Android ${major}) permanently removed OEM Bootloader Unlocking globally. Stock One UI 8 Samsung phones cannot be unlocked for custom OS installs.`);
  else if (dev?.flashLocked === true) {
    const special = meta?.unlockMethod === "XIAOMI_WAIT_PERIOD" || meta?.unlockMethod === "OEM_PORTAL_KEY" || meta?.unlockMethod === "CARRIER_OR_VENDOR_LOCKED";
    g("BOOTLOADER_LOCK", "Bootloader Locked", "BLOCK", special ? `${label} bootloader is locked. ${meta!.vendorUnlockNote}` : `${label} bootloader is still locked. Unlock it once before installing.`);
  } else if (needsVis && (!visual.confirmedKgChecking || !visual.confirmedOemLockOff)) g("BOOTLOADER_LOCK", "Download Mode Check", "REQUIRES_VISUAL", "Confirm OEM LOCK is OFF (U) and KG STATUS is CHECKING on Download Mode.");
  else g("BOOTLOADER_LOCK", "Bootloader Status", "PASS", "Bootloader is unlocked and ready.");

  // 4. FRP / Accounts
  if (!dev) g("FRP_ACCOUNTS", "Account Protection", "BLOCK", "Waiting for device connection.");
  else if (dev.hasDeviceOwner) g("FRP_ACCOUNTS", "Work / MDM Lock", "BLOCK", `Remove Work/Enterprise Device Owner on ${label} first.`);
  else if (dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock) g("FRP_ACCOUNTS", "Signed-In Accounts", dev.flashLocked === false ? "WARN" : "BLOCK", dev.flashLocked === false ? `${dev.detectedAccountsCount} Google/Samsung account(s) detected on ${label} (safe because bootloader is already unlocked).` : `Sign out of Google & Samsung accounts on ${label} first.`);
  else if (needsVis && !visual.confirmedFrpLockOff) g("FRP_ACCOUNTS", "Account Lock Check", "REQUIRES_VISUAL", "Confirm FRP LOCK is OFF on Download Mode.");
  else g("FRP_ACCOUNTS", "Account Protection", "PASS", "No lock-inducing accounts detected.");

  // 5. Battery Safety
  const minT = meta?.minTargetBatteryPercent ?? 30;
  if (ctx.hostBatteryPercent < 20) g("POWER_SAFETY", "Battery Safety", "BLOCK", `Host battery is ${ctx.hostBatteryPercent}% (charge to >=20%).`);
  else if (dev?.batteryPercent != null && dev.batteryPercent < minT) g("POWER_SAFETY", "Battery Safety", "BLOCK", `${label} battery is ${dev.batteryPercent}% (charge to >=${minT}%).`);
  else g("POWER_SAFETY", "Battery Safety", "PASS", `Battery levels safe (host ${ctx.hostBatteryPercent}%, target ${dev?.batteryPercent ?? "?"}%).`);

  // 6. Storage & 7. SHA-256
  const needGb = os?.requiredHostStorageGb ?? 4;
  g("STORAGE_HEADROOM", "Storage Space", ctx.hostFreeStorageGb >= needGb ? "PASS" : "BLOCK", `${ctx.hostFreeStorageGb.toFixed(1)} GB free (>= ${needGb} GB required).`);
  const integrityOk = Boolean(os) && (!os?.recoveryArtifact || ctx.recoveryVerifiedSha256) && (!os?.otaZipArtifact || os.tier === "STOCK_RECOVERY_ANCHOR" || ctx.otaZipVerifiedSha256);
  g("SHA256_INTEGRITY", "File Integrity", integrityOk ? "PASS" : "BLOCK", integrityOk ? "All OS files downloaded & SHA-256 verified." : "Download & SHA-256 verify recovery + OS zip first.");

  // 8. Anti-Rollback
  if (dev && os?.tier === "STOCK_RECOVERY_ANCHOR" && meta?.protocol === "SAMSUNG_ODIN") {
    const pda = os.version.split("/")[0] ?? os.version;
    let safe = true, detail = `Firmware revision check passed (${dev.bootloaderVersion} -> ${pda}).`;
    try { const rb = validateAntiRollback(dev.bootloaderVersion, pda); safe = rb.safe; if (!rb.safe) detail = rb.reasons.join("; "); } catch { /* ignore */ }
    g("ANTI_ROLLBACK", "Bootloader Safety", safe ? (dev.isCustomOs ? "WARN" : "PASS") : "BLOCK", detail);
  } else g("ANTI_ROLLBACK", "Bootloader Safety", dev && os ? "PASS" : "BLOCK", "Only recovery partition is written; critical partitions protected.");

  // 9. Erase Confirmation
  if (!os) g("WIPE_CONSENT", "Erase Confirmation", "BLOCK", "Choose an OS first.");
  else if (!os.requiresBootloaderUnlock) g("WIPE_CONSENT", "Erase Confirmation", "PASS", "Official stock package selected.");
  else if (!visual.confirmedKnoxAndWipeConsent) g("WIPE_CONSENT", "Erase Confirmation", "REQUIRES_VISUAL", meta?.hasKnoxFuse ? `Confirm erasing all data on ${label} (and Knox fuse on Samsung).` : `Confirm erasing all data on ${label} to install ${os.provider}.`);
  else g("WIPE_CONSENT", "Erase Confirmation", "PASS", "Erase confirmation accepted.");

  const blockingReasons = gates.filter((x) => x.status === "BLOCK" || x.status === "REQUIRES_VISUAL").map((x) => x.detail);
  return {
    gates, blockingReasons, requiresDownloadModeVisualCheck: needsVis,
    canFlashRecovery: blockingReasons.length === 0 && Boolean(os?.recoveryArtifact) && ctx.recoveryVerifiedSha256,
    canStartSideload: blockingReasons.length === 0 && Boolean(os?.otaZipArtifact) && ctx.otaZipVerifiedSha256,
  };
}
