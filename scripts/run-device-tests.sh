#!/usr/bin/env bash
# Connected androidTests of :ocr on ONE emulator/device that YOU name (shared adb server: never run without a serial).
#   ANDROID_SERIAL=emulator-5560 OCR_ABIS=x86_64 scripts/run-device-tests.sh free|play [extra instrumentation args]
# Needs the big assets: scripts/prepare-device-assets.sh (default dir /workspace/ocr-device-assets, override OCR_TEST_ASSETS).
# Generates the throw-away Gradle root through scripts/gradle-verify.sh (same memory limits, GVERIFY_ROOT / GRADLE_USER_HOME honoured).
# Instrumentation args are passed as  -Pandroid.testInstrumentationRunnerArguments.<key>=<value>, e.g.
#   class=app.ebook.ocr.TesseractEngineInstrumentedTest#maxInstancesOneSerializesConcurrentCalls   ocr.pages=p07,p08   ocr.extra=false
# The emulator is NOT started or stopped here. A no-KVM emulator needs ~4 min per full-size page (functional runs only).
set -euo pipefail
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to your own emulator serial}"
export ANDROID_SERIAL
FLAVOR="${1:?usage: run-device-tests.sh free|play [key=value ...]}"; shift || true
case "$FLAVOR" in free) TASK=:ocr:connectedFreeDebugAndroidTest ;; play) TASK=:ocr:connectedPlayDebugAndroidTest ;; *) echo "flavor must be free or play" >&2; exit 2 ;; esac
HERE="$(cd "$(dirname "$0")" && pwd)"
export OCR_TEST_ASSETS="${OCR_TEST_ASSETS:-/workspace/ocr-device-assets}"
[[ -d "$OCR_TEST_ASSETS/bench" ]] || { echo "missing assets: run scripts/prepare-device-assets.sh" >&2; exit 2; }
export GVERIFY_ROOT="${GVERIFY_ROOT:-/tmp/gverify-device}"
mkdir -p "$GVERIFY_ROOT"
"$HERE/gradle-verify.sh" compile   # (re)generates the root; also proves the androidTest sources compile
ARGS=""; for kv in "$@"; do ARGS="$ARGS -Pandroid.testInstrumentationRunnerArguments.$kv"; done
cd "$GVERIFY_ROOT"
exec "${GRADLE_CMD:-gradle}" --max-workers="${GRADLE_MAX_WORKERS:-2}" --no-parallel --console=plain --continue \
  -I "$HERE/device-assets-init.gradle" ${GRADLE_ARGS:-} $ARGS "$TASK"
