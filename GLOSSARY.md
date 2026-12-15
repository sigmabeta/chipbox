# Chipbox

Chipbox is a chiptune jukebox that plays raw sound-chip program/data dumps by
emulating the original hardware in real time. This is the shared language for
talking about its performance measurement and its device telemetry.

## Language

### Measurement

**Corpus**:
The user-supplied set of audio files, rooted at a single directory, that a
performance benchmark renders or loads as its fixed input.
_Avoid_: library, test data.

**Library snapshot**:
A serialized record of scanned games and tracks that can be ingested into the
app's library without rescanning. Used as the injectable database for device
benchmarks.
_Avoid_: fixture, seed data, DB dump.

**Scenario**:
One named, reproducible unit of measurement with a fixed input and a defined
metric — for the audio axis, a single corpus file rendered through the raw
emulator core; for the UI axis, one screen interaction.
_Avoid_: test, case, workload.

**Time to first content**:
The wall-clock time from a launch intent until the library grid is showing its
first items. The startup scenarios (cold and warm) measure it; it is the point at
which the app reports itself fully drawn, not the first frame.
_Avoid_: startup time, launch time, TTID.

**Real-time factor (RTF)**:
The ratio of a track's audio duration to the wall-clock time taken to render
it; a value above one means faster than real time. The benchmark's
machine-independent audio metric.
_Avoid_: speed, throughput.

**Fingerprint**:
The machine facts recorded alongside a result so that two results are known to
be comparable. SAGE's result schema has one (device) shape; a host run maps its
facts onto it and names its class (host or device) in the provenance.
Comparisons across classes are refused, through the fixture hash.
_Avoid_: profile, spec, environment.

**Sustained load**:
A fixed-duration run of playback and scrolling used to measure memory and
thermal behaviour over time.
_Avoid_: soak test, stress test.

**Device bench**:
The Android test module (`:device-bench`) that measures the installed app on a
real phone: the UI scroll, startup, audio and cache axes. The
`scripts/benchmark/device-<axis>.sh` wrappers run it.
_Avoid_: benchmark module, `:benchmark` (its name before the rename).

**Host bench**:
The JVM command-line tool (`:testing:host-bench`) that measures on the
development machine: the host audio and cache axes, plus the `snapshot` command
that writes a **Library snapshot** and the `reader-parity` check.
_Avoid_: perfbench, `:testing:perfbench` (its name before the rename).

**Bench results**:
Chipbox's half of SAGE's perfbench result contract (`:testing:bench-results`):
the scenario ids, the app-defined audio and cache axes, the corpus pin and the
provenance. Both the **Device bench** and the **Host bench** build their results
with it.
_Avoid_: perfbench-core, `:testing:perfbench-core` (its name before the rename;
SAGE's own result schema keeps the `perfbench-core` name).

### Telemetry

**Analytics**:
SAGE's in-process seam through which a screen reports what it showed or did; an
implementation either logs it locally or hands it to **Telemetry**.
_Avoid_: tracking, instrumentation.

**Telemetry**:
The off-device stream of **Events** the app sends to the maintainer's own
endpoint, controlled by the Settings privacy toggle.
_Avoid_: analytics, reporting, metrics.

**Event**:
One typed, versioned record in **Telemetry** — what happened, on which build and
device, attributed to an **Install id**.
_Avoid_: log line, ping, metric.

**Install id**:
A random identifier created on first run that names one installation of the app,
never a person; clearing app or site data replaces it.
_Avoid_: user id, device id.

**Session**:
One run of the app from launch to exit, whose id groups the **Events** it sends.
_Avoid_: visit, connection.

**Track pseudonym**:
A truncated hash of a track's game title, track title and platform, sent in
place of its name so plays can be counted without revealing the library.
_Avoid_: track id, track name.

**Artist pseudonym**:
The same construction as a **Track pseudonym**, applied to an artist's name.
_Avoid_: artist id, composer name.

**Recorded play**:
A play that passed the history rule (ten seconds listened or reached the end)
and was written to playback history; **Telemetry** counts exactly these.
_Avoid_: listen, stream, scrobble.
