# `:cbox:common:contentsource:api`

> The content-source contract — where library files come from and how to read
> their bytes.

The `:api` module that abstracts the library's file backing. A `ContentSource`
opens bytes by identifier; a `LibrarySource` adds SAGE's `LibraryFolderSource`
(`sage/common/library-folders`): the folders the user added and a walk over the
files in them. Both the scanner and the player resolve files through these, so
neither knows whether the bytes came from the local filesystem (Android or JVM,
via the `file/real` impl) or anywhere else.

**Library locations must be disjoint.** SAGE's module holds the rule and refuses
an overlapping folder when it is added; its README has the details. For Chipbox
an overlap would mean the scanner's parallel readers racing on the same folder's
game row, so the folder picker asks `findOverlappingLocation(identifier)` before
adding and the scanner asks `findOverlappingLocations()` before it walks.

## Contents

| File | What it is |
| --- | --- |
| `ContentSource.kt` | Base interface: a `sourceId` and `suspend openBytes(identifier): ByteArray?`. |
| `LibrarySource.kt` | A `ContentSource` that is also a SAGE `LibraryFolderSource`: `locations`, add/remove, the overlap queries and the `scanFolders()` walk. |
| `ContentSourceRegistry.kt` | Indexes a `Set<ContentSource>` by `sourceId`; `get(sourceId)` resolves the source that owns a track. |

The walk's types (`LibraryFolderInfo`, `LibraryFileInfo`, `LibraryLocationInfo`)
are SAGE's, in `net.sigmabeta.sage.library`.

## Why depend on this module

Depend on `:api` for the `LibrarySource` / `ContentSource` types — the scanner
walks a `LibrarySource`, the player resolves track bytes through a
`ContentSource`, and DI builds a `ContentSourceRegistry` from the bound sources.
The production filesystem impl lives in `:cbox:common:contentsource:file:real`;
`:cbox:common:contentsource:fake` supplies an in-memory `LibrarySource` for tests.

## Using it

```kotlin
class SomeReader(private val source: ContentSource) {
    suspend fun load(file: LibraryFileInfo): ByteArray? = source.openBytes(file.identifier)
}

// Resolve the right source for a track by its stamped source id:
val source = ContentSourceRegistry(boundSources).get(track.source)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `sage.common.library.folders` (`api`; no project deps)
