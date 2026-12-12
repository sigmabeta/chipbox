package net.sigmabeta.chipbox.telemetry.real

import android.util.Log
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.logging.Severity
import net.sigmabeta.sage.logging.StackTagHatchet

/**
 * The Android app's logger: writes to logcat like SAGE's `AndroidHatchet` (caller-derived tag,
 * nothing unless [enabled], errors kept in [recentErrors] either way, lines chunked to logcat's
 * limit), and hands its errors to [forwarder]. `AndroidHatchet` is final, and a wrapper around it
 * would become the tag of every line, so this extends SAGE's [StackTagHatchet] directly.
 */
class TelemetryAndroidHatchet(
    enabled: Boolean,
    private val forwarder: TelemetryErrorForwarder,
) : StackTagHatchet(enabled, FALLBACK_TAG),
    TelemetryForwardingHatchet {
    // An anonymous class nested in this one, so its frames are still the logger's own.
    override val unforwarded: Hatchet = object : Hatchet {
        override val recentErrors: List<HatchetError> get() = this@TelemetryAndroidHatchet.recentErrors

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

    /** Sends [line] to logcat, split at newlines and into chunks that fit its limit. */
    override fun write(severity: Int, tag: String?, line: String) {
        if (line.length < MAX_LOG_LENGTH) {
            println(severity, tag, line)
            return
        }
        var index = 0
        while (index < line.length) {
            val newline = line.indexOf('\n', index).let { if (it == -1) line.length else it }
            do {
                val end = newline.coerceAtMost(index + MAX_LOG_LENGTH)
                println(severity, tag, line.substring(index, end))
                index = end
            } while (index < newline)
            index++
        }
    }

    private fun println(severity: Int, tag: String?, text: String) {
        if (severity == Severity.ASSERT) Log.wtf(tag, text) else Log.println(severity, tag, text)
    }

    private companion object {
        const val MAX_LOG_LENGTH = 4000
        const val FALLBACK_TAG = "Chipbox"
    }
}
