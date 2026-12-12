package net.sigmabeta.chipbox.telemetry.real

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.sage.analytics.Analytics
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.storage.common.Storage

/**
 * The platform-independent half of an app graph's Telemetry: this launch's [TelemetrySession],
 * the [InstallIdStore] and [TelemetryConsent] over the app's [Storage], and the app's [Analytics]
 * and [ChipboxTelemetry] taken from the [ChipboxTelemetryReporter] the graph provides (with its
 * Ktor engine, file system and device facts). Not auto-contributed: a graph opts in by listing it
 * in `bindingContainers`, as it does SAGE's `AppScopeBindings`.
 */
@BindingContainer
object TelemetryBindings {
    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetrySession(): TelemetrySession = TelemetrySession()

    @Provides
    @SingleIn(AppScope::class)
    fun provideInstallIdStore(storage: Storage): InstallIdStore = InstallIdStore(storage)

    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetryConsent(storage: Storage, scope: CoroutineScope): TelemetryConsent =
        StorageTelemetryConsent(storage, scope)

    @Provides
    @SingleIn(AppScope::class)
    fun provideAnalytics(reporter: ChipboxTelemetryReporter): Analytics = reporter.analytics

    @Provides
    @SingleIn(AppScope::class)
    fun provideChipboxTelemetry(reporter: ChipboxTelemetryReporter): ChipboxTelemetry = reporter.telemetry
}
