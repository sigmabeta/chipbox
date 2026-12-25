# `:cbox:common:repository:api`

> The `Repository` interface — the library data layer that sits over the database and serves domain entities to features.

The `:api` module for the Chipbox library repository: the `Repository`
interface plus its `Raw*` write inputs, the `Data<T>` result wrapper, and the
scan-reconciliation types. The repository sits *over* the database (Room-style
DAOs) and hands `Game`/`Artist`/`Track`/`Platform`/`SearchHistory` domain models
(from `:cbox:common:models:api`) to features. As an `:api` module it holds only
interfaces and types — depend on it to consume the repository; the production
impl lives in `:cbox:common:repository:real`, wired via `:cbox:common:repository:di`.

## Contents

| File | What it is |
| --- | --- |
| `Repository.kt` | The library interface: list/`Flow` reads (`getAllArtists/Games/Tracks`, paged via `limit`/`offset`; `getAllTrackIds` for ids only, optionally filtered by minimum length), by-id and by-relation reads (`getTracksForGame/Artist/Platform`, `getGame`, `getArtist`, `getTracksByIds`), random picks (`getRandomTrack/Game/Artist`), search + search history, and the scan write path (`folderSnapshots`, `upsertGame`, `pruneGames`, `clearLibrary`), and `saveLoopSearch`, which stores a loop detector's result for a track whose length is made up (`Track.hasMadeUpLength`) and whose file hasn't changed since the search began. |
| `Data.kt` | `sealed class Data<out DataType>` result wrapper: `Loading`, `Empty`, `Succeeded(data)`, `Failed(message)`. Reads are `Flow<Data<...>>`. |
| `RawGame.kt` | Scanner-side write input for one game: title, `photoUrl`, `folderKey` (stable folder identity), `folderSignature` (files hash), its `RawTrack`s, plus release-level descriptive metadata. `@Serializable` — it is the payload of a host-bench library snapshot. |
| `RawTrack.kt` | Scanner-side write input for one track/subtune: path, source, title, artist, length, `trackNumber`, `chainFiles`, `Platform`, optional descriptive metadata, and the `scannerVersion`/`readerVersion` that produced it, the `lengthSource`, and the `fileStamp` of its own files (all stamped by the scanner at persist time). `@Serializable` — carried inside a host-bench library snapshot. |
| `RawArtist.kt` | Minimal scanner-side artist input (`name`). |
| `ArtistNames.kt` | `ARTIST_NAME_DELIMITERS` — the one regex a track's `artist` string is split on to derive its credited artists, shared by both repository implementations and the device benchmark so the rule cannot drift. |
| `FolderSnapshot.kt` | Pre-scan view of a stored game (`signature`, `trackCount`, `scannerVersion`, per-extension `readerVersions`), keyed by `folderKey`; lets the scanner skip folders whose signature is unchanged *and* whose tracks came from the current scanner/reader logic. |
| `GameWriteResult.kt` | `GameWriteOutcome(gameId, result)` and the `GameWriteResult` enum (`ADDED`/`UPDATED`/`UNCHANGED`) returned by `upsertGame`. |
| `LibrarySnapshot.kt` | A serialized record of scanned games/tracks (the raw `RawGame` payload + scan metadata + corpus `root`) that can seed the library without rescanning. Carries the `LibrarySnapshotJson` dialect and the pure `relativized`/`rebased` path transforms that make one snapshot portable across hosts and machines. |
| `LibraryImport.kt` | `LibraryImportResult` and the `Repository.importLibrarySnapshot(snapshot, root)` extension: rebases the snapshot onto `root` and upsert-merges every game through `upsertGame` (idempotent, no file-existence check). |

## Why depend on this module

Depend on `:cbox:common:repository:api` when you need to read or write the music
library and want to stay decoupled from storage — features, the player, and the
scanner all consume `Repository` through this `:api`. The app supplies the
backing implementation: `:cbox:common:repository:real` (a `DatabaseRepository`
over the `:cbox:common:database:api` DAOs) bound into the graph by
`:cbox:common:repository:di`; tests and previews use the in-memory doubles in
`:cbox:common:repository:fake`. Domain models live in `:cbox:common:models:api`;
the DB-row entities the real impl maps to/from live in
`:cbox:common:entities:api`.

## Using it

```kotlin
class LibraryViewModel(private val repository: Repository) {
    val games: Flow<Data<List<Game>>> = repository.getAllGames(withArtists = true)

    suspend fun shuffleOne(): Track? = repository.getRandomTrack()
}

// Scanner write path:
suspend fun ingest(repository: Repository, scanned: RawGame) {
    val outcome = repository.upsertGame(scanned)
    when (outcome.result) {
        GameWriteResult.ADDED, GameWriteResult.UPDATED -> notify(outcome.gameId)
        GameWriteResult.UNCHANGED -> Unit
    }
}

// Snapshot ingest: seed the library from a serialized scan without rescanning. Rebase onto the
// importing machine's corpus root; idempotent and no file-existence check.
val snapshot = LibrarySnapshotJson.decodeFromString<LibrarySnapshot>(File(path).readText())
val result = repository.importLibrarySnapshot(snapshot, root = "/device/corpus")
```

`LibrarySnapshotJson` is the snapshot's JSON dialect — `ignoreUnknownKeys` keeps
it forward-compatible, `encodeDefaults` keeps the scan-metadata keys present even
at their defaults.

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `kotlin.serialization`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `api`s `:cbox:common:models:api`,
  `kotlinx-coroutines-core`, `kotlinx-serialization-core` (generated serializers
  for `RawGame`/`RawTrack`) and `kotlinx-serialization-json`
  (`LibrarySnapshotJson`)
