#!/usr/bin/env bash
# Verifies that the `free` flavor (F-Droid) has no ML Kit, no Google Play services (com.google.android.gms), no
# Firebase, and no Pdfium / io.legere (Maven PdfiumAndroid or any pdfium artifact / .so) anywhere: sources,
# resolved Gradle dependency graph, resolved files (AAR/JAR/.so), and (optionally) a list of jars.
#
#   scripts/check-free-classpath.sh                 # source scan + Gradle graph + resolved-file scan
#   scripts/check-free-classpath.sh --jars a.jar:b  # source scan + jar-entry scan of an explicit classpath (box mode)
#
# Exit 0 = clean, 1 = violation found, 2 = Gradle graph could NOT be checked (reported as UNVERIFIED).
# Status: see README (the Gradle step is run with GRADLE_CMD/GRADLE_PROJECT_DIR against a scratch root that includes :ocr).
set -uo pipefail
cd "$(dirname "$0")/.."
FORBIDDEN_MODULES='com\.google\.mlkit|com\.google\.android\.gms|com\.google\.firebase|com\.google\.android\.play|io\.legere|pdfiumandroid|pdfium-android|libpdfium'
FORBIDDEN_PATHS='com/google/mlkit/|com/google/android/gms/|com/google/firebase/|com/google/android/play/|io/legere/'
FORBIDDEN_SO='(^|/)(lib)?pdfium[^/]*\.so$'
fail=0

echo "== 1. source scan (src/main, src/free, src/testFree, src/androidTest)"
if rg -n "^\s*import\s+($FORBIDDEN_MODULES)" src/main src/free src/testFree src/androidTest 2>/dev/null; then
  echo "FAIL: Google SDK or Pdfium imports in sources shared with / owned by the free flavor"; fail=1
else echo "ok"; fi
if rg -n "^\s*(implementation|api|runtimeOnly|freeImplementation|freeApi|freeRuntimeOnly)\(libs\.ocr\.(mlkit|pdfiumandroid)" build.gradle.kts; then
  echo "FAIL: ML Kit or Pdfium declared outside the play configurations"; fail=1
fi

jar_is_forbidden() {
  local j="$1"
  [[ -f "$j" ]] || return 1
  local base
  base="$(basename "$j")"
  if [[ "$base" =~ [Pp]dfium || "$base" =~ [Ll]egere ]]; then
    return 0
  fi
  if [[ "$j" == *.jar || "$j" == *.aar ]]; then
    if unzip -Z1 "$j" 2>/dev/null | grep -Eq "^($FORBIDDEN_PATHS)|$FORBIDDEN_SO"; then
      return 0
    fi
  fi
  if [[ "$j" == *.so && "$base" =~ [Pp]dfium ]]; then
    return 0
  fi
  return 1
}

if [[ "${1:-}" == "--jars" ]]; then
  echo "== 2. jar scan of the supplied classpath"
  IFS=':' read -ra JARS <<< "${2:-}"
  for j in "${JARS[@]}"; do
    [[ -f "$j" ]] || continue
    if jar_is_forbidden "$j"; then
      echo "FAIL: $j contains Google SDK, io.legere, or pdfium entries / natives"
      fail=1
    fi
  done
  [[ $fail == 0 ]] && echo "ok (${#JARS[@]} entries)"
  exit $fail
fi

echo "== 2. resolved Gradle graph (freeDebug/freeRelease runtime + compile classpaths)"
# GRADLE_CMD: gradle executable (default ./gradlew or ../gradlew). GRADLE_PROJECT_DIR: the Gradle root that includes :ocr
# (default: the parent of this module, i.e. the app root). Also needs ANDROID_HOME / local.properties.
GRADLEW="${GRADLE_CMD:-}"
if [[ -z "$GRADLEW" ]]; then GRADLEW=../gradlew; [[ -x ./gradlew ]] && GRADLEW=./gradlew; GRADLEW="$(cd "$(dirname "$GRADLEW")" && pwd)/$(basename "$GRADLEW")"; fi
if ! command -v "$GRADLEW" >/dev/null 2>&1 && [[ ! -x "$GRADLEW" ]]; then echo "UNVERIFIED: no gradle found; graph not checked"; exit $(( fail ? 1 : 2 )); fi
cd "${GRADLE_PROJECT_DIR:-..}"
# Positive control: the play graph MUST contain ML Kit and Pdfium, otherwise this check could not detect anything.
ctl=$("$GRADLEW" -q :ocr:dependencies --configuration playDebugRuntimeClasspath 2>&1) || { echo "UNVERIFIED: gradle failed for the play control"; echo "$ctl" | tail -5; exit $(( fail ? 1 : 2 )); }
if echo "$ctl" | grep -Eq "com\.google\.mlkit"; then echo "ok  control: playDebugRuntimeClasspath contains ML Kit (check is sensitive)"; else echo "UNVERIFIED: control failed, ML Kit not in play graph; the free result would be meaningless"; exit 2; fi
if echo "$ctl" | grep -Eq "io\.legere|pdfiumandroid"; then echo "ok  control: playDebugRuntimeClasspath contains PdfiumAndroid (check is sensitive)"; else echo "UNVERIFIED: control failed, Pdfium not in play graph; the free result would be meaningless"; exit 2; fi
for cfg in freeDebugRuntimeClasspath freeReleaseRuntimeClasspath freeDebugCompileClasspath freeReleaseCompileClasspath freeDebugUnitTestRuntimeClasspath; do
  out=$("$GRADLEW" -q :ocr:dependencies --configuration "$cfg" 2>&1) || { echo "UNVERIFIED: gradle failed for $cfg"; echo "$out" | tail -5; exit $(( fail ? 1 : 2 )); }
  if echo "$out" | grep -Eq "$FORBIDDEN_MODULES"; then echo "FAIL: $cfg"; echo "$out" | grep -E "$FORBIDDEN_MODULES"; fail=1; else echo "ok  $cfg"; fi
done

echo "== 3. resolved files (ban pdfium/.so in free; play must contain libpdfium.so)"
play_files=$("$GRADLEW" -q :ocr:ocrPrintResolvedFiles -Pocr.classpath=playDebugRuntimeClasspath 2>&1) || { echo "UNVERIFIED: could not list play resolved files"; echo "$play_files" | tail -5; exit $(( fail ? 1 : 2 )); }
play_so=0
contains_pdfium_so() {
  local f="$1"
  if [[ -f "$f" ]]; then
    if [[ "$f" == *.aar || "$f" == *.jar ]]; then
      unzip -Z1 "$f" 2>/dev/null | grep -Eq "$FORBIDDEN_SO" && return 0
    fi
    [[ "$f" == *.so && "$(basename "$f")" =~ [Pp]dfium ]] && return 0
  elif [[ -d "$f" ]]; then
    find "$f" -type f -iname '*pdfium*.so' 2>/dev/null | grep -q . && return 0
  fi
  return 1
}
while IFS= read -r f; do
  [[ -n "$f" ]] || continue
  if contains_pdfium_so "$f"; then play_so=1; break; fi
done <<< "$play_files"
if [[ $play_so == 1 ]]; then echo "ok  control: playDebugRuntimeClasspath contains a pdfium .so"; else echo "UNVERIFIED: control failed, no pdfium .so in play resolved files"; exit 2; fi

for cfg in freeDebugRuntimeClasspath freeReleaseRuntimeClasspath freeDebugCompileClasspath freeReleaseCompileClasspath freeDebugUnitTestRuntimeClasspath; do
  files=$("$GRADLEW" -q :ocr:ocrPrintResolvedFiles -Pocr.classpath="$cfg" 2>&1) || { echo "UNVERIFIED: could not list files for $cfg"; echo "$files" | tail -5; exit $(( fail ? 1 : 2 )); }
  hit=0
  while IFS= read -r f; do
    [[ -n "$f" ]] || continue
    if jar_is_forbidden "$f" || contains_pdfium_so "$f"; then
      echo "FAIL: $cfg file $f"
      hit=1
      fail=1
    fi
  done <<< "$files"
  [[ $hit == 0 ]] && echo "ok  files $cfg"
done
exit $fail
