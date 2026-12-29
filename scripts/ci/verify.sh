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
# daemon is left on (faster local reruns; CI uses --no-daemon in throwaway containers). Gradle's
# workers and the desktop native compile are capped (see VERIFY_GRADLE_FLAGS) because one worker
# runs a test JVM each and the natives otherwise compile with one job per core, which pushes a full
# run's memory use past what a 32 GB machine comfortably has. The script tests (download-page,
# r8-keepnames-test, desktop-resources-test, permission-specs-test, abrender-serial-test,
# web-image-smoke-test and verify-test) have no CI job and are local-only.
#
# The `device-*` tasks are the ones CI does NOT mirror: each runs ONE on-device benchmark axis
# (scripts/benchmark/device-<axis>.sh) and measures it. They are opt-in, each takes the host corpus to push
# (`--device-<axis> <corpus-dir>`) — the audio axis renders every file, so use a small corpus. A
# missing device is a flag, never a failure; a failed measurement or test DOES fail. Run the axes
# you care about; they are independent (one axis per process, so one can't disturb or delete another).
#
# The `web` task mirrors CI's main-push web job (scripts/ci/web.sh): WASM + bundle + bundle assertion +
# jsNodeTest + server installDist (pull-request CI runs jsNodeTest only for the modules with JS-only
# tests). It is OPT-IN (`--web`, or naming it in the filter): the Kotlin/JS test compile takes the better part of an hour and only passes reliably in CI's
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
#   scripts/ci/verify.sh --device-audio <corpus-dir>    # also run the on-device audio benchmark over that corpus
#   scripts/ci/verify.sh --device-ui <corpus-dir>       # also run the on-device UI-scroll benchmark
#   scripts/ci/verify.sh --device-startup <corpus-dir>  # also run the on-device startup benchmark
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
# Print the machine's core count, or nothing when neither nproc nor sysctl reports a usable one.
verify_core_count() {
  local cores=""
  if command -v nproc >/dev/null 2>&1; then
    cores="$(nproc 2>/dev/null || true)"
  fi
  if [ -z "$cores" ] && command -v sysctl >/dev/null 2>&1; then
    cores="$(sysctl -n hw.ncpu 2>/dev/null || true)"
  fi
  case "$cores" in
    '' | *[!0-9]*) return 0 ;;
  esac
  [ "$cores" -gt 0 ] || return 0
  printf '%s' "$cores"
}
# Match CI's caching flags; plain console so logs are grep-friendly. Cap Gradle workers (each runs
# a test JVM) and the desktop native compile's jobs at the core count, up to 6 and 8, so a
# many-core machine stays within its memory; with no core count, use the caps themselves.
max_workers=6
native_parallel=8
cores="$(verify_core_count)"
if [ -n "$cores" ]; then
  if [ "$cores" -lt "$max_workers" ]; then max_workers="$cores"; fi
  if [ "$cores" -lt "$native_parallel" ]; then native_parallel="$cores"; fi
fi
VERIFY_GRADLE_FLAGS=(--build-cache --configuration-cache --console=plain "--max-workers=$max_workers" "-Pchipbox.native.maxParallel=$native_parallel")

# name|kind|command. Order = cheapest feedback first, then the heavy builds. Mirrors the CI jobs;
# `setup`'s `:dependencies` step is dependency resolution, not verification, so it's omitted.
# static-analysis, android-lint, unit-test and device-test-compile pass -Pchipbox.skipNative — none
# needs the emulator .so libs (AGP's externalNativeBuild isn't cacheable, so building native in lint
# is pure duplicated cost, the Android unit tests are pure Robolectric, and compiling the device-test
# sources never packages a core). static-analysis also runs the
# non-Gradle checks CI's static-analysis job adds around Gradle (see verify_static_analysis),
# reported under the one task name; any failure fails it.
# The apk/release-jvm tasks build native on purpose. apk runs SAGE's collectReleaseApks (which
# assembles the RELEASE variant and names the APKs and R8 mapping by version and ABI under
# build/outputs/release-apks), as CI's apk job and release.yml do, so release-only config (R8,
# resource shrinking, the collect task itself) is exercised. It then runs
# scripts/ci/check-r8-keepnames.sh over the mapping it wrote (see verify_apk): one row, because the
# check has nothing to read when the build failed, so its status is the build's. Without SAGE_RELEASE
# the version is the synthetic 0.0.0-dev, as in every check build; only release.yml sets SAGE_RELEASE,
# which is what swaps in the git-tag versionCode and name. Without the CHIPBOX_KEY_* signing env it
# falls back to debug signing, so it builds on any machine. release-jvm builds the desktop emulator
# natives (chipboxHostNativeLibs) and runs :testing:abrender:test, whose SSF interrupt-level test
# loads the host SSF core from those libs; the full jpackage packaging (createReleaseDistributable /
# .deb / .rpm) is CI-only, since jpackage needs a full JDK a dev JBR may lack. Otherwise this matches CI.
# The included build-logic build is out of reach of the task-name selectors (ktlintCheck, detekt,
# jvmTest), so static-analysis adds the root buildLogicLint task and unit-test adds buildLogicTest,
# :cbox:android:services:api:testDebugUnitTest (the Android library's Robolectric test),
# :testing:host-bench:test (the host benchmark CLI's tests), :apps:jvm:test (the desktop app's tests),
# :apps:server:test (the Ktor server's plain-JVM tests), :apps:cli:test (the terminal CLI's
# plain-JVM tests) and :apps:android:testDebugUnitTest (the Android app's Robolectric tests) —
# explicit task paths, because a bare testDebugUnitTest selector would re-record Paparazzi goldens
# on screenshot modules.
# web, web-image and the device-* axes are opt-in (VERIFY_OPT_IN, and verify_device_tasks for the
# axes): they SKIP (exit 3) when their toolchain, daemon or device is unavailable, so a bare machine
# stays green.
VERIFY_TASKS=(
  "daemon-args|shell|sage/scripts/check-daemon-args.sh"
  "static-analysis|fn|verify_static_analysis"
  # CI's js-lint job: the JS-only modules exist only under -Psage.js=true, which the root
  # ktlintCheck/detekt task above never enables.
  "js-lint|gradle|:apps:js:ktlintCheck :apps:js:detekt :apps:js-worker:ktlintCheck :apps:js-worker:detekt :cbox:web:emulators:ktlintCheck :cbox:web:emulators:detekt -Psage.js=true -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel --continue -Pchipbox.skipNative"
  "docker-release|shell|scripts/ci/verify-docker-release.sh"
  # The download page generator against stub `gh` fixtures: no network, no build, no token.
  "download-page|shell|scripts/tests/gen-download-page-test.sh"
  # The R8 keepnames gate against small mapping fixtures: no build, no APK.
  "r8-keepnames-test|shell|scripts/tests/check-r8-keepnames-test.sh"
  # The desktop image's resources check against a made-up build folder: no build.
  "desktop-resources-test|shell|scripts/tests/check-desktop-resources-test.sh"
  # The device permission-spec runner against stub adb + gradlew: no phone, no build.
  "permission-specs-test|shell|scripts/tests/uitest-permission-specs-test.sh"
  # abrender's device renderer against stub adb + gradlew: --serial reaches Gradle, no phone, no build.
  "abrender-serial-test|shell|scripts/tests/abrender-serial-test.sh"
  # The image smoke's browser requirement against stub docker/unzip/curl/node: no Docker, no Chrome.
  "web-image-smoke-test|shell|scripts/tests/web-image-smoke-test.sh"
  # verify.sh's own contract against SAGE's stub harness: no build, no device, no network.
  "verify-test|shell|scripts/tests/verify-test.sh"
  "benchmark|gradle|:device-bench:compileBenchmarkKotlin -Pchipbox.skipNative"
  # Every module's Android device-test sources (the instrumented specs mirrored onto the device and
  # the device-only ones). Compile-only: no device or emulator needed, and no native libs.
  "device-test-compile|gradle|deviceTestCompile --continue -Pchipbox.skipNative"
  "unit-test|gradle|jvmTest buildLogicTest :cbox:android:services:api:testDebugUnitTest :testing:host-bench:test :apps:jvm:test :apps:server:test :apps:cli:test :apps:android:testDebugUnitTest --continue -Pchipbox.skipNative"
  "screenshot|gradle|verifyPaparazziDebug --continue"
  "shared-build|gradle|:apps:jvm:classes"
  "web|shell|scripts/ci/web.sh"
  "web-image|shell|scripts/ci/web.sh image"
  "android-lint|gradle|:apps:android:lintRelease -Pchipbox.skipNative"
  "release-jvm|gradle|:apps:jvm:chipboxHostNativeLibs :testing:abrender:test"
  "apk|fn|verify_apk"
)
VERIFY_OPT_IN="web web-image"
VERIFY_HEAVY="release-jvm apk web web-image"
VERIFY_FLAGS=("--web|web" "--web-image|web-image")

# The on-device axes: one opt-in task each, running scripts/benchmark/device-<axis>.sh through
# verify_device so the flag's corpus reaches it. SAGE's runner collects each axis's results and adds
# its summary line, so this file needs no device entry in verify_collect or verify_describe.
VERIFY_DEVICE_KIND=fn
VERIFY_DEVICE_COMMAND='verify_device %s'
verify_device_tasks audio ui startup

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

# The apk task: build the release APKs (and with them the R8 mapping), then gate the mapping. The
# keepnames rule in apps/android/proguard-rules.pro keeps first-party class names because SAGE's
# StackTagHatchet turns a class name into a log tag (an error's `operation`, a crash report's recent
# error tags), so a mapping that renamed one is a silent telemetry regression the build would not
# otherwise catch. A failed build returns at once: there is no new mapping to check, and a stale one
# from an earlier run would report on the wrong build. A mapping that is missing after a successful
# build is exit 3 from the check, which this task — not opt-in — reports as FAIL, as it should.
verify_apk() {
  "$VERIFY_GRADLE" :apps:android:collectReleaseApks "${VERIFY_GRADLE_FLAGS[@]}" || return
  scripts/ci/check-r8-keepnames.sh
}

# CI's static-analysis job runs extra script checks around Gradle lint; run all of them under the
# one task name and keep the first non-zero status, so the task is FAIL whenever CI's job would be,
# whichever step fails.
verify_static_analysis() {
  local strings_rc vendor_rc rc git_rc silent_rc sdk_rc
  echo "── sage/scripts/check-user-facing-strings.sh --string-id-type ChipboxStringId"
  sage/scripts/check-user-facing-strings.sh --string-id-type ChipboxStringId
  strings_rc=$?
  echo "── scripts/ci/check-vendored-changes.sh"
  scripts/ci/check-vendored-changes.sh
  vendor_rc=$?
  echo "── $VERIFY_GRADLE ktlintCheck detekt androidApiCheck buildLogicLint --continue -Pchipbox.skipNative"
  "$VERIFY_GRADLE" ktlintCheck detekt androidApiCheck buildLogicLint --continue -Pchipbox.skipNative "${VERIFY_GRADLE_FLAGS[@]}"
  rc=$?
  echo "── scripts/ci/verify-no-config-git.sh"
  scripts/ci/verify-no-config-git.sh
  git_rc=$?
  echo "── scripts/ci/verify-silent-benchmark.sh"
  scripts/ci/verify-silent-benchmark.sh
  silent_rc=$?
  echo "── scripts/ci/verify-no-android-sdk.sh"
  scripts/ci/verify-no-android-sdk.sh
  sdk_rc=$?
  [ "$strings_rc" -ne 0 ] && rc=$strings_rc
  if [ "$vendor_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$vendor_rc"; fi
  if [ "$git_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$git_rc"; fi
  if [ "$silent_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$silent_rc"; fi
  if [ "$sdk_rc" -ne 0 ] && [ "$rc" -eq 0 ]; then rc="$sdk_rc"; fi
  return "$rc"
}

verify_collect() {
  # Paparazzi failure / diff images live under build/paparazzi, not build/reports.
  if verify_ran screenshot; then verify_collect_tree build/paparazzi paparazzi; fi
  if verify_ran apk && [ -d apps/android/build/outputs/release-apks ]; then
    mkdir -p "$VERIFY_OUT_DIR/apk"; cp -r apps/android/build/outputs/release-apks/. "$VERIFY_OUT_DIR/apk/"
  fi
  if verify_ran release-jvm && [ -d apps/jvm/build/jvm-native/libs ]; then
    mkdir -p "$VERIFY_OUT_DIR/jvm-native"; cp -r apps/jvm/build/jvm-native/libs/. "$VERIFY_OUT_DIR/jvm-native/"
  fi
}

verify_describe() {
  verify_desc paparazzi    "screenshot diff/failure images (per module)"
  verify_desc apk          "release APKs and the R8 mapping, debug-signed unless CHIPBOX_KEY_* is set (apps/android)"
  verify_desc jvm-native   "desktop emulator native libs (apps/jvm)"
}

verify_main "$@"
