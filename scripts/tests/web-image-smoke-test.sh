#!/usr/bin/env bash
#
# web-image-smoke-test.sh — tests for scripts/ci/web-image-smoke.sh's browser-smoke gate without
# Docker, Node or Chrome. Stubs docker/unzip/curl/node and a fake CHROME_BIN, and runs the script
# against a copy of itself + the real wasm manifest in a scratch tree with a restricted PATH, so no
# real Chrome can leak into the "no Chrome" cases.
#
# Usage: /bin/bash scripts/tests/web-image-smoke-test.sh
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
# shellcheck source=/dev/null
. "$REPO/sage/scripts/app-test/harness.sh"

app_test_init "$REPO"

CASE="$APP_TEST_TMP/web-image-smoke"
ROOT="$CASE/root"
BIN="$CASE/bin"
NODE_BIN="$CASE/node-bin"
SCRIPT="$ROOT/scripts/ci/web-image-smoke.sh"
MANIFEST="$ROOT/apps/js/wasm-emulators.txt"
STUB_LOG="$CASE/stub.log"
CHROME="$CASE/fake-chrome"

mkdir -p "$ROOT/scripts/ci" "$ROOT/apps/js" "$BIN" "$NODE_BIN"
cp "$REPO/scripts/ci/web-image-smoke.sh" "$SCRIPT"
cp "$REPO/apps/js/wasm-emulators.txt" "$MANIFEST"

printf '#!/bin/bash\nexit 0\n' >"$CHROME"
chmod +x "$CHROME"

# Only the core utilities the script (and the stubs) call; no node or Chrome on PATH except through
# the node stub dir.
link_tool() {
  local name="$1" path
  path="$(type -P "$name" 2>/dev/null || true)"
  if [ -z "$path" ]; then
    echo "FAIL: test setup cannot find $name on PATH" >&2
    exit 1
  fi
  ln -s "$path" "$BIN/$name"
}
for tool in echo cat chmod dirname grep mkdir mktemp rm seq sleep xargs; do
  link_tool "$tool"
done

cat >"$BIN/docker" <<'EOF'
#!/bin/bash
echo "docker $*" >>"${STUB_LOG:-/dev/null}"
cmd="${1:-}"
shift || true
case "$cmd" in
  info) exit 0 ;;
  image)
    if [ "${1:-}" = "inspect" ]; then echo amd64; exit 0; fi
    exit 1
    ;;
  create) echo cid-stub; exit 0 ;;
  cp)
    dest="$2"
    mkdir -p "$dest/lib" "$dest/bin"
    : >"$dest/lib/server.jar"
    printf '#!/bin/sh\nexit 0\n' >"$dest/bin/chipbox-server"
    chmod +x "$dest/bin/chipbox-server"
    exit 0
    ;;
  rm|run|logs) exit 0 ;;
esac
exit 0
EOF

cat >"$BIN/unzip" <<'EOF'
#!/bin/bash
echo "static/index.html"
echo "static/chipbox.js"
echo "static/build-info.js"
echo "static/chipbox-worker.js"
while IFS='|' read -r dir output display; do
  [ -z "$dir" ] && continue
  case "$dir" in \#*) continue ;; esac
  echo "static/wasm/$output.js"
  echo "static/wasm/$output.wasm"
done <"$STUB_MANIFEST"
EOF

cat >"$BIN/curl" <<'EOF'
#!/bin/bash
out=""
url=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) shift; out="${1:-}" ;;
    -*) ;;
    *) url="$1" ;;
  esac
  shift
done
case "$url" in
  */api/health)
    if [ -n "$out" ] && [ "$out" != /dev/null ]; then
      printf '{"ok":true}\n' >"$out"
    fi
    ;;
esac
exit 0
EOF

cat >"$NODE_BIN/node" <<'EOF'
#!/bin/bash
if [ "${1:-}" = "-e" ]; then
  if [ "${STUB_NODE_WEBSOCKET:-1}" = "1" ]; then exit 0; else exit 1; fi
fi
echo "node CHROME_BIN=${CHROME_BIN:-} $*" >>"${STUB_LOG:-/dev/null}"
exit 0
EOF

chmod +x "$BIN/docker" "$BIN/unzip" "$BIN/curl" "$NODE_BIN/node"

BOTH_PATH="$BIN:$NODE_BIN"

# run_smoke <args…>: run the script with the environment selected by the SMOKE_* globals below.
# Sets RC, OUT, ERR.
run_smoke() {
  OUT="$(env -i \
    PATH="$SMOKE_PATH" \
    HOME="$HOME" \
    TMPDIR="${TMPDIR:-/tmp}" \
    STUB_MANIFEST="$MANIFEST" \
    STUB_LOG="$STUB_LOG" \
    STUB_NODE_WEBSOCKET="$SMOKE_NODE_WS" \
    CHROME_BIN="$SMOKE_CHROME" \
    GITHUB_ACTIONS="$SMOKE_GH" \
    /bin/bash "$SCRIPT" "$@" 2>"$APP_TEST_TMP/stderr.txt")"
  RC=$?
  ERR="$(cat "$APP_TEST_TMP/stderr.txt")"
}

# Required browser + both present: passes and runs the tone smoke.
: >"$STUB_LOG"
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="$CHROME" SMOKE_NODE_WS=1 SMOKE_GH=true
run_smoke image --require-browser
assert_rc "required + present: exit 0" 0 "$RC"
assert_contains "required + present: announced" "$OUT" "Browser smoke: emulator worker render + stereo audio output"
assert_contains "required + present: runs smoke" "$(cat "$STUB_LOG")" "web-worker-smoke.mjs"
assert_contains "required + present: --tone" "$(cat "$STUB_LOG")" "--tone"
assert_contains "required + present: --contexts" "$(cat "$STUB_LOG")" "--contexts"
assert_contains "required + present: CHROME_BIN passed" "$(cat "$STUB_LOG")" "CHROME_BIN=$CHROME"
assert_not_contains "required + present: no warning" "$OUT" "::warning::"
assert_contains "required + present: passed" "$OUT" "Web image smoke passed"

# Required + no Chrome: exit 1 naming Chrome, smoke not run.
: >"$STUB_LOG"
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="" SMOKE_NODE_WS=1 SMOKE_GH=true
run_smoke image --require-browser
assert_rc "required + no Chrome: exit 1" 1 "$RC"
assert_contains "required + no Chrome: names Chrome" "$ERR" "Chrome not found (set CHROME_BIN)"
assert_not_contains "required + no Chrome: does not blame Node" "$ERR" "Node"
assert_not_contains "required + no Chrome: smoke not run" "$(cat "$STUB_LOG")" "web-worker-smoke.mjs"

# Required + old Node (no global WebSocket): exit 1 naming Node.
: >"$STUB_LOG"
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="$CHROME" SMOKE_NODE_WS=0 SMOKE_GH=true
run_smoke image --require-browser
assert_rc "required + old Node: exit 1" 1 "$RC"
assert_contains "required + old Node: names Node" "$ERR" "Node with WebSocket not found"
assert_not_contains "required + old Node: does not blame Chrome" "$ERR" "Chrome not found"

# Required + no Node at all: exit 1 naming Node.
SMOKE_PATH="$BIN" SMOKE_CHROME="$CHROME" SMOKE_NODE_WS=1 SMOKE_GH=""
run_smoke image --require-browser
assert_rc "required + no Node: exit 1" 1 "$RC"
assert_contains "required + no Node: names Node" "$ERR" "Node with WebSocket not found"

# Required + both missing: exit 1 naming both.
SMOKE_PATH="$BIN" SMOKE_CHROME="" SMOKE_NODE_WS=1 SMOKE_GH=""
run_smoke image --require-browser
assert_rc "required + both missing: exit 1" 1 "$RC"
assert_contains "required + both missing: names Node" "$ERR" "Node with WebSocket not found"
assert_contains "required + both missing: names Chrome" "$ERR" "Chrome not found (set CHROME_BIN)"

# Not required + no Chrome: passes, skips, and prints no warning off GitHub Actions.
: >"$STUB_LOG"
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="" SMOKE_NODE_WS=1 SMOKE_GH=""
run_smoke image
assert_rc "no Chrome, not required: exit 0" 0 "$RC"
assert_contains "no Chrome, not required: skip line" "$ERR" "Browser smoke skipped: Chrome not found (set CHROME_BIN)"
assert_not_contains "no Chrome, not required: no warning off Actions" "$OUT" "::warning::"
assert_not_contains "no Chrome, not required: smoke not run" "$(cat "$STUB_LOG")" "web-worker-smoke.mjs"
assert_contains "no Chrome, not required: passed" "$OUT" "Web image smoke passed"

# Not required + no Chrome on GitHub Actions: passes and warns.
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="" SMOKE_NODE_WS=1 SMOKE_GH=true
run_smoke image
assert_rc "no Chrome, Actions: exit 0" 0 "$RC"
assert_contains "no Chrome, Actions: warning" "$OUT" \
  "::warning::Browser smoke skipped: Chrome not found (set CHROME_BIN)"

# Not required + old Node on GitHub Actions: passes and warns naming Node.
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="$CHROME" SMOKE_NODE_WS=0 SMOKE_GH=true
run_smoke image
assert_rc "old Node, Actions: exit 0" 0 "$RC"
assert_contains "old Node, Actions: warning" "$OUT" \
  "::warning::Browser smoke skipped: Node with WebSocket not found"

# Not required + browser present: still runs the smoke.
: >"$STUB_LOG"
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="$CHROME" SMOKE_NODE_WS=1 SMOKE_GH=true
run_smoke image
assert_rc "browser present, not required: exit 0" 0 "$RC"
assert_contains "browser present, not required: runs smoke" "$(cat "$STUB_LOG")" "web-worker-smoke.mjs"
assert_not_contains "browser present, not required: no warning" "$OUT" "::warning::"

# Usage names --require-browser; an unknown option is usage (exit 2).
SMOKE_PATH="$BOTH_PATH" SMOKE_CHROME="" SMOKE_NODE_WS=1 SMOKE_GH=""
run_smoke image --bogus
assert_rc "unknown option: exit 2" 2 "$RC"
assert_contains "unknown option: usage names --require-browser" "$ERR" "[--require-browser]"

app_test_summary
