import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.process.CommandLineArgumentProvider

plugins {
    alias(libs.plugins.sage.jvm)
}

sageJvm {
    // Host benchmark tool: runs on the desktop JVM; no Android module depends on it.
    androidApiCheck = false
}

// The host audio axis drives the emulator cores directly, so it needs the same host-built `.so`
// files on java.library.path that `:testing:abrender` uses. Reuse apps/jvm's host-CMake output via its
// consumable configuration rather than reading its layout (forbidden under Isolated Projects);
// resolving it pulls `chipboxHostNativeLibs` as a task dependency through `builtBy`.
val jvmNativeLibsDeps: Configuration = configurations.dependencyScope("jvmNativeLibsDeps").get()
val jvmNativeLibs: Configuration = configurations.resolvable("jvmNativeLibs") {
    extendsFrom(jvmNativeLibsDeps)
}.get()
dependencies {
    add(jvmNativeLibsDeps.name, project(path = ":apps:jvm", configuration = "hostNativeLibsElements"))
}
class NativeLibraryPathArgument(
    @get:InputFiles @get:PathSensitive(PathSensitivity.ABSOLUTE) val nativeDir: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments() = listOf("-Djava.library.path=${nativeDir.singleFile.absolutePath}")
}

// host-bench is a measurement harness, not a shipped app: an explicit JavaExec rather than the
// `application` plugin (no distribution, no start scripts). The host axes drive the emulator cores
// directly, so they need the same host-built `.so`s on java.library.path.
tasks.register<JavaExec>("run") {
    group = "application"
    description = "Run the host-bench CLI (audio/cache/snapshot/reader-parity)."
    mainClass.set("net.sigmabeta.chipbox.hostbench.MainKt")
    classpath = sourceSets["main"].runtimeClasspath
    standardInput = System.`in`
    jvmArgumentProviders.add(NativeLibraryPathArgument(jvmNativeLibs))
}

// Same Compose/skiko exclusions as :testing:abrender — the emulator/repository graph drags the desktop
// Compose runtime onto the runtime classpath, and its duplicate skiko artifacts otherwise break the
// staged-runtime Copy.
configurations.runtimeClasspath {
    exclude(group = "org.jetbrains.compose.foundation")
    exclude(group = "org.jetbrains.compose.material")
    exclude(group = "org.jetbrains.compose.material3")
    exclude(group = "org.jetbrains.compose.ui")
    exclude(group = "org.jetbrains.compose.animation")
    exclude(group = "org.jetbrains.compose.components", module = "components-resources")
    exclude(group = "org.jetbrains.skiko")
}

dependencies {
    implementation(projects.testing.benchResults)
    // The raw-emulator-core render path (EmulatorBank) and corpus walker reused unchanged.
    implementation(projects.testing.abrenderCore)

    // `cache` drives the production PCM cache factory over every host backend (abrender-core's
    // `hostEmulators()`, each behind a counting decorator) and the shared Track/chain-file model —
    // not the raw emulator loop.
    implementation(projects.cbox.common.player.cache.real)
    implementation(projects.cbox.common.player.common.api)
    implementation(projects.cbox.common.player.emulators.api)
    implementation(projects.cbox.common.models.api)

    // `snapshot` runs the real host scanner over a corpus — the same scan stack the headless CLI
    // (apps/cli) assembles by hand: RealScanner, the pure-Kotlin readers, and an okio file walker.
    // The scan's raw output is captured by a write-only Repository in the command itself (no
    // database), so no repository implementation module is needed.
    implementation(projects.cbox.common.scanner.real)
    implementation(projects.cbox.common.scanner.api)
    implementation(projects.cbox.common.repository.api)
    implementation(projects.cbox.common.contentsource.api)
    implementation(projects.cbox.common.contentsource.file.real)
    implementation(projects.cbox.common.readers.api)
    implementation(projects.cbox.common.models.api)
    // RealScanner's optional `telemetry` parameter: its type must be visible to use the default.
    implementation(projects.cbox.common.telemetry.api)
    implementation(libs.sage.common.logging)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.sage.common.coroutines)
    implementation(libs.okio)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
    // Scriptable PcmTrackSource for the uncached silence-rule test.
    testImplementation(projects.cbox.common.player.cache.fake)
    // The round-trip test imports a generated snapshot into the production DatabaseRepository over
    // the in-memory DAO fakes, then compares it to scanning the same corpus directly.
    testImplementation(projects.cbox.common.repository.real)
    testImplementation(projects.cbox.common.database.fake)
}

// The device wrappers in scripts/benchmark/ (corpus staging on top of SAGE's device-common.sh) are
// plain bash, tested against stub adb and gradlew commands: no phone, no build. Needs bash and jq.
val benchmarkScriptTest = tasks.register<Exec>("benchmarkScriptTest") {
    group = "verification"
    description = "Run the device benchmark wrappers' tests against stub adb and gradlew."
    val scripts = isolated.rootProject.projectDirectory.dir("scripts")
    inputs.dir(scripts.dir("benchmark")).withPropertyName("wrappers").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(scripts.file("tests/benchmark-scripts-test.sh")).withPropertyName("test")
    // SAGE's device engine (and the stub adb/gradlew its own tests use) that the wrappers source.
    inputs.dir(isolated.rootProject.projectDirectory.dir("sage/testing/perfbench/scripts"))
        .withPropertyName("engine").withPathSensitivity(PathSensitivity.RELATIVE)
    val stamp = layout.buildDirectory.file("benchmark-script-test/passed")
    outputs.file(stamp)
    workingDir = isolated.rootProject.projectDirectory.asFile
    commandLine("/bin/bash", "scripts/tests/benchmark-scripts-test.sh")
    doLast { stamp.get().asFile.apply { parentFile.mkdirs() }.writeText("ok\n") }
}

tasks.named("check") { dependsOn(benchmarkScriptTest) }
