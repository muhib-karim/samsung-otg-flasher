# universal-android-flasher V1 Implementation Plan

> **Status: COMPLETE (Historical V1 Plan)** — All V1 tasks below are finished, and the product has since evolved through **`v2.2.2`** (`versionCode = 31`) with controlled Samsung Odin Recovery flashing, Multi-Partition + Sparse Fastboot, 15 live OS ecosystems, Sharded Edge Catalog (`638+` phones / `56` OEMs / `2,722+` builds), Rust/WASM acceleration, System Dark Mode, 4-language i18n, and 24-persona Cloud End-User Agent QA. See `.agent/HANDOFF.md` and `.agent/TASKS.json` for current milestone state.

> **For agentic workers:** Implementing sequentially with TDD (red-green-refactor) across TypeScript workspaces (tested locally via Vitest) and Kotlin Android modules (verified via GitHub Actions Gradle CI).

**Goal:** Build and publish the public open-source `muhib-karim/universal-android-flasher` monorepo shipping V1 of both a cross-platform WebUSB PWA and a native Kotlin Android USB OTG APK with automated ADB/AT mode switching, read-only Samsung Odin/Loke v3 handshake & PIT inspection, and firmware anti-rollback safety verification.

**Architecture:** Transport-agnostic protocol (`loke-protocol`) and USB mode-switching (`mode-switcher`) libraries share golden byte-level fixtures (`spec/fixtures/loke-golden.json`) across TypeScript and Kotlin. `apps/web-flasher` wraps them with WebUSB + Demo Mode (deployed on GitHub Pages); `android/app` wraps them with Android `UsbManager` (`claimInterface(force=true)`), `OtgSessionService` (Foreground Service + WakeLock), and accessible Jetpack Compose UI (compiled to `.apk` via free public GitHub Actions).

**Tech Stack:** TypeScript 5.x, Vite 6, React 19, Vitest 2, Kotlin 2.0, Jetpack Compose (Material 3), Android Gradle Plugin 8.7 (SDK 35 / minSdk 26), GitHub Actions.

**Specs:** `spec/capability-map.md`, `spec/SPEC-loke-protocol.md`, `spec/SPEC-mode-switcher.md`, `spec/SPEC-web-flasher.md`, `spec/SPEC-android-app.md`, `spec/SPEC-ci-release.md`

## Global Constraints
- Strictly **V1 Read-Only**: No `0x66` FileTransfer write packets or PIT upload commands may exist in V1.
- Exact Heimdall/Loke wire layout: `ODIN` -> `LOKE` (4 bytes), 1024-byte LE zero-padded control packets (`0x64`, `0x65`, `0x67`), 8-byte LE response frames, 500-byte PIT dump chunks, PIT magic `0x12349876`, 28-byte header + 132-byte entries.
- Explicit little-endian decoding everywhere; zero external telemetry or secret commits; MIT license.

## Review Focus (Top 5 Failure Modes Pinned by Tests)
1. **Corrupt or truncated PIT blob**: Magic != `0x12349876` or byteLength < `28 + entryCount * 132` must return structured error, never crash or slice out-of-bounds.
2. **Firmware downgrade / model mismatch**: Anti-rollback parser must compare Samsung bootloader binary revision (5th char from right, base-36 `1-9,A-Z`, e.g. `G975FXXSGHWC1` -> `G`/16) and reject downgrades or wrong codename (`beyond2qlte` vs `beyond2lte`).
3. **Partial/short USB bulk transfers or wrong response ID**: Handshake receiving non-`LOKE` bytes or response ID != expected (`0x64`/`0x65`/`0x67`) must throw typed `LokeProtocolError` cleanly.
4. **Target phone awaiting ADB RSA confirmation**: `mode-switcher` receiving ADB `AUTH` must surface `AWAITING_ADB_RSA_CONFIRMATION` clearly instead of hanging or failing silently.
5. **Android / WebUSB missing permission or non-Chromium browser**: Both UIs must gracefully detect missing WebUSB / denied USB permission and offer built-in Demo Mode so reviewers can inspect the full diagnostic pipeline without hardware.

---

## Tasks
- [x] **Task 1**: Monorepo root, MIT license, shared golden fixtures (`spec/fixtures/loke-golden.json`), and `packages/loke-protocol-ts` (TDD: packets, handshake/session/PIT dump client, PIT parser, tar/anti-rollback safety validator)
- [x] **Task 2**: `packages/mode-switcher-ts` (TDD: Samsung USB classifier, ADB-over-USB packet codec & `reboot:<mode>` client, CDC-ACM AT fallback parser)
- [x] **Task 3**: `apps/web-flasher` WebUSB PWA (Vite + React + industrial-diagnostic UI, `WebUsbBulkTransport`, Demo Mode with realistic Galaxy S10+ `beyond2lte` PIT & build fixtures, unit + component tests, production build)
- [x] **Task 4**: `android/` multi-module Kotlin project (`:loke-protocol`, `:mode-switcher`, `:app` Jetpack Compose UI, `AndroidUsbBulkTransport`, `OtgSessionService` Foreground Service + WakeLock, Gradle wrapper + JUnit 5 tests mirroring shared fixtures)
- [x] **Task 5**: GitHub Actions CI/Pages/Release workflows (`.github/workflows/ci.yml`, `pages.yml`, `release.yml`), polished `README.md`, create public repo `muhib-karim/universal-android-flasher`, push, and verify green CI + downloadable APK + live GitHub Pages URL
