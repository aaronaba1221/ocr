#!/usr/bin/env bash
# Real Gradle/AGP verification of :ocr and :tesseract4android WITHOUT the app repo: generates a throw-away Gradle root in
# /tmp/gverify that includes only these two modules, then (1) builds the Tesseract4Android AAR from the submodule with the
# NDK, (2) compiles both :ocr flavors incl. androidTest sources, (3) runs both flavors' JVM unit tests, (4) runs the free-classpath check.
# Needs: git submodule initialised, Gradle >= 9.9 on PATH or GRADLE_CMD, ANDROID_SDK_ROOT with platform android-35,
# NDK 27.3.13750724 and CMake 3.31.6 (override with -Pocr.ndk.version / -Pocr.cmake.version via GRADLE_ARGS).
# Memory: defaults to -Xmx1536m, --max-workers=2, --no-parallel (shared 16 GB box). Override with GRADLE_JVMARGS /
# GRADLE_MAX_WORKERS. Scratch root: GVERIFY_ROOT (default /tmp/gverify). Isolate daemons with GRADLE_USER_HOME.
# Usage: scripts/gradle-verify.sh [all|native|compile|test|free-check]    ABIs: OCR_ABIS=arm64-v8a (default) or "all"
set -euo pipefail
cd "$(dirname "$0")/.."
OCR="$(pwd)"
SDK="${ANDROID_SDK_ROOT:-/workspace/android-sdk}"
G="${GRADLE_CMD:-gradle}"
ROOT="${GVERIFY_ROOT:-/tmp/gverify}"
WORKERS="${GRADLE_MAX_WORKERS:-2}"
JVMARGS="${GRADLE_JVMARGS:--Xmx1536m}"
mkdir -p "$ROOT/gradle"
# compileSdk: the installed platform (the catalog value is a placeholder owned by :app)
# Highest integer API platform (ignore preview ids like 37.0 / 37.2, which are not valid compileSdk Ints).
PLAT=$(ls "$SDK/platforms" | sed -n 's/^android-//p' | grep -E '^[0-9]+$' | sort -n | tail -1)
sed "s/^compileSdk = .*/compileSdk = \"$PLAT\"/" gradle/libs.versions.toml > "$ROOT/gradle/libs.versions.toml"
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
  all)        "$OCR/scripts/gradle-verify.sh" native; "$OCR/scripts/gradle-verify.sh" compile
              "$OCR/scripts/gradle-verify.sh" test; "$OCR/scripts/gradle-verify.sh" free-check ;;
esac
