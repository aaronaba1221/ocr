#!/usr/bin/env bash
# Real Gradle/AGP verification of :ocr and :tesseract4android WITHOUT the app repo: generates a throw-away Gradle root in
# /tmp/gverify that includes only these two modules, then (1) builds the Tesseract4Android AAR from the submodule with the
# NDK, (2) compiles both :ocr flavors incl. androidTest sources, (3) runs both flavors' JVM unit tests, (4) runs the free-classpath check.
# Needs: third_party/Tesseract4Android vendored (scripts/vendor-tesseract4android.sh), Gradle >= 9.9 on PATH or GRADLE_CMD, ANDROID_SDK_ROOT with platform android-37
# (PdfiumAndroid 2.0.3 minCompileSdk), NDK 27.3.13750724 and CMake 3.31.6 (override with -Pocr.ndk.version /
# -Pocr.cmake.version via GRADLE_ARGS).
# Memory: defaults to -Xmx1536m, --max-workers=2, --no-parallel (shared 16 GB box). Override with GRADLE_JVMARGS /
# GRADLE_MAX_WORKERS. Scratch root: GVERIFY_ROOT (default /tmp/gverify). Isolate daemons with GRADLE_USER_HOME.
# Usage: scripts/gradle-verify.sh [all|native|compile|test|free-check|lint]    ABIs: OCR_ABIS=arm64-v8a (default) or "all"
# compileSdk: OCR_COMPILE_SDK / OCR_COMPILE_SDK_MINOR, else the app catalog if present, else 37.
set -euo pipefail
cd "$(dirname "$0")/.."
OCR="$(pwd)"
SDK="${ANDROID_SDK_ROOT:-/workspace/android-sdk}"
G="${GRADLE_CMD:-gradle}"
ROOT="${GVERIFY_ROOT:-/tmp/gverify}"
WORKERS="${GRADLE_MAX_WORKERS:-2}"
JVMARGS="${GRADLE_JVMARGS:--Xmx1536m}"
mkdir -p "$ROOT/gradle"
# compileSdk 37 is the default (PdfiumAndroid 2.0.3 minCompileSdk=37). Prefer the app catalog if this
# checkout sits next to the app (Jojo: compileSdk=37, compileSdkMinor=2). Dotted values are accepted by
# :ocr / :tesseract4android applyOcrCompileSdk(). Fail if the major is below Pdfium's minimum.
PDFIUM_MIN_COMPILE_SDK=37
COMPILE_SDK="${OCR_COMPILE_SDK:-}"
COMPILE_SDK_MINOR="${OCR_COMPILE_SDK_MINOR:-}"
if [[ -z "$COMPILE_SDK" ]]; then
  for cand in "$OCR/../app/gradle/libs.versions.toml" /workspace/ebook-app/app/gradle/libs.versions.toml; do
    if [[ -f "$cand" ]]; then
      COMPILE_SDK="$(sed -n 's/^compileSdk = \"\(.*\)\"/\1/p' "$cand" | head -1)"
      [[ -z "$COMPILE_SDK_MINOR" ]] && COMPILE_SDK_MINOR="$(sed -n 's/^compileSdkMinor = \"\(.*\)\"/\1/p' "$cand" | head -1)"
      break
    fi
  done
fi
COMPILE_SDK="${COMPILE_SDK:-37}"
COMPILE_MAJOR="${COMPILE_SDK%%.*}"
if ! [[ "$COMPILE_MAJOR" =~ ^[0-9]+$ ]] || (( COMPILE_MAJOR < PDFIUM_MIN_COMPILE_SDK )); then
  echo "FAIL: compileSdk $COMPILE_SDK (major ${COMPILE_MAJOR:-unset}) is below PdfiumAndroid 2.0.3 minCompileSdk $PDFIUM_MIN_COMPILE_SDK" >&2
  exit 1
fi
# The platform must exist. 37 maps to android-37 / android-37.0 / android-37.2 (minor, if set).
if [[ -n "$COMPILE_SDK_MINOR" && -d "$SDK/platforms/android-${COMPILE_MAJOR}.${COMPILE_SDK_MINOR}" ]]; then
  echo "compileSdk ${COMPILE_MAJOR}.${COMPILE_SDK_MINOR} (platform android-${COMPILE_MAJOR}.${COMPILE_SDK_MINOR})"
elif [[ -d "$SDK/platforms/android-$COMPILE_SDK" || -d "$SDK/platforms/android-$COMPILE_MAJOR" || -d "$SDK/platforms/android-${COMPILE_MAJOR}.0" ]]; then
  echo "compileSdk $COMPILE_SDK"
else
  echo "FAIL: no SDK platform for compileSdk $COMPILE_SDK (minor '${COMPILE_SDK_MINOR:-}') under $SDK/platforms" >&2
  ls "$SDK/platforms" >&2 || true
  exit 1
fi
sed "s/^compileSdk = .*/compileSdk = \"$COMPILE_SDK\"/" gradle/libs.versions.toml > "$ROOT/gradle/libs.versions.toml"
if [[ -n "$COMPILE_SDK_MINOR" ]]; then
  if grep -q '^compileSdkMinor = ' "$ROOT/gradle/libs.versions.toml"; then
    sed -i "s/^compileSdkMinor = .*/compileSdkMinor = \"$COMPILE_SDK_MINOR\"/" "$ROOT/gradle/libs.versions.toml"
  else
    # Insert after the compileSdk line so the VersionCatalog accessor exists.
    sed -i "/^compileSdk = /a compileSdkMinor = \"$COMPILE_SDK_MINOR\"" "$ROOT/gradle/libs.versions.toml"
  fi
fi
echo "sdk.dir=$SDK" > "$ROOT/local.properties"
{ echo "org.gradle.jvmargs=$JVMARGS"; echo "org.gradle.parallel=false"; echo "org.gradle.workers.max=$WORKERS"; echo "android.useAndroidX=true"; [[ "${OCR_ABIS:-arm64-v8a}" != all ]] && echo "ocr.abis=${OCR_ABIS:-arm64-v8a}"; } > "$ROOT/gradle.properties"
cat > "$ROOT/settings.gradle.kts" <<EOS
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "verify"
include(":tesseract4android"); project(":tesseract4android").projectDir = file("$OCR/native/tesseract4android")
include(":ocr"); project(":ocr").projectDir = file("$OCR")
EOS
echo "" > "$ROOT/build.gradle.kts"
cd "$ROOT"
case "${1:-all}" in
  native)     $G --max-workers=$WORKERS --no-parallel --console=plain ${GRADLE_ARGS:-} :tesseract4android:assembleRelease ;;
  compile)    $G --max-workers=$WORKERS --no-parallel --console=plain ${GRADLE_ARGS:-} :ocr:compileFreeDebugKotlin :ocr:compilePlayDebugKotlin :ocr:compileFreeDebugAndroidTestKotlin :ocr:compilePlayDebugAndroidTestKotlin ;;
  test)       $G --max-workers=$WORKERS --no-parallel --console=plain ${GRADLE_ARGS:-} :ocr:testFreeDebugUnitTest :ocr:testPlayDebugUnitTest ;;
  free-check) GRADLE_CMD="$G" GRADLE_PROJECT_DIR="$ROOT" "$OCR/scripts/check-free-classpath.sh" ;;
  lint)       $G --max-workers=$WORKERS --no-parallel --console=plain ${GRADLE_ARGS:-} :ocr:lintFreeRelease :ocr:lintPlayRelease ;;
  all)        "$OCR/scripts/gradle-verify.sh" native; "$OCR/scripts/gradle-verify.sh" compile
              "$OCR/scripts/gradle-verify.sh" test; "$OCR/scripts/gradle-verify.sh" free-check ;;
esac
