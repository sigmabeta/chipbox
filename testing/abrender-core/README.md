# abrender-core — shared A/B render engine (+ on-device harness)

The render engine behind `:testing:abrender`, factored into a KMP module so the **same code renders on
both the host JVM and a real Android device**. The desktop CLI proves the x86_64 emulator cores; the
instrumented test here proves the phone's: **arm64**, or **armeabi-v7a** on a phone
whose system is 32-bit only. Output is byte-for-byte the same shape, so a device
run and a host run are compared by the same code — the comparison always runs host-side.

It is also the raw-core render engine the perfbench **device audio axis** times (see
[`:device-bench`](../../device-bench/README.md)): that module depends on this one as a KMP consumer, so the
same `:native` cores land in its test APK and its RTF results are the phone's ground truth.

## Layout

- `src/main/java/` (`jvmSharedMain`) — the engine: `EmulatorBank`/`Renderer` (drives each emulator's
  `*Internal` JNI entry points straight to PCM, no Speaker), `Metrics` (RMS/peak/LUFS/FNV hash),
  `WavFile`, `CorpusWalker`, `RenderCommand` (`runRender`), `RunDiff` (the sample-wise `diff`),
  `Args`, and `GoldenCheck` (`GoldenReport`/`GoldenTolerance` — the pass/fail semantics `diff --check`
  and verify.sh act on). Pure `java.*` — no Android imports — so it compiles unchanged for both
  targets. `:testing:abrender` adds only the CLI shell (`Main`, `DiffCommand`). It also holds the
  shared production-cache harness helpers (`ProductionCacheHarness.kt`): the one `CountingEmulator`
  decorator the host `host-bench cache` command, the device `DeviceCacheBenchmark`, and the cache
  factory unit test all wrap their backend in, plus `productionTrack` (the production `Track` +
  `_lib` chain resolution both harnesses build). `hostEmulators()` (in `Renderer.kt`) is the one
  list of JVM backends, in playback's selection order, that `EmulatorBank` and `host-bench cache`
  both use; `hostEmulatorFactories()` makes them, by core name. `InstanceCheck` renders songs alone,
  interleaved and concurrently, a new emulator each time, and returns what differs: call it from a test
  with synthetic songs (the `*InstancesTest` classes in `:testing:abrender`), or over a corpus through
  `runInstances` (`InstancesCommand.kt`), which lists every core and can require them all.
- `src/androidDeviceTest/kotlin/` — `DeviceRenderTest`, an `androidx.test` instrumentation that runs
  `runRender` on-device against a corpus staged in **shared storage**
  (`/sdcard/Music/chipbox-test/abrender/{in,out}`, with `MANAGE_EXTERNAL_STORAGE` granted by the
  runner) and writes the run back there for `adb pull`. Shared storage, not the app's external
  files dir: on Android 11+ the `adb` shell cannot create dirs under another app's `Android/data`,
  and the app cannot read a shell-created tree there — `record.sh` stages under
  `Music/chipbox-test` for the same reason `:device-bench` does. There is no on-device comparison
  test: the host diffs the pulled run.
  `DeviceInstancesTest` runs `runInstances` over the same staged corpus and reports through the
  instrumentation output, one `INSTRUMENTATION_STATUS: instances=` line each.
- Harness scripts live in **`scripts/abrender/`**: `record.sh` (render a corpus on host or device) and
  `verify.sh` (render again + `diff --check` against a recorded run), plus `instances.sh` (the instance
  check, on the host or a device). See
  [`testing/abrender/README.md`](../abrender/README.md).

## Why KMP (not a plain JVM module)

Only a KMP consumer resolves the **android** variant of each emulator `:real`, whose `androidMain`
carries `runtimeOnly(:native)` — that's what packages the `.so`s for each ABI into the self-instrumenting
device-test APK. A plain `sage.jvm` module would pull the JVM variants and ship no `.so`. The
device-test APK is self-contained (all nine cores for arm64-v8a, armeabi-v7a and x86_64), so there's no app under test to install.

## Run it

The short version (a `--where device` render, pulled into the shared run store):

```sh
scripts/abrender/record.sh --where device --corpus /path/to/corpus --ext usf,miniusf
scripts/abrender/verify.sh --where device --corpus /path/to/corpus   # vs the recorded reference
```

Direct gradle/adb equivalents, if you don't want the script:

```sh
# Compile the device-test sources without a device (the root task covers every module)
./gradlew deviceTestCompile

./gradlew :testing:abrender-core:installAndroidDeviceTest
adb shell appops set net.sigmabeta.chipbox.abrender.test MANAGE_EXTERNAL_STORAGE allow
adb shell mkdir -p /sdcard/Music/chipbox-test/abrender/in
adb push <corpus>/. /sdcard/Music/chipbox-test/abrender/in
adb shell am instrument -w -r \
  -e dir /sdcard/Music/chipbox-test/abrender/in \
  -e out /sdcard/Music/chipbox-test/abrender/out \
  -e ext usf,miniusf -e seconds 30 -e label reference \
  net.sigmabeta.chipbox.abrender.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Music/chipbox-test/abrender/out/reference ./ab-runs/
```

Instrumentation args (`-e <key> <value>`) mirror the desktop `render` flags: `dir`, `out`, `label`,
`seconds`, `ext`, `game`, `every-song`, `subsong`, `limit`, `overwrite`, `max-wall-seconds`, `shards`,
`shard`. Both paths default to the shared root above when omitted, and `record.sh` passes them
explicitly. The app's own external files dir is no longer used.

## The comparison and tolerance

`RunDiff` compares two runs sample-for-sample and `GoldenCheck` reduces the rows to a verdict. `diff
--check` fails on any track worse than the tolerance, and `verify.sh` picks the tolerance:
`GoldenTolerance.STRICT` (bit-identity) by default, or `CROSS_ISA` (`maxΔ ≤ 1`, diff-RMS ≤ −80 dBFS)
when the reference and the fresh render came from different places. The cross-ISA allowance exists
because a core that resamples through a `double` stage (mGBA's GBA sinc resampler) drifts ±1 LSB across
libms — `sin`/`cos` differ between glibc and Bionic; anything larger still fails.
