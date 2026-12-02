#!/usr/bin/env bash
#
# check-worktree-hygiene.sh — thin wrapper around SAGE's hygiene check
# (sage/scripts/check-worktree-hygiene.sh), catching the two cross-worktree footguns.
#
# 1. `git stash` is shared across every linked worktree. A stash left by one agent can be popped by
#    another and silently transplant a foreign change. Keep temporary reverts in /tmp patches or
#    `git checkout --`.
# 2. `.scratch/` lives only in the primary checkout (it is gitignored). A `.scratch` directory inside
#    a linked worktree means an agent wrote to a stale legacy copy.
#
# Usage:
#   scripts/dev/check-worktree-hygiene.sh [--worktree <path>] [--allow-stash]
#
# Default checks every linked worktree plus the shared stash. `--worktree` narrows the stray
# `.scratch` check to one directory (the stash is always global). Exit 1 on findings.
#
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
REAL="$ROOT/sage/scripts/check-worktree-hygiene.sh"

if [ ! -f "$REAL" ]; then
  echo "error: $REAL not found — is the sage submodule checked out and up to date?" >&2
  echo "       run: git submodule update --init sage" >&2
  exit 2
fi

# chipbox's own CLI: `--worktree <path>` is SAGE's positional directory.
args=()
narrow=0
while [ $# -gt 0 ]; do
  case "$1" in
    --worktree)
      if [ $# -lt 2 ]; then echo "--worktree needs a path" >&2; exit 2; fi
      args+=("$2"); narrow=1; shift 2 ;;
    *) args+=("$1"); shift ;;
  esac
done

# Only the shared stash and stray `.scratch` copies are chipbox's gates; the dirty-tree and submodule
# checks stay off, as before.
scope=(--all)
[ "$narrow" -eq 1 ] && scope=()
exec /bin/bash "$REAL" --repo "$ROOT" --checks stash,stray --stray .scratch ${scope[@]+"${scope[@]}"} ${args[@]+"${args[@]}"}
