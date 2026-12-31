# `:cbox:common:contentsource:file:real`

> The local-filesystem `LibrarySource` — identifies files and library roots by
> absolute path.

The `:real` filesystem impl of `:cbox:common:contentsource:api`, for the Android
and desktop apps, the CLI and the server. `LocalFileContentSource` (source id
`"file"`) opens bytes by absolute path through an injected `okio.FileSystem`, and
delegates everything about folders to SAGE's `LocalLibraryFolderSource`
(`sage/common/library-folders`): the persisted list, the refusal of overlapping
roots, and the walk. Android uses `MANAGE_EXTERNAL_STORAGE` + raw paths, so every
target drives the same code.

## Contents

| File | What it is |
| --- | --- |
| `LocalFileContentSource.kt` | The `LibrarySource`: `openBytes()`, the source id, and `addLocation(Path)`; the rest is SAGE's. It uses SAGE's default skip rule, so folders starting with a dot are not scanned. |
| `LocalFileContentSourceTest.kt` (`commonTest`) | A file the walk found opens by its identifier; folders and missing files have no bytes; the source id stays `"file"`. The folder list and the walk are tested in SAGE. |

## Why depend on this module

Each platform's DI depends on `:real` to bind `LocalFileContentSource` as the
`LibrarySource`/`ContentSource` (picking the `locationsFile`: `workDir` on the
JVM, `context.filesDir` on Android). Elsewhere depend on
`:cbox:common:contentsource:api` for the interface; tests use
`:cbox:common:contentsource:fake`.

## The locations file

Installed apps keep the user's folders in a `library-locations.txt`, so neither
its place nor its format may change. SAGE's tests pin the format, and each app's
tests pin the place (`*LocationsTest` in `:apps:android`, `:apps:jvm`,
`:apps:server` and `:apps:cli`).

## Using it

```kotlin
val source = LocalFileContentSource(FileSystem.SYSTEM, workDir / "library-locations.txt")
source.addLocation("/storage/emulated/0/Music".toPath())

source.scanFolders().collect { folder -> /* feed RealScanner — read while later folders discover */ }
val bytes = source.openBytes("/storage/emulated/0/Music/game/track.spc")
```

## Module facts

- **Plugin:** `sage.kmp`
- **Targets:** Android + JVM
- **Source set:** `src/commonMain` (okio-backed; no `java.io`)
- **SAGE/module dependencies:** `:cbox:common:contentsource:api` (which brings `sage.common.library.folders`), `okio` (tests: `okio-fakefilesystem`)
