#!/usr/bin/env bash
#
# device-cache.sh — run the on-device production-cache probe on every attached device and measure it.
#
# The probe asserts its own bounds, so a failing phone writes no result and fails the run:
# a warm cache hit that loads/tears down the native core, a trimmed track that reports the wrong
# length, a corrupt source that kills the process, or native heap growth over the sustained-load
# bound (2 KiB/open, measured over 60 cold skips of a mini2sf and of a SAVE-bearing fixture). Its rows
# are also the `cache` axis (a SAGE app-defined axis, headlined by warm-open wall median).
# device-setup.sh stages the corpus; SAGE's device-common.sh runs and keeps the result; each
# device's cache-device.tsv is then copied beside its result. Runs on every attached device;
# --prepare builds once and --serial <serial> measures one phone with the corpus's prepared snapshot.
#
# Usage:
#   scripts/benchmark/device-cache.sh <corpus-dir> [options]
#
# Artifacts: build/perfbench-device/cache/current/<device>/{results-cache.json,cache-device.tsv}
#   or, with --serial, build/perfbench-device/cache/devices/<sanitised serial>/ with the same pair.
set -uo pipefail
AXIS="cache"
TEST_CLASS="net.sigmabeta.chipbox.benchmark.DeviceCacheBenchmark"
PRE_RUN_HOOK="chipbox_stage_corpus"
BENCHMARK_TASK=":device-bench:connectedBenchmarkAndroidTest"
ADDITIONAL_OUT="device-bench/build/outputs/connected_android_test_additional_output"
source "${BASH_SOURCE[0]%/*}/../../sage/testing/perfbench/scripts/device-common.sh"
source "${BASH_SOURCE[0]%/*}/device-setup.sh"
chipbox_device_main "$@"
rc=$?
chipbox_collect_artifact cache-device.tsv
exit "$rc"
