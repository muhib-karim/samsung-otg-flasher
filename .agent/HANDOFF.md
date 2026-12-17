# Universal Android Flasher — Session Handoff

> **Repo:** `muhib-karim/universal-android-flasher` (`main` branch, local path `/root/workspace/universal-android-flasher`)
> **Live Site:** https://muhib-karim.github.io/universal-android-flasher/
> **Latest Release:** `v2.1.0` (Apache-2.0 · mandatory attribution to **Muhib Karim**; `LICENSE` & `NOTICE` preserved)
> **Handoff Base Commit:** `9c1245f` (before this handoff commit)

---

## 1. Project Goal

Open-source **Phone-to-Phone USB OTG (Android APK)** and **Browser WebUSB PWA** Android OS installer supporting:
- **Samsung Odin / LOKE v3** (handshake, PIT dump, anti-rollback binary-bit check, controlled `RECOVERY` write, button-hold Recovery reboot)
- **Multi-Partition Sparse Fastboot** (Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi, Sony, etc.)
- **Recovery ADB Sideload** + **2-stage MindTheGapps** installation (with zero-RAM OPFS streaming on Web)
- **Sharded Universal Edge Catalog** (`638+` phones, `56` OEMs, `2,722+` builds across `15` live OS ecosystems + Project Treble AOSP GSI)
- **Autonomous Cloud-Only End-User Agent QA Layer** running across Web (Playwright Chromium/Firefox/WebKit + `@axe-core/playwright`), Android KVM Emulator (`callstack/agent-device` + `mobile-dev-inc/maestro`), and the Edge Catalog API.

---

## 2. Architecture & Key Directories

| Path | Purpose |
| --- | --- |
| `android/` | Multi-module Kotlin/Gradle Android project (`compileSdk 35`, `minSdk 26`, AGP 8.7, Jetpack Compose Material 3, R8-minified signed Release APK). Application ID intentionally kept as `dev.muhibkarim.samsungotg.app` for seamless 1-tap in-place APK upgrades. |
| `android/app/` | Main Compose UI (`ui/MainActivity.kt`, `ui/FlasherWizardUi.kt`), `OtgSessionService`, Shizuku Auto-USB host switcher, `InAppUpdater`, `ArtifactDownloader`, localized `res/values{,-ar,-es,-ja}/strings.xml`, `res/values-night/themes.xml`, `res/xml/locales_config.xml`. |
| `android/loke-protocol/` | Kotlin Odin/LOKE v3 wire codec, PIT parser, TAR inspection, anti-rollback validator (shared golden fixtures with TS). |
| `android/mode-switcher/` | Kotlin USB classifier, ADB inspector/reboot/sideload, Fastboot client, Samsung AT reboot command. |
| `android/os-catalog/` | Kotlin Sharded Edge Catalog & 15-ecosystem live catalog parser (`OsCatalog.kt`), `DeviceRegistry`, 9-gate `PreFlightSafetyEngine`, `AppUpdateChecker`. |
| `packages/loke-protocol-ts/` | TypeScript `@universal-android-flasher/loke-protocol` (Odin/LOKE, PIT, TAR, anti-rollback + optional WASM accelerator bridge). |
| `packages/mode-switcher-ts/` | TypeScript `@universal-android-flasher/mode-switcher` (ADB, Fastboot, CDC-ACM AT). |
| `packages/os-catalog-ts/` | TypeScript `@universal-android-flasher/os-catalog` (Edge Catalog index/shard fetcher, MindTheGapps, safety engine). |
| `apps/web-flasher/` | React 19 + Vite 6 WebUSB PWA (`src/App.tsx`, `src/styles.css`, `src/i18n.ts`, `src/usb/{webusb,demo,opfs,rsa}.ts`, `public/manifest.webmanifest`, `public/catalog/{index.json,shards/*.json}`). |
| `rust/flasher-fast/` | Fat-LTO Rust/WASM & C-ABI accelerator (Odin/LOKE, PIT, TAR, LZ4, Android Sparse, Fastboot, ADB, CRC32/MD5/SHA-256) with 100%-parity pure-JS fallback. |
| `scripts/` | `build-catalog-index.py` (daily Edge Catalog compiler), `bench-flasher-fast.mjs`. |
| `tests/e2e-agents/` | Isolated cloud-only autonomous end-user QA suite (not part of root npm workspaces): `personas.json`, `web/run-web-persona.mjs`, `web/serve-dist.mjs`, `web/web-catalog-api-audit.mjs`, `android/run-android-persona.mjs`, `android/run-maestro-flow.mjs`, `android/maestro/first-time-user-journey.yaml`, `android/run-all-android-cloud.sh`, `lib/{triage-and-parity,types,png-metrics,llm-judge}.mjs`. |
| `.github/workflows/` | `ci.yml` (existing protocol V&V + Web + APK), `pages.yml` (GitHub Pages deploy), `release.yml` (signed APK release on `v*` tags), `sync-catalog.yml` (daily 04:00 UTC catalog refresh), `e2e-user-agents.yml` (additive Cloud End-User Agent QA + PR comments + daily 05:30 UTC schedule). |
| `spec/` & `tasks/plan.md` | Protocol/app specs, golden byte fixtures (`spec/fixtures/loke-golden.json`), and historical V1 implementation plan (`tasks/plan.md` — note product has since evolved to v2.1.0 with controlled Recovery flashing, Fastboot, ADB Sideload, and 15 OS ecosystems). |

---

## 3. What Is Done & Cloud-Verified (`9c1245f`)

### Verified Cloud Runs on `9c1245f`
- **CI — Protocol V&V, WebUSB Build & Android APK:** **PASSED** (`50123896220`)
  - Kotlin Protocol Tests & Signed R8 Release Android OTG APK: **PASSED**
  - TypeScript Protocol, Mode-Switcher & WebUSB PWA (build + typecheck + 27 Vitest tests): **PASSED**
- **Deploy WebUSB PWA to GitHub Pages:** **PASSED** (`50123896040`) — live at https://muhib-karim.github.io/universal-android-flasher/
- **Cloud End-User Agent QA (`50123896263`):**
  - **Web Surface (ALL 7/7 personas · 27/27 journeys): 100% GREEN (`0` blocking bugs, `0` medium findings!)**
    - `web-desktop-first-timer-chromium` (`7/7`, 0 findings)
    - `web-mobile-touch-chromium` (`6/6`, 0 findings)
    - `web-a11y-keyboard-large-text` (`4/4`, 0 findings — Escape/focus-trap modal + WCAG 2.1 A/AA `axe-core` clean)
    - `web-dark-rtl-arabic` (`3/3`, 0 findings — dark mode + logical RTL + Arabic i18n verified)
    - `web-firefox-no-webusb` (`3/3`, 0 findings)
    - `web-mobile-webkit-compact` (`3/3`, 0 findings — touch targets >= 36px verified)
    - `web-offline-and-slow-network` (`1/1`, 0 findings — loading state + offline error & Retry verified)
  - **Edge Catalog API Contract Audit (`2/2` journeys): 100% GREEN (`0` findings)** — 638 devices / 56 OEMs / 2,722 builds / 15 ecosystems across 26 shards valid on build bundle & live Pages CDN.
  - **Android Surface — Verified Passing Personas:**
    - `android-dark-mode`: **PASSED (`1/1`, 0 findings)** — Hardware Obsidian Dark Mode luminance dropped from `0.945` -> **`0.194`** (`brightRatio: 0.166`).
    - `android-large-text-a11y`: **PASSED (`1/1`, 0 findings)** — `1.75x` font scale (`clipped=0, truncated=0, tinyTargets=0`).
    - `android-rtl-arabic`: **PASSED (`1/1`, 0 findings)** — real per-app Arabic localization (`res/values-ar/strings.xml`) + RTL mirroring verified (`offscreen=0`, `supportsLocalization=true`).

### All 23 "Fix All" Product Changes Implemented & Committed (`ee24b16` + `9c1245f`)
- **WebUSB PWA (`apps/web-flasher/src/{App.tsx,styles.css,i18n.ts}`):**
  1. Step 2 device bar + **Change Phone** escape hatch & Explorer shortcut (fixes dead end).
  2. `<form>` submit on Step 2 manual search & Motorola/Sony OEM unlock key (Enter submits).
  3. Step 3 inline guidance banner + quick `Go to Step 1` / `Try Demo Mode` buttons when disconnected.
  4. `Erase & Install` modal: `Escape` dismissal, backdrop click dismiss, initial focus on Cancel, `Tab`/`Shift+Tab` focus trap, focus restoration on close.
  5. Device Explorer & Step 2 explicit loading state (`edgeLoading`) and offline network error + **Retry** button (`edgeError`, `catalogError`).
  6. Browser history sync (`#flasher` / `#explorer` via `pushState` + `popstate`/`hashchange`) so Back returns from Explorer to Flasher.
  7. CSS logical properties (`text-align: start`, `margin-inline-start`, `inset-inline-end`) for RTL.
  8. Mobile touch target `min-height: 36px` on `.topbar` and primary buttons.
  9. Dynamic catalog counts across Hero, Step 2, and About (`638+` devices / `56` OEMs / `15` live OS ecosystems).
  10. Zero-dependency i18n (`src/i18n.ts`) supporting `en`, `ar` (auto-RTL), `es`, `ja`.
- **Native Android OTG App (`android/app/` + `android/os-catalog/`):**
  1. Full System Dark Mode (`isSystemInDarkTheme()` + Hardware Obsidian `DarkPalette` matching Web `#0B0C0E`/`#131519`, dark system bars, `values-night/themes.xml`).
  2. Native filterable **Device Explorer** tab (search + horizontal OEM & OS ecosystem `FilterChip`s + `Load N OSes into Flasher`, loading state, offline error + Retry) backed by enhanced `GlobalDeviceIndexEntry` & `EdgeIndexStats` in `OsCatalog.kt`.
  3. Step 1 **Demo: Google Pixel 8** (Fastboot) & **Demo: Samsung Galaxy** (Odin) buttons + **Exit Demo** button (retaining Advanced Tools `Demo` button for Maestro compatibility).
  4. Step 2 **Change Phone** button + IME `ImeAction.Search` / `KeyboardActions` / `onPreviewKeyEvent(Key.Enter)`.
  5. `ConnectivityManager` offline detection + explicit offline/network error `StatusBox` + **Retry** button in Step 2 & Device Explorer.
  6. Up-to-date catalog counts (`638+` / `56` OEMs / `15` live OS ecosystems) everywhere.
  7. 2x2 About link button grid for `1.75x` font scale.
  8. Per-app localization resources (`values{,-ar,-es,-ja}/strings.xml` + `xml/locales_config.xml` + `android:localeConfig`).

---

## 4. What Remains (Open "Fix All" Items)

### Primary Blocker to Green Cloud QA Gate (1 Root Cause — Emulator OS ANR Dialog)
On cloud run `50123896263`, **4 Android personas + Maestro failed due to an Android Emulator OS ANR popup covering the screen**:
- Artifact evidence (`e2e-evidence-android-api-34`, ID `17150480259`, `android-first-timer-light/snapshot-home.json`):
  ```
  SNAPSHOT LABELS: ['6:21', 'Android System notification:', 'Wifi signal full.', 'Phone signal full.',
                    'Battery charging, 100 percent.', "Pixel Launcher isn't responding", 'Close app', 'Wait']
  ```
- Because `"Pixel Launcher isn't responding"` sat on top of the screen, `agent-device` and Maestro could not see our app (`dev.muhibkarim.samsungotg.app`) during:
  - `android-first-timer-light` (0/4 — missed Step 1 Demo buttons, Device Explorer tab, About, Step 2 IME Enter & Change Phone, Demo S10+)
  - `android-offline-landscape` (0/1 — missed Step 2 offline error + Retry)
  - `android-permissions-denied` (0/1)
  - `android-maestro-journey` (0/1 — `"Universal Android Flasher" is visible` timed out)
- **Important:** `android-first-timer-light/logcat.txt` had **0 crashes** in `dev.muhibkarim.samsungotg.app`; it was strictly Pixel Launcher ANR on the cloud emulator!
- **Exact Fix Recipe for Next Thread:**
  1. In `tests/e2e-agents/android/run-android-persona.mjs`:
     - Right after `adb wait-for-device` in `main()`: suppress background ANR dialogs (`adb shell settings put secure anr_show_background 0`) and close system dialogs (`adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS`).
     - Add a `dismissSystemAnrDialogs(driver, serial)` helper called right after `openApp()` (and before Maestro in `run-all-android-cloud.sh` / `run-maestro-flow.mjs`): inspect snapshot/uiautomator for `/isn't responding|Close app|Wait/i`; if present, tap `Close app` (or `Wait`), sleep 800ms, and re-bring `dev.muhibkarim.samsungotg.app/.ui.MainActivity` to front (`am start -W -n ...`) up to 3 retries until our app window is actually foreground!
     - Double-check `android-dark-mode`, `android-large-text-a11y`, and `android-rtl-arabic` also assert our app is in the foreground (not hidden behind any OS dialog) before evaluating luminance/RTL!
  2. Push to `main`, wait for `Cloud End-User Agent QA` (`e2e-user-agents.yml`), and inspect the triaged report to verify:
     - ALL 15/15 cloud personas (`7` Web + `6` Android `agent-device` + `1` Maestro + `1` Catalog API) pass with **`0` blocking bugs** and **`0` medium findings** (and `passedGate=true`, exit code `0`!).
  3. If any genuine Android UI regression shows up once Pixel Launcher ANR is cleared (e.g. Step 2 IME Enter, offline banner visibility in landscape, or Maestro `Demo` button matching `Demo: Google Pixel 8` vs `Demo` in Advanced Tools), fix it and re-verify in cloud CI.
  4. Optional follow-up (only if user requests): trigger `workflow_dispatch` with `full_matrix=true` (tests Spanish/Japanese Web personas + API 33 & 34) and/or bump & tag `v2.2.0` release APK.

---

## 5. Exact Build & Test Commands (Cloud-Only!)

> **CRITICAL ENVIRONMENT CONSTRAINT — DO NOT VIOLATE:**
> - **Host environment:** Android phone proot Linux (`danger-full-access`, ARM64, no `gh` CLI).
> - **NEVER run Gradle, Android builds, npm builds/tests, Playwright browsers, or emulators locally in this sandbox!**
> - **All builds & tests MUST run in cloud CI (GitHub Actions) or Google Colab (`colab` CLI — auto-stop sessions when done).**
> - Local commands are strictly for reading/editing files, git operations, and querying GitHub API.

### Triggering & Monitoring Cloud CI (GitHub Actions)
- **Push to `main`** automatically runs all 3 workflows:
  1. `CI — Protocol V&V, WebUSB Build & Android APK` (`.github/workflows/ci.yml`)
  2. `Deploy WebUSB PWA to GitHub Pages` (`.github/workflows/pages.yml`)
  3. `Cloud End-User Agent QA (Web + Android Emulator + Catalog)` (`.github/workflows/e2e-user-agents.yml`, ~7–9 min)
- **Commands executed inside GitHub Actions (`ubuntu-latest`):**
  - TS/Web: `npm ci && npm run build && npm run typecheck && npm run test`
  - Android: `cd android && ./gradlew test assembleRelease`
  - Web E2E persona: `cd tests/e2e-agents && node web/run-web-persona.mjs --persona <id> --dist ../../apps/web-flasher/dist --out artifacts/web`
  - Catalog audit: `cd tests/e2e-agents && node web/web-catalog-api-audit.mjs --dist ../../apps/web-flasher/dist --live-url https://muhib-karim.github.io/universal-android-flasher/catalog --out artifacts/catalog-api`
  - Android E2E (KVM Emulator): `ANDROID_API_LEVEL=34 bash tests/e2e-agents/android/run-all-android-cloud.sh /tmp/e2e-apk/app-release.apk tests/e2e-agents/artifacts/android-api-34`
  - Triage Gate: `node tests/e2e-agents/lib/triage-and-parity.mjs --input collected-evidence --out triaged-output`
- **Colab Verification (if fast TS/lockfile work is needed outside Actions):** use `colab` CLI (see `colab-operator` skill) and always terminate the Colab session afterward.

### Querying GitHub Actions Logs & Artifacts Without `gh` CLI
`gh` is not installed. Use Python `urllib` with `git credential fill` and a **no-auth redirect handler** (Azure Blob Storage rejects forwarded GitHub `Authorization` headers with HTTP 401!):
```python
import urllib.request, subprocess
cred = subprocess.check_output(["git", "credential", "fill"], input="protocol=https\nhost=github.com\n\n", text=True)
tok = dict(l.split("=", 1) for l in cred.strip().splitlines() if "=" in l).get("password", "")
class NoAuthRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        r = super().redirect_request(req, fp, code, msg, headers, newurl)
        if r: r.remove_header("Authorization")
        return r
opener = urllib.request.build_opener(NoAuthRedirect)
```

---

## 6. Key Gotchas & CI Constraints

1. **No LLM API keys in GitHub Secrets:** Only 4 secrets exist (`ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`). `tests/e2e-agents/lib/llm-judge.mjs` gracefully skips with `skipped_missing_credential` until a BYOK key (`OPENAI_API_KEY`, `GEMINI_API_KEY`, `ANTHROPIC_API_KEY`, or `OPENROUTER_API_KEY`) is added.
2. **Physical USB-C OTG Hardware Boundary:** Hosted runners cannot physically wire two phones over USB-C; hardware OTG flashing stays verified via golden protocol V&V + real Galaxy S10+ / S23 Ultra testing.
3. **TypeScript `noUncheckedIndexedAccess: true`:** Always guard indexed array accesses (`const x = arr[0]; if (!x) return;`) in `apps/web-flasher/` and `packages/*-ts/`.
4. **Maestro Flow Selector Care:** `tests/e2e-agents/android/maestro/first-time-user-journey.yaml` scrolls down to `"Advanced Tools & Logs.*"` and taps `"Demo"`. Note that Step 1 now also has `"Demo: Google Pixel 8"` and `"Demo: Samsung Galaxy"` — Maestro uses regex matching by default, so `"Demo"` may match the exact/partial string cleanly or check if Maestro needs `^Demo$` or tapping Step 1's `"Demo: Samsung Galaxy"` once Pixel Launcher ANR is dismissed.
5. **Emulator `reactivecircus/android-emulator-runner@v2`:** Keep `script:` as a single-line command (`bash tests/e2e-agents/android/run-all-android-cloud.sh ...`); multi-line `script:` blocks fail to parse cleanly in that action.
6. **GitHub Actions Runner Shared-IP Rate Limits:** Unauthenticated `api.github.com` release-count fetches can return `403`/`429` on CI runners — already filtered in `tests/e2e-agents/lib/types.mjs` (`isKnownCloudNoise`).
7. **Daily Catalog Sync Commits:** `.github/workflows/sync-catalog.yml` commits `[skip ci]` refreshes to `apps/web-flasher/public/catalog/` daily at 04:00 UTC — always `git pull --rebase` if a push is rejected due to a scheduled catalog refresh.

---

## 7. Recent Commits (`main`)

| Commit | Summary |
| --- | --- |
| `9c1245f` | `fix(web): guard focus-trap endpoints for TS noUncheckedIndexedAccess` |
| `ee24b16` | `fix(web,android): resolve all 12 blocking UX/parity bugs & 11 experience findings from cloud QA` |
| `4aa34bc` | `feat(e2e): add mobile-dev-inc/maestro Android flow, POST_NOTIFICATIONS denial, PWA manifest & i18n checks` |
| `4be9543` | `fix(e2e): safe keyboard dismissal, reliable scrollTop & expanded large-font scroll budget in Android agent` |
| `40d00b5` | `fix(e2e): single-line emulator runner script, exact shard schema, Samsung binary bit check & Step 2 dead-end detection` |
| `d8300e9` | `ci(e2e): add cloud-only autonomous end-user agent QA layer (Web + Android Emulator + Catalog)` |
| `920aca0` | `chore(catalog): refresh Universal Edge Catalog index [skip ci]` |
| `492726e` | `design: overhaul web flasher with matte hardware obsidian instrument aesthetic` |
| `d932965` | `docs(pages): add download counters, badges, and Buy Me a Coffee to web flasher` |
