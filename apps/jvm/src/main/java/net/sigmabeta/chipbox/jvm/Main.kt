package net.sigmabeta.chipbox.jvm

import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.common.appui.api.toShellTarget
import net.sigmabeta.chipbox.jvm.di.JvmAppInfoModule
import net.sigmabeta.chipbox.jvm.di.JvmChipboxGraph
import net.sigmabeta.chipbox.jvm.mediasession.createDesktopMediaControls
import net.sigmabeta.chipbox.telemetry.startTelemetry
import net.sigmabeta.chipbox.webroutes.ChipboxDeepLink
import net.sigmabeta.sage.appdirs.appDataDir
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.ui.perf.isPerfMeasurementEnabled
import net.sigmabeta.sage.ui.tabshell.MutableShellDeepLinkSource
import java.io.File

private const val LIBRARY_DB_NAME = "library.sqlite"

/**
 * JVM/desktop entrypoint — opens the Compose Multiplatform window. The headless `scan` /
 * `play` CLI modes that used to live alongside `gui` were removed; this is the desktop app
 * only. Scanning a library is reached through the Settings screen's folder picker.
 *
 * The first launch argument that decodes as a Chipbox link (`chipbox://game/42`, or a bare
 * `/game/42` path) opens that screen; other arguments are ignored as before.
 */
fun main(args: Array<String>) {
    val graph = buildGraph()
    // First, so that a crash while the app starts — including while decoding a launch link — is
    // kept too.
    graph.startTelemetry()
    val deepLinks = MutableShellDeepLinkSource(
        args.firstNotNullOfOrNull { ChipboxDeepLink.targetFor(it, graph.appCapabilities) }?.toShellTarget(),
    )
    // As on Android, only a development build times its composables: a slow one is logged as an error,
    // which Telemetry would count.
    isPerfMeasurementEnabled = graph.appInfo.isDebug
    installMediaControls(graph)
    installSessionPersistence(graph)
    graph.playbackHistoryRecorder.observe()
    graph.scanFailureNotifRecorder.observe()
    runDesktop(graph, deepLinks)
}

/**
 * Desktop equivalent of the Android playback service's restore/observe/teardown wiring: bring the
 * last session back (loaded but paused) on launch, keep the saved snapshot in step with playback,
 * and write a final snapshot on JVM exit so "closed while playing" still resumes next time. The
 * shutdown hook writes synchronously through [net.sigmabeta.sage.storage.common.PropertiesFileStorage] (a window-close
 * runs `exitApplication`, ending the JVM rather than returning to `main`).
 */
private fun installSessionPersistence(graph: JvmChipboxGraph) {
    val persister = graph.playbackSessionPersister
    persister.observe()
    graph.appScope.launch { persister.restore() }
    Runtime.getRuntime().addShutdownHook(Thread { persister.snapshotNow() })
}

/**
 * Bridge the OS media controls (Linux MPRIS today; no-op elsewhere) to the [JvmChipboxGraph]'s
 * [net.sigmabeta.chipbox.player.director.Director] so media keys / lock-screen-style transport
 * drive the same playback the in-app UI does. Installed before the window opens; a shutdown hook
 * releases the bus name on exit (the Compose `application {}` window-close calls `exitApplication`,
 * which ends the JVM rather than returning here).
 */
private fun installMediaControls(graph: JvmChipboxGraph) {
    val controls = createDesktopMediaControls(graph.director, graph.hatchet)
    controls.install(graph.appScope)
    Runtime.getRuntime().addShutdownHook(Thread(controls::close))
}

/**
 * Build the Metro graph for this run. The settings file, library DB, and render-cache staging
 * dir all live under a standardized per-OS application-data directory in the user's home (see
 * [appDataDir]) so a run finds the same data regardless of the working directory it's launched
 * from. Metro's `@SingleIn(AppScope::class)` makes accessors lazy enough that the window opens
 * before the DB does.
 */
internal fun buildGraph(): JvmChipboxGraph {
    val workDir = appDataDir(xdgName = "chipbox", nativeName = "Chipbox").apply { mkdirs() }
    return createGraphFactory<JvmChipboxGraph.Factory>().create(
        dbPath = File(workDir, LIBRARY_DB_NAME).absolutePath,
        workDir = workDir,
        appInfo = JvmAppInfoModule.provideAppInfo(),
        telemetryEndpoint = TelemetryEndpoint(TelemetryBuildConfig.URL, TelemetryBuildConfig.TOKEN),
    )
}
