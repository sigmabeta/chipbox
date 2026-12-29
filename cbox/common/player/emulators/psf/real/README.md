# `:cbox:common:player:emulators:psf:real`

> The `Emulator` backend for PSF/PSF2 — PlayStation 1 & 2 sound-program dumps.

The `:real` module: a JNI wrapper that plays the PSF family (`.psf`, `.minipsf`,
`.psf2`, `.minipsf2`) by driving a native PlayStation sound emulator. It's a thin
`NativeEmulator` subclass; the audio comes from the native core packaged by the
matching `:native` companion.

## Contents

| File | What it is |
| --- | --- |
| `PsfEmulator.kt` | `class PsfEmulator : NativeEmulator()`: each object is its own native instance, and any number may run at once. Loads `libslopsf` via `System.loadLibrary("slopsf")`; declares extensions `psf` / `minipsf` / `psf2` / `minipsf2`. Sets `renderVersion = 3` (2: the halted-core frame-count fix; 3: random numbers of the machine's own); keep it in step with the JS `WasmPsfEmulator`, which runs the same `Psf.cpp`. The create/destroy/load/render/error/sample-rate functions are `external`; `NativeEmulator` owns the handle they take. |

## Why depend on this module

Depend on `:psf:real` to add PSF/PSF2 playback to the `EmulatorProvider`. The
Android `.so` is built and packaged by the CMake companion
`:cbox:android:player:emulators:psf:native` (referenced as a `runtimeOnly`
androidMain dependency by the `chipbox.emulator.real` plugin); the JVM target
host-builds the same native tree. Depend on `:api` for the `Emulator` type.

## Using it

```kotlin
val emulator = PsfEmulator()
emulator.loadNativeLib()        // System.loadLibrary("slopsf")
emulator.loadTrack(track)       // track.path ends in .psf / .minipsf / .psf2 / .minipsf2
val frames = emulator.generateBuffer(buffer)
emulator.teardown()             // frees the native instance
```

## Module facts

- **Plugin:** `chipbox.emulator.real` (applies `sage.kmp`)
- **Targets:** Android + JVM
- **Source set:** `src/main/java` (`jvmSharedMain`)
- **SAGE/module dependencies:** via the plugin — `:cbox:common:player:common:api`, `:cbox:common:player:emulators:api`, `:cbox:common:repository:api`; androidMain `runtimeOnly` `:cbox:android:player:emulators:psf:native`
