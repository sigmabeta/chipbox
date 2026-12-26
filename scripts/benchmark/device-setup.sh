#!/usr/bin/env bash
#
# device-setup.sh — chipbox's layer over SAGE's on-device benchmark engine
# (sage/testing/perfbench/scripts/device-common.sh). Sourced by the per-axis wrappers
# (device-audio.sh, -ui.sh, -startup.sh, -cache.sh), never run directly.
#
# A wrapper sets AXIS, TEST_CLASS and PRE_RUN_HOOK="chipbox_stage_corpus", plus BENCHMARK_TASK and
# ADDITIONAL_OUT (SAGE's defaults name a `:benchmark` module; chipbox's is `:device-bench`), sources
# `sage/testing/perfbench/scripts/device-common.sh` from its own directory (that file fills in ROOT)
# and then this file, and calls `chipbox_device_main "$@"`. Keep that shape: sagefarm reads the
# wrapper's `source` line to tell SAGE's harness from chipbox's earlier one, and reads ADDITIONAL_OUT
# from the wrapper as a plain assignment to find each device's result documents.
# SAGE's engine does everything that is not chipbox's: it runs the axis's test class on every
# attached device (AGP fans out), wakes and portrait-locks each phone, skips a phone attached over two
# transports, measures once, keeps each device's result, and names a phone that produced no document. See
# sage/testing/perfbench/README.md for its options (--prepare, --serial, --scenario, --iterations), exit
# codes and files.
#
# What chipbox adds:
#   - the corpus argument: `device-<axis>.sh <corpus-dir> [options]` (or --corpus <dir>). Every axis
#     needs it: the app seeds its library from a snapshot of it, the audio and cache axes read its
#     files, and every result is pinned to its manifest (the fixture hash).
#   - the per-device setup, as SAGE's pre-run hook: stage the corpus and its library snapshot on the
#     device under /sdcard/Music/chipbox-test/ (DeviceBenchmarkLayout) and grant the benchmark All Files
#     Access. A device whose push fails is named and left out of the run; the others are measured, and
#     the run exits 1.
#     A plain run (no --prepare/--serial) behaves as before: the hook scans the corpus once per run
#     into the axis's <out-dir>/library-snapshot.json (`host-bench snapshot`), reusing it for the rest
#     of that run, and pushes it to every device. A failed scan stages no device, so nothing is
#     measured and the run exits 1.
#   - the prepared snapshot for SAGE's one-phone-at-a-time modes. After SAGE's `--prepare` builds the
#     bundle, the corpus is scanned into a folder of its own per corpus under
#     build/perfbench-device/corpora/<sha256 of the corpus's absolute path>/: library-snapshot.json and
#     corpus-info.txt (the absolute corpus path and its manifest fixture hash). The old snapshot is
#     removed first and the new one moved into place only when the scan succeeded; a failed scan exits
#     1 with a clear error. With `--serial <serial>` the hook only pushes that corpus's prepared
#     snapshot and the corpus (no Gradle, no shared file written), and fails naming `--prepare` when
#     there is no snapshot for this corpus or its manifest changed since it was prepared.
#   - the cache probe's artifact collection: `cache-device.tsv` is copied beside each phone's result
#     document (current/<label>/ in a plain run; devices/<sanitised serial>/ in a --serial run).

CHIPBOX_REMOTE_ROOT="/sdcard/Music/chipbox-test"
CHIPBOX_BENCHMARK_PACKAGE="net.sigmabeta.chipbox.benchmark"
CHIPBOX_CORPUS=""
CHIPBOX_HELP=0
CHIPBOX_MEASURED=0
CHIPBOX_SERIAL=0
CHIPBOX_PREPARE=0
CHIPBOX_ARGS=()

# Prints the SHA-256 hex digest of stdin or a file. sha256sum is on Linux; macOS ships shasum.
chipbox_sha256_stdin() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum | awk '{print $1}'
  else
    shasum -a 256 | awk '{print $1}'
  fi
}

chipbox_sha256_file() { chipbox_sha256_stdin <"$1"; }

# The fixture hash of a host-side corpus manifest: the same text and SHA-256 as
# corpusFixtureHash(MachineClass.HOST, corpusManifest(root, files)) in :testing:bench-results
# (FIXTURE_HASH_VERSION, class=host, then path<TAB>sha256<TAB>bytes per file, sorted by path).
# The shell sorts UTF-8 bytes under LC_ALL=C, while Kotlin sorts UTF-16 code units: the order is
# identical for all names in the BMP and can differ only for characters above U+FFFF. Follows
# symlinks (find -L, as File.isFile does), and fails rather than hashing a partial corpus: a file
# name containing a newline (which the tab/newline manifest cannot represent), an unreadable file
# or an empty digest is an error, never a recorded snapshot.
chipbox_corpus_fixture_hash() {
  local root="$1" listing line sorted rel file hash size body="" digest files_newline files_nul
  listing="$(cd "$root" && find -L . -type f -print)" || {
    echo "${R}error:${Z} cannot hash corpus $root: cannot list its files" >&2
    return 1
  }
  if [ -n "$listing" ]; then
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      case "$line" in
        ./*) ;;
        *)
          echo "${R}error:${Z} cannot hash corpus $root: a file name contains a newline" >&2
          return 1
          ;;
      esac
    done <<<"$listing"
    files_newline="$(printf '%s\n' "$listing" | wc -l | tr -d ' ')"
    files_nul="$(cd "$root" && find -L . -type f -print0 | LC_ALL=C tr -cd '\000' | wc -c | tr -d ' ')" || {
      echo "${R}error:${Z} cannot hash corpus $root: cannot list its files" >&2
      return 1
    }
    if [ "$files_newline" != "$files_nul" ]; then
      echo "${R}error:${Z} cannot hash corpus $root: a file name contains a newline" >&2
      return 1
    fi
    sorted="$(printf '%s\n' "$listing" | sed 's#^\./##' | LC_ALL=C sort)" || {
      echo "${R}error:${Z} cannot hash corpus $root: cannot sort its files" >&2
      return 1
    }
  else
    sorted=""
  fi
  while IFS= read -r rel; do
    [ -n "$rel" ] || continue
    file="$root/$rel"
    if [ ! -f "$file" ]; then
      echo "${R}error:${Z} cannot hash corpus $root: missing file (a file name may contain a newline): $rel" >&2
      return 1
    fi
    if [ ! -r "$file" ]; then
      echo "${R}error:${Z} cannot hash corpus $root: cannot read file: $rel" >&2
      return 1
    fi
    hash="$(chipbox_sha256_file "$file")" || {
      echo "${R}error:${Z} cannot hash corpus $root: cannot hash file: $rel" >&2
      return 1
    }
    if [ -z "$hash" ]; then
      echo "${R}error:${Z} cannot hash corpus $root: empty digest for file: $rel" >&2
      return 1
    fi
    size="$(wc -c <"$file")" || {
      echo "${R}error:${Z} cannot hash corpus $root: cannot measure file: $rel" >&2
      return 1
    }
    size="$(printf '%s' "$size" | tr -d ' ')"
    body="$body$rel"$'\t'"$hash"$'\t'"$size"$'\n'
  done <<<"$sorted"
  digest="$(printf 'chipbox-corpus-v1\nclass=host\n%s' "$body" | chipbox_sha256_stdin)" || {
    echo "${R}error:${Z} cannot hash corpus $root: cannot compute its digest" >&2
    return 1
  }
  if [ -z "$digest" ]; then
    echo "${R}error:${Z} cannot hash corpus $root: empty digest" >&2
    return 1
  fi
  printf '%s\n' "$digest"
}

# This corpus's own prepared folder under build/perfbench-device/corpora/, keyed by the SHA-256 of
# its absolute path so several corpora can be prepared side by side.
chipbox_prepared_dir() {
  local key
  key="$(printf '%s' "$1" | chipbox_sha256_stdin)"
  if [ -z "$key" ]; then
    echo "${R}error:${Z} no SHA-256 tool found (need sha256sum or shasum)" >&2
    return 1
  fi
  printf '%s/build/perfbench-device/corpora/%s' "$ROOT" "$key"
}

# Removes this corpus's prepared snapshot, record and leftover temp files.
chipbox_clear_prepared_corpus() {
  local dir="$1"
  [ -d "$dir" ] || return 0
  rm -f "$dir/library-snapshot.json" "$dir/corpus-info.txt" \
    "$dir"/library-snapshot.tmp.* "$dir"/corpus-info.tmp.*
}

# One key=value field from a prepared corpus's corpus-info.txt.
chipbox_corpus_info_field() {
  sed -n "s/^$2=//p" "$1" 2>/dev/null | head -1
}

# The --prepare command for this wrapper and corpus, named in --serial failures.
chipbox_prepare_hint() {
  local corpus_arg
  corpus_arg="$(printf '%q' "$CHIPBOX_CORPUS")"
  printf 'scripts/benchmark/device-%s.sh %s --prepare' "$AXIS" "$corpus_arg"
}

# Scans the corpus into its prepared folder after SAGE's --prepare built the bundle. The corpus is
# hashed before and after the scan, so a corpus edited while it was being scanned is refused; the
# new snapshot is written to a temp name and moved into place only when everything succeeded.
chipbox_prepare_corpus() {
  local dir info snapshot tmp info_tmp hash after_hash rc=0
  dir="$(chipbox_prepared_dir "$CHIPBOX_CORPUS")" || return 1
  info="$dir/corpus-info.txt"
  snapshot="$dir/library-snapshot.json"
  tmp="$dir/library-snapshot.tmp.$$"
  info_tmp="$dir/corpus-info.tmp.$$"
  mkdir -p "$dir" || {
    echo "${R}error:${Z} cannot make the prepared corpus folder $dir" >&2
    return 1
  }
  chipbox_clear_prepared_corpus "$dir" || {
    echo "${R}error:${Z} cannot remove the old prepared corpus in $dir" >&2
    return 1
  }

  hash="$(chipbox_corpus_fixture_hash "$CHIPBOX_CORPUS")" || return 1
  if [ -z "$hash" ]; then
    echo "${R}error:${Z} cannot hash corpus $CHIPBOX_CORPUS: empty digest" >&2
    return 1
  fi
  echo "==> Scanning corpus → $snapshot"
  ./gradlew --console=plain :testing:host-bench:run --args="snapshot --dir $CHIPBOX_CORPUS --out $tmp" || rc=$?
  if [ "$rc" -ne 0 ] || [ ! -f "$tmp" ]; then
    rm -f "$tmp"
    echo "${R}error:${Z} snapshot generation failed for corpus $CHIPBOX_CORPUS" >&2
    return 1
  fi
  after_hash="$(chipbox_corpus_fixture_hash "$CHIPBOX_CORPUS")" || {
    rm -f "$tmp"
    return 1
  }
  if [ -z "$after_hash" ]; then
    rm -f "$tmp"
    echo "${R}error:${Z} cannot hash corpus $CHIPBOX_CORPUS: empty digest" >&2
    return 1
  fi
  if [ "$hash" != "$after_hash" ]; then
    rm -f "$tmp"
    echo "${R}error:${Z} the corpus changed during the scan: $CHIPBOX_CORPUS" >&2
    return 1
  fi
  if ! printf 'corpus=%s\nfixture_hash=%s\n' "$CHIPBOX_CORPUS" "$after_hash" >"$info_tmp" ||
    ! mv "$info_tmp" "$info"; then
    rm -f "$tmp" "$info_tmp"
    echo "${R}error:${Z} cannot record the prepared corpus in $dir" >&2
    return 1
  fi
  if ! mv "$tmp" "$snapshot"; then
    rm -f "$tmp" "$info"
    echo "${R}error:${Z} cannot move the snapshot into $snapshot" >&2
    return 1
  fi
  echo "${G}${B}✔ prepared the corpus snapshot${Z} — $snapshot — artifacts in $dir/"
}

# In --serial mode: checks that this corpus has a prepared snapshot whose manifest hash still matches
# the corpus, then pushes it and the corpus. Never runs Gradle or writes a shared file.
chipbox_stage_prepared() {
  local serial="$1" label="$2" dir info snapshot recorded_corpus recorded_hash current_hash
  dir="$(chipbox_prepared_dir "$CHIPBOX_CORPUS")" || return 1
  info="$dir/corpus-info.txt"
  snapshot="$dir/library-snapshot.json"
  if [ ! -f "$snapshot" ] || [ ! -f "$info" ]; then
    echo "${R}error:${Z} $label not staged: no prepared snapshot for corpus $CHIPBOX_CORPUS — run $(chipbox_prepare_hint) first" >&2
    return 1
  fi
  recorded_corpus="$(chipbox_corpus_info_field "$info" corpus)"
  recorded_hash="$(chipbox_corpus_info_field "$info" fixture_hash)"
  if [ -z "$recorded_hash" ]; then
    echo "${R}error:${Z} $label not staged: the prepared corpus record has no fixture hash — run $(chipbox_prepare_hint) first" >&2
    return 1
  fi
  current_hash="$(chipbox_corpus_fixture_hash "$CHIPBOX_CORPUS")" || {
    echo "${R}error:${Z} $label not staged: cannot hash corpus $CHIPBOX_CORPUS" >&2
    return 1
  }
  if [ -z "$current_hash" ]; then
    echo "${R}error:${Z} $label not staged: cannot hash corpus $CHIPBOX_CORPUS: empty digest" >&2
    return 1
  fi
  if [ "$recorded_corpus" != "$CHIPBOX_CORPUS" ] || [ "$recorded_hash" != "$current_hash" ]; then
    echo "${R}error:${Z} $label not staged: the corpus manifest changed since --prepare for $CHIPBOX_CORPUS — re-run $(chipbox_prepare_hint) first" >&2
    return 1
  fi
  chipbox_push_staged "$serial" "$label" "$snapshot"
}

chipbox_push_staged() {
  local serial="$1" label="$2" snapshot="$3"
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

# The pre-run hook (see "Pre-run hook" in SAGE's device-common.sh): called once per device as
# `chipbox_stage_corpus <serial> <axis> <label> <out-dir>`, in a subshell, with stdin on /dev/null.
# In a plain run the snapshot is scanned by the first call of a run and reused by the rest: the stamp
# beside it names the run ($$ is the script's own PID, also inside the hook's subshell), so a snapshot
# left by an earlier run is never reused, and a failed scan is not retried for every device. In a
# --serial run (whose hook calls for different phones may overlap) it only checks and pushes this
# corpus's prepared snapshot, never runs Gradle, and writes no shared file.
chipbox_stage_corpus() {
  local serial="$1" label="$3" out_dir="$4"
  if [ "$CHIPBOX_SERIAL" -eq 1 ]; then
    rm -f "$out_dir/cache-device.tsv"
    chipbox_stage_prepared "$serial" "$label"
    return
  fi

  local snapshot="$out_dir/library-snapshot.json" stamp="$out_dir/.library-snapshot.run" state
  state="$(cat "$stamp" 2>/dev/null)"
  if [ "$state" = "failed $$" ]; then
    echo "${R}error:${Z} $label not staged: the corpus scan failed earlier in this run" >&2
    return 1
  fi
  if [ "$state" != "ok $$" ]; then
    echo "==> Scanning corpus → $snapshot"
    rm -f "$snapshot"
    if ./gradlew --console=plain :testing:host-bench:run --args="snapshot --dir $CHIPBOX_CORPUS --out $snapshot" &&
      [ -f "$snapshot" ]; then
      echo "ok $$" >"$stamp"
    else
      echo "failed $$" >"$stamp"
      echo "${R}error:${Z} snapshot generation failed" >&2
      return 1
    fi
  fi

  chipbox_push_staged "$serial" "$label" "$snapshot"
}

chipbox_print_help() {
  cat <<EOF
Usage:
  scripts/benchmark/device-$AXIS.sh <corpus-dir> [options]
  scripts/benchmark/device-$AXIS.sh <corpus-dir> --prepare
  scripts/benchmark/device-$AXIS.sh <corpus-dir> --serial <serial> [options]

<corpus-dir> (or --corpus <dir>) is required: every device gets the corpus and a library snapshot of
it under $CHIPBOX_REMOTE_ROOT/ before anything is measured, and each result is pinned to the corpus
manifest, so use a small corpus.

--prepare builds SAGE's device bundle and scans this corpus into its own prepared snapshot under
build/perfbench-device/corpora/ (recording its absolute path and manifest fixture hash). --serial
<serial> measures one phone from that bundle and pushes this corpus's prepared snapshot without
Gradle; it fails, naming --prepare, when none exists or the corpus changed since. A run without
either option scans the corpus once for the run, as before.
Every other option is SAGE's:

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
      --prepare)
        CHIPBOX_PREPARE=1
        CHIPBOX_ARGS+=("$1")
        ;;
      --serial)
        CHIPBOX_SERIAL=1
        CHIPBOX_ARGS+=("$1")
        if [ $# -ge 2 ]; then CHIPBOX_ARGS+=("$2"); shift; fi
        ;;
      --serial=*)
        CHIPBOX_SERIAL=1
        CHIPBOX_ARGS+=("$1")
        ;;
      # SAGE's options that take a value: pass the value along, so it is never read as the corpus.
      --scenario | --iterations)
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
  local rc=0 prepared_dir
  # --prepare owns this corpus's prepared folder: remove its old snapshot/record/temps before
  # SAGE builds the bundle, so a failed build leaves nothing a --serial run could use.
  if [ "$CHIPBOX_PREPARE" -eq 1 ]; then
    prepared_dir="$(chipbox_prepared_dir "$CHIPBOX_CORPUS")" || return 1
    chipbox_clear_prepared_corpus "$prepared_dir" || {
      echo "${R}error:${Z} cannot remove the old prepared corpus in $prepared_dir" >&2
      return 1
    }
  fi
  # "${a[@]+...}": macOS bash 3.2 treats an empty array as unset under `set -u`.
  benchmark_device_main "${CHIPBOX_ARGS[@]+"${CHIPBOX_ARGS[@]}"}" || rc=$?
  if [ "$CHIPBOX_PREPARE" -eq 1 ] && [ "$rc" -eq 0 ]; then
    chipbox_prepare_corpus || return 1
  fi
  return "$rc"
}

# Copies a per-device artifact the axis's test wrote beside its result (e.g. the cache probe's
# cache-device.tsv) into that device's current/<label>/ (or, in a --serial run, beside that phone's
# result under devices/<serial>/), after the run. In plain mode the label is read from the result
# next to it, the same way SAGE's engine files the result itself. A --serial run reads only its own
# phone's additional-output/ folder. Prints each copy.
chipbox_collect_artifact() {
  local name="$1" f dir label
  if [ "$CHIPBOX_SERIAL" -eq 1 ]; then
    [ "$CHIPBOX_MEASURED" -eq 1 ] && [ -n "${RUN_DIR:-}" ] && [ -d "$RUN_DIR/additional-output" ] &&
      [ -f "$RUN_DIR/$RESULT_FILE" ] || return 0
    label="$(result_label_for "$RUN_DIR/$RESULT_FILE")"
    while IFS= read -r f; do
      [ -n "$f" ] || continue
      cp "$f" "$RUN_DIR/$name"
      printf '    %-24s %s\n' "$label" "$RUN_DIR/$name"
      grep -E '^sustained-' "$f" | sed 's/^/        /'
    done <<<"$(find "$RUN_DIR/additional-output" -name "$name" -type f 2>/dev/null | sort)"
    return 0
  fi

  [ "$CHIPBOX_MEASURED" -eq 1 ] && [ -d "${RUN_DIR:-}/current" ] || return 0
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    dir="$(dirname "$f")"
    [ -f "$dir/$RESULT_FILE" ] || continue
    label="$(result_label_for "$dir/$RESULT_FILE")"
    [ -d "$RUN_DIR/current/$label" ] || continue
    cp "$f" "$RUN_DIR/current/$label/$name"
    printf '    %-24s %s\n' "$label" "$RUN_DIR/current/$label/$name"
    grep -E '^sustained-' "$f" | sed 's/^/        /'
  done <<<"$(find "$ADDITIONAL_OUT" -name "$name" -type f 2>/dev/null | sort)"
}
