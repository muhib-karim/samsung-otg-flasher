<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/hero-banner.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/hero-banner.png">
    <img src="docs/assets/hero-banner.png" alt="Universal Android Flasher v1.0.0 — Phone-to-Phone USB OTG &amp; Browser WebUSB Android OS Installer" width="100%">
  </picture>
</p>

<p align="center"><b>Phone-to-Phone USB OTG &amp; Browser WebUSB Android OS Installer — 38+ OEMs, 12 Live OS Ecosystems, Multi-Partition Fastboot, Samsung Odin &amp; Project Treble GSI.</b></p>

<p align="center">
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/releases/latest"><img src="https://img.shields.io/badge/Download-v1.0.0%20APK-F6B13E?style=for-the-badge&logo=android&logoColor=071222&labelColor=0B192E" alt="Download v1.0.0 Signed APK"></a>
  <a href="https://muhib-karim.github.io/samsung-otg-flasher/"><img src="https://img.shields.io/badge/WebUSB-Launch%20Web%20Flasher-34D399?style=for-the-badge&logo=googlechrome&logoColor=071222&labelColor=0B192E" alt="Launch Live WebUSB Flasher"></a>
  <a href="SAFETY-AND-REGIONS.md"><img src="https://img.shields.io/badge/Guide-Safety%20%26%20Regions-3B82F6?style=for-the-badge&logo=shield&logoColor=white&labelColor=0B192E" alt="Regional and Brand Safety Manual"></a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Status-Production-34D399?labelColor=0B192E" alt="Status: Production">
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/releases/latest"><img src="https://img.shields.io/github/v/release/muhib-karim/samsung-otg-flasher?color=F6B13E&labelColor=0B192E" alt="Latest release"></a>
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/releases"><img src="https://img.shields.io/github/downloads/muhib-karim/samsung-otg-flasher/total?label=Total%20Downloads&color=38BDF8&labelColor=0B192E" alt="Total Downloads"></a>
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/releases/latest"><img src="https://img.shields.io/github/downloads/muhib-karim/samsung-otg-flasher/latest/total?label=Latest%20Downloads&color=34D399&labelColor=0B192E" alt="Latest Release Downloads"></a>
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/stargazers"><img src="https://img.shields.io/github/stars/muhib-karim/samsung-otg-flasher?color=F6B13E&labelColor=0B192E" alt="GitHub Stars"></a>
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/actions/workflows/ci.yml"><img src="https://github.com/muhib-karim/samsung-otg-flasher/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://github.com/muhib-karim/samsung-otg-flasher/actions/workflows/pages.yml"><img src="https://github.com/muhib-karim/samsung-otg-flasher/actions/workflows/pages.yml/badge.svg" alt="WebUSB Site"></a>
  <a href="COMPATIBILITY.md"><img src="https://img.shields.io/badge/Hardware_Verified-Galaxy_S10%2B_(beyond2lte)-0E7A48?labelColor=0B192E" alt="Hardware Verified: Galaxy S10+"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/muhib-karim/samsung-otg-flasher?labelColor=0B192E" alt="License: Apache-2.0"></a>
</p>

<p align="center">
  <a href="#install--choose-your-mode"><b>Install</b></a> ·
  <a href="#4-step-zero-brick-flashing-workflow"><b>Workflow</b></a> ·
  <a href="#12-live-os-ecosystems--universal-treble-gsi"><b>OS Ecosystems</b></a> ·
  <a href="#verified-real-world-hardware-test"><b>Hardware Test</b></a> ·
  <a href="#regional-brand--anti-brick-safety-engine"><b>Safety Engine</b></a> ·
  <a href="#architecture"><b>Architecture</b></a> ·
  <a href="#license--mandatory-attribution"><b>License</b></a>
</p>

> **Production Release (`v1.0.0`):** Open-source universal Android OS installer supporting **Samsung Odin/LOKE v3/v4**, **Multi-Partition AOSP Fastboot & `fastbootd`**, and **USB ADB Sideload** — featuring an R8-shrunk signed APK, zero backend servers, zero telemetry, mandatory **SHA-256 verification**, and permanent-key **in-place Android app updates**.

---

> [!CAUTION]
> **DISCLAIMER & RISK NOTICE — USE CAREFULLY AT YOUR OWN RISK**
>
> Unlocking bootloaders and flashing custom operating systems permanently **erases all user data**, permanently **trips Samsung Knox (`0x1`)**, and can cause software or hardware bricking if interrupted, unplugged mid-flash, or used on unsupported/carrier-locked variants.
>
> Always back up important data before starting and read every on-screen warning carefully. This software is provided **"AS IS"**, without warranty of any kind. **Muhib Karim and contributors accept NO responsibility or liability** for bricked devices, voided warranties, or data loss.

---

## Install & Choose Your Mode

Flash any unlockable Android device using either mode — both share the same verified wire protocol engines, live 12-OS catalog, and safety guards:

| Mode | Best For | Direct Link |
| :--- | :--- | :--- |
| **Android OTG App (`.apk`)** | **Phone-to-Phone over USB-C OTG** — zero browser CORS limits across all 12 catalogs (incl. LineageOS for microG), Shizuku auto USB-C host switching, custom Download Folder (SAF), per-OS cache Delete, & automatic SHA-256 in-app updates. | **[Download Signed APK (`v1.0.0`)](https://github.com/muhib-karim/samsung-otg-flasher/releases/latest)** |
| **Web Flasher (WebUSB)** | **Zero App Install** directly in Chrome, Edge, or Brave — supports zero-RAM `File.slice()` local `.zip` streaming, live `% · MB/s · ETA` progress, hotplug reconnect, multi-partition Fastboot, Samsung Odin, Sideload & Google Apps. | **[Launch Live WebUSB Site](https://muhib-karim.github.io/samsung-otg-flasher/)** |

---

## 4-Step Zero-Brick Flashing Workflow

<p align="center">
  <img src="docs/assets/workflow-poster.png" alt="Universal Android Flasher — 4-Step Zero-Brick Flashing Workflow" width="100%">
</p>

```mermaid
flowchart LR
    S1["1. Connect USB\n29 OEM/Chipset VIDs\nAuto ADB / Fastboot / Odin"] --> S2["2. Choose OS + GApps\n12 Live Catalogs + Treble GSI\nLive LineageWiki Spec"]
    S2 --> S3["3. Flash Recovery\nSHA-256 Verified\nOdin v3/v4 or Multi-Part Fastboot"]
    S3 --> S4["4. Install OS + GApps\nUSB OTG / WebUSB Sideload\nLive MB/s & ETA"]
    S4 --> OK["Status 0 Complete\nNever Re-Lock Guard"]
```

| Step | What Universal Android Flasher Automates |
| :--- | :--- |
| **Step 1 · Connect** | Detects model, exact case codename, CPU ABI (`arm64`/`arm`), A/B slots, Project Treble status, bootloader lock state, and live `LineageWiki` hardware spec (`boot` + `dtbo` + `vendor_kernel_boot` + `vendor_boot`, stock firmware baseline, and button combos). Includes built-in **Motorola `oem get_unlock_data` / Sony `oem unlock 0xKEY`** tools and **Shizuku** auto USB-C host switching. |
| **Step 2 · Choose OS** | Searches **12 live official OS catalogs + Project Treble GSI** in parallel (plus live **38-OEM / 370+ device** search). Color-coded **Google Apps / MicroG** badges prevent double-flashing or missing Play Store before first boot, with **1-tap "Add Google Apps Only"** for already-flashed LineageOS phones. |
| **Step 3 · Recovery** | Downloads and verifies **SHA-256** checksums with multi-mirror failover, flashes all required Fastboot boot-stack partitions in order (or Samsung `RECOVERY` using `samloader-rs`/`odin4`-compliant `(0x67, 0x00)` close framing), then collapses cleanly into `✓ Step 3 Complete` so only one green action button is visible at a time. |
| **Step 4 · Install** | Guides Format Data → `Apply from ADB` (with plain-English reassurance for normal `47%` pauses and `[liblp]` dynamic partition creation), streams OS `.zip` + optional **MindTheGapps** (Stage 4B with A/B slot reboot prompt & signature prompt guidance), and shows live `% · MB/s · ETA` inline inside the active step. |

---

## 12 Live OS Ecosystems + Universal Treble GSI

<p align="center">
  <img src="docs/assets/ecosystems-poster.png" alt="Universal Android Flasher — 12 Live Official OS Ecosystems &amp; 38+ OEMs" width="100%">
</p>

Connect any supported phone — or browse our live **38-OEM / 370+ device** directory — to discover every compatible official build automatically:

| # | OS Ecosystem | Google Apps Policy | Coverage & Verification |
| :--- | :--- | :--- | :--- |
| 1 | **LineageOS** | `Optional MindTheGapps` | 38 OEMs · 370+ official devices · SHA-256 verified + auto multi-part boot stack |
| 2 | **LineageOS for microG** | `MicroG + F-Droid Built-In` | Official `.sha256sum` verified recovery + OS `.zip` |
| 3 | **/e/OS** | `MicroG + App Lounge Built-In` | 298 official devices · SHA-256 verified · sorted Android version descending |
| 4 | **Evolution X** | `Google Play Built-In` | Android 16/15 · live `recovery.img` / multi-image boot stack + SHA-256 `.zip` |
| 5 | **DerpFest** | `Google Play Built-In` | 269+ devices (Nothing, Realme, Xiaomi, Pixel, OnePlus, Motorola, ASUS) |
| 6 | **Project Infinity X** | `Google Play Built-In` | Android 17/16 across Infinix, Tecno, Realme, Samsung, Xiaomi, Pixel, Nothing |
| 7 | **AxionAOSP** | `Google Play Built-In` | Android 16 GMS across Tecno, Infinix, Realme, Nothing, Xiaomi, Pixel, OnePlus |
| 8 | **Paranoid Android** | `Google Play Built-In` | Official AOSPA updates API with `recovery_sha256` |
| 9 | **crDroid** | `Optional MindTheGapps` | Android 16 & 15 official OTA feeds with SHA-256 |
| 10 | **PixelOS** | `Google Play Built-In` | Official Android 16/15/archive builds clearly badged |
| 11 | **GrapheneOS** | `Sandboxed Google Play` | Google Pixel exclusive · safe bootloader re-lock guidance |
| 12 | **Project Treble AOSP GSI** | `GApps or Vanilla` | SHA-256 verified Android 16 GSI (`fastbootd` + AVB0 `--disable-verity`) for thousands of unlockable Treble Android 9–16 devices |

---

## Verified Real-World Hardware Test

End-to-end phone-to-phone flash verified on physical hardware:

| Metric | Measured Result |
| :--- | :--- |
| **Target Device** | **Samsung Galaxy S10+** (`SM-G975F` / `beyond2lte`) |
| **Host Device** | **Samsung Galaxy S23 Ultra** running **Universal Android Flasher** over USB-C OTG |
| **Migration** | Stock One UI 4.1 (Android 12, `G975FXXSGHWC1`) → **Official LineageOS 23.2 (Android 16, `2026-12-05`)** |
| **Recovery Flash** | `recovery.img` (`67.6 MB`) flashed over Odin/LOKE v3 in **`~15s`** |
| **OS Sideload** | `lineage-23.2-20261205-nightly-beyond2lte-signed.zip` (`1.17 GB`) streamed at **`5.4 MB/s`** |
| **On-Device Verification** | Signature verified **`192.5s (result 0)`** → dynamic partitions written → **`script succeeded: result was [1.000000]`** → **`Install completed with status 0`** |

> Full supported brand/model tables & community test submissions: **[COMPATIBILITY.md](COMPATIBILITY.md)** · **[Submit a Device Test Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md)**

---

## Regional, Brand & Anti-Brick Safety Engine

Every major regional lock and brick vector is enforced in code and documented in **[SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)**:

- **Hard-Denylisted Critical Partitions:** Blocks writes to `SBOOT`, `CM`, `PARAM`, `EFS`, `PIT`, `BOTA0-2`, `XBL`, `ABL`, `TZ`, `MODEM`, `PRELOADER`, `LK`, `NVRAM`, `NVDATA`, and `PROINFO` across Samsung Odin and Fastboot.
- **Samsung Regional & Firmware Guards:** Hard-blocks North American (`U`/`U1`/`W`) & Japanese (`SC-`/`SCG`/`SCV`/`J`/`D`) carrier-locked models; detects **Samsung One UI 8 (Stock Android 16)** bootloader lockdown; warns HK/Taiwan/China Snapdragon (`0`) owners never to cross-flash Exynos (`F`/`B`/`N`); guides KG `Prenormal → Checking`, One UI 3+ USB-plugged Recovery combos, SW REV anti-rollback, and full `CSC_*` vs `HOME_CSC` stock restore.
- **25+ Global OEM Rules:** Surfaces Xiaomi HyperOS Mi Community quotas & **never re-lock China hardware on Global ROM** hard-brick guard, OPPO/Realme Deep Testing, Motorola & Sony unlock portals, Fairphone IMEI unlock codes, Verizon/AT&T Pixel & carrier locks, Vivo/Huawei/Honor/LG/ASUS lock notices, A/B slot reboot rules, and the universal **NEVER re-lock bootloader on unsigned Custom OSes** rule.

---

## Architecture

| Module | Purpose |
| :--- | :--- |
| `packages/loke-protocol-ts` & `android/loke-protocol` | Samsung Odin/LOKE v3/v4 wire protocol (`0x64`–`0x67`), UFS (`4096 B`)/MMC (`512 B`) PIT codec, SW REV anti-rollback validator, and controlled allowlisted partition writer. |
| `packages/mode-switcher-ts` & `android/mode-switcher` | 29-VID universal USB classifier, persisted AOSP 524-byte ADB RSA auth, ADB Device Inspector (CPU ABI, A/B, Treble, VNDK, dynamic partitions), multi-partition Fastboot + `fastbootd` + AVB0 `vbmeta` + OEM unlock key client, Samsung `AT+SUDDLMOD`, and `sideload-host` streaming engine. |
| `packages/os-catalog-ts` & `android/os-catalog` | 25+ OEM `DeviceRegistry`, live `LineageWiki` YAML hardware spec parser, 38-OEM/370+ device directory, 12 live OS parsers + Project Treble GSI + MindTheGapps resolver, and Pre-Flight Safety Engine. |
| `android/app` | Native Kotlin + Jetpack Compose Phone-to-Phone USB OTG APK with Shizuku auto USB-C host switching, SAF Download Folder manager, automatic SHA-256 in-app updater, and About/Feedback/License UI. |
| `apps/web-flasher` | React + Vite WebUSB Installer deployed to GitHub Pages with zero-RAM local file streaming and live release download stats. |

### Build & Test Locally

```bash
npm install
npm run build
npm run typecheck
npm run test
```

```bash
cd android
gradle :loke-protocol:test :mode-switcher:test :os-catalog:test :app:testDebugUnitTest :app:assembleRelease
```

---

## Feedback, Bugs & Contributions

- **Report a Bug / Issue:** [Open a Bug Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=bug_report.md)
- **Tested on Another Phone?** [Submit a Device Test Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md)
- **Docs & Policies:** [CHANGELOG.md](CHANGELOG.md) · [SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md) · [SECURITY.md](SECURITY.md) · [CONTRIBUTING.md](CONTRIBUTING.md)

---

## License & Mandatory Attribution

**Copyright © 2026 Muhib Karim**

Licensed under the **[Apache License 2.0](LICENSE)** with mandatory **[NOTICE](NOTICE)** attribution.

> **Credit Required:** If you use, modify, fork, embed, or redistribute this project (in source or binary form), you **MUST** give credit to **Muhib Karim**, link back to https://github.com/muhib-karim/samsung-otg-flasher, and keep the [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE) files intact in accordance with Apache License 2.0 Section 4(d).
