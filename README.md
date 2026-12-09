# OTG OS Flasher (`v0.5.0`)

**Universal Multi-OS Android & Samsung Installer** — connect any supported phone and automatically discover **every available official OS** across **7 live OS ecosystems** (**LineageOS**, **LineageOS for microG**, **/e/OS**, **Evolution X**, **crDroid**, **PixelOS**, and **GrapheneOS**), complete with per-OS **Google Apps / MicroG** handling and regional/brand anti-brick safety guards — via **Web Flashing (Browser WebUSB · zero install)** OR **Phone-to-Phone Android OTG App**.

### Two Ways to Flash (Choose Either!)
- **Option A — Web Flashing (Browser WebUSB · Zero Install):** https://muhib-karim.github.io/samsung-otg-flasher/ *(Chrome, Edge, or Brave — supports all 7 OS catalogs, zero-RAM local file streaming, live speed/ETA, Samsung Odin, Fastboot, Sideload & Google Apps!)*
- **Option B — Android Phone-to-Phone OTG App (.apk):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest *(Zero browser CORS limits across all 7 catalogs including LineageOS for microG, Shizuku auto USB-C host switching, custom Download Folder & automatic in-app updates!)*

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0_(Attribution_Required)-blue.svg)](LICENSE)
[![Verified on Galaxy S10+](https://img.shields.io/badge/Verified_Hardware-Galaxy_S10%2B_(beyond2lte)-0E7A48.svg)](COMPATIBILITY.md)
[![Live WebUSB Installer](https://img.shields.io/badge/WebUSB-Live_App-0B5FFF.svg)](https://muhib-karim.github.io/samsung-otg-flasher/)
[![Latest Android APK](https://img.shields.io/badge/Android_OTG_APK-Latest_Release-0E7A48.svg)](https://github.com/muhib-karim/samsung-otg-flasher/releases/latest)

- **Live WebUSB Installer:** https://muhib-karim.github.io/samsung-otg-flasher/
- **Direct Android OTG App (Phone-to-Phone APK):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest
- **Regional, Brand & OS Safety Manual:** [SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)
- **Verified Hardware & Supported Models:** [COMPATIBILITY.md](COMPATIBILITY.md)
- **Changelog:** [CHANGELOG.md](CHANGELOG.md)
- **Report a Bug / Request a Device / Share Feedback:** [GitHub Issues](https://github.com/muhib-karim/samsung-otg-flasher/issues)

---

> [!CAUTION]
> **DISCLAIMER & RISK NOTICE — USE CAREFULLY AT YOUR OWN RISK**
>
> Unlocking bootloaders and flashing custom operating systems carries inherent risk, including **permanent erasure of all user data**, **permanent tripping of Samsung Knox (`0x1`)**, and potential **software or hardware bricking** if interrupted, unplugged mid-flash, or used on unsupported/carrier-locked variants.
>
> Always back up your important data before starting and read every on-screen warning carefully. This software is provided **"AS IS"**, without warranty of any kind. **Muhib Karim and contributors accept NO responsibility or liability** for any bricked devices, voided warranties, or data loss.

---

## Verified Real-World Hardware Test

**End-to-end phone-to-phone flash verified on physical hardware (zero computer):**

- **Target Phone:** Samsung Galaxy S10+ (`SM-G975F` / `beyond2lte`)
- **Host Phone:** Samsung Galaxy S23 Ultra running **OTG OS Flasher** (USB-C to USB-C cable)
- **Migration:** Stock One UI 4.1 (Android 12, `G975FXXSGHWC1`) → **Official LineageOS 23.2 (Android 16, `2026-12-05`)**
- **Measured Result:**
  - `recovery.img` (`67.6 MB`) flashed cleanly over Odin/LOKE v3 in **~15 seconds**
  - `lineage-23.2-20261205-nightly-beyond2lte-signed.zip` (`1.17 GB`) streamed over USB OTG `adb sideload` at **`5.4 MB/s`**
  - Recovery signature verification: **`192.5 s (result 0)`** → dynamic partition table created → **`script succeeded: result was [1.000000]`** → **`Install completed with status 0.`**

> Only `SM-G975F` (`beyond2lte`) has been physically flash-tested by the author so far. Support for **75+ mapped Samsung & Fastboot Android models** plus **200+ LineageOS & `/e/OS` devices** uses standard Odin/LOKE and AOSP Fastboot protocols — see [COMPATIBILITY.md](COMPATIBILITY.md) and please [submit a Device Test Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md) if you test another model!

---

## Designed for First-Time, Non-Technical Users (`v0.5.0`)

1. **Auto-Discovers ALL 7 Official OS Ecosystems Per Model (Not Just LineageOS!):**
   - Queries **7 live upstream OS catalogs in parallel** for your connected phone's exact codename: **LineageOS**, **LineageOS for microG**, **/e/OS**, **Evolution X** *(Google Play Store & Pixel features built-in!)*, **crDroid (Android 16 & 15)**, **PixelOS**, and **GrapheneOS** *(Google Pixels only)* — plus **Samsung Official Stock FUS/FOTA** return-to-stock info.
   - Each OS card displays clear color-coded ecosystem badges (**`Google Play Built-In`**, **`Optional Google Apps`**, **`MicroG Built-In`**, **`Sandboxed GPlay`**, **`✓ Verified`**, **`Archived`**) so first-time users know exactly what comes installed.
2. **Explicit Google Apps / MicroG Policy Enforcement:**
   - **LineageOS / crDroid:** Step 2 lets users choose **`Include Google Apps (MindTheGapps)`** or **`No Google Apps`**, auto-resolves CPU ABI (`arm64`/`arm`) + matching Android version (11–17) with SHA-256 verification, warns BEFORE first boot, guides **Step 4 → Step 4B** (with A/B vs non-A/B slot rules & `"Signature verification failed -> Tap YES"` reassurance), and includes a **1-tap "Add Google Apps Only"** shortcut!
   - **Evolution X / PixelOS:** Clearly marked **`Google Play Built-In`** — automatically prevents double-flashing MindTheGapps.
   - **/e/OS / LineageOS for microG:** Clearly marked **`MicroG Built-In`** — automatically prevents incompatible GApps flashes.
   - **GrapheneOS (Pixel):** Clearly marked **`Sandboxed Google Play`** with direct link to the official GrapheneOS Web Installer for bootloader-relockable AVB installs.
3. **Comprehensive Regional, Chipset & Brand Anti-Brick Guards ([SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)):**
   - **Samsung:** Hard-blocks permanently locked **North American (`U`/`U1`/`W`)** AND **Japanese (`SC-`/`SCG`/`SCV`/`J`/`D`)** carrier models; detects **Samsung One UI 8 (Stock Android 16)** global bootloader lockdown; warns **HK/Taiwan/China Snapdragon (`0`)** owners never to cross-flash Exynos (`F`/`B`/`N`) images; explains **KG Prenormal Wi-Fi unlock**, **One UI 3+ USB Recovery requirement**, **Exynos 9820 Android 12 baseline**, and **`CSC` vs `HOME_CSC`** stock restore!
   - **Xiaomi / Redmi / POCO:** Surfaces Global **Mi Community 7–30 day unlock wait**, China Mainland HyperOS limits, and **CRITICAL NEVER-RELOCK China-hardware on Global ROM brick warning**.
   - **Motorola / Sony / Fairphone / OnePlus / Pixel / ASUS:** Surfaces exact vendor unlock portals (Motorola, Sony IMEI, Fairphone unlock code), carrier locks (Verizon/AT&T Pixels, Japan Xperia, T-Mobile/Verizon OnePlus), ASUS unlock server shutdown, and the universal **NEVER re-lock bootloader on Custom ROMs** rule.
4. **Strict Chronological Step-by-Step UX & Zero-Brick Wire Safety:**
   - Strict `Step 1 → Step 2 → Step 3 → Step 4 → Done` layout with inline step-scoped `% · MB/s · ETA` progress, **only one active green primary button at a time** (Step 3 collapses when Step 4 activates), high-contrast Red/Amber/Blue/Green color coding, custom SAF Download Folder + per-OS Delete / Clear All storage management, automatic SHA-256 in-app updates, and hard-denylisted critical partitions (`SBOOT`, `CM`, `PARAM`, `EFS`, `PIT`, etc.).

---

## Universal Android Device Support

Even though this repository started as `samsung-otg-flasher`, the architecture is built for **all unlockable Android phones**:

- **Samsung Galaxy (Odin/LOKE v3/v4 + Recovery ADB Sideload):** Galaxy S8–S23, Note 8–20, A-series (`A34/A52/A52s/A53/A54/A71/A72`), Tab S5e/S6 Lite/S7/S7+ — automatically blocks North American (`U/U1/W`) & Japanese (`SC-/J/D`) carrier-locked variants and detects Samsung One UI 8 (Stock Android 16) bootloader lockdown.
- **Standard Fastboot Android Brands (AOSP Fastboot + Recovery ADB Sideload):** Google Pixel (4a–9 series, Fold, Tablet), Fairphone (3/4/5), Nothing (1/2/2a), OnePlus (7–12, Nord), Xiaomi / POCO / Redmi, Motorola (Edge / Moto G), Sony Xperia (1/5 III–V), ASUS (Zenfone 8–10), plus **any generic ADB/Fastboot Android device** dynamically resolved against all **7 live official OS catalogs**!

Full matrix & regional rules: **[COMPATIBILITY.md](COMPATIBILITY.md)** · **[SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)**

---

## Monorepo Architecture

- `packages/loke-protocol-ts` & `android/loke-protocol`: Samsung Odin/LOKE v3/v4 wire protocol (`0x64`–`0x67`), UFS/MMC PIT codec, anti-rollback validator, and controlled allowlisted partition writer.
- `packages/mode-switcher-ts` & `android/mode-switcher`: Multi-vendor USB classifier (11+ vendor VIDs + universal Android ADB/Fastboot class filters), persisted AOSP 524-byte ADB RSA auth, ADB Device Inspector, AOSP Fastboot Client, Samsung CDC-ACM `AT+SUDDLMOD`, and `sideload-host` engine.
- `packages/os-catalog-ts` & `android/os-catalog`: Universal `DeviceRegistry` (75+ mapped + dynamic pass-through), live LineageOS / `/e/OS` / crDroid / Samsung FOTA parsers, and consumer Pre-Flight Safety Engine.
- `android/app`: Native Kotlin + Jetpack Compose Phone-to-Phone USB OTG APK with Shizuku auto USB-C host switching, SAF Download Folder manager, automatic SHA-256 in-app updater, and About/Feedback/License UI.
- `apps/web-flasher`: React + Vite WebUSB Installer deployed to GitHub Pages.

---

## Build & Verify Locally

```bash
npm install
npm run build
npm run typecheck
npm run test
```

Android (Gradle 8.10.2 / JDK 17 — automated via GitHub Actions):
```bash
cd android
gradle :loke-protocol:test :mode-switcher:test :os-catalog:test :app:testDebugUnitTest :app:assembleRelease
```

---

## Feedback & Issues

- **Found a bug or UX confusion?** 👉 [Open a Bug Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=bug_report.md)
- **Tested on a new phone model?** 👉 [Submit a Device Test Report](https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md)
- **Feature idea or general feedback?** 👉 [Start an Issue](https://github.com/muhib-karim/samsung-otg-flasher/issues/new)

---

## License & Mandatory Attribution

**Copyright © 2026 Muhib Karim**

Licensed under the **[Apache License 2.0](LICENSE)** with mandatory **[NOTICE](NOTICE)** attribution.

> **Credit Required:** If you use, modify, fork, embed, or redistribute this project (in source or binary form), you **MUST** give credit to **Muhib Karim**, link back to https://github.com/muhib-karim/samsung-otg-flasher, and keep the [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE) files intact in accordance with Apache License 2.0 Section 4(d).
