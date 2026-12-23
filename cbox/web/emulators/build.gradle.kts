import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin

// The browser's WASM emulators, their module loader, the emulator worker's message protocol and
// both ends of a worker render (the page's WorkerRenderLauncher, the worker's WorkerRenders): a
// Kotlin/JS-only library shared by the app (apps/js) and the emulator worker (apps/js-worker).
//
// It is on the raw Kotlin Multiplatform plugin, not sage.kmp + sage.kmp.js: those add JVM and
// Android targets this browser-only code has no use for, and the code itself needs the browser
// (Emscripten modules, typed arrays, `importScripts`). Like apps/js, the module exists only under
// -Psage.js=true (see settings.gradle.kts), so ordinary Android/JVM builds never configure it.
// The plugins are applied by id: the root build script already has them on its classpath.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jlleitschuh.gradle.ktlint")
    id("dev.detekt")
}

// What SAGE's JS conventions do for their modules, which this module has to do itself: the system
// Node instead of a download (a download adds project repositories, which settings forbid), the
// catalog's ktlint engine, detekt with the root config over jsMain, and warnings as errors.
plugins.withType<NodeJsPlugin> {
    extensions.getByType<NodeJsEnvSpec>().download.set(false)
}
ktlint {
    version.set(libs.versions.ktlintTool)
}
detekt {
    config.setFrom(isolated.rootProject.projectDirectory.file("detekt-config.yml"))
    source.setFrom(files("src/jsMain/kotlin"))
}

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(providers.gradleProperty("warningsAsErrors").map { it.toBoolean() }.orElse(false))
    }
    js {
        // The code runs in the browser; its tests (the worker protocol, pure typed-array code) run
        // under Node, as the other JS test suites do, so they need no browser test runner.
        browser {
            testTask { enabled = false }
        }
        nodejs {
            testTask {
                // Mocha's 2 s default kills the multi-track worker parity render, which allows
                // itself 5 minutes (TEST_TIMEOUT) and can take longer on a busy CI runner.
                useMocha {
                    timeout = "5 minutes"
                }
            }
        }
    }

    sourceSets {
        named("jsMain") {
            dependencies {
                // The Emulator contract and WasmLoadFailure; api-exports models, player-common,
                // coroutines and SAGE logging.
                api(projects.cbox.common.player.emulators.api)
                // The page's end of a worker render is a LiveRenderLauncher / CommittedRender for
                // the PCM cache writer.
                api(projects.cbox.common.player.cache.real)
                // Staged tracks are read through okio (a FakeFileSystem in the browser).
                api(libs.okio)
                // DOM and typed-array externals (org.w3c.dom, org.khronos.webgl). No runtime code.
                api(chipbox.kotlinx.browser)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
        named("jsTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
                // The worker-vs-in-process parity test drives the real RealPcmTrackSourceFactory.
                implementation(projects.cbox.common.contentsource.api)
                // The scripted segments, emulator, track and key shared by the parity tests.
                implementation(projects.cbox.common.player.cache.fake)
            }
        }
    }
}
