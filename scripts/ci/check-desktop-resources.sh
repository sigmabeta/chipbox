#!/usr/bin/env bash
#
# check-desktop-resources.sh — does the shrunk desktop app image hold the native cores and the splash?
#
# `createReleaseDistributable` succeeds without them, and the app then opens and plays nothing. The expected cores are the
# ones the build itself wrote (`chipboxHostNativeLibs`), so there is no list to keep. Every one must be in the image, the
# same file. The splash is the app's own, or in a dev build the copy that SAGE's plugin stamped with debug stripes.
# Needs both: run it after the image is built.
#
# Usage: scripts/ci/check-desktop-resources.sh
#
# Exit: 0 all there; 1 a file is missing or differs, or there is nothing to compare.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
shopt -s nullglob
cores=(apps/jvm/build/jvm-native/libs/*.so)
images=(apps/jvm/build/compose/binaries/main-release/app/*/lib/app/resources)

if [ "${#cores[@]}" -eq 0 ]; then
  echo "check-desktop-resources: FAIL — the build wrote no native cores to apps/jvm/build/jvm-native/libs" >&2
  exit 1
fi
if [ "${#images[@]}" -ne 1 ]; then
  echo "check-desktop-resources: FAIL — expected one release app image with resources, found ${#images[@]}" >&2
  exit 1
fi

# in_image <file>: the image holds this very file.
in_image() { cmp -s "$1" "${images[0]}/${1##*/}"; }

bad=0
missing() {
  echo "check-desktop-resources: FAIL — $1 is missing from the image, or is not the file the build wrote" >&2
  bad=1
}
for file in "${cores[@]}"; do
  in_image "$file" || missing "${file##*/}"
done
in_image apps/jvm/src/main/splash/splash.png ||
  in_image apps/jvm/build/generated/sage/debugStripes/splash/splash.png ||
  missing splash.png
[ "$bad" -eq 0 ] || exit 1
echo "check-desktop-resources: OK — ${#cores[@]} native cores and splash.png are in the image"
