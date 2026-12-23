# `:cbox:common:player:director:real`

> `RealDirector` — the production playback orchestrator and its state machine.

The production implementation of `Director` (from
`:cbox:common:player:director:api`). This is the `:real` module: the app never
references it directly — it depends on `:cbox:common:player:director:di`, which
binds `RealDirector` into `AppScope`. Tests use `:cbox:common:player:director:fake`
instead.

## Contents

| File | What it is |
| --- | --- |
| `RealDirector.kt` | The orchestrator. Holds all playback state in one immutable `Model`, merges `Generator.events()` + `Speaker.events()` into a single stream, and runs pure `reduce(model, event) → (nextModel, effects)` reducers whose `Effect`s (start/stop track, switch speaker, arm watchdog, emit metadata, publish error…) are then applied. Owns track sequencing/shuffle, the `IDLE→BUFFERING→PLAYING→ENDING→STOPPED/ERROR` transitions, repeat/shuffle modes, setlist resolution per `Session.type` (All Tracks reads ids via `Repository.getAllTrackIds`, with the minimum-length filter in the query and an unfiltered fallback when every track is short), a ~5 s stall watchdog, and a consecutive-failure cap. Transport methods are imperative entry points; `request()` dispatches each `SessionRequest` onto the director scope, where requests, and the events being applied, take turns on one lock: each runs whole, in the order it was made. Library reads happen outside the lock, and an event or a list that a newer request has overtaken is dropped. `play()` resumes a `PAUSED` session; in `STOPPED` or `ERROR` it re-issues the current track from the top (clearing `errorMessage`), so a fatal failure is recoverable from the mini-player / Now Playing play gesture. A session whose list is empty or can't be read ends in `ERROR` (`NO_TRACK_TO_PLAY`). Toggling shuffle resolves the list as a session started with that setting would, short-track filter included, and always keeps the current track. While a list is being read, the outgoing session's events and skips are ignored, and a `Restore` is ignored once any session is playing or loading. Only `Play`, or `ResumeFocus` after a `PauseTemporarily`, leaves `PAUSED` for the same session: tracks that load, end or fail meanwhile stay silent, and a skip moves to the new track paused (`Start` and `PlayPosition` are requests to play). A pause with nothing playing or loading is ignored. A track read that throws (the web repository on a network failure) ends that track in `ERROR` like any other fatal failure; it never reaches the event collector. So does one that hasn't answered after 15 s. The first fatal error ends the session: whatever the generator or speaker reports after it is ignored until something is started. A seek applies to the track being heard, which is loaded again when the generator has already left it, and is kept until the track has loaded; `Play` during a restore plays from the saved offset once loaded. |
| `StallWatchdog.kt` | The stall timer behind `RealDirector`'s watchdog. A re-arm moves a deadline that one sleeping job checks, so the per-buffer progress signals launch and cancel nothing; it still fires exactly the timeout after the last arm. |

Tests (`commonTest`): `RealDirectorReducerTest` exercises the pure reducers by
asserting returned effect lists; `DirectorHarness` is a director
over fakes with a scriptable library; `RealDirectorTest` drives the whole pipeline over
the generator/speaker/repository/playlists/favorites/settings fakes;
`RealDirectorMetadataFailureTest` covers track reads that throw; `RealDirectorPauseTest`
covers pausing at every stage of a load and the audio-focus rules;
`RealDirectorOverlapTest` covers requests and
events that arrive while an earlier one is still under way, and seeks before a track has loaded;
`RealDirectorSetlistLoadTest` covers lists that fail, load slowly or are overtaken; `RealDirectorShuffleToggleTest`
covers the lists a shuffle toggle gives; `StallWatchdogTest` pins the watchdog's timing on virtual time.

## Why depend on this module

You almost never should directly — depend on `:api` for the types and let `:di`
provide the instance. Only `:cbox:common:player:director:di` depends on `:real`
(to construct it). The `commonTest` deps show the seams it needs at runtime:
a `Generator`, `Speaker`, `Repository`, `PlaylistsRepository`,
`FavoritesRepository`, `ChipboxSettingsManager`, and a `Hatchet` logger.

## Using it

`RealDirector` runs on the single-threaded dispatcher it is given (the graphs pass
`SageDispatchers.computation.limitedParallelism(1)`), and holds a mutex across every step that suspends.
A test that injects a test dispatcher also passes `stallClockMs = { testScheduler.currentTime }`,
since the stall watchdog reads its deadline on that clock and must share the dispatcher's
(virtual) time.
Construction is normally Metro's job; the shape is:

```kotlin
val director: Director = RealDirector(
    generator, speaker, repository,
    playlistsRepository, favoritesRepository, settingsManager, hatchet,
    dispatchers.computation.limitedParallelism(1),
)
director.request(SessionRequest.Start(session))
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (impl) / `commonTest` (tests)
- **SAGE/module dependencies:** `:cbox:common:player:director:api` (`api`); `implementation` of `:cbox:common:player:common:api`, `:cbox:common:player:generator:api`, `:cbox:common:player:speaker:api`, `:cbox:common:repository:api`, `:cbox:common:playlists:api`, `:cbox:common:favorites:api`, `:cbox:common:settings:api`, `kotlinx.coroutines.core`, `sage.common.logging`. Test deps add the matching `:fake` modules.
