# Capability Map: universal-android-flasher

**Repository**: `muhib-karim/universal-android-flasher` (Public, MIT License)  
**Target V1 Release**: Read-Only Hardware Verification + Automated Mode Switching (WebUSB PWA + Native Android OTG APK + Free Public GitHub Actions CI/CD)  
**Target V2 Release (Deferred)**: Controlled Partition Flashing (unlocked only after V1 hardware-in-the-loop verification passes on Galaxy S10+ `SM-G975F` / `beyond2lte`)

## Modules

| Module id | Responsibility | Depends on |
|---|---|---|
| `loke-protocol` | Transport-agnostic Samsung Odin/Loke v3 binary packet codec, PIT (`0x12349876`) binary parser, `.tar.md5`/`.lz4` header/checksum & anti-rollback binary-bit safety validator, plus golden byte-level test fixtures (shared contract for TypeScript & Kotlin) | — |
| `mode-switcher` | Automated USB mode-switching engine: primary USB ADB transport (`reboot download`, `reboot recovery`, `reboot bootloader`, `reboot`) + optional Samsung CDC-ACM AT probe (`AT+FUS?` / `AT+SUDDLMOD`) fallback | — |
| `web-flasher` | Cross-platform WebUSB PWA (TypeScript + Vite + React/vanilla): `navigator.usb` transport, one-tap mode switcher, read-only `ODIN`/`LOKE` handshake, PIT table explorer, and firmware safety inspector (runs in Chrome on Android & Desktop, deployed via GitHub Pages) | `loke-protocol`, `mode-switcher` |
| `android-app` | Native Kotlin + Jetpack Compose Android OTG app (`UsbManager` + `claimInterface(force=true)` + Foreground Service & WakeLock): one-tap mode switcher, read-only `ODIN`/`LOKE` handshake, PIT table explorer, firmware safety inspector, and accessible UI / Intent triggers for automation | `loke-protocol`, `mode-switcher` |
| `ci-release` | Public GitHub Actions CI/CD (unlimited free minutes): runs TS + Kotlin protocol/V&V test suites, compiles downloadable Android `.apk` artifacts & GitHub Releases, and deploys `web-flasher` to GitHub Pages | `loke-protocol`, `web-flasher`, `android-app` |

## Dependency Graph & Build Order

```
loke-protocol ──┬──▶ web-flasher ──┬──▶ ci-release
mode-switcher ──┴──▶ android-app ──┘
```

**Build order**: `loke-protocol`, `mode-switcher` → `web-flasher`, `android-app` → `ci-release`

## Module Specs Index
- `spec/SPEC-loke-protocol.md`
- `spec/SPEC-mode-switcher.md`
- `spec/SPEC-web-flasher.md`
- `spec/SPEC-android-app.md`
- `spec/SPEC-ci-release.md`
