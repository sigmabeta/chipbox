package net.sigmabeta.chipbox.telemetry.fake

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.sigmabeta.chipbox.telemetry.TelemetryConsent

/**
 * An in-memory [TelemetryConsent], already loaded. [stored] is what a real store would hold, so a
 * test can re-read it after driving the UI; [setEnabledCalls] records every write.
 */
class FakeTelemetryConsent(initial: Boolean = true) : TelemetryConsent {
    private val state = MutableStateFlow(initial)

    /** The value as stored. */
    val stored: Boolean get() = state.value

    val setEnabledCalls = mutableListOf<Boolean>()

    override val enabled: Flow<Boolean> = state.asStateFlow()

    override fun isEnabled(): Boolean = state.value

    override fun setEnabled(enabled: Boolean) {
        setEnabledCalls += enabled
        state.value = enabled
    }
}
