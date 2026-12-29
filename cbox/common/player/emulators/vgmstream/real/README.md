# `:cbox:common:player:emulators:vgmstream:real`

> The `Emulator` backend for vgmstream — hundreds of *streamed* game-audio formats.

The `:real` module: a JNI wrapper around the vendored vgmstream library, which
decodes hundreds of streamed (prerecorded) game-audio formats — ADX, HCA,
NGC_DSP/BRSTM, STRM, FSB, the IMA/MSADPCM/PSX/XA families, and more. This is a
different category from chipbox's synthesized chiptune cores, so the emulator is
registered LAST and dedicated chiptune backends win any shared extension. This
module is **playback only**: scanning uses the pure-Kotlin readers in
`:cbox:common:readers:api` and never loads the native library. The audio/native
code comes from the core packaged by the matching `:native` companion.

## Contents

| File | What it is |
| --- | --- |
| `VgmstreamEmulator.kt` | `class VgmstreamEmulator : NativeEmulator()`: each object is its own native instance, and any number may run at once. Loads `libvgmstream` via `System.loadLibrary("vgmstream")`. `supportedFileExtensions` is lazily queried from the native library (`getSupportedExtensionsInternal`, the single source of truth, minus generic wav/ogg/mp3). Many formats pack multiple subsongs, so it overrides `setTrackNumber` and passes the index into the `external` load. The create/destroy/render/error/sample-rate functions are `external` too; `NativeEmulator` owns the handle they take. |

## Why depend on this module

Depend on `:vgmstream:real` to add streamed-format playback to the
`EmulatorProvider`. The Android `.so` is built and packaged by the CMake
companion `:cbox:android:player:emulators:vgmstream:native` (referenced as a
`runtimeOnly` androidMain dependency by the `chipbox.emulator.real` plugin); the
JVM target host-builds the same native tree. Depend on `:api` for the `Emulator`
type.

## Using it

```kotlin
// Playback (subsong rides in as the track number):
val emulator = VgmstreamEmulator()
emulator.loadNativeLib()        // System.loadLibrary("vgmstream")
emulator.loadTrack(track)
val frames = emulator.generateBuffer(buffer)
emulator.teardown()             // frees the native instance
```

## Module facts

- **Plugin:** `chipbox.emulator.real` (applies `sage.kmp`)
- **Targets:** Android + JVM
- **Source set:** `src/main/java` (`jvmSharedMain`)
- **SAGE/module dependencies:** via the plugin — `:cbox:common:player:common:api`, `:cbox:common:player:emulators:api`, `:cbox:common:repository:api`; androidMain `runtimeOnly` `:cbox:android:player:emulators:vgmstream:native`
