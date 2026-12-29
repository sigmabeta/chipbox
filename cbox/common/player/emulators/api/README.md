# `:cbox:common:player:emulators:api`

> The `Emulator` contract every chiptune and streamed backend implements, plus the provider type.

The `:api` module: the multiplatform interfaces/types the player depends on,
with no native code of their own. Concrete backends live in the
per-format `:real` modules; this module only defines what they must implement.

## Contents

| File | What it is |
| --- | --- |
| `Emulator.kt` | Abstract base for every backend. Subclasses implement `loadNativeLib`, `loadTrackInternal`, `generateBufferInternal`, `teardownInternal`, `getLastError`, `getSampleRateInternal`, and `supportedFileExtensions`. The base tracks the per-track frame budget (declared length + fade), flips `trackOver`, and guards `generateBuffer` from crossing into native unless a track is loaded (the use-after-free fix). Optional hooks: `renderVersion` (version of the PCM the backend renders, part of the cache key; bump it when the same input would render different PCM — a new output rate, an emulation fix, a different backend taking an extension), `ensureNativeLibReady` (async WASM load), `supportsExtension` (suspend-aware extension probe; defaults to `isFileExtensionSupported`, overridden by web vgmstream to ask its extension source, which in the app is the emulator worker, so the page never loads vgmstream to select a track), `getDiagnostics`, `setTrackNumber`. |
| `NativeEmulator.kt` (`src/main/java`, JVM + Android) | Base for a backend whose native library supports several instances: owns the `Long` handle to one native `ChipboxEmulator` (`cbox/native/native-common/include/chipbox_emulator.h`). The handle is created by `loadTrackInternal` (replacing one from an earlier load, failed or not) and destroyed by `teardownInternal`; a C++ exception in a load or render becomes that instance's error; without a handle, a render produces 0 frames, there is no error and the rate is `defaultSampleRate`. Subclasses declare the `external` functions themselves, since a JNI symbol carries its class's name and every core library shares the process. |
| `EmulatorSelector.kt` | The one ordered selection seam used by both `PcmTrackSource.Factory` implementations and the A/B renderer. `select(emulators, extension)` is `firstOrNull` over `Emulator.supportsExtension`, preserving DI order: dedicated backends win shared extensions and a lazy catch-all (web vgmstream) is asked only when its turn comes. Its failures propagate. |
| `EmulatorProvider.kt` | A `data class` wrapping `List<Emulator>` — the set of backends in the current build variant. `RealGenerator` iterates it to find the first emulator whose extension matches a track. Wrapped in a class so DI can distinguish the binding from any other `List<Emulator>`. |
| `ChunkedRender.kt` | The web emulator worker's render without its messaging, so the JVM can check its decisions against the in-process cache writer's. Each `step()` renders one 4096-frame buffer through `RenderCommitGate` and returns what is ready to send: `Output.Chunk`s of up to `chunkFrames` committed frames (each starting with the held zero frames before it) and, last, an `Output.End` (ended, trimmed, or failed with the core's error or the no-audio message; a clean stop with no committed audio and not over fails with the no-audio message via `renderStopError`, matching the in-process writer). Pending frames are sent before any end; `takePendingAfterFailure()` returns them, and an answer the search was holding back, after a `step()` that threw, so a crashed render keeps what it committed. With `searchForLoop` a `LengthSearch` gets the committed audio, held zero frames first, exactly as `InProcessCommittedRender` feeds it, and its answer is one `Output.LoopSearched`: after the chunk it came with, or before the end. A failed render has one only if the search was holding it back. A held gap is searched one buffer per `step()`, so a long one doesn't block the worker. `framesRendered` counts what the core rendered, held silence included. Used by `WorkerRenders` in `:cbox:web:emulators`. |
| `RenderBuffer.kt` | `RENDER_BUFFER_FRAMES` (4096): the one buffer size all emulator core calls use — the in-process cache writer, the worker's chunked render and the worker's render-probe. |
| `EmulatorLoadGuardTest.kt` (test) | Regression guard for the native use-after-free: asserts `generateBuffer` runs native only after a successful load, and skips it after teardown or a failed load. |
| `WasmLoadFailure.kt` | Pure classification (and actionable message) for browser emulator-module load failures: timeout, script `error`, missing factory global, factory rejection, module rejection. Every message names the module URL and says the bundle may lack WASM. The web loader in `:cbox:web:emulators` throws it; the selector lets the load failure propagate. |
| `WasmLoadFailureTest.kt` (test) | Asserts each failure kind names the module + URL + bundle remedy and keeps its detail, and that the observation helper maps a non-callable global to `FACTORY_MISSING` (a script `error` event is classified directly by the loader). |
| `NativeEmulatorTest.kt` (`src/test/java`) | The handle's lifetime over a fake native side: one per load, kept after a failed load, destroyed once, and safe answers without one. |
| `EmulatorSelectionTest.kt` (test) | Selection-order regression: a shared extension picks its dedicated backend without loading the lazy one, a lazy-only extension loads once and then matches, repeated selection does not reload, and a load failure propagates. Runs under `jvmTest` and `jsNodeTest`. |

## Why depend on this module

Depend on `:api` for the `Emulator` base and `EmulatorProvider` — anything that
drives emulators (the generator, cache factory). The app wires the concrete
backends from the per-format `:real` modules and the `:fake` synth via `:di`;
nothing here loads a native library. Scanning no longer uses this module at all:
streamed formats are parsed by pure-Kotlin readers in `:cbox:common:readers:api`.

## Using it

```kotlin
class MyBackend : NativeEmulator() {
    override fun loadNativeLib() = System.loadLibrary("mycore")
    override val supportedFileExtensions = listOf("xyz")
    override val defaultSampleRate = 44_100

    external override fun createInstance(): Long
    external override fun destroyInstance(instance: Long)
    external override fun loadInstance(instance: Long, path: String)
    external override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int
    external override fun instanceLastError(instance: Long): String?
    external override fun instanceSampleRate(instance: Long): Int
}

// The ordered selector picks a backend by extension (dedicated first, lazy catch-all last):
val emulator = EmulatorSelector.select(provider.emulators, "spc")
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (+ `commonTest`), `src/main/java` (`jvmSharedMain`)
- **SAGE/module dependencies:** `:cbox:common:models:api`, `:cbox:common:player:common:api`, `kotlinx-coroutines-core`, `sage.common.logging`
