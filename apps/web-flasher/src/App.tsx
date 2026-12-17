import React, { useEffect, useMemo, useRef, useState } from "react";
import {
  LokeControlledWriter, LokeReadOnlyClient, inspectTarHeader, pitPartitionCapacityBytes, validateAntiRollback,
  type AntiRollbackReport, type PitDumpResult, type TarInspectionReport,
} from "@universal-android-flasher/loke-protocol";
import {
  AdbDeviceInspectorClient, AdbRebootClient, AdbSideloadClient, FastbootClient, buildAtRebootDownloadCommand,
  type InspectedDeviceProfile, type RebootTarget,
} from "@universal-android-flasher/mode-switcher";
import {
  EDGE_CATALOG_BASE_URL, evaluatePreFlightSafety, fetchEdgeCatalogIndex, fetchLiveCatalog, fetchMindTheGappsLive,
  inferSamsungCodenameFromModel, parseLineageOemsJson, resolveDeviceMeta, resolveDeviceQuery,
  type DeviceHardwareSpec, type EdgeCatalogIndex, type EdgeDeviceSummary, type GlobalDeviceIndexEntry,
  type OsArtifact, type OsCatalogEntry, type VisualConfirmations,
} from "@universal-android-flasher/os-catalog";
import { connectSamsungWebUsbDevice, isWebUsbSupported, type ConnectedWebUsbSession } from "./usb/webusb.js";
import { DEMO_S10_PLUS_BUILD, createDemoAdbTransport, createDemoFastbootTransport, createDemoLokeTransport } from "./usb/demo.js";
import { getAdbPublicKeyBytes, signAdbToken } from "./usb/rsa.js";
import {
  clearOpfsCache, getCachedOpfsFile, hashFileSha256, isOpfsSupported, listOpfsCache, streamResponseToOpfs,
  type OpfsCacheEntry,
} from "./usb/opfs.js";
import { detectLocale, getStrings } from "./i18n.js";

const APP_VERSION = "2.2.0";
const SAME_ORIGIN_CATALOG = "./catalog";
const REPO = "https://github.com/muhib-karim/universal-android-flasher";
const URLS = {
  releases: `${REPO}/releases/latest`, repo: REPO,
  bug: `${REPO}/issues/new?template=bug_report.md`, feedback: `${REPO}/issues/new?template=device_test_report.md`,
  compat: `${REPO}/blob/main/COMPATIBILITY.md`, safety: `${REPO}/blob/main/SAFETY-AND-REGIONS.md`, license: `${REPO}/blob/main/LICENSE`,
};

type Conn = { kind: "none" } | { kind: "demo"; preset: "samsung" | "pixel"; stage: "adb" | "download_mode" | "fastboot" | "recovery_adb" } | { kind: "usb"; session: ConnectedWebUsbSession };
type StepProg = { step: 1 | 2 | 3 | 4; title: string; subtitle?: string; pct: number | null; speed?: string; eta?: string };

const nowStamp = () => new Date().toISOString().slice(11, 23);
const fmtBytes = (b: number) => (b <= 0 ? "" : b >= 1_073_741_824 ? `${(b / 1_073_741_824).toFixed(2)} GB` : `${Math.round(b / 1_048_576)} MB`);
const makeTracker = (total: number) => {
  const t0 = Date.now();
  return (done: number) => {
    const pct = total > 0 ? Math.max(0, Math.min(100, Math.round((done * 100) / total))) : 0;
    const bps = done / Math.max(0.25, (Date.now() - t0) / 1000);
    const speed = bps >= 1_048_576 ? `${(bps / 1_048_576).toFixed(1)} MB/s` : `${Math.round(bps / 1024)} KB/s`;
    const sec = bps > 1024 ? Math.round(Math.max(0, total - done) / bps) : 0;
    return { pct, speed, eta: sec >= 60 ? `${Math.floor(sec / 60)}m ${sec % 60}s` : `${sec}s` };
  };
};
const sha256Hex = async (bytes: Uint8Array) =>
  Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", new Uint8Array(bytes))), (b) => b.toString(16).padStart(2, "0")).join("");
const downloadBlob = (bytes: Uint8Array, name: string, mime: string) => {
  const url = URL.createObjectURL(new Blob([new Uint8Array(bytes)], { type: mime }));
  Object.assign(document.createElement("a"), { href: url, download: name }).click();
  URL.revokeObjectURL(url);
};
const blankProfile = (over: Partial<InspectedDeviceProfile> & Pick<InspectedDeviceProfile, "codename" | "model" | "deviceBanner">): InspectedDeviceProfile => ({
  bootloaderVersion: "", androidRelease: "", salesCode: "", flashLocked: null, knoxWarrantyBit: null,
  batteryPercent: null, detectedAccountsCount: 0, hasDeviceOwner: false, isCustomOs: false, inspectedViaAdb: false, ...over,
});
const GAPPS_BADGE: Record<string, [string, string]> = {
  INCLUDED_GAPPS: ["Google Play Built-In", "badge-muted"],
  BUILT_IN_MICROG: ["MicroG Built-In", "badge-muted"],
  SANDBOXED_GPLAY: ["Sandboxed GPlay", "badge-muted"],
  OPTIONAL_MINDTHEGAPPS: ["Optional Google Apps", "badge-muted"],
};

export function App(): React.ReactElement {
  const locale = useMemo(() => detectLocale(), []);
  const t = useMemo(() => getStrings(locale), [locale]);
  const webUsbOk = useMemo(() => isWebUsbSupported(), []);
  const [conn, setConn] = useState<Conn>({ kind: "none" });
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [prog, setProg] = useState<StepProg | null>(null);
  const [hotplug, setHotplug] = useState<string | null>(null);

  const [profile, setProfile] = useState<InspectedDeviceProfile | null>(null);
  const [hwSpec, setHwSpec] = useState<DeviceHardwareSpec | null>(null);
  const [globalDir, setGlobalDir] = useState<GlobalDeviceIndexEntry[]>([]);
  const [oemUnlockData, setOemUnlockData] = useState<string | null>(null);
  const [oemKey, setOemKey] = useState("");
  const [catalog, setCatalog] = useState<OsCatalogEntry[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [catalogMeta, setCatalogMeta] = useState<{ fromEdge: boolean; latencyMs?: number } | null>(null);
  const lastCatalogReqRef = useRef<{ codename: string; opts: { rawCodename?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm"; forceLive?: boolean } } | null>(null);
  const [manualQuery, setManualQuery] = useState("");
  const [activeTab, setActiveTabState] = useState<"flasher" | "explorer">(() =>
    typeof window !== "undefined" && window.location.hash === "#explorer" ? "explorer" : "flasher",
  );
  const [edgeIndex, setEdgeIndex] = useState<EdgeCatalogIndex | null>(null);
  const [edgeLoading, setEdgeLoading] = useState(true);
  const [edgeError, setEdgeError] = useState<string | null>(null);
  const [expSearch, setExpSearch] = useState("");
  const [expOem, setExpOem] = useState("ALL");
  const [expEco, setExpEco] = useState("ALL");
  const [showAllOs, setShowAllOs] = useState(false);
  const [opfsItems, setOpfsItems] = useState<OpfsCacheEntry[]>([]);
  const step1Ref = useRef<HTMLElement | null>(null);
  const step2Ref = useRef<HTMLElement | null>(null);
  const step2InputRef = useRef<HTMLInputElement | null>(null);
  const modalCardRef = useRef<HTMLDivElement | null>(null);
  const cancelModalBtnRef = useRef<HTMLButtonElement | null>(null);

  const setActiveTab = (next: "flasher" | "explorer", pushHistory = true) => {
    setActiveTabState(next);
    if (pushHistory && typeof window !== "undefined") {
      const targetHash = next === "explorer" ? "#explorer" : "#flasher";
      if (window.location.hash !== targetHash) {
        window.history.pushState({ tab: next }, "", targetHash);
      }
    }
  };

  const [includeGapps, setIncludeGapps] = useState(false);
  const [gappsArt, setGappsArt] = useState<OsArtifact | null>(null);
  const [gappsLoading, setGappsLoading] = useState(false);
  const [gappsStage, setGappsStage] = useState(false);
  const [visual, setVisual] = useState<VisualConfirmations>({ confirmedKgChecking: false, confirmedOemLockOff: false, confirmedFrpLockOff: false, confirmedKnoxAndWipeConsent: false });
  const [showConfirm, setShowConfirm] = useState(false);
  const [recFlashed, setRecFlashed] = useState(false);
  const [doneTitle, setDoneTitle] = useState<string | null>(null);
  const [waitRecReboot, setWaitRecReboot] = useState(false);
  const recRebootRef = useRef<((reboot: boolean) => void) | null>(null);
  const step4Ref = useRef<HTMLElement | null>(null);

  const [localRec, setLocalRec] = useState<File | null>(null);
  const [localZip, setLocalZip] = useState<File | null>(null);
  const [localGapps, setLocalGapps] = useState<File | null>(null);
  const [lokeVer, setLokeVer] = useState<number | null>(null);
  const [pitResult, setPitResult] = useState<PitDumpResult | null>(null);
  const [pitFilter, setPitFilter] = useState("");
  const [devBuild, setDevBuild] = useState("");
  const [fwBuild, setFwBuild] = useState("");
  const [tarReport, setTarReport] = useState<TarInspectionReport | null>(null);
  const [tarName, setTarName] = useState<string | null>(null);
  const [logs, setLogs] = useState<string[]>([`[${nowStamp()}] Universal Android Flasher v${APP_VERSION} ready — Sharded Edge Catalog (<15ms) · 15 OS ecosystems · Sparse Fastboot + OPFS Zero-RAM.`]);
  const [relStats, setRelStats] = useState<{ latestTag: string; totalDownloads: number } | null>(null);
  const refreshOpfs = () => { if (isOpfsSupported()) listOpfsCache().then(setOpfsItems).catch(() => {}); };

  const log = (m: string) => setLogs((prev) => [...prev.slice(-140), `[${nowStamp()}] ${m}`]);
  const runBusy = async (tag: string, fn: () => Promise<void>, clearStep?: 1 | 2 | 3 | 4) => {
    setBusy(true); setError(null);
    try { await fn(); }
    catch (e) { const m = e instanceof Error ? e.message : String(e); setError(m); log(`${tag}: ${m}`); }
    finally { setBusy(false); if (clearStep) setProg((c) => (c?.step === clearStep ? null : c)); else setProg(null); }
  };

  const loadEdgeIndex = () => {
    setEdgeLoading(true);
    setEdgeError(null);
    fetchEdgeCatalogIndex(SAME_ORIGIN_CATALOG)
      .then((idx) => idx ?? fetchEdgeCatalogIndex(EDGE_CATALOG_BASE_URL))
      .then((idx) => {
        if (idx?.devices?.length) {
          setEdgeIndex(idx);
          setEdgeError(null);
          setGlobalDir(idx.devices.map((d) => ({ vendor: d.v, name: d.n, codename: d.r || d.c })));
          log(`Loaded Sharded Edge Catalog: ${idx.stats.devices} phones across ${idx.stats.oems} OEMs · ${idx.stats.builds} builds (${idx.stats.ecosystems} OS ecosystems).`);
        } else {
          setEdgeError(t.explorerOfflineError);
          fetch("https://download.lineageos.org/api/v2/oems").then(async (r) => (r.ok ? parseLineageOemsJson(await r.text()) : [])).then((l) => l.length && setGlobalDir(l)).catch(() => {});
        }
      })
      .catch(() => {
        setEdgeError(t.explorerOfflineError);
      })
      .finally(() => {
        setEdgeLoading(false);
      });
  };

  useEffect(() => {
    if (typeof document !== "undefined") {
      document.documentElement.lang = locale;
      if (t.dir === "rtl") {
        document.documentElement.dir = "rtl";
      }
    }
  }, [locale, t.dir]);

  useEffect(() => {
    const onPopOrHash = () => {
      setActiveTabState(window.location.hash === "#explorer" ? "explorer" : "flasher");
    };
    window.addEventListener("popstate", onPopOrHash);
    window.addEventListener("hashchange", onPopOrHash);
    return () => {
      window.removeEventListener("popstate", onPopOrHash);
      window.removeEventListener("hashchange", onPopOrHash);
    };
  }, []);

  useEffect(() => {
    if (!showConfirm) return;
    const prevFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    cancelModalBtnRef.current?.focus();
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        setShowConfirm(false);
        return;
      }
      if (e.key === "Tab" && modalCardRef.current) {
        const focusables = Array.from(
          modalCardRef.current.querySelectorAll<HTMLElement>("button:not([disabled]), a[href], input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex='-1'])"),
        );
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        if (!first || !last) return;
        if (e.shiftKey && document.activeElement === first) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && document.activeElement === last) {
          e.preventDefault();
          first.focus();
        }
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("keydown", onKeyDown);
      prevFocus?.focus();
    };
  }, [showConfirm]);

  useEffect(() => {
    refreshOpfs();
    loadEdgeIndex();
    fetch("https://api.github.com/repos/muhib-karim/universal-android-flasher/releases?per_page=30")
      .then(async (r) => (r.ok ? ((await r.json()) as Array<{ tag_name?: string; assets?: Array<{ download_count?: number }> }>) : []))
      .then((rels) => {
        if (!Array.isArray(rels) || !rels.length) return;
        const total = rels.reduce((s, r) => s + (r.assets ?? []).reduce((a, x) => a + (x.download_count ?? 0), 0), 0);
        setRelStats({ latestTag: rels[0]?.tag_name ?? `v${APP_VERSION}`, totalDownloads: total });
      }).catch(() => {});
  }, []);

  useEffect(() => {
    if (!webUsbOk || !navigator.usb) return;
    const onConn = (ev: USBConnectionEvent) => {
      const name = ev.device.productName || `USB 0x${ev.device.vendorId.toString(16)}:0x${ev.device.productId.toString(16)}`;
      setHotplug(`USB device attached (${name}) — click Reconnect Now to bind it.`); log(`WebUSB hotplug connected: ${name}`);
    };
    const onDisc = () => { setHotplug("Phone disconnected (rebooting or unplugged)."); log("WebUSB device disconnected."); };
    navigator.usb.addEventListener("connect", onConn); navigator.usb.addEventListener("disconnect", onDisc);
    return () => { navigator.usb.removeEventListener("connect", onConn); navigator.usb.removeEventListener("disconnect", onDisc); };
  }, [webUsbOk]);

  const meta = useMemo(() => (profile ? resolveDeviceMeta(profile.codename, profile.model, profile.manufacturer, profile.brand, profile.marketName) : null), [profile]);
  const selectedOs = useMemo(() => catalog.find((e) => e.id === selectedId) ?? catalog[0] ?? null, [catalog, selectedId]);

  useEffect(() => {
    if (!selectedOs || selectedOs.gappsPolicy !== "OPTIONAL_MINDTHEGAPPS") { setGappsArt(null); setIncludeGapps(false); return; }
    let stop = false; setGappsLoading(true);
    fetchMindTheGappsLive(selectedOs.androidVersion, profile?.cpuArch ?? "arm64", SAME_ORIGIN_CATALOG)
      .then((a) => { if (!stop) { setGappsArt(a); if (a) log(`Resolved MindTheGapps: ${a.filename}${a.sizeBytes ? ` (${fmtBytes(a.sizeBytes)})` : ""}`); } })
      .catch((e) => { if (!stop) log(`MindTheGapps note: ${e instanceof Error ? e.message : String(e)}`); })
      .finally(() => { if (!stop) setGappsLoading(false); });
    return () => { stop = true; };
  }, [selectedOs?.id, profile?.cpuArch]);

  useEffect(() => {
    if (waitRecReboot || gappsStage || doneTitle) step4Ref.current?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [waitRecReboot, gappsStage, doneTitle]);

  const preFlight = useMemo(() => evaluatePreFlightSafety({
    device: profile, selectedOs, hostBatteryPercent: 100, hostFreeStorageGb: 32,
    recoveryVerifiedSha256: true, otaZipVerifiedSha256: true, visual: { ...visual, confirmedKnoxAndWipeConsent: true },
  }), [profile, selectedOs, visual]);

  const rollback: AntiRollbackReport | { error: string } | null = useMemo(() => {
    if (!devBuild.trim() || !fwBuild.trim()) return null;
    try { return validateAntiRollback(devBuild.trim(), fwBuild.trim()); } catch (e) { return { error: e instanceof Error ? e.message : String(e) }; }
  }, [devBuild, fwBuild]);

  const filteredPit = useMemo(() => {
    if (!pitResult) return [];
    const q = pitFilter.trim().toLowerCase();
    return q ? pitResult.parsed.entries.filter((e) => `${e.partitionName} ${e.flashFilename} ${e.identifier}`.toLowerCase().includes(q)) : pitResult.parsed.entries;
  }, [pitResult, pitFilter]);

  const modeLabel = () => {
    if (conn.kind === "none") return t.notConnected;
    if (conn.kind === "demo") return `${conn.preset === "pixel" ? "Demo Pixel 8" : "Demo Galaxy"} · ${conn.stage.replace("_", " ").toUpperCase()}`;
    return ({ adb: "Connected (Normal / ADB)", fastboot: "Connected (Fastboot)", download_mode: "Connected (Download Mode)", recovery_adb: "Connected (Recovery Sideload)", cdc_acm: "Connected (Samsung Modem)", unknown: "Connected" })[conn.session.mode.kind];
  };

  const loadCatalog = async (codename: string, opts: { rawCodename?: string; trebleEnabled?: boolean; cpuArch?: "arm64" | "arm"; forceLive?: boolean } = {}) => {
    const clean = codename.trim().toLowerCase();
    if (!clean || clean === "unknown") return;
    lastCatalogReqRef.current = { codename: clean, opts };
    setCatalogLoading(true);
    setCatalogError(null);
    log(opts.forceLive ? `Live-refreshing 15 upstream OS catalogs for '${opts.rawCodename || clean}'...` : `Looking up '${opts.rawCodename || clean}' in Sharded Edge Catalog...`);
    try {
      const res = await fetchLiveCatalog(clean, log, { ...opts, edgeBaseUrl: SAME_ORIGIN_CATALOG });
      setHwSpec(res.hardwareSpec); setCatalog(res.entries); setSelectedId(res.entries[0]?.id ?? null);
      setShowAllOs(false);
      setCatalogMeta({ fromEdge: Boolean(res.fromEdge), latencyMs: res.latencyMs });
      if (res.entries.length === 0 && typeof navigator !== "undefined" && navigator.onLine === false) {
        setCatalogError(t.step2OfflineError);
      }
      if (res.hardwareSpec) log(`Wiki spec: ${res.hardwareSpec.vendor} ${res.hardwareSpec.name} (rec=${res.hardwareSpec.recoveryPartitionName}, stack=[${res.hardwareSpec.bootStackPartitions.join(",")}])`);
      log(`Found ${res.entries.length} compatible OS option(s) for '${opts.rawCodename || clean}'.`);
    } catch {
      setCatalog([]);
      setSelectedId(null);
      setCatalogError(t.step2OfflineError);
      log(`Network error loading catalog for '${opts.rawCodename || clean}'.`);
    } finally {
      setCatalogLoading(false);
    }
  };

  const handleClearManualDevice = () => {
    setCatalog([]);
    setSelectedId(null);
    setCatalogError(null);
    setCatalogMeta(null);
    setHwSpec(null);
    setManualQuery("");
    if (conn.kind === "none") {
      setProfile(null);
    }
    setTimeout(() => step2InputRef.current?.focus(), 40);
  };

  const explorerOems = useMemo(() => {
    if (!edgeIndex) return [] as string[];
    return [...new Set(edgeIndex.devices.map((d) => d.v))].sort((a, b) => a.localeCompare(b));
  }, [edgeIndex]);

  const explorerEcosystems = useMemo(() => {
    if (!edgeIndex) return [] as string[];
    return Object.keys(edgeIndex.stats.byProvider);
  }, [edgeIndex]);

  const explorerMatches = useMemo(() => {
    if (!edgeIndex) return [] as EdgeDeviceSummary[];
    const q = expSearch.trim().toLowerCase();
    return edgeIndex.devices.filter((d) => {
      if (expOem !== "ALL" && d.v !== expOem) return false;
      if (expEco !== "ALL" && !d.o.includes(expEco)) return false;
      if (!q) return true;
      return `${d.v} ${d.n} ${d.c} ${d.r} ${(d.m ?? []).join(" ")}`.toLowerCase().includes(q);
    });
  }, [edgeIndex, expSearch, expOem, expEco]);

  const handleLoadFromExplorer = async (dev: EdgeDeviceSummary) => {
    const dm = resolveDeviceMeta(dev.c, dev.n, dev.v);
    setProfile(blankProfile({ codename: dm.canonicalCodename, rawCodename: dev.r, model: dev.n, manufacturer: dev.v, trebleEnabled: dm.protocol === "FASTBOOT", deviceBanner: `explorer::${dev.r}` }));
    setActiveTab("flasher");
    await loadCatalog(dm.canonicalCodename, { rawCodename: dev.r, trebleEnabled: dm.protocol === "FASTBOOT" });
    setTimeout(() => step2Ref.current?.scrollIntoView({ behavior: "smooth", block: "start" }), 60);
  };

  const handleManualBrowse = async (query: string) => {
    const raw = query.trim(); if (!raw) return;
    const low = raw.toLowerCase();
    const hit = globalDir.find((d) => [d.codename, d.name, `${d.vendor} ${d.name}`].some((s) => s.toLowerCase() === low))
      ?? globalDir.find((d) => `${d.vendor} ${d.name} ${d.codename}`.toLowerCase().includes(low));
    const res = hit ? { model: hit.name, codename: hit.codename.toLowerCase(), rawCodename: hit.codename, vendor: hit.vendor } : resolveDeviceQuery(raw);
    if (!res) return;
    const rawCode = "rawCodename" in res ? res.rawCodename : raw;
    const dm = resolveDeviceMeta(res.codename, res.model, res.vendor);
    setProfile(blankProfile({ codename: dm.canonicalCodename, rawCodename: rawCode, model: res.model, manufacturer: dm.vendor, trebleEnabled: dm.protocol === "FASTBOOT", deviceBanner: `manual::${rawCode}` }));
    await loadCatalog(dm.canonicalCodename, { rawCodename: rawCode, trebleEnabled: dm.protocol === "FASTBOOT" });
  };

  const adbOpts = { signToken: signAdbToken, getPublicKeyBytes: getAdbPublicKeyBytes, onStatus: (s: string) => log(`ADB: ${s}`) };

  const handleConnectUsb = (preAuth?: USBDevice) => runBusy("Connect error", async () => {
    setHotplug(null); setProg({ step: 1, title: "Connecting to phone over WebUSB...", pct: null });
    if (conn.kind === "usb") await conn.session.close();
    const session = await connectSamsungWebUsbDevice(preAuth);
    setConn({ kind: "usb", session }); setPitResult(null); setLokeVer(null);
    const m = session.mode;
    log(`USB attached: ${session.productName} (VID=0x${m.vid.toString(16)} PID=0x${m.pid.toString(16)} mode=${m.kind})`);
    if (m.kind === "adb") {
      setStatus("Reading phone details over USB (approve 'Allow USB debugging' on the phone if prompted)...");
      const p = await new AdbDeviceInspectorClient(session.transport, adbOpts).inspect();
      setProfile(p); if (p.bootloaderVersion) setDevBuild(p.bootloaderVersion);
      const dm = resolveDeviceMeta(p.codename, p.model, p.manufacturer, p.brand, p.marketName);
      setStatus(`Detected ${dm.displayName} (${p.rawCodename || dm.canonicalCodename}) — searching ${edgeIndex?.stats.ecosystems ?? 15} global OS catalogs...`);
      await loadCatalog(dm.canonicalCodename, { rawCodename: p.rawCodename, trebleEnabled: p.trebleEnabled, cpuArch: p.cpuArch });
      setStatus(`Ready! ${dm.displayName} detected.`);
    } else if (m.kind === "fastboot") {
      setStatus("Reading Fastboot bootloader status...");
      const info = await new FastbootClient(session.transport, (x) => log(`Fastboot: ${x}`)).inspectDevice();
      const dm = resolveDeviceMeta(info.product);
      setProfile(blankProfile({ codename: dm.canonicalCodename, model: dm.displayName, manufacturer: dm.vendor, bootloaderVersion: info.bootloaderVersion, flashLocked: info.unlocked === null ? null : !info.unlocked, isAbDevice: info.currentSlot !== null, inspectedViaAdb: true, deviceBanner: `fastboot::${info.product}` }));
      await loadCatalog(dm.canonicalCodename);
      setStatus(info.unlocked === false ? `${dm.displayName} is in Fastboot (Locked). Click '1-Click Unlock Bootloader' below.` : `Ready! ${dm.displayName} is unlocked in Fastboot.`);
    } else if (m.kind === "download_mode") {
      setStatus("Identifying Samsung phone in Download Mode...");
      const dvif = await new LokeReadOnlyClient(session.transport, 5000, 0).queryDeviceInfoOptional();
      const model = dvif?.model || profile?.model || "Samsung Phone";
      const dm = resolveDeviceMeta(inferSamsungCodenameFromModel(model) ?? profile?.codename ?? "unknown", model, "samsung");
      const bl = dvif?.bootloaderVersion || profile?.bootloaderVersion || "";
      setProfile(blankProfile({ ...profile, codename: dm.canonicalCodename, model, manufacturer: "samsung", bootloaderVersion: bl, salesCode: dvif?.salesCode || profile?.salesCode || "", deviceBanner: `download::${model}` }));
      if (bl) setDevBuild(bl);
      log(`Download Mode ready (${model}) — Odin session preserved virgin.`);
      if (dm.canonicalCodename !== "unknown") await loadCatalog(dm.canonicalCodename);
      setStatus(dm.canonicalCodename !== "unknown" ? `${dm.displayName} ready in Download Mode! Choose your OS below and click Install.` : "Samsung Download Mode connected! Search your model in Step 2 below.");
    } else if (m.kind === "recovery_adb") setStatus("Phone is in Recovery Sideload mode! Click 'Install OS Package' in Step 4.");
    else if (m.kind === "cdc_acm") setStatus("Samsung USB Modem detected. Click 'Reboot -> Download Mode' in Advanced Tools or enable USB Debugging.");
  }, 1);

  const handleReconnect = async () => {
    if (!webUsbOk || !navigator.usb) return;
    const devs = await navigator.usb.getDevices();
    await handleConnectUsb(devs[0]);
  };

  const handleDemo = async (preset: "samsung" | "pixel") => {
    if (conn.kind === "usb") await conn.session.close();
    setError(null); setProg(null); setRecFlashed(false); setGappsStage(false); setDoneTitle(null); setPitResult(null); setLokeVer(null);
    const isPx = preset === "pixel";
    setConn({ kind: "demo", preset, stage: isPx ? "fastboot" : "adb" });
    setProfile(blankProfile(isPx
      ? { codename: "shiba", model: "Pixel 8", manufacturer: "Google", brand: "google", marketName: "Pixel 8", bootloaderVersion: "ripcurrent-15.0", androidRelease: "15", flashLocked: false, batteryPercent: 84, isAbDevice: true, inspectedViaAdb: true, deviceBanner: "fastboot::shiba" }
      : { codename: "beyond2lte", model: "SM-G975F", manufacturer: "samsung", brand: "samsung", marketName: "Galaxy S10+", bootloaderVersion: DEMO_S10_PLUS_BUILD, androidRelease: "12", salesCode: "XSA", flashLocked: false, knoxWarrantyBit: 1, batteryPercent: 86, inspectedViaAdb: true, deviceBanner: "device::SM-G975F" }));
    if (!isPx) { setDevBuild(DEMO_S10_PLUS_BUILD); setFwBuild("G975FXXSGHWC2"); }
    setStatus(`Demo active: ${isPx ? "Google Pixel 8 (Fastboot)" : "Samsung Galaxy S10+ (Odin/Loke)"} — loading live OS builds...`);
    await loadCatalog(isPx ? "shiba" : "beyond2lte");
    setStatus(`Demo ready: ${isPx ? "Google Pixel 8 (Unlocked)" : "Samsung Galaxy S10+ (Unlocked)"}. Pick any OS and test 1-Click Install.`);
  };

  const handleDisconnect = async () => {
    if (conn.kind === "usb") await conn.session.close();
    setConn({ kind: "none" }); setProfile(null); setPitResult(null); setLokeVer(null); setRecFlashed(false);
    setStatus(null); setError(null); setProg(null); setGappsStage(false); setDoneTitle(null); setHwSpec(null); log("USB session closed.");
  };

  const adbRebootAndClose = async (session: ConnectedWebUsbSession, target: RebootTarget, msg: string) => {
    await new AdbRebootClient(session.transport, adbOpts).reboot(target);
    await session.close(); setConn({ kind: "none" }); setStatus(msg);
  };

  const handleFastbootUnlock = () => runBusy("Unlock error", async () => {
    if (conn.kind === "demo") {
      await new FastbootClient(createDemoFastbootTransport(false), (m) => log(`Fastboot: ${m}`)).flashingUnlock();
      setProfile((p) => (p ? { ...p, flashLocked: false } : p)); setStatus("Demo Fastboot bootloader unlocked! Ready to install."); return;
    }
    if (conn.kind !== "usb") return;
    if (conn.session.mode.kind === "adb") await adbRebootAndClose(conn.session, "bootloader", "Rebooting into Fastboot! Click 'Connect Phone (USB)' once Fastboot appears, then click '1-Click Unlock Bootloader'.");
    else if (conn.session.mode.kind === "fastboot") {
      setStatus("Unlock command sent! Confirm Unlock Bootloader using Volume + Power on the phone screen.");
      await new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`)).flashingUnlock();
      setProfile((p) => (p ? { ...p, flashLocked: false } : p)); setStatus("Bootloader unlocked! Wait for reboot or reconnect USB to install your OS.");
    }
  });

  const handleModeReboot = (target: RebootTarget) => runBusy("Reboot error", async () => {
    if (conn.kind === "demo") {
      await new AdbRebootClient(createDemoAdbTransport(), { signToken: async () => new Uint8Array(256).fill(0x22), getPublicKeyBytes: async () => new TextEncoder().encode("DEMO_PUBKEY\0") }).reboot(target);
      setConn({ ...conn, stage: target === "download" ? "download_mode" : target === "bootloader" ? "fastboot" : "recovery_adb" });
      setStatus(`Demo phone switched to ${target} mode.`); return;
    }
    if (conn.kind !== "usb") return;
    if (conn.session.mode.kind === "adb") await adbRebootAndClose(conn.session, target, `Rebooting into ${target} mode — click 'Connect Phone (USB)' once it reconnects.`);
    else if (conn.session.mode.kind === "cdc_acm") {
      await conn.session.transport.bulkOut(buildAtRebootDownloadCommand(), 2000);
      await conn.session.close(); setConn({ kind: "none" }); setStatus("Sent Samsung Download Mode command — reconnect USB once the blue Download screen appears.");
    }
  });

  const fetchVerified = async (url: string, sha: string | null, local: File | null, label: string, step: 2 | 3 | 4 = 2): Promise<Uint8Array> => {
    let bytes: Uint8Array;
    if (local) {
      setProg({ step, title: `Reading local ${label}...`, subtitle: local.name, pct: null });
      bytes = new Uint8Array(await local.arrayBuffer());
    } else {
      setProg({ step, title: `Downloading ${label}...`, pct: 4 });
      let resp: Response;
      try { resp = await fetch(url); }
      catch { throw new Error(`Browser CORS blocked direct download from ${new URL(url).hostname}. Use the direct link in Step 2 to save ${label}, pick it as a Local File, and click Install again (or use the Android OTG App for zero-CORS downloads).`); }
      if (!resp.ok) throw new Error(`Download failed (HTTP ${resp.status}) for ${label}`);
      const total = Number(resp.headers.get("content-length") || "0"), track = makeTracker(total);
      if (resp.body) {
        const reader = resp.body.getReader(), chunks: Uint8Array[] = [];
        let got = 0;
        for (;;) {
          const { done, value } = await reader.read(); if (done) break;
          if (value) {
            chunks.push(value); got += value.byteLength;
            if (total > 0) { const s = track(got); setProg({ step, title: `Downloading ${label}`, pct: Math.min(96, s.pct), speed: s.speed, eta: s.eta }); }
          }
        }
        bytes = new Uint8Array(got); let pos = 0;
        for (const c of chunks) { bytes.set(c, pos); pos += c.byteLength; }
      } else bytes = new Uint8Array(await resp.arrayBuffer());
    }
    if (sha) {
      setProg({ step, title: `Verifying SHA-256 for ${label}...`, pct: null });
      const actual = await sha256Hex(bytes);
      if (actual.toLowerCase() !== sha.trim().toLowerCase()) throw new Error(`SHA-256 mismatch for ${label}! Aborted before touching phone.`);
      log(`SHA-256 verified for ${label}: ${actual.slice(0, 16)}...`);
    }
    return bytes;
  };

  const executeInstall = (forGapps = false) => {
    if (!selectedOs) return;
    setShowConfirm(false);
    return runBusy("Install error", async () => {
      if (conn.kind === "demo") {
        setProg({ step: 3, title: `Simulating SHA-256 verified install of ${selectedOs.title}...`, pct: 40 });
        if (conn.preset === "pixel") {
          const fb = new FastbootClient(createDemoFastbootTransport(true), (m) => log(`Demo Fastboot: ${m}`));
          const part = selectedOs.recoveryArtifact?.targetPartition ?? "vendor_boot";
          await fb.flashSafePartition(part, new Uint8Array(4096).fill(0xaa), null, false);
          await fb.rebootRecovery();
          setConn({ ...conn, stage: "recovery_adb" }); setRecFlashed(true);
          setStatus(`Demo complete! Flashed '${part}' via Fastboot and rebooted into Recovery ready for OS sideload.`);
        } else {
          const loke = new LokeControlledWriter(createDemoLokeTransport());
          await loke.handshake(); const sess = await loke.beginSession(); const pit = await loke.dumpPit();
          setPitResult(pit); setLokeVer(sess.protocolVersion);
          await loke.flashAllowedPartition({ session: sess, pit: pit.parsed, partitionName: "RECOVERY", imageBytes: new Uint8Array(4096).fill(0x55), dryRun: true });
          await loke.endSession(false); setConn({ ...conn, stage: "download_mode" }); setRecFlashed(true);
          setStatus(`Demo complete! Verified safe RECOVERY flash (dry-run). Real phones next boot Recovery to sideload ${selectedOs.title}.`);
        }
        return;
      }
      if (conn.kind !== "usb") return setError("Connect your phone via USB first.");
      const mode = conn.session.mode.kind;

      // Stage A: Recovery Sideload (zero-RAM File.slice() streaming for local zips)
      if (mode === "recovery_adb") {
        const art = forGapps ? gappsArt : selectedOs.otaZipArtifact, local = forGapps ? localGapps : localZip;
        const label = forGapps ? "Google Apps (MindTheGapps)" : selectedOs.title;
        if (!art && !local) throw new Error(forGapps ? "MindTheGapps not loaded yet. Pick a local MindTheGapps .zip or check internet." : "Selected OS has no sideloadable .zip.");
        let size: number, readSlice: (o: number, l: number) => Promise<Uint8Array>;
        if (local) {
          size = local.size; readSlice = async (o, l) => new Uint8Array(await local.slice(o, o + l).arrayBuffer());
          log(`Streaming local file zero-RAM: ${local.name} (${fmtBytes(size)})`);
        } else {
          let opfsFile = isOpfsSupported() ? await getCachedOpfsFile(art!.filename) : null;
          if (opfsFile && art!.sha256Hex) {
            setProg({ step: 4, title: `Verifying cached ${art!.filename} (OPFS)...`, pct: null });
            const cachedSha = await hashFileSha256(opfsFile);
            if (cachedSha.toLowerCase() !== art!.sha256Hex.trim().toLowerCase()) opfsFile = null;
            else log(`Instant OPFS cache hit verified for ${art!.filename} (${fmtBytes(opfsFile.size)})!`);
          }
          if (!opfsFile && isOpfsSupported()) {
            let resp: Response;
            try { resp = await fetch(art!.url); }
            catch { throw new Error(`Browser CORS blocked direct download from ${new URL(art!.url).hostname}. Use the direct link in Step 2 to save ${art!.filename}, pick it as a Local File, and click Install again (or use the Android OTG App for zero-CORS downloads).`); }
            if (!resp.ok) throw new Error(`Download failed (HTTP ${resp.status}) for ${art!.filename}`);
            const total = Number(resp.headers.get("content-length") || "0"), dlTrack = makeTracker(total);
            opfsFile = await streamResponseToOpfs(art!.filename, resp, (loaded, tot) => {
              if (tot > 0) { const s = dlTrack(loaded); setProg({ step: 4, title: `Streaming ${art!.filename} to OPFS (Zero-RAM)`, pct: Math.min(96, s.pct), speed: s.speed, eta: s.eta }); }
            });
            if (opfsFile) {
              if (art!.sha256Hex) {
                setProg({ step: 4, title: `Verifying SHA-256 for ${art!.filename} (Zero-RAM)...`, pct: null });
                const actual = await hashFileSha256(opfsFile);
                if (actual.toLowerCase() !== art!.sha256Hex.trim().toLowerCase()) throw new Error(`SHA-256 mismatch for ${art!.filename}! Aborted safely.`);
              }
              refreshOpfs();
            }
          }
          if (opfsFile) {
            const f = opfsFile;
            size = f.size; readSlice = async (o, l) => new Uint8Array(await f.slice(o, o + l).arrayBuffer());
            log(`Streaming from OPFS zero-RAM: ${f.name} (${fmtBytes(size)})`);
          } else {
            const buf = await fetchVerified(art!.url, art!.sha256Hex, null, art!.filename, 4);
            size = buf.byteLength; readSlice = async (o, l) => buf.subarray(o, o + l);
          }
        }
        const track = makeTracker(size);
        const sub = forGapps ? "If target asks 'Signature verification failed — Install anyway?', tap YES!" : "Do NOT unplug USB — phone may pause 2–4 min at ~47% verifying";
        setProg({ step: 4, title: `Connecting to Recovery (${label})...`, subtitle: sub, pct: 0 });
        const res = await new AdbSideloadClient(conn.session.transport, { ...adbOpts, onStatus: (s) => log(`Sideload (${label}): ${s}`) }).sideload(size, readSlice, (_b, hi, tot) => {
          const s = track(hi); setProg({ step: 4, title: `Installing ${label} (${s.pct}%)`, subtitle: sub, pct: Math.round((hi * 100) / Math.max(1, tot)), speed: s.speed, eta: s.eta });
        });
        const ok = res.outcome === "AWAITING_VISUAL_STATUS_0";
        if (ok) {
          if (!forGapps && includeGapps && selectedOs.gappsPolicy === "OPTIONAL_MINDTHEGAPPS") {
            setGappsStage(true); setStatus(`${selectedOs.title} installed! DO NOT REBOOT YET — install Google Apps (MindTheGapps) in Step 4B below.`);
          } else {
            setGappsStage(false); setDoneTitle(forGapps ? `${selectedOs.title} + Google Apps (MindTheGapps)` : selectedOs.title); setStatus(res.message);
          }
        } else setError(res.message);
        log(`Sideload (${label}) result (${res.outcome}): ${res.message}`); return;
      }

      // Stage B: Fastboot multi-partition boot-stack + recovery
      if (meta?.protocol === "FASTBOOT" || mode === "fastboot") {
        if (mode === "adb") { await adbRebootAndClose(conn.session, "bootloader", "Rebooting into Fastboot! Reconnect USB once Fastboot appears, then click Flash Recovery."); return; }
        if (mode === "fastboot") {
          if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery/boot image.");
          const fb = new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`));
          const flashOne = async (art: OsArtifact, local: File | null, prefix: string, fallbackPart: string) => {
            const bytes = await fetchVerified(art.url, art.sha256Hex, local, art.filename, 2);
            const part = art.targetPartition ?? fallbackPart;
            const track = makeTracker(bytes.byteLength);
            setProg({ step: 3, title: `${prefix} '${part}' via Fastboot...`, subtitle: "Do NOT unplug USB cable", pct: 5 });
            await fb.flashSafePartition(part, bytes, art.sha256Hex, false, (p) => {
              const s = track(p.bytesSent); setProg({ step: 3, title: `${prefix} ${part} (${s.pct}%)`, subtitle: "Do NOT unplug USB cable", pct: s.pct, speed: s.speed, eta: s.eta });
            });
            log(`Fastboot flashed '${part}' (${bytes.byteLength} B).`);
          };
          for (const extra of selectedOs.additionalFlashArtifacts ?? []) await flashOne(extra, null, "Flashing boot-stack", extra.filename.replace(/\.img$/i, ""));
          await flashOne(selectedOs.recoveryArtifact, localRec, "Flashing", "recovery");
          await fb.rebootRecovery(); await conn.session.close(); setConn({ kind: "none" }); setRecFlashed(true);
          setStatus(`Recovery flashed! Phone is booting into Recovery -> Format data -> Apply from ADB -> reconnect USB to sideload ${selectedOs.title}.`);
          return;
        }
      }

      // Stage C: Samsung Odin/LOKE v3
      if (mode === "adb" || mode === "cdc_acm") {
        setProg({ step: 3, title: "Switching Samsung phone into Download Mode...", pct: null });
        if (mode === "adb") await adbRebootAndClose(conn.session, "download", "Samsung phone is entering Download Mode! Reconnect USB once the blue Download screen appears, then click Flash Recovery.");
        else { await conn.session.transport.bulkOut(buildAtRebootDownloadCommand(), 2000); await conn.session.close(); setConn({ kind: "none" }); setStatus("Entering Download Mode! Reconnect USB once the blue screen appears."); }
        return;
      }
      if (mode === "download_mode") {
        if (!selectedOs.recoveryArtifact) throw new Error("Selected OS has no recovery.img artifact.");
        const bytes = await fetchVerified(selectedOs.recoveryArtifact.url, selectedOs.recoveryArtifact.sha256Hex, localRec, selectedOs.recoveryArtifact.filename, 2);
        const track = makeTracker(bytes.byteLength);
        setProg({ step: 3, title: "Flashing verified Recovery via Odin/Loke v3...", subtitle: "Do NOT unplug USB cable", pct: 5 });
        const writer = new LokeControlledWriter(conn.session.transport, 5000, 3000);
        await writer.handshake(); const sess = await writer.beginSession(); setLokeVer(sess.protocolVersion);
        const pit = await writer.dumpPit(); setPitResult(pit);
        await writer.flashAllowedPartition({
          session: sess, pit: pit.parsed, partitionName: "RECOVERY", imageBytes: bytes, dryRun: false,
          onProgress: (p) => { const s = track(p.bytesSent); setProg({ step: 3, title: `Flashing Recovery (${p.sliceIndex}/${p.totalSlices})`, subtitle: "Do NOT unplug USB cable", pct: s.pct, speed: s.speed, eta: s.eta }); },
        });
        setProg(null); setWaitRecReboot(true);
        const shouldReboot = await new Promise<boolean>((r) => { recRebootRef.current = r; });
        recRebootRef.current = null; setWaitRecReboot(false);
        try { await writer.endSession(shouldReboot); } catch { /* reboots immediately */ }
        await conn.session.close(); setConn({ kind: "none" }); setRecFlashed(true);
        setStatus(shouldReboot
          ? "Rebooting into Custom Recovery! Keep holding ~12s past the warning screen until Recovery opens -> Format data -> Apply from ADB -> reconnect USB!"
          : `Odin closed safely (--no-reboot)! Now on your phone: ${meta?.recoveryButtonCombo || "Hold Vol Down + Power 7s until black, then immediately hold Vol Up + Power"} until Custom Recovery opens -> Format data -> Apply from ADB -> reconnect USB!`);
      }
    });
  };

  const handleDumpPit = () => runBusy("Loke error", async () => {
    const t = conn.kind === "demo" ? createDemoLokeTransport() : conn.kind === "usb" ? conn.session.transport : null;
    if (!t) return;
    const c = new LokeReadOnlyClient(t);
    await c.handshake(); const s = await c.beginSession(); setLokeVer(s.protocolVersion);
    const d = await c.dumpPit(); setPitResult(d); await c.endSession(false);
    log(`PIT verified: Loke v${s.protocolVersion}, ${d.parsed.entries.length} partitions.`);
  });

  const handleTarInspect = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const f = e.target.files?.[0]; if (!f) return;
    setTarName(f.name);
    const r = inspectTarHeader(new Uint8Array(await f.slice(0, Math.min(f.size, 2 * 1024 * 1024)).arrayBuffer()), pitResult?.parsed);
    setTarReport(r); log(`TAR inspected (${f.name}): validUstar=${r.isValidUstar}, ${r.entries.length} entries.`);
  };

  const isLocked = profile?.flashLocked === true && !meta?.isLockedCarrierVariant;
  const isRecovery = (conn.kind === "usb" && conn.session.mode.kind === "recovery_adb") || (conn.kind === "demo" && conn.stage === "recovery_adb");
  const canInstall = !busy && selectedOs !== null && conn.kind !== "none" && (isRecovery || preFlight.blockingReasons.length === 0);
  const step4Active = waitRecReboot || isRecovery || gappsStage || Boolean(doneTitle);
  const curStep = doneTitle ? 5 : step4Active ? 4 : conn.kind === "none" ? 1 : selectedOs ? 3 : 2;

  const renderProgress = (step: 1 | 2 | 3 | 4) => prog?.step === step && (
    <div className="banner banner-info">
      <div className="row-between">
        <strong>{prog.title}</strong>
        {prog.pct !== null && <span className="mono">{prog.pct}%{prog.speed ? ` · ${prog.speed}` : ""}{prog.eta ? ` · ETA ${prog.eta}` : ""}</span>}
      </div>
      {prog.subtitle && <div className="muted mt-4">{prog.subtitle}</div>}
      {prog.pct !== null && <div className="progress-track mt-8" role="progressbar" aria-valuenow={prog.pct} aria-valuemin={0} aria-valuemax={100} aria-label={prog.title}><div className="progress-fill" style={{ width: `${Math.max(4, Math.min(100, prog.pct))}%` }} /></div>}
    </div>
  );

  const fileRow = (art: OsArtifact | null | undefined, file: File | null, setFile: (f: File | null) => void, accept: string, label: string) => art && (
    <React.Fragment key={label}>
      <a className="small-link" href={art.url} target="_blank" rel="noreferrer">Download {art.filename}</a>
      <label className="file-label small-btn">{file ? `✓ ${file.name}` : label}<input type="file" accept={accept} hidden onChange={(e) => setFile(e.target.files?.[0] ?? null)} /></label>
    </React.Fragment>
  );

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner">
          <div className="brand">
            <div className="brand-mark" aria-hidden="true">
              UAF
              <span className={`brand-led ${conn.kind !== "none" ? "led-live" : ""}`} />
            </div>
            <div>
              <h1>Universal Android Flasher</h1>
              <div className="brand-sub">{t.brandSubPrefix} · v{APP_VERSION}</div>
            </div>
          </div>
          <div className="actions-row">
            <span className={`badge ${conn.kind === "none" ? "badge-dark" : "badge-ok"}`}>{modeLabel()}</span>
            <a className="btn-link" href={URLS.releases} target="_blank" rel="noreferrer">{t.androidApk}</a>
            {conn.kind !== "none" && <button onClick={handleDisconnect} disabled={busy}>{t.disconnect}</button>}
          </div>
        </div>
      </header>

      <main className="wizard-shell">
        <section className="hero-showcase" aria-label="Universal Android Flasher overview">
          <div className="hero-instrument">
            <div>
              <p className="hero-eyebrow">{t.heroEyebrow}</p>
              <h2 className="hero-title">{t.heroTitle}</h2>
              <p className="hero-lead">{t.heroLead}</p>
            </div>
            <div className="hero-diagram" aria-hidden="true">
              <div className="diagram-head">
                <span>SIGNAL PIPELINE</span>
                <span className="diagram-dot">SHA-256 GUARD</span>
              </div>
              <svg className="diagram-svg" viewBox="0 0 320 68" fill="none" xmlns="http://www.w3.org/2000/svg">
                <rect x="1" y="10" width="68" height="44" rx="5" fill="#131519" stroke="#363C49" />
                <text x="35" y="29" textAnchor="middle" fill="#F2F4F7" fontSize="10" fontFamily="monospace">USB-C</text>
                <text x="35" y="43" textAnchor="middle" fill="#828B9C" fontSize="8.5" fontFamily="monospace">29 VIDs</text>
                <line x1="69" y1="32" x2="86" y2="32" stroke="#363C49" />
                <rect x="86" y="10" width="70" height="44" rx="5" fill="#131519" stroke="#363C49" />
                <text x="121" y="29" textAnchor="middle" fill="#F2F4F7" fontSize="10" fontFamily="monospace">PROTO</text>
                <text x="121" y="43" textAnchor="middle" fill="#828B9C" fontSize="8.5" fontFamily="monospace">ODIN · FB</text>
                <line x1="156" y1="32" x2="173" y2="32" stroke="#363C49" />
                <rect x="173" y="10" width="68" height="44" rx="5" fill="#131519" stroke="#363C49" />
                <text x="207" y="29" textAnchor="middle" fill="#F2F4F7" fontSize="10" fontFamily="monospace">VERIFY</text>
                <text x="207" y="43" textAnchor="middle" fill="#34D399" fontSize="8.5" fontFamily="monospace">SHA-256</text>
                <line x1="241" y1="32" x2="258" y2="32" stroke="#363C49" />
                <rect x="258" y="10" width="61" height="44" rx="5" fill="#131519" stroke="#363C49" />
                <text x="288" y="29" textAnchor="middle" fill="#F2F4F7" fontSize="10" fontFamily="monospace">FLASH</text>
                <text x="288" y="43" textAnchor="middle" fill="#828B9C" fontSize="8.5" fontFamily="monospace">STATUS 0</text>
              </svg>
            </div>
          </div>
          <div className="hero-bar">
            <div className="hero-stats">
              <span className="hero-pill">{edgeIndex ? `${edgeIndex.stats.devices}+ Phones · ${edgeIndex.stats.oems} OEMs` : "638+ Phones · 56 OEMs"}</span>
              <span className="hero-pill">{edgeIndex ? `${edgeIndex.stats.builds.toLocaleString()}+ Builds · ${edgeIndex.stats.ecosystems} OSes` : "2,720+ Builds · 15 OSes"}</span>
              {relStats && <span className="hero-pill">{relStats.latestTag} · {relStats.totalDownloads.toLocaleString()} Downloads</span>}
            </div>
            <div className="actions-row">
              <a className="small-link link-sky" href={URLS.safety} target="_blank" rel="noreferrer">Safety &amp; Regions Guide</a>
              <a className="small-link link-gold" href={URLS.repo} target="_blank" rel="noreferrer">GitHub Repo</a>
            </div>
          </div>
        </section>

        <div className="view-tabs" role="tablist" aria-label="Workspace mode">
          <button type="button" role="tab" data-tab="flasher" aria-selected={activeTab === "flasher"} className={`view-tab ${activeTab === "flasher" ? "active" : ""}`} onClick={() => setActiveTab("flasher")}>
            {t.tabFlasher}
          </button>
          <button type="button" role="tab" data-tab="explorer" aria-selected={activeTab === "explorer"} className={`view-tab ${activeTab === "explorer" ? "active" : ""}`} onClick={() => setActiveTab("explorer")}>
            {t.tabExplorer} {edgeIndex ? `(${edgeIndex.stats.devices})` : "(638+)"}
          </button>
        </div>

        {activeTab === "explorer" ? (
          <section className="card" aria-label="Instant Universal Android Device Explorer">
            <div className="row-between">
              <div className="step-head"><span className="badge badge-muted">Sharded Edge Index</span><h2>{t.explorerTitle}</h2></div>
              {edgeIndex && <span className="muted text-xs">{explorerMatches.length} of {edgeIndex.stats.devices} models · Updated {edgeIndex.generatedAt.slice(0, 10)}</span>}
            </div>
            <p className="muted">Instantly search <strong>{edgeIndex?.stats.devices ?? 638}+ Android models across {edgeIndex?.stats.oems ?? 56} OEMs</strong> and <strong>{edgeIndex?.stats.builds.toLocaleString() ?? "2,720"}+ official OS builds</strong> across <strong>{edgeIndex?.stats.ecosystems ?? 15} live OS ecosystems</strong> with zero rate limits. Click any phone to load its verified OS builds, boot-stack partitions, and regional safety rules straight into the Flasher.</p>
            <div className="explorer-filters">
              <input placeholder={t.explorerSearchPlaceholder} value={expSearch} onChange={(e) => setExpSearch(e.target.value)} spellCheck={false} />
              <select aria-label={t.explorerFilterOem} value={expOem} onChange={(e) => setExpOem(e.target.value)}>
                <option value="ALL">{t.explorerAllOems} ({explorerOems.length})</option>
                {explorerOems.map((o) => <option key={o} value={o}>{o}</option>)}
              </select>
            </div>
            {explorerEcosystems.length > 0 && (
              <div className="chip-row" role="group" aria-label="Filter by OS ecosystem">
                <button type="button" className={`chip ${expEco === "ALL" ? "active" : ""}`} onClick={() => setExpEco("ALL")}>{t.explorerAllOses}</button>
                {explorerEcosystems.map((eco) => (
                  <button type="button" key={eco} className={`chip ${expEco === eco ? "active" : ""}`} onClick={() => setExpEco(expEco === eco ? "ALL" : eco)}>
                    {eco} ({edgeIndex?.stats.byProvider[eco] ?? 0})
                  </button>
                ))}
              </div>
            )}
            {edgeLoading && !edgeIndex ? (
              <div className="banner banner-info" role="status" aria-live="polite">
                <strong>{t.explorerLoading}</strong>
              </div>
            ) : edgeError && !edgeIndex ? (
              <div className="banner banner-danger row-between" role="alert">
                <span><strong>Offline / Network Error:</strong> {edgeError}</span>
                <button type="button" onClick={loadEdgeIndex}>{t.retryLoadingCatalog}</button>
              </div>
            ) : (
              <>
                <div className="explorer-grid">
                  {explorerMatches.slice(0, 48).map((d) => (
                    <div key={d.c} className="explorer-card">
                      <div className="row-between">
                        <strong>{d.v} {d.n}</strong>
                        <span className={`badge ${d.p === "S" ? "badge-warn" : "badge-info"} text-xs`}>{d.p === "S" ? "Samsung Odin" : "Fastboot"}</span>
                      </div>
                      <div className="mono muted">{d.r}{d.m?.length ? ` · ${d.m.slice(0, 2).join(", ")}` : ""} · Android {d.a}</div>
                      <div className="actions-row">
                        {d.o.slice(0, 4).map((p) => <span key={p} className="badge badge-muted text-xs">{p}</span>)}
                        {d.o.length > 4 && <span className="badge badge-muted text-xs">+{d.o.length - 4} more</span>}
                      </div>
                      <button type="button" className="small-btn mt-4" onClick={() => handleLoadFromExplorer(d)}>Load {d.o.length} {d.o.length === 1 ? "OS" : "OSes"} into Flasher</button>
                    </div>
                  ))}
                </div>
                {explorerMatches.length > 48 && <p className="muted">Showing top 48 of {explorerMatches.length} matching phones — type more characters or pick an OEM/OS filter to narrow down instantly.</p>}
                {explorerMatches.length === 0 && <div className="banner banner-warn">No pre-indexed devices matched &quot;{expSearch}&quot;. You can still switch to the Flasher tab and connect any unlockable Project Treble phone over USB!</div>}
              </>
            )}
          </section>
        ) : (
          <>
        <nav className="stepper" aria-label="Install progress">
          {([t.stepConnect, t.stepChooseOs, t.stepRecovery, t.stepSideload] as const).map((lbl, i) => (
            <div key={i} className={`stepper-item ${curStep > i + 1 ? "done" : curStep === i + 1 ? "active" : ""}`} aria-current={curStep === i + 1 ? "step" : undefined}>
              <span>{curStep > i + 1 ? "✓" : i + 1}</span>{lbl}
            </div>
          ))}
        </nav>

        <div className={`banner ${webUsbOk ? "banner-info" : "banner-warn"}`}>
          {webUsbOk ? (
            <><strong>Web Flashing Active (Zero App Install):</strong> Flash directly from your browser over USB — supports Samsung Odin, multi-partition Fastboot, Recovery Sideload &amp; Google Apps (MindTheGapps). Prefer phone-to-phone OTG with zero browser CORS limits? <a href={URLS.releases} target="_blank" rel="noreferrer">Download the Android APK</a>.</>
          ) : (
            <><strong>Browser note:</strong> WebUSB works in <strong>Chrome, Edge, or Brave</strong> (Android, ChromeOS, Linux, macOS, Windows). Try <strong>Demo Mode</strong> below or install the native <a href={URLS.releases} target="_blank" rel="noreferrer">Android Phone-to-Phone OTG APK</a>.</>
          )}
        </div>

        {status && <div className="banner banner-info">{status}</div>}
        {error && <div className="banner banner-danger">{error}</div>}
        {hotplug && (
          <div className="banner banner-ok row-between">
            <span>{hotplug}</span>
            <button onClick={handleReconnect} disabled={busy}>Reconnect Now</button>
          </div>
        )}

        {/* STEP 1: CONNECT & AUTO-DETECT */}
        <section className="card" ref={step1Ref}>
          <div className="step-head"><span className={`step-pill ${curStep > 1 ? "step-done" : ""}`}>{curStep > 1 ? "✓ Step 1" : "Step 1"}</span><h2>{t.step1Heading}</h2></div>
          {conn.kind === "none" ? (
            <>
              <p className="muted">{t.step1Lead}</p>
              <div className="visual-checks">
                <div className="visual-title">{t.quickStartTitle}</div>
                <div className="muted">{t.quickStart1}</div>
                <div className="muted">{t.quickStart2}</div>
                <div className="muted">{t.quickStart3}</div>
              </div>
              <div className="banner banner-danger"><strong>{t.riskWarningTitle}</strong> {t.riskWarningBody}</div>
              <div className="actions-row">
                <button className="primary btn-lg" onClick={() => handleConnectUsb()} disabled={busy || !webUsbOk}>{busy ? t.connecting : t.connectPhoneUsb}</button>
                <button data-demo="pixel" onClick={() => handleDemo("pixel")} disabled={busy}>{t.demoPixel8}</button>
                <button data-demo="samsung" onClick={() => handleDemo("samsung")} disabled={busy}>{t.demoSamsung}</button>
              </div>
              {renderProgress(1)}
            </>
          ) : (
            <>
              <div className="device-hero">
                <div>
                  <div className="device-title">
                    {meta?.displayName ?? profile?.model ?? "Connected Android Phone"}{" "}
                    {meta && <span className={`badge ${meta.hardwareVerified ? "badge-ok" : "badge-muted"}`}>{meta.hardwareVerified ? "✓ Tested on Hardware" : "Community / Untested"}</span>}
                  </div>
                  <div className="device-meta">
                    {meta ? `${meta.canonicalCodename} · ${meta.protocol === "FASTBOOT" ? "Fastboot" : "Samsung Odin"}` : modeLabel()}
                    {profile?.androidRelease ? ` · Android ${profile.androidRelease}` : ""}
                    {profile?.batteryPercent != null ? ` · Battery ${profile.batteryPercent}%` : ""}
                    {profile?.flashLocked === false ? " · Bootloader Unlocked" : profile?.flashLocked === true ? " · Bootloader Locked" : ""}
                  </div>
                </div>
                <button onClick={() => handleConnectUsb()} disabled={busy || !webUsbOk}>Reconnect / Refresh</button>
              </div>
              {renderProgress(1)}
              {hwSpec && (
                <div className="banner banner-info">
                  <strong>✓ Live Official Hardware Spec ({hwSpec.vendor} {hwSpec.name}):</strong>{" "}
                  {hwSpec.bootStackPartitions.length ? `Auto boot-stack: ${hwSpec.bootStackPartitions.join(" + ")} → ${hwSpec.recoveryPartitionName}` : `Recovery partition: ${hwSpec.recoveryPartitionName}`}
                  {" · "}{hwSpec.isAbDevice ? "A/B Seamless Slots" : "Single-Slot"}
                  {hwSpec.requiredStockAndroidVersion ? ` · Stock Android ${hwSpec.requiredStockAndroidVersion} Baseline` : ""}
                  {hwSpec.recoveryBootCombo && <div className="muted mt-4">Recovery combo: {hwSpec.recoveryBootCombo}</div>}
                </div>
              )}
            </>
          )}

          {meta?.isLockedCarrierVariant && <div className="banner banner-danger"><strong>Carrier-Locked Device:</strong> {meta.displayName} ({profile?.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked.</div>}
          {meta?.isChinaHkSnapdragonSamsung && !meta.isLockedCarrierVariant && <div className="banner banner-warn"><strong>Regional Chipset Warning ({profile?.model}):</strong> Hong Kong / Taiwan / China Open Snapdragon Samsung models (&apos;0&apos; suffix) are unlockable, but use a DIFFERENT Snapdragon chipset &amp; codename than Global Exynos (&apos;F&apos;/&apos;B&apos;/&apos;N&apos;). NEVER cross-flash Exynos builds!</div>}

          {meta && meta.regionalWarnings.length > 0 && (
            <details className="visual-checks warn-box" open={meta.isChinaHkSnapdragonSamsung || meta.unlockMethod !== "FASTBOOT_DIRECT" && meta.unlockMethod !== "SAMSUNG_ODIN_TOGGLE"}>
              <summary className="visual-title warn-title">{meta.vendor} Regional &amp; Bootloader Safety Rules</summary>
              <div className="stack-6 mt-6">
                {meta.vendorUnlockNote && <div className="muted warn-text bold">{meta.vendorUnlockNote}</div>}
                <ul className="clean-list warn-text">{meta.regionalWarnings.map((w, i) => <li key={i}>{w}</li>)}</ul>
                <div className="banner banner-danger">{meta.neverRelockWarning}</div>
                <a className="small-link" href={URLS.safety} target="_blank" rel="noreferrer">Read Full Regional &amp; Brand Safety Guide →</a>
              </div>
            </details>
          )}

          {isLocked && meta && (
            <div className="unlock-card">
              <div className="unlock-title">One-Time Bootloader Unlock Required</div>
              <div className="banner banner-danger"><strong>WARNING:</strong> Unlocking permanently erases ALL photos, apps, and data on {meta.displayName}. Back up first!</div>
              {meta.protocol === "FASTBOOT" ? (
                <>
                  <p className="muted">{meta.vendorUnlockNote}</p>
                  <div className="actions-row">
                    <button className="primary" onClick={handleFastbootUnlock} disabled={busy}>1-Click Unlock Bootloader (Fastboot)</button>
                    {meta.vendor.toLowerCase() === "motorola" && conn.kind === "usb" && conn.session.mode.kind === "fastboot" && (
                      <button disabled={busy} onClick={() => runBusy("Moto unlock data", async () => {
                        const out = await new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`)).oemGetUnlockData();
                        setOemUnlockData(out); setStatus("Motorola unlock data read! Paste it on Motorola's Unlock Portal, then enter your unlock key below.");
                      })}>Get Motorola Unlock Data</button>
                    )}
                  </div>
                  {oemUnlockData && <pre className="console console-sm">{oemUnlockData}</pre>}
                  {["motorola", "sony"].includes(meta.vendor.toLowerCase()) && conn.kind === "usb" && conn.session.mode.kind === "fastboot" && (
                    <form
                      className="inline-search"
                      onSubmit={(e) => {
                        e.preventDefault();
                        if (!busy && oemKey.trim()) {
                          runBusy("OEM key", async () => {
                            await new FastbootClient(conn.session.transport, (m) => log(`Fastboot: ${m}`)).oemUnlockWithKey(oemKey, meta.vendor.toLowerCase() === "sony");
                            setProfile((p) => (p ? { ...p, flashLocked: false } : p)); setStatus("✓ Unlock key accepted by bootloader!");
                          });
                        }
                      }}
                    >
                      <input placeholder={meta.vendor.toLowerCase() === "sony" ? "Sony IMEI unlock key" : "Motorola 20-char unlock key"} value={oemKey} onChange={(e) => setOemKey(e.target.value)} />
                      <button type="submit" className="primary" disabled={busy || !oemKey.trim()}>Send Unlock Key</button>
                    </form>
                  )}
                </>
              ) : (
                <>
                  <p className="muted">Samsung requires one hardware confirmation (keep USB plugged in):<br />1. Click below to restart, then immediately <strong>{meta.unlockButtonCombo}</strong> → tap Volume Up.<br />2. On Welcome: connect Wi-Fi briefly (clears Samsung KG lock), skip accounts, and reconnect USB.</p>
                  <button className="primary" disabled={busy} onClick={() => runBusy("Unlock reboot", async () => {
                    if (conn.kind === "usb" && conn.session.mode.kind === "adb") await adbRebootAndClose(conn.session, "normal", `Restarting now! ${meta.unlockButtonCombo}.`);
                    else setStatus(`Restarting now! ${meta.unlockButtonCombo}.`);
                  })}>1-Click Reboot to Unlock Screen</button>
                </>
              )}
            </div>
          )}
        </section>

        {/* STEP 2: CHOOSE OS */}
        <section className="card" ref={step2Ref}>
          <div className="row-between">
            <div className="step-head">
              <span className={`step-pill ${curStep > 2 ? "step-done" : ""}`}>{curStep > 2 ? "✓ Step 2" : "Step 2"}</span>
              <h2>{t.step2Heading}</h2>
              {catalogLoading && <span className="muted">Loading official releases...</span>}
              {!catalogLoading && catalogMeta?.fromEdge && <span className="badge badge-muted text-xs">Edge Index · {catalogMeta.latencyMs ?? 2}ms</span>}
            </div>
            <div className="actions-row">
              {profile && !catalogLoading && (
                <button type="button" className="small-btn" onClick={() => loadCatalog(profile.codename, { rawCodename: profile.rawCodename, trebleEnabled: profile.trebleEnabled, cpuArch: profile.cpuArch, forceLive: true })}>
                  ↻ Refresh Live
                </button>
              )}
              {opfsItems.length > 0 && (
                <button type="button" className="small-btn" onClick={async () => { await clearOpfsCache(); refreshOpfs(); setStatus("Cleared browser OPFS download cache."); }}>
                  Clear Cache ({fmtBytes(opfsItems.reduce((s, x) => s + x.sizeBytes, 0))})
                </button>
              )}
            </div>
          </div>
          {catalogError && (
            <div className="banner banner-danger row-between" role="alert">
              <span><strong>Offline / Network Error:</strong> {catalogError}</span>
              <button
                type="button"
                disabled={catalogLoading}
                onClick={() => {
                  const last = lastCatalogReqRef.current;
                  if (last) loadCatalog(last.codename, last.opts);
                }}
              >
                {t.retry}
              </button>
            </div>
          )}
          {catalog.length === 0 ? (
            <div>
              <p className="muted">Connect any Android phone above — or search all <strong>{edgeIndex?.stats.devices ?? (globalDir.length || 638)}+ global models across {edgeIndex?.stats.oems ?? 56} OEMs</strong> and <strong>{edgeIndex?.stats.ecosystems ?? 15} live OS ecosystems</strong> (LineageOS, microG, /e/OS, Evolution X, DerpFest, Project Infinity X, AxionAOSP, Paranoid Android, crDroid, PixelOS, GrapheneOS, CalyxOS, RisingOS, YAAP &amp; Project Treble GSI):</p>
              <form
                className="inline-search"
                onSubmit={(e) => {
                  e.preventDefault();
                  if (!catalogLoading && manualQuery.trim()) {
                    handleManualBrowse(manualQuery);
                  }
                }}
              >
                <input ref={step2InputRef} placeholder={t.step2SearchPlaceholder} value={manualQuery} onChange={(e) => setManualQuery(e.target.value)} spellCheck={false} />
                <button type="submit" disabled={catalogLoading || !manualQuery.trim()}>{t.browseOses}</button>
              </form>
              {manualQuery.trim().length >= 2 && globalDir.length > 0 && (
                <div className="actions-row mt-8">
                  {globalDir.filter((d) => `${d.vendor} ${d.name} ${d.codename}`.toLowerCase().includes(manualQuery.trim().toLowerCase())).slice(0, 6).map((d) => (
                    <button type="button" key={d.codename} className="small-btn" onClick={() => { setManualQuery(`${d.vendor} ${d.name}`); handleManualBrowse(d.codename); }}>{d.vendor} {d.name} ({d.codename})</button>
                  ))}
                </div>
              )}
            </div>
          ) : (
            <>
              <div className="step2-device-bar">
                <div className="actions-row">
                  <strong>{meta?.displayName ?? profile?.model ?? "Selected Phone"}</strong>
                  <span className="mono muted">{meta?.canonicalCodename ?? profile?.codename ?? ""} · {catalog.length} OS {catalog.length === 1 ? "option" : "options"}</span>
                  {conn.kind === "none" && <span className="badge badge-muted text-xs">{t.browsingPreview}</span>}
                </div>
                <div className="actions-row">
                  <button type="button" className="small-btn" onClick={handleClearManualDevice} disabled={busy}>{t.changePhone}</button>
                  {conn.kind === "none" && (
                    <button type="button" className="small-btn" onClick={() => setActiveTab("explorer")} disabled={busy}>{t.tabExplorer}</button>
                  )}
                </div>
              </div>
              <div className="os-grid">
                {(showAllOs || catalog.length <= 6 ? catalog : catalog.filter((os, i) => i < 6 || os.id === selectedOs?.id)).map((os) => {
                  const [gLbl, gCls] = GAPPS_BADGE[os.gappsPolicy ?? ""] ?? ["Optional Google Apps", "badge-muted"];
                  const metaLine = [
                    `Android ${os.androidVersion}`,
                    os.releaseDate,
                    os.otaZipArtifact?.sizeBytes ? fmtBytes(os.otaZipArtifact.sizeBytes) : "",
                  ].filter(Boolean).join(" · ");
                  return (
                    <button type="button" key={os.id} className={`os-card ${selectedOs?.id === os.id ? "os-card-selected" : ""}`} onClick={() => { setSelectedId(os.id); setGappsStage(false); }}>
                      <div className="os-card-top">
                        <strong>{os.title}</strong>
                        <span className={`badge ${!os.archived && os.tier === "TIER_1_VERIFIED" ? "badge-ok" : "badge-muted"}`}>{os.archived ? "Archived" : os.tier === "TIER_1_VERIFIED" ? "✓ Verified" : "Official"}</span>
                      </div>
                      <div className="actions-row">
                        <span className={`badge ${gCls} text-xs`}>{gLbl}</span>
                        {os.isTrebleGsi ? <span className="badge badge-warn text-xs">Universal Treble GSI</span>
                          : (os.additionalFlashArtifacts?.length ?? 0) > 0 ? <span className="badge badge-info text-xs">Auto {(os.additionalFlashArtifacts?.length ?? 0) + 1}-Part Boot Stack</span>
                            : !os.recoveryArtifact && os.provider !== "GrapheneOS" ? <span className="badge badge-muted text-xs">Needs Custom Recovery</span> : null}
                      </div>
                      <p className="muted">{os.summary}</p>
                      <div className="os-card-meta">{metaLine}</div>
                    </button>
                  );
                })}
              </div>
              {catalog.length > 6 && (
                <div>
                  <button type="button" className="small-btn" onClick={() => setShowAllOs((v) => !v)}>
                    {showAllOs ? "Show primary 6 OS options" : `Show all ${catalog.length} OS options`}
                  </button>
                </div>
              )}

              {selectedOs && selectedOs.tier !== "STOCK_RECOVERY_ANCHOR" && (
                <div className="section-divider stack-8">
                  {selectedOs.gappsPolicy === "INCLUDED_GAPPS" ? (
                    <div className="banner banner-ok"><strong>✓ Google Play Store Built-In ({selectedOs.provider}):</strong> Google Play Services are already bundled. Do <strong>NOT</strong> flash MindTheGapps on top!</div>
                  ) : selectedOs.gappsPolicy === "BUILT_IN_MICROG" ? (
                    <div className="banner banner-info"><strong>Built-In MicroG:</strong> {selectedOs.provider} includes open-source MicroG for Play Store app compatibility without Google tracking. Do <strong>NOT</strong> flash MindTheGapps.</div>
                  ) : selectedOs.gappsPolicy === "SANDBOXED_GPLAY" ? (
                    <div className="banner banner-info"><strong>Sandboxed Google Play (Pixel Exclusive · Bootloader Re-Lockable):</strong> NEVER flash MindTheGapps on GrapheneOS! Install Sandboxed Google Play inside GrapheneOS Apps after booting. For initial install with Verified Boot keys, use the <a href={selectedOs.officialGuideUrl ?? "https://grapheneos.org/install/web"} target="_blank" rel="noreferrer">Official GrapheneOS Web Installer</a>.</div>
                  ) : (
                    <>
                      <strong>Google Apps (Play Store, Gmail, Maps)</strong>
                      <div className="actions-row">
                        <button type="button" className={includeGapps ? "btn-install" : ""} onClick={() => setIncludeGapps(true)} disabled={busy}>{includeGapps ? "✓ " : ""}Include Google Apps (MindTheGapps{gappsArt ? ` · ${fmtBytes(gappsArt.sizeBytes)}` : gappsLoading ? " · checking..." : ""})</button>
                        <button type="button" className={!includeGapps ? "primary" : ""} onClick={() => setIncludeGapps(false)} disabled={busy}>{!includeGapps ? "✓ " : ""}No Google Apps (Pure De-Googled)</button>
                      </div>
                      <div className="banner banner-warn"><strong>IMPORTANT:</strong> Google Apps MUST be installed in Recovery <strong>BEFORE</strong> first boot. If you boot without Google Apps first, a factory reset is required to add them later.</div>
                      {includeGapps && (profile?.isCustomOs || isRecovery) && (
                        <div className="actions-row">
                          <button type="button" className="btn-install" disabled={busy} onClick={async () => { setGappsStage(true); if (conn.kind === "usb" && conn.session.mode.kind === "adb") await handleModeReboot("recovery"); }}>
                            Already on {selectedOs.provider}? Add Google Apps Only (Skip Re-Flashing OS)
                          </button>
                        </div>
                      )}
                    </>
                  )}
                  {selectedOs.warnings.length > 0 && (selectedOs.tier === "TIER_2_ADVANCED" || selectedOs.archived) && (
                    <div className="banner banner-warn">
                      <strong>{selectedOs.provider} Notes:</strong>
                      <ul className="clean-list">{selectedOs.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul>
                      {selectedOs.officialGuideUrl && <a className="small-link" href={selectedOs.officialGuideUrl} target="_blank" rel="noreferrer">Open Official {selectedOs.provider} Page →</a>}
                    </div>
                  )}
                </div>
              )}

              {selectedOs && (selectedOs.recoveryArtifact || selectedOs.otaZipArtifact || (includeGapps && gappsArt)) && (
                <div className="cors-helper">
                  <span className="muted">Direct downloads &amp; zero-RAM local file pickers (use if a mirror blocks browser CORS — local zips stream without loading into RAM):</span>
                  <div className="actions-row mt-6">
                    {fileRow(selectedOs.recoveryArtifact, localRec, setLocalRec, ".img", "Pick local recovery .img")}
                    {fileRow(selectedOs.otaZipArtifact, localZip, setLocalZip, ".zip", "Pick local OS .zip")}
                    {includeGapps && fileRow(gappsArt, localGapps, setLocalGapps, ".zip", "Pick local MindTheGapps .zip")}
                  </div>
                </div>
              )}
              {renderProgress(2)}
            </>
          )}
        </section>

        {/* STEP 3: FLASH CUSTOM RECOVERY */}
        {step4Active ? (
          <section className="card card-ok"><div className="step-head"><span className="badge badge-ok">✓ Step 3</span><h2>Custom Recovery Ready — Continue in Step 4 Below</h2></div></section>
        ) : (
          <section className="card">
            <div className="step-head"><span className="step-pill">Step 3</span><h2>{t.step3Heading}</h2></div>
            {conn.kind === "none" && selectedOs && (
              <div className="banner banner-info row-between">
                <span>{t.step3ConnectRequired}</span>
                <div className="actions-row">
                  <button type="button" className="small-btn" onClick={() => step1Ref.current?.scrollIntoView({ behavior: "smooth", block: "start" })}>{t.step3GoToStep1}</button>
                  <button type="button" className="small-btn" onClick={() => handleDemo(meta?.protocol === "SAMSUNG_ODIN" ? "samsung" : "pixel")} disabled={busy}>{t.step3TryDemo}</button>
                </div>
              </div>
            )}
            {!isRecovery && preFlight.blockingReasons.length > 0 && conn.kind !== "none" && (
              <div className="banner banner-danger"><strong>Before installing:</strong><ul className="clean-list">{preFlight.blockingReasons.map((r, i) => <li key={i}>{r}</li>)}</ul></div>
            )}
            {preFlight.requiresDownloadModeVisualCheck && !isRecovery && (
              <div className="visual-checks">
                <div className="visual-title">Confirm on Samsung Download Mode screen:</div>
                {([["confirmedOemLockOff", "OEM LOCK shows OFF (U)"], ["confirmedKgChecking", "KG STATUS shows CHECKING (not Prenormal)"], ["confirmedFrpLockOff", "FRP LOCK shows OFF"]] as const).map(([k, lbl]) => (
                  <label key={k} className="check-row"><input type="checkbox" checked={visual[k]} onChange={(e) => setVisual((v) => ({ ...v, [k]: e.target.checked }))} /><span>{lbl}</span></label>
                ))}
              </div>
            )}
            <div className="actions-row">
              <button className="btn-install btn-lg" disabled={!canInstall} onClick={() => setShowConfirm(true)}>
                {busy ? "Working..." : selectedOs ? `Flash Recovery for ${selectedOs.provider}${includeGapps ? " + Google Apps" : ""}` : t.selectOsInStep2}
              </button>
            </div>
            {renderProgress(3)}
            {recFlashed && meta && (
              <div className="banner banner-ok">
                <strong>Recovery Installed!</strong>{" "}
                {meta.protocol === "FASTBOOT" ? "Your phone is rebooting into Recovery. Tap Factory reset -> Format data -> Apply update -> Apply from ADB -> reconnect USB." : `Next on your phone: ${meta.recoveryButtonCombo}. Then Factory reset -> Format data -> Apply from ADB -> reconnect USB.`}
              </div>
            )}
          </section>
        )}

        {/* STEP 4: RECOVERY REBOOT, 2-STAGE SIDELOAD & COMPLETION */}
        {(isRecovery || gappsStage) && !doneTitle && (
          <section ref={step4Ref} className="card card-active">
            <div className="step-head"><span className="step-pill">{gappsStage ? "Step 4B" : "Step 4"}</span><h2>{gappsStage ? "Install Google Apps (MindTheGapps)" : "Custom Recovery Connected — Install OS"}</h2></div>
            {gappsStage ? (
              <>
                <div className="banner banner-danger"><strong>DO NOT REBOOT TO SYSTEM YET!</strong> Google Apps must be flashed in Recovery BEFORE your first boot.</div>
                <p className="muted">
                  {profile?.isAbDevice ? <>1. Required on A/B phones: tap <strong>Advanced → Reboot to Recovery</strong>.<br />2. Tap <strong>Apply update → Apply from ADB</strong>.</> : <>1. If you already booted once, tap <strong>Factory reset → Format data</strong> first.<br />2. Tap <strong>Apply update → Apply from ADB</strong>.</>}
                  <br />3. Click below to stream <strong>MindTheGapps</strong>!
                </p>
                <div className="banner banner-warn"><strong>EXPECTED PROMPT:</strong> Recovery will ask <em>&quot;Signature verification failed — Install anyway?&quot;</em> — tap <strong>YES</strong>!</div>
              </>
            ) : (
              <>
                <p className="muted">1. Tap <strong>Factory reset → Format data / factory reset → Format data</strong>.<br />2. Tap <strong>Back → Apply update → Apply from ADB</strong>.<br />3. {includeGapps ? `Install ${selectedOs?.provider ?? "OS"} first — DO NOT reboot (Step 4B installs Google Apps next!).` : 'Wait for "Now send the package...", then click below!'}</p>
                <div className="banner banner-info"><strong>Normal during install (do NOT unplug):</strong> Pausing 2–4 min at ~47% (<em>Verifying update package...</em>) and seeing <code>ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature</code> before <em>Flashing initial dynamic partitions...</em> are 100% normal when upgrading from Stock Samsung.</div>
              </>
            )}
            {renderProgress(4)}
            <div className="actions-row">
              {isRecovery ? (
                <button className="btn-install btn-lg" disabled={!canInstall} onClick={() => executeInstall(gappsStage)}>
                  {busy ? (gappsStage ? "Installing Google Apps..." : "Installing OS...") : gappsStage ? "I'm in 'Apply from ADB' — Install Google Apps" : `I'm in 'Apply from ADB' — Install ${selectedOs?.provider ?? "OS"}`}
                </button>
              ) : <button className="primary btn-lg" onClick={() => handleConnectUsb()} disabled={busy || !webUsbOk}>Connect Target Phone in Recovery (USB)</button>}
            </div>
          </section>
        )}

        {waitRecReboot && (
          <section ref={step4Ref} className="card card-warn">
            <div className="step-head"><span className="step-pill">Step 4</span><h2>Boot Into Custom Recovery (Hold Buttons First!)</h2></div>
            <div className="banner banner-danger"><strong>HOLD BUTTONS BEFORE CLICKING REBOOT:</strong> Samsung blocks software Recovery boots. Hold them BEFORE clicking Reboot, and do NOT let go until Custom Recovery opens!</div>
            <p className="muted warn-text">1. Keep USB plugged in and press &amp; hold <strong>{meta?.recoveryHoldOnlyButtons || "Volume Up + Power"}</strong> RIGHT NOW.<br />2. While STILL holding, click the green button below.<br />3. Keep holding ~12 seconds past the unlocked bootloader warning until Custom Recovery opens!</p>
            <div className="actions-row">
              <button className="btn-install btn-lg" onClick={() => recRebootRef.current?.(true)}>I&apos;m Holding the Buttons — Reboot Now</button>
              <button onClick={() => recRebootRef.current?.(false)}>Close Odin (Manual Vol Down + Power)</button>
            </div>
          </section>
        )}

        {doneTitle && (
          <section ref={step4Ref} className="card card-ok">
            <div className="step-head"><span className="badge badge-ok">Done!</span><h2>✓ Installation Complete — {doneTitle}</h2></div>
            <p className="muted ok-text">1. Confirm the target phone says <strong>Install completed with status 0</strong>.<br />2. Tap <strong>Reboot system now</strong> on the target phone.<br />3. You can unplug USB now — first boot takes 2–4 minutes!</p>
            <div className="actions-row">
              <a className="btn-link" href={URLS.feedback} target="_blank" rel="noreferrer">Report Test Success on GitHub</a>
              <button onClick={() => setDoneTitle(null)}>Dismiss</button>
            </div>
          </section>
        )}

        {/* ABOUT & LICENSE */}
        <details className="card">
          <summary className="advanced-summary">{t.aboutSummary}</summary>
          <div className="advanced-body">
            <p className="muted"><strong>Universal Android Flasher v{APP_VERSION}</strong> — Open-source Phone-to-Phone USB OTG &amp; Browser WebUSB Android OS Installer created by <strong>Muhib Karim</strong>. Hardened with strict CSP, zero-copy WebUSB/OPFS transfers, and an optional fat-LTO Rust/WASM protocol &amp; digest accelerator (<code>rust/flasher-fast</code>) with 100%-parity pure-JS fallback.</p>
            <div className="banner banner-ok"><strong>Hardware Verification &amp; Coverage:</strong> Verified end-to-end on real hardware with <strong>Samsung Galaxy S10+ (SM-G975F / beyond2lte)</strong> (Stock Android 12 → LineageOS 23.2 / Android 16 via Galaxy S23 Ultra OTG). Covers <strong>29 USB VIDs</strong>, <strong>{edgeIndex?.stats.oems ?? 56} OEMs / {edgeIndex?.stats.devices ?? 638}+ pre-indexed models</strong>, <strong>{edgeIndex?.stats.ecosystems ?? 15} live OS ecosystems</strong>, multi-partition Fastboot boot-stacks, and <strong>Project Treble AOSP GSI</strong>.</div>
            <div className="banner banner-danger"><strong>Disclaimer:</strong> Unlocking bootloaders and flashing custom OSes permanently erases data, permanently trips Samsung Knox (0x1), and carries risk if interrupted or misused. Provided AS-IS with NO warranty; Muhib Karim and contributors accept NO responsibility for damage or data loss.</div>
            <div className="banner banner-info"><strong>License (Apache-2.0 · Attribution Required):</strong> Copyright &copy; 2026 Muhib Karim. Anyone using, modifying, forking, or redistributing this project MUST credit <strong>Muhib Karim</strong> and preserve <code>LICENSE</code> and <code>NOTICE</code>.</div>
            <div className="actions-row">
              {[["Report Bug", URLS.bug], ["Device Test Report", URLS.feedback], ["Regional Safety Guide", URLS.safety], ["Tested Devices", URLS.compat], ["License", URLS.license], ["GitHub Repo", URLS.repo]].map(([l, u]) => (
                <a key={l} className="btn-link" href={u} target="_blank" rel="noreferrer">{l}</a>
              ))}
            </div>
          </div>
        </details>

        {/* ADVANCED DIAGNOSTICS */}
        <details className="card">
          <summary className="advanced-summary">{t.advancedSummary}</summary>
          <div className="advanced-body">
            <div className="actions-row">
              {([["download", "Reboot → Download Mode"], ["bootloader", "Reboot → Fastboot"], ["recovery", "Reboot → Recovery"]] as const).map(([t, l]) => (
                <button key={t} disabled={busy || conn.kind === "none"} onClick={() => handleModeReboot(t)}>{l}</button>
              ))}
              <button disabled={busy || conn.kind === "none"} onClick={handleDumpPit}>Samsung PIT Dump (Read-Only)</button>
              {pitResult && <button onClick={() => downloadBlob(pitResult.raw, "device.pit", "application/octet-stream")}>Export .pit</button>}
            </div>
            <div className="input-row">
              <div className="field"><label htmlFor="dev-build">Samsung Current Build</label><input id="dev-build" placeholder="e.g. G975FXXSGHWC1" value={devBuild} onChange={(e) => setDevBuild(e.target.value)} spellCheck={false} /></div>
              <div className="field"><label htmlFor="fw-build">Candidate Stock Build</label><input id="fw-build" placeholder="e.g. G975FXXSGHWC2" value={fwBuild} onChange={(e) => setFwBuild(e.target.value)} spellCheck={false} /></div>
              <div className="field">
                <label htmlFor="tar-file">Inspect .tar / .tar.md5</label>
                <label className="file-label" htmlFor="tar-file">{tarName ? `Loaded: ${tarName}` : "Choose archive"}</label>
                <input id="tar-file" type="file" accept=".tar,.md5" hidden onChange={handleTarInspect} />
              </div>
            </div>
            {rollback && ("error" in rollback ? <div className="banner banner-danger">{rollback.error}</div>
              : rollback.safe ? <div className="banner banner-ok">Anti-rollback safe: {rollback.firmware.binaryRevisionChar} &ge; {rollback.device.binaryRevisionChar}</div>
                : <div className="banner banner-danger">Blocked: {rollback.reasons.join(" · ")}</div>)}
            {tarReport && <div className="muted">TAR entries: {tarReport.entries.length} (USTAR={String(tarReport.isValidUstar)}) {tarReport.entries.map((e) => `${e.name}→${e.matchedPartition ?? "unmatched"}`).join(", ")}</div>}
            {pitResult && (
              <div>
                <div className="row-between mt-4">
                  <strong>PIT Partition Table ({pitResult.parsed.entries.length} entries · Loke v{lokeVer ?? "?"})</strong>
                  <input className="pit-filter" placeholder="Filter partition..." value={pitFilter} onChange={(e) => setPitFilter(e.target.value)} />
                </div>
                <div className="table-wrap mt-8">
                  <table>
                    <thead><tr><th>ID</th><th>Partition</th><th>File</th><th>Capacity</th></tr></thead>
                    <tbody>
                      {filteredPit.map((e) => {
                        const cap = pitPartitionCapacityBytes(e);
                        return <tr key={`${e.identifier}-${e.partitionName}`}><td className="mono">{e.identifier}</td><td className="mono"><strong>{e.partitionName}</strong></td><td className="mono">{e.flashFilename || "—"}</td><td className="mono">{cap > 0 ? `${(cap / 1_048_576).toFixed(1)} MiB` : `${e.blockCount} blks`}</td></tr>;
                      })}
                    </tbody>
                  </table>
                </div>
              </div>
            )}
            <div className="row-between"><strong>Protocol Trace</strong><button onClick={() => setLogs([])}>Clear</button></div>
            <div className="console" role="log" aria-live="polite">{logs.map((l, i) => <div className="console-line" key={i}>{l}</div>)}</div>
          </div>
        </details>
          </>
        )}
        <footer className="site-footer">
          <span>
            Universal Android Flasher v{APP_VERSION} · Apache-2.0 ·{" "}
            <a href="https://muhibkarim.me/" target="_blank" rel="noopener noreferrer">Muhib Karim</a>
          </span>
          <nav className="footer-links" aria-label="Project and support links">
            <a href="https://muhibkarim.me/" target="_blank" rel="noopener noreferrer">muhibkarim.me</a>
            <a href={URLS.repo} target="_blank" rel="noopener noreferrer">GitHub</a>
            <a href={URLS.releases} target="_blank" rel="noopener noreferrer">Releases</a>
            <a href={URLS.safety} target="_blank" rel="noopener noreferrer">Safety Guide</a>
            <a href="https://buymeacoffee.com/muhib.karim" target="_blank" rel="noopener noreferrer">Buy Me a Coffee</a>
          </nav>
        </footer>
      </main>

      {showConfirm && selectedOs && (
        <div
          className="modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-labelledby="confirm-title"
          onClick={(e) => {
            if (e.target === e.currentTarget) setShowConfirm(false);
          }}
        >
          <div className="modal-card" ref={modalCardRef}>
            <h3 id="confirm-title">Erase &amp; Install {selectedOs.provider}?</h3>
            <div className="banner banner-danger mt-8">
              <strong>WARNING:</strong> All personal data on <strong>{meta?.displayName ?? "your connected phone"}</strong> will be permanently erased.
              {meta?.hasKnoxFuse ? " On Samsung devices, installing a custom OS permanently trips the Knox warranty fuse (0x1)." : ""} Use at your own risk — provided AS-IS with no warranty.
            </div>
            <p className="muted mt-8">
              {selectedOs.gappsPolicy === "INCLUDED_GAPPS" ? `Installs ${selectedOs.title} (Google Play Store BUILT-IN — no separate GApps needed!).`
                : selectedOs.gappsPolicy === "BUILT_IN_MICROG" ? `Installs ${selectedOs.title} (open-source MicroG built-in — do NOT flash MindTheGapps).`
                  : selectedOs.gappsPolicy === "SANDBOXED_GPLAY" ? "GrapheneOS uses Sandboxed Google Play (installed inside OS after boot). For initial install with bootloader re-locking, use grapheneos.org/install/web."
                    : includeGapps ? `Installs ${selectedOs.title} + Google Apps (MindTheGapps — Play Store, Gmail, Maps) in Recovery BEFORE first boot.`
                      : `Installs pure de-Googled ${selectedOs.title} WITHOUT Google Play Store. (Want Play Store? Cancel and select 'Include Google Apps' in Step 2!)`}
            </p>
            <div className="actions-row modal-actions">
              <button type="button" ref={cancelModalBtnRef} onClick={() => setShowConfirm(false)}>{t.cancel}</button>
              <button type="button" className="btn-install" onClick={() => executeInstall(false)}>{t.eraseAndInstallBtn}</button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
