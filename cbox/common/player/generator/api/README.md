# `:cbox:common:player:generator:api`

> The producer stage of the playback pipeline — interface, events, and the production base class.

The `:api` module for the pipeline's **Generator** stage: it resolves a track id
to bytes, decodes it to PCM, and pushes `AudioBuffer`s into the downstream buffer
manager for the speaker to consume. Being an `:api`, depend on it to consume the
generator service or to subclass `BaseGenerator`. The production implementation
lives in `:cbox:common:player:generator:real`; in-memory doubles in
`:cbox:common:player:generator:fake`.

## Contents

| File | What it is |
| --- | --- |
| `Generator.kt` | The producer interface the `Director` drives: `events()`/`debugInfo()` hot flows plus the transport surface `startTrack`/`play`/`pause`/`stop`/`seek`/`seekOrRestart`/`release`. |
| `BaseGenerator.kt` | Production base class implementing `Generator`. Owns the single-coroutine decode loop, the 1-slot next-track `Channel`, leading-silence trimming (position 0 is the first sound, also for a seek; with the shared `SilenceTracker` abort; the trailing cut is the cache writer's), render-ahead wait (`Rendering` heartbeats), buffer fill/recycle, the fade start of each buffer (the length the source has by then, less the silence trimmed), and source teardown. Subclasses supply only a `PcmTrackSource.Factory`. |
| `GeneratorEvent.kt` | Sealed event type the loop emits: `Loading`, `Emitting(producedMs, trackId, cachedMs)`, `Rendering(cachedMs)`, `TrackChange` (a `data object`), `Error(message, reason)` (diagnostic text plus the user-facing `PlaybackErrorReason`: `NO_AUDIO` for the silence rule, otherwise `TRACK_FAILED`). |
| `GeneratorDebugInfo.kt` | Observational snapshot (current track, sample rate, `producedMs`, `looping`, last event/error, source diagnostics) for the debug PlaybackStatus screen. |
| `BaseGeneratorTeardownTest.kt` | `commonTest` regression guard: `stop()` must await the source close (so the next track's load can't race the singleton emulator's teardown) and a cold start resets the buffer pool. |
| `BaseGeneratorSeekTest.kt` | `commonTest` guard: `seek` returns false once the track was found to be over, so the director loads it again instead of taking the end for the new position's; a buffer that a seek landed in is read again from the target, and one that was rendered before it is told apart. |
| `BaseGeneratorRenderRaceTest.kt` | `commonTest` guard: audio the cache writer adds right after a read that found none is waited for, not taken as the end or filled with silence. |
| `BaseGeneratorPlayLengthTest.kt` | `commonTest` guard: buffers fade at the source's `playLengthMs` once it has one, and `seekOrRestart` starts a track over only if it is over at the offset because it got shorter. |
| `BaseGeneratorLeadingSilenceTest.kt` | `commonTest` guard: in a track that opens with silence a position is the same place after a start, a restart and a seek, the audio ends with the fade, and a seek to just before the shown end is still heard. |
| `BaseGeneratorSilenceRuleTest.kt` | `commonTest` guard on a one-buffer pool: 5 s of leading silence aborts with the shared message, and a shorter mid-track gap is emitted intact. |

## Why depend on this module

Depend on `:generator:api` when your code drives or observes the producer stage:
the `Director` holds a `Generator` and consumes `events()`. Subclass
`BaseGenerator` to add a decoding strategy without re-implementing the loop — the
production `RealGenerator` (`:real`) and the dev `SynthGenerator` (`:fake`) both
do exactly that. Tests can implement `Generator` directly (see `FakeGenerator` in
`:fake`) to drive the director's reducer without dragging a `Repository` /
`ContentSourceRegistry` / `ProducerBufferManager` into the fixture. The app wires
`:real`.

## Using it

```kotlin
// The Director observes events and drives transport:
generator.events()
    .onEach { event ->
        when (event) {
            is GeneratorEvent.Emitting -> /* BUFFERING -> PLAYING */ Unit
            is GeneratorEvent.Rendering -> /* render-ahead liveness */ Unit
            GeneratorEvent.TrackChange -> generator.startTrack(nextTrackId)
            is GeneratorEvent.Error -> /* surface error */ Unit
            is GeneratorEvent.Loading -> Unit
        }
    }
    .launchIn(scope)

generator.startTrack(trackId)   // queue + start the loop
generator.seek(positionMs)      // reposition, called from Speaker.seek. False: the track had ended
generator.seekOrRestart(positionMs, chosenLengthMs) // the same, but starts the track over if it got too short since
generator.stop()                // tears down current track (awaits source close)

// To add a decode strategy, subclass BaseGenerator and supply a factory:
class MyGenerator(/* deps */) : BaseGenerator(/* repo, registry, buffer, hatchet */) {
    override val pcmSourceFactory: PcmTrackSource.Factory = MyFactory()
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (+ `commonTest`)
- **SAGE/module dependencies:** `:cbox:common:player:common:api`, `:cbox:common:player:buffer:api`, `:cbox:common:player:cache:api`, `:cbox:common:repository:api`, `:cbox:common:contentsource:api`, `kotlinx.coroutines.core`, `sage.common.logging` (all `api`); `:cbox:common:repository:fake` (`commonTest`)
