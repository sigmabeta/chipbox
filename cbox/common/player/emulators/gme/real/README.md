# `:cbox:common:player:emulators:gme:real`

> The `Emulator` backend for Game Music Emu — multi-system chiptune formats (NSF, SPC, GBS).

The `:real` module: a JNI wrapper around the Game Music Emu (GME) library, which
emulates several sound chips. Here it handles `gbs` (Game Boy), `nsf`/`nsfe`
(NES), and `spc` (SNES). It's a thin `NativeEmulator` subclass; the audio comes from
the native core packaged by the matching `:native` companion.

## Contents

| File | What it is |
| --- | --- |
| `GmeEmulator.kt` | `class GmeEmulator : NativeEmulator()`: each object is its own native instance, and any number may run at once. Loads `libgme` via `System.loadLibrary("gme")`; declares extensions `gbs` / `nsf` / `nsfe` / `spc`. These are multi-track formats, so it overrides `setTrackNumber` and passes the sub-track index into the `external` load. The create/destroy/render/error/sample-rate functions are `external` too; `NativeEmulator` owns the handle they take. |

## Why depend on this module

Depend on `:gme:real` to add NSF/SPC/GBS playback to the `EmulatorProvider`. The
Android `.so` is built and packaged by the CMake companion
`:cbox:android:player:emulators:gme:native` (referenced as a `runtimeOnly`
androidMain dependency by the `chipbox.emulator.real` plugin); the JVM target
host-builds the same native tree. Depend on `:api` for the `Emulator` type.

## Using it

```kotlin
val emulator = GmeEmulator()
emulator.loadNativeLib()        // System.loadLibrary("gme")
emulator.loadTrack(track)       // setTrackNumber(track.trackNumber) selects the sub-song
val frames = emulator.generateBuffer(buffer)
emulator.teardown()             // frees the native instance
```

## Module facts

- **Plugin:** `chipbox.emulator.real` (applies `sage.kmp`)
- **Targets:** Android + JVM
- **Source set:** `src/main/java` (`jvmSharedMain`)
- **SAGE/module dependencies:** via the plugin — `:cbox:common:player:common:api`, `:cbox:common:player:emulators:api`, `:cbox:common:repository:api`; androidMain `runtimeOnly` `:cbox:android:player:emulators:gme:native`
