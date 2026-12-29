#!/usr/bin/env bash
#
# instances.sh — check that emulator instances are independent, on the host or a connected device.
#
# Runs `abrender instances` (:testing:abrender-core's InstanceCheck) over a corpus: per core, pairs of
# songs rendered alone, then interleaved on one thread, then on two threads, must give the same PCM.
# Exits non-zero on a mismatch, on a silent or failing song, or when nothing was compared; with
# --require-all, also when any core was skipped.
#
set -euo pipefail

usage() {
  cat <<'EOT'
instances.sh — check that emulator instances are independent (host or device).

Usage:
  instances.sh --where host|device --corpus DIR [options]

  --where <host|device>    where to render                         (default: host)
  --corpus <path>          corpus directory                        (required)
  --seconds <n>            seconds of audio per song               (default: 10)
  --rounds <n>             interleaved and concurrent rounds       (default: 3)
  --require-all            fail if any core has no songs or only one instance
  --ext <a,b>              only these extensions, e.g. spc,nsf      (default: all)
  --game <substr>          only files whose parent folder contains <substr>
  --every-song             every playable file (default: one per folder)
  --subsong <n>            subsong index for multi-song formats     (default: 0)
  --limit <n>              cap the number of songs
  --no-lock                don't take the machine-wide perf lock
  --lock-wait <seconds>    wait for the perf lock                   (default: 1800)

Device only:
  --serial <id>            target a specific device (adb -s)        (default: the only one)
  --skip-build             don't rebuild/reinstall the test APK
  -h, --help               show this help
EOT
}

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
GRADLEW="${REPO_ROOT}/gradlew"
# shellcheck source=scripts/abrender/device-common.sh
. "${SCRIPT_DIR}/device-common.sh"

WHERE="host"
CORPUS=""
SERIAL=""
SKIP_BUILD=0
NO_LOCK=0
LOCK_WAIT="${CHIPBOX_PERF_LOCK_WAIT:-1800}"
HOST_ARGS=""      # Gradle --args tokens
DEVICE_EXTRAS=""  # instrumentation -e key 'value'
ORIG_ARGS=("$@")

while [[ $# -gt 0 ]]; do
  case "$1" in
    --where)      WHERE="$2"; shift 2 ;;
    --corpus)     CORPUS="$2"; shift 2 ;;
    --serial)     SERIAL="$2"; shift 2 ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    --no-lock)    NO_LOCK=1; shift ;;
    --lock-wait)  LOCK_WAIT="$2"; shift 2 ;;
    --seconds|--rounds|--ext|--game|--subsong|--limit)
                  HOST_ARGS+=" $1 \"$2\""; DEVICE_EXTRAS+=" -e ${1#--} $(shq "$2")"; shift 2 ;;
    --every-song|--require-all)
                  HOST_ARGS+=" $1"; DEVICE_EXTRAS+=" -e ${1#--} true"; shift ;;
    -h|--help)    usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; exit 2 ;;
  esac
done

[[ "${WHERE}" == host || "${WHERE}" == device ]] || { echo "error: --where must be host or device" >&2; exit 2; }
[[ -n "${CORPUS}" ]] || { echo "error: --corpus <dir> is required" >&2; exit 2; }
[[ -d "${CORPUS}" ]] || { echo "error: corpus dir not found: ${CORPUS}" >&2; exit 2; }
CORPUS="$(cd "${CORPUS}" && pwd)"

# It loads the machine and shares the device's staged corpus with record.sh, so it takes the same lock.
if (( NO_LOCK == 0 )) && [[ "${CHIPBOX_PERF_LOCK_HELD:-0}" != "1" ]]; then
  export CHIPBOX_PERF_LOCK_HELD=1
  exec "${REPO_ROOT}/scripts/dev/perf-lock.sh" --wait "${LOCK_WAIT}" -- "$0" "${ORIG_ARGS[@]}"
fi

if [[ "${WHERE}" == host ]]; then
  exec "${GRADLEW}" :testing:abrender:run --args="instances --dir \"${CORPUS}\"${HOST_ARGS}"
fi

device_prepare
echo "==> Checking instances on device (arm64)"
device_instrument DeviceInstancesTest "-e dir $(shq "${REMOTE_IN}")${DEVICE_EXTRAS}"
# A crash leaves no verdict, so only the check's own PASS counts.
if ! grep -q 'INSTANCES: PASS' <<<"${INSTRUMENT_OUTPUT}" || grep -q 'FAILURES!!!' <<<"${INSTRUMENT_OUTPUT}"; then
  echo "error: the instance check failed on the device (see above)." >&2
  exit 1
fi
