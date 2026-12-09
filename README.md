# OTG OS Flasher (`v0.3.0`)

Open-source **Universal Android & Samsung OS Installer** — available both as a **Phone-to-Phone Android USB OTG App** and a **Browser WebUSB Installer**.

- **Live WebUSB Installer:** https://muhib-karim.github.io/samsung-otg-flasher/
- **Android OTG App (Phone-to-Phone APK):** https://github.com/muhib-karim/samsung-otg-flasher/releases/latest

[![MIT License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

## Supported Devices (`v0.3.0`)
1. **All Samsung Galaxy Families (Odin / Loke v3 + ADB Sideload):**
   - Galaxy S8–S24, Note 8–20, A-series, Tab S-series with automatic codename canonicalization (`beyond2` → `beyond2lte`, etc.) and series-accurate button combos (`Vol Down + Bixby` vs `Vol Up + Vol Down`).
   - Automatically detects and warns on North American carrier-locked Snapdragon variants (`SM-G975U/U1/W`, etc.) whose bootloaders cannot be unlocked.
2. **All Standard Fastboot Android Phones (AOSP Fastboot + ADB Sideload):**
   - Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi/Redmi/POCO, Sony, ASUS, Lenovo, OPPO & any generic USB ADB/Fastboot Android device.
   - Supports **1-tap `fastboot flashing unlock`**, safe allowlisted `recovery` / `vendor_boot` / `boot` flashing, and automatic `reboot-recovery` → USB `adb sideload`.

## Key Features
- **Plug & Auto-Detect:** Automatically identifies the connected phone, checks bootloader unlock status, and fetches live official **LineageOS** & **/e/OS** releases with mandatory **SHA-256 verification** and automatic **multi-mirror failover**.
- **Clean Consumer 3-Step Flow:** Connect Phone → Choose Android OS → 1-Click Install (single clean Erase & Install dialog; no raw `ro.boot.*` jargon; 20% host battery threshold; Shizuku automatic USB-C Host + Power Source switching on Android).
- **Zero-Brick Hardware Guards:** Hard-denylists critical bootloader/modem/EFS/PIT partitions across both Samsung Odin and Fastboot, enforces UFS/MMC capacity bounds and anti-rollback checks, and includes built-in **in-app updates** signed with a permanent release certificate.

## Monorepo Layout
- `packages/loke-protocol-ts` & `android/loke-protocol`: Samsung Odin/Loke v3/v4 wire protocol, UFS/MMC PIT codec, anti-rollback & controlled `RECOVERY`-only `0x66` writer.
- `packages/mode-switcher-ts` & `android/mode-switcher`: Multi-vendor USB classifier (11 Android VIDs + generic ADB/Fastboot), AOSP 524-byte ADB RSA auth, ADB Device Inspector, **AOSP Fastboot Client**, Samsung CDC-ACM `AT+SUDDLMOD`, and `sideload-host` engine.
- `packages/os-catalog-ts` & `android/os-catalog`: Universal `DeviceRegistry`, live LineageOS / `/e/OS` / crDroid / Samsung FOTA parsers, and consumer Pre-Flight Safety Engine.
- `android/app`: Native Kotlin + Jetpack Compose Phone-to-Phone USB OTG APK with Shizuku auto USB-C host switching and built-in in-app updater.
- `apps/web-flasher`: React + Vite WebUSB Installer deployed to GitHub Pages.

## Build & Test
```bash
npm install
npm run build
npm run typecheck
npm run test
```
Android (Gradle 8.10.2 / JDK 17 — automated on GitHub Actions):
```bash
cd android
gradle :loke-protocol:test :mode-switcher:test :os-catalog:test :app:testDebugUnitTest :app:assembleRelease
```
