# `:apps:js-worker`

> The emulator worker: a Kotlin/JS bundle, `chipbox-worker.js`, that runs the WASM emulator cores
> in a dedicated Web Worker. Gated behind `-Psage.js`.

The app renders every PCM-cache miss here: the page's `WorkerRenderLauncher` (`:cbox:web:emulators`) opens a
**worker render** and appends the committed PCM it sends back, so no emulation runs on the page's
main thread.

It has its own bundle because the app's `chipbox.js` carries Skiko, which assigns to `window` as
it loads and so throws in a `DedicatedWorkerGlobalScope` before `main()` runs. Nothing on this
module's graph may bring Compose, Skiko, Coil, Ktor or Metro.

## What this builds / how to run it

- **Executable:** a Kotlin/JS (IR) browser executable, webpack-bundled to `chipbox-worker.js`
  (about 330 KB minified; Kotlin stdlib, kotlinx-coroutines and okio are most of it).
- **How it ships:** not as a second browser app. `sage.server.web` serves exactly one
  distribution (`:apps:js`'s), so this module exposes its production and development
  distributions as consumable variants (`productionEmulatorWorkerBundleElements`,
  `developmentEmulatorWorkerBundleElements`; Usage `chipbox-emulator-worker-bundle` plus a flavour
  attribute). `:apps:js` resolves them and adds `chipbox-worker.js` (and its source map) to
  `jsBrowserDistribution`, `jsBrowserDevelopmentExecutableDistribution` and the dev server
  (`jsBrowserDevelopmentRun`). The page creates it with `new Worker("/chipbox-worker.js")`.
- **Build:** the same flags as every web build:
  ```sh
  ./gradlew :apps:js-worker:jsBrowserDistribution -Psage.js=true \
    -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel
  ```
  `:apps:js:jsBrowserDistribution` and `:apps:server:installDist` build it on their own.
- **Lint:** `./gradlew :apps:js-worker:ktlintCheck :apps:js-worker:detekt` with the flags above.
- **Runtime proof:** `scripts/ci/web-worker-smoke.mjs` (no npm packages; Chrome from `CHROME_BIN`)
  starts a built server distribution, opens the app in headless Chrome and drives the worker. CI's
  `scripts/ci/web-image-smoke.sh` full mode runs it with `--tone` (a generated stereo GENH test
  tone) to check the worklet's audio output too; CI's web job passes `--require-browser` so a
  missing Node 22 or Chrome fails the job, while local and release runs skip it only then, with a
  GitHub `::warning::` on Actions:
  ```sh
  CHROME_BIN=/path/to/chrome scripts/ci/web-worker-smoke.mjs \
    --dist apps/server/build/install/chipbox-server --file <track.spc|.nsf> \
    [--sibling <.gsflib or _lib>]...
  CHROME_BIN=/path/to/chrome scripts/ci/web-worker-smoke.mjs \
    --dist apps/server/build/install/chipbox-server --tone   # or --contexts, for the AudioContext checks
  ```

## Entry point and protocol

`WorkerMain.kt`'s `main()` installs `self.onmessage`, which decodes each message with
`EmulatorWorkerProtocol` and dispatches it: `ping`, `load-core`, `list-extensions` and
`render-probe` to `EmulatorWorkerHandler`; `open-render`, `render-ack` and `close-render` to
`WorkerRenders`. A message that does not decode is answered with `failed` (its `id` and `type`,
when it has them); a message the worker cannot even deserialize (`messageerror`) is reported as
`worker-error`, and the page replaces the worker. The messages are `EmulatorWorkerProtocol`'s (in `:cbox:web:emulators`,
so the page side uses the same definitions):

- `ping` → `pong` with `bundle` (`chipbox-worker.js`) and `protocolVersion`;
- `load-core` (`core`) → `core-loaded`, or `failed` with the `WasmLoadFailureKind` name;
- `list-extensions` (`core`) → `extensions`: the core's `supportedFileExtensions`, loading its
  module first if needed (no core lock, so it never waits behind a render). The page selects
  vgmstream with this instead of loading that module itself;
- `render-probe` (`core`, `extension`, `track`, `bytes`, `frames`, optional `siblings`) → stages
  the bytes in a `FakeFileSystem` as the app's track stager would (`<dir>/main.<ext>` plus
  siblings), loads the track with that core's `Wasm*Emulator`, renders up to `frames` stereo
  frames and replies `rendered` with the PCM as a **transferred** `ArrayBuffer` and the sample
  rate. The staged files are removed afterwards.

Worker renders (protocol version 6), identified by a page-chosen `render` number:

- `open-render` (`core`, `mainFile`, transferred `files`, track number and lengths, `chunkFrames`,
  `window`, `searchForLoop`) → stages the files, loads the track and replies `render-opened` (`sampleRate`), or
  `failed`. The render then runs on its own: it renders 4096-frame buffers, puts each through
  `RenderCommitGate` and posts committed PCM as `render-chunk` messages (a transferred `Int16Array`
  buffer, leading zero frames as a count, the gate's running loudness), at most `window` of them
  unacknowledged, then `render-end` (the gate's trim, or `error` with `crashed` for a throw, and the frames rendered).
  With `searchForLoop` a `LengthSearch` gets the committed audio too, and its answer (a loop, the
  song's own end, or neither) is one `render-loop-searched` message, which costs no credit.
- `render-ack` (`render`, `chunks`) returns credit; `close-render` stops the render, tears the
  track down and replies `render-closed`.

`seq` numbers a render's chunks from 0 with no gap; the page fails a render whose chunks skip one.
While a render is open the page pings the worker when it has heard nothing for a second, and
replaces a worker that leaves a ping unanswered for 4 s. The render loop yields between chunks and
every 4 buffers, so a busy core still answers within a few buffers' time.

The worker has one emulator per core, which plays one track at a time, so a per-core lock
(`WorkerCores`) is held from a track's load to its teardown: a probe or a second render on the same
core waits. `ping` is answered at once. The worker's coroutines run on `MessageChannelDispatcher`: kotlinx's default
dispatcher in a worker uses `setTimeout`, whose 4 ms clamping would throttle a render that yields
after every chunk and every 4 buffers so credit and close messages get in.

## Contents

- `WorkerMain.kt` — `main()`: the message loop.
- `EmulatorWorkerHandler.kt` — answers the one-shot requests (`ping`, `load-core`,
  `list-extensions`, `render-probe`); `WorkerMain` decodes and dispatches.
- `WorkerRenders` (the open worker renders: staging, the render loop, credit and close) and
  `WorkerCores` (per-core locks and cached emulator instances) live in `:cbox:web:emulators`, so
  its Node tests can drive a worker render end to end; `WorkerMain` constructs them.
- `MessageChannelDispatcher.kt` — an unclamped coroutine dispatcher for the worker.
- `webpack.config.d/okio-node-polyfills.js` — okio's bundle requires Node's `os` at class load
  (when the `FakeFileSystem` is built); this points it at `os-browserify`, as `apps/js` does.
  Without it webpack cannot resolve `os`.

## Module facts

- **Plugins:** the raw Kotlin Multiplatform plugin with one browser executable target, ktlint and
  detekt (root `detekt-config.yml`, over `src/jsMain/kotlin`), warnings as errors under
  `warningsAsErrors`, and the system Node. Not `sage.js.app`: that plugin requires an
  `index.html` loading `build-info.js` and publishes the bundle `sage.server.web` serves.
- **Targets:** JS (browser), only when built with `-Psage.js=true`; `settings.gradle.kts` includes
  the module only then.
- **Dependencies:** `:cbox:web:emulators`, `:cbox:common:player:emulators:api` (which brings
  `RenderCommitGate` from `:cbox:common:player:common:api`), okio +
  okio-fakefilesystem, `kotlinx-browser`, kotlinx-coroutines; npm `os-browserify`.
