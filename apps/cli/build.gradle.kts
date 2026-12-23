plugins {
    alias(libs.plugins.sage.jvm)
    application
}

sageJvm {
    // Desktop only: the command-line player, which no Android module depends on.
    androidApiCheck = false
}

application {
    mainClass.set("net.sigmabeta.chipbox.cli.MainKt")
    applicationName = "chipbox-cli"
    // Mordant (through JNA) and bundled SQLite load native libraries, which Java 24 and newer warn
    // about, above the menu.
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

// Mordant's interactive folder picker enters raw terminal mode, which needs a real TTY on stdin.
// `gradlew run` forks a JVM whose stdin is detached by default; wiring System.in through lets the
// picker work when Gradle is invoked from a terminal (use `--console=plain`). The reliable way to
// drive the TUI, though, is the installed distribution:
//   ./gradlew :apps:cli:installDist  →  apps/cli/build/install/chipbox-cli/bin/chipbox-cli
tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

// Excluding the Compose UI/skiko groups (see the runtimeClasspath block below) shifts version
// resolution so org.jetbrains.compose.runtime and androidx.compose.runtime can both land on
// runtime-desktop at the same version — two artifacts, one jar filename. The dist Copy then
// sees a duplicate entry and fails. They're the same bytes for our purposes (we don't render
// Compose), so collapse duplicates rather than fail.
listOf("installDist", "distZip", "distTar").forEach { taskName ->
    tasks.named<AbstractCopyTask>(taskName) {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
}

// The CLI is a headless Mordant app — it never renders Compose. But many cbox modules it depends on
// (strings.api/real and, transitively, models.api -> scanner/repository/...) declare Compose UI
// dependencies via the sage.compose.kmp convention plugin, so foundation + material3 + compose-ui
// drag the whole desktop Compose runtime AND skiko (~13 MB native blob) onto the CLI's runtime
// classpath. None of it is reachable from the CLI's code paths: string values are read straight from
// the packaged .cvr files (see CliStringLoader), never through Compose Resources' getString(), which
// is the only thing that would touch skiko. Excluding these Compose groups at the configuration level
// keeps the slimming in one place instead of repeating per-dependency excludes across the many
// modules that transitively pull them in.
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
    // SAGE's shared TUI module re-exports Mordant (api) and supplies the terminal string vocabulary,
    // picker, and list/page state the CLI menus use.
    implementation(libs.sage.common.tui)

    // The real Chipbox scan + library stack — the same modules apps/jvm wires through Metro,
    // assembled by hand in ChipboxLibrary (the CLI needs only this slice, not the desktop graph).
    // RealScanner reconciles scanned folders into a bundled-SQLite Room DB via DatabaseRepository;
    // the CLI then queries that repository to browse games / artists / platforms / tracks.
    implementation(projects.cbox.common.scanner.real)
    implementation(projects.cbox.common.repository.real)
    implementation(projects.cbox.common.database.real)
    implementation(projects.cbox.common.scanner.api)
    // RealScanner's optional `telemetry` parameter: its type must be visible to use the default.
    implementation(projects.cbox.common.telemetry.api)
    implementation(projects.cbox.common.repository.api)
    implementation(projects.cbox.common.contentsource.api)
    // LocalFileContentSource (JVM file walker) now lives in the shared contentsource:file:real
    // module's jvmMain alongside the Android SAF impl in androidMain.
    implementation(projects.cbox.common.contentsource.file.real)
    implementation(projects.cbox.common.readers.api)
    implementation(projects.cbox.common.models.api)
    // appDataDir() — resolves the standardized per-OS data directory under the user's home.
    implementation(libs.sage.common.app.dirs)
    // Platform/section display names: MapStringProvider + CliStringLoader read the packaged .cvr
    // string table directly (no Compose getString/skiko); StringProvider is the interface the menus
    // consume. strings.real exposes strings.api (ChipboxStringId / Platform.stringId) via api().
    implementation(projects.cbox.common.strings.real)
    implementation(libs.sage.common.ui.strings)
    implementation(libs.sqlite.bundled)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.sage.common.coroutines)
    // "Get cover art" + "Organize library": the IGDB cover-art subsystem and the on-disk library
    // organizer now live in shared modules (cbox/common/coverart, cbox/common/organizer) so the
    // Android / JVM apps can reuse them too; the CLI just drives them from its Mordant menus.
    implementation(projects.cbox.common.coverart.api)
    implementation(projects.cbox.common.coverart.real)
    implementation(projects.cbox.common.organizer.api)
    implementation(projects.cbox.common.organizer.real)
    // GetCoverArt / OverrideCoverArt construct the Ktor HttpClient (OkHttp engine) they hand to
    // SAGE's shared IGDB client and the cover-art fetcher, and read/write cover-art.cfg through
    // SAGE's IgdbCredentialsFile; okio Paths + FileSystem.SYSTEM feed the (now multiplatform)
    // cover-art and organizer modules, whose file I/O is okio rather than java.io.
    implementation(libs.sage.common.igdb)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.okio)
    // BluntHatchet — the no-op Hatchet logger the scanner/repository/readers need to construct.
    implementation(libs.sage.common.logging)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}
