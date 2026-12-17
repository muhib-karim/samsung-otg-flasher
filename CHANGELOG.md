# Changelog

All notable changes to **Universal Android Flasher** are documented in this file using [Semantic Versioning](https://semver.org/).

## [v2.2.2] - 2026-12-18
### Full Web About Localization, Touch-Target & Wrapping Polish, Dynamic UAs & Repo Alignment
- **WebUSB About & License Localization (`apps/web-flasher/src/{i18n.ts,App.tsx}`):** Localized the entire About, Hardware Verification, Disclaimer, Attribution/License body, and action links across `en`, `ar` (RTL), `es`, and `ja`, and updated fallback catalog build counts to `2,722+`.
- **Touch Targets & Compact 360px Wrapping (`apps/web-flasher/src/styles.css`):** Raised default interactive control height to `min-height: 40px` (`34px` for `.small-btn`, `38px` in compact `.topbar`), added `min-width: 0; overflow-wrap: anywhere` on `.view-tab`, `.chip`, and `.stepper-item`, and wrapped `.hero-pill` under `<=640px` viewports.
- **Dynamic User-Agent & Version Alignment (`versionCode = 31`):** Unified HTTP `User-Agent` headers to use `BuildConfig.VERSION_NAME` (`ArtifactDownloader.kt`, `InAppUpdater.kt`), `AppUpdateChecker.CLIENT_VERSION` (`2.2.2`, shared with `OsCatalog.kt`), and `2.2.2` across `scripts/build-catalog-index.py` and workspace `package.json` manifests.
- **CI, Release Notes & Repo Metadata (`.github/workflows/{e2e-user-agents,release}.yml`, `README.md`, `tasks/plan.md`):** Scoped `e2e-user-agents.yml` concurrency per `github.event_name` so `push` and `workflow_dispatch` runs never cancel each other, generalized `release.yml` upgrade notes (`v0.2.x`+), added the Cloud End-User Agent QA badge and accurate `~1.35 MB` APK size to `README.md`, updated GitHub repo description to `638+ phones, 56 OEMs, 15 OS ecosystems`, and closed out historical `tasks/plan.md`.

## [v2.2.1] - 2026-12-18
### Landscape Offline Focus Fix, APK v2/v3 Signature Verification & Full 24-Persona QA Verification
- **Android Landscape Offline Step 2 Auto-Focus (`versionCode = 30`):** Extended `FlasherWizardUi.kt`'s Step 2 auto-scroll `LaunchedEffect` to also focus Step 2 when `state.catalogError != null`, preventing Step 1's expanded device/warning cards from pushing Step 2's offline error and `Retry` button off-screen on compact landscape viewports (verified on Android API 33 & API 34).
- **APK Signature Scheme v2/v3 Verification in CI & Release (`.github/workflows/{ci,release}.yml`):** Upgraded APK verification from JAR v1 `keytool` to Android SDK `apksigner verify --print-certs`, cryptographically verifying the permanent signing certificate on every build and release.
- **Full 24-Persona Scheduled Cloud QA Verification (`tests/e2e-agents/`):** Verified full `matrix_tier=scheduled` across Chromium/Firefox/WebKit (`es-ES` tablet `768×1024`, `ja-JP` `360×640` dark, RTL `ar-SA`, `200%` text, Slow 3G/offline), Edge Catalog API, and Android KVM Emulator on both API 33 and API 34 (`agent-device@0.22.6` `@ref` compatibility + locale-safe Web demo selectors).

## [v2.2.0] - 2026-12-18
### Native Android OTG App (`versionCode = 29`, `versionName = "2.2.0"` — Dark Mode, Device Explorer, Demo Parity, Offline Recovery & 4 Languages)
- **Full System Dark Mode & Obsidian Hardware Aesthetic:** Added `isSystemInDarkTheme()` + `DarkPalette` matching the Web `#0B0C0E` / `#131519` palette, dark system status/navigation bars, and `res/values-night/themes.xml`.
- **Native Filterable Device Explorer Tab:** Added instant search, horizontal OEM and OS ecosystem `FilterChip` filters, `Load N OSes into Flasher` handoff, explicit loading states, and offline error + Retry handling backed by `GlobalDeviceIndexEntry` & `EdgeIndexStats` in `OsCatalog.kt`.
- **Cross-Surface Step 1/2 Demo, Focus & Offline Parity:** Added Step 1 **Demo: Google Pixel 8** (Fastboot) and **Demo: Samsung Galaxy** (Odin) buttons + **Exit Demo**, Step 2 auto-focus on catalog load with a primary 6-OS cap (`Show All`), **Change Phone** escape hatch, IME Search / Enter submit, `ConnectivityManager` offline detection with Retry in Step 2 & Device Explorer, dynamic `638+` / `56` / `15` catalog counts, and a 2×2 About link grid for `1.75x` font scale.
- **4-Language Localization & Seamless In-Place Upgrade:** Added `en`, `ar` (RTL), `es`, and `ja` string resources (`res/values{,-ar,-es,-ja}/strings.xml` + `res/xml/locales_config.xml`) while preserving `applicationId` (`dev.muhibkarim.samsungotg.app`) and the permanent release signing certificate for 1-tap in-place upgrades from `v0.2.x–v2.1.0`.

### WebUSB PWA Redesign, Accessibility & Cross-Surface Parity (`apps/web-flasher`)
- **Matte Hardware Obsidian Redesign & PWA Polish:** Overhauled the WebUSB PWA with a matte Hardware Obsidian instrument palette, live GitHub release download counters & badges, and `manifest.webmanifest`.
- **Flow Ergonomics, Focus Trap & Browser History Sync:** Added Step 2 device bar with **Change Phone** & Explorer shortcut, `<form>` Enter submission for manual search and Motorola/Sony OEM unlock keys, Step 3 inline disconnected guidance (`Go to Step 1` / `Try Demo Mode`), accessible `Erase & Install` modal (`Escape`/backdrop dismiss, initial Cancel focus, `Tab`/`Shift+Tab` focus trap, focus restoration), and `#flasher`/`#explorer` browser Back history sync.
- **Resilience, RTL, Touch Targets & Localization:** Added explicit loading (`edgeLoading`) and offline Retry (`edgeError`, `catalogError`) states, CSS logical RTL properties, `>=36px` mobile touch targets, dynamic `638+` / `56` / `15` catalog counts, and zero-dependency i18n (`en`, `ar` auto-RTL, `es`, `ja`).

### Autonomous Cloud-Only End-User Agent QA Layer (`.github/workflows/e2e-user-agents.yml`, `tests/e2e-agents/`)
- **Multi-Surface Cloud QA Gate (`15/15` personas · `39/39` journeys · `0` blocking/medium findings):** Added Playwright (`Chromium`/`Firefox`/`WebKit`) + `@axe-core/playwright` web persona agents, cloud KVM Android Emulator (`callstack/agent-device` + `mobile-dev-inc/maestro` + OS ANR suppression), Edge Catalog API contract audit, and Cross-Surface Triage & Parity Gate (`passedGate=true`).

### Fat-LTO Rust/WASM & C-ABI Protocol Accelerator (`rust/flasher-fast`) & Deep USB/Protocol Hardening
- **New `rust/flasher-fast` Crate (`opt-level = 3`, `lto = "fat"`, `codegen-units = 1`, `strip = "symbols"`):**
  - Implements SIMD-friendly **CRC-32 IEEE**, **ADB payload checksum**, **MD5**, **SHA-256** (one-shot & streaming), **XXH32**, **Odin/LOKE PIT binary parser**, **USTAR TAR + POSIX checksum + MD5 trailer scanner**, **Android Sparse (`0xED26FF3A`) validator**, **LZ4 frame validator + doubling `extend_from_within` block decompressor**, and **Fastboot packet classifier** with both **C-ABI (`ffi.rs`)** for native/JNI parity and **WebAssembly (`wasm.rs`, `81.8 KB` `.wasm`)** for Node/WebUSB.
  - Integrated into `@universal-android-flasher/loke-protocol` (`src/fast.ts`) with a **100%-parity pure-JS fallback** toggleable via `FLASHER_FAST_BACKEND=auto|wasm|js` (or `setFastBackendMode()`), CSP-safe dynamic loading (zero `eval`/`new Function`), and automatic compute-vs-boundary routing in `auto` mode.
  - Measured **`2.22x–12.96x` Rust/WASM speedups** over pure JS (`LZ4 4 MiB × 10`: `100.60 → 7.76 ms` / `1.62 ms` native; `MD5 16 MiB`: `262.41 → 33.29 ms`; `SHA-256 16 MiB`: `297.16 → 65.98 ms` / `10.63 ms` native; `CRC-32 16 MiB`: `42.33 → 11.72 ms`; `TAR scan`: `83.70 → 35.21 ms`; `ADB checksum 16 MiB`: `15.27 → 6.87 ms`), verified with bit-exact parity tests across both `js` and `wasm` backends.
- **WebUSB, OPFS & TypeScript Protocol Audit (`apps/web-flasher`, `packages/*`):**
  - Added strict **`Content-Security-Policy`** (`script-src 'self' 'wasm-unsafe-eval'; object-src 'none'`) and `referrer="no-referrer"` headers to `apps/web-flasher/index.html`.
  - Eliminated redundant full-chunk `Uint8Array` copies in `WebUsbBulkTransport.bulkOut()`, `opfs.ts` streaming writes, and `fastboot.ts::sha256HexBytes()`, hoisted `EMPTY_ZLP` / `EMPTY_BYTES`, routed `opfs.ts::hashFileStream()` through `createFastStreamingSha256()`, added a deadline + empty-read guard to `BufferedUsbReader.readExact()`, and hardened `sparse.ts` with chunk bounds validation, 4-byte unrolled `isZeroBlock`, and AOSP `CHUNK_TYPE_CRC32 (0xCAC4)` handling.
- **Android Kotlin OTG & Protocol Audit (`android/*`):**
  - Added zero-copy `UsbBulkTransport.bulkOut(data, offset, length, timeoutMs)` implemented directly via `UsbDeviceConnection.bulkTransfer(..., offset, ...)` in `AndroidUsbBulkTransport`, eliminating 512 KB `copyOfRange` allocations in `FastbootProtocol.kt`.
  - Hardened `ArtifactDownloader.kt::tryParallelRangeDownload()` to enforce HTTPS-only URLs with `instanceFollowRedirects = false` and exact segment-length verification (`writePos == rangeEnd + 1L`), closed `ParcelFileDescriptor`/`FileInputStream` leaks on `content://` channel errors, and replaced `"%02x".format(it)` hex loops with fast lookup-table `SamsungSafetyValidator.toHexLower()`.
  - Hardened `SparseImageCodec.kt` (bounds checks, `CHUNK_TYPE_CRC32`, reusable 12-byte header buffer, hoisted `ZERO_4`, 4-byte unrolled `isZeroBlock`), released claimed CDC control interfaces on `dataIf` claim failure in `AndroidUsbHelper`, and hoisted hot regexes & `EMPTY_BYTES` across `ModeSwitcher.kt`, `AdbSideloadAndInspector.kt`, `ShizukuUsbController.kt`, `DeviceRegistry.kt`, and `OsCatalog.kt`.

## [v2.1.0] - 2026-12-16
### Complete Repository, Brand, Domain & Package Alignment (`universal-android-flasher`)
- **Official GitHub Repository & Site Alignment:** Renamed repository to [`muhib-karim/universal-android-flasher`](https://github.com/muhib-karim/universal-android-flasher), live WebUSB site & Sharded Edge Catalog CDN to [`https://muhib-karim.github.io/universal-android-flasher/`](https://muhib-karim.github.io/universal-android-flasher/), and updated GitHub About metadata and topics.
- **Unified Naming Across Artifacts, Packages & Code:** Renamed release APK assets to `universal-android-flasher-v*.apk` (+ `.apk.sha256`), TypeScript workspace packages to `@universal-android-flasher/*`, Gradle `rootProject.name` to `universal-android-flasher`, Android theme to `Theme.UniversalAndroidFlasher`, ADB RSA key labels to `universal-android-flasher@android` / `@web`, and aligned every badge, updater URL, Edge Catalog URL, `LICENSE`, `NOTICE`, `SECURITY.md`, `CONTRIBUTING.md`, `COMPATIBILITY.md`, and `README.md`.
- **Seamless In-Place Upgrade Continuity:** Preserved the internal Android `applicationId` and permanent release signing certificate (`59:E9:F6:F9:...`), and GitHub automatically redirects all legacy URLs — so users on `v0.2.x–v2.0.0` receive `v2.1.0` cleanly via 1-tap in-app update.

## [v2.0.0] - 2026-12-16
### Hyperion Turbo Engine — 258x–520x Faster Sharded Edge Catalog, Android Sparse Fastboot, Parallel Downloads, OPFS Zero-RAM & Instant Device Explorer
- **Sharded Universal Edge Catalog (`scripts/build-catalog-index.py` + `.github/workflows/sync-catalog.yml`):**
  - Pre-indexes **636 phones across 56 OEMs, 2,721 official builds across 15 OS ecosystems, 395 matched LineageWiki hardware specs, all 14 MindTheGapps packages (Android 11–17 `arm64`/`arm`), and Project Treble AOSP GSI** into a `15.7 KB` gzipped master index + 26 sharded buckets served directly from GitHub Pages (auto-refreshed daily).
  - **Expanded from 12 → 15 Official OS Ecosystems:** Added **CalyxOS** (Android 17/16 for Pixel, Fairphone 6/5/4, Motorola & SHIFT), **RisingOS Revived**, **YAAP**, and **Evolution X `cnb` (Android 17)**, while eliminating browser CORS & GitHub 60 req/hr API rate-limit failures across LineageOS for microG, Paranoid Android, GrapheneOS, MindTheGapps, and Treble GSI.
  - Measured **`258x–520x` faster lookups** vs legacy 12-API live queries (`Pixel 8 shiba`: `1,317 ms → 2.53 ms`; `Fairphone 5`: `804 ms → 1.73 ms`; `Galaxy S10+ beyond2lte`: `1,094 ms → 4.24 ms`) with optional 1-tap `"↻ Refresh Live"` upstream override.
- **Android Sparse Image (`0xED26FF3A`) Automatic Fastboot Resparse (`SparseImageCodec.kt` + `sparse.ts`):**
  - Automatically encodes and splits oversized raw partition images (e.g. 1.5–3 GB Project Treble GSI `system.img`) into spec-compliant Android Sparse chunks within bootloader `max-download-size` limits, collapsing 4096-byte zero runs into 16-byte `CHUNK_TYPE_FILL` records (`1,235 MB/s` throughput, `2.67x–2.86x` less USB data, verified **300/300 bit-exact** randomized fuzz cases).
  - Upgraded Fastboot bulk transfer chunks from `64 KB → 512 KB` and switched Odin/LOKE (`LokeProtocol.kt` & `client.ts`) to zero-allocation reusable chunk buffers.
- **Pipelined Read-Ahead ADB Sideload & Turbo Android Downloader:**
  - Added Mutex-safe 16-block predictive sequential read-ahead prefetching + zero-copy fast path to `AdbSideloadClient` (Kotlin & TypeScript) and switched `ArtifactDownloader` to lock-free positional `FileChannel.read` (`pread(2)`), measuring **`1.50x` faster** pipelined throughput under 4 ms storage latency.
  - Added **4-connection parallel HTTP Range downloading** (`Accept-Ranges: bytes`, files `>=16 MB`) with automatic fallback and **single-pass inline SHA-256** verification on fresh Android downloads (eliminating a full 1.2 GB post-download flash re-read).
- **Instant Universal Device Explorer & Browser OPFS Zero-RAM Cache (`apps/web-flasher`):**
  - Added a dedicated **Instant Device Explorer** workspace tab to search and filter all 636+ phones / 56 OEMs / 15 OS ecosystems in `<1 ms` and load any device's builds straight into the Flasher in 1 click.
  - Added **Origin Private File System (OPFS)** streaming cache + constant-RAM `StreamingSha256` (`apps/web-flasher/src/usb/opfs.ts`) so multi-gigabyte browser downloads never OOM and reuse cached verified ROMs across sessions.
  - End-to-end verified on Google Colab: all Kotlin unit tests, R8-shrunk APK (`1.29 MB`), **27/27** Vitest tests, 300-case Sparse fuzzer, and headless Chromium Playwright E2E across Desktop (`1280×900`) and Mobile (`390×844`) viewports (`0` page errors, `0` horizontal overflow).

## [v1.0.0] - 2026-12-16
### Production Release — 54% Leaner Codebase, R8-Shrunk Signed APK & Repository Polish
- **54% Codebase Refactor (Kotlin + TypeScript + CSS):** Refactored all 35 core source files (`17,169 → 7,886` LOC) with zero removed features and zero weakened protocol/partition safety invariants across Samsung Odin/LOKE v3/v4, Multi-Partition Fastboot & `fastbootd`, ADB Sideload, 12 Live OS Ecosystems + Project Treble GSI, MindTheGapps, and the 9-gate Pre-Flight Safety Engine.
- **Android R8 Minification & Resource Shrinking (`versionCode = 26`):** Enabled `isMinifyEnabled = true` and `isShrinkResources = true` in `android/app/build.gradle.kts` with explicit ProGuard/R8 keep rules (`android/app/proguard-rules.pro`) for Shizuku IPC, HiddenApiBypass, Gson, and readable `otg_trace.log` diagnostics — significantly reducing signed APK size while preserving `applicationId` and the permanent release signing certificate for seamless 1-tap in-place updates.
- **Upgraded WebUSB Production Installer (`apps/web-flasher`):** Added a live 4-step workflow progress rail and refined responsive CSS layout while keeping zero-RAM `File.slice()` sideload streaming, hotplug reconnect, multi-partition Fastboot, Samsung Odin, and live GitHub Releases download telemetry.
- **Repository Hygiene & Dynamic CI:** Added [`SECURITY.md`](SECURITY.md) (release SHA-256 + permanent certificate verification and vulnerability reporting), [`CONTRIBUTING.md`](CONTRIBUTING.md), and `.editorconfig`; updated `.github/workflows/ci.yml` to dynamically tag APK release artifacts from `versionName`; fixed the GitHub Pages workflow badge (`pages.yml`) in `README.md`.

## [v0.7.0] - 2026-12-09
### Universal Android Flasher Rebrand, Visual Showcase & Production WebUSB Site
- **Rebranded to Universal Android Flasher:** Updated Android launcher app name (`strings.xml`), foreground service notification title, Jetpack Compose UI, WebUSB PWA header/manifest/OpenGraph tags, `NOTICE`, and repository documentation — while keeping `applicationId` (`dev.muhibkarim.samsungotg.app`) and the permanent release signing certificate identical for seamless 1-tap in-place updates.
- **Production Visual Showcase & Download Counters:** Added custom hero banner (`docs/assets/hero-banner.png`), 4-step flashing workflow poster (`docs/assets/workflow-poster.png`), and 12-OS ecosystems poster (`docs/assets/ecosystems-poster.png`), plus live Shields.io **Total Downloads**, **Latest Release Downloads**, **Release**, **Stars**, and **CI / Pages** badges in `README.md`.
- **Upgraded Live WebUSB Site (`apps/web-flasher`):** Polished obsidian-navy hero showcase header with live GitHub release & download telemetry, responsive pill summary bar, custom hero artwork, and end-to-end verified production build.

## [v0.6.0] - 2026-12-09
### Universal Android Expansion (29 Global USB VIDs · 38 OEMs / 370+ Devices · 12 OS Ecosystems + Project Treble GSI · Multi-Partition Fastboot)
- **29 Global Android OEM & Silicon Vendor USB VIDs:** Expanded `device_filter.xml`, Kotlin `ModeSwitcher`, TypeScript `mode-switcher-ts`, and WebUSB filters from 11 to **29 VIDs** (adding Vivo/iQOO, Huawei/Honor, LG, HTC, ZTE/Nubia/RedMagic, Nokia/HMD, TCL, Sharp, Kyocera, Meizu, Razer, Nvidia Shield, Amazon Fire, MediaTek Tecno/Infinix/Itel, Qualcomm, Unisoc/Spreadtrum, and Intel) alongside universal ADB (`0xFF/0x42/0x01`) and Fastboot (`0xFF/0x42/0x03`) class detection.
- **Live `LineageWiki` Hardware Spec Fetcher & Automatic Multi-Partition Fastboot Boot-Stacks:**
  - Live-fetches `_data/devices/{codename}.yml` for 370+ models to obtain exact `before_recovery_install` boot-stack partitions (`boot`, `dtbo`, `vendor_kernel_boot`, `init_boot`, `vbmeta`), `recovery_partition_name`, A/B slot status, stock Android firmware baseline, and sanitized physical button combos.
  - Upgraded both Android OTG and WebUSB `FastbootClient` to automatically download, SHA-256 verify, and flash ALL required multi-partition boot-stack images (`vendor_kernel_boot`, `dtbo`, `boot`, `vbmeta_system`, `vbmeta_vendor`, `super_empty`) before recovery, plus AVB0 `patchVbmetaDisableVerity()`, `rebootFastbootd()`, userspace `fastbootd` Treble GSI `system` flashing, `eraseUserdata()`, and hard-blocked MediaTek critical partitions (`preloader`, `lk`, `nvram`, `nvdata`, `proinfo`).
- **Built-In Motorola & Sony Official Portal Unlock Tools:** Added `oemGetUnlockData()` (`fastboot oem get_unlock_data`) and `oemUnlockWithKey()` (`fastboot oem unlock <KEY>` / `0x<KEY>`) directly into both Android OTG and WebUSB UIs.
- **12 Live Official OS Ecosystems + Universal Project Treble AOSP GSI:** Added **DerpFest** (269+ devices), **Project Infinity X** (Android 17/16 across Infinix, Tecno, Realme, Samsung, Xiaomi, Pixel, Nothing), **AxionAOSP** (Android 16 GMS), **Paranoid Android (AOSPA)**, case-aware codename resolution (`Spacewar`, `Pacman`, `RMX2061`, `X6833B`, `LH7n`), and **Project Treble Universal AOSP GSI (`ponces/treble_aosp`)** with ADB Treble/VNDK/Dynamic-Partition detection for thousands of unlockable Android phones worldwide!
- **Live Searchable 38-OEM / 370+ Device Global Directory & 25+ OEM Unlock Matrix:** Auto-loads `download.lineageos.org/api/v2/oems` on startup for instant universal model search in both Android & WebUSB, and adds explicit unlock/regional rules for OPPO/Realme, Vivo/iQOO, Huawei/Honor, LG, Lenovo/ZUK, Nokia/HMD, ZTE/Nubia/RedMagic, Transsion (Tecno/Infinix/Itel), HTC, SHIFT, Teracube, and generic Treble devices.

## [v0.5.0] - 2026-12-09
### Universal 7-Catalog Auto-Discovery & Comprehensive Regional/Brand Safety Engine
- **Auto-Lists ALL 7 Official Live OS Ecosystems Per Model (Android OTG + WebUSB in Parallel):**
  - **LineageOS** (`download.lineageos.org/api/v2`) — `OPTIONAL_MINDTHEGAPPS`
  - **LineageOS for microG** (`download.lineage.microg.org` Caddy JSON + `.sha256sum` verified on both recovery & zip!) — `BUILT_IN_MICROG`
  - **/e/OS** (`images.ecloud.global/api/v2`, sorted `android_version DESC`) — `BUILT_IN_MICROG`
  - **Evolution X** (`Evolution-X/OTA` Android 16 `bka` / Android 15 `vic` with live `recovery.img` + SHA-256 `.zip` & multi-image Pixel warning) — **`INCLUDED_GAPPS` (Google Play Store & Pixel features built-in!)**
  - **crDroid** (`crdroidandroid/android_vendor_crDroidOTA` Android 16 & 15 fallback) — `OPTIONAL_MINDTHEGAPPS`
  - **PixelOS** (`PixelOS-AOSP/official_devices` Android 16/15/archive with clear `Archived` badge when unmaintained) — `INCLUDED_GAPPS`
  - **GrapheneOS** (`releases.grapheneos.org/{codename}-stable`, Google Pixels only) — `SANDBOXED_GPLAY` + official Web Installer handoff for bootloader re-locking
  - **Samsung Official FUS/FOTA** return-to-stock reference anchor
- **Comprehensive Regional, Chipset & Vendor Anti-Brick Guards (`DeviceRegistry` + `PreFlightSafetyEngine` + `SAFETY-AND-REGIONS.md`):**
  - Expanded Samsung carrier-lock hard-block to include **Japanese carrier variants (`SC-*`, `SCG*`, `SCV*`, `J`/`D`)** alongside **North America (`U`/`U1`/`W`)**.
  - Added **Samsung One UI 8 (Stock Android 16)** global bootloader lockdown detection and blocker.
  - Added **Hong Kong / Taiwan / China Open Snapdragon (`0` suffix, e.g. `SM-G9750`)** non-cross-flash Exynos/Snapdragon chipset advisory.
  - Added brand-specific unlock prerequisites & regional traps for **Xiaomi / Redmi / POCO** (Mi Community 7–30 day wait, China HyperOS limits, **NEVER re-lock China hardware on Global ROM** hard-brick guard), **Motorola** (unlock portal + US carrier lock), **Sony Xperia** (Developer portal IMEI key + Japan carrier lock), **OnePlus** (Global vs China ColorOS Deep Testing vs US Verizon/T-Mobile), **Fairphone** (IMEI+serial unlock code), **Google Pixel** (Verizon/AT&T greyed-out toggle + A/B slot rule), **ASUS** (2023 unlock server shutdown notice), and universal **NEVER re-lock bootloader on unsigned Custom OSes** rule.
- **Recovery-Less OS & Computed-SHA256 Support:**
  - `runControlledRecoveryFlash` accepts verified on-disk SHA-256 when an upstream ROM (e.g. Evolution X) serves `recovery.img` without an inline JSON hash.
  - OSes without an inline recovery `.img` (e.g. crDroid) cleanly reboot into existing Custom Recovery on Custom-OS devices or guide users to install Custom Recovery first.
- **New Field Manual:** Added **[SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)** linked directly inside the Android app, WebUSB app, `README.md`, and `COMPATIBILITY.md`.

## [v0.4.1] - 2026-12-09
### First-Class Google Apps (MindTheGapps) Choice & Full Web Flashing (WebUSB) Parity
- **Explicit Google Apps Selection Across Every OS, Variant & Model (Android + WebUSB):**
  - Auto-reads target CPU ABI (`ro.product.cpu.abi` → `arm64` / `arm`) and live-resolves official LineageOS-recommended **MindTheGapps** packages (`https://api.github.com/repos/MindTheGapps/{ver}-{arch}/releases/latest`) with SHA-256 verification.
  - Clear Step 2 toggle for LineageOS / crDroid (**`Include Google Apps (MindTheGapps)`** vs **`No Google Apps (Pure De-Googled)`**) with bold AMBER notice that Google Apps must be flashed in Recovery *before* first boot; `/e/OS` clearly displays **`Built-In MicroG + App Lounge`** and prevents incompatible GApps flashes.
  - Seamless **2-stage Recovery Sideload (`Step 4` OS → `Step 4B` Google Apps)** with bold `"DO NOT REBOOT YET"` guard, A/B (`Advanced -> Reboot to Recovery`) vs non-A/B instructions, and `"Signature verification failed — Install anyway? -> Tap YES"` reassurance.
  - **1-Tap `"Add Google Apps Only"` shortcut** for phones already running LineageOS/custom OS or already in Custom Recovery — no need to re-flash Recovery or the full OS zip!
- **Web Flashing (`apps/web-flasher`) Upgraded to Full First-Class Parity:**
  - Zero-OOM local `.zip` sideload streaming via `File.slice()` (never loads 1.2 GB into browser RAM).
  - Real-time `% · MB/s · ETA` tracker rendered strictly inside the owning step (`Step 1` / `Step 2` / `Step 3` / `Step 4`).
  - WebUSB hotplug `connect`/`disconnect` event notifications + 1-click reconnect to previously authorized USB devices (`navigator.usb.getDevices()`).
  - Universal Step 2 model/name/codename search (`SM-G975F`, `S10+`, `Pixel 8`, `fp5`, `beyond2lte`), fixed Samsung `--no-reboot` Step 4 manual-reset handoff, and direct **Open Web Flasher (WebUSB)** links inside the Android app & `README.md`.

## [v0.4.0] - 2026-12-09
### Production-Grade UX Overhaul, Universal Android Expansion & Attribution License
- **Strict Chronological Step-by-Step UX (Step 1 → Step 2 → Step 3 → Step 4 → Done):**
  - Every live progress bar & ETA now renders strictly **inside the exact step that triggered it** (Step 1 inspect/unlock, Step 2 OS download, Step 3 Recovery flash, Step 4 OS sideload, Top Update self-update) — zero misplaced bars and zero duplicate banners.
  - Only **one active green primary button** appears on screen at any time: Step 3 automatically collapses to `✓ Step 3 Complete — Custom Recovery Installed` once Step 4 begins.
  - Smooth auto-scroll directly to Step 4 / Done when triggered.
- **High-Contrast Semantic Color Coding:**
  - **Red:** Data wipe warnings, Samsung Knox `0x1` notice, Disclaimer, carrier-locked blocks, safety blockers, errors, and destructive Delete/Cancel actions.
  - **Amber:** Caution states, locked bootloader unlock flow, Download Mode checks, hardware button holds, and `Community / Untested` model badges.
  - **Blue:** Active progress bars, step instructions, and plain-English reassurance for normal first-time Recovery messages (`47%` / 2–4 min verification pause and `[liblp] Logical partition metadata` dynamic partition creation).
  - **Green:** Verified status, `✓ Tested on Hardware` badge, completed steps, single primary CTA, and Installation Complete card.
- **Recovery Sideload Reliability Fix:** Stopped premature auto-sideload on Custom Recovery's main menu (`0x18d1:0xd001`) before the user taps `Format data -> Apply from ADB`, eliminating false 45s auth timeouts and adding clear error guidance if tapped early.
- **Expanded Universal Android Model Registry (75+ Mapped + 200+ Dynamic):** Added full Google Pixel 4a–9 series, Fairphone 3–5, Nothing 1/2/2a, OnePlus 7–12/Nord, Xiaomi/POCO/Redmi, Motorola Edge/G, Sony Xperia 1/5 III–V, ASUS Zenfone 8–10, and expanded Samsung S/Note/A/Tab models, plus `vendor_boot`/`boot` fallback in `/e/OS` parser.
- **About, Feedback, Disclaimer & Apache-2.0 Attribution License:** Added in-app and WebUSB About/License/Disclaimer/Feedback sections linking directly to GitHub Issues, plus `LICENSE` (Apache-2.0), `NOTICE` (mandatory attribution to Muhib Karim), `COMPATIBILITY.md` (documenting live verified Galaxy S10+ `SM-G975F` Android 12 → LineageOS 23.2 Android 16 flash), and GitHub Issue Templates.

## [v0.3.6] - 2026-12-09
- Moved Step 4 Recovery handoff chronologically beneath Step 3 with smooth auto-scroll, added explicit hardware button-hold wording (`I'm Holding the Buttons — Reboot Now`), added manual `--no-reboot` fallback (`Close Odin & Restart Manually`), and added automatic detection if Stock Android boots back up.

## [v0.3.5] - 2026-12-09
- Fixed Samsung Odin/LOKE `endSession(reboot=true)` to ALWAYS send `(0x67, 0x00)` `CloseConnection` + wait ACK before `(0x67, 0x01)` `RebootDevice` (eliminating Samsung's Emergency Download error screen), sent `(0x66, 0x00)` per 30 MiB slice per `samloader-rs`/`odin4`, added non-destructive pre-handshake `DVIF` + cached filename detection, and moved download progress below the OS list.

## [v0.3.4] - 2026-12-09
- Added Android SAF `OpenDocumentTree` Download Folder picker, per-OS `Saved X.XX GB · Delete` controls, `Clear All` cache button, First-Time Quick Start checklist, and Celebration Completion Card.

## [v0.3.3] - 2026-12-09
- Added guided Odin Recovery reboot handoff pause gate and hid mid-install diagnostic actions.

## [v0.3.2] - 2026-12-09
- Fixed false-positive ADB account count regex on freshly wiped phones, relaxed unlocked-phone account gate to warning, added bold red bootloader-unlock wipe warning and zero-ADB Download Mode trigger.

## [v0.3.1] - 2026-12-09
- Automatic silent in-app update checking on launch/resume, clean normal `adb reboot` for Samsung unlock prep, and host-side OS Pre-Download.

## [v0.3.0] - 2026-12-09
- Universal multi-vendor `DeviceRegistry` + AOSP `FastbootClient` (Kotlin & TypeScript), 3-step consumer wizard UI, and live GitHub Pages WebUSB deployment.

## [v0.2.x] - 2026-12-09
- Permanent release APK signing, built-in SHA-256 verified in-app updater, Shizuku automatic USB-C Host + Power Source switching, persisted AOSP 524-byte ADB RSA authentication, live LineageOS / `/e/OS` / crDroid catalog, controlled `RECOVERY`-only `0x66` writer, and USB OTG `adb sideload`.

## [v0.1.0] - 2026-12-08
- Initial read-only Samsung Odin/LOKE PIT dumper and USB OTG proof of concept.
