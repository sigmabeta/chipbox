#!/usr/bin/env bash
#
# worktree-scripts-test.sh — tests for scripts/dev/worktree-rm.sh and check-worktree-hygiene.sh against
# a REAL scratch repository built in a throwaway directory: a main checkout with `sage` as a real
# submodule (whose content is a copy of this checkout's sage/scripts, so the wrappers find SAGE's
# scripts) and two linked worktrees. No network, no device, no build.
#
# The regression this pins: removing a worktree must never deinitialise the MAIN checkout's `sage`
# submodule. A submodule's config lives in the git config every worktree shares, so the old script's
# `git submodule deinit -f sage` (run from the worktree after git refused to remove it) emptied the
# main checkout's sage. A stub git that refuses `worktree remove` reproduces that path.
#
# Usage: /bin/bash scripts/tests/worktree-scripts-test.sh
#        WRAPPER_DIR=<dir> ...   run against another copy of the two wrappers (shows the test catches
#                                the old behaviour)
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
WRAPPER_DIR="${WRAPPER_DIR:-$REPO/scripts/dev}"
SAGE_SCRIPTS="$REPO/sage/scripts"

TMP_LOGICAL="$(mktemp -d)"
TMP="$(cd "$TMP_LOGICAL" && pwd -P)"
trap '/bin/rm -rf "$TMP_LOGICAL"' EXIT
export HOME="$TMP/home"
mkdir -p "$HOME"
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.invalid GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.invalid
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE

PASSED=0
FAILED=0
ok() { PASSED=$((PASSED + 1)); }
bad() { FAILED=$((FAILED + 1)); echo "FAIL: $*" >&2; }
assert_eq() { if [ "$2" = "$3" ]; then ok; else bad "$1: expected '$2', got '$3'"; fi; }
assert_contains() { case "$2" in *"$3"*) ok ;; *) bad "$1: expected to contain '$3' in:"$'\n'"$2" ;; esac; }
assert_file() { if [ -e "$2" ]; then ok; else bad "$1: missing $2"; fi; }
assert_no_file() { if [ -e "$2" ]; then bad "$1: unexpected $2"; else ok; fi; }

[ -f "$SAGE_SCRIPTS/worktree-rm.sh" ] || { echo "FAIL: sage submodule not initialised" >&2; exit 1; }

REAL_GIT="$(command -v git)"
BIN="$TMP/bin"
export STUB_DIR="$TMP/stub" STUB_REAL_GIT="$REAL_GIT"
mkdir -p "$BIN" "$STUB_DIR"
cp "$SAGE_SCRIPTS/tests/stubs/git" "$BIN/git"
chmod +x "$BIN/git"
PATH="$BIN:$PATH"
export PATH

g() { "$REAL_GIT" -c protocol.file.allow=always -c init.defaultBranch=main -c advice.defaultBranchName=false "$@"; }

# fixture NAME: sets C, MAIN (with `sage` submodule and the wrappers), and BASE for worktrees.
fixture() {
  C="$TMP/$1"
  MAIN="$C/main"
  BASE="$C/trees"
  mkdir -p "$C" "$BASE"
  g init -q "$C/sage-up" 2>/dev/null
  mkdir -p "$C/sage-up/scripts"
  cp -R "$SAGE_SCRIPTS/." "$C/sage-up/scripts/"
  g -C "$C/sage-up" add -A
  g -C "$C/sage-up" commit -qm sage
  g init -q "$MAIN" 2>/dev/null
  g -C "$MAIN" submodule add -q "$C/sage-up" sage 2>/dev/null
  mkdir -p "$MAIN/scripts/dev"
  cp "$WRAPPER_DIR/worktree-rm.sh" "$WRAPPER_DIR/check-worktree-hygiene.sh" "$MAIN/scripts/dev/"
  echo x >"$MAIN/app.txt"
  g -C "$MAIN" add -A
  g -C "$MAIN" commit -qm base
}

mkwt() { # mkwt NAME
  WT="$BASE/$1"
  g -C "$MAIN" worktree add -q -b "wt-$1" "$WT" 2>/dev/null
  g -C "$WT" submodule update -q --init 2>/dev/null
}

run() { # run DIR SCRIPT args…  (sets RC OUT ERR)
  local dir="$1" script="$2"; shift 2
  (cd "$dir" && /bin/bash "$script" "$@") >"$TMP/out" 2>"$TMP/err"
  RC=$?; OUT="$(cat "$TMP/out")"; ERR="$(cat "$TMP/err")"
}

main_intact() { # the main checkout's sage submodule is untouched
  assert_eq "$1: sage initialised at its pin" " " "$(g -C "$MAIN" submodule status | cut -c1)"
  assert_contains "$1: shared config keeps submodule.sage.url" "$(g -C "$MAIN" config --get submodule.sage.url || true)" "sage-up"
  assert_file "$1: sage files still in main" "$MAIN/sage/scripts/worktree-rm.sh"
}

RM="scripts/dev/worktree-rm.sh"
HYG="scripts/dev/check-worktree-hygiene.sh"

# ---- a clean worktree is removed and the main checkout's submodule is untouched
fixture plain
mkwt one; mkwt two
run "$MAIN" "$RM" "$BASE/one"
assert_eq "rm rc" 0 "$RC"
assert_contains "rm output" "$OUT$ERR" "one"
assert_no_file "worktree gone" "$BASE/one"
assert_file "other worktree kept" "$BASE/two"
main_intact "after plain removal"

# ---- git refuses `worktree remove` (as it does with a submodule): the old script ran
# `git submodule deinit -f sage` from the worktree, wiping the main checkout's submodule config
fixture refuse
mkwt one; mkwt two
run "$MAIN" "$RM" "$BASE/one"
: >"$STUB_DIR/git.log"
STUB_GIT_FAIL="worktree remove" run "$MAIN" "$RM" "$BASE/two"
assert_eq "refusing git rc" 0 "$RC"
assert_no_file "worktree gone when git refuses" "$BASE/two"
main_intact "after removal with a refusing git"
case "$(cat "$STUB_DIR/git.log")" in *"submodule deinit"*) bad "ran submodule deinit" ;; *) ok ;; esac

# ---- tracked changes are refused without --force, removed with it
fixture dirty
mkwt one
echo y >>"$BASE/one/app.txt"
run "$MAIN" "$RM" "$BASE/one"
assert_eq "dirty refused rc" 1 "$RC"
assert_file "dirty worktree kept" "$BASE/one"
run "$MAIN" "$RM" --force "$BASE/one"
assert_eq "--force rc" 0 "$RC"
assert_no_file "forced worktree gone" "$BASE/one"
main_intact "after forced removal"

# ---- usage
run "$MAIN" "$RM"
assert_eq "no args rc" 2 "$RC"
run "$MAIN" "$RM" --bogus
assert_eq "unknown option rc" 2 "$RC"

# ---- the wrappers say what to do when the submodule is missing
fixture nosage
/bin/rm -rf "$MAIN/sage"/* "$MAIN/sage"/.git 2>/dev/null
run "$MAIN" "$RM" "$BASE/x"
assert_eq "missing sage rc" 2 "$RC"
assert_contains "missing sage hint" "$ERR" "git submodule update --init"
run "$MAIN" "$HYG"
assert_eq "hygiene missing sage rc" 2 "$RC"
assert_contains "hygiene missing sage hint" "$ERR" "git submodule update --init"

# ---- hygiene: clean, stray .scratch, shared stash, --worktree, --allow-stash
fixture hyg
mkwt one; mkwt two
run "$MAIN" "$HYG"
assert_eq "hygiene clean rc" 0 "$RC"
assert_contains "hygiene clean" "$OUT" "OK"
mkdir "$BASE/one/.scratch"
run "$MAIN" "$HYG"
assert_eq "stray rc" 1 "$RC"
assert_contains "stray names the dir" "$OUT$ERR" ".scratch"
run "$MAIN" "$HYG" --worktree "$BASE/two"
assert_eq "--worktree other dir rc" 0 "$RC"
run "$MAIN" "$HYG" --worktree "$BASE/one"
assert_eq "--worktree stray dir rc" 1 "$RC"
rmdir "$BASE/one/.scratch"
echo z >>"$BASE/two/app.txt"   # dirty trees are not a hygiene finding here
run "$MAIN" "$HYG"
assert_eq "dirty tree is not a finding rc" 0 "$RC"
g -C "$BASE/two" stash -q
run "$MAIN" "$HYG"
assert_eq "stash rc" 1 "$RC"
assert_contains "stash msg" "$OUT$ERR" "stash"
run "$MAIN" "$HYG" --allow-stash
assert_eq "--allow-stash rc" 0 "$RC"

echo "worktree-scripts-test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
