package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.analytics.http.TelemetryValue

/**
 * Maps chipbox's **Events** onto [sink] (the reporter's). Checks [consent] itself as well, so
 * nothing is even handed to the sink while it is off; the reporter checks again when it records.
 */
class RealChipboxTelemetry(
    private val sink: TelemetrySink,
    private val consent: TelemetryConsent,
) : ChipboxTelemetry {
    private val lastScreen = MutableStateFlow<String?>(null)

    override fun recordAppOpen() {
        if (!consent.isEnabled()) return
        sink.record(TelemetryEvent(EVENT_APP_OPEN))
    }

    override fun recordScreenView(destination: Any) {
        // The class name only: a route key's arguments (ids, names, queries) never leave the device.
        val screen = destination::class.simpleName
        if (!consent.isEnabled() || screen == null || lastScreen.value == screen) return
        lastScreen.value = screen
        val attributes = mapOf(ATTRIBUTE_SCREEN to TelemetryValue.Text(screen))
        sink.record(TelemetryEvent(EVENT_SCREEN_VIEW, attributes = attributes))
    }

    companion object {
        const val EVENT_APP_OPEN = "app_open"
        const val EVENT_SCREEN_VIEW = "screen_view"
        const val ATTRIBUTE_SCREEN = "screen"
    }
}
