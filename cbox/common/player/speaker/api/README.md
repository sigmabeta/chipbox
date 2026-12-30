# `:cbox:common:player:speaker:api`

> The consumer stage of the playback pipeline — interface, events, and the production base class with all the sink-agnostic logic.

The `:api` module for the pipeline's **Speaker** stage: it pulls `AudioBuffer`s
from the buffer manager, applies fade + loudness normalization, and writes them to
a platform sink. Being an `:api`, depend on it to drive the speaker or to subclass
`BaseSpeaker`. Platform sinks live in `:cbox:common:player:speaker:real`
(SAGE audio outputs: Oboe on Android / `SourceDataLine` on JVM); WAV/stdout/test doubles in
`:cbox:common:player:speaker:fake`.

## Contents

| File | What it is |
| --- | --- |
| `Speaker.kt` | The consumer interface the `Director` drives: `events()`/`debugInfo()`/`currentPositionMs()` plus transport (`prepareForPlayback`/`play`/`pause`/`stop`/`seek`/`switchTo`/`playOutTrack`/`discardRest`/`release`) and audio controls (`setDucked`, `setVolume`, `setNormalizationEnabled`, `setFadeInEnabled`, `setVolumeModification`/`clearVolumeModification`). `prepareForPlayback()` is the synchronous gesture-unlock seam (default no-op; the browser uses it to create/resume its `AudioContext`). |
| `BaseSpeaker.kt` | Production base class implementing `Speaker`. Owns the single-coroutine consume loop, the `VolumeProcessor` (fade + normalization gain re-derived from each buffer's live BS.1770 figures), `switchTo` filtering of stale-track buffers, `playOutTrack` discarding of all that comes after the track being heard (`discardRest` when that turns out to be over), `TrackChange` when a buffer starts another track or the same one over (a seek back to its start included), `Playing` once the sink has taken a buffer and started, drain, move the generator, flush and restart for a seek, position publishing, and buffer recycling. Subclasses implement only `onAudioReceived`/`teardown` (plus optional `flushSink`/`readSinkPositionMs`/`isSinkReady`/`awaitSinkReady`/`awaitSinkCapacity`/`hasAudioToPlay`/`hasSinkStarted`/`mustPlayOutBefore`/`onPaused`/`onResumed`/`onConsumeLoopEnded`/`onSeeking`/`onRanDry`/`onDiscardedAfterLastTrack`). A sink that holds audio says so with `hasAudioToPlay()`, and `Buffering` is reported only once it no longer does; `mustPlayOutBefore(sampleRate)` makes the loop wait likewise before a buffer the sink must be reopened for. Both waits end at once on a pause (which loses nothing), stop, skip or seek, and after 3 s at most. A sink that stops being ready while it still holds audio is waited for with `awaitSinkReady()` before it plays out the rest, so one the platform blocks there ends in its error and not in `Buffering`. While `isSinkReady()` is false, also after a wait, the loop reports `Starting` and `awaitSinkReady()` gates it before a buffer is dequeued, so an asynchronously-initialized sink keeps the opening frames and a terminal init failure exits the loop instead of draining it. |
| `AudioInitState.kt` | Pure lifecycle reducer for asynchronous sink initialization (`Idle → Preparing → Ready` or `Failed`), with one retry (`AudioInitState.MAX_ATTEMPTS`) and an explicit `Reset`. Used by the web `AudioWorklet` sink; tested under `commonTest` on JVM and Node. |
| `ClockPosition.kt` | Pure play-head position for a sink that has only a clock to go by: the web sink's `AudioContext.currentTime`. It starts when each track's first buffer is reached, after what was queued before it, also when the same track starts over, leaves out the time the queue was dry, and stops at the end of what was queued. |
| `SpeakerEvent.kt` | Sealed event type observed by the `Director`: `Starting` (waiting for the sink to take audio), `Buffering(positionMs)`, `Playing(positionMs, trackId, trackLengthMs)` (the length this play has, without the fade), `TrackChange(trackId)`, `Error(message, cause)`. |
| `SpeakerErrorCause.kt` | Why an `Error` ended playback: `Failed`, or `Blocked(positionMs)` when the platform doesn't let the sink play until the user asks again (a suspended or interrupted `AudioContext`), with what was heard of the track. Sinks report the latter with `BaseSpeaker.emitBlocked`. |
| `OutputSilenceInfo.kt` | The silence an audio output played in the music: frames that weren't there in time, and the platform's own underruns (null where unknown). |
| `SpeakerDebugInfo.kt` | Observational snapshot (playing track, position, loop state, underrun count, the output's silence counts, volume + resampler diagnostics) for the debug PlaybackStatus screen. |

## Why depend on this module

Depend on `:speaker:api` when your code drives or observes the consumer stage: the
`Director` holds a `Speaker` and consumes `events()`. Subclass `BaseSpeaker` to
add a sink without re-implementing the consume loop — every real sink
(`RealSpeaker`, `SourceDataLineSpeaker`, `FileSpeaker`, `TextSpeaker`) does exactly
that. Tests can implement `Speaker` directly (see `FakeSpeaker` in `:fake`). The
app wires the platform `:real` sink.

## Using it

```kotlin
// The Director observes events and drives transport:
speaker.events()
    .onEach { event ->
        when (event) {
            is SpeakerEvent.Playing -> /* position update */ Unit
            is SpeakerEvent.Starting -> /* the output isn't ready yet */ Unit
            is SpeakerEvent.Buffering -> /* nothing left to play: underrun, end or pre-roll */ Unit
            is SpeakerEvent.TrackChange -> /* refresh now-playing metadata */ Unit
            is SpeakerEvent.Error -> /* surface error */ Unit
        }
    }
    .launchIn(scope)

speaker.play()                 // start the consume loop
speaker.switchTo(trackId)      // forced track change: drop stale-track buffers, announce
speaker.playOutTrack(trackId)  // finish the heard track, discard what is queued after it
speaker.seek { generator.seek(ms) } // stop, drain queued buffers, make the seek, flush sink, restart
speaker.setDucked(true)        // 50% on transient audio-focus loss

// To add a sink, subclass BaseSpeaker:
class MySpeaker(/* deps */) : BaseSpeaker(/* bufferManager, hatchet */) {
    override fun onAudioReceived(audio: AudioBuffer) { /* write audio.data */ }
    override fun teardown() { /* release sink */ }
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.kmp.test` (the init reducer's `commonTest` runs on JVM and under `jsNodeTest`)
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (+ `commonTest`)
- **SAGE/module dependencies:** `:cbox:common:player:common:api`, `:cbox:common:player:resampler:api`, `:cbox:common:player:buffer:api`, `kotlinx.coroutines.core`, `sage.common.logging` (all `api`); `commonTest` also uses `:cbox:common:player:buffer:real`
