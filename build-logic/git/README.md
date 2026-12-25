# build-logic/git

One dependency-free plugin, `chipbox.build.identity`: build commits from `.git`. Only
`:device-bench` applies it, for the `chipboxCommit`/`sageCommit` in the benchmark APK's
`benchmark-build-info.properties` asset. The Android app's own `build-info.properties` comes from
SAGE (`sageAndroidApp { buildInfoAsset = true }`), as the desktop and web build info does.

It lives in its own included build rather than in `:convention` so that applying
it does not drag paparazzi/metro/AGP onto the build script classpath of `:device-bench`,
which needs nothing else from chipbox's convention layer. The build therefore declares
**no dependencies**.

Why it stays in chipbox rather than SAGE, and what would retire it, is in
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

- `buildIdentity.shortCommit(dir = rootDir)` — abbreviated commit of that repository
  (pass `File(rootDir, "sage")` for a submodule).
- `WriteBuildInfo` — a cacheable task writing sorted `key=value` lines; the app reads them at
  runtime.

The provider is lazy (`GitIdentitySource`, a `ValueSource`) and resolves when the
task's inputs are fingerprinted, **never while Gradle configures**: wire it into a task
input, don't `get()` it in a build script. That keeps a new commit from invalidating the
configuration cache, and keeps the values out of generated code, so the Kotlin compile, R8
and lint stay cacheable across commits.

The commit comes from `HEAD`, loose refs and `packed-refs`, following the `gitdir:` /
`commondir` indirection of linked worktrees and submodules, with no `git` process; a tree
without `.git` (Docker build context, source tarball) reports `unknown`.
`-Pchipbox.build.commit` (or `CHIPBOX_BUILD_COMMIT`) overrides the checkout identity, and here
the property wins over the variable. The apps' build info reads the same names through SAGE,
where the variable wins.

## Tests

The `.git` resolution is a pure resolver (`GitMetadata.shortCommit(repoDir, readFile)`) that
`GitIdentitySource` calls. `src/test/kotlin/GitMetadataTest.kt` drives it over real temp
directories: loose refs, `packed-refs`, detached HEAD, the `gitdir:`/`commondir`
linked-worktree shape, a malformed `.git`, and a missing `.git`. `WriteBuildInfoTest.kt` pins
the asset format. Neither needs a Gradle test
fixture, only kotlin-test/JUnit 4, so they stay out of the build path:

```sh
./gradlew -p build-logic :git:test
```

The gates run them from the root build: `./gradlew buildLogicTest` (in `scripts/ci/verify.sh
unit-test` and CI's unit-test job) runs every build-logic project's tests, and `./gradlew
buildLogicLint` (in `verify.sh static-analysis` and CI's static-analysis job) runs ktlint and detekt
over them, with the app's rules and a `detekt-baseline.xml` per project.
