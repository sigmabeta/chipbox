package net.sigmabeta.chipbox.telemetry

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.telemetry.TelemetryErrorForwarder

/**
 * The one forwarder an Android or desktop graph's logger and launch code share: it counts what it has sent.
 * The browser makes its own before its graph exists.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object ErrorForwarderBindings {
    @Provides
    @SingleIn(AppScope::class)
    fun provideErrorForwarder(): TelemetryErrorForwarder = TelemetryErrorForwarder()
}
