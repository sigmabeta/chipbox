package net.sigmabeta.chipbox.di

import android.app.Application
import android.content.Context
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LocalFileContentSource
import net.sigmabeta.chipbox.history.PlaybackHistoryRecorder
import net.sigmabeta.chipbox.notif.ScanFailureNotifRecorder
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.persistence.PlaybackSessionPersister
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.services.api.LibraryBrowser
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetryLaunch
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.crash.CrashBindings
import net.sigmabeta.sage.crash.ExitInfoCrashBindings
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.StoredTelemetryConsentBindings
import net.sigmabeta.sage.telemetry.TelemetryBindings
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.viewmodel.factory.ViewModelFactoryBindings

/**
 * Application-wide Metro dependency graph (see arch-docs/architecture/sage-integration.md). Owns every
 * `AppScope`-scoped binding the app needs — both for `metroViewModel<T>()` resolution
 * (via the inherited [ViewModelGraph] multibindings) and for hand-rolled injection at
 * the four `Application` / `Activity` / `Service` / `ContentProvider` entry points: those
 * cast `application` to [net.sigmabeta.chipbox.ChipboxApplication] and read accessors here
 * directly. The pattern replaces Hilt's `@HiltAndroidApp` + `@AndroidEntryPoint` /
 * `@EntryPoint` machinery removed in M6.
 */
@SingleIn(AppScope::class)
@DependencyGraph(
    AppScope::class,
    bindingContainers = [
        ViewModelFactoryBindings::class,
        TelemetryBindings::class,
        StoredTelemetryConsentBindings::class,
        CrashBindings::class,
        // Native crashes and ANRs, from Android's own records.
        ExitInfoCrashBindings::class,
    ],
)
interface ChipboxAppGraph :
    ViewModelGraph,
    ChipboxTelemetryLaunch {
    val appInfo: AppInfo
    val appCapabilities: AppCapabilities
    val hatchet: Hatchet
    val stringProvider: StringProvider

    /** Effective list-item debug overlay flag, handed to the renderer suite at the root. */
    val listItemOverlayProvider: ListItemOverlayProvider

    // ChipboxPlaybackService dependencies — pulled in `ChipboxPlaybackService.onCreate()`
    // (post-M6, no more @Inject lateinit).
    val libraryBrowser: LibraryBrowser
    val director: Director
    val playbackSessionPersister: PlaybackSessionPersister
    val playbackHistoryRecorder: PlaybackHistoryRecorder

    // Turns scanner failures into persisted Home notifications. Pulled in ChipboxApplication.onCreate().
    val scanFailureNotifRecorder: ScanFailureNotifRecorder

    // ArtworkProvider dependencies — pulled lazily in `ArtworkProvider.openFile()` since
    // ContentProvider construction is process-init and can't synchronously resolve
    // an AppScope graph that's lazy-built.
    val repository: Repository
    val fileContentSource: LocalFileContentSource

    // Bind Context from Application: contributed modules that take a Context (resources,
    // analytics, datastore) get the Application Context routed through this @Provides.
    // Metro's single-scope graph doesn't need a qualifier — the old Hilt `@ApplicationContext`
    // disambiguated between SingletonComponent vs ActivityComponent Contexts, which doesn't
    // exist post-M6.
    @Provides
    @SingleIn(AppScope::class)
    fun provideAppContext(application: Application): Context = application

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(
            @Provides application: Application,
            @Provides appInfo: AppInfo,
            @Provides telemetryEndpoint: TelemetryEndpoint,
        ): ChipboxAppGraph
    }
}
