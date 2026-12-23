package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.updateAndGet
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.sage.logging.HatchetError

/** The `exception_class` of a rejected promise whose reason is not an `Error`. */
const val UNHANDLED_REJECTION = "UnhandledRejection"

/** The `exception_class` of an `error` event that carries no error object (`Script error.`). */
const val UNNAMED_ERROR = "Error"

/** The browser has one thread the app's code runs on. */
const val BROWSER_THREAD = "main"

/**
 * A browser `error` or `unhandledrejection` as a `crash` **Event**: the error's [name] (or
 * [UNHANDLED_REJECTION] / [UNNAMED_ERROR] without one), the main thread, the [stack]'s frames
 * ([TelemetryCrashFields.browserStack]) and the tags of the logger's [recentErrors]. [message] is only
 * used to find where it ends in the [stack]; neither it nor the recent errors' text is sent. [name],
 * [message] and [stack] are null for a thrown value that is not an `Error`.
 */
fun browserCrash(
    name: String?,
    message: String?,
    stack: String?,
    rejection: Boolean,
    recentErrors: List<HatchetError>,
): TelemetryCrash {
    val type = name?.takeIf(String::isNotBlank)?.let(TelemetryCrashFields::exceptionClass)
        ?: if (rejection) UNHANDLED_REJECTION else UNNAMED_ERROR
    return TelemetryCrash(
        exceptionClass = type,
        thread = BROWSER_THREAD,
        stack = TelemetryCrashFields.browserStack(type, name, message, stack.orEmpty()),
        recentErrors = TelemetryCrashFields.recentErrors(recentErrors.map { it.tag }),
    )
}

/**
 * Holds the first [capacity] crashes seen before the app's telemetry exists (the browser listens
 * for errors before the graph is built), hands them over on [attach], then passes every later one
 * straight through.
 */
class PendingCrashes(private val capacity: Int = DEFAULT_CAPACITY) {
    private sealed interface State {
        data class Holding(val crashes: List<TelemetryCrash>) : State

        data class Forwarding(val telemetry: ChipboxTelemetry) : State
    }

    private val state = MutableStateFlow<State>(State.Holding(emptyList()))

    fun record(crash: TelemetryCrash) {
        val now = state.updateAndGet { current ->
            when {
                current is State.Holding && current.crashes.size < capacity -> State.Holding(current.crashes + crash)
                else -> current
            }
        }
        if (now is State.Forwarding) now.telemetry.recordCrash(crash)
    }

    /** Records the held crashes through [telemetry], then every later one. */
    fun attach(telemetry: ChipboxTelemetry) {
        val before = state.getAndUpdate { State.Forwarding(telemetry) }
        if (before is State.Holding) before.crashes.forEach(telemetry::recordCrash)
    }

    private companion object {
        const val DEFAULT_CAPACITY = 5
    }
}
