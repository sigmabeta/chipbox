# build-logic/git

Two dependency-free plugins. `chipbox.telemetry.config` is described under "Telemetry
endpoint" below. The `chipbox.build.identity` plugin: build branch, commit and commit time from
`.git`. Only `:device-bench` applies it, for the `chipboxCommit`/`sageCommit` in the benchmark APK's
`benchmark-build-info.properties` asset. The Android app's own `build-info.properties` comes from
SAGE (`sageAndroidApp { buildInfoAsset = true }`), as the desktop and web build info does.

They live in their own included build rather than in `:convention` so that applying
one does not drag paparazzi/metro/AGP onto the build script classpath of the apps
and `:device-bench`, which need nothing else from chipbox's convention layer. The
build therefore declares **no dependencies**.

Why these stay in chipbox rather than SAGE, and what would retire them, is in
`docs/adr/0005-app-local-build-logic.md`.

## Use

```kotlin
plugins {
    id("chipbox.build.identity")
}

androidComponents {
    onVariants { variant ->
        val writeBuildInfo = tasks.register<WriteBuildInfo>("write${variant.name.capitalized()}BuildInfo") {
            fileName = "benchmark-build-info.properties"
            entries.put("chipboxCommit", buildIdentity.shortCommit(rootDir))
            entries.put("sageCommit", buildIdentity.shortCommit(File(rootDir, "sage")))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(writeBuildInfo, WriteBuildInfo::outputDirectory)
    }
}
```

- `buildIdentity.branch()` — current branch, or the short commit on a detached HEAD.
- `buildIdentity.shortCommit(dir = rootDir)` — abbreviated commit of that repository
  (pass `File(rootDir, "sage")` for a submodule).
- `buildIdentity.commitTimeMs()` — HEAD's committer time in epoch ms, empty when unknown.
- `WriteBuildInfo` — a cacheable task writing sorted `key=value` lines; the app reads them at
  runtime.

All three are lazy providers (`GitIdentitySource`, a `ValueSource`) that resolve when the
task's inputs are fingerprinted, **never while Gradle configures**: wire them into a task
input, don't `get()` them in a build script. That keeps a new commit from invalidating the
configuration cache, and keeps the values out of generated code, so the Kotlin compile, R8
and lint stay cacheable across commits.

Branch and commit come from `HEAD`, loose refs and `packed-refs`, following the `gitdir:` /
`commondir` indirection of linked worktrees and submodules, with no `git` process; a tree
without `.git` (Docker build context, source tarball) reports `unknown`. The commit time
needs the commit object, so it runs `git log -1 --format=%ct` — at execution time only.
`-Pchipbox.build.branch` / `-Pchipbox.build.commit` / `-Pchipbox.build.timeMs` (or
`CHIPBOX_BUILD_BRANCH` / `CHIPBOX_BUILD_COMMIT` / `CHIPBOX_BUILD_TIME_MS`) override the
checkout identity, and here the property wins over the variable. The apps' build info reads the
same names through SAGE, where the variable wins.

## Telemetry endpoint: `chipbox.telemetry.config`

A second plugin in the same build carries the Telemetry collector URL and write token from
the build environment into each app, so neither is ever committed (see `PRIVACY.md`).

```kotlin
plugins {
    id("chipbox.telemetry.config")
}

val writeTelemetryConfig = tasks.register<WriteTelemetryConfig>("writeTelemetryConfig") {
    format = TelemetryConfigFormat.KOTLIN          // or PROPERTIES (Android asset), JAVASCRIPT (web script)
    fileName = "TelemetryBuildConfig.kt"
    kotlinPackage = "net.sigmabeta.chipbox.jvm"    // KOTLIN only
    url = telemetryConfig.url()
    token = telemetryConfig.token()
    outputDirectory = layout.buildDirectory.dir("generated/telemetryConfig")
}
```

- `telemetryConfig.url()` / `token()` — lazy providers: `CHIPBOX_TELEMETRY_URL` /
  `CHIPBOX_TELEMETRY_TOKEN` win over `-Pchipbox.telemetry.url` / `-Pchipbox.telemetry.token`;
  a blank environment value counts as unset (GitHub Actions passes an undefined variable or
  secret as an empty string). With neither, both are blank and the app binds the no-op
  reporter. (The `chipbox.build.*` identity above reads the property first; Telemetry reads
  the environment first so CI's values cannot be shadowed by a stray `gradle.properties`.)
- `WriteTelemetryConfig` — writes one file per `TelemetryConfigFormat`: `url=`/`token=` lines
  (Android `telemetry.properties` asset), an `internal object TelemetryBuildConfig` with
  `URL`/`TOKEN` (desktop generated source), or a script setting
  `globalThis.chipboxTelemetry` (the browser's `telemetry-config.js`). Values are escaped for
  each format. The task is `@DisableCachingByDefault`: the output holds the token, and a
  build-cache entry would copy it to every reader of the cache. Gradle fingerprints inputs by
  hash, so the token is not printed in logs or build scans' input listings.

Release and nightly CI set the two environment variables; `ci.yml` (pull requests) does not.

## Tests

The `.git` resolution is a pure resolver (`GitMetadata.branch(repoDir, readFile)` /
`shortCommit(repoDir, readFile)`) that `GitIdentitySource` calls. `src/test/kotlin/GitMetadataTest.kt` drives it over real temp directories: loose refs, `packed-refs`, detached HEAD, the
`gitdir:`/`commondir` linked-worktree shape, a malformed `.git`, and a missing
`.git`. `WriteBuildInfoTest.kt` pins the asset format, and `WriteTelemetryConfigTest.kt` the
environment-over-property precedence and the three Telemetry formats. Neither needs a Gradle test
fixture, only kotlin-test/JUnit 4, so they stay out of the build path:

```sh
./gradlew -p build-logic :git:test
```

The gates run them from the root build: `./gradlew buildLogicTest` (in `scripts/ci/verify.sh
unit-test` and CI's unit-test job) runs every build-logic project's tests, and `./gradlew
buildLogicLint` (in `verify.sh static-analysis` and CI's static-analysis job) runs ktlint and detekt
over them, with the app's rules and a `detekt-baseline.xml` per project.
