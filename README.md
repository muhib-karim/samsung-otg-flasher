# OTG OS Flasher (`v0.4.1`)

**Universal Open-Source Android & Samsung OS Installer** — flash official **LineageOS** (+ optional **Google Apps / MindTheGapps**) & **/e/OS** (MicroG built-in) directly via **Web Browser (WebUSB — zero app install)** OR **Phone-to-Phone Android OTG App**.

### Two Ways to Flash (Choose Either!)
- **Option A — Web Flashing (Browser WebUSB · Zero Install):** https://muhib-karim.github.io/samsung-otg-flasher/ *(Chrome, Edge, or Brave on Android, ChromeOS, Linux, macOS, or Windows — supports zero-RAM local file streaming, live speed/ETA, Samsung Odin, Fastboot, Sideload & Google Apps!)*
- **Option B — Android Phone-to-Phone OTG App (.apk):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest *(Zero browser CORS limits, Shizuku auto USB-C host switching, custom Download Folder & automatic in-app updates!)*

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0_(Attribution_Required)-blue.svg)](LICENSE)
[![Verified on Galaxy S10+](https://img.shields.io/badge/Verified_Hardware-Galaxy_S10%2B_(beyond2lte)-0E7A48.svg)](COMPATIBILITY.md)
[![Live WebUSB Installer](https://img.shields.io/badge/WebUSB-Live_App-0B5FFF.svg)](https://muhib-karim.github.io/samsung-otg-flasher/)
[![Latest Android APK](https://img.shields.io/badge/Android_OTG_APK-Latest_Release-0E7A48.svg)](https://github.com/muhib-karim/samsung-otg-flasher/releases/latest)

- **Live WebUSB Installer:** https://muhib-karim.github.io/samsung-otg-flasher/
- **Direct Android OTG App (Phone-to-Phone APK):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest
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

## Designed for First-Time, Non-Technical Users (`v0.4.1`)

1. **Explicit Google Apps Choice for Every OS, Variant & Device (`v0.4.1`):**
   - **LineageOS / crDroid:** Clearly lets users choose **`Include Google Apps (MindTheGapps — Play Store, Gmail, Maps)`** or **`No Google Apps (Pure De-Googled)`** right in Step 2, auto-resolves the exact official `MindTheGapps` package matching the OS's Android version (11–17) and device CPU architecture (`arm64` / `arm`) with **SHA-256 verification**, warns users BEFORE first boot, automatically guides **Step 4B (OS → MindTheGapps)** with A/B vs non-A/B slot instructions and `"Signature verification failed -> Tap YES"` reassurance, and includes a **1-tap "Add Google Apps Only"** shortcut if you're already running LineageOS!
   - **/e/OS:** Clearly labeled **`Built-In MicroG + App Lounge`** and automatically blocks flashing incompatible MindTheGapps on top.
2. **Strict Chronological Step-by-Step Flow (`Step 1 → Step 2 → Step 3 → Step 4 → Done`):**
   - **Step 1 — Connect Target Phone:** Auto-detects model, protocol (`Samsung Odin` or `Android Fastboot`), bootloader lock state, and hardware test badge; includes Shizuku automatic USB-C Host + Power Source switching on Android and contextual guided Bootloader Unlock if locked.
   - **Step 2 — Choose Operating System & Storage:** Live official **LineageOS** & **/e/OS** releases with mandatory **SHA-256 verification**, automatic multi-mirror failover, custom Download Folder picker (SAF), and per-OS **Delete** / **Clear All** storage management.
   - **Step 3 — Install Custom Recovery:** Collapses cleanly into `✓ Step 3 Complete` the moment Step 4 starts — **only one active green primary button** is ever shown at a time.
   - **Step 4 — Finish Installing OS in Custom Recovery:** Step-by-step guided handoff (with explicit Samsung hardware button-hold warnings + `--no-reboot` manual fallback + plain-English reassurance for normal `[liblp]` and `47%` verification pauses) and **live progress/ETA directly inside the step that triggered it**.
2. **High-Contrast Color Coding:**
   - **Red** = irreversible warnings, data wipe, disclaimer, errors, carrier-locked blocks, Delete/Cancel.
   - **Amber** = cautions, locked bootloader unlock flow, hardware button holds, untested-model notice.
   - **Blue** = active progress bars, step instructions, normal-log reassurance.
   - **Green** = verified status, completed steps, single primary action button, success!
3. **Zero-Brick Hardware Protections:**
   - Hard-denylists critical bootloader/modem/EFS/PIT partitions (`SBOOT`, `CM`, `PARAM`, `EFS`, `PIT`, `BOTA0-2`, etc.) on both Samsung Odin and Fastboot.
   - Enforces exact UFS (`4096 B`) / MMC (`512 B`) PIT capacity checks, `samloader-rs` / `odin4` compliant `(0x67, 0x00)` session-close before reboot, per-slice `(0x66, 0x00)` framing, and mandatory on-disk SHA-256 verification.
   - Built-in automatic **in-app updates** verified via SHA-256 and signed with a permanent release certificate.

---

## Universal Android Device Support

Even though this repository started as `samsung-otg-flasher`, the architecture is built for **all unlockable Android phones**:

- **Samsung Galaxy (Odin/LOKE v3/v4 + Recovery ADB Sideload):** Galaxy S8–S23, Note 8–20, A-series (`A34/A52/A52s/A53/A54/A71/A72`), Tab S5e/S6 Lite/S7/S7+ — automatically blocks North American carrier-locked Snapdragon variants (`U/U1/W`).
- **Standard Fastboot Android Brands (AOSP Fastboot + Recovery ADB Sideload):** Google Pixel (4a–9 series, Fold, Tablet), Fairphone (3/4/5), Nothing (1/2/2a), OnePlus (7–12, Nord), Xiaomi / POCO / Redmi, Motorola (Edge / Moto G), Sony Xperia (1/5 III–V), ASUS (Zenfone 8–10), plus **any generic ADB/Fastboot Android device** dynamically resolved against official LineageOS & `/e/OS` APIs!

Full list & verified status: **[COMPATIBILITY.md](COMPATIBILITY.md)**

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
