# Changelog

All notable changes to **OTG OS Flasher** are documented in this file using [Semantic Versioning](https://semver.org/).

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
