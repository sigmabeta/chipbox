import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin

// The emulator worker: a Kotlin/JS browser executable, bundled by webpack to `chipbox-worker.js`,
// that runs the Emscripten emulator cores in a dedicated Web Worker. It has its own bundle because
// the app's `chipbox.js` carries Skiko, which writes to `window` at load and so cannot start in a
// worker: nothing on this module's graph may bring Compose, Skiko, Coil, Ktor or Metro.
//
// It is not a second `sage.js.app`: that plugin requires an index.html loading build-info.js, and
// `sage.server.web` serves exactly one browser app's distribution. The worker bundle reaches the
// server inside apps/js's distributions instead: this module exposes its production and development
// distributions as consumable variants (below), and apps/js resolves them and adds the file to its
// own distribution and dev server.
//
// Raw Kotlin Multiplatform plugin, included only under -Psage.js=true (see settings.gradle.kts);
// the plugins are applied by id because the root build script already has them on its classpath.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jlleitschuh.gradle.ktlint")
    id("dev.detekt")
}

// What SAGE's JS conventions do for their modules (see cbox/web/emulators/build.gradle.kts).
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
        browser {
            commonWebpackConfig {
                outputFileName = "chipbox-worker.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        named("jsMain") {
            dependencies {
                // The WASM emulators, their loader and the worker message protocol.
                implementation(projects.cbox.web.emulators)
                implementation(projects.cbox.common.player.emulators.api)
                // Each render-probe stages its track in an in-memory filesystem, as the app does.
                implementation(libs.okio)
                implementation(libs.okio.fakefilesystem)
                // okio's bundle requires Node's `os` at class load; webpack.config.d points it here,
                // as apps/js does.
                npm("os-browserify", "0.3.0")
                implementation(chipbox.kotlinx.browser)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
    }
}

// The worker bundle as two consumable variants, one per Kotlin/JS distribution, for apps/js to
// resolve through a project dependency. Its own Usage keeps them from ever matching a library
// variant, and the flavour attribute picks production or development. apps/js declares the same two
// names, so a rename here must be made there too.
val workerBundleUsage = objects.named<Usage>("chipbox-emulator-worker-bundle")
val workerBundleFlavour = Attribute.of("net.sigmabeta.chipbox.emulatorWorker.flavour", String::class.java)
mapOf(
    "production" to ("jsBrowserDistribution" to "dist/js/productionExecutable"),
    "development" to ("jsBrowserDevelopmentExecutableDistribution" to "dist/js/developmentExecutable"),
).forEach { (flavour, distribution) ->
    val (task, directory) = distribution
    configurations.consumable("${flavour}EmulatorWorkerBundleElements") {
        description = "The $flavour emulator worker bundle."
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, workerBundleUsage)
            attribute(workerBundleFlavour, flavour)
        }
        outgoing.artifact(layout.buildDirectory.dir(directory)) {
            type = "directory"
            builtBy(task)
        }
    }
}
