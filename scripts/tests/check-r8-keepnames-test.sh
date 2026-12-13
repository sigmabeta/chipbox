#!/usr/bin/env bash
#
# check-r8-keepnames-test.sh — tests for scripts/ci/check-r8-keepnames.sh against small mapping
# fixtures: a compliant mapping (kept, removed and synthesized classes; a member line that mentions a
# first-party type), one first-party class renamed, a library class renamed (must not fail), the 20-line
# report cap, a gzipped mapping, a file that is not a mapping, and the default discovery of what the
# release build wrote. No network, no build.
#
# Usage: /bin/bash scripts/tests/check-r8-keepnames-test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

SCRIPT="$REPO/scripts/ci/check-r8-keepnames.sh"
FIXTURES="$HERE/fixtures/r8-keepnames"
CHECK="$SCRIPT"

if [ ! -f "$SCRIPT" ]; then
  echo "FAIL: script not found: $SCRIPT" >&2
  exit 1
fi

# run [<arg>…]: run the script, leaving the exit code in $RC, stdout in $OUT and stderr in $ERR.
run() {
  OUT="$(/bin/bash "$CHECK" "$@" 2>"$APP_TEST_TMP/stderr.txt")"
  RC=$?
  ERR="$(cat "$APP_TEST_TMP/stderr.txt")"
}

# renamed_then_kept <n>: a mapping with <n> renamed first-party classes and one kept one, for the
# report cap. Generated rather than a fixture so the 20-line rule is the only thing it can fail on.
renamed_then_kept() {
  local i
  for i in $(seq 1 "$1"); do
    echo "net.sigmabeta.chipbox.gen.Type$i -> g$i:"
  done
  echo "net.sigmabeta.chipbox.ok.Kept -> net.sigmabeta.chipbox.ok.Kept:"
}

# ---- a compliant mapping: kept, removed and synthesized classes all pass --------------------------
run "$FIXTURES/pass.txt"
assert_rc "pass: exit 0" 0 "$RC"
assert_contains "pass: counts the first-party classes, not their members" "$OUT" \
  "4 first-party class(es) checked"
assert_contains "pass: counts the removed class" "$OUT" "1 removed"
assert_contains "pass: counts the synthesized class" "$OUT" "1 synthesized"
assert_contains "pass: says nothing was renamed" "$OUT" "none renamed"
assert_eq "pass: stderr is quiet" "" "$ERR"

# ---- the same mapping gzipped, which is how the release task writes it ---------------------------
gzip -c "$FIXTURES/pass.txt" >"$APP_TEST_TMP/pass.txt.gz"
run "$APP_TEST_TMP/pass.txt.gz"
assert_rc "gzip: exit 0" 0 "$RC"
assert_contains "gzip: the same counts" "$OUT" "4 first-party class(es) checked"

# ---- one first-party class renamed: the check fails and names it ---------------------------------
run "$FIXTURES/fail.txt"
assert_rc "fail: exit 1" 1 "$RC"
assert_contains "fail: names the renamed class" "$ERR" \
  "net.sigmabeta.chipbox.logging.RealLogger -> gf4"
assert_contains "fail: names the holding rule" "$ERR" "keepnames rule in apps/android/proguard-rules.pro"
assert_contains "fail: counts renamed of checked" "$ERR" "1 of 3 first-party class(es) renamed"
assert_eq "fail: stdout is quiet" "" "$OUT"

# ---- a library class renamed is none of the check's business --------------------------------------
run "$FIXTURES/foreign.txt"
assert_rc "foreign: exit 0" 0 "$RC"
assert_contains "foreign: the first-party class is still counted" "$OUT" "1 first-party class(es) checked"

# ---- more than 20 renamed classes: 20 lines and the remainder as a count -------------------------
renamed_then_kept 25 >"$APP_TEST_TMP/many.txt"
run "$APP_TEST_TMP/many.txt"
assert_rc "many: exit 1" 1 "$RC"
assert_eq "many: 20 classes are listed" 20 "$(printf '%s\n' "$ERR" | grep -c ' -> ')"
assert_contains "many: the rest are counted" "$ERR" "… and 5 more"
assert_contains "many: the total is reported" "$ERR" "25 of 26 first-party class(es) renamed"

# ---- several mappings: one bad one fails the run, and its file is named ---------------------------
run "$FIXTURES/pass.txt" "$FIXTURES/fail.txt"
assert_rc "multiple: exit 1" 1 "$RC"
assert_contains "multiple: the offending file is named" "$ERR" "fail.txt: net.sigmabeta.chipbox.logging.RealLogger"
assert_contains "multiple: the total is reported" "$ERR" "1 of 7 first-party class(es) renamed"

# ---- a named file that is missing, or is not a mapping, is a usage error -------------------------
run "$APP_TEST_TMP/nope.txt"
assert_rc "missing: exit 2" 2 "$RC"
assert_contains "missing: names the file" "$ERR" "not a readable mapping file: $APP_TEST_TMP/nope.txt"
echo "# not a mapping" >"$APP_TEST_TMP/not-a-mapping.txt"
run "$APP_TEST_TMP/not-a-mapping.txt"
assert_rc "not a mapping: exit 2" 2 "$RC"
assert_contains "not a mapping: says why" "$ERR" "is it an R8 mapping?"

# ---- no argument: whatever the release build wrote, or a skip (3) when it wrote nothing ----------
# The script finds its app root from its own path, so a copy in a scratch root is what exercises the
# discovery without a build.
ROOT_EMPTY="$APP_TEST_TMP/root-empty"
mkdir -p "$ROOT_EMPTY/scripts/ci"
cp "$SCRIPT" "$ROOT_EMPTY/scripts/ci/"
CHECK="$ROOT_EMPTY/scripts/ci/check-r8-keepnames.sh"
run
assert_rc "no mapping: exit 3 (skip)" 3 "$RC"
assert_contains "no mapping: says to build first" "$ERR" "no mapping under apps/android/build/outputs/release-apks"

ROOT_MAPPING="$APP_TEST_TMP/root-mapping"
mkdir -p "$ROOT_MAPPING/scripts/ci" "$ROOT_MAPPING/apps/android/build/outputs/release-apks"
cp "$SCRIPT" "$ROOT_MAPPING/scripts/ci/"
gzip -c "$FIXTURES/pass.txt" \
  >"$ROOT_MAPPING/apps/android/build/outputs/release-apks/chipbox-0.0.0-dev-mapping.txt.gz"
CHECK="$ROOT_MAPPING/scripts/ci/check-r8-keepnames.sh"
run
assert_rc "discovery: exit 0" 0 "$RC"
assert_contains "discovery: checked the mapping it found" "$OUT" "4 first-party class(es) checked in 1 mapping(s)"

app_test_summary
