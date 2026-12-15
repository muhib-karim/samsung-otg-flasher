# Contributing to Universal Android Flasher

Thank you for helping make open-source Android OS installation safer and more accessible.

## Ways to Contribute

1. **Hardware Test Reports:** Flash a device and submit a [Device Test Report](https://github.com/muhib-karim/universal-android-flasher/issues/new?template=device_test_report.md) so we can verify additional models in [`COMPATIBILITY.md`](COMPATIBILITY.md).
2. **Bug Reports & Regional Safety Rules:** Report USB quirks, carrier locks, or vendor bootloader changes via a [Bug Report](https://github.com/muhib-karim/universal-android-flasher/issues/new?template=bug_report.md).
3. **Code & Protocol Pull Requests:** Improve protocol engines, OS catalog parsers, safety rules, or UI polish.

## Local Development & Verification

### TypeScript Packages & WebUSB Site (Node 22+)

```bash
npm install
npm run build
npm run typecheck
npm run test
```

### Kotlin Protocol Modules & Android OTG App (JDK 17 + Gradle 8.10+)

```bash
cd android
gradle :loke-protocol:test :mode-switcher:test :os-catalog:test :app:testDebugUnitTest :app:assembleRelease
```

## Engineering & Safety Standards

- **Never weaken safety guards:** Partition denylists, UFS/MMC PIT bounds checks, anti-rollback checks, carrier-lock blocks, and SHA-256 verification must remain enforced in both Kotlin and TypeScript.
- **Maintain Kotlin / TypeScript parity:** Protocol framing, device registry entries, OS catalog parsers, and the 9-gate safety engine must stay aligned across `android/*` and `packages/*`.
- **Test before submitting:** All Vitest and JUnit tests must pass with zero warnings or regressions.

## License & Attribution

All contributions are licensed under the **Apache License 2.0** (`LICENSE`). Derivatives and redistributions must preserve the [`LICENSE`](LICENSE) and [`NOTICE`](NOTICE) files crediting **Muhib Karim**.
