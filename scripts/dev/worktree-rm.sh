#!/usr/bin/env bash
#
# worktree-rm.sh — thin wrapper around SAGE's worktree removal script (sage/scripts/worktree-rm.sh).
#
# Removes linked worktrees, including ones that contain the sage submodule (which plain
# `git worktree remove` refuses), after checking that no work would be lost. It never runs a
# submodule command that could deinitialise the main checkout's `sage` submodule. All arguments are
# forwarded; see `--help` for the options.
#
# Usage:
#   scripts/dev/worktree-rm.sh [--force] <path> [<path> ...]
#
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REAL="$ROOT/sage/scripts/worktree-rm.sh"

if [ ! -f "$REAL" ]; then
  echo "error: $REAL not found — is the sage submodule checked out and up to date?" >&2
  echo "       run: git submodule update --init sage" >&2
  exit 2
fi

exec /bin/bash "$REAL" "$@"
