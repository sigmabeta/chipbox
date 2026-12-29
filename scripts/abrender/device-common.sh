# device-common.sh — the device half that record.sh and instances.sh share. Sourced, not run.
#
# The caller sets REPO_ROOT, GRADLEW, CORPUS, SERIAL ("" = the only device) and SKIP_BUILD (0/1).
# Afterwards ADB is the adb command for the chosen device.
# shellcheck shell=bash

PKG="net.sigmabeta.chipbox.abrender.test"
RUNNER="androidx.test.runner.AndroidJUnitRunner"
# Shared storage, like :device-bench's corpus root. Android 11+ will not let the app read a corpus
# staged under its own Android/data by the adb shell, so the harness reads shared storage instead
# and grants itself All Files Access (same appops pattern as :device-bench).
REMOTE_BASE="/sdcard/Music/chipbox-test/abrender"
REMOTE_IN="${REMOTE_BASE}/in"
REMOTE_OUT="${REMOTE_BASE}/out"

# shq: quote a value for a device shell command line (single quotes, apostrophe-safe) so adb shell
# doesn't re-split it.
shq() { local s=${1//\'/\'\\\'\'}; printf "'%s'" "$s"; }

# device_prepare: find the device, install the device-test APK and stage the corpus.
device_prepare() {
  ADB=(adb)
  if [[ -n "${SERIAL}" ]]; then ADB=(adb -s "${SERIAL}"); fi
  if ! "${ADB[@]}" get-state >/dev/null 2>&1; then
    echo "error: no device. Connect one (adb devices) or pass --serial <id>." >&2
    exit 1
  fi
  if (( SKIP_BUILD == 0 )); then
    echo "==> Building + installing the device-test APK"
    # Gradle's install task targets every attached device unless ANDROID_SERIAL names one.
    if [[ -n "${SERIAL}" ]]; then
      ( cd "${REPO_ROOT}" && ANDROID_SERIAL="${SERIAL}" "${GRADLEW}" :testing:abrender-core:installAndroidDeviceTest )
    else
      ( cd "${REPO_ROOT}" && "${GRADLEW}" :testing:abrender-core:installAndroidDeviceTest )
    fi
  fi

  echo "==> Pushing corpus → ${REMOTE_IN}"
  # All Files Access for the shared-storage corpus; the op is denied by default.
  "${ADB[@]}" shell appops set "${PKG}" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true
  # Fresh stage each run. Shared storage is writable by the adb shell, so `push` can create the tree
  # itself (no secure_mkdirs workaround); chmod only so the app's read is never the failure point.
  "${ADB[@]}" shell rm -rf "${REMOTE_IN}" 2>/dev/null || true
  "${ADB[@]}" shell mkdir -p "${REMOTE_IN}"
  "${ADB[@]}" push "${CORPUS}/." "${REMOTE_IN}" >/dev/null
  "${ADB[@]}" shell chmod -R a+rX "${REMOTE_IN}"
}

# device_instrument <test class> <shell-quoted -e args>: run one test class, print its output, and
# leave it in INSTRUMENT_OUTPUT.
device_instrument() {
  local cmd="am instrument -w -r -e class net.sigmabeta.chipbox.abrender.$1 $2 ${PKG}/${RUNNER}"
  INSTRUMENT_OUTPUT="$("${ADB[@]}" shell "${cmd}" 2>&1)" || true
  printf '%s\n' "${INSTRUMENT_OUTPUT}"
}
