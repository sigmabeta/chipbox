#!/usr/bin/env bash
#
# device-ui.sh — run the on-device UI-scroll benchmark and keep its result.
#
# The ui axis: frame timing for each core surface (BrowseByGame grid, Home, BrowseAllTracks, artist
# detail), measured with a macrobenchmark (per-scenario compilation reset). device-setup.sh stages
# the corpus; SAGE's device-common.sh runs and keeps the result.
#
# Runs on every attached device.
#
# Usage:
#   scripts/benchmark/device-ui.sh <corpus-dir> [--scenario <id>] [--iterations <n>]
set -uo pipefail
AXIS="ui"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.UiScrollBenchmark"
PRE_RUN_HOOK="chipbox_stage_corpus"
source "${BASH_SOURCE[0]%/*}/../../sage/testing/perfbench/scripts/device-common.sh"
source "${BASH_SOURCE[0]%/*}/device-setup.sh"
chipbox_device_main "$@"
