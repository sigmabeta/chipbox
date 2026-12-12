package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.logging.JvmHatchet
import net.sigmabeta.sage.logging.Severity

/**
 * The desktop app's logger: SAGE's [JvmHatchet] (same output, same caller-derived tags, same error
 * ring) whose errors also go to [forwarder]. A subclass rather than a [TelemetryHatchet] wrapper
 * because the tag comes from the first stack frame outside the logger's own classes, so a wrapper
 * would become the tag of every line.
 */
class TelemetryJvmHatchet(
    fallbackTag: String,
    private val forwarder: TelemetryErrorForwarder,
    enabled: Boolean = true,
) : JvmHatchet(fallbackTag, enabled),
    TelemetryForwardingHatchet {
    // An anonymous class nested in this one, so its frames are still the logger's own.
    override val unforwarded: Hatchet = object : Hatchet {
        override val recentErrors: List<HatchetError> get() = this@TelemetryJvmHatchet.recentErrors

        override fun v(message: String) = logUnforwarded(Severity.VERBOSE, message)

        override fun d(message: String) = logUnforwarded(Severity.DEBUG, message)

        override fun i(message: String) = logUnforwarded(Severity.INFO, message)

        override fun w(message: String) = logUnforwarded(Severity.WARN, message)

        override fun e(message: String) = logUnforwarded(Severity.ERROR, message)

        override fun log(severity: Int, message: String) = logUnforwarded(severity, message)
    }

    override fun log(severity: Int, message: String) {
        super.log(severity, message)
        forwarder.forward(severity, message) { recentErrors }
    }

    private fun logUnforwarded(severity: Int, message: String) = super.log(severity, message)
}
