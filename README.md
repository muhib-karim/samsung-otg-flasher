# OTG OS Flasher (`v0.6.0`)

**Universal Earth-Wide Android & Samsung OS Installer** — connect **any** unlockable Android phone across **38+ OEMs & 29 USB vendor/chipset IDs** and automatically discover every available official OS across **12 live OS ecosystems + Universal Project Treble GSI** (**LineageOS**, **LineageOS for microG**, **/e/OS**, **Evolution X**, **DerpFest**, **Project Infinity X**, **AxionAOSP**, **Paranoid Android**, **crDroid**, **PixelOS**, **GrapheneOS**, and **AOSP Treble GSI**), with automatic multi-partition Fastboot boot-stacks, per-OS Google Apps/MicroG rules, and global regional anti-brick guards — via **Web Flashing (Browser WebUSB · zero install)** OR **Phone-to-Phone Android OTG App**.

### Two Ways to Flash (Choose Either!)
- **Option A — Web Flashing (Browser WebUSB · Zero Install):** https://muhib-karim.github.io/samsung-otg-flasher/ *(Chrome, Edge, or Brave — supports all 12 OS catalogs + Treble GSI, live 38-OEM/370+ device search, multi-partition Fastboot, zero-RAM local streaming, live speed/ETA, Samsung Odin, Sideload & Google Apps!)*
- **Option B — Android Phone-to-Phone OTG App (.apk):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest *(Zero browser CORS limits across all 12 catalogs + Treble GSI, Shizuku auto USB-C host switching, built-in Motorola/Sony unlock key tools, custom Download Folder & automatic in-app updates!)*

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

## Designed for Every Unlockable Android Phone on Earth (`v0.6.0`)

1. **Auto-Discovers 12 Official Live OS Ecosystems + Universal Project Treble GSI:**
   - Queries **12 live upstream OS catalogs in parallel** (with case-aware codename resolution for Nothing `Spacewar`/`Pacman`, Realme `RMX*`, Infinix `X6833B`, Tecno `LH7n`, ASUS `X00TD`!): **LineageOS** (38 OEMs / 370 devices), **LineageOS for microG**, **/e/OS** (298 devices), **Evolution X**, **DerpFest** (269+ devices), **Project Infinity X** (Infinix/Tecno/Realme/Samsung/Xiaomi/Pixel), **AxionAOSP**, **Paranoid Android**, **crDroid (16/15)**, **PixelOS**, **GrapheneOS** (Pixels), PLUS **Universal Project Treble AOSP GSI (`ponces/treble_aosp`)** for thousands of unlockable Treble phones worldwide without a dedicated ROM!
2. **Live `LineageWiki` Hardware Specs & Automatic Multi-Partition Fastboot Boot-Stacks:**
   - Live-fetches official device hardware specs (`_data/devices/{codename}.yml`) to automatically download, SHA-256 verify, and flash **multi-partition Fastboot boot-stacks** (`boot` + `dtbo` + `vendor_kernel_boot` + `init_boot` + `vbmeta` → `vendor_boot`/`recovery`) required by Google Pixel 6–9, Nothing, OnePlus, Motorola, Xiaomi, Fairphone, and Sony — plus `fastbootd` userspace GSI support, AVB0 `vbmeta --disable-verity`, and built-in **Motorola `oem get_unlock_data` & Sony/Motorola `oem unlock <KEY>`** tools!
3. **29 Global USB OEM/Chipset VIDs & 25+ Manufacturer Regional Safety Rules ([SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)):**
   - Auto-detects Samsung, Google, OnePlus, Motorola, Xiaomi/Redmi/POCO, Fairphone, Nothing/CMF, Sony, ASUS/ROG, Lenovo/ZUK, OPPO/Realme, Vivo/iQOO, Huawei/Honor, LG, HTC, ZTE/Nubia/RedMagic, Nokia/HMD, TCL, Sharp, Kyocera, Meizu, Razer, Nvidia, Amazon, **MediaTek (Tecno/Infinix/Itel/Ulefone/Doogee/Blackview/Unihertz)**, **Qualcomm**, **Unisoc**, and **Intel** — enforcing Samsung US/CA/Japan & One UI 8 blocks, Xiaomi HyperOS/China brick guards, OPPO/Realme Deep Testing notes, Vivo/Huawei/Honor/LG/ASUS lock notices, and universal **NEVER re-lock bootloader on unsigned Custom OSes** protection!
4. **Explicit Google Apps / MicroG Policy Enforcement & Chronological Non-Technical UX:**
   - Color-coded badges (`Google Play Built-In`, `Optional Google Apps`, `MicroG Built-In`, `Sandboxed GPlay`, `Universal Treble GSI`, `Auto N-Part Boot Stack`) with strict `Step 1 → Step 2 → Step 3 → Step 4 → Done` layout, inline `% · MB/s · ETA` progress, **1-tap "Add Google Apps Only"** shortcut, custom SAF Download Folder + Delete/Clear All, automatic SHA-256 in-app updates, and hard-denylisted critical partitions (`SBOOT`, `EFS`, `PIT`, `XBL`, `ABL`, `PRELOADER`, `LK`, `NVRAM`, `PROINFO`, etc.).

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
