plugins {
    alias(libs.plugins.sage.jvm)
    // Copies the apps/js web bundle into the server's static resources (see sageServerWeb below).
    alias(libs.plugins.sage.server.web)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.metro)
    application
}

sageJvm {
    // Server only: the Ktor server, which no Android module depends on.
    androidApiCheck = false
}

application {
    mainClass.set("net.sigmabeta.chipbox.server.MainKt")
    applicationName = "chipbox-server"
    // Bundled SQLite loads a native library, which Java 24 and newer warn about at every start.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

// Headless HTTP server that serves the apps/js bundle + JSON library API. Reuses the entire
// scan + DB stack apps/cli already runs (DatabaseRepository + RealScanner + LocalFileContentSource)
// — see ChipboxLibrary.kt for the hand-wired construction pattern this mirrors. No emulator
// playback on the server (that's a future WASM project for the browser), and scanning needs no
// native lib: pure Kotlin readers parse every in-scope format.

// The apps/js bundle reaches the server through sage.server.web: apps/js exposes its production and
// development bundles as variants, and this project resolves them through a project dependency, so
// it holds no reference to apps/js's tasks or build directory (isolated-projects safe). Both copies
// land in `build/generated/static/static/`, a resource root, which StaticRoutes serves at `/`.
//
// Bundle copy for `run` is opt-in. By default `:apps:server:run` skips webpack entirely: the SPA
// fallback answers 404 "Web bundle not installed", which is fine when you're running the
// webpack-dev-server separately on :8081 (RemoteRepository auto-routes API calls to :8080). Opt in
// with `-Pchipbox.server.bundleJs` to have the server host the development bundle itself; add
// `-Pchipbox.server.productionBundle` for the minified one (deployment).
//
// `installDist` / `distZip` / `distTar` always copy the production bundle (`installProductionJsBundle`):
// those are for shipping. apps/js only exists under -Psage.js=true (see settings.gradle.kts), so
// bundling the web app, including the shippable distributions, requires that flag; without it the
// bundle copies are empty.
sageServerWeb {
    runBundleProperty.set("chipbox.server.bundleJs")
    runProductionBundleProperty.set("chipbox.server.productionBundle")
}

dependencies {
    // The chipbox scan + library stack — same modules apps/cli pulls in (minus the cover-art /
    // organizer / Mordant CLI bits this server doesn't need).
    implementation(projects.cbox.common.scanner.real)
    implementation(projects.cbox.common.scanner.api)
    // RealScanner's optional `telemetry` parameter: its type must be visible to use the default.
    implementation(projects.cbox.common.telemetry.api)
    implementation(projects.cbox.common.repository.real)
    implementation(projects.cbox.common.repository.api)
    implementation(projects.cbox.common.database.real)
    implementation(projects.cbox.common.contentsource.api)
    implementation(projects.cbox.common.contentsource.file.real)
    implementation(projects.cbox.common.readers.api)
    implementation(projects.cbox.common.models.api)
    implementation(projects.cbox.common.utils.api)
    implementation(projects.cbox.common.strings.real)
    implementation(libs.sage.common.ui.strings)
    implementation(libs.sage.common.ui.stringResources)
    implementation(libs.sqlite.bundled)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.sage.common.logging)

    // Ktor server + content negotiation + plugins for status pages, CORS, partial content
    // (Range requests), call logging.
    // Env reads, loopback check, single-page bundle serving and the JSON API 404.
    implementation(libs.sage.common.server.support)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.partial.content)
    implementation(libs.ktor.server.auto.head.response)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.kotlinx.serialization.json)

    // SLF4J backend so Ktor's logging output appears on stdout.
    implementation(libs.logback.classic)

    // Metro DI — ServerChipboxGraph is the runtime DI root, same shape as JvmChipboxGraph in
    // apps/jvm. AppScope lives in sage/common/di.
    implementation(libs.sage.common.di)
    implementation(libs.sage.common.coroutines.bindings)
    // okio.FileSystem — RealScanner's path machinery uses okio (multiplatform). Same dep as
    // apps/jvm and apps/cli; pull it in directly so JvmFileSystem-style provides can return
    // FileSystem.SYSTEM if needed by anything we wire later.
    implementation(libs.okio)

    // Health/scan-state mapping + loopback-bind tests are plain JVM unit tests (no Ktor server
    // startup), same test stack as apps/jvm. Scan + RSN extraction tests run over
    // DatabaseRepository/FakeDatabase, and route tests go through Ktor's test host. kotlin-test
    // resolves to its JUnit 4 variant via the junit4 dep; there is no catalog alias for
    // ktor-server-test-host, so use the catalog's Ktor version with an explicit coordinate.
    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
    testImplementation("io.ktor:ktor-server-test-host:${libs.versions.ktor.get()}")
    testImplementation(projects.cbox.common.database.fake)
    // RecordingHatchet for the scan and RSN refusal assertions.
    testImplementation(libs.sage.testing.testSupport)
}

// The SPA shell's asset-loading contract (deep links need `<base href="/">`) is asserted against
// the real apps/js index.html, not a fixture that could drift from what ships.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty(
        "chipbox.jsIndexHtml",
        layout.projectDirectory.file("../js/src/jsMain/resources/index.html").asFile.absolutePath,
    )
}
