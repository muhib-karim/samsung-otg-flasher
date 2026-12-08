# Samsung OTG Flasher (`v0.2.0`)

Open-source **phone-to-phone Android USB OTG** + **WebUSB PWA** guided OS flasher and diagnostic workstation for Samsung Galaxy devices (built and verified around Galaxy S10+ `SM-G975F` / `beyond2lte`).

[![MIT License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

## What It Does (`v0.2.0`)

1. **Connect & Auto-Inspect (USB-C OTG / ADB):**
   - Persisted AOSP **524-byte `RSAPublicKey`** + PKCS#1 v1.5 SHA-1 DigestInfo ADB authentication (zero repeat RSA prompts after first "Always allow").
   - Unrooted ADB Device Inspector reads `ro.product.device` (`beyond2lte`), `ro.boot.em.model` (`SM-G975F`), `ro.boot.bootloader`, `ro.build.version.release`, CSC, battery %, lock state, accounts, and Device Owner status.
   - Detects **Samsung (`0x04E8`)** (ADB, Download Mode `0x685D/0x68C3/0x6601`, Stock CDC-ACM Data `0x0A` for `AT+SUDDLMOD=0,0\r`) AND **Google Recovery (`0x18D1:0x4EE7`)**!
2. **Live Internet OS Catalog & SHA-256 Downloader:**
   - Queries official upstream APIs live for the connected phone:
     - **LineageOS v2 API** (Tier 1 — e.g., LineageOS 23.2 / Android 16, SHA-256 on both `recovery.img` and signed OTA `.zip`)
     - **/e/OS v2 API** (Tier 1 — sorted Android 15 first ahead of Android 13, SHA-256 on both recovery + OTA)
     - **crDroid OTA JSON** (Tier 2 — APK Advanced)
     - **Official Samsung Stock FOTA XML** (`User-Agent: Kies2.0_FUS`, exact model lock, `HOME_CSC` bootloop guard when reverting from Custom OS)
   - Resumable streaming host downloader with free-space check and mandatory SHA-256 verification before touching USB.
3. **Zero-Brick 9-Gate Safety Checklist:**
   - Enforces codename/model identity lock, Stock Android 12 firmware baseline, dual battery >= 50% (covers `bota0/1/2` first-reboot firmware updates), host storage headroom, SHA-256 integrity, anti-rollback, and explicit visual Download Mode checkpoints (`KG STATUS: CHECKING`, `OEM LOCK: OFF (U)`, `FRP LOCK: OFF`, Knox `0x1` consent) since unrooted ADB cannot read SELinux-protected KG/FRP partitions.
4. **Hardened Hybrid Flash Pipeline (`RECOVERY`-only Loke `0x66` + USB OTG `adb sideload`):**
   - Loke v3/v4 controlled writer strictly allowlisted to `RECOVERY` (67.6 MB, `--no-reboot`); critical bootloader/identity partitions (`SBOOT`, `CM`, `PARAM`, `EFS`, `PIT`, `BOTA0/1/2`) are hard-blocked.
   - Implements Exynos S10 `"Gadget Serial"` trailing 0-byte control ZLP, `<=16 KiB` Linux `usbfs`-safe Android bulkOut loops, true UFS `4096 B` / MMC `512 B` PIT capacity overflow guards, `30 MiB` slice staging / `128 KiB` slice alignment / `120 s` commit timeout, optional `DVIF` with FIFO drain, and dry-run simulation.
   - Full AOSP `sideload-host:<size>:65536` random-access streaming engine with truthful `"DONEDONE"` / `"FAILFAIL"` handling (always prompts visual `"Install completed with status 0"` check before reboot).

## Honest Samsung Hardware Boundaries
- **Bootloader Unlock (once per device for Custom OS):** Requires physical `Vol Down + Bixby` + USB → long-press `Vol Up` (wipes all user data and permanently fuses Knox `0x1`).
- **Recovery Handoff:** Immediately after `RECOVERY` flashes (`--no-reboot`), hold `Vol Down + Power` (8–10s) → immediately switch to `Vol Up + Bixby + Power` while keeping an active USB host connected.
- **USB-C Cable Note:** Exynos 9820 Download Mode (`sboot`) requires host `power_role=source` + `data_role=host` (`Charge connected device = ON`); if a direct e-marked C-to-C cable drops out in Download Mode, a **USB-C OTG adapter + USB-A-to-C cable** makes host enumeration 100% deterministic.

## Monorepo Layout
- `packages/loke-protocol-ts` & `android/loke-protocol`: Odin/Loke v3/v4 wire protocol, UFS/MMC PIT codec, anti-rollback & controlled `RECOVERY`-only `0x66` writer.
- `packages/mode-switcher-ts` & `android/mode-switcher`: Dual-VID (`0x04E8` + `0x18D1`) classifier, AOSP 524-byte ADB RSA auth, ADB Device Inspector, `AT+SUDDLMOD=0,0`, and `sideload-host` engine.
- `packages/os-catalog-ts` & `android/os-catalog`: Live LineageOS / `/e/OS` / crDroid / Samsung FOTA catalog parsers & 9-gate Pre-Flight Safety Engine.
- `android/app`: Native Kotlin + Jetpack Compose USB OTG APK (signed APK published on GitHub Releases).
- `apps/web-flasher`: React + Vite WebUSB PWA (with S10+ Demo Mode & online catalog).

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

### APK Signing & Seamless In-Place Updates
- Releases from `v0.2.1+` are built as non-debuggable (`debuggable=false`, `usesCleartextTraffic=false`) signed Release APKs (`:app:assembleRelease`) with **zero keys committed to Git**.
- Configure repository secrets (`ANDROID_KEYSTORE_B64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) under **Settings → Secrets and variables → Actions** so every release shares your permanent private signing certificate and updates seamlessly in-place.
- Forks and pull requests without secrets automatically fall back to an ephemeral `CN=Samsung OTG Flasher` CI certificate so builds stay green.
