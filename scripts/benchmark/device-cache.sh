#!/usr/bin/env bash
#
# device-cache.sh — run the on-device production-cache probe on every attached device and gate on it.
#
# Two gates. The probe asserts its own bounds, so a failing phone writes no result and fails the run:
# a warm cache hit that loads/tears down the native core, a trimmed track that reports the wrong
# length, a corrupt source that kills the process, or native heap growth over the sustained-load
# bound (2 KiB/open, measured over 60 cold skips of a mini2sf and of a SAVE-bearing fixture). Its rows
# are also the `cache` axis (a SAGE app-defined axis, compared by warm-open wall median), so a phone
# that passed is diffed against its local Baseline like any other axis (recorded on the first run).
# device-setup.sh stages the corpus; SAGE's device-common.sh runs, compares and records; each
# device's cache-device.tsv is then copied beside its result.
#
# Runs on every attached device.
#
# Usage:
#   scripts/benchmark/device-cache.sh <corpus-dir> [--record [--record-runs <n>]] [--threshold <ratio>]
#
# Artifacts: build/perfbench-device/cache/current/<device>/{results-cache.json,cache-device.tsv}
#
# Environment:
#   CHIPBOX_PERF_BASELINE   baseline root (default build/perfbench-baseline/device)
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
AXIS="cache"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.DeviceCacheBenchmark"
BENCHMARK_TASK=":benchmark:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="benchmark/build/outputs/connected_android_test_additional_output"
BASELINE_ENV_VAR="CHIPBOX_PERF_BASELINE"
PRE_RUN_HOOK="chipbox_stage_corpus"
source "$ROOT/sage/testing/perfbench/scripts/device-common.sh"
source "$ROOT/scripts/benchmark/device-setup.sh"
chipbox_device_main "$@"
rc=$?
chipbox_collect_artifact cache-device.tsv
exit "$rc"
