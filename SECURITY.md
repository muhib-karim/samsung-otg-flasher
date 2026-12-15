# Security Policy

## Release Integrity & Verification

Every official **Universal Android Flasher** Android APK published on [GitHub Releases](https://github.com/muhib-karim/universal-android-flasher/releases) is:

1. Built reproducibly from tagged `main` commits in GitHub Actions (`.github/workflows/release.yml`).
2. Accompanied by a `.apk.sha256` checksum asset.
3. Signed with the project's permanent release certificate (APK Signature Scheme v2/v3, enabling in-place upgrades and preventing third-party tampering):

```text
SHA-256 Certificate Fingerprint:
59:E9:F6:F9:66:CB:02:45:64:F2:AC:25:34:1A:FA:FC:5B:D7:13:9C:95:4D:1F:8D:0E:3B:16:33:5C:3F:2E:77
```

You can verify any downloaded APK locally:

```bash
sha256sum -c universal-android-flasher-v*.apk.sha256
apksigner verify --print-certs universal-android-flasher-v*.apk
```

## Protocol & Flashing Safety Invariants

- **Zero Backend / Zero Telemetry:** Both the Android OTG app and WebUSB site communicate exclusively with official upstream OS distribution endpoints and connected USB hardware.
- **Mandatory SHA-256 Verification:** Downloaded recovery images, OS packages, MindTheGapps zips, and in-app APK updates are hashed before flashing or installing.
- **Hard-Denylisted Critical Partitions:** Bootloader, modem, EFS, PIT, and MediaTek preloader/NVRAM partitions (`SBOOT`, `CM`, `PARAM`, `EFS`, `PIT`, `BOTA0-2`, `XBL`, `ABL`, `TZ`, `PRELOADER`, `LK`, `NVRAM`, `PROINFO`) are unconditionally blocked in both Odin/LOKE and Fastboot writers.
- **USB Transport Isolation:** ADB RSA keys are generated locally on-device/in-browser and never transmitted off the host except for standard AOSP public-key authentication.

## Reporting a Vulnerability

If you discover a security vulnerability, protocol-level brick risk, or unsafe partition handling:

- **Do not** open a public issue with exploit or destructive steps.
- Use GitHub's private **Security Advisories** tab (`Security -> Advisories -> Report a vulnerability`) on https://github.com/muhib-karim/universal-android-flasher, or contact the maintainer (**Muhib Karim**) directly via GitHub.
- Include the affected version, target device model/codename, protocol path (Odin / Fastboot / ADB Sideload / WebUSB), and reproduction steps.
