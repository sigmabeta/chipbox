#!/usr/bin/env bash
#
# device-audio.sh — run the on-device AUDIO benchmark and keep its result.
#
# The audio axis: real-time factor for every file in the corpus, through the raw emulator core. Runs
# DeviceAudioBenchmark — a plain instrumentation test, so no macrobenchmark compilation reset. It is a
# SAGE app-defined axis, keyed by corpus-relative path. device-setup.sh stages the corpus;
# SAGE's device-common.sh runs and keeps the result.
#
# One axis per process keeps this axis's result alive: the benchmark library's `Outputs` singleton
# wipes the additional-test-output directory the first time a macrobenchmark initialises it, so an
# audio result written earlier in the same run would be gone before the run ends.
#
# Runs on every attached device; --prepare builds once and --serial <serial> measures one phone with
# the corpus's prepared snapshot (see device-setup.sh).
#
# Usage:
#   scripts/benchmark/device-audio.sh <corpus-dir> [options]
set -uo pipefail
AXIS="audio"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.DeviceAudioBenchmark"
PRE_RUN_HOOK="chipbox_stage_corpus"
BENCHMARK_TASK=":device-bench:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="device-bench/build/outputs/connected_android_test_additional_output"
source "${BASH_SOURCE[0]%/*}/../../sage/testing/perfbench/scripts/device-common.sh"
source "${BASH_SOURCE[0]%/*}/device-setup.sh"
chipbox_device_main "$@"
