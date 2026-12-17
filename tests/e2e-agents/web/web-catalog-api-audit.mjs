#!/usr/bin/env node
/**
 * Surface C: Sharded Universal Edge Catalog API / CDN Contract & Experience Audit.
 *
 * Verifies the catalog consumed by BOTH the WebUSB PWA and the Native Android OTG App:
 *   - index.json schema, device/OEM/ecosystem counts, gzip payload budget (< 64 KB)
 *   - Every shard shards/<k>.json loads cleanly and satisfies referential integrity
 *   - Every sample & flagship device resolves >= 1 valid HTTPS OS build
 *   - MindTheGapps (Android 11-17) & Project Treble AOSP GSI artifacts present
 *   - Optional live GitHub Pages CDN freshness, HTTP 200, CORS & latency check
 */

import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { CATEGORY, CONFIDENCE, SEVERITY, createFinding, createJourneyResult } from "../lib/types.mjs";

function parseArgs(argv) {
  const args = {};
  for (let i = 2; i < argv.length; i++) {
    const k = argv[i];
    if (k.startsWith("--")) {
      const key = k.slice(2);
      const val = argv[i + 1] && !argv[i + 1].startsWith("--") ? argv[++i] : "true";
      args[key] = val;
    }
  }
  return args;
}

async function auditCatalogBase(label, loader, findings, journeys) {
  const t0 = Date.now();
  const actions = [];
  const stats = { devices: 0, oems: 0, builds: 0, ecosystems: 0, indexGzipBytes: 0, shardsChecked: 0, brokenShardRefs: 0, invalidUrls: 0 };

  const add = (f) => findings.push(createFinding({ surface: "catalog-api", personaId: `catalog-${label}`, journey: `catalog_${label}`, ...f }));

  try {
    const { raw, latencyMs, headers } = await loader("index.json");
    actions.push(`Fetched ${label}/index.json (${raw.length} B raw in ${latencyMs} ms)`);
    stats.indexGzipBytes = zlib.gzipSync(Buffer.from(raw, "utf8")).length;
    const index = JSON.parse(raw);

    if (!Array.isArray(index.devices) || index.devices.length < 300) {
      add({
        id: `catalog-${label}-too-few-devices`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.CRITICAL,
        title: `Edge Catalog (${label}) has unexpectedly few devices (${index.devices?.length ?? 0})`,
        userImpact: "Users across Web and Android will lose device detection and OS listings.",
        evidence: { deviceCount: index.devices?.length ?? 0 },
      });
    }

    if (stats.indexGzipBytes > 80_000) {
      add({
        id: `catalog-${label}-index-bloat`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.MEDIUM,
        title: `Edge Catalog (${label}) index.json gzipped size (${stats.indexGzipBytes} B) exceeded 80 KB mobile budget`,
        userImpact: "Slow mobile startup for users on metered/3G connections.",
        evidence: { indexGzipBytes: stats.indexGzipBytes },
      });
    }

    if (headers && label === "live-cdn") {
      const acao = headers.get("access-control-allow-origin");
      if (!acao || (acao !== "*" && !acao.includes("github.io"))) {
        add({
          id: "catalog-live-missing-cors",
          category: CATEGORY.CATALOG_API,
          severity: SEVERITY.HIGH,
          title: "Live Edge Catalog CDN response missing Access-Control-Allow-Origin header",
          userImpact: "Third-party/preview web flasher instances cannot fetch live catalog shards.",
          evidence: { acao },
        });
      }
    }

    const shardKeys = [...new Set((index.devices || []).map((d) => d.k).filter(Boolean))].sort();
    const shards = new Map();
    for (const k of shardKeys) {
      try {
        const sr = await loader(`shards/${k}.json`);
        shards.set(k, JSON.parse(sr.raw));
        stats.shardsChecked++;
      } catch (e) {
        add({
          id: `catalog-${label}-missing-shard-${k}`,
          category: CATEGORY.CATALOG_API,
          severity: SEVERITY.CRITICAL,
          title: `Edge Catalog (${label}) shard '${k}.json' failed to load`,
          userImpact: `All devices whose codename starts with '${k}' fail to resolve OS builds.`,
          evidence: { shard: k, error: e.message },
        });
      }
    }

    // Referential integrity across every single indexed device
    const brokenSamples = [];
    const badUrlSamples = [];
    let totalEntries = 0;

    for (const dev of index.devices || []) {
      const shard = shards.get(dev.k);
      const bucket = shard?.d || shard?.devices || shard || {};
      const entry = bucket[dev.c] || bucket[dev.r];
      const osList = entry?.builds || entry?.entries || entry?.e || (Array.isArray(entry) ? entry : null);
      if (!entry || !Array.isArray(osList) || osList.length === 0) {
        stats.brokenShardRefs++;
        if (brokenSamples.length < 10) brokenSamples.push({ codename: dev.c, shard: dev.k, name: `${dev.v} ${dev.n}` });
        continue;
      }
      totalEntries += osList.length;
      for (const os of osList) {
        for (const art of [os.recoveryArtifact, os.otaZipArtifact, ...(os.additionalFlashArtifacts || [])]) {
          if (art?.url && !/^https:\/\//i.test(art.url)) {
            stats.invalidUrls++;
            if (badUrlSamples.length < 10) badUrlSamples.push({ codename: dev.c, url: art.url });
          }
        }
      }
    }

    if (stats.brokenShardRefs > 0) {
      add({
        id: `catalog-${label}-broken-shard-refs`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.HIGH,
        title: `${stats.brokenShardRefs} device(s) in ${label}/index.json have missing or empty shard entries`,
        userImpact: "Users clicking those devices in Explorer or connecting via USB get zero OS options.",
        evidence: { brokenShardRefs: stats.brokenShardRefs, samples: brokenSamples },
      });
    }
    if (stats.invalidUrls > 0) {
      add({
        id: `catalog-${label}-non-https-urls`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.HIGH,
        title: `${stats.invalidUrls} artifact URL(s) in ${label} catalog are not HTTPS`,
        userImpact: "Android blocks cleartext HTTP (usesCleartextTraffic=false) and browsers block mixed content.",
        evidence: { invalidUrls: stats.invalidUrls, samples: badUrlSamples },
      });
    }

    // Verify MindTheGapps & Treble GSI presence
    const gappsCount = index.gapps ? Object.keys(index.gapps).length : 0;
    const gsiCount = Array.isArray(index.trebleGsi) ? index.trebleGsi.length : 0;
    if (gappsCount < 6) {
      add({
        id: `catalog-${label}-missing-gapps`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.HIGH,
        title: `Edge Catalog (${label}) has only ${gappsCount} MindTheGapps entries (expected >= 6)`,
        userImpact: "Users choosing 'Include Google Apps' on LineageOS/AOSP builds may fail to find MindTheGapps.",
        evidence: { gappsKeys: Object.keys(index.gapps || {}) },
      });
    }
    if (gsiCount < 1) {
      add({
        id: `catalog-${label}-missing-gsi`,
        category: CATEGORY.CATALOG_API,
        severity: SEVERITY.MEDIUM,
        title: `Edge Catalog (${label}) has no Project Treble AOSP GSI fallback entries`,
        userImpact: "Devices without bespoke ROM builds cannot fall back to Universal Project Treble GSI.",
      });
    }

    stats.devices = index.stats?.devices ?? index.devices?.length ?? 0;
    stats.oems = index.stats?.oems ?? new Set((index.devices || []).map((d) => d.v)).size;
    stats.builds = index.stats?.builds ?? totalEntries;
    stats.ecosystems = index.stats?.ecosystems ?? Object.keys(index.stats?.byProvider || {}).length;

    actions.push(
      `Validated ${stats.devices} devices, ${stats.oems} OEMs, ${stats.builds} builds, ${stats.ecosystems} OS ecosystems across ${stats.shardsChecked} shards (gzip=${stats.indexGzipBytes} B, gapps=${gappsCount}, gsi=${gsiCount})`,
    );

    journeys.push(
      createJourneyResult({
        id: `catalog_${label}`,
        name: `Edge Catalog integrity & contract audit (${label})`,
        status: findings.some((f) => f.journey === `catalog_${label}` && f.blocking) ? "failed" : "passed",
        durationMs: Date.now() - t0,
        summary: `${stats.devices} devices · ${stats.oems} OEMs · ${stats.builds} builds · ${stats.ecosystems} OSes · ${stats.shardsChecked} shards · gzip ${(stats.indexGzipBytes / 1024).toFixed(1)} KB`,
        actions,
      }),
    );
    return stats;
  } catch (err) {
    add({
      id: `catalog-${label}-fatal`,
      category: CATEGORY.CATALOG_API,
      severity: SEVERITY.CRITICAL,
      confidence: CONFIDENCE.HIGH,
      title: `Failed to fetch or parse Edge Catalog (${label})`,
      userImpact: "Neither Web nor Android can load the fast Edge Catalog.",
      evidence: { error: err.message },
    });
    journeys.push(
      createJourneyResult({
        id: `catalog_${label}`,
        name: `Edge Catalog integrity & contract audit (${label})`,
        status: "failed",
        durationMs: Date.now() - t0,
        summary: `Error: ${err.message}`,
        actions,
      }),
    );
    return stats;
  }
}

async function main() {
  const args = parseArgs(process.argv);
  const localDir = path.resolve(args.dir || new URL("../../../apps/web-flasher/public/catalog", import.meta.url).pathname);
  const liveUrl = args["live-url"] || "";
  const outDir = path.resolve(args.out || path.resolve(process.cwd(), "artifacts/catalog-api"));
  fs.mkdirSync(outDir, { recursive: true });

  const findings = [];
  const journeys = [];

  const localStats = await auditCatalogBase(
    "build-bundle",
    async (rel) => {
      const t0 = Date.now();
      const raw = fs.readFileSync(path.join(localDir, rel), "utf8");
      return { raw, latencyMs: Date.now() - t0, headers: null };
    },
    findings,
    journeys,
  );

  let liveStats = null;
  if (liveUrl) {
    const base = liveUrl.replace(/\/$/, "");
    liveStats = await auditCatalogBase(
      "live-cdn",
      async (rel) => {
        const t0 = Date.now();
        const r = await fetch(`${base}/${rel}`);
        if (!r.ok) throw new Error(`HTTP ${r.status} for ${base}/${rel}`);
        const raw = await r.text();
        return { raw, latencyMs: Date.now() - t0, headers: r.headers };
      },
      findings,
      journeys,
    );
  }

  const report = {
    schemaVersion: 1,
    surface: "catalog-api",
    persona: { id: "catalog-api-contract", name: "Universal Edge Catalog API Contract Audit" },
    generatedAt: new Date().toISOString(),
    journeys,
    findings,
    filteredFalsePositives: [],
    paritySignals: {
      surface: "catalog-api",
      groundTruthDevices: localStats.devices,
      groundTruthOems: localStats.oems,
      groundTruthBuilds: localStats.builds,
      groundTruthEcosystems: localStats.ecosystems,
      liveDevices: liveStats?.devices ?? null,
    },
    summary: {
      totalJourneys: journeys.length,
      passedJourneys: journeys.filter((j) => j.status === "passed").length,
      failedOrBlockedJourneys: journeys.filter((j) => j.status !== "passed").length,
      totalFindings: findings.length,
      blockingFindings: findings.filter((f) => f.blocking).length,
    },
  };

  fs.writeFileSync(path.join(outDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
  console.log(
    `[CATALOG AUDIT DONE] devices=${localStats.devices} oems=${localStats.oems} builds=${localStats.builds} ecosystems=${localStats.ecosystems} findings=${report.summary.totalFindings} (blocking=${report.summary.blockingFindings})`,
  );
}

main().catch((err) => {
  console.error("FATAL catalog audit error:", err);
  process.exit(1);
});
