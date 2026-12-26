#!/usr/bin/env bash
#
# device-startup.sh — run the on-device startup benchmark and keep its result.
#
# The startup axis: cold and warm launch time to first content, measured with a macrobenchmark.
# device-setup.sh stages the corpus; SAGE's device-common.sh runs and keeps the result.
#
# Runs on every attached device; --prepare builds once and --serial <serial> measures one phone with
# the corpus's prepared snapshot (see device-setup.sh).
#
# Usage:
#   scripts/benchmark/device-startup.sh <corpus-dir> [--scenario <id>] [--iterations <n>]
#   scripts/benchmark/device-startup.sh <corpus-dir> --prepare
#   scripts/benchmark/device-startup.sh <corpus-dir> --serial <serial> [--scenario <id>] [--iterations <n>]
set -uo pipefail
AXIS="startup"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.LibraryStartupBenchmark"
PRE_RUN_HOOK="chipbox_stage_corpus"
BENCHMARK_TASK=":device-bench:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="device-bench/build/outputs/connected_android_test_additional_output"
source "${BASH_SOURCE[0]%/*}/../../sage/testing/perfbench/scripts/device-common.sh"
source "${BASH_SOURCE[0]%/*}/device-setup.sh"
chipbox_device_main "$@"
