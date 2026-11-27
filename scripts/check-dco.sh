#!/usr/bin/env bash
# Fails if any commit in the given range lacks a Signed-off-by trailer (DCO, see CONTRIBUTING.md).
# Usage: scripts/check-dco.sh [<rev-range>]   (default: all commits reachable from HEAD)
set -uo pipefail
range="${1:-HEAD}"
bad=0
for c in $(git rev-list --no-merges "$range"); do
  if ! git log -1 --format=%B "$c" | grep -Eq '^Signed-off-by: .+ <.+@.+>$'; then
    echo "missing Signed-off-by: $(git log -1 --format='%h %s' "$c")"; bad=1
  fi
done
[[ $bad == 0 ]] && echo "DCO ok: all commits in '$range' are signed off"
exit $bad
