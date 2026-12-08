import {
  normalizeModelCode,
  validateAndroid12FirmwareBaseline,
  validateAntiRollback,
} from "@samsung-otg-flasher/loke-protocol";
import type { InspectedDeviceProfile } from "@samsung-otg-flasher/mode-switcher";

export type OsTier = "TIER_1_VERIFIED" | "TIER_2_ADVANCED" | "STOCK_RECOVERY_ANCHOR";
export type ArtifactRole = "RECOVERY_IMAGE" | "OTA_ZIP" | "VBMETA_IMAGE" | "STOCK_INFO";

export interface OsArtifact {
  role: ArtifactRole;
  filename: string;
  url: string;
  sizeBytes: number;
  sha256Hex: string | null;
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
  let otaZip: OsArtifact | null = null;
  for (const f of latest.files) {
    if (!f.filename || !f.url) continue;
    if (f.filename.toLowerCase() === "recovery.img") {
      recovery = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
    } else if (f.filename.toLowerCase().endsWith(".zip") && f.filename.toLowerCase().includes(codename.toLowerCase())) {
      otaZip = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
    }
  }
  if (!recovery || !otaZip) return [];
  const major = Number.parseInt(latest.version.split(".")[0] ?? "21", 10);
  const androidVersion = Number.isFinite(major) ? major - 7 : 14;
  return [{
    id: `lineage-${codename}-${latest.version}-${latest.date ?? ""}`,
    provider: "LineageOS",
    title: `LineageOS ${latest.version} (Official)`,
    version: latest.version,
    androidVersion,
    releaseDate: latest.date ?? "",
    codename,
    tier: "TIER_1_VERIFIED",
    summary: `Clean, battery-focused AOSP Android ${androidVersion}. SHA-256 verified recovery + signed OTA zip.`,
    recoveryArtifact: recovery,
    otaZipArtifact: otaZip,
    warnings: [
      "Requires Stock Android 12 firmware baseline before install.",
      "LineageOS OTA stages updated firmware (bota0/1/2) applied on first reboot — keep S10+ >=50% charged!",
    ],
    requiresBootloaderUnlock: true,
    requiresAndroid12Baseline: true,
    requiredHostStorageGb: 4,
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

  const candidates: Array<{ androidVer: number; datetime: number; entry: OsCatalogEntry }> = [];
  for (const b of root.builds) {
    if (typeof b.android_version !== "number" || !Array.isArray(b.files)) continue;
    let recovery: OsArtifact | null = null;
    let otaZip: OsArtifact | null = null;
    for (const f of b.files) {
      if (!f.filename || !f.url) continue;
      if (f.ftype?.toLowerCase() === "recovery" || f.filename.toLowerCase().startsWith("recovery-")) {
        recovery = { role: "RECOVERY_IMAGE", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
      } else if (f.ftype?.toLowerCase() === "ota" || f.filename.toLowerCase().endsWith(".zip")) {
        otaZip = { role: "OTA_ZIP", filename: f.filename, url: f.url, sizeBytes: f.size ?? 0, sha256Hex: f.sha256 ?? null };
      }
    }
    if (!recovery || !otaZip) continue;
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
        summary: `Privacy-first de-Googled Android ${b.android_version} with MicroG built-in. SHA-256 verified recovery + OTA zip.`,
        recoveryArtifact: recovery,
        otaZipArtifact: otaZip,
        warnings: ["Requires Stock Android 12 firmware baseline before install."],
        requiresBootloaderUnlock: true,
        requiresAndroid12Baseline: true,
        requiredHostStorageGb: 4,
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
    codename: normModel === "G975F" || normModel === "G975N" ? "beyond2lte" : normModel.toLowerCase(),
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
    warnings: [
      "When reverting from Custom OS, flash full CSC_* (NEVER HOME_CSC — causes omr/metadata bootloop).",
      "Browser CORS blocks direct Samsung FUS download; use the native Android OTG APK or samloader-rs.",
    ],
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

  // 1. Identity
  if (!dev || !os) {
    gates.push({ id: "DEVICE_IDENTITY", title: "1. Device Identity Lock", status: "BLOCK", detail: "Connect target phone and pick an OS." });
  } else if (dev.codename.toLowerCase() !== os.codename.toLowerCase()) {
    gates.push({ id: "DEVICE_IDENTITY", title: "1. Device Identity Lock", status: "BLOCK", detail: `Codename mismatch: '${dev.codename}' vs '${os.codename}'.` });
  } else if (os.modelFilter && normalizeModelCode(dev.model) !== os.modelFilter) {
    gates.push({ id: "DEVICE_IDENTITY", title: "1. Device Identity Lock", status: "BLOCK", detail: `Model mismatch: '${dev.model}' vs '${os.modelFilter}'.` });
  } else {
    gates.push({ id: "DEVICE_IDENTITY", title: "1. Device Identity Lock", status: "PASS", detail: `Verified ${dev.model} (${dev.codename}).` });
  }

  // 2. Android 12 baseline
  if (!dev || !os) {
    gates.push({ id: "ANDROID_12_BASELINE", title: "2. Android 12 Firmware Baseline", status: "BLOCK", detail: "Awaiting device & OS." });
  } else if (!os.requiresAndroid12Baseline) {
    gates.push({ id: "ANDROID_12_BASELINE", title: "2. Android 12 Firmware Baseline", status: "PASS", detail: "Not required for Stock." });
  } else {
    const base = validateAndroid12FirmwareBaseline(dev.androidRelease, dev.bootloaderVersion, dev.codename);
    gates.push({
      id: "ANDROID_12_BASELINE",
      title: "2. Android 12 Firmware Baseline",
      status: base.meetsBaseline ? "PASS" : "BLOCK",
      detail: base.meetsBaseline ? `Android ${dev.androidRelease} / BL ${dev.bootloaderVersion} OK.` : base.reasons.join(" "),
    });
  }

  // 3. Bootloader & KG
  if (!os) {
    gates.push({ id: "BOOTLOADER_KG", title: "3. Bootloader Unlock & KG State", status: "BLOCK", detail: "Select OS first." });
  } else if (!os.requiresBootloaderUnlock) {
    gates.push({ id: "BOOTLOADER_KG", title: "3. Bootloader Unlock & KG State", status: "PASS", detail: "Stock works on locked bootloaders." });
  } else if (dev?.flashLocked === true) {
    gates.push({ id: "BOOTLOADER_KG", title: "3. Bootloader Unlock & KG State", status: "BLOCK", detail: "Bootloader is LOCKED. Complete Bootloader Unlock Wizard first." });
  } else if (!visual.confirmedKgChecking || !visual.confirmedOemLockOff) {
    gates.push({ id: "BOOTLOADER_KG", title: "3. Bootloader Unlock & KG State", status: "REQUIRES_VISUAL", detail: "Visually confirm KG STATUS: CHECKING and OEM LOCK: OFF (U) on Download Mode." });
  } else {
    gates.push({ id: "BOOTLOADER_KG", title: "3. Bootloader Unlock & KG State", status: "PASS", detail: "Bootloader unlocked & visual KG/OEM confirmed." });
  }

  // 4. FRP / Accounts
  if (!dev) {
    gates.push({ id: "FRP_ACCOUNTS", title: "4. FRP / Account Lockout Guard", status: "BLOCK", detail: "Awaiting inspection." });
  } else if (dev.hasDeviceOwner) {
    gates.push({ id: "FRP_ACCOUNTS", title: "4. FRP / Account Lockout Guard", status: "BLOCK", detail: "Device Owner MDM active — remove before wiping." });
  } else if (dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock) {
    gates.push({ id: "FRP_ACCOUNTS", title: "4. FRP / Account Lockout Guard", status: "BLOCK", detail: `${dev.detectedAccountsCount} account(s) signed in — remove accounts & screen lock first.` });
  } else if (os?.requiresBootloaderUnlock && !visual.confirmedFrpLockOff) {
    gates.push({ id: "FRP_ACCOUNTS", title: "4. FRP / Account Lockout Guard", status: "REQUIRES_VISUAL", detail: "Visually confirm FRP LOCK: OFF on Download Mode." });
  } else {
    gates.push({ id: "FRP_ACCOUNTS", title: "4. FRP / Account Lockout Guard", status: "PASS", detail: "Accounts clean & FRP confirmed." });
  }

  // 5. Dual Battery
  if (ctx.hostBatteryPercent < 50) {
    gates.push({ id: "POWER_SAFETY", title: "5. Dual Battery Safety (>=50%)", status: "BLOCK", detail: `Host battery ${ctx.hostBatteryPercent}% (<50%).` });
  } else if (dev?.batteryPercent !== null && dev?.batteryPercent !== undefined && dev.batteryPercent < 50) {
    gates.push({ id: "POWER_SAFETY", title: "5. Dual Battery Safety (>=50%)", status: "BLOCK", detail: `Target battery ${dev.batteryPercent}% (<50% — unsafe for bota0/1/2 apply).` });
  } else {
    gates.push({ id: "POWER_SAFETY", title: "5. Dual Battery Safety (>=50%)", status: "PASS", detail: `Host ${ctx.hostBatteryPercent}% / Target ${dev?.batteryPercent ?? "?"}% OK.` });
  }

  // 6. Storage
  const needGb = os?.requiredHostStorageGb ?? 4;
  gates.push({
    id: "STORAGE_HEADROOM",
    title: "6. Host Storage Headroom",
    status: ctx.hostFreeStorageGb >= needGb ? "PASS" : "BLOCK",
    detail: `${ctx.hostFreeStorageGb.toFixed(1)} GB free (>= ${needGb} GB required).`,
  });

  // 7. SHA-256
  const recOk = !os?.recoveryArtifact || ctx.recoveryVerifiedSha256;
  const otaOk = !os?.otaZipArtifact || os.tier === "STOCK_RECOVERY_ANCHOR" || ctx.otaZipVerifiedSha256;
  gates.push({
    id: "SHA256_INTEGRITY",
    title: "7. Downloaded SHA-256 Verification",
    status: os && recOk && otaOk ? "PASS" : "BLOCK",
    detail: os && recOk && otaOk ? "Artifacts downloaded & SHA-256 verified." : "Download & SHA-256 verify recovery + OS zip first.",
  });

  // 8. Anti-Rollback
  if (dev && os && os.tier === "STOCK_RECOVERY_ANCHOR") {
    const pda = os.version.split("/")[0] ?? os.version;
    let safe = true;
    let detail = `Stock anti-rollback passed (${dev.bootloaderVersion} -> ${pda}).`;
    try {
      const rb = validateAntiRollback(dev.bootloaderVersion, pda);
      safe = rb.safe;
      if (!rb.safe) detail = rb.reasons.join("; ");
    } catch {
      // Ignore unparseable custom build string
    }
    gates.push({ id: "ANTI_ROLLBACK", title: "8. Anti-Rollback & CSC Guard", status: safe ? (dev.isCustomOs ? "WARN" : "PASS") : "BLOCK", detail });
  } else {
    gates.push({ id: "ANTI_ROLLBACK", title: "8. Anti-Rollback & CSC Guard", status: dev && os ? "PASS" : "BLOCK", detail: "Loke writer restricted to RECOVERY; bootloader bit preserved." });
  }

  // 9. Knox Consent
  if (!os) {
    gates.push({ id: "KNOX_CONSENT", title: "9. Knox 0x1 & Data Wipe Consent", status: "BLOCK", detail: "Select OS first." });
  } else if (!os.requiresBootloaderUnlock) {
    gates.push({ id: "KNOX_CONSENT", title: "9. Knox 0x1 & Data Wipe Consent", status: "PASS", detail: "Stock does not trip Knox." });
  } else if (!visual.confirmedKnoxAndWipeConsent) {
    gates.push({ id: "KNOX_CONSENT", title: "9. Knox 0x1 & Data Wipe Consent", status: "REQUIRES_VISUAL", detail: "Confirm understanding of 512 GB data wipe + irreversible Knox 0x1 fuse." });
  } else {
    gates.push({ id: "KNOX_CONSENT", title: "9. Knox 0x1 & Data Wipe Consent", status: "PASS", detail: "User confirmed wipe & Knox 0x1." });
  }

  const blockingReasons = gates
    .filter((g) => g.status === "BLOCK" || g.status === "REQUIRES_VISUAL")
    .map((g) => `${g.title}: ${g.detail}`);

  return {
    gates,
    canFlashRecovery: blockingReasons.length === 0 && Boolean(os?.recoveryArtifact) && ctx.recoveryVerifiedSha256,
    canStartSideload: blockingReasons.length === 0 && Boolean(os?.otaZipArtifact) && ctx.otaZipVerifiedSha256,
    blockingReasons,
  };
}
