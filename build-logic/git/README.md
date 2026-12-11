# build-logic/git

The `chipbox.build.identity` plugin: build branch, commit and commit time for the
Android app's `build-info.properties` asset and the benchmark APK's
`benchmark-build-info.properties` asset (its `chipboxCommit`/`sageCommit`).

It lives in its own included build rather than in `:convention` so that applying
it does not drag paparazzi/metro/AGP onto the build script classpath of
`:apps:android` and `:benchmark` — both of which need nothing else from
chipbox's convention layer. It therefore declares **no dependencies**.

## Use

```kotlin
plugins {
    id("chipbox.build.identity")
}

androidComponents {
    onVariants { variant ->
        val writeBuildInfo = tasks.register<WriteBuildInfo>("write${variant.name.capitalized()}BuildInfo") {
            fileName = "build-info.properties"
            entries.put("branch", buildIdentity.branch())
            entries.put("commitTimeMs", buildIdentity.commitTimeMs())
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
checkout identity.

## Tests

The `.git` resolution is a pure resolver (`GitMetadata.branch(repoDir, readFile)` /
`shortCommit(repoDir, readFile)`) that `GitIdentitySource` calls. `src/test/kotlin/GitMetadataTest.kt` drives it over real temp directories: loose refs, `packed-refs`, detached HEAD, the
`gitdir:`/`commondir` linked-worktree shape, a malformed `.git`, and a missing
`.git`. `WriteBuildInfoTest.kt` pins the asset format. Neither needs a Gradle test
fixture, only kotlin-test/JUnit 4, so they stay out of the build path:

```sh
./gradlew -p build-logic :git:test
```
