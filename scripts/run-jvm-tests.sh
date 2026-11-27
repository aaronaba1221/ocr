#!/usr/bin/env bash
# Box-only JVM build + test WITHOUT Gradle/AGP (there is no Android SDK on the build box). Mirrors the two product flavors:
#   free : src/main + src/free  compiled against a classpath with every ML Kit / Play-services / Pdfium jar REMOVED,
#          tests = src/test + src/testFree
#   play : src/main + src/play  compiled against the full classpath (ML Kit 16.0.1 + deps),
#          tests = src/test + src/testPlay
# Output goes to /tmp/lens-ocr-out (rebuildable). Usage: scripts/run-jvm-tests.sh [free|play|both]
set -euo pipefail
cd "$(dirname "$0")/.."
T=/home/box/tools
export JAVA_HOME=$T/jdk PATH=$T/jdk/bin:$T/kotlinc/bin:$PATH
PLUG=$T/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar
# PdfiumAndroid 2.0.3 classes.jar files (pdfium203/). PDFIUM_DIR=pdfium (3.0.4-alpha01 + geokt) proves the alpha still compiles too.
PDFIUM_DIR="${PDFIUM_DIR:-pdfium203}"
FULL_CP="$(cat /tmp/jars.txt):$T/cp/x_t4a/classes.jar:$(ls $T/cp/$PDFIUM_DIR/*.jar | tr '\n' ':'):$T/cp/annotation-jvm-1.9.1.jar"
FORBIDDEN='^(com/google/mlkit/|com/google/android/gms/|com/google/firebase/|com/google/android/play/|io/legere/)'
FORBIDDEN_SO='(^|/)(lib)?pdfium[^/]*\.so$'
FREE_CP=""
IFS=':' read -ra ALL <<< "$FULL_CP"
for j in "${ALL[@]}"; do
  [[ -f "$j" ]] || continue
  base="$(basename "$j")"
  # Pdfium / io.legere must not be on the free compile or test classpath.
  if [[ "$base" =~ [Pp]dfium || "$base" =~ [Ll]egere ]]; then continue; fi
  # (no `| grep -q` under pipefail: an early grep exit SIGPIPEs unzip and reads as "not found")
  if [[ $(unzip -Z1 "$j" 2>/dev/null | grep -Ec "$FORBIDDEN|$FORBIDDEN_SO" || true) -gt 0 ]]; then continue; fi
  FREE_CP="$FREE_CP:$j"
done
FREE_CP="${FREE_CP#:}"
TESTLIBS="$T/cp/junit-platform-console-standalone-6.1.3.jar:$T/cp/kotlinx-coroutines-test-jvm-1.11.0.jar"

run() { # flavor classpath
  local fl=$1 cp=$2 out=/tmp/lens-ocr-out/$1
  rm -rf "$out"; mkdir -p "$out"
  echo "=== [$fl] compile main+$fl"
  kotlinc -jvm-target 17 -nowarn -Xplugin=$PLUG -opt-in=kotlinx.serialization.ExperimentalSerializationApi \
    -cp "$cp" -d "$out/main" $(find src/main src/$fl -name '*.kt')
  local tfl=Free; [[ $fl == play ]] && tfl=Play
  echo "=== [$fl] compile test+test$tfl"
  kotlinc -jvm-target 17 -nowarn -Xplugin=$PLUG -cp "$cp:$out/main:$TESTLIBS" \
    -d "$out/test" $(find src/test src/test$tfl -name '*.kt')
  echo "=== [$fl] run"
  java -jar $T/cp/junit-platform-console-standalone-6.1.3.jar execute \
    --class-path "$cp:$out/main:$out/test:$T/cp/kotlinx-coroutines-test-jvm-1.11.0.jar" --scan-class-path "$out/test" \
    --details=summary --disable-banner 2>&1 | tee "$out/junit.txt" | grep -E "tests (successful|failed|found)|MethodSource|=> " || true
  grep -q "0 tests failed" "$out/junit.txt"
}
case "${1:-both}" in
  free) run free "$FREE_CP" ;;
  play) run play "$FULL_CP" ;;
  both) run free "$FREE_CP"; run play "$FULL_CP"
        echo "=== free classpath jar scan"; scripts/check-free-classpath.sh --jars "$FREE_CP"
        echo "=== play classpath positive control (Pdfium)"
        hit=0
        IFS=':' read -ra PJ <<< "$FULL_CP"
        for j in "${PJ[@]}"; do
          [[ -f "$j" && ( "$j" == *.jar || "$j" == *.aar ) ]] || continue
          if unzip -Z1 "$j" 2>/dev/null | grep -Eq '^io/legere/|(^|/)(lib)?pdfium[^/]*\.so$'; then hit=1; break; fi
        done
        if [[ $hit == 1 ]]; then echo "ok  play classpath contains io.legere / pdfium"; else echo "FAIL: play classpath has no Pdfium"; exit 1; fi ;;
esac
