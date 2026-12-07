plugins {
    // The browser app module: the raw Kotlin Multiplatform plugin with one browser executable target
    // (bundle `chipbox.js`), ktlint + detekt over jsMain with the root configs, the generated
    // `WebBuildInfo` object and the bundle variants `sage.server.web` consumes in apps/server.
    alias(libs.plugins.sage.js.app)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.metro)
    // RemoteRepository serializes responses from the chipbox-server JSON API via kotlinx-serialization.
    // The models themselves are already @Serializable (cbox/common/models/api); this plugin just
    // pulls the codegen into apps/js so the Ktor JS client can call `body<List<Game>>()`.
    alias(libs.plugins.kotlin.serialization)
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

// ---------------------------------------------------------------------------------------------
// WASM emulator builds (Emscripten). Each chiptune emulator's `cbox/native/<name>` directory
// has a CMakeLists with an EMSCRIPTEN branch that emits a `.js` loader + `.wasm` blob via
// emcmake/emmake. Output lands in `build/wasm/<name>/`; the `copyEmulatorWasm` task fans it into
// `src/jsMain/resources/wasm/` so the webpack bundle ships them at `/wasm/<name>.wasm` runtime.
//
// emsdk discovery: explicit `-Psage.js.emsdk=/path/to/emsdk` first, then `$EMSDK` env var.
// Tasks fail at execution (not configuration) if neither is present, so running unrelated tasks
// (`compileKotlinJs` etc.) on a dev box without emsdk still works. Every WASM-dependent task also
// depends on `checkEmsdk`, so a bundle build fails up front instead of quietly copying nothing.
//
// The validation is inlined into each `doFirst` (rather than calling a script-level helper) because
// a helper reference captures the Kotlin build script object, which the configuration cache refuses
// to serialize.
val emsdkDir: Provider<String> = providers.gradleProperty("sage.js.emsdk")
    .orElse(providers.environmentVariable("EMSDK"))
val emsdkMissingMessage =
    "Emscripten SDK not found. The web bundle needs the WASM emulators: install emsdk and set " +
        "\$EMSDK, or pass -Psage.js.emsdk=/path/to/emsdk. (Unrelated Kotlin/JS compile tasks still " +
        "work without it.)"

val wasmResourcesDirPath: String =
    layout.projectDirectory.dir("src/jsMain/resources/wasm").asFile.absolutePath
// isolated.rootProject (not rootProject.layout) keeps this root-relative lookup Isolated-Projects-safe.
val nativeRootDir: String = isolated.rootProject.projectDirectory.dir("cbox/native").asFile.absolutePath
val wasmBuildRootDir: String = layout.buildDirectory.dir("wasm").get().asFile.absolutePath

// Each emulator that ships a WASM build is one line in `wasm-emulators.txt` (shared with the
// bundle-verification script so the two cannot drift). The CMakeLists in `cbox/native/<dir>/` must
// have an `if(EMSCRIPTEN)` branch that produces a target named `chipbox_<output>` (Emscripten
// emits `.js` + `.wasm` for executable targets). The Kotlin side loads each via a
// `<Capitalized>Wasm.kt` module-loader file. New emulator → one entry there, one CMake branch, one
// `<Name>_Web.cpp` wrapper, one `Wasm<Name>Emulator.kt` subclass.
data class WasmEmulator(val dir: String, val output: String, val displayName: String)
val wasmEmulators: List<WasmEmulator> = providers
    .fileContents(layout.projectDirectory.file("wasm-emulators.txt"))
    .asText.get()
    .lineSequence()
    .map(String::trim)
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .map { line ->
        val fields = line.split('|').map(String::trim)
        check(fields.size == 3) { "wasm-emulators.txt: expected dir|output|display, got '$line'" }
        WasmEmulator(fields[0], fields[1], fields[2])
    }
    .toList()
check(wasmEmulators.isNotEmpty()) { "wasm-emulators.txt listed no emulators." }

val checkEmsdk = tasks.register("checkEmsdk") {
    description = "Fails fast (at execution) when the Emscripten SDK needed for the WASM emulators " +
        "is missing. The web bundle cannot be assembled without it."
    group = "wasm"
    val capturedEmsdk = emsdkDir
    val missingMessage = emsdkMissingMessage
    doFirst {
        val emsdk = capturedEmsdk.orNull ?: error(missingMessage)
        require(File(emsdk, "emsdk_env.sh").isFile) {
            "EMSDK=$emsdk does not look like an emsdk checkout (no emsdk_env.sh)."
        }
        require(File(emsdk, "upstream/emscripten/emcc").isFile) {
            "emsdk at $emsdk has no activated compiler (upstream/emscripten/emcc); run " +
                "`./emsdk install <version> && ./emsdk activate <version>`."
        }
    }
}

// Shell-command fragments computed at configuration time so Gradle captures them as task
// inputs (the `commandLine` is part of the fingerprint). When emsdkDir is absent the snippets
// reference a sentinel — the task still registers and fails at execution (doFirst) instead of
// configuration, keeping non-WASM tasks (`compileKotlinJs`) usable without emsdk installed.
val emsdkAbs: String? = emsdkDir.orNull
val emsdkEnvScript: String = if (emsdkAbs != null) "$emsdkAbs/emsdk_env.sh" else "emsdk-not-found/emsdk_env.sh"
// build*Wasm runs from the project directory with a relative build dir, and reads the SDK from $EMSDK
// in its environment (not a task input), so its cache key holds no absolute path: CI runners, a
// developer's machine and the Docker build all share entries. docker/emsdk-version pins the compiler.
val emsdkForEnv: String = emsdkAbs ?: "emsdk-not-found"
val wasmBuildRootRel: String = File(wasmBuildRootDir).relativeTo(projectDir).invariantSeparatorsPath
val emsdkVersionFile: File = isolated.rootProject.projectDirectory.file("docker/emsdk-version").asFile

val buildTaskNames = wasmEmulators.map { emu ->
    val cap = emu.dir.replaceFirstChar { it.uppercaseChar() }
    val srcDir = "$nativeRootDir/${emu.dir}"
    val buildDir = "$wasmBuildRootDir/${emu.dir}"

    val configureTask = tasks.register<Exec>("configure${cap}Wasm") {
        description = "Configures the Emscripten WASM build for ${emu.displayName}. Needs " +
            "\$EMSDK or -Psage.js.emsdk."
        group = "wasm"
        dependsOn(checkEmsdk)
        inputs.file(File(srcDir, "CMakeLists.txt"))
        // Shared psflib/psf-io sources + their CMakeLists are part of this emulator's build.
        inputs.file(File("$nativeRootDir/native-common", "CMakeLists.txt"))
        // Pinned emsdk version — a compiler version bump must invalidate every cache entry.
        inputs.file(emsdkVersionFile).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.file(File(buildDir, "CMakeCache.txt"))

        commandLine(
            "bash", "-c",
            "source '$emsdkEnvScript' >/dev/null 2>&1 && " +
                "emcmake cmake -B '$buildDir' -S '$srcDir' -DCMAKE_BUILD_TYPE=Release",
        )

        val capturedEmsdk = emsdkDir
        val missingMessage = emsdkMissingMessage
        doFirst {
            val emsdk = capturedEmsdk.orNull ?: error(missingMessage)
            require(File(emsdk, "emsdk_env.sh").isFile) {
                "EMSDK=$emsdk does not look like an emsdk checkout (no emsdk_env.sh)."
            }
            require(File(emsdk, "upstream/emscripten/emcc").isFile) {
                "emsdk at $emsdk has no activated compiler (upstream/emscripten/emcc); run " +
                    "`./emsdk install <version> && ./emsdk activate <version>`."
            }
            File(buildDir).mkdirs()
        }
    }

    val buildTask = tasks.register<Exec>("build${cap}Wasm") {
        description = "Builds ${emu.output}.wasm + ${emu.output}.js via Emscripten."
        group = "wasm"
        dependsOn(configureTask)
        // Source-tree inputs that should trigger a rebuild. The entire native dir minus the
        // build dir would be most robust, but per-emulator we only need to retrigger when the
        // C/C++ sources or the Web wrapper change — Gradle's `inputs.dir` recurses anyway.
        inputs.dir(srcDir).withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.dir("$nativeRootDir/native-common").withPathSensitivity(PathSensitivity.RELATIVE)
        // Pinned emsdk version — same rationale as configure.
        inputs.file(emsdkVersionFile).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.file(File(buildDir, "${emu.output}.wasm"))
        outputs.file(File(buildDir, "${emu.output}.js"))
        // Exec tasks are never cached unless opted in. The .wasm/.js pair is all the bundle needs,
        // so a hit skips the whole emcc compile. The key holds no absolute path (see emsdkForEnv),
        // so every machine shares entries. configure*Wasm stays uncached: its declared
        // output is only CMakeCache.txt, and restoring that without the generated Makefiles would
        // break `emmake make`.
        outputs.cacheIf("the .wasm/.js depend only on the declared inputs") { true }

        commandLine(
            "bash", "-c",
            "source \"\$EMSDK/emsdk_env.sh\" >/dev/null 2>&1 && " +
                "emmake make -C '$wasmBuildRootRel/${emu.dir}' -j",
        )
        workingDir(projectDir)
        environment("EMSDK", emsdkForEnv)

        val capturedEmsdk = emsdkDir
        val missingMessage = emsdkMissingMessage
        doFirst {
            val emsdk = capturedEmsdk.orNull ?: error(missingMessage)
            require(File(emsdk, "emsdk_env.sh").isFile) {
                "EMSDK=$emsdk does not look like an emsdk checkout (no emsdk_env.sh)."
            }
            require(File(emsdk, "upstream/emscripten/emcc").isFile) {
                "emsdk at $emsdk has no activated compiler (upstream/emscripten/emcc); run " +
                    "`./emsdk install <version> && ./emsdk activate <version>`."
            }
        }
    }

    buildTask.name
}

val copyEmulatorWasm = tasks.register<Copy>("copyEmulatorWasm") {
    description = "Copies every built emulator WASM blob into apps/js resources so webpack " +
        "bundles them with the JS app (served at /wasm/<name>.{js,wasm} runtime)."
    group = "wasm"
    dependsOn(checkEmsdk)
    dependsOn(buildTaskNames)
    wasmEmulators.forEach { emu ->
        from("$wasmBuildRootDir/${emu.dir}") {
            include("${emu.output}.js", "${emu.output}.wasm")
        }
    }
    into(wasmResourcesDirPath)
    // A Copy that copied nothing would otherwise succeed silently. This is the last line of
    // defence behind `checkEmsdk`: the bundle must receive all nine loader/WASM pairs.
    val expectedFiles = wasmEmulators.flatMap { emu ->
        listOf("${emu.output}.js", "${emu.output}.wasm")
    }
    val targetDir = wasmResourcesDirPath
    doLast {
        val missing = expectedFiles.filterNot { File(targetDir, it).isFile }
        check(missing.isEmpty()) {
            "Emulator WASM copy incomplete in $targetDir; missing: ${missing.joinToString()}"
        }
    }
}

// Matching (not named) because the Kotlin/JS plugin registers these tasks after this script is
// evaluated. Order: jsProcessResources → copyEmulatorWasm → the executable sync / webpack tasks.
// The webpack tasks own the bundle, so they depend on the copy. The executable sync tasks consume
// the same processed-resource tree but are ALSO in the plain compile graph
// (`compileProductionExecutableKotlinJs` depends on the sync), so they only `mustRunAfter` the
// copy: that orders them when a bundle is being built without pulling the WASM/emsdk toolchain
// into a plain compile.
tasks.matching {
    it.name == "jsBrowserProductionWebpack" || it.name == "jsBrowserDevelopmentWebpack"
}.configureEach {
    dependsOn(copyEmulatorWasm)
}
tasks.matching {
    it.name == "jsProductionExecutableCompileSync" || it.name == "jsDevelopmentExecutableCompileSync"
}.configureEach {
    mustRunAfter(copyEmulatorWasm)
}

// `jsProcessResources` reads `src/jsMain/resources`, which `copyEmulatorWasm` has just written.
// Gradle's implicit-dependency validation rejects a task that reads another task's output unless
// the dependency is declared; a warm local/CI cache can hide this, but a clean image build fails.
// Declare it only when a bundle/verify task is in the graph, so a plain `compileKotlinJs` still
// does not pull the emsdk toolchain in.
val bundleRequested = gradle.startParameter.taskNames.any { requested ->
    requested.contains("verifyWebBundle") ||
        requested.contains("Webpack") ||
        requested.contains("Distribution")
}
if (bundleRequested) {
    tasks.matching { it.name == "jsProcessResources" }.configureEach {
        dependsOn(copyEmulatorWasm)
    }
}

// Assert the *distribution* (not just the source resources) contains all nine loader/WASM pairs
// plus the app entry points. Runs as a normal Gradle task and mirrors
// scripts/ci/verify-web-bundle.sh, which CI/Docker invoke directly.
tasks.register("verifyWebBundle") {
    description = "Asserts the production web bundle contains index.html, chipbox.js, build-info.js, and all " +
        "nine emulator loader/WASM pairs."
    group = "verification"
    dependsOn("jsBrowserDistribution")
    val distDir = layout.buildDirectory.dir("dist/js/productionExecutable")
    val emulatorCount = wasmEmulators.size
    val requiredFiles = buildList {
        add("index.html")
        add("chipbox.js")
        add("build-info.js")
        wasmEmulators.forEach {
            add("wasm/${it.output}.js")
            add("wasm/${it.output}.wasm")
        }
    }
    doLast {
        val dir = distDir.get().asFile
        val missing = requiredFiles.filterNot { File(dir, it).isFile }
        check(missing.isEmpty()) { "Web bundle at $dir is missing: ${missing.joinToString()}" }
        logger.lifecycle("Web bundle OK: index.html + chipbox.js + build-info.js + $emulatorCount loader/WASM pairs.")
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
                implementation(projects.cbox.common.notif.api)
                implementation(projects.cbox.common.notif.real)
                implementation(projects.cbox.common.crash.api)
                implementation(projects.cbox.common.debug.api)
                implementation(projects.cbox.common.debug.real)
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
