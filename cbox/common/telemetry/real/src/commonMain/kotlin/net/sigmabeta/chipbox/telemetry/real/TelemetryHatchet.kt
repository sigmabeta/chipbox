package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.logging.Severity

/**
 * A [Hatchet] that also hands its errors to a [TelemetryErrorForwarder]. [unforwarded] is the same
 * logger without that step: what the Telemetry reporter logs through, so its own failures are
 * logged but never become `error` Events.
 */
interface TelemetryForwardingHatchet : Hatchet {
    val unforwarded: Hatchet
}

/** The logger to give the Telemetry reporter: this one without error forwarding. */
fun Hatchet.withoutTelemetry(): Hatchet = (this as? TelemetryForwardingHatchet)?.unforwarded ?: this

/**
 * Decorates [delegate]: every call reaches it unchanged (so its recent errors keep filling), then
 * errors go to [forwarder]. For a logger with a fixed tag, such as the browser's console; a
 * stack-tagged JVM logger would tag every line with this class, so Android and desktop subclass
 * their logger instead.
 */
class TelemetryHatchet(
    private val delegate: Hatchet,
    private val forwarder: TelemetryErrorForwarder,
) : TelemetryForwardingHatchet {
    override val unforwarded: Hatchet get() = delegate

    override val recentErrors: List<HatchetError> get() = delegate.recentErrors

    override fun v(message: String) = delegate.v(message)

    override fun d(message: String) = delegate.d(message)

    override fun i(message: String) = delegate.i(message)

    override fun w(message: String) = delegate.w(message)

    override fun e(message: String) {
        delegate.e(message)
        forwarder.forward(Severity.ERROR, message) { delegate.recentErrors }
    }

    override fun log(severity: Int, message: String) {
        delegate.log(severity, message)
        forwarder.forward(severity, message) { delegate.recentErrors }
    }
}
