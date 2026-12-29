# `:cbox:common:repository:real`

> `DatabaseRepository` — the production `Repository`, backed by the database DAOs with LRU hydration caches.

The `:real` (production impl) module for the library repository. It implements
`Repository` (from `:cbox:common:repository:api`) over the Room-style DAOs from
`:cbox:common:database:api`, mapping DB entities (`:cbox:common:entities:api`)
to/from domain models (`:cbox:common:models:api`). It is pure Kotlin: it takes
the `@Dao` interfaces directly (not the Room `@Database`), so it builds for the
`js()` purity gate too — the Room runtime appears only in DI.

## Contents

- **Repository impl** —   `DatabaseRepository.kt`: the full `Repository`
  implementation. Reads return `Flow<Data<...>>` built by `setupFlow`
  (`Loading` → `Succeeded`/`Empty`, `Failed` on error, on the injected disk dispatcher, `SageDispatchers.disk`).
  Hydration (`withTracks`/`withGames`/`withArtists`) fans out per-row DAO calls
  via a `suspendMap` helper; a row a concurrent prune deleted between the id read
  and its lookup is left out rather than failing the open flow. The scan write path — `upsertGame` (insert-new vs
  update-existing, reconciling tracks by `(path, trackNumber)`, adopting a
  content-addressed row that outlived its game when a folder was renamed so its
  id survives, persisting each track's scanner/reader version, keeping a loop
  search's result while the track still has no length of its own and its
  `fileStamp` is unchanged, and replacing artist links in one transaction), `pruneGames`,
  `folderSnapshots` (signature + track count + per-extension reader versions),
  `clearLibrary` — is traced with `traceAsync` (from `:cbox:common:perf:api`) and
  serializes artist get-or-create through a `Mutex`. `saveLoopSearch` stores a
  search's result, but only on a track with a made-up length (`UNKNOWN` at exactly
  the default length included) that still has the `fileStamp` read before the
  search; a rescan that reads a track stored with an empty stamp replaces the result; when a version finds no loop on a track an earlier one did
  measure, the track goes back to the default length. Open flows that hydrate
  track lists re-emit after a save. A second `Mutex` keeps a save and a scan's
  rewrite of existing track rows apart, so neither overwrites the other.
- **Cache** — `LruCache.kt`: a tiny coroutine-safe (`Mutex`) LRU keyed by entity
  id; `commonMain` has no access-order `LinkedHashMap`, so recency is maintained
  by hand. `DatabaseRepository` runs one instance per hydration resolver
  (`gameById`, `artistById`, `tracksForGame`, `tracksForArtist`), each cleared on
  any mutation; a load that was running during the clear isn't cached. Misses log a running hit-rate at verbose level.
- **Local data holders** — `database/models/models/{DatabaseArtist,DatabaseGame,DatabaseTrack}.kt`:
  in-package `data class`es mirroring the model shape. (The live converters in
  `DatabaseRepository` map entities straight to `:models:api` domain types.)
- **Tests** (`commonTest`, drive the impl over `:cbox:common:database:fake`):
  `DatabaseRepositoryTest` (general reads/writes/reconciliation),
  `DatabaseRepositoryLoopSearchTest` (saving a loop search, and rescans keeping it),
  `DatabaseRepositoryArtistCacheTest` (artist hydration caching),
  `DatabaseRepositoryTracksByIdsTest` (`getTracksByIds`),
  `DatabaseRepositoryTrackIdsTest` (`getAllTrackIds` order and length filter),
  and `LruCacheTest` (the cache itself).

## Why depend on this module

You usually don't depend on `:real` directly — the app wires it through
`:cbox:common:repository:di`, which extracts the DAOs from the Room
`ChipboxDatabase` (`:cbox:common:database:real`) and constructs
`DatabaseRepository`. Consumers depend on `:cbox:common:repository:api` for the
`Repository` type; tests and previews use `:cbox:common:repository:fake`.

## Using it

```kotlin
// Normally constructed in DI from DAOs pulled off the Room database:
val repository: Repository = DatabaseRepository(
    artistDao, gameDao, trackDao,
    gameArtistDao, trackArtistDao, searchHistoryDao,
    hatchet,
)

repository.getAllGames(withArtists = true)
    .collect { data -> /* Data.Loading / Succeeded / Empty / Failed */ }
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (tests in `commonTest`)
- **SAGE/module dependencies:** `api`s `:cbox:common:repository:api` and
  `:cbox:common:database:api`; `implementation`s `:cbox:common:perf:api`
  and `sage.common.logging` (`Hatchet`). Tests add
  `:cbox:common:database:fake`.
