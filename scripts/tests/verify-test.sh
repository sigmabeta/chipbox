#!/usr/bin/env bash
#
# verify-test.sh — tests for scripts/ci/verify.sh without a build, a device or a network.
#
# Uses SAGE's shared script-test harness (sage/scripts/app-test): a throwaway app root around a copy
# of verify.sh, a symlink to the real sage submodule, the harness's stub ./gradlew and stub task
# scripts, and a throwaway HOME. Nothing outside the scratch directory is touched. Runs under
# /bin/bash (macOS's is 3.2).
#
# Usage: /bin/bash scripts/tests/verify-test.sh
set -uo pipefail

# This test is also a verify.sh task: do not inherit an outer run's VERIFY_OUT, which would point
# the stubbed inner verify.sh at the outer run's output folder. Individual cases set it themselves.
unset VERIFY_OUT

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

app_test_new_app run
app_test_stub scripts/ci/check-vendored-changes.sh STUB_VENDOR_RC
app_test_stub scripts/ci/verify-no-config-git.sh STUB_NOCFG_RC
app_test_stub scripts/ci/verify-silent-benchmark.sh STUB_SILENT_RC
app_test_stub scripts/ci/verify-no-android-sdk.sh STUB_NOSDK_RC
app_test_stub scripts/ci/verify-docker-release.sh STUB_DOCKER_RC
app_test_stub scripts/ci/gen-download-page.sh STUB_DOWNLOAD_RC
app_test_stub scripts/ci/web.sh STUB_WEB_RC
app_test_stub scripts/benchmark/device-audio.sh STUB_DEVICE_RC
app_test_stub scripts/benchmark/device-ui.sh STUB_DEVICE_RC
app_test_stub scripts/benchmark/device-startup.sh STUB_DEVICE_RC

# Make the core count deterministic: nproc reports 16 unless the case says otherwise.
cores_bin="$APP_TEST_CASE/bin"
cat >"$cores_bin/nproc" <<'EOF'
#!/usr/bin/env bash
echo "${STUB_NPROC_CORES:-16}"
EOF
chmod +x "$cores_bin/nproc"
app_test_path_prepend "$cores_bin"

# ---- --list keeps every task name, device axes included
app_test_run -- --list
assert_rc "--list rc" 0 "$RC"
assert_eq "--list names" "daemon-args static-analysis js-lint docker-release download-page desktop-resources-test permission-specs-test abrender-serial-test web-image-smoke-test verify-test benchmark device-test-compile unit-test screenshot shared-build web web-image android-lint release-jvm apk device-audio device-ui device-startup" "$(echo $OUT)"

# ---- --help prints the header
app_test_run -- --help
assert_contains "--help" "$OUT" "verify.sh — run the same verification tasks CI runs"

# ---- default run: no opt-in tasks, gradle flags kept, summary table
app_test_run -- unit-test screenshot
assert_rc "default rc" 0 "$RC"
assert_contains "gradle flags" "$CALLS" "gradlew jvmTest buildLogicTest :cbox:android:services:api:testDebugUnitTest :testing:host-bench:test :apps:jvm:test :apps:server:test :apps:cli:test :apps:android:testDebugUnitTest --continue -Pchipbox.skipNative --build-cache --configuration-cache --console=plain --max-workers=6 -Pchipbox.native.maxParallel=8"
assert_contains "table" "$OUT" "OVERALL: PASS"
assert_file "summary" "$APP/build/verification/summary.txt"
assert_file "log" "$APP/build/verification/logs/unit-test.log"

# ---- a machine with fewer cores gets its own core count for both limits
app_test_run STUB_NPROC_CORES=4 -- unit-test
assert_rc "fewer cores rc" 0 "$RC"
assert_contains "fewer cores limits" "$CALLS" \
  "gradlew jvmTest buildLogicTest :cbox:android:services:api:testDebugUnitTest :testing:host-bench:test :apps:jvm:test :apps:server:test :apps:cli:test :apps:android:testDebugUnitTest --continue -Pchipbox.skipNative --build-cache --configuration-cache --console=plain --max-workers=4 -Pchipbox.native.maxParallel=4"

app_test_run -- --rerun unit-test
assert_contains "--rerun" "$CALLS" "--rerun-tasks"

# ---- release-jvm builds the host natives, then runs the host-native abrender test
app_test_run -- release-jvm
assert_rc "release-jvm rc" 0 "$RC"
assert_contains "release-jvm natives + abrender test" "$CALLS" \
  "gradlew :apps:jvm:chipboxHostNativeLibs :testing:abrender:test --build-cache --configuration-cache --console=plain --max-workers=6 -Pchipbox.native.maxParallel=8"

# ---- device-test-compile: every module's Android device-test sources, compile-only, no native libs
app_test_run -- device-test-compile
assert_rc "device-test-compile rc" 0 "$RC"
assert_contains "device-test-compile gradle" "$CALLS" \
  "gradlew deviceTestCompile --continue -Pchipbox.skipNative --build-cache --configuration-cache --console=plain --max-workers=6 -Pchipbox.native.maxParallel=8"

# ---- download-page: validates the page config through SAGE's shared generator
app_test_run -- download-page
assert_rc "download-page rc" 0 "$RC"
assert_contains "download-page check" "$CALLS" "gen-download-page.sh --check"

# ---- static-analysis: five script steps + gradle, first failure wins
app_test_run -- static-analysis
assert_rc "sa rc" 0 "$RC"
assert_contains "sa strings" "$(cat "$APP/build/verification/logs/static-analysis.log")" \
  "check-user-facing-strings.sh --string-id-type ChipboxStringId"
assert_contains "sa vendored" "$CALLS" "check-vendored-changes"
assert_contains "sa gradle" "$CALLS" "gradlew ktlintCheck detekt androidApiCheck buildLogicLint --continue -Pchipbox.skipNative --build-cache"
assert_contains "sa nocfg" "$CALLS" "verify-no-config-git"
assert_contains "sa silent benchmark" "$CALLS" "verify-silent-benchmark"
assert_contains "sa no android sdk" "$CALLS" "verify-no-android-sdk"
app_test_run STUB_VENDOR_RC=1 -- static-analysis
assert_rc "sa fail rc" 1 "$RC"
assert_contains "sa fail" "$OUT" "OVERALL: FAIL"
assert_contains "sa still ran later steps" "$CALLS" "verify-no-config-git"
app_test_run STUB_SILENT_RC=1 -- static-analysis
assert_rc "sa silent benchmark fail rc" 1 "$RC"
app_test_run STUB_NOSDK_RC=1 -- static-analysis
assert_rc "sa no android sdk fail rc" 1 "$RC"

# ---- js-lint: the JS-only modules with the sage.js gate
app_test_run -- js-lint
assert_rc "js-lint rc" 0 "$RC"
assert_contains "js-lint gradle" "$CALLS" "gradlew :apps:js:ktlintCheck :apps:js:detekt :apps:js-worker:ktlintCheck :apps:js-worker:detekt :cbox:web:emulators:ktlintCheck :cbox:web:emulators:detekt -Psage.js=true -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel --continue -Pchipbox.skipNative --build-cache --configuration-cache --console=plain --max-workers=6 -Pchipbox.native.maxParallel=8"

# ---- --skip-apps leaves out the heavy tasks
app_test_run -- --skip-apps unit-test apk
assert_not_contains "skip-apps" "$CALLS" "collectReleaseApks"

# ---- apk: builds the release APKs, then gates the mapping they wrote with SAGE's check
r8_mapping="$APP/apps/android/build/outputs/release-apks/chipbox-0.0.0-dev-mapping.txt"
mkdir -p "$(dirname "$r8_mapping")"
cat >"$r8_mapping" <<'EOF'
net.sigmabeta.chipbox.ok.Kept -> net.sigmabeta.chipbox.ok.Kept:
EOF
app_test_run -- apk
assert_rc "apk rc" 0 "$RC"
assert_contains "apk build" "$CALLS" \
  "gradlew :apps:android:collectReleaseApks --build-cache --configuration-cache --console=plain --max-workers=6 -Pchipbox.native.maxParallel=8"
assert_contains "apk mapping check" "$(cat "$APP/build/verification/logs/apk.log")" \
  "check-r8-keepnames: OK — 1 first-party class(es) checked"
cat >"$r8_mapping" <<'EOF'
net.sigmabeta.chipbox.logging.RealLogger -> gf4:
EOF
app_test_run -- apk
assert_rc "apk mapping fail rc" 1 "$RC"
assert_contains "apk mapping fail" "$OUT" "OVERALL: FAIL"
assert_contains "apk mapping fail names the class" "$OUT" "RealLogger -> gf4"
# A failed build leaves no new mapping: the check must not read whatever an earlier run left behind.
app_test_run STUB_FAIL=:apps:android:collectReleaseApks -- apk
assert_rc "apk build fail rc" 1 "$RC"
assert_not_contains "apk build fail: the mapping check does not run" "$OUT" "check-r8-keepnames"

# ---- web / web-image opt-in
app_test_run -- docker-release
assert_not_contains "web off" "$CALLS" "web.sh"
app_test_run -- --web docker-release
assert_not_contains "web narrowed by filter" "$CALLS" "web.sh"
app_test_run -- web
assert_contains "web named" "$CALLS" "web.sh"
app_test_run STUB_WEB_RC=3 -- web
assert_rc "web skip rc" 0 "$RC"
assert_contains "web skip" "$OUT" "SKIP"
app_test_run -- web-image
assert_contains "web-image arg" "$CALLS" "web.sh image"

# ---- a mandatory task exiting 3 is a failure, not a skip
app_test_run STUB_DOCKER_RC=3 -- docker-release
assert_rc "mandatory 3 rc" 1 "$RC"

# ---- device axes
app_test_run -- --device-audio /corpus unit-test
assert_not_contains "device with filter not named" "$CALLS" "device-audio"
app_test_run -- --device-audio /corpus device-audio
assert_contains "device flag+named" "$CALLS" "device-audio.sh /corpus"
app_test_run -- --device-ui=/c2 device-ui
assert_contains "device = form" "$CALLS" "device-ui.sh /c2"
app_test_run -- device-startup
assert_rc "device no corpus rc" 2 "$RC"
assert_contains "device no corpus" "$ERR" "the device-startup task needs a corpus dir"
app_test_run -- --device-audio
assert_rc "device missing arg rc" 2 "$RC"
assert_contains "device missing arg" "$ERR" "--device-audio needs a corpus dir"
app_test_run STUB_DEVICE_RC=3 -- --device-audio /c device-audio
assert_rc "device skip rc" 0 "$RC"
assert_contains "device skip" "$OUT" "SKIP"
app_test_run STUB_DEVICE_RC=1 -- --device-audio /c device-audio
assert_rc "device fail rc" 1 "$RC"

# ---- usage errors
app_test_run -- --bogus
assert_rc "unknown option rc" 2 "$RC"
app_test_run -- nonsense
assert_rc "unknown task rc" 2 "$RC"
assert_contains "unknown task" "$ERR" "unknown task: nonsense"

# ---- the output-directory guard (regression: on macOS `realpath -m` does not exist, so `.`, `./`,
# `build/` and `x/..` slipped past the old string comparison and the run wiped the repo)
for bad_out in . ./ "$APP" "$APP/" build build/ "$APP/build/../" "$HOME" /; do
  : >"$APP/canary.txt"
  app_test_run "VERIFY_OUT=$bad_out" -- unit-test
  assert_rc "guard '$bad_out' rc" 2 "$RC"
  assert_contains "guard '$bad_out' msg" "$ERR" "refusing to use"
  assert_file "guard '$bad_out' kept files" "$APP/canary.txt"
  assert_file "guard '$bad_out' kept script" "$APP/scripts/ci/verify.sh"
done
ln -s "$APP" "$APP_TEST_CASE/link-to-app"
app_test_run "VERIFY_OUT=$APP_TEST_CASE/link-to-app" -- unit-test
assert_rc "guard symlink rc" 2 "$RC"
mkdir -p "$APP/custom"
app_test_run VERIFY_OUT=custom -- unit-test
assert_rc "custom out rc" 0 "$RC"
assert_file "custom out summary" "$APP/custom/summary.txt"

# ---- a clone without the submodule says how to fix it, instead of 'command not found'
app_test_new_app nosage --no-sage
app_test_run_in "$APP" -- --list
assert_rc "no sage rc" 2 "$RC"
assert_contains "no sage hint" "$ERR" "git submodule update --init --recursive"
assert_not_contains "no sage noise" "$ERR" "command not found"

app_test_summary
