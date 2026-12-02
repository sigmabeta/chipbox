# perfbench — host performance benchmarking harness

The host-side home of the Chipbox performance harness: a test-system module
(`:testing:perfbench`, run via an explicit `run` task — nothing here is shipped)
that measures **how fast the emulator cores render audio** (real-time factor, RTF)
over a corpus you supply, measures the **production PCM cache** cold/warm path,
generates a portable **library snapshot** from that corpus, and diffs two runs
against each other. It is a
**measurement, not a gate** — nothing in CI runs it.

Device axes (UI scroll jank, startup) live in the Android `:benchmark` module;
both homes write SAGE's result schema, with chipbox's axes and provenance from
[`:testing:perfbench-core`](../perfbench-core/README.md).

## Commands

### `audio --dir <corpus> [options]`

Renders **every supported file** in the corpus through the **reused raw-emulator
core**, one result per file keyed by its corpus-relative path. For each file it
warms up once, then times N renders and reports the median RTF. A file that fails
to render is recorded as an errored result (its error, no RTF) rather than
dropped, so a run never silently shrinks. Writes `<out>/results.json`.

| option | meaning | default |
|---|---|---|
| `--dir <folder>` | corpus root to walk for audio files | **required** |
| `--filter <glob>` | basename glob (`*.spc`) or corpus-relative path glob (`Chrono Trigger/**`) | whole corpus |
| `--repeat <n>` | timed repeats per file; the headline is the median | `3` |
| `--seconds <n>` | audio seconds rendered per repeat (the fixed sample wall) | `30` |
| `--out <dir>` | results root; `results.json` is written here | `build/perfbench` |

```sh
# whole corpus, 30s per repeat, median of 3, into the default build/perfbench/
./gradlew :testing:perfbench:run --args="audio --dir /path/to/corpus"

# quick smoke over one folder, 5s per repeat, median of 2
./gradlew :testing:perfbench:run --args="audio --dir /path/to/corpus --filter 'Chrono Trigger/**' --seconds 5 --repeat 2"
```

The corpus is laid out as `.../<Game>/<track>.<ext>` — the same convention the
A/B harness uses. Chain/library files (`*.psflib`, `*.usflib`, …) must sit **next
to** the tracks that reference them, since the native loaders resolve them as
siblings. `--filter` is a glob over each file's corpus-relative path: a pattern
with no `/` (`*.spc`) matches the **basename at any depth**, while one with `/`
(`Chrono Trigger/**`) matches the **whole relative path**, where `**` crosses
directories and `*` does not. `build/perfbench/` is git-ignored; WAV scratch
output lands in `build/perfbench/wav/`.

Output paths are relative to the module's working directory, so the default
`build/perfbench/` resolves to `testing/perfbench/build/perfbench/`, not the repo
root.

### `cache --dir <corpus> [options]`

Measures the **production PCM cache path** rather than the raw emulator loop. For
each selected track it uses a fresh cache directory and drives the real
`RealPcmTrackSourceFactory`:

- **cold** — a miss: staging, native track load, and render-through into the
  `.pcm` cache file, read to end-of-track;
- **warm** — the same directory after the cold pass sealed it: repeated opens
  must return `CachedFilePcmSource` (a complete-cache hit), pooled to a median.

It reports each phase's wall time, time-to-first-frame (measured from before
`Factory.open`), and native track-load/teardown counts observed through a
counting decorator around every real host backend (abrender-core's
`hostEmulators()`, in playback's selection order). Writes `<out>/cache.tsv`.

Every supported extension is walked (plus `rsn`, which staging unpacks to an
SPC), so a mixed corpus like a full music library checks cached playback for
every backend at once. A warm open is an **error** unless it loads no native
track, plays at the cold render's sample rate (read back from the cache header),
and returns the cold render's exact PCM (a 64-bit FNV-1a over every sample).
`--one-per-game` takes the first playable file per folder instead of every file.

`--uncached` switches the command to `UncachedPcmTrackSourceFactory`: every open
stages, loads the native core, and drains a live `EmulatorPcmSource`, with no
cache file involved. That is the "cache bypassed" regression axis (ticket 05
box 6: the cache work must not slow the path that never uses the cache); it
writes `<out>/uncached.tsv` with per-open median/min/max wall time. The same
`--filter`/`--seconds`/`--repeat` batch is the comparable unit.

| option | meaning | default |
|---|---|---|
| `--dir <folder>` | corpus root to walk (every supported extension) | **required** |
| `--filter <glob>` | basename or corpus-relative path glob (same rules as `audio`) | whole corpus |
| `--repeat <n>` | timed warm opens (or uncached opens) per file; the headline is the median | `3` |
| `--seconds <n>` | audio seconds rendered per open | `30` |
| `--uncached` | bypass the cache: measure `UncachedPcmTrackSourceFactory` | off |
| `--one-per-game` | first playable file per folder, not every file | off |
| `--out <dir>` | results root; `cache.tsv` / `uncached.tsv` is written here | `build/perfbench/cache` |

```sh
./gradlew :testing:perfbench:run --args="cache --dir /path/to/corpus --seconds 30 --repeat 3"
./gradlew :testing:perfbench:run --args="cache --dir /path/to/corpus --seconds 30 --repeat 3 --uncached"
```

### `snapshot --dir <corpus> [--out <snapshot>]`

Runs the **real host scanner** once over the corpus and writes a portable
**library snapshot** — the scanner's raw game/track output (with chain files,
folder signatures, and scanner/reader versions) stored with paths **relative to
the corpus root**. The app ingests it (see the ingest capability) so a device
benchmark starts from a warm, deterministic library without paying for a scan on
every run.

| option | meaning | default |
|---|---|---|
| `--dir <folder>` | corpus root to scan | **required** |
| `--out <snapshot>` | snapshot file to write | `build/perfbench/library-snapshot.json` |

```sh
./gradlew :testing:perfbench:run --args="snapshot --dir /path/to/corpus --out build/perfbench/library-snapshot.json"
```

The scan uses the same readers, PSF chain resolution, and m3u overlays as the
app's library scan, and is pure Kotlin — no native library is loaded. Paths (track, folder, chain file, cover art) are stored
relative to `--dir` and the snapshot records a `root` reference, so the same
snapshot is valid on host and device: import rebases the relative paths onto the
device's corpus location.

### `reader-parity --dir <corpus> [--reference <tsv>] [--reader <ext>] [--no-padding]`

Dev-only parity check for the pure-Kotlin streamed-audio header readers (see the
parity-harness section of `arch-docs/architecture/streamed-audio-readers.md`). It
runs the **registered** reader for each
reference row or corpus file, then compares `readerLengthMs + padding` against
the reference's stored length. Padding defaults to `2000 ms` — the scanner's
`ZERO_FADE_PADDING_MS`, which it adds to every zero-fade track, so streamed
lengths in the database are probe length + 2 s. `--no-padding` compares raw
probe lengths instead. It prints `exact / mismatch / unparsed` totals overall and
per extension plus the offending paths (first 20, then a remaining count). It is
**not** part of CI and needs no native library: the readers are pure Kotlin.

| option | meaning | default |
|---|---|---|
| `--dir <folder>` | corpus root; with a reference, only rows under it run | none |
| `--reference <tsv>` | headerless DB export (see capture command below) | none |
| `--reader <ext>` | only files/rows with this extension | every registered reader |
| `--no-padding` | compare raw lengths (no `+2000 ms`) | off |

At least one of `--dir` / `--reference` is required. Without a reference the run
reports `parsed` / `unparsed` only (there is no expected length to match). With
`--reader`, files of that extension are included even if no reader is registered
for them, so a Tier-0 smoke run reports them unparsed.

Capture the reference from the pre-cutover library database (columns:
`id, path, trackNumber, trackLengthMs, extension, title`; tab-separated,
no header; the command below writes it to `/tmp/all618.tsv`):

```sh
DB=~/.local/share/chipbox/library.sqlite
for e in strm xa adx genh gms sad; do
  sqlite3 -readonly -separator $'\t' "$DB" \
    "select id,path,trackNumber,trackLengthMs,extension,title
       from track where extension='$e' order by id;"
done > /tmp/all618.tsv
```

Run it (all six Tier-0 readers are registered, so every reference row should be
exact):

```sh
./gradlew :testing:perfbench:run --args="reader-parity --reference /tmp/all618.tsv"
# reader-parity: reference=/tmp/all618.tsv, padding=2000ms
# rows=618 exact=618 mismatch=0 unparsed=0
#   adx: exact=4 mismatch=0 unparsed=0
#   genh: exact=112 mismatch=0 unparsed=0
#   gms: exact=239 mismatch=0 unparsed=0
#   sad: exact=1 mismatch=0 unparsed=0
#   strm: exact=62 mismatch=0 unparsed=0
#   xa: exact=200 mismatch=0 unparsed=0
```

After a later ticket registers a reader, the same command reports its exact
count; iterate on one format with `--reader xa`, and use a raw probe export with
`--no-padding` when the reference was captured before the scanner padded it.

### `diff` and `baseline` (SAGE's)

Comparing two runs and merging recordings into a Baseline are SAGE's perfbench
commands ([`sage/testing/perfbench`](../../sage/testing/perfbench/README.md)).
This CLI passes `diff` and `baseline` straight to SAGE's, so either task runs
them; `:sage:testing:perfbench:run` is lighter (it needs no native build), and it
is what the device scripts use:

```sh
./gradlew :sage:testing:perfbench:run --args="diff --a <baseline.json> --b <current.json> --json --out <report.json>"
./gradlew :testing:perfbench:run --args="diff --a build/perfbench-baseline/results.json --b build/perfbench/results.json"
```

Each argument is a result **file** (`results.json`, `results-<axis>.json`); a
folder is no longer accepted. Ratio = baseline ÷ current over each axis's primary
cost (audio render wall median, cache warm-open wall median, UI frame p50, startup
time to first content p50), so **above 1 means B is better**, plus the geometric
mean per axis and overall. `--json` emits SAGE's report (`axes`,
`geometric_mean`, `threshold`, `regressed`); scripts should pass `--out` and
`--refusal-out` and read those files. It **refuses** rather than report a number
when the scenario sets differ or the fixture hashes differ. A chipbox device run's
fixture hash is the hash of the library snapshot it was seeded from; a host run's
is a digest of its machine class and corpus manifest. So a run over a different
corpus, or a host run against a device run, is refused.

## Reading the result

RTF = audio duration ÷ wall-clock render time, so **> 1 means faster than real
time**. The reported `rtf` uses the median wall time across the timed repeats,
so one noisy repeat can't dominate. Thread CPU seconds are recorded alongside as
a secondary metric (how much of the wall time was actual compute; omitted when
the JVM can't report it). Because the reused render path loads and tears down the
track on every call, each timed repeat covers load **and** render. Each result is
keyed by its corpus-relative path; a file that would not render records its
`error` and a `null` RTF. Example:

```
Chrono Trigger/track.spc: <game> — <title>  RTF 23.83  (0.42s median for 10s audio)
```

`results.json` is a SAGE perfbench document (see
[`:testing:perfbench-core`](../perfbench-core/README.md)): the run config, SAGE's
fingerprint with the host facts mapped onto it (`manufacturer` `host`, `model` the
CPU, `android_build` the OS and kernel, `app_version` the Chipbox commit), the
`audio` axis (a SAGE app-defined axis), the `fixture_hash`, and the `provenance`:
`class: host`, the Chipbox + sage commits, the whole host facts (CPU model and
cores, OS/kernel, JVM), and the corpus reference with its **manifest** — the
`{path, sha256, bytes}` of every file the run read (errored files included),
ordered by path. Compare two runs with [`diff`](#diff-and-baseline-sages).

## Implementation note

No new render seam: the audio axis drives `EmulatorBank.render` from
[`:testing:abrender-core`](../abrender-core/README.md) unchanged. That path already
bypasses the base class's fade/length budget and renders a fixed wall of raw
samples, which is exactly what a repeatable benchmark wants. The native `.so`
files are reused from `:apps:jvm`'s host CMake build via the same
`hostNativeLibsElements` configuration `:testing:abrender` uses, so the CLI finds
them on `java.library.path` with no extra setup.

## Tests

The `test` source set covers the CLI seams: the `audio`/`cache`/`snapshot`/
`reader-parity` arg parsers (`AudioArgsTest`, `CacheArgsTest`, `SnapshotArgsTest`,
`ReaderParityArgsTest`), the `--filter` glob semantics (`CorpusFilterTest`), the
pass-through of `diff` and `baseline` to SAGE's CLI over chipbox documents
(`MainTest`: a compare, a corpus refusal, a median Baseline), the corpus-manifest
construction and equality (`CorpusManifestTest`), the parity harness's TSV
parsing/counting and directory run (`ReaderParityCommandTest`), and the scanner →
snapshot → import round trip (`SnapshotCommandTest`, `SnapshotRoundTripTest`).
Chipbox's axes, fixture hash and provenance are tested in
[`:testing:perfbench-core`](../perfbench-core/README.md); SAGE's schema, diff and
Baseline in SAGE.

`benchmarkScriptTest` (part of `check`) runs `scripts/tests/benchmark-scripts-test.sh`:
the `scripts/benchmark/device-<axis>.sh` wrappers against SAGE's stub `adb` and
`gradlew`, with no phone and no build (needs `bash` and `jq`). It covers the
corpus argument, the per-device staging hook (one snapshot scan per run, the
pushes, a failed scan or push), the cache probe's TSV, and the wrapper shape
sagefarm reads.
