#!/usr/bin/env bash
#
# verify-test.sh — tests for scripts/ci/verify.sh without a build, a device or a network.
#
# Copies verify.sh into a throwaway app root next to a symlink to this checkout's sage submodule, with
# a stub ./gradlew and stub task scripts, and runs it under /bin/bash (macOS's is 3.2). Nothing
# outside the mktemp directory is touched: HOME is a throwaway too.
#
# Usage: /bin/bash scripts/tests/verify-test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
SAGE="$REPO/sage"

TMP_LOGICAL="$(mktemp -d)"
TMP="$(cd "$TMP_LOGICAL" && pwd -P)"
trap '/bin/rm -rf "$TMP_LOGICAL"' EXIT
export HOME="$TMP/home"
mkdir -p "$HOME"
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1
export GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@example.invalid GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@example.invalid

PASSED=0
FAILED=0
ok() { PASSED=$((PASSED + 1)); }
bad() { FAILED=$((FAILED + 1)); echo "FAIL: $*" >&2; }
assert_eq() { if [ "$2" = "$3" ]; then ok; else bad "$1: expected '$2', got '$3'"; fi; }
assert_contains() { case "$2" in *"$3"*) ok ;; *) bad "$1: expected to contain '$3' in:"$'\n'"$2" ;; esac; }
assert_not_contains() { case "$2" in *"$3"*) bad "$1: expected NOT to contain '$3' in:"$'\n'"$2" ;; *) ok ;; esac; }
assert_file() { if [ -e "$2" ]; then ok; else bad "$1: missing $2"; fi; }

[ -f "$SAGE/scripts/verify-lib.sh" ] || { echo "FAIL: sage submodule not initialised" >&2; exit 1; }

# make_app <dir> [with-sage]: a minimal app root around a copy of verify.sh.
make_app() {
  local app="$1"
  mkdir -p "$app/scripts/ci" "$app/scripts/benchmark"
  cp "$REPO/scripts/ci/verify.sh" "$app/scripts/ci/verify.sh"
  [ "${2:-}" = "no-sage" ] || ln -s "$SAGE" "$app/sage"
  cat >"$app/gradlew" <<'STUB'
#!/usr/bin/env bash
echo "gradlew $*" >>"$(dirname "$0")/calls.log"
[ -z "${STUB_GRADLE_RC:-}" ] || exit "$STUB_GRADLE_RC"
STUB
  local s
  for s in check-user-facing-strings check-vendored-changes verify-no-config-git verify-docker-release web; do
    printf '#!/usr/bin/env bash\necho "%s $*" >>"$(dirname "$0")/../../calls.log"\n[ -z "${STUB_RC_%s:-}" ] || exit "$STUB_RC_%s"\n' \
      "$s" "$(echo "$s" | tr 'a-z-' 'A-Z_')" "$(echo "$s" | tr 'a-z-' 'A-Z_')" >"$app/scripts/ci/$s.sh"
  done
  for s in audio ui startup; do
    printf '#!/usr/bin/env bash\necho "device-%s $*" >>"$(dirname "$0")/../../calls.log"\nexit "${STUB_DEVICE_RC:-0}"\n' "$s" >"$app/scripts/benchmark/device-$s.sh"
  done
  chmod +x "$app/gradlew" "$app"/scripts/ci/*.sh "$app"/scripts/benchmark/*.sh
  git -C "$app" init -q
  printf 'sage\ncalls.log\nbuild\n' >"$app/.gitignore"
  git -C "$app" add -A && git -C "$app" commit -q -m init
}

run() { # run <app> [env…] -- args…
  local app="$1"; shift
  local envs=()
  while [ $# -gt 0 ] && [ "$1" != "--" ]; do envs+=("$1"); shift; done
  shift
  OUT="$(cd "$app" && env ${envs[@]+"${envs[@]}"} /bin/bash scripts/ci/verify.sh "$@" 2>"$app/stderr.txt")"
  RC=$?
  ERR="$(cat "$app/stderr.txt")"
  CALLS="$(cat "$app/calls.log" 2>/dev/null || true)"
  rm -f "$app/calls.log"
}

APP="$TMP/app"
make_app "$APP"

# ---- --list keeps every task name, device axes included
run "$APP" -- --list
assert_eq "--list rc" 0 "$RC"
assert_eq "--list names" "static-analysis docker-release benchmark unit-test screenshot shared-build web web-image android-lint release-jvm apk device-audio device-ui device-startup" "$(echo $OUT)"

# ---- --help prints the header
run "$APP" -- --help
assert_contains "--help" "$OUT" "verify.sh — run the same verification tasks CI runs"

# ---- default run: no opt-in tasks, gradle flags kept, summary table
run "$APP" -- unit-test screenshot
assert_eq "default rc" 0 "$RC"
assert_contains "gradle flags" "$CALLS" "gradlew jvmTest --continue --build-cache --configuration-cache --console=plain"
assert_contains "table" "$OUT" "OVERALL: PASS"
assert_file "summary" "$APP/build/verification/summary.txt"
assert_file "log" "$APP/build/verification/logs/unit-test.log"

run "$APP" -- --rerun unit-test
assert_contains "--rerun" "$CALLS" "--rerun-tasks"

# ---- static-analysis: three script steps + gradle, first failure wins
run "$APP" -- static-analysis
assert_eq "sa rc" 0 "$RC"
assert_contains "sa strings" "$CALLS" "check-user-facing-strings"
assert_contains "sa vendored" "$CALLS" "check-vendored-changes"
assert_contains "sa gradle" "$CALLS" "gradlew ktlintCheck detekt --continue -Pchipbox.skipNative --build-cache"
assert_contains "sa nocfg" "$CALLS" "verify-no-config-git"
run "$APP" STUB_RC_CHECK_VENDORED_CHANGES=1 -- static-analysis
assert_eq "sa fail rc" 1 "$RC"
assert_contains "sa fail" "$OUT" "OVERALL: FAIL"
assert_contains "sa still ran later steps" "$CALLS" "verify-no-config-git"

# ---- --skip-apps leaves out the heavy tasks
run "$APP" -- --skip-apps --list
run "$APP" -- --skip-apps unit-test apk
assert_not_contains "skip-apps" "$CALLS" "assembleRelease"

# ---- web / web-image opt-in
run "$APP" -- docker-release
assert_not_contains "web off" "$CALLS" "web "
run "$APP" -- --web docker-release
assert_not_contains "web narrowed by filter" "$CALLS" "web "
run "$APP" -- web
assert_contains "web named" "$CALLS" "web "
run "$APP" STUB_RC_WEB=3 -- web
assert_eq "web skip rc" 0 "$RC"
assert_contains "web skip" "$OUT" "SKIP"
run "$APP" -- web-image
assert_contains "web-image arg" "$CALLS" "web image"

# ---- a mandatory task exiting 3 is a failure, not a skip
run "$APP" STUB_RC_VERIFY_DOCKER_RELEASE=3 -- docker-release
assert_eq "mandatory 3 rc" 1 "$RC"

# ---- device axes
run "$APP" -- --device-audio /corpus unit-test
assert_not_contains "device with filter not named" "$CALLS" "device-audio"
run "$APP" -- --device-audio /corpus device-audio
assert_contains "device flag+named" "$CALLS" "device-audio /corpus"
run "$APP" -- --device-ui=/c2 device-ui
assert_contains "device = form" "$CALLS" "device-ui /c2"
run "$APP" -- device-startup
assert_eq "device no corpus rc" 2 "$RC"
assert_contains "device no corpus" "$ERR" "the device-startup task needs a corpus dir"
run "$APP" -- --device-audio
assert_eq "device missing arg rc" 2 "$RC"
assert_contains "device missing arg" "$ERR" "--device-audio needs a corpus dir"
run "$APP" STUB_DEVICE_RC=3 -- --device-audio /c device-audio
assert_eq "device skip rc" 0 "$RC"
assert_contains "device skip" "$OUT" "SKIP"
run "$APP" STUB_DEVICE_RC=1 -- --device-audio /c device-audio
assert_eq "device fail rc" 1 "$RC"

# ---- usage errors
run "$APP" -- --bogus
assert_eq "unknown option rc" 2 "$RC"
run "$APP" -- nonsense
assert_eq "unknown task rc" 2 "$RC"
assert_contains "unknown task" "$ERR" "unknown task: nonsense"

# ---- the output-directory guard (regression: on macOS `realpath -m` does not exist, so `.`, `./`,
# `build/` and `x/..` slipped past the old string comparison and the run wiped the repo)
for bad_out in . ./ "$APP" "$APP/" build build/ "$APP/build/../" "$HOME" /; do
  : >"$APP/canary.txt"
  run "$APP" "VERIFY_OUT=$bad_out" -- unit-test
  assert_eq "guard '$bad_out' rc" 2 "$RC"
  assert_contains "guard '$bad_out' msg" "$ERR" "refusing to use"
  assert_file "guard '$bad_out' kept files" "$APP/canary.txt"
  assert_file "guard '$bad_out' kept script" "$APP/scripts/ci/verify.sh"
done
ln -s "$APP" "$TMP/link-to-app"
run "$APP" "VERIFY_OUT=$TMP/link-to-app" -- unit-test
assert_eq "guard symlink rc" 2 "$RC"
mkdir -p "$APP/custom"
run "$APP" VERIFY_OUT=custom -- unit-test
assert_eq "custom out rc" 0 "$RC"
assert_file "custom out summary" "$APP/custom/summary.txt"

# ---- a clone without the submodule says how to fix it, instead of 'command not found'
NOSAGE="$TMP/nosage"
make_app "$NOSAGE" no-sage
run "$NOSAGE" -- --list
assert_eq "no sage rc" 2 "$RC"
assert_contains "no sage hint" "$ERR" "git submodule update --init --recursive"
assert_not_contains "no sage noise" "$ERR" "command not found"

echo "verify-test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
