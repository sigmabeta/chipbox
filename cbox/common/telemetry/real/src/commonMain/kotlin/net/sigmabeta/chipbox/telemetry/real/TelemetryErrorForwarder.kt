package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.sage.analytics.http.capLength
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.logging.Severity

/**
 * Turns the messages a [net.sigmabeta.sage.logging.Hatchet] logs at [Severity.ERROR] or above into
 * `error` **Events**, for the app's logger to call after each log. One per **Session** and app
 * graph:
 *
 * - The Event's only field is `operation`: the tag the platform logger recorded for the error (the
 *   calling class), or `unknown`. The message itself never leaves the device: it can name the
 *   user's tracks and files, which no redaction can reliably spot.
 * - An error whose operation was already sent this Session is not sent again, so twenty corrupt
 *   files from one part of the app make one Event; at most [maxEventsPerSession] are sent. The raw
 *   message is looked up in `recentErrors` to resolve its tag and is never stored.
 * - Nothing is sent until [attach] hands over the app's telemetry, which the launch code does once
 *   the graph exists.
 * - An error logged while one is being recorded (telemetry logging its own failure through the same
 *   logger) is not forwarded, so an error Event can never cause another. On the JVM that also skips
 *   an error another thread logs in that instant; it is still logged, and sent if it recurs.
 *
 * The reporter itself logs through the logger's unforwarded view ([withoutTelemetry]), so a failure
 * to send is logged but never queued as an Event.
 */
class TelemetryErrorForwarder(private val maxEventsPerSession: Int = DEFAULT_MAX_EVENTS_PER_SESSION) {
    private val telemetry = MutableStateFlow<ChipboxTelemetry?>(null)
    private val sentOperations = MutableStateFlow<Set<String>>(emptySet())
    private val forwarding = MutableStateFlow(false)

    /** Starts sending to [telemetry]; errors logged before this are not sent. */
    fun attach(telemetry: ChipboxTelemetry) {
        this.telemetry.value = telemetry
    }

    /**
     * Sends an `error` Event for [message] if [severity] is an error level and the rules above allow.
     * [recentErrors] is the platform logger's error ring, read only for an error, to find its tag.
     */
    fun forward(severity: Int, message: String, recentErrors: () -> List<HatchetError>) {
        val target = telemetry.value
        if (target == null || !Severity.isRecorded(severity)) return
        if (forwarding.compareAndSet(expect = false, update = true)) {
            try {
                send(target, message, recentErrors)
            } finally {
                forwarding.value = false
            }
        }
    }

    private fun send(target: ChipboxTelemetry, message: String, recentErrors: () -> List<HatchetError>) {
        val operation = operation(message, recentErrors())
        val sent = sentOperations.value
        if (operation !in sent && sent.size < maxEventsPerSession) {
            sentOperations.value = sent + operation
            target.recordError(operation)
        }
    }

    private fun operation(message: String, recentErrors: List<HatchetError>): String =
        recentErrors.lastOrNull { it.message == message }?.tag
            ?.takeIf(String::isNotBlank)
            ?.let { capLength(it, MAX_OPERATION_LENGTH) }
            ?: UNKNOWN_OPERATION

    companion object {
        /** The most `error` Events one Session sends. */
        const val DEFAULT_MAX_EVENTS_PER_SESSION = 20

        /** The `operation` of an error whose logger recorded no tag. */
        const val UNKNOWN_OPERATION = "unknown"

        private const val MAX_OPERATION_LENGTH = 64
    }
}
