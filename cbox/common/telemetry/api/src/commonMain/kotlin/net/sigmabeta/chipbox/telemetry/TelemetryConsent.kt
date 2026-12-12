package net.sigmabeta.chipbox.telemetry

import kotlinx.coroutines.flow.Flow

/**
 * Whether the user lets the app send **Telemetry**: the Settings → Privacy toggle. On by default.
 * While it is off nothing is recorded, and the reporter clears its queue on its next flush.
 */
interface TelemetryConsent {
    /** The stored choice, now and after each change. Emits once the stored value has been read. */
    val enabled: Flow<Boolean>

    /**
     * The latest known choice, without suspending: the reporter's consent check. False until the
     * stored value has been read, so nothing is recorded before the app knows the user's choice.
     */
    fun isEnabled(): Boolean

    /** Stores [enabled]; [isEnabled] reflects it at once. */
    fun setEnabled(enabled: Boolean)
}
