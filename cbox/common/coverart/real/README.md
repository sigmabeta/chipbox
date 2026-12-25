# `:cbox:common:coverart:real`

> The production cover-art implementation over IGDB: cache, client, overrides, and the fetch loop.

The implementations behind the cover-art domain in
[`:cbox:common:coverart:api`](../api): the cover-art view over SAGE's shared IGDB
client, the persistent lookup cache, user overrides, the per-folder `igdb.txt`
descriptor, and the `CoverArtFetcher` that drives a "Get cover art" run. This is
the `:real` module — the concrete logic the app and CLI run. Everything is
`commonMain` (files via okio, time via `kotlin.time.Clock`, waits via coroutines),
with the network behind Ktor's `HttpClient`: the app supplies the client and its
engine (OkHttp for the CLI/Android/JVM targets), and SAGE's `:common:igdb` client
uses it for IGDB search while `KtorCoverArtHttp` uses it to download cover images.
There is no `:coverart:di` module — the app constructs and injects these types
directly.

## Contents

**Fetch orchestration**
- `CoverArtFetcher.kt` — drives the run: per game, resolve a match (override →
  cache → folder `igdb.txt` → IGDB), download the cover into each track folder as
  `<Title>.jpg` (replacing existing images), and (re)write `igdb.txt`. Streams a
  `CoverArtResult` per game to a callback; one game's failure is recorded and the
  run continues. Also defines `CoverArtTally`, a thread-safe running count that
  snapshots to a `CoverArtSummary` (survives an early Ctrl-C).

**IGDB access** (search through SAGE's shared client, cover image download app-side)
- `CoverArtIgdb.kt` — Chipbox's cover-art view over SAGE's
  `net.sigmabeta.sage.igdb.IgdbClient`: maps Chipbox `Platform`s to IGDB platform
  ids (`IGDB_PLATFORM_IDS`), maps SAGE's `IgdbGame` to the `api`'s `CoverLookup`
  (`Found`/`NoCover`/`NoMatch`), maps `fetchGame(idOrSlug)` to `IgdbGameInfo`, and
  derives `coverUrl(imageId)` from SAGE's `igdbImageUrl`. SAGE's ranking decides
  matching, so loosely matching titles are dropped as `NoMatch`.
- `CoverArtHttp.kt` — the image-download boundary for cover bytes
  (`getBytes(url)`) throwing `okio.IOException`; the implementation is
  `KtorCoverArtHttp.kt`, over the caller-owned Ktor `HttpClient`.

**Credentials**
- IGDB credentials parsing, masking, and the `[igdb]` template file come from
  SAGE's `:common:igdb` (`IgdbCredentialsFile.load`/`writeTemplate`); Chipbox keeps
  the `cover-art.cfg` path (`ChipboxLibrary.COVER_ART_CONFIG_NAME`).

**Persistence**
- `CoverArtCache.kt` — JSON cache of lookups keyed by `coverArtKey`; TTL-gated by
  `COVER_ART_TTL_DAYS`, thread-safe via an `AtomicReference` to an immutable map,
  tracks the last-downloaded URL to skip unchanged re-downloads.
- `CoverArtOverrides.kt` — separate JSON store of user-pinned `OverrideEntry`s;
  never expires, survives clearing the cache.
- `IgdbLinkFile.kt` — reads/writes the human-readable `igdb.txt` describing a
  folder's match; TTL-gated so a stale descriptor is re-queried rather than
  trusted forever.
- `Atomics.kt` — internal `AtomicReference.update { }` CAS helper (no
  `synchronized` in commonMain), used by the cache and overrides.

Tests (`commonTest`, over okio's `FakeFileSystem` and Ktor's `MockEngine`):
`CoverArtCacheTest`, `CoverArtOverridesTest`, `IgdbLinkFileTest` cover cache
freshness/round-tripping, override set/get/clear persistence, and `igdb.txt`
read-back/staleness. `CoverArtIgdbTest` pins the IGDB mapping (platform ids,
`Found`/`NoCover`/`NoMatch`, `fetchGame`, `coverUrl` and the stricter shared name
matching), and `KtorCoverArtHttpTest` pins the cover-image download.

## Why depend on this module

Depend on `:cbox:common:coverart:real` when you actually run cover-art fetching —
the desktop JVM app and the CLI wire it. Depend on
[`:cbox:common:coverart:api`](../api) instead if you only need the lookup/result
types. `CoverArtHttp` is the image-download seam: the commonMain logic takes the
interface, and `KtorCoverArtHttp` implements it over the app's Ktor `HttpClient`
(the same client SAGE's shared IGDB client uses). Note that `api`'s `CoverLookup`
is an outcome type, not a service interface — it's *produced* here by
`CoverArtIgdb.lookupCover`, `CoverArtCache.get`, and `IgdbLinkFile.read`, not
implemented by a single class.

## Using it

```kotlin
// Wire the pieces (the app owns the Ktor HttpClient, its engine, and the FileSystem).
val httpClient = HttpClient(OkHttp)
val creds = IgdbCredentialsFile.load(fileSystem, configPath) ?: return
val igdb = CoverArtIgdb(IgdbClient(creds, httpClient))
val fetcher = CoverArtFetcher(
    igdb = igdb,
    http = KtorCoverArtHttp(httpClient),
    cache = CoverArtCache(fileSystem, cachePath),
    overrides = CoverArtOverrides(fileSystem, overridesPath),
    fileSystem = fileSystem,
)

val tally = CoverArtTally()
fetcher.fetch(games) { result ->                          // streamed per game
    tally.record(result)
    println("${result.title}: ${result.outcome}")
}
println(tally.snapshot())                                 // CoverArtSummary
httpClient.close()
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `kotlin.serialization`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js` (keeps the
  metadata compile honest about commonMain purity)
- **Source set:** `commonMain` only (no platform source set; the app supplies the
  Ktor engine)
- **SAGE/module dependencies:** `:cbox:common:coverart:api`,
  `:cbox:common:models:api`, `sage.common.igdb`, `ktor-client-core`;
  `okio`, `kotlinx-serialization-json`, `kotlinx-coroutines-core` (commonMain)
