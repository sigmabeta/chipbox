# `:cbox:common:player:emulators:gba:real`

> The `Emulator` backend for GSF — Game Boy Advance sound-program dumps.

The `:real` module: a JNI wrapper that plays the GSF family (`.gsf`, `.minigsf`)
by driving a native Game Boy Advance (mGBA) sound emulator. It's a thin
`NativeEmulator` subclass; the audio comes from the native core packaged by the
matching `:native` companion.

## Contents

| File | What it is |
| --- | --- |
| `GbaEmulator.kt` | `class GbaEmulator : NativeEmulator()`: each object is its own native instance, and any number may run at once. Loads `libgba` via `System.loadLibrary("gba")`; declares extensions `gsf` / `minigsf`; the create/destroy/load/render/error/sample-rate functions are `external`, and `NativeEmulator` owns the handle they take. Output is at the GSF driver's own settled rate (32768 or 65536 Hz, read after `loadTrack`), not a fixed 44.1 kHz, so `renderVersion = 2`; keep it in step with the JS `WasmGbaEmulator`, which runs the same `Gba.cpp`. |

## Why depend on this module

Depend on `:gba:real` to add GSF playback to the `EmulatorProvider`. The Android
`.so` is built and packaged by the CMake companion
`:cbox:android:player:emulators:gba:native` (referenced as a `runtimeOnly`
androidMain dependency by the `chipbox.emulator.real` plugin); the JVM target
host-builds the same native tree. Depend on `:api` for the `Emulator` type.

## Using it

```kotlin
val emulator = GbaEmulator()
emulator.loadNativeLib()        // System.loadLibrary("gba")
emulator.loadTrack(track)       // track.path ends in .gsf / .minigsf
val frames = emulator.generateBuffer(buffer)
emulator.teardown()             // frees the native instance
```

## Module facts

- **Plugin:** `chipbox.emulator.real` (applies `sage.kmp`)
- **Targets:** Android + JVM
- **Source set:** `src/main/java` (`jvmSharedMain`)
- **SAGE/module dependencies:** via the plugin — `:cbox:common:player:common:api`, `:cbox:common:player:emulators:api`, `:cbox:common:repository:api`; androidMain `runtimeOnly` `:cbox:android:player:emulators:gba:native`
