# Playback system

How a file becomes audio. The pipeline is a set of independent stages connected
by coroutine channels and event flows; the Director is the only piece that knows
about all of them. All interfaces are in `cbox/common/player/*/api`; impls in
`*/real`; DI in `*/di`. Most of it is `commonMain` (runs identically headless on
JVM); only the speaker sink and the native cores are platform-specific.

```
play(Session)
   │
RealDirector ── orchestrates, holds the state machine ──────────────┐
   │ start/stop/seek/skip                                           │
   ▼                                                                │
RealGenerator ── decode loop on IO ──► PcmTrackSource               │ merges
   │   picks Emulator by extension     (cache hit = file reader,    │ Generator.events()
   │   hashes source → PcmCacheKey       miss = live emulator +     │ + Speaker.events()
   │                                     render-ahead writer)       │ → reduce() → PlayerState
   ▼ AudioBuffer                                                     │ → ChipboxPlaybackState
RealBufferManager ── bounded queue + ShortArray pool per rate ──────┤
   ▼ AudioBuffer                                                     │
BaseSpeaker consume loop ──► onAudioReceived()                      │
   │  SAGE AudioOutput: Oboe (Android) / SourceDataLine (JVM)       │
   │  applies fade + loudness normalization                         │
   └────────────────── Speaker.events() ───────────────────────────┘
```

## Director — `cbox/common/player/director`

`Director` interface exposes four hot flows the UI/service observe:
`metadataState(): SharedFlow<Track?>`, `playbackState(): SharedFlow<ChipboxPlaybackState>`,
`sessionState(): SharedFlow<Session?>`, `errorEvents(): SharedFlow<PlayerErrorEvent>`.

`RealDirector` runs on a single-threaded dispatcher
(`Dispatchers.Default.limitedParallelism(1)`). Seeking or stopping the speaker
suspends, so requests and events also take turns on a mutex: each runs whole, in the
order it was made, and an event or list read that a newer request has overtaken is
dropped. Two things that can take long stay outside that mutex: reading the library,
and closing the source of the track being left (a sleeping network drive, a busy
browser worker). The model moves to the new track at once, so pause and stop always
take effect, and the generator starts it when the old source is closed. The speaker is cut over in between, so that
what it discards is all of the old track and none of the new one. It **merges**
`Generator.events()` and `Speaker.events()` and runs pure reducers `reduce(model,
event) → (nextModel, effects)`; effects (StartTrack, StopGenerator, SwitchSpeaker,
ArmWatchdog, EmitMetadata, PublishError…) are then executed. Transport methods
(`play/pause/stop/seek/skipForward/skipBack/setShuffled/duck/setVolume`) are
imperative entry points that launch onto the director scope. It owns track
sequencing/shuffle, the IDLE→BUFFERING→PLAYING→ENDING→STOPPED/ERROR transitions, and a
stall watchdog that synthesizes an error if the generator goes silent: for 15 s while it opens
a track, for 5 s once it has reported anything of it. While the speaker's output is still starting
(`SpeakerEvent.Starting`, `Model.isSpeakerStarting`) nobody takes the generator's buffers, so its
silence isn't held against the track: the speaker reports a failed start itself, within 12 s
(`OUTPUT_START_TIMEOUT_MS`), and if it doesn't, the watchdog reports the output, not the track, after
17 s. The 5 s start over once the output is ready. A source that takes more than 15 s to close
ends the session in `ERROR` (`STALLED`, with no track named: the next one was never tried), whether the
user left the track or it ended by itself (`Model.isClosingPrevious`); `Play`
waits for it again, and nothing is opened before it closes. A file that hangs can't be closed
either, and is reported once.

**Play recovery**: `play()` branches on the current state. `PAUSED` resumes; `STOPPED`
and `ERROR` both re-issue the current track (clearing `errorMessage`), from the top
unless it failed before a saved or sought offset could be used, or the browser blocked
audio (`SpeakerErrorCause.Blocked`): then it goes on from what was heard of the track,
which the error carries because the teardown resets the clock. Any other error starts the
track over, and so does picking a blocked one again in the queue. It is always loaded afresh: both
states have torn the generator loop and speaker sink down — a bare `generator.play()` would
spin on an empty channel while the UI looked alive. The re-issued track walks the
state back through BUFFERING→PLAYING via the normal Loading/Emitting reducers, which
re-spins both loops. With no current track (no session/setlist), `play()` logs a
warning and stays put.

**Pause**: only the user's `Play`, or `ResumeFocus` after a focus-loss pause, leaves
`PAUSED`. `Model.startStage` tracks a track the user asked for until its first
`Loading`, so a pause during that window (or while a session's list is being read)
holds. A skip while paused lands on the new track, still paused. Pausing the tail of
the last track (`ENDING`) resumes the tail; with nothing playing or loading, a pause
does nothing, so `STOPPED` and `ERROR` keep their restart-on-play behaviour.

**Restored sessions**: a session brought back at launch doesn't advance when its track
fails, until some of it has been heard. It ends in `ERROR` on the track the user left off at,
the stored snapshot stays as it was, and `Play` tries that track again from the saved offset,
as often as it takes. When the track is fine and only the next one, rendered ahead, failed,
nothing is reported: the session is left as at the end of a queue (`Model.renderFinished`), and
the next track is loaded again when the audio before it has played out. The same goes for any session that
is paused with a seek waiting for `Play`: the next track failing ahead doesn't take that away.

**Two positions**: `Session.currentPosition` is the track the generator is on,
`Model.audibleSlotId` the one being heard. `Model.cutTo` moves both, and is the only way to
direct playback at a track; `Model.backToAudible` returns the first to the second on a stop and
when what is being heard fails. They differ only while the generator is ahead: whenever nothing
plays they agree, and `Play` restarts that track. When the last track fails while the one before
it is still heard, both end on the failed one. Next and Previous count from the track being
heard, not the one rendered ahead: Next goes to the slot after the heard one (or wraps with
repeat-all), and Previous restarts the heard track when it is more than 3 s in or is the first
track, otherwise it goes to the slot before it.

`Model.slotsAhead` lists the slots the generator has gone on to since the one being heard, repeats
included; the speaker's `TrackChange` moves the highlight along it. What the queue shows is what plays:
when a reorder, a removal, a shuffle or a repeat mode puts something else after the heard track,
what was rendered ahead is dropped (`RealDirector.changeQueue`). The heard track plays to its end
(`Speaker.playOutTrack` discards what is queued after it, and `discardRest` the rest of a
second play the speaker had just started), the session is left as at the end of a queue,
and the track that now follows is loaded once that end is reached, with the gap a skip has. If the
same tracks still follow, nothing is interrupted. A skip and a new session use `playOutTrack` too, so that the start of
the next track isn't heard while the old source closes, and then again.

A track's title is read when the track is heard, or
when the session ends on it without that. The speaker reports a `TrackChange` also when the
same track starts over, so two copies in a row are told apart. A seek that comes after the generator
found the track over, but before the director handled its `TrackChange`, loads the track again at the new
position: `Generator.seek` says so by returning false. A seek past the end of a track goes
on in the next one (unless the track got shorter since that place was chosen; see "A length that
changes while the track plays"), and past the end of the last ends in `STOPPED`: the speaker says only once that
it has run dry (`Model.isSpeakerDry`), which can be before the generator says it is done. As a last resort, `ENDING` also ends 15 s
after the speaker last reported anything.

**Start-ordering constraint**: the speaker consume loop must start *before* the
generator emits its first `Emitting`. Start the speaker first, then the generator,
so the `Buffering` state can clear cleanly.

## Generator — `cbox/common/player/generator`

`Generator`/`BaseGenerator`/`RealGenerator` run a single decode loop on the IO
dispatcher. The loop pulls a track id from a 1-slot `Channel<Long>`, opens a
`PcmTrackSource`, calls `setSampleRate` on the buffer manager, then repeatedly
reads frames into borrowed `ShortArray`s and sends `AudioBuffer`s downstream.
Each iteration emits a `GeneratorEvent`:

- `Loading(trackId)` — before render starts, once the source of the track before has closed.
- `Emitting(producedMs, trackId, cachedMs)` — a buffer was produced;
  `producedMs` is the generator's watermark, `cachedMs` is how much is on disk; both count from the first sound.
- `Rendering(cachedMs)` — reader is ahead of the cache writer; waiting.
- `TrackChange` — current track ended (a `data object`).
- `Error(message)` — terminal (e.g. "cache writer fell behind reader" on heavy
  cores with a cold cache).

**Shared silence rule**: `SilenceTracker` in `:cbox:common:player:common:api`
defines that `STALL_TIMEOUT_MS` (5 s) of continuous digital silence means the
track has no more audio. Before any audible frame the track fails with
`NO_AUDIO_ERROR_MESSAGE` ("Track produced no audio within the first 5 seconds");
after audio has started a silent run of 5 s ends the track after the last
audible buffer (shorter gaps play as silence). `Ended.runStartFrame` is where
the run began — just past the last audible frame — and the cache writer drops
the whole held silent buffers, so up to one writer buffer (4096 frames, ~93 ms
at 44.1 kHz) of the run stays. The tracker counts true continuous silence
(including the silent edges of audible buffers), so its verdicts don't depend on
buffer size or alignment.

The app always plays through `RealPcmTrackSourceFactory` (`CachedFilePcmSource`
or `CachingPcmSource`); there is no uncached playback path. So the **cache
writer owns the rule**: it fails a no-audio track and seals the file after the
last audible buffer, dropping the held trailing silent buffers. The **generator**
only owns the leading trim/abort, which it re-checks on cached files (a no-op
there, since the writer only keeps a leading run under 5 s); after audio starts
it passes PCM through untouched.

**Position 0 is the first sound.** The silence that a track opens with isn't played, so every position (the
buffers' `frameIndex`, a seek, a resume, the play head) counts from its end: `BaseGenerator.silentStart` is
added wherever the source's cursor is set. The track's length is the source's and includes that silence, as
does a length that a loop search finds. So the fade starts that much earlier in positions
(`AudioBuffer.fadeStartMs`), and the audio ends when it does. `AudioBuffer.trackLengthMs` stays the whole length,
which is what is shown. Sessions saved before a seek counted this way can hold a position that was off by the
silence after a seek: they resume that much later in the music (always less than 5 s), or from the
beginning if the track is over there. Because the length shown includes the silence, a track without a fade, or
with one shorter than the silence, has no sound left in the last stretch before the shown end. A seek to there goes on
earlier by the silence (`BaseGenerator.moveTo`), so that it plays for as long as the screen shows to be left; a seek to the shown
end itself still goes on in the next track.

`UncachedPcmTrackSourceFactory` is host-bench-only; `host-bench cache --uncached`
drains it exactly as the writer would, so both modes report the same errors.

**Closing**: `stop` returns, and the next track loads, only once the previous source has closed,
since playback has one emulator object per core. The close is a job of its own: cancelling a wait for it
doesn't cut it short, and whoever comes next still waits for it.

## Emulators — `cbox/common/player/emulators` + `cbox/native/*`

`Emulator` (abstract) defines `loadNativeLib`, `loadTrackInternal(path)`,
`generateBufferInternal(buffer, frames): Int`, `teardownInternal`,
`getSampleRateInternal`, `getLastError`, plus a `supportedFileExtensions` list.
Each backend is a class over a handle to its own native instance, so any number can
run at once: `NativeEmulator` owns the handle on JVM/Android, `WasmInstance` in the
browser. Playback uses one emulator per backend, on one thread.
The base class tracks remaining frames (track length + fade) and flips
`trackOver`. `EmulatorProvider` holds the ordered list; `EmulatorSelector` picks
the first backend whose extension matches. Selection probes through
`Emulator.supportsExtension` (a suspend seam defaulting to the synchronous
extension list), so the browser's vgmstream backend can load its WASM module
before answering — a lazy load that happens only when the ordered lookup reaches
it, never for a shared extension an earlier backend already claimed.

Nine cores, each a JNI wrapper (`external` funs + `System.loadLibrary`):
GME (spc/nsf/nsfe/gbs), VGM (vgm/vgz), PSF (psf/minipsf/psf2…), USF (usf/miniusf),
SSF/DSF, 2SF (`twosf`), NCSF, GBA/mGBA (gsf), vgmstream (many streamed formats).
Each has a KMP `:real` wrapper (`cbox/common/player/emulators/<emu>/real`) plus an
Android-only `:native` CMake companion that packs the `.so`; the JVM target
host-builds the same `cbox/native/<emu>` tree into `apps/jvm/libs`. See
`apps/jvm/README.md` for the per-emulator host-build table.

## Cache + render-ahead — `cbox/common/player/cache`

`RealPcmTrackSourceFactory.open(track, bytes)` hashes the source + chain files
into a `PcmCacheKey(sourceHash, trackNumber, renderVersion)` (the backend's
`Emulator.renderVersion`; the sample rate lives in the file header, not the key)
and checks the cache before staging or loading anything, so a hit never touches
the emulator. It returns one of:

- `CachedFilePcmSource` — cache **hit**: a complete `.pcm` file; instant seek.
- `CachingPcmSource` — cache **miss**: a writer coroutine runs the emulator
  ahead, appending to a `.pcm.tmp` while the generator's reader trails it on the
  same file. A watermark `StateFlow<Long>` reports frames written;
  `awaitingRender` is true when the reader passes the writer. On completion the
  `.pcm.tmp` is atomically renamed to `.pcm`. Loudness (BS.1770) is integrated
  during the write and used by the speaker to normalize.
- `EmulatorPcmSource` — bare emulator, no caching/seeking.

Where a miss renders is a seam: `CachingPcmSource` consumes a `CommittedRender`
from a `LiveRenderLauncher`. The default renders in process; the web app's
`WorkerRenderLauncher` renders in its emulator worker (`chipbox-worker.js`) and
streams committed chunks back under a credit window, so the page's main thread
only appends. Both apply the same commit rule, `RenderCommitGate` (silence end
and loudness), per 4096-frame buffer, so they write identical files.

**Loop search** (on where the app supplies a `LoopSearchStore`, as all of them do). A track whose length was made up is rendered past it, for up to 5 minutes, while a
`LengthSearch` beside the gate looks for its loop, in the emulator worker on web. A loop waits until
3:30 of audio, and a song that ends by itself before that (it falls silent, the core stops, or its level stops
moving) gets its real end as its length, without a fade. The answer travels as a
`RenderStep.LoopSearched`; `CachingPcmSource` seals the file at the length found, and ends the open
play there too when its cursor is still early enough, or else with the loop it is in, reporting the length as
`PcmTrackSource.playLengthMs`. The answer is saved only once the file is sealed. A render that fails
after everything the play needed isn't a playback error: the file is sealed if its whole length was
rendered, and otherwise dropped with nothing saved. The rules are in
`:cbox:common:player:cache:real`'s README.

`PcmTrackSource` interface: `sampleRate`, `totalFrames`, `playLengthMs`, `cachedFrames`,
`awaitingRender`, `loudnessLufs`/`truePeakDbtp`, `suspend readFrames(buffer): Int`,
`suspend seek(frame)`, `isOver`, `getLastError()`.

## Buffer — `cbox/common/player/buffer`

`RealBufferManager` implements both `ProducerBufferManager` and
`ConsumerBufferManager` over two channels: `empty: Channel<ShortArray>` (producer
borrows arrays), which belongs to a `Pool` for one sample rate, and `full:
Channel<AudioBuffer>` (consumer receives envelopes), one queue for every rate.
`setSampleRate` replaces the pool (sized to ~500 ms of audio) and leaves the queue
alone, so the end of the track before is still played; `drain` and `reset` discard
the whole queue. `discardBefore(seek)` makes everything rendered before a seek stale (`AudioBuffer.seek`), also a
buffer that is sent only afterwards: the consumer never gets it. Backpressure is natural: the producer blocks on `getNextEmptyBuffer`
while every array is in use, the consumer blocks on `waitForNextAudioBuffer` when
empty. `AudioBuffer` carries `trackId`, `sampleRate`, `frameIndex`, the
interleaved L/R `ShortArray`, fade params, the track's length, and loudness/peak.

## Speaker — `cbox/common/player/speaker`

`Speaker`/`BaseSpeaker` run a single consume loop: when the sink isn't ready (`isSinkReady`,
default true) emit `SpeakerEvent.Starting` and wait for it (`awaitSinkReady`), poll (non-blocking) → on empty keep polling while the
sink still has audio to play (`hasAudioToPlay`), then emit `SpeakerEvent.Buffering` and block; detect track boundaries (emit
`TrackChange`, discard buffers for stale tracks and, after `playOutTrack`, for all that follows that track); apply fade + normalization;
write to the sink; recycle the array; emit `SpeakerEvent.Playing(positionMs, trackId, trackLengthMs)`.
`Buffering` therefore means that nothing is left to be heard: in `ENDING` the director stops the
speaker on it, which discards whatever the sink holds. A buffer at another sample rate waits in the same
way when the sink must be reopened for it (`mustPlayOutBefore`); a pause keeps that buffer. A sink that
isn't done after 3 s is given up on. That wait and the 2 s a write waits for a stuck output would
together reach the director's 5 s stall guard, so an output that a write gave up on isn't waited for
again until it takes audio: later writes to it wait only as long as their buffer lasts. An output that
recovers carries on from there, and the audio due while it was stuck is skipped. One that takes nothing for
another 2 s (not counting a pause) has failed: the speaker reports an `Error`, which ends the session on the
track being heard, and `Play` opens a fresh output. While playing out, an output that stands still for
1.2 s is given up on without waiting for the 3 s.
`Playing` comes after the write, and only once the sink has started (`hasSinkStarted`), because the first
buffers open the output: an output that fails reports its `Error` first, so a restored session keeps its offset.
`Speaker.prepareForPlayback()` is the synchronous gesture seam: the Director
calls it from `request` for play-starting requests before launching coroutine
work; browser sinks create/resume their `AudioContext` there, device sinks
no-op.

**A seek** plays its target from the first buffer on, and nothing from before it, however fast the generator is.
The generator may queue audio of the target at once, so `Speaker.seek` stops the consume loop and drains the
queue first, and only then has the generator make the seek (`moveProducer`); then it flushes the sink and starts
the loop. What the generator had rendered but not sent when the seek came is stale (`discardBefore`, above). When
the generator found the track over already, the loop stays stopped and the director loads the track again.

The fade + gain stage is `VolumeProcessor`, which applies its smoothed gain
through SAGE's `:common:audio:gain` `GainProcessor` (see `sage-integration.md`).

Sinks (platform seam). The device sinks play through SAGE's `:common:audio:output-*`
(`sage-integration.md`): `AudioOutputSpeaker` (`speaker/real`, shared JVM/Android)
queues each processed buffer into a stereo PCM ring that the output's renderer
drains, blocking the consume loop while the ring is full; on a sample-rate change it keeps the
output when it resamples in-app, and otherwise plays it out and rebuilds it; it starts, resumes and reopens
the output only once as much is queued as that asks for at once (`OutputFill`), or no other buffer waits, so that no
silence comes between those that do (an empty output waits up to 100 ms for more to come); it flushes ring + output
(+ resampler) on seek, and derives position from `framesPlayed` since the last
buffer's track frame. A disconnect reopens the output, on Android likewise (one in a pause does so on the resume); other output failures emit
`SpeakerEvent.Error` and the next buffer builds a fresh one. The renderer writes the silence itself when
nothing is due (after the end, while `Buffering`, during a seek), so the output counts only the silence in
the music; the counts are on the PlaybackStatus screen and in the log (`OutputSilence`).
- `RealSpeaker` (androidMain) — SAGE `AndroidAudioOutput` (Oboe, shared,
  non-low-latency, stereo).
- `SourceDataLineSpeaker` (jvmMain) — SAGE `DesktopAudioOutput` (`SourceDataLine`).
- `WebAudioSpeaker` (apps/js) — chipbox's own `AudioWorklet` sink. A suspended or interrupted
  `AudioContext` takes buffers without playing them, so before each one it waits
  up to 3 s for the browser to resume the context, then reports an `Error`. It does the same
  when the context stops running while the worklet plays out the end of the queue. That wait
  and the one for the worklet to load are reported as `Starting`. Its position runs with
  the context's clock, from when what was queued before a track has played out, and
  leaves out the time the queue was dry (`ClockPosition`). A context that still
  isn't running when the worklet has loaded and the start times out is `Blocked` too. One that was
  closed is `Failed`.
- `FileSpeaker`/`TextSpeaker` fakes — WAV file / stdout level meter (headless).

`SpeakerEvent`: `Starting`, `Buffering(positionMs)`,
`Playing(positionMs, trackId, trackLengthMs)` (the length without the fade; both null when unknown), `TrackChange(trackId)`, `Error(message, cause)`, with the cause `Failed` or `Blocked(positionMs)`.

## A length that changes while the track plays

A loop search can give the play that is open another length, up or down, at most once. It reaches the
listener with the audio:

1. The generator stamps each buffer with `playLengthMs ?: trackLengthMs` as its length, and that less the
   silence at the start as its fade start, after the read. The source takes on a length only while its cursor is before the fade it had so far and not
   past the new one, so buffers that are queued already end before both fades: there is one fade, and
   no jump in it.
2. The speaker reports the track and length of each buffer it plays in `Playing`. It is the source, not
   the generator, which may be on the next track or on a repeat of this one with another length.
3. The director sends the shown track again through `metadataState()` with that length, once per change
   (`PlaybackReducer.reduceHeardLength`). A read of the track that is answered later gets the heard length
   too, since the library may have the new one while this play ends at the old. The heard length is
   forgotten when another play starts.

A place in the track can lie past the end by the time it is sought to: it waited (a restored session, a
seek while paused or loading), or the new length wasn't shown yet. The director keeps the length that was
shown when the place was chosen (`Model.offsetLengthMs`), and `Generator.seekOrRestart` starts the
track from its beginning only if the place was before that end and the track is shorter now. So a seek to the shown
end, without the fade, goes on in the next track, as does one into silence that was cut off the end of the audio:
the length is still the same then. A session's saved position counts as reached, and starts the track over
whenever that is over there. A seek made before the track was shown never does.

A play that is past the new length when the answer comes takes on the end of the loop it is in instead. If
that is too late as well, the answer counts from the next play.

Whoever compares two emissions of `metadataState()` to skip repeats must compare the length as well as the id
(`MprisMediaControls`, `WebMediaSession`). Now playing and playlist detail keep the tracks they have read, and
give the played one the length it is sent with; a length that only counts from the next play shows there
once that begins.

## UI observation — `cbox/common/player-status`

`PlayerStatusViewModel` injects the `Director` and `combine`s
`metadataState()` + `playbackState()` into a `StateFlow<PlayerStatusState>`
(visible/isPlaying/isBuffering/isError + title/artists/artwork). The mini-player
and now-playing screens observe this. `ChipboxPlaybackState` carries
`state: PlayerState`, `position`, `generatorProducedMs`, `cachedMs`,
`skipForwardAllowed`, `errorMessage`.

## Threading summary

| Stage | Dispatcher | Invariant |
|---|---|---|
| RealDirector | `Default.limitedParallelism(1)` | single thread for `Model`, plus a mutex so each request or event runs whole |
| Generator loop | IO | one loop coroutine; no concurrent `readFrames` |
| Cache writer (CachingPcmSource) | IO | separate from the reader; on web the render itself runs in the emulator worker |
| BufferManager | caller's | atomic `Pool` swap; `@Volatile` |
| Speaker consume loop | `Default` | one loop; no concurrent sink writes |

> The internal constants/dispatcher names above were read from the impls at doc
> time — verify at the source files in `cbox/common/player/*/real` before relying
> on an exact number.
