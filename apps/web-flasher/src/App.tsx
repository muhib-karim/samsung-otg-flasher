import React, { useMemo, useRef, useState } from "react";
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
  parseEosV2,
  parseLineageV2,
  resolveDeviceMeta,
  type DeviceProfileMeta,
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
const GITHUB_LICENSE_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/LICENSE";

type ActiveConnection =
  | { kind: "none" }
  | { kind: "demo"; preset: "samsung" | "pixel"; stage: "adb" | "download_mode" | "fastboot" | "recovery_adb" }
  | { kind: "usb"; session: ConnectedWebUsbSession };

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

async function fetchLiveCatalog(codename: string, log: (m: string) => void): Promise<OsCatalogEntry[]> {
  const code = codename.trim().toLowerCase();
  if (!code || code === "unknown") return [];
  const found: OsCatalogEntry[] = [];
  try {
    const linRes = await fetch(`https://download.lineageos.org/api/v2/devices/${encodeURIComponent(code)}/builds`);
    if (linRes.ok) found.push(...parseLineageV2(code, await linRes.text()));
  } catch (e) {
    log(`LineageOS lookup note: ${e instanceof Error ? e.message : String(e)}`);
  }
  try {
    const eosRes = await fetch(`https://images.ecloud.global/api/v2/devices/${encodeURIComponent(code)}/downloads`);
    if (eosRes.ok) found.push(...parseEosV2(code, await eosRes.text()));
  } catch (e) {
    log(`/e/OS lookup note: ${e instanceof Error ? e.message : String(e)}`);
  }
  return found;
}

export function App(): React.ReactElement {
  const webUsbAvailable = useMemo(() => isWebUsbSupported(), []);
  const [conn, setConn] = useState<ActiveConnection>({ kind: "none" });
  const [busy, setBusy] = useState(false);
  const [statusBanner, setStatusBanner] = useState<string | null>(null);
  const [errorBanner, setErrorBanner] = useState<string | null>(null);
  const [progressPct, setProgressPct] = useState<number | null>(null);

  const [profile, setProfile] = useState<InspectedDeviceProfile | null>(null);
  const [catalogEntries, setCatalogEntries] = useState<OsCatalogEntry[]>([]);
  const [selectedOsId, setSelectedOsId] = useState<string | null>(null);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [manualCodename, setManualCodename] = useState("");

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

  // Optional local override files (in case a remote CDN blocks browser CORS)
  const [localRecoveryFile, setLocalRecoveryFile] = useState<File | null>(null);
  const [localOtaZipFile, setLocalOtaZipFile] = useState<File | null>(null);

  // Advanced diagnostic states
  const [lokeVersion, setLokeVersion] = useState<number | null>(null);
  const [pitResult, setPitResult] = useState<PitDumpResult | null>(null);
  const [pitFilter, setPitFilter] = useState("");
  const [deviceBuild, setDeviceBuild] = useState("");
  const [firmwareBuild, setFirmwareBuild] = useState("");
  const [tarReport, setTarReport] = useState<TarInspectionReport | null>(null);
  const [tarFilename, setTarFilename] = useState<string | null>(null);
  const [logs, setLogs] = useState<string[]>([
    `[${nowStamp()}] OTG OS Flasher v0.4.0 ready — universal Android & Samsung WebUSB installer.`,
  ]);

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

  const loadCatalogForCodename = async (codename: string) => {
    const clean = codename.trim().toLowerCase();
    if (!clean || clean === "unknown") return;
    setCatalogLoading(true);
    log(`Checking official LineageOS & /e/OS catalogs for '${clean}'...`);
    const entries = await fetchLiveCatalog(clean, log);
    setCatalogEntries(entries);
    setSelectedOsId(entries[0]?.id ?? null);
    setCatalogLoading(false);
    log(`Found ${entries.length} verified OS release(s) for '${clean}'.`);
  };

  const handleConnectUsb = async () => {
    setBusy(true);
    setErrorBanner(null);
    setProgressPct(null);
    try {
      if (conn.kind === "usb") await conn.session.close();
      const session = await connectSamsungWebUsbDevice();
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
        setStatusBanner(`Detected ${meta.displayName} (${meta.canonicalCodename}) — loading compatible Android builds...`);
        await loadCatalogForCodename(meta.canonicalCodename);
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
    }
  };

  const handleStartDemo = async (preset: "samsung" | "pixel") => {
    if (conn.kind === "usb") await conn.session.close();
    setErrorBanner(null);
    setProgressPct(null);
    setRecoveryFlashedOk(false);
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
    setProgressPct(null);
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
  ): Promise<Uint8Array> => {
    let bytes: Uint8Array;
    if (localOverride) {
      setStatusBanner(`Reading local ${label} (${localOverride.name})...`);
      bytes = new Uint8Array(await localOverride.arrayBuffer());
    } else {
      setStatusBanner(`Downloading ${label}...`);
      setProgressPct(5);
      let resp: Response;
      try {
        resp = await fetch(url);
      } catch {
        throw new Error(
          `Browser CORS blocked direct download from ${new URL(url).hostname}. Click the direct link below to save ${label}, choose it in 'Local File', and click Install again (or use the Android OTG App which downloads with zero CORS limits).`,
        );
      }
      if (!resp.ok) throw new Error(`Download failed (HTTP ${resp.status}) for ${label}`);
      const total = Number(resp.headers.get("content-length") || "0");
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
            if (total > 0) setProgressPct(Math.min(95, Math.round((got * 100) / total)));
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
      setStatusBanner(`Verifying SHA-256 checksum for ${label}...`);
      const actual = await sha256Hex(bytes);
      if (actual.toLowerCase() !== expectedSha256.trim().toLowerCase()) {
        throw new Error(`SHA-256 mismatch for ${label}! Aborted before touching phone.`);
      }
      log(`SHA-256 verified for ${label}: ${actual.slice(0, 16)}...`);
    }
    return bytes;
  };

  const executeGuidedInstall = async () => {
    if (!selectedOs) return;
    setShowConfirmModal(false);
    setBusy(true);
    setErrorBanner(null);
    setProgressPct(null);
    try {
      if (conn.kind === "demo") {
        setStatusBanner(`Simulating SHA-256 verified install of ${selectedOs.title}...`);
        setProgressPct(30);
        if (conn.preset === "pixel") {
          const fb = new FastbootClient(createDemoFastbootTransport(true), (m) => log(`Demo Fastboot: ${m}`));
          const part = selectedOs.recoveryArtifact?.targetPartition ?? "vendor_boot";
          await fb.flashSafePartition(part, new Uint8Array(4096).fill(0xaa), null, false);
          await fb.rebootRecovery();
          setConn({ ...conn, stage: "recovery_adb" });
          setProgressPct(100);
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
          setProgressPct(100);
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

      // Stage A: Recovery Sideload mode -> stream OTA zip immediately
      if (mode === "recovery_adb") {
        if (!selectedOs.otaZipArtifact) throw new Error("Selected OS has no sideloadable .zip package.");
        const zipBytes = await fetchVerifiedBytes(
          selectedOs.otaZipArtifact.url,
          selectedOs.otaZipArtifact.sha256Hex,
          localOtaZipFile,
          selectedOs.otaZipArtifact.filename,
        );
        setStatusBanner(`Installing ${selectedOs.title} over USB Sideload...`);
        const sideload = new AdbSideloadClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`Sideload: ${s}`),
        });
        const res = await sideload.sideload(
          zipBytes.byteLength,
          async (offset, len) => zipBytes.subarray(offset, offset + len),
          (_blocks, highest, total) => setProgressPct(Math.round((highest * 100) / total)),
        );
        setProgressPct(100);
        if (res.outcome === "AWAITING_VISUAL_STATUS_0") {
          setInstallCompleteTitle(selectedOs.title);
        }
        setStatusBanner(res.message);
        log(`Sideload result (${res.outcome}): ${res.message}`);
        return;
      }

      // Stage B: Fastboot Phone (Pixel, Fairphone, Nothing, OnePlus, etc.)
      if (deviceMeta?.protocol === "FASTBOOT" || mode === "fastboot") {
        if (mode === "adb") {
          setStatusBanner("Rebooting phone into Fastboot mode...");
          const adb = new AdbRebootClient(conn.session.transport, {
            signToken: signAdbToken,
            getPublicKeyBytes: getAdbPublicKeyBytes,
          });
          await adb.reboot("bootloader");
          await conn.session.close();
          setConn({ kind: "none" });
          setStatusBanner("Phone is rebooting into Fastboot! Click 'Connect Phone (USB)' once Fastboot appears, then click Install again.");
          return;
        }
        if (mode === "fastboot") {
          if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery/boot image.");
          const imgBytes = await fetchVerifiedBytes(
            selectedOs.recoveryArtifact.url,
            selectedOs.recoveryArtifact.sha256Hex,
            localRecoveryFile,
            selectedOs.recoveryArtifact.filename,
          );
          const part = selectedOs.recoveryArtifact.targetPartition ?? "recovery";
          setStatusBanner(`Flashing verified '${part}' via Fastboot...`);
          const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));
          await fb.flashSafePartition(part, imgBytes, selectedOs.recoveryArtifact.sha256Hex, false, (p) => {
            setProgressPct(Math.round((p.bytesSent * 100) / Math.max(1, p.totalBytes)));
          });
          await fb.rebootRecovery();
          await conn.session.close();
          setConn({ kind: "none" });
          setRecoveryFlashedOk(true);
          setProgressPct(100);
          setStatusBanner(
            `Recovery flashed! Your phone is booting into Recovery. Tap 'Factory reset' -> 'Format data', then 'Apply update' -> 'Apply from ADB', and click 'Connect Phone (USB)' to finish installing ${selectedOs.title}.`,
          );
          return;
        }
      }

      // Stage C: Samsung Galaxy Phone (Odin/Loke v3)
      if (mode === "adb" || mode === "cdc_acm") {
        setStatusBanner("Switching Samsung phone into Download Mode...");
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
        setStatusBanner("Samsung phone is entering Download Mode! Click 'Connect Phone (USB)' once the blue Download screen appears, then click Install.");
        return;
      }

      if (mode === "download_mode") {
        if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery.img artifact.");
        const imgBytes = await fetchVerifiedBytes(
          selectedOs.recoveryArtifact.url,
          selectedOs.recoveryArtifact.sha256Hex,
          localRecoveryFile,
          selectedOs.recoveryArtifact.filename,
        );
        setStatusBanner("Flashing verified Recovery partition via Odin/Loke v3...");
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
          onProgress: (p) => setProgressPct(Math.round((p.bytesSent * 100) / Math.max(1, p.totalBytes))),
        });
        setProgressPct(100);
        setWaitingRecoveryReboot(true);
        setStatusBanner("Recovery installed! Calmly hold your Recovery buttons on the phone, then click 'Reboot Into Recovery Now' below (no finger-swapping!).");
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
        if (shouldReboot) {
          await conn.session.close();
          setConn({ kind: "none" });
          setRecoveryFlashedOk(true);
          setStatusBanner(
            "Rebooting into Custom Recovery! Keep holding until Recovery opens -> tap Factory reset -> Format data -> Apply update -> Apply from ADB -> click 'Connect Phone (USB)' to finish!",
          );
        }
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setErrorBanner(msg);
      log(`Install error: ${msg}`);
    } finally {
      setBusy(false);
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

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner">
          <div className="brand">
            <div className="brand-mark">OS</div>
            <div>
              <h1>OTG OS Flasher</h1>
              <div className="brand-sub">Universal Android &amp; Samsung WebUSB Installer · v0.4.0</div>
            </div>
          </div>
          <div className="actions-row">
            <span className={`badge ${conn.kind === "none" ? "badge-muted" : "badge-ok"}`}>{modeLabel()}</span>
            <a className="btn-link" href={RELEASES_URL} target="_blank" rel="noreferrer">
              Android OTG App (.apk)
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
        {!webUsbAvailable && (
          <div className="banner banner-warn">
            <strong>Browser note:</strong> WebUSB works in <strong>Chrome, Edge, or Brave</strong> on Desktop or Android. You can also try <strong>Demo Mode</strong> below or install the native{" "}
            <a href={RELEASES_URL} target="_blank" rel="noreferrer">Android OTG APK</a> for direct phone-to-phone flashing.
          </div>
        )}

        {statusBanner && <div className="banner banner-info">{statusBanner}</div>}
        {errorBanner && <div className="banner banner-danger">{errorBanner}</div>}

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
                <button className="primary btn-lg" onClick={handleConnectUsb} disabled={busy || !webUsbAvailable}>
                  {busy ? "Connecting..." : "Connect Phone (USB)"}
                </button>
                <button onClick={() => handleStartDemo("pixel")} disabled={busy}>
                  Demo: Google Pixel 8
                </button>
                <button onClick={() => handleStartDemo("samsung")} disabled={busy}>
                  Demo: Samsung Galaxy
                </button>
              </div>
            </>
          ) : (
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
              <button onClick={handleConnectUsb} disabled={busy || !webUsbAvailable}>
                Reconnect / Refresh
              </button>
            </div>
          )}

          {/* Contextual Carrier Lock Notice */}
          {deviceMeta?.isLockedCarrierVariant && (
            <div className="banner banner-danger">
              <strong>Carrier-Locked Device:</strong> {deviceMeta.displayName} ({profile?.model}) is a North American carrier-locked Samsung model whose bootloader cannot be unlocked.
            </div>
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
                    Turn on <strong>OEM unlocking</strong> in Developer Options, then click below — this app automatically sends the standard Fastboot unlock command. Confirm with Volume + Power on the phone.
                  </p>
                  <button className="primary" onClick={handleFastbootUnlock} disabled={busy}>
                    1-Click Unlock Bootloader (Fastboot)
                  </button>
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
                Connect a phone above to auto-load compatible <strong>LineageOS</strong> &amp; <strong>/e/OS</strong> builds — or preview any device codename right now:
              </p>
              <div className="inline-search">
                <input
                  placeholder="Enter codename (e.g. shiba, fp5, beyond2lte, a52sxq)"
                  value={manualCodename}
                  onChange={(e) => setManualCodename(e.target.value)}
                  spellCheck={false}
                />
                <button
                  onClick={() => loadCatalogForCodename(manualCodename)}
                  disabled={catalogLoading || !manualCodename.trim()}
                >
                  Browse OSes
                </button>
              </div>
            </div>
          ) : (
            <div className="os-grid">
              {catalogEntries.map((os) => {
                const active = selectedOs?.id === os.id;
                return (
                  <button
                    type="button"
                    key={os.id}
                    className={`os-card ${active ? "os-card-selected" : ""}`}
                    onClick={() => setSelectedOsId(os.id)}
                  >
                    <div className="os-card-top">
                      <strong>{os.title}</strong>
                      <span className="badge badge-ok">Official SHA-256</span>
                    </div>
                    <p className="muted">{os.summary}</p>
                    <div className="os-card-meta">
                      Android {os.androidVersion} · {os.releaseDate}
                      {os.otaZipArtifact ? ` · ${formatBytes(os.otaZipArtifact.sizeBytes)}` : ""}
                    </div>
                  </button>
                );
              })}
            </div>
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
              onClick={() => (isRecoveryMode ? executeGuidedInstall() : setShowConfirmModal(true))}
            >
              {busy
                ? "Working..."
                : isRecoveryMode
                  ? `Finish Sideload: ${selectedOs?.provider ?? "OS"}`
                  : selectedOs
                    ? `Download & Install ${selectedOs.provider}`
                    : "Select an OS Above"}
            </button>
          </div>

          {selectedOs && (selectedOs.recoveryArtifact || selectedOs.otaZipArtifact) && (
            <div className="cors-helper">
              <span className="muted">
                Optional direct download links (if your browser blocks mirror CORS, save locally and pick below — SHA-256 is still verified):
              </span>
              <div className="actions-row" style={{ marginTop: 6 }}>
                {selectedOs.recoveryArtifact && (
                  <>
                    <a className="small-link" href={selectedOs.recoveryArtifact.url} target="_blank" rel="noreferrer">
                      Download {selectedOs.recoveryArtifact.filename}
                    </a>
                    <label className="file-label small-btn">
                      {localRecoveryFile ? `Local: ${localRecoveryFile.name}` : "Pick local recovery .img"}
                      <input
                        type="file"
                        accept=".img"
                        style={{ display: "none" }}
                        onChange={(e) => setLocalRecoveryFile(e.target.files?.[0] ?? null)}
                      />
                    </label>
                  </>
                )}
                {selectedOs.otaZipArtifact && (
                  <>
                    <a className="small-link" href={selectedOs.otaZipArtifact.url} target="_blank" rel="noreferrer">
                      Download {selectedOs.otaZipArtifact.filename}
                    </a>
                    <label className="file-label small-btn">
                      {localOtaZipFile ? `Local: ${localOtaZipFile.name}` : "Pick local OS .zip"}
                      <input
                        type="file"
                        accept=".zip"
                        style={{ display: "none" }}
                        onChange={(e) => setLocalOtaZipFile(e.target.files?.[0] ?? null)}
                      />
                    </label>
                  </>
                )}
              </div>
            </div>
          )}

          {progressPct !== null && (
            <div className="progress-track" aria-label="Install progress" style={{ marginTop: 10 }}>
              <div className="progress-fill" style={{ width: `${Math.max(4, Math.min(100, progressPct))}%` }} />
            </div>
          )}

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

        {/* STEP 4 (Chronological): RECOVERY HANDOFF, SIDELOAD & COMPLETION */}
        {isRecoveryMode && !installCompleteTitle && (
          <section className="card" style={{ border: "2px solid var(--ok)" }}>
            <div className="step-head">
              <span className="step-pill">Step 4</span>
              <h2>Custom Recovery Connected — Install OS</h2>
            </div>
            <p className="muted">
              1. On your target phone Recovery screen: tap <strong>Factory reset → Format data / factory reset → Format data</strong>.
              <br />
              2. Tap <strong>Back arrow → Apply update → Apply from ADB</strong>.
              <br />
              3. Wait until the bottom says <em>&quot;Now send the package...&quot;</em>, then click the green button below!
            </p>
            <div className="banner banner-info">
              <strong>Normal during install (do NOT unplug):</strong> Pausing 2–4 minutes at ~47% (<em>Verifying update package...</em>) and seeing <code>ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature</code> before <em>Flashing initial dynamic partitions...</em> are 100% normal when upgrading from Stock Samsung.
            </div>
            {progressPct !== null && (
              <div className="progress-track" aria-label="Sideload progress" style={{ marginTop: 10 }}>
                <div className="progress-fill" style={{ width: `${Math.max(4, Math.min(100, progressPct))}%` }} />
              </div>
            )}
            <div className="actions-row" style={{ marginTop: 10 }}>
              <button
                className="btn-install btn-lg"
                disabled={!canStartInstall}
                onClick={() => executeGuidedInstall()}
              >
                {busy ? "Installing OS..." : `I'm in 'Apply from ADB' — Install ${selectedOs?.provider ?? "OS"}`}
              </button>
            </div>
          </section>
        )}

        {waitingRecoveryReboot && (
          <section className="card" style={{ border: "2px solid #d97706", background: "#fffbeb" }}>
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
          <section className="card" style={{ border: "2px solid var(--ok)", background: "var(--ok-soft)" }}>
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
              <strong>OTG OS Flasher v0.4.0</strong> — Universal Android &amp; Samsung OTG / WebUSB OS Installer created by <strong>Muhib Karim</strong>.
            </p>
            <div className="banner banner-ok">
              <strong>Hardware Verification:</strong> Confirmed end-to-end on real hardware with <strong>Samsung Galaxy S10+ (SM-G975F / beyond2lte)</strong> (Stock Android 12 → LineageOS 23.2 / Android 16 via Galaxy S23 Ultra OTG). Built for 75+ mapped Samsung &amp; Fastboot Android models + 200+ LineageOS &amp; /e/OS devices.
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
              This will download, SHA-256 verify, and install <strong>{selectedOs.title}</strong>. Keep USB plugged in!
            </p>
            <div className="actions-row" style={{ justifyContent: "flex-end", marginTop: 14 }}>
              <button onClick={() => setShowConfirmModal(false)}>Cancel</button>
              <button className="btn-install" onClick={executeGuidedInstall}>
                I Understand — Erase &amp; Install
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
