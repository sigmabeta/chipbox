#!/usr/bin/env bash
#
# check-r8-keepnames.sh — fail when the release R8 mapping shows a first-party class renamed.
#
# `-keepnames class net.sigmabeta.**` (apps/android/proguard-rules.pro) keeps first-party class names
# because SAGE's StackTagHatchet derives a log tag from the name of the class on the calling frame:
# that name is an error event's `operation` and the `tag` of a crash report's recent_errors. A renamed
# class turns both into gibberish (`gf4`, `co3`) and nothing else notices — the build stays green and
# only the telemetry fields silently degrade. This check reads the mapping the release build wrote and
# fails when the keep rule stops holding.
#
# A mapping's class lines start in column 0 as `original.Name -> mapped.Name:`; member and field lines
# are indented. A first-party class is compliant when its target is its own name, or when R8 left no
# class to name: it dropped the class (target `R8$$REMOVED$$CLASS$$<n>`) or synthesized it (the
# original contains `$$ExternalSynthetic`). Anything else is a renamed class and fails the check.
#
# Usage:
#   scripts/ci/check-r8-keepnames.sh                   # every mapping the release build wrote
#   scripts/ci/check-r8-keepnames.sh <mapping.txt[.gz]>…  # the given mapping(s)
#
# The input is read as gzip or plain text by its first bytes, whatever the file is called.
#
# Exit: 0 no first-party class renamed; 1 one or more renamed (each printed, the first 20 in full, with
# their file and a count); 2 a usage or read error (a named file that is missing or is not a mapping);
# 3 no mapping to check — the release build has not run, so there is nothing to gate.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RELEASE_DIR="apps/android/build/outputs/release-apks"
FIRST_PARTY="net.sigmabeta."
# The same prefix as a grep pattern: the dots are literal, so `.` in a class name cannot widen it.
FIRST_PARTY_RE="^${FIRST_PARTY//./\\.}"
MAX_LISTED=20

usage() {
  echo "usage: scripts/ci/check-r8-keepnames.sh [<mapping.txt[.gz]>…]" >&2
}

# is_gzip <file>: the file starts with gzip's magic bytes (1f 8b), however it is named.
is_gzip() {
  [ "$(od -An -tx1 -N2 -- "$1" 2>/dev/null | tr -d ' \n')" = "1f8b" ]
}

# check_mapping <file>: read one mapping, add its counts to the totals, and record each renamed class in
# `offending` as "<file>: <original> -> <target>". Returns 2 when the file cannot be read as a mapping.
check_mapping() {
  local file="$1" plain= tmp= line orig rest target candidates rc=0
  if ! is_gzip "$file"; then
    plain="$file"
  else
    tmp="$(mktemp "${TMPDIR:-/tmp}/chipbox-r8-mapping.XXXXXX")"
    if ! gzip -dc -- "$file" >"$tmp" 2>/dev/null; then
      rm -f -- "$tmp"
      echo "error: cannot decompress $file" >&2
      return 2
    fi
    plain="$tmp"
  fi

  # A full mapping is half a million lines and only a few thousand are first-party, so grep takes the
  # prefix and bash reads the rest a line at a time (the only line splitter bash 3.2 has).
  candidates="$(grep -a -- "$FIRST_PARTY_RE" "$plain")" || rc=$?
  if [ "$rc" -gt 1 ]; then
    echo "error: cannot read $file" >&2
    [ -z "$tmp" ] || rm -f -- "$tmp"
    return 2
  fi

  local seen_here=0
  while IFS= read -r line; do
    # Only a class line is a class: it starts in column 0 with the first-party prefix and ends with the
    # target's colon. An indented member line that mentions a first-party type is not one.
    case "$line" in
      "$FIRST_PARTY"*" -> "*) ;;
      *) continue ;;
    esac
    orig="${line%% -> *}"
    rest="${line#* -> }"
    case "$rest" in
      *:) ;;
      *) continue ;;
    esac
    target="${rest%:}"

    seen_here=$((seen_here + 1))
    checked=$((checked + 1))
    [ "$target" = "$orig" ] && continue
    case "$target" in
      'R8$$REMOVED$$CLASS$$'*) removed=$((removed + 1)); continue ;;
    esac
    case "$orig" in
      *'$$ExternalSynthetic'*) synthesized=$((synthesized + 1)); continue ;;
    esac
    renamed=$((renamed + 1))
    if [ "$renamed" -le "$MAX_LISTED" ]; then
      offending+=("$file: $orig -> $target")
    fi
  done <<<"$candidates"

  [ -z "$tmp" ] || rm -f -- "$tmp"

  if [ "$seen_here" -eq 0 ]; then
    echo "error: no $FIRST_PARTY class line in $file — is it an R8 mapping?" >&2
    return 2
  fi
  return 0
}

checked=0
removed=0
synthesized=0
renamed=0
offending=()

if [ "$#" -eq 0 ]; then
  # The release task names its mapping by version, so there may be more than one from earlier builds.
  shopt -s nullglob
  set -- "$ROOT/$RELEASE_DIR"/chipbox-*-mapping.txt "$ROOT/$RELEASE_DIR"/chipbox-*-mapping.txt.gz
  if [ "$#" -eq 0 ]; then
    echo "check-r8-keepnames: no mapping under $RELEASE_DIR — build the release APKs first" >&2
    exit 3
  fi
fi

for mapping in "$@"; do
  if [ ! -f "$mapping" ] || [ ! -r "$mapping" ]; then
    echo "error: not a readable mapping file: $mapping" >&2
    usage
    exit 2
  fi
done

for mapping in "$@"; do
  check_mapping "$mapping" || exit $?
done

if [ "$renamed" -eq 0 ]; then
  echo "check-r8-keepnames: OK — $checked first-party class(es) checked in $# mapping(s); $removed removed, $synthesized synthesized, none renamed"
  exit 0
fi

echo "check-r8-keepnames: FAIL — $renamed first-party class(es) renamed; the keepnames rule in apps/android/proguard-rules.pro is not holding:" >&2
for line in "${offending[@]}"; do
  echo "  $line" >&2
done
if [ "$renamed" -gt "$MAX_LISTED" ]; then
  echo "  … and $((renamed - MAX_LISTED)) more" >&2
fi
echo "check-r8-keepnames: $renamed of $checked first-party class(es) renamed" >&2
exit 1
