# `:cbox:common:player:cache:real`

> The render-ahead PCM cache — emulate-once to a `.pcm` file, replay instantly, normalize loudness, evict on an LRU cap.

The `:real` implementation of `:cbox:common:player:cache:api`. It provides the
production `PcmTrackSource.Factory` that decides — per track — whether to serve
from a complete cached `.pcm` file or to start a render-ahead session that runs a
native emulator into a cache file while the generator's reader trails it. Depend
on `:api` for the `PcmTrackSource`/`Factory` interfaces; this module is the
production binding, provided to the `AppScope` graph (there is no cache `:di`
module — the factory is wired elsewhere).

## Contents

Grouped by role:

- **Factories** — `RealPcmTrackSourceFactory` (production: emulator-by-extension
  selection through `EmulatorSelector`, source hashing, cache-hit vs render-ahead
  decision, janitor wiring; the cache is checked **before** staging or
  constructing the emulator for every backend, and the hit's sample rate comes
  from the file header, so a warm hit does zero native loads/teardowns — and on
  JS skips the WASM module fetch)
  and `UncachedPcmTrackSourceFactory` (cache-bypass fallback: live emulator per
  track, no read-through, no writer, no janitor — not wired into the app; only
  host-bench's `cache --uncached` uses it).
- **`PcmTrackSource` implementations** — `CachedFilePcmSource` (cache **hit**:
  random-access reads over a complete file, no emulation), `CachingPcmSource`
  (cache **miss**: a writer coroutine races the emulator into `.pcm.tmp` while the
  reader trails on a separate handle, publishing a `watermark` and `awaitingRender`;
  an overlapping writer of the same key gets a numbered `.N.pcm.tmp` name;
  writes what its `CommittedRender` commits under the shared silence rule — a track
  with no audible frame within 5 s fails, a 5 s silent run after audio seals the
  file, shorter gaps stay as zeros — records the loudness, atomically promotes to
  `.pcm` on completion), and
  `EmulatorPcmSource` (bare live emulator, all native calls
  confined to the emulator dispatcher; `seek` unsupported; `measureLoudness`
  toggles its own BS.1770 pass — off when `CachingPcmSource` is the measurer).
- **Live render seam** — `CommittedRender` (`next()` returns `RenderStep`s:
  committed chunks with leading zero frames as a count, then `Finished` with the
  loudness and any silence trim, or `Failed`), `LiveRenderLauncher`
  (`prepare(emulator)` before the cache file opens, then `start(...)`), and the
  default `InProcessRenderLauncher` / `InProcessCommittedRender`, which runs the
  emulator in process and applies `RenderCommitGate` per `RENDER_BUFFER_FRAMES`-frame
  buffer, as the writer always did. `CachingPcmSource` consumes a `CommittedRender`; it
  appends, publishes the watermark and promotes the file, and no longer decides
  anything about silence or loudness itself. `RealPcmTrackSourceFactory` takes a
  `renderLauncher`, defaulting to an `InProcessRenderLauncher`; the web app
  passes one that renders in its emulator worker. A launcher whose
  `takesTrackInMemory` is true (the worker's; the default is false) gets the
  track's files as a `StagedTrack` of `StagedTrackFile`s through `startInMemory`
  instead of a staged directory: nothing is written to the factory's file
  system, and each chain file is fetched once per open for both the hash and
  the render (a memo local to the open). The in-process launcher keeps the
  defaults, so Android and desktop stage and fetch exactly as before.
- **Loop search** — `LoopSearch.kt`: `LoopSearchStore` (the switch: null means
  no searching) and the internal `LoopSearch`, which turns a
  render's answer into the file's end and the play's. See "Loop search" below.
- **On-disk format** — `PcmCacheFile` (okio-backed read/write `object` with nested
  `Writer`/`Reader`/`Header`: writes the 128-byte little-endian header, appends
  body frames, flips the completion flag, cuts off frames past the
  sealed end and atomically renames temp→final, replacing a file of another track
  length, or deletes the temp when that fails; a delete Windows refuses while the reader
  is open is retried by `CachingPcmSource.close`; readers reject incomplete/mismatched files) and `PcmCacheHasher` (FNV-1a 64-bit hash of
  source bytes **plus** sorted chain files → the key's `sourceHash`; its fold is an
  `expect`: the JVM's uses `Long`, the browser's 32-bit halves, since Kotlin/JS `Long`
  arithmetic made hashing a 10 MB `_lib` a ~250 ms main-thread task, against ~20 ms now.
  The hasher folds source bytes with `fnv1a64FoldYielding`: the same fold on the JVM,
  and on the browser 1 MB slices with a timer-task yield between them, so the page
  can paint while a large `_lib` hashes).
  `PcmBytes` converts 16-bit samples to and from the file's little-endian bytes:
  an `expect` with a portable loop on the JVM and typed-array views on JS
  (encoding is one view, decoding one `set`), so the web cache doesn't spend
  main-thread time per sample.
- **Web file systems** — `MemoryFileSystem` (an okio `FileSystem` held in memory
  in 64 KiB blocks, so appends grow a file in place instead of copying it) and
  `PathRoutingFileSystem` (sends one directory tree to one file system and the
  rest to another). The web app routes its PCM cache directory to a
  `MemoryFileSystem` and everything else to okio's `FakeFileSystem`. Nothing
  here is persisted: a reload starts with an empty cache.
- **Cache maintenance** — `PcmCacheJanitor` (startup sweep of partial/corrupt
  files, lock-free `inUse` protection set, mtime-LRU cap enforcement) and the
  `CacheFileTouch` `expect`/`actual` set-mtime helper (see source-set facts).
- **Input staging** — `TrackStager` (`stageTrack`: writes source + chain files
  into a per-track dir the native emulator can read; unpacks RSN archive members
  to a staged `.spc`; `stageTrackInMemory` returns the same files, names and
  errors as bytes for an in-memory launcher) and `ArchiveStaging` (`playbackExtension` /
  `asStagedPlaybackTrack` helpers keeping RSN's archive-vs-member identity in
  lockstep).
- **Logging** — `LoudnessLog` (the shared one-line LUFS / true-peak / gain report
  emitted by both cache sources).
- **Tests** (`commonTest` + `jsTest` + `jvmSharedTest`) — `LoudnessLogTest`,
  `PcmCacheHasherTest` (published FNV-1a vectors; the fold against the `Long` reference),
  `InMemoryStagingTest` (an in-memory launcher gets the staged files with nothing
  written, each chain file fetched once, and staging's errors), JS-only
  `Fnv1aSlicedJsTest` (the sliced fold against the reference around slice
  boundaries, and that it lets a waiting task run),
  `PcmBytesTest` (each actual against the portable loop), and
  JVM-only `MemoryFileSystemTest`, `CachingPcmSourceTest`,
  `EmulatorPcmSourceConfinementTest`, `EmulatorPcmSourceLoudnessTest`,
  `RealPcmTrackSourceFactoryTest`, `PcmCacheFileTest`, `PcmCacheJanitorTest`, and
  `CachingPcmSourceParityTest` (the writer before the seam, kept verbatim as a
  reference, against the seam over fixed and randomized emulators: same file
  bytes, frame count, loudness and errors). Loop search: `CachingPcmSourceLoopSearchTest`
  (a render scripted step by step), `RealPcmTrackSourceFactoryLoopSearchTest` (the real
  detector over `SyntheticMusic`), `InProcessCommittedRenderLoopSearchTest` and
  `PcmCacheFilePromoteTest` (every file system the cache runs on).

## Silence handling

The app plays every track through `RealPcmTrackSourceFactory`, so the cache
writer's commit rule, `RenderCommitGate` (`:cbox:common:player:common:api`), is
the one place the trailing half of the shared silence rule runs (the generator
only trims and aborts on leading silence). It runs wherever the render runs (in
process, or in the web app's emulator worker). The render reads 4096-frame
buffers and feeds each to `SilenceTracker`: it holds
whole silent buffers, writes them back as zeros when audio resumes, and on a
5 s run drops them and seals the file. An audible buffer is always written
whole, so the file ends at the end of the last audible buffer.

The tracker measures true continuous silence: the silent tail after an audible
buffer's last audible frame and the silent prefix before the next one's first
audible frame count toward the 5 s. Before the shared rule the writer counted
whole silent buffers only, so a gap now ends the track (or fails it, before any
audio) up to two buffers' worth of partial silence sooner than it used to.

A source that stops producing frames with no error, not over, before any audio
was committed fails with `NO_AUDIO_ERROR_MESSAGE` instead of sealing an empty
cache file; a declared end or a stop after committed audio finishes normally.
The in-process render and the web emulator worker share that decision through
`renderStopError`.

## Loop search

Off unless `RealPcmTrackSourceFactory` gets a `loopSearchStore`, as it does in every app
(`RepositoryLoopSearchStore` in `:cbox:common:player:generator:real` on Android and desktop,
`StorageLoopSearchStore` in `:cbox:common:browserstate` on web). With one, and a launcher whose
`searchesForLoops` is true:

- A track with a made-up length (`Track.hasMadeUpLength`) that this detector version
  hasn't searched always misses the cache. Its render gets a budget of the detector's
  5 minutes, and the render (`InProcessCommittedRender`, or `ChunkedRender` in
  the web app's emulator worker) feeds the committed audio to a `LengthSearch` and
  sends one `RenderStep.LoopSearched`: a loop, no loop, or where the song ended by itself.
- A loop is played twice, or three times when twice is under 45 s (`loopPlayLengthMs`). It
  isn't answered before 3:30 of audio, because a song can repeat itself and still end.
- A song that ends by itself, with or without a loop before that, is as long as it is. It
  ends where the last sound does, to the frame (the length is rounded up to a whole
  millisecond), before any trailing silence the last written buffer still has. A chip that holds
  its last level for good never goes silent, so a level that hasn't moved for the silence
  timeout ends the song too, where it began to be held. Only a search looks for that; other
  tracks have a length of their own.
- The file is sealed at the length found (2:30 for no loop) plus the fade, or where the
  audio ends if that is earlier; for a song that ends by itself exactly there, without a fade.
  The header holds that length and the loudness up to the last chunk that ends by there. For a
  song that ends by itself it is the chunk the end is in, whose remainder is silent.
- The play that is open ends at the new length too, and reports it as `playLengthMs`,
  unless its cursor has passed that length or reached the planned one, where the fade
  begins. Past the new length it fades at the end of the loop it is in, if that is no later
  than its planned end, and reports that. Otherwise it goes on as planned. The writer renders to
  the later of the two ends. A play that is past the end of a song is over at once. The cursor and the end are one value (`PlayWindow`), changed by compare-and-set,
  and a read claims its frames before reading them, so the two can't cross.
- The answer is saved only once the file is sealed, so a length the core can't render to
  is never stored. The save runs on its own and never holds up playback or the close. A
  search that is closed before the file is sealed saves nothing, keeps no file and is
  repeated on the next play.
- A render that fails is judged by the frames it *rendered*, silence it still held
  included (`RenderStep.Failed.framesRendered`):
  - The play lost audio: a playback error, as without a search. What counts is the
    planned end, or the play's own end if the answer moved it up.
  - Everything up to the sealed end was rendered: sealed and saved, as if the track had
    ended there. A loop that was held back until 3:30 is answered before the failure. With no
    answer at all this counts as no loop, at 2:30 plus the fade,
    except on a `DETECTED` track, whose earlier length a failure must not withdraw.
  - Anything else: no error, no file, nothing saved. The play ends with what is written.
- A write that fails (a full disk) never seals the file or saves anything. It is an error
  only if the play lost audio: when all that is missing before its end is a silent gap
  that reaches it, the play ends with what is written. A loop that was still held back is lost with
  it, as it is when the web app's worker dies.
- Every other track hits only an entry whose header has the track's own length, since
  two copies of a song share a key but may not share a length.

A search needs up to 5 minutes of audio on disk (53 MB at 44.1 kHz) until the source closes. In the
web app that is memory; `MemoryFileSystem` drops the blocks past the end when the sealed file is cut.

## Why depend on this module

Only the DI/wiring that binds the cache `Factory` into the `AppScope` graph
depends on `:real` directly — it constructs a `RealPcmTrackSourceFactory` from the
emulator list, staging/cache dirs, an okio `FileSystem`, the content-source
registry, and a `Hatchet`. Pipeline code (the generator) depends on `:api`, not
here. Tests that need real cache behaviour (not a `FakePcmTrackSource`) may depend
on `:real`.

## Using it

```kotlin
// Production factory: one instance serves the whole pipeline.
val factory: PcmTrackSource.Factory = RealPcmTrackSourceFactory(
    emulators = emulators,
    stagingDir = stagingDir,
    pcmCacheDir = pcmCacheDir,
    fileSystem = FileSystem.SYSTEM,
    contentSourceRegistry = registry,
    hatchet = hatchet,
)

// open() picks the emulator by extension, hashes the source, then returns either a
// CachedFilePcmSource (hit) or a render-ahead CachingPcmSource (miss) — the caller
// just sees a PcmTrackSource and reads frames.
val source = factory.open(track, fileBytes)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` + `jsMain` + `src/main/java` (`jvmSharedMain`) — the
  `touchLastModified` set-mtime helper is an `expect` in `commonMain` with a
  `java.io.File` `actual` in `src/main/java` (covers both Android and JVM) and a
  no-op `actual` in `jsMain`. `PcmBytes` and the hash fold follow the same pattern
  (`PcmBytesJvm.kt`/`PcmBytesJs.kt`, `Fnv1aJvm.kt`/`Fnv1aJs.kt`). Tests live in `commonTest`, `jsTest`
  (run by `jsNodeTest`) and `jvmSharedTest` (`src/test/java`).
- **SAGE/module dependencies:** `:cbox:common:player:cache:api` (`api`), `:cbox:common:player:emulators:api` (`api`), `okio` (`api`), `:cbox:common:contentsource:api`, `:cbox:common:player:common:api`, `:cbox:common:utils:api`, `kotlinx.coroutines.core`, `sage.common.logging` (all `implementation`); `:cbox:common:player:cache:fake` (`jvmSharedTest` only)
