package net.sigmabeta.chipbox.js.di

import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metrox.viewmodel.ViewModelGraph
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.browserstate.BrowserStateEvents
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.history.PlaybackHistoryRecorder
import net.sigmabeta.chipbox.notif.ScanFailureNotifRecorder
import net.sigmabeta.chipbox.notif.real.InsecureOriginNotifRecorder
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.persistence.PlaybackSessionPersister
import net.sigmabeta.sage.analytics.Analytics
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.bindings.AllDefaultDispatcherBindings
import net.sigmabeta.sage.coroutines.bindings.AppScopeBindings
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.StoredTelemetryConsentBindings
import net.sigmabeta.sage.telemetry.TelemetryBindings
import net.sigmabeta.sage.telemetry.TelemetryConsent
import net.sigmabeta.sage.telemetry.TelemetryReporter
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.viewmodel.factory.ViewModelFactoryBindings

/**
 * Metro graph for the JS/browser target — the JS twin of
 * [net.sigmabeta.chipbox.jvm.di.JvmChipboxGraph]. Caller-supplied [Hatchet] + [StringProvider]
 * enter via the factory's `@Provides` params: the logger has no platform deps and the strings
 * preload is suspend (Compose Multiplatform `getString`), so both are built in `JsMain` before
 * the graph exists. Every other binding — repository, content source, player chain,
 * settings/debug, scanner — comes from [WebModules], which pins fakes for everything that would
 * otherwise need native code or platform persistence.
 *
 * `@ContributesIntoMap` / `@ContributesIntoSet` discovery across the 89-module JS klib graph
 * works because chipbox bumped Kotlin to 2.3.21 and lifted the KT-82395 hint-codegen workaround
 * in `ChipboxFeatureRealPlugin` — JS klibs now ship the same hints JVM/Android do.
 */
@SingleIn(AppScope::class)
@DependencyGraph(
    AppScope::class,
    bindingContainers = [
        AllDefaultDispatcherBindings::class,
        AppScopeBindings::class,
        ViewModelFactoryBindings::class,
        TelemetryBindings::class,
        StoredTelemetryConsentBindings::class,
    ],
)
interface WebChipboxGraph : ViewModelGraph {
    val hatchet: Hatchet
    val stringProvider: StringProvider

    /** The app's Analytics: SAGE's no-op when this build has no Telemetry endpoint. `JsMain` hands it to Coil. */
    val analytics: Analytics

    /** This launch's Telemetry; `JsMain` starts it right after the graph exists. */
    val telemetryReporter: TelemetryReporter

    /** The Settings → Privacy choice; crashes seen before it is read wait for it. */
    val telemetryConsent: TelemetryConsent

    /** Build metadata; `isDebug` is false and the version comes from git at build time. */
    val appInfo: AppInfo

    /** Host policy for the browser: no library administration, no debug section. */
    val appCapabilities: AppCapabilities

    // Exposed so `JsMain` can wire the browser-only `WebMediaSession` to the player without
    // creating a parallel composition root. The app-scope CoroutineScope is the same one
    // `RealDebugInfoManager` uses for its hot state.
    val director: Director
    val appScope: CoroutineScope

    /** Effective list-item debug overlay flag, handed to the renderer suite at the root. */
    val listItemOverlayProvider: ListItemOverlayProvider

    // Observes the Director and records qualifying plays to the localStorage-backed history
    // repository. `JsMain` calls observe() once at startup, mirroring apps/jvm's `Main`.
    val playbackHistoryRecorder: PlaybackHistoryRecorder

    /** Turns scanner failures into persisted Home notifications; `JsMain` calls observe() once. */
    val scanFailureNotifRecorder: ScanFailureNotifRecorder

    // Restores the last queue/track/position on launch (paused) and keeps the saved snapshot in
    // step with playback. `JsMain` calls observe() + restore() and flushes it on page teardown.
    val playbackSessionPersister: PlaybackSessionPersister

    // Non-fatal favorites/playlists storage events (corrupt data, quota/read failures). `JsMain`
    // forwards `userMessages` to `ChipboxAppUi` so the browser shows a snackbar instead of failing.
    val browserStateEvents: BrowserStateEvents

    /** Posts the "audio needs HTTPS/localhost" notice on an insecure origin; `JsMain` observes it. */
    val insecureOriginNotifRecorder: InsecureOriginNotifRecorder

    @DependencyGraph.Factory
    fun interface Factory {
        fun create(
            @Provides hatchet: Hatchet,
            @Provides stringProvider: StringProvider,
        ): WebChipboxGraph
    }
}
