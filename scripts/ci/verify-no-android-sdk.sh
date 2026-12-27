#!/usr/bin/env bash
#
# verify-no-android-sdk.sh — fail if the Dockerfile's Gradle command cannot configure without an
# Android SDK.
#
# The Docker image's `build` stage has no Android SDK and relies on its Gradle flags to skip the
# native Android modules. CI's runner has an SDK and its web job builds only the Dockerfile's `smoke`
# target from a distribution built on the runner, so a missing skip flag would pass CI and break only
# the default (from-source) image build.
#
# This gate proves that the build stage's Gradle command configures without an SDK, not that every
# task runs without one: it copies the tracked files that exist in the working tree (submodule
# included, symlinks kept, untracked files excluded, tracked files deleted from the working tree left
# out) without `.git` or `local.properties` into a temporary folder, unsets ANDROID_HOME and
# ANDROID_SDK_ROOT, and runs the Gradle command extracted from the Dockerfile with `--dry-run`.
# Configuration still resolves every project, so a native Android module that is not skipped fails
# here with "SDK location not found". A dry run resolves no toolchains, so node, yarn and emsdk are
# not needed.
#
# Usage: scripts/ci/verify-no-android-sdk.sh
# Exit codes: 0 = pass, 1 = the Dockerfile's build command failed to configure without an SDK,
# 2 = bad setup.

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

command -v git >/dev/null 2>&1 || { echo "ERROR: git is required" >&2; exit 2; }
command -v tar >/dev/null 2>&1 || { echo "ERROR: tar is required" >&2; exit 2; }
command -v mktemp >/dev/null 2>&1 || { echo "ERROR: mktemp is required" >&2; exit 2; }

work="$(mktemp -d "${TMPDIR:-/tmp}/chipbox-no-android-sdk.XXXXXX")" || exit 2
trap 'rm -rf "$work"' EXIT
src="$work/src"
mkdir -p "$src"

# Copy the tracked working-tree files (the sage submodule included) that still exist, keeping
# symlinks and leaving untracked files out. `.git` is not tracked, so the copy has none; .dockerignore
# excludes it from the real build context too. A tracked path deleted in the working tree is skipped
# instead of making tar fail.
if ! (cd "$ROOT" && git ls-files -z --recurse-submodules | while IFS= read -r -d '' f; do
  if [ -e "$f" ] || [ -L "$f" ]; then printf '%s\0' "$f"; fi
done | tar --null -T - -cf "$work/src.tar"); then
  echo "ERROR: failed to list or archive the tracked files" >&2
  exit 2
fi
tar -xf "$work/src.tar" -C "$src" \
  || { echo "ERROR: failed to extract the tracked files into $src" >&2; exit 2; }

if [ ! -f "$src/Dockerfile" ]; then
  echo "ERROR: the copy is missing the Dockerfile" >&2
  exit 2
fi
if [ -e "$src/.git" ] || [ -e "$src/local.properties" ]; then
  echo "ERROR: the copy must have neither .git nor local.properties" >&2
  exit 2
fi

# The Dockerfile's build-stage Gradle command, continuation lines joined and `RUN ` stripped.
gradle_cmd="$(awk '
  /^RUN[[:space:]]+\.\/gradlew([[:space:]]|$)/ {
    line = $0
    sub(/^RUN[[:space:]]+/, "", line)
    out = ""
    while (1) {
      cont = 0
      if (line ~ /\\[[:space:]]*$/) {
        cont = 1
        sub(/\\[[:space:]]*$/, "", line)
      }
      gsub(/^[[:space:]]+|[[:space:]]+$/, "", line)
      out = (out == "" ? line : out " " line)
      if (!cont || (getline line) <= 0) break
    }
    print out
    exit
  }
' "$src/Dockerfile")"
if [ -z "$gradle_cmd" ]; then
  echo "ERROR: no RUN ./gradlew command found in the Dockerfile" >&2
  exit 2
fi
read -r -a gradle_args <<< "$gradle_cmd"
if [ "${gradle_args[0]}" != "./gradlew" ] || [ "${#gradle_args[@]}" -lt 2 ]; then
  echo "ERROR: could not parse the Dockerfile's Gradle command: $gradle_cmd" >&2
  exit 2
fi

# No Android SDK: the copied tree has no local.properties, and the build stage's environment has
# neither variable. --no-daemon comes from the Dockerfile command itself, so a warm daemon cannot
# carry an SDK location from an earlier build.
unset ANDROID_HOME ANDROID_SDK_ROOT

log="$work/gradle.log"
start=$SECONDS
(cd "$src" && ./gradlew "${gradle_args[@]:1}" --dry-run --console=plain) >"$log" 2>&1
rc=$?
elapsed=$((SECONDS - start))
if [ "$rc" -eq 0 ]; then
  echo "no-android-sdk OK: the Dockerfile's Gradle command configures without an Android SDK (${elapsed}s)"
  exit 0
fi

echo "FAIL: the Dockerfile's Gradle command failed without an Android SDK (exit $rc, ${elapsed}s)" >&2
echo "command: ${gradle_args[*]} --dry-run" >&2
echo "relevant output:" >&2
tail -n 80 "$log" | sed 's/^/    /' >&2
exit 1
