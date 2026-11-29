#!/usr/bin/env bash
# Compare the vendored third_party/Tesseract4Android *tracked* tree (blob IDs)
# against `git ls-tree -r` of the pinned upstream commit, minus the documented
# removals listed below. Exits non-zero on any difference.
#
# Extra tracked file allowed: VENDOR.txt only.
#
# Usage:
#   scripts/check-vendor-tesseract4android.sh
#   T4A_CLONE_URL=/path/to/Tesseract4Android.git T4A_DEST=... \
#     scripts/check-vendor-tesseract4android.sh
#
# Needs a git directory that contains the pinned commit (T4A_CLONE_URL, or a
# fresh clone of the official upstream URL).
#
# When sourced with T4A_CHECK_SOURCE_ONLY=1, only defines the shared variables
# (commit, official URL, documented removals) and returns.
set -euo pipefail

OCR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${T4A_DEST:-$OCR/third_party/Tesseract4Android}"
UPSTREAM_URL="https://github.com/adaptech-cz/Tesseract4Android.git"
COMMIT="${T4A_COMMIT:-15c534717b1cb58261b58d4e4c1200c7f81f668c}"

# Documented removals: SHA-256 of the file at $COMMIT, then the path relative
# to the vendored tree root. This is the only prune list; VENDOR.txt and
# scripts/vendor-tesseract4android.sh must match it.
T4A_PRUNE_SHA256_AND_PATHS=(
  "196ddc507d745f09429e10eb5431925b936248de085e9c7cc067b3a15d963612  tesseract4android/src/main/cpp/leptonica/src/prog/fuzzing/barcode_fuzzer_seed_corpus.zip"
  "b70de588da3ccc0302d46173608b17a1477d40412215b72fc8c3e0bcf278fbf6  tesseract4android/src/main/cpp/leptonica/src/prog/fuzzing/general_corpus.zip"
  "23c305a9488676608db1cd3906191db172c1fd0c554a0e5ebafec74aadef0530  tesseract4android/src/main/cpp/leptonica/src/prog/fuzzing/pixa_recog_fuzzer_seed_corpus.zip"
  "381dff8aa434499aa93bc25572b049c8c586a67faff2c02f375e4f23e17e49de  gradle/wrapper/gradle-wrapper.jar"
)

t4a_prune_paths() {
  local line
  for line in "${T4A_PRUNE_SHA256_AND_PATHS[@]}"; do
    printf '%s\n' "${line#*  }"
  done
}

is_prune_path() {
  local rel="$1" line path
  for line in "${T4A_PRUNE_SHA256_AND_PATHS[@]}"; do
    path="${line#*  }"
    if [[ "$rel" == "$path" ]]; then
      return 0
    fi
  done
  return 1
}

if [[ "${T4A_CHECK_SOURCE_ONLY:-}" == 1 ]]; then
  return 0 2>/dev/null || exit 0
fi

rel_dest_prefix() {
  local dest="$1" repo="$2"
  local dest_abs repo_abs
  dest_abs="$(cd "$dest" && pwd)"
  repo_abs="$(cd "$repo" && pwd)"
  if [[ "$dest_abs" == "$repo_abs"/* ]]; then
    echo "${dest_abs#"$repo_abs"/}"
  else
    echo ""
  fi
}

resolve_upstream_git() {
  local cand
  for cand in "${T4A_CLONE_URL:-}" "$UPSTREAM_URL"; do
    [[ -n "$cand" ]] || continue
    if git -C "$cand" cat-file -e "$COMMIT^{commit}" 2>/dev/null; then
      echo "$cand"
      return 0
    fi
  done
  return 1
}

# Write "blob<TAB>path" for every upstream-tracked file except documented removals.
upstream_expected() {
  local src="$1"
  git -C "$src" ls-tree -r "$COMMIT" | awk -F'\t' '{
    rest=$1
    sub(/^[^ ]+ [^ ]+ /, "", rest)
    blob=rest
    path=$2
    print blob "\t" path
  }' | while IFS=$'\t' read -r blob path; do
    if is_prune_path "$path"; then
      continue
    fi
    printf '%s\t%s\n' "$blob" "$path"
  done | LC_ALL=C sort -t$'\t' -k2
}

# Tracked files in the ocr repo under $prefix, as "blob<TAB>path", excluding VENDOR.txt.
vendored_tracked() {
  local repo="$1" prefix="$2"
  git -C "$repo" ls-files -s -- "$prefix" | awk -v pre="$prefix/" '{
    blob=$2
    path=$4
    for (i=5;i<=NF;i++) path=path " " $i
    sub("^" pre, "", path)
    if (path == "VENDOR.txt") next
    print blob "\t" path
  }' | LC_ALL=C sort -t$'\t' -k2
}

assert_vendor_txt_lists_exact_removals() {
  local vendor="$DEST/VENDOR.txt"
  if [[ ! -f "$vendor" ]]; then
    echo "FAIL: missing $vendor" >&2
    exit 1
  fi
  local expected actual
  expected="$(printf '%s\n' "${T4A_PRUNE_SHA256_AND_PATHS[@]}" | LC_ALL=C sort)"
  actual="$(
    awk '
      /^Documented removals \(SHA-256 and path, as found at / { inblock=1; next }
      inblock && /^[0-9a-f]{64}  / { print; next }
      inblock && /^$/ { exit }
      inblock { exit }
    ' "$vendor" | LC_ALL=C sort
  )"
  if [[ "$expected" != "$actual" ]]; then
    echo "FAIL: VENDOR.txt documented removals do not match the check-script list." >&2
    echo "--- expected ---" >&2
    echo "$expected" >&2
    echo "--- VENDOR.txt ---" >&2
    echo "$actual" >&2
    exit 1
  fi
}

assert_removals_absent() {
  local repo="$1" prefix="$2"
  local line path
  for line in "${T4A_PRUNE_SHA256_AND_PATHS[@]}"; do
    path="${line#*  }"
    if git -C "$repo" ls-files --error-unmatch -- "$prefix/$path" >/dev/null 2>&1; then
      echo "FAIL: documented removal is still tracked: $prefix/$path" >&2
      exit 1
    fi
    if [[ -e "$repo/$prefix/$path" ]]; then
      echo "FAIL: documented removal still exists on disk: $repo/$prefix/$path" >&2
      exit 1
    fi
  done
}

WORKDIR_TMP=""
cleanup() {
  if [[ -n "$WORKDIR_TMP" ]]; then
    rm -rf "$WORKDIR_TMP"
  fi
}
trap cleanup EXIT

if [[ ! -d "$DEST" ]]; then
  echo "FAIL: dest does not exist: $DEST" >&2
  exit 1
fi
if [[ ! -d "$OCR/.git" && ! -f "$OCR/.git" ]]; then
  echo "FAIL: $OCR is not a git worktree; cannot read the tracked tree." >&2
  exit 1
fi
prefix="$(rel_dest_prefix "$DEST" "$OCR")"
if [[ -z "$prefix" ]]; then
  echo "FAIL: dest $DEST is not inside $OCR" >&2
  exit 1
fi

src="$(resolve_upstream_git || true)"
if [[ -z "$src" ]]; then
  WORKDIR_TMP="$(mktemp -d "${TMPDIR:-/tmp}/t4a-check.XXXXXX")"
  echo "Cloning $UPSTREAM_URL for ls-tree $COMMIT ..."
  git clone --quiet --no-checkout "$UPSTREAM_URL" "$WORKDIR_TMP/src"
  git -C "$WORKDIR_TMP/src" cat-file -e "$COMMIT^{commit}"
  src="$WORKDIR_TMP/src"
fi

assert_vendor_txt_lists_exact_removals
assert_removals_absent "$OCR" "$prefix"

tmp="$(mktemp -d "${TMPDIR:-/tmp}/t4a-check-lists.XXXXXX")"
# The outer trap already cleans WORKDIR_TMP; add this dir to it.
if [[ -z "$WORKDIR_TMP" ]]; then
  WORKDIR_TMP="$tmp"
else
  # keep both under one parent? just nest: leave $tmp and rm -rf in EXIT via second path
  EXTRA_TMP="$tmp"
  cleanup() {
    rm -rf "$WORKDIR_TMP" "$EXTRA_TMP"
  }
  trap cleanup EXIT
fi

upstream_expected "$src" > "$tmp/expected"
vendored_tracked "$OCR" "$prefix" > "$tmp/actual"

if ! cmp -s "$tmp/expected" "$tmp/actual"; then
  echo "FAIL: vendored tracked tree (blob + path) does not match git ls-tree -r $COMMIT minus documented removals." >&2
  echo "--- expected vs actual ---" >&2
  diff -u "$tmp/expected" "$tmp/actual" >&2 || true
  exit 1
fi

# Worktree files that are tracked must hash to the same blob.
while IFS=$'\t' read -r blob path; do
  f="$OCR/$prefix/$path"
  if [[ ! -e "$f" ]]; then
    echo "FAIL: tracked path missing from worktree: $prefix/$path" >&2
    exit 1
  fi
  ho="$(git -C "$OCR" hash-object "$prefix/$path")"
  if [[ "$ho" != "$blob" ]]; then
    echo "FAIL: $prefix/$path hash-object $ho != expected blob $blob" >&2
    exit 1
  fi
done < "$tmp/actual"

count="$(wc -l < "$tmp/expected")"
echo "OK: $prefix tracked tree matches git ls-tree -r $COMMIT minus ${#T4A_PRUNE_SHA256_AND_PATHS[@]} documented removals ($count files)."
