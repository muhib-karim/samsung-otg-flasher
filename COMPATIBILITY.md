# Hardware Compatibility & Verified Test Report

> **Important Disclaimer:** Flashing custom operating systems and unlocking bootloaders permanently erases device data, permanently trips Samsung Knox (`0x1`), and carries risk if interrupted or used on unsupported variants. Always back up first and use at your own risk.

---

## 1. End-to-End Hardware Verified Devices

Devices listed here have been **physically flashed from Stock Android to a Custom OS end-to-end** using **Universal Android Flasher** (Phone-to-Phone USB-C OTG):

| Target Device | Model / Codename | Protocol | Starting OS | Installed OS | Host Device | Observed Performance & Result |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Samsung Galaxy S10+** | `SM-G975F` (`beyond2lte`) | Samsung Odin/LOKE v3 + Recovery ADB Sideload | Stock One UI 4.1 (Android 12, `G975FXXSGHWC1`) | **Official LineageOS 23.2 (Android 16, `2026-12-05`)** | Samsung Galaxy S23 Ultra (`Universal Android Flasher`) | **100% PASS** — `recovery.img` (`67.6 MB`) flashed in `15s`; `1.17 GB` OS streamed at `5.4 MB/s`; ZIP signature verified `192.5s (result 0)`; dynamic partition table created; `script succeeded: result was [1.000000]`; `Install completed with status 0`. |

---

## 2. Supported Device Families (Protocol Ready · Community Testing Welcome)

**Universal Android Flasher** covers unlockable Android manufacturers and chipsets across global markets:

- **29 Global USB OEM & Chipset Vendor IDs + Universal Android ADB/Fastboot Classes:** Instant USB detection for Samsung, Google, OnePlus, Motorola, Xiaomi/Redmi/POCO, Fairphone, Nothing/CMF, Sony, ASUS/ROG, Lenovo/ZUK, OPPO/Realme, Vivo/iQOO, Huawei/Honor, LG, HTC, ZTE/Nubia/RedMagic, Nokia/HMD, TCL/Alcatel, Sharp, Kyocera, Meizu, Razer, Nvidia Shield, Amazon Fire, **MediaTek** (Tecno/Infinix/Itel/Ulefone/Doogee/Blackview/Unihertz), **Qualcomm**, **Unisoc/Spreadtrum**, and **Intel**!
- **Live 38-OEM / 370+ Device Directory + 298 `/e/OS` Models + Live `LineageWiki` Hardware Specs:** Automatically fetches each model's exact boot-stack partitions (`boot` + `dtbo` + `vendor_kernel_boot` + `init_boot` + `vbmeta` → `vendor_boot`/`recovery`), A/B slot flag, stock firmware baseline, and hardware button combos at runtime!
- **12 Live Official OS Ecosystems + Universal Project Treble AOSP GSI:** Queries LineageOS, LineageOS for microG, `/e/OS`, Evolution X, DerpFest (269+ devices), Project Infinity X (Infinix/Tecno/Realme/Samsung/Xiaomi/Pixel), AxionAOSP, Paranoid Android, crDroid, PixelOS, GrapheneOS (Pixels), AND offers **Project Treble AOSP GSI** for thousands of unlockable Treble phones without a device-specific ROM!

> See **[SAFETY-AND-REGIONS.md](SAFETY-AND-REGIONS.md)** for full regional/carrier bootloader lock tables across all 25+ global OEMs.

Additionally, **75+ popular models** are explicitly mapped with friendly market names, verified protocol routing, and series-accurate hardware button combos:

### Samsung Galaxy (Samsung Odin/LOKE v3/v4 + ADB Sideload)
- **Galaxy S8 / S9 / Note 8 / Note 9:** `G950F`, `G955F`, `N950F`, `G960F`, `G965F`, `N960F` *(Bixby + Vol Down style)*
- **Galaxy S10 Family (Exynos 9820):** `G970F/N` (`beyond0lte`), `G973F/N` (`beyond1lte`), **`G975F/N` (`beyond2lte` — Hardware Verified!)**, `G977B/N` (`beyondx`)
- **Galaxy Note 10 Family (Exynos 9820/9825):** `N970F` (`d1`), `N975F` (`d2s`), `N976B` (`d2x`)
- **Galaxy S20 / Note 20 / S21 / S22 / S23:** `G980F`, `G981B`, `G985F`, `G986B`, `G988B`, `G780G`, `G781B`, `N980F`, `N985F`, `G991B`, `G996B`, `G998B`, `G990B`, `S901B`, `S906B`, `S908B`, `S911B`, `S916B`, `S918B`
- **Galaxy A & Tab S Series:** `A346B` (`a34x`), `A525F` (`a52q`), `A528B` (`a52sxq`), `A715F` (`a71`), `A725F` (`a72q`), `A536B` (`a53x`), `A546B` (`a54x`), `T720/T725` (Tab S5e), `P610/P615` (Tab S6 Lite), `T870/T970` (Tab S7/S7+)
- **Carrier-Locked Blocklist:** North American (`SM-G975U/U1/W`, `SM-S918U/U1/W`) AND Japanese (`SC-*`, `SCG*`, `SCV*`, `SM-G975J/D`) carrier-locked Samsung variants are automatically blocked; Samsung One UI 8 (Stock Android 16) bootloader lockdown is detected and blocked; Hong Kong / Taiwan / China Open Snapdragon (`0` suffix, e.g. `SM-G9750`) displays an explicit chipset non-cross-flash warning.

### Standard Fastboot Android Phones (AOSP Fastboot + ADB Sideload)
- **Google Pixel:** Pixel 4a, 4a 5G, 5, 5a, 6, 6 Pro, 6a, 7, 7 Pro, 7a, 8, 8 Pro, 8a, 9, 9 Pro, 9 Pro XL, 9 Pro Fold, Pixel Fold, Pixel Tablet *(auto-selects `recovery.img`, `vendor_boot.img`, or `boot.img`)*
- **Fairphone:** Fairphone 3/3+, Fairphone 4, Fairphone 5
- **Nothing:** Nothing Phone (1), Phone (2), Phone (2a)
- **OnePlus:** OnePlus 7, 7 Pro, 7T, 7T Pro, 8, 8 Pro, 8T, 9, 9 Pro, 9R, 10 Pro, 11, 12, Nord
- **Xiaomi / POCO / Redmi:** POCO F1, F3, F4, F5, X3 NFC, X3 Pro, Mi 10, Mi 11 Lite 5G, Redmi Note 10 Pro, Note 11, Note 12, Note 13 Pro 5G
- **Motorola:** Edge 20, Edge 30, Edge 40 Pro, Moto G32, G42, G52, G82 5G, G84 5G
- **Sony Xperia:** Xperia 1 III / IV / V, Xperia 5 III / IV / V
- **ASUS:** Zenfone 8, Zenfone 9, Zenfone 10
- **Any Other LineageOS / `/e/OS` Device:** Dynamically detected over standard USB ADB (`0xFF/0x42/0x01`) and Fastboot (`0xFF/0x42/0x03`).

---

## 3. Tested on Another Phone? Help Expand This List!

If you test **Universal Android Flasher** on another Android or Samsung phone, please submit a quick test report so we can mark it **Verified on Hardware**!

👉 **[Submit a Device Test Report on GitHub](https://github.com/muhib-karim/universal-android-flasher/issues/new?template=device_test_report.md)**
