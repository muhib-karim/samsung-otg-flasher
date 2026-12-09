# Universal Android & Samsung Safety, Regional & OS Field Manual

> [!CAUTION]
> **READ BEFORE FLASHING:** Unlocking bootloaders and installing custom operating systems permanently erases all user data, permanently trips Samsung Knox (`0x1`), and can brick a device if regional locks, chipset variants, or bootloader re-lock rules are ignored. **OTG OS Flasher** enforces these protections automatically in code — this guide explains every rule across brands, regions, and operating systems so no user gets trapped.

---

## 1. Universal Golden Rules (Every Brand & Model)

### 1.1 NEVER Re-Lock the Bootloader on a Custom OS
- **NEVER** run `fastboot flashing lock` or lock your bootloader while running **LineageOS**, **LineageOS for microG**, **/e/OS**, **Evolution X**, **crDroid**, or **PixelOS**.
- Re-locking an unsigned custom OS immediately fails Verified Boot and leaves the phone unbootable.
- **Only two setups can safely re-lock a bootloader:**
  1. Official signed **Manufacturer Stock firmware** matching your phone's exact hardware region.
  2. **GrapheneOS** on a supported **Google Pixel** (which flashes custom Verified Boot AVB keys via the official GrapheneOS Web Installer).

### 1.2 Google Apps (Play Store / MicroG) Rules Per Operating System
Installing the wrong GApps package — or installing it *after* booting — causes Google Play Services crashes or bootloops. **OTG OS Flasher** detects and enforces each OS's exact policy automatically:

| Operating System | Google Apps Policy | What You Should Do |
| :--- | :--- | :--- |
| **LineageOS** | `OPTIONAL_MINDTHEGAPPS` | Choose **Include Google Apps** or **No Google Apps** in Step 2. If included, **MindTheGapps** MUST be sideloaded in Recovery **BEFORE** first boot. |
| **crDroid** | `OPTIONAL_MINDTHEGAPPS` | Ships de-Googled; optional **MindTheGapps** supported in Recovery BEFORE first boot. |
| **Evolution X** | `INCLUDED_GAPPS` | **Google Play Store & Pixel features are BUILT-IN.** Do **NOT** flash MindTheGapps on top! |
| **PixelOS** | `INCLUDED_GAPPS` | **Google Play Store is BUILT-IN.** Do **NOT** flash MindTheGapps on top! |
| **/e/OS** | `BUILT_IN_MICROG` | Open-source **MicroG + App Lounge** built-in. Do **NOT** flash MindTheGapps on top! |
| **LineageOS for microG** | `BUILT_IN_MICROG` | Open-source **MicroG + F-Droid** built-in. Do **NOT** flash MindTheGapps on top! |
| **GrapheneOS** *(Pixel Only)* | `SANDBOXED_GPLAY` | **NEVER** flash MindTheGapps! Install official **Sandboxed Google Play** cleanly inside the GrapheneOS Apps store *after* booting. |

**Important MindTheGapps Recovery Notes:**
- **CPU Architecture Match:** Always match target CPU ABI (`arm64` vs `arm`) and exact Android version (11–17). OTG OS Flasher reads `ro.product.cpu.abi` and fetches the exact official MindTheGapps release automatically.
- **"Signature verification failed — Install anyway?"** Tap **YES**! This prompt is **100% normal** for MindTheGapps because Google Apps are signed separately from LineageOS.
- **Already booted without Google Apps?** Because Android caches system permissions on first boot, adding Google Apps later requires **Factory reset -> Format data** in Recovery before sideloading MindTheGapps.

### 1.3 A/B Seamless Partition Phones vs Non-A/B Phones
- **A/B Phones** *(Google Pixel, OnePlus 6+, Nothing, Fairphone 4/5, newer Motorola & Xiaomi)*: When you sideload an OS `.zip`, Recovery writes it to the *inactive* slot (`_a` ↔ `_b`). Before sideloading MindTheGapps, you **MUST** tap **Advanced → Reboot to Recovery** so Recovery switches to the new slot first!
- **Non-A/B Phones** *(most Samsung Galaxy S8–S23 Exynos/Snapdragon)*: Sideload the OS `.zip`, stay in Recovery, tap **Apply update → Apply from ADB** again, and sideload MindTheGapps immediately without rebooting.

### 1.4 Normal First-Time Recovery Messages (Do NOT Panic or Unplug!)
- **Stalling at ~47% for 2–4 minutes (`Verifying update package...`):** Normal cryptographic signature verification on-device (`192.5s` measured on Galaxy S10+).
- **`ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature` / `Could not read partition table`:** 100% normal on Stock Samsung phones converting to Android 14–16 dynamic partitions! Recovery immediately prints `Flashing initial dynamic partitions partition table...` and completes with `Install completed with status 0`.

---

## 2. Samsung Galaxy Regional, Chipset & Firmware Rules

### 2.1 Samsung Model Suffix Matrix (`SM-XXXX`)

| Model Suffix / Prefix | Region & Chipset | Bootloader Unlockable? | Critical Notes |
| :--- | :--- | :--- | :--- |
| **`F` / `B` / `DS`** | International / Europe / AU / Asia (Global) | **Yes** *(pre-One UI 8)* | Standard Odin/LOKE unlock (`OEM unlocking` + Download Mode long-press Vol Up). |
| **`N`** | South Korea | **Yes** *(pre-One UI 8)* | Generally shares Exynos codename with `F`/`B` on S10/Note 10 (verify exact codename). |
| **`E` / `M`** | India / Latin America / Middle East | **Yes** *(pre-One UI 8)* | Verify exact chipset codename (`q` vs `lte`/`s`). |
| **`0`** *(e.g. `SM-G9750`, `SM-S9180`)* | Hong Kong / Taiwan / China Open (Snapdragon) | **Yes** *(pre-One UI 8)* | **DIFFERENT CHIPSET & CODENAME** from Global Exynos `F` (`beyond2qlte` ≠ `beyond2lte`)! **NEVER cross-flash Exynos builds onto `0` models!** |
| **`U` / `U1` / `W`** | USA Carriers / USA Unlocked / Canada | **NO (PERMANENTLY LOCKED)** | Hard-blocked by OTG OS Flasher. No `OEM unlocking` toggle exists in hardware. |
| **`J` / `D` / `SC-*` / `SCG*` / `SCV*`** | Japan Carriers (DoCoMo / au / SoftBank) | **NO (PERMANENTLY LOCKED)** | Hard-blocked by OTG OS Flasher. Bootloader cannot be unlocked. |

### 2.2 Samsung One UI 8 (Stock Android 16) Global Bootloader Lockdown
- Starting with **One UI 8 (Stock Android 16)** in 2025–2026, Samsung permanently removed the `OEM unlocking` toggle and stripped bootloader-unlock support globally across Stock One UI 8 devices and updates.
- OTG OS Flasher automatically detects locked Stock Samsung phones running Android 16+ and blocks unlock attempts with a clear explanation instead of failing mysteriously. Pre-One UI 8 stock Samsung models remain unlockable.

### 2.3 Samsung Knox Guard (`KG STATUS: Prenormal`), Anti-Rollback & Stock Restore
- **Knox Guard (`Prenormal` → `Checking`):** Right after unlocking or factory-resetting a Samsung phone, Samsung briefly sets `KG STATUS: PRENORMAL`, which blocks custom recoveries. Connect the phone to **Wi-Fi** on the Welcome screen for ~1 minute (you can skip signing into accounts!) so Samsung's server flips KG to `CHECKING`.
- **One UI 3+ USB Cable Requirement for Recovery:** On modern Samsung bootloaders, holding Recovery buttons (`Vol Up + Bixby + Power` or `Vol Up + Power`) **only enters Recovery while a USB cable is plugged in**. Without USB connected, Samsung boots straight into normal Android and overwrites Custom Recovery!
- **Exynos 9820/9825 Android 12 Firmware Baseline:** Galaxy S10e/S10/S10+/S10 5G and Note 10/10+/10+ 5G MUST be updated to official Stock Android 12 firmware before installing Android 13–16 custom OSes (enforced automatically by OTG OS Flasher's Pre-Flight Safety Engine).
- **Anti-Rollback (`SW REV. CHECK FAIL`):** Samsung's binary revision bit (5th character from the right in PDA/BL, e.g. `G` in `G975FXXSGHWC1`) is burned into hardware eFuses and can **never** be downgraded to a lower revision.
- **Returning to Official Samsung Stock (`CSC` vs `HOME_CSC`):** When reverting from a Custom OS back to Stock Samsung firmware, **ALWAYS** flash full **`CSC_*`** (never `HOME_CSC_*`). Flashing `HOME_CSC` leaves custom dynamic partitions / `/omr` / `/metadata` mismatched and causes an instant bootloop!

---

## 3. Fastboot Android Brands — Regional & Vendor Rules

### Google Pixel
- **Global / Google Store Unlocked:** Gold standard — direct `fastboot flashing unlock` with no waiting period or unlock portal.
- **Verizon & Carrier-Locked AT&T Pixels:** `OEM unlocking` is permanently greyed out in hardware — even after carrier SIM unlock.
- **GrapheneOS:** Exclusive to Google Pixels; use the official [GrapheneOS Web Installer](https://grapheneos.org/install/web) for initial installation so custom Verified Boot (AVB) keys allow safely re-locking the bootloader.
- **Multi-Image Initial Flashes:** Modern Tensor Pixels (Pixel 6–9) often require multiple initial partitions (`boot`, `dtbo`, `vendor_kernel_boot`, `vendor_boot`) on some ROMs like Evolution X. OTG OS Flasher inspects `initial_installation_images` and warns clearly whenever more than one partition is required.

### Xiaomi / Redmi / POCO
- **Global Models:** Require binding a Mi Account in Settings (`Mi Unlock status`) + requesting unlock permission inside the **Xiaomi Community** app + waiting **7–30 days** before Fastboot unlock is permitted.
- **China Mainland (`CN` HyperOS):** Requires a verified Chinese Xiaomi Community account (`+86` number, Level 5 / test) with a strict 1-device/year limit.
- **CRITICAL HARD-BRICK WARNING:** **NEVER** re-lock the bootloader on a China-hardware Xiaomi phone running a Global ROM — it permanently bricks the device!
- **Anti-Rollback (ARB):** Never downgrade stock MIUI/HyperOS firmware across an ARB index bump.

### OnePlus
- **Global Unlocked:** Direct `fastboot flashing unlock`.
- **China (`ColorOS`):** Requires OnePlus's **Deep Testing** app approval before unlocking.
- **US Carriers:** Verizon OnePlus models are permanently locked; T-Mobile models require full SIM unlock plus a T-Mobile unlock token.

### Motorola
- Requires requesting a free unique unlock key from the **Motorola Bootloader Unlock Portal** (`fastboot oem get_unlock_data` → portal key → `fastboot oem unlock <KEY>`).
- **US Carrier Lock:** Verizon, AT&T, and TracFone Motorola variants are permanently ineligible for unlock keys.

### Sony Xperia
- Requires an official unlock key from **Sony Developer World** using your phone's IMEI (`fastboot oem unlock 0x<KEY>`).
- **Japan Carrier Lock:** DoCoMo (`SO-*`), au (`SOG*`), and SoftBank Xperia variants report `Bootloader unlock allowed: No` and cannot be unlocked.
- Unlocking erases Sony DRM keys and performs a factory reset.

### Fairphone & Nothing
- **Fairphone 3 / 4 / 5:** Requires entering your IMEI + serial number at `fairphone.com/bootloader-unlocking-code` to obtain the code that enables `OEM unlocking`, followed by standard Fastboot unlock.
- **Nothing Phone (1) / (2) / (2a):** Direct `fastboot flashing unlock` (A/B slot device — reboot to Recovery between OS and MindTheGapps!).

### ASUS Zenfone
- **Official Unlock Discontinued:** ASUS permanently shut down its official Zenfone Bootloader Unlock Tool servers in 2023. Only previously unlocked ASUS Zenfone devices can currently install custom OSes.

---

## 4. All 7 Live Official OS Catalogs Auto-Queried Per Model

When you connect any phone (or browse a model), **OTG OS Flasher** queries **7 live upstream OS registries in parallel** using your device's exact codename:

1. **LineageOS (Official v2 API)** — `download.lineageos.org/api/v2/devices/{codename}/builds` (`OPTIONAL_MINDTHEGAPPS`, SHA-256 on both recovery + zip)
2. **LineageOS for microG (Official)** — `download.lineage.microg.org/{codename}/` (`BUILT_IN_MICROG`, SHA-256 `.sha256sum` verified on both recovery + zip)
3. **/e/OS (Official v2 API)** — `images.ecloud.global/api/v2/devices/{codename}/downloads` (`BUILT_IN_MICROG`, Android version descending sort)
4. **Evolution X (Official OTA)** — `Evolution-X/OTA` (`bka` Android 16 / `vic` Android 15 — `INCLUDED_GAPPS`, Play Store + Pixel features built-in!)
5. **crDroid (Official OTA)** — `crdroidandroid/android_vendor_crDroidOTA` (`16.0` / `15.0` — `OPTIONAL_MINDTHEGAPPS`)
6. **PixelOS (Official Devices)** — `PixelOS-AOSP/official_devices` (`sixteen` / `fifteen` — `INCLUDED_GAPPS`, badges archived devices clearly)
7. **GrapheneOS (Official Stable — Google Pixels Only)** — `releases.grapheneos.org/{codename}-stable` (`SANDBOXED_GPLAY`)
8. **Samsung Official FUS/FOTA Anchor** — `fota-cloud-dn.ospserver.net` (return-to-stock firmware reference for Samsung devices)

### Live Example: All Available OSes Auto-Listed for Samsung Galaxy S10+ (`SM-G975F` / `beyond2lte`)

| # | Operating System | Android Version | Google Apps / MicroG | Recovery + Zip Ready? | Status |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 1 | **LineageOS 23.2** | Android 16 | Optional **MindTheGapps** (Choose in Step 2) | Both SHA-256 verified | **✓ Hardware Verified** |
| 2 | **LineageOS for microG 23.2** | Android 16 | **MicroG + F-Droid** Built-In | Both SHA-256 verified | ✓ Official Active |
| 3 | **/e/OS 4.5.1** | Android 15 (& Android 13) | **MicroG + App Lounge** Built-In | Both SHA-256 verified | ✓ Official Community |
| 4 | **Evolution X 11.11** | Android 16 | **Google Play Store + Pixel Features Built-In** | Live `recovery.img` + SHA-256 `.zip` | ✓ Official Active |
| 5 | **crDroid 12.9** *(and 11.10)* | Android 16 *(and 15)* | Optional **MindTheGapps** (Choose in Step 2) | SHA-256 `.zip` (sideload via Custom Recovery) | ✓ Official Active |
| 6 | **PixelOS** | Android 14 | **Google Play Store Built-In** | External archive folder | Archived (Oct 2024) |
| 7 | **Samsung Official Stock (FUS/FOTA)** | Android 12 (`G975FXXSGHWC1`) | Stock Google Apps | Return-to-stock reference (use full `CSC_*`) | Official Stock Anchor |
