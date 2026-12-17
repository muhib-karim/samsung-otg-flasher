#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:?Usage: run-all-android-cloud.sh <apk-path> <out-dir>}"
OUT_DIR="${2:?Usage: run-all-android-cloud.sh <apk-path> <out-dir>}"

export PATH="$HOME/.maestro/bin:$PATH"

echo "=== [1/2] Running Callstack agent-device Autonomous Android Personas ==="
node tests/e2e-agents/android/run-android-persona.mjs --apk "$APK_PATH" --out "$OUT_DIR"

echo "=== [2/2] Running mobile-dev-inc/maestro Declarative Android Flow ==="
node tests/e2e-agents/android/run-maestro-flow.mjs --out "$OUT_DIR"
