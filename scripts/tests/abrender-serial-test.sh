#!/usr/bin/env bash
#
# abrender-serial-test.sh — tests for the device path of scripts/abrender/record.sh (and the verdict of
# instances.sh, which shares it) against stub `adb` and `gradlew`: no phone, no build. A device render with `--serial` must target that phone for every
# adb call AND pass ANDROID_SERIAL to Gradle's install task, without leaking it into the wider
# environment or forcing one when `--serial` is absent. `--skip-build` stays Gradle-free.
#
# Usage: /bin/bash scripts/tests/abrender-serial-test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

# new_case <name>: a throwaway app root holding the real scripts, a stub adb (logs its args and
# ANDROID_SERIAL, answers get-state, creates metrics.tsv on pull), and a stub gradlew (logs its
# args and ANDROID_SERIAL). $AMBIENT is the caller's ANDROID_SERIAL for the next run.
new_case() {
  CASE_DIR="$APP_TEST_TMP/$1"
  APP="$CASE_DIR/app"
  CORPUS="$CASE_DIR/corpus"
  export STUB_DIR="$CASE_DIR/stub"
  mkdir -p "$APP/scripts/abrender" "$STUB_DIR" "$CORPUS/Game"
  cp "$APP_TEST_ROOT/scripts/abrender/"{record,instances,device-common}.sh "$APP/scripts/abrender/"
  echo spc >"$CORPUS/Game/a.spc"
  cat >"$STUB_DIR/adb" <<'EOF'
#!/usr/bin/env bash
echo "adb $* ANDROID_SERIAL=${ANDROID_SERIAL:-unset}" >>"$STUB_DIR/adb.log"
args=("$@")
if [ "${args[0]:-}" = "-s" ]; then
  args=("${args[@]:2}")
fi
case "${args[0]:-}" in
  get-state) echo device ;;
  shell)
    case "${args[1]:-}" in "am instrument"*) cat "$STUB_DIR/instrument.out" 2>/dev/null ;; esac
    ;;
  pull)
    dest="${args[2]}"
    name="${args[1]##*/}"
    mkdir -p "$dest/$name"
    : >"$dest/$name/metrics.tsv"
    ;;
esac
exit 0
EOF
  cat >"$APP/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "gradlew $* ANDROID_SERIAL=${ANDROID_SERIAL:-unset}" >>"$STUB_DIR/gradle.log"
EOF
  chmod +x "$STUB_DIR/adb" "$APP/gradlew"
  : >"$STUB_DIR/adb.log"
  : >"$STUB_DIR/gradle.log"
  AMBIENT=""
}

# run_record <args…>: run record.sh with stub adb on PATH, no perf lock, and $AMBIENT as the
# caller's ANDROID_SERIAL (empty means unset). Sets RC, OUT, ADB_LOG, GRADLE_LOG.
run_record() { run_script record.sh "$@"; }

run_script() {
  local script="$1"
  shift
  : >"$STUB_DIR/adb.log"
  : >"$STUB_DIR/gradle.log"
  OUT="$(cd "$APP" && env PATH="$STUB_DIR:$PATH" ANDROID_SERIAL="$AMBIENT" \
    /bin/bash "$APP/scripts/abrender/$script" "$@" 2>&1)"
  RC=$?
  ADB_LOG="$(cat "$STUB_DIR/adb.log")"
  GRADLE_LOG="$(cat "$STUB_DIR/gradle.log")"
}

# ---- --serial targets both Gradle and every adb call, without leaking the env ---------------------
new_case serial
run_record --where device --corpus "$CORPUS" --out "$CASE_DIR/runs" \
  --serial phone-a --no-lock --allow-tmp
assert_rc "serial: exit 0" 0 "$RC"
assert_contains "serial: gradle install targets the serial" "$GRADLE_LOG" \
  "gradlew :testing:abrender-core:installAndroidDeviceTest ANDROID_SERIAL=phone-a"
assert_contains "serial: get-state targets the serial" "$ADB_LOG" \
  "adb -s phone-a get-state ANDROID_SERIAL=unset"
assert_contains "serial: push targets the serial" "$ADB_LOG" "adb -s phone-a push "
assert_contains "serial: instrumentation targets the serial" "$ADB_LOG" \
  "adb -s phone-a shell am instrument -w -r -e class net.sigmabeta.chipbox.abrender.DeviceRenderTest"
assert_contains "serial: pull targets the serial" "$ADB_LOG" "adb -s phone-a pull "
assert_eq "serial: every adb call names the serial" 0 \
  "$(printf '%s\n' "$ADB_LOG" | grep -vc '^adb -s phone-a ')"
assert_not_contains "serial: not leaked to adb subprocesses" "$ADB_LOG" "ANDROID_SERIAL=phone-a"

# ---- an ambient ANDROID_SERIAL is overridden for Gradle only --------------------------------------
new_case ambient
AMBIENT=other-phone
run_record --where device --corpus "$CORPUS" --out "$CASE_DIR/runs" \
  --serial phone-a --no-lock --allow-tmp
assert_rc "ambient: exit 0" 0 "$RC"
assert_contains "ambient: gradle targets the selected serial" "$GRADLE_LOG" \
  "gradlew :testing:abrender-core:installAndroidDeviceTest ANDROID_SERIAL=phone-a"
assert_contains "ambient: adb keeps the caller environment" "$ADB_LOG" \
  "adb -s phone-a get-state ANDROID_SERIAL=other-phone"

# ---- without --serial, Gradle's environment is left as the caller had it --------------------------
new_case no_serial
run_record --where device --corpus "$CORPUS" --out "$CASE_DIR/runs" --no-lock --allow-tmp
assert_rc "no-serial: exit 0" 0 "$RC"
assert_contains "no-serial: gradle serial env not forced" "$GRADLE_LOG" \
  "gradlew :testing:abrender-core:installAndroidDeviceTest ANDROID_SERIAL=unset"
assert_contains "no-serial: adb not targeted" "$ADB_LOG" "adb get-state ANDROID_SERIAL=unset"
assert_not_contains "no-serial: no -s on adb" "$ADB_LOG" "adb -s "

# ---- --skip-build is unaffected and still targets adb ---------------------------------------------
new_case skip_build
run_record --where device --corpus "$CORPUS" --out "$CASE_DIR/runs" \
  --serial phone-a --skip-build --no-lock --allow-tmp
assert_rc "skip-build: exit 0" 0 "$RC"
assert_eq "skip-build: no gradle call" "" "$GRADLE_LOG"
assert_contains "skip-build: adb still targets the serial" "$ADB_LOG" \
  "adb -s phone-a get-state"

# ---- instances.sh passes only on the check's own verdict -------------------------------------------
new_case instances
echo "INSTRUMENTATION_STATUS: instances=INSTANCES: PASS" >"$STUB_DIR/instrument.out"
run_script instances.sh --where device --corpus "$CORPUS" --serial phone-a --ext spc --require-all --no-lock
assert_rc "instances: exit 0 on PASS" 0 "$RC"
assert_contains "instances: runs only its own test" "$ADB_LOG" \
  "adb -s phone-a shell am instrument -w -r -e class net.sigmabeta.chipbox.abrender.DeviceInstancesTest"
assert_contains "instances: forwards the knobs" "$ADB_LOG" "-e ext 'spc' -e require-all true"
echo "INSTRUMENTATION_STATUS: instances=INSTANCES: FAIL" >"$STUB_DIR/instrument.out"
run_script instances.sh --where device --corpus "$CORPUS" --serial phone-a --no-lock
assert_rc "instances: exit 1 on FAIL" 1 "$RC"
echo "INSTRUMENTATION_RESULT: shortMsg=Process crashed." >"$STUB_DIR/instrument.out"
run_script instances.sh --where device --corpus "$CORPUS" --serial phone-a --no-lock
assert_rc "instances: exit 1 on a crash" 1 "$RC"

app_test_summary
