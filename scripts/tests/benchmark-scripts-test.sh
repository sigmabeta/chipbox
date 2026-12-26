#!/usr/bin/env bash
#
# benchmark-scripts-test.sh — tests for scripts/benchmark/device-<axis>.sh (chipbox's corpus layer,
# device-setup.sh, over SAGE's sage/testing/perfbench/scripts/device-common.sh) without a phone or a
# build.
#
# Uses SAGE's shared script-test harness (sage/scripts/app-test) for the scratch directory, the
# throwaway HOME and the assertions, and runs the real wrappers and the real SAGE engine in a
# throwaway app root under /bin/bash (macOS's is 3.2, the oldest they must run on), against SAGE's
# stub `adb` and `gradlew` (sage/testing/perfbench/scripts/test/stubs/) wrapped by thin chipbox stubs:
# the gradlew one answers `host-bench snapshot` and writes the cache probe's TSV, the adb one can fail
# a device's push and writes the cache probe's TSV on a serial pull. All devices and serials are fake.
# SAGE's own tests cover the engine (measuring, refusals, exit codes); these cover what chipbox adds:
# the corpus argument, the plain staging hook and its one scan per run, the per-corpus prepared
# snapshot for --prepare/--serial, and the cache probe's TSV in both modes.
#
# Usage: /bin/bash scripts/tests/benchmark-scripts-test.sh   (also `./gradlew :testing:host-bench:benchmarkScriptTest`)
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

SAGE_STUBS="$APP_TEST_SAGE/testing/perfbench/scripts/test/stubs"

# make_corpus <dir>: the two-file corpus every case starts with.
make_corpus() {
  mkdir -p "$1/Game"
  echo spc >"$1/Game/a.spc"
  echo nsf >"$1/Game/b.nsf"
}

# make_second_corpus: another corpus beside the case's $CORPUS, with a file of its own.
make_second_corpus() {
  CORPUS2="$CASE_DIR/corpus2"
  make_corpus "$CORPUS2"
  echo vgm >"$CORPUS2/Game/c.vgm"
}

# new_case <name>: a fresh app root holding the real wrappers and SAGE engine, stub adb + gradlew, and
# a two-file corpus. No devices until add_device.
new_case() {
  CASE_DIR="$APP_TEST_TMP/$1"
  APP="$CASE_DIR/app"
  CORPUS="$CASE_DIR/corpus"
  export STUB_DIR="$CASE_DIR/stub"
  mkdir -p "$APP/scripts/benchmark" "$APP/sage/testing/perfbench/scripts" "$STUB_DIR/dev" "$CASE_DIR/bin"
  : >"$STUB_DIR/devices"
  : >"$STUB_DIR/adb.log"
  : >"$STUB_DIR/gradle.log"
  make_corpus "$CORPUS"
  cp "$APP_TEST_ROOT"/scripts/benchmark/*.sh "$APP/scripts/benchmark/"
  cp "$APP_TEST_SAGE/testing/perfbench/scripts/device-common.sh" "$APP/sage/testing/perfbench/scripts/"
  cp "$SAGE_STUBS/adb" "$CASE_DIR/bin/sage-adb"
  cp "$SAGE_STUBS/gradlew" "$APP/sage-gradlew"
  write_stubs
  export STUB_ADDITIONAL_OUT="$APP/device-bench/build/outputs/connected_android_test_additional_output"
  export STUB_AXIS=ui
  unset STUB_RESULT_SERIALS STUB_SNAPSHOT_RC STUB_PUSH_FAIL STUB_BENCH_RC STUB_SNAPSHOT_MUTATE STUB_EXPORT_RC
}

write_stubs() {
  cat >"$CASE_DIR/bin/adb" <<'EOF'
#!/usr/bin/env bash
# chipbox's adb stub: fails `push` for the serials in $STUB_PUSH_FAIL, writes the cache probe's TSV
# beside the pulled result of a serial cache run, otherwise SAGE's stub.
if [ "${1:-}" = "-s" ] && [ "${3:-}" = "push" ]; then
  for s in ${STUB_PUSH_FAIL:-}; do
    if [ "$s" = "$2" ]; then echo "adb $* (failed)" >>"$STUB_DIR/adb.log"; exit 1; fi
  done
fi
if [ "${1:-}" = "-s" ] && [ "${3:-}" = "pull" ] && [ "${STUB_AXIS:-}" = cache ]; then
  "$(dirname "$0")/sage-adb" "$@"
  rc=$?
  if [ "$rc" -eq 0 ]; then
    printf 'scenario\tpath\nsustained-core\tGame/a.mini2sf\n' >"$5/cache-device.tsv"
  fi
  exit "$rc"
fi
exec "$(dirname "$0")/sage-adb" "$@"
EOF
  cat >"$APP/gradlew" <<'EOF'
#!/usr/bin/env bash
# chipbox's gradlew stub: answers `:testing:host-bench:run snapshot` (writes --out, or fails with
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
  [ -z "${STUB_SNAPSHOT_MUTATE:-}" ] || printf 'changed during scan\n' >>"$STUB_SNAPSHOT_MUTATE"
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

# prepared_dir <corpus>: the per-corpus folder under build/perfbench-device/corpora/ (keyed by the
# SHA-256 of the absolute corpus path, as device-setup.sh computes it).
prepared_dir() {
  local hash
  if command -v sha256sum >/dev/null 2>&1; then
    hash="$(printf '%s' "$1" | sha256sum | awk '{print $1}')"
  else
    hash="$(printf '%s' "$1" | shasum -a 256 | awk '{print $1}')"
  fi
  printf '%s/build/perfbench-device/corpora/%s' "$APP" "$hash"
}

# dir_files <dir>: the files directly or indirectly below dir, relative and sorted, on one line.
dir_files() { (cd "$1" && find . -type f | sed 's#^\./##' | LC_ALL=C sort | tr '\n' ' ' | sed 's/ $//'); }

# axis_shared_entries <axis>: entries in build/perfbench-device/<axis>/ outside devices/<serial>/, on one line.
axis_shared_entries() {
  local d="$APP/build/perfbench-device/$1"
  [ -d "$d" ] || return 0
  (
    cd "$d" || exit 1
    find . -mindepth 1 -maxdepth 1 ! -name devices -print
    if [ -d devices ]; then find devices -mindepth 1 -maxdepth 1 ! -type d -print; fi
  ) | LC_ALL=C sort | tr '\n' ' ' | sed 's/ $//'
}

# ---- the wrapper shape sagefarm reads ----------------------------------------
# sagefarm tells SAGE's harness from chipbox's earlier one by the wrapper's literal `source` line
# (the farm runner's source-line pattern), and resolves ADDITIONAL_OUT from the wrapper's plain
# assignment. SAGE's defaults name a `:benchmark` module, so every wrapper names chipbox's
# `:device-bench` task and output folder itself.
FARM_SOURCE='^[[:space:]]*(source|\.)[[:space:]]+["'"'"']?[^[:space:]]*sage/testing/perfbench/scripts/device-common\.sh'
for axis in audio ui startup cache; do
  w="$APP_TEST_ROOT/scripts/benchmark/device-$axis.sh"
  assert_eq "$axis wrapper sources SAGE's engine by a line sagefarm recognises" 1 \
    "$(grep -cE "$FARM_SOURCE" "$w")"
  assert_eq "$axis wrapper names the device-bench output folder" 1 \
    "$(grep -cxF 'ADDITIONAL_OUT="device-bench/build/outputs/connected_android_test_additional_output"' "$w")"
  assert_eq "$axis wrapper names the device-bench task" 1 \
    "$(grep -cxF 'BENCHMARK_TASK=":device-bench:connectedBenchmarkAndroidTest"' "$w")"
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
  ":testing:host-bench:run --args=snapshot --dir $CORPUS --out $APP/build/perfbench-device/ui/library-snapshot.json"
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
assert_contains "first run: benchmark task" "$GRADLE_LOG" ":device-bench:connectedBenchmarkAndroidTest"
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

# ---- --prepare: SAGE builds the bundle, then the corpus is scanned into its own folder ----------
new_case prepare
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "prepare: exit" 0 "$RC"
assert_eq "prepare: scans the corpus once" 1 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_contains "prepare: builds SAGE's device bundle" "$GRADLE_LOG" \
  ":device-bench:exportBenchmarkDeviceBundle --into $APP/build/perfbench-device/bundle"
assert_eq "prepare: touches no phone" "" "$ADB_LOG"
assert_eq "prepare: leaves the bundle's own files alone" \
  "app-arm64-v8a.apk app-universal.apk app-x86_64.apk bundle.json test.apk" \
  "$(dir_files "$APP/build/perfbench-device/bundle")"
assert_contains "prepare: leaves the bundle description alone" \
  "$(cat "$APP/build/perfbench-device/bundle/bundle.json")" '"appPackage": "com.example.app"'
PD="$(prepared_dir "$CORPUS")"
assert_file "prepare: snapshot in the corpus's own folder" "$PD/library-snapshot.json"
assert_contains "prepare: snapshot is outside the bundle" "$PD/library-snapshot.json" "/perfbench-device/corpora/"
assert_no_file "prepare: no snapshot inside the bundle" "$APP/build/perfbench-device/bundle/library-snapshot.json"
assert_file "prepare: records the corpus" "$PD/corpus-info.txt"
assert_contains "prepare: record has its absolute path" "$(cat "$PD/corpus-info.txt")" "corpus=$CORPUS"
assert_contains "prepare: record has its manifest fixture hash" "$(cat "$PD/corpus-info.txt")" "fixture_hash="

new_case prepare_needs_corpus
run_axis ui --prepare
assert_eq "prepare without corpus: exit" 2 "$RC"
assert_contains "prepare without corpus: message" "$OUT" "a corpus dir is required"
assert_eq "prepare without corpus: no gradle" "" "$GRADLE_LOG"

# ---- two corpora prepared side by side; overlapping --serial runs push their own snapshot ------
new_case per_device
add_device S1 "Pixel 7" arm64-v8a
add_device S2 "Pixel 6a" arm64-v8a
make_second_corpus
run_axis ui "$CORPUS" --prepare
assert_eq "per-device: prepare corpus A exit" 0 "$RC"
run_axis audio "$CORPUS2" --prepare
assert_eq "per-device: prepare corpus B exit" 0 "$RC"
PA="$(prepared_dir "$CORPUS")"
PB="$(prepared_dir "$CORPUS2")"
assert_ne "two corpora get separate folders" "$PA" "$PB"
assert_file "corpus A snapshot" "$PA/library-snapshot.json"
assert_file "corpus B snapshot" "$PB/library-snapshot.json"
assert_contains "corpus A record" "$(cat "$PA/corpus-info.txt")" "corpus=$CORPUS"
assert_contains "corpus B record" "$(cat "$PB/corpus-info.txt")" "corpus=$CORPUS2"

PA_SNAP_BEFORE="$(cat "$PA/library-snapshot.json")"
PA_INFO_BEFORE="$(cat "$PA/corpus-info.txt")"
PB_SNAP_BEFORE="$(cat "$PB/library-snapshot.json")"
PB_INFO_BEFORE="$(cat "$PB/corpus-info.txt")"
: >"$STUB_DIR/adb.log"
: >"$STUB_DIR/gradle.log"
echo 0.2 >"$STUB_DIR/dev/S1/delay"
echo 0.2 >"$STUB_DIR/dev/S2/delay"
( cd "$CASE_DIR" && STUB_AXIS=ui PATH="$CASE_DIR/bin:$PATH" /bin/bash "$APP/scripts/benchmark/device-ui.sh" \
  "$CORPUS" --serial S1 >"$CASE_DIR/serial1.out" 2>&1 </dev/null ) &
p1=$!
( cd "$CASE_DIR" && STUB_AXIS=audio PATH="$CASE_DIR/bin:$PATH" /bin/bash "$APP/scripts/benchmark/device-audio.sh" \
  "$CORPUS2" --serial S2 >"$CASE_DIR/serial2.out" 2>&1 </dev/null ) &
p2=$!
rc1=0; wait "$p1" || rc1=$?
rc2=0; wait "$p2" || rc2=$?
OUT1="$(cat "$CASE_DIR/serial1.out")"
OUT2="$(cat "$CASE_DIR/serial2.out")"
ADB_LOG="$(cat "$STUB_DIR/adb.log")"
GRADLE_LOG="$(cat "$STUB_DIR/gradle.log")"
assert_eq "overlapping serial: S1 exit" 0 "$rc1"
assert_eq "overlapping serial: S2 exit" 0 "$rc2"
assert_eq "overlapping serial: no Gradle at all" "" "$GRADLE_LOG"
assert_contains "overlapping serial: S1 pushes corpus A's snapshot" "$ADB_LOG" \
  "adb -s S1 push $PA/library-snapshot.json /sdcard/Music/chipbox-test/"
assert_contains "overlapping serial: S2 pushes corpus B's snapshot" "$ADB_LOG" \
  "adb -s S2 push $PB/library-snapshot.json /sdcard/Music/chipbox-test/"
assert_contains "overlapping serial: S1 pushes corpus A" "$ADB_LOG" \
  "adb -s S1 push $CORPUS/. /sdcard/Music/chipbox-test/corpus/"
assert_contains "overlapping serial: S2 pushes corpus B" "$ADB_LOG" \
  "adb -s S2 push $CORPUS2/. /sdcard/Music/chipbox-test/corpus/"
assert_not_contains "overlapping serial: S1 never pushes B's snapshot" "$ADB_LOG" "adb -s S1 push $PB/"
assert_not_contains "overlapping serial: S2 never pushes A's snapshot" "$ADB_LOG" "adb -s S2 push $PA/"
assert_file "overlapping serial: S1 result" "$APP/build/perfbench-device/ui/devices/S1/results-ui.json"
assert_file "overlapping serial: S2 result" "$APP/build/perfbench-device/audio/devices/S2/results-audio.json"
assert_contains "overlapping serial: S1 measured line" "$OUT1" "measured the ui axis on 1 device(s)"
assert_contains "overlapping serial: S2 measured line" "$OUT2" "measured the audio axis on 1 device(s)"
assert_eq "overlapping serial: no shared file added to corpus A's folder" \
  "corpus-info.txt library-snapshot.json" "$(dir_files "$PA")"
assert_eq "overlapping serial: no shared file added to corpus B's folder" \
  "corpus-info.txt library-snapshot.json" "$(dir_files "$PB")"
assert_eq "overlapping serial: corpus A's snapshot contents unchanged" "$PA_SNAP_BEFORE" \
  "$(cat "$PA/library-snapshot.json")"
assert_eq "overlapping serial: corpus A's record unchanged" "$PA_INFO_BEFORE" "$(cat "$PA/corpus-info.txt")"
assert_eq "overlapping serial: corpus B's snapshot contents unchanged" "$PB_SNAP_BEFORE" \
  "$(cat "$PB/library-snapshot.json")"
assert_eq "overlapping serial: corpus B's record unchanged" "$PB_INFO_BEFORE" "$(cat "$PB/corpus-info.txt")"
assert_eq "overlapping serial: no shared file in ui's axis folder" "" "$(axis_shared_entries ui)"
assert_eq "overlapping serial: no shared file in audio's axis folder" "" "$(axis_shared_entries audio)"

# ---- --serial X as two words: the serial is never read as the corpus --------------------------
new_case serial_two_words
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "serial two words: prepare exit" 0 "$RC"
run_axis ui --serial S1 "$CORPUS"
assert_eq "serial two words: serial before corpus exit" 0 "$RC"
assert_file "serial two words: result" "$APP/build/perfbench-device/ui/devices/S1/results-ui.json"
assert_contains "serial two words: adb targets the serial" "$ADB_LOG" "adb -s S1 shell"
assert_contains "serial two words: corpus staged" "$ADB_LOG" \
  "adb -s S1 push $CORPUS/. /sdcard/Music/chipbox-test/corpus/"
run_axis ui --serial=S1 "$CORPUS"
assert_eq "serial= form: exit" 0 "$RC"
assert_eq "serial= form: no Gradle" "" "$GRADLE_LOG"
assert_contains "serial= form: pushes the prepared snapshot" "$ADB_LOG" \
  "adb -s S1 push $(prepared_dir "$CORPUS")/library-snapshot.json /sdcard/Music/chipbox-test/"
run_axis ui --serial "$CORPUS"
assert_eq "serial value is not a corpus: exit" 2 "$RC"
assert_contains "serial value is not a corpus: message" "$OUT" "a corpus dir is required"

# ---- --serial without a prepared snapshot fails, naming --prepare ----------------------------
new_case missing_snapshot
add_device S1 "Pixel 7" arm64-v8a
make_second_corpus
run_axis ui "$CORPUS" --prepare
assert_eq "missing snapshot: prepare exit" 0 "$RC"
run_axis ui "$CORPUS2" --serial S1
assert_eq "missing snapshot: unprepared corpus exit" 1 "$RC"
assert_contains "missing snapshot: names --prepare" "$OUT" "--prepare"
assert_contains "missing snapshot: names a working command" "$OUT" \
  "scripts/benchmark/device-ui.sh $CORPUS2 --prepare"
assert_contains "missing snapshot: no prepared snapshot" "$OUT" "no prepared snapshot"
assert_eq "missing snapshot: no gradle" "" "$GRADLE_LOG"
assert_not_contains "missing snapshot: nothing pushed" "$ADB_LOG" " push "
assert_no_file "missing snapshot: no result" "$APP/build/perfbench-device/ui/devices/S1/results-ui.json"
rm "$(prepared_dir "$CORPUS")/library-snapshot.json"
run_axis ui "$CORPUS" --serial S1
assert_eq "removed snapshot: exit" 1 "$RC"
assert_contains "removed snapshot: names --prepare" "$OUT" "--prepare"
assert_contains "removed snapshot: names a working command" "$OUT" \
  "scripts/benchmark/device-ui.sh $CORPUS --prepare"
assert_eq "removed snapshot: no gradle" "" "$GRADLE_LOG"
assert_not_contains "removed snapshot: nothing pushed" "$ADB_LOG" " push "

# ---- --serial with a corpus changed since --prepare fails, naming --prepare -------------------
new_case changed_corpus
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "changed corpus: prepare exit" 0 "$RC"
PD="$(prepared_dir "$CORPUS")"
printf 'xyz\n' >"$CORPUS/Game/a.spc"
run_axis ui "$CORPUS" --serial S1
assert_eq "changed corpus: exit" 1 "$RC"
assert_contains "changed corpus: names the change" "$OUT" "the corpus manifest changed since --prepare"
assert_contains "changed corpus: names a working command" "$OUT" \
  "scripts/benchmark/device-ui.sh $CORPUS --prepare"
assert_eq "changed corpus: no gradle" "" "$GRADLE_LOG"
assert_not_contains "changed corpus: nothing pushed" "$ADB_LOG" " push "
assert_file "changed corpus: prepared snapshot kept" "$PD/library-snapshot.json"
assert_no_file "changed corpus: no result" "$APP/build/perfbench-device/ui/devices/S1/results-ui.json"

# ---- a failed --prepare scan removes the old snapshot and exits 1 with a clear line -----------
new_case prepare_scan_fails
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "prepare scan fails: first prepare exit" 0 "$RC"
PD="$(prepared_dir "$CORPUS")"
assert_file "prepare scan fails: first snapshot" "$PD/library-snapshot.json"
export STUB_SNAPSHOT_RC=1
run_axis ui "$CORPUS" --prepare
assert_eq "prepare scan fails: exit" 1 "$RC"
assert_contains "prepare scan fails: clear line" "$OUT" "snapshot generation failed"
assert_eq "prepare scan fails: scanned once" 1 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_no_file "prepare scan fails: old snapshot removed" "$PD/library-snapshot.json"
assert_no_file "prepare scan fails: old corpus record removed" "$PD/corpus-info.txt"
assert_eq "prepare scan fails: no temp files left" "" "$(find "$PD" -mindepth 1 2>/dev/null | head -1)"
unset STUB_SNAPSHOT_RC
run_axis ui "$CORPUS" --serial S1
assert_eq "prepare scan fails: serial after failure exit" 1 "$RC"
assert_contains "prepare scan fails: serial names --prepare" "$OUT" "--prepare"
assert_eq "prepare scan fails: serial runs no gradle" "" "$GRADLE_LOG"
assert_not_contains "prepare scan fails: serial pushes nothing" "$ADB_LOG" " push "

# ---- the cache probe's TSV in a --serial run reads only that phone's folder --------------------
new_case cache_serial
add_device S1 "Pixel 7" arm64-v8a
export STUB_AXIS=cache
STALE="$APP/device-bench/build/outputs/connected_android_test_additional_output/connected/Pixel 6a - 13"
mkdir -p "$STALE"
printf 'scenario\tpath\nstale-row\tGame/stale.spc\n' >"$STALE/cache-device.tsv"
printf '{"machine":{"model":"Pixel 6a","abi":"arm64-v8a"},"axes":{}}\n' >"$STALE/results-cache.json"
run_axis cache "$CORPUS" --prepare
assert_eq "cache serial: prepare exit" 0 "$RC"
run_axis cache "$CORPUS" --serial S1
assert_eq "cache serial: exit" 0 "$RC"
CD="$APP/build/perfbench-device/cache/devices/S1"
assert_file "cache serial: result" "$CD/results-cache.json"
assert_file "cache serial: tsv beside the result" "$CD/cache-device.tsv"
assert_contains "cache serial: sustained rows shown" "$OUT" "sustained-core"
assert_not_contains "cache serial: ignores the shared additional output" "$OUT" "stale-row"
assert_not_contains "cache serial: not read from shared output" "$(cat "$CD/cache-device.tsv" 2>/dev/null)" "stale-row"
assert_eq "cache serial: no gradle" "" "$GRADLE_LOG"

# ---- the shell fixture hash matches the literal also asserted by the Kotlin test ----------------
new_case fixture_hash_literal
LITERAL="$CASE_DIR/hash-corpus"
mkdir -p "$LITERAL/Game"
printf 'hidden' >"$LITERAL/.hidden.spc"
printf 'Z' >"$LITERAL/Game/Z.spc"
printf 'a' >"$LITERAL/Game/a.spc"
printf 'space' >"$LITERAL/Game/with space.spc"
nonascii="$(printf '\303\270')"
printf 'nonascii' >"$LITERAL/Game/$nonascii.spc"
run_axis ui "$LITERAL" --prepare
assert_eq "fixture hash literal: prepare exit" 0 "$RC"
assert_contains "fixture hash literal: matches the Kotlin literal" \
  "$(cat "$(prepared_dir "$LITERAL")/corpus-info.txt")" \
  "fixture_hash=e2bae6352257f39b853385689db3c3baa2b778b8bd69d9c550cc44769dea11ec"

# ---- a corpus edited during the snapshot scan is refused, with the temp snapshot removed ------
new_case prepare_scan_mutates
add_device S1 "Pixel 7" arm64-v8a
export STUB_SNAPSHOT_MUTATE="$CORPUS/Game/a.spc"
run_axis ui "$CORPUS" --prepare
assert_eq "scan mutates corpus: exit" 1 "$RC"
assert_contains "scan mutates corpus: clear line" "$OUT" "the corpus changed during the scan"
PD="$(prepared_dir "$CORPUS")"
assert_no_file "scan mutates corpus: no snapshot" "$PD/library-snapshot.json"
assert_no_file "scan mutates corpus: no record" "$PD/corpus-info.txt"
assert_eq "scan mutates corpus: no temp files left" "" "$(find "$PD" -mindepth 1 2>/dev/null | head -1)"
unset STUB_SNAPSHOT_MUTATE

# ---- --prepare removes this corpus's old state before building, even if the bundle fails ------
new_case prepare_bundle_fails_clears
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "failed bundle: first prepare exit" 0 "$RC"
PD="$(prepared_dir "$CORPUS")"
printf 'leftover' >"$PD/library-snapshot.tmp.999"
printf 'leftover' >"$PD/corpus-info.tmp.999"
export STUB_EXPORT_RC=1
run_axis ui "$CORPUS" --prepare
assert_eq "failed bundle: exit" 1 "$RC"
assert_eq "failed bundle: no snapshot scan" 0 "$(count "$GRADLE_LOG" "snapshot --dir")"
assert_no_file "failed bundle: old snapshot removed" "$PD/library-snapshot.json"
assert_no_file "failed bundle: old record removed" "$PD/corpus-info.txt"
assert_eq "failed bundle: leftover temps removed" "" "$(find "$PD" -mindepth 1 2>/dev/null | head -1)"
unset STUB_EXPORT_RC

# ---- a stale cache TSV from an earlier --serial run does not survive a failed next run --------
new_case cache_serial_stale
add_device S1 "Pixel 7" arm64-v8a
export STUB_AXIS=cache
run_axis cache "$CORPUS" --prepare
assert_eq "cache stale tsv: prepare exit" 0 "$RC"
run_axis cache "$CORPUS" --serial S1
assert_eq "cache stale tsv: first serial exit" 0 "$RC"
CD="$APP/build/perfbench-device/cache/devices/S1"
assert_file "cache stale tsv: first result" "$CD/results-cache.json"
assert_file "cache stale tsv: first tsv" "$CD/cache-device.tsv"
touch "$STUB_DIR/dev/S1/no_document"
run_axis cache "$CORPUS" --serial S1
assert_eq "cache stale tsv: second serial exit" 1 "$RC"
assert_no_file "cache stale tsv: no result kept" "$CD/results-cache.json"
assert_no_file "cache stale tsv: old tsv removed before the hook fails" "$CD/cache-device.tsv"
rm -f "$STUB_DIR/dev/S1/no_document"

# ---- the fixture hash follows symlinks, refuses newline names and unreadable files ------------
new_case hash_symlinks
add_device S1 "Pixel 7" arm64-v8a
rm -rf "$CORPUS/Game"
mkdir -p "$CORPUS/Game" "$CASE_DIR/linked"
printf 'one' >"$CASE_DIR/hash-target.spc"
printf 'two' >"$CASE_DIR/linked/track.spc"
ln -s "$CASE_DIR/hash-target.spc" "$CORPUS/Game/linked-file.spc"
ln -s "$CASE_DIR/linked" "$CORPUS/LinkedDir"
run_axis ui "$CORPUS" --prepare
assert_eq "symlink hash: prepare exit" 0 "$RC"
printf 'changed' >"$CASE_DIR/hash-target.spc"
printf 'changed' >"$CASE_DIR/linked/track.spc"
run_axis ui "$CORPUS" --serial S1
assert_eq "symlink hash: changed link target refused" 1 "$RC"
assert_contains "symlink hash: names the change" "$OUT" "changed since --prepare"

new_case hash_newline_name
add_device S1 "Pixel 7" arm64-v8a
bad_name="$(printf 'line\nbreak')"
printf 'x' >"$CORPUS/Game/$bad_name.spc"
run_axis ui "$CORPUS" --prepare
assert_eq "newline file name: exit" 1 "$RC"
assert_contains "newline file name: clear line" "$OUT" "newline"
PD="$(prepared_dir "$CORPUS")"
assert_no_file "newline file name: no snapshot" "$PD/library-snapshot.json"
assert_no_file "newline file name: no record" "$PD/corpus-info.txt"
assert_eq "newline file name: no snapshot scan" 0 "$(count "$GRADLE_LOG" "snapshot --dir")"

if [ "$(id -u)" -ne 0 ]; then
  new_case hash_unreadable
  add_device S1 "Pixel 7" arm64-v8a
  printf 'secret' >"$CORPUS/Game/locked.spc"
  chmod 000 "$CORPUS/Game/locked.spc"
  run_axis ui "$CORPUS" --prepare
  chmod 644 "$CORPUS/Game/locked.spc"
  assert_eq "unreadable file: exit" 1 "$RC"
  assert_contains "unreadable file: clear line" "$OUT" "cannot hash corpus"
  PD="$(prepared_dir "$CORPUS")"
  assert_no_file "unreadable file: no snapshot" "$PD/library-snapshot.json"
  assert_no_file "unreadable file: no record" "$PD/corpus-info.txt"
fi

# ---- a --serial startup run ------------------------------------------------------------------
new_case serial_startup
add_device S1 "Pixel 7" arm64-v8a
export STUB_AXIS=startup
run_axis startup "$CORPUS" --prepare
assert_eq "startup serial: prepare exit" 0 "$RC"
run_axis startup "$CORPUS" --serial S1
assert_eq "startup serial: exit" 0 "$RC"
assert_file "startup serial: result" "$APP/build/perfbench-device/startup/devices/S1/results-startup.json"
assert_contains "startup serial: test class" "$ADB_LOG" "LibraryStartupBenchmark"
assert_eq "startup serial: no gradle" "" "$GRADLE_LOG"

# ---- a file added, removed or renamed after --prepare is refused ------------------------------
new_case manifest_edits
add_device S1 "Pixel 7" arm64-v8a
run_axis ui "$CORPUS" --prepare
assert_eq "manifest edits: prepare exit" 0 "$RC"
printf 'vgm' >"$CORPUS/Game/added.vgm"
run_axis ui "$CORPUS" --serial S1
assert_eq "manifest edits: added file exit" 1 "$RC"
assert_contains "manifest edits: added file named" "$OUT" "changed since --prepare"
assert_eq "manifest edits: added file no gradle" "" "$GRADLE_LOG"
assert_not_contains "manifest edits: added file nothing pushed" "$ADB_LOG" " push "
rm -f "$CORPUS/Game/added.vgm"
rm -f "$CORPUS/Game/b.nsf"
run_axis ui "$CORPUS" --serial S1
assert_eq "manifest edits: removed file exit" 1 "$RC"
assert_contains "manifest edits: removed file named" "$OUT" "changed since --prepare"
assert_eq "manifest edits: removed file no gradle" "" "$GRADLE_LOG"
assert_not_contains "manifest edits: removed file nothing pushed" "$ADB_LOG" " push "
printf 'nsf' >"$CORPUS/Game/b.nsf"
mv "$CORPUS/Game/a.spc" "$CORPUS/Game/renamed.spc"
run_axis ui "$CORPUS" --serial S1
assert_eq "manifest edits: renamed file exit" 1 "$RC"
assert_contains "manifest edits: renamed file named" "$OUT" "changed since --prepare"
assert_eq "manifest edits: renamed file no gradle" "" "$GRADLE_LOG"
assert_not_contains "manifest edits: renamed file nothing pushed" "$ADB_LOG" " push "

# ---- SIGTERM during the hook through chipbox's wrapper ends with that signal, collecting nothing
new_case sigterm_hook
add_device S1 "Pixel 7" arm64-v8a
export STUB_AXIS=cache
run_axis cache "$CORPUS" --prepare
assert_eq "sigterm: prepare exit" 0 "$RC"
CD="$APP/build/perfbench-device/cache/devices/S1"
mkdir -p "$CD"
printf 'stale' >"$CD/cache-device.tsv"
printf 'push\n' >"$STUB_DIR/dev/S1/hang"
: >"$STUB_DIR/adb.log"
: >"$STUB_DIR/gradle.log"
OUTFILE="$CASE_DIR/sigterm.out"
( cd "$CASE_DIR" && exec env PATH="$CASE_DIR/bin:$PATH" /bin/bash "$APP/scripts/benchmark/device-cache.sh" \
  "$CORPUS" --serial S1 >"$OUTFILE" 2>&1 </dev/null ) &
pid=$!
waited=0
while [ "$waited" -lt 100 ]; do
  if grep -q ' push ' "$STUB_DIR/adb.log" 2>/dev/null; then break; fi
  waited=$((waited + 1))
  sleep 0.1
done
kill -TERM "$pid" 2>/dev/null
sigt_rc=0; wait "$pid" || sigt_rc=$?
OUT="$(cat "$OUTFILE")"
assert_eq "sigterm: wrapper exits on SIGTERM" 143 "$sigt_rc"
assert_contains "sigterm: reports interrupted" "$OUT" "Interrupted (SIGTERM)"
assert_eq "sigterm: no gradle" "" "$(cat "$STUB_DIR/gradle.log")"
assert_no_file "sigterm: no result collected" "$CD/results-cache.json"
assert_no_file "sigterm: no cache tsv collected" "$CD/cache-device.tsv"

app_test_summary
