#!/usr/bin/env bash
#
# web.sh — the local twin of CI's `web` job (and the opt-in Docker image smoke).
#
# Mirrors CI's main-push `web` job (SAGE's web workflow): one Gradle run builds the WASM emulators +
# webpack bundle and the server distribution and runs the shared JS-side tests (jsNodeTest); then
# the bundle assertion and the emulator instance check on the bundle's modules. Pull-request CI runs
# the same job with jsNodeTest only for the modules with JS-only tests (listed in
# .github/workflows/ci.yml) — every other module's jsNodeTest only re-runs commonTest, which the
# unit-test job's jvmTest already covers, and linking the JS test executables dominates a cold
# web build — so running it here (and on pushes to main) keeps the Kotlin/JS-platform coverage. The
# server tests are plain JVM and run in the unit-test job and verify.sh's default unit-test task.
# In `image` mode it also builds the Dockerfile's `smoke` target from that distribution (build once:
# no Gradle inside Docker; amd64, or the host arch when buildx is unavailable) and smokes the container.
#
# Invoked by scripts/ci/verify.sh (opt-in: `--web`, or `--web-image`), or directly:
#   scripts/ci/web.sh          # bundle + installDist + jsNodeTest + bundle assertion + instances
#   scripts/ci/web.sh image    # ... plus the smoke-target image build + container smoke
#
# Exit codes: 0 = pass, 1 = failure, 3 = SKIP (no emsdk/yarn/node, a node too old, or no Docker
# daemon/buildx for image mode). verify.sh maps 3 to SKIP, matching the device-axis convention.
#
# Environment:
#   EMSDK              emsdk checkout (default: $HOME/emsdk)
#   CHIPBOX_WEB_PORT   host port for the image smoke (default 18080)

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"

MODE="${1:-web}"
EMSDK_DIR="${EMSDK:-$HOME/emsdk}"
PORT="${CHIPBOX_WEB_PORT:-18080}"
WASM_DIR="apps/js/build/dist/js/productionExecutable/wasm"

skip() {
  echo "SKIP: $*" >&2
  exit 3
}

# ---- toolchain gates -------------------------------------------------------
# Image mode is checked up front so a missing daemon is a clean SKIP before the expensive build.
if [ "$MODE" = "image" ] || [ "$MODE" = "web-image" ]; then
  command -v docker >/dev/null 2>&1 || skip "docker CLI is not on PATH"
  docker info >/dev/null 2>&1 || skip "Docker daemon is not running (image build needs it)"
  docker buildx version >/dev/null 2>&1 \
    || skip "docker buildx is required (the smoke target needs --build-context)"
fi

command -v node >/dev/null 2>&1 || skip "node is not on PATH (needed by the Kotlin/JS toolchain)"
node -e 'process.exit(typeof require("node:zlib").crc32 === "function" ? 0 : 1)' \
  || skip "node $(node --version) has no zlib.crc32 (web-instances.mjs needs 22.2+ or 20.15+; docker/node-version pins the version)"
command -v yarn >/dev/null 2>&1 || skip "yarn 1.x is not on PATH (auto-download is disabled)"
[ -f "$EMSDK_DIR/emsdk_env.sh" ] && [ -x "$EMSDK_DIR/upstream/emscripten/emcc" ] \
  || skip "emsdk not found at $EMSDK_DIR (set EMSDK or install emsdk: docker/emsdk-version pins the version)"
export EMSDK="$EMSDK_DIR"

# Kotlin/JS test compilation OOMs on a busy host with several daemons alive. Report the
# daemons and free memory before the long build so a failure is diagnosable.
if [ -x "$ROOT/scripts/dev/daemon-preflight.sh" ]; then
  "$ROOT/scripts/dev/daemon-preflight.sh" --min-free-gb 4 || true
fi

GRADLE_FLAGS=(
  -Psage.js=true
  -Pchipbox.skipNative
  -Psage.android.skipNative=true
  -Dorg.gradle.isolated-projects=false
  -Dorg.gradle.configureondemand=false
  --no-parallel
  # Same cap as CI's web job (SAGE web.yml's default gradle-args); SAGE's link service bounds the JS
  # test-executable links themselves.
  --max-workers=4
  # Both daemons are capped at 4 GB (gradle.properties), so cap concurrent JS test-executable links
  # at two: ~1.5-2 GB of live heap, about half the old peak with four links at once. The 4 GB cap
  # holds here too; a job that needs more memory runs fewer things at once instead of raising it.
  # kotlin.incremental.js.ir=false skips per-executable incremental caches a fresh CI runner never
  # reuses (13-26% less link time, same peak memory).
  -Psage.js.testLinkParallelism=2
  -Pkotlin.incremental.js.ir=false
  --build-cache
  --console=plain
)

run_gradle() {
  echo "──▶ ./gradlew $*"
  ./gradlew "$@"
}

# ---- bundle + server + tests: one Gradle run, the same tasks as CI's main-push gradle-tasks ------
# `verifyWebBundle` depends on jsBrowserDistribution and asserts index.html, chipbox.js, every
# loader/WASM pair and a Skiko-free chipbox-worker.js; installDist copies the same production bundle
# into the server distribution.
# The server tests are plain JVM and covered by the default unit-test task, not repeated here.
# jsNodeTest (every module in main-push CI; pull requests run only the modules with JS-only tests) is
# the shared pure-logic suites
# (localStorage codecs, URL<->route mapping, model serialization);
# test compilation is disabled for modules whose jsNodeTest is skipped (settings.gradle.kts), so
# this stays within the default Kotlin daemon instead of compiling unreachable Compose test code.
run_gradle :apps:js:verifyWebBundle :apps:server:installDist jsNodeTest \
  "${GRADLE_FLAGS[@]}" || exit 1
scripts/ci/verify-web-bundle.sh || exit 1
echo "──▶ scripts/abrender/web-instances.mjs"
node scripts/abrender/web-instances.mjs --wasm-dir "$WASM_DIR" || exit 1

if [ "$MODE" != "image" ] && [ "$MODE" != "web-image" ]; then
  echo "web verification passed (bundle + WASM pairs + installDist + jsNodeTest + emulator instances)"
  exit 0
fi

# ---- Docker image + smoke (opt-in) ----------------------------------------
# The `smoke` target copies the distribution built above (the `dist` build context), exactly as CI
# does; the default `runtime` target (a from-source build) is the release path.
IMAGE="chipbox-server:verify"
DIST="apps/server/build/install/chipbox-server"
[ -d "$DIST/bin" ] && [ -d "$DIST/lib" ] || { echo "FAILED: $DIST is not an installDist directory" >&2; exit 1; }
PLATFORM="linux/amd64"
echo "──▶ docker buildx build --target smoke --build-context dist=$DIST --platform $PLATFORM --load -t $IMAGE ."
docker buildx build --target smoke --build-context "dist=$DIST" --platform "$PLATFORM" --load \
  -t "$IMAGE" . || exit 1

echo "──▶ scripts/ci/web-image-smoke.sh $IMAGE ${PLATFORM:+(platform $PLATFORM)}"
if [ -n "$PLATFORM" ]; then
  CHIPBOX_WEB_PORT="$PORT" scripts/ci/web-image-smoke.sh "$IMAGE" --platform "$PLATFORM" || exit 1
else
  CHIPBOX_WEB_PORT="$PORT" scripts/ci/web-image-smoke.sh "$IMAGE" || exit 1
fi

echo "web image verification passed ($IMAGE)"
