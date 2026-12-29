# `:cbox:web:emulators`

> The browser's WASM emulators, their Emscripten module loader, the emulator worker's message
> protocol, the page's client for that worker, and both ends of a worker render. Kotlin/JS only,
> gated behind `-Psage.js`.

The browser side of every emulator the web app plays: one `Emulator` subclass per format over an
Emscripten-built core, plus the loader that fetches and instantiates the cores. It is shared by the
two browser executables: the app (`:apps:js`), which constructs them to identify a track's core
but renders nothing with them, and the emulator worker (`:apps:js-worker`), which renders every
cache miss with them in a dedicated Web Worker. Neither
Compose, Skiko, Coil, Ktor nor Metro is on its graph, which is what lets the worker bundle start in
a `DedicatedWorkerGlobalScope`.

The packages keep the names they had in `apps/js` (`net.sigmabeta.chipbox.js.*`), so moving the
files here changed no import in the app.

## Why you'd depend on it

- To construct a `Wasm*Emulator` (the app's graph does, in `WebModules`), or look one up by core
  name (`WasmCores`, which the worker does).
- To talk to the emulator worker: `EmulatorWorkerProtocol` encodes and decodes every message on
  both ends; `EmulatorWorkerClient` is the page's end (start, requests, render routing, liveness).
- To render a cache miss in the worker: `WorkerRenderLauncher` is the page's `LiveRenderLauncher`
  (the app's graph gives it to `RealPcmTrackSourceFactory`); `WorkerRenders` and `WorkerCores` are
  the worker's end (`:apps:js-worker` wires them to its message loop).

## Contents (grouped by role)

- **Emulators** (`emulators/`): `WasmGmeEmulator`, `WasmVgmEmulator`, `WasmSsfEmulator`,
  `WasmUsfEmulator`, `WasmPsfEmulator`, `WasmNcsfEmulator`, `WasmTwosfEmulator`,
  `WasmVgmstreamEmulator`, `WasmGbaEmulator`. Each reads its staged track from an okio
  `FileSystem` (a `FakeFileSystem` in the browser), loads its core lazily in
  `ensureNativeLibReady()` (single-flight, a failed load is not cached) and renders through its
  `*WasmCore`. `WasmPsfEmulator` sets `renderVersion = 3`, `WasmVgmEmulator` and `WasmNcsfEmulator`
  2 (random numbers belong to the instance, so a song renders the same PCM every time),
  `WasmGbaEmulator` 2 (the driver's own output rate) and `WasmUsfEmulator` 2 (only to match the JVM,
  whose songs now start with the FPU rounding to nearest; WASM always does that); keep each in step
  with its JVM twin, which runs the same C++ wrapper. `WasmVgmstreamEmulator` answers
  `supportsExtension` from an extension source (the app asks the worker), so selecting a track never
  loads vgmstream on the page.
  `WasmCores` maps the manifest's core names (`gme`, `vgm`, `ssf`, `usf`, `psf`, `ncsf`, `2sf`,
  `vgmstream`, `gba`) to new instances, and `WasmCores.nameOf` maps an instance back to its name.
- **Core bindings** (`wasm/`): per core, `*Wasm.kt` (the `external interface` of the module's
  exports and its `loadChipbox<Name>()`) and `*WasmCore.kt` (heap marshalling: copy the track in,
  render PCM out). `WasmInstance.kt` owns a core object's handle to its own emulator inside the
  shared module: created by every `loadTrack`, destroyed by the next one or by `teardown`.
  `WasmPcmOut.kt` is their shared PCM output path: every core renders into one
  reusable WASM-heap staging buffer (allocated on first play, grown on demand, and released on
  every `loadTrack` and `teardown`) and copies each produced buffer straight into the caller's
  `ShortArray` with one typed-array `set`, re-deriving the heap view after every render and
  respecting partial renders, clamping and caller-buffer offsets.
  `MemfsMirror.kt` copies a staged track directory into a core's MEMFS for the cores whose C side
  opens sibling files (the PSF family, GBA).
- **Loader** (`wasm/WasmModuleLoader.kt`): `loadWasmModule` loads a core's `.js` loader and calls
  its factory global, in either kind of global scope:
  - in a **window**, through an injected `<script>`; the factory is called with no arguments;
  - in a **worker**, through `importScripts`, and with a `locateFile` that points Emscripten at the
    loader's directory (`/wasm/`); otherwise it would look for the `.wasm` next to the worker
    script.

  Both paths settle every way: a bounded wait (10 s) for the module, no cached failed load, and a
  `WasmModuleLoadError` (a `RuntimeException` carrying the shared `WasmLoadFailure`) whose message
  names the URL and the likely packaging cause. In a worker, a loader that cannot be fetched (404,
  network, a non-JavaScript MIME type) is `SCRIPT_ERROR`; one that did not parse as JavaScript is
  `FACTORY_MISSING`.
- **Worker protocol** (`worker/EmulatorWorkerProtocol.kt`, version 6): `EmulatorWorkerRequest`
  (`ping`, `load-core`, `list-extensions`, `render-probe`, `open-render`, `render-ack`,
  `close-render`) and `EmulatorWorkerResponse` (`pong`, `core-loaded`, `extensions`, `rendered`,
  `render-opened`, `render-chunk`, `render-loop-searched`, `render-end`, `render-closed`, `failed`,
  `worker-error`), their plain-object wire format and the transfer list of each message. Its KDoc holds the message table.
- **Worker client** (`worker/EmulatorWorkerClient.kt`): starts `chipbox-worker.js` on first use
  (a caller cancelled while it starts only stops waiting), matches replies to requests, and routes
  each render's messages in `seq` order; a gap, a chunk whose PCM does not hold its frames, or an
  undecodable message naming a render breaks that render (unless it carries the id of a request
  still waiting, such as that render's open, which then fails at once), and an undecodable
  message that names no render and no pending request loses the worker. It replaces a worker that errors, reports
  `worker-error`, misses a request timeout, or stops answering while a render is in flight
  (`WorkerLiveness`: ping after a quiet second, lose after 4 s unanswered; nothing is scheduled
  once every render has ended). Events from a worker it already replaced are ignored. The worker
  factory, timer and clock are injectable for tests.
- **Worker renders** (`worker/WorkerRenderLauncher.kt`, `worker/WorkerRenders.kt`,
  `worker/WorkerCores.kt`): the page's launcher loads the core in the worker, transfers the track's
  files and opens a render (the factory hands them over in memory, `startInMemory`: fetched chain
  bytes are transferred without a copy, the caller's main bytes are copied; the launcher takes
  tracks only in memory), and its `WorkerCommittedRender` hands each chunk to the cache writer
  and returns a credit. The launcher searches for loops (`searchesForLoops`): the page asks for it in
  `open-render`, the search runs in the worker, and its answer arrives as
  `RenderStep.LoopSearched`. Such a render reports a crash as `RenderStep.Failed` with the frames it
  rendered, as the in-process one does. The worker's `WorkerRenders` stages the files, runs `ChunkedRender` and
  posts chunks within the credit window; `WorkerCores` holds one emulator and one lock per core.
  The core naming and the worker's emulators are injectable for tests.

## Module facts

- **Plugins:** the raw Kotlin Multiplatform plugin with one `js` library target (`browser()` for
  the code, `nodejs()` for its tests; the browser test task is off),
  ktlint and detekt (root `detekt-config.yml`, over `src/jsMain/kotlin`), warnings as errors under
  `warningsAsErrors`, and the system Node. Not `sage.kmp` + `sage.kmp.js`: those add JVM and
  Android targets this browser-only code has no use for.
- **Targets:** JS (browser), only when built with `-Psage.js=true`; `settings.gradle.kts` includes
  the module only then.
- **Source sets:** `src/jsMain/kotlin`; tests in `src/jsTest/kotlin`, run by `jsNodeTest` (so the
  web suite runs them). `EmulatorWorkerProtocolTest` round-trips every protocol message through a
  structured clone with its transfer list, as `postMessage` does, checks that buffers are
  transferred rather than copied, and that malformed messages are rejected.
  `EmulatorWorkerClientTest` drives the client over a fake worker and fake timers (start,
  cancellation, seq gaps, malformed messages, liveness, request timeouts); `WorkerLivenessTest`
  covers the liveness decision; `WasmVgmstreamEmulatorTest` covers selection through an extension
  source; `WasmPcmOutTest` covers the shared PCM staging path (buffer reuse and growth, heap-view
  refresh after growth, shared-memory heap reads, partial renders, clamping, offsets, release and
  core-error checks); `WasmInstanceTest` covers the handle's lifetime, and that two `GmeWasmCore`s on
  one module keep to their own handles; `WasmCoreReleaseTest` checks every core frees its staging buffer on
  `loadTrack` and `teardown` over a fake module.
  `WorkerRenderParityTest` plays scripted tracks through the production
  `RealPcmTrackSourceFactory` in process and through `WorkerRenderLauncher` over an in-memory worker
  running the real `WorkerRenders` (every message encoded, structured-cloned and decoded), and
  compares the cache files and outcomes, also with a loop search on (a loop, none, a song that ends by itself, a failure).
  `WorkerRendersLoopSearchTest` covers credit and close while searching. `WorkerRenderLauncherInMemoryTest` checks what
  `startInMemory` posts: the files and names, which buffers are transferred, and that nothing is
  staged on the page.
- **Dependencies:** `:cbox:common:player:emulators:api` (api), `:cbox:common:player:cache:real`
  (api; `LiveRenderLauncher`, `CommittedRender`), okio (api), `kotlinx-browser` (api; DOM and
  typed-array externals, from the `chipbox` catalog), kotlinx-coroutines, `sage` logging;
  kotlinx-coroutines-test and `:cbox:common:contentsource:api` for tests.
- **Lint and tests:** `./gradlew :cbox:web:emulators:ktlintCheck :cbox:web:emulators:detekt
  :cbox:web:emulators:jsNodeTest -Psage.js=true
  -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel`.
