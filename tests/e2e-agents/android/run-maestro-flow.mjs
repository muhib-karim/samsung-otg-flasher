#!/usr/bin/env node
/**
 * Runs declarative mobile-dev-inc/maestro YAML end-user journeys on the booted cloud KVM
 * Android Emulator and converts the run + JUnit/screenshots into the unified report.json schema
 * consumed by lib/triage-and-parity.mjs.
 */

import fs from "node:fs";
import path from "node:path";
import { spawnSync } from "node:child_process";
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

const args = parseArgs(process.argv);
const flowPath = path.resolve(args.flow || new URL("./maestro/first-time-user-journey.yaml", import.meta.url).pathname);
const outDir = path.resolve(args.out || path.resolve(process.cwd(), "artifacts/android-maestro"));
const personaDir = path.join(outDir, "android-maestro-journey");
const debugDir = path.join(personaDir, "maestro-debug");
fs.mkdirSync(debugDir, { recursive: true });

const maestroBin = process.env.MAESTRO_BIN || path.join(process.env.HOME || "", ".maestro", "bin", "maestro");
const bin = fs.existsSync(maestroBin) ? maestroBin : "maestro";
const junitPath = path.join(personaDir, "maestro-junit.xml");

const t0 = Date.now();
// Clear any unrelated emulator OS ANR dialogs before starting Maestro
spawnSync("adb", ["shell", "settings", "put", "global", "hide_error_dialogs", "1"], { encoding: "utf8", timeout: 10000 });
spawnSync("adb", ["shell", "settings", "put", "secure", "anr_show_background", "0"], { encoding: "utf8", timeout: 10000 });
spawnSync("adb", ["shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS"], { encoding: "utf8", timeout: 10000 });
const ver = spawnSync(bin, ["--version"], { encoding: "utf8", timeout: 15000 });
const maestroVersion = (ver.stdout || ver.stderr || "unknown").trim();

const run = spawnSync(
  bin,
  ["test", "--format", "junit", "--output", junitPath, "--debug-output", debugDir, flowPath],
  {
    cwd: personaDir,
    encoding: "utf8",
    timeout: 180000,
    maxBuffer: 16 * 1024 * 1024,
    env: {
      ...process.env,
      PATH: `${path.join(process.env.HOME || "", ".maestro", "bin")}:${process.env.PATH || ""}`,
      MAESTRO_CLI_NO_ANALYTICS: "1",
      MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED: "true",
    },
  },
);

const durationMs = Date.now() - t0;
const combinedLog = `maestro --version: ${maestroVersion}\nexit: ${run.status}\n--- STDOUT ---\n${run.stdout || ""}\n--- STDERR ---\n${run.stderr || ""}\n`;
fs.writeFileSync(path.join(personaDir, "actions.log"), combinedLog, "utf8");

const shots = fs
  .readdirSync(personaDir)
  .filter((f) => f.endsWith(".png"))
  .sort();

const findings = [];
const passed = run.status === 0;
if (!passed) {
  findings.push(
    createFinding({
      id: "android-maestro-journey-failed",
      surface: "android",
      personaId: "android-maestro-journey",
      journey: "maestro_first_time_user_journey",
      category: CATEGORY.BROKEN_FLOW,
      severity: SEVERITY.HIGH,
      confidence: CONFIDENCE.HIGH,
      title: `Maestro declarative Android end-user flow failed (exit ${run.status})`,
      userImpact: "The independent mobile-dev-inc/maestro E2E flow could not complete onboarding -> About -> Demo Mode on Android.",
      evidence: {
        maestroVersion,
        exitCode: run.status,
        tail: combinedLog.slice(-600),
      },
      screenshot: shots[shots.length - 1] || null,
    }),
  );
}

const report = {
  schemaVersion: 1,
  surface: "android",
  apiLevel: process.env.ANDROID_API_LEVEL || null,
  persona: {
    id: "android-maestro-journey",
    name: `Maestro Declarative Flow (${maestroVersion})`,
    darkMode: false,
    fontScale: 1.0,
    forceRtl: false,
    offline: false,
    orientation: "portrait",
  },
  generatedAt: new Date().toISOString(),
  journeys: [
    createJourneyResult({
      id: "maestro_first_time_user_journey",
      name: "Maestro onboarding, About dialog & Demo activation flow",
      status: passed ? "passed" : "failed",
      durationMs,
      summary: passed
        ? `Maestro ${maestroVersion} completed all assertions cleanly (${shots.length} screenshots)`
        : `Maestro failed with exit code ${run.status}`,
      actions: combinedLog.split("\n").filter(Boolean).slice(-40),
      screenshots: shots,
    }),
  ],
  findings,
  filteredFalsePositives: [],
  paritySignals: {
    surface: "android",
    personaId: "android-maestro-journey",
    maestroVerified: passed,
    maestroVersion,
  },
  summary: {
    totalJourneys: 1,
    passedJourneys: passed ? 1 : 0,
    failedOrBlockedJourneys: passed ? 0 : 1,
    totalFindings: findings.length,
    blockingFindings: findings.filter((f) => f.blocking).length,
  },
};

fs.writeFileSync(path.join(personaDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
console.log(`[ANDROID MAESTRO DONE] version=${maestroVersion} passed=${passed} durationMs=${durationMs} shots=${shots.length}`);
