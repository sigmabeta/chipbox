package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.Binds
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import java.io.File
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.contentsource.LocalFileContentSource
import net.sigmabeta.chipbox.crash.CrashReporter
import net.sigmabeta.chipbox.history.PlaybackHistoryRecorder
import net.sigmabeta.chipbox.notif.ScanFailureNotifRecorder
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.persistence.PlaybackSessionPersister
import net.sigmabeta.chipbox.player.speaker.real.SourceDataLineSpeaker
import net.sigmabeta.chipbox.player.generator.real.RealGenerator
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.scanner.real.RealScanner
import net.sigmabeta.chipbox.telemetry.real.ChipboxTelemetryReporter
import net.sigmabeta.chipbox.telemetry.real.TelemetryBindings
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.bindings.AppScopeBindings
import net.sigmabeta.sage.coroutines.bindings.JvmDispatcherBindings
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.viewmodel.factory.ViewModelFactoryBindings

/**
 * Metro graph for the JVM/desktop target — the JVM equivalent of
 * [net.sigmabeta.chipbox.di.ChipboxAppGraph] on the Android side. Owns every `AppScope`-scoped
 * binding the desktop UI needs; consumed via `metroViewModel<T>()` (through the inherited
 * [ViewModelGraph]) and via direct accessors on `Main.kt` / `DesktopMain.kt`.
 *
 * Caller-supplied paths (db file, render-cache workdir) enter the graph through a
 * `@DependencyGraph.Factory` taking the two `@Named`-qualified params via `@Provides` factory
 * params.
 */
@SingleIn(AppScope::class)
@DependencyGraph(
    AppScope::class,
    bindingContainers = [
        JvmDispatcherBindings::class,
        AppScopeBindings::class,
        ViewModelFactoryBindings::class,
        TelemetryBindings::class,
    ],
)
interface JvmChipboxGraph : ViewModelGraph {
    val hatchet: Hatchet
    val stringProvider: StringProvider
    val repository: Repository

    /** File-backed key-value store; persists the desktop window size across launches (see `DesktopMain.kt`). */
    val storage: Storage

    /** Build metadata; `isDebug` drives the debug window title/icon in `DesktopMain.kt`. */
    val appInfo: AppInfo

    /** Installs the uncaught-exception handler that serializes fatal crashes (see `Main.kt`). */
    val crashReporter: CrashReporter

    /** This launch's Telemetry, started from `Main.kt`; a no-op when the build has no endpoint. */
    val telemetryReporter: ChipboxTelemetryReporter
    val librarySource: LocalFileContentSource
    val scanner: RealScanner
    val generator: RealGenerator

    /** Playback coordinator — observed by the OS media-control bridge (see `mediasession`). */
    val director: Director

    /** Saves the last session and restores it on the next launch (see `Main.kt`). */
    val playbackSessionPersister: PlaybackSessionPersister

    /** Records plays to the history database; observed for the process's life (see `Main.kt`). */
    val playbackHistoryRecorder: PlaybackHistoryRecorder

    /** Turns scanner failures into persisted Home notifications; observed for the process's life. */
    val scanFailureNotifRecorder: ScanFailureNotifRecorder

    /** App-lifetime scope (Default dispatcher, SupervisorJob) from SAGE's `AppScopeBindings`; the
     *  media-control bridge collects the Director's flows on it. */
    val appScope: CoroutineScope

    /** Effective list-item debug overlay flag, handed to the renderer suite at the root. */
    val listItemOverlayProvider: ListItemOverlayProvider

    /** Live speaker used by the desktop UI. */
    val liveSpeaker: SourceDataLineSpeaker

    // Generator and Speaker are bound in JvmGeneratorModule / JvmSpeakerModule, where the impl is
    // selected from the debug "generator source" / "speaker source" settings at graph build.

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(
            @Provides @Named("dbPath") dbPath: String,
            @Provides @Named("workDir") workDir: File,
        ): JvmChipboxGraph
    }
}
