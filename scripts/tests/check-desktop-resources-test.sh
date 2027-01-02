#!/usr/bin/env bash
#
# check-desktop-resources-test.sh — tests for scripts/ci/check-desktop-resources.sh against a made-up build folder.
# No build.
#
# Usage: /bin/bash scripts/tests/check-desktop-resources-test.sh
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

# The script finds its app root from its own path, so a copy in a scratch root is what it checks.
ROOT="$APP_TEST_TMP/root"
CORES="$ROOT/apps/jvm/build/jvm-native/libs"
SPLASH="$ROOT/apps/jvm/src/main/splash"
STRIPED="$ROOT/apps/jvm/build/generated/sage/debugStripes/splash"
IMAGE="$ROOT/apps/jvm/build/compose/binaries/main-release/app/chipbox/lib/app/resources"

# fresh: a build whose image holds two cores and the splash.
fresh() {
  rm -rf "$ROOT"
  mkdir -p "$CORES" "$SPLASH" "$IMAGE" "$ROOT/scripts/ci"
  cp "$REPO/scripts/ci/check-desktop-resources.sh" "$ROOT/scripts/ci/"
  echo gme >"$CORES/libgme.so"
  echo usf >"$CORES/libusf.so"
  echo splash >"$SPLASH/splash.png"
  cp "$CORES"/*.so "$SPLASH/splash.png" "$IMAGE/"
}

# check: run the script, leaving the exit code in $RC, stdout in $OUT and stderr in $ERR.
check() {
  OUT="$(/bin/bash "$ROOT/scripts/ci/check-desktop-resources.sh" 2>"$APP_TEST_TMP/stderr.txt")"
  RC=$?
  ERR="$(cat "$APP_TEST_TMP/stderr.txt")"
}

fresh
check
assert_rc "complete: exit 0" 0 "$RC"
assert_contains "complete: counts the cores" "$OUT" "2 native cores and splash.png"

fresh
rm "$IMAGE/libusf.so"
check
assert_rc "missing core: exit 1" 1 "$RC"
assert_contains "missing core: names it" "$ERR" "libusf.so"
assert_not_contains "missing core: not the others" "$ERR" "libgme.so"

fresh
echo old >"$IMAGE/libgme.so"
check
assert_rc "different core: exit 1" 1 "$RC"

fresh
rm "$IMAGE/splash.png"
check
assert_rc "missing splash: exit 1" 1 "$RC"
assert_contains "missing splash: names it" "$ERR" "splash.png"

fresh
mkdir -p "$STRIPED"
echo striped >"$STRIPED/splash.png"
cp "$STRIPED/splash.png" "$IMAGE/"
check
assert_rc "dev build's striped splash: exit 0" 0 "$RC"

fresh
mkdir -p "$STRIPED"
echo striped >"$STRIPED/splash.png"
echo old >"$IMAGE/splash.png"
check
assert_rc "neither splash: exit 1" 1 "$RC"
assert_contains "neither splash: names it" "$ERR" "splash.png"

fresh
rm "$CORES"/*.so
check
assert_rc "no cores built: exit 1" 1 "$RC"
assert_contains "no cores built: says so" "$ERR" "wrote no native cores"

fresh
rm -r "$IMAGE"
check
assert_rc "no resources folder: exit 1" 1 "$RC"

app_test_summary
