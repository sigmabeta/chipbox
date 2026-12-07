#!/usr/bin/env bash
#
# benchmark-scripts-test.sh — tests for scripts/benchmark/device-<axis>.sh (chipbox's corpus layer,
# device-setup.sh, over SAGE's sage/testing/perfbench/scripts/device-common.sh) without a phone or a
# build.
#
# Runs the real wrappers and the real SAGE engine in a throwaway app root, under /bin/bash (macOS's is
# 3.2, the oldest they must run on), against SAGE's stub `adb` and `gradlew`
# (sage/testing/perfbench/scripts/test/stubs/) wrapped by thin chipbox stubs: the gradlew one answers
# `perfbench snapshot` and writes the cache probe's TSV, the adb one can fail a device's push. All
# devices and serials are fake. SAGE's own tests cover the engine (measuring, refusals, exit
# codes); these cover what chipbox adds: the corpus argument, the per-device staging hook, the
# snapshot scan, and the cache probe's TSV.
#
# Usage: /bin/bash scripts/tests/benchmark-scripts-test.sh   (also `./gradlew :testing:perfbench:benchmarkScriptTest`)
set -uo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SAGE_STUBS="$REPO/sage/testing/perfbench/scripts/test/stubs"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
TMP="$(cd "$TMP" && pwd)"

PASSED=0
FAILED=0
ok() { PASSED=$((PASSED + 1)); }
bad() { FAILED=$((FAILED + 1)); echo "FAIL: $*" >&2; }
assert_eq() { if [ "$2" = "$3" ]; then ok; else bad "$1: expected '$2', got '$3'"; fi; }
assert_contains() { case "$2" in *"$3"*) ok ;; *) bad "$1: expected to contain '$3' in:"$'\n'"$2" ;; esac; }
assert_not_contains() { case "$2" in *"$3"*) bad "$1: expected NOT to contain '$3' in:"$'\n'"$2" ;; *) ok ;; esac; }
assert_file() { if [ -f "$2" ]; then ok; else bad "$1: missing file $2"; fi; }
assert_no_file() { if [ -e "$2" ]; then bad "$1: unexpected file $2"; else ok; fi; }

# new_case <name>: a fresh app root holding the real wrappers and SAGE engine, stub adb + gradlew, and
# a two-file corpus. No devices until add_device.
new_case() {
  CASE_DIR="$TMP/$1"
  APP="$CASE_DIR/app"
  CORPUS="$CASE_DIR/corpus"
  export STUB_DIR="$CASE_DIR/stub"
  mkdir -p "$APP/scripts/benchmark" "$APP/sage/testing/perfbench/scripts" "$STUB_DIR/dev" "$CASE_DIR/bin" \
    "$CORPUS/Game"
  : >"$STUB_DIR/devices"
  : >"$STUB_DIR/adb.log"
  : >"$STUB_DIR/gradle.log"
  echo spc >"$CORPUS/Game/a.spc"
  echo nsf >"$CORPUS/Game/b.nsf"
  cp "$REPO"/scripts/benchmark/*.sh "$APP/scripts/benchmark/"
  cp "$REPO/sage/testing/perfbench/scripts/device-common.sh" "$APP/sage/testing/perfbench/scripts/"
  cp "$SAGE_STUBS/adb" "$CASE_DIR/bin/sage-adb"
  cp "$SAGE_STUBS/gradlew" "$APP/sage-gradlew"
  write_stubs
  export STUB_ADDITIONAL_OUT="$APP/benchmark/build/outputs/connected_android_test_additional_output"
  export STUB_AXIS=ui
  unset STUB_RESULT_SERIALS STUB_SNAPSHOT_RC STUB_PUSH_FAIL STUB_BENCH_RC
}

write_stubs() {
  cat >"$CASE_DIR/bin/adb" <<'EOF'
#!/usr/bin/env bash
# chipbox's adb stub: fails `push` for the serials in $STUB_PUSH_FAIL, otherwise SAGE's stub.
if [ "${1:-}" = "-s" ] && [ "${3:-}" = "push" ]; then
  for s in ${STUB_PUSH_FAIL:-}; do
    if [ "$s" = "$2" ]; then echo "adb $* (failed)" >>"$STUB_DIR/adb.log"; exit 1; fi
  done
fi
exec "$(dirname "$0")/sage-adb" "$@"
EOF
  cat >"$APP/gradlew" <<'EOF'
#!/usr/bin/env bash
# chipbox's gradlew stub: answers `:testing:perfbench:run snapshot` (writes --out, or fails with
# $STUB_SNAPSHOT_RC), and adds the cache probe's TSV beside each result; the rest is SAGE's stub.
snapshot=0
for a in "$@"; do
  case "$a" in --args=snapshot*) snapshot=1; cliargs="${a#--args=}" ;; esac
done
if [ "$snapshot" = 1 ]; then
  echo "gradlew $*" >>"$STUB_DIR/gradle.log"
  [ "${STUB_SNAPSHOT_RC:-0}" = 0 ] || exit "$STUB_SNAPSHOT_RC"
  out="${cliargs##*--out }"
  mkdir -p "$(dirname "$out")"
  echo '{"games":[]}' >"$out"
  exit 0
fi
"$(dirname "$0")/sage-gradlew" "$@"
rc=$?
if [ "${STUB_AXIS:-}" = cache ]; then
  find "$STUB_ADDITIONAL_OUT" -name results-cache.json -type f 2>/dev/null | while IFS= read -r f; do
    printf 'scenario\tpath\nsustained-core\tGame/a.mini2sf\n' >"$(dirname "$f")/cache-device.tsv"
  done
fi
exit "$rc"
EOF
  chmod +x "$CASE_DIR/bin/adb" "$CASE_DIR/bin/sage-adb" "$APP/gradlew" "$APP/sage-gradlew"
}

# add_device <serial> <model> <abi>
add_device() {
  mkdir -p "$STUB_DIR/dev/$1"
  printf '%s' "$2" >"$STUB_DIR/dev/$1/model"
  printf '%s' "$3" >"$STUB_DIR/dev/$1/abi"
  printf '%s' "HW-$1" >"$STUB_DIR/dev/$1/serialno"
  echo "$1" >>"$STUB_DIR/devices"
}

# run_axis <axis> <args…>: runs scripts/benchmark/device-<axis>.sh; sets RC and OUT (stdout+stderr).
run_axis() {
  local axis="$1"
  shift
  : >"$STUB_DIR/adb.log"
  : >"$STUB_DIR/gradle.log"
  OUT="$(cd "$CASE_DIR" && PATH="$CASE_DIR/bin:$PATH" /bin/bash "$APP/scripts/benchmark/device-$axis.sh" "$@" 2>&1 </dev/null)"
  RC=$?
  ADB_LOG="$(cat "$STUB_DIR/adb.log")"
  GRADLE_LOG="$(cat "$STUB_DIR/gradle.log")"
}

count() { printf '%s\n' "$1" | grep -c -- "$2"; }

# ---- the wrapper shape sagefarm reads ----------------------------------------
# sagefarm tells SAGE's harness from chipbox's earlier one by the wrapper's literal `source` line
# (HarnessForms.kt's SOURCES_SAGE_SCRIPT), and resolves ADDITIONAL_OUT from the wrapper, falling back
# to the same default device-common.sh uses when the wrapper omits it.
FARM_SOURCE='^[[:space:]]*(source|\.)[[:space:]]+["'"'"']?[^[:space:]]*sage/testing/perfbench/scripts/device-common\.sh'
for axis in audio ui startup cache; do
  w="$REPO/scripts/benchmark/device-$axis.sh"
  assert_eq "$axis wrapper sources SAGE's engine by a line sagefarm recognises" 1 \
    "$(grep -cE "$FARM_SOURCE" "$w")"
  assert_eq "$axis wrapper leaves ADDITIONAL_OUT to SAGE's default" 0 \
    "$(grep -c 'ADDITIONAL_OUT' "$w")"
  assert_eq "$axis wrapper sets no Baseline variable" 0 "$(grep -c 'BASELINE' "$w")"
done

# ---- the corpus argument ----------------------------------------------------
new_case usage
add_device S1 "Pixel 7" arm64-v8a
run_axis ui
assert_eq "no corpus: exit" 2 "$RC"
assert_contains "no corpus: message" "$OUT" "a corpus dir is required: scripts/benchmark/device-ui.sh <corpus-dir>"
assert_eq "no corpus: no adb" "" "$ADB_LOG"
assert_eq "no corpus: no gradle" "" "$GRADLE_LOG"

run_axis ui "$CASE_DIR/missing"
assert_eq "missing corpus: exit" 1 "$RC"
assert_contains "missing corpus: message" "$OUT" "corpus is not a directory"
assert_eq "missing corpus: no gradle" "" "$GRADLE_LOG"

run_axis ui "$CORPUS" "$CORPUS"
assert_eq "two corpora: exit" 2 "$RC"
assert_contains "two corpora: message" "$OUT" "unexpected argument"

run_axis audio --help
assert_eq "help: exit" 0 "$RC"
assert_contains "help: corpus usage" "$OUT" "scripts/benchmark/device-audio.sh <corpus-dir> [options]"
assert_contains "help: SAGE options" "$OUT" "--scenario <id>"
assert_not_contains "help: no Baseline options" "$OUT" "--record"
assert_eq "help: no adb" "" "$ADB_LOG"

# ---- a first run: scan once, stage every device, measure --------------------
new_case first_run
add_device S1 "Pixel 7" arm64-v8a
add_device S2 "Pixel 6a" arm64-v8a
export STUB_RESULT_SERIALS="S1 S2"
run_axis ui "$CORPUS"
assert_eq "first run: exit" 0 "$RC"
assert_eq "first run: one scan for two devices" 1 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_contains "first run: scan of the absolute corpus" "$GRADLE_LOG" \
  ":testing:perfbench:run --args=snapshot --dir $CORPUS --out $APP/build/perfbench-device/ui/library-snapshot.json"
SNAP="$APP/build/perfbench-device/ui/library-snapshot.json"
for s in S1 S2; do
  assert_contains "first run: $s corpus cleared" "$ADB_LOG" "adb -s $s shell rm -rf /sdcard/Music/chipbox-test/corpus"
  assert_contains "first run: $s snapshot pushed" "$ADB_LOG" "adb -s $s push $SNAP /sdcard/Music/chipbox-test/"
  assert_contains "first run: $s corpus pushed" "$ADB_LOG" "adb -s $s push $CORPUS/. /sdcard/Music/chipbox-test/corpus/"
  assert_contains "first run: $s storage granted" "$ADB_LOG" \
    "adb -s $s shell appops set net.sigmabeta.chipbox.benchmark MANAGE_EXTERNAL_STORAGE allow"
done
assert_contains "first run: test class" "$GRADLE_LOG" \
  "-Pandroid.testInstrumentationRunnerArguments.class=net.sigmabeta.chipbox.benchmark.UiScrollBenchmark"
assert_contains "first run: benchmark task" "$GRADLE_LOG" ":benchmark:connectedBenchmarkAndroidTest"
assert_not_contains "first run: no SAGE CLI call" "$GRADLE_LOG" ":sage:testing:perfbench:run"
assert_file "first run: result" "$APP/build/perfbench-device/ui/current/Pixel_7-arm64-v8a/results-ui.json"
assert_file "first run: second result" "$APP/build/perfbench-device/ui/current/Pixel_6a-arm64-v8a/results-ui.json"
assert_eq "first run: one measured line per device" 2 \
  "$(printf '%s\n' "$OUT" | grep -c -E '^[[:space:]]*(Pixel_7|Pixel_6a)-arm64-v8a[[:space:]]+measured[[:space:]]*$')"
assert_no_file "first run: no Baseline directory" "$APP/build/perfbench-baseline"
assert_no_file "first run: no diff document" "$APP/build/perfbench-device/ui/current/Pixel_7-arm64-v8a/diff-ui.json"

# The next run scans again (a snapshot left by an earlier run is never reused) and passes options on.
run_axis ui "$CORPUS" --iterations 3
assert_eq "second run: exit" 0 "$RC"
assert_eq "second run: rescanned" 1 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_contains "second run: iterations passed on" "$GRADLE_LOG" \
  "-Pandroid.testInstrumentationRunnerArguments.net.sigmabeta.sage.perfbench.iterations=3"

# SAGE's options for the removed comparison are unknown now: refused before anything runs.
for opt in --record --threshold; do
  run_axis ui "$CORPUS" "$opt"
  assert_eq "$opt: exit" 2 "$RC"
  assert_contains "$opt: SAGE's refusal" "$OUT" "unknown option: $opt"
  assert_not_contains "$opt: nothing measured" "$GRADLE_LOG" "connectedBenchmarkAndroidTest"
done

run_axis ui "--corpus=$CORPUS" --scenario ui.home_scroll
assert_eq "scenario: exit" 0 "$RC"
assert_contains "scenario: --corpus= form scans the corpus" "$GRADLE_LOG" "snapshot --dir $CORPUS --out"
assert_contains "scenario: passed on" "$GRADLE_LOG" \
  "-Pandroid.testInstrumentationRunnerArguments.net.sigmabeta.sage.perfbench.scenario=ui.home_scroll"
assert_contains "scenario: staged in the scenario dir" "$ADB_LOG" \
  "push $APP/build/perfbench-device/ui/scenario-ui.home_scroll/library-snapshot.json"

# ---- a failed scan stages nothing and measures nothing ----------------------
new_case scan_fails
add_device S1 "Pixel 7" arm64-v8a
add_device S2 "Pixel 6a" arm64-v8a
export STUB_RESULT_SERIALS="S1 S2" STUB_SNAPSHOT_RC=1
run_axis startup "$CORPUS"
assert_eq "scan fails: exit" 1 "$RC"
assert_eq "scan fails: scanned once" 1 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_not_contains "scan fails: nothing measured" "$GRADLE_LOG" "connectedBenchmarkAndroidTest"
assert_not_contains "scan fails: nothing pushed" "$ADB_LOG" " push "
assert_contains "scan fails: reason" "$OUT" "snapshot generation failed"

# ---- one phone's failed push is that phone's problem -------------------------
new_case push_fails
add_device S1 "Pixel 7" arm64-v8a
add_device S2 "Pixel 6a" arm64-v8a
export STUB_RESULT_SERIALS="S1 S2" STUB_PUSH_FAIL="S2" STUB_AXIS=audio
run_axis audio "$CORPUS"
assert_eq "push fails: exit" 1 "$RC"
assert_contains "push fails: named" "$OUT" "Pixel_6a-arm64-v8a: could not stage the corpus (S2)"
assert_file "push fails: the other device measured" "$APP/build/perfbench-device/audio/current/Pixel_7-arm64-v8a/results-audio.json"
assert_no_file "push fails: its document dropped" "$APP/build/perfbench-device/audio/current/Pixel_6a-arm64-v8a"

# ---- the cache probe's TSV lands beside its result ---------------------------
new_case cache
add_device S1 "Pixel 7" arm64-v8a
export STUB_RESULT_SERIALS="S1" STUB_AXIS=cache
run_axis cache "$CORPUS"
assert_eq "cache: exit" 0 "$RC"
assert_file "cache: result" "$APP/build/perfbench-device/cache/current/Pixel_7-arm64-v8a/results-cache.json"
assert_file "cache: tsv" "$APP/build/perfbench-device/cache/current/Pixel_7-arm64-v8a/cache-device.tsv"
assert_contains "cache: sustained rows shown" "$OUT" "sustained-core"
assert_contains "cache: test class" "$GRADLE_LOG" "class=net.sigmabeta.chipbox.benchmark.DeviceCacheBenchmark"

run_axis cache
assert_eq "cache without corpus: exit" 2 "$RC"

echo "benchmark-scripts-test: $PASSED passed, $FAILED failed"
[ "$FAILED" -eq 0 ]
