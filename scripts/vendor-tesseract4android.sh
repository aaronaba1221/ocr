#!/usr/bin/env bash
# Recreate third_party/Tesseract4Android from the upstream GitHub repo at a
# pinned commit, excluding Leptonica OSS-Fuzz seed-corpus ZIP files that
# fdroidserver's scanner treats as fatal "ZIP file archive" hits.
#
# Copies every path tracked at the pinned commit via `git archive` / `ls-tree`
# (including files upstream force-adds despite .gitignore, notably
# libpng/src/pnglibconf.h). A worktree tarball or plain `git add` without -f
# will drop those files, and a clean checkout then fails to compile libpng.
# After install, this script `git add -f`s the dest and asserts the staged
# tree equals upstream's tracked list minus the three ZIPs (plus VENDOR.txt).
#
# Usage:
#   scripts/vendor-tesseract4android.sh
#   scripts/vendor-tesseract4android.sh --check
#   T4A_CLONE_URL=https://github.com/adaptech-cz/Tesseract4Android.git \
#   T4A_DEST=/path/to/third_party/Tesseract4Android \
#     scripts/vendor-tesseract4android.sh
#
# Offline: T4A_CLONE_URL can be a local git directory that contains the
# pinned commit (for example a previous clone of upstream).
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

# Paths upstream tracks at $COMMIT that libpng/src/.gitignore would hide.
# A plain `git add` of the vendored tree drops them; they must be force-added.
# Blob IDs are from `git ls-tree` at the pinned commit (verified by this script
# against live ls-tree when a clone is available).
FORCE_TRACKED=(
  "89d5b4c8adc9e330f0eb48c2de36b7ca466139aa  tesseract4android/src/main/cpp/libpng/src/pnglibconf.h"
  "e59459818dd43f28c0d0076bab31a0d88fb436d7  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngstest/pngstest.vcxproj"
  "58f662fcdc35ef1ba3dc6a2e672bf8365449ee85  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngtest/pngtest.vcxproj"
  "c1568feb645addf7f2cb8d9fe33b57833bab83a6  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngunknown/pngunknown.vcxproj"
  "d016df815267580f89de10477ac611a93a50eeb5  tesseract4android/src/main/cpp/libpng/src/projects/vstudio/pngvalid/pngvalid.vcxproj"
  "9d1b7764e56735ca118e7cc4f2eb8db31ca55897  tesseract4android/src/main/cpp/libpng/src/tests/pngstest"
)

is_prune_zip() {
  local rel="$1"
  local z
  for z in "${PRUNE_ZIPS[@]}"; do
    if [[ "$rel" == "$FUZZ_REL/$z" ]]; then
      return 0
    fi
  done
  return 1
}

# Write "blob<TAB>mode<TAB>path" for every upstream-tracked file except prune ZIPs.
upstream_expected() {
  local src="$1"
  git -C "$src" ls-tree -r "$COMMIT" | awk -F'\t' '{
    mode=$1; sub(/ .*/,"",mode)
    rest=$1; sub(/^[^ ]+ /,"",rest)
    typ=rest; sub(/ .*/,"",typ)
    blob=rest; sub(/^[^ ]+ /,"",blob)
    path=$2
    print blob "\t" mode "\t" path
  }' | while IFS=$'\t' read -r blob mode path; do
    if is_prune_zip "$path"; then
      continue
    fi
    printf '%s\t%s\t%s\n' "$blob" "$mode" "$path"
  done | LC_ALL=C sort -t$'\t' -k3
}

# Dest file list as "blob<TAB>mode<TAB>path", excluding VENDOR.txt.
dest_listing() {
  local dest="$1"
  (
    cd "$dest" || exit 1
    find . -type f ! -name VENDOR.txt -print | sed 's|^\./||' | LC_ALL=C sort \
      | while IFS= read -r path; do
          blob="$(git hash-object "$path")"
          if [[ -x "$path" ]]; then mode=100755; else mode=100644; fi
          printf '%s\t%s\t%s\n' "$blob" "$mode" "$path"
        done
  )
}

assert_lists_equal() {
  local expected="$1"
  local actual="$2"
  local label="$3"
  if ! cmp -s "$expected" "$actual"; then
    echo "FAIL: $label does not match upstream tracked files minus prune ZIPs." >&2
    echo "--- expected vs actual (blob, mode, path) ---" >&2
    diff -u "$expected" "$actual" >&2 || true
    exit 1
  fi
}

assert_force_tracked_blobs() {
  local src="${1:-}"
  if [[ -n "$src" ]]; then
    local line blob path got
    for line in "${FORCE_TRACKED[@]}"; do
      blob="${line%%  *}"
      path="${line#*  }"
      got="$(git -C "$src" ls-tree "$COMMIT" -- "$path" | awk '{print $3}')"
      if [[ "$got" != "$blob" ]]; then
        echo "FAIL: FORCE_TRACKED blob for $path is $got, script lists $blob" >&2
        exit 1
      fi
    done
  fi
}

# Confirm the 6 force-tracked files are in the git index with the expected blobs.
assert_index_force_tracked() {
  local repo="$1"
  local prefix="$2"
  local line blob path got
  for line in "${FORCE_TRACKED[@]}"; do
    blob="${line%%  *}"
    path="${line#*  }"
    got="$(git -C "$repo" ls-files -s -- "$prefix/$path" | awk '{print $2}')"
    if [[ -z "$got" ]]; then
      echo "FAIL: $prefix/$path is not in the git index (likely dropped by .gitignore; use git add -f)." >&2
      exit 1
    fi
    if [[ "$got" != "$blob" ]]; then
      echo "FAIL: $prefix/$path index blob $got != expected $blob" >&2
      exit 1
    fi
    # git hash-object of the worktree file, if present
    if [[ -f "$repo/$prefix/$path" ]]; then
      local ho
      ho="$(git -C "$repo" hash-object "$prefix/$path")"
      if [[ "$ho" != "$blob" ]]; then
        echo "FAIL: $prefix/$path worktree hash-object $ho != expected $blob" >&2
        exit 1
      fi
    fi
  done
}

staged_listing() {
  local repo="$1"
  local prefix="$2"
  git -C "$repo" ls-files -s -- "$prefix" | awk -v pre="$prefix/" '{
    blob=$2
    mode=$1
    path=$4
    for (i=5;i<=NF;i++) path=path " " $i
    sub("^" pre, "", path)
    if (path == "VENDOR.txt") next
    print blob "\t" mode "\t" path
  }' | LC_ALL=C sort -t$'\t' -k3
}

rel_dest_prefix() {
  local dest="$1"
  local repo="$2"
  local dest_abs repo_abs
  dest_abs="$(cd "$dest" && pwd)"
  repo_abs="$(cd "$repo" && pwd)"
  if [[ "$dest_abs" == "$repo_abs"/* ]]; then
    echo "${dest_abs#"$repo_abs"/}"
  else
    echo ""
  fi
}

do_check() {
  local prefix
  if [[ ! -d "$DEST" ]]; then
    echo "FAIL: dest does not exist: $DEST" >&2
    exit 1
  fi
  if [[ ! -f "$DEST/VENDOR.txt" ]]; then
    echo "FAIL: missing $DEST/VENDOR.txt" >&2
    exit 1
  fi
  if [[ ! -d "$OCR/.git" && ! -f "$OCR/.git" ]]; then
    echo "FAIL: $OCR is not a git worktree; cannot check the index." >&2
    exit 1
  fi
  prefix="$(rel_dest_prefix "$DEST" "$OCR")"
  if [[ -z "$prefix" ]]; then
    echo "FAIL: dest $DEST is not inside $OCR" >&2
    exit 1
  fi
  assert_index_force_tracked "$OCR" "$prefix"
  echo "OK: 6 force-tracked libpng files are in the index with upstream blob IDs."

  # Full tree comparison if a clone of the pinned commit is available.
  if [[ -n "${T4A_CLONE_URL:-}" ]] || git -C "$URL" cat-file -e "$COMMIT^{commit}" 2>/dev/null; then
    local src="${T4A_CLONE_URL:-$URL}"
    if [[ ! -d "$src/.git" && ! -f "$src/.git" ]]; then
      src="$URL"
    fi
    if git -C "$src" cat-file -e "$COMMIT^{commit}" 2>/dev/null; then
      assert_force_tracked_blobs "$src"
      local tmp
      tmp="$(mktemp -d "${TMPDIR:-/tmp}/t4a-check.XXXXXX")"
      trap 'rm -rf "$tmp"' RETURN
      upstream_expected "$src" > "$tmp/expected"
      dest_listing "$DEST" > "$tmp/dest"
      staged_listing "$OCR" "$prefix" > "$tmp/staged"
      assert_lists_equal "$tmp/expected" "$tmp/dest" "worktree $DEST"
      assert_lists_equal "$tmp/expected" "$tmp/staged" "staged tree $prefix"
      echo "OK: worktree and staged tree match upstream $COMMIT minus ${#PRUNE_ZIPS[@]} ZIPs ($(wc -l < "$tmp/expected") files)."
    fi
  else
    echo "Note: set T4A_CLONE_URL to a checkout of $COMMIT for a full tree comparison."
  fi
}

if [[ "${1:-}" == "--check" ]]; then
  do_check
  exit 0
fi
if [[ "${1:-}" != "" ]]; then
  echo "Usage: $0 [--check]" >&2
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
assert_force_tracked_blobs "$WORKDIR/src"

mkdir -p "$WORKDIR/tree"
# git archive emits every ls-tree path (export-ignore is not used upstream for
# these files). This is not a worktree checkout, so .gitignore cannot drop them.
git -C "$WORKDIR/src" archive --format=tar "$COMMIT" | tar -C "$WORKDIR/tree" -xf -

# Record SHA-256 of the files we are about to drop (audit trail), then drop only those.
declare -a PRUNE_HASHES=()
for z in "${PRUNE_ZIPS[@]}"; do
  f="$WORKDIR/tree/$FUZZ_REL/$z"
  if [[ ! -f "$f" ]]; then
    echo "FAIL: expected prune file missing from git archive: $FUZZ_REL/$z" >&2
    exit 1
  fi
  PRUNE_HASHES+=("$(sha256sum "$f" | awk '{print $1}')  $FUZZ_REL/$z")
  rm -f "$f"
done

upstream_expected "$WORKDIR/src" > "$WORKDIR/expected"
dest_listing "$WORKDIR/tree" > "$WORKDIR/actual"
assert_lists_equal "$WORKDIR/expected" "$WORKDIR/actual" "git-archive tree after ZIP prune"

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

FORCE_NOTE="$(printf '%s\n' "${FORCE_TRACKED[@]}" | sed 's/^/  /')"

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

The copy is taken from \`git archive\` (every path \`git ls-tree -r\` reports at
the pinned commit), not from a worktree checkout. Upstream force-adds these
files despite tesseract4android/src/main/cpp/libpng/src/.gitignore
(\`pnglibconf.[ch]\`, \`pngstest\`, \`pngtest\`, \`pngunknown\`, \`pngvalid\`).
A plain \`git add\` of this directory will drop them again and a clean
checkout will fail to compile libpng. The vendor script always uses
\`git add -f\` and asserts the staged tree matches upstream minus the ZIPs.
Do not amend the vendored .gitignore files (their blobs must stay exact).

Force-tracked files and their git blob IDs at $COMMIT:
$FORCE_NOTE

Removed files and their SHA-256 as found at $COMMIT:
$(printf '%s\n' "${PRUNE_HASHES[@]}")
REC

# Stage with -f so libpng's .gitignore cannot drop the force-tracked files.
# Parent .gitignore negation rules cannot override a nested .gitignore.
if [[ -d "$OCR/.git" || -f "$OCR/.git" ]]; then
  prefix="$(rel_dest_prefix "$DEST" "$OCR")"
  if [[ -n "$prefix" ]]; then
    git -C "$OCR" add -f -- "$prefix"
    staged_listing "$OCR" "$prefix" > "$WORKDIR/staged"
    assert_lists_equal "$WORKDIR/expected" "$WORKDIR/staged" "staged tree $prefix"
    assert_index_force_tracked "$OCR" "$prefix"
    echo "Staged $prefix with git add -f; index matches upstream minus ZIPs."
  fi
fi

echo "Vendored $COMMIT (tag $TAG) to $DEST"
echo "Pruned ${#PRUNE_ZIPS[@]} ZIP files; tree SHA-256 $TREE_SHA"
