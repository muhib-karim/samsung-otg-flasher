import React, { useMemo, useState } from "react";
import {
  LokeReadOnlyClient,
  inspectTarHeader,
  pitPartitionCapacityBytes,
  validateAntiRollback,
  type AntiRollbackReport,
  type PitDumpResult,
  type TarInspectionReport,
} from "@samsung-otg-flasher/loke-protocol";
import {
  AdbRebootClient,
  AdbSideloadClient,
  buildAtRebootDownloadCommand,
  type RebootTarget,
  type SamsungUsbMode,
} from "@samsung-otg-flasher/mode-switcher";
import {
  parseEosV2,
  parseLineageV2,
  type OsCatalogEntry,
} from "@samsung-otg-flasher/os-catalog";
import {
  connectSamsungWebUsbDevice,
  isWebUsbSupported,
  type ConnectedWebUsbSession,
} from "./usb/webusb.js";
import {
  DEMO_S10_PLUS_BUILD,
  createDemoAdbTransport,
  createDemoLokeTransport,
} from "./usb/demo.js";
import { getAdbPublicKeyBytes, signAdbToken } from "./usb/rsa.js";

type ActiveConnection =
  | { kind: "none" }
  | { kind: "demo"; stage: "adb" | "download_mode"; model: string; serial: string }
  | { kind: "usb"; session: ConnectedWebUsbSession };

function nowStamp(): string {
  return new Date().toISOString().slice(11, 23);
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

export function App(): React.ReactElement {
  const webUsbAvailable = useMemo(() => isWebUsbSupported(), []);
  const [conn, setConn] = useState<ActiveConnection>({ kind: "none" });
  const [busy, setBusy] = useState(false);
  const [lokeVersion, setLokeVersion] = useState<number | null>(null);
  const [pitResult, setPitResult] = useState<PitDumpResult | null>(null);
  const [pitFilter, setPitFilter] = useState("");
  const [deviceBuild, setDeviceBuild] = useState(DEMO_S10_PLUS_BUILD);
  const [firmwareBuild, setFirmwareBuild] = useState("G975FXXSGHWC2");
  const [tarReport, setTarReport] = useState<TarInspectionReport | null>(null);
  const [tarFilename, setTarFilename] = useState<string | null>(null);
  const [catalogCodename, setCatalogCodename] = useState("beyond2lte");
  const [catalogEntries, setCatalogEntries] = useState<OsCatalogEntry[]>([]);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [sideloadStatus, setSideloadStatus] = useState<string | null>(null);
  const [logs, setLogs] = useState<string[]>([
    `[${nowStamp()}] Ready. v0.2 Zero-Brick safety engine active (Samsung 0x04E8 + Google Recovery 0x18D1).`,
  ]);

  const log = (msg: string) => {
    setLogs((prev) => [...prev.slice(-120), `[${nowStamp()}] ${msg}`]);
  };

  const rollbackReport: AntiRollbackReport | { error: string } = useMemo(() => {
    try {
      return validateAntiRollback(deviceBuild, firmwareBuild);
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

  const activeModeLabel = (): string => {
    if (conn.kind === "none") return "DISCONNECTED";
    if (conn.kind === "demo") return `DEMO:${conn.stage.toUpperCase()}`;
    return conn.session.mode.kind.toUpperCase();
  };

  const handleConnectUsb = async () => {
    setBusy(true);
    try {
      if (conn.kind === "usb") await conn.session.close();
      const session = await connectSamsungWebUsbDevice();
      setConn({ kind: "usb", session });
      setPitResult(null);
      setLokeVersion(null);
      const mode: SamsungUsbMode = session.mode;
      log(
        `Connected USB: ${session.productName} (VID=0x${mode.vid.toString(16)}, PID=0x${mode.pid.toString(16)}, mode=${mode.kind})`,
      );
    } catch (err) {
      log(`USB connect error: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleStartDemo = async () => {
    if (conn.kind === "usb") await conn.session.close();
    setPitResult(null);
    setLokeVersion(null);
    setConn({ kind: "demo", stage: "adb", model: "Galaxy S10+ (SM-G975F / beyond2lte)", serial: "DEMO-S10P-512G" });
    setDeviceBuild(DEMO_S10_PLUS_BUILD);
    log("Demo Mode active: simulated Galaxy S10+ (SM-G975F) attached in USB ADB mode.");
  };

  const handleDisconnect = async () => {
    if (conn.kind === "usb") await conn.session.close();
    setConn({ kind: "none" });
    setPitResult(null);
    setLokeVersion(null);
    log("Session closed and USB interface released.");
  };

  const handleModeReboot = async (target: RebootTarget) => {
    setBusy(true);
    try {
      if (conn.kind === "demo") {
        const adb = new AdbRebootClient(createDemoAdbTransport(), {
          signToken: async () => new Uint8Array(256).fill(0x22),
          getPublicKeyBytes: async () => new TextEncoder().encode("DEMO_PUBKEY samsung-otg-flasher\0"),
          onStatus: (s) => log(`ADB status: ${s}`),
        });
        const res = await adb.reboot(target);
        log(`ADB banner: ${res.deviceBanner}`);
        log(`Sent 'reboot:${target === "normal" ? "" : target}' -> target transitioning.`);
        if (target === "download") {
          setConn({ ...conn, stage: "download_mode" });
          log("Simulated S10+ re-enumerated in Download Mode (VID=0x04e8, PID=0x685d).");
        }
        return;
      }

      if (conn.kind !== "usb") return;

      if (conn.session.mode.kind === "adb") {
        const adb = new AdbRebootClient(conn.session.transport, {
          signToken: signAdbToken,
          getPublicKeyBytes: getAdbPublicKeyBytes,
          onStatus: (s) => log(`ADB status: ${s}`),
        });
        const res = await adb.reboot(target);
        log(`ADB banner: ${res.deviceBanner}`);
        log(`Reboot command '${target}' delivered. Re-connect USB once device re-enumerates.`);
        await conn.session.close();
        setConn({ kind: "none" });
      } else if (conn.session.mode.kind === "cdc_acm") {
        log("Sending Samsung Stock CDC-ACM AT+SUDDLMOD=0,0\\r reboot command...");
        await conn.session.transport.bulkOut(buildAtRebootDownloadCommand(), 2000);
        log("AT+SUDDLMOD=0,0 delivered. Re-connect USB once device enters Download Mode.");
      } else {
        log("Device is already in Download Mode. Use 'Handshake & Dump PIT' or 'Exit Download Mode'.");
      }
    } catch (err) {
      log(`Mode reboot error: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleLokeDumpPit = async (rebootAfter = false) => {
    setBusy(true);
    try {
      const transport =
        conn.kind === "demo"
          ? createDemoLokeTransport()
          : conn.kind === "usb"
            ? conn.session.transport
            : null;
      if (!transport) return;

      const client = new LokeReadOnlyClient(transport);
      log("TX: 'ODIN' (4f 44 49 4e) -> awaiting 'LOKE'...");
      await client.handshake();
      log("RX: 'LOKE' (4c 4f 4b 45) verified.");

      const sess = await client.beginSession();
      setLokeVersion(sess.protocolVersion);
      log(`Session opened (0x64): Loke protocol v${sess.protocolVersion} (raw=0x${sess.rawResult.toString(16)}).`);

      const dump = await client.dumpPit((read, total) => {
        if (read === total || read % 1000 === 0) {
          log(`PIT dump progress (0x65): ${read}/${total} bytes`);
        }
      });
      setPitResult(dump);
      log(`PIT parsed cleanly: magic=0x${dump.parsed.magic.toString(16)}, ${dump.parsed.entries.length} partitions.`);

      await client.endSession(rebootAfter);
      log(`EndSession (0x67) acknowledged (reboot=${rebootAfter}).`);
    } catch (err) {
      log(`Loke protocol error: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleFetchOnlineCatalog = async () => {
    const code = catalogCodename.trim().toLowerCase();
    if (!code) return;
    setCatalogLoading(true);
    log(`Querying live LineageOS v2 & /e/OS v2 catalogs for '${code}'...`);
    const found: OsCatalogEntry[] = [];
    try {
      const linRes = await fetch(`https://download.lineageos.org/api/v2/devices/${encodeURIComponent(code)}/builds`);
      if (linRes.ok) found.push(...parseLineageV2(code, await linRes.text()));
    } catch (e) {
      log(`LineageOS fetch note: ${e instanceof Error ? e.message : String(e)}`);
    }
    try {
      const eosRes = await fetch(`https://images.ecloud.global/api/v2/devices/${encodeURIComponent(code)}/downloads`);
      if (eosRes.ok) found.push(...parseEosV2(code, await eosRes.text()));
    } catch (e) {
      log(`/e/OS fetch note: ${e instanceof Error ? e.message : String(e)}`);
    }
    setCatalogEntries(found);
    setCatalogLoading(false);
    log(`Online catalog loaded: ${found.length} CORS-compatible OS build(s) found for '${code}'.`);
  };

  const handleSideloadZip = async (evt: React.ChangeEvent<HTMLInputElement>) => {
    const file = evt.target.files?.[0];
    if (!file || conn.kind !== "usb") return;
    setBusy(true);
    setSideloadStatus(`Connecting to Recovery ADB for ${file.name}...`);
    try {
      const client = new AdbSideloadClient(conn.session.transport, {
        signToken: signAdbToken,
        getPublicKeyBytes: getAdbPublicKeyBytes,
        onStatus: (s) => log(`Sideload: ${s}`),
      });
      const res = await client.sideload(
        file.size,
        async (offset, len) => new Uint8Array(await file.slice(offset, offset + len).arrayBuffer()),
        (blocks, highest, total) => {
          const pct = Math.floor((highest * 100) / total);
          setSideloadStatus(`Streaming ${file.name}: ~${pct}% (${blocks} blocks served)`);
        },
      );
      setSideloadStatus(res.message);
      log(`Sideload finished (${res.outcome}): ${res.message}`);
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      setSideloadStatus(`Sideload error: ${msg}`);
      log(`Sideload error: ${msg}`);
    } finally {
      setBusy(false);
    }
  };

  const handleTarInspect = async (evt: React.ChangeEvent<HTMLInputElement>) => {
    const file = evt.target.files?.[0];
    if (!file) return;
    setTarFilename(file.name);
    // Read first 2 MB + last 128 bytes cleanly without loading multi-GB AP files into RAM
    const headLimit = Math.min(file.size, 2 * 1024 * 1024);
    const head = new Uint8Array(await file.slice(0, headLimit).arrayBuffer());
    const report = inspectTarHeader(head, pitResult?.parsed);
    setTarReport(report);
    log(
      `Inspected local archive '${file.name}' (${(file.size / 1e6).toFixed(1)} MB): validUstar=${report.isValidUstar}, ${report.entries.length} header entries detected.`,
    );
  };

  const canModeSwitch =
    !busy &&
    ((conn.kind === "demo" && conn.stage === "adb") ||
      (conn.kind === "usb" && (conn.session.mode.kind === "adb" || conn.session.mode.kind === "cdc_acm")));

  const canRunLoke =
    !busy &&
    ((conn.kind === "demo" && conn.stage === "download_mode") ||
      (conn.kind === "usb" && conn.session.mode.kind === "download_mode"));

  return (
    <>
      <header className="topbar">
        <div className="topbar-inner">
          <div className="brand">
            <div className="brand-mark">OTG</div>
            <h1>Samsung OTG Flasher</h1>
            <span className="badge badge-readonly">v0.2 Guided Flasher</span>
            <span className="badge badge-mode">{activeModeLabel()}</span>
          </div>
          <div className="actions-row">
            <button
              className="primary"
              onClick={handleConnectUsb}
              disabled={busy || !webUsbAvailable}
              title={webUsbAvailable ? "Request Samsung USB device via WebUSB" : "Requires Chrome/Edge WebUSB"}
            >
              Connect USB Device
            </button>
            <button onClick={handleStartDemo} disabled={busy}>
              Launch S10+ Demo
            </button>
            {conn.kind !== "none" && (
              <button onClick={handleDisconnect} disabled={busy}>
                Disconnect
              </button>
            )}
          </div>
        </div>
      </header>

      <main className="workspace">
        {!webUsbAvailable && (
          <div className="notice">
            WebUSB (<code>navigator.usb</code>) is unavailable in this browser. Open in <strong>Chrome on Android / Desktop</strong> over HTTPS for live hardware, or use <strong>Launch S10+ Demo</strong> right here to run the real binary protocol suite.
          </div>
        )}

        <section className="grid-2">
          <div className="panel">
            <div className="panel-head">
              <h2>1. USB Device &amp; Automated Mode Switcher</h2>
              <span className="muted">ADB primary · CDC-ACM AT fallback</span>
            </div>
            <div className="kv-grid">
              <div className="kv">
                <div className="kv-label">Device</div>
                <div className="kv-value">
                  {conn.kind === "none"
                    ? "Not connected"
                    : conn.kind === "demo"
                      ? conn.model
                      : conn.session.productName}
                </div>
              </div>
              <div className="kv">
                <div className="kv-label">Serial</div>
                <div className="kv-value">
                  {conn.kind === "none"
                    ? "—"
                    : conn.kind === "demo"
                      ? conn.serial
                      : conn.session.serialNumber}
                </div>
              </div>
              <div className="kv">
                <div className="kv-label">Loke Version</div>
                <div className="kv-value">{lokeVersion ? `v${lokeVersion}` : "—"}</div>
              </div>
            </div>
            <div className="actions-row">
              <button className="primary" disabled={!canModeSwitch} onClick={() => handleModeReboot("download")}>
                Reboot → Download Mode
              </button>
              <button disabled={!canModeSwitch} onClick={() => handleModeReboot("recovery")}>
                Reboot → Recovery
              </button>
              <button disabled={!canModeSwitch} onClick={() => handleModeReboot("bootloader")}>
                Reboot → Bootloader
              </button>
              <button disabled={!canModeSwitch} onClick={() => handleModeReboot("normal")}>
                Normal Reboot
              </button>
            </div>
          </div>

          <div className="panel">
            <div className="panel-head">
              <h2>2. Download Mode (Odin/Loke v3) Read-Only Probe</h2>
              <span className="muted">Zero write packets (`0x66` omitted in V1)</span>
            </div>
            <p className="muted">
              Performs <code>ODIN → LOKE</code> handshake, opens session <code>0x64</code>, dumps the binary PIT table in 500-byte chunks (<code>0x65</code>), and cleanly closes session <code>0x67</code>.
            </p>
            <div className="actions-row">
              <button className="primary" disabled={!canRunLoke} onClick={() => handleLokeDumpPit(false)}>
                Handshake &amp; Dump PIT
              </button>
              <button disabled={!canRunLoke} onClick={() => handleLokeDumpPit(true)}>
                Dump PIT &amp; Reboot Out
              </button>
              {pitResult && (
                <>
                  <button
                    onClick={() => downloadBlob(pitResult.raw, "device.pit", "application/octet-stream")}
                  >
                    Export .pit
                  </button>
                  <button
                    onClick={() =>
                      downloadBlob(
                        new TextEncoder().encode(JSON.stringify(pitResult.parsed, null, 2)),
                        "pit-table.json",
                        "application/json",
                      )
                    }
                  >
                    Export JSON
                  </button>
                </>
              )}
            </div>
          </div>
        </section>

        <section className="panel">
          <div className="panel-head">
            <h2>Live Internet OS Catalog &amp; Recovery Sideload</h2>
            <span className="muted">LineageOS v2 · /e/OS v2 (A15-first) · For full phone-to-phone OTG + Samsung FUS use Android APK</span>
          </div>
          <div className="input-row">
            <div className="field">
              <label htmlFor="cat-codename">Device Codename (e.g. beyond2lte)</label>
              <input
                id="cat-codename"
                value={catalogCodename}
                onChange={(e) => setCatalogCodename(e.target.value)}
                spellCheck={false}
              />
            </div>
            <div className="field" style={{ justifyContent: "flex-end" }}>
              <button className="primary" onClick={handleFetchOnlineCatalog} disabled={catalogLoading}>
                {catalogLoading ? "Querying APIs..." : "Fetch Compatible OSes"}
              </button>
            </div>
            <div className="field">
              <label htmlFor="sideload-zip">USB OTG ADB Sideload (0x18D1 Recovery)</label>
              <label className="file-label" htmlFor="sideload-zip">
                {conn.kind === "usb" && (conn.session.mode.kind === "recovery_adb" || conn.session.mode.kind === "adb")
                  ? "Choose signed OS .zip to sideload"
                  : "Connect Recovery (0x18D1) first"}
              </label>
              <input
                id="sideload-zip"
                type="file"
                accept=".zip"
                style={{ display: "none" }}
                disabled={busy || conn.kind !== "usb"}
                onChange={handleSideloadZip}
              />
            </div>
          </div>
          {sideloadStatus && <div className="status-box status-ok">{sideloadStatus}</div>}
          {catalogEntries.length > 0 && (
            <div className="table-wrap" style={{ marginTop: 10 }}>
              <table>
                <thead>
                  <tr>
                    <th>OS</th>
                    <th>Android</th>
                    <th>Date</th>
                    <th>Recovery</th>
                    <th>OS Zip</th>
                  </tr>
                </thead>
                <tbody>
                  {catalogEntries.map((os) => (
                    <tr key={os.id}>
                      <td><strong>{os.title}</strong></td>
                      <td className="mono">Android {os.androidVersion}</td>
                      <td className="mono">{os.releaseDate}</td>
                      <td>
                        {os.recoveryArtifact ? (
                          <a href={os.recoveryArtifact.url} target="_blank" rel="noreferrer">
                            {os.recoveryArtifact.filename} ({Math.round(os.recoveryArtifact.sizeBytes / 1048576)} MB)
                          </a>
                        ) : "—"}
                      </td>
                      <td>
                        {os.otaZipArtifact ? (
                          <a href={os.otaZipArtifact.url} target="_blank" rel="noreferrer">
                            {os.otaZipArtifact.filename} ({Math.round(os.otaZipArtifact.sizeBytes / 1048576)} MB)
                          </a>
                        ) : "—"}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section className="panel">
          <div className="panel-head">
            <h2>3. Pre-Flash Safety &amp; Anti-Rollback Verifier</h2>
            <span className="muted">100% client-side — files never leave your device</span>
          </div>
          <div className="input-row">
            <div className="field">
              <label htmlFor="dev-build">Current Device Build (e.g. G975FXXSGHWC1)</label>
              <input
                id="dev-build"
                value={deviceBuild}
                onChange={(e) => setDeviceBuild(e.target.value)}
                spellCheck={false}
              />
            </div>
            <div className="field">
              <label htmlFor="fw-build">Candidate Firmware Build</label>
              <input
                id="fw-build"
                value={firmwareBuild}
                onChange={(e) => setFirmwareBuild(e.target.value)}
                spellCheck={false}
              />
            </div>
            <div className="field">
              <label htmlFor="tar-file">Inspect Local .tar / .tar.md5 Header</label>
              <label className="file-label" htmlFor="tar-file">
                {tarFilename ? `Loaded: ${tarFilename}` : "Choose .tar / .tar.md5"}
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

          {"error" in rollbackReport ? (
            <div className="status-box status-danger">{rollbackReport.error}</div>
          ) : rollbackReport.safe ? (
            <div className="status-box status-ok">
              <strong>SAFE:</strong> Model <code>{rollbackReport.device.modelPrefix}</code> matches and bootloader binary revision{" "}
              <code>{rollbackReport.firmware.binaryRevisionChar} ({rollbackReport.firmware.binaryRevision})</code> &ge; device{" "}
              <code>{rollbackReport.device.binaryRevisionChar} ({rollbackReport.device.binaryRevision})</code>.
            </div>
          ) : (
            <div className="status-box status-danger">
              <strong>BLOCKED:</strong> {rollbackReport.reasons.join(" · ")}
            </div>
          )}

          {tarReport && (
            <div className="muted">
              Archive entries: {tarReport.entries.length} (USTAR={String(tarReport.isValidUstar)}){" "}
              {tarReport.entries.map((e) => `${e.name}→${e.matchedPartition ?? "unmatched"}`).join(", ")}
            </div>
          )}
        </section>

        <section className="panel">
          <div className="panel-head">
            <h2>4. PIT Partition Table {pitResult ? `(${pitResult.parsed.entries.length} entries · ${pitResult.raw.byteLength} bytes)` : ""}</h2>
            {pitResult && (
              <input
                aria-label="Filter PIT partitions"
                placeholder="Filter partition or filename..."
                value={pitFilter}
                onChange={(e) => setPitFilter(e.target.value)}
                style={{
                  padding: "6px 10px",
                  borderRadius: 7,
                  border: "1px solid var(--border-strong)",
                  fontFamily: "var(--font-mono)",
                  fontSize: 12,
                }}
              />
            )}
          </div>
          {!pitResult ? (
            <p className="muted">
              Connect a Samsung device in Download Mode (or click <strong>Launch S10+ Demo</strong> → <strong>Reboot → Download Mode</strong> → <strong>Handshake &amp; Dump PIT</strong>) to inspect its partition table.
            </p>
          ) : (
            <div className="table-wrap">
              <table>
                <thead>
                  <tr>
                    <th>ID</th>
                    <th>Partition</th>
                    <th>Flash File</th>
                    <th>Type</th>
                    <th>Start LBA</th>
                    <th>Capacity (UFS/MMC)</th>
                    <th>Flags</th>
                  </tr>
                </thead>
                <tbody>
                  {filteredPitEntries.map((e) => {
                    const capBytes = pitPartitionCapacityBytes(e);
                    const capLabel = capBytes > 0 ? `${(capBytes / (1024 * 1024)).toFixed(1)} MiB (${e.blockCount.toLocaleString()} blks)` : `${e.blockCount.toLocaleString()} blks`;
                    return (
                    <tr key={`${e.identifier}-${e.partitionName}`}>
                      <td className="mono">{e.identifier}</td>
                      <td className="mono"><strong>{e.partitionName}</strong></td>
                      <td className="mono">{e.flashFilename || "—"}</td>
                      <td className="mono">{e.binaryType === 0 ? "AP" : "CP"} / dev:{e.deviceType}</td>
                      <td className="mono">{e.blockSizeOrOffset.toLocaleString()}</td>
                      <td className="mono">{capLabel}</td>
                      <td className="mono">0x{e.attributes.toString(16)}</td>
                    </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </section>

        <section className="panel">
          <div className="panel-head">
            <h2>5. Protocol Trace Console</h2>
            <button onClick={() => setLogs([])}>Clear Log</button>
          </div>
          <div className="console" role="log" aria-live="polite">
            {logs.map((line, i) => (
              <div className="console-line" key={i}>
                {line}
              </div>
            ))}
          </div>
        </section>
      </main>
    </>
  );
}
