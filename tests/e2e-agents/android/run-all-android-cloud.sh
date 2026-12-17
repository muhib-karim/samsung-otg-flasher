#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:?Usage: run-all-android-cloud.sh <apk-path> <out-dir>}"
OUT_DIR="${2:?Usage: run-all-android-cloud.sh <apk-path> <out-dir>}"

export PATH="$HOME/.maestro/bin:$PATH"

# Suppress unrelated emulator OS ANR dialogs (e.g. Pixel Launcher ANR after boot)
adb shell settings put global hide_error_dialogs 1 || true
adb shell settings put secure anr_show_background 0 || true
adb shell wm dismiss-keyguard || true
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS || true

echo "=== [1/2] Running Callstack agent-device Autonomous Android Personas ==="
node tests/e2e-agents/android/run-android-persona.mjs --apk "$APK_PATH" --out "$OUT_DIR"

echo "=== [2/2] Running mobile-dev-inc/maestro Declarative Android Flow ==="
node tests/e2e-agents/android/run-maestro-flow.mjs --out "$OUT_DIR"
