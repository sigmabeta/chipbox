#!/usr/bin/env bash
#
# device-ui.sh — run the on-device UI-scroll benchmark and keep its result.
#
# The ui axis: frame timing for each core surface (BrowseByGame grid, Home, BrowseAllTracks, artist
# detail), measured with a macrobenchmark (per-scenario compilation reset). device-setup.sh stages
# the corpus; SAGE's device-common.sh runs and keeps the result.
#
# Runs on every attached device; --prepare builds once and --serial <serial> measures one phone with
# the corpus's prepared snapshot (see device-setup.sh).
#
# Usage:
#   scripts/benchmark/device-ui.sh <corpus-dir> [--scenario <id>] [--iterations <n>]
#   scripts/benchmark/device-ui.sh <corpus-dir> --prepare
#   scripts/benchmark/device-ui.sh <corpus-dir> --serial <serial> [--scenario <id>] [--iterations <n>]
set -uo pipefail
AXIS="ui"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.UiScrollBenchmark"
PRE_RUN_HOOK="chipbox_stage_corpus"
BENCHMARK_TASK=":device-bench:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="device-bench/build/outputs/connected_android_test_additional_output"
source "${BASH_SOURCE[0]%/*}/../../sage/testing/perfbench/scripts/device-common.sh"
source "${BASH_SOURCE[0]%/*}/device-setup.sh"
chipbox_device_main "$@"
