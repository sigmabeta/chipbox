# syntax=docker/dockerfile:1.9
#
# Chipbox web app image — server + browser bundle + all nine WASM emulators.
#
#   docker build -t chipbox-server:dev .
#   docker run --rm -p 127.0.0.1:8080:8080 \
#     -v /path/to/music:/music:ro -v chipbox-data:/data chipbox-server:dev
#
# /music is read-only and scanned on startup. /data is the work dir + SQLite DB and must persist;
# a bind-mounted /data must be writable by uid 10001 (or run with --user "$(id -u):$(id -g)").
#
# NO AUTHENTICATION. This image is for loopback or a trusted-LAN deployment only. It must not be
# published to a registry or exposed to the internet until an auth story exists (ADR-0003).
#
# One Dockerfile, two targets that differ only in where /opt/chipbox comes from (SAGE's
# .github/README.md, "The web image: build once"):
#
#   runtime  the last stage, so the default target. Builds from source in the `build` stage.
#            Release images, and anyone building with no setup (the commands above).
#   smoke    copies a server distribution built outside Docker, passed as the `dist` build
#            context. Never compiles; BuildKit does not start the `build` stage. CI's web job
#            (SAGE's web workflow) builds it from the runner's installDist:
#              docker build --target smoke \
#                --build-context dist=apps/server/build/install/chipbox-server -t chipbox-server:ci .
#
# Both finish on `runtime-base`, which holds everything the running image needs besides the
# distribution; `smoke` and `runtime` are one COPY each, so the image CI smokes is the image a
# release ships. The image-contents check (server jar carries index.html + all nine WASM pairs)
# lives in scripts/ci/web-image-smoke.sh, which CI and the release job run against the image.
#
# Build prerequisites for the default target: the sage submodule must be checked out — it is a
# Gradle build input:
#   git submodule update --init --recursive
#
# Toolchain pins live in docker/{node,yarn,emsdk}-version (shared with the CI web job). Every base
# image is pinned by a manifest-list digest (`image:tag@sha256:...`), so one pin resolves both
# linux/amd64 and linux/arm64. Reproducibility now means digest-pinned bases + the pinned toolchain
# + caches, not bit-for-bit image output. The recorded index/platform digests and the bump
# procedure live in docs/build.md ("Pinned base images"); scripts/ci/verify-docker-release.sh
# rejects a tag-only FROM.
#
# Multi-arch: the expensive, architecture-independent half (Kotlin/JS + all nine Emscripten builds)
# plus the server distribution runs once on $BUILDPLATFORM, so Gradle and emsdk never run under
# QEMU. Only runtime-base and the distribution copy are per-arch. The server ships no native
# library — scanning is pure Kotlin — so there is no per-arch native build.

# ---------------------------------------------------------------------------------------------
# build: the release path only. Kotlin/JS bundle + Emscripten emulators + server distribution.
# Runs on the build platform (BUILDPLATFORM): Kotlin/JS and emsdk are architecture-independent, so
# a multi-arch build must not run this expensive stage under QEMU.
# ---------------------------------------------------------------------------------------------
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-jammy@sha256:511b1bc3d37a73f53a66a5bb38f15ec4564214eb4db3ecc3dad364352e7429e5 AS build

ARG NODE_VERSION=22.23.5
ARG YARN_VERSION=1.22.22
ARG EMSDK_VERSION=4.0.7

# Build identity for Settings > About. `.dockerignore` excludes `.git`, so the Gradle task can't
# `git describe` inside the image: CI passes the checkout's identity as build args (empty locally,
# where the task falls back to a neutral `0.0.0-dev`).
ARG CHIPBOX_BUILD_VERSION=""
ARG CHIPBOX_BUILD_VERSION_CODE=""
ARG CHIPBOX_BUILD_COMMIT=""
ARG CHIPBOX_BUILD_BRANCH=""
ARG CHIPBOX_BUILD_TIME_MS=""

# Telemetry endpoint and write token for the browser app's telemetry-config.js. Release CI passes
# them; empty locally and in PR builds, which ships a bundle that sends nothing. They only reach the
# build stage: the runtime image carries the generated script, not the build args. The token is
# write-only and is public by design once served to browsers.
ARG SAGE_TELEMETRY_BUILD_URL=""
ARG SAGE_TELEMETRY_BUILD_TOKEN=""

SHELL ["/bin/bash", "-c"]

RUN apt-get update && apt-get install -y --no-install-recommends \
        ca-certificates curl git python3 build-essential cmake unzip xz-utils \
    && rm -rf /var/lib/apt/lists/*

# Node: pinned tarball, architecture detected from the build platform.
RUN set -eux; \
    arch="$(dpkg --print-architecture)"; \
    case "$arch" in \
        amd64) node_arch=x64 ;; \
        arm64) node_arch=arm64 ;; \
        *) echo "unsupported build platform architecture: $arch" >&2; exit 1 ;; \
    esac; \
    curl -fsSL "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${node_arch}.tar.xz" \
        -o /tmp/node.tar.xz; \
    tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1; \
    rm /tmp/node.tar.xz; \
    npm install -g "yarn@${YARN_VERSION}"; \
    node --version; yarn --version

# emsdk: pinned tag, installed + activated once in the image, with the zlib port prebuilt because
# vgm's CMake configure needs it (see scripts/ci/install-emsdk.sh).
RUN set -eux; \
    git clone --depth 1 --branch "${EMSDK_VERSION}" \
        https://github.com/emscripten-core/emsdk.git /opt/emsdk; \
    /opt/emsdk/emsdk install "${EMSDK_VERSION}"; \
    /opt/emsdk/emsdk activate "${EMSDK_VERSION}"; \
    test -x /opt/emsdk/upstream/emscripten/emcc; \
    /opt/emsdk/upstream/emscripten/embuilder build zlib
ENV EMSDK=/opt/emsdk

# Node sizes its default heap from the machine's memory: about 2 GB below roughly 15 GB of memory and
# 4 GB above it. Minifying the web bundle needs more than 2 GB, so set the limit (it applies to
# webpack's worker threads too) instead of letting the build depend on the machine.
ENV NODE_OPTIONS=--max-old-space-size=4096

WORKDIR /src
COPY . .

RUN test -f sage/settings.gradle.kts \
    || { echo "sage submodule missing in build context; run: git submodule update --init --recursive" >&2; exit 1; }

# The Gradle build reads these pins too: the CI job builds the same emsdk, and the bundle assertion
# below is the same script CI runs. -Pchipbox.skipNative and -Psage.android.skipNative=true keep the build
# stage free of an Android SDK (the server distribution ships no host native library, and neither
# chipbox's `:native` modules nor SAGE's native Android modules need configuring here).
# The Gradle WASM tasks source $EMSDK/emsdk_env.sh in their own subshells, so the image's PATH
# keeps the pinned Node 22 (emsdk's bundled Node must not shadow it).
RUN ./gradlew \
        :apps:js:verifyWebBundle \
        :apps:server:installDist \
        -Psage.js=true \
        -Pchipbox.skipNative \
        -Psage.android.skipNative=true \
        -Dorg.gradle.isolated-projects=false \
        -Dorg.gradle.configureondemand=false \
        --no-parallel --no-daemon --max-workers=4

RUN scripts/ci/verify-web-bundle.sh

# ---------------------------------------------------------------------------------------------
# runtime-base: everything both targets share; no distribution yet. JRE 25 (Ubuntu/glibc).
# Explicit $TARGETPLATFORM so the JRE matches every single- and multi-arch build.
# ---------------------------------------------------------------------------------------------
FROM --platform=$TARGETPLATFORM eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0 AS runtime-base

LABEL org.opencontainers.image.title="chipbox-server" \
      org.opencontainers.image.description="Chipbox self-hosted web client. NO AUTHENTICATION: loopback or trusted LAN only." \
      net.sigmabeta.chipbox.auth="none" \
      net.sigmabeta.chipbox.intended-use="loopback-or-trusted-lan-only"

# curl is the healthcheck. /music is intentionally not writable (mount it read-only); /data is the
# persistent DB + RSN extraction work dir and must be writable by uid 10001.
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 chipbox \
    && useradd --uid 10001 --gid chipbox --home-dir /data --no-create-home \
        --shell /usr/sbin/nologin chipbox \
    && mkdir -p /opt/chipbox /data /music \
    && chown chipbox:chipbox /data

ENV CHIPBOX_LIBRARY_DIR=/music \
    CHIPBOX_WORK_DIR=/data \
    CHIPBOX_DB_PATH=/data/library.sqlite \
    CHIPBOX_PORT=8080 \
    CHIPBOX_BIND_HOST=0.0.0.0

# Read-only music mount; the DB + RSN extraction work dir live here. See the run command above.
VOLUME ["/data"]

USER 10001:10001
EXPOSE 8080

# The server serves immediately and scans in the background; health returns 200 while scanning.
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s --retries=5 \
    CMD curl -fsS "http://127.0.0.1:${CHIPBOX_PORT}/api/health" || exit 1

ENTRYPOINT ["/opt/chipbox/bin/chipbox-server"]

# ---------------------------------------------------------------------------------------------
# smoke: the distribution from the `dist` build context. CI only; needs --build-context dist=...
# ---------------------------------------------------------------------------------------------
FROM runtime-base AS smoke
COPY --from=dist . /opt/chipbox

# ---------------------------------------------------------------------------------------------
# runtime: the distribution from the `build` stage. Last, so it is the default target.
# ---------------------------------------------------------------------------------------------
FROM runtime-base AS runtime
COPY --from=build /src/apps/server/build/install/chipbox-server /opt/chipbox
