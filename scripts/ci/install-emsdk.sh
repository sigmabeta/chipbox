#!/usr/bin/env bash
#
# install-emsdk.sh — install and activate the pinned Emscripten SDK for the web build.
#
# CI's web job runs this as SAGE's web workflow `pre-build`, after the workflow restores its
# `tool-cache-path` (~/emsdk, keyed on docker/emsdk-version). A restored tree is only activated; a
# cache miss clones and installs first. Activation runs every time so the tree's .emscripten config
# matches the current path.
#
# emsdk lives in $HOME, outside the workspace, so it can never land in the Docker build context or
# the uploaded server distribution.
#
# Usage: scripts/ci/install-emsdk.sh
#
# Environment:
#   EMSDK         where to install (default: $HOME/emsdk)
#   GITHUB_ENV    when set (Actions), EMSDK is exported there for the Gradle step

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="$(head -n 1 "$ROOT/docker/emsdk-version" | tr -d '[:space:]')"
[ -n "$VERSION" ] || { echo "docker/emsdk-version is empty" >&2; exit 1; }
DIR="${EMSDK:-$HOME/emsdk}"

if [ ! -x "$DIR/upstream/emscripten/emcc" ]; then
  git clone --depth 1 --branch "$VERSION" https://github.com/emscripten-core/emsdk.git "$DIR"
  "$DIR/emsdk" install "$VERSION"
fi
"$DIR/emsdk" activate "$VERSION"
test -x "$DIR/upstream/emscripten/emcc"
# vgm's CMake configure needs Emscripten's zlib port already built (find_package(ZLIB) looks in the
# SDK's sysroot). Without this it only exists once some emulator's emcc compile has built it, which
# never happens when every build*Wasm task comes from the build cache. A no-op when already built.
"$DIR/upstream/emscripten/embuilder" build zlib

if [ -n "${GITHUB_ENV:-}" ]; then
  echo "EMSDK=$DIR" >> "$GITHUB_ENV"
fi
echo "emsdk $VERSION active at $DIR"
