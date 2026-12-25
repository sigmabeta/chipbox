#!/usr/bin/env bash
#
# uitest-permission-specs-test.sh — tests for scripts/dev/uitest-permission-specs.sh against a stub
# `adb` and `gradlew`: no phone, no build. Covers the order that keeps the instrumentation alive
# (reinstall without `-g` and reset the app op on API 30+ before each spec's own `am instrument`, never
# during one), the API < 30 path, how `am instrument -r` output maps to PASS/SKIP/FAIL, and the
# setup refusals.
#
# Usage: /bin/bash scripts/tests/uitest-permission-specs-test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

APK_REL="cbox/common/uitest/build/outputs/apk/androidTest/uitest-androidTest.apk"

# new_case <name>: a throwaway app root holding the real script, plus stub adb + gradlew. The stub
# device is API $STUB_SDK (34 unless set), ready, and every spec passes unless STUB_SKIP / STUB_CRASH
# name it.
new_case() {
  CASE_DIR="$APP_TEST_TMP/$1"
  APP="$CASE_DIR/app"
  export STUB_DIR="$CASE_DIR/stub"
  mkdir -p "$APP/scripts/dev" "$STUB_DIR"
  cp "$REPO/scripts/dev/uitest-permission-specs.sh" "$APP/scripts/dev/"
  : >"$STUB_DIR/calls.log"
  export STUB_SDK=34 STUB_STATE=device STUB_SKIP="" STUB_CRASH=""
  export ADB="$STUB_DIR/adb" GRADLEW="$STUB_DIR/gradlew" APK_PATH="$APP/$APK_REL"

  cat >"$ADB" <<'EOF'
#!/usr/bin/env bash
echo "adb $*" >>"$STUB_DIR/calls.log"
case "$1" in
  get-state) echo "$STUB_STATE"; [ "$STUB_STATE" = device ] ;;
  install | uninstall) echo Success ;;
  shell)
    case "$2" in
      getprop) printf '%s\r\n' "$STUB_SDK" ;;
      am)
        all="$*"; spec="${all##*#}"; spec="${spec%% *}"
        echo "INSTRUMENTATION_STATUS_CODE: 1"
        if [ "$spec" = "$STUB_SKIP" ]; then echo "INSTRUMENTATION_STATUS_CODE: -4"
        elif [ "$spec" = "$STUB_CRASH" ]; then echo "INSTRUMENTATION_RESULT: shortMsg=Process crashed."
        else echo "INSTRUMENTATION_STATUS_CODE: 0"; fi
        echo "INSTRUMENTATION_CODE: -1"
        ;;
    esac
    ;;
esac
EOF
  cat >"$GRADLEW" <<'EOF'
#!/usr/bin/env bash
echo "gradlew $*" >>"$STUB_DIR/calls.log"
mkdir -p "$(dirname "$APK_PATH")" && : >"$APK_PATH"
EOF
  chmod +x "$ADB" "$GRADLEW"
}

# run [<arg>…]: run the script, leaving the exit code in $RC, its output in $OUT and the stub calls
# in $CALLS.
run() {
  OUT="$(/bin/bash "$APP/scripts/dev/uitest-permission-specs.sh" "$@" 2>&1)"
  RC=$?
  CALLS="$(cat "$STUB_DIR/calls.log")"
}

# ---- API 30+: every spec passes, each after its own reinstall and app-op reset ---------------------
new_case api34
run
assert_rc "api34: exit 0" 0 "$RC"
assert_contains "api34: builds the device APK" "$CALLS" "gradlew -p $APP :cbox:common:uitest:packageAndroidDeviceTest"
assert_contains "api34: denying spec passes" "$OUT" "PASS denyingStorageAccessKeepsThePermissionPrompt"
assert_contains "api34: granting spec passes" "$OUT" "PASS grantingStorageAccessShowsTheFolderPicker"
assert_contains "api34: overall pass" "$OUT" "OVERALL: PASS"
assert_not_contains "api34: never installs with -g" "$CALLS" "install -g"
# The sequence per spec: uninstall, install, reset the op, then that spec's instrumentation.
EXPECTED="adb uninstall net.sigmabeta.chipbox.uitest.test
adb install -t $APP/$APK_REL
adb shell appops set net.sigmabeta.chipbox.uitest.test MANAGE_EXTERNAL_STORAGE default
adb shell am instrument -w -r -e class net.sigmabeta.chipbox.uitest.FolderPickerPermissionTest#denyingStorageAccessKeepsThePermissionPrompt net.sigmabeta.chipbox.uitest.test/androidx.test.runner.AndroidJUnitRunner
adb uninstall net.sigmabeta.chipbox.uitest.test
adb install -t $APP/$APK_REL
adb shell appops set net.sigmabeta.chipbox.uitest.test MANAGE_EXTERNAL_STORAGE default
adb shell am instrument -w -r -e class net.sigmabeta.chipbox.uitest.FolderPickerPermissionTest#grantingStorageAccessShowsTheFolderPicker net.sigmabeta.chipbox.uitest.test/androidx.test.runner.AndroidJUnitRunner
adb uninstall net.sigmabeta.chipbox.uitest.test"
assert_eq "api34: resets storage access before each spec, uninstalls at the end" "$EXPECTED" \
  "$(grep -E 'adb (uninstall|install|shell appops|shell am)' "$STUB_DIR/calls.log")"
assert_file "api34: keeps a log per spec" "$APP/build/uitest-permission-specs/grantingStorageAccessShowsTheFolderPicker.log"

# ---- API < 30: no app op to reset; the fresh install without -g leaves the permission ungranted ---
new_case api29
STUB_SDK=29
run --no-build
assert_rc "api29: --no-build without an APK exits 2" 2 "$RC"
assert_contains "api29: --no-build without an APK refuses" "$OUT" "Test APK not found"
mkdir -p "$(dirname "$APK_PATH")" && : >"$APK_PATH"
: >"$STUB_DIR/calls.log"
run --no-build grantingStorageAccessShowsTheFolderPicker
assert_rc "api29: exit 0" 0 "$RC"
assert_not_contains "api29: --no-build skips Gradle" "$CALLS" "gradlew"
assert_not_contains "api29: no appops below API 30" "$CALLS" "appops"
assert_not_contains "api29: runs only the named spec" "$CALLS" "#denying"

# ---- a skipped spec (precondition not met) and a crashed one both fail the run ---------------------
new_case skip
STUB_SKIP=denyingStorageAccessKeepsThePermissionPrompt
STUB_CRASH=grantingStorageAccessShowsTheFolderPicker
run
assert_rc "skip/crash: exit 1" 1 "$RC"
assert_contains "skip: reported as SKIP" "$OUT" "SKIP denyingStorageAccessKeepsThePermissionPrompt"
assert_contains "crash: reported as FAIL" "$OUT" "FAIL grantingStorageAccessShowsTheFolderPicker"
assert_contains "skip/crash: overall fail" "$OUT" "OVERALL: FAIL"

# ---- no ready device: setup error before any build -------------------------------------------------
new_case nodevice
STUB_STATE=unauthorized
run
assert_rc "nodevice: exit 2" 2 "$RC"
assert_contains "nodevice: says why" "$OUT" "No single ready device"
assert_not_contains "nodevice: does not build" "$CALLS" "gradlew"

# ---- usage --------------------------------------------------------------------------------------
new_case usage
run --bogus
assert_rc "usage: unknown option exits 2" 2 "$RC"
run --help
assert_rc "usage: --help exits 0" 0 "$RC"
assert_contains "usage: --help prints the usage line" "$OUT" "uitest-permission-specs.sh [--no-build]"

app_test_summary
