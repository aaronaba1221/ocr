#!/usr/bin/env bash
# Verifies that the `free` flavor (F-Droid) has no ML Kit, no Google Play services (com.google.android.gms) and no
# Firebase anywhere: sources, resolved Gradle dependency graph, and (optionally) a list of jars.
#
#   scripts/check-free-classpath.sh                 # source scan + Gradle graph (needs ./gradlew and an Android SDK)
#   scripts/check-free-classpath.sh --jars a.jar:b  # source scan + jar-entry scan of an explicit classpath (box mode)
#
# Exit 0 = clean, 1 = violation found, 2 = Gradle graph could NOT be checked (reported as UNVERIFIED).
# Status 2026-11-27: the Gradle step has never run (no Android SDK on the build box) -> UNVERIFIED.
set -uo pipefail
cd "$(dirname "$0")/.."
FORBIDDEN_MODULES='com\.google\.mlkit|com\.google\.android\.gms|com\.google\.firebase|com\.google\.android\.play'
FORBIDDEN_PATHS='com/google/mlkit/|com/google/android/gms/|com/google/firebase/|com/google/android/play/'
fail=0

echo "== 1. source scan (src/main, src/free, src/testFree, src/androidTest)"
if rg -n "^\s*import\s+($FORBIDDEN_MODULES)" src/main src/free src/testFree src/androidTest 2>/dev/null; then
  echo "FAIL: Google SDK imports in sources shared with / owned by the free flavor"; fail=1
else echo "ok"; fi
if rg -n "^\s*(implementation|api|runtimeOnly|freeImplementation|freeApi|freeRuntimeOnly)\(libs\.ocr\.mlkit" build.gradle.kts; then
  echo "FAIL: ML Kit declared outside the play configurations"; fail=1
fi

if [[ "${1:-}" == "--jars" ]]; then
  echo "== 2. jar scan of the supplied classpath"
  IFS=':' read -ra JARS <<< "${2:-}"
  for j in "${JARS[@]}"; do
    [[ -f "$j" && "$j" == *.jar ]] || continue
    n=$(unzip -Z1 "$j" 2>/dev/null | grep -Ec "^($FORBIDDEN_PATHS)" || true)
    if [[ "$n" -gt 0 ]]; then echo "FAIL: $j contains $n Google SDK entries"; fail=1; fi
  done
  [[ $fail == 0 ]] && echo "ok (${#JARS[@]} entries)"
  exit $fail
fi

echo "== 2. resolved Gradle graph (freeDebug/freeRelease runtime + compile classpaths)"
GRADLEW=../gradlew; [[ -x ./gradlew ]] && GRADLEW=./gradlew
if [[ ! -x "$GRADLEW" ]]; then echo "UNVERIFIED: no gradlew found; graph not checked"; exit $(( fail ? 1 : 2 )); fi
for cfg in freeDebugRuntimeClasspath freeReleaseRuntimeClasspath freeDebugCompileClasspath freeReleaseCompileClasspath freeDebugUnitTestRuntimeClasspath; do
  out=$("$GRADLEW" -q :ocr:dependencies --configuration "$cfg" 2>&1) || { echo "UNVERIFIED: gradle failed for $cfg"; echo "$out" | tail -5; exit $(( fail ? 1 : 2 )); }
  if echo "$out" | grep -Eq "$FORBIDDEN_MODULES"; then echo "FAIL: $cfg"; echo "$out" | grep -E "$FORBIDDEN_MODULES"; fail=1; else echo "ok  $cfg"; fi
done
exit $fail
