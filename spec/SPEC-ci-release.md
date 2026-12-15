# Spec: ci-release — V1

## Objective
Provide a zero-cost, automated **GitHub Actions CI/CD** pipeline on the public repository `muhib-karim/universal-android-flasher` (unlimited free Actions minutes + GitHub Pages) that runs all TypeScript & Kotlin protocol/V&V tests on every push/PR, builds downloadable Android `.apk` artifacts (and GitHub Releases on version tags), and deploys the live **WebUSB PWA** to `https://muhib-karim.github.io/universal-android-flasher/`.

## Tech Stack
- GitHub Actions (`ubuntu-latest`), `actions/checkout@v4`, `actions/setup-node@v4` (Node 22), `actions/setup-java@v4` (Temurin JDK 17), `gradle/actions/setup-gradle@v4`, `actions/upload-artifact@v4`, `actions/deploy-pages@v4`

## Commands
```bash
# Workflows triggered automatically on push/PR/tag, or manually via workflow_dispatch:
# .github/workflows/ci.yml        → TS lint/typecheck/tests + Kotlin tests + APK build + Web build
# .github/workflows/pages.yml     → Build & deploy apps/web-flasher to GitHub Pages
# .github/workflows/release.yml   → On v* tag: attach APK + checksums.txt to GitHub Release
```

## Project Structure
```text
.github/workflows/ci.yml       → Parallel jobs: web-test, android-test-and-apk
.github/workflows/pages.yml    → Static WebUSB PWA deployment to GitHub Pages
.github/workflows/release.yml  → Tagged release with APK + SHA-256 checksums
```

## Code Style
Pinned major action versions, least-privilege `permissions:` blocks per workflow, Gradle & npm caching enabled:

```yaml
permissions:
  contents: read
jobs:
  android:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '17' }
      - uses: gradle/actions/setup-gradle@v4
      - run: ./gradlew :loke-protocol:test :mode-switcher:test :app:assembleDebug
        working-directory: android
```

## Testing Strategy
- Every push to `main` and every PR must pass:
  1. `loke-protocol-ts` + `mode-switcher-ts` + `web-flasher` typecheck, Vitest unit tests, and Vite production build.
  2. `:loke-protocol:test`, `:mode-switcher:test`, `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug`.
- Artifacts (`universal-android-flasher-debug.apk` + SHA-256) uploaded on every green build so the user can download straight onto S23 Ultra immediately.

## Boundaries
- **Always**: Keep repository **public** so GitHub Actions stays free/unlimited; pin least-privilege workflow `permissions`; upload SHA-256 checksum alongside every `.apk`.
- **Ask first**: Adding release signing secrets (`KEYSTORE_BASE64`) or third-party marketplace actions.
- **Never**: Commit secrets, keystores, or personal tokens into the repo or workflows.

## Success Criteria
- Pushing V1 to `muhib-karim/universal-android-flasher` produces green `ci.yml` and `pages.yml` runs.
- Downloadable `universal-android-flasher-debug.apk` appears in Actions artifacts (and GitHub Release on `v0.1.0`) and installs cleanly on S23 Ultra.
- Live WebUSB PWA loads cleanly at `https://muhib-karim.github.io/universal-android-flasher/` with Demo Mode working out of the box.

## Out of Scope (Deferred to V2)
- Release-signed Play Store AAB builds & instrumented emulator matrix tests (deferred to V2).

## Open Questions
- None for V1 (after repo creation, enabling GitHub Pages source = "GitHub Actions" takes 1 click or API call).
