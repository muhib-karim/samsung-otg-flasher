# Samsung OTG Flasher (`samsung-otg-flasher`)

Open-source **phone-to-phone Android USB OTG** & **cross-platform WebUSB** workstation for Samsung Galaxy Download Mode (Odin/Loke v3): automated boot-mode switching, read-only `ODIN → LOKE` handshake, PIT partition table inspection, and pre-flash anti-rollback verification.

> **V1 Safety Status: Strictly Read-Only**  
> V1 intentionally omits partition write (`0x66`) commands so the USB-C OTG transport, mode switcher, and PIT parser can be hardware-verified with **zero brick risk**. Controlled partition flashing is gated to V2 after hardware-in-the-loop (HIL) validation.

## Why Both Native Android + WebUSB?
- **WebUSB PWA** (`apps/web-flasher` → live on GitHub Pages): Zero-install diagnostic workstation in Chrome (Android & Desktop), complete with a **Galaxy S10+ (`SM-G975F`) Demo Mode** that runs the real binary protocol codec in-browser with no cable required.
- **Native Kotlin Android OTG App** (`android/app` → `.apk` built automatically via GitHub Actions): Uses Android's `UsbManager.claimInterface(iface, force=true)` to cleanly detach kernel CDC drivers on Samsung Download Mode (`VID 0x04E8`) and wraps active sessions in a `connectedDevice` **Foreground Service + WakeLock**.

## Architecture

```text
spec/fixtures/loke-golden.json  (shared byte-level protocol & anti-rollback fixtures)
       │
       ├── packages/loke-protocol-ts   ◀──▶  android/loke-protocol   (Odin/Loke v3 + PIT 0x12349876 + Anti-Rollback)
       ├── packages/mode-switcher-ts   ◀──▶  android/mode-switcher   (USB ADB reboot:* + Samsung CDC-ACM AT probe)
       │
       ├── apps/web-flasher            (Vite + React + WebUSB PWA → GitHub Pages)
       └── android/app                 (Kotlin + Jetpack Compose + UsbManager OTG → GitHub Releases APK)
```

## V1 Capabilities
1. **Automated Mode Switcher**:
   - **Primary (USB ADB over OTG)**: One-tap `reboot download`, `reboot recovery`, `reboot bootloader`, or normal `reboot` (RSA-2048 handshake with explicit target confirmation status).
   - **Fallback (Samsung CDC-ACM AT Probe)**: `AT`, `AT+DEVCONINFO`, and `AT+FUS?` probe with clean `+CME ERROR` handling.
2. **Samsung Download Mode (`ODIN/LOKE v3`) Read-Only Engine**:
   - `ODIN` → `LOKE` handshake, Session setup (`0x64`), 500-byte chunked PIT dump (`0x65`), clean session close / reboot out (`0x67`).
   - Binary PIT parser (`0x12349876`, 28-byte header + 132-byte partition entries) with raw `.pit` & JSON export.
3. **Pre-Flash Safety & Anti-Rollback Validator**:
   - Parses Samsung bootloader binary revision bit (e.g., `G975FXXSGHWC1` → bit `G` / `16`), blocks bootloader downgrades and model mismatches, and inspects local `.tar`/`.tar.md5` USTAR headers against the device's PIT table.
4. **Hardware Security Boundary (Honest Note)**:
   - First-time bootloader unlock on Samsung intentionally requires a physical button confirmation on the target phone (OEM Unlock + holding Volume Up on Download Mode warning). Everything before and after unlocking is automated over USB-C.

## Quick Start (Local Development)

```bash
# Install workspace dependencies
npm install

# Run TypeScript typecheck, unit/fixture tests, and WebUSB production build
npm run typecheck
npm run test
npm run build

# Run Kotlin JVM tests & assemble Android debug APK (requires JDK 17 + Android SDK)
cd android
gradle :loke-protocol:test :mode-switcher:test :app:testDebugUnitTest :app:assembleDebug
```

## Specifications & Planning Docs
- [Capability Map](spec/capability-map.md)
- [loke-protocol Spec](spec/SPEC-loke-protocol.md) · [mode-switcher Spec](spec/SPEC-mode-switcher.md)
- [web-flasher Spec](spec/SPEC-web-flasher.md) · [android-app Spec](spec/SPEC-android-app.md) · [ci-release Spec](spec/SPEC-ci-release.md)
- [Implementation Plan](tasks/plan.md)

## License
MIT © 2026 Muhib Karim
