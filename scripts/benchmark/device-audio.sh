#!/usr/bin/env bash
#
# device-audio.sh — run the on-device AUDIO benchmark and gate on a regression.
#
# The audio axis: real-time factor for every file in the corpus, through the raw emulator core. Runs
# DeviceAudioBenchmark — a plain instrumentation test, so no macrobenchmark compilation reset. It is a
# SAGE app-defined axis, compared by render wall median per file. device-setup.sh stages the corpus;
# SAGE's device-common.sh runs, compares and records.
#
# One axis per process keeps this axis's result alive: the benchmark library's `Outputs` singleton
# wipes the additional-test-output directory the first time a macrobenchmark initialises it, so an
# audio result written earlier in the same run would be gone before the run ends.
#
# Runs on every attached device.
#
# Usage:
#   scripts/benchmark/device-audio.sh <corpus-dir> [--record [--record-runs <n>]] [--threshold <ratio>]
#
# Environment:
#   CHIPBOX_PERF_BASELINE   baseline root (default build/perfbench-baseline/device)
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
AXIS="audio"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.DeviceAudioBenchmark"
BENCHMARK_TASK=":benchmark:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="benchmark/build/outputs/connected_android_test_additional_output"
BASELINE_ENV_VAR="CHIPBOX_PERF_BASELINE"
PRE_RUN_HOOK="chipbox_stage_corpus"
source "$ROOT/sage/testing/perfbench/scripts/device-common.sh"
source "$ROOT/scripts/benchmark/device-setup.sh"
chipbox_device_main "$@"
