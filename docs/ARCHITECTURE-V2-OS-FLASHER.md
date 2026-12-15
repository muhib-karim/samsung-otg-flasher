# Hardened Research Analysis & Zero-Brick Architecture Blueprint: Phone-to-Phone Internet OS Flasher (`universal-android-flasher`)

> **Executive Summary:** Phone-to-phone internet OS flashing ("plug in phone → pick a verified OS from the internet → guided flash") is **achievable in 2026** for the Samsung Galaxy S10+ (`SM-G975F` / `SM-G975F/DS` / `beyond2lte`) using a hybrid **Loke v3/v4 (`RECOVERY`-only in Download Mode) + USB OTG `adb sideload` (full signed OS `.zip`)** pipeline backed by live, SHA-256-verified internet catalogs (**LineageOS 23.2 / Android 16**, **/e/OS 4.5.1 / Android 15**, plus **Official Samsung Stock** as a full-CSC recovery anchor). Following an independent adversarial brick-risk audit of 14 verified failure modes, this blueprint locks down **every hardware, protocol, SELinux, and recovery-handoff edge case** before a single write byte is coded or tested on your S10+.

---

## 1. Live Internet OS Catalogs Verified for Galaxy S10+ (`beyond2lte`)

Queried live on **2026-12-09** and audited for schema/integrity edge cases:

| Tier | OS / Firmware | Android Ver | Latest Verified Build (`beyond2lte`) | Live Upstream API Endpoint | Catalog Rules & Integrity |
| :-: | :--- | :---: | :--- | :--- | :--- |
| **Tier 1** *(Full Auto-Verified)* | **LineageOS 23.2** *(Official by Linux4)* | **Android 16** | `2026-12-05` (`nightly`, 1.17 GB) | `https://download.lineageos.org/api/v2/devices/beyond2lte/builds` | Direct CDN + SHA-256 for BOTH `recovery.img` (67.6 MB) and signed OTA `.zip` (`1.17 GB`). Official wiki installs **only `RECOVERY`** in Download Mode; the OTA `.zip` handles `vbmeta`, `dtb`, `dtbo`, and `super_empty` inside recovery. |
| **Tier 1** *(Full Auto-Verified)* | **/e/OS 4.5.1** *(De-Googled + MicroG)* | **Android 15** *(also A13)* | `4.5.1-a15` (`2026-11-18`, 1.55 GB, Nov 2026 patch) | `https://images.ecloud.global/api/v2/devices/beyond2lte/downloads` | **Sort rule required:** `builds[0]` is Android 13 (`4.5.1-t`, `2026-11-20`); catalog MUST sort by `android_version DESC, datetime DESC` so users get Android 15 (`a15`) instead of an accidental A13 downgrade. SHA-256 on both `recovery-e-*.img` & `.zip`. |
| **Tier 2** *(APK Advanced)* | **crDroid 12.9 / 11.10 / 10.13** | **Android 16 / 15 / 14** | `v12.9` (`2026-04-26`, 1.38 GB) | `https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/{16.0,15.0,14.0}/beyond2lte.json` | OTA JSON includes SHA-256 for `.zip` ONLY — its SourceForge `recovery.img` URL lacks a JSON SHA-256 and uses SourceForge 302 redirects (breaks browser CORS). APK-only with explicit recovery/signature warnings; never silently use TWRP (lacks retrofit dynamic partition support). |
| **Recovery Anchor** | **Official Samsung Stock** *(Full Return-to-Stock)* | **Android 12** *(One UI 4.1)* | `SM-G975F`: `XSA` `G975FXXSGHWC1` / `DBT` `G975FXXSGHWC2` (Bit `G`) | `https://fota-cloud-dn.ospserver.net/firmware/{CSC}/{MODEL}/version.xml` *(requires `User-Agent: Kies2.0_FUS`)* + Samsung FUS (`NF_SmartDownloadBinaryInform.do`) | Exact `MODEL` match required (`SM-G975F` ≠ `SM-G975N`). **Mandatory `CSC` (NOT `HOME_CSC`)** when reverting from Custom OS (see Threat #4). Requires **16 GB free host storage** & verified rock-solid OTG cable (or PC). |

---

## 2. Real-World Hardware & Protocol Landmines Solved by This Audit

### A. Android USB OTG & Samsung S10+ (`"Gadget Serial"`) Protocol Requirements
Verified against primary sources (`topjohnwu/samloader-rs`, `Benjamin-Dobell/Heimdall`, `LineageOS/android_device_samsung_exynos9820-common`, and our live S23U ↔ S10+ trace):

1. **Mandatory ZLP After Control Packets on S10 (`"Gadget Serial"`):**
   - Exynos S10 Download Mode advertises USB product `"Gadget Serial"` and **requires a trailing 0-byte USB bulk-OUT ZLP after every 1024-byte control packet** (`0x64`, `0x65`, `0x66`, `0x67`, including reboot), and **must NOT** send ZLPs after data chunks.
   - `bulkIn` must retry on 0-byte ZLP responses and always use `>=512`-byte buffers (never 4/8/20/24-byte raw `bulkTransfer` buffers, which trigger Linux xHCI `-EOVERFLOW`).
2. **Android `usbfs` Chunked `bulkOut`/`bulkIn` Loop (16 KiB Safe Transfers):**
   - Android `UsbDeviceConnection.bulkTransfer()` cannot reliably push a single 1 MiB Loke data chunk in one syscall over Linux `usbfs` (kernel splits/rejects large buffers or returns partial byte counts). The transport layer MUST loop over partial reads/writes in `<=16 KiB` USB submissions and verify exact byte completion.
3. **Exact Loke v3/v4 `0x66` Wire-Format Invariants:**
   - `BeginSession (0x64/0x00)` sends protocol version **`0x05`** (not `0`), sleeps **`3 seconds` (`SESSION_SETUP_DELAY`)**, checks signed error/status (`STATUS_FAIL = 0xFFFFFFFF` and negative `LokeError`), and sends `PacketSize (0x64/0x05 = 0x100000)` when `protocol >= 2`.
   - `TotalBytes (0x64/0x02)` MUST be **`u64`** (supports >4 GiB stock `AP`).
   - `Slice (0x66/0x02)` rounds `slice_byte_count` **up to 128 KiB (`0x20000`)** (max staged slice `30 MiB` = `0x1E00000`), pads each `DataChunk` with zeros to negotiated `packet_size`, verifies every 8-byte `STREAMING_CHUNK_ACK (0x00, chunk_index)` with a **`120 s` slice commit timeout**, and sends the **unaligned** byte count in `SliceCommit (0x66/0x03)` (choosing `LegacyModem` vs `Unified` layout for `CP` partitions).
4. **Correct PIT Partition Size Formula (Critical Bug Fixed):**
   - On UFS Samsung devices like S10+ (`deviceType == 8`), PIT offset `+20` is `start_block` (LBA), **NOT** `blockSize`!
   - True partition capacity = `blockCount * (deviceType == 8 ? 4096L : deviceType == 2 ? 512L : 0L)`.
   - Overflow guard enforces `image.size <= partitionSizeBytes` strictly before sending a single chunk.
5. **Optional `DVIF` With Stale-FIFO Drain (Never Mandatory on 2019 Exynos `SM-G975F`):**
   - Many 2019 Exynos `sboot` builds do not support `DVIF` and reply `FAILunknown command` or time out, poisoning the USB IN FIFO ahead of `LOKE`.
   - `DVIF` MUST be best-effort only, with an explicit FIFO drain/discard loop until `"LOKE"` arrives (or skip `DVIF` on known 2019 Exynos models and verify identity via ADB + live PIT).
6. **Custom Recovery USB VID Changes to Google `0x18D1` (PID `0x4EE7`):**
   - LineageOS / `/e/OS` / crDroid recovery (`init.exynos9820.usb.rc`) switches USB gadget from Samsung `0x04E8` to **Google `0x18D1`, `PID 0x4EE7`**.
   - `device_filter.xml`, `SamsungUsbClassifier`, and `webusb.ts` MUST accept BOTH `0x04E8` and `0x18D1` (matching ADB interface `class=0xFF, subclass=0x42, protocol=0x01`) AND handle Android's per-PID USB permission re-prompt cleanly across mode transitions (`0x04E8:0x6860` → `0x04E8:0x685D` → `0x18D1:0x4EE7`).
7. **CDC-ACM `AT+SUDDLMOD=0,0\r` Uses Interface Class `0x0A` (CDC Data), Stock-Only:**
   - Must open interface class `0x0A` (CDC Data bulk endpoints), NOT `0x02/0x02` (CDC Control interrupt endpoint), and only advertise it when the target is on Samsung Stock One UI.
8. **USB-C-to-USB-C Power Role & Wake-Lock Persistence:**
   - Direct C-to-C between S23U and S10+ dropped when S23U was in `power_role=sink` (`Charge connected device = OFF`). Phase 1 MUST verify whether `power_role=source + data_role=host` keeps Download Mode alive on direct C-to-C — and recommend a **USB-C OTG adapter + USB-A-to-C cable** whenever a direct C-to-C cable fails the read-only Download Mode test.
   - `OtgSessionService` wake-lock MUST NOT expire after 10 minutes during active downloads/flashes (use phase-scoped renewal + `FLAG_KEEP_SCREEN_ON`).

---

## 3. Complete Brick & Lockout Threat Model (Including Unrooted SELinux Realities)

We explicitly separate **Machine-Verified Gates** (genuinely readable without root via `uid=2000` ADB or Download Mode PIT) from **Mandatory Visual Checkpoints** (fields blocked by Android 12 SELinux that **must never** silently false-pass!):

| # | Threat / Lockout | Severity | Root Cause | Hard Engineering Gate |
| :-: | :--- | :---: | :--- | :--- |
| 1 | **Firmware Baseline Mismatch (Android 9/10/11 → Custom A15/A16)** | **CRITICAL** | LineageOS 23.2 / `/e/OS` 4.5.1 / crDroid **strictly require Stock Android 12 firmware** (`beyond2lte.yml`: `before_install: version: '12'`). Older firmware causes TEE/RIL failure or `bota0` failure. | **Machine Gate (ADB):** Require `ro.build.version.release >= 12` (or verified Android 12 `ro.boot.bootloader` revision `G`/`H`+) before allowing Custom OS flash. |
| 2 | **Bootloader Update During Sideload (`ships_fw: true` → `bota0/1/2`)** | **CRITICAL** | LineageOS 23.2 & crDroid OTA zips (`releasetools.py:70-103`) **do write** `sboot.bin`/`cm.bin`/`up_param.bin` to `bota0/1/2` during sideload, which `sboot` flashes to live bootloader on first reboot! Power loss there = hard brick. | **Machine + Pre-Reboot Gate:** Require **>=50% battery on BOTH phones** before starting AND explicitly warn user to keep S10+ powered/untouched through the entire first post-sideload reboot! |
| 3 | **Download Mode Hard Brick (`sboot`/`cm`/`efs`/`param`)** | **CRITICAL** | Corrupt bootloader/EFS write or PIT overflow in Download Mode. | **Custom OS Partition Allowlist:** Loke `0x66` ONLY writes `RECOVERY` (67.6 MB) in Custom OS mode; `SBOOT`, `CM`, `EFS`, `CPEFS`, `PARAM`, `PIT` are **hard-blocked**. Strict UFS `4096B * blockCount` size check. |
| 4 | **Stock Unbrick `HOME_CSC` Bootloop & Bootloader Exposure** | **CRITICAL** | LineageOS/crDroid hijack `omr` for `/metadata` + retrofit dynamic partitions + F2FS `inlinecrypt`. Reverting to Stock with `HOME_CSC` bootloops; Stock `BL` writes live `sboot` over 5–6 GB. | **Hard Rule:** Block `HOME_CSC` whenever reverting from Custom OS (force full `CSC` wipe); require **16 GB free host storage** + **verified zero-dropout OTG adapter/hub (or PC)** before Stock `BL+AP+CP+CSC` flashing. |
| 5 | **KG State (`Prenormal`) / `OEM LOCK: ON` Block** | **HIGH** | Unrooted ADB `uid=2000` **cannot** read `sys.oem_unlock_allowed` or Samsung vendor KG props (`knox.kg.state`) under Android 12 SELinux — empty string `""` would be a dangerous false-pass! | **Machine + Mandatory Visual Gate:** Read `ro.boot.flash.locked` via ADB (if `1`, guide Bootloader Unlock first), AND in Download Mode require explicit user checkbox confirmation of on-screen **`KG STATUS: CHECKING`** (not `Prenormal`) and **`OEM LOCK: OFF (U)`**. |
| 6 | **FRP / Screen Lock / Device Owner Lockout** | **HIGH** | `dumpsys account` cannot inspect `/dev/block/by-name/persistent` (real FRP partition) and misses Screen Lock / Samsung Find My Mobile / Device Owner (`dumpsys device_policy`). | **Machine Advisory + Mandatory Visual Gate:** Run `dumpsys account` + `dumpsys device_policy` over ADB (warn & block if accounts or Device Owner exist), guide removal of Screen Lock + Google/Samsung accounts, AND confirm **`FRP LOCK: OFF`** visually on Download Mode screen. |
| 7 | **Anti-Rollback & Model Prefix Mismatch** | **HIGH** | Custom ROMs overwrite `ro.build.version.incremental`, and `SM-G975F` vs `G975F` mismatched prefix check. | Read **`ro.boot.bootloader`** + **`ro.boot.em.model`** (strip `SM-` prefix) + `ro.product.device == "beyond2lte"`. Block if `firmware.bit < device.bit` or model mismatch (`SM-G975F` ≠ `SM-G975N`). |
| 8 | **`sideload-host` Silent Failure (`DONEDONE` Sent Even on Error!)** | **HIGH** | AOSP `minadbd` (`minadbd_services.cpp:279-292`) ALWAYS sends `"DONEDONE"` in `sideload-host` mode even when install FAILS, then immediately drops USB (`exit(error)`). Early close at ~47% is also normal! | **Never auto-declare success on `"DONEDONE"`!** Prompt user to visually verify **`"Install completed with status 0"`** on the S10+ recovery screen before tapping **`Reboot system now`**. Respect peer `CNXN.arg1` `maxdata`, 64 KiB random-access seeks, and indefinite user pause on signature prompts. |
| 9 | **Corrupt Downloads / Unverified Images / Irreversible Knox `0x1`** | **HIGH / PERMANENT** | Partial downloads, CORS redirects, or user unaware of Knox `0x1` permanent e-fuse + 512 GB data wipe. | Full on-disk **SHA-256 verification** + **4 GB / 16 GB free storage check** BEFORE entering Download Mode; explicit plain-English **Knox `0x1` & Full Wipe Consent Gate** before Bootloader Unlock. |

---

## 4. Truthful End-to-End Guided State Machine

Every automated USB step and every Samsung-hardware-enforced physical step is mapped honestly with zero hidden surprises:

```mermaid
flowchart TD
    A["1. Plug S10+ into S23 Ultra (USB-C / OTG)"] --> B["AUTO: ADB Device Inspector\nRead beyond2lte, SM-G975F, ro.boot.bootloader,\nAndroid 12 baseline, battery >=50%, accounts/policy"]
    B --> C["2. USER PICKS OS FROM LIVE CATALOG\nLineageOS 23.2 (A16) | /e/OS 4.5.1 (A15)\n(or Samsung Stock Full-CSC Unbrick)"]
    C --> D["AUTO: Pre-Flight Safety Gate\nVerify Android 12 baseline, storage >=4GB,\nbattery >=50%, accounts & Device Owner check"]
    D --> E{"Bootloader\nLocked?"}
    E -- Yes --> F["GUIDED ONCE-EVER UNLOCK WIZARD\n1. Remove Google/Samsung accounts & Screen Lock\n2. Enable OEM Unlock (Wi-Fi online)\n3. Power OFF -> Hold Vol Down + Bixby + plug USB\n4. Long-press Vol Up (wipes data, trips Knox 0x1)\n5. Confirm wipe -> Setup + Wi-Fi (clears KG Prenormal)\n6. Re-enable Dev Options & USB Debugging"]
    F --> B
    E -- No --> G["AUTO: Download & SHA-256 Verify\nCache recovery.img (67.6 MB) + OS .zip (~1.2 GB)\non S23 Ultra storage before touching USB"]
    G --> H["AUTO: Enter Download Mode & Verify\nADB reboot:download (or AT+SUDDLMOD=0,0 on Stock)\nUser confirms: KG=CHECKING, OEM LOCK=OFF, FRP=OFF\nApprove USB perm (0x04E8:0x685D)\nOptional DVIF (FIFO drain) -> ODIN/LOKE -> Live PIT + UFS 4096B bounds"]
    H --> I["AUTO: Flash ONLY RECOVERY (67.6 MB)\nLoke v3/v4 0x66 + Gadget Serial ZLP + 16KiB usbfs loop\n120s timeout, --no-reboot (stays in Download Mode)"]
    I --> J["GUIDED RECOVERY HANDOFF (KEEP ACTIVE USB CONNECTED!)\n1. Hold Vol Down + Power (8-10s) until black\n2. Immediately hold Vol Up + Bixby + Power into Lineage/e Recovery\n3. Tap 'Factory Reset -> Format data / factory reset'\n4. Tap 'Apply update -> Apply from ADB'"]
    J --> K["AUTO: Detect Google VID 0x18D1 / PID 0x4EE7\nApprove USB perm -> Stream OS .zip via sideload-host:size:65536\n(random-access 64KiB decimal blocks, peer maxdata)"]
    K --> L["OPTIONAL ADD-ON (e.g., MindTheGapps)\nIf selected: 'Reboot to recovery' -> 'Apply from ADB'\nStream add-on zip -> User taps 'Install anyway: Yes'"]
    L --> M["USER VISUAL CHECK & REBOOT\nConfirm 'Install completed with status 0' on S10+\nTap 'Reboot system now' (keep charged during bota0/1/2 apply!)"]
```

### Realistic Note on WebUSB PWA vs Native Android APK
- **Native Android APK (`universal-android-flasher`)** is the **primary phone-to-phone flasher**: holds foreground service + renewed wake-lock, has full disk space for 1.5–6 GB downloads, bypasses browser CORS restrictions (Samsung FUS, SourceForge), and talks natively to Android `UsbManager` (both `0x04E8` and `0x18D1`).
- **WebUSB PWA (`https://muhib-karim.github.io/universal-android-flasher/`)** is ideal for **desktop/Chromebook browsers** and **read-only inspection / Demo Mode / direct-CORS LineageOS builds**, since mobile Chrome cannot hold Android wake-locks reliably across multi-GB flashes or bypass Samsung FUS / SourceForge CORS.

---

## 5. Strictly Gated 4-Phase Build Plan (Zero Writes Until Phase 1 Passes Live!)

| Phase | Deliverables | Exit Gate (Required Before Moving On) |
| :--- | :--- | :--- |
| **Phase 1 — Bulletproof Connection, ADB Inspector & S10 Download Mode Read-Only (`v0.2.0-readonly`)** | • Persisted AOSP 524-byte ADB RSA key (`AdbRsaCodec`)<br>• Chunked `<=16 KiB` `usbfs` bulk transport + `>=512B` reads + `"Gadget Serial"` ZLP support + `DVIF` FIFO drain<br>• Fixed UFS `4096B` PIT size formula & `ro.boot.bootloader` / `SM-` anti-rollback fix<br>• Full ADB Device Inspector (`beyond2lte`, Android 12 check, battery, accounts/device_policy, lock state)<br>• Google `0x18D1` VID support + fixed `0x0A` CDC-ACM `AT+SUDDLMOD=0,0\r` | **100% Read-Only HIL Test** on S23U ↔ S10+: zero-popup re-auth, reliable Download Mode entry + `ODIN/LOKE` + real S10+ PIT dump + clean reboot back to Android (and confirms whether direct C-to-C w/ `power_role=source` works or if OTG adapter is needed). |
| **Phase 2 — Live Internet OS Catalog & SHA-256 Downloader (`v0.3.0-readonly`)** | • Live catalog engine: **LineageOS 23.2**, **/e/OS 4.5.1** (sorted A15 first!), **crDroid** (Tier-2), **Samsung FOTA XML** (`User-Agent: Kies2.0_FUS`)<br>• Auto-filters strictly by connected phone codename/model<br>• Resumable host downloader + disk space check (`4 GB` / `16 GB`) + mandatory SHA-256 verification | Unit tests against captured upstream JSON/XML fixtures + real download & SHA-256 verification test on S23 Ultra (still **zero writes** to S10+!). |
| **Phase 3 — Pre-Flight Safety Wizard & USB OTG `adb sideload` Engine (`v0.4.0`)** | • Interactive 9-gate Pre-Flight Checklist (machine gates + mandatory visual KG/OEM/FRP checkboxes + Knox `0x1` consent)<br>• Full `sideload-host:<size>:65536` streaming engine (peer `maxdata`, 8-digit decimal block requests, random-access seeks, `"DONEDONE"`/`"FAILFAIL"`, ~47% close handling, optional GApps loop)<br>• Guided Bootloader Unlock & Recovery Handoff screens | Mock-`minadbd` integration tests covering random-access ZIP verification, trailing partial block, `FAILFAIL`, early 47% close, and paused signature prompt. |
| **Phase 4 — Controlled `RECOVERY`-Only Loke `0x66` Writer (`v1.0.0`)** | • Clean-room Loke v3/v4 `0x66` writer (`protocol=0x05`, `3s` delay, `u64 TotalBytes`, `PacketSize=1MiB`, `128 KiB` slice alignment, `30 MiB` max slice, `120 s` commit timeout, `"Gadget Serial"` ZLP, `--no-reboot`) **strictly allowlisted to `RECOVERY`**<br>• Optional Stock Unbrick mode (`BL+AP+CP+CSC`, `HOME_CSC` blocked after Custom OS, strict OTG/PC stability gate)<br>• Byte-exact wire verification against `topjohnwu/samloader-rs` test vectors + dry-run mode | All unit/golden/mock-Loke tests green + final adversarial code audit BEFORE flashing your S10+! |
