# Universal Android Flasher — Session Handoff

> **Milestone Status:** **MILESTONE COMPLETE (`0` open items)**
> **Repo:** `muhib-karim/universal-android-flasher` (`main` branch, local path `/root/workspace/universal-android-flasher`)
> **Live Site:** https://muhib-karim.github.io/universal-android-flasher/
> **Latest Release:** `v2.2.2` (`versionCode = 31`, Apache-2.0 · mandatory attribution to **Muhib Karim**; `LICENSE` & `NOTICE` preserved) — https://github.com/muhib-karim/universal-android-flasher/releases/tag/v2.2.2
> **Latest Verified Commit:** `67fdbfc` (tagged `v2.2.2`) — **ALL 5 WORKFLOWS + FULL 24-PERSONA SCHEDULED MATRIX + 15-PERSONA PUSH QA + CI + PAGES + SIGNED RELEASE 100% GREEN (`24/24` personas, `57/57` journeys, `0` blocking bugs, `0` medium findings, `passedGate=true`, `apksigner` cert `59e9f6f966cb024564f2ac25341afafc5bd7139c954d1f8d0e3b16335c3f2e77`)**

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
| `spec/` & `tasks/plan.md` | Protocol/app specs, golden byte fixtures (`spec/fixtures/loke-golden.json`), and historical V1 implementation plan (`tasks/plan.md` — all V1 tasks checked complete; product has evolved to `v2.2.2` with controlled Recovery flashing, Fastboot, ADB Sideload, and 15 OS ecosystems). |

---

## 3. What Is Done & Cloud-Verified (`67fdbfc` / `v2.2.2`)

### Verified Cloud Runs on `67fdbfc` (`v2.2.2`)
- **CI — Protocol V&V, WebUSB Build & Android APK:** **PASSED** (`50153262511`)
  - Kotlin Protocol Tests & Signed R8 Release Android OTG APK (`apksigner verify --print-certs` confirmed `59e9f6f966cb024564f2ac25341afafc5bd7139c954d1f8d0e3b16335c3f2e77`): **PASSED**
  - TypeScript Protocol, Mode-Switcher & WebUSB PWA (build + typecheck + Vitest): **PASSED**
- **Deploy WebUSB PWA to GitHub Pages:** **PASSED** (`50153262207`) — live `v2.2.2` bundle (`assets/index-bwef5HWe.js`) at https://muhib-karim.github.io/universal-android-flasher/
- **Cloud End-User Agent QA (`push` `50153262217`): PASSED (`passedGate=true`, `15/15` personas · `39/39` journeys clean, `0` blocking bugs, `0` non-blocking findings)** *(now runs independently via per-event concurrency group without colliding with `workflow_dispatch`)*
- **Cloud End-User Agent QA (`workflow_dispatch` `matrix_tier=scheduled` `50153292118`): PASSED (`passedGate=true`, `24/24` personas · `57/57` journeys clean, `0` blocking bugs, `0` non-blocking findings)**
- **Release Android OTG APK (`v2.2.2`):** **PASSED** (`50155337529`)
  - Asset `universal-android-flasher-v2.2.2.apk` (`1,412,743` bytes) · SHA-256: `df4ddde56ec06015cabbb78fc7b745719d05391c73600dc40162b0d88d36d972` (downloaded & verified byte-for-byte against `universal-android-flasher-v2.2.2.apk.sha256`)
  - Signed via persistent GitHub Secret release keystore (`apksigner` V2 Signer SHA-256 `59e9f6f966cb024564f2ac25341afafc5bd7139c954d1f8d0e3b16335c3f2e77`, identical to `v2.1.0`, `v2.2.0`, and `v2.2.1`).
- **GitHub Repository Metadata:** Updated repo description (`muhib-karim/universal-android-flasher`) to `Phone-to-phone Android USB OTG & WebUSB OS installer (638+ phones, 56 OEMs, 15 OS ecosystems) with rust/flasher-fast C-ABI + WASM (62x native / 12.96x WASM LZ4).`
  - **Web Surface (`9/9` personas · `36/36` journeys):** ALL 🟢 0 findings (`web-desktop-first-timer-chromium`, `web-mobile-touch-chromium`, `web-a11y-keyboard-large-text`, `web-dark-rtl-arabic`, `web-firefox-no-webusb`, `web-mobile-webkit-compact`, `web-offline-and-slow-network`, `web-tablet-spanish-scheduled` `es-ES` 125% text, `web-small-android-japanese-scheduled` `ja-JP` 360x640 dark).
  - **Edge Catalog API Contract Audit (`2/2` journeys):** 🟢 0 findings (`638` models / `56` OEMs / `2,722` builds / `15` ecosystems across `26` shards).
  - **Android Surface (`14/14` personas across API 33 + API 34 · `19/19` journeys):** ALL 🟢 0 findings (`android-first-timer-light` 4/4, `android-dark-mode` 1/1, `android-large-text-a11y` 1/1, `android-rtl-arabic` 1/1, `android-offline-landscape` 1/1, `android-permissions-denied` 1/1, `android-maestro-journey` 1/1 — verified on both API 33 and API 34).
  - **Cross-Surface Parity Matrix:** Every single capability ✅ Yes across WebUSB PWA & Android OTG APK (Step 1 Pixel 8 + Samsung Demo, Filterable 638-phone Device Explorer, 15 OS ecosystems copy alignment, Step 2 Enter/IME submit, Step 2 Change Phone + primary 6 OS cap, OS Dark Mode, explicit Offline error + Retry, Modal Escape/Back, `en`/`ar`/`es`/`ja` localization, PWA manifest & denied `POST_NOTIFICATIONS` resilience).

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

## 4. What Remains

**None — Milestone 100% Complete (`0` open items).**

All 23 "Fix All" items, the Android Emulator ANR dismissal + Step 2 landscape `catalogError` & post-IME scroll re-anchor fixes (`8790f96`, `c6bcc9a`), the Playwright slow-network route teardown guard (`aa553f3`), `agent-device@0.22.6` `@ref` normalization, locale-safe Web demo selectors, Android SDK `apksigner` v2/v3 verification (`f0ea053`), full `en`/`ar`/`es`/`ja` About drawer i18n, `40px`/`34px` touch-target & `360px` wrap hardening, dynamic `BuildConfig.VERSION_NAME` / `2.2.2` User-Agent alignment, per-event QA workflow concurrency, README/GitHub repo metadata updates, historical `tasks/plan.md` completion (`67fdbfc`), the full 24-persona `matrix_tier=scheduled` Cloud QA suite (`50153292118` — `57/57` journeys green across Web + Catalog + Android API 33 & 34) + `15/15` push QA (`50153262217`), and the signed **`v2.2.2`** APK release (`50155337529`) are **100% complete and verified green in cloud CI**.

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
| `67fdbfc` | `chore(v2.2.2): localize web About drawer, harden touch targets & wrap, align UAs/docs/workflows` (tagged `v2.2.2`) |
| `b461558` | `docs(handoff): mark v2.2.1 milestone 100% complete with 24/24 scheduled matrix verified [skip ci]` |
| `c6bcc9a` | `fix(android,e2e): re-anchor Step 2 top scroll after IME collapse & broaden OS-loaded assertion` (tagged `v2.2.1`) |
| `8790f96` | `fix(android,v2.2.1): auto-scroll Step 2 on offline catalogError in landscape & prepare v2.2.1 (versionCode 30)` |
| `f0ea053` | `fix(ci,e2e): use apksigner v2/v3 verification and locale-safe selectors for full scheduled QA matrix` |
| `3cf0577` | `docs(handoff): record verified signed v2.2.0 release and cloud CI runs [skip ci]` |
| `aa553f3` | `fix(e2e): guard slow-network Playwright route teardown against already-handled race` (tagged `v2.2.0`) |
| `a2feead` | `chore(v2.2.0): bump version to v2.2.0 (versionCode 29), update changelog, README & release workflow` |
| `e61fbe7` | `docs(handoff): record 15/15 green cloud end-user QA verification (run 50129326064) [skip ci]` |
| `65d6689` | `fix(android): auto-focus top of Step 2 on catalog load & cap primary OS list to 6 with Show All + Change Phone` |
| `e4b68a0` | `fix(e2e): suppress & dismiss Android emulator OS ANR dialogs and verify app foreground` |
| `2ab4d04` | `docs(handoff): add .agent/HANDOFF.md and .agent/TASKS.json for fresh-thread continuation [skip ci]` |
| `9c1245f` | `fix(web): guard focus-trap endpoints for TS noUncheckedIndexedAccess` |
| `ee24b16` | `fix(web,android): resolve all 12 blocking UX/parity bugs & 11 experience findings from cloud QA` |
| `4aa34bc` | `feat(e2e): add mobile-dev-inc/maestro Android flow, POST_NOTIFICATIONS denial, PWA manifest & i18n checks` |
| `4be9543` | `fix(e2e): safe keyboard dismissal, reliable scrollTop & expanded large-font scroll budget in Android agent` |
| `40d00b5` | `fix(e2e): single-line emulator runner script, exact shard schema, Samsung binary bit check & Step 2 dead-end detection` |
| `d8300e9` | `ci(e2e): add cloud-only autonomous end-user agent QA layer (Web + Android Emulator + Catalog)` |
| `920aca0` | `chore(catalog): refresh Universal Edge Catalog index [skip ci]` |
| `492726e` | `design: overhaul web flasher with matte hardware obsidian instrument aesthetic` |
| `d932965` | `docs(pages): add download counters, badges, and Buy Me a Coffee to web flasher` |
