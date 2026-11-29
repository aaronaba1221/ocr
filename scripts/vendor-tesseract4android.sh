#!/usr/bin/env bash
# Recreate third_party/Tesseract4Android from the upstream GitHub repo at a
# pinned commit, excluding the documented removals in
# scripts/check-vendor-tesseract4android.sh (Leptonica OSS-Fuzz seed-corpus
# ZIPs that fdroidserver's scanner treats as fatal "ZIP file archive" hits,
# and the unused upstream gradle-wrapper.jar).
#
# Copies every path tracked at the pinned commit via `git archive` /
# `ls-tree` (including files upstream force-adds despite .gitignore, notably
# libpng/src/pnglibconf.h). A worktree tarball or plain `git add` without -f
# will drop those files, and a clean checkout then fails to compile libpng.
# After install, this script `git add -f`s the dest and runs
# scripts/check-vendor-tesseract4android.sh, which asserts the tracked tree
# equals upstream's ls-tree minus the documented removals.
#
# Usage:
#   scripts/vendor-tesseract4android.sh
#   T4A_CLONE_URL=https://github.com/adaptech-cz/Tesseract4Android.git \
#   T4A_DEST=/path/to/third_party/Tesseract4Android \
#     scripts/vendor-tesseract4android.sh
#
# Offline: T4A_CLONE_URL can be a local git directory that contains the
# pinned commit (for example a previous clone of upstream).
#
# To only check an existing tree: scripts/check-vendor-tesseract4android.sh
set -euo pipefail

OCR="$(cd "$(dirname "$0")/.." && pwd)"
# Shared commit, official URL, and documented-removal list.
T4A_CHECK_SOURCE_ONLY=1
# shellcheck source=check-vendor-tesseract4android.sh
source "$OCR/scripts/check-vendor-tesseract4android.sh"
unset T4A_CHECK_SOURCE_ONLY

DEST="${T4A_DEST:-$OCR/third_party/Tesseract4Android}"
URL="${T4A_CLONE_URL:-$UPSTREAM_URL}"
TAG="${T4A_TAG:-4.9.0}"

# Paths upstream tracks at $COMMIT that libpng/src/.gitignore would hide.
# A plain `git add` of the vendored tree drops them; they must be force-added.
# Blob IDs are from `git ls-tree` at the pinned commit (the check script
# verifies the live ls-tree).
FORCE_TRACKED=(
  "89d5b4c8adc9e330f0eb48c2de36b7ca466139aa  tesseract4android/src/main/cpp/libpng/src/pnglibconf.h"
  "e59459818dd43f28c0d0076bab31a0d88fb436d7  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngstest/pngstest.vcxproj"
  "58f662fcdc35ef1ba3dc6a2e672bf8365449ee85  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngtest/pngtest.vcxproj"
  "c1568feb645addf7f2cb8d9fe33b57833bab83a6  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngunknown/pngunknown.vcxproj"
  "d016df815267580f89de10477ac611a93a50eeb5  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngvalid/pngvalid.vcxproj"
  "9d1b7764e56735ca118e7cc4f2eb8db31ca55897  tesseract4android/src/main/cpp/libpng/src/tests/pngstest"
)

if [[ "${1:-}" != "" ]]; then
  echo "Usage: $0   (to check an existing tree, run scripts/check-vendor-tesseract4android.sh)" >&2
  exit 2
fi

if [[ -e "$DEST/.git" && "${T4A_FORCE:-}" != 1 ]]; then
  echo "Refusing to overwrite a git worktree at $DEST (looks like a submodule)." >&2
  echo "Convert it first, or set T4A_FORCE=1." >&2
  exit 1
fi

WORKDIR="$(mktemp -d "${TMPDIR:-/tmp}/t4a-vendor.XXXXXX")"
cleanup() { rm -rf "$WORKDIR"; }
trap cleanup EXIT

echo "Cloning $URL ..."
# --no-checkout: we only need objects so `git archive` can emit every tracked
# path, including those hidden from a worktree by .gitignore.
git clone --quiet --no-checkout "$URL" "$WORKDIR/src"
git -C "$WORKDIR/src" cat-file -e "$COMMIT^{commit}"
got="$(git -C "$WORKDIR/src" rev-parse --verify "$COMMIT")"
if [[ "$got" != "$COMMIT" ]]; then
  echo "FAIL: resolved $got, expected $COMMIT" >&2
  exit 1
fi

mkdir -p "$WORKDIR/tree"
# git archive emits every ls-tree path (export-ignore is not used upstream for
# these files). This is not a worktree checkout, so .gitignore cannot drop them.
git -C "$WORKDIR/src" archive --format=tar "$COMMIT" | tar -C "$WORKDIR/tree" -xf -

# Drop only the documented removals, after checking their SHA-256 audit trail.
declare -a PRUNE_LINES=()
for line in "${T4A_PRUNE_SHA256_AND_PATHS[@]}"; do
  want_sha="${line%%  *}"
  rel="${line#*  }"
  f="$WORKDIR/tree/$rel"
  if [[ ! -f "$f" ]]; then
    echo "FAIL: expected prune file missing from git archive: $rel" >&2
    exit 1
  fi
  got_sha="$(sha256sum "$f" | awk '{print $1}')"
  if [[ "$got_sha" != "$want_sha" ]]; then
    echo "FAIL: $rel SHA-256 $got_sha != documented $want_sha" >&2
    exit 1
  fi
  PRUNE_LINES+=("$line")
  rm -f "$f"
done

# Install the pruned tree (no .git).
rm -rf "$DEST"
mkdir -p "$DEST"
tar -C "$WORKDIR/tree" -cf - . | tar -C "$DEST" -xf -

# Tree hash of the pruned sources, excluding the VENDOR record we write next.
TREE_SHA="$(
  (cd "$DEST" && find . -type f ! -name VENDOR.txt -print0 \
    | LC_ALL=C sort -z \
    | xargs -0 sha256sum \
    | sha256sum | awk '{print $1}')
)"

FORCE_NOTE="$(printf '%s\n' "${FORCE_TRACKED[@]}")"
REMOVAL_NOTE="$(printf '%s\n' "${PRUNE_LINES[@]}")"

cat > "$DEST/VENDOR.txt" <<REC
Vendored Tesseract4Android sources for :ocr
==========================================

Upstream:  $UPSTREAM_URL
Tag:       $TAG
Commit:    $COMMIT
Tree SHA-256 (all files except this VENDOR.txt): $TREE_SHA

This directory is a copy of the upstream tree at the commit above, with only
the documented removals listed below. Licence notices (Apache-2.0 wrapper,
Tesseract LICENSE, leptonica-license.txt, libjpeg README, libpng LICENSE,
etc.) are kept intact. Recreate with: scripts/vendor-tesseract4android.sh
Check with: scripts/check-vendor-tesseract4android.sh

The copy is taken from \`git archive\` (every path \`git ls-tree -r\` reports at
the pinned commit), not from a worktree checkout. Upstream force-adds these
files despite tesseract4android/src/main/cpp/libpng/src/.gitignore
(\`pnglibconf.[ch]\`, \`pngstest\`, \`pngtest\`, \`pngunknown\`, \`pngvalid\`).
A plain \`git add\` of this directory will drop them again and a clean
checkout will fail to compile libpng. The vendor script always uses
\`git add -f\` and then runs the check script. Do not amend the vendored
.gitignore files (their blobs must stay exact).

Force-tracked files and their git blob IDs at $COMMIT:
$FORCE_NOTE

Documented removals (SHA-256 and path, as found at $COMMIT):
$REMOVAL_NOTE

The three Leptonica paths are OSS-Fuzz seed-corpus ZIP files; fdroidserver
2.4.6 scan_source treats any committed .zip as a fatal "ZIP file archive"
hit (handleproblem). gradle/wrapper/gradle-wrapper.jar is not a fatal:
scan_source always auto-removes gradle-wrapper.jar, gradlew and gradlew.bat
via removeproblem (INFO, return 0) and never sends the wrapper jar through
the generic "Java JAR file" handler. It is still removed here because our
build drives :tesseract4android with the repo-root / verify Gradle, not the
vendored wrapper, so the binary is unused. gradlew and gradlew.bat are
left in the tree; the scanner will auto-remove them during a build.
REC

# Stage with -f so libpng's .gitignore cannot drop the force-tracked files.
# Parent .gitignore negation rules cannot override a nested .gitignore.
if [[ -d "$OCR/.git" || -f "$OCR/.git" ]]; then
  dest_abs="$(cd "$DEST" && pwd)"
  repo_abs="$(cd "$OCR" && pwd)"
  if [[ "$dest_abs" == "$repo_abs"/* ]]; then
    prefix="${dest_abs#"$repo_abs"/}"
    git -C "$OCR" add -f -- "$prefix"
    echo "Staged $prefix with git add -f."
  fi
fi

echo "Vendored $COMMIT (tag $TAG) to $DEST"
echo "Pruned ${#PRUNE_LINES[@]} documented removals; tree SHA-256 $TREE_SHA"

T4A_CLONE_URL="$WORKDIR/src" T4A_DEST="$DEST" "$OCR/scripts/check-vendor-tesseract4android.sh"
