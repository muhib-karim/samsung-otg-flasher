# Cloud End-User Agent Testing Layer

Autonomous, **100% cloud-executed** end-user experience testing for **Universal Android Flasher** across all three shipped product surfaces:

| Surface | Runtime in GitHub Actions | Tooling | Personas & Conditions |
| --- | --- | --- | --- |
| **WebUSB PWA** (`apps/web-flasher`) | `ubuntu-latest` ephemeral PR preview + live GitHub Pages | Playwright (Chromium, Firefox, WebKit) + `@axe-core/playwright` + Explore-Compile-Replay `.spec.ts` export | Desktop first-timer, mobile touch (`390×844`), compact Safari/WebKit (`375×667`), Firefox non-WebUSB fallback, keyboard-only + `200%` text + reduced motion, Dark Mode + RTL (`ar-SA`), Slow 3G + Offline, PWA manifest check, i18n detection, plus scheduled tablet/compact `es-ES`/`ja-JP` runs |
| **Native Android OTG APK** (`android/app`, R8-minified Release APK) | `ubuntu-latest` with hardware `/dev/kvm` via `reactivecircus/android-emulator-runner@v2` | **Callstack `agent-device`** (`0.22.5`) accessibility-tree snapshots, ref-based press/fill/scroll/back, screenshots, video recording & `.ad` replay export + **`mobile-dev-inc/maestro`** declarative YAML journey + `logcat` crash/ANR audit | First-time portrait light (onboarding, About + Back, manual device lookup, Demo Samsung S10+ & GApps), System Dark Mode, `1.75x` Large Font accessibility, Force-RTL + i18n check, Offline Airplane Mode + Landscape rotation, Denied `POST_NOTIFICATIONS` permission resilience, and Maestro onboarding/Demo flow |
| **Sharded Universal Edge Catalog API** (`apps/web-flasher/public/catalog`) | `ubuntu-latest` | Contract & referential integrity verifier | All 26 letter shards, HTTPS artifact enforcement, MindTheGapps & Treble GSI checks, gzip budget, live GitHub Pages CDN CORS & drift check |

## Cross-Surface Triage & Blocking Gate

`lib/triage-and-parity.mjs` aggregates every surface's evidence bundle, compares behaviour across Web, Android, and the Edge Catalog API, filters known non-product cloud noise (such as unauthenticated shared-IP `api.github.com` release-counter rate limits), posts a triaged report comment on Pull Requests, and **fails the CI check** if any persona cannot complete its journey or uncovers a high-confidence blocking product bug.

## Optional BYOK Multimodal Vision LLM Judge

Deterministic + accessibility-tree persona agents and the cross-surface parity judge run with **zero external paid secrets**. Adding any of the following repository secrets automatically activates multimodal Vision/UX screenshot review inside the triage job:

- `OPENAI_API_KEY` (optional `OPENAI_BASE_URL`, `LLM_MODEL`)
- `GEMINI_API_KEY`
- `ANTHROPIC_API_KEY`
- `OPENROUTER_API_KEY`

## Hard Rule: Cloud-Only Execution

Do not run this suite locally. Trigger it via Pull Request, push to `main`, daily schedule (`05:30 UTC`), or `workflow_dispatch` on `.github/workflows/e2e-user-agents.yml`.
