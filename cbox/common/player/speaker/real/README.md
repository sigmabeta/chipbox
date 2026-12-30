# `:cbox:common:player:speaker:real`

> The production speaker sinks, playing through SAGE's audio outputs: Oboe on Android, a `SourceDataLine` on the JVM.

The `:real` implementation of `:cbox:common:player:speaker:api`. One shared
`BaseSpeaker` subclass, `AudioOutputSpeaker`, plays through a SAGE `AudioOutput`
(`:common:audio:output-api`); each platform binds the output it has. Depend on
`:api` for the interface and `BaseSpeaker`; the app wires the sink for the
platform it's building.

## Contents

| File | Source set | What it is |
| --- | --- | --- |
| `AudioOutputSpeaker.kt` | `src/main/java` (`jvmSharedMain`) | The `BaseSpeaker` over an `AudioOutput`, plus the `AudioOutputFactory` seam. Queues each processed buffer into a `PcmRing` the output's renderer drains (waiting while it is full, dropping the rest after a 2 s stall, and from then on after the buffer's own length until the output takes audio again; if it takes none for another 2 s, unpaused, that is a failure like any other), starts the output once enough audio is queued, keeps the output on an input-rate change when resampling in-app and otherwise plays it out and rebuilds it, optional in-app `Resampler` (else the output opens at the native rate and the platform resamples), pause to the output, resume to it once the buffers that waited are queued, seek `flushSink()` (ring + output + resampler), position from `framesPlayed` since the last buffer's track frame up to that buffer's end, `hasAudioToPlay()` until the output has played what it holds, disconnect → reopen once enough audio is queued (in a pause, on the resume), other failures → `SpeakerEvent.Error` and a fresh output on the next buffer. |
| `PcmRing.kt` | `src/main/java` | `internal` bounded stereo 16-bit queue between the consume loop and the render thread; converts to floats at `÷ 32767` on read. |
| `OutputFill.kt` | `src/main/java` | `internal`: how much audio an output asks for at once when it starts, resumes or reopens, and how long to wait for it. |
| `OutputLead.kt` | `src/main/java` | `internal` measurement of how far an output renders ahead of what it has played. |
| `OutputSilence.kt` | `src/main/java` | `internal`: writes the silence the output is meant to play, so that SAGE neither counts nor warns about it, and publishes and logs the counts of the rest. |
| `FrameTally.kt` | `src/main/java` | `internal` lock-free count of frames, for `OutputSilence`. |
| `RealSpeaker.kt` | `src/androidMain` | Android binding: SAGE `AndroidAudioOutput` (Oboe) opened stereo, performance `None`, sharing `Shared`, media/music, no Oboe resampler — the path the replaced `AudioTrack` took. Pins the consume loop to a dedicated `THREAD_PRIORITY_URGENT_AUDIO` thread. |
| `SourceDataLineSpeaker.kt` | `src/jvmMain` | Desktop binding: SAGE `DesktopAudioOutput` (`javax.sound.sampled.SourceDataLine`) opened stereo with its default four-burst line. |

The shared consume-loop, fade, normalization, and recycling logic all live in
`BaseSpeaker` (`:api`) — these classes implement only the sink seam. There is **no
`:di` module** for the speaker stage in this set; each platform's app graph
constructs its own sink directly.

## Behaviour to know

- **Stereo.** The output is opened with `AudioStreamOptions.STEREO` and the ring
  keeps the pipeline's interleaved L/R frames, so the stereo image is unchanged.
- **Buffering.** The ring holds 2048 frames on the desktop and 4096 on Android,
  where SAGE's Android output can need two back-to-back renders before the writer
  refills (a burst above 2048, or two smaller bursts at once). On
  the desktop the line (4 × 512 frames) plus the ring equal the replaced speaker's
  4096-frame line. On Android, SAGE keeps its own ring of at least 10 ms or four
  bursts ahead of the device, so somewhat more audio is queued than with an
  `AudioTrack` at `getMinBufferSize`; a seek flushes all of it.
- **Starting.** SAGE's Android output renders four bursts before it starts, and the device takes two more, all
  while `start()` holds up the speaker: 11,532 frames (240 ms) on a phone with 1922-frame bursts. So `OutputFill` works
  out what an empty output asks for, and the speaker queues that much before it starts, reopens or, after a seek in
  a pause, resumes one. If too few buffers wait, it gives more up to 100 ms to come, then plays what it has, and what
  is missing is silence after that. The burst isn't known before a stream is open, and can change with the next: a
  Pixel 6a and 7 went from 1924 to 2405. No property predicts it (`PROPERTY_OUTPUT_FRAMES_PER_BUFFER` says 96 to
  144 on phones that take 1922 or more). So the largest burst, 50 ms, is assumed unless the last stream had bursts of
  25 ms or less, and the ring takes up to 12,288 frames for it. A stop or a disconnect makes the speaker forget those
  small bursts, since the next stream may be on another device; a rebuild for another rate doesn't. What the output
  doesn't take stays in the ring. At 48 kHz, a start or a reopening leaves 756 frames with 1922-frame bursts and 3060
  with the smallest seen (1538, a Fire 7), within the 4096 of steady play. A seek in a pause leaves two bursts more,
  which the device kept: 4600 and 6136, up to 43 ms over. With bursts below 1365 frames, a start for which the largest
  burst is assumed (the first, and the first after a stop or a disconnect) leaves more than 4096 too: 11,136 with 192.
  Until the excess has played, changes of volume, fades and ducking are heard later than usual, and track changes
  reported earlier, by as long as it lasts: for 192-frame bursts up to 147 ms at 48 kHz, and about 160 ms at 44.1 kHz
  in OS mode.
  `Playing` is reported once the output has started, or plays again after a pause. The
  desktop output doesn't hold up the speaker, and starts with the first buffer.
- **Resuming.** An output plays on for a moment before a pause takes effect, and asks for that much again
  as soon as it is resumed. So on a resume the speaker first queues the buffers that wait, up to four bursts or a full
  ring, and resumes the output then or when there is no other buffer; it never waits for one. Silence is left only
  where the ring ran empty before the pause took effect or fewer frames wait than the output asks for. With bursts
  above 1024 frames the ring can hold more than 4096 frames right after a resume (7688 at most with 1922-frame
  bursts, 9620 with 2405), so for a moment a change of volume is heard up to 75 ms (115 ms) later than in steady play.
  After a seek in a pause the output is empty, and is filled like one that starts. It stays paused until there is audio for it.
  If a seek comes before a resume has reached the output, that is resumed before the producer moves, so that the
  device's last audio isn't heard after the seek. A seek in a pause leaves it paused, and there that audio is.
- **Disconnecting.** When the device goes away the output is reopened on the current one, and what the
  speaker still has queued is played there; what SAGE and the device had taken already is lost. In a pause
  the output stays closed, since a stream that is opened plays at once, and is reopened when it would have
  been resumed, or after a seek or a skip once audio for it is queued. (A skip in a
  pause starts the consume loop for a moment, which must not open anything.) If reopening fails, the error is
  reported then, and not during the pause. On Android a reopening fills the new stream as a start does, also during
  playback: the error listener only notes that it is due, and the consume loop queues the audio and reopens the
  output. A source too slow to fill the output within the 100 ms wait still leaves silence after what was queued. When
  the listener reopened it at once instead, with the 4096 frames of steady play, up to 72 ms of
  silence came about 0.1 s into the music on a OnePlus 7 Pro (21 of 30 disconnects, simulated by
  calling the listener while the old stream went on taking audio). There the music now goes
  on, in one piece with buffers enough, 83 to 165 ms after the disconnect instead of 75 to 129 ms, and up to
  100 ms later still if buffers are missing. The desktop output asks for no more than the ring holds, and is
  still reopened at once. If nothing is queued when playback goes on after a disconnect, there
  is nothing left to play, and the output stays closed until there is.
- **Playing out.** An `AudioOutput` can't be drained, and `stop()` discards. Before the
  speaker reports that it has run dry (on which the director stops it at the end of the
  queue), or reopens the output for another rate in OS mode, it waits until its ring is empty
  and the output has played as many more frames as it renders ahead (`OutputLead`, measured
  while it plays). It can wait up to about a burst too long, which is silence, or longer when
  a seek came right after the output opened. `BaseSpeaker`
  ends the wait after 3 s at most, and the speaker itself once the output has stood still for
  1.2 s. There is no wait once the output was given up on, until it takes audio again. Audio
  due while an output was stuck is skipped if it recovers.
- **Silence.** The output's `shortfallFrames` and `underrunFrames` are sampled at most once a second as
  buffers arrive and shown on the PlaybackStatus screen. They are logged when they grow (every 10 s at
  most) and when the output closes. The silence after the end, while the speaker reports `Buffering` and
  during a seek is written by the speaker, so it isn't in them. A gap that ends before the output has
  run dry is added to the shortfall, but for what a pause or a reopened stream adds to it, up to
  the first buffer after it. A gap that is still open when the device disconnects may not be counted.
  `underrunFrames` is unknown on the desktop. SAGE's own warning about a renderer that falls behind goes
  to `Hatchet` too, on a thread of SAGE's.
- **Precision.** 16-bit samples go to the output as `sample / 32767`; the desktop
  output converts back exactly, except `-32768`, which plays as `-32767`.
- **Native code.** Android pulls in SAGE's `:common:audio:output-native`
  (`libsage_audio_output.so`, Oboe and `libc++_shared.so`), built with the NDK and
  CMake whenever the APK is assembled. Chipbox's emulator libraries link the static
  STL, so there is no duplicate `libc++_shared.so` to pick. CI's APK jobs get the
  NDK and CMake from the SAGE setup action's `android-native: auto` (chipbox has
  CMake sources of its own); the jobs that set `android-native: 'false'` (lint,
  static analysis, unit and screenshot tests) never build the native module.

## Why depend on this module

The platform app graph depends on `:real` to construct the appropriate sink
(`RealSpeaker` on Android, `SourceDataLineSpeaker` on JVM) and bind it as the
`Speaker`. Pipeline/UI code depends on `:api`, not here. WAV/stdout/test sinks live
in `:fake`.

## Using it

```kotlin
// Android graph:
val speaker: Speaker = RealSpeaker(
    bufferManager = consumerBufferManager,
    hatchet = hatchet,
    resampler = resampler,          // null = OS resampling
    outputSampleRateHz = deviceRate,
)

// JVM graph:
val speaker: Speaker = SourceDataLineSpeaker(
    bufferManager = consumerBufferManager,
    hatchet = hatchet,
    resampler = resampler,
    outputSampleRateHz = deviceRate,
)

// Tests: any AudioOutput through the factory seam, e.g. SAGE's FakeAudioOutput.
val speaker = AudioOutputSpeaker(
    bufferManager, hatchet, resampler = null, outputSampleRateHz = 48_000,
    outputOptions = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO),
    outputFactory = { rate, options, renderer -> FakeAudioOutput(renderer, rate, options = options) },
    dispatcher = Dispatchers.Unconfined,
)
```

## Module facts

- **Plugin:** `sage.kmp` (no `sage.kmp.js` — the web sink is `WebAudioSpeaker` in `apps/js`)
- **Targets:** Android + JVM
- **Source sets:** `src/main/java` (`jvmSharedMain`: `AudioOutputSpeaker`, `PcmRing`, `OutputFill`, `OutputLead`, `OutputSilence`, `FrameTally`), `src/androidMain` (`RealSpeaker`), `src/jvmMain` (`SourceDataLineSpeaker`), `src/test/java` (`jvmSharedTest`), `src/jvmTest` (the desktop smoke test), `src/androidDeviceTest` (the phone test)
- **SAGE/module dependencies:** `:cbox:common:player:speaker:api`, `:cbox:common:player:buffer:api`, SAGE `:common:audio:output-api` (`api`); SAGE `:common:audio:output-real` (which brings `:common:audio:output-native` at run time on Android), `:cbox:common:player:resampler:api`, `:cbox:common:settings:api`, `kotlinx.coroutines.core`, `sage.common.logging` (`implementation`); SAGE `:common:audio:output-fake` and `:testing:test-support` (tests); `:cbox:common:player:buffer:real` and AndroidX Test (device test)
- **Tests:** `AudioOutputSpeakerTest` (stereo layout, output rate per resampler mode and its rebuild, the queue streaming a buffer bigger than itself in order, the stall drop, seek flush, pause/resume, position in both modes, start failure, disconnect reopen, other failures, teardown), `AudioOutputSpeakerPlayOutTest` (the consume loop in virtual time over an output that renders ahead: the end of the queue and a rate change are heard in full, and stop, skip, seek, pause, a stuck output and a late buffer during the wait), `AudioOutputSpeakerResumeTest` (a resume with buffers waiting plays them without silence before them; a full ring, an empty queue, and a pause, seek, stop, disconnect or change of rate before the first buffer; a seek in a pause plays in one piece), `AudioOutputSpeakerStartTest` (a first start, a resume, a seek in a pause and a reopening, in a pause or while playing, play in one piece over an output with 1922-frame bursts; short tracks, slow sources, and a pause, seek, skip or stop before the start or the reopening), `AudioOutputSpeakerPausedDisconnectTest` (a disconnect in a pause stays silent until the resume, which plays what was queued; a pause and a second disconnect while the output reopens, a reopening that fails, and a seek, skip, stop or change of rate before the resume), `AudioOutputSpeakerSilenceTest` (which silence is counted, published and logged, over the same `AudioOutputSpeakerRig`), `PcmRingTest` (wrap-around, short reads, clear, the exact 16-bit round trip through the desktop conversion), `OutputFillTest` (the amounts), `OutputLeadTest` (when a flush ends the measurement), `FrameTallyTest` (a render held up across a take), and `SourceDataLineSpeakerSmokeTest` (the desktop binding on a real line: plays silence, the position advances, a rate change reopens the line, and the output's warning reaches `Hatchet`; passes with a SKIP line where no audio line exists). `RealSpeakerSilenceDeviceTest` plays a quiet tone through `RealSpeaker` on a phone for about 45 s and requires that no shortfall is counted in steady play, nor for a pause, a slow seek, the end of the queue and a refill after it; it logs the platform's underruns. `RealSpeakerStartDeviceTest` keeps every frame the output is given on a phone, for about 90 s, and requires that none is silence once the music has begun after a start, a resume, a seek in a pause and a disconnect in one or while playing (simulated: the test calls the listener, and the old stream goes on taking audio until the speaker stops it); it logs what was rendered when, and how long the first music took. Run them with `./gradlew :cbox:common:player:speaker:real:connectedAndroidDeviceTest`; the gate and CI only compile them (`deviceTestCompile`). SAGE's `AndroidAudioOutputDeviceTest` covers the output itself.
