# Build from source

A modern, fully multiplatform Kotlin stack.

- **Kotlin Multiplatform** — shared code across Android and JVM
- **Compose Multiplatform** — one UI for both targets
- **Metro** — compile-time dependency injection
- **Voyager** — navigation
- **Kotlin Coroutines** — playback pipeline and async work
- **JNI emulator cores** — native chip emulation

## Android

Clone with the `sage` submodule and assemble a debug APK:

```sh
git clone --recurse-submodules git@github.com:sigmabeta/chipbox.git
cd chipbox
./gradlew :apps:android:assembleDebug
```

Already cloned without submodules? Initialize it first:

```sh
git submodule update --init --recursive
```

Install a debug build to a connected device:

```sh
./gradlew :apps:android:installDebug
```

## Desktop (JVM)

Native emulator cores are host-built via CMake. On Linux this runs natively:

```sh
./gradlew :apps:jvm:run
```

Package a distributable archive:

```sh
./gradlew :apps:jvm:installDist   # or distZip / distTar
```

### Windows (cross-compiled)

A Windows distribution is cross-compiled from Linux with the MinGW-w64 toolchain
(all nine cores, as fully static `.dll`s). Install the cross toolchain
(`mingw-w64` + a static MinGW zlib) and point at a Windows JDK for the win32 JNI
headers:

```sh
./gradlew :apps:jvm:distZip -Pchipbox.jvm.nativeTarget=windows-x64 \
  -Pchipbox.jvm.nativeJdk=/path/to/windows-jdk
```

### macOS (Apple Silicon)

On a macOS host the cores build natively to `.dylib`, so `./gradlew :apps:jvm:run`
works as on Linux. Package an installer image with jpackage:

```sh
./gradlew :apps:jvm:packageReleaseDmg
```

This is the shrunk package that releases publish; `packageDmg` builds it unshrunk.

The `.dmg` is Apple Silicon (arm64) only and currently ships **unsigned** —
Gatekeeper will warn on first launch (right-click → Open, or
`xattr -dr com.apple.quarantine`). Signing and notarization are still a TODO.

## Release signing

Release and nightly builds are signed with `chipbox.jks` (committed) when the
`CHIPBOX_KEY_ALIAS`, `CHIPBOX_KEYSTORE_PASSWORD`, and `CHIPBOX_KEY_PASSWORD`
environment variables are set (GitHub Actions secrets). A release or nightly build
without them fails in `preReleaseBuild`, naming what is missing, rather than ship a
development-signed APK; a dev build (local, CI checks) falls back to debug signing.

## Web app (Docker)

The self-hosted browser app ships as a multi-stage image: the Kotlin/JS bundle and
all nine Emscripten emulators are built on `$BUILDPLATFORM` (the `build` stage),
and a non-root glibc JRE 25 runtime (`runtime-base`) serves both on
`$TARGETPLATFORM`. The server ships no host native library — scanning parses
headers in pure Kotlin and the server does not play audio. The `sage` submodule
is a build input:

```sh
git submodule update --init --recursive
```

Build and run the host architecture:

```sh
docker build -t chipbox-server:dev .
docker run --rm -p 127.0.0.1:8080:8080 \
  -v /path/to/music:/music:ro -v chipbox-data:/data chipbox-server:dev
```

`/music` is read-only; `/data` holds the SQLite DB + RSN extraction work dir and
must be writable by uid `10001` (a bind mount needs an explicit `chown`).
**There is no authentication**: loopback or a trusted LAN only.

### Browser playback requires a secure context

The browser speaker is an `AudioWorklet`, and browsers expose `AudioWorklet` only
on **secure origins**. `http://localhost` and `http://127.0.0.1` qualify; a plain
`http://` URL to a LAN host does **not**. In that case the server still scans and
render-ahead caches tracks, and the UI still browses the library, but
`AudioContext.audioWorklet` is `undefined`, so playback can never start. The web
client detects this at startup and shows an **"Audio playback needs a secure
connection"** notification on Home.

For LAN access, terminate TLS in front of the container (Caddy/nginx with a
certificate for the host, either trusted or self-signed accepted once), or use an
SSH tunnel and browse through `localhost`:

```sh
ssh -L 8080:127.0.0.1:8080 your-nas
# then open http://localhost:8080
```

Do not expose the plain-HTTP port beyond the trusted LAN.

### Two targets: build once in CI

The `Dockerfile` follows SAGE's build-once convention (SAGE's `.github/README.md`,
"The web image: build once"). `runtime-base` holds everything the running image
needs except the server distribution; two targets add it with one `COPY` each:

- `runtime` (the last stage, so the default target) copies the distribution from
  the `build` stage, which compiles everything from source. Releases and every
  plain `docker build .` use it.
- `smoke` copies a distribution built outside Docker, passed as the `dist` build
  context. BuildKit never starts the `build` stage for it. CI's `web` job (SAGE's
  reusable `web.yml`) builds the WASM, the bundle and `installDist` once on the
  runner, then builds this target from that output and smokes it, instead of
  rebuilding everything inside Docker with a cold Gradle cache.

To reproduce CI's image locally from an existing `installDist`:

```sh
docker buildx build --target smoke \
  --build-context dist=apps/server/build/install/chipbox-server \
  --platform linux/amd64 --load -t chipbox-server:ci .
scripts/ci/web-image-smoke.sh chipbox-server:ci --platform linux/amd64
```

(`scripts/ci/verify.sh --web-image` does the Gradle build and these two steps.)
The check that the server jar carries `index.html` and all nine WASM pairs lives
in `web-image-smoke.sh`, which runs against both targets: CI's smoke image and the
release job's amd64 and arm64 images. The full smoke also runs
`web-worker-smoke.mjs --tone` and `--contexts` when Node 22 (global WebSocket) and Chrome are
available; CI's web job passes `--require-browser` so a missing either fails the
job, while local runs and the release amd64 smoke leave it off (the release
runner's Node version is not pinned): they run the browser checks too, and skip
them only where either is missing, with a GitHub `::warning::` on Actions.

### Both architectures (no registry)

`--load` accepts one platform at a time, so a two-arch build is written as an OCI
archive. On an amd64 host, register arm64 binfmt once (Docker Desktop already
does this); the arm64 `runtime-base` then runs the small JRE + distribution layer
under QEMU, while the expensive Gradle/emsdk `build` stage still runs once on the
build host:

```sh
docker run --privileged --rm tonistiigi/binfmt --install arm64
docker buildx create --name chipbox --driver docker-container --use

mkdir -p build
docker buildx build --platform linux/amd64,linux/arm64 \
  --output type=oci,dest=build/chipbox-server-multiarch.tar \
  --cache-from type=local,src=.docker-cache \
  --cache-to type=local,dest=.docker-cache,mode=max .

python3 scripts/ci/verify-oci-index.py \
  build/chipbox-server-multiarch.tar linux/amd64 linux/arm64
```

For a runnable local image and the health/UI/WASM checks, build one platform and
smoke it:

```sh
docker buildx build --platform linux/amd64 --load -t chipbox-server:dev .
scripts/ci/web-image-smoke.sh chipbox-server:dev --platform linux/amd64

# Or inspect the arm64 filesystem without QEMU (all nine WASM pairs):
docker buildx build --platform linux/arm64 --load -t chipbox-server:arm64 .
scripts/ci/web-image-smoke.sh chipbox-server:arm64 --platform linux/arm64 --contents-only
```

For the v1 **two-tag** deployment artifact, build each platform separately and
load it — an arm64 host can build the arm64 half natively, avoiding QEMU and the
combined build's memory spike:

```sh
docker buildx build --platform linux/amd64 --load -t chipbox-server:amd64 .
docker buildx build --platform linux/arm64 --load -t chipbox-server:arm64 .
```

The OCI-index build above remains the CI/release equivalent; both packaging forms
contain the same per-arch images.

The image is built for amd64 on PRs (the `smoke` target) and both architectures
on release (the default `runtime` target, from source), but it is
**not published** to any registry, and the multi-arch OCI archive is not uploaded
as a workflow artifact either; there is **no public distribution** in v1. The
release job verifies the archive's index on the runner, and `publish` needs the
image job so an image failure blocks the release. Run
`scripts/ci/verify-docker-release.sh` to statically check the platform stages,
both-arch release wiring, no-push/no-artifact rule, absence of a packaged native
library, deterministic build-identity args, pinned toolchain, and
digest-pinned base images.

### Pinned base images

Reproducibility means **digest-pinned base images + the pinned toolchain +
caches**, not bit-for-bit image output (apt, Node, emsdk, and Gradle still fetch
from the network). Every `FROM` in the `Dockerfile` keeps its human-readable tag
and adds the **manifest-list (OCI image index)** digest:

```dockerfile
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-jammy@sha256:511b1bc3… AS build
```

One index digest covers both `linux/amd64` and `linux/arm64`; the tag stays so
the pin is reviewable and so a human can tell which line to bump. Each base
image is pinned once, and `verify-docker-release.sh` fails a half-applied bump
that leaves the same tag on two different digests.

Recorded **2026-12-22** (index digest = `Dockerfile` pin; per-platform manifests
come from the index):

- `eclipse-temurin:25-jdk-jammy`
  - index `sha256:511b1bc3d37a73f53a66a5bb38f15ec4564214eb4db3ecc3dad364352e7429e5`
  - `linux/amd64` manifest `sha256:ac257baf5be3e7e9ab51027ee084651c90340449a0f33975867317fdab95981c`
  - `linux/arm64` manifest `sha256:07d8e3fa0ad52c4a4e1055f2a71e36f1e92a74c2bf6bf43633b02b9d1b519801`
- `eclipse-temurin:25-jre-jammy`
  - index `sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0`
  - `linux/amd64` manifest `sha256:065e253e1737ad6b1591f5ff7db9495fcb0d81c1a10ccb55991c346fc245e401`
  - `linux/arm64` manifest `sha256:e6d9a4dcb326027d5a57eea96cdcfe83f34a26e5892f4a0b6a7b47b237e19316`

The per-platform digests are recorded for audit/comparison, not used in the
`Dockerfile`: the index digest is what buildx resolves per target platform.

#### Bumping a base image

Manual, in one commit (there is no automated digest bot):

1. Resolve the tag's **index** digest and per-platform manifest digests from the
   registry. No Docker daemon is required (Docker Hub anonymous token flow):

   ```sh
   tag=25-jdk-jammy   # or 25-jre-jammy
   token=$(curl -fsSL \
     "https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/eclipse-temurin:pull" \
     | jq -r .token)
   dir=$(mktemp -d)
   curl -fsSL -D "$dir/headers" -o "$dir/index.json" \
     -H "Authorization: Bearer $token" \
     -H "Accept: application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json" \
     "https://registry-1.docker.io/v2/library/eclipse-temurin/manifests/$tag"
   grep -i '^docker-content-digest:' "$dir/headers"   # index digest -> the Dockerfile pin
   jq -r '.manifests[]
     | select(.platform.os == "linux"
              and (.platform.architecture == "amd64" or .platform.architecture == "arm64"))
     | "linux/\(.platform.architecture) \(.digest)"' "$dir/index.json"
   rm -rf "$dir"
   ```

   With a Docker CLI, `docker manifest inspect eclipse-temurin:$tag` prints the
   same index (`--verbose` includes the platform manifests).

2. Update the `FROM` line(s) in `Dockerfile` **and** the table above in the same
   commit. Both JDK stages must move together. Keep the tag.
3. Run `scripts/ci/verify-docker-release.sh` (it fails a tag-only or malformed
   `FROM`, a dropped tag, and a half-bumped image).
4. On a Docker host, rebuild and smoke the release path: the amd64 image with
   `docker buildx build --platform linux/amd64 --load` plus
   `scripts/ci/web-image-smoke.sh`, then the multi-arch OCI build +
   `verify-oci-index.py` above. CI covers step 4 on the PR/release runners; this
   is the manual local gate.

### Build identity

`.dockerignore` excludes `.git`, so the from-source `build` stage cannot read its
version from git. Pass the checkout's identity as build args (the release job does
this automatically); without them the image reports the neutral `0.0.0-dev`
version. CI's `smoke` image needs none: its distribution was built on the runner,
from the full checkout. The version name and code are SAGE's
web version, which `printAppVersion` prints without configuring any Kotlin/JS: in a
release (`SAGE_RELEASE=true`, on the tagged commit) the tag and the standard code with
platform digit 3, otherwise `0.0.0-dev` and 1:

```sh
eval "$(./gradlew -q :apps:jvm:printAppVersion --platform=web | grep -E '^(name|code)=')"
docker build -t chipbox-server:dev \
  --build-arg CHIPBOX_BUILD_VERSION="$name" \
  --build-arg CHIPBOX_BUILD_VERSION_CODE="$code" \
  --build-arg CHIPBOX_BUILD_COMMIT="$(git rev-parse --short HEAD)" \
  --build-arg CHIPBOX_BUILD_BRANCH="$(git rev-parse --abbrev-ref HEAD)" \
  --build-arg CHIPBOX_BUILD_TIME_MS="$(( $(git log -1 --format=%ct) * 1000 ))" .
```

The same values appear in Settings → About (and the browser console at startup).
The env vars take precedence over git, so a source tarball/Docker build reports
the real version with no `.git`; each also has a `chipbox.build.*` Gradle-property
counterpart for local overrides.
