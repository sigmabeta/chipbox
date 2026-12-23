package net.sigmabeta.chipbox

import android.app.Application
import android.content.Context
import dev.zacsweers.metro.createGraphFactory
import net.sigmabeta.chipbox.artworkprovider.api.ArtworkProviderGraph
import net.sigmabeta.chipbox.artworkprovider.api.ArtworkUris
import net.sigmabeta.chipbox.di.ChipboxAppGraph
import net.sigmabeta.chipbox.services.api.ChipboxServiceGraph
import net.sigmabeta.chipbox.telemetry.startTelemetry
import net.sigmabeta.sage.appinfo.readAppInfo
import net.sigmabeta.sage.telemetry.androidTelemetryEndpoint
import net.sigmabeta.sage.ui.perf.isPerfMeasurementEnabled

class ChipboxApplication :
    Application(),
    ArtworkProviderGraph,
    ChipboxServiceGraph {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Point the artwork ContentProvider at this build's applicationId-derived authority (for a
        // `.debug` build, net.sigmabeta.chipbox.debug.artworkprovider.api). Must happen here: content
        // providers are installed after attachBaseContext but before onCreate, and ArtworkProvider
        // reads this in its own onCreate. packageName is the suffixed applicationId at this point.
        ArtworkUris.authority = "$packageName.${ArtworkUris.AUTHORITY_SUFFIX}"
    }

    override fun onCreate() {
        super.onCreate()
        // Release builds skip the measureTime { content() } wrapping in sage common/ui/perf-compose
        // so release composition is not paying for two System.nanoTime() calls per item.
        // (Was a compile-time `BuildConfig.DEBUG` const-fold pre-M9 — AGP 9's KMP Android
        // Library DSL doesn't expose buildConfig generation, so it's a runtime toggle now.)
        isPerfMeasurementEnabled = BuildFlags.DEBUG

        // Before anything reads or writes them.
        moveTelemetryFilesOutOfBackup(filesDir, noBackupFilesDir)
        // As early as possible, so that a crash while the app starts is kept too. Touching appGraph
        // forces the lazy graph to build now, which is fine: every later Activity and Service reuses it.
        appGraph.startTelemetry()

        // Watch for scan failures for the process's life so they show up as Home notifications.
        appGraph.scanFailureNotifRecorder.observe()

        // Benchmark builds only: ingest the pushed library snapshot before the UI composes, so a
        // device benchmark scrolls a deterministic library rather than racing a scan.
        BenchmarkLibrarySeed.seedIfBenchmark(this, appGraph.repository, appGraph.hatchet)
    }

    /**
     * Application-wide Metro graph. Owned here so any Activity / Service / ContentProvider can
     * pull it via `(application as ChipboxApplication).appGraph` and read the accessors on
     * [ChipboxAppGraph] directly — the M6 replacement for Hilt's `@HiltAndroidApp` +
     * `@AndroidEntryPoint` / `@EntryPoint` member-injection machinery.
     *
     * `lazy` so the graph is constructed on first use, not at process start — `ArtworkProvider`
     * may run before `onCreate` in process-init, so the graph has to defer until something
     * actually reads it. The factory call binds `this` Application into the graph; modules
     * that take `Context` get the Context from `provideAppContext`.
     */
    val appGraph: ChipboxAppGraph by lazy {
        createGraphFactory<ChipboxAppGraph.Factory>().create(
            application = this,
            appInfo = readAppInfo(this, isDebug = BuildFlags.DEBUG),
            telemetryEndpoint = androidTelemetryEndpoint(this),
        )
    }

    // ArtworkProvider + ChipboxPlaybackService live in cbox/* modules and can't see
    // ChipboxAppGraph directly without a dependency cycle; they cast `applicationContext`
    // to their narrow graph interface and read what they need through it.
    override fun repository() = appGraph.repository
    override fun fileContentSource() = appGraph.fileContentSource
    override fun libraryBrowser() = appGraph.libraryBrowser
    override fun director() = appGraph.director
    override fun hatchet() = appGraph.hatchet
    override fun playbackSessionPersister() = appGraph.playbackSessionPersister
    override fun playbackHistoryRecorder() = appGraph.playbackHistoryRecorder
    override fun stringProvider() = appGraph.stringProvider
}
