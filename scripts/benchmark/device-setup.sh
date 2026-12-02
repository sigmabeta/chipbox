#!/usr/bin/env bash
#
# device-setup.sh — chipbox's layer over SAGE's on-device benchmark engine
# (sage/testing/perfbench/scripts/device-common.sh). Sourced by the per-axis wrappers
# (device-audio.sh, -ui.sh, -startup.sh, -cache.sh), never run directly.
#
# A wrapper sets ROOT, AXIS, TEST_CLASS and SAGE's variables (BENCHMARK_TASK, ADDITIONAL_OUT,
# BASELINE_ENV_VAR, PRE_RUN_HOOK="chipbox_stage_corpus") as plain assignments, sources
# `$ROOT/sage/testing/perfbench/scripts/device-common.sh` and then this file, and calls
# `chipbox_device_main "$@"`. Keep that shape: sagefarm reads the wrapper's `source` line and its
# ADDITIONAL_OUT/BASELINE_ENV_VAR assignments to tell SAGE's harness from chipbox's earlier one.
# SAGE's engine does everything that is not chipbox's: it runs the axis's test class on every
# attached device (AGP fans out), wakes and portrait-locks each phone, skips a phone attached over two
# transports, diffs each device's result against that device's local Baseline (or records it with
# --record), and names a phone that produced no document. See sage/testing/perfbench/README.md for its
# options (--record, --record-runs, --threshold, --scenario, --iterations), exit codes and files.
#
# What chipbox adds:
#   - the corpus argument: `device-<axis>.sh <corpus-dir> [options]` (or --corpus <dir>). Every axis
#     needs it: the app seeds its library from a snapshot of it, the audio and cache axes read its
#     files, and every result is pinned to its manifest (the fixture hash).
#   - the per-device setup, as SAGE's pre-run hook: scan the corpus into a library snapshot once per
#     run (`perfbench snapshot`), then push the corpus and the snapshot to the device under
#     /sdcard/Music/chipbox-test/ (DeviceBenchmarkLayout) and grant the benchmark All Files Access.
#     A device whose push fails is named and left out of the run; the others are measured, and the
#     run exits 1. A failed scan stages no device, so nothing is measured and the run exits 1.
#
# Environment:
#   CHIPBOX_PERF_BASELINE   baseline root (default build/perfbench-baseline/device)

CHIPBOX_REMOTE_ROOT="/sdcard/Music/chipbox-test"
CHIPBOX_BENCHMARK_PACKAGE="net.sigmabeta.chipbox.benchmark"
CHIPBOX_CORPUS=""
CHIPBOX_HELP=0
CHIPBOX_MEASURED=0
CHIPBOX_ARGS=()

# The pre-run hook (see "Pre-run hook" in SAGE's device-common.sh): called once per device as
# `chipbox_stage_corpus <serial> <axis> <label> <out-dir>`, in a subshell, with stdin on /dev/null.
# The snapshot is scanned by the first call of a run and reused by the rest: the stamp beside it
# names the run ($$ is the script's own PID, also inside the hook's subshell), so a snapshot left by
# an earlier run is never reused, and a failed scan is not retried for every device.
chipbox_stage_corpus() {
  local serial="$1" label="$3" out_dir="$4"
  local snapshot="$out_dir/library-snapshot.json" stamp="$out_dir/.library-snapshot.run" state
  state="$(cat "$stamp" 2>/dev/null)"
  if [ "$state" = "failed $$" ]; then
    echo "${R}error:${Z} $label not staged: the corpus scan failed earlier in this run" >&2
    return 1
  fi
  if [ "$state" != "ok $$" ]; then
    echo "==> Scanning corpus → $snapshot"
    rm -f "$snapshot"
    if ./gradlew --console=plain :testing:perfbench:run --args="snapshot --dir $CHIPBOX_CORPUS --out $snapshot" &&
      [ -f "$snapshot" ]; then
      echo "ok $$" >"$stamp"
    else
      echo "failed $$" >"$stamp"
      echo "${R}error:${Z} snapshot generation failed" >&2
      return 1
    fi
  fi

  echo "==> Pushing corpus + snapshot to $label ($serial)"
  # Clear the corpus first: adb push merges into whatever is already there, so stale files from an
  # earlier (larger) corpus would otherwise linger and the audio axis would render them too.
  if ! { adb -s "$serial" shell rm -rf "$CHIPBOX_REMOTE_ROOT/corpus" >/dev/null 2>&1 &&
    adb -s "$serial" shell mkdir -p "$CHIPBOX_REMOTE_ROOT/corpus" >/dev/null 2>&1 &&
    adb -s "$serial" push "$snapshot" "$CHIPBOX_REMOTE_ROOT/" >/dev/null 2>&1 &&
    adb -s "$serial" push "$CHIPBOX_CORPUS/." "$CHIPBOX_REMOTE_ROOT/corpus/" >/dev/null 2>&1; }; then
    echo "${R}error:${Z} $label: could not stage the corpus ($serial)" >&2
    return 1
  fi
  # Each test grants this itself too; doing it here keeps a bare probe run able to read the corpus.
  adb -s "$serial" shell appops set "$CHIPBOX_BENCHMARK_PACKAGE" MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true
}

chipbox_print_help() {
  cat <<EOF
Usage:
  scripts/benchmark/device-$AXIS.sh <corpus-dir> [options]

<corpus-dir> (or --corpus <dir>) is required: every device gets the corpus and a library snapshot of
it under $CHIPBOX_REMOTE_ROOT/ before anything is measured, and each result is pinned to the corpus
manifest, so use a small corpus. Every other option is SAGE's:

EOF
}

# The one entry point a wrapper calls. Takes the corpus out of the arguments and hands the rest to
# SAGE's engine unchanged.
chipbox_device_main() {
  while [ $# -gt 0 ]; do
    case "$1" in
      -h | --help) CHIPBOX_HELP=1 ;;
      --corpus) [ $# -ge 2 ] || usage "--corpus needs a value"; CHIPBOX_CORPUS="$2"; shift ;;
      --corpus=*) CHIPBOX_CORPUS="${1#--corpus=}" ;;
      # SAGE's options that take a value: pass the value along, so it is never read as the corpus.
      --record-runs | --threshold | --scenario | --iterations)
        CHIPBOX_ARGS+=("$1")
        if [ $# -ge 2 ]; then CHIPBOX_ARGS+=("$2"); shift; fi
        ;;
      -*) CHIPBOX_ARGS+=("$1") ;;
      *)
        [ -z "$CHIPBOX_CORPUS" ] || usage "unexpected argument: $1 (corpus already set to $CHIPBOX_CORPUS)"
        CHIPBOX_CORPUS="$1"
        ;;
    esac
    shift
  done

  if [ "$CHIPBOX_HELP" -eq 1 ]; then
    chipbox_print_help
    benchmark_device_main --help
    return
  fi

  [ -n "$CHIPBOX_CORPUS" ] || usage "a corpus dir is required: scripts/benchmark/device-$AXIS.sh <corpus-dir>"
  [ -d "$CHIPBOX_CORPUS" ] || die "corpus is not a directory: $CHIPBOX_CORPUS"
  CHIPBOX_CORPUS="$(cd "$CHIPBOX_CORPUS" && pwd)"

  CHIPBOX_MEASURED=1
  # "${a[@]+...}": macOS bash 3.2 treats an empty array as unset under `set -u`.
  benchmark_device_main "${CHIPBOX_ARGS[@]+"${CHIPBOX_ARGS[@]}"}"
}

# Copies a per-device artifact the axis's test wrote beside its result (e.g. the cache probe's
# cache-device.tsv) into that device's current/<label>/, after the run. The label is read from the
# result next to it, the same way SAGE's engine files the result itself. Prints each copy; with
# --record, the files are from the last pass, like current/.
chipbox_collect_artifact() {
  local name="$1" f dir label
  [ "$CHIPBOX_MEASURED" -eq 1 ] && [ -d "${RUN_DIR:-}/current" ] || return 0
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    dir="$(dirname "$f")"
    [ -f "$dir/$RESULT_FILE" ] || continue
    label="$(basename "$(baseline_dir_for "$dir/$RESULT_FILE")")"
    [ -d "$RUN_DIR/current/$label" ] || continue
    cp "$f" "$RUN_DIR/current/$label/$name"
    printf '    %-24s %s\n' "$label" "$RUN_DIR/current/$label/$name"
    grep -E '^sustained-' "$f" | sed 's/^/        /'
  done <<<"$(find "$ADDITIONAL_OUT" -name "$name" -type f 2>/dev/null | sort)"
}
