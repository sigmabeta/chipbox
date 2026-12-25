#!/usr/bin/env bash
#
# web-scroll.sh — headless-Chrome scroll-smoothness measurement for the web app.
#
# Measures requestAnimationFrame cadence and long tasks while scrolling the long track list in
# several windows: idle (information only), while an emulator core renders a chosen track into the
# PCM cache (render), while the track plays from its completed cache (playing, the verdict's
# baseline), and while it is paused (information only). A measurement tool, not a CI gate.
#
# Usage:
#   CHROME_BIN=/path/to/chrome-headless-shell scripts/benchmark/web-scroll.sh [options]
#
# Run --help for the full option list.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

usage() {
  cat <<'EOF'
Usage: scripts/benchmark/web-scroll.sh [options]

Measures web-app scroll smoothness in headless Chrome while an emulator core renders a track.
Requires CHROME_BIN to point at a headless Chrome binary (no npm dependencies are used).

Options:
  --corpus <dir>       Library corpus directory (default: $CHIPBOX_CORPUS). Required when this
                       script starts the server, either the default build or with --dist; not
                       needed with --url. Fails with exit 2 if neither is set.
  --dist <dir>         Use an already-built apps/server installDist directory and skip the
                       Gradle build (e.g. apps/server/build/install/chipbox-server).
  --url <base url>     Measure an already-running app at this base URL (skip build and server).
  --label <name>       Name for this run (default: default).
  --out <dir>          Output directory (default: ab-runs/web-scroll/<label>).
  --track-ext <ext>    Extension / emulator family for the rendered track (default: miniusf).
                       Picks the longest matching track in the catalog; family aliases such as
                       gsf (minigsf) and usf (miniusf) also match.
  --track-id <id>      Exact track id to render (overrides --track-ext).
  --cpu-throttle <n>   CDP CPU throttling rate for the page, >= 1 (default: 1 = none).
                       Applied for the whole run, including idle and render windows.
  --seconds <n>        Scroll window length in seconds (default: 5).
  --repeat <n>         Repeats, reloading between each to clear the in-memory PCM cache
                       (default: 1). The verdict needs at least 5 valid repeats.
  --render-timeout <s> Cap on waiting for the render to finish after a window (default: 120).
  --strict             Exit non-zero unless the matched-baseline verdict is PASS: every render
                       window has no rAF interval over 33.3 ms and no long task, and over at
                       least 5 valid repeats the render windows' mean gaps (and blocked ms) over
                       8.3 ms are within max(floor, 2 x SE) of the matched playing windows'
                       (same rows while the track plays from its completed cache).
                       Fewer than 5 valid repeats is INCONCLUSIVE (also non-zero). The verdict is
                       always printed; see README "Verdict".
  --profile            Diagnostic: record a CPU profile of the page's main thread per window
                       (repeat-N-<kind>.cpuprofile) and print its heartbeat stalls over 8.3 ms. The
                       sampler perturbs timings, so don't compare a profiled run's verdict.
  --playing-control    Accepted for compatibility and ignored: the playing-from-cache window is
                       now measured in every repeat as the verdict's baseline.
  --help               Show this help and exit.

Environment:
  CHROME_BIN           Required. Headless Chrome binary. Example:
                         export CHROME_BIN="$HOME/Library/Caches/ms-playwright/chromium_headless_shell-<build>/chrome-headless-shell-mac-arm64/chrome-headless-shell"
  CHIPBOX_CORPUS       Corpus directory when --corpus is not passed (required when the script
                       starts the server).
  GRADLE_CMD           Gradle command for the default build step (default: ./gradlew).
  EMSDK                Emscripten SDK for the bundle build (default: $HOME/emsdk).

Outputs written under --out: results.json, console.log, server.log (if started),
build.log (if built), chrome.log, and before/after screenshots per window.
EOF
}

URL=""
DIST_DIR=""
CORPUS="${CHIPBOX_CORPUS:-}"
CORPUS_EXPLICIT=0
LABEL="default"
OUT_OPT=""
TRACK_EXT="miniusf"
TRACK_ID=""
CPU_THROTTLE="1"
WINDOW_SECONDS="5"
REPEAT="1"
RENDER_TIMEOUT="120"
STRICT=0
PROFILE=0
PLAYING_CONTROL=0

while [ $# -gt 0 ]; do
  case "$1" in
    --help|-h)
      usage
      exit 0
      ;;
    --url)
      [ $# -ge 2 ] || { echo "web-scroll: --url needs a value" >&2; exit 2; }
      URL="$2"
      shift 2
      ;;
    --dist)
      [ $# -ge 2 ] || { echo "web-scroll: --dist needs a value" >&2; exit 2; }
      DIST_DIR="$2"
      shift 2
      ;;
    --corpus)
      [ $# -ge 2 ] || { echo "web-scroll: --corpus needs a value" >&2; exit 2; }
      CORPUS="$2"
      CORPUS_EXPLICIT=1
      shift 2
      ;;
    --label)
      [ $# -ge 2 ] || { echo "web-scroll: --label needs a value" >&2; exit 2; }
      LABEL="$2"
      shift 2
      ;;
    --out)
      [ $# -ge 2 ] || { echo "web-scroll: --out needs a value" >&2; exit 2; }
      OUT_OPT="$2"
      shift 2
      ;;
    --track-ext)
      [ $# -ge 2 ] || { echo "web-scroll: --track-ext needs a value" >&2; exit 2; }
      TRACK_EXT="$2"
      shift 2
      ;;
    --track-id)
      [ $# -ge 2 ] || { echo "web-scroll: --track-id needs a value" >&2; exit 2; }
      TRACK_ID="$2"
      shift 2
      ;;
    --cpu-throttle)
      [ $# -ge 2 ] || { echo "web-scroll: --cpu-throttle needs a value" >&2; exit 2; }
      CPU_THROTTLE="$2"
      shift 2
      ;;
    --seconds)
      [ $# -ge 2 ] || { echo "web-scroll: --seconds needs a value" >&2; exit 2; }
      WINDOW_SECONDS="$2"
      shift 2
      ;;
    --repeat)
      [ $# -ge 2 ] || { echo "web-scroll: --repeat needs a value" >&2; exit 2; }
      REPEAT="$2"
      shift 2
      ;;
    --render-timeout)
      [ $# -ge 2 ] || { echo "web-scroll: --render-timeout needs a value" >&2; exit 2; }
      RENDER_TIMEOUT="$2"
      shift 2
      ;;
    --strict)
      STRICT=1
      shift
      ;;
    --profile)
      PROFILE=1
      shift
      ;;
    --playing-control)
      PLAYING_CONTROL=1
      shift
      ;;
    *)
      echo "web-scroll: unknown option: $1 (try --help)" >&2
      exit 2
      ;;
  esac
done

if [ -z "${CHROME_BIN:-}" ]; then
  cat >&2 <<'EOF'
web-scroll: CHROME_BIN is not set.
Set it to a headless Chrome binary, for example:
  export CHROME_BIN="$HOME/Library/Caches/ms-playwright/chromium_headless_shell-<build>/chrome-headless-shell-mac-arm64/chrome-headless-shell"
EOF
  exit 2
fi
if [ ! -x "$CHROME_BIN" ]; then
  echo "web-scroll: CHROME_BIN is not an executable file: $CHROME_BIN" >&2
  exit 2
fi

if [ -n "$OUT_OPT" ]; then
  OUT="$OUT_OPT"
else
  OUT="$REPO_ROOT/ab-runs/web-scroll/$LABEL"
fi
mkdir -p "$OUT"

if [ -z "$URL" ]; then
  if [ -z "$CORPUS" ]; then
    cat >&2 <<'EOF'
web-scroll: no corpus directory set.
Pass --corpus <dir> or set CHIPBOX_CORPUS; a server started by this script needs the library corpus.
EOF
    exit 2
  fi
  if [ ! -d "$CORPUS" ]; then
    echo "web-scroll: corpus directory not found: $CORPUS (pass --corpus <dir>)" >&2
    exit 2
  fi
  CORPUS_ARG="$CORPUS"
else
  if [ "$CORPUS_EXPLICIT" -eq 0 ]; then
    CORPUS_ARG=""
  else
    CORPUS_ARG="$CORPUS"
  fi
fi

SERVER_PID=""
TMP_ROOT=""
NODE_STATUS=0

cleanup() {
  local code=$?
  trap - EXIT INT TERM
  set +e
  if [ -n "$SERVER_PID" ] && kill -0 "$SERVER_PID" 2>/dev/null; then
    kill "$SERVER_PID" 2>/dev/null || true
    for _ in $(seq 1 40); do
      kill -0 "$SERVER_PID" 2>/dev/null || break
      sleep 0.1
    done
    if kill -0 "$SERVER_PID" 2>/dev/null; then
      kill -KILL "$SERVER_PID" 2>/dev/null || true
    fi
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  if [ -n "$TMP_ROOT" ]; then
    if [ -f "$TMP_ROOT/chrome.pid" ]; then
      local cpid
      cpid="$(cat "$TMP_ROOT/chrome.pid" 2>/dev/null || true)"
      if [ -n "$cpid" ] && kill -0 "$cpid" 2>/dev/null; then
        kill -TERM -- "-$cpid" 2>/dev/null || kill -TERM "$cpid" 2>/dev/null || true
        sleep 0.3
        if kill -0 "$cpid" 2>/dev/null; then
          kill -KILL -- "-$cpid" 2>/dev/null || kill -KILL "$cpid" 2>/dev/null || true
        fi
      fi
    fi
    rm -rf "$TMP_ROOT"
  fi
  exit "$code"
}
trap cleanup EXIT INT TERM

TMP_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/chipbox-web-scroll.XXXXXX")"

choose_port() {
  node -e 'const net = require("node:net"); const s = net.createServer(); s.once("error", (e) => { console.error(e.message); process.exit(1); }); s.listen(0, "127.0.0.1", () => { const p = s.address().port; s.close(() => process.stdout.write(String(p))); });'
}

resolve_server_bin() {
  local dir="$1"
  if [ -x "$dir/bin/chipbox-server" ]; then
    echo "$dir/bin/chipbox-server"
  elif [ -x "$dir/chipbox-server/bin/chipbox-server" ]; then
    echo "$dir/chipbox-server/bin/chipbox-server"
  else
    echo "web-scroll: cannot find bin/chipbox-server under --dist '$dir'" >&2
    return 1
  fi
}

if [ -n "$URL" ]; then
  BASE_URL="${URL%/}"
  WAIT_FLAG=""
else
  if [ -z "$DIST_DIR" ]; then
    read -r -a GRADLE <<< "${GRADLE_CMD:-./gradlew}"
    echo "web-scroll: building web bundle + server distribution (log: $OUT/build.log)"
    if ! ( cd "$REPO_ROOT" && EMSDK="${EMSDK:-$HOME/emsdk}" "${GRADLE[@]}" \
        :apps:js:verifyWebBundle :apps:server:installDist \
        -Psage.js=true -Dorg.gradle.isolated-projects=false \
        -Dorg.gradle.configureondemand=false --no-parallel ) > "$OUT/build.log" 2>&1; then
      echo "web-scroll: build failed; tail of $OUT/build.log:" >&2
      tail -n 40 "$OUT/build.log" >&2 || true
      exit 1
    fi
    DIST_DIR="$REPO_ROOT/apps/server/build/install/chipbox-server"
  fi
  SERVER_BIN="$(resolve_server_bin "$DIST_DIR")"
  PORT="$(choose_port)"
  BASE_URL="http://127.0.0.1:$PORT"
  WAIT_FLAG="--wait-health"
  mkdir -p "$TMP_ROOT/work"
  echo "web-scroll: starting server on $BASE_URL (corpus: $CORPUS)"
  CHIPBOX_LIBRARY_DIR="$CORPUS" \
    CHIPBOX_WORK_DIR="$TMP_ROOT/work" \
    CHIPBOX_DB_PATH="$TMP_ROOT/work/library.sqlite" \
    CHIPBOX_PORT="$PORT" \
    CHIPBOX_BIND_HOST=127.0.0.1 \
    "$SERVER_BIN" > "$OUT/server.log" 2>&1 &
  SERVER_PID=$!
fi

GIT_COMMIT="$(git -C "$REPO_ROOT" rev-parse HEAD 2>/dev/null || true)"
GIT_BRANCH="$(git -C "$REPO_ROOT" rev-parse --abbrev-ref HEAD 2>/dev/null || true)"

NODE_ARGS=(
  "$SCRIPT_DIR/web-scroll/main.mjs"
  --url "$BASE_URL"
  --out "$OUT"
  --corpus "$CORPUS_ARG"
  --track-ext "$TRACK_EXT"
  --cpu-throttle "$CPU_THROTTLE"
  --seconds "$WINDOW_SECONDS"
  --repeat "$REPEAT"
  --render-timeout "$RENDER_TIMEOUT"
  --label "$LABEL"
  --chrome-bin "$CHROME_BIN"
  --tmp-dir "$TMP_ROOT"
  --git-commit "$GIT_COMMIT"
  --git-branch "$GIT_BRANCH"
)
if [ -n "$TRACK_ID" ]; then
  NODE_ARGS+=(--track-id "$TRACK_ID")
fi
if [ "$STRICT" -eq 1 ]; then
  NODE_ARGS+=(--strict)
fi
if [ "$PROFILE" -eq 1 ]; then
  NODE_ARGS+=(--profile)
fi
if [ "$PLAYING_CONTROL" -eq 1 ]; then
  NODE_ARGS+=(--playing-control)
fi
if [ -n "$WAIT_FLAG" ]; then
  NODE_ARGS+=("$WAIT_FLAG" --server-pid "$SERVER_PID")
fi

set +e
node "${NODE_ARGS[@]}"
NODE_STATUS=$?
set -e
if [ "$NODE_STATUS" -ne 0 ] && [ -n "$SERVER_PID" ] && [ -f "$OUT/server.log" ]; then
  echo "web-scroll: tail of $OUT/server.log:" >&2
  tail -n 20 "$OUT/server.log" >&2 || true
fi
exit "$NODE_STATUS"
