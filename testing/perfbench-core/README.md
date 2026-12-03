# perfbench-core — chipbox's side of the perfbench contract

Chipbox's results are SAGE perfbench documents: the schema, the comparison and
the Baseline merge are SAGE's
[`perfbench-core`](../../sage/testing/perfbench-core/README.md), re-exported
from here (`api`). This module holds what is chipbox's: the scenario ids, the two
**app-defined axes** (`audio`, `cache`), the corpus manifest and pin, the
**fixture hash** a run is compared by, and the **provenance** chipbox records.
The JVM CLI [`testing/perfbench`](../perfbench/README.md) writes host results with
it; the Android `:benchmark` module writes device results.

KMP (`androidTarget` + `jvm`) so both homes resolve a variant. `commonMain` stays
`java.*`-free; code needing it lives in `src/main/java` (the `jvmSharedMain`
source set both targets depend on).

The **library-snapshot** DTO, its JSON dialect, and the `importLibrarySnapshot`
capability are a repository concern and live in
[`:cbox:common:repository:api`](../../cbox/common/repository/api/README.md) —
not here — so the app's Settings feature (which surfaces ingest) depends on the
repository `:api`, not on this harness module.

## A chipbox document

```json
{
  "generated": "2026-12-02T03:30:00+01:00",
  "config": { "scenarios": ["Chrono Trigger/101.spc"] },
  "machine": { "manufacturer": "Google", "model": "Pixel 7", "android_build": "…",
               "abi": "arm64-v8a", "thermal_status": "none", "app_version": "2.0.0" },
  "axes": { "audio": { "class": "audio", "config": {…}, "results": [ … ],
                       "primary_metric": { "label": "render wall median (s)", "field": "median", "id_field": "path" } } },
  "fixture_hash": "<sha256 of the library snapshot>",
  "provenance": { "class": "device", "chipbox_commit": "…", "sage_commit": "…",
                  "corpus": { "root": "…", "manifest": [ {"path", "sha256", "bytes"} ], "snapshot_hash": "…" } }
}
```

- **`ui` / `startup`** are SAGE's typed axes; their fields are unchanged from
  chipbox's own schema.
- **`audio`** keeps its fields (`config.sample_seconds`/`repeats`; per file
  `path`, `rtf`, `cpu_s`, `median`, `min`, `max`, `samples`, `error`) and declares
  its cost: render wall median, keyed by path. An errored file has no `median`:
  it stays in the scenario set and is not compared.
- **`cache`** is the device production-cache probe's rows (the columns of its
  `cache-device.tsv` as keys), costed by `warm_wall_median_s` and keyed by
  `scenario`; the memory and error scenarios are carried but not compared.
- **Fixture hash.** A device run's is the SHA-256 of the library snapshot it was
  seeded from (`provenance.corpus.snapshot_hash`), the value the device farm has
  always tagged a run's corpus with. A host run has no snapshot, so its hash is a
  digest of its machine class and corpus manifest. SAGE's diff refuses runs whose
  hashes differ, so a run over a different corpus, or a host run against a device
  run, is never compared. (A device run's manifest no longer takes part on its
  own: two device runs seeded from byte-identical snapshots compare.)
- **Host runs.** SAGE's fingerprint is a device's, so a host run maps its facts
  onto it (`manufacturer` `host`, `model` the CPU, `android_build` OS + kernel,
  `abi`/`thermal_status` `unknown`, `app_version` the chipbox commit) and keeps
  them whole in `provenance.host`.

## Contents

| file | role |
|---|---|
| `ChipboxAxes.kt` | the app-defined axes: `audioAxis(config, results)` / `cacheAxis(results)` (SAGE `GenericAxis` with a `primary_metric`), their entry types `AudioResult` / `CacheResult` and `AudioAxisConfig`, the readers `Axis.audioResults()` / `Axis.cacheResults()`, and `AUDIO_AXIS` / `CACHE_AXIS` |
| `ChipboxProvenance.kt` | `ChipboxProvenance` (machine class, commits, corpus, host facts) → SAGE's `provenance`, its reader `PerfResult.chipboxProvenance()`, `MachineClass`, and the corpus block `CorpusRef` / `CorpusEntry` |
| `HostMachine.kt` | `HostEnvironment` and `hostMachine(environment, chipboxCommit)`: the host facts mapped onto SAGE's fingerprint |
| `AudioReport.kt` | pure report math: `audioResult(AudioMeasurement)`, `erroredAudioResult(path, error)`, and `median` |
| `UiScenario.kt` | the canonical UI scenario ids (`ui.browse_by_game_scroll`, `ui.home_scroll`, `ui.browse_all_tracks_scroll`, `ui.artist_detail_scroll`) |
| `StartupScenario.kt` | the canonical startup scenario ids (`startup.cold`, `startup.warm`) |
| `DeviceBenchmarkLayout.kt` | the fixed on-device layout (`Music/chipbox-test/` under shared external storage holding the pushed snapshot + corpus) shared by the app seed and the macrobenchmark |
| `SystemHostEnvironment.kt` | `jvmMain` only: probes the running host for the facts a host run records (`/proc/cpuinfo`, `/etc/os-release`, `java.*`) |
| `ChipboxResult.kt` | `jvmSharedMain`: `chipboxResult(...)` — one run as a SAGE `PerfResult` with chipbox's fixture hash and provenance — plus `fixtureHashOf(provenance)` and `corpusFixtureHash(class, manifest)` |
| `Sha256.kt` | `jvmSharedMain`: the streamed SHA-256 → lowercase-hex file hash (shared by the host manifest builder and the app's benchmark library seed, so a file hashes identically through either), and the in-memory `sha256Hex(bytes)` |
| `CorpusManifest.kt` | `jvmSharedMain`: `corpusManifest(root, files)` — the ordered `{path, sha256, bytes}` manifest the host audio axis and the device corpus pin are both built from |
| `CorpusPaths.kt` | `jvmSharedMain`: `corpusRelativePath(root, path)` — a file's `/`-separated corpus-relative path (the shared result key) — and `scratchWavName(relativePath)`, the stable scratch-WAV name both audio axes reuse |
| `CorpusPin.kt` | `jvmSharedMain`: `corpusPin(corpusRoot, snapshotFile)` — the corpus block a device run records: the manifest of the whole pushed corpus plus the SHA-256 of the snapshot it was seeded from |

## Using it

```kotlin
// One device run, in SAGE's schema, with chipbox's fixture hash and provenance.
val result: PerfResult = chipboxResult(
    generated = OffsetDateTime.now().toString(),
    scenarios = results.map { it.path },
    machine = deviceFingerprint(probeEnvironment(TARGET_PACKAGE)),   // SAGE perfbench-core / -device
    provenance = ChipboxProvenance(
        machineClass = MachineClass.DEVICE,
        chipboxCommit = chipboxCommit,
        sageCommit = sageCommit,
        corpus = corpusPin(corpusRoot, snapshotFile),
    ),
    axes = mapOf(AUDIO_AXIS to audioAxis(AudioAxisConfig(sampleSeconds = 30, repeats = 3), results)),
)

// Reduce a file's timed repeats to one audio result, keyed by its corpus-relative path.
val audio = audioResult(
    AudioMeasurement(
        path = "Chrono Trigger/track.spc",
        frames = 44_100L * 30,
        sampleRate = 44_100,
        wallSeconds = listOf(1.25, 1.21, 1.23),
        cpuSeconds = listOf(1.10, 1.09, 1.11),
    ),
)

// Write, read, compare and merge with SAGE.
val json = PerfbenchJson.encodeToString(PerfResult.serializer(), result)
val back = PerfbenchJson.decodeFromString(PerfResult.serializer(), json)
back.axes.getValue(AUDIO_AXIS).audioResults()
back.chipboxProvenance()?.corpus?.manifest
compareRuns(baseline, current)          // DiffOutcome.Compared / Refused
medianBaseline(listOf(run1, run2, run3))
```

`libs.kotlinx.serialization.json` and SAGE's perfbench-core are `api`
dependencies: every type this module builds is a SAGE schema type, and their
generated serializers must be resolvable by any consumer.

## Tests

`src/test/java` (the JVM tests) exercises chipbox's axes through SAGE's harness:
`ChipboxDiffTest` (SAGE's `compareRuns` over chipbox runs: audio by render
median keyed by path with errored files skipped, ui/startup with chipbox's
scenario ids, cache by warm-open median, and the refusals for a host run against
a device run, a different snapshot, a different or reordered host manifest, an
audio path-set difference, and every file errored), `ChipboxBaselineTest`
(`medianBaseline` keeps the median recording's whole audio entry, an errored
entry, the newest run's fingerprint/fixture hash/provenance, and refuses mixed
snapshots), and `ChipboxResultTest` (the document's keys, which a farm job reads:
top level, fingerprint, provenance and corpus block, the audio and cache axes,
the host block; the round trip; and the fixture hash). Also: the `/proc/cpuinfo`
parser, the SHA-256 file hash (against a known-good literal), the corpus path /
scratch-name helpers, the corpus pin and its refusal of a missing corpus root or
snapshot, and the audio report math. The CLI arg parsers and the scanner →
snapshot → import round trip are covered by
[`:testing:perfbench`](../perfbench/README.md)'s own tests.
