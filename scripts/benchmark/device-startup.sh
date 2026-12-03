#!/usr/bin/env bash
#
# device-startup.sh — run the on-device startup benchmark and gate on a regression.
#
# The startup axis: cold and warm launch time to first content, measured with a macrobenchmark.
# device-setup.sh stages the corpus; SAGE's device-common.sh runs, compares and records.
#
# Runs on every attached device.
#
# Usage:
#   scripts/benchmark/device-startup.sh <corpus-dir> [--record [--record-runs <n>]] [--threshold <ratio>]
#                                       [--scenario <id>] [--iterations <n>]
#
# Environment:
#   CHIPBOX_PERF_BASELINE   baseline root (default build/perfbench-baseline/device)
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
AXIS="startup"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.LibraryStartupBenchmark"
BENCHMARK_TASK=":benchmark:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="benchmark/build/outputs/connected_android_test_additional_output"
BASELINE_ENV_VAR="CHIPBOX_PERF_BASELINE"
PRE_RUN_HOOK="chipbox_stage_corpus"
source "$ROOT/sage/testing/perfbench/scripts/device-common.sh"
source "$ROOT/scripts/benchmark/device-setup.sh"
chipbox_device_main "$@"
