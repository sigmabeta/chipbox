package net.sigmabeta.chipbox.telemetry

/**
 * Records chipbox's own **Events** into **Telemetry**. Every call is non-blocking, never throws,
 * and records nothing while [TelemetryConsent] is off.
 */
interface ChipboxTelemetry {
    /** `app_open`: once per launch, when the app has started. */
    fun recordAppOpen()

    /**
     * `screen_view` for the screen [destination] leads to: a route key such as `Settings` or
     * `GameDetail(id = 42)`. Only the route key's simple class name is sent, never its arguments,
     * and a screen equal to the previous one is not sent again.
     */
    fun recordScreenView(destination: Any)
}
