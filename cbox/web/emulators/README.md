# `:cbox:web:emulators`

> The browser's WASM emulators, their Emscripten module loader, the emulator worker's message
> protocol and the page's client for that worker. Kotlin/JS only, gated behind `-Psage.js`.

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

## Contents (grouped by role)

- **Emulators** (`emulators/`): `WasmGmeEmulator`, `WasmVgmEmulator`, `WasmSsfEmulator`,
  `WasmUsfEmulator`, `WasmPsfEmulator`, `WasmNcsfEmulator`, `WasmTwosfEmulator`,
  `WasmVgmstreamEmulator`, `WasmGbaEmulator`. Each reads its staged track from an okio
  `FileSystem` (a `FakeFileSystem` in the browser), loads its core lazily in
  `ensureNativeLibReady()` (single-flight, a failed load is not cached) and renders through its
  `*WasmCore`. `WasmVgmstreamEmulator` loads its module before answering `supportsExtension`.
  `WasmCores` maps the manifest's core names (`gme`, `vgm`, `ssf`, `usf`, `psf`, `ncsf`, `2sf`,
  `vgmstream`, `gba`) to new instances, and `WasmCores.nameOf` maps an instance back to its name.
- **Core bindings** (`wasm/`): per core, `*Wasm.kt` (the `external interface` of the module's
  exports and its `loadChipbox<Name>()`) and `*WasmCore.kt` (heap marshalling: copy the track in,
  render PCM out). `MemfsMirror.kt` copies a staged track directory into a core's MEMFS for the
  cores whose C side opens sibling files (the PSF family, GBA).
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
- **Worker protocol** (`worker/EmulatorWorkerProtocol.kt`, version 4): `EmulatorWorkerRequest`
  (`ping`, `load-core`, `list-extensions`, `render-probe`, `open-render`, `render-ack`,
  `close-render`) and `EmulatorWorkerResponse` (`pong`, `core-loaded`, `extensions`, `rendered`,
  `render-opened`, `render-chunk`, `render-end`, `render-closed`, `failed`, `worker-error`), their
  plain-object wire format and the transfer list of each message. Its KDoc holds the message table.
- **Worker client** (`worker/EmulatorWorkerClient.kt`): starts `chipbox-worker.js` on first use
  (a caller cancelled while it starts only stops waiting), matches replies to requests, and routes
  each render's messages in `seq` order; a gap or an undecodable message naming a render breaks that
  render. It replaces a worker that errors, reports `worker-error`, misses a request timeout, or
  stops answering while a render is open (`WorkerLiveness`: ping after a quiet second, lose after
  4 s unanswered). The worker factory, timer and clock are injectable for tests.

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
  source.
- **Dependencies:** `:cbox:common:player:emulators:api` (api), okio (api), `kotlinx-browser` (api;
  DOM and typed-array externals, from the `chipbox` catalog), kotlinx-coroutines, `sage` logging;
  kotlinx-coroutines-test for tests.
- **Lint and tests:** `./gradlew :cbox:web:emulators:ktlintCheck :cbox:web:emulators:detekt
  :cbox:web:emulators:jsNodeTest -Psage.js=true
  -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel`.
