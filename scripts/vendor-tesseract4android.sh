#!/usr/bin/env bash
# Recreate third_party/Tesseract4Android from the upstream GitHub repo at a
# pinned commit, excluding Leptonica OSS-Fuzz seed-corpus ZIP files that
# fdroidserver's scanner treats as fatal "ZIP file archive" hits.
#
# Upstream submodule content cannot be deleted without a fork. This script
# vendors a pruned source tree into the ocr repo so an F-Droid recipe needs
# no rm:/scandelete:/scanignore: line for those ZIPs.
#
# Usage:
#   scripts/vendor-tesseract4android.sh
#   T4A_CLONE_URL=https://github.com/adaptech-cz/Tesseract4Android.git \
#   T4A_DEST=/path/to/third_party/Tesseract4Android \
#     scripts/vendor-tesseract4android.sh
#
# Offline: T4A_CLONE_URL can be a local git directory that contains the
# pinned commit (for example the previous submodule git dir).
set -euo pipefail

OCR="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${T4A_DEST:-$OCR/third_party/Tesseract4Android}"
# Official upstream, always recorded in VENDOR.txt. T4A_CLONE_URL may point at a
# local git directory that already has the pinned commit (offline / faster).
UPSTREAM_URL="https://github.com/adaptech-cz/Tesseract4Android.git"
URL="${T4A_CLONE_URL:-$UPSTREAM_URL}"
COMMIT="${T4A_COMMIT:-15c534717b1cb58261b58d4e4c1200c7f81f668c}"
TAG="${T4A_TAG:-4.9.0}"

FUZZ_REL="tesseract4android/src/main/cpp/leptonica/src/prog/fuzzing"
PRUNE_ZIPS=(
  barcode_fuzzer_seed_corpus.zip
  general_corpus.zip
  pixa_recog_fuzzer_seed_corpus.zip
)

if [[ -e "$DEST/.git" && "${T4A_FORCE:-}" != 1 ]]; then
  echo "Refusing to overwrite a git worktree at $DEST (looks like a submodule)." >&2
  echo "Convert it first, or set T4A_FORCE=1." >&2
  exit 1
fi

WORKDIR="$(mktemp -d "${TMPDIR:-/tmp}/t4a-vendor.XXXXXX")"
cleanup() { rm -rf "$WORKDIR"; }
trap cleanup EXIT

echo "Cloning $URL ..."
git clone --quiet "$URL" "$WORKDIR/src"
git -C "$WORKDIR/src" checkout --quiet --detach "$COMMIT"
got="$(git -C "$WORKDIR/src" rev-parse HEAD)"
if [[ "$got" != "$COMMIT" ]]; then
  echo "FAIL: checked out $got, expected $COMMIT" >&2
  exit 1
fi

# Record SHA-256 of the files we are about to drop (audit trail).
declare -a PRUNE_HASHES=()
for z in "${PRUNE_ZIPS[@]}"; do
  f="$WORKDIR/src/$FUZZ_REL/$z"
  if [[ ! -f "$f" ]]; then
    echo "FAIL: expected prune file missing: $FUZZ_REL/$z" >&2
    exit 1
  fi
  PRUNE_HASHES+=("$(sha256sum "$f" | awk '{print $1}')  $FUZZ_REL/$z")
  rm -f "$f"
done

# Install the pruned tree (no .git). tar is used because rsync may be absent.
rm -rf "$DEST"
mkdir -p "$DEST"
tar -C "$WORKDIR/src" --exclude=.git -cf - . | tar -C "$DEST" -xf -

# Tree hash of the pruned sources, excluding the VENDOR record we write next.
TREE_SHA="$(
  (cd "$DEST" && find . -type f ! -name VENDOR.txt -print0 \
    | LC_ALL=C sort -z \
    | xargs -0 sha256sum \
    | sha256sum | awk '{print $1}')
)"

cat > "$DEST/VENDOR.txt" <<REC
Vendored Tesseract4Android sources for :ocr
==========================================

Upstream:  $UPSTREAM_URL
Tag:       $TAG
Commit:    $COMMIT
Pruned:    Leptonica OSS-Fuzz seed-corpus ZIP files (fdroid scanner: "ZIP file archive")
Tree SHA-256 (all files except this VENDOR.txt): $TREE_SHA

This directory is a copy of the upstream tree at the commit above, with only
the following files removed. Licence notices (Apache-2.0 wrapper, Tesseract
LICENSE, leptonica-license.txt, libjpeg README, libpng LICENSE, etc.) are
kept intact. Recreate with: scripts/vendor-tesseract4android.sh

Removed files and their SHA-256 as found at $COMMIT:
$(printf '%s\n' "${PRUNE_HASHES[@]}")
REC

echo "Vendored $COMMIT (tag $TAG) to $DEST"
echo "Pruned ${#PRUNE_ZIPS[@]} ZIP files; tree SHA-256 $TREE_SHA"
