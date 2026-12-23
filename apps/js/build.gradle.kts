plugins {
    // The browser app module: the raw Kotlin Multiplatform plugin with one browser executable target
    // (bundle `chipbox.js`), ktlint + detekt over jsMain with the root configs, the generated
    // `WebBuildInfo` object and the bundle variants `sage.server.web` consumes in apps/server.
    alias(libs.plugins.sage.js.app)
    // The Emscripten WASM emulator builds; configured in the `sageJsEmscripten` block below.
    alias(libs.plugins.sage.js.emscripten)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.metro)
    // RemoteRepository serializes responses from the chipbox-server JSON API via kotlinx-serialization.
    // The models themselves are already @Serializable (cbox/common/models/api); this plugin just
    // pulls the codegen into apps/js so the Ktor JS client can call `body<List<Game>>()`.
    alias(libs.plugins.kotlin.serialization)
    // The Telemetry endpoint and write token, resolved at execution time into telemetry-config.js.
    id("chipbox.telemetry.config")
}

// The Telemetry endpoint and write token as `telemetry-config.js`, which sets
// `globalThis.chipboxTelemetry` (read by WebTelemetryModule) and which index.html loads before
// chipbox.js, like build-info.js. It goes into the distribution only, so the compile and webpack
// stay cacheable. `CHIPBOX_TELEMETRY_URL` / `_TOKEN` win over `-Pchipbox.telemetry.url` / `.token`;
// with neither the values are blank and the app binds SAGE's no-op reporter, so dev builds and forks
// send nothing. Release and nightly CI pass them; the task is not build-cached because it holds the token.
val writeTelemetryConfig = tasks.register<WriteTelemetryConfig>("writeTelemetryConfig") {
    format = TelemetryConfigFormat.JAVASCRIPT
    fileName = "telemetry-config.js"
    url = telemetryConfig.url()
    token = telemetryConfig.token()
    outputDirectory = layout.buildDirectory.dir("generated/telemetryConfigScript")
}
tasks.named { it == "jsBrowserDistribution" || it == "jsBrowserDevelopmentExecutableDistribution" }.configureEach {
    (this as Sync).from(writeTelemetryConfig.flatMap { it.outputDirectory })
}

// The emulator worker bundle (`chipbox-worker.js`, built by apps/js-worker) ships inside this app's
// distributions, because `sage.server.web` serves exactly one browser app's distribution. It is
// resolved as a variant of apps/js-worker (production for jsBrowserDistribution, development for the
// development distribution and the dev server), so this project holds no reference to that
// project's tasks or build directory, and it joins at the distribution Sync, after webpack, so the
// compile and webpack tasks stay cacheable. The names and attributes match the consumable
// configurations in apps/js-worker/build.gradle.kts.
val emulatorWorkerBundleUsage = objects.named<Usage>("chipbox-emulator-worker-bundle")
val emulatorWorkerBundleFlavour = Attribute.of("net.sigmabeta.chipbox.emulatorWorker.flavour", String::class.java)
val emulatorWorker = configurations.dependencyScope("emulatorWorker") {
    description = "The emulator worker project, whose bundles the distributions resolve."
}
dependencies {
    emulatorWorker(projects.apps.jsWorker)
}
val emulatorWorkerBundles = listOf("production", "development").associateWith { flavour ->
    configurations.resolvable("${flavour}EmulatorWorkerBundle") {
        description = "The $flavour emulator worker bundle, from apps/js-worker."
        extendsFrom(emulatorWorker.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, emulatorWorkerBundleUsage)
            attribute(emulatorWorkerBundleFlavour, flavour)
        }
    }
}
// Only the bundle and its source map: the worker's distribution holds nothing else worth serving.
val emulatorWorkerFiles = listOf("chipbox-worker.js", "chipbox-worker.js.map")
tasks.named { it == "jsBrowserDistribution" }.configureEach {
    (this as Sync).from(emulatorWorkerBundles.getValue("production")) { include(emulatorWorkerFiles) }
}
tasks.named { it == "jsBrowserDevelopmentExecutableDistribution" }.configureEach {
    (this as Sync).from(emulatorWorkerBundles.getValue("development")) { include(emulatorWorkerFiles) }
}
// The dev server serves the development worker bundle from its own directory, as sage.js.app does
// for build-info.js. Captures only a FileCollection and the task, so it is configuration-cache safe.
tasks.named<org.jetbrains.kotlin.gradle.targets.js.webpack.KotlinWebpack>("jsBrowserDevelopmentRun") {
    val workerBundle: FileCollection = files(emulatorWorkerBundles.getValue("development"))
    inputs.files(workerBundle).withPropertyName("emulatorWorkerBundle")
    doFirst {
        val devServer = devServerProperty.orNull
            ?: error("$name has no devServer configuration, so chipbox-worker.js would not be served.")
        devServer.static(workerBundle.singleFile.absolutePath)
    }
}

// Build identity for the browser app. The Settings/About rows read `AppInfo`, which on JS comes from
// the generated `WebBuildInfo` object (the twin of Android's BuildConfig fields). Its values aren't
// compiled in: it reads them at runtime from `build-info.js`, which SAGE generates on every build into
// the distribution and index.html loads before chipbox.js, so the compile and webpack stay cacheable
// across commits. The version comes from SAGE: the latest git tag's `<tag>.<commits>` name and standard-layout
// code (platform 3), plus branch/short commit/commit time. A checkout without `.git` (the Docker build
// context, a source tarball) passes the identity in instead: CHIPBOX_BUILD_VERSION, _VERSION_CODE,
// _BRANCH, _COMMIT, _TIME_MS, else -Pchipbox.build.version, .versionCode, .branch, .commit, .timeMs;
// without either it falls back to SAGE's 0.0.0 / 0 and unknown / unknown.
sageJsApp {
    outputFileName.set("chipbox.js")
    buildInfoPackage.set("net.sigmabeta.chipbox.js")
    overrideEnvironmentPrefix.set("CHIPBOX_BUILD")
    overridePropertyPrefix.set("chipbox.build")
}

// Sister to apps/jvm + apps/android, but browser-only. sage.kmp / sage.compose.kmp aren't applied
// because they force `jvm()` + an Android library target and `jvmSharedMain` `dependsOn` edges
// that don't belong in a single-target executable; sage.js.app applies the raw Kotlin Multiplatform
// plugin instead, and the Compose plugins above are what sage.compose.kmp adds on top of it.
//
// REQUIRES `-Psage.js=true`. The shared modules this app depends on only expose a Kotlin/JS
// variant when that property is set (see `sage.kmp.js`); the gate keeps non-web Android/JVM builds
// from configuring Kotlin/JS at all (it's incompatible with configure-on-demand). Any apps/js or
// apps/server bundle task must pass it.

// WASM emulator builds (Emscripten), wired by SAGE's `sage.js.emscripten`: per emulator
// `configure<Dir>Wasm` (emcmake cmake) and `build<Dir>Wasm` (emmake make, build-cached), then
// `checkEmsdk` and `copyEmulatorWasm`, which fans the `.js` loader + `.wasm` pairs into
// `src/jsMain/resources/wasm/` so the bundle serves them at `/wasm/<name>.{js,wasm}`. The SDK comes
// from `-Psage.js.emsdk=/path/to/emsdk`, else `$EMSDK`; a missing SDK fails those tasks when they run,
// never configuration, so `compileKotlinJs` works without it. Don't add actions (doFirst/doLast) to
// `build*Wasm`: an action from this script would put the script's class in the cache key, and every
// edit here would rebuild all nine emulators.
//
// Each emulator is one `dir|output|display` line in `wasm-emulators.txt` (shared with
// scripts/ci/verify-web-bundle.sh so the two cannot drift). The CMakeLists in `cbox/native/<dir>/`
// must have an `if(EMSCRIPTEN)` branch producing a target named `<output>`. New emulator → one entry
// there, one CMake branch, one `<Name>_Web.cpp` wrapper, one `Wasm<Name>Emulator.kt` subclass.
sageJsEmscripten {
    // isolated.rootProject (not rootProject.layout) keeps these root-relative lookups Isolated-Projects-safe.
    nativeRoot.set(isolated.rootProject.projectDirectory.dir("cbox/native"))
    // The shared psflib/psf-io sources are part of every emulator's build.
    sharedSources.from(isolated.rootProject.projectDirectory.dir("cbox/native/native-common"))
    // The pinned emsdk version: a compiler bump invalidates every cache entry.
    sdkVersionFile.set(isolated.rootProject.projectDirectory.file("docker/emsdk-version"))
    // `verifyWebBundle` (below) builds the bundle too, so requesting it must also make
    // jsProcessResources wait for copyEmulatorWasm. This extends SAGE's defaults, which cover the
    // webpack, distribution and dev server tasks.
    bundleTaskNameParts.add("verifyWebBundle")
    modulesFrom(layout.projectDirectory.file("wasm-emulators.txt"))
}

// Assert the *distribution* (not just the source resources) contains all nine loader/WASM pairs
// plus the app entry points. Runs as a normal Gradle task and mirrors
// scripts/ci/verify-web-bundle.sh, which CI/Docker invoke directly.
tasks.register("verifyWebBundle") {
    description = "Asserts the production web bundle contains index.html, chipbox.js, build-info.js, " +
        "telemetry-config.js, the emulator worker bundle chipbox-worker.js (without Skiko), and " +
        "all nine emulator loader/WASM pairs."
    group = "verification"
    dependsOn("jsBrowserDistribution")
    val distDir = layout.buildDirectory.dir("dist/js/productionExecutable")
    val emulators = sageJsEmscripten.modules.toList()
    val emulatorCount = emulators.size
    val requiredFiles = buildList {
        add("index.html")
        add("chipbox.js")
        add("build-info.js")
        add("telemetry-config.js")
        add("chipbox-worker.js")
        emulators.forEach {
            add("wasm/${it.output}.js")
            add("wasm/${it.output}.wasm")
        }
    }
    doLast {
        val dir = distDir.get().asFile
        val missing = requiredFiles.filterNot { File(dir, it).isFile }
        check(missing.isEmpty()) { "Web bundle at $dir is missing: ${missing.joinToString()}" }
        val worker = File(dir, "chipbox-worker.js")
        check(!worker.readText().contains("skiko", ignoreCase = true)) {
            "chipbox-worker.js contains Skiko; the emulator worker bundle must stay free of Compose/Skiko"
        }
        logger.lifecycle(
            "Web bundle OK: index.html + chipbox.js + build-info.js + telemetry-config.js + chipbox-worker.js + " +
                "$emulatorCount loader/WASM pairs.",
        )
    }
}

kotlin {
    sourceSets {
        named("jsMain") {
            dependencies {
                implementation(projects.cbox.common.appui.api)
                // SAGE's browser shell helpers: the window.history adapter, the Escape listener and
                // splash removal (the history bridge itself is wired in :cbox:common:appui:api).
                implementation(libs.sage.common.web.shell)
                // HttpException: the typed non-2xx error RemoteRepository throws.
                implementation(libs.sage.common.connectivity)
                implementation(projects.cbox.common.strings.real)
                implementation(projects.cbox.common.strings.api)
                implementation(libs.sage.common.ui.strings)
                implementation(libs.sage.common.ui.stringResources)

                // Library data comes from the chipbox-server JSON API via RemoteRepository (see
                // jsMain/.../repository/RemoteRepository.kt). The other fakes stay because the
                // browser still has no audio chain — no emulator C++ JNI, no filesystem, no
                // playback. Settings/Debug/DebugInfo are also fakes (no server-side persistence
                // of user settings in v1).
                implementation(projects.cbox.common.repository.api)
                implementation(projects.cbox.common.contentsource.api)
                implementation(projects.cbox.common.player.speaker.api)
                implementation(projects.cbox.common.player.speaker.fake)
                implementation(projects.cbox.common.player.generator.api)
                implementation(projects.cbox.common.player.generator.fake)
                implementation(projects.cbox.common.player.director.api)
                implementation(projects.cbox.common.player.director.fake)
                implementation(projects.cbox.common.player.director.real)
                // Favorites, playlists, playback history, and the playback session persist in
                // window.localStorage. The browserstate module provides versioned, cross-tab-live
                // Storage-backed stores (the Room/DataStore implementations are JVM/Android-only),
                // wired in WebModules.
                implementation(projects.cbox.common.playlists.api)
                implementation(projects.cbox.common.favorites.api)
                implementation(projects.cbox.common.browserstate)
                // Playback history is stored browser-locally: StoragePlaybackHistoryRepository
                // persists the bounded play log in window.localStorage, fed by the shared
                // (Room-free) RealPlaybackHistoryRecorder from history.real. The Home
                // recently-/most-played cards read straight off that log.
                implementation(projects.cbox.common.history.api)
                implementation(projects.cbox.common.history.real)
                // Session restore/re-save uses the shared RealPlaybackSessionPersister over the
                // browserstate versioned store (localStorage). observe() saves on pause, STOPPED
                // clears, and JsMain flushes snapshotNow() on pagehide/visibilitychange.
                implementation(projects.cbox.common.player.persistence.api)
                implementation(projects.cbox.common.player.persistence.real)
                implementation(projects.cbox.common.player.emulators.api)
                // The WASM emulators and their module loader, shared with the emulator worker.
                implementation(projects.cbox.web.emulators)
                implementation(projects.cbox.common.player.buffer.api)
                implementation(projects.cbox.common.player.buffer.real)
                implementation(projects.cbox.common.player.generator.real)
                implementation(projects.cbox.common.player.cache.api)
                implementation(projects.cbox.common.player.cache.real)
                implementation(projects.cbox.common.player.common.api)
                implementation(projects.cbox.common.player.resampler.api)
                implementation(projects.cbox.common.player.resampler.real)
                implementation(projects.cbox.common.settings.api)
                implementation(projects.cbox.common.settings.real)
                implementation(libs.sage.common.settings.general)
                implementation(projects.cbox.common.notif.api)
                implementation(projects.cbox.common.notif.real)
                implementation(projects.cbox.common.crash.api)
                implementation(projects.cbox.common.debug.api)
                implementation(projects.cbox.common.debug.real)
                implementation(libs.sage.common.debug)
                // sage's `Storage` interface — SAGE's `LocalStorageStorage` implements it for the
                // browser so the commonMain `RealChipboxSettingsManager` / `RealDebugSettingsManager`
                // drop in unchanged. Persistence is `window.localStorage`.
                implementation(libs.sage.common.storage.common)
                implementation(projects.cbox.common.debugInfo.api)
                implementation(projects.cbox.common.debugInfo.real)
                implementation(projects.cbox.common.scanner.api)
                implementation(projects.cbox.common.models.api)

                // VM supertypes — kept explicit so Kotlin/JS doesn't warn "Cannot access ...
                // supertype". The compiler still works without these (they're transitive), but
                // declaring direct deps for every type WebGraph constructs keeps incremental
                // builds clean.
                implementation(projects.cbox.common.ui.list.api)
                implementation(projects.cbox.common.ui.components.api)
                implementation(projects.cbox.common.ui.freeform.api)
                implementation(projects.cbox.common.appcomm.api)
                implementation(projects.cbox.common.capabilities.api)
                implementation(libs.sage.common.freeform)
                implementation(libs.sage.common.list)

                // Every feature :real module that has a non-assisted VM SAGE's Metro ViewModel factory
                // can construct directly. Detail screens (game/artist/games-for-platform) and the
                // folder picker use @Assisted constructors — those would need ViewModelAssistedFactory
                // wiring; clicking into them on JS will currently throw "Unknown model class".
                implementation(projects.cbox.common.playerStatus.api)
                implementation(projects.features.home.real)
                implementation(projects.features.library.real)
                implementation(projects.features.search.real)
                implementation(projects.features.settings.real)
                implementation(projects.features.manageLibrary.real)
                implementation(projects.features.rescanStatus.real)
                implementation(projects.features.nowPlaying.real)
                implementation(projects.features.browseAllTracks.real)
                implementation(projects.features.browseByArtist.real)
                implementation(projects.features.browseByGame.real)
                implementation(projects.features.browseByPlatform.real)
                implementation(projects.features.playbackStatus.real)

                implementation(libs.sage.common.di)
                implementation(libs.sage.common.viewmodel.factory)
                implementation(libs.sage.common.coroutines.bindings)
                implementation(libs.sage.common.analytics)
                // Telemetry: the shared bindings plus WebTelemetryModule's reporter (Ktor JS engine).
                implementation(projects.cbox.common.telemetry.api)
                implementation(projects.cbox.common.telemetry.real)
                implementation(libs.sage.common.logging)
                implementation(libs.sage.common.appinfo)
                implementation(libs.sage.common.ui.perfCompose)
                implementation(libs.metrox.viewmodel)
                implementation(libs.metrox.viewmodel.compose)

                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                // FolderPicker's OkioFolderLister injects okio.FileSystem; the browser doesn't have
                // a real filesystem, so a FakeFileSystem keeps the graph closed. The JS folder
                // picker Route is a stub anyway.
                implementation(libs.okio)
                implementation(libs.okio.fakefilesystem)
                // okio's JS bundle calls `require('os').tmpdir()` from `Path.SYSTEM_TEMPORARY_DIRECTORY`'s
                // static initializer (runs at FileSystem class-load, which happens during
                // FakeFileSystem construction). `os-browserify` is the canonical empty-ish stub
                // — provides tmpdir/homedir/platform/EOL with browser-safe defaults. Wired into
                // the webpack `resolve.fallback.os` in `webpack.config.d/okio-node-polyfills.js`.
                npm("os-browserify", "0.3.0")

                // Ktor JS HTTP client + JSON content negotiation — RemoteRepository fans every
                // Repository call out to GET/POST/DELETE against chipbox-server. The same client
                // engine backs Coil's network image fetcher below.
                implementation(libs.ktor.client.core)
                implementation(libs.ktor.client.js)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)

                // Coil's Ktor3-backed network image fetcher. The default Coil ImageLoader on JS
                // has no fetcher for http(s) URLs, so without this every photo request errors.
                // Configured in `WebImageLoader.kt` together with a Mapper that rewrites the
                // server-side local file paths the scanner stored into `/api/files/by-path`.
                // The `coil` meta artifact carries `SingletonImageLoader` which `JsMain.kt`
                // installs the configured loader into. SAGE's `images-coil` supplies the
                // `HatchetCoilLogger` we route Coil's diagnostics through so image-load failures
                // land in the same console stream as the rest of the app's logging.
                implementation(libs.coil.kt.core)
                implementation(libs.coil.kt.meta)
                implementation(libs.coil.kt.ktor3)
                implementation(libs.sage.common.images.coil)
                // GridImageSize bucket enum — the WebImageLoader Mapper appends ?size=<bucket>
                // to image URLs so the server can serve a pre-resized thumbnail rather than
                // the full-res cover.
                implementation(libs.sage.common.ui.components)

                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.material3)
                implementation(libs.jetbrains.compose.ui)

                implementation(libs.androidx.lifecycle.viewmodel)
            }
        }
    }
}
