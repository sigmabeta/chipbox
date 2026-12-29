#!/usr/bin/env bash
#
# verify-docker-release.sh — static gate for the multi-arch image + release wiring.
#
# The Docker image cannot be built on every dev box (no daemon/cmake/emsdk) and the two-architecture
# build needs QEMU, so this cheap check pins the invariants that are easy to regress:
#
#   Dockerfile
#     - build (web/WASM) stage on $BUILDPLATFORM (built once, no QEMU for Gradle/emsdk)
#     - SAGE's two-target shape: runtime-base on $TARGETPLATFORM; `smoke` and `runtime` are each
#       FROM runtime-base + one COPY (smoke from the `dist` context, runtime from `build`); only
#       smoke reads `dist`; runtime is the last stage (the default target releases build)
#     - runtime-base: glibc (no alpine), non-root, /data volume, /music convention, curl
#       healthcheck, no-auth labels
#     - the build stage's Gradle command skips both chipbox's `:native` modules and SAGE's native
#       Android modules (the build stage has no Android SDK)
#     - the image-contents check (server jar carries static/index.html + all nine WASM pairs) is in
#       scripts/ci/web-image-smoke.sh, which the CI job and both release architectures run
#     - no native library is packaged (scanning is pure Kotlin; the server does not play audio)
#     - every FROM is pinned by a manifest-list digest and keeps its tag
#       (image:tag@sha256:...), so one pin resolves linux/amd64 and linux/arm64
#     - Dockerfile ARG defaults match docker/{node,yarn,emsdk}-version (the CI pins)
#   .github/workflows/release.yml
#     - a web-image job: both linux platforms, push:false, no login/push/credentials, OCI tar
#       output, gha layer cache, QEMU for the arm64 runtime stage, and the amd64/arm64 checks
#     - the image is not uploaded as an artifact, and publish.needs includes web-image
#   .github/workflows/ci.yml
#     - the web job calls SAGE's web workflow: bundle assertion, the Dockerfile's smoke target
#       from the runner's installDist, smoked through the shared script with --require-browser (so
#       missing Node 22 or Chrome fails instead of skipping the browser audio check), emsdk outside
#       the workspace
#     - release.yml's amd64 full smoke does not pass --require-browser (its Node version is not pinned)
#     - its gradle-tasks expression runs the bundle + server tasks on every event; pull requests run
#       only the module-qualified jsNodeTest tasks for the modules with JS-only tests
#       (:cbox:web:emulators, :cbox:common:player:cache:real), and the bare jsNodeTest runs only
#       outside pull requests (main pushes and workflow_dispatch)
#     - it passes both no-Android-SDK skip properties
#     - it does not override either daemon's 4 GB JVM args and caps JS test-executable links at two
#   Dockerfile
#     - CHIPBOX_BUILD_* args carry deterministic build identity (the context has no .git)
#
# Usage: scripts/ci/verify-docker-release.sh
# Exit codes: 0 = pass, 1 = invariant broken, 2 = missing tool.

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DOCKERFILE="$ROOT/Dockerfile"
CI="$ROOT/.github/workflows/ci.yml"
RELEASE="$ROOT/.github/workflows/release.yml"
MANIFEST="$ROOT/apps/js/wasm-emulators.txt"

failures=0
fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

command -v ruby >/dev/null 2>&1 || {
  echo "ERROR: ruby is required to parse the workflow YAML" >&2
  exit 2
}
command -v python3 >/dev/null 2>&1 || {
  echo "ERROR: python3 is required for the OCI index check" >&2
  exit 2
}

for f in "$DOCKERFILE" "$CI" "$RELEASE" "$MANIFEST"; do
  [ -f "$f" ] || fail "missing $f"
done
[ "$failures" -eq 0 ] || exit 1

# ---- Dockerfile ------------------------------------------------------------
stage() {
  grep -Eq "^FROM --platform=\\\$$1 .* AS $2[[:space:]]*$" "$DOCKERFILE"
}

stage BUILDPLATFORM build || fail "build stage must be FROM --platform=\$BUILDPLATFORM"
stage TARGETPLATFORM runtime-base || fail "runtime-base stage must be FROM --platform=\$TARGETPLATFORM"

# SAGE's build-once shape (sage/.github/README.md, "The web image: build once"): smoke and runtime
# are FROM runtime-base plus exactly one COPY, only smoke reads the `dist` context, and runtime is
# last so `docker build .` (and the release workflow, which passes no target) builds from source.
python3 - "$DOCKERFILE" <<'PY'
import re
import sys

stages = []
for raw in open(sys.argv[1]).read().splitlines():
    line = raw.strip()
    if not line or line.startswith("#"):
        continue
    m = re.match(r"FROM\s+(?:--\S+\s+)*(\S+)\s+AS\s+(\S+)$", line)
    if m:
        stages.append({"base": m.group(1), "name": m.group(2), "body": []})
    elif stages:
        stages[-1]["body"].append(line)

bad = []
names = [s["name"] for s in stages]
by_name = {s["name"]: s for s in stages}
if not names or names[-1] != "runtime":
    bad.append("runtime must be the last stage (the default target)")
expected = {
    "smoke": "COPY --from=dist . /opt/chipbox",
    "runtime": "COPY --from=build /src/apps/server/build/install/chipbox-server /opt/chipbox",
}
for name, copy in expected.items():
    s = by_name.get(name)
    if s is None:
        bad.append("missing stage %s" % name)
        continue
    if s["base"] != "runtime-base":
        bad.append("%s must be FROM runtime-base" % name)
    if s["body"] != [copy]:
        bad.append("%s must hold exactly one instruction: %s" % (name, copy))
for s in stages:
    if s["name"] != "smoke" and any("--from=dist" in l for l in s["body"]):
        bad.append("only smoke may read the dist context (found in %s)" % s["name"])
for message in bad:
    sys.stderr.write("FAIL: %s\n" % message)
sys.exit(1 if bad else 0)
PY
[ $? -eq 0 ] || fail "Dockerfile does not follow the two-target (smoke/runtime) shape"

# Base images must be digest-pinned. A floating tag makes a release depend on whatever the
# registry served that day; a manifest-list digest pins the same bits for linux/amd64 and
# linux/arm64. Keep the tag in front of the digest (`image:tag@sha256:...`) so a bump is
# reviewable. The digest table + bump procedure live in docs/build.md ("Pinned base images").
# A FROM may name an earlier stage (smoke and runtime build on runtime-base); only image refs pin.
stage_names=" $(sed -nE 's/^FROM .* AS ([^[:space:]]+)[[:space:]]*$/\1/p' "$DOCKERFILE" | tr '\n' ' ')"
pins=""
while IFS= read -r line; do
  case "$line" in
    FROM\ *) ;;
    *) continue ;;
  esac
  # `read -a` splits on whitespace without pathname expansion (an image ref can never contain a
  # glob, but the array keeps the flag-skipping below readable).
  read -r -a parts <<< "${line#FROM }"
  ref=""
  for part in "${parts[@]}"; do
    case "$part" in
      --*) continue ;;
      *) ref="$part"; break ;;
    esac
  done
  if [ -z "$ref" ]; then
    fail "FROM without an image reference: $line"
    continue
  fi
  case "$stage_names" in
    *" $ref "*) continue ;;
  esac
  case "$ref" in
    *@sha256:*) ;;
    *)
      fail "FROM $ref must be digest-pinned as image:tag@sha256:... (floating tags are not reproducible)"
      continue
      ;;
  esac
  digest="${ref##*@}"
  printf '%s' "$digest" | grep -Eq '^sha256:[0-9a-f]{64}$' \
    || fail "FROM $ref has a malformed sha256 digest: $digest"
  image="${ref%@*}"
  case "${image##*/}" in
    *:*) ;;
    *) fail "FROM $ref must keep its human-readable tag (image:tag@sha256:...)" ;;
  esac
  pins="$pins$image $digest
"
done < "$DOCKERFILE"

# A bump must move every stage of an image at once: the same image:tag may not appear with two
# different digests (a half-applied bump would build the build stage from different bits than the
# runtime stage).
conflicting="$(printf '%s' "$pins" | awk 'NF == 2 { if ($1 in seen && seen[$1] != $2) print $1; seen[$1] = $2 }' | sort -u)"
[ -z "$conflicting" ] \
  || fail "the same base image is pinned to different digests: $conflicting"

# The server distribution ships no host native library: scanning parses file headers in pure Kotlin
# and the server does not play audio. Guard against reintroducing a per-arch native stage or copy.
grep -q 'lib/native' "$DOCKERFILE" && fail "Dockerfile must not package a native library (lib/native)"
grep -q 'buildHostNativeVgmstream' "$DOCKERFILE" \
  && fail "Dockerfile must not build a host native library for the server image"
# The image-contents check moved out of the Dockerfile (smoke and runtime are one COPY each) into
# the smoke script, which CI and both release architectures run against the built image.
SMOKE="$ROOT/scripts/ci/web-image-smoke.sh"
grep -q 'static/wasm' "$SMOKE" \
  || fail "web-image-smoke.sh must assert the server jar carries the WASM assets"
grep -q 'wasm-emulators.txt' "$SMOKE" \
  || fail "web-image-smoke.sh must use apps/js/wasm-emulators.txt (single source of the nine pairs)"
grep -q -- '--require-browser' "$SMOKE" \
  || fail "web-image-smoke.sh must implement --require-browser"
grep -q 'GITHUB_ACTIONS' "$SMOKE" && grep -q '::warning::' "$SMOKE" \
  || fail "web-image-smoke.sh must warn when it skips the browser smoke on GitHub Actions"
grep -q 'verify-web-bundle.sh' "$DOCKERFILE" \
  || fail "build stage must assert the built bundle (scripts/ci/verify-web-bundle.sh)"
# The build stage has no Android SDK: its Gradle command must skip both chipbox's `:native` modules
# and SAGE's native Android modules.
gradle_run="$(awk '/^RUN[[:space:]]+\.\/gradlew([[:space:]]|$)/ { p = 1 } p { print } p && $0 !~ /\\[[:space:]]*$/ { exit }' "$DOCKERFILE")"
for prop in -Pchipbox.skipNative -Psage.android.skipNative=true; do
  grep -q -- "$prop" <<< "$gradle_run" \
    || fail "Dockerfile build stage must pass $prop (the build stage has no Android SDK)"
done

# Build identity: .git is not in the build context, so the identity must come in as build args.
for name in CHIPBOX_BUILD_VERSION CHIPBOX_BUILD_VERSION_CODE CHIPBOX_BUILD_COMMIT \
            CHIPBOX_BUILD_BRANCH CHIPBOX_BUILD_TIME_MS; do
  grep -q "^ARG $name=" "$DOCKERFILE" \
    || fail "Dockerfile must declare ARG $name (deterministic build identity without .git)"
done

grep -Eqi '^FROM .*alpine' "$DOCKERFILE" && fail "runtime must be glibc (found an alpine base image)"
grep -q '^USER 10001:10001' "$DOCKERFILE" || fail "runtime must run non-root (USER 10001:10001)"
grep -Eq '^VOLUME \["/data"\]' "$DOCKERFILE" || fail "runtime must declare /data as a volume"
grep -q '^HEALTHCHECK' "$DOCKERFILE" || fail "runtime must define a HEALTHCHECK"
grep -q 'NO AUTHENTICATION' "$DOCKERFILE" || fail "image labels must carry the no-auth warning"

# The Java library path wiring + the /music convention.
grep -q 'CHIPBOX_LIBRARY_DIR=/music' "$DOCKERFILE" || fail "runtime must default the library to /music"
grep -q 'CHIPBOX_WORK_DIR=/data' "$DOCKERFILE" || fail "runtime must default the work dir to /data"

# Pins: one source shared by the image and the workflows.
for name in node yarn emsdk; do
  pin="$(cat "$ROOT/docker/$name-version" 2>/dev/null)" || fail "missing docker/$name-version"
  upper="$(echo "$name" | tr '[:lower:]' '[:upper:]')"
  grep -q "ARG ${upper}_VERSION=$pin" "$DOCKERFILE" \
    || fail "Dockerfile ARG ${upper}_VERSION must match docker/$name-version ($pin)"
done

# Nine emulators, stated once.
emulators="$(awk 'NF && $0 !~ /^#/ { n++ } END { print n + 0 }' "$MANIFEST")"
[ "$emulators" -eq 9 ] || fail "apps/js/wasm-emulators.txt must list 9 emulators (found $emulators)"

# Shell/Python syntax for the helpers wired into CI.
bash -n "$ROOT/scripts/ci/web-image-smoke.sh" || fail "scripts/ci/web-image-smoke.sh has a syntax error"
bash -n "$ROOT/scripts/ci/web.sh" || fail "scripts/ci/web.sh has a syntax error"
bash -n "$ROOT/scripts/ci/install-emsdk.sh" || fail "scripts/ci/install-emsdk.sh has a syntax error"
bash -n "$ROOT/scripts/ci/verify.sh" || fail "scripts/ci/verify.sh has a syntax error"
bash -n "$ROOT/scripts/ci/verify-no-config-git.sh" \
  || fail "scripts/ci/verify-no-config-git.sh has a syntax error"
bash -n "$ROOT/scripts/ci/verify-silent-benchmark.sh" \
  || fail "scripts/ci/verify-silent-benchmark.sh has a syntax error"
bash -n "$ROOT/scripts/ci/verify-no-android-sdk.sh" \
  || fail "scripts/ci/verify-no-android-sdk.sh has a syntax error"
bash -n "$ROOT/scripts/ci/verify-docker-release.sh" || fail "this script has a syntax error"
python3 -c 'import sys; compile(open(sys.argv[1]).read(), sys.argv[1], "exec")' \
  "$ROOT/scripts/ci/verify-oci-index.py" \
  || fail "scripts/ci/verify-oci-index.py does not compile"
python3 "$ROOT/scripts/ci/verify-oci-index.py" --self-test \
  || fail "scripts/ci/verify-oci-index.py self-test failed"

# Dockerfile RUN instructions are shell scripts. There is no Docker daemon on most dev boxes (and
# no buildx here), so syntax-check them instead of trusting a visual read. The image's stages use
# either /bin/sh or bash, and every command below is POSIX, so `sh -n` covers both.
python3 - "$DOCKERFILE" <<'PY'
import re
import subprocess
import sys

lines = open(sys.argv[1]).read().splitlines()
commands = []
i = 0
while i < len(lines):
    line = lines[i]
    if line.startswith("RUN "):
        cmd = line[4:]
        while cmd.rstrip().endswith("\\") and i + 1 < len(lines):
            i += 1
            cmd += "\n" + lines[i]
        commands.append(cmd)
    i += 1

bad = 0
for number, cmd in enumerate(commands, 1):
    result = subprocess.run(["sh", "-n"], input=cmd, text=True, capture_output=True)
    if result.returncode != 0:
        sys.stderr.write("RUN #%d has a shell syntax error:\n%s\n" % (number, result.stderr))
        bad = 1

for line_index, line in enumerate(lines):
    if not line.startswith("HEALTHCHECK "):
        continue
    # HEALTHCHECK can span a continuation line ending in `CMD ...`.
    command = line
    index = line_index
    while command.rstrip().endswith("\\") and index + 1 < len(lines):
        index += 1
        command += "\n" + lines[index]
    match = re.search(r"\bCMD\s+(.*)", command, re.S)
    if not match:
        sys.stderr.write("HEALTHCHECK has no CMD\n")
        bad = 1
        continue
    result = subprocess.run(
        ["sh", "-n"], input=match.group(1), text=True, capture_output=True
    )
    if result.returncode != 0:
        sys.stderr.write("HEALTHCHECK CMD has a shell syntax error:\n%s\n" % result.stderr)
        bad = 1

sys.exit(bad)
PY
[ $? -eq 0 ] || fail "Dockerfile RUN/HEALTHCHECK shell syntax is invalid"

# ---- workflows ------------------------------------------------------------
ruby - "$CI" "$RELEASE" <<'RUBY'
require 'yaml'

ci_path, release_path = ARGV
ci = YAML.load_file(ci_path)
release = YAML.load_file(release_path)

def job!(doc, name)
  jobs = doc['jobs'] || {}
  jobs[name] || raise("missing job: #{name}")
end

def steps(job)
  job['steps'] || []
end

def build_step(steps)
  steps.find { |s| s['uses'].to_s.start_with?('docker/build-push-action@') }
end

def check(cond, message)
  raise(message) unless cond
end

# --- web job: SAGE's web workflow, building the smoke target from the runner's dist. ---
web = job!(ci, 'web')
check(web['needs'] == 'static-analysis', 'CI web job must stay behind static-analysis')
check(web['uses'].to_s.start_with?('sigmabeta/sage/.github/workflows/web.yml@'),
      "CI web job must call SAGE's web workflow")
check((web['permissions'] || {})['contents'] == 'read',
      'CI web job must declare permissions: contents: read')
w = web['with'] || {}
check(w['verify-bundle'].to_s.include?('scripts/ci/verify-web-bundle.sh'),
      'CI web job must still assert the bundle')
check(w['verify-bundle'].to_s.include?('scripts/abrender/web-instances.mjs'),
      'CI web job must still check the emulator instances in the bundle')
expr = w['gradle-tasks'].to_s.strip
m = expr.match(/\A\$\{\{\s*github\.event_name == 'pull_request'\s*&&\s*'([^']*)'\s*\|\|\s*'([^']*)'\s*\}\}\z/)
check(!m.nil?, "CI web job's gradle-tasks must be the expression " \
  "`\${{ github.event_name == 'pull_request' && '<pr tasks>' || '<non-PR tasks>' }}` " \
  "(got #{expr.inspect})")
pr_tasks = m[1].split
non_pr_tasks = m[2].split
%w[:apps:js:verifyWebBundle :apps:server:installDist].each do |t|
  check(pr_tasks.include?(t),
        "CI web job's pull_request gradle-tasks must include #{t} (got #{pr_tasks.join(' ')})")
  check(non_pr_tasks.include?(t),
        "CI web job's non-PR gradle-tasks must include #{t} (got #{non_pr_tasks.join(' ')})")
end
check(!pr_tasks.include?(':apps:server:test') && !non_pr_tasks.include?(':apps:server:test'),
      'CI web job must not duplicate the plain-JVM :apps:server:test that the unit-test job runs')
# The unit-test job owns the default JVM/host test gate: every explicit task path, never a bare
# testDebugUnitTest selector (which would re-record Paparazzi goldens on screenshot modules).
unit_step = steps(job!(ci, 'unit-test')).find { |s| s['name'].to_s.include?('jvmTest') }
check(!unit_step.nil?, 'CI unit-test job must have a jvmTest step')
unit_run = unit_step['run'].to_s.split
%w[jvmTest buildLogicTest :cbox:android:services:api:testDebugUnitTest :testing:host-bench:test
   :apps:jvm:test :apps:server:test :apps:cli:test :apps:android:testDebugUnitTest].each do |t|
  check(unit_run.include?(t), "CI unit-test job must include #{t} (got #{unit_run.join(' ')})")
end
check(!unit_run.include?('testDebugUnitTest'),
      'CI unit-test job must not use the bare testDebugUnitTest selector')
check(non_pr_tasks.include?('jsNodeTest'),
      "CI web job's non-PR gradle-tasks (push to main / workflow_dispatch) must include jsNodeTest " \
      "(got #{non_pr_tasks.join(' ')})")
%w[:cbox:web:emulators:jsNodeTest :cbox:common:player:cache:real:jsNodeTest].each do |t|
  check(pr_tasks.include?(t),
        "CI web job's pull_request gradle-tasks must include #{t} " \
        "(got #{pr_tasks.join(' ')})")
end
check(!pr_tasks.include?('jsNodeTest'),
      "CI web job's pull_request gradle-tasks must not include the bare jsNodeTest token " \
      "(got #{pr_tasks.join(' ')})")
web_extra = w['extra-gradle-args'].to_s.split
check(web_extra.include?('-Pchipbox.skipNative'),
      'CI web job must build with -Pchipbox.skipNative')
check(web_extra.include?('-Psage.android.skipNative=true'),
      'CI web job must build with -Psage.android.skipNative=true (no Android SDK, like the Dockerfile)')
check(!web_extra.any? { |a| a =~ /\A-[DP](?:org\.gradle\.jvmargs|kotlin\.daemon\.jvmargs)(?:=|\z)/ },
      'CI web job must not override the daemon JVM args: both are capped at 4 GB in gradle.properties')
check(web_extra.include?('-Psage.js.testLinkParallelism=2'),
      'CI web job must cap concurrent JS test-executable links at two ' \
      '(-Psage.js.testLinkParallelism=2) so peak heap fits the 4 GB Kotlin daemon')
check(w['extra-gradle-args'].to_s.split.include?('-Pkotlin.incremental.js.ir=false'),
      "CI web job must disable Kotlin/JS IR incremental linking (-Pkotlin.incremental.js.ir=false), " \
      'whose per-executable caches a fresh runner never reuses')
check(w['image-dockerfile'] == 'Dockerfile', 'CI web job must build the image')
check(w['image-target'].nil? || w['image-target'] == 'smoke',
      "CI web job must build the Dockerfile's smoke target")
check(w['image-dist-path'] == 'apps/server/build/install/chipbox-server',
      'CI web job must pass the chipbox-server installDist as the dist context')
check(w['image-platform'].nil? || w['image-platform'] == 'linux/amd64',
      'CI web job must build linux/amd64')
check(w['image-smoke'].to_s.include?('scripts/ci/web-image-smoke.sh'),
      'CI web job must smoke through scripts/ci/web-image-smoke.sh')
check(w['image-smoke'].to_s.split.include?('--require-browser'),
      'CI web job must pass --require-browser so a missing Node 22/Chrome fails the smoke')
check(w['tool-cache-key-files'].to_s.include?('docker/emsdk-version'),
      'CI web job must key the emsdk cache on docker/emsdk-version')
check(w['tool-cache-path'].to_s.start_with?('~/'),
      'CI web job must keep emsdk outside the workspace (Docker context, distribution)')

# --- release web-image job: both arches, OCI tar, no registry. ---
# Psych parses the unquoted `on:` key as boolean true, so accept either spelling.
triggers = release['on'] || release[true] || {}
check(triggers['push'].to_s.include?('tags'),
      'release workflow must build the image on tag pushes')

img = job!(release, 'web-image')
check(img['if'].nil?,
      'release web-image job must run on a tag push (no job-level if)')
check((img['permissions'] || {})['contents'] == 'read',
      'release web-image job must declare permissions: contents: read')
# The one exception is the Telemetry write token: the browser app serves it in telemetry-config.js,
# so it is public once deployed, and it grants writes to the collector only. No credential may
# reach this job.
check(!img.to_s.gsub('secrets.TELEMETRY_TOKEN', '').include?('secrets.'),
      'release web-image job must not consume credentials/secrets (only the Telemetry write token)')
check(!steps(img).any? { |s| s['uses'].to_s.include?('docker/login-action') },
      'release web-image job must not log in to a registry')

img_steps = steps(img)
check(img_steps.any? { |s| s['uses'].to_s.start_with?('docker/setup-qemu-action@') },
      'release web-image job must register QEMU for the arm64 runtime stage (setup-qemu-action)')
check(img_steps.any? { |s| s['uses'].to_s.start_with?('docker/setup-buildx-action@') },
      'release web-image job must set up buildx')

multi = img_steps.find do |s|
  s['uses'].to_s.start_with?('docker/build-push-action@') &&
    s.dig('with', 'platforms').to_s.include?(',')
end
check(!multi.nil?, 'release web-image job must build more than one platform in one build')
multi_with = multi['with'] || {}
platforms = multi_with['platforms'].to_s.delete(' ').split(',').sort
check(platforms == %w[linux/amd64 linux/arm64],
      "release build must target linux/amd64 + linux/arm64 (got #{platforms.join(',')})")
check(multi_with['push'] == false, 'release build must not push')
check(multi_with['outputs'].to_s.include?('type=oci'),
      'multi-arch release output must be an OCI archive (type=oci)')
check(multi_with['load'] != true, 'a multi-platform build cannot be --loaded')
check(multi_with['cache-from'].to_s.include?('type=gha'),
      'release build must import a gha layer cache')
check(multi_with['cache-to'].to_s.include?('type=gha'),
      'release build must export a gha layer cache')
check(multi_with['build-args'].to_s.include?('EMSDK_VERSION='),
      'release build must pass the pinned EMSDK_VERSION')
check(multi_with['build-args'].to_s.include?('CHIPBOX_BUILD_VERSION='),
      'release build must pass the checkout build identity (CHIPBOX_BUILD_VERSION)')
check(img_steps.any? { |s| s.dig('run').to_s.include?('mkdir -p build') },
      'release job must create the OCI output directory before the build')

check(img_steps.any? { |s| s.dig('run').to_s.include?('verify-oci-index.py') },
      'release job must verify the OCI archive contains both platforms')
check(img_steps.any? do |s|
  run = s.dig('run').to_s
  run.include?('web-image-smoke.sh') && run.include?('--contents-only') && run.include?('arm64')
end, 'release job must verify the arm64 image contents')
check(img_steps.any? do |s|
  run = s.dig('run').to_s
  run.include?('web-image-smoke.sh') && run.include?('amd64') && !run.include?('--contents-only') &&
    !run.include?('--require-browser')
end, 'release job must run the amd64 image smoke without --require-browser (its Node version is not pinned)')

# No push anywhere in the release workflow's container job.
check(!img.to_s.include?('docker push') && !img.to_s.include?('--push'),
      'release image job must not push')
# The image is built and verified, not published: no registry push and no artifact upload.
check(!img_steps.any? { |s| s['uses'].to_s.include?('upload-artifact') },
      'release web image job must not upload/publish the OCI archive')
publish = job!(release, 'publish')
check(Array(publish['needs']).include?('web-image'),
      'release publish must need web-image, so a failed image build blocks the release')

puts 'Workflow wiring OK: web-job amd64 smoke (module-qualified jsNodeTest on PRs, full jsNodeTest outside PRs) + release amd64/arm64 OCI build, no registry/public artifact'
RUBY
[ $? -eq 0 ] || failures=$((failures + 1))

if [ "$failures" -ne 0 ]; then
  echo "Docker/release invariants FAILED ($failures check(s))" >&2
  exit 1
fi

echo "Docker/release invariants OK: platform stages, both arches, no push, no native lib, pins, digest-pinned bases"
