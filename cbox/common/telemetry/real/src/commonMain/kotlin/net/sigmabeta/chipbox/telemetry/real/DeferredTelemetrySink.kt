package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.updateAndGet
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink

/**
 * A [TelemetrySink] that holds the first [capacity] events until [attach] hands it the reporter's
 * sink, then forwards everything. The reporter needs the stored Install id, which takes a storage
 * read, and the first screen is usually shown before that read lands.
 */
internal class DeferredTelemetrySink(private val capacity: Int = DEFAULT_CAPACITY) : TelemetrySink {
    private sealed interface State {
        data class Holding(val events: List<TelemetryEvent>) : State

        data class Forwarding(val sink: TelemetrySink) : State
    }

    private val state = MutableStateFlow<State>(State.Holding(emptyList()))

    override fun record(event: TelemetryEvent) {
        val now = state.updateAndGet { current ->
            when {
                current is State.Holding && current.events.size < capacity -> State.Holding(current.events + event)
                else -> current
            }
        }
        if (now is State.Forwarding) now.sink.record(event)
    }

    /** Forwards the held events to [sink], then every later one. */
    fun attach(sink: TelemetrySink) {
        val before = state.getAndUpdate { State.Forwarding(sink) }
        if (before is State.Holding) before.events.forEach(sink::record)
    }

    private companion object {
        const val DEFAULT_CAPACITY = 64
    }
}
