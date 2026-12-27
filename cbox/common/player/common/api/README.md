# `:cbox:common:player:common:api`

> Shared player vocabulary and audio math — the types every playback stage agrees on.

The foundational `:api` for the playback pipeline: the session/transport types
(`Session`, `SessionType`, `RepeatMode`), the audio-math conversions and silence
helpers the stages share, and the loudness/volume building blocks (`EbuR128`,
`normalizationGain`, `VolumeProcessor`). As an `:api` it carries types and
small, dependency-free utilities only — depend on it to speak the pipeline's
common language. It is a pure types/utilities module: there is **no** matching
`:real` or `:di` sibling.

## Contents

- **Session & transport types** — `Session.kt` (`Session`: what to play, where
  to start, shuffle/repeat/modified flags, random `id`), `SessionType.kt`
  (`GAME`/`ARTIST`/`PLAYLIST`/`ALL_TRACKS`/`PLATFORM`/`SETLIST`/`SINGLE_TRACK`/
  `FAVORITES` — how the director resolves a setlist from `contentId`),
  `RepeatMode.kt` (`OFF`/`ALL`/`ONE` + `next()` round-robin).
- **Audio math** — `Utils.kt` (frame/sample/byte/millis conversions plus the
  `CHANNELS_STEREO`/`BYTES_PER_FRAME`/`SHORTS_PER_FRAME` constants and small
  `ShortArray`/`Long`/`Int` extensions). "Frame" = one stereo time slice;
  "sample" = one channel value.
- **Silence detection & shared rule** — `SilenceDetection.kt`
  (`SILENCE_THRESHOLD_AMPLITUDE`, `isBufferSilent`, `firstAudibleFrame`,
  `lastAudibleFrame`, `maxAmplitude`) for detecting digital silence, and
  `SilenceRule.kt` (`SilenceTracker`, `SilenceDecision`, `NO_AUDIO_ERROR_MESSAGE`):
  the one "5 s of continuous digital silence means no more audio" rule. It counts
  true continuous silence (the silent edges of audible buffers too), so verdicts
  don't depend on buffer size. The cache writer applies all of it (no-audio abort
  and trailing cut), the generator the leading abort, host-bench's uncached drain
  mirrors the writer.
- **Cache commit rule** — `RenderCommitGate.kt` (`RenderCommitGate`,
  `RenderCommit`): what the PCM cache writer commits for each rendered buffer —
  `SilenceTracker` decisions turned into frames to write (held silence written
  back as zeros, trimmed tails dropped) plus the running EBU R 128 measurement,
  trimming before measuring. Shared so the in-process writer and the web app's
  emulator worker commit identical files. `RenderStop.kt` (`renderStopError`)
  is the shared end-of-render rule: a core that stops producing frames with no
  error, not over and with no audio committed yet fails with
  `NO_AUDIO_ERROR_MESSAGE` instead of sealing an empty cache entry; a declared
  end or a stop after committed audio finishes normally.
- **Loop detection & play length** — `LengthSearch.kt` (`LengthSearch`, `ENDING_CHECK_SECONDS`): how long a
  song without a length is, from its committed audio; the one every render uses. It runs the detector, holds
  a loop back until 3:30 of audio in case the song still ends by itself, and answers `Ended` when the render
  ends or the level has not moved for the silence timeout, after at least 100 ms of audio that did. A stretch like that which is open at 3:30 (or at
  the detector's limit) is followed until it is decided. `LoopDetector.kt` (`LOOP_DETECTOR_VERSION`, `LOOP_SEARCH_LIMIT_SECONDS`,
  `LoopDetection`, `LoopDetector`): finds a repeating section in a rendered stereo stream by
  comparing 32 log-spaced band levels in dB over lags, with the answer final once found or after
  5 minutes (`Searching`, `Found`, `NoLoop`); `onSilentFrames` takes silence by frame count so it
  fits `RenderCommit.Commit.zeroFramesBefore`. `LoopLength.kt` (`loopPlayLengthMs`) is the pure
  length rule: intro plus the loop twice, or three times when twice is under 45 s, in
  milliseconds without the fade; `nextLoopEndMs` is where a play past that can still end with a loop.
- **Playback errors** — `PlaybackError.kt` (`PlaybackErrorReason`, `PlaybackError`):
  a failure's user-facing reason plus its diagnostic `detail` for logs. The player
  never carries user-facing wording; the UI resolves the reason through the
  director API's `playbackErrorStringId`.
- **Loudness measurement** — `EbuR128.kt` (BS.1770-4 / EBU R 128 integrated
  loudness in LUFS and 4× oversampled true peak in dBTP; internal `Biquad` and
  `TruePeak` helpers). One instance per measurement, not thread-safe.
- **Normalization math** — `Normalization.kt` (`NORMALIZATION_TARGET_LUFS`,
  `NORMALIZATION_TRUE_PEAK_CEILING_DBTP`, `normalizationGain` — the single
  source of truth for loudness gain, shared by the report log and the speaker).
- **Volume application** — `VolumeProcessor.kt` (in-place fade-out + keyed,
  smoothed gain registry for duck/master/normalization; the ramp, per-frame
  application and 16-bit clamp are SAGE's `GainProcessor`, with the fade-out
  passed in as a `FrameEnvelope`) and `VolumeDebugInfo.kt` (its observational
  snapshot).
- **Timeouts** — `PlaybackTimeouts.kt` (`STALL_TIMEOUT_MS` — the one patience
  knob shared by the director's stall guard and the `SilenceTracker` rule; and
  `OUTPUT_START_TIMEOUT_MS`, how long an audio output may take to start).

## Why depend on this module

Depend on `:player:common:api` whenever your stage needs the shared player
vocabulary: the director consumes `Session`/`SessionType`/`RepeatMode` and
`STALL_TIMEOUT_MS`, the generator and speaker use the frame/millis conversions
and silence helpers, the cache integrates `EbuR128` during render-ahead, and the
speaker applies `VolumeProcessor` + `normalizationGain`. It is a leaf `:api` with
no `:real`/`:di` of its own — the types and utilities are used directly, so
there's nothing to wire. Its dependencies are `sage.common.logging`
(`VolumeProcessor` takes a `Hatchet`) and SAGE's `:common:audio:gain`
(`VolumeProcessor`'s gain stage).

## Using it

```kotlin
// Audio math: convert a buffer's frame count to a position in milliseconds.
val positionMs = frameIndex.framesToMillis(sampleRate)

// Loudness: measure a render-ahead stream, then derive the speaker's gain.
val measurer = EbuR128(sampleRate = 44_100)
measurer.process(buffer, frameCount)
val gain = normalizationGain(
    loudnessLufs = measurer.integratedLoudness(),  // NaN until the first 400 ms
    truePeakDbtp = measurer.truePeakDbtp(),
)

// Volume: apply fade-out + smoothed modifications in place on the speaker side.
val volume = VolumeProcessor(hatchet)
volume.setNormalization(measurer.integratedLoudness(), measurer.truePeakDbtp())
volume.process(buffer, sampleRate, inputStartMillis, fadeStartMillis, fadeLengthMillis)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `sage.common.logging` (`api`),
  `sage.common.audio.gain` (`implementation`); none on other project modules
  (leaf within the pipeline)
