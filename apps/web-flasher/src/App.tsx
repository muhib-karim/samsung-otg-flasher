import React, { useEffect, useMemo, useRef, useState } from "react";
import {
  LokeControlledWriter,
  LokeReadOnlyClient,
  inspectTarHeader,
  pitPartitionCapacityBytes,
  validateAntiRollback,
  type AntiRollbackReport,
  type PitDumpResult,
  type TarInspectionReport,
} from "@samsung-otg-flasher/loke-protocol";
import {
  AdbDeviceInspectorClient,
  AdbRebootClient,
  AdbSideloadClient,
  FastbootClient,
  buildAtRebootDownloadCommand,
  type InspectedDeviceProfile,
  type RebootTarget,
  type SamsungUsbMode,
} from "@samsung-otg-flasher/mode-switcher";
import {
  evaluatePreFlightSafety,
  inferSamsungCodenameFromModel,
  parseAxionAosp,
  parseCrDroidOta,
  parseDerpFest,
  parseEosV2,
  parseEvolutionX,
  parseGrapheneOsChannel,
  parseInfinityX,
  parseLineageMicroG,
  parseLineageOemsJson,
  parseLineageV2,
  parseLineageWikiYaml,
  parseMindTheGappsRelease,
  parseParanoidAndroid,
  parsePixelOs,
  parseTrebleGsiRelease,
  resolveDeviceMeta,
  resolveDeviceQuery,
  type DeviceHardwareSpec,
  type DeviceProfileMeta,
  type GlobalDeviceIndexEntry,
  type OsArtifact,
  type OsCatalogEntry,
  type VisualConfirmations,
} from "@samsung-otg-flasher/os-catalog";
import {
  connectSamsungWebUsbDevice,
  isWebUsbSupported,
  type ConnectedWebUsbSession,
} from "./usb/webusb.js";
import {
  DEMO_S10_PLUS_BUILD,
  createDemoAdbTransport,
  createDemoFastbootTransport,
  createDemoLokeTransport,
} from "./usb/demo.js";
import { getAdbPublicKeyBytes, signAdbToken } from "./usb/rsa.js";

const RELEASES_URL = "https://github.com/muhib-karim/samsung-otg-flasher/releases/latest";
const GITHUB_REPO_URL = "https://github.com/muhib-karim/samsung-otg-flasher";
const GITHUB_BUG_URL = "https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=bug_report.md";
const GITHUB_FEEDBACK_URL = "https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md";
const GITHUB_COMPAT_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/COMPATIBILITY.md";
const GITHUB_SAFETY_GUIDE_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/SAFETY-AND-REGIONS.md";
const GITHUB_LICENSE_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/LICENSE";

type ActiveConnection =
  | { kind: "none" }
  | { kind: "demo"; preset: "samsung" | "pixel"; stage: "adb" | "download_mode" | "fastboot" | "recovery_adb" }
  | { kind: "usb"; session: ConnectedWebUsbSession };

type StepProgress = {
  step: 1 | 2 | 3 | 4;
  title: string;
  subtitle?: string;
  pct: number | null;
  speedLabel?: string;
  etaLabel?: string;
};

function makeSpeedTracker(totalBytes: number): (doneBytes: number) => { pct: number; speedLabel: string; etaLabel: string } {
  const startedAt = Date.now();
  return (doneBytes: number) => {
    const pct = totalBytes > 0 ? Math.max(0, Math.min(100, Math.round((doneBytes * 100) / totalBytes))) : 0;
    const elapsedSec = Math.max(0.25, (Date.now() - startedAt) / 1000);
    const bps = doneBytes / elapsedSec;
    const speedLabel = bps >= 1024 * 1024 ? `${(bps / (1024 * 1024)).toFixed(1)} MB/s` : `${Math.round(bps / 1024)} KB/s`;
    const rem = Math.max(0, totalBytes - doneBytes);
    const etaSec = bps > 1024 ? Math.round(rem / bps) : 0;
    const etaLabel = etaSec >= 60 ? `${Math.floor(etaSec / 60)}m ${etaSec % 60}s` : `${etaSec}s`;
    return { pct, speedLabel, etaLabel };
  };
}

async function fetchMindTheGappsLive(androidVersion: number, cpuArch: "arm64" | "arm" = "arm64"): Promise<OsArtifact | null> {
  const verTag = androidVersion === 12 ? "12.1.0" : `${androidVersion}.0.0`;
  const resp = await fetch(`https://api.github.com/repos/MindTheGapps/${verTag}-${cpuArch}/releases/latest`);
  if (!resp.ok) return null;
  const parsed = parseMindTheGappsRelease(await resp.text());
  if (!parsed) return null;
  if (!parsed.artifact.sha256Hex && parsed.shaSumUrl) {
    try {
      const sResp = await fetch(parsed.shaSumUrl);
      if (sResp.ok) {
        const token = (await sResp.text()).trim().split(/\s+/)[0]?.toLowerCase();
        if (token && token.length === 64) parsed.artifact.sha256Hex = token;
      }
    } catch {
      // digest optional fallback
    }
  }
  return parsed.artifact;
}

function nowStamp(): string {
  return new Date().toISOString().slice(11, 23);
}

function formatBytes(bytes: number): string {
  if (bytes <= 0) return "";
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  return `${Math.round(bytes / (1024 * 1024))} MB`;
}

async function sha256Hex(bytes: Uint8Array): Promise<string> {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  const digest = await crypto.subtle.digest("SHA-256", copy);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function downloadBlob(bytes: Uint8Array, filename: string, mime: string): void {
  const copy = new Uint8Array(bytes.byteLength);
  copy.set(bytes);
  const blob = new Blob([copy], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}

async function fetchCaseAwareText(urlBuilder: (c: string) => string, candidates: string[]): Promise<string | null> {
  for (const c of candidates) {
    try {
      const r = await fetch(urlBuilder(encodeURIComponent(c)));
      if (r.ok) return await r.text();
    } catch {
      // try next case candidate
    }
  }
  return null;
}

async function fetchLiveCatalog(
  codename: string,
  log: (m: string) => void,
  opts: { rawCodename?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm" } = {},
): Promise<{ entries: OsCatalogEntry[]; hardwareSpec: DeviceHardwareSpec | null }> {
  const code = codename.trim().toLowerCase();
  if (!code || code === "unknown") return { entries: [], hardwareSpec: null };
  const exact = (opts.rawCodename || codename).trim();
  const candidates = Array.from(new Set([exact, code, exact.charAt(0).toUpperCase() + exact.slice(1)].filter(Boolean)));
  const meta = resolveDeviceMeta(code);
  const enc = encodeURIComponent(code);

  // 0. Live LineageOS Wiki hardware spec (exact boot-stack partitions, stock FW requirement, button combos for 370+ devices)
  const wikiPromise = fetchCaseAwareText(
    (c) => `https://raw.githubusercontent.com/LineageOS/lineage_wiki/main/_data/devices/${c}.yml`,
    candidates,
  )
    .then((yml) => (yml ? parseLineageWikiYaml(exact, yml) : null))
    .catch(() => null);

  const tasks: Array<Promise<OsCatalogEntry[]>> = [
    // 1. Official LineageOS v2 (uses live LineageWiki spec for multi-partition boot stacks!)
    wikiPromise.then(async (spec) => {
      try {
        const txt = await fetchCaseAwareText((c) => `https://download.lineageos.org/api/v2/devices/${c}/builds`, [code, exact]);
        return txt ? parseLineageV2(code, txt, spec) : [];
      } catch (e) {
        log(`LineageOS note: ${e instanceof Error ? e.message : String(e)}`);
        return [];
      }
    }),
    // 2. LineageOS for microG
    fetch(`https://download.lineage.microg.org/${enc}/`, { headers: { Accept: "application/json" } })
      .then(async (r) => (r.ok ? parseLineageMicroG(code, await r.text()) : []))
      .catch(() => []),
    // 3. Official /e/OS v2 (298 devices)
    fetch(`https://images.ecloud.global/api/v2/devices/${enc}/downloads`)
      .then(async (r) => (r.ok ? parseEosV2(code, await r.text()) : []))
      .catch((e) => {
        log(`/e/OS note: ${e instanceof Error ? e.message : String(e)}`);
        return [];
      }),
    // 4. Evolution X (Android 16 bka -> fallback Android 15 vic)
    (async () => {
      const t16 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/Evolution-X/OTA/bka/builds/${c}.json`, candidates);
      if (t16) {
        const p = parseEvolutionX(code, 16, t16);
        if (p.length > 0) return p;
      }
      const t15 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/Evolution-X/OTA/vic/builds/${c}.json`, candidates);
      return t15 ? parseEvolutionX(code, 15, t15) : [];
    })(),
    // 5. DerpFest (269+ devices worldwide)
    fetchCaseAwareText((c) => `https://raw.githubusercontent.com/DerpFest-AOSP/Updater-Stuff/master/${c}.json`, candidates)
      .then((t) => (t ? parseDerpFest(exact, t) : []))
      .catch(() => []),
    // 6. Project Infinity X (Infinix, Tecno, Realme, Samsung, Xiaomi, Pixel, Nothing)
    (async () => {
      const t17 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/17/gapps/${c}.json`, candidates);
      if (t17) {
        const p = parseInfinityX(exact, 17, true, t17);
        if (p.length > 0) return p;
      }
      const t16 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/16/gapps/${c}.json`, candidates);
      return t16 ? parseInfinityX(exact, 16, true, t16) : [];
    })(),
    // 7. AxionAOSP (Tecno, Infinix, Realme, Nothing, Xiaomi, Pixel, OnePlus)
    fetchCaseAwareText((c) => `https://raw.githubusercontent.com/AxionAOSP/official_devices/main/OTA/GMS/${c}.json`, candidates)
      .then((t) => (t ? parseAxionAosp(exact, t) : []))
      .catch(() => []),
    // 8. Paranoid Android (AOSPA)
    fetch(`https://api.paranoidandroid.co/updates/${enc}`)
      .then(async (r) => (r.ok ? parseParanoidAndroid(code, await r.text()) : []))
      .catch(() => []),
    // 9. crDroid (Android 16 -> fallback Android 15)
    (async () => {
      const t16 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/16.0/${c}.json`, candidates);
      if (t16) {
        const p = parseCrDroidOta(code, 16, t16);
        if (p.length > 0) return p;
      }
      const t15 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/15.0/${c}.json`, candidates);
      return t15 ? parseCrDroidOta(code, 15, t15) : [];
    })(),
    // 10. PixelOS (Android 16 -> fallback Android 15/archive)
    (async () => {
      const t16 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/sixteen/API/devices/${c}.json`, candidates);
      if (t16) {
        const p = parsePixelOs(code, t16);
        if (p.length > 0) return p;
      }
      const t15 = await fetchCaseAwareText((c) => `https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/fifteen/API/devices/${c}.json`, candidates);
      return t15 ? parsePixelOs(code, t15) : [];
    })(),
    // 11. GrapheneOS (Google Pixel exclusive)
    meta.isGooglePixel
      ? fetch(`https://releases.grapheneos.org/${enc}-stable`)
          .then(async (r) => (r.ok ? parseGrapheneOsChannel(code, await r.text()) : []))
          .catch(() => [])
      : Promise.resolve([]),
  ];

  const [hardwareSpec, results] = await Promise.all([wikiPromise, Promise.all(tasks)]);
  const deviceSpecific = results.flat();

  // 12. Universal Project Treble AOSP GSI fallback for ANY Treble-capable Fastboot phone worldwide!
  let gsis: OsCatalogEntry[] = [];
  if (meta.protocol === "FASTBOOT" && (opts.trebleEnabled || deviceSpecific.length === 0)) {
    try {
      const r = await fetch("https://api.github.com/repos/ponces/treble_aosp/releases/latest");
      if (r.ok) gsis = parseTrebleGsiRelease(code, opts.cpuArch ?? "arm64", await r.text());
    } catch {
      // rate limit / offline fallback
    }
  }

  const found = [...deviceSpecific, ...gsis];
  const rank = (e: OsCatalogEntry): number => {
    if (e.tier === "STOCK_RECOVERY_ANCHOR") return 5;
    if (e.isTrebleGsi) return 4;
    if (e.archived) return 3;
    if (e.tier === "TIER_1_VERIFIED") return 0;
    return e.recoveryArtifact ? 1 : 2;
  };
  found.sort((a, b) => rank(a) - rank(b) || b.androidVersion - a.androidVersion);
  return { entries: found, hardwareSpec };
}

export function App(): React.ReactElement {
  const webUsbAvailable = useMemo(() => isWebUsbSupported(), []);
  const [conn, setConn] = useState<ActiveConnection>({ kind: "none" });
  const [busy, setBusy] = useState(false);
  const [statusBanner, setStatusBanner] = useState<string | null>(null);
  const [errorBanner, setErrorBanner] = useState<string | null>(null);
  const [stepProgress, setStepProgress] = useState<StepProgress | null>(null);
  const [hotplugHint, setHotplugHint] = useState<string | null>(null);

  const [profile, setProfile] = useState<InspectedDeviceProfile | null>(null);
  const [hardwareSpec, setHardwareSpec] = useState<DeviceHardwareSpec | null>(null);
  const [globalDirectory, setGlobalDirectory] = useState<GlobalDeviceIndexEntry[]>([]);
  const [oemUnlockData, setOemUnlockData] = useState<string | null>(null);
  const [oemUnlockKeyInput, setOemUnlockKeyInput] = useState("");
  const [catalogEntries, setCatalogEntries] = useState<OsCatalogEntry[]>([]);
  const [selectedOsId, setSelectedOsId] = useState<string | null>(null);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [manualCodename, setManualCodename] = useState("");

  // Google Apps (MindTheGapps) explicit user choice
  const [includeGapps, setIncludeGapps] = useState(false);
  const [gappsArtifact, setGappsArtifact] = useState<OsArtifact | null>(null);
  const [gappsLoading, setGappsLoading] = useState(false);
  const [osSideloadCompletedForGapps, setOsSideloadCompletedForGapps] = useState(false);

  const [visual, setVisual] = useState<VisualConfirmations>({
    confirmedKgChecking: false,
    confirmedOemLockOff: false,
    confirmedFrpLockOff: false,
    confirmedKnoxAndWipeConsent: false,
  });
  const [showConfirmModal, setShowConfirmModal] = useState(false);
  const [recoveryFlashedOk, setRecoveryFlashedOk] = useState(false);
  const [installCompleteTitle, setInstallCompleteTitle] = useState<string | null>(null);
  const [waitingRecoveryReboot, setWaitingRecoveryReboot] = useState(false);
  const recoveryRebootResolverRef = useRef<((reboot: boolean) => void) | null>(null);
  const step4Ref = useRef<HTMLElement | null>(null);

  // Optional local override files (zero-OOM streamed on sideload; bypasses mirror CORS)
  const [localRecoveryFile, setLocalRecoveryFile] = useState<File | null>(null);
  const [localOtaZipFile, setLocalOtaZipFile] = useState<File | null>(null);
  const [localGappsZipFile, setLocalGappsZipFile] = useState<File | null>(null);

  // Advanced diagnostic states
  const [lokeVersion, setLokeVersion] = useState<number | null>(null);
  const [pitResult, setPitResult] = useState<PitDumpResult | null>(null);
  const [pitFilter, setPitFilter] = useState("");
  const [deviceBuild, setDeviceBuild] = useState("");
  const [firmwareBuild, setFirmwareBuild] = useState("");
  const [tarReport, setTarReport] = useState<TarInspectionReport | null>(null);
  const [tarFilename, setTarFilename] = useState<string | null>(null);
  const [logs, setLogs] = useState<string[]>([
    `[${nowStamp()}] Universal Android Flasher v0.7.0 ready — WebUSB & Phone-to-Phone OTG OS Installer (38+ OEMs · 12 OS ecosystems + Treble GSI).`,
  ]);
  const [releaseStats, setReleaseStats] = useState<{ latestTag: string; totalDownloads: number } | null>(null);

  // Load live 38-OEM / 370+ device directory + GitHub release download stats silently on startup
  useEffect(() => {
    fetch("https://download.lineageos.org/api/v2/oems")
      .then(async (r) => (r.ok ? parseLineageOemsJson(await r.text()) : []))
      .then((list) => {
        if (list.length > 0) setGlobalDirectory(list);
      })
      .catch(() => {
        // Offline fallback uses built-in DeviceRegistry
      });
    fetch("https://api.github.com/repos/muhib-karim/samsung-otg-flasher/releases?per_page=30")
      .then(async (r) => (r.ok ? ((await r.json()) as Array<{ tag_name?: string; assets?: Array<{ download_count?: number }> }>) : []))
      .then((rels) => {
        if (!Array.isArray(rels) || rels.length === 0) return;
        const total = rels.reduce(
          (sum, rel) => sum + (rel.assets ?? []).reduce((aSum, a) => aSum + (a.download_count ?? 0), 0),
          0,
        );
        setReleaseStats({ latestTag: rels[0]?.tag_name ?? "v0.7.0", totalDownloads: total });
      })
      .catch(() => {
        // Ignore GitHub rate limit
      });
  }, []);

  const log = (msg: string) => {
    setLogs((prev) => [...prev.slice(-140), `[${nowStamp()}] ${msg}`]);
  };

  const deviceMeta: DeviceProfileMeta | null = useMemo(() => {
    if (!profile) return null;
    return resolveDeviceMeta(
      profile.codename,
      profile.model,
      profile.manufacturer,
      profile.brand,
      profile.marketName,
    );
  }, [profile]);

  const selectedOs = useMemo(
    () => catalogEntries.find((e) => e.id === selectedOsId) ?? catalogEntries[0] ?? null,
    [catalogEntries, selectedOsId],
  );

  // Listen to WebUSB hotplug connect/disconnect events so reboots across ADB / Download / Fastboot / Recovery show immediately
  useEffect(() => {
    if (!webUsbAvailable || !navigator.usb) return;
    const onConnect = (ev: USBConnectionEvent) => {
      const name = ev.device.productName || `USB 0x${ev.device.vendorId.toString(16)}:0x${ev.device.productId.toString(16)}`;
      setHotplugHint(`USB device attached (${name}) — click 'Connect Phone (USB)' to bind it.`);
      log(`WebUSB hotplug connected: ${name}`);
    };
    const onDisconnect = () => {
      setHotplugHint("Phone disconnected (rebooting or unplugged).");
      log("WebUSB device disconnected.");
    };
    navigator.usb.addEventListener("connect", onConnect);
    navigator.usb.addEventListener("disconnect", onDisconnect);
    return () => {
      navigator.usb.removeEventListener("connect", onConnect);
      navigator.usb.removeEventListener("disconnect", onDisconnect);
    };
  }, [webUsbAvailable]);

  // Auto-resolve official MindTheGapps whenever a compatible OS (LineageOS / crDroid) is selected
  useEffect(() => {
    if (!selectedOs || selectedOs.gappsPolicy !== "OPTIONAL_MINDTHEGAPPS") {
      setGappsArtifact(null);
      setIncludeGapps(false);
      return;
    }
    let cancelled = false;
    setGappsLoading(true);
    const arch = profile?.cpuArch ?? "arm64";
    fetchMindTheGappsLive(selectedOs.androidVersion, arch)
      .then((art) => {
        if (!cancelled) {
          setGappsArtifact(art);
          if (art) log(`Resolved official MindTheGapps: ${art.filename} (${formatBytes(art.sizeBytes)})`);
        }
      })
      .catch((e) => {
        if (!cancelled) log(`MindTheGapps lookup note: ${e instanceof Error ? e.message : String(e)}`);
      })
      .finally(() => {
        if (!cancelled) setGappsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [selectedOs?.id, profile?.cpuArch]);

  // Smooth chronological scroll down to Step 4 whenever it activates
  useEffect(() => {
    if (waitingRecoveryReboot || osSideloadCompletedForGapps || installCompleteTitle) {
      step4Ref.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    }
  }, [waitingRecoveryReboot, osSideloadCompletedForGapps, installCompleteTitle]);

  const preFlightReport = useMemo(
    () =>
      evaluatePreFlightSafety({
        device: profile,
        selectedOs,
        hostBatteryPercent: 100,
        hostFreeStorageGb: 32,
        recoveryVerifiedSha256: true,
        otaZipVerifiedSha256: true,
        visual: { ...visual, confirmedKnoxAndWipeConsent: true },
      }),
    [profile, selectedOs, visual],
  );

  const rollbackReport: AntiRollbackReport | { error: string } | null = useMemo(() => {
    if (!deviceBuild.trim() || !firmwareBuild.trim()) return null;
    try {
      return validateAntiRollback(deviceBuild.trim(), firmwareBuild.trim());
    } catch (err) {
      return { error: err instanceof Error ? err.message : String(err) };
    }
  }, [deviceBuild, firmwareBuild]);

  const filteredPitEntries = useMemo(() => {
    if (!pitResult) return [];
    const q = pitFilter.trim().toLowerCase();
    if (!q) return pitResult.parsed.entries;
    return pitResult.parsed.entries.filter(
      (e) =>
        e.partitionName.toLowerCase().includes(q) ||
        e.flashFilename.toLowerCase().includes(q) ||
        String(e.identifier).includes(q),
    );
  }, [pitResult, pitFilter]);

  const modeLabel = (): string => {
    if (conn.kind === "none") return "Not Connected";
    if (conn.kind === "demo") {
      const label = conn.preset === "pixel" ? "Demo Pixel 8" : "Demo Galaxy";
      return `${label} · ${conn.stage.replace("_", " ").toUpperCase()}`;
    }
    const k = conn.session.mode.kind;
    if (k === "adb") return "Connected (Normal / ADB)";
    if (k === "fastboot") return "Connected (Fastboot)";
    if (k === "download_mode") return "Connected (Download Mode)";
    if (k === "recovery_adb") return "Connected (Recovery Sideload)";
    if (k === "cdc_acm") return "Connected (Samsung Modem)";
    return "Connected";
  };

  const loadCatalogForCodename = async (
    codename: string,
    opts: { rawCodename?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm" } = {},
  ) => {
    const clean = codename.trim().toLowerCase();
    if (!clean || clean === "unknown") return;
    setCatalogLoading(true);
    log(`Searching 12 global OS catalogs + LineageWiki specs for '${opts.rawCodename || clean}'...`);
    const { entries, hardwareSpec: spec } = await fetchLiveCatalog(clean, log, opts);
    setHardwareSpec(spec);
    setCatalogEntries(entries);
    setSelectedOsId(entries[0]?.id ?? null);
    setCatalogLoading(false);
    if (spec) {
      log(`Live Wiki spec loaded: ${spec.vendor} ${spec.name} (recovery=${spec.recoveryPartitionName}, bootStack=[${spec.bootStackPartitions.join(",")}])`);
    }
    log(`Found ${entries.length} compatible OS option(s) for '${opts.rawCodename || clean}'.`);
  };

  const handleManualBrowse = async (query: string) => {
    const raw = query.trim();
    if (!raw) return;
    const lower = raw.toLowerCase();
    const dirMatch =
      globalDirectory.find(
        (d) =>
          d.codename.toLowerCase() === lower ||
          d.name.toLowerCase() === lower ||
          `${d.vendor} ${d.name}`.toLowerCase() === lower,
      ) ?? globalDirectory.find((d) => `${d.vendor} ${d.name} ${d.codename}`.toLowerCase().includes(lower));

    const resolved = dirMatch
      ? { model: dirMatch.name, codename: dirMatch.codename.toLowerCase(), rawCodename: dirMatch.codename, vendor: dirMatch.vendor }
      : (() => {
          const r = resolveDeviceQuery(raw);
          return r ? { ...r, rawCodename: raw } : null;
        })();
    if (!resolved) return;
    const meta = resolveDeviceMeta(resolved.codename, resolved.model, resolved.vendor);
    setProfile({
      codename: meta.canonicalCodename,
      rawCodename: resolved.rawCodename,
      model: resolved.model,
      manufacturer: meta.vendor,
      bootloaderVersion: "",
      androidRelease: "",
      salesCode: "",
      flashLocked: null,
      knoxWarrantyBit: null,
      batteryPercent: null,
      detectedAccountsCount: 0,
      hasDeviceOwner: false,
      isCustomOs: false,
      trebleEnabled: meta.protocol === "FASTBOOT",
      inspectedViaAdb: false,
      deviceBanner: `manual::${resolved.rawCodename}`,
    });
    await loadCatalogForCodename(meta.canonicalCodename, {
      rawCodename: resolved.rawCodename,
      trebleEnabled: meta.protocol === "FASTBOOT",
    });
  };

  const handleConnectUsb = async (preAuthorizedDevice?: USBDevice) => {
    setBusy(true);
    setErrorBanner(null);
    setHotplugHint(null);
    setStepProgress({ step: 1, title: "Connecting to phone over WebUSB...", pct: null });
    try {
      if (conn.kind === "usb") await conn.session.close();
      const session = await connectSamsungWebUsbDevice(preAuthorizedDevice);
      setConn({ kind: "usb", session });
      setPitResult(null);
      setLokeVersion(null);
      const mode: SamsungUsbMode = session.mode;
      log(`USB attached: ${session.productName} (VID=0x${mode.vid.toString(16)} PID=0x${mode.pid.toString(16)} mode=${mode.kind})`);

      if (mode.kind === "adb") {
        setStatusBanner("Reading phone details over USB (approve 'Allow USB debugging' on the phone if prompted)...");
        const inspector = new AdbDeviceInspectorClient(session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`ADB: ${s}`),
        });
        const inspected = await inspector.inspect();
        setProfile(inspected);
        if (inspected.bootloaderVersion) setDeviceBuild(inspected.bootloaderVersion);
        const meta = resolveDeviceMeta(inspected.codename, inspected.model, inspected.manufacturer, inspected.brand, inspected.marketName);
        setStatusBanner(`Detected ${meta.displayName} (${inspected.rawCodename || meta.canonicalCodename}) — searching 12 global OS catalogs...`);
        await loadCatalogForCodename(meta.canonicalCodename, {
          rawCodename: inspected.rawCodename,
          trebleEnabled: inspected.trebleEnabled,
          cpuArch: inspected.cpuArch,
        });
        setStatusBanner(`Ready! ${meta.displayName} detected.`);
      } else if (mode.kind === "fastboot") {
        setStatusBanner("Reading Fastboot bootloader status...");
        const fb = new FastbootClient(session.transport, (m) => log(`Fastboot: ${m}`));
        const info = await fb.inspectDevice();
        const meta = resolveDeviceMeta(info.product);
        const fbProfile: InspectedDeviceProfile = {
          codename: meta.canonicalCodename,
          model: meta.displayName,
          manufacturer: meta.vendor,
          bootloaderVersion: info.bootloaderVersion,
          androidRelease: "",
          salesCode: "",
          flashLocked: info.unlocked === null ? null : !info.unlocked,
          knoxWarrantyBit: null,
          batteryPercent: null,
          detectedAccountsCount: 0,
          hasDeviceOwner: false,
          isCustomOs: false,
          isAbDevice: info.currentSlot !== null,
          inspectedViaAdb: true,
          deviceBanner: `fastboot::${info.product}`,
        };
        setProfile(fbProfile);
        setStatusBanner(`Detected ${meta.displayName} in Fastboot — loading compatible Android builds...`);
        await loadCatalogForCodename(meta.canonicalCodename);
        setStatusBanner(
          info.unlocked === false
            ? `${meta.displayName} is in Fastboot (Locked). Click '1-Click Unlock Bootloader' below.`
            : `Ready! ${meta.displayName} is unlocked in Fastboot.`,
        );
      } else if (mode.kind === "download_mode") {
        setStatusBanner("Identifying Samsung phone in Download Mode...");
        // Pre-handshake DVIF ONLY — never burn/close the one-shot Odin session before flashing!
        const loke = new LokeReadOnlyClient(session.transport, 5000, 0);
        const dvif = await loke.queryDeviceInfoOptional();

        const model = dvif?.model || profile?.model || "Samsung Phone";
        const inferred = inferSamsungCodenameFromModel(model) ?? profile?.codename ?? "unknown";
        const meta = resolveDeviceMeta(inferred, model, "samsung");
        const dlProfile: InspectedDeviceProfile = {
          codename: meta.canonicalCodename,
          model,
          manufacturer: "samsung",
          bootloaderVersion: dvif?.bootloaderVersion || profile?.bootloaderVersion || "",
          androidRelease: profile?.androidRelease || "",
          salesCode: dvif?.salesCode || profile?.salesCode || "",
          flashLocked: profile?.flashLocked ?? null,
          knoxWarrantyBit: profile?.knoxWarrantyBit ?? null,
          batteryPercent: profile?.batteryPercent ?? null,
          detectedAccountsCount: profile?.detectedAccountsCount ?? 0,
          hasDeviceOwner: profile?.hasDeviceOwner ?? false,
          isCustomOs: profile?.isCustomOs ?? false,
          inspectedViaAdb: profile?.inspectedViaAdb ?? false,
          deviceBanner: `download::${model}`,
        };
        setProfile(dlProfile);
        if (dlProfile.bootloaderVersion) setDeviceBuild(dlProfile.bootloaderVersion);
        log(`Download Mode ready (${model}) — Odin session preserved virgin for flashing.`);
        if (meta.canonicalCodename !== "unknown") {
          await loadCatalogForCodename(meta.canonicalCodename);
        }
        setStatusBanner(
          meta.canonicalCodename !== "unknown"
            ? `${meta.displayName} ready in Download Mode! Choose your OS below and click Install.`
            : "Samsung Download Mode connected! Enter your codename (e.g. beyond2lte) in Step 2 below.",
        );
      } else if (mode.kind === "recovery_adb") {
        setStatusBanner("Phone is in Recovery Sideload mode! Click 'Install OS Package' to stream the signed Android .zip.");
      } else if (mode.kind === "cdc_acm") {
        setStatusBanner("Samsung USB Modem detected. Click 'Enter Download Mode' below or enable USB Debugging for full auto-detect.");
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Connect error: ${msg}`);
    } finally {
      setBusy(false);
      setStepProgress((cur) => (cur?.step === 1 ? null : cur));
    }
  };

  const handleReconnectAuthorized = async () => {
    if (!webUsbAvailable || !navigator.usb) return;
    const devices = await navigator.usb.getDevices();
    if (devices.length > 0) {
      await handleConnectUsb(devices[0]);
    } else {
      await handleConnectUsb();
    }
  };

  const handleStartDemo = async (preset: "samsung" | "pixel") => {
    if (conn.kind === "usb") await conn.session.close();
    setErrorBanner(null);
    setStepProgress(null);
    setRecoveryFlashedOk(false);
    setOsSideloadCompletedForGapps(false);
    setInstallCompleteTitle(null);
    setPitResult(null);
    setLokeVersion(null);

    if (preset === "pixel") {
      setConn({ kind: "demo", preset: "pixel", stage: "fastboot" });
      const demoProfile: InspectedDeviceProfile = {
        codename: "shiba",
        model: "Pixel 8",
        manufacturer: "Google",
        brand: "google",
        marketName: "Pixel 8",
        bootloaderVersion: "ripcurrent-15.0",
        androidRelease: "15",
        salesCode: "",
        flashLocked: false,
        knoxWarrantyBit: null,
        batteryPercent: 84,
        detectedAccountsCount: 0,
        hasDeviceOwner: false,
        isCustomOs: false,
        isAbDevice: true,
        inspectedViaAdb: true,
        deviceBanner: "fastboot::shiba",
      };
      setProfile(demoProfile);
      setStatusBanner("Demo active: Google Pixel 8 (Fastboot, Unlocked) — loading live OS builds...");
      await loadCatalogForCodename("shiba");
      setStatusBanner("Demo ready: Google Pixel 8 (Fastboot, Unlocked). Pick any OS and test 1-Click Install.");
    } else {
      setConn({ kind: "demo", preset: "samsung", stage: "adb" });
      const demoProfile: InspectedDeviceProfile = {
        codename: "beyond2lte",
        model: "SM-G975F",
        manufacturer: "samsung",
        brand: "samsung",
        marketName: "Galaxy S10+",
        bootloaderVersion: DEMO_S10_PLUS_BUILD,
        androidRelease: "12",
        salesCode: "XSA",
        flashLocked: false,
        knoxWarrantyBit: 1,
        batteryPercent: 86,
        detectedAccountsCount: 0,
        hasDeviceOwner: false,
        isCustomOs: false,
        inspectedViaAdb: true,
        deviceBanner: "device::SM-G975F",
      };
      setProfile(demoProfile);
      setDeviceBuild(DEMO_S10_PLUS_BUILD);
      setFirmwareBuild("G975FXXSGHWC2");
      setStatusBanner("Demo active: Samsung Galaxy (Odin/Loke, Unlocked) — loading live OS builds...");
      await loadCatalogForCodename("beyond2lte");
      setStatusBanner("Demo ready: Samsung Galaxy (Unlocked). Pick any OS and test 1-Click Install.");
    }
  };

  const handleDisconnect = async () => {
    if (conn.kind === "usb") await conn.session.close();
    setConn({ kind: "none" });
    setProfile(null);
    setPitResult(null);
    setLokeVersion(null);
    setRecoveryFlashedOk(false);
    setStatusBanner(null);
    setErrorBanner(null);
    setStepProgress(null);
    setOsSideloadCompletedForGapps(false);
    log("USB session closed.");
  };

  const handleFastbootUnlock = async () => {
    setBusy(true);
    setErrorBanner(null);
    try {
      if (conn.kind === "demo") {
        const fb = new FastbootClient(createDemoFastbootTransport(false), (m) => log(`Fastboot: ${m}`));
        await fb.flashingUnlock();
        setProfile((p) => (p ? { ...p, flashLocked: false } : p));
        setStatusBanner("Demo Fastboot bootloader unlocked! Ready to install.");
        return;
      }
      if (conn.kind !== "usb") return;

      if (conn.session.mode.kind === "adb") {
        setStatusBanner("Rebooting phone into Fastboot Bootloader mode...");
        const adb = new AdbRebootClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`ADB: ${s}`),
        });
        await adb.reboot("bootloader");
        await conn.session.close();
        setConn({ kind: "none" });
        setStatusBanner("Phone is rebooting into Fastboot! Click 'Connect Phone (USB)' once Fastboot appears, then click '1-Click Unlock Bootloader'.");
      } else if (conn.session.mode.kind === "fastboot") {
        setStatusBanner("Unlock command sent! Use Volume + Power on the phone screen to confirm Unlock Bootloader.");
        const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));
        await fb.flashingUnlock();
        setProfile((p) => (p ? { ...p, flashLocked: false } : p));
        setStatusBanner("Bootloader unlocked! Wait for reboot or click 'Connect Phone (USB)' to install your OS.");
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Unlock error: ${msg}`);
    } finally {
      setBusy(false);
    }
  };

  const handleSamsungUnlockReboot = async () => {
    setBusy(true);
    setErrorBanner(null);
    try {
      if (conn.kind === "usb" && conn.session.mode.kind === "adb") {
        const adb = new AdbRebootClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
        });
        await adb.reboot("normal");
        await conn.session.close();
        setConn({ kind: "none" });
      }
      setStatusBanner(
        `Restarting phone now! ${deviceMeta?.unlockButtonCombo ?? "Hold your phone's unlock buttons right as it restarts (keep USB plugged in), then long-press Volume Up"}.`,
      );
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Unlock reboot error: ${msg}`);
    } finally {
      setBusy(false);
    }
  };

  const handleModeReboot = async (target: RebootTarget) => {
    setBusy(true);
    setErrorBanner(null);
    try {
      if (conn.kind === "demo") {
        const adb = new AdbRebootClient(createDemoAdbTransport(), {
          signToken: async () => new Uint8Array(256).fill(0x22),
          getPublicKeyBytes: async () => new TextEncoder().encode("DEMO_PUBKEY\0"),
        });
        await adb.reboot(target);
        if (target === "download") setConn({ ...conn, stage: "download_mode" });
        else if (target === "bootloader") setConn({ ...conn, stage: "fastboot" });
        else if (target === "recovery") setConn({ ...conn, stage: "recovery_adb" });
        setStatusBanner(`Demo phone switched to ${target} mode.`);
        return;
      }
      if (conn.kind !== "usb") return;
      if (conn.session.mode.kind === "adb") {
        const adb = new AdbRebootClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`ADB: ${s}`),
        });
        await adb.reboot(target);
        await conn.session.close();
        setConn({ kind: "none" });
        setStatusBanner(`Rebooting phone into ${target} mode — click 'Connect Phone (USB)' once it reconnects.`);
      } else if (conn.session.mode.kind === "cdc_acm") {
        await conn.session.transport.bulkOut(buildAtRebootDownloadCommand(), 2000);
        await conn.session.close();
        setConn({ kind: "none" });
        setStatusBanner("Sent Samsung Download Mode command — click 'Connect Phone (USB)' once the blue Download screen appears.");
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Reboot error: ${msg}`);
    } finally {
      setBusy(false);
    }
  };

  const fetchVerifiedBytes = async (
    url: string,
    expectedSha256: string | null,
    localOverride: File | null,
    label: string,
    progressStep: 2 | 3 | 4 = 2,
  ): Promise<Uint8Array> => {
    let bytes: Uint8Array;
    if (localOverride) {
      setStepProgress({ step: progressStep, title: `Reading local ${label}...`, subtitle: localOverride.name, pct: null });
      bytes = new Uint8Array(await localOverride.arrayBuffer());
    } else {
      setStepProgress({ step: progressStep, title: `Downloading ${label}...`, pct: 4 });
      let resp: Response;
      try {
        resp = await fetch(url);
      } catch {
        throw new Error(
          `Browser CORS blocked direct download from ${new URL(url).hostname}. Click the direct link in Step 2 to save ${label}, pick it as a Local File, and click Install again (or use the Android OTG App for zero-CORS mirror downloads).`,
        );
      }
      if (!resp.ok) throw new Error(`Download failed (HTTP ${resp.status}) for ${label}`);
      const total = Number(resp.headers.get("content-length") || "0");
      const tracker = makeSpeedTracker(total);
      if (resp.body) {
        const reader = resp.body.getReader();
        const chunks: Uint8Array[] = [];
        let got = 0;
        while (true) {
          const { done, value } = await reader.read();
          if (done) break;
          if (value) {
            chunks.push(value);
            got += value.byteLength;
            if (total > 0) {
              const s = tracker(got);
              setStepProgress({ step: progressStep, title: `Downloading ${label}`, pct: Math.min(96, s.pct), speedLabel: s.speedLabel, etaLabel: s.etaLabel });
            }
          }
        }
        bytes = new Uint8Array(got);
        let pos = 0;
        for (const c of chunks) {
          bytes.set(c, pos);
          pos += c.byteLength;
        }
      } else {
        bytes = new Uint8Array(await resp.arrayBuffer());
      }
    }
    if (expectedSha256) {
      setStepProgress({ step: progressStep, title: `Verifying SHA-256 checksum for ${label}...`, pct: null });
      const actual = await sha256Hex(bytes);
      if (actual.toLowerCase() !== expectedSha256.trim().toLowerCase()) {
        throw new Error(`SHA-256 mismatch for ${label}! Aborted before touching phone.`);
      }
      log(`SHA-256 verified for ${label}: ${actual.slice(0, 16)}...`);
    }
    return bytes;
  };

  const executeGuidedInstall = async (forGapps = false) => {
    if (!selectedOs) return;
    setShowConfirmModal(false);
    setBusy(true);
    setErrorBanner(null);
    setStepProgress(null);
    try {
      if (conn.kind === "demo") {
        setStepProgress({ step: 3, title: `Simulating SHA-256 verified install of ${selectedOs.title}...`, pct: 40 });
        if (conn.preset === "pixel") {
          const fb = new FastbootClient(createDemoFastbootTransport(true), (m) => log(`Demo Fastboot: ${m}`));
          const part = selectedOs.recoveryArtifact?.targetPartition ?? "vendor_boot";
          await fb.flashSafePartition(part, new Uint8Array(4096).fill(0xaa), null, false);
          await fb.rebootRecovery();
          setConn({ ...conn, stage: "recovery_adb" });
          setStepProgress({ step: 3, title: `Demo complete (${part})`, pct: 100 });
          setRecoveryFlashedOk(true);
          setStatusBanner(`Demo complete! Flashed '${part}' via Fastboot and rebooted into Recovery ready for OS sideload.`);
        } else {
          const loke = new LokeControlledWriter(createDemoLokeTransport());
          await loke.handshake();
          const sess = await loke.beginSession();
          const pit = await loke.dumpPit();
          setPitResult(pit);
          setLokeVersion(sess.protocolVersion);
          await loke.flashAllowedPartition({
            session: sess,
            pit: pit.parsed,
            partitionName: "RECOVERY",
            imageBytes: new Uint8Array(4096).fill(0x55),
            dryRun: true,
          });
          await loke.endSession(false);
          setConn({ ...conn, stage: "download_mode" });
          setStepProgress({ step: 3, title: "Demo dry-run complete", pct: 100 });
          setRecoveryFlashedOk(true);
          setStatusBanner(`Demo complete! Verified safe RECOVERY flash (dry-run). Real phones next boot Recovery to sideload ${selectedOs.title}.`);
        }
        return;
      }

      if (conn.kind !== "usb") {
        setErrorBanner("Connect your phone via USB first.");
        return;
      }

      const mode = conn.session.mode.kind;

      // Stage A: Recovery Sideload mode -> stream OS zip OR MindTheGapps zip (zero-OOM for local files!)
      if (mode === "recovery_adb") {
        const artifact = forGapps ? gappsArtifact : selectedOs.otaZipArtifact;
        const localFile = forGapps ? localGappsZipFile : localOtaZipFile;
        const label = forGapps ? "Google Apps (MindTheGapps)" : selectedOs.title;
        if (!artifact && !localFile) {
          throw new Error(forGapps ? "MindTheGapps artifact not loaded yet. Pick a local MindTheGapps .zip or check internet." : "Selected OS has no sideloadable .zip package.");
        }

        let fileSize: number;
        let readSlice: (offset: number, len: number) => Promise<Uint8Array>;

        if (localFile) {
          // Zero-OOM direct File.slice() streaming (never loads 1.2 GB into browser RAM!)
          fileSize = localFile.size;
          readSlice = async (offset, len) => new Uint8Array(await localFile.slice(offset, offset + len).arrayBuffer());
          log(`Streaming local file zero-RAM: ${localFile.name} (${formatBytes(fileSize)})`);
        } else {
          const zipBytes = await fetchVerifiedBytes(
            artifact!.url,
            artifact!.sha256Hex,
            null,
            artifact!.filename,
            4,
          );
          fileSize = zipBytes.byteLength;
          readSlice = async (offset, len) => zipBytes.subarray(offset, offset + len);
        }

        const tracker = makeSpeedTracker(fileSize);
        setStepProgress({
          step: 4,
          title: `Connecting to Recovery (${label})...`,
          subtitle: forGapps
            ? "If target asks 'Signature verification failed — Install anyway?', tap YES!"
            : "Do NOT unplug USB — phone may pause 2–4 min at ~47% verifying",
          pct: 0,
        });
        const sideload = new AdbSideloadClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`Sideload (${label}): ${s}`),
        });
        const res = await sideload.sideload(fileSize, readSlice, (_blocks, highest, total) => {
          const s = tracker(highest);
          setStepProgress({
            step: 4,
            title: `Installing ${label} (${s.pct}%)`,
            subtitle: forGapps
              ? "If target asks 'Signature verification failed — Install anyway?', tap YES!"
              : "Do NOT unplug USB — phone may pause 2–4 min at ~47% verifying",
            pct: Math.round((highest * 100) / Math.max(1, total)),
            speedLabel: s.speedLabel,
            etaLabel: s.etaLabel,
          });
        });
        setStepProgress(null);
        const ok = res.outcome === "AWAITING_VISUAL_STATUS_0";
        if (ok) {
          if (!forGapps && includeGapps && selectedOs.gappsPolicy === "OPTIONAL_MINDTHEGAPPS") {
            setOsSideloadCompletedForGapps(true);
            setStatusBanner(`${selectedOs.title} installed! DO NOT REBOOT YET — install Google Apps (MindTheGapps) in Step 4B below.`);
          } else {
            setOsSideloadCompletedForGapps(false);
            setInstallCompleteTitle(forGapps ? `${selectedOs.title} + Google Apps (MindTheGapps)` : selectedOs.title);
            setStatusBanner(res.message);
          }
        } else {
          setErrorBanner(res.message);
        }
        log(`Sideload (${label}) result (${res.outcome}): ${res.message}`);
        return;
      }

      // Stage B: Fastboot Phone (Pixel, Fairphone, Nothing, OnePlus, etc.)
      if (deviceMeta?.protocol === "FASTBOOT" || mode === "fastboot") {
        if (mode === "adb") {
          setStepProgress({ step: 3, title: "Rebooting phone into Fastboot mode...", pct: null });
          const adb = new AdbRebootClient(conn.session.transport, {
            signToken: signAdbToken,
            getPublicKeyBytes: getAdbPublicKeyBytes,
          });
          await adb.reboot("bootloader");
          await conn.session.close();
          setConn({ kind: "none" });
          setStatusBanner("Phone is rebooting into Fastboot! Click 'Connect Phone (USB)' once Fastboot appears, then click Flash Recovery.");
          return;
        }
        if (mode === "fastboot") {
          if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery/boot image.");
          const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));

          // Automatically flash required multi-partition boot-stack images FIRST (e.g. Pixel 6-9: boot + dtbo + vendor_kernel_boot!)
          for (const extra of selectedOs.additionalFlashArtifacts ?? []) {
            const extraBytes = await fetchVerifiedBytes(extra.url, extra.sha256Hex, null, extra.filename, 2);
            const extraPart = extra.targetPartition ?? extra.filename.replace(/\.img$/i, "");
            const extraTracker = makeSpeedTracker(extraBytes.byteLength);
            setStepProgress({ step: 3, title: `Flashing boot-stack '${extraPart}' via Fastboot...`, subtitle: "Do NOT unplug USB cable", pct: 5 });
            await fb.flashSafePartition(extraPart, extraBytes, extra.sha256Hex, false, (p) => {
              const s = extraTracker(p.bytesSent);
              setStepProgress({ step: 3, title: `Flashing boot-stack ${extraPart} (${s.pct}%)`, subtitle: "Do NOT unplug USB cable", pct: s.pct, speedLabel: s.speedLabel, etaLabel: s.etaLabel });
            });
            log(`Fastboot flashed boot-stack '${extraPart}' (${extraBytes.byteLength} B).`);
          }

          const imgBytes = await fetchVerifiedBytes(
            selectedOs.recoveryArtifact.url,
            selectedOs.recoveryArtifact.sha256Hex,
            localRecoveryFile,
            selectedOs.recoveryArtifact.filename,
            2,
          );
          const part = selectedOs.recoveryArtifact.targetPartition ?? "recovery";
          const tracker = makeSpeedTracker(imgBytes.byteLength);
          setStepProgress({ step: 3, title: `Flashing verified '${part}' via Fastboot...`, subtitle: "Do NOT unplug USB cable", pct: 5 });
          await fb.flashSafePartition(part, imgBytes, selectedOs.recoveryArtifact.sha256Hex, false, (p) => {
            const s = tracker(p.bytesSent);
            setStepProgress({ step: 3, title: `Flashing ${part} (${s.pct}%)`, subtitle: "Do NOT unplug USB cable", pct: s.pct, speedLabel: s.speedLabel, etaLabel: s.etaLabel });
          });
          await fb.rebootRecovery();
          await conn.session.close();
          setConn({ kind: "none" });
          setRecoveryFlashedOk(true);
          setStepProgress(null);
          setStatusBanner(
            `Recovery flashed! Your phone is booting into Recovery. Tap 'Factory reset' -> 'Format data', then 'Apply update' -> 'Apply from ADB', and click 'Connect Phone (USB)' to finish installing ${selectedOs.title}.`,
          );
          return;
        }
      }

      // Stage C: Samsung Galaxy Phone (Odin/Loke v3)
      if (mode === "adb" || mode === "cdc_acm") {
        setStepProgress({ step: 3, title: "Switching Samsung phone into Download Mode...", pct: null });
        if (mode === "adb") {
          const adb = new AdbRebootClient(conn.session.transport, {
            signToken: signAdbToken,
            getPublicKeyBytes: getAdbPublicKeyBytes,
          });
          await adb.reboot("download");
        } else {
          await conn.session.transport.bulkOut(buildAtRebootDownloadCommand(), 2000);
        }
        await conn.session.close();
        setConn({ kind: "none" });
        setStatusBanner("Samsung phone is entering Download Mode! Click 'Connect Phone (USB)' once the blue Download screen appears, then click Flash Recovery.");
        return;
      }

      if (mode === "download_mode") {
        if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery.img artifact.");
        const imgBytes = await fetchVerifiedBytes(
          selectedOs.recoveryArtifact.url,
          selectedOs.recoveryArtifact.sha256Hex,
          localRecoveryFile,
          selectedOs.recoveryArtifact.filename,
          2,
        );
        const tracker = makeSpeedTracker(imgBytes.byteLength);
        setStepProgress({ step: 3, title: "Flashing verified Recovery via Odin/Loke v3...", subtitle: "Do NOT unplug USB cable", pct: 5 });
        const writer = new LokeControlledWriter(conn.session.transport, 5000, 3000);
        await writer.handshake();
        const sess = await writer.beginSession();
        setLokeVersion(sess.protocolVersion);
        const pit = await writer.dumpPit();
        setPitResult(pit);
        await writer.flashAllowedPartition({
          session: sess,
          pit: pit.parsed,
          partitionName: "RECOVERY",
          imageBytes: imgBytes,
          dryRun: false,
          onProgress: (p) => {
            const s = tracker(p.bytesSent);
            setStepProgress({
              step: 3,
              title: `Flashing Recovery (${p.sliceIndex}/${p.totalSlices})`,
              subtitle: "Do NOT unplug USB cable",
              pct: s.pct,
              speedLabel: s.speedLabel,
              etaLabel: s.etaLabel,
            });
          },
        });
        setStepProgress(null);
        setWaitingRecoveryReboot(true);
        const shouldReboot = await new Promise<boolean>((resolve) => {
          recoveryRebootResolverRef.current = resolve;
        });
        recoveryRebootResolverRef.current = null;
        setWaitingRecoveryReboot(false);
        try {
          await writer.endSession(shouldReboot);
        } catch {
          // Device reboots cleanly out of Download Mode
        }
        await conn.session.close();
        setConn({ kind: "none" });
        setRecoveryFlashedOk(true);
        setStatusBanner(
          shouldReboot
            ? "Rebooting into Custom Recovery! Keep holding ~12s past the warning screen until Recovery opens -> Format data -> Apply from ADB -> click 'Connect Phone (USB)' to finish!"
            : `Odin closed safely (--no-reboot)! Now on your phone: ${deviceMeta?.recoveryButtonCombo || "Hold Vol Down + Power 7s until black, then immediately hold Vol Up + Power"} until Custom Recovery opens -> Format data -> Apply from ADB -> click 'Connect Phone (USB)'!`,
        );
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Install error: ${msg}`);
    } finally {
      setBusy(false);
      setStepProgress(null);
    }
  };

  const handleLokeDumpPit = async (rebootAfter = false) => {
    setBusy(true);
    setErrorBanner(null);
    try {
      const transport =
        conn.kind === "demo"
          ? createDemoLokeTransport()
          : conn.kind === "usb"
            ? conn.session.transport
            : null;
      if (!transport) return;
      const client = new LokeReadOnlyClient(transport);
      await client.handshake();
      const sess = await client.beginSession();
      setLokeVersion(sess.protocolVersion);
      const dump = await client.dumpPit();
      setPitResult(dump);
      await client.endSession(rebootAfter);
      log(`PIT verified: Loke v${sess.protocolVersion}, ${dump.parsed.entries.length} partitions.`);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Loke error: ${msg}`);
    } finally {
      setBusy(false);
    }
  };

  const handleTarInspect = async (evt: React.ChangeEvent<HTMLInputElement>) => {
    const file = evt.target.files?.[0];
    if (!file) return;
    setTarFilename(file.name);
    const head = new Uint8Array(await file.slice(0, Math.min(file.size, 2 * 1024 * 1024)).arrayBuffer());
    const report = inspectTarHeader(head, pitResult?.parsed);
    setTarReport(report);
    log(`TAR inspected (${file.name}): validUstar=${report.isValidUstar}, ${report.entries.length} entries.`);
  };

  const isLocked = profile?.flashLocked === true && !deviceMeta?.isLockedCarrierVariant;
  const isRecoveryMode =
    (conn.kind === "usb" && conn.session.mode.kind === "recovery_adb") ||
    (conn.kind === "demo" && conn.stage === "recovery_adb");
  const canStartInstall =
    !busy &&
    selectedOs !== null &&
    conn.kind !== "none" &&
    (isRecoveryMode || preFlightReport.blockingReasons.length === 0);

  const renderStepProgress = (step: 1 | 2 | 3 | 4) => {
    if (!stepProgress || stepProgress.step !== step) return null;
    return (
      <div className="banner banner-info" style={{ marginTop: 8 }}>
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
          <strong>{stepProgress.title}</strong>
          {stepProgress.pct !== null && (
            <span className="mono" style={{ fontSize: 12, fontWeight: 700 }}>
              {stepProgress.pct}%{stepProgress.speedLabel ? ` · ${stepProgress.speedLabel}` : ""}{stepProgress.etaLabel ? ` · ETA ${stepProgress.etaLabel}` : ""}
            </span>
          )}
        </div>
        {stepProgress.subtitle && <div className="muted" style={{ marginTop: 4 }}>{stepProgress.subtitle}</div>}
        {stepProgress.pct !== null && (
          <div className="progress-track" aria-label={stepProgress.title} style={{ marginTop: 8 }}>
            <div className="progress-fill" style={{ width: `${Math.max(4, Math.min(100, stepProgress.pct))}%` }} />
          </div>
        )}
      </div>
    );
  };

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner">
          <div className="brand">
            <div className="brand-mark">UAF</div>
            <div>
              <h1>Universal Android Flasher</h1>
              <div className="brand-sub">Browser WebUSB &amp; Phone-to-Phone OTG OS Installer · v0.7.0</div>
            </div>
          </div>
          <div className="actions-row">
            <span className={`badge ${conn.kind === "none" ? "badge-muted" : "badge-ok"}`}>{modeLabel()}</span>
            <a className="btn-link" href={RELEASES_URL} target="_blank" rel="noreferrer">
              Download Android APK
            </a>
            {conn.kind !== "none" && (
              <button onClick={handleDisconnect} disabled={busy}>
                Disconnect
              </button>
            )}
          </div>
        </div>
      </header>

      <main className="wizard-shell">
        <section className="hero-showcase" aria-label="Universal Android Flasher overview">
          <img
            className="hero-banner-img"
            src="./assets/hero-banner.png"
            alt="Universal Android Flasher — Phone-to-Phone USB OTG and Browser WebUSB OS Installer"
          />
          <div className="hero-bar">
            <div className="hero-stats">
              <span className="hero-pill">12 Live OS Ecosystems + Treble GSI</span>
              <span className="hero-pill">38+ OEMs · 29 USB VIDs</span>
              <span className="hero-pill hero-pill-ok">✓ SHA-256 Verified</span>
              {releaseStats && (
                <span className="hero-pill hero-pill-gold">
                  {releaseStats.latestTag} · {releaseStats.totalDownloads.toLocaleString()} Downloads
                </span>
              )}
            </div>
            <div className="actions-row">
              <a className="small-link" style={{ color: "#7dd3fc" }} href={GITHUB_SAFETY_GUIDE_URL} target="_blank" rel="noreferrer">
                Safety &amp; Regions Guide
              </a>
              <a className="small-link" style={{ color: "#fcd34d" }} href={GITHUB_REPO_URL} target="_blank" rel="noreferrer">
                GitHub Repo
              </a>
            </div>
          </div>
        </section>

        {!webUsbAvailable ? (
          <div className="banner banner-warn">
            <strong>Browser note:</strong> Web Flashing (WebUSB) works in <strong>Chrome, Edge, or Brave</strong> (Android, ChromeOS, Linux, macOS, Windows). Try <strong>Demo Mode</strong> below or install the native{" "}
            <a href={RELEASES_URL} target="_blank" rel="noreferrer">Android Phone-to-Phone OTG APK</a>.
          </div>
        ) : (
          <div className="banner banner-info">
            <strong>Web Flashing Mode Active (Zero App Install):</strong> Flash directly from this browser over USB — supports Samsung Odin, Android Fastboot, Recovery Sideload &amp; Google Apps (MindTheGapps). Prefer direct phone-to-phone with zero browser CORS limits?{" "}
            <a href={RELEASES_URL} target="_blank" rel="noreferrer">Download the Android OTG App (.apk)</a>.
          </div>
        )}

        {statusBanner && <div className="banner banner-info">{statusBanner}</div>}
        {errorBanner && <div className="banner banner-danger">{errorBanner}</div>}
        {hotplugHint && (
          <div className="banner banner-ok" style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
            <span>{hotplugHint}</span>
            <button onClick={handleReconnectAuthorized} disabled={busy}>Reconnect Now</button>
          </div>
        )}

        {/* STEP 1: CONNECT & AUTO-DETECT */}
        <section className="card">
          <div className="step-head">
            <span className="step-pill">Step 1</span>
            <h2>Connect Your Phone</h2>
          </div>

          {conn.kind === "none" ? (
            <>
              <p className="muted">
                Plug in any <strong>Samsung Galaxy</strong>, <strong>Google Pixel</strong>, <strong>Fairphone</strong>, <strong>Nothing</strong>, <strong>OnePlus</strong>, <strong>Motorola</strong>, <strong>Xiaomi</strong>, or <strong>Sony</strong> phone over USB. We automatically detect the model, bootloader state, and verified OS builds.
              </p>
              <div className="visual-checks">
                <div className="visual-title">First-Time Quick Start (1 min):</div>
                <div className="muted">1. Back up important photos &amp; files from the phone you want to flash.</div>
                <div className="muted">2. On that target phone: Settings → About phone → Software info → tap Build number 7× → Developer options → turn ON <strong>OEM unlocking</strong> &amp; <strong>USB debugging</strong>.</div>
                <div className="muted">3. Connect via USB and click <strong>Connect Phone (USB)</strong> below.</div>
              </div>
              <div className="banner banner-danger" style={{ marginTop: 8 }}>
                <strong>Use carefully at your own risk:</strong> Unlocking bootloaders and flashing custom OSes permanently erases all data on the target phone. Provided AS-IS with no warranty.
              </div>
              <div className="actions-row">
                <button className="primary btn-lg" onClick={() => handleConnectUsb()} disabled={busy || !webUsbAvailable}>
                  {busy ? "Connecting..." : "Connect Phone (USB)"}
                </button>
                <button onClick={() => handleStartDemo("pixel")} disabled={busy}>
                  Demo: Google Pixel 8
                </button>
                <button onClick={() => handleStartDemo("samsung")} disabled={busy}>
                  Demo: Samsung Galaxy
                </button>
              </div>
              {renderStepProgress(1)}
            </>
          ) : (
            <>
              <div className="device-hero">
                <div>
                  <div className="device-title">
                    {deviceMeta?.displayName ?? profile?.model ?? "Connected Android Phone"}{" "}
                    {deviceMeta && (
                      <span className={`badge ${deviceMeta.hardwareVerified ? "badge-ok" : "badge-muted"}`} style={{ marginLeft: 6, fontSize: 11 }}>
                        {deviceMeta.hardwareVerified ? "✓ Tested on Hardware" : "Community / Untested"}
                      </span>
                    )}
                  </div>
                  <div className="device-meta">
                    {deviceMeta ? `${deviceMeta.canonicalCodename} · ${deviceMeta.protocol === "FASTBOOT" ? "Fastboot" : "Samsung Odin"}` : modeLabel()}
                    {profile?.androidRelease ? ` · Android ${profile.androidRelease}` : ""}
                    {profile?.batteryPercent != null ? ` · Battery ${profile.batteryPercent}%` : ""}
                    {profile?.flashLocked === false
                      ? " · Bootloader Unlocked"
                      : profile?.flashLocked === true
                        ? " · Bootloader Locked"
                        : ""}
                  </div>
                </div>
                <button onClick={() => handleConnectUsb()} disabled={busy || !webUsbAvailable}>
                  Reconnect / Refresh
                </button>
              </div>
              {renderStepProgress(1)}
              {hardwareSpec && (
                <div className="banner banner-info" style={{ marginTop: 8 }}>
                  <strong>✓ Live Official Hardware Spec ({hardwareSpec.vendor} {hardwareSpec.name}):</strong>{" "}
                  {hardwareSpec.bootStackPartitions.length > 0
                    ? `Auto boot-stack: ${hardwareSpec.bootStackPartitions.join(" + ")} → ${hardwareSpec.recoveryPartitionName}`
                    : `Recovery partition: ${hardwareSpec.recoveryPartitionName}`}
                  {" · "}
                  {hardwareSpec.isAbDevice ? "A/B Seamless Slots" : "Single-Slot"}
                  {hardwareSpec.requiredStockAndroidVersion ? ` · Stock Android ${hardwareSpec.requiredStockAndroidVersion} Baseline` : ""}
                  {hardwareSpec.recoveryBootCombo ? (
                    <div className="muted" style={{ marginTop: 4 }}>Recovery combo: {hardwareSpec.recoveryBootCombo}</div>
                  ) : null}
                </div>
              )}
            </>
          )}

          {/* Contextual Carrier Lock, Regional Chipset & Brand Safety Rules */}
          {deviceMeta?.isLockedCarrierVariant && (
            <div className="banner banner-danger">
              <strong>Carrier-Locked Device:</strong> {deviceMeta.displayName} ({profile?.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked.
            </div>
          )}
          {deviceMeta?.isChinaHkSnapdragonSamsung && !deviceMeta.isLockedCarrierVariant && (
            <div className="banner banner-warn">
              <strong>Regional Chipset Warning ({profile?.model}):</strong> Hong Kong / Taiwan / China Open Snapdragon Samsung models (&apos;0&apos; suffix) are unlockable, but use a DIFFERENT Snapdragon chipset &amp; codename than Global Exynos (&apos;F&apos;/&apos;B&apos;/&apos;N&apos;). NEVER cross-flash Exynos builds!
            </div>
          )}
          {deviceMeta && deviceMeta.regionalWarnings.length > 0 && (
            <details
              className="visual-checks"
              style={{ marginTop: 8, background: "#fffbeb", borderColor: "#d97706" }}
              open={
                deviceMeta.isChinaHkSnapdragonSamsung ||
                deviceMeta.unlockMethod === "XIAOMI_WAIT_PERIOD" ||
                deviceMeta.unlockMethod === "OEM_PORTAL_KEY" ||
                deviceMeta.unlockMethod === "CARRIER_OR_VENDOR_LOCKED"
              }
            >
              <summary className="visual-title" style={{ cursor: "pointer", color: "#92400e" }}>
                ⚠ {deviceMeta.vendor} Regional &amp; Bootloader Safety Rules
              </summary>
              <div style={{ marginTop: 6, display: "flex", flexDirection: "column", gap: 6 }}>
                {deviceMeta.vendorUnlockNote && (
                  <div className="muted" style={{ color: "#78350f", fontWeight: 600 }}>{deviceMeta.vendorUnlockNote}</div>
                )}
                <ul className="clean-list" style={{ color: "#78350f" }}>
                  {deviceMeta.regionalWarnings.map((w, i) => (
                    <li key={i}>{w}</li>
                  ))}
                </ul>
                <div className="banner banner-danger" style={{ marginTop: 4 }}>
                  {deviceMeta.neverRelockWarning}
                </div>
                <a className="small-link" href={GITHUB_SAFETY_GUIDE_URL} target="_blank" rel="noreferrer">
                  Read Full Regional &amp; Brand Safety Guide (SAFETY-AND-REGIONS.md) →
                </a>
              </div>
            </details>
          )}

          {/* Contextual One-Time Unlock Card */}
          {isLocked && deviceMeta && (
            <div className="unlock-card">
              <div className="unlock-title">One-Time Bootloader Unlock Required</div>
              <div className="banner banner-danger">
                <strong>WARNING:</strong> Unlocking the bootloader permanently erases ALL photos, apps, and data on {deviceMeta.displayName}. Back up first!
              </div>
              {deviceMeta.protocol === "FASTBOOT" ? (
                <>
                  <p className="muted">
                    {deviceMeta.vendorUnlockNote}
                  </p>
                  <div className="actions-row">
                    <button className="primary" onClick={handleFastbootUnlock} disabled={busy}>
                      1-Click Unlock Bootloader (Fastboot)
                    </button>
                    {deviceMeta.vendor.toLowerCase() === "motorola" && conn.kind === "usb" && conn.session.mode.kind === "fastboot" && (
                      <button
                        disabled={busy}
                        onClick={async () => {
                          setBusy(true);
                          try {
                            const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));
                            const out = await fb.oemGetUnlockData();
                            setOemUnlockData(out);
                            setStatusBanner("Motorola unlock data extracted! Paste it on Motorola's Unlock Portal, then enter your unlock key below.");
                          } catch (e) {
                            setErrorBanner(e instanceof Error ? e.message : String(e));
                          } finally {
                            setBusy(false);
                          }
                        }}
                      >
                        Get Motorola Unlock Data
                      </button>
                    )}
                  </div>
                  {oemUnlockData && (
                    <pre className="console" style={{ maxHeight: 110, marginTop: 6 }}>{oemUnlockData}</pre>
                  )}
                  {(deviceMeta.vendor.toLowerCase() === "motorola" || deviceMeta.vendor.toLowerCase() === "sony") &&
                    conn.kind === "usb" &&
                    conn.session.mode.kind === "fastboot" && (
                      <div className="inline-search" style={{ marginTop: 8 }}>
                        <input
                          placeholder={deviceMeta.vendor.toLowerCase() === "sony" ? "Sony IMEI unlock key" : "Motorola 20-char unlock key"}
                          value={oemUnlockKeyInput}
                          onChange={(e) => setOemUnlockKeyInput(e.target.value)}
                        />
                        <button
                          className="primary"
                          disabled={busy || !oemUnlockKeyInput.trim()}
                          onClick={async () => {
                            setBusy(true);
                            try {
                              const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));
                              await fb.oemUnlockWithKey(oemUnlockKeyInput, deviceMeta.vendor.toLowerCase() === "sony");
                              setProfile((p) => (p ? { ...p, flashLocked: false } : p));
                              setStatusBanner("✓ Unlock key accepted by bootloader!");
                            } catch (e) {
                              setErrorBanner(e instanceof Error ? e.message : String(e));
                            } finally {
                              setBusy(false);
                            }
                          }}
                        >
                          Send Unlock Key
                        </button>
                      </div>
                    )}
                </>
              ) : (
                <>
                  <p className="muted">
                    Samsung requires one hardware confirmation on the phone (keep USB plugged in):
                    <br />
                    1. Click below to restart, then immediately <strong>{deviceMeta.unlockButtonCombo}</strong> → tap Volume Up.
                    <br />
                    2. After it boots to Welcome: connect Wi-Fi briefly (clears Samsung lock), skip accounts, and plug back in (you can either continue directly in Download Mode or re-enable Developer Options via Settings → About phone → Software info → tap Build number 7× → USB debugging ON).
                  </p>
                  <button className="primary" onClick={handleSamsungUnlockReboot} disabled={busy}>
                    1-Click Reboot to Unlock Screen
                  </button>
                </>
              )}
            </div>
          )}
        </section>

        {/* STEP 2: CHOOSE OS */}
        <section className="card">
          <div className="step-head">
            <span className="step-pill">Step 2</span>
            <h2>Choose Operating System</h2>
            {catalogLoading && <span className="muted">Loading official releases...</span>}
          </div>

          {catalogEntries.length === 0 ? (
            <div className="empty-catalog">
              <p className="muted">
                Connect ANY Android phone above — or search all <strong>{globalDirectory.length > 0 ? `${globalDirectory.length}+` : "370+"} global models across 38 OEMs</strong> (LineageOS, microG, /e/OS, Evolution X, DerpFest, Project Infinity X, AxionAOSP, Paranoid Android, crDroid, PixelOS, GrapheneOS &amp; Universal Project Treble GSI):
              </p>
              <div className="inline-search">
                <input
                  placeholder="Search ANY phone (e.g. Pixel 8, Nothing, S10+, Redmi, Realme, Infinix, Tecno, Sony, Motorola...)"
                  value={manualCodename}
                  onChange={(e) => setManualCodename(e.target.value)}
                  spellCheck={false}
                />
                <button
                  onClick={() => handleManualBrowse(manualCodename)}
                  disabled={catalogLoading || !manualCodename.trim()}
                >
                  Browse OSes
                </button>
              </div>
              {manualCodename.trim().length >= 2 && globalDirectory.length > 0 && (
                <div className="actions-row" style={{ marginTop: 8, flexWrap: "wrap" }}>
                  {globalDirectory
                    .filter((d) => `${d.vendor} ${d.name} ${d.codename}`.toLowerCase().includes(manualCodename.trim().toLowerCase()))
                    .slice(0, 6)
                    .map((d) => (
                      <button
                        type="button"
                        key={d.codename}
                        className="small-btn"
                        onClick={() => {
                          setManualCodename(`${d.vendor} ${d.name}`);
                          handleManualBrowse(d.codename);
                        }}
                      >
                        {d.vendor} {d.name} ({d.codename})
                      </button>
                    ))}
                </div>
              )}
            </div>
          ) : (
            <>
              <div className="os-grid">
                {catalogEntries.map((os) => {
                  const active = selectedOs?.id === os.id;
                  const gappsBadge =
                    os.gappsPolicy === "INCLUDED_GAPPS"
                      ? { label: "Google Play Built-In", cls: "badge-ok" }
                      : os.gappsPolicy === "BUILT_IN_MICROG"
                        ? { label: "MicroG Built-In", cls: "badge-muted" }
                        : os.gappsPolicy === "SANDBOXED_GPLAY"
                          ? { label: "Sandboxed GPlay", cls: "badge-muted" }
                          : { label: "Optional Google Apps", cls: "badge-muted" };
                  return (
                    <button
                      type="button"
                      key={os.id}
                      className={`os-card ${active ? "os-card-selected" : ""}`}
                      onClick={() => {
                        setSelectedOsId(os.id);
                        setOsSideloadCompletedForGapps(false);
                      }}
                    >
                      <div className="os-card-top">
                        <strong>{os.title}</strong>
                        <span className={`badge ${os.archived ? "badge-muted" : os.tier === "TIER_1_VERIFIED" ? "badge-ok" : "badge-muted"}`}>
                          {os.archived ? "Archived" : os.tier === "TIER_1_VERIFIED" ? "✓ Verified" : "Official"}
                        </span>
                      </div>
                      <div style={{ display: "flex", gap: 6, flexWrap: "wrap", margin: "4px 0" }}>
                        <span className={`badge ${gappsBadge.cls}`} style={{ fontSize: 11 }}>{gappsBadge.label}</span>
                        {os.isTrebleGsi ? (
                          <span className="badge badge-ok" style={{ fontSize: 11 }}>Universal Treble GSI</span>
                        ) : (os.additionalFlashArtifacts?.length ?? 0) > 0 ? (
                          <span className="badge badge-ok" style={{ fontSize: 11 }}>
                            Auto {(os.additionalFlashArtifacts?.length ?? 0) + 1}-Part Boot Stack
                          </span>
                        ) : !os.recoveryArtifact && os.provider !== "GrapheneOS" ? (
                          <span className="badge badge-muted" style={{ fontSize: 11 }}>Needs Custom Recovery</span>
                        ) : null}
                      </div>
                      <p className="muted">{os.summary}</p>
                      <div className="os-card-meta">
                        Android {os.androidVersion} · {os.releaseDate}
                        {os.otaZipArtifact && os.otaZipArtifact.sizeBytes > 0 ? ` · ${formatBytes(os.otaZipArtifact.sizeBytes)}` : ""}
                      </div>
                    </button>
                  );
                })}
              </div>

              {/* GOOGLE APPS (MINDTHEGAPPS / INCLUDED / MICROG / SANDBOXED) EXPLICIT POLICY */}
              {selectedOs && selectedOs.tier !== "STOCK_RECOVERY_ANCHOR" && (
                <div style={{ marginTop: 12, paddingTop: 12, borderTop: "1px solid var(--border)" }}>
                  {selectedOs.gappsPolicy === "INCLUDED_GAPPS" ? (
                    <div className="banner banner-ok">
                      <strong>✓ Google Play Store Built-In ({selectedOs.provider}):</strong> {selectedOs.provider} already includes Google Play Store &amp; Google Services out of the box. Do <strong>NOT</strong> flash MindTheGapps on top!
                    </div>
                  ) : selectedOs.gappsPolicy === "BUILT_IN_MICROG" ? (
                    <div className="banner banner-info">
                      <strong>Google Apps Compatibility Built-In (MicroG):</strong> {selectedOs.provider} includes open-source MicroG to run most Play Store apps without Google tracking. Do <strong>NOT</strong> flash MindTheGapps on {selectedOs.provider}.
                    </div>
                  ) : selectedOs.gappsPolicy === "SANDBOXED_GPLAY" ? (
                    <div className="banner banner-info">
                      <strong>Sandboxed Google Play (Pixel Exclusive · Bootloader Re-Lockable):</strong> NEVER flash MindTheGapps on GrapheneOS! Install official Sandboxed Google Play cleanly from GrapheneOS Apps after booting. For first-time install with custom Verified Boot (AVB) keys, use the{" "}
                      <a href={selectedOs.officialGuideUrl ?? "https://grapheneos.org/install/web"} target="_blank" rel="noreferrer">
                        Official GrapheneOS Web Installer
                      </a>.
                    </div>
                  ) : (
                    <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
                      <strong>Google Apps (Play Store, Gmail, Maps)</strong>
                      <div className="actions-row">
                        <button
                          type="button"
                          className={includeGapps ? "btn-install" : ""}
                          onClick={() => setIncludeGapps(true)}
                          disabled={busy}
                        >
                          {includeGapps ? "✓ " : ""}Include Google Apps (MindTheGapps
                          {gappsArtifact ? ` · ${formatBytes(gappsArtifact.sizeBytes)}` : gappsLoading ? " · checking..." : ""})
                        </button>
                        <button
                          type="button"
                          className={!includeGapps ? "primary" : ""}
                          onClick={() => setIncludeGapps(false)}
                          disabled={busy}
                        >
                          {!includeGapps ? "✓ " : ""}No Google Apps (Pure De-Googled)
                        </button>
                      </div>
                      <div className="banner banner-warn">
                        <strong>IMPORTANT:</strong> Google Apps MUST be installed in Recovery <strong>BEFORE</strong> booting your new OS for the first time. If you boot first without Google Apps, you must factory reset to add them later.
                      </div>
                      {includeGapps && (profile?.isCustomOs || isRecoveryMode) && (
                        <div className="actions-row">
                          <button
                            type="button"
                            className="btn-install"
                            disabled={busy}
                            onClick={async () => {
                              setOsSideloadCompletedForGapps(true);
                              if (conn.kind === "usb" && conn.session.mode.kind === "adb") {
                                await handleModeReboot("recovery");
                              }
                            }}
                          >
                            Already on {selectedOs.provider}? Add Google Apps Only (Skip Re-Flashing OS)
                          </button>
                        </div>
                      )}
                    </div>
                  )}

                  {selectedOs.warnings.length > 0 && (selectedOs.tier === "TIER_2_ADVANCED" || selectedOs.archived) && (
                    <div className="banner banner-warn" style={{ marginTop: 8 }}>
                      <strong>{selectedOs.provider} Notes:</strong>
                      <ul className="clean-list">
                        {selectedOs.warnings.map((w, i) => (
                          <li key={i}>{w}</li>
                        ))}
                      </ul>
                      {selectedOs.officialGuideUrl && (
                        <a className="small-link" href={selectedOs.officialGuideUrl} target="_blank" rel="noreferrer">
                          Open Official {selectedOs.provider} Page →
                        </a>
                      )}
                    </div>
                  )}
                </div>
              )}

              {/* LOCAL / ZERO-CORS FILE OVERRIDES RIGHT INSIDE STEP 2 */}
              {selectedOs && (selectedOs.recoveryArtifact || selectedOs.otaZipArtifact || (includeGapps && gappsArtifact)) && (
                <div className="cors-helper" style={{ marginTop: 10 }}>
                  <span className="muted">
                    Direct browser downloads &amp; zero-RAM local file pickers (use if a mirror blocks browser CORS — local zips stream directly without loading into RAM!):
                  </span>
                  <div className="actions-row" style={{ marginTop: 6 }}>
                    {selectedOs.recoveryArtifact && (
                      <>
                        <a className="small-link" href={selectedOs.recoveryArtifact.url} target="_blank" rel="noreferrer">
                          Download {selectedOs.recoveryArtifact.filename}
                        </a>
                        <label className="file-label small-btn">
                          {localRecoveryFile ? `✓ ${localRecoveryFile.name}` : "Pick local recovery .img"}
                          <input type="file" accept=".img" style={{ display: "none" }} onChange={(e) => setLocalRecoveryFile(e.target.files?.[0] ?? null)} />
                        </label>
                      </>
                    )}
                    {selectedOs.otaZipArtifact && (
                      <>
                        <a className="small-link" href={selectedOs.otaZipArtifact.url} target="_blank" rel="noreferrer">
                          Download {selectedOs.otaZipArtifact.filename}
                        </a>
                        <label className="file-label small-btn">
                          {localOtaZipFile ? `✓ ${localOtaZipFile.name}` : "Pick local OS .zip"}
                          <input type="file" accept=".zip" style={{ display: "none" }} onChange={(e) => setLocalOtaZipFile(e.target.files?.[0] ?? null)} />
                        </label>
                      </>
                    )}
                    {includeGapps && gappsArtifact && (
                      <>
                        <a className="small-link" href={gappsArtifact.url} target="_blank" rel="noreferrer">
                          Download {gappsArtifact.filename}
                        </a>
                        <label className="file-label small-btn">
                          {localGappsZipFile ? `✓ ${localGappsZipFile.name}` : "Pick local MindTheGapps .zip"}
                          <input type="file" accept=".zip" style={{ display: "none" }} onChange={(e) => setLocalGappsZipFile(e.target.files?.[0] ?? null)} />
                        </label>
                      </>
                    )}
                  </div>
                </div>
              )}

              {renderStepProgress(2)}
            </>
          )}
        </section>

        {/* STEP 3: FLASH CUSTOM RECOVERY (Collapses cleanly when Step 4 is active!) */}
        {waitingRecoveryReboot || isRecoveryMode || installCompleteTitle ? (
          <section className="card" style={{ border: "1.5px solid var(--ok)", background: "var(--ok-soft)" }}>
            <div className="step-head">
              <span className="badge badge-ok">✓ Step 3</span>
              <h2>Custom Recovery Ready — Continue in Step 4 Below</h2>
            </div>
          </section>
        ) : (
        <section className="card">
          <div className="step-head">
            <span className="step-pill">Step 3</span>
            <h2>Install Custom Recovery</h2>
          </div>

          {!isRecoveryMode && preFlightReport.blockingReasons.length > 0 && conn.kind !== "none" && (
            <div className="banner banner-danger">
              <strong>Before installing:</strong>
              <ul className="clean-list">
                {preFlightReport.blockingReasons.map((r, i) => (
                  <li key={i}>{r}</li>
                ))}
              </ul>
            </div>
          )}

          {/* Show Download Mode visual check ONLY when directly connected in Samsung Download Mode without prior ADB telemetry */}
          {preFlightReport.requiresDownloadModeVisualCheck && !isRecoveryMode && (
            <div className="visual-checks">
              <div className="visual-title">Confirm on Samsung Download Mode screen:</div>
              <label className="check-row">
                <input
                  type="checkbox"
                  checked={visual.confirmedOemLockOff}
                  onChange={(e) => setVisual((v) => ({ ...v, confirmedOemLockOff: e.target.checked }))}
                />
                <span>OEM LOCK shows <strong>OFF (U)</strong></span>
              </label>
              <label className="check-row">
                <input
                  type="checkbox"
                  checked={visual.confirmedKgChecking}
                  onChange={(e) => setVisual((v) => ({ ...v, confirmedKgChecking: e.target.checked }))}
                />
                <span>KG STATUS shows <strong>CHECKING</strong> (not Prenormal)</span>
              </label>
              <label className="check-row">
                <input
                  type="checkbox"
                  checked={visual.confirmedFrpLockOff}
                  onChange={(e) => setVisual((v) => ({ ...v, confirmedFrpLockOff: e.target.checked }))}
                />
                <span>FRP LOCK shows <strong>OFF</strong></span>
              </label>
            </div>
          )}

          <div className="actions-row">
            <button
              className="btn-install btn-lg"
              disabled={!canStartInstall}
              onClick={() => setShowConfirmModal(true)}
            >
              {busy
                ? "Working..."
                : selectedOs
                  ? `Flash Recovery for ${selectedOs.provider}${includeGapps ? " + Google Apps" : ""}`
                  : "Select an OS in Step 2"}
            </button>
          </div>

          {renderStepProgress(3)}

          {recoveryFlashedOk && deviceMeta && (
            <div className="banner banner-ok">
              <strong>Recovery Installed!</strong>{" "}
              {deviceMeta.protocol === "FASTBOOT"
                ? "Your phone is rebooting into Recovery. Tap Factory reset -> Format data, then Apply update -> Apply from ADB, and click Connect Phone (USB)."
                : `Next on your phone: ${deviceMeta.recoveryButtonCombo}. Then tap Factory reset -> Format data -> Apply update -> Apply from ADB -> Connect Phone (USB).`}
            </div>
          )}
        </section>
        )}

        {/* STEP 4 (Chronological): RECOVERY HANDOFF, 2-STAGE OS + GOOGLE APPS SIDELOAD & COMPLETION */}
        {(isRecoveryMode || osSideloadCompletedForGapps) && !installCompleteTitle && (
          <section ref={step4Ref} className="card" style={{ border: "2px solid var(--ok)" }}>
            <div className="step-head">
              <span className="step-pill">{osSideloadCompletedForGapps ? "Step 4B" : "Step 4"}</span>
              <h2>
                {osSideloadCompletedForGapps
                  ? "Install Google Apps (MindTheGapps)"
                  : "Custom Recovery Connected — Install OS"}
              </h2>
            </div>

            {osSideloadCompletedForGapps ? (
              <>
                <div className="banner banner-danger">
                  <strong>DO NOT REBOOT TO SYSTEM YET!</strong> Google Apps must be flashed in Recovery BEFORE your first boot.
                </div>
                <p className="muted">
                  {profile?.isAbDevice ? (
                    <>
                      1. Required on A/B phones: tap <strong>Advanced → Reboot to Recovery</strong> so Google Apps installs to the new OS slot.
                      <br />
                      2. Tap <strong>Apply update → Apply from ADB</strong> (then reconnect USB if needed).
                    </>
                  ) : (
                    <>
                      1. If you already booted into Android once before adding Google Apps, tap <strong>Factory reset → Format data</strong> first!
                      <br />
                      2. Tap <strong>Apply update → Apply from ADB</strong> (wait for <em>&quot;Now send the package...&quot;</em>).
                    </>
                  )}
                  <br />
                  3. Click the green button below to stream <strong>MindTheGapps</strong>!
                </p>
                <div className="banner banner-warn">
                  <strong>EXPECTED PROMPT ON TARGET PHONE:</strong> Recovery will ask <em>&quot;Signature verification failed — Install anyway?&quot;</em> — tap <strong>YES</strong>! This is 100% normal because Google Apps aren&apos;t signed with LineageOS&apos;s key.
                </div>
              </>
            ) : (
              <>
                <p className="muted">
                  1. On your target phone Recovery screen: tap <strong>Factory reset → Format data / factory reset → Format data</strong>.
                  <br />
                  2. Tap <strong>Back arrow → Apply update → Apply from ADB</strong>.
                  <br />
                  3. {includeGapps
                    ? `Click below to install ${selectedOs?.provider ?? "OS"} first — DO NOT reboot when done (Step 4B will immediately install Google Apps next!).`
                    : `Wait until the bottom says "Now send the package...", then click the green button below!`}
                </p>
                <div className="banner banner-info">
                  <strong>Normal during install (do NOT unplug):</strong> Pausing 2–4 minutes at ~47% (<em>Verifying update package...</em>) and seeing <code>ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature</code> before <em>Flashing initial dynamic partitions...</em> are 100% normal when upgrading from Stock Samsung.
                </div>
              </>
            )}

            {renderStepProgress(4)}

            <div className="actions-row" style={{ marginTop: 10 }}>
              {isRecoveryMode ? (
                <button
                  className="btn-install btn-lg"
                  disabled={!canStartInstall}
                  onClick={() => executeGuidedInstall(osSideloadCompletedForGapps)}
                >
                  {busy
                    ? osSideloadCompletedForGapps
                      ? "Installing Google Apps..."
                      : "Installing OS..."
                    : osSideloadCompletedForGapps
                      ? "I'm in 'Apply from ADB' — Install Google Apps (MindTheGapps)"
                      : `I'm in 'Apply from ADB' — Install ${selectedOs?.provider ?? "OS"}`}
                </button>
              ) : (
                <button className="primary btn-lg" onClick={() => handleConnectUsb()} disabled={busy || !webUsbAvailable}>
                  Connect Target Phone in Recovery (USB)
                </button>
              )}
            </div>
          </section>
        )}

        {waitingRecoveryReboot && (
          <section ref={step4Ref} className="card" style={{ border: "2px solid #d97706", background: "#fffbeb" }}>
            <div className="step-head">
              <span className="step-pill">Step 4</span>
              <h2>Boot Into Custom Recovery (Hold Buttons First!)</h2>
            </div>
            <div className="banner banner-danger">
              <strong>HOLD BUTTONS BEFORE CLICKING REBOOT:</strong> Samsung does not allow apps to boot Recovery without holding buttons. Hold them BEFORE clicking Reboot, and do NOT let go until Custom Recovery opens!
            </div>
            <p className="muted" style={{ color: "#78350f" }}>
              1. Keep USB plugged in and press &amp; hold <strong>{deviceMeta?.recoveryHoldOnlyButtons || "Volume Up + Power"}</strong> on your phone RIGHT NOW.
              <br />
              2. While STILL holding those buttons, click the green button below.
              <br />
              3. Keep holding ~12 seconds past the &quot;bootloader is unlocked&quot; warning screen until Custom Recovery appears!
            </p>
            <div className="actions-row">
              <button
                className="btn-install btn-lg"
                onClick={() => recoveryRebootResolverRef.current?.(true)}
              >
                I&apos;m Holding the Buttons — Reboot Now
              </button>
              <button onClick={() => recoveryRebootResolverRef.current?.(false)}>Close Odin (Manual Vol Down + Power)</button>
            </div>
          </section>
        )}

        {installCompleteTitle && (
          <section ref={step4Ref} className="card" style={{ border: "2px solid var(--ok)", background: "var(--ok-soft)" }}>
            <div className="step-head">
              <span className="badge badge-ok">Done!</span>
              <h2>✓ Installation Complete — {installCompleteTitle}</h2>
            </div>
            <p className="muted" style={{ color: "#0a5230" }}>
              1. Confirm the bottom of the target phone says <strong>Install completed with status 0</strong>.
              <br />
              2. Tap <strong>Reboot system now</strong> on the target phone (or Back arrow first if still inside Apply update).
              <br />
              3. You can safely unplug the USB cable now — first boot takes 2–4 minutes!
            </p>
            <div className="actions-row">
              <a className="btn-link" href={GITHUB_FEEDBACK_URL} target="_blank" rel="noreferrer">
                Report Test Success on GitHub
              </a>
              <button onClick={() => setInstallCompleteTitle(null)}>Dismiss</button>
            </div>
          </section>
        )}

        {/* ABOUT, DISCLAIMER, LICENSE (ATTRIBUTION REQUIRED) & FEEDBACK */}
        <details className="card advanced-drawer">
          <summary className="advanced-summary">About, Disclaimer, License (Attribution Required) &amp; Feedback</summary>
          <div className="advanced-body">
            <p className="muted">
              <strong>Universal Android Flasher v0.7.0</strong> — Open-source Phone-to-Phone USB OTG &amp; Browser WebUSB Android OS Installer created by <strong>Muhib Karim</strong>.
            </p>
            <div className="banner banner-ok">
              <strong>Global Coverage &amp; Hardware Verification:</strong> Confirmed end-to-end on real hardware with <strong>Samsung Galaxy S10+ (SM-G975F / beyond2lte)</strong> (Stock Android 12 → LineageOS 23.2 / Android 16 via Galaxy S23 Ultra OTG). Covers <strong>29 USB OEM &amp; chipset VIDs</strong>, <strong>38+ OEMs / 370+ LineageOS + 298 /e/OS devices</strong>, <strong>12 live OS ecosystems</strong>, automatic multi-partition Fastboot boot-stacks, and <strong>Universal Project Treble AOSP GSI</strong>!
            </div>
            <div className="banner banner-danger">
              <strong>Disclaimer &amp; Limitation of Liability:</strong> Unlocking bootloaders and flashing custom OSes permanently erases data, permanently trips Samsung Knox (0x1), and can soft-brick or brick a device if interrupted or misused. Provided AS-IS with NO warranty; Muhib Karim and contributors accept NO responsibility for any damage or data loss.
            </div>
            <div className="banner banner-info">
              <strong>Open-Source License (Apache-2.0 · Credit Required):</strong> Copyright &copy; 2026 Muhib Karim. Anyone using, modifying, forking, or redistributing this project MUST give credit to <strong>Muhib Karim</strong> and preserve the <code>LICENSE</code> and <code>NOTICE</code> attribution files.
            </div>
            <div className="actions-row">
              <a className="btn-link" href={GITHUB_BUG_URL} target="_blank" rel="noreferrer">Report Bug / Issue</a>
              <a className="btn-link" href={GITHUB_FEEDBACK_URL} target="_blank" rel="noreferrer">Send Feedback / Device Test</a>
              <a className="btn-link" href={GITHUB_SAFETY_GUIDE_URL} target="_blank" rel="noreferrer">Regional Safety Guide</a>
              <a className="btn-link" href={GITHUB_COMPAT_URL} target="_blank" rel="noreferrer">Tested Devices</a>
              <a className="btn-link" href={GITHUB_LICENSE_URL} target="_blank" rel="noreferrer">View License</a>
              <a className="btn-link" href={GITHUB_REPO_URL} target="_blank" rel="noreferrer">GitHub Repo</a>
            </div>
          </div>
        </details>

        {/* COLLAPSIBLE ADVANCED TOOLS & LOGS */}
        <details className="card advanced-drawer">
          <summary className="advanced-summary">Advanced Tools, PIT Inspector &amp; Protocol Logs</summary>

          <div className="advanced-body">
            <div className="actions-row">
              <button disabled={busy || conn.kind === "none"} onClick={() => handleModeReboot("download")}>
                Reboot → Download Mode
              </button>
              <button disabled={busy || conn.kind === "none"} onClick={() => handleModeReboot("bootloader")}>
                Reboot → Fastboot
              </button>
              <button disabled={busy || conn.kind === "none"} onClick={() => handleModeReboot("recovery")}>
                Reboot → Recovery
              </button>
              <button disabled={busy || conn.kind === "none"} onClick={() => handleLokeDumpPit(false)}>
                Samsung PIT Dump (Read-Only)
              </button>
              {pitResult && (
                <button onClick={() => downloadBlob(pitResult.raw, "device.pit", "application/octet-stream")}>
                  Export .pit
                </button>
              )}
            </div>

            <div className="input-row">
              <div className="field">
                <label htmlFor="dev-build">Samsung Current Build</label>
                <input
                  id="dev-build"
                  placeholder="e.g. G975FXXSGHWC1"
                  value={deviceBuild}
                  onChange={(e) => setDeviceBuild(e.target.value)}
                  spellCheck={false}
                />
              </div>
              <div className="field">
                <label htmlFor="fw-build">Candidate Stock Build</label>
                <input
                  id="fw-build"
                  placeholder="e.g. G975FXXSGHWC2"
                  value={firmwareBuild}
                  onChange={(e) => setFirmwareBuild(e.target.value)}
                  spellCheck={false}
                />
              </div>
              <div className="field">
                <label htmlFor="tar-file">Inspect .tar / .tar.md5</label>
                <label className="file-label" htmlFor="tar-file">
                  {tarFilename ? `Loaded: ${tarFilename}` : "Choose archive"}
                </label>
                <input
                  id="tar-file"
                  type="file"
                  accept=".tar,.md5"
                  style={{ display: "none" }}
                  onChange={handleTarInspect}
                />
              </div>
            </div>

            {rollbackReport && (
              "error" in rollbackReport ? (
                <div className="banner banner-danger">{rollbackReport.error}</div>
              ) : rollbackReport.safe ? (
                <div className="banner banner-ok">
                  Anti-rollback safe: {rollbackReport.firmware.binaryRevisionChar} &ge; {rollbackReport.device.binaryRevisionChar}
                </div>
              ) : (
                <div className="banner banner-danger">Blocked: {rollbackReport.reasons.join(" · ")}</div>
              )
            )}

            {tarReport && (
              <div className="muted">
                TAR entries: {tarReport.entries.length} (USTAR={String(tarReport.isValidUstar)}){" "}
                {tarReport.entries.map((e) => `${e.name}→${e.matchedPartition ?? "unmatched"}`).join(", ")}
              </div>
            )}

            {pitResult && (
              <div>
                <div className="panel-head" style={{ marginBottom: 8 }}>
                  <strong>PIT Partition Table ({pitResult.parsed.entries.length} entries · Loke v{lokeVersion ?? "?"})</strong>
                  <input
                    placeholder="Filter partition..."
                    value={pitFilter}
                    onChange={(e) => setPitFilter(e.target.value)}
                    style={{ padding: "5px 9px", borderRadius: 6, border: "1px solid var(--border-strong)" }}
                  />
                </div>
                <div className="table-wrap">
                  <table>
                    <thead>
                      <tr>
                        <th>ID</th>
                        <th>Partition</th>
                        <th>File</th>
                        <th>Capacity</th>
                      </tr>
                    </thead>
                    <tbody>
                      {filteredPitEntries.map((e) => {
                        const capBytes = pitPartitionCapacityBytes(e);
                        return (
                          <tr key={`${e.identifier}-${e.partitionName}`}>
                            <td className="mono">{e.identifier}</td>
                            <td className="mono"><strong>{e.partitionName}</strong></td>
                            <td className="mono">{e.flashFilename || "—"}</td>
                            <td className="mono">
                              {capBytes > 0 ? `${(capBytes / (1024 * 1024)).toFixed(1)} MiB` : `${e.blockCount} blks`}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            )}

            <div className="panel-head">
              <strong>Protocol Trace</strong>
              <button onClick={() => setLogs([])}>Clear</button>
            </div>
            <div className="console" role="log" aria-live="polite">
              {logs.map((line, i) => (
                <div className="console-line" key={i}>{line}</div>
              ))}
            </div>
          </div>
        </details>
      </main>

      {/* SINGLE CLEAN ERASE & INSTALL CONFIRMATION MODAL */}
      {showConfirmModal && selectedOs && (
        <div className="modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="confirm-title">
          <div className="modal-card">
            <h3 id="confirm-title" style={{ color: "#991b1b" }}>Erase &amp; Install {selectedOs.provider}?</h3>
            <div className="banner banner-danger" style={{ marginTop: 8 }}>
              <strong>WARNING:</strong> All personal data on <strong>{deviceMeta?.displayName ?? "your connected phone"}</strong> will be permanently erased.
              {deviceMeta?.hasKnoxFuse ? " On Samsung devices, installing a custom OS permanently trips the Knox warranty fuse (0x1)." : ""}{" "}
              Use at your own risk — provided AS-IS with no warranty.
            </div>
            <p className="muted" style={{ marginTop: 8 }}>
              {selectedOs.gappsPolicy === "INCLUDED_GAPPS"
                ? `This will install ${selectedOs.title} (Google Play Store BUILT-IN — no separate GApps needed!).`
                : selectedOs.gappsPolicy === "BUILT_IN_MICROG"
                  ? `This will install ${selectedOs.title} (open-source MicroG built-in — do NOT flash MindTheGapps).`
                  : selectedOs.gappsPolicy === "SANDBOXED_GPLAY"
                    ? `GrapheneOS uses Sandboxed Google Play (installed inside OS after boot). For initial install with bootloader re-locking, use graphenos.org/install/web.`
                    : includeGapps
                      ? `This will install ${selectedOs.title} + Google Apps (MindTheGapps — Play Store, Gmail, Maps) in Recovery BEFORE first boot.`
                      : `This will install pure de-Googled ${selectedOs.title} WITHOUT Google Play Store. (Want Google Play Store? Click Cancel and pick 'Include Google Apps' in Step 2!)`}
            </p>
            <div className="actions-row" style={{ justifyContent: "flex-end", marginTop: 14 }}>
              <button onClick={() => setShowConfirmModal(false)}>Cancel</button>
              <button className="btn-install" onClick={() => executeGuidedInstall(false)}>
                I Understand — Erase &amp; Install
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
