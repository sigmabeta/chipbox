package net.sigmabeta.chipbox.telemetry.fake

import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry

/** A [ChipboxTelemetry] that records each call in [calls], in order, and sends nothing. */
class FakeChipboxTelemetry : ChipboxTelemetry {
    /** One recorded call. */
    sealed interface Call {
        data object AppOpen : Call

        data class ScreenView(val destination: Any) : Call
    }

    val calls = mutableListOf<Call>()

    /** The destinations passed to [recordScreenView], in order. */
    val screenViews: List<Any> get() = calls.filterIsInstance<Call.ScreenView>().map { it.destination }

    override fun recordAppOpen() {
        calls += Call.AppOpen
    }

    override fun recordScreenView(destination: Any) {
        calls += Call.ScreenView(destination)
    }
}
