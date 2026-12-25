#!/usr/bin/env bash
#
# verify-silent-benchmark.sh — fail if a benchmark or debug build of the Android app would send Telemetry.
#
# A benchmark APK is a release build in everything but its name, and a perf run must not report plays,
# scans and crashes of its own. SAGE's `telemetryEndpoint` gives the endpoint to the build type named
# `release` only; this check holds chipbox's own build types to that. It sets both variables to dummy
# values, generates every variant's `telemetry.properties` and reads them: `release` must carry the
# values (so the check can't pass because nothing carries them), `benchmark` and `debug` must be blank.
#
# Generates three small files and compiles nothing. The next build without the variables rewrites them.
#
# Usage: scripts/ci/verify-silent-benchmark.sh
# Exit codes: 0 = pass, 1 = a silent build type carries the endpoint, or a Gradle run failed.

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT" || exit 1

url_marker="collector.invalid"
token_marker="silent-benchmark-check"

SAGE_TELEMETRY_BUILD_URL="https://$url_marker/v1/logs" SAGE_TELEMETRY_BUILD_TOKEN="$token_marker" \
  ./gradlew :apps:android:generateReleaseTelemetryConfig :apps:android:generateBenchmarkTelemetryConfig \
  :apps:android:generateDebugTelemetryConfig --console=plain -Pchipbox.skipNative \
  || { echo "FAIL: generating the Telemetry configuration failed" >&2; exit 1; }

failures=0
check_variant() { # <Variant> <silent|reports>
  local file="apps/android/build/generated/assets/generate$1TelemetryConfig/telemetry.properties" found=silent
  if [ ! -f "$file" ]; then
    echo "FAIL: $file was not generated" >&2
    failures=$((failures + 1))
    return
  fi
  if grep -q -e "$url_marker" -e "$token_marker" "$file"; then found=reports; fi
  if [ "$found" != "$2" ]; then
    echo "FAIL: the $1 build must be '$2' when the endpoint's variables are set, but is '$found'" >&2
    failures=$((failures + 1))
  fi
}
check_variant Release reports
check_variant Benchmark silent
check_variant Debug silent

[ "$failures" -eq 0 ] || exit 1
echo "silent-benchmark OK: only the release build carries the Telemetry endpoint"
