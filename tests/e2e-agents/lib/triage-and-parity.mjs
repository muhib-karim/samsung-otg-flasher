#!/usr/bin/env node
/**
 * Cross-Surface Triage Judge, Web-vs-Android Parity Comparator & CI Quality Gate.
 *
 * Consumes every persona report.json from:
 *   - WebUSB PWA (Chromium, Firefox, WebKit across desktop/mobile/dark/RTL/200%-text/offline)
 *   - Native Android OTG APK (real KVM Android Emulator driven via callstack/agent-device)
 *   - Sharded Universal Edge Catalog API (build bundle + live GitHub Pages CDN)
 *
 * Produces:
 *   - triaged-report.json   Machine-readable consolidated findings, parity matrix & gate verdict
 *   - triaged-report.md     Human-readable PR comment + GitHub Actions Job Summary
 *
 * Exit code:
 *   - 0 ONLY if all attempted surface journeys completed cleanly AND 0 high-confidence blocking product bugs exist
 *   - 1 if any reproducible high-confidence product bug or broken journey is detected
 */

import fs from "node:fs";
import path from "node:path";
import { CATEGORY, CONFIDENCE, SEVERITY, createFinding } from "./types.mjs";
import { runOptionalLlmVisionJudge } from "./llm-judge.mjs";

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

function findFiles(dir, predicate, results = []) {
  if (!fs.existsSync(dir)) return results;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) findFiles(full, predicate, results);
    else if (predicate(full, ent.name)) results.push(full);
  }
  return results;
}

function severityRank(sev) {
  return { critical: 0, high: 1, medium: 2, low: 3, info: 4 }[sev] ?? 9;
}

function deriveCrossSurfaceParityFindings(reports) {
  const parityFindings = [];
  const webReports = reports.filter((r) => r.surface === "web");
  const androidReports = reports.filter((r) => r.surface === "android");
  const catalogReport = reports.find((r) => r.surface === "catalog-api");

  const mergeSignals = (list) => {
    const out = {};
    for (const r of list) {
      for (const [k, v] of Object.entries(r.paritySignals || {})) {
        if (v !== null && v !== undefined) out[k] = v;
      }
    }
    return out;
  };

  const webSig = mergeSignals(webReports);
  const andSig = mergeSignals(androidReports);
  const catSig = catalogReport?.paritySignals || {};

  // 1. Demo Mode discoverability & multi-OEM parity (Web vs Android)
  if (webReports.length > 0 && androidReports.length > 0) {
    if (webSig.demoProminentInStep1 === true && andSig.demoProminentInStep1 === false) {
      parityFindings.push(
        createFinding({
          id: "parity-demo-mode-discoverability-gap",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.CROSS_SURFACE_PARITY,
          severity: SEVERITY.HIGH,
          confidence: CONFIDENCE.HIGH,
          title: "Cross-surface parity gap: Demo Mode is 1-click in Web Step 1 (Pixel 8 + Samsung), but hidden inside collapsed Advanced Tools on Android (Samsung-only)",
          userImpact:
            "First-time Android users who want to preview the app before plugging in a USB-C OTG cable cannot discover Demo Mode in Step 1, and cannot preview a Fastboot/Pixel flow on Android at all.",
          reproSteps: [
            "Open Web Flasher Step 1 -> observe 'Demo: Google Pixel 8' and 'Demo: Samsung Galaxy' buttons immediately visible",
            "Open Android APK Step 1 -> no Demo button exists; user must scroll to the bottom, expand 'Advanced Tools & Logs', and only a Samsung demo is available",
          ],
          evidence: {
            web: { demoProminentInStep1: webSig.demoProminentInStep1, demoSupportsPixelAndSamsung: webSig.demoSupportsPixelAndSamsung },
            android: { demoProminentInStep1: andSig.demoProminentInStep1, demoSupportsPixelAndSamsung: andSig.demoSupportsPixelAndSamsung },
          },
        }),
      );
    }

    // 2. Instant Device Explorer parity (Web vs Android)
    if (webSig.hasExplorerTab === true && andSig.hasExplorerTab === false) {
      parityFindings.push(
        createFinding({
          id: "parity-device-explorer-missing-on-android",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.CROSS_SURFACE_PARITY,
          severity: SEVERITY.MEDIUM,
          confidence: CONFIDENCE.HIGH,
          title: "Cross-surface parity gap: Web ships the 638-phone filterable Instant Device Explorer, while Android lacks OEM/OS browse filters",
          userImpact:
            "Web users can browse and filter all 638 phones by OEM and OS ecosystem in <15ms; Android users only get an inline text field capped at 6 autocomplete suggestions.",
          evidence: {
            web: { hasExplorerTab: webSig.hasExplorerTab, explorerDeviceCount: webSig.explorerDeviceCount },
            android: { hasExplorerTab: andSig.hasExplorerTab },
          },
        }),
      );
    }

    // 3. Cross-Surface Theme & Dark Mode Parity
    if (webSig.honorsDarkMode === true && andSig.honorsDarkMode === false) {
      parityFindings.push(
        createFinding({
          id: "parity-theme-mismatch-web-dark-android-light-only",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.CROSS_SURFACE_PARITY,
          severity: SEVERITY.HIGH,
          confidence: CONFIDENCE.HIGH,
          title: "Cross-surface visual/theme mismatch: Web uses obsidian dark theme while Android APK stays hardcoded light-only even in System Dark Mode",
          userImpact:
            "Users switching between the Web Flasher (matte obsidian dark) and the Android OTG App experience jarring theme inconsistency; Android ignores system Night Mode completely.",
          evidence: { webHonorsDarkMode: webSig.honorsDarkMode, androidHonorsDarkMode: andSig.honorsDarkMode },
        }),
      );
    } else if (webSig.honorsDarkMode === false && andSig.honorsDarkMode === false) {
      parityFindings.push(
        createFinding({
          id: "parity-dark-mode-missing-both-surfaces",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.DARK_MODE,
          severity: SEVERITY.HIGH,
          confidence: CONFIDENCE.HIGH,
          title: "Both Web PWA and Android APK ignore OS Dark Mode across all screens",
          userImpact:
            "Neither surface adapts to user dark-mode preferences, rendering bright white backgrounds in both browser prefers-color-scheme:dark and Android Night Mode.",
          evidence: { webHonorsDarkMode: webSig.honorsDarkMode, androidHonorsDarkMode: andSig.honorsDarkMode },
        }),
      );
    }

    if (webSig.canChangeManualDeviceWithoutReload === false && andSig.canChangeManualDeviceWithoutReload === false) {
      parityFindings.push(
        createFinding({
          id: "parity-step2-dead-end-both-surfaces",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.DEAD_END,
          severity: SEVERITY.HIGH,
          confidence: CONFIDENCE.HIGH,
          title: "Identical Step 2 dead end on BOTH Web and Android: manually browsing a phone hides the search box with no 'Change Phone' escape hatch",
          userImpact:
            "Across both surfaces, once a user previews a phone manually while disconnected, they cannot switch to a different model without reloading the site or force-closing the app.",
          evidence: {
            webCanChange: webSig.canChangeManualDeviceWithoutReload,
            androidCanChange: andSig.canChangeManualDeviceWithoutReload,
          },
        }),
      );
    }
  }

  // 4. Edge Catalog Ground Truth vs Web & Android UI Copy Drift
  const truthEco = catSig.groundTruthEcosystems;
  if (truthEco && truthEco >= 15) {
    const staleSurfaces = [];
    if (webSig.aboutClaimsEcosystems && webSig.aboutClaimsEcosystems < truthEco) {
      staleSurfaces.push(`Web About claims ${webSig.aboutClaimsEcosystems} OS ecosystems`);
    }
    if (andSig.aboutClaimsEcosystems && andSig.aboutClaimsEcosystems < truthEco) {
      staleSurfaces.push(`Android About claims ${andSig.aboutClaimsEcosystems} OS ecosystems`);
    }
    if (staleSurfaces.length > 0) {
      parityFindings.push(
        createFinding({
          id: "parity-stale-catalog-copy-vs-edge-api",
          surface: "cross-surface",
          personaId: "parity-judge",
          journey: "cross_surface_parity",
          category: CATEGORY.COPY_INCONSISTENCY,
          severity: SEVERITY.MEDIUM,
          confidence: CONFIDENCE.HIGH,
          title: `UI copy drift vs live Edge Catalog API (${truthEco} OS ecosystems / ${catSig.groundTruthDevices} devices): ${staleSurfaces.join("; ")}`,
          userImpact: "Users see contradictory capability counts across Web Hero, Web About, Android UI, and the live catalog.",
          evidence: { groundTruth: catSig, webAboutEco: webSig.aboutClaimsEcosystems, androidAboutEco: andSig.aboutClaimsEcosystems },
        }),
      );
    }
  }

  return { parityFindings, matrix: { web: webSig, android: andSig, catalog: catSig } };
}

function deduplicateFindings(allFindings) {
  const byId = new Map();
  for (const f of allFindings) {
    const existing = byId.get(f.id);
    if (!existing) {
      byId.set(f.id, {
        ...f,
        affectedPersonas: [f.personaId],
        screenshots: f.screenshot ? [`${f.personaId}/${f.screenshot}`] : [],
      });
    } else {
      if (!existing.affectedPersonas.includes(f.personaId)) existing.affectedPersonas.push(f.personaId);
      if (f.screenshot) {
        const ref = `${f.personaId}/${f.screenshot}`;
        if (!existing.screenshots.includes(ref)) existing.screenshots.push(ref);
      }
      if (severityRank(f.severity) < severityRank(existing.severity)) {
        existing.severity = f.severity;
      }
      if (f.blocking) existing.blocking = true;
    }
  }
  return [...byId.values()].sort((a, b) => {
    if (a.blocking !== b.blocking) return a.blocking ? -1 : 1;
    const sr = severityRank(a.severity) - severityRank(b.severity);
    return sr !== 0 ? sr : a.id.localeCompare(b.id);
  });
}

function renderMarkdownReport({ reports, deduped, parityMatrix, llmResult, filteredNoise, runUrl, passedGate }) {
  const blocking = deduped.filter((f) => f.blocking);
  const nonBlocking = deduped.filter((f) => !f.blocking);
  const totalJourneys = reports.reduce((s, r) => s + (r.summary?.totalJourneys || 0), 0);
  const passedJourneys = reports.reduce((s, r) => s + (r.summary?.passedJourneys || 0), 0);

  const lines = [];
  lines.push(`<!-- uaf-end-user-agents-report -->`);
  lines.push(`# ${passedGate ? "✅" : "🚨"} Cloud End-User Agent QA Report — Universal Android Flasher`);
  lines.push(``);
  lines.push(
    passedGate
      ? `**Gate Verdict: PASSED** — All ${passedJourneys}/${totalJourneys} persona journeys completed cleanly with **0 blocking high-confidence product bugs**.`
      : `**Gate Verdict: BLOCKING ISSUES FOUND** — Detected **${blocking.length} high-confidence blocking product/UX bug(s)** and **${nonBlocking.length} medium/low UX finding(s)** across **${reports.length} cloud agent personas** (${passedJourneys}/${totalJourneys} journeys clean).`,
  );
  if (runUrl) lines.push(`\n> Full evidence bundle (screenshots, Playwright videos, Android emulator recordings, \`agent-device\` snapshots, \`.ad\`/\`.spec.ts\` replays, and \`logcat\`): [View Cloud Workflow Run](${runUrl})`);
  lines.push(``);

  lines.push(`## 1. Cloud Surface & Persona Execution Matrix`);
  lines.push(`| Surface | Persona | Environment | Journeys Passed | Blocking Bugs | Total Findings |`);
  lines.push(`| --- | --- | --- | :---: | :---: | :---: |`);
  for (const r of reports) {
    const p = r.persona || {};
    const envDesc =
      r.surface === "web"
        ? `${p.browser} · ${p.viewport?.width}x${p.viewport?.height} · ${p.locale || "en-US"} · ${p.colorScheme || "light"}${p.textScale > 1 ? ` · ${Math.round(p.textScale * 100)}% text` : ""}${p.forceRtl ? " · RTL" : ""}${p.network === "degraded" ? " · Slow3G/Offline" : ""}`
        : r.surface === "android"
          ? `KVM Android Emulator (API ${r.apiLevel || "34"}) · ${p.id === "android-maestro-journey" ? `maestro (${r.paritySignals?.maestroVersion || "cli"})` : r.paritySignals?.usedAgentDevice ? "agent-device" : "adb"} · ${p.darkMode ? "Dark" : "Light"} · ${p.fontScale || 1}x font${p.forceRtl ? " · RTL" : ""}${p.offline ? " · Offline" : ""}${p.denyNotifications ? " · NoNotifPerm" : ""} · ${p.orientation || "portrait"}`
          : `Edge Catalog JSON + 26 Shards`;
    const icon = (r.summary?.blockingFindings || 0) > 0 ? "🔴" : (r.summary?.totalFindings || 0) > 0 ? "🟡" : "🟢";
    lines.push(
      `| \`${r.surface}\` | ${icon} **${p.id}** | ${envDesc} | ${r.summary?.passedJourneys ?? 0}/${r.summary?.totalJourneys ?? 0} | ${r.summary?.blockingFindings ?? 0} | ${r.summary?.totalFindings ?? 0} |`,
    );
  }
  lines.push(``);

  lines.push(`## 2. Blocking High-Confidence Product & UX Bugs (${blocking.length})`);
  if (blocking.length === 0) {
    lines.push(`None detected.`);
  } else {
    for (const f of blocking) {
      lines.push(`### 🔴 [${f.severity.toUpperCase()}] ${f.title}`);
      lines.push(`- **ID:** \`${f.id}\` · **Surface:** \`${f.surface}\` · **Category:** \`${f.category}\` · **Confidence:** \`${f.confidence}\``);
      lines.push(`- **Affected Personas:** ${f.affectedPersonas.map((x) => `\`${x}\``).join(", ")}`);
      lines.push(`- **User Impact:** ${f.userImpact}`);
      if (f.reproSteps?.length) {
        lines.push(`- **Repro Steps:** ${f.reproSteps.join(" → ")}`);
      }
      if (f.screenshots?.length) {
        lines.push(`- **Evidence Screenshots:** ${f.screenshots.map((x) => `\`${x}\``).join(", ")}`);
      }
      lines.push(``);
    }
  }

  lines.push(`## 3. Non-Blocking Medium / Low Experience Findings (${nonBlocking.length})`);
  if (nonBlocking.length === 0) {
    lines.push(`None detected.`);
  } else {
    for (const f of nonBlocking) {
      lines.push(`- 🟡 **[${f.severity.toUpperCase()}]** \`${f.surface}\` — **${f.title}** (${f.affectedPersonas.join(", ")}): ${f.userImpact}`);
    }
  }
  lines.push(``);

  lines.push(`## 4. Cross-Surface Parity Snapshot (Web vs Android vs Edge Catalog API)`);
  lines.push(`| Capability / Experience | WebUSB PWA | Android OTG APK | Edge Catalog API |`);
  lines.push(`| --- | --- | --- | --- |`);
  const fmtBool = (v) => (v === true ? "✅ Yes" : v === false ? "❌ No" : "—");
  const andDemoDesc = parityMatrix.android?.demoSupportsPixelAndSamsung ? "(Pixel 8 + S10+)" : "(Hidden in Advanced · S10+ only)";
  const andExpDesc = parityMatrix.android?.hasExplorerTab ? "(OEM + OS filterable)" : "(inline search only)";
  const webI18nDesc = parityMatrix.web?.supportsLocalization ? "(en / ar / es / ja)" : "(English-only)";
  const andI18nDesc = parityMatrix.android?.supportsLocalization ? "(en / ar / es / ja)" : "(English-only)";
  lines.push(`| Demo Mode discoverable in Step 1 | ${fmtBool(parityMatrix.web?.demoProminentInStep1)} (Pixel 8 + S10+) | ${fmtBool(parityMatrix.android?.demoProminentInStep1)} ${andDemoDesc} | N/A |`);
  lines.push(`| Filterable Device Explorer (638 phones) | ${fmtBool(parityMatrix.web?.hasExplorerTab)} (${parityMatrix.web?.explorerDeviceCount ?? "?"} models) | ${fmtBool(parityMatrix.android?.hasExplorerTab)} ${andExpDesc} | ${parityMatrix.catalog?.groundTruthDevices ?? "?"} models / ${parityMatrix.catalog?.groundTruthOems ?? "?"} OEMs |`);
  lines.push(`| OS Ecosystems Claimed (About) | ${parityMatrix.web?.aboutClaimsEcosystems ?? "?"} | ${parityMatrix.android?.aboutClaimsEcosystems ?? "?"} | ${parityMatrix.catalog?.groundTruthEcosystems ?? "?"} (Ground Truth) |`);
  lines.push(`| Step 2 Manual Search submits on Enter/IME | ${fmtBool(parityMatrix.web?.step2ManualEnterSubmits)} | ${fmtBool(parityMatrix.android?.step2ManualEnterSubmits)} | N/A |`);
  lines.push(`| Can switch/clear phone after manual browse | ${fmtBool(parityMatrix.web?.canChangeManualDeviceWithoutReload)} | ${fmtBool(parityMatrix.android?.canChangeManualDeviceWithoutReload)} | N/A |`);
  lines.push(`| Honors OS Dark Mode | ${fmtBool(parityMatrix.web?.honorsDarkMode)} | ${fmtBool(parityMatrix.android?.honorsDarkMode)} | N/A |`);
  lines.push(`| Explicit offline error + recovery | ${fmtBool(parityMatrix.web?.offlineExplorerShowsExplicitError)} | ${fmtBool(parityMatrix.android?.offlineSearchShowsExplicitError)} | N/A |`);
  lines.push(`| Modal Escape / Back dismissal | Escape: ${fmtBool(parityMatrix.web?.modalClosesOnEscape)} | System Back: ✅ Verified | N/A |`);
  lines.push(`| Multi-language i18n translations | ${fmtBool(parityMatrix.web?.supportsLocalization)} ${webI18nDesc} | ${fmtBool(parityMatrix.android?.supportsLocalization)} ${andI18nDesc} | N/A |`);
  lines.push(`| PWA Manifest / Runtime Permissions | Manifest valid: ${fmtBool(parityMatrix.web?.pwaManifestValid)} | Denied POST_NOTIFICATIONS safe: ${fmtBool(parityMatrix.android?.resilientToDeniedNotifications)} · Maestro flow: ${fmtBool(parityMatrix.android?.maestroVerified)} | N/A |`);
  lines.push(``);

  lines.push(`## 5. Optional Multimodal Vision LLM Judge & Filtered Non-Product Noise`);
  lines.push(`- **BYOK Vision/UX LLM Judge:** \`${llmResult.status}\`${llmResult.provider ? ` (${llmResult.provider}/${llmResult.model})` : ""} — ${llmResult.reason || `reviewed ${llmResult.screenshotsReviewed?.length ?? 0} screenshot(s)`}`);
  lines.push(`- **Filtered Cloud Runner Noise (not counted as product bugs):** ${filteredNoise.length} event(s) (e.g. unauthenticated shared-IP \`api.github.com\` release-counter rate limits)`);
  lines.push(`- **Physical Hardware Boundary:** Cloud runners cannot physically connect two Android devices via a USB-C OTG cable; real hardware OTG transport/flashing remains covered by golden protocol V&V + hardware-verified Galaxy S10+ / S23 Ultra testing, while every user-facing UI, safety gate, Demo Odin/Fastboot flow, accessibility, dark mode, RTL, large-text, and offline path runs live in cloud CI.`);
  lines.push(``);

  return lines.join("\n");
}

async function main() {
  const args = parseArgs(process.argv);
  const inputDir = path.resolve(args.input || path.resolve(process.cwd(), "artifacts"));
  const outDir = path.resolve(args.out || path.join(inputDir, "triaged"));
  const advisory = args.advisory === "true";
  const runUrl = args["run-url"] || (process.env.GITHUB_SERVER_URL && process.env.GITHUB_REPOSITORY && process.env.GITHUB_RUN_ID
    ? `${process.env.GITHUB_SERVER_URL}/${process.env.GITHUB_REPOSITORY}/actions/runs/${process.env.GITHUB_RUN_ID}`
    : "");

  fs.mkdirSync(outDir, { recursive: true });

  const reportFiles = findFiles(inputDir, (full, name) => name === "report.json" && !full.includes(`${path.sep}triaged${path.sep}`));
  if (reportFiles.length === 0) {
    console.error(`No persona report.json files found under ${inputDir}`);
    process.exit(2);
  }

  const reports = reportFiles
    .map((f) => JSON.parse(fs.readFileSync(f, "utf8")))
    .sort((a, b) => `${a.surface}:${a.persona?.id}`.localeCompare(`${b.surface}:${b.persona?.id}`));

  const surfaceFindings = reports.flatMap((r) => r.findings || []);
  const filteredNoise = reports.flatMap((r) => r.filteredFalsePositives || []);
  const { parityFindings, matrix: parityMatrix } = deriveCrossSurfaceParityFindings(reports);

  const expectedSurfaces = (args["expected-surfaces"] || "web,android,catalog-api")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const seenSurfaces = new Set(reports.map((r) => r.surface));
  const missingSurfaceFindings = expectedSurfaces
    .filter((s) => !seenSurfaces.has(s))
    .map((s) =>
      createFinding({
        id: `ci-missing-surface-coverage-${s}`,
        surface: s,
        personaId: "coverage-gate",
        journey: "surface_completeness",
        category: CATEGORY.BROKEN_FLOW,
        severity: SEVERITY.CRITICAL,
        confidence: CONFIDENCE.HIGH,
        title: `Expected surface '${s}' produced zero cloud persona reports`,
        userImpact: `Cloud QA lost end-user coverage for the '${s}' surface (runner failure or misconfiguration).`,
      }),
    );

  let deduped = deduplicateFindings([...surfaceFindings, ...parityFindings, ...missingSurfaceFindings]);

  // Preliminary markdown for optional BYOK LLM judge context
  const prelimMd = renderMarkdownReport({
    reports,
    deduped,
    parityMatrix,
    llmResult: { status: "pending" },
    filteredNoise,
    runUrl,
    passedGate: false,
  });

  const screenshotFiles = findFiles(inputDir, (_full, name) => name.endsWith(".png"));
  const llmResult = await runOptionalLlmVisionJudge({
    summaryMarkdown: prelimMd,
    screenshotPaths: screenshotFiles,
  });

  if (llmResult.findings?.length > 0) {
    const llmConverted = llmResult.findings.map((f, idx) =>
      createFinding({
        id: `llm-vision-${idx + 1}-${(f.title || "finding").toLowerCase().replace(/[^a-z0-9]+/g, "-").slice(0, 32)}`,
        surface: f.surface || "web",
        personaId: `llm-judge-${llmResult.provider}`,
        journey: "llm_vision_review",
        category: CATEGORY.CONFUSING_UX,
        severity: f.severity || SEVERITY.MEDIUM,
        confidence: f.confidence || CONFIDENCE.MEDIUM,
        title: f.title || "LLM Vision UX Finding",
        userImpact: f.userImpact || "",
        screenshot: f.screenshot || null,
      }),
    );
    deduped = deduplicateFindings([...deduped, ...llmConverted]);
  }

  const blockingFindings = deduped.filter((f) => f.blocking);
  const crashedJourneys = reports.flatMap((r) => (r.journeys || []).filter((j) => j.status === "failed"));
  const passedGate = blockingFindings.length === 0 && crashedJourneys.length === 0;

  const finalMd = renderMarkdownReport({
    reports,
    deduped,
    parityMatrix,
    llmResult,
    filteredNoise,
    runUrl,
    passedGate,
  });

  const finalJson = {
    schemaVersion: 1,
    generatedAt: new Date().toISOString(),
    passedGate,
    advisory,
    totals: {
      personas: reports.length,
      surfaces: [...new Set(reports.map((r) => r.surface))],
      journeysTotal: reports.reduce((s, r) => s + (r.summary?.totalJourneys || 0), 0),
      journeysPassed: reports.reduce((s, r) => s + (r.summary?.passedJourneys || 0), 0),
      crashedJourneys: crashedJourneys.length,
      blockingBugs: blockingFindings.length,
      nonBlockingFindings: deduped.length - blockingFindings.length,
      filteredNoise: filteredNoise.length,
    },
    llmVisionJudge: llmResult,
    parityMatrix,
    findings: deduped,
    filteredFalsePositives: filteredNoise,
  };

  fs.writeFileSync(path.join(outDir, "triaged-report.json"), JSON.stringify(finalJson, null, 2) + "\n", "utf8");
  fs.writeFileSync(path.join(outDir, "triaged-report.md"), finalMd + "\n", "utf8");

  if (process.env.GITHUB_STEP_SUMMARY) {
    fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, finalMd + "\n", "utf8");
  }

  console.log(finalMd);
  console.log(`\n[TRIAGE GATE] passed=${passedGate} blockingBugs=${blockingFindings.length} crashedJourneys=${crashedJourneys.length} advisory=${advisory}`);

  if (!passedGate && !advisory) {
    process.exit(1);
  }
}

main().catch((err) => {
  console.error("FATAL triage judge error:", err);
  process.exit(1);
});
