# `:apps:js`

> The Kotlin/JS browser app — Compose Multiplatform UI in the browser, gated behind `-Psage.js`.

The browser twin of `apps/android` / `apps/jvm`: a single-target Kotlin/JS
executable that mounts the shared `ChipboxAppUi` in a `ComposeViewport`, talks to
`chipbox-server` for library data over HTTP, and runs the chiptune emulators as
Emscripten-compiled WASM. It assembles the `WebChipboxGraph` Metro graph. It's a
leaf — nothing depends on it.

v1 is a single-user, self-hosted client: the server owns the library, the browser
owns playback and all durable user state (`localStorage`). There is no auth yet,
so use is limited to loopback/trusted LAN. See
[ADR-0003](../../docs/adr/0003-web-app-self-hosted-browser-client.md) and
[web-app.md](../../arch-docs/architecture/web-app.md), which also holds the v1
acceptance checklist.

## What this builds / how to run it

- **App target:** a Kotlin/JS (IR) browser executable, webpack-bundled to
  `chipbox.js`. **Requires `-Psage.js=true`** — the shared modules only expose
  a Kotlin/JS variant when that flag is set (see the `sage.kmp.js` plugin), and
  the gate keeps non-web Android/JVM builds from configuring Kotlin/JS at all.
- **Toolchain:** system **Node 22** and **Yarn 1.x** (Kotlin's own Node/Yarn
  download is disabled). Pinned versions live in `docker/node-version` and
  `docker/yarn-version`; CI and the Docker image install exactly those. The
  **Emscripten SDK** is pinned in `docker/emsdk-version` (4.0.7) and must be
  activated (`upstream/emscripten/emcc` present).
- **Run/build:** every web invocation needs Isolated Projects off and
  configure-on-demand off (Kotlin/JS + webpack resolve cross-project npm
  configurations), and `--no-parallel` (the npm lock is not parallel-safe):
  ```sh
  ./gradlew :apps:js:jsBrowserDevelopmentRun -Psage.js=true \
    -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel
  ./gradlew :apps:js:jsBrowserDistribution -Psage.js=true \
    -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel
  ```
  Do **not** pass `--no-configuration-cache`: Isolated Projects cannot be
  disabled while the configuration cache is off. `apps/server` copies the
  production bundle into its static resources.
  - If a build fails with "Lock file was changed", run
    `./gradlew kotlinUpgradeYarnLock -Psage.js=true -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel`
    and commit the refreshed `kotlin-js-store/yarn.lock`.
- **Lint:** this module applies ktlint + detekt directly (it uses the raw KMP
  plugin, so the SAGE base plugins' per-module wiring is absent):
  ```sh
  ./gradlew :apps:js:ktlintCheck :apps:js:detekt -Psage.js=true \
    -Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false --no-parallel
  ```
  `detekt-baseline.xml` records the pre-existing findings; new code is checked.
- **WASM emulators (automatic, SAGE's `sage.js.emscripten`):** each
  `cbox/native/<name>` dir has a CMakeLists with an `EMSCRIPTEN` branch;
  per-emulator `build<Name>Wasm` tasks (build-cached) emit a `.js`
  loader + `.wasm` blob, and `copyEmulatorWasm` fans them into
  `src/jsMain/resources/wasm/`. **`jsProcessResources` depends on that copy**, so
  every bundle path (`jsBrowserDistribution`, the dev server, and the server's
  `installDist` bundle) ships them at `/wasm/<name>.{js,wasm}`. The emulator list
  is `apps/js/wasm-emulators.txt` (one `dir|output|display` line each), shared
  with the bundle check so the build and the assertion cannot drift.
  - emsdk discovery: `-Psage.js.emsdk=/path/to/emsdk`, then `$EMSDK`.
    `:apps:js:checkEmsdk` runs at execution and **fails the bundle build** when
    emsdk is missing or not activated — it can no longer silently produce an
    emulator-less bundle. Unrelated tasks (`compileKotlinJs`, tests) still work
    without emsdk.
  - Verify the artifact: `./gradlew :apps:js:verifyWebBundle -Psage.js=true ...`
    (builds the production distribution, then asserts `index.html`, `chipbox.js`,
    `build-info.js`, `telemetry-config.js`, `chipbox-worker.js` without Skiko,
    and all nine `.js` + `.wasm` pairs), or run the standalone script CI/Docker
    use: `scripts/ci/verify-web-bundle.sh [bundle-dir]`.
  - Emulators covered: gme, vgm, ssf, usf, psf, ncsf, 2sf, vgmstream, gba. WASM
    outputs are gitignored and never committed.

## Entry point

`JsMain.kt`'s `main()` builds a SAGE `ConsoleHatchet`, then in a
`MainScope().launch` preloads i18n strings (suspend), builds the
`WebChipboxGraph`, starts this page load's Telemetry (`telemetryReporter.start()`), installs
SAGE's browser image loader (with a `HatchetCoilLogger`), installs the browser `WebMediaSession`, starts playback-history
recording, restores the saved playback session (paused) and registers the
page-teardown flush, wires Escape→back and arrow-key→focus handling, creates the
`chipboxBrowserNavigation` bridge (`pushState`/`popstate` ↔ Voyager routes, SAGE's `BrowserHistoryBridge`),
removes the `index.html` splash, and mounts `ChipboxAppUi` in a
`ComposeViewport`.

## Contents (grouped by role)

- **Entry / DI:** `JsMain.kt` (browser `main()`); `di/WebChipboxGraph.kt`
  (`@DependencyGraph(AppScope)`, factory takes caller-built `Hatchet` +
  `StringProvider`; exposes `appInfo` + `appCapabilities` to the entry point),
  `di/WebModules.kt` (binds real localStorage settings/favorites/playlists/
  history/session/loop searches, the real playback chain, a web `AppInfo` generated from git,
  and the web `AppCapabilities`). The graph lists SAGE's `ViewModelFactoryBindings`, `AppScopeBindings` and `AllDefaultDispatcherBindings` containers, and its `TelemetryBindings` and `StoredTelemetryConsentBindings`.
- **Telemetry:** `di/WebTelemetryBindings.kt` provides the browser's half of
  [`:cbox:common:telemetry`](../../cbox/common/telemetry/README.md): the Ktor JS engine, SAGE's
  browser endpoint and device facts, and a queue in memory, so unsent Events do not survive a
  reload. The endpoint and write token come from `telemetry-config.js`, which SAGE's plugin
  (`telemetryEndpoint = true`) generates from `SAGE_TELEMETRY_BUILD_URL` /
  `SAGE_TELEMETRY_BUILD_TOKEN` (the Dockerfile takes them as build args) into both distributions,
  and which `index.html` loads before `chipbox.js`. Without them it sets blank values and the app
  sends nothing. Only release and nightly builds send Telemetry; development builds never do.
  `verifyWebBundle` and `scripts/ci/verify-web-bundle.sh` require the file.
  See `PRIVACY.md`.
- **Inert admin bindings:** `inert/NoopScanner.kt` + `inert/EmptyLibrarySource.kt`.
  The shared view models still take a `Scanner`/`LibrarySource`, but on web the
  server owns the library: these report idle/empty and never scan or persist a
  folder. `AppCapabilities(canManageLibrary = false)` keeps every admin entry
  point (Settings library section, Home empty-state CTAs, folder-picker/scan
  navigation) out of the UI, so the bindings are graph closure only — not test
  fakes.
- **Build identity:** `generateWebBuildInfo` (registered by `sage.js.app`, configured by the
  `sageJsApp { }` block in `build.gradle.kts`) writes
  `WebBuildInfo.kt` at build time. Deterministic inputs (`CHIPBOX_BUILD_VERSION`,
  `CHIPBOX_BUILD_VERSION_CODE`, `CHIPBOX_BUILD_COMMIT`, `CHIPBOX_BUILD_BRANCH`,
  `CHIPBOX_BUILD_TIME_MS` env vars, or the `chipbox.build.*` Gradle properties)
  win when present, so CI and the Docker build — whose context excludes `.git` —
  report the real checkout identity. Otherwise the version comes from SAGE: a
  release's name is its git tag, with the standard-layout code (platform digit 3),
  and any other build but a nightly is `0.0.0-dev` / 1. The branch, short commit,
  and commit time come from git, `unknown` being the last resort. `WebModules` feeds it to
  `AppInfo` with `isDebug = false`; `JsMain` logs the version/commit at startup.
  `index.html` carries the title and splash; there is no debug variant on web.
- **Data / platform services:** `repository/RemoteRepository.kt` (Ktor JS client
  → chipbox-server JSON API; `getAllTrackIds` reads the compact `/api/tracks/ids`
  array with an optional `minLengthMs`; list reads paint partial data immediately
  and re-read once the startup scan finishes, bounded by the shared
  `ScanRetryPolicy`; non-2xx and non-JSON responses are classified by the shared
  `apiErrorMessage`, so a JSON 404 or an HTML page becomes a real error message
  instead of a deserialization failure),
  `contentsource/HttpContentSource.kt`,
  (settings use sage's `LocalStorageStorage` over `window.localStorage`, bound in `WebSettingsModule`),
  `cbox/common/browserstate` (versioned favorites/playlists, bounded play
  history, recent searches, loop search results, and the playback-session store; keys `chipbox.favorites` /
  `chipbox.playlists` / `chipbox.playback_history` / `chipbox.search_history` /
  `chipbox.loop_searches` / `playback.session.snapshot`), `mediasession/WebMediaSession.kt`,
  `speaker/WebAudioSpeaker.kt`. `JsMain` installs SAGE's browser image loader
  (`sage.common.images.coil`'s `buildWebImageLoader`), given the API base URL and
  the `GridImageSize` buckets.
  - `WebAudioSpeaker` implements `Speaker.prepareForPlayback()`, called
    synchronously from `RealDirector.request` for Start/Play/PlayPosition, to
    create and resume the `AudioContext` inside the user gesture (Safari). The
    first `new AudioContext()` in a browser process is a ~50 ms main-thread
    task, so the speaker prewarms it: once the browser lets the page start
    audio (sticky user activation, or Firefox's `getAutoplayPolicy`), it creates
    the context while the page is idle and suspends it, and the first play only
    resumes it. Before that nothing is created early (Chrome would warn in the
    console), and a play that comes first creates it in its gesture as before. Its
    worklet lifecycle is the shared pure `AudioInitState` reducer
    (`Idle → Preparing → Ready`/`Failed`, one retry, 4 s per attempt); the
    consume loop waits for it via `BaseSpeaker.awaitSinkReady()` before
    dequeuing, so opening frames are held rather than dropped, and reports the
    wait as `SpeakerEvent.Starting`, so the director doesn't skip the track. `teardown()`
    flushes the FIFO but keeps the node/context, so play after an
    end-of-setlist is not mute. A terminal init failure emits
    `SpeakerEvent.Error`, which the director surfaces as `ERROR` and the app
    shell shows in its snackbar (alongside the NowPlaying error log).
  - Audio needs a **secure context**: on a plain `http://<lan-host>` origin
    `AudioContext.audioWorklet` is `undefined`, so the sink can never initialize
    (browsing and render-ahead caching still work). `JsMain` runs
    `InsecureOriginNotifRecorder`, which posts a one-time error notification on
    Home when `window.isSecureContext` is false. Use HTTPS or `localhost` for
    playback — see `docs/build.md`.
  - `WebMediaSession` wraps handler installation, metadata writes, and position
    writes in `runCatching`: unsupported actions (Safari `NotSupportedError`)
    must not abort `JsMain` mounting or kill the playback collector.
- **Browser navigation:** `JsMain` builds `chipboxBrowserNavigation(WindowHistory(), capabilities)`
  (`:cbox:common:appui:api`: SAGE's `BrowserHistoryBridge` with Chipbox's route codec; `WindowHistory`
  is SAGE's `window.history` adapter) and hands it to the shell as its `BrowserNavigation`. Every in-app push/tab switch pushes a history
  entry, an in-app pop replaces the current one, `popstate` decodes the URL with
  `:cbox:common:webroutes` and drives the shell (tab switch or typed pop/push),
  and the initial load canonicalises its URL with `replaceState` (unknown paths
  become `/`). `?api=` is preserved on every write. Back/Forward are the source of
  truth; Escape/up-arrow/device back run through `history.back()` whenever the
  entry has an app entry behind it. Escape comes from SAGE's `installEscapeListener` (ignored while a
  text input has focus) and the splash is removed with `removeSplashElement()`.
- **Playback persistence:** the shared `RealPlaybackHistoryRecorder` writes
  qualifying plays to `StoragePlaybackHistoryRepository` (newest 500); the
  shared `RealPlaybackSessionPersister` restores the queue/track/position
  paused on launch, saves on pause, clears on stop, and `JsMain` flushes it on
  `pagehide` / `visibilitychange=hidden` / `beforeunload` as a **non-teardown**
  save. `pageshow` calls `resumeAfterTeardown()` so a page restored from the
  back-forward cache still clears on a real Stop.
- **WASM emulators:** the `Wasm*Emulator` classes, their `*Wasm.kt` / `*WasmCore.kt`
  bindings, `WasmModuleLoader.kt` and `MemfsMirror.kt` live in
  [`:cbox:web:emulators`](../../cbox/web/emulators/README.md) (same packages), shared
  with the emulator worker; `WebModules` binds them. The page uses them to pick a
  track's core but renders nothing with them: a cache miss renders in the emulator
  worker (below). The main-thread loader (an injected `<script>`) is still there
  for any page-side load; it
  checks the injected factory global is a function, wraps the call,
  bounds the script + module settle with a 10 s timeout, removes the `<script>`,
  evicts failed `pendingLoads` entries (so a retry works without a reload), and
  throws the shared `WasmLoadFailure` message (URL + "bundle may lack WASM").
  Each emulator also clears its failed `loadInProgress` deferred.
  `WasmVgmstreamEmulator` is the exception whose extension list only exists after
  its module loads: it overrides `Emulator.supportsExtension` to load first, and
  is registered last so shared extensions never pay that load. The app's instance
  (`WebModules`) gets an extension source instead, `worker/workerExtensions`,
  which asks the emulator worker, so the page never loads vgmstream.
- **Worker renders:** `worker/EmulatorWorkerClient` starts `chipbox-worker.js` on
  first use (ping/pong within 10 s) and routes its replies. A render whose chunks
  skip a `seq`, or whose message does not decode, fails on its own. A worker that
  errors, reports `worker-error`, misses a request's timeout or leaves a liveness
  ping unanswered for 4 s while a render is in flight (`WorkerLiveness`) is
  terminated: everything pending fails and the next use starts a fresh one. `WorkerRenderLauncher`
  (in `:cbox:web:emulators`, as the client is) is the
  `LiveRenderLauncher` `WebModules` gives `RealGenerator`: `prepare` loads the
  core in the worker, `startInMemory` transfers the track's files straight from
  the bytes the factory fetched (nothing is staged on the page, and each chain
  file is fetched once per selection) and opens a worker render, and `WorkerCommittedRender` hands each
  committed chunk to the cache writer and returns one credit for it
  (65536-frame chunks, a 2-chunk window). A track with a made-up length is searched
  for its loop there on first play; the length goes to `StorageLoopSearchStore`,
  and `LoopSearchedRepository` around `RemoteRepository` applies it. It logs
  `Worker render N (<title>): K chunk(s); main-thread handling per chunk max X ms, total Y ms.` A lost worker
  or a crashed render surfaces as `Writer crash: …`; there is no main-thread
  fallback.
- **Emulator worker bundle:** `chipbox-worker.js`, built by
  [`:apps:js-worker`](../js-worker/README.md), joins `jsBrowserDistribution`
  (production bundle), `jsBrowserDevelopmentExecutableDistribution` (development
  bundle) and the dev server, so `apps/server` serves it at `/chipbox-worker.js`.
  It is resolved as a variant of `:apps:js-worker` (the resolvable
  `productionEmulatorWorkerBundle` / `developmentEmulatorWorkerBundle`
  configurations), not by task or path, and added at the distribution `Sync`, so
  the compile and webpack tasks stay cacheable. `scripts/ci/web-worker-smoke.mjs`
  runs in headless Chrome (CI's `web-image-smoke.sh` full mode calls it with
  `--tone`, and CI's web job passes `--require-browser` so missing Node 22 or
  Chrome fails instead of skipping; it can also be run by hand against a built
  server distribution): it plays a track through the app and asserts the worker
  rendered it, the page loaded no core module, and the worklet's output carries
  each channel's tone. `--contexts`, which CI runs too, checks playback over a stubbed
  `AudioContext` that is interrupted, suspended or closed.
- **Resources:** `resources/index.html` (the splash + mount point, `<base href="/">`
  so deep links resolve assets at the site root), `resources/chipbox-icon.svg` (the
  splash and favicon),
  `resources/wasm/chipbox-audio-worklet.js`; `wasm-emulators.txt` (the nine WASM
  modules shared by the build and the bundle check); `webpack.config.d/okio-node-polyfills.js`.

## Module facts

- **Plugin:** `sage.js.app` (raw Kotlin Multiplatform with one browser executable,
  bundle `chipbox.js`, ktlint + detekt over `jsMain`, `generateWebBuildInfo`, and the
  production/development bundle variants `apps/server` consumes) +
  `compose.compiler` + `compose.multiplatform` + `metro` +
  `kotlin.serialization`. `sage.kmp` / `sage.compose.kmp` are deliberately **not**
  applied (they'd force a `jvm()` + Android target a single-target executable
  doesn't want). SAGE's `sage.js.emscripten` registers and wires the WASM emulator
  tasks from the `sageJsEmscripten` block (keep `build*Wasm` free of
  `doFirst`/`doLast`, or every script edit rebuilds all nine from scratch);
  `verifyWebBundle` stays in the module;
  the root applies `sage/gradle/js-toolchain.gradle.kts` (system Node/Yarn) and keeps
  the yarn resolutions.
- **Targets:** JS (browser), only when built with `-Psage.js`.
- **Source set:** `src/jsMain/kotlin` (+ `src/jsMain/resources`).
- **SAGE/module dependencies:** `cbox/common` `appui`, `webroutes` (route↔URL
  codec), `strings`, `repository`,
  `contentsource`, `capabilities` (web policy), `browserstate` (localStorage favorites/playlists/history/
  session/loop searches), `history` (shared recorder + bounded log), `player.persistence`
  (`RealPlaybackSessionPersister`; store implemented in `browserstate`), the full
  `player` chain (director/generator/buffer/cache/resampler/speaker — `.real` +
  `.fake` mix), `scanner` (API only; bound to the inert `NoopScanner`),
  `settings`/`debug`/`debugInfo`, `models`,
  `ui.*`; `cbox/web/emulators` (the WASM emulators and loader); every
  `features/*` `:real` with a non-assisted VM; `sage.common.*`
  (di, logging, appinfo, freeform, list, storage, ui, images-coil); Ktor JS
  client, Coil core, kotlinx serialization/coroutines, okio (+ FakeFileSystem),
  `metrox.viewmodel`, JetBrains Compose runtime/foundation/material3/ui.
