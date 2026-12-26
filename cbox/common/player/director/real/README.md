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
| `RealDirector.kt` | The orchestrator. Holds all playback state in one immutable `Model`, merges `Generator.events()` + `Speaker.events()` into a single stream, and runs `PlaybackReducer`, whose `Effect`s (start/stop track, switch speaker, arm watchdog, emit metadata, publish error…) are then applied. Owns track sequencing/shuffle, the `IDLE→BUFFERING→PLAYING→ENDING→STOPPED/ERROR` transitions, repeat/shuffle modes, a stall watchdog (15 s until the generator reports something of the track, 5 s after that; while the speaker's output is still starting, 17 s, after which it is the output that failed, not the track), and a consecutive-failure cap. Transport methods are imperative entry points; `request()` dispatches each `SessionRequest` onto the director scope, where requests, and the events being applied, take turns on one lock: each runs whole, in the order it was made. Library reads happen outside the lock, and never in the coroutine that handles events: a track's details are read by a job that reports back as an event. An event or a list that a newer request has overtaken is dropped; generator events are tagged with the render they came from, speaker events with the output. Closing the old track's source happens outside the lock too, since it can take seconds: the model moves to the new track at once, pause and stop work meanwhile, and the generator starts the track last asked for when the old source is closed. If that takes more than 15 s the session ends in `ERROR` (`STALLED`, naming no track, and published only if no failed track led there), and `Play` waits for it again; no track is opened before it. An old output's failure resets the output instead of ending the new track. `play()` resumes a `PAUSED` session; in `STOPPED` or `ERROR` it re-issues the current track, from the top unless it failed before a saved or sought offset could be used, or the browser blocked audio, after which it goes on from what was heard (clearing the error), so a fatal failure is recoverable from the mini-player / Now Playing play gesture. A session whose list is empty, can't be read, or isn't read within 60 s ends in `ERROR` (`NO_TRACK_TO_PLAY`). Toggling shuffle resolves the list as a session started with that setting would, short-track filter included, and always keeps the track being heard. A change to the queue or the repeat mode that puts something else after the heard track than what was rendered ahead drops the latter: the heard track plays out, and what the queue now shows next is loaded then (`changeQueue`). While a list is being read, the outgoing session's events and skips are ignored, and a `Restore` is ignored once any session is playing or loading. Only `Play`, or `ResumeFocus` after a `PauseTemporarily`, leaves `PAUSED` for the same session: tracks that load, end or fail meanwhile stay silent, and a skip moves to the new track paused (`Start` and `PlayPosition` are requests to play). A pause with nothing playing or loading is ignored. A track read that throws (the web repository on a network failure) ends that track in `ERROR` like any other fatal failure; it never reaches the event collector. So does one that hasn't answered after 15 s. The first fatal error ends the session: whatever the generator or speaker reports after it is ignored until something is started. A failure of the output, or of reading the details of the track being heard, takes the queue back from what was rendered ahead to that track, so `Play` restarts it. A stop, or a session that can't be started, does the same. A track that fails with none left to try takes the highlight with it, also when the one before it was still heard, so `Play`, or tapping it, tries it again; tapping does what `Play` does, except that it starts a track the browser had blocked from the top; only a track paused at an offset stays the current one. A skip while a restored session is still loading stays paused too, and losing and regaining focus doesn't play it. A seek applies to the track being heard, which is loaded again when the generator has already left it or reached its end (`Generator.seek` returns false), and is kept until the track has loaded; with nothing playing or loading it only puts the position at 0, where `Play` starts (so a second Previous goes to the track before), except after a failure that kept an offset, which it moves; `Play` during a restore plays from the saved offset once loaded. A seek or a saved position that is past the end only because the track got shorter since it was chosen starts the track over; one to the shown end goes on to the next. The shown track is sent again with the length the speaker reports for this play when that differs. Next and Previous count from the track being heard too: Next goes to the slot after it (or wraps with repeat-all), so a track rendered ahead is the next track, started from its start; Previous restarts the heard track when it is more than 3 s in or is the first track, and otherwise goes to the slot before it. |
| `StallWatchdog.kt` | The stall timer behind `RealDirector`'s watchdog. A re-arm moves a deadline that one sleeping job checks, so the per-buffer progress signals launch and cancel nothing; it still fires exactly when the last arm said. |
| `PlaybackReducer.kt` | The pure `reduce(model, event) → (nextModel, effects)` functions. They never suspend. A track that fails moves on to the next one, except in a restored session of which nothing has been heard yet, played or not: that ends in `ERROR` where the user left off, and `Play` tries the track again from the saved offset. When it is only the next track that failed, rendered ahead, the restored one stays playable, and the next is loaded again once the rendered audio has played out. |
| `PlaybackModel.kt` | What the reducers and the requests both ask of the `Model`, and the changes to it they share. |
| `SetlistReader.kt` | Resolves the setlist per `Session.type`. All Tracks reads ids via `Repository.getAllTrackIds`, with the minimum-length filter in the query and an unfiltered fallback when every track is short. |

Tests (`commonTest`): `RealDirectorReducerTest` exercises the pure reducers by
asserting returned effect lists; `DirectorHarness` is a director
over fakes with a scriptable library, which checks after every request and event that, when nothing
plays, the queue position and the highlight agree; `BrokenSpeaker` is the real consume loop over an
output that can't be opened; `RealDirectorTest` drives the whole pipeline over
the generator/speaker/repository/playlists/favorites/settings fakes;
`RealDirectorMetadataFailureTest` covers track reads that throw; `RealDirectorPauseTest`
covers pausing at every stage of a load and the audio-focus rules;
`RealDirectorOverlapTest` covers requests and
events that arrive while an earlier one is still under way, and seeks before a track has loaded;
`RealDirectorEndedTitleTest` covers the title of a session that ends before its track is heard;
`RealDirectorSeekTest` covers seeks that cross with what is reported of the audio before them;
`RealDirectorHandOverTest` covers leaving a track whose source is slow to close, and what the old render and output still
report, and a source that never closes; `RealDirectorRenderAheadTest` covers failures and repeated tracks while the generator is a
track ahead; `RealDirectorQueueChangeTest` runs the real consume loop through queue changes and skips at that point; `RealDirectorLiveLengthTest` covers a length that changes while the track plays, and offsets past the end it then has; `RealDirectorLoopSearchTest` (`jvmTest`) runs the real generator, render cache, loop detector, buffers and consume loop (`LoopSearchRig`) through such a change; `RealDirectorStallTest` covers how long a track may take to open; `RealDirectorSlowOutputTest` covers an output that is slow to start, or never does; `RealDirectorBlockedAudioTest` covers where play goes on after the browser blocked audio; `RealDirectorRestoreFailureTest` runs the real persister over the director for restored tracks that fail;
`RealDirectorRestorePlaceTest` does the same for a queue that holds the restored track twice; `RealDirectorSetlistLoadTest` covers lists that fail, load slowly or are overtaken; `RealDirectorShuffleToggleTest`
covers the lists a shuffle toggle gives; `StallWatchdogTest` pins the watchdog's timing on virtual time.

## Why depend on this module

You almost never should directly — depend on `:api` for the types and let `:di`
provide the instance. Only `:cbox:common:player:director:di` depends on `:real`
(to construct it). The `commonTest` deps show the seams it needs at runtime:
a `Generator`, `Speaker`, `Repository`, `PlaylistsRepository`,
`FavoritesRepository`, `ChipboxSettingsManager`, and a `Hatchet` logger.

## Using it

`RealDirector` runs on the single-threaded dispatcher it is given (the graphs pass
`SageDispatchers.computation.limitedParallelism(1)`), and holds a mutex across every step that suspends, apart from library reads and closing the old source.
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
- **Source set:** `commonMain` (impl) / `commonTest` + `jvmTest` (tests)
- **SAGE/module dependencies:** `:cbox:common:player:director:api` (`api`); `implementation` of `:cbox:common:player:common:api`, `:cbox:common:player:generator:api`, `:cbox:common:player:speaker:api`, `:cbox:common:repository:api`, `:cbox:common:playlists:api`, `:cbox:common:favorites:api`, `:cbox:common:settings:api`, `kotlinx.coroutines.core`, `sage.common.logging`. Test deps add the matching `:fake` modules; `jvmTest` also uses `:cbox:common:player:speaker:real` and SAGE `:common:audio:output-fake` (`RealDirectorHungOutputTest`, the director over the real speaker), and `:cbox:common:player:generator:real` and `:cbox:common:player:buffer:real` (`RealDirectorLoopSearchTest`).
