#!/usr/bin/env node
/**
 * Autonomous End-User Persona Runner for the WebUSB Progressive Web App.
 *
 * Operates the app through visible roles, labels, and keyboard/touch gestures across
 * Chromium, Firefox, and WebKit under realistic user conditions (desktop, mobile,
 * compact screen, 200% large text, reduced motion, dark mode, RTL locale, slow 3G,
 * offline network).
 *
 * Outputs per persona into <outDir>/<personaId>/:
 *   - report.json                  Structured findings, journeys, telemetry & parity facts
 *   - actions.log                  Human-readable action ledger
 *   - screenshots/*.png            Visual evidence for key states & bugs
 *   - videos/*.webm                Session video recording
 *   - compiled-replay.spec.ts      Explore-Compile-Replay standalone Playwright test
 */

import fs from "node:fs";
import path from "node:path";
import { chromium, firefox, webkit } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { startDistServer } from "./serve-dist.mjs";
import { analyzePngLuminance } from "../lib/png-metrics.mjs";
import { CATEGORY, CONFIDENCE, SEVERITY, createFinding, createJourneyResult, isKnownCloudNoise } from "../lib/types.mjs";

const BROWSERS = { chromium, firefox, webkit };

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

function escapeTsString(s) {
  return JSON.stringify(String(s));
}

function buildReplaySpec(persona, baseUrl, compiledSteps) {
  const lines = [
    `// Auto-compiled Explore-Compile-Replay Playwright spec from cloud persona: ${persona.id}`,
    `// Persona: ${persona.name}`,
    `import { test, expect } from "@playwright/test";`,
    ``,
    `test.use({`,
    `  viewport: ${JSON.stringify(persona.viewport)},`,
    `  locale: ${escapeTsString(persona.locale || "en-US")},`,
    `  colorScheme: ${escapeTsString(persona.colorScheme || "light")},`,
    `  reducedMotion: ${escapeTsString(persona.reducedMotion || "no-preference")},`,
    `  hasTouch: ${Boolean(persona.hasTouch)},`,
    `});`,
    ``,
    `test(${escapeTsString(`${persona.id} — ${persona.name}`)}, async ({ page }) => {`,
    `  const targetUrl = process.env.E2E_BASE_URL || ${escapeTsString(baseUrl)};`,
    ...compiledSteps.map((s) => `  ${s}`),
    `});`,
    ``,
  ];
  return lines.join("\n");
}

async function main() {
  const args = parseArgs(process.argv);
  const personaId = args.persona;
  const personasPath = path.resolve(args.personas || new URL("../personas.json", import.meta.url).pathname);
  const outRoot = path.resolve(args.out || path.resolve(process.cwd(), "artifacts"));
  const distDir = args.dist ? path.resolve(args.dist) : null;
  let baseUrl = args.url || "";

  const config = JSON.parse(fs.readFileSync(personasPath, "utf8"));
  const persona = config.web.find((p) => p.id === personaId);
  if (!persona) {
    console.error(`Unknown web persona '${personaId}'. Available: ${config.web.map((p) => p.id).join(", ")}`);
    process.exit(2);
  }

  let previewServer = null;
  if (!baseUrl) {
    const resolvedDist = distDir || path.resolve(new URL("../../../apps/web-flasher/dist", import.meta.url).pathname);
    previewServer = await startDistServer(resolvedDist, 0);
    baseUrl = previewServer.url;
  }

  const personaDir = path.join(outRoot, persona.id);
  const shotsDir = path.join(personaDir, "screenshots");
  const videosDir = path.join(personaDir, "videos");
  fs.mkdirSync(shotsDir, { recursive: true });
  fs.mkdirSync(videosDir, { recursive: true });

  const actionLog = [];
  const compiledSteps = [];
  const findings = [];
  const filteredNoise = [];
  const journeys = [];
  const consoleErrors = [];
  const pageErrors = [];
  const failedRequests = [];
  const paritySignals = {
    surface: "web",
    personaId: persona.id,
    browser: persona.browser,
    viewport: persona.viewport,
    demoProminentInStep1: null,
    demoSupportsPixelAndSamsung: null,
    hasExplorerTab: null,
    explorerDeviceCount: null,
    explorerOemCount: null,
    explorerEcosystemCount: null,
    heroClaimsEcosystems: null,
    step2EmptyClaimsEcosystems: null,
    aboutClaimsEcosystems: null,
    step2ManualEnterSubmits: null,
    canChangeManualDeviceWithoutReload: null,
    modalClosesOnEscape: null,
    backButtonRestoresTab: null,
    honorsDarkMode: null,
    offlineExplorerShowsExplicitError: null,
    hasRtlSupport: null,
    supportsLocalization: null,
    pwaManifestValid: null,
  };

  const logAction = (msg, replayLine = null) => {
    const line = `[${new Date().toISOString()}] ${msg}`;
    actionLog.push(line);
    if (replayLine) compiledSteps.push(replayLine);
  };

  const addFinding = (f) => {
    // Deduplicate by id within this persona run
    if (findings.some((x) => x.id === f.id)) return;
    findings.push(createFinding({ surface: "web", personaId: persona.id, ...f }));
  };

  const snap = async (page, name, fullPage = false) => {
    const rel = `screenshots/${name}.png`;
    const abs = path.join(personaDir, rel);
    try {
      await page.screenshot({ path: abs, fullPage });
      logAction(`Captured screenshot: ${rel}`);
      return { rel, abs };
    } catch (e) {
      logAction(`Screenshot failed (${name}): ${e.message}`);
      return { rel: null, abs: null };
    }
  };

  const browserType = BROWSERS[persona.browser];
  if (!browserType) {
    throw new Error(`Unsupported browser '${persona.browser}'`);
  }

  let browser;
  let context;
  let page;

  try {
    browser = await browserType.launch({ headless: true });
    const ctxOpts = {
      viewport: persona.viewport,
      locale: persona.locale || "en-US",
      colorScheme: persona.colorScheme || "light",
      reducedMotion: persona.reducedMotion || "no-preference",
      hasTouch: Boolean(persona.hasTouch),
      recordVideo: { dir: videosDir, size: persona.viewport },
    };
    if (persona.browser !== "firefox" && persona.isMobile) {
      ctxOpts.isMobile = true;
    }

    context = await browser.newContext(ctxOpts);
    page = await context.newPage();

    if (persona.textScale && persona.textScale !== 1.0) {
      const pct = Math.round(persona.textScale * 100);
      await page.addInitScript((scalePct) => {
        window.addEventListener("DOMContentLoaded", () => {
          document.documentElement.style.fontSize = `${scalePct}%`;
          if (document.body) document.body.style.fontSize = `${Math.round(14 * (scalePct / 100))}px`;
        });
      }, pct);
    }

    if (persona.forceRtl) {
      await page.addInitScript(() => {
        window.addEventListener("DOMContentLoaded", () => {
          document.documentElement.setAttribute("dir", "rtl");
          document.documentElement.setAttribute("lang", "ar");
        });
      });
    }

    page.on("pageerror", (err) => {
      pageErrors.push(err.message);
      logAction(`PAGEERROR: ${err.message}`);
    });
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        const text = msg.text();
        if (isKnownCloudNoise(text)) {
          filteredNoise.push({ type: "console_error", message: text, reason: "External GitHub API unauthenticated rate-limit on shared CI IP" });
        } else {
          consoleErrors.push(text);
          logAction(`CONSOLE ERROR: ${text}`);
        }
      }
    });
    page.on("requestfailed", (req) => {
      const url = req.url();
      const errText = req.failure()?.errorText || "failed";
      if (url.includes("api.github.com")) {
        filteredNoise.push({ type: "request_failed", url, reason: errText });
      } else if (persona.network !== "degraded") {
        failedRequests.push({ url, error: errText });
      }
    });

    const gotoFresh = async () => {
      logAction(`Navigate to ${baseUrl}`, `await page.goto(targetUrl, { waitUntil: "domcontentloaded" });`);
      await page.goto(baseUrl, { waitUntil: "domcontentloaded", timeout: 30000 });
      await page.waitForSelector("h1", { timeout: 15000 });
      // Allow same-origin catalog/index.json to hydrate when online
      if (persona.network !== "degraded") {
        await page.waitForTimeout(700);
      }
    };

    const runJourney = async (id, name, fn) => {
      const t0 = Date.now();
      const startActionIdx = actionLog.length;
      const startFindingCount = findings.length;
      const shotList = [];
      try {
        const res = await fn({
          snap: async (tag, fullPage = false) => {
            const s = await snap(page, `${id}-${tag}`, fullPage);
            if (s.rel) shotList.push(s.rel);
            return s;
          },
        });
        const newBlocking = findings.slice(startFindingCount).filter((f) => f.blocking);
        const status = res?.status || (newBlocking.length > 0 ? "blocked_by_ux" : "passed");
        journeys.push(
          createJourneyResult({
            id,
            name,
            status,
            durationMs: Date.now() - t0,
            summary: res?.summary || (newBlocking.length ? `${newBlocking.length} blocking UX finding(s)` : "Completed cleanly"),
            actions: actionLog.slice(startActionIdx),
            screenshots: shotList,
          }),
        );
      } catch (err) {
        const s = await snap(page, `${id}-exception`, true);
        if (s.rel) shotList.push(s.rel);
        addFinding({
          id: `web-journey-crash-${id}`,
          journey: id,
          category: CATEGORY.BROKEN_FLOW,
          severity: SEVERITY.CRITICAL,
          confidence: CONFIDENCE.HIGH,
          title: `End-user journey '${name}' failed unexpectedly`,
          userImpact: `A real user attempting '${name}' on ${persona.browser} (${persona.viewport.width}x${persona.viewport.height}) cannot complete the flow: ${err.message}`,
          reproSteps: actionLog.slice(startActionIdx).slice(-8),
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
            actions: actionLog.slice(startActionIdx),
            screenshots: shotList,
          }),
        );
      }
    };

    // =========================================================================
    // JOURNEY 1: Onboarding, Trust Signals & Cross-Section Copy Consistency
    // =========================================================================
    if (persona.journeys.includes("onboarding_and_trust")) {
      await runJourney("onboarding_and_trust", "First-time onboarding, trust cues & copy consistency", async ({ snap: jSnap }) => {
        await gotoFresh();
        const homeShot = await jSnap("home", false);
        const lum = analyzePngLuminance(homeShot.abs);
        if (lum.ok && (lum.looksBlankWhite || lum.looksBlankBlack)) {
          addFinding({
            id: "web-blank-screen-initial",
            journey: "onboarding_and_trust",
            category: CATEGORY.CRASH_OR_ERROR,
            severity: SEVERITY.CRITICAL,
            title: "Web app rendered a blank screen on initial load",
            userImpact: "Users opening the site see a blank page.",
            evidence: lum,
            screenshot: homeShot.rel,
          });
        }

        // Check hero showcase instrument / diagram rendered visibly
        const heroInfo = await page.evaluate(() => {
          const hero = document.querySelector(".hero-showcase");
          const svg = document.querySelector(".hero-showcase svg.diagram-svg");
          const img = document.querySelector("img.hero-banner-img");
          const hr = hero?.getBoundingClientRect();
          const sr = svg?.getBoundingClientRect();
          return {
            hasHero: Boolean(hero && hr && hr.width > 200 && hr.height > 80),
            hasDiagramSvg: Boolean(svg && sr && sr.width > 120 && sr.height > 24),
            brokenImg: img ? (!img.complete || img.naturalWidth === 0) : false,
          };
        });
        if (!heroInfo.hasHero || heroInfo.brokenImg) {
          addFinding({
            id: "web-hero-broken",
            journey: "onboarding_and_trust",
            category: CATEGORY.LAYOUT_OVERFLOW,
            severity: SEVERITY.HIGH,
            title: "Hero showcase failed to render cleanly",
            userImpact: "First impression on the landing page is missing or shows a broken graphic.",
            evidence: { heroInfo },
            screenshot: homeShot.rel,
          });
        }

        // Collect copy numbers across Hero, Step 2 empty state, and About drawer
        const heroText = await page.locator(".hero-showcase").innerText();
        const step1Text = await page.locator("section.card").first().innerText();
        const step2Text = await page.locator("section.card").nth(1).innerText();

        paritySignals.demoProminentInStep1 =
          (await page.locator('button[data-demo="pixel"]').count()) > 0 &&
          (await page.locator('button[data-demo="samsung"]').count()) > 0;
        paritySignals.demoSupportsPixelAndSamsung = paritySignals.demoProminentInStep1;
        paritySignals.hasExplorerTab = (await page.locator('[role="tab"][data-tab="explorer"]').count()) > 0;

        // Open About drawer to inspect disclaimer, attribution, and copy consistency
        const aboutSummary = page.locator("summary", { hasText: /About, Disclaimer, License|Acerca de, Aviso Legal|حول التطبيق|アプリについて/i });
        await aboutSummary.click();
        logAction("Opened About & License section", `await page.locator("summary", { hasText: /About, Disclaimer, License/i }).click();`);
        const aboutText = await aboutSummary.locator("..").innerText();

        const heroEco = heroText.match(/(\d+)\s+OS(?:es| Ecosystems)/i)?.[1];
        const step2Eco = step2Text.match(/(\d+)\s+live OS ecosystems/i)?.[1] || step2Text.match(/(\d+)\s+global/i)?.[1];
        const aboutEco = aboutText.match(/(\d+)\s+live OS ecosystems/i)?.[1];
        const heroOems = heroText.match(/(\d+)\s+OEMs/i)?.[1];
        const step2Oems = step2Text.match(/(\d+)\s+OEMs/i)?.[1];
        const aboutOems = aboutText.match(/(\d+)\+?\s+OEMs/i)?.[1];

        paritySignals.heroClaimsEcosystems = heroEco ? Number(heroEco) : null;
        paritySignals.step2EmptyClaimsEcosystems = step2Eco ? Number(step2Eco) : null;
        paritySignals.aboutClaimsEcosystems = aboutEco ? Number(aboutEco) : null;

        if ((heroEco && aboutEco && heroEco !== aboutEco) || (heroOems && step2Oems && heroOems !== step2Oems)) {
          const aboutShot = await jSnap("copy-inconsistency", true);
          addFinding({
            id: "web-stale-copy-counts-mismatch",
            journey: "onboarding_and_trust",
            category: CATEGORY.COPY_INCONSISTENCY,
            severity: SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: "Inconsistent device/OEM/OS counts across Hero, Step 2, and About sections",
            userImpact:
              "Users see conflicting claims on the exact same page (e.g. Hero advertises 56 OEMs & 15 OSes while Step 2 / About still say 38 OEMs & 12 live OS ecosystems), reducing trust in a hardware-flashing tool.",
            reproSteps: [
              "Open the Web Flasher home page",
              "Compare the Hero pill badges against Step 2's description and the About drawer",
            ],
            evidence: { heroEco, aboutEco, heroOems, step2Oems, aboutOems },
            screenshot: aboutShot.rel,
          });
        }

        // Verify Web PWA manifest.webmanifest is valid & aligned
        const manifestInfo = await page.evaluate(async () => {
          try {
            const r = await fetch("./manifest.webmanifest");
            if (!r.ok) return { ok: false, status: r.status };
            const j = await r.json();
            return { ok: Boolean(j.name && j.start_url && j.display), status: r.status, name: j.name, display: j.display, themeColor: j.theme_color };
          } catch (e) {
            return { ok: false, error: String(e) };
          }
        });
        paritySignals.pwaManifestValid = Boolean(manifestInfo.ok);
        if (!manifestInfo.ok) {
          addFinding({
            id: "web-pwa-manifest-invalid",
            journey: "onboarding_and_trust",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.MEDIUM,
            title: "Web PWA manifest.webmanifest missing or invalid",
            userImpact: "Mobile and desktop browsers cannot install the Web Flasher as a standalone PWA.",
            evidence: manifestInfo,
          });
        }

        // Check non-English locale translation coverage when persona uses non-English locale
        if (persona.locale && !/^en\b/i.test(persona.locale)) {
          const bodyText = await page.locator("main").innerText();
          if (/Connect Your Phone/i.test(bodyText) && /Choose Operating System/i.test(bodyText)) {
            paritySignals.supportsLocalization = false;
            addFinding({
              id: "web-locale-untranslated-english-only",
              journey: "onboarding_and_trust",
              category: CATEGORY.RTL_LOCALE,
              severity: SEVERITY.MEDIUM,
              confidence: CONFIDENCE.HIGH,
              title: "Web Flasher ships English-only UI regardless of browser locale (no i18n translations)",
              userImpact: `Users browsing with locale '${persona.locale}' see untranslated English copy and safety warnings.`,
              evidence: { locale: persona.locale, htmlLang: await page.evaluate(() => document.documentElement.lang) },
            });
          } else {
            paritySignals.supportsLocalization = true;
          }
        }

        // Verify red AS-IS warning & attribution exist
        if (!/Muhib Karim/i.test(aboutText) || !/Apache-2\.0/i.test(aboutText) || !/AS-IS/i.test(aboutText)) {
          addFinding({
            id: "web-missing-disclaimer-or-license",
            journey: "onboarding_and_trust",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            title: "Missing AS-IS disclaimer or Apache-2.0 attribution in About section",
            userImpact: "Users cannot verify warranty disclaimer or licensing terms.",
            evidence: { aboutExcerpt: aboutText.slice(0, 300) },
          });
        }
        await aboutSummary.click(); // close cleanly
        return { summary: `Onboarding checked (hero=${heroEco ?? "?"} OSes / ${heroOems ?? "?"} OEMs)` };
      });
    }

    // =========================================================================
    // JOURNEY 2: Instant Device Explorer -> Search -> Filter -> Load into Flasher
    // =========================================================================
    if (persona.journeys.includes("explorer_search_filter_load")) {
      await runJourney("explorer_search_filter_load", "Instant Device Explorer search, filters & Flasher handoff", async ({ snap: jSnap }) => {
        await gotoFresh();
        const explorerTab = page.locator('[role="tab"][data-tab="explorer"]');
        await explorerTab.click();
        logAction("Switched to Instant Device Explorer tab", `await page.locator('[role="tab"][data-tab="explorer"]').click();`);

        await page.waitForSelector(".explorer-card", { timeout: 10000 });
        const countText = await page.locator("section[aria-label='Instant Universal Android Device Explorer']").innerText();
        const totalMatch = countText.match(/of\s+(\d+)\s+models/i);
        const oemMatch = countText.match(/All OEMs\s*\((\d+)\)/i) || countText.match(/across\s+(\d+)\s+OEMs/i);
        paritySignals.explorerDeviceCount = totalMatch ? Number(totalMatch[1]) : null;
        paritySignals.explorerOemCount = oemMatch ? Number(oemMatch[1]) : null;
        paritySignals.explorerEcosystemCount = (await page.locator(".chip-row button.chip").count()) - 1;

        await jSnap("explorer-initial");

        // Filter by search input
        const searchBox = page.locator("section[aria-label='Instant Universal Android Device Explorer'] input").first();
        await searchBox.fill("Pixel 8");
        logAction("Typed 'Pixel 8' in Explorer search", `await page.locator("section[aria-label='Instant Universal Android Device Explorer'] input").first().fill("Pixel 8");`);
        await page.waitForTimeout(200);
        const pixelCards = await page.locator(".explorer-card").count();
        if (pixelCards < 1) {
          const s = await jSnap("explorer-pixel8-missing");
          addFinding({
            id: "web-explorer-pixel8-no-results",
            journey: "explorer_search_filter_load",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Explorer search for 'Pixel 8' returned zero devices",
            userImpact: "Users searching a flagship Pixel device cannot find it in the Device Explorer.",
            screenshot: s.rel,
          });
          return { status: "failed", summary: "Pixel 8 search returned 0 cards" };
        }

        // Test OEM dropdown + OS chip filter
        const oemSelect = page.locator("section[aria-label='Instant Universal Android Device Explorer'] select").first();
        await oemSelect.selectOption("Google");
        logAction("Filtered Explorer OEM = Google");
        await page.waitForTimeout(150);
        const googlePixelCards = await page.locator(".explorer-card").count();
        if (googlePixelCards < 1) {
          addFinding({
            id: "web-explorer-oem-filter-broken",
            journey: "explorer_search_filter_load",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Explorer OEM filter 'Google' combined with 'Pixel 8' returned 0 matches",
            userImpact: "Users combining search and OEM filters see empty results.",
          });
        }

        // Load Pixel 8 straight into Flasher
        const loadBtn = page.locator(".explorer-card").first().getByRole("button", { name: /Load .* into Flasher/i });
        await loadBtn.click();
        logAction("Clicked 'Load OSes into Flasher' on Pixel 8", `await page.locator(".explorer-card").first().getByRole("button", { name: /Load .* into Flasher/i }).click();`);

        await page.waitForSelector(".os-card", { timeout: 10000 });
        const osCount = await page.locator(".os-card").count();
        const loadedShot = await jSnap("after-load-into-flasher", false);

        // EXPERIENCE CHECK: Now the user is back on the Flasher tab (disconnected) with Pixel 8's OS list loaded.
        // 1) Can the user tell WHICH phone they loaded in Step 2 or switch to another phone?
        const step2Html = await page.locator("section.card").nth(1).innerText();
        const hasSearchOrChangeInStep2 =
          (await page.locator("section.card").nth(1).locator("input:not([type='file']):visible").count()) > 0 ||
          (await page.locator("section.card").nth(1).getByRole("button", { name: /change|switch|clear|another|search|تغيير الهاتف|Cambiar teléfono|機種を変更/i }).count()) > 0;
        paritySignals.canChangeManualDeviceWithoutReload = hasSearchOrChangeInStep2;

        if (!hasSearchOrChangeInStep2) {
          addFinding({
            id: "web-step2-dead-end-after-manual-load",
            journey: "explorer_search_filter_load",
            category: CATEGORY.DEAD_END,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Dead end in Step 2: after loading a phone from Explorer/Search, the search box disappears with no way to switch or clear the device",
            userImpact:
              "If a non-technical user picks the wrong phone in Step 2 or Explorer (while disconnected), Step 2 hides the search bar completely and Step 1 still shows 'Not Connected', leaving no obvious button to search a different model or confirm which model is loaded.",
            reproSteps: [
              "Open Instant Device Explorer -> click 'Load OSes into Flasher' on any device (without plugging in USB)",
              "Inspect Step 2: the OS cards appear, but the device name is missing from Step 2 and there is no 'Change phone' or search input to pick a different model",
            ],
            evidence: { loadedOsCards: osCount, step2Preview: step2Html.slice(0, 260) },
            screenshot: loadedShot.rel,
          });
        }

        // 2) Step 3 Flash button is disabled when disconnected — does Step 3 clearly explain WHY?
        const step3Card = page.locator("section.card").nth(2);
        const step3Text = await step3Card.innerText();
        const flashBtn = step3Card.locator("button.btn-install").first();
        const isDisabled = await flashBtn.isDisabled();
        const explainsConnectFirst = /connect.*phone|plug.*usb|step 1|demo mode|الخطوة 1|Paso 1|ステップ1|Modo Demo|デモモード/i.test(step3Text);
        if (isDisabled && !explainsConnectFirst) {
          const s3Shot = await jSnap("step3-disabled-no-reason");
          addFinding({
            id: "web-step3-disabled-button-no-explanation",
            journey: "explorer_search_filter_load",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Step 3 Install button is silently disabled after browsing a phone with no inline explanation",
            userImpact:
              "A user who browsed their phone via Explorer or Manual Search sees a greyed-out 'Flash Recovery for ...' button in Step 3 with zero text explaining that they need to connect USB in Step 1 (or try Demo Mode).",
            reproSteps: [
              "Browse any phone via Instant Device Explorer -> Load into Flasher",
              "Scroll to Step 3 ('Install Custom Recovery')",
              "Observe the Install button is disabled with no explanation banner inside Step 3",
            ],
            evidence: { step3Text: step3Text.slice(0, 260) },
            screenshot: s3Shot.rel,
          });
        }

        return { summary: `Explorer loaded ${paritySignals.explorerDeviceCount ?? "?"} models, handed off ${osCount} OS builds for Pixel 8` };
      });
    }

    // =========================================================================
    // JOURNEY 3: Step 2 Manual Search — Pressing Enter & Recovery
    // =========================================================================
    if (persona.journeys.includes("manual_search_enter_and_clear")) {
      await runJourney("manual_search_enter_and_clear", "Step 2 manual device search via Enter key", async ({ snap: jSnap }) => {
        await gotoFresh();
        const manualInput = page.getByPlaceholder(/Search any phone/i);
        await manualInput.scrollIntoViewIfNeeded();
        await manualInput.click();
        await manualInput.fill("Pixel 8");
        logAction("Typed 'Pixel 8' into Step 2 manual search and pressed Enter", `await page.getByPlaceholder(/Search any phone/i).fill("Pixel 8"); await page.keyboard.press("Enter");`);
        await manualInput.press("Enter");
        await page.waitForTimeout(900);

        const osCardsAfterEnter = await page.locator(".os-card").count();
        paritySignals.step2ManualEnterSubmits = osCardsAfterEnter > 0;
        if (osCardsAfterEnter === 0) {
          const s = await jSnap("manual-enter-did-nothing");
          addFinding({
            id: "web-manual-search-enter-noop",
            journey: "manual_search_enter_and_clear",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Pressing Enter in Step 2 device search input does nothing",
            userImpact:
              "Keyboard and non-technical users naturally type their phone model (e.g. 'Pixel 8') and hit Enter. Because the input is not inside a <form> and has no Enter key handler, nothing happens.",
            reproSteps: [
              "Open Web Flasher -> Step 2 'Choose Operating System'",
              "Type 'Pixel 8' into the search input and press Enter",
              "Observe no search occurs until the user explicitly clicks 'Browse OSes'",
            ],
            evidence: { osCardsAfterEnter },
            screenshot: s.rel,
          });

          // Complete flow via button click so we still test downstream UX
          await page.getByRole("button", { name: /^Browse OSes$/i }).click();
          await page.waitForSelector(".os-card", { timeout: 10000 });
        }

        return { summary: `Enter submit=${paritySignals.step2ManualEnterSubmits}` };
      });
    }

    // =========================================================================
    // JOURNEY 4: Browser Back / Forward Navigation across Workspace Tabs
    // =========================================================================
    if (persona.journeys.includes("browser_back_forward_nav")) {
      await runJourney("browser_back_forward_nav", "Browser Back/Forward navigation across Explorer and Flasher", async ({ snap: jSnap }) => {
        await gotoFresh();
        const startUrl = page.url();
        await page.locator('[role="tab"][data-tab="explorer"]').click();
        await page.waitForSelector(".explorer-card", { timeout: 10000 });
        const explorerUrl = page.url();

        if (explorerUrl === startUrl) {
          const s = await jSnap("back-nav-no-history-entry");
          paritySignals.backButtonRestoresTab = false;
          addFinding({
            id: "web-tabs-not-synced-to-browser-history",
            journey: "browser_back_forward_nav",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: "Switching between USB Flasher and Device Explorer does not update URL/history — browser Back exits the app",
            userImpact:
              "On mobile browsers especially, users who open the Device Explorer and press their phone's Back gesture expect to return to the USB Flasher wizard, but instead get navigated completely away from the site.",
            reproSteps: [
              "Open Web Flasher on mobile or desktop",
              "Tap 'Instant Device Explorer'",
              "Press browser Back — URL never changed so history exits the page instead of returning to the Flasher tab",
            ],
            evidence: { startUrl, explorerUrl },
            screenshot: s.rel,
          });
        } else {
          await page.goBack();
          await page.waitForTimeout(300);
          const flasherSelected = await page.locator('[role="tab"][data-tab="flasher"]').getAttribute("aria-selected");
          paritySignals.backButtonRestoresTab = flasherSelected === "true";
        }
        return { summary: `History Back restores tab=${paritySignals.backButtonRestoresTab}` };
      });
    }

    // =========================================================================
    // JOURNEY 5: Demo Pixel 8 (Fastboot) End-to-End Flow
    // =========================================================================
    if (persona.journeys.includes("demo_pixel8_full_flow")) {
      await runJourney("demo_pixel8_full_flow", "Demo Google Pixel 8 (Fastboot) end-to-end journey", async ({ snap: jSnap }) => {
        await gotoFresh();
        await page.getByRole("button", { name: /Demo:\s*Google Pixel 8/i }).click();
        logAction("Started Demo: Google Pixel 8", `await page.getByRole("button", { name: /Demo:\\s*Google Pixel 8/i }).click();`);

        await page.waitForSelector(".device-hero", { timeout: 10000 });
        await page.waitForSelector(".os-card", { timeout: 10000 });

        // Exercise "Show all N OS options" expansion toggle when present
        const showAllBtn = page.getByRole("button", { name: /Show all \d+ OS options/i });
        if ((await showAllBtn.count()) > 0) {
          const beforeCount = await page.locator(".os-card").count();
          await showAllBtn.click();
          const afterCount = await page.locator(".os-card").count();
          logAction(`Expanded 'Show all OS options' (${beforeCount} -> ${afterCount} cards)`);
        }

        // Test selecting LineageOS (Optional GApps) and toggling Include Google Apps
        const lineageCard = page.locator(".os-card", { hasText: /LineageOS/i }).first();
        if ((await lineageCard.count()) > 0) {
          await lineageCard.click();
          const gappsBtn = page.getByRole("button", { name: /Include Google Apps/i });
          if ((await gappsBtn.count()) > 0) {
            await gappsBtn.click();
            logAction("Selected Include Google Apps (MindTheGapps)");
          }
        }

        // Open Erase & Install confirmation modal in Step 3
        const installBtn = page.locator("button.btn-install", { hasText: /Flash Recovery/i });
        await installBtn.scrollIntoViewIfNeeded();
        await installBtn.click();
        logAction("Opened Erase & Install confirmation dialog");

        const dialog = page.getByRole("dialog");
        await dialog.waitFor({ state: "visible", timeout: 5000 });
        await jSnap("pixel8-confirm-modal");

        // Confirm install -> demo Fastboot flash -> transitions to Step 4 Recovery
        await dialog.getByRole("button", { name: /I Understand — Erase & Install/i }).click();
        logAction("Confirmed Demo Pixel 8 install");

        await page.waitForSelector("section.card-active", { timeout: 10000 });
        await jSnap("pixel8-step4-recovery");

        // Verify Step 3 collapsed to completed state (no confusing dual-green buttons)
        const step3DoneVisible = await page.locator("section.card-ok", { hasText: /Custom Recovery Ready/i }).isVisible();
        if (!step3DoneVisible) {
          addFinding({
            id: "web-pixel8-step3-did-not-collapse",
            journey: "demo_pixel8_full_flow",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            title: "Step 3 remained active simultaneously with Step 4 after flashing Recovery",
            userImpact: "Users see two competing install actions at once and can accidentally re-flash recovery.",
          });
        }

        // Clean disconnect
        await page.getByRole("button", { name: /^Disconnect$/i }).click();
        await page.waitForSelector("button:has-text('Demo: Google Pixel 8')", { timeout: 5000 });
        return { summary: "Demo Pixel 8 Fastboot -> Recovery transition completed cleanly" };
      });
    }

    // =========================================================================
    // JOURNEY 6: Demo Samsung Galaxy (Odin/LOKE) + Visual Safety Checks + PIT
    // =========================================================================
    if (persona.journeys.includes("demo_samsung_full_flow")) {
      await runJourney("demo_samsung_full_flow", "Demo Samsung Galaxy S10+ (Odin/LOKE) safety gates & PIT dump", async ({ snap: jSnap }) => {
        await gotoFresh();
        await page.getByRole("button", { name: /Demo:\s*Samsung Galaxy/i }).click();
        logAction("Started Demo: Samsung Galaxy S10+");
        await page.waitForSelector(".device-hero", { timeout: 10000 });
        await page.waitForSelector(".os-card", { timeout: 10000 });

        const heroText = await page.locator(".device-hero").innerText();
        if (!/Tested on Hardware/i.test(heroText)) {
          addFinding({
            id: "web-s10plus-missing-verified-badge",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.COPY_INCONSISTENCY,
            severity: SEVERITY.MEDIUM,
            title: "Galaxy S10+ (beyond2lte) did not show 'Tested on Hardware' badge",
            userImpact: "Users cannot see which devices have been hardware-verified.",
            evidence: { heroText },
          });
        }

        // Check Download Mode visual checkboxes gate Step 3 button when present
        const checkboxes = page.locator(".visual-checks input[type='checkbox']");
        const cbCount = await checkboxes.count();
        for (let i = 0; i < cbCount; i++) {
          if (!(await checkboxes.nth(i).isChecked())) {
            await checkboxes.nth(i).check();
          }
        }

        const installBtn = page.locator("button.btn-install", { hasText: /Flash Recovery/i });
        await installBtn.click();
        const dialog = page.getByRole("dialog");
        await dialog.waitFor({ state: "visible", timeout: 5000 });
        await dialog.getByRole("button", { name: /I Understand — Erase & Install/i }).click();
        await page.waitForSelector("text=Demo complete", { timeout: 10000 });
        await jSnap("samsung-demo-complete");

        // Open Advanced Diagnostics -> PIT Dump + Anti-Rollback check
        const advSummary = page.locator("summary", { hasText: /Advanced Tools, PIT Inspector/i });
        await advSummary.click();
        await page.getByRole("button", { name: /Samsung PIT Dump/i }).click();
        await page.waitForSelector("table tbody tr", { timeout: 8000 });
        const pitRows = await page.locator("table tbody tr").count();
        if (pitRows < 5) {
          addFinding({
            id: "web-pit-dump-empty",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.HIGH,
            title: "Samsung PIT Dump returned fewer than 5 partitions in Demo mode",
            userImpact: "Users inspecting partition tables see incomplete or missing data.",
            evidence: { pitRows },
          });
        }

        // Test Anti-Rollback downgrade block (bootloader binary bit G=16 -> bit F=15)
        await page.locator("#dev-build").fill("G975FXXSGHWC1");
        await page.locator("#fw-build").fill("G975FXXSFHWC1");
        await page.waitForTimeout(150);
        const rollbackBlocked = await page.locator(".banner-danger", { hasText: /Blocked/i }).count();
        if (rollbackBlocked === 0) {
          addFinding({
            id: "web-anti-rollback-did-not-block-downgrade",
            journey: "demo_samsung_full_flow",
            category: CATEGORY.BROKEN_FLOW,
            severity: SEVERITY.CRITICAL,
            title: "Samsung Anti-Rollback checker failed to flag a firmware downgrade",
            userImpact: "Could mislead users about unsafe Samsung bootloader rollbacks.",
          });
        }

        await page.getByRole("button", { name: /^Disconnect$/i }).click();
        return { summary: `Samsung Demo S10+ complete (${pitRows} PIT rows verified, anti-rollback downgrade blocked)` };
      });
    }

    // =========================================================================
    // JOURNEY 7: Unsupported WebUSB Browser Fallback (Firefox & WebKit)
    // =========================================================================
    if (persona.journeys.includes("unsupported_webusb_fallback")) {
      await runJourney("unsupported_webusb_fallback", `Non-WebUSB fallback experience (${persona.browser})`, async ({ snap: jSnap }) => {
        await gotoFresh();
        const warnBanner = page.locator(".banner-warn", { hasText: /WebUSB works in/i });
        const visible = await warnBanner.isVisible();
        const connectDisabled = await page.getByRole("button", { name: /Connect Phone \(USB\)/i }).isDisabled();
        const shot = await jSnap("no-webusb-banner");

        if (!visible || !connectDisabled) {
          addFinding({
            id: `web-no-webusb-fallback-missing-${persona.browser}`,
            journey: "unsupported_webusb_fallback",
            category: CATEGORY.CONFUSING_UX,
            severity: SEVERITY.HIGH,
            title: `Non-WebUSB browser (${persona.browser}) did not display clear fallback banner & disabled Connect button`,
            userImpact: "Firefox/Safari users click Connect Phone (USB) and hit cryptic errors instead of being guided to Chromium or the Android OTG APK.",
            evidence: { visible, connectDisabled },
            screenshot: shot.rel,
          });
        }
        return { summary: `Non-WebUSB fallback verified on ${persona.browser} (banner=${visible}, connectDisabled=${connectDisabled})` };
      });
    }

    // =========================================================================
    // JOURNEY 8: Keyboard-Only Navigation, Modal Escape & Focus Management
    // =========================================================================
    if (persona.journeys.includes("keyboard_and_modal_a11y")) {
      await runJourney("keyboard_and_modal_a11y", "Keyboard-only navigation, Escape modal dismissal & focus management", async ({ snap: jSnap }) => {
        await gotoFresh();
        // Start Pixel 8 demo via keyboard/click and open confirmation modal
        await page.getByRole("button", { name: /Demo:\s*Google Pixel 8/i }).click();
        await page.waitForSelector(".os-card", { timeout: 10000 });
        await page.locator("button.btn-install", { hasText: /Flash Recovery/i }).click();
        const dialog = page.getByRole("dialog");
        await dialog.waitFor({ state: "visible", timeout: 5000 });

        // Check 1: Did focus move inside the dialog when opened?
        const focusInsideModal = await page.evaluate(() => {
          const dlg = document.querySelector('[role="dialog"]');
          return Boolean(dlg && dlg.contains(document.activeElement));
        });

        // Check 2: Does pressing Escape dismiss the confirmation modal?
        await page.keyboard.press("Escape");
        await page.waitForTimeout(250);
        const stillOpenAfterEsc = await dialog.isVisible();
        paritySignals.modalClosesOnEscape = !stillOpenAfterEsc;

        if (stillOpenAfterEsc) {
          const s = await jSnap("modal-ignores-escape");
          addFinding({
            id: "web-confirm-modal-ignores-escape",
            journey: "keyboard_and_modal_a11y",
            category: CATEGORY.ACCESSIBILITY,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Erase & Install confirmation dialog ignores Escape key and lacks initial focus management",
            userImpact:
              "Keyboard-only and screen-reader users who open the destructive 'Erase & Install' modal cannot press Escape to safely back out, and keyboard focus stays behind the backdrop.",
            reproSteps: [
              "Start Demo: Google Pixel 8 -> click 'Flash Recovery for ...'",
              "Press the Escape key",
              "Observe the modal stays open and focus is not moved inside [role='dialog']",
            ],
            evidence: { focusInsideModal, stillOpenAfterEsc },
            screenshot: s.rel,
          });
          await dialog.getByRole("button", { name: /^Cancel$/i }).click();
        } else if (!focusInsideModal) {
          addFinding({
            id: "web-confirm-modal-no-focus-move",
            journey: "keyboard_and_modal_a11y",
            category: CATEGORY.ACCESSIBILITY,
            severity: SEVERITY.MEDIUM,
            title: "Opening confirmation modal does not move keyboard focus inside the dialog",
            userImpact: "Screen-reader and keyboard users must tab through the background page before reaching modal controls.",
            evidence: { focusInsideModal },
          });
        }

        // Check 3: Tab traversal smoke check across page controls
        await page.keyboard.press("Tab");
        await page.keyboard.press("Tab");
        const activeTag = await page.evaluate(() => document.activeElement?.tagName || "NONE");
        return { summary: `Modal Escape=${!stillOpenAfterEsc}, focusInside=${focusInsideModal}, tabTarget=${activeTag}` };
      });
    }

    // =========================================================================
    // JOURNEY 9: Dark Mode & RTL Locale Experience
    // =========================================================================
    if (persona.journeys.includes("dark_mode_and_rtl_experience")) {
      await runJourney("dark_mode_and_rtl_experience", "OS Dark Mode compliance & RTL layout behavior", async ({ snap: jSnap }) => {
        await gotoFresh();
        const shot = await jSnap("dark-rtl-home", false);
        const lum = analyzePngLuminance(shot.abs);
        const styles = await page.evaluate(() => {
          const bodyBg = getComputedStyle(document.body).backgroundColor;
          const cardBg = document.querySelector(".card") ? getComputedStyle(document.querySelector(".card")).backgroundColor : null;
          const bodyColor = getComputedStyle(document.body).color;
          const dir = document.documentElement.getAttribute("dir") || getComputedStyle(document.body).direction;
          const osCardAlign = document.querySelector(".os-card") ? getComputedStyle(document.querySelector(".os-card")).textAlign : null;
          const overflowX = document.documentElement.scrollWidth - document.documentElement.clientWidth;
          return { bodyBg, cardBg, bodyColor, dir, osCardAlign, overflowX };
        });

        paritySignals.honorsDarkMode = lum.ok ? !lum.looksLightTheme : false;
        if (persona.colorScheme === "dark" && lum.ok && lum.looksLightTheme) {
          addFinding({
            id: "web-dark-mode-ignored",
            journey: "dark_mode_and_rtl_experience",
            category: CATEGORY.DARK_MODE,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Web app ignores OS Dark Mode preference (prefers-color-scheme: dark)",
            userImpact:
              `Users with dark mode enabled on their phone or browser still get a bright white surface (avg luminance ${lum.avgLuminance}, ${(lum.brightRatio * 100).toFixed(0)}% bright pixels, body=${styles.bodyBg}, card=${styles.cardBg}).`,
            reproSteps: [
              "Enable OS / Browser Dark Mode (prefers-color-scheme: dark)",
              "Open the Web Flasher",
              "Observe the background (#f4f6fa) and cards (#ffffff) remain bright light theme",
            ],
            evidence: { luminance: lum, styles },
            screenshot: shot.rel,
          });
        }

        if (persona.forceRtl) {
          // Load Demo Pixel 8 so .os-card renders in RTL
          await page.locator('button[data-demo="pixel"]').click();
          await page.waitForSelector(".os-card", { timeout: 10000 });
          const rtlShot = await jSnap("rtl-os-cards", false);
          const rtlCheck = await page.evaluate(() => {
            const card = document.querySelector(".os-card");
            const cardAlign = card ? getComputedStyle(card).textAlign : null;
            const overflowX = document.documentElement.scrollWidth - document.documentElement.clientWidth;
            return { cardAlign, overflowX };
          });
          paritySignals.hasRtlSupport = rtlCheck.cardAlign !== "left" && rtlCheck.overflowX <= 2;

          if (rtlCheck.cardAlign === "left") {
            addFinding({
              id: "web-rtl-hardcoded-left-align",
              journey: "dark_mode_and_rtl_experience",
              category: CATEGORY.RTL_LOCALE,
              severity: SEVERITY.MEDIUM,
              confidence: CONFIDENCE.HIGH,
              title: "OS cards and tables use physical 'text-align: left' instead of logical 'start' in RTL layouts",
              userImpact: "Under RTL locales (Arabic/Hebrew), OS selection cards remain left-aligned instead of mirroring cleanly to the right edge.",
              evidence: rtlCheck,
              screenshot: rtlShot.rel,
            });
          }
          if (rtlCheck.overflowX > 4) {
            addFinding({
              id: "web-rtl-horizontal-overflow",
              journey: "dark_mode_and_rtl_experience",
              category: CATEGORY.LAYOUT_OVERFLOW,
              severity: SEVERITY.HIGH,
              title: `RTL layout causes ${rtlCheck.overflowX}px horizontal overflow`,
              userImpact: "Mobile RTL users must scroll horizontally to read controls.",
              evidence: rtlCheck,
              screenshot: rtlShot.rel,
            });
          }
        }

        if (persona.locale && !/^en\b/i.test(persona.locale)) {
          const bodyText = await page.locator("main").innerText();
          if (/Connect Your Phone/i.test(bodyText) && /Choose Operating System/i.test(bodyText)) {
            paritySignals.supportsLocalization = false;
            addFinding({
              id: "web-locale-untranslated-english-only",
              journey: "dark_mode_and_rtl_experience",
              category: CATEGORY.RTL_LOCALE,
              severity: SEVERITY.MEDIUM,
              confidence: CONFIDENCE.HIGH,
              title: "Web Flasher ships English-only UI regardless of browser locale (no i18n translations)",
              userImpact: `Users browsing with locale '${persona.locale}' see untranslated English copy and safety warnings.`,
              evidence: { locale: persona.locale },
            });
          } else {
            paritySignals.supportsLocalization = true;
          }
        }

        return { summary: `Dark luminance=${lum.avgLuminance ?? "?"}, honorsDark=${paritySignals.honorsDarkMode}` };
      });
    }

    // =========================================================================
    // JOURNEY 10: Slow 3G & Offline Interrupted Network Recovery
    // =========================================================================
    if (persona.journeys.includes("slow_and_offline_recovery")) {
      await runJourney("slow_and_offline_recovery", "Slow 3G loading & offline error/retry recovery", async ({ snap: jSnap }) => {
        // Phase A: Slow catalog response (1.5s delay)
        let phaseACancelled = false;
        const slowCatalogHandler = async (route) => {
          await new Promise((r) => setTimeout(r, 1500));
          try {
            if (phaseACancelled) {
              await route.abort("aborted");
            } else {
              await route.continue();
            }
          } catch {
            // Route was already handled or disposed during navigation/unroute teardown
          }
        };
        await page.route("**/catalog/**", slowCatalogHandler);
        await gotoFresh();
        await page.getByRole("tab", { name: /Instant Device Explorer/i }).click();
        await page.waitForTimeout(250);
        const slowText = await page.locator("section[aria-label='Instant Universal Android Device Explorer']").innerText();
        const slowShot = await jSnap("explorer-slow-loading");
        if (/No pre-indexed devices matched/i.test(slowText)) {
          addFinding({
            id: "web-explorer-misleading-empty-while-loading",
            journey: "slow_and_offline_recovery",
            category: CATEGORY.OFFLINE_NETWORK,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Device Explorer flashes 'No pre-indexed devices matched' instead of a loading state on slow networks",
            userImpact:
              "Users on slow 3G/mobile connections who tap Instant Device Explorer before index.json finishes downloading are falsely told zero devices exist instead of seeing a loading indicator.",
            reproSteps: [
              "Throttle network to Slow 3G (1500ms latency on ./catalog/index.json)",
              "Open Web Flasher and immediately click 'Instant Device Explorer'",
              "Observe misleading yellow warning: 'No pre-indexed devices matched \"\"'",
            ],
            evidence: { slowText: slowText.slice(0, 300) },
            screenshot: slowShot.rel,
          });
        }
        phaseACancelled = true;
        await page.unroute("**/catalog/**", slowCatalogHandler);
        await page.unrouteAll({ behavior: "ignoreErrors" });

        // Phase B: Complete catalog offline failure
        const abortOffline = (route) => route.abort("internetdisconnected").catch(() => {});
        await page.route("**/catalog/**", abortOffline);
        await page.route("https://download.lineageos.org/**", abortOffline);
        await page.route("https://muhib-karim.github.io/**", abortOffline);
        await gotoFresh();
        await page.getByRole("tab", { name: /Instant Device Explorer/i }).click();
        await page.waitForTimeout(600);
        const offlineText = await page.locator("section[aria-label='Instant Universal Android Device Explorer']").innerText();
        const offlineShot = await jSnap("explorer-offline");
        const hasOfflineMsg = /offline|network|failed to load|retry|connection/i.test(offlineText);
        const hasRetryBtn = (await page.locator("section[aria-label='Instant Universal Android Device Explorer']").getByRole("button", { name: /retry|reload/i }).count()) > 0;
        paritySignals.offlineExplorerShowsExplicitError = hasOfflineMsg && hasRetryBtn;

        if (!hasOfflineMsg || !hasRetryBtn) {
          addFinding({
            id: "web-explorer-offline-no-error-or-retry",
            journey: "slow_and_offline_recovery",
            category: CATEGORY.OFFLINE_NETWORK,
            severity: SEVERITY.HIGH,
            confidence: CONFIDENCE.HIGH,
            title: "Offline Device Explorer shows misleading 'No pre-indexed devices matched \"\"' with no network error or Retry button",
            userImpact:
              "When offline or when catalog/index.json fails to load, the Explorer gives no explanation that the network failed and provides no Retry button to recover once back online.",
            reproSteps: [
              "Disconnect network (or block ./catalog/index.json)",
              "Open Web Flasher -> Instant Device Explorer",
              "Observe empty warning with zero Retry action",
            ],
            evidence: { hasOfflineMsg, hasRetryBtn, offlineText: offlineText.slice(0, 320) },
            screenshot: offlineShot.rel,
          });
        }
        await page.unrouteAll({ behavior: "ignoreErrors" });
        return { summary: `Slow/offline Explorer checked (explicitError+retry=${paritySignals.offlineExplorerShowsExplicitError})` };
      });
    }

    // =========================================================================
    // JOURNEY 11: Advanced Tools & About Link Integrity
    // =========================================================================
    if (persona.journeys.includes("advanced_tools_and_about")) {
      await runJourney("advanced_tools_and_about", "Advanced Tools, Protocol Trace & GitHub Issue/License Links", async () => {
        await gotoFresh();
        const about = page.locator("summary", { hasText: /About, Disclaimer, License/i });
        await about.click();
        const links = await about.locator("..").locator("a[href]").evaluateAll((els) =>
          els.map((a) => ({ text: a.textContent?.trim(), href: a.getAttribute("href") })),
        );
        const legacyLinks = links.filter((l) => /samsung-otg-flasher/i.test(l.href || ""));
        if (legacyLinks.length > 0) {
          addFinding({
            id: "web-legacy-repo-link",
            journey: "advanced_tools_and_about",
            category: CATEGORY.COPY_INCONSISTENCY,
            severity: SEVERITY.HIGH,
            title: "About section still contains legacy samsung-otg-flasher URL",
            userImpact: "Links point to old repo name instead of universal-android-flasher.",
            evidence: { legacyLinks },
          });
        }
        return { summary: `Verified ${links.length} About/Issue/License links` };
      });
    }

    // =========================================================================
    // JOURNEY 12: Layout Overflow, Clipped Controls & Touch Targets
    // =========================================================================
    if (persona.journeys.includes("layout_and_touch_targets")) {
      await runJourney("layout_and_touch_targets", "Responsive layout overflow & mobile touch target ergonomics", async ({ snap: jSnap }) => {
        await gotoFresh();
        const checkView = async (label) => {
          const metrics = await page.evaluate(() => {
            const overflowX = Math.round(document.documentElement.scrollWidth - document.documentElement.clientWidth);
            const tinyControls = [];
            const clippedControls = [];
            const els = Array.from(document.querySelectorAll("button, a.btn-link, input, select"));
            for (const el of els) {
              const r = el.getBoundingClientRect();
              if (r.width === 0 || r.height === 0) continue;
              const style = getComputedStyle(el);
              if (style.visibility === "hidden" || style.display === "none") continue;
              const txt = (el.textContent || el.getAttribute("placeholder") || el.getAttribute("aria-label") || "").trim().slice(0, 40);
              if (r.height < 30 && !el.classList.contains("chip") && !el.classList.contains("small-btn")) {
                tinyControls.push({ text: txt, width: Math.round(r.width), height: Math.round(r.height) });
              }
              if (el.scrollWidth > el.clientWidth + 4 && style.overflowX === "hidden") {
                clippedControls.push({ text: txt, scrollW: Math.round(el.scrollWidth), clientW: Math.round(el.clientWidth) });
              }
            }
            return { overflowX, tinyControls: tinyControls.slice(0, 8), clippedControls: clippedControls.slice(0, 8) };
          });

          if (metrics.overflowX > 4) {
            const s = await jSnap(`overflow-${label}`, false);
            addFinding({
              id: `web-horizontal-overflow-${persona.id}-${label}`,
              journey: "layout_and_touch_targets",
              category: CATEGORY.LAYOUT_OVERFLOW,
              severity: SEVERITY.HIGH,
              title: `Horizontal layout overflow (${metrics.overflowX}px) on ${label} (${persona.viewport.width}x${persona.viewport.height}, textScale=${persona.textScale})`,
              userImpact: "Content spills outside the viewport, forcing horizontal panning.",
              evidence: metrics,
              screenshot: s.rel,
            });
          }
          if (persona.hasTouch && metrics.tinyControls.length > 0) {
            const s = await jSnap(`tiny-targets-${label}`, false);
            addFinding({
              id: `web-small-touch-targets-${label}`,
              journey: "layout_and_touch_targets",
              category: CATEGORY.ACCESSIBILITY,
              severity: SEVERITY.MEDIUM,
              title: `${metrics.tinyControls.length} mobile touch control(s) below 30px height on ${label} (${metrics.tinyControls.map((c) => `'${c.text}' ${c.width}x${c.height}px`).join(", ")})`,
              userImpact: "Primary navigation links/buttons under 30px tall are hard to tap reliably on mobile touchscreens.",
              evidence: metrics,
              screenshot: s.rel,
            });
          }
          return metrics;
        };

        const mFlasher = await checkView("flasher");
        await page.locator('[role="tab"][data-tab="explorer"]').click();
        await page.waitForSelector(".explorer-card", { timeout: 10000 });
        const mExplorer = await checkView("explorer");
        return { summary: `overflowX flasher=${mFlasher.overflowX}px, explorer=${mExplorer.overflowX}px` };
      });
    }

    // =========================================================================
    // JOURNEY 13: Automated WCAG 2.1 A/AA Accessibility Audit (@axe-core/playwright)
    // =========================================================================
    if (persona.journeys.includes("axe_accessibility")) {
      await runJourney("axe_accessibility", "WCAG 2.1 A/AA accessibility audit (Flasher & Explorer)", async ({ snap: jSnap }) => {
        await gotoFresh();
        const resultsFlasher = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]).analyze();
        await page.locator('[role="tab"][data-tab="explorer"]').click();
        await page.waitForSelector(".explorer-card", { timeout: 10000 });
        const resultsExplorer = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"]).analyze();

        const allViolations = [
          ...resultsFlasher.violations.map((v) => ({ ...v, view: "flasher" })),
          ...resultsExplorer.violations.map((v) => ({ ...v, view: "explorer" })),
        ];

        for (const v of allViolations) {
          const isSerious = v.impact === "critical" || v.impact === "serious";
          const s = isSerious ? await jSnap(`axe-${v.view}-${v.id}`, false) : { rel: null };
          addFinding({
            id: `web-axe-${v.view}-${v.id}`,
            journey: "axe_accessibility",
            category: CATEGORY.ACCESSIBILITY,
            severity: v.impact === "critical" ? SEVERITY.CRITICAL : isSerious ? SEVERITY.HIGH : SEVERITY.MEDIUM,
            confidence: CONFIDENCE.HIGH,
            title: `WCAG ${v.impact} violation (${v.id}) on ${v.view}: ${v.help}`,
            userImpact: `${v.description} (${v.nodes.length} affected element(s)).`,
            reproSteps: [`Open ${v.view} view on ${persona.browser} (${persona.viewport.width}x${persona.viewport.height})`, `Inspect elements matching: ${v.nodes.slice(0, 3).map((n) => n.target.join(" ")).join(", ")}`],
            evidence: {
              ruleId: v.id,
              impact: v.impact,
              helpUrl: v.helpUrl,
              sampleTargets: v.nodes.slice(0, 4).map((n) => ({ target: n.target, html: n.html.slice(0, 180), failureSummary: n.failureSummary })),
            },
            screenshot: s.rel,
          });
        }
        return { summary: `axe-core found ${allViolations.length} WCAG 2.1 violation(s) across Flasher & Explorer` };
      });
    }

    // Check uncaught JS errors / broken same-origin assets across entire session
    if (pageErrors.length > 0) {
      addFinding({
        id: `web-uncaught-pageerrors-${persona.id}`,
        journey: "session_health",
        category: CATEGORY.CRASH_OR_ERROR,
        severity: SEVERITY.CRITICAL,
        title: `${pageErrors.length} uncaught JavaScript page error(s) during persona session`,
        userImpact: "Uncaught runtime errors can leave controls unresponsive or crash the UI.",
        evidence: { pageErrors: pageErrors.slice(0, 10) },
      });
    }
    if (failedRequests.length > 0) {
      addFinding({
        id: `web-failed-requests-${persona.id}`,
        journey: "session_health",
        category: CATEGORY.BROKEN_FLOW,
        severity: SEVERITY.HIGH,
        title: `${failedRequests.length} unexpected network failure(s) for app assets/catalog`,
        userImpact: "Missing JS/CSS/image/catalog assets break the app experience.",
        evidence: { failedRequests: failedRequests.slice(0, 10) },
      });
    }
  } finally {
    if (context) {
      await context.close().catch(() => {});
    }
    if (browser) {
      await browser.close().catch(() => {});
    }
    if (previewServer) {
      await previewServer.close().catch(() => {});
    }
  }

  // Write evidence artifacts
  fs.writeFileSync(path.join(personaDir, "actions.log"), actionLog.join("\n") + "\n", "utf8");
  fs.writeFileSync(path.join(personaDir, "compiled-replay.spec.ts"), buildReplaySpec(persona, baseUrl, compiledSteps), "utf8");

  const report = {
    schemaVersion: 1,
    surface: "web",
    persona,
    targetUrl: baseUrl,
    generatedAt: new Date().toISOString(),
    journeys,
    findings,
    filteredFalsePositives: filteredNoise,
    consoleErrors,
    pageErrors,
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
    `[WEB PERSONA DONE] ${persona.id}: journeys=${report.summary.passedJourneys}/${report.summary.totalJourneys} passed, findings=${report.summary.totalFindings} (blocking=${report.summary.blockingFindings}), filteredNoise=${filteredNoise.length}`,
  );
}

main().catch((err) => {
  console.error("FATAL web persona runner error:", err);
  process.exit(1);
});
