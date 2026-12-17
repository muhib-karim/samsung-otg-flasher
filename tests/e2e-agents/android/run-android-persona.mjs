#!/usr/bin/env node
/**
 * Autonomous End-User Persona Explorer for the Native Android OTG App
 * (dev.muhibkarim.samsungotg.app) running on a cloud KVM Android Emulator.
 *
 * Primary device-control layer: Callstack `agent-device` (accessibility-tree snapshots,
 * ref-based press/fill/scroll/back, screenshots, video recording, and `.ad` replay scripts).
 * Uses `adb` solely for emulator OS-level condition switching (dark mode, font_scale,
 * force_rtl, airplane mode, landscape rotation, APK install, and logcat crash checks)
 * plus fallback UI tree capture if a command returns sparse nodes.
 */

import fs from "node:fs";
import path from "node:path";
import { execFileSync, spawnSync } from "node:child_process";
import { analyzePngLuminance } from "../lib/png-metrics.mjs";
import { CATEGORY, CONFIDENCE, SEVERITY, createFinding, createJourneyResult } from "../lib/types.mjs";

const PKG = "dev.muhibkarim.samsungotg.app";
const MAIN_ACTIVITY = `${PKG}/.ui.MainActivity`;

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

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function runCmd(bin, args, opts = {}) {
  const res = spawnSync(bin, args, {
    encoding: "utf8",
    timeout: opts.timeout || 45000,
    maxBuffer: 16 * 1024 * 1024,
    env: { ...process.env, AGENT_DEVICE_NO_UPDATE_NOTIFIER: "1", ...(opts.env || {}) },
  });
  return {
    ok: res.status === 0,
    status: res.status,
    stdout: (res.stdout || "").trim(),
    stderr: (res.stderr || "").trim(),
    error: res.error ? res.error.message : null,
  };
}

function getAdbSerial() {
  const r = runCmd("adb", ["devices"]);
  const lines = r.stdout.split("\n").slice(1).map((l) => l.trim()).filter(Boolean);
  for (const l of lines) {
    const [serial, state] = l.split(/\s+/);
    if (state === "device") return serial;
  }
  throw new Error(`No online Android emulator/device found in 'adb devices':\n${r.stdout}\n${r.stderr}`);
}

function adb(serial, args, timeout = 30000) {
  return runCmd("adb", ["-s", serial, ...args], { timeout });
}

function getDisplayMetrics(serial) {
  const sz = adb(serial, ["shell", "wm", "size"]).stdout;
  const dn = adb(serial, ["shell", "wm", "density"]).stdout;
  const sm = sz.match(/(\d+)x(\d+)/);
  const dm = dn.match(/(\d+)/);
  const width = sm ? Number(sm[1]) : 1080;
  const height = sm ? Number(sm[2]) : 2400;
  const dpi = dm ? Number(dm[1]) : 420;
  return { width, height, dpi, dpScale: dpi / 160 };
}

function parseUiAutomatorXml(xml) {
  const nodes = [];
  const nodeRe = /<node\s+([^>]+?)\/?>/g;
  let m;
  let idx = 0;
  while ((m = nodeRe.exec(xml)) !== null) {
    const attrs = {};
    const attrRe = /([a-zA-Z0-9_-]+)="([^"]*)"/g;
    let am;
    while ((am = attrRe.exec(m[1])) !== null) {
      attrs[am[1]] = am[2]
        .replace(/&amp;/g, "&")
        .replace(/&lt;/g, "<")
        .replace(/&gt;/g, ">")
        .replace(/&quot;/g, '"')
        .replace(/&#10;/g, "\n");
    }
    const b = (attrs.bounds || "").match(/\[(\d+),(\d+)\]\[(\d+),(\d+)\]/);
    const rect = b
      ? { x: Number(b[1]), y: Number(b[2]), width: Number(b[3]) - Number(b[1]), height: Number(b[4]) - Number(b[2]) }
      : null;
    const label = (attrs.text || attrs["content-desc"] || "").trim();
    const clickable = attrs.clickable === "true";
    const enabled = attrs.enabled !== "false";
    const cls = attrs.class || "";
    const role = /EditText/i.test(cls)
      ? "textfield"
      : /CheckBox/i.test(cls)
        ? "checkbox"
        : /Button/i.test(cls) || clickable
          ? "button"
          : "text";
    if (label || clickable || role === "textfield") {
      nodes.push({
        ref: null,
        source: "uiautomator",
        index: idx++,
        role,
        label,
        text: attrs.text || "",
        contentDesc: attrs["content-desc"] || "",
        clickable,
        enabled,
        className: cls,
        rect,
      });
    }
  }
  return nodes;
}

function normalizeAgentDeviceNodes(parsed) {
  const rawNodes =
    parsed?.data?.nodes ||
    parsed?.nodes ||
    parsed?.data?.snapshot?.nodes ||
    parsed?.snapshot?.nodes ||
    [];
  if (!Array.isArray(rawNodes)) return [];
  return rawNodes.map((n, i) => ({
    ref: n.ref || null,
    source: "agent-device",
    index: i,
    role: String(n.role || n.type || "unknown").toLowerCase(),
    label: String(n.label || n.text || n.value || n.name || "").trim(),
    text: String(n.text || n.label || n.value || "").trim(),
    clickable: Boolean(n.interactive ?? n.clickable ?? /button|field|input|check|tab|switch|link/i.test(String(n.role || ""))),
    enabled: n.enabled !== false,
    rect: n.rect || n.bounds || null,
  }));
}

function createAndroidDriver(serial, sessionId, personaDir, logAction) {
  const agentDeviceBin = path.resolve(new URL("../node_modules/.bin/agent-device", import.meta.url).pathname);
  const bin = fs.existsSync(agentDeviceBin) ? agentDeviceBin : "agent-device";
  let agentDeviceAvailable = true;
  let lastSnapshotNodes = [];
  let lastViewport = null;

  const ad = (args, timeout = 45000) => {
    const full = [...args, "--json"];
    logAction(`agent-device ${args.join(" ")}`);
    const r = runCmd(bin, full, { timeout });
    let json = null;
    try {
      const idx = r.stdout.indexOf("{");
      if (idx !== -1) json = JSON.parse(r.stdout.slice(idx));
    } catch {
      /* non-JSON output */
    }
    return { ...r, json };
  };

  const checkDoctor = () => {
    const r = runCmd(bin, ["doctor"], { timeout: 25000 });
    logAction(`agent-device doctor (exit=${r.status}): ${(r.stdout || r.stderr).slice(0, 260)}`);
    return r;
  };

  const openApp = async (saveScriptPath) => {
    adb(serial, ["shell", "settings", "put", "global", "hide_error_dialogs", "1"]);
    adb(serial, ["shell", "settings", "put", "secure", "anr_show_background", "0"]);
    adb(serial, ["shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS"]);
    const args = ["open", PKG, "--platform", "android", "--serial", serial, "--session", sessionId, "--relaunch"];
    if (saveScriptPath) args.push("--save-script", saveScriptPath);
    const r = ad(args, 60000);
    if (!r.ok) {
      logAction(`agent-device open note (exit=${r.status}): ${r.stderr || r.stdout}`);
      agentDeviceAvailable = false;
      adb(serial, ["shell", "am", "start", "-W", "-n", MAIN_ACTIVITY]);
    }
    await sleep(2200);
    // Guard against unrelated emulator OS ANR dialogs (e.g. "Pixel Launcher isn't responding") obscuring our app
    for (let attempt = 0; attempt < 3; attempt++) {
      const nodes = snapshot();
      const joined = nodes.map((n) => n.label).join("\n");
      const hasAnr = /isn't responding|keeps stopping|has stopped/i.test(joined);
      const hasApp = /Universal Android Flasher|Step 1|توصيل الهاتف/i.test(joined);
      if (hasApp && !hasAnr) break;
      if (hasAnr) {
        logAction(`Detected emulator OS dialog (${joined.match(/[^\n]*(?:isn't responding|keeps stopping|has stopped)[^\n]*/i)?.[0] || "ANR"}) — dismissing`);
        const closeBtn = findNode(nodes, /^Close app$/i) || findNode(nodes, /^Wait$/i) || findNode(nodes, /^OK$/i);
        if (closeBtn) {
          await pressNode(closeBtn, "Dismiss OS ANR dialog").catch(() => {});
        } else {
          adb(serial, ["shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS"]);
          adb(serial, ["shell", "input", "keyevent", "4"]);
        }
        await sleep(800);
      }
      logAction(`Re-foregrounding ${MAIN_ACTIVITY} (attempt ${attempt + 1})`);
      adb(serial, ["shell", "am", "start", "-W", "-n", MAIN_ACTIVITY]);
      await sleep(2000);
    }
    return r;
  };

  const closeSession = () => {
    if (agentDeviceAvailable) {
      ad(["close", "--session", sessionId], 15000);
    }
  };

  const snapshot = () => {
    let nodes = [];
    if (agentDeviceAvailable) {
      const r = ad(["snapshot", "--session", sessionId], 30000);
      if (r.ok && r.json) {
        nodes = normalizeAgentDeviceNodes(r.json);
        lastViewport = r.json?.data?.viewport || r.json?.viewport || lastViewport;
      } else {
        logAction(`agent-device snapshot fallback reason: ${r.stderr || r.stdout.slice(0, 180)}`);
      }
    }
    // Always augment with uiautomator XML if agent-device returned few/no nodes or missing rects
    if (nodes.length < 3 || nodes.every((n) => !n.rect)) {
      adb(serial, ["shell", "uiautomator", "dump", "/sdcard/uaf_window_dump.xml"], 20000);
      const xmlRes = adb(serial, ["shell", "cat", "/sdcard/uaf_window_dump.xml"], 20000);
      if (xmlRes.ok && xmlRes.stdout.includes("<hierarchy")) {
        const uiNodes = parseUiAutomatorXml(xmlRes.stdout);
        if (nodes.length < 3) {
          nodes = uiNodes;
        } else {
          // Keep agent-device refs and merge rects from uiautomator where available
          for (const n of nodes) {
            if (!n.rect && n.label) {
              const match = uiNodes.find((u) => u.label === n.label && u.rect);
              if (match) n.rect = match.rect;
            }
          }
        }
      }
    }
    lastSnapshotNodes = nodes;
    return nodes;
  };

  const findNode = (nodes, matcher) => {
    if (matcher instanceof RegExp) {
      return nodes.find((n) => matcher.test(n.label) || matcher.test(n.text));
    }
    return nodes.find(matcher);
  };

  const pressNode = async (node, desc = "") => {
    if (!node) throw new Error(`Cannot press missing node (${desc})`);
    if (agentDeviceAvailable && node.ref) {
      const refArg = node.ref.startsWith("@") ? node.ref : `@${node.ref}`;
      const r = ad(["press", refArg, "--session", sessionId, "--settle"], 25000);
      if (r.ok) {
        await sleep(600);
        return true;
      }
      logAction(`agent-device press ${node.ref} fell back to coords: ${r.stderr || r.stdout.slice(0, 140)}`);
    }
    if (node.rect && node.rect.width > 0 && node.rect.height > 0) {
      const cx = Math.round(node.rect.x + node.rect.width / 2);
      const cy = Math.round(node.rect.y + node.rect.height / 2);
      logAction(`adb tap (${cx}, ${cy}) for '${node.label || desc}'`);
      adb(serial, ["shell", "input", "tap", String(cx), String(cy)]);
      await sleep(700);
      return true;
    }
    throw new Error(`Node '${node.label || desc}' has neither agent-device ref nor bounding rect`);
  };

  const fillNode = async (node, value) => {
    if (!node) throw new Error(`Cannot fill missing text field for '${value}'`);
    if (agentDeviceAvailable && node.ref) {
      const refArg = node.ref.startsWith("@") ? node.ref : `@${node.ref}`;
      const r = ad(["fill", refArg, value, "--session", sessionId, "--settle"], 25000);
      if (r.ok) {
        await sleep(500);
        return true;
      }
      logAction(`agent-device fill ${node.ref} fell back to adb input: ${r.stderr || r.stdout.slice(0, 140)}`);
    }
    await pressNode(node, "text-field");
    await sleep(300);
    const escaped = value.replace(/ /g, "%s");
    adb(serial, ["shell", "input", "text", escaped]);
    await sleep(500);
    return true;
  };

  const scrollDown = async (passes = 1) => {
    const disp = getDisplayMetrics(serial);
    for (let i = 0; i < passes; i++) {
      let ok = false;
      if (agentDeviceAvailable) {
        const r = ad(["scroll", "down", "--session", sessionId, "--settle"], 20000);
        ok = r.ok;
      }
      if (!ok) {
        const x = Math.round(disp.width * 0.5);
        const y1 = Math.round(disp.height * 0.78);
        const y2 = Math.round(disp.height * 0.28);
        logAction(`adb swipe down (${x},${y1} -> ${x},${y2})`);
        adb(serial, ["shell", "input", "swipe", String(x), String(y1), String(x), String(y2), "350"]);
      }
      await sleep(500);
    }
  };

  const scrollTop = async () => {
    if (agentDeviceAvailable) {
      const r = ad(["scroll", "top", "--session", sessionId, "--settle"], 20000);
      if (r.ok && findNode(snapshot(), /Universal Android Flasher|Step 1/i)) return;
    }
    const disp = getDisplayMetrics(serial);
    for (let i = 0; i < 12; i++) {
      if (findNode(snapshot(), /Universal Android Flasher|Step 1/i)) return;
      const x = Math.round(disp.width * 0.5);
      const y1 = Math.round(disp.height * 0.22);
      const y2 = Math.round(disp.height * 0.85);
      adb(serial, ["shell", "input", "swipe", String(x), String(y1), String(x), String(y2), "220"]);
      await sleep(300);
    }
  };

  const dismissKeyboardIfVisible = async () => {
    const ime = adb(serial, ["shell", "dumpsys", "input_method"], 10000).stdout;
    if (/mInputShown=true/i.test(ime)) {
      logAction("Soft keyboard visible — dismissing via agent-device keyboard dismiss / KEYCODE_BACK");
      if (agentDeviceAvailable) {
        const r = ad(["keyboard", "dismiss", "--session", sessionId], 10000);
        if (r.ok) {
          await sleep(400);
          return;
        }
      }
      adb(serial, ["shell", "input", "keyevent", "4"]);
      await sleep(400);
    }
  };

  const scrollUntil = async (regex, maxScrolls = 7) => {
    for (let i = 0; i <= maxScrolls; i++) {
      const nodes = snapshot();
      const hit = findNode(nodes, regex);
      if (hit) return { node: hit, nodes };
      if (i < maxScrolls) await scrollDown(1);
    }
    return { node: null, nodes: lastSnapshotNodes };
  };

  const pressBack = async () => {
    if (agentDeviceAvailable) {
      const r = ad(["back", "--system", "--session", sessionId, "--settle"], 15000);
      if (r.ok) {
        await sleep(600);
        return;
      }
    }
    logAction("adb keyevent KEYCODE_BACK");
    adb(serial, ["shell", "input", "keyevent", "4"]);
    await sleep(600);
  };

  const screenshot = (name) => {
    const rel = `screenshots/${name}.png`;
    const abs = path.join(personaDir, rel);
    fs.mkdirSync(path.dirname(abs), { recursive: true });
    let captured = false;
    if (agentDeviceAvailable) {
      const r = ad(["screenshot", abs, "--session", sessionId], 20000);
      captured = r.ok && fs.existsSync(abs) && fs.statSync(abs).size > 1000;
    }
    if (!captured) {
      logAction(`adb screencap -> ${rel}`);
      const raw = execFileSync("adb", ["-s", serial, "exec-out", "screencap", "-p"], { maxBuffer: 20 * 1024 * 1024 });
      fs.writeFileSync(abs, raw);
      captured = fs.existsSync(abs) && fs.statSync(abs).size > 1000;
    }
    return captured ? { rel, abs } : { rel: null, abs: null };
  };

  const startRecording = (mp4Path) => {
    if (!agentDeviceAvailable) return false;
    const r = ad(["record", "start", mp4Path, "--session", sessionId, "--quality", "medium"], 15000);
    return r.ok;
  };

  const stopRecording = (mp4Path) => {
    if (!agentDeviceAvailable) return;
    ad(["record", "stop", mp4Path, "--session", sessionId], 20000);
  };

  return {
    checkDoctor,
    openApp,
    closeSession,
    snapshot,
    findNode,
    pressNode,
    fillNode,
    scrollDown,
    scrollTop,
    dismissKeyboardIfVisible,
    scrollUntil,
    pressBack,
    screenshot,
    startRecording,
    stopRecording,
    getViewport: () => lastViewport,
    isUsingAgentDevice: () => agentDeviceAvailable,
  };
}

function applyAndroidPersonaConditions(serial, persona, logAction) {
  // Always start from clean app state + known baseline
  adb(serial, ["shell", "am", "force-stop", PKG]);
  adb(serial, ["shell", "pm", "clear", PKG]);

  if (persona.denyNotifications) {
    adb(serial, ["shell", "pm", "revoke", PKG, "android.permission.POST_NOTIFICATIONS"]);
    adb(serial, ["shell", "appops", "set", PKG, "POST_NOTIFICATION", "deny"]);
  } else {
    adb(serial, ["shell", "pm", "grant", PKG, "android.permission.POST_NOTIFICATIONS"]);
    adb(serial, ["shell", "appops", "set", PKG, "POST_NOTIFICATION", "allow"]);
  }

  adb(serial, ["shell", "cmd", "uimode", "night", persona.darkMode ? "yes" : "no"]);
  adb(serial, ["shell", "settings", "put", "system", "font_scale", String(persona.fontScale || 1.0)]);
  adb(serial, ["shell", "settings", "put", "global", "debug.force_rtl", persona.forceRtl ? "1" : "0"]);
  adb(serial, ["shell", "cmd", "locale", "set-app-locales", PKG, "--locales", persona.forceRtl ? "ar" : "en"]);
  adb(serial, ["shell", "settings", "put", "system", "accelerometer_rotation", "0"]);
  adb(serial, ["shell", "settings", "put", "system", "user_rotation", persona.orientation === "landscape" ? "1" : "0"]);

  if (persona.offline) {
    adb(serial, ["shell", "cmd", "connectivity", "airplane-mode", "enable"]);
    adb(serial, ["shell", "svc", "wifi", "disable"]);
    adb(serial, ["shell", "svc", "data", "disable"]);
  } else {
    adb(serial, ["shell", "cmd", "connectivity", "airplane-mode", "disable"]);
    adb(serial, ["shell", "svc", "wifi", "enable"]);
    adb(serial, ["shell", "svc", "data", "enable"]);
  }

  // Clear logcat buffer right before persona starts
  adb(serial, ["logcat", "-c"]);
  logAction(
    `Applied Android persona conditions: dark=${persona.darkMode} fontScale=${persona.fontScale} rtl=${persona.forceRtl} offline=${persona.offline} orientation=${persona.orientation}`,
  );
}

function resetAndroidConditions(serial) {
  adb(serial, ["shell", "cmd", "uimode", "night", "no"]);
  adb(serial, ["shell", "settings", "put", "system", "font_scale", "1.0"]);
  adb(serial, ["shell", "settings", "put", "global", "debug.force_rtl", "0"]);
  adb(serial, ["shell", "cmd", "locale", "set-app-locales", PKG, "--locales", "en"]);
  adb(serial, ["shell", "settings", "put", "system", "user_rotation", "0"]);
  adb(serial, ["shell", "cmd", "connectivity", "airplane-mode", "disable"]);
  adb(serial, ["shell", "svc", "wifi", "enable"]);
  adb(serial, ["shell", "svc", "data", "enable"]);
}

async function runSingleAndroidPersona({ serial, persona, outRoot, apkInstalled }) {
  const personaDir = path.join(outRoot, persona.id);
  fs.mkdirSync(path.join(personaDir, "screenshots"), { recursive: true });
  fs.mkdirSync(path.join(personaDir, "videos"), { recursive: true });

  const actionLog = [];
  const findings = [];
  const journeys = [];
  const logAction = (m) => actionLog.push(`[${new Date().toISOString()}] ${m}`);
  const addFinding = (f) => {
    if (findings.some((x) => x.id === f.id)) return;
    findings.push(createFinding({ surface: "android", personaId: persona.id, ...f }));
  };

  const paritySignals = {
    surface: "android",
    personaId: persona.id,
    usedAgentDevice: null,
    demoProminentInStep1: null,
    demoSupportsPixelAndSamsung: null,
    hasExplorerTab: null,
    step2EmptyClaimsEcosystems: null,
    aboutClaimsEcosystems: null,
    step2ManualEnterSubmits: null,
    canChangeManualDeviceWithoutReload: null,
    honorsDarkMode: null,
    offlineSearchShowsExplicitError: null,
    largeFontTruncationCount: null,
    supportsLocalization: null,
    resilientToDeniedNotifications: null,
  };

  const sessionId = `uaf-${persona.id.replace(/[^a-z0-9-]/gi, "").slice(0, 20)}`;
  const driver = createAndroidDriver(serial, sessionId, personaDir, logAction);
  const videoPath = path.join(personaDir, "videos", `${persona.id}.mp4`);
  const replayAdPath = path.join(personaDir, `${persona.id}.ad`);
  let recording = false;

  const runJourney = async (id, name, fn) => {
    const t0 = Date.now();
    const startIdx = actionLog.length;
    const startFind = findings.length;
    const shots = [];
    try {
      const res = await fn({
        snap: (tag) => {
          const s = driver.screenshot(`${id}-${tag}`);
          if (s.rel) shots.push(s.rel);
          return s;
        },
      });
      const blocking = findings.slice(startFind).filter((f) => f.blocking);
      journeys.push(
        createJourneyResult({
          id,
          name,
          status: res?.status || (blocking.length > 0 ? "blocked_by_ux" : "passed"),
          durationMs: Date.now() - t0,
          summary: res?.summary || (blocking.length ? `${blocking.length} blocking UX finding(s)` : "Completed cleanly"),
          actions: actionLog.slice(startIdx),
          screenshots: shots,
        }),
      );
    } catch (err) {
      const s = driver.screenshot(`${id}-error`);
      if (s.rel) shots.push(s.rel);
      addFinding({
        id: `android-journey-crash-${id}`,
        journey: id,
        category: CATEGORY.BROKEN_FLOW,
        severity: SEVERITY.CRITICAL,
        title: `Android journey '${name}' failed unexpectedly`,
        userImpact: `End-user flow crashed or hung on Android emulator: ${err.message}`,
        reproSteps: actionLog.slice(startIdx).slice(-8),
        evidence: { error: err.message },
        screenshot: s.rel,
      });
      journeys.push(
        createJourneyResult({
          id,
          name,
          status: "failed",
          durationMs: Date.now() - t0,
          summary: `Exception: ${err.message}`,
          actions: actionLog.slice(startIdx),
          screenshots: shots,
        }),
      );
    }
  };

  try {
    applyAndroidPersonaConditions(serial, persona, logAction);
    await sleep(1000);
    if (persona.id === "android-first-timer-light") {
      driver.checkDoctor();
    }
    await driver.openApp(replayAdPath);
    paritySignals.usedAgentDevice = driver.isUsingAgentDevice();
    recording = driver.startRecording(videoPath);

    const disp = getDisplayMetrics(serial);

    // =========================================================================
    // JOURNEY A1: Cold Launch & Onboarding (Light Portrait)
    // =========================================================================
    if (persona.journeys.includes("cold_launch_and_onboarding")) {
      await runJourney("cold_launch_and_onboarding", "Cold launch, onboarding clarity & trust cues", async ({ snap }) => {
        const nodes = driver.snapshot();
        fs.writeFileSync(path.join(personaDir, "snapshot-home.json"), JSON.stringify(nodes, null, 2), "utf8");
        const shot = snap("home");
        const lum = analyzePngLuminance(shot.abs);
        const allText = nodes.map((n) => n.label).join("\n");

        if (lum.ok && (lum.looksBlankWhite || lum.looksBlankBlack)) {
          addFinding({
            id: "android-blank-screen-launch",
            journey: "cold_launch_and_onboarding",
            category: CATEGORY.CRASH_OR_ERROR,
            severity: SEVERITY.CRITICAL,
            title: "Android app launched to a blank screen",
            userImpact: "Users launching the APK see a blank screen instead of the flasher wizard.",
            evidence: lum,
            screenshot: shot.rel,
          });
        }

        if (!/Universal Android Flasher/i.test(allText) || !/Step 1/i.test(allText)) {
          addFinding({
            id: "android-missing-header-or-step1",
            journey: "cold_launch_and_onboarding",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.CRITICAL,
            title: "Main flasher screen failed to render header or Step 1",
            userImpact: "App UI did not initialize properly.",
            evidence: { sampleNodes: nodes.slice(0, 12).map((n) => n.label) },
            screenshot: shot.rel,
          });
        }

        const hasPixelDemo = /Demo:\s*Google Pixel 8/i.test(allText);
        const hasSamsungDemo = /Demo:\s*Samsung Galaxy/i.test(allText);
        paritySignals.demoProminentInStep1 = hasPixelDemo && hasSamsungDemo;
        paritySignals.demoSupportsPixelAndSamsung = hasPixelDemo && hasSamsungDemo;
        paritySignals.hasExplorerTab = /Device Explorer/i.test(allText);

        // Scroll slightly to inspect Step 2 empty copy
        const step2Res = await driver.scrollUntil(/Step 2|Choose Operating System/i, 3);
        const step2Text = step2Res.nodes.map((n) => n.label).join("\n");
        const mEco = step2Text.match(/(\d+)\s+(?:global OS catalogs|live OS ecosystems)/i);
        const mMod = step2Text.match(/(\d+)\+?\s+global models/i);
        paritySignals.step2EmptyClaimsEcosystems = mEco ? Number(mEco[1]) : null;

        await driver.scrollTop();
        return { summary: `Cold launch rendered ${nodes.length} accessibility nodes (models=${mMod?.[1] ?? "?"})` };
      });
    }

    // =========================================================================
    // JOURNEY A2: About Dialog, Attribution & System Back Navigation
    // =========================================================================
    if (persona.journeys.includes("about_dialog_and_back_nav")) {
      await runJourney("about_dialog_and_back_nav", "About dialog, disclaimer/license & system Back dismissal", async ({ snap }) => {
        await driver.scrollTop();
        const nodes = driver.snapshot();
        const aboutBtn = driver.findNode(nodes, /^About$/i);
        if (!aboutBtn) {
          addFinding({
            id: "android-about-button-missing",
            journey: "about_dialog_and_back_nav",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Header 'About' button was not discoverable in the Android accessibility tree",
            userImpact: "Users cannot reach Disclaimer, License, or GitHub Issue links from the top bar.",
          });
          return { status: "failed", summary: "About button not found" };
        }
        await driver.pressNode(aboutBtn, "About button");
        const dlgNodes = driver.snapshot();
        const dlgShot = snap("about-dialog");
        const dlgText = dlgNodes.map((n) => n.label).join("\n");

        const aboutEco = dlgText.match(/(\d+)\s+live OS ecosystems/i)?.[1];
        paritySignals.aboutClaimsEcosystems = aboutEco ? Number(aboutEco) : null;
        if (aboutEco && Number(aboutEco) < 15) {
          addFinding({
            id: "android-about-stale-ecosystem-count",
            journey: "about_dialog_and_back_nav",
            category: CATEGORY.COPY_INCONSISTENCY,
            severity: SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: `Android About dialog still claims '${aboutEco} live OS ecosystems' instead of the live 15-ecosystem catalog`,
            userImpact: "Android users see outdated device/OS support numbers compared to the Web Flasher hero & live Edge Catalog.",
            evidence: { aboutEco, excerpt: dlgText.slice(0, 400) },
            screenshot: dlgShot.rel,
          });
        }

        if (!/Muhib Karim/i.test(dlgText) || !/Apache-2\.0/i.test(dlgText) || !/DISCLAIMER/i.test(dlgText)) {
          addFinding({
            id: "android-about-missing-legal",
            journey: "about_dialog_and_back_nav",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            title: "Android About dialog missing Disclaimer or Apache-2.0 attribution",
            userImpact: "Required AS-IS disclaimer or attribution notice is not visible.",
            screenshot: dlgShot.rel,
          });
        }

        // Dismiss via Android System Back
        await driver.pressBack();
        const afterBack = driver.snapshot().map((n) => n.label).join("\n");
        if (/Report Issue/i.test(afterBack) && !/Step 1/i.test(afterBack)) {
          addFinding({
            id: "android-about-back-did-not-dismiss",
            journey: "about_dialog_and_back_nav",
            category: CATEGORY.ACCESSIBILITY,
            severity: SEVERITY.HIGH,
            title: "Android System Back button failed to dismiss the About dialog",
            userImpact: "Users pressing Back cannot return to the main screen.",
          });
          const closeBtn = driver.findNode(driver.snapshot(), /^Close$/i);
          if (closeBtn) await driver.pressNode(closeBtn, "Close");
        }
        return { summary: `About dialog verified (ecosystems claimed=${aboutEco ?? "?"}) and Back dismissed cleanly` };
      });
    }

    // =========================================================================
    // JOURNEY A3: Step 2 Manual Device Search (IME Enter + Dead End Check)
    // =========================================================================
    if (persona.journeys.includes("manual_device_search_and_dead_end")) {
      await runJourney("manual_device_search_and_dead_end", "Step 2 manual device search, live OS fetch & dead-end check", async ({ snap }) => {
        const searchFound = await driver.scrollUntil(/Browse|Pixel 8, Nothing/i, 5);
        const inputNode =
          searchFound.nodes.find((n) => n.role === "textfield") ||
          searchFound.nodes.find((n) => /Pixel 8, Nothing/i.test(n.label));
        if (!inputNode) {
          const s = snap("step2-search-not-found");
          addFinding({
            id: "android-step2-search-field-missing",
            journey: "manual_device_search_and_dead_end",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Could not locate Step 2 device search text input on Android",
            userImpact: "Disconnected users cannot search their device model to preview compatible OSes.",
            screenshot: s.rel,
          });
          return { status: "failed", summary: "Search input not found" };
        }

        await driver.fillNode(inputNode, "Pixel 8");
        // Test pressing Android IME Enter/Search key directly
        logAction("Pressed Android IME KEYCODE_ENTER after typing 'Pixel 8'");
        adb(serial, ["shell", "input", "keyevent", "66"]);
        await sleep(2000);
        let afterEnterNodes = driver.snapshot();
        let afterEnterText = afterEnterNodes.map((n) => n.label).join("\n");
        const enterTriggered = /Found \d+ compatible OS|Searching .* OS catalogs|LineageOS|GrapheneOS|CalyxOS|\/e\/OS|Show all \d+ OS options|Change Phone/i.test(afterEnterText);
        paritySignals.step2ManualEnterSubmits = enterTriggered;
        if (!enterTriggered) {
          const s = snap("ime-enter-noop");
          addFinding({
            id: "android-step2-ime-enter-noop",
            journey: "manual_device_search_and_dead_end",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: "Pressing Search/Enter on the Android keyboard in Step 2 device lookup does not submit the search",
            userImpact: "Mobile users who tap the keyboard Search/Done button after typing 'Pixel 8' get no response until they dismiss the keyboard and tap 'Browse'.",
            screenshot: s.rel,
          });
          // Dismiss keyboard only if visible, then tap Browse
          const browseBtn = driver.findNode(afterEnterNodes, /^Browse$/i);
          if (browseBtn) {
            await driver.pressNode(browseBtn, "Browse");
          } else {
            await driver.dismissKeyboardIfVisible();
            const retryNodes = driver.snapshot();
            const retryBrowse = driver.findNode(retryNodes, /^Browse$/i);
            if (retryBrowse) await driver.pressNode(retryBrowse, "Browse");
          }
        }

        // Wait for live Edge Catalog to populate OS cards for Pixel 8
        let loaded = false;
        let loadedNodes = [];
        for (let attempt = 0; attempt < 8; attempt++) {
          await sleep(1500);
          loadedNodes = driver.snapshot();
          const txt = loadedNodes.map((n) => n.label).join("\n");
          if (/Found \d+ compatible OS|LineageOS|GrapheneOS|Evolution X|CalyxOS|\/e\/OS|Show all \d+ OS options|Change Phone/i.test(txt)) {
            loaded = true;
            break;
          }
        }
        const loadedShot = snap("pixel8-loaded");

        if (!loaded) {
          addFinding({
            id: "android-manual-lookup-no-oses",
            journey: "manual_device_search_and_dead_end",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Manual search for 'Pixel 8' on Android did not load compatible OS cards within 12s",
            userImpact: "Users browsing supported models on Android see no OS options.",
            screenshot: loadedShot.rel,
          });
          return { status: "failed", summary: "Pixel 8 OS cards did not load" };
        }

        // DEAD-END CHECK: Now that Pixel 8 OSes loaded while disconnected, can the user switch to another phone?
        const loadedText = loadedNodes.map((n) => n.label).join("\n");
        const changeBtn = driver.findNode(loadedNodes, /Change Phone|Switch Device|Search Another|Clear Device/i);
        const canSwitch = loadedNodes.some((n) => n.role === "textfield") || Boolean(changeBtn) || /change phone|switch device|search another|clear device/i.test(loadedText);
        paritySignals.canChangeManualDeviceWithoutReload = canSwitch;
        if (changeBtn) {
          await driver.pressNode(changeBtn, "Change Phone");
          await sleep(600);
        }
        if (!canSwitch) {
          addFinding({
            id: "android-step2-dead-end-after-manual-load",
            journey: "manual_device_search_and_dead_end",
            category: CATEGORY.DEAD_END,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Dead end on Android Step 2: once a phone is browsed manually, the search box vanishes with no way to switch phones",
            userImpact:
              "If a user browses 'Pixel 8' and wants to check another phone (like 'Galaxy S10+' or 'Nothing Phone'), Step 2 hides the search field completely and provides no 'Change Phone' or 'Clear' button — the user has to force-close the app.",
            reproSteps: [
              "Open Universal Android Flasher on Android without USB connected",
              "In Step 2, type 'Pixel 8' and tap 'Browse'",
              "Observe the OS list replaces the search box with zero button to search another device",
            ],
            evidence: { sampleLabels: loadedNodes.map((n) => n.label).filter((l) => l && !/^(Wifi|Phone|Battery|Android System|\d+:\d+)/i.test(l)).slice(0, 15) },
            screenshot: loadedShot.rel,
          });
        }
        return { summary: `Android manual search loaded Pixel 8 OSes (enterSubmit=${enterTriggered}, canSwitchDevice=${canSwitch})` };
      });
    }

    // =========================================================================
    // JOURNEY A4: Demo Samsung Galaxy S10+ Full Flow via Advanced Tools
    // =========================================================================
    if (persona.journeys.includes("demo_samsung_full_flow")) {
      await runJourney("demo_samsung_full_flow", "Demo Mode (Samsung Galaxy S10+), GApps chips & PIT dump", async ({ snap }) => {
        const adv = await driver.scrollUntil(/Advanced Tools & Logs/i, 14);
        if (!adv.node) {
          const s = snap("advanced-not-found");
          addFinding({
            id: "android-advanced-drawer-unreachable",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Could not scroll to 'Advanced Tools & Logs' to start Android Demo Mode",
            userImpact: "Users cannot access diagnostics, trace logs, or Demo Mode.",
            screenshot: s.rel,
          });
          return { status: "failed", summary: "Advanced Tools not reachable" };
        }
        await driver.pressNode(adv.node, "Advanced Tools & Logs");
        await driver.scrollDown(2);
        const advNodes = driver.snapshot();
        const demoBtn = driver.findNode(advNodes, /^Demo$/i);
        if (!demoBtn) {
          const s = snap("demo-btn-missing");
          addFinding({
            id: "android-demo-button-missing",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "'Demo' button did not appear after expanding Advanced Tools on Android",
            userImpact: "Users cannot preview the flasher workflow without physical OTG hardware.",
            screenshot: s.rel,
          });
          return { status: "failed", summary: "Demo button missing" };
        }

        await driver.pressNode(demoBtn, "Demo");
        await sleep(3000);
        await driver.scrollTop();
        const demoTopNodes = driver.snapshot();
        const demoTopShot = snap("demo-s10plus-top");
        const demoTopText = demoTopNodes.map((n) => n.label).join("\n");
        if (!/Galaxy S10\+|SM-G975F|beyond2lte/i.test(demoTopText)) {
          addFinding({
            id: "android-demo-did-not-populate-s10plus",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Android Demo mode did not populate Galaxy S10+ device card",
            userImpact: "Demo mode fails to show device hardware status.",
            evidence: { topLabels: demoTopNodes.map((n) => n.label).filter(Boolean).slice(0, 15) },
            screenshot: demoTopShot.rel,
          });
        }

        // Scroll to GApps choice chips and toggle Include Google Apps
        const gappsRes = await driver.scrollUntil(/Include Google Apps/i, 6);
        if (gappsRes.node) {
          await driver.pressNode(gappsRes.node, "Include Google Apps");
          snap("demo-gapps-selected");
        }

        // Verify Step 3 card & Erase & Install confirmation dialog (when install button is enabled)
        const step3Res = await driver.scrollUntil(/Download & Start|Flash Recovery|Pre-Download/i, 5);
        snap("demo-step3");
        return { summary: `Android Demo Mode S10+ verified (gappsChip=${Boolean(gappsRes.node)}, step3Button=${Boolean(step3Res.node)})` };
      });
    }

    // =========================================================================
    // JOURNEY A5: Android System Dark Mode Compliance
    // =========================================================================
    if (persona.journeys.includes("dark_mode_compliance")) {
      await runJourney("dark_mode_compliance", "Android System Dark Mode visual compliance", async ({ snap }) => {
        const shot = snap("dark-mode-home");
        const lum = analyzePngLuminance(shot.abs);
        paritySignals.honorsDarkMode = lum.ok ? !lum.looksLightTheme : false;
        if (lum.ok && lum.looksLightTheme) {
          addFinding({
            id: "android-dark-mode-ignored",
            journey: "dark_mode_compliance",
            category: CATEGORY.DARK_MODE,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Android app ignores Android System Dark Mode (hardcoded light theme & white cards)",
            userImpact:
              `With Android Night Mode enabled (cmd uimode night yes), the app remains a bright white surface (avg luminance ${lum.avgLuminance}, ${(lum.brightRatio * 100).toFixed(0)}% bright pixels) because MainActivity hardcodes lightColorScheme() and FlasherWizardUi hardcodes Color.White / PageBg=0xFFF3F5F8.`,
            reproSteps: [
              "Enable Dark theme in Android System Settings",
              "Launch Universal Android Flasher",
              "Observe blinding light background and white cards",
            ],
            evidence: lum,
            screenshot: shot.rel,
          });
        }
        return { summary: `Dark Mode luminance=${lum.avgLuminance ?? "?"}, brightRatio=${lum.brightRatio ?? "?"}` };
      });
    }

    // =========================================================================
    // JOURNEY A6: Large Font (1.75x) Layout, Ellipsis Truncation & A11y Bounds
    // =========================================================================
    if (persona.journeys.includes("large_text_layout_and_a11y")) {
      await runJourney("large_text_layout_and_a11y", "1.75x Large Font accessibility, truncation & touch target audit", async ({ snap }) => {
        const truncatedControls = [];
        const clippedControls = [];
        const tinyTargets = [];

        const auditScreen = (nodes, screenTag) => {
          for (const n of nodes) {
            if (!n.rect || n.rect.width <= 0 || n.rect.height <= 0) continue;
            // Detect horizontal off-screen clipping
            if (n.rect.x + n.rect.width > disp.width + 6) {
              clippedControls.push({ screen: screenTag, label: n.label.slice(0, 50), rect: n.rect, dispWidth: disp.width });
            }
            // Detect interactive controls below 40dp touch height or zero/cramped width
            if (n.clickable) {
              const heightDp = Math.round(n.rect.height / disp.dpScale);
              const widthDp = Math.round(n.rect.width / disp.dpScale);
              if (heightDp < 36 || widthDp < 36) {
                tinyTargets.push({ screen: screenTag, label: n.label.slice(0, 40), widthDp, heightDp });
              }
            }
            // Detect ellipsis truncation on interactive controls
            if ((n.clickable || n.role === "button") && (n.label.includes("…") || /\.\.\.$/.test(n.label))) {
              truncatedControls.push({ screen: screenTag, label: n.label });
            }
          }
        };

        const topNodes = driver.snapshot();
        auditScreen(topNodes, "top");
        const sTop = snap("font175-top");

        // Expand About inline card (which has the 4-button row Web Flasher / Safety / Devices / License)
        const aboutToggle = await driver.scrollUntil(/About, Disclaimer, License & Feedback/i, 12);
        let sAbout = { rel: null };
        if (aboutToggle.node) {
          await driver.pressNode(aboutToggle.node, "About expandable card");
          await driver.scrollDown(2);
          const aboutNodes = driver.snapshot();
          auditScreen(aboutNodes, "about-expanded");
          sAbout = snap("font175-about-buttons");

          // Specifically measure the 4-button row at 1.75x font scale
          const fourRow = aboutNodes.filter((n) => /^(Web Flasher|Safety|Devices|License)$/i.test(n.label) && n.rect);
          const squishedRow = fourRow.filter((n) => n.rect.width / disp.dpScale < 88);
          if (squishedRow.length > 0) {
            addFinding({
              id: "android-large-font-about-row-squished",
              journey: "large_text_layout_and_a11y",
              category: CATEGORY.LAYOUT_OVERFLOW,
              severity: SEVERITY.HIGH,
              confidence: CONFIDENCE.HIGH,
              title: "4-button row in Android About section ('Web Flasher / Safety / Devices / License') squishes below readable width at 1.75x font scale",
              userImpact:
                "Low-vision users with large system text see truncated/squeezed single-line buttons in the About card because all 4 buttons are forced into a single horizontal Row with maxLines=1.",
              reproSteps: [
                "Set Android Font Size to Large / 1.75x",
                "Open Universal Android Flasher -> scroll to 'About, Disclaimer, License & Feedback' and expand it",
                "Observe the 4 equal-weight buttons cramped into one row",
              ],
              evidence: { squishedRow: squishedRow.map((x) => ({ label: x.label, widthDp: Math.round(x.rect.width / disp.dpScale), heightDp: Math.round(x.rect.height / disp.dpScale) })) },
              screenshot: sAbout.rel || sTop.rel,
            });
          }
        }

        // Also inspect Header Scan/About buttons at 1.75x font scale
        const headerButtons = topNodes.filter((n) => /^(About|Scan)$/i.test(n.label) && n.rect);
        const titleNode = topNodes.find((n) => /Universal Android Flasher/i.test(n.label) && n.rect);
        if (titleNode && headerButtons.length > 0) {
          const titleWidthDp = Math.round(titleNode.rect.width / disp.dpScale);
          if (titleWidthDp < 150) {
            addFinding({
              id: "android-large-font-header-cramped",
              journey: "large_text_layout_and_a11y",
              category: CATEGORY.LAYOUT_OVERFLOW,
              severity: SEVERITY.MEDIUM,
              confidence: CONFIDENCE.HIGH,
              title: `App header title shrinks to ${titleWidthDp}dp next to 'About' + 'Scan' buttons at 1.75x font scale`,
              userImpact: "At large text sizes, the top app title truncates aggressively next to header action buttons.",
              evidence: { titleWidthDp, headerButtons: headerButtons.map((b) => ({ label: b.label, widthDp: Math.round(b.rect.width / disp.dpScale) })) },
              screenshot: sTop.rel,
            });
          }
        }

        paritySignals.largeFontTruncationCount = truncatedControls.length + clippedControls.length;
        if (clippedControls.length > 0) {
          addFinding({
            id: "android-large-font-horizontal-clipping",
            journey: "large_text_layout_and_a11y",
            category: CATEGORY.LAYOUT_OVERFLOW,
            severity: SEVERITY.HIGH,
            title: `${clippedControls.length} Android UI control(s) clip past the screen edge at 1.75x font scale`,
            userImpact: "Controls extend off-screen and become partially unreadable or untappable.",
            evidence: { clippedControls: clippedControls.slice(0, 6) },
            screenshot: sAbout.rel || sTop.rel,
          });
        }
        return { summary: `1.75x font audit: clipped=${clippedControls.length}, truncated=${truncatedControls.length}, tinyTargets=${tinyTargets.length}` };
      });
    }

    // =========================================================================
    // JOURNEY A7: RTL Layout & Navigation
    // =========================================================================
    if (persona.journeys.includes("rtl_layout_and_navigation")) {
      await runJourney("rtl_layout_and_navigation", "Force-RTL layout mirroring & navigation check", async ({ snap }) => {
        const nodes = driver.snapshot();
        const s = snap("rtl-home");
        const offscreen = nodes.filter((n) => n.rect && (n.rect.x < -4 || n.rect.x + n.rect.width > disp.width + 6));
        if (offscreen.length > 0) {
          addFinding({
            id: "android-rtl-offscreen-controls",
            journey: "rtl_layout_and_navigation",
            category: CATEGORY.RTL_LOCALE,
            severity: SEVERITY.HIGH,
            title: `${offscreen.length} control(s) overflow viewport bounds under Android Force-RTL`,
            userImpact: "RTL users experience clipped UI elements.",
            evidence: { offscreen: offscreen.slice(0, 6).map((x) => ({ label: x.label, rect: x.rect })) },
            screenshot: s.rel,
          });
        }

        // Open About & dismiss with Back in RTL
        const aboutBtn = driver.findNode(nodes, /^About$|^حول$/i);
        if (aboutBtn) {
          await driver.pressNode(aboutBtn, "About (RTL)");
          snap("rtl-about");
          await driver.pressBack();
        }

        // Check whether Android ships localized strings for RTL/non-English locales
        const rtlText = nodes.map((n) => n.label).join("\n");
        if (/Connect Target Phone|Choose Operating System/i.test(rtlText)) {
          paritySignals.supportsLocalization = false;
          addFinding({
            id: "android-locale-untranslated-english-only",
            journey: "rtl_layout_and_navigation",
            category: CATEGORY.RTL_LOCALE,
            severity: SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: "Android APK ships English-only strings (no localized res/values-<lang> translations)",
            userImpact: "Non-English and RTL users only see hardcoded English instructions and safety warnings.",
            evidence: { forceRtl: true, sampleEnglishFound: "Connect Target Phone / Choose Operating System" },
          });
        } else {
          paritySignals.supportsLocalization = true;
        }
        return { summary: `RTL audit checked ${nodes.length} nodes (offscreen=${offscreen.length})` };
      });
    }

    // =========================================================================
    // JOURNEY A9: Denied Runtime Permissions Resilience (POST_NOTIFICATIONS)
    // =========================================================================
    if (persona.journeys.includes("permissions_denied_resilience")) {
      await runJourney("permissions_denied_resilience", "App stability & UX when POST_NOTIFICATIONS permission is denied", async ({ snap }) => {
        const nodes = driver.snapshot();
        const s = snap("notifications-denied-home");
        const allText = nodes.map((n) => n.label).join("\n");
        const ok = /Universal Android Flasher/i.test(allText) && /Step 1/i.test(allText);
        paritySignals.resilientToDeniedNotifications = ok;
        if (!ok) {
          addFinding({
            id: "android-denied-notifications-broken-launch",
            journey: "permissions_denied_resilience",
            category: CATEGORY.CRASH_OR_ERROR,
            severity: SEVERITY.HIGH,
            title: "Android app failed to render cleanly when POST_NOTIFICATIONS permission was denied",
            userImpact: "Users who deny notification permission on Android 13+ are blocked from using the app.",
            screenshot: s.rel,
          });
        }
        // Verify Demo Mode & About still work cleanly without notification permission
        const aboutBtn = driver.findNode(nodes, /^About$/i);
        if (aboutBtn) {
          await driver.pressNode(aboutBtn, "About (notifications denied)");
          await driver.pressBack();
        }
        return { summary: `Denied POST_NOTIFICATIONS launch healthy=${ok}` };
      });
    }

    // =========================================================================
    // JOURNEY A8: Offline Airplane-Mode & Landscape Rotation
    // =========================================================================
    if (persona.journeys.includes("offline_error_and_rotation")) {
      await runJourney("offline_error_and_rotation", "Offline airplane mode feedback & landscape scrolling", async ({ snap }) => {
        const landShot = snap("offline-landscape-home");
        const searchRes = await driver.scrollUntil(/Browse|Pixel 8, Nothing/i, 10);
        const inputNode =
          searchRes.nodes.find((n) => n.role === "textfield") ||
          searchRes.nodes.find((n) => /Pixel 8, Nothing/i.test(n.label));

        if (!inputNode) {
          addFinding({
            id: "android-landscape-step2-unreachable",
            journey: "offline_error_and_rotation",
            category: CATEGORY.LAYOUT_OVERFLOW,
            severity: SEVERITY.HIGH,
            title: "Step 2 device search input was not reachable in landscape orientation",
            userImpact: "Users holding a tablet or phone in landscape cannot reach the manual device search.",
            screenshot: landShot.rel,
          });
          return { status: "failed", summary: "Step 2 unreachable in landscape" };
        }

        await driver.fillNode(inputNode, "Pixel 8");
        await driver.dismissKeyboardIfVisible();
        const nodesBeforeBrowse = driver.snapshot();
        const browseBtn = driver.findNode(nodesBeforeBrowse, /^Browse$/i);
        if (browseBtn) {
          await driver.pressNode(browseBtn, "Browse (Offline)");
        }
        await sleep(4500);
        const offlineNodes = driver.snapshot();
        const offlineShot = snap("offline-after-search");
        const offlineText = offlineNodes
          .map((n) => n.label)
          .filter((l) => l && !/^(Wifi|Phone|Battery|Android System|\d+:\d+)/i.test(l))
          .join("\n");

        const explicitOfflineNotice = /offline|no internet|network error|check.*connection|failed to connect/i.test(offlineText);
        paritySignals.offlineSearchShowsExplicitError = explicitOfflineNotice;
        if (!explicitOfflineNotice) {
          addFinding({
            id: "android-offline-search-no-network-error",
            journey: "offline_error_and_rotation",
            category: CATEGORY.OFFLINE_NETWORK,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Offline device search on Android fails without telling the user there is no internet connection",
            userImpact:
              "When offline (airplane mode / dropped Wi-Fi), searching 'Pixel 8' shows 'Loaded compatible OS builds...' or 'No device-specific builds found online' instead of an explicit network error with a Retry button.",
            reproSteps: [
              "Enable Airplane Mode (disable Wi-Fi and mobile data)",
              "Open Universal Android Flasher -> Step 2 -> search 'Pixel 8' -> tap 'Browse'",
              "Observe no explicit offline/network error or Retry button appears",
            ],
            evidence: { offlineExcerpt: offlineText.slice(0, 400) },
            screenshot: offlineShot.rel,
          });
        }
        return { summary: `Offline+landscape verified (explicitOfflineNotice=${explicitOfflineNotice})` };
      });
    }

    // Check Android logcat for any native/Java crashes or ANRs during the persona session
    const logcat = adb(serial, ["logcat", "-d", "-t", "400"]).stdout;
    fs.writeFileSync(path.join(personaDir, "logcat.txt"), logcat + "\n", "utf8");
    const crashLines = logcat
      .split("\n")
      .filter((l) => /FATAL EXCEPTION|ANR in dev\.muhibkarim\.samsungotg|AndroidRuntime.*dev\.muhibkarim/i.test(l));
    if (crashLines.length > 0) {
      addFinding({
        id: `android-crash-or-anr-${persona.id}`,
        journey: "session_health",
        category: CATEGORY.CRASH_OR_ERROR,
        severity: SEVERITY.CRITICAL,
        title: `Android crash or ANR detected in logcat during ${persona.id}`,
        userImpact: "The Android app crashed or froze during end-user navigation.",
        evidence: { crashLines: crashLines.slice(0, 12) },
      });
    }
  } finally {
    if (recording) driver.stopRecording(videoPath);
    driver.closeSession();
    resetAndroidConditions(serial);
  }

  fs.writeFileSync(path.join(personaDir, "actions.log"), actionLog.join("\n") + "\n", "utf8");
  const report = {
    schemaVersion: 1,
    surface: "android",
    apiLevel: process.env.ANDROID_API_LEVEL || null,
    persona,
    apkInstalled,
    serial,
    generatedAt: new Date().toISOString(),
    journeys,
    findings,
    filteredFalsePositives: [],
    paritySignals,
    summary: {
      totalJourneys: journeys.length,
      passedJourneys: journeys.filter((j) => j.status === "passed").length,
      failedOrBlockedJourneys: journeys.filter((j) => j.status === "failed" || j.status === "blocked_by_ux").length,
      totalFindings: findings.length,
      blockingFindings: findings.filter((f) => f.blocking).length,
    },
  };

  fs.writeFileSync(path.join(personaDir, "report.json"), JSON.stringify(report, null, 2) + "\n", "utf8");
  console.log(
    `[ANDROID PERSONA DONE] ${persona.id}: agentDevice=${paritySignals.usedAgentDevice}, journeys=${report.summary.passedJourneys}/${report.summary.totalJourneys} passed, findings=${report.summary.totalFindings} (blocking=${report.summary.blockingFindings})`,
  );
}

async function main() {
  const args = parseArgs(process.argv);
  const apkPath = path.resolve(args.apk || "");
  const outRoot = path.resolve(args.out || path.resolve(process.cwd(), "artifacts/android"));
  const personasPath = path.resolve(args.personas || new URL("../personas.json", import.meta.url).pathname);
  const selectedIds = args.persona ? args.persona.split(",").map((s) => s.trim()).filter(Boolean) : null;

  if (!apkPath || !fs.existsSync(apkPath)) {
    throw new Error(`APK not found at --apk '${apkPath}'`);
  }

  const serial = getAdbSerial();
  console.log(`Connected to cloud Android emulator: ${serial}`);

  // Wait for package manager & boot completion
  adb(serial, ["wait-for-device"], 60000);
  // Suppress unrelated emulator OS ANR/crash dialogs (e.g. Pixel Launcher ANR) & animations
  adb(serial, ["shell", "settings", "put", "global", "hide_error_dialogs", "1"]);
  adb(serial, ["shell", "settings", "put", "secure", "anr_show_background", "0"]);
  adb(serial, ["shell", "wm", "dismiss-keyguard"]);
  adb(serial, ["shell", "am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS"]);
  adb(serial, ["shell", "settings", "put", "global", "window_animation_scale", "0"]);
  adb(serial, ["shell", "settings", "put", "global", "transition_animation_scale", "0"]);
  adb(serial, ["shell", "settings", "put", "global", "animator_duration_scale", "0"]);

  // Install the R8 release APK
  const installRes = adb(serial, ["install", "-r", "-g", apkPath], 60000);
  if (!installRes.ok) {
    throw new Error(`Failed to install APK (${apkPath}): ${installRes.stdout} ${installRes.stderr}`);
  }
  console.log(`Installed APK onto ${serial}: ${path.basename(apkPath)}`);

  const config = JSON.parse(fs.readFileSync(personasPath, "utf8"));
  const personas = selectedIds
    ? config.android.filter((p) => selectedIds.includes(p.id))
    : config.android;

  if (personas.length === 0) {
    throw new Error(`No matching Android personas for filter '${args.persona}'`);
  }

  for (const persona of personas) {
    await runSingleAndroidPersona({ serial, persona, outRoot, apkInstalled: path.basename(apkPath) });
  }
}

main().catch((err) => {
  console.error("FATAL Android persona runner error:", err);
  process.exit(1);
});
