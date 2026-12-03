#!/usr/bin/env bash
#
# verify.sh — run the same verification tasks CI runs, summarize pass/fail, and collate every
# task's artifacts (reports, JUnit XML, Paparazzi diffs, the APKs, the desktop emulator natives)
# into one folder.
#
# It verifies the WORKING TREE, not the commit you're about to push: it warns (without failing) when
# there are uncommitted/untracked changes, or when the sage submodule points at a commit no remote
# branch contains — CI checks submodules out recursively, so that push would fail at checkout.
#
# Mirrors the gradle commands in .github/workflows/ci.yml. CI splits these across parallel jobs;
# locally they run sequentially with --continue-style independence: a failing task does NOT stop
# the others, so one run gives you the full picture. Differences from CI, on purpose: the Gradle
# daemon is left on (faster local reruns; CI uses --no-daemon in throwaway containers) and
# --max-workers is left at the machine default.
#
# The `device-*` tasks are the ones CI does NOT mirror: each runs ONE on-device benchmark axis
# (scripts/benchmark/device-<axis>.sh) and gates it on a performance regression against a
# locally-recorded baseline. They are opt-in, each takes the host corpus to push
# (`--device-<axis> <corpus-dir>`) — the audio axis renders every file, so use a small corpus. A
# missing device is a flag, never a failure; a regressed axis or a failed test DOES fail. Run the axes
# you care about; they are independent (one axis per process, so one can't disturb or delete another).
#
# The `web` task mirrors CI's web job (scripts/ci/web.sh): WASM + bundle + bundle assertion +
# jsNodeTest + server installDist. It is OPT-IN (`--web`, or naming it in the filter): the
# Kotlin/JS test compile takes the better part of an hour and only passes reliably in CI's
# prepared environment, so a default run leaves it out. It SKIPs (exit 3) when emsdk/node/yarn
# are unavailable. `--web-image` (opt-in too) also builds and smokes the Docker image (skipped
# without a running daemon).
#
# The `docker-release` task is the cheap static check (scripts/ci/verify-docker-release.sh) for the
# multi-arch Dockerfile + release workflow: platform stages, both arches, no push, pinned toolchain,
# digest-pinned base images.
#
# Runs on SAGE's shared runner (sage/scripts/verify-lib.sh, documented in verify-lib.md): this file
# keeps chipbox's task table and artifact hooks; option parsing, selection, the run loop, warnings,
# the output-folder guard and summary.txt come from the library.
#
# Usage:
#   scripts/ci/verify.sh                 # run everything
#   scripts/ci/verify.sh static-analysis unit-test   # run only the named task(s)
#   scripts/ci/verify.sh --skip-apps     # everything except the heavy app builds (release APK + desktop natives)
#   scripts/ci/verify.sh --device-audio <corpus-dir>    # also run the on-device audio gate over that corpus
#   scripts/ci/verify.sh --device-ui <corpus-dir>       # also run the on-device UI-scroll gate
#   scripts/ci/verify.sh --device-startup <corpus-dir>  # also run the on-device startup gate
#   scripts/ci/verify.sh --web           # also run the web suite (WASM bundle + jsNodeTest; slow)
#   scripts/ci/verify.sh --web-image     # also build + smoke the Docker image (needs a daemon)
#   scripts/ci/verify.sh --rerun         # force every task to re-run (Gradle --rerun-tasks; ignores cache/up-to-date)
#   scripts/ci/verify.sh --list          # list task names
#   VERIFY_OUT=/tmp/v scripts/ci/verify.sh           # override the output folder
#
set -uo pipefail

# The runner lives in the sage submodule; on a clone without it a bare `source` fails with a "No such
# file" line and the submodule warnings that would explain it are in the file that did not load.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
if [ ! -f "$ROOT/sage/scripts/verify-lib.sh" ]; then
  echo "error: the SAGE submodule is not initialised (sage/scripts/verify-lib.sh is missing)." >&2
  echo "       run: git submodule update --init --recursive" >&2
  exit 2
fi
# shellcheck source=/dev/null
. "$ROOT/sage/scripts/verify-lib.sh"

VERIFY_ROOT="$ROOT"
# Match CI's caching flags; plain console so logs are grep-friendly.
VERIFY_GRADLE_FLAGS=(--build-cache --configuration-cache --console=plain)

# name|kind|command. Order = cheapest feedback first, then the heavy builds. Mirrors the CI jobs;
# `setup`'s `:dependencies` step is dependency resolution, not verification, so it's omitted.
# static-analysis and android-lint pass -Pchipbox.skipNative — neither needs the emulator .so libs
# (AGP's externalNativeBuild isn't cacheable, so building native in lint is pure duplicated cost).
# static-analysis also runs the non-Gradle checks CI's static-analysis job adds around Gradle (see
# verify_static_analysis), reported under the one task name; any failure fails it.
# The apk/release-jvm tasks build native on purpose. apk builds the RELEASE variant, as CI and
# release.yml do, so release-only config (the appVersioning versionCode logic) is exercised; without
# the CHIPBOX_KEY_* signing env it falls back to debug signing, so it builds on any machine. release-jvm builds the desktop emulator natives
# (chipboxHostNativeLibs); the full jpackage packaging (createDistributable / .deb / .rpm) is CI-only,
# since jpackage needs a full JDK a dev JBR may lack. Otherwise this matches CI.
# web, web-image and the device-* axes are opt-in (VERIFY_OPT_IN): they SKIP (exit 3) when their
# toolchain, daemon or device is unavailable, so a bare machine stays green.
VERIFY_TASKS=(
  "static-analysis|fn|verify_static_analysis"
  "docker-release|shell|scripts/ci/verify-docker-release.sh"
  "benchmark|gradle|:benchmark:compileBenchmarkKotlin -Pchipbox.skipNative"
  "unit-test|gradle|jvmTest --continue"
  "screenshot|gradle|verifyPaparazziDebug --continue"
  "shared-build|gradle|:apps:jvm:classes"
  "web|shell|scripts/ci/web.sh"
  "web-image|shell|scripts/ci/web.sh image"
  "android-lint|gradle|:apps:android:lintRelease -Pchipbox.skipNative"
  "release-jvm|gradle|:apps:jvm:chipboxHostNativeLibs"
  "apk|gradle|:apps:android:assembleRelease"
  "device-audio|fn|verify_device audio"
  "device-ui|fn|verify_device ui"
  "device-startup|fn|verify_device startup"
)
VERIFY_OPT_IN="web web-image device-audio device-ui device-startup"
VERIFY_HEAVY="release-jvm apk web web-image"
VERIFY_FLAGS=("--web|web" "--web-image|web-image")

# The on-device tasks run scripts/benchmark/device-<axis>.sh, not Gradle. Each axis is selected by its
# own flag, which also carries the host corpus to push. One variable per axis rather than `declare -A`:
# macOS still ships bash 3.2, which has no associative arrays.
DEVICE_AXES=(audio ui startup)
device_corpus_audio=""
device_corpus_ui=""
device_corpus_startup=""
device_corpus_set() {
  case "$1" in
    audio) device_corpus_audio="$2" ;;
    ui) device_corpus_ui="$2" ;;
    startup) device_corpus_startup="$2" ;;
  esac
}
device_corpus_get() {
  case "$1" in
    audio) printf '%s' "$device_corpus_audio" ;;
    ui) printf '%s' "$device_corpus_ui" ;;
    startup) printf '%s' "$device_corpus_startup" ;;
  esac
}

# --device-<axis> <corpus-dir> / --device-<axis>=<corpus-dir>: select that axis and remember its corpus.
verify_option() {
  local arg="$1" axis
  case "$arg" in
    --device-audio | --device-ui | --device-startup)
      if [ $# -lt 2 ]; then echo "$arg needs a corpus dir: $arg <corpus-dir>" >&2; exit 2; fi
      axis="${arg#--device-}"
      device_corpus_set "$axis" "$2"
      verify_enable "device-$axis"
      VERIFY_CONSUMED=2
      return 0
      ;;
    --device-audio=* | --device-ui=* | --device-startup=*)
      axis="${arg#--device-}"; axis="${axis%%=*}"
      device_corpus_set "$axis" "${arg#*=}"
      verify_enable "device-$axis"
      return 0
      ;;
  esac
  return 1
}

# Naming a device task as a filter can't supply its required corpus, so steer it to its flag.
verify_validate() {
  local axis
  for axis in "${DEVICE_AXES[@]}"; do
    if verify_is_selected "device-$axis" && [ -z "$(device_corpus_get "$axis")" ]; then
      echo "the device-$axis task needs a corpus dir: scripts/ci/verify.sh --device-$axis <corpus-dir>" >&2
      return 1
    fi
  done
  return 0
}

# One on-device axis; exit 3 from the script means "skipped" and the runner maps it to SKIP.
verify_device() {
  "scripts/benchmark/device-$1.sh" "$(device_corpus_get "$1")"
}

# CI's static-analysis job runs two extra script checks around Gradle lint; run all of them under the
# one task name and keep the first non-zero status, so the task is FAIL whenever CI's job would be,
# whichever step fails.
verify_static_analysis() {
  local strings_rc vendor_rc rc git_rc
  echo "── scripts/ci/check-user-facing-strings.sh"
  scripts/ci/check-user-facing-strings.sh
  strings_rc=$?
  echo "── scripts/ci/check-vendored-changes.sh"
  scripts/ci/check-vendored-changes.sh
  vendor_rc=$?
  echo "── $VERIFY_GRADLE ktlintCheck detekt --continue -Pchipbox.skipNative"
  "$VERIFY_GRADLE" ktlintCheck detekt --continue -Pchipbox.skipNative "${VERIFY_GRADLE_FLAGS[@]}"
  rc=$?
  echo "── scripts/ci/verify-no-config-git.sh"
  scripts/ci/verify-no-config-git.sh
  git_rc=$?
  [ "$strings_rc" -ne 0 ] && rc=$strings_rc
  if [ "$vendor_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$vendor_rc"; fi
  if [ "$git_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$git_rc"; fi
  return "$rc"
}

verify_collect() {
  # Paparazzi failure / diff images live under build/paparazzi, not build/reports.
  if verify_ran screenshot; then verify_collect_tree build/paparazzi paparazzi; fi
  if verify_ran apk && [ -d apps/android/build/outputs/apk/release ]; then
    mkdir -p "$VERIFY_OUT_DIR/apk"; cp -r apps/android/build/outputs/apk/release/. "$VERIFY_OUT_DIR/apk/"
  fi
  if verify_ran release-jvm && [ -d apps/jvm/build/jvm-native/libs ]; then
    mkdir -p "$VERIFY_OUT_DIR/jvm-native"; cp -r apps/jvm/build/jvm-native/libs/. "$VERIFY_OUT_DIR/jvm-native/"
  fi
  local axis
  for axis in "${DEVICE_AXES[@]}"; do
    if verify_ran "device-$axis" && [ -d "build/perfbench-device/$axis/current" ]; then
      mkdir -p "$VERIFY_OUT_DIR/device-$axis"
      cp -r "build/perfbench-device/$axis/current/." "$VERIFY_OUT_DIR/device-$axis/"
    fi
  done
}

verify_describe() {
  verify_desc paparazzi    "screenshot diff/failure images (per module)"
  verify_desc apk          "release APKs, debug-signed unless CHIPBOX_KEY_* is set (apps/android)"
  verify_desc jvm-native   "desktop emulator native libs (apps/jvm)"
  verify_desc device-audio   "on-device audio-axis result (only when --device-audio ran)"
  verify_desc device-ui      "on-device ui-axis result (only when --device-ui ran)"
  verify_desc device-startup "on-device startup-axis result (only when --device-startup ran)"
}

verify_main "$@"
