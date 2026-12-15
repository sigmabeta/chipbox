# `:apps:js-worker`

> The emulator worker: a Kotlin/JS bundle, `chipbox-worker.js`, that runs the WASM emulator cores
> in a dedicated Web Worker. Gated behind `-Psage.js`.

Built, shipped and proven in a browser, but **not used by the app yet**: the app still emulates on
the main thread. This module is the base the worker render path is built on.

It has its own bundle because the app's `chipbox.js` carries Skiko, which assigns to `window` as
it loads and so throws in a `DedicatedWorkerGlobalScope` before `main()` runs. Nothing on this
module's graph may bring Compose, Skiko, Coil, Ktor or Metro.

## What this builds / how to run it

- **Executable:** a Kotlin/JS (IR) browser executable, webpack-bundled to `chipbox-worker.js`
  (about 250 KB minified; Kotlin stdlib, kotlinx-coroutines and okio are most of it).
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
- **Runtime proof:** `scripts/ci/web-worker-smoke.mjs` (no npm packages; Chrome from
  `CHROME_BIN`) starts a built server distribution, opens the app in headless Chrome and drives
  the worker:
  ```sh
  CHROME_BIN=/path/to/chrome scripts/ci/web-worker-smoke.mjs \
    --dist apps/server/build/install/chipbox-server --file <track.spc|.nsf> \
    [--sibling <.gsflib or _lib>]...
  ```

## Entry point and protocol

`WorkerMain.kt`'s `main()` installs `self.onmessage` and answers each message with
`EmulatorWorkerHandler`. The messages are `EmulatorWorkerProtocol`'s (in `:cbox:web:emulators`,
so the page side uses the same definitions):

- `ping` → `pong` with `bundle` (`chipbox-worker.js`) and `protocolVersion`;
- `load-core` (`core`) → `core-loaded`, or `failed` with the `WasmLoadFailureKind` name;
- `render-probe` (`core`, `extension`, `track`, `bytes`, `frames`, optional `siblings`) → stages
  the bytes in a `FakeFileSystem` as the app's track stager would (`<dir>/main.<ext>` plus
  siblings), loads the track with that core's `Wasm*Emulator`, renders up to `frames` stereo
  frames and replies `rendered` with the PCM as a **transferred** `ArrayBuffer` and the sample
  rate. The staged files are removed afterwards.

Each core keeps one emulator in static C state, so requests that reach a core run one at a time,
in order; `ping` is answered at once.

## Contents

- `WorkerMain.kt` — `main()`: the message loop and the core lock.
- `EmulatorWorkerHandler.kt` — decodes a message and answers it.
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
- **Dependencies:** `:cbox:web:emulators`, `:cbox:common:player:emulators:api`, okio +
  okio-fakefilesystem, `kotlinx-browser`, kotlinx-coroutines; npm `os-browserify`.
