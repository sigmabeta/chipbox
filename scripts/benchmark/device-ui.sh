#!/usr/bin/env bash
#
# device-ui.sh — run the on-device UI-scroll benchmark and gate on a regression.
#
# The ui axis: frame timing for each core surface (BrowseByGame grid, Home, BrowseAllTracks, artist
# detail), measured with a macrobenchmark (per-scenario compilation reset). device-setup.sh stages
# the corpus; SAGE's device-common.sh runs, compares and records.
#
# Runs on every attached device.
#
# Usage:
#   scripts/benchmark/device-ui.sh <corpus-dir> [--record [--record-runs <n>]] [--threshold <ratio>]
#                                  [--scenario <id>] [--iterations <n>]
#
# Environment:
#   CHIPBOX_PERF_BASELINE   baseline root (default build/perfbench-baseline/device)
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
AXIS="ui"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.UiScrollBenchmark"
BENCHMARK_TASK=":benchmark:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="benchmark/build/outputs/connected_android_test_additional_output"
BASELINE_ENV_VAR="CHIPBOX_PERF_BASELINE"
PRE_RUN_HOOK="chipbox_stage_corpus"
source "$ROOT/sage/testing/perfbench/scripts/device-common.sh"
source "$ROOT/scripts/benchmark/device-setup.sh"
chipbox_device_main "$@"
