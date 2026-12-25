package net.sigmabeta.chipbox.telemetry

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.crash.CrashReporter
import net.sigmabeta.sage.crash.CrashTelemetryDrain
import net.sigmabeta.sage.telemetry.TelemetryConsent
import net.sigmabeta.sage.telemetry.TelemetryErrorForwarder
import net.sigmabeta.sage.telemetry.TelemetryReporter

/** Telemetry's part of an Android or desktop app graph, which extends this. [startTelemetry] starts it. */
interface ChipboxTelemetryLaunch {
    val crashReporter: CrashReporter
    val crashTelemetryDrain: CrashTelemetryDrain
    val telemetryReporter: TelemetryReporter
    val telemetryConsent: TelemetryConsent
    val errorForwarder: TelemetryErrorForwarder
    val appScope: CoroutineScope
    val dispatchers: SageDispatchers
}

/**
 * Starts crash reporting and Telemetry. Call it once, as soon as the graph exists, and in every build: one
 * without an endpoint sends nothing, but still keeps crash files and clears the drain's markers.
 */
fun ChipboxTelemetryLaunch.startTelemetry() {
    crashReporter.install() // first, so a failing start is seen
    telemetryReporter.start()
    errorForwarder.attach(telemetryReporter.telemetry)
    appScope.launch(dispatchers.disk) { crashTelemetryDrain.run() }
}
