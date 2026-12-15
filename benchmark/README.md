# `:benchmark`

> Macrobenchmark module — measures `apps/android`'s core-screen scroll performance
> and app startup, and the raw-core audio real-time factor, all on a real device,
> writing one perfbench result per axis.

An Android Test (`com.android.test`) module that macrobenchmarks the installed
`:apps:android` app. It instruments the real APK from outside (self-instrumenting,
`targetProjectPath = :apps:android`): one test scrolls each core surface — the
BrowseByGame grid, Home, the BrowseAllTracks list, and artist detail — and records
frame timing + the Compose trace sections each screen emits (`ui` axis); another
measures cold and warm startup up to first content (`startup` axis); a third
renders **every supported file in the pushed corpus** through the raw emulator
core and reports real-time factor (`audio` axis); a fourth probes the production
PCM cache (`cache` axis). Each assembles a SAGE perfbench result (device
fingerprint + axis + chipbox's fixture hash and provenance) with
[`:testing:perfbench-core`](../testing/perfbench-core/README.md) and writes it with
SAGE's [`perfbench-device`](../sage/testing/perfbench-device/README.md) helpers;
the audio axis reuses
the render engine from
[`:testing:abrender-core`](../testing/abrender-core/README.md). It's a leaf — nothing
depends on it.

## Deterministic library

A scroll benchmark needs a library, and a scan inside the measured loop would
swamp the frames. Instead the `:apps:android` **`benchmark` build type** seeds
itself from a **library snapshot** pushed to a fixed shared external location, once at
startup, before the UI composes:

1. Generate the snapshot on the host from your corpus:
   ```sh
   ./gradlew :testing:perfbench:run --args="snapshot --dir /path/to/corpus --out build/perfbench/library-snapshot.json"
   ```
2. Push the snapshot and the corpus audio onto the device (the paths
   `:testing:perfbench-core`'s `DeviceBenchmarkLayout` defines). These live under
   **shared** external storage — `/sdcard/Music/chipbox-test/` — beside where a
   real library folder sits, **not** under the app's `Android/data/` (which the
   macrobenchmark's compilation-mode reset deletes when it uninstalls + reinstalls
   the app on API < 34). The app reads it via All Files Access
   (`MANAGE_EXTERNAL_STORAGE`), which each benchmark re-grants in its `setupBlock`
   after that reset:
   ```sh
   adb push build/perfbench/library-snapshot.json \
     /sdcard/Music/chipbox-test/
   adb push /path/to/corpus/. \
     /sdcard/Music/chipbox-test/corpus/
   ```
   The snapshot's corpus-relative paths rebase onto that `corpus/` directory.
   (A shared path also sidesteps `adb`'s inability to create nested dirs under
   `Android/data` on Android 11+.)
3. The app ingests the snapshot into the library at startup (`BenchmarkLibrarySeed`,
   gated on `BuildConfig.BENCHMARK`), caching its hash so a later launch skips
   the (idempotent) merge. Other build types never seed.

Each benchmark also grants **itself** All Files Access (the same `appops` grant,
on its own package) so it can hash the pushed corpus + snapshot and record them
in every result's **corpus block** (under `provenance.corpus`) — the ordered
`{path, sha256, bytes}` manifest and the snapshot hash. The snapshot hash is also
the result's `fixture_hash`, which makes a device run *corpus-pinned*: a different
snapshot gives a different fixture hash, so results from different corpora are told apart. The device-side read
of shared storage is only verifiable on hardware.

The UI and startup benchmarks need **auto-rotate off**: their scenarios drive
portrait layouts, and a phone lying on its side with auto-rotate on turns the app
to landscape, where e.g. Browse by Game has no vertical scroller.
SAGE's device script (`sage/testing/perfbench/scripts/device-common.sh`, behind
`scripts/benchmark/device-<axis>.sh`, and sagefarm) turns it off and pins the
natural rotation before the run starts
(`settings put system accelerometer_rotation 0`, `user_rotation 0`), and nothing
turns it back on, so the phone stays locked. Each benchmark's `setupBlock` sets
the same lock again (SAGE's `lockPortrait`, which also wakes the screen), which
holds it during a bare Gradle run. That in-test lock
can't outlast the test: UiAutomation restores the rotation state it saw at
connect when it disconnects. For a bare Gradle run on a phone that may have
auto-rotate on, lock it first:
```sh
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 0
```

## What this builds / how to run it

- **Target:** a Macrobenchmark instrumentation test against `net.sigmabeta.chipbox`,
  built into the `benchmark` build variant (matching `:apps:android`'s
  `benchmark` variant: `release`-based, non-debuggable, profileable). This
  module's own `benchmark` build type is **non-debuggable too**, and must stay
  so: the audio and cache axes run in this APK's process, not the app's, and ART
  runs a debuggable app's Kotlin several times slower. Before 2026-11 it was
  debuggable, which made every audio-axis RTF 2–6× too low (libgme SPC on a
  Pixel 7: about 40× debuggable, 235× not). Audio and cache results from before
  that change can't be compared with later ones.
- **R8:** the app's `benchmark` variant inherits `release`, so it is now **minified
  and resource-shrunk** (R8 shrink/optimize/obfuscate) like the shipped APK. That's
  deliberate — it measures what ships — but **results recorded before R8 was
  enabled (2026-11) aren't comparable** for the `ui` and `startup` axes (different
  dex, code layout and baseline-profile matching). The `audio` and
  `cache` axes run in this module's own, unminified process, so they're unaffected.
  Trace-section names are string literals and survive obfuscation.
- **Run:** `./gradlew :benchmark:connectedBenchmarkAndroidTest` on a **physical
  device** — numbers aren't representative on an emulator
  (`androidx.benchmark.suppressErrors = EMULATOR` lets it run there anyway, but
  flip that off for real measurements).
- **Per-axis results:** each test method writes its own artifact to the run's
  additional test output dir, named for the axis it measured —
  `results-ui.json`, `results-startup.json`, `results-audio.json` and
  `results-cache.json` — so no axis overwrites another (SAGE's `writeResult`).
  They're pulled to
  `benchmark/build/outputs/connected_android_test_additional_output/.../`
  alongside the per-iteration Perfetto traces (which open directly in
  <https://ui.perfetto.dev>). Each file is a SAGE perfbench document (see
  [`:testing:perfbench-core`](../testing/perfbench-core/README.md)): the axis the
  test measured, SAGE's device fingerprint (manufacturer/model, Android build,
  ABI, thermal status at start, the app's version name), the `fixture_hash` (the
  snapshot hash), and chipbox's `provenance`: the Chipbox + sage commits stamped
  in at build time and the **corpus block** — the manifest of the pushed corpus
  and the hash of the snapshot the library was seeded from.
- **Production cache probe:** `DeviceCacheBenchmark` measures the `cache` axis —
  it drives the real `RealPcmTrackSourceFactory`/`CachingPcmSource` over a
  mini2sf with its `.2sflib` sibling and writes `cache-device.tsv` (cold open +
  drain, warm re-opens with a counting native-load check, seek, trailing-silence
  trimming, error propagation, and two 60-skip native-heap bounds: the core
  ownership path and a synthetic SAVE-section fixture). Its
  warm-hit / trimming / error / heap assertions fail the test run, and only a
  run that passed them writes anything. The same rows are then written as
  `results-cache.json`, a SAGE app-defined axis headlined by the warm-open wall
  median, which the wrapper keeps like any other axis. Run it over a corpus with the wrapper (one
  device or many; artifacts land in
  `build/perfbench-device/cache/current/<device>/`: `results-cache.json`,
  and `cache-device.tsv`):
  ```sh
  scripts/benchmark/device-cache.sh /path/to/corpus
  ```
  or directly (the corpus and the snapshot must already be under
  `/sdcard/Music/chipbox-test/`, as for the other axes):
  ```sh
  ./gradlew -Pandroid.testInstrumentationRunnerArguments.class=\
    net.sigmabeta.chipbox.benchmark.DeviceCacheBenchmark \
    :benchmark:connectedBenchmarkAndroidTest
  ```
  It needs the same pushed corpus and snapshot as the other axes (the wrapper
  stages both; the snapshot pins its result like every axis's). sagefarm does not
  run this axis.

## Progress logging

Each axis logs its progress through SAGE's `Hatchet` facade (to logcat), because a
device run is otherwise a black box: the audio axis in particular can sit silent for
~20 minutes between `TestRunner: started` and `TestRunner: finished`. Every line is
prefixed `[bench]`, so a run is greppable:

```sh
adb logcat | grep '\[bench\]'
```

Each test emits a `begin test=<name>` / `end test=<name> ms=<millis>` pair (the end
is emitted from a `finally`, so an exception mid-run still closes the test; only a
hard process crash leaves a `begin` with no matching `end`). Inside a test, each
unit of work and phase is a `section`: begin/end with its wall duration, plus any
attribute pairs (`key=value`). The sections are:

- **audio** — `grant-storage`, `walk-corpus`, one `render path=<corpus-relative>`
  pair per corpus file, and `write-result`.
- **ui** — one `section=<UiScenario id>` pair per scenario, e.g.
  `section=ui.browse_by_game_scroll`.
- **startup** — logged by SAGE's `DeviceBench` under the `SageBench` tag, with the
  same `[bench]` label: one `test=<coldStartup|warmStartup>` pair and one
  `section=<StartupScenario id> axis=startup` pair per scenario, e.g.
  `section=startup.cold`.
- **cache probe** — `grant-storage`, `walk-corpus`, then
  `cache-cold-warm-seek`, `cache-trailing-silence`, `cache-error-propagation`,
  `cache-sustained-load` (with `sustained-core` / `sustained-save` fixtures), and
  `write-result`.

```
I: [bench] begin test=audioRealTimeFactor
I: [bench] begin section=render path=Chrono Trigger/track.spc
I: [bench] end section=render path=Chrono Trigger/track.spc ms=1234
I: [bench] end test=audioRealTimeFactor ms=48000
```

This module resolves `:android:logging` to its **release** variant, whose
`AndroidHatchet` default (`BuildConfig.DEBUG`) would emit nothing, so
`DeviceBenchmark` constructs `AndroidHatchet(enabled = true)`.

## Measuring on a device (`scripts/benchmark/device-<axis>.sh`)

The module itself is the measurement; the `scripts/benchmark/device-<axis>.sh`
scripts run it — **one script per axis**
(`audio`, `ui`, `startup`, `cache`); the first three are the matching
`device-<axis>` task in `scripts/ci/verify.sh` (selected with
`--device-<axis> <corpus-dir>`). Run the axis you care about; each is a separate run.

Each wrapper is a few lines on top of **SAGE's device engine**,
`sage/testing/perfbench/scripts/device-common.sh` (its README:
[`sage/testing/perfbench`](../sage/testing/perfbench/README.md)), which does the
running and result collection described below. Chipbox's part is
`scripts/benchmark/device-setup.sh`: the corpus argument, and the per-device
staging hook (SAGE's `PRE_RUN_HOOK`). Keep the wrappers' shape — the literal
`source "$ROOT/sage/testing/perfbench/scripts/device-common.sh"` line and a plain
`ADDITIONAL_OUT=` assignment — because sagefarm reads it to
tell this harness from chipbox's earlier one (`scripts/tests/benchmark-scripts-test.sh`
checks it).

Each takes the host corpus as its (positional) argument — it is what the audio
axis renders and what every result is pinned to, so use a **small corpus** for
the audio axis. It runs on **every attached device**: it wakes and portrait-locks
each one, then the staging hook scans the corpus into a snapshot (once per run,
into `build/perfbench-device/<axis>/library-snapshot.json`) and pushes the
corpus + snapshot to each device; then it runs **only that axis's test class**
(AGP fanning out to all connected devices, in the reused Gradle daemon), and
keeps each device's `results-<axis>.json` under
`build/perfbench-device/<axis>/current/<device>/`. It only measures: it prints one
`<device>  measured` line per device with a result, and compares nothing. Comparing
runs is up to whoever reads the result documents.

A phone attached over two transports at once (mDNS *and* IP) would be run twice
and collide, so the scripts group the online serials by `ro.serialno` and **skip**
(enough to `adb disconnect` the duplicate) rather than produce the opaque crash.

### One phone's problem is one phone's result

A farm runs unattended, so the engine keeps a single device's trouble from
erasing everyone else's measurement:

- **A refused device fails its own result, not the axis.** Macrobenchmark's
  device-state checks (`LOW-BATTERY`, a locked screen) abort that phone's test,
  and AGP then fails the whole `connectedBenchmarkAndroidTest`. The engine keeps
  the task's exit code but still collects the documents the other phones wrote:
  each of those prints its own `measured` line, and a device with no
  document is named in a `flag:` line. The axis still exits `1`, but a healthy
  phone's result is kept — a drained battery costs one result, not the night.
- **A phone that drops out while staging is dropped, not fatal.** A device whose
  corpus push fails (wireless adb over mDNS flaps) fails the staging hook: it is
  flagged and left out of the run (its document thrown away), the others are
  measured, and the axis exits `1`. A failed snapshot scan stages no device, so
  nothing is measured.
- **A sleeping phone is woken first.** A dozing screen draws nothing, so a
  startup axis never sees first content and a scroll axis records no frames. The
  engine runs `svc power stayon true`, `KEYCODE_WAKEUP` and `wm dismiss-keyguard`
  on every staged device before measuring — idempotent, and `stayon` keeps a
  plugged-in farm phone awake for the whole axis instead of letting the screen
  time out between iterations.
- **The reason survives.** For a device with no document, the engine reads that
  device's `additionaltestoutput.benchmark.message_*.txt` and quotes the
  macrobenchmark refusal in the flag, so a failed device names its cause.

The production-cache probe's wrapper, `scripts/benchmark/device-cache.sh
<corpus-dir>`, is the same engine with one more step: it copies each device's
`cache-device.tsv` beside its result. Its test's own assertions are a gate of
their own (a failing phone writes no result).

SAGE's engine adds two options: `--scenario <id>` measures one scenario only
(it writes under `build/perfbench-device/<axis>/scenario-<id>/`),
and `--iterations <n>` sets the measured iterations per scenario (default 5),
which the ui and startup tests read.

```sh
scripts/benchmark/device-audio.sh   /path/to/small-corpus
scripts/benchmark/device-ui.sh      /path/to/small-corpus --iterations 3
scripts/benchmark/device-startup.sh /path/to/small-corpus
scripts/benchmark/device-ui.sh      /path/to/small-corpus --scenario ui.home_scroll   # one scenario
scripts/benchmark/device-cache.sh   /path/to/corpus                  # cache probe (asserts + measures)
scripts/ci/verify.sh --device-ui /path/to/small-corpus                  # the same run inside verify.sh
```

Each exits `0` when every ready device produced a result, `2` on a usage error
(no corpus, an unknown option), `3` when it **skips** —
no device attached, or a device attached over two transports, each a flag rather
than a failure — and `1` when its test fails or a device produced no result.
`verify.sh` maps `3` to a flagged `SKIP`, so a machine with no phone attached
still passes verification. `--record`, `--record-runs` and `--threshold` are unknown options (exit `2`).

**Why one axis per process.** Besides being what the axes are for, it is what
keeps the audio result. The benchmark library's `Outputs` singleton deletes
every file in the additional-test-output directory the first time a macrobenchmark
initialises it, so an axis written earlier in the same run by a
non-macrobenchmark test (audio) would be gone before the run ends. Running the
audio axis alone means no macrobenchmark ever initialises `Outputs` in that
process, so its `results-audio.json` survives to be collected.

## Running & debugging on a device

The suite fans out to **every** connected device. To run one device, set `ANDROID_SERIAL`
and pass `--no-daemon`; adb serials can contain spaces and a `(2)` suffix, so quote them.
(`--no-daemon` is required because a reused Gradle daemon keeps the environment it was
started with, so a newly exported `ANDROID_SERIAL` would not reach it. Do **not** reach for
the task's `--serial` option instead: on AGP 9.2.1 it throws `UnsupportedOperationException`
— `getFilteredDevices` removes matched serials from the immutable list the option yields.)

```sh
ANDROID_SERIAL='<adb serial>' ./gradlew --no-daemon :benchmark:connectedBenchmarkAndroidTest
```

Run a single test class with the instrumentation class filter:

```sh
ANDROID_SERIAL='<adb serial>' ./gradlew --no-daemon :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=net.sigmabeta.chipbox.benchmark.UiScrollBenchmark
```

Run a single UI scenario — the fast way to tune one device recipe without paying for
the whole suite (the `scenario` argument takes a `UiScenario` id, e.g.
`ui.artist_detail_scroll`):

```sh
ANDROID_SERIAL='<adb serial>' ./gradlew --no-daemon :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=net.sigmabeta.chipbox.benchmark.UiScrollBenchmark \
  -Pandroid.testInstrumentationRunnerArguments.scenario=ui.artist_detail_scroll
```

Run a single axis — the audio axis is a plain instrumentation test (no macrobenchmark
compilation reset), so it is the fast way to exercise the corpus pin and the render
cores without running the whole suite:

```sh
ANDROID_SERIAL='<adb serial>' ./gradlew --no-daemon :benchmark:connectedBenchmarkAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=net.sigmabeta.chipbox.benchmark.DeviceAudioBenchmark
```

**A device can appear twice in `adb devices`** — once by mDNS
(`<id>._adb-tls-connect._tcp`) and once by IP (`192.168.x.y:port`). Gradle then fans
out to both serials and runs two instrumentation sessions on the one phone, which
collides and reports a misleading `Process crashed` /
`DELETE_FAILED_INTERNAL_ERROR` (with nothing incriminating in logcat). Pin
`ANDROID_SERIAL` to one serial, or `adb disconnect` the duplicate, before running.

**Known unrelated failure:** the `ui` and `startup` axes can abort at macrobenchmark's
`dropShaderCache` with `The DROP_SHADER_CACHE broadcast was not received … androidx.profileinstaller
… is old`. That is the `:apps:android` benchmark variant's profileinstaller version,
not a fault in the axis under test — don't chase it as a code fault.

When a run fails, **`adb logcat` is the ground truth** — a macrobenchmark failure
looks opaque from Gradle, but logcat shows the cause: the compilation-mode reset
(`Clearing ART profiles`, `deletePackageX`), a `ProfileInstallReceiver` broadcast
the app never answered, or an exception in the app's `Application.onCreate` (e.g.
the seed failing to read the shared corpus). Each test's result, its
`additionaltestoutput.benchmark.message.*.txt`, and the per-iteration Perfetto
traces land under
`benchmark/build/outputs/connected_android_test_additional_output/<device>/`.

## UI scenarios

`UiScrollBenchmark` measures the **ui** axis: one WARM-startup scroll per core
surface, all written into a **single** `results-ui.json` so no scenario
overwrites another. Each scenario carries its own navigation, gesture, and
trace-section set:

- `ui.browse_by_game_scroll` — Library tab → **Browse by Game**; flings the
  image grid up/down. Records `GridImage` + `CrossfadeImage`.
- `ui.home_scroll` — the app opens on Home; waits for a stable section header,
  then flings the outer vertical list (which nests horizontal image rows).
  Records `GridImage` + `CrossfadeImage`. The benchmark build pins what Home
  shows: its sampled rows use a fixed `SampleSeed` and Game of the day a fixed
  `HomeDay` (both bound in `AndroidAppModule`), so every pass and every night
  scroll the same games.
- `ui.browse_all_tracks_scroll` — Library tab → **Browse All Tracks**; flings the
  track list up/down. Its rows are text-only, so it records **no** trace sections.
- `ui.artist_detail_scroll` — Search tab → the artist credited on the most tracks;
  drags the artist-detail list (song rows, with a nested horizontal game strip) down
  and back. It records `CrossfadeImage` only — the game strip paints it, and artist
  detail has no `GridImage` cells. (The hero renders only when the artist has a
  photo, and nothing supplies artist photos yet, so there is no hero to record.)

`ui.artist_detail_scroll` does not tap the Browse-by-Artist grid's first tile: that
artist — taken alphabetically — can have a single track, whose detail page fits on
screen and exposes no scrollable node (nothing to measure). Instead the benchmark
reads the pushed snapshot, picks the artist credited on the most tracks (ties broken
by name), and opens that artist by typing the name into Search. Search is the setup
precisely because the artist grid is dozens of screens long: its tiles exist only
while composed, so crawling it raced the grid settling and could burn a 30 s budget
without ever finding the tile, whereas a name query matches the Artists section
wherever it sorts. The query goes into the Compose `BasicTextField` (an
`EditText` in the accessibility tree) via `setText`, with `adb shell input text`
as the fallback, and is read back before searching. Recent searches are a trap:
history rows are shown while the query is unsubmitted and can read the same text
as the artist, so the benchmark waits for a results section header (which history
never renders) before tapping the tile. It confirms the tap opened artist detail
by the `"Play All"` CTA. The page is very long, so the gesture scrolls a bounded
distance toward the end and back — enough to dispose and recompose the game strip
— rather than flinging to the end, which on a hundreds-of-songs page does not
return to the top and would read a zero `CrossfadeImage`.

The artist-detail pass is a **fixed workload**, because its frame count is what
the percentiles are pooled over. Each stroke is a `UiObject2.scroll` at a
density-scaled constant speed that pauses before lifting, so the list never
flings. Each stroke waits for idle, and each cycle must end back at the top
(`"Play All"` visible, polled for up to 5 s rather than sampled once), which is
also checked before every measured pass. A pass that starts anywhere else fails
the run rather than measuring a different workload. The setup block runs one
unmeasured cycle after navigating, so the first iteration sees the same warm
image cache as the rest. Each pass runs six cycles, so the scenario pools enough
frames for stable percentiles. The earlier `device.drag` version flung on every
stroke and caught the page at a random offset, so its frame count per run varied
by 7–17%.

Home nests horizontal `LazyRow`s inside its vertical `LazyColumn`, and artist detail
nests one too, so `By.scrollable` matches several nodes on both; the benchmark
selects the outer vertical scrollable by geometry rather than by accessibility-tree
order. The snapshot seeding below must have run, or these surfaces have no items to
scroll.

## Device-driver gotchas

Each of these cost a device run to find; they are the traps in the `androidx.test.uiautomator`
driver the scenarios use:

- **`Direction.DOWN` advances a list toward its end**, `UP` toward its start: `fling`/`scroll`
  name where the *content* goes, and swipe the finger the opposite way. A backwards gesture is a
  silent no-op at the top; the fling scenarios once spent half their pass on one.
- **`fling` carries momentum and can skip a target** between `findObject` checks. **So does a
  fast `device.drag`**: it moves in a handful of 5 ms steps and lifts at full speed, so the list
  flings after it. When scrolling *to* something, or when a gesture must be a repeatable workload,
  use `UiObject2.scroll(direction, percent, speed)`: it moves at a set speed and pauses 250 ms
  before lifting, so the release velocity is zero.
- A `UiObject2` found just before a recompose can go **stale** on the next call
  (`StaleObjectException`) — re-resolve the node per gesture, and tap a tile only once its
  `visibleBounds` are fully on screen (a `Lazy` container composes a little outside the viewport).
- **A read straight after a stroke can describe the previous layout.** uiautomator serves
  Compose's semantics tree as of the last composed frame, and a deep tree comes back with
  children withheld (`ByMatcher: Node returned null child`), so a row that is on screen can be
  missing from one `hasObject`. Poll (`device.wait(Until.hasObject(…), timeout)`) rather than
  sampling once, and keep a screenshot on failure (`keepFailureArtifacts`): the macrobenchmark
  teardown kills the app, so the failing screen is gone by the time the harness reports it.
- **`UiObject2.scroll`'s return value means nothing on a Compose list.** It reports `false`
  ("can't scroll further") after every stroke, because Compose sends no scroll accessibility
  events. To scroll until something shows, stop when a stroke leaves the visible text unchanged:
  `TelemetrySmokeTest.findInList` does this, capped at a fixed stroke count.
- **Searching the accessibility tree by text finds nothing in Compose.**
  `findAccessibilityNodeInfosByText` returns nothing for Compose's virtual nodes, and a
  `UiObject2.click()` on a label can land beside the clickable row. Walk the tree from
  `rootInActiveWindow`, climb a bounded number of parents to the first clickable node, and
  `performAction(ACTION_CLICK)`: see `TelemetrySmokeTest.clickByAccessibility`, which falls back
  to a tap.
- **Once something plays, the mini player covers the bottom of every list.** A swipe that starts
  there drags the player, not the list. Raise the list's bottom gesture margin clear of it
  (`setGestureMargins`, as `findInList` does) and tap rows only while they are above it.
- A trace section is recorded only when its composable **enters composition**. To measure a
  screen's images on a long page, scroll a bounded distance toward the end and back so they leave
  and re-enter; flinging to the end never returns to the top and reads a zero sum.
- Tune **one scenario at a time** with `-P…scenario=<id>` (see above): the full four-scenario suite
  is ~15–20 min, since macrobenchmark resets compilation per scenario.

## Startup scenarios

`LibraryStartupBenchmark` measures app startup in both a **cold** launch (no
process) and a **warm** launch (a new Activity in a live process), and reports
time-to-first-content percentiles in the `startup` axis. "First content" is the
library grid showing its first items: in the `benchmark` build type the app calls
`Activity.reportFullyDrawn()` the first time a `GridImage` cell composes (via
`LocalFirstContentReporter`), which `StartupTimingMetric` records as
`timeToFullDisplayMs`. The same snapshot seeding described below must have run, so
the grid has items to show.

The scenarios run on SAGE's `DeviceBench.startup`, which keeps each measured launch
open until a grid cell (a clickable node with a described image and a caption) is on
screen, then for a short trace tail. Without that wait the trace could close before
the RenderThread slice of the frame after `reportFullyDrawn()`, and the metric fails
with `No RT frame slice associated with UI thread frame slice ends after
reportFullyDrawn` (seen on a slow Android 11 tablet). chipbox supplies only the
scenario specs, the storage grant before each launch, and its fixture hash and
provenance (`DeviceBenchmark.benchApp()`).

## Audio axis

`DeviceAudioBenchmark` measures the **audio** axis: real-time factor for **every
supported file in the pushed corpus**, one result per file keyed by its
corpus-relative path. For each file it warms up once, then times N renders
through the reused raw emulator core (`EmulatorBank.render` from
`:testing:abrender-core`) and reduces them with the same
[`:testing:perfbench-core`](../testing/perfbench-core/README.md) math the host audio axis
uses. A file that fails to render is recorded as an errored result rather than
dropped, so a run never silently shrinks. The only difference from the host axis
is the backend: this APK carries the **arm64** emulator `.so`s, so the numbers are
the phone's ground truth. The pushed corpus + snapshot must be in place (both are
read and hashed into the result's corpus block, so a run is corpus-pinned). RTF is
inherently machine-independent, so this is the one device axis directly comparable
across machines.

## Telemetry smoke test

`TelemetrySmokeTest` drives the installed `benchmark` build through every
telemetry Event kind, so a run can prove the pipeline end to end on a phone. It
only drives the app; the Events are checked afterwards in the log store. It is
not a perfbench axis and writes no `results-<axis>.json`, so it never goes
through the `device-<axis>.sh` wrappers: run it alone by class filter. Before
changing how it scrolls, finds or taps, read [Device-driver gotchas](#device-driver-gotchas):
each of its helpers works around one of them.

1. Stage the corpus as `scripts/benchmark/device-setup.sh` does
   (`chipbox_stage_corpus`; that file is sourced by the axis wrappers, not run):
   ```sh
   # A relative --out resolves against testing/perfbench/, so pass an absolute one.
   ./gradlew :testing:perfbench:run --args="snapshot --dir /path/to/corpus --out $PWD/build/perfbench/library-snapshot.json"
   adb shell rm -rf /sdcard/Music/chipbox-test/corpus
   adb shell mkdir -p /sdcard/Music/chipbox-test/corpus
   adb push build/perfbench/library-snapshot.json /sdcard/Music/chipbox-test/
   adb push /path/to/corpus/. /sdcard/Music/chipbox-test/corpus/
   ```
   Pick a small corpus with tracks longer than 10 s: the test rescans it, and a
   play is recorded only after 10 s.
2. Run it, with the telemetry endpoint in the environment of the build (the app
   APK reads it at build time; without it the app sends nothing and the test still
   passes). `--no-daemon` makes sure the variables reach the build:
   ```sh
   CHIPBOX_TELEMETRY_URL=… CHIPBOX_TELEMETRY_TOKEN=… \
   ANDROID_SERIAL='<adb serial>' ./gradlew --no-daemon :benchmark:connectedBenchmarkAndroidTest \
     -Pandroid.testInstrumentationRunnerArguments.class=net.sigmabeta.chipbox.benchmark.TelemetrySmokeTest
   ```

The steps, in order (each phase name is its marker): `setup` (`pm clear`, storage
grant, launch, telemetry toggle on), `navigation` (Home, Library, a game's detail,
Search, Back to Home, Settings), `play` (Play All on a game for 15 s, then pause), `search` (a
query with no results, then the snapshot's richest artist), `favorite` (toggle it
on that artist's detail), `rescan` (adds `/sdcard/Music/chipbox-test/corpus` through
the in-app folder picker when no folder is registered, waits for that scan, then
Rescan library and waits again), `test_error` (five taps on Build date, then *Log a
test error*), `crash` (*Force a crash*, wait for the process to die), `relaunch`
(launch again, which sends the crash, then wait 90 s), `opt_out` (toggle off),
`opt_out_actions` (a navigation, a search and a favorite toggle),
`opt_out_flush_wait` (90 s), `cleanup` (toggle back on), then `done`.

Settings opens from the top bar's Menu, which only a tab root with a top bar shows: the
Search root hides the bar, and a game or artist detail shows Back in its place. So a step
that opens Settings from anywhere else presses Back until Menu shows (at most five times,
never on a screen that has it). After Search (`navigation`) that is one press, the shell's
Search-root back to Home. After an artist's detail (`rescan`, `cleanup`) it is two: the Search
root, then Home. Each adds those screens' `screen_view`s to the phase. It doesn't tap the Home
tab instead: on a Pixel 7, leaving a deep Search screen that way showed Home without Menu.
Each attempt logs how many times it pressed Back and whether Menu was found
(`TELEMETRY_SMOKE_DIAG openSettings phase=… attempt=… backs=… menuFound=… bounds=…`). A miss
keeps a screenshot and window dump at once (`failure-telemetry-smoke-no-menu-<phase>-<attempt>`).
If Settings still doesn't open, the test force-stops and relaunches the app and tries once
more; the log then says `Settings did not open on attempt 1`, and the restart adds an
`app_open`, a new session and a Home `screen_view` to that phase.

At each boundary it writes `TELEMETRY_SMOKE phase=<name> t=<epoch ms>` to logcat
(tag `TelemetrySmoke`) and as an instrumentation status, after one
`TELEMETRY_SMOKE model=<Build.MODEL>` line. The 90 s waits are the reporter's
60 s flush interval (SAGE's `AnalyticsHttpConfig` default) plus a margin. The
whole run takes about six minutes plus the two scans. Its log lines never carry
what it types: the artist query is read from the snapshot and never logged. A
failed step keeps a screenshot and window dump
(`failure-telemetry-smoke-<step>.{png,xml}`) in the additional test output the
task copies back; those show the screen, so they can include a typed query.
Each read of the telemetry toggle is logged with the nodes it walked.

The two debug rows it uses (*Log a test error*, *Force a crash*) live in the
Settings debug section, gated like the rest of it (the host capability plus the
five taps), not by `BuildFlags.DEBUG`, which the `benchmark` build type turns off.

## Contents

| File | What it is |
| --- | --- |
| `DeviceBenchmark.kt` | shared device-side plumbing: target package, the run options SAGE's device script passes (`benchArgs()`: iterations, one scenario), the device facts (SAGE's `probeEnvironment`), build-stamped commits, the corpus pin (manifest + snapshot hash) read from shared storage, the corpus/snapshot paths, the chipbox result shell (`perfResult`: fingerprint, fixture hash, provenance) and the same facts as a SAGE `BenchApp` (`benchApp()`), the per-axis result sink (SAGE's `writeResult`), and the `Hatchet`-backed `beginTest`/`endTest`/`section` progress logging. |
| `DeviceAudioBenchmark.kt` | `audioRealTimeFactor` — walks the pushed corpus and times raw-core renders file by file, reporting real-time factor (`audio` axis + device fingerprint), written to `results-audio.json`. |
| `UiScrollBenchmark.kt` | `scrollScenarios` — WARM-startup benchmark that opens each core surface (BrowseByGame, Home, BrowseAllTracks, artist detail via the snapshot's most-credited artist), scrolls its vertical list, then maps every scenario's macrobenchmark result into one perfbench `results-ui.json` (`ui` axis + device fingerprint). The scenario instrumentation argument (`net.sigmabeta.sage.perfbench.scenario`, or `scenario`) narrows it to one scenario for tuning. |
| `DeviceCacheBenchmark.kt` | `productionCacheColdWarmSeekTrimAndMemory` — the production PCM-cache probe; asserts its own bounds, then writes `cache-device.tsv` and the same rows as `results-cache.json` (`cache` axis). |
| `TelemetrySmokeTest.kt` | `telemetrySmoke` — not an axis: drives the app through every telemetry Event kind and writes `TELEMETRY_SMOKE` phase markers (see "Telemetry smoke test"). Reuses `UiScrollBenchmark`'s Search helpers. |
| `TopBarAfterTabSwitchTest.kt` | `homeShowsMenuAfterLeavingSearch` — not an axis: from fresh launches, a control (Search root → Home tab) and three Search → richest artist's detail → Home tab passes. Each keeps `failure-topbar-after-tab-switch-<control\|1\|2\|3>-<1s\|5s>.{xml,png}` (screen ~1 s and ~5 s after the Home tap) in the additional test output, then asserts Home shows the top bar's Menu within 10 s. The Search root raises the keyboard over the bottom bar: the control closes it with Back (only while `dumpsys input_method` reports it shown); an artist pass presses nothing and waits up to 5 s for the app to hide it on artist detail (`…-<n>-ime-over-artist` if it doesn't). Just before the Home tap it keeps `…-<n>-pretap` and checks the screen under test (Search root: the empty field's placeholder and no Menu; artist detail: the name, Play All, Back and no Menu), recording `error: not on artist detail` otherwise; a missing Home tab keeps `…-<n>-no-home-tab`. An iteration that throws is recorded (`TOPBAR_TAB_SWITCH results=…`) and the rest still run. Needs the pushed corpus + snapshot; run it alone by class filter. |
| `LibraryStartupBenchmark.kt` | `coldAndWarmStartup` — SAGE's `DeviceBench.startup` over the cold and warm specs: measures launches up to first content and reports time-to-first-content percentiles (`startup` axis + device fingerprint), written to `results-startup.json`. The scenario argument narrows it to `startup.cold` or `startup.warm`. |
| `src/main/AndroidManifest.xml` | Test manifest. |

## Trace sections

`GridImage` and `CrossfadeImage` each open a Perfetto/systrace section (via
[`:cbox:common:perf:api`](../cbox/common/perf/api/README.md)) around their
composition, so `TraceSectionMetric`s can sum the labelled work next to frame
timing. The app also links `androidx.compose.runtime:runtime-tracing`, but the
explicit sections are what make the metric non-zero and stable.

A UI scenario records only the sections its screen actually emits: BrowseByGame
and Home record both `GridImage` and `CrossfadeImage`; artist detail records
`CrossfadeImage` only (its hero and game strip — no `GridImage`); BrowseAllTracks
records none, and its metrics list omits them rather than reporting a zero.

## Module facts

- **Plugin:** `sage.android.benchmark` (`com.android.test` with the runner, self-instrumentation,
  detekt + ktlint and the non-debuggable `benchmark` build type).
- **Targets:** Android only (instrumentation test, `minSdk 26` / `targetSdk 36`).
- **Source set:** `src/main/java`.
- **Packaging:** the audio axis's arm64/x86_64 emulator `.so`s are packaged into
  the test APK (extracted at install). Stray core-less ABIs are excluded so the
  install resolves an ABI that actually has the cores.
- **SAGE/module dependencies:** [`testing:perfbench-core`](../testing/perfbench-core/README.md)
  (chipbox's axes, corpus pin and provenance over SAGE's result schema / math),
  SAGE's `testing:perfbench-device` (device probe, portrait lock, run options,
  result writer), [`testing:abrender-core`](../testing/abrender-core/README.md)
  (the reused raw-core render engine for the audio axis), and
  `sage:android:logging` (the `AndroidHatchet` the axes log progress through). The
  cache probe also needs the production path it measures:
  `cbox:common:player:cache:real` (`RealPcmTrackSourceFactory`),
  `cbox:common:player:emulators:2sf:real` (the real `TwosfEmulator` behind the counting
  decorator), `cbox:common:contentsource:file:real` (`LocalFileContentSource`),
  `cbox:common:readers:api` (`PsfReader`, to resolve `_lib` chain files), and
  `cbox:common:models:api` (`Track`/`ChainFile`). It instruments `:apps:android` via
  `targetProjectPath` rather than depending on it; test libs only otherwise:
  `androidx.test.ext.junit`, `androidx.test.runner`, `androidx.test.uiautomator`,
  `androidx.benchmark.macro.junit4`.
