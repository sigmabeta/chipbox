#!/usr/bin/env bash
#
# paparazzi-diff.sh — thin wrapper around SAGE's Paparazzi review script, which re-renders the
# goldens, ranks what changed and writes golden | diff | new montages to build/paparazzi-review/.
# It forwards every argument and always reviews this checkout, wherever it is invoked from.
#
# Usage:
#   scripts/dev/paparazzi-diff.sh [--keep] [--no-record] [--top N] [gradle-task]
#
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
REAL="sage/scripts/paparazzi-diff.sh"

if [[ ! -x "$REAL" ]]; then
    echo "error: $REAL not found — is the sage submodule checked out and up to date?" >&2
    echo "       run: git submodule update --init sage" >&2
    exit 1
fi

exec "$REAL" "$@"
