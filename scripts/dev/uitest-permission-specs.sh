#!/usr/bin/env bash
#
# uitest-permission-specs.sh — run the device-only storage-permission UI specs
# (net.sigmabeta.chipbox.uitest.FolderPickerPermissionTest) on one attached phone, each spec in its
# own instrumentation run that starts with storage access revoked.
#
# Why a wrapper rather than `connectedAndroidDeviceTest`: in :cbox:common:uitest the app under test
# is the test APK itself, so it shares the instrumentation's process. On API 30+ Android kills a
# package whenever its MANAGE_EXTERNAL_STORAGE app op is set to anything but "allow", and that kill
# takes the instrumentation down with it; on API 26-29 revoking READ_EXTERNAL_STORAGE kills it the
# same way. So a spec cannot revoke its own storage access. This script does it from the host while
# nothing is running: it reinstalls the test APK (without `-g`, which would grant the runtime
# permission), resets the app op on API 30+, then starts one instrumentation per spec. Granting is
# safe in-process (the system does not kill on a grant), so the specs do that part themselves.
#
# A spec whose precondition does not hold (storage access already granted) skips with an assumption
# failure; this script reports that as SKIP and fails, since it exists to set the precondition.
#
# Usage:
#   scripts/dev/uitest-permission-specs.sh [--no-build] [<spec-method>…]
#
#   --no-build       use the test APK already built instead of running Gradle first
#   <spec-method>    run only these methods (default: every spec in the class)
#
# Pin the phone with ANDROID_SERIAL when more than one is attached; adb reads it directly.
# Environment: ADB (default `adb`), GRADLEW (default `<repo>/gradlew`).
# Logs: build/uitest-permission-specs/<spec-method>.log
# Exit: 0 every spec passed, 1 a spec failed or skipped, 2 usage or setup error.
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ADB="${ADB:-adb}"
GRADLEW="${GRADLEW:-$REPO/gradlew}"
PKG="net.sigmabeta.chipbox.uitest.test"
RUNNER="androidx.test.runner.AndroidJUnitRunner"
CLASS="net.sigmabeta.chipbox.uitest.FolderPickerPermissionTest"
APK="$REPO/cbox/common/uitest/build/outputs/apk/androidTest/uitest-androidTest.apk"
LOG_DIR="$REPO/build/uitest-permission-specs"
DEFAULT_SPECS=(denyingStorageAccessKeepsThePermissionPrompt grantingStorageAccessShowsTheFolderPicker)

usage() { sed -n '3,29p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; }

BUILD=1
SPECS=()
while [ $# -gt 0 ]; do
  case "$1" in
    --no-build) BUILD=0 ;;
    -h | --help) usage; exit 0 ;;
    -*) echo "Unknown option: $1" >&2; usage >&2; exit 2 ;;
    *) SPECS+=("$1") ;;
  esac
  shift
done
[ ${#SPECS[@]} -gt 0 ] || SPECS=("${DEFAULT_SPECS[@]}")

# adb shell output carries \r on older devices.
adb_shell() { "$ADB" shell "$@" | tr -d '\r'; }

if ! state="$("$ADB" get-state 2>&1)" || [ "$state" != "device" ]; then
  echo "No single ready device ($state). Attach one phone or set ANDROID_SERIAL." >&2
  exit 2
fi

if [ "$BUILD" -eq 1 ]; then
  echo "Building the uitest device APK"
  if ! "$GRADLEW" -p "$REPO" :cbox:common:uitest:packageAndroidDeviceTest; then
    echo "Building the test APK failed" >&2
    exit 2
  fi
fi
if [ ! -f "$APK" ]; then
  echo "Test APK not found: $APK" >&2
  exit 2
fi

SDK="$(adb_shell getprop ro.build.version.sdk)"
case "$SDK" in
  '' | *[!0-9]*) echo "Could not read the device's API level (got '$SDK')" >&2; exit 2 ;;
esac

mkdir -p "$LOG_DIR"
trap '"$ADB" uninstall "$PKG" >/dev/null 2>&1' EXIT

# reset_storage_access: a fresh install of the test APK with no storage access, set while its
# process is not running so the kill that revoking causes hits nothing.
reset_storage_access() {
  "$ADB" uninstall "$PKG" >/dev/null 2>&1
  "$ADB" install -t "$APK" >/dev/null || return 1
  if [ "$SDK" -ge 30 ]; then
    adb_shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE default >/dev/null || return 1
  fi
}

# classify <log>: PASS, SKIP or FAIL from `am instrument -r` output. Per-test status codes:
# 1 started, 0 passed, -1 error, -2 failure, -3 ignored, -4 assumption failure.
classify() {
  if grep -q 'INSTRUMENTATION_STATUS_CODE: -4' "$1"; then
    echo SKIP
  elif grep -qE 'INSTRUMENTATION_STATUS_CODE: -[123]|INSTRUMENTATION_FAILED|Process crashed' "$1"; then
    echo FAIL
  elif grep -q 'INSTRUMENTATION_STATUS_CODE: 0' "$1"; then
    echo PASS
  else
    echo FAIL
  fi
}

echo "Device API $SDK; running ${#SPECS[@]} spec(s) from $CLASS"
FAILED=0
for spec in "${SPECS[@]}"; do
  log="$LOG_DIR/$spec.log"
  if ! reset_storage_access; then
    echo "FAIL $spec (could not reinstall the test APK or reset its storage access)"
    FAILED=1
    continue
  fi
  adb_shell am instrument -w -r -e class "$CLASS#$spec" "$PKG/$RUNNER" >"$log" 2>&1
  result="$(classify "$log")"
  case "$result" in
    PASS) echo "PASS $spec" ;;
    SKIP) echo "SKIP $spec (its precondition did not hold; see $log)"; FAILED=1 ;;
    *) echo "FAIL $spec (see $log)"; FAILED=1 ;;
  esac
done

if [ "$FAILED" -eq 0 ]; then
  echo "OVERALL: PASS"
  exit 0
fi
echo "OVERALL: FAIL"
exit 1
