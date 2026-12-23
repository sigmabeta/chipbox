package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.sage.logging.RoutedHatchet
import org.w3c.dom.events.Event
import org.w3c.dom.events.EventTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs under Node, which has `EventTarget` and `Event` but no `window`. */
class BrowserCrashListenersTest {
    private val page = js("new EventTarget()").unsafeCast<EventTarget>()
    private val telemetry = FakeChipboxTelemetry()

    init {
        val hatchet = RoutedHatchet(tag = "Scanner", thread = "js") { _, _ -> }
        hatchet.e("Could not open Zelda")
        installCrashListeners(page, PendingCrashes().apply { attach(telemetry) }, hatchet)
    }

    @Test
    fun `an uncaught error is recorded without its message`() {
        dispatch("error", "error", failure("TypeError"))

        assertEquals(listOf(crash("TypeError", "TypeError$FRAME")), crashes())
    }

    @Test
    fun `a rejection is named after its error`() {
        dispatch("unhandledrejection", "reason", failure("RangeError"))

        assertEquals(listOf(crash("RangeError", "RangeError$FRAME")), crashes())
    }

    @Test
    fun `an error event without an error is an Error`() {
        dispatch("error", "error", null)

        assertEquals(listOf(crash("Error", "")), crashes())
    }

    @Test
    fun `nothing is read from a thrown value that is not an Error`() {
        val thrown = listOf<dynamic>(
            "Alice",
            js("({name: 'Alice'})"),
            js("({stack: 'Alice'})"),
            js("({name: 'Alice', message: '', stack: 'Alice\\n    at open (https://app.example.org/app.js:1:2)'})"),
        )

        for (value in thrown) {
            dispatch("error", "error", value)
            dispatch("unhandledrejection", "reason", value)
        }

        assertEquals(thrown.flatMap { listOf(crash("Error", ""), crash("UnhandledRejection", "")) }, crashes())
    }

    @Test
    fun `a real Kotlin exception keeps its type and frames and nothing of its message`() {
        val exception = IllegalStateException("Zelda\n    at Zelda (https://a.example.org/b.js:1:2)")
        // The stack as the engine printed it, then a frame as a browser would print it.
        exception.asDynamic().stack += FRAME_IN_FULL

        dispatch("error", "error", exception)

        val crash = crashes().single()
        assertEquals("IllegalStateException", crash.exceptionClass)
        assertEquals("IllegalStateException", crash.stack.lines().first())
        assertTrue(crash.stack.endsWith(FRAME), crash.stack)
        assertTrue("Zelda" !in crash.toString(), crash.toString())
    }

    @Test
    fun `an error whose message was set after it was made keeps its frames`() {
        val error: dynamic = js("new Error()")
        // As Chrome prints it when the error is made. The test runner formats stacks itself, so its own won't do.
        error.stack = "Error$FRAME_IN_FULL"
        error.message = "Zelda"

        dispatch("error", "error", error)

        assertEquals(listOf(crash("Error", "Error$FRAME")), crashes())
    }

    private fun crashes() = telemetry.calls.map { (it as FakeChipboxTelemetry.Call.Crash).crash }

    private fun crash(type: String, stack: String) = TelemetryCrash(type, "main", stack, listOf("Scanner"))

    private fun failure(name: String): dynamic {
        val error: dynamic = js("new Error('Zelda')")
        error.name = name
        error.stack = "Error: Zelda$FRAME_IN_FULL"
        return error
    }

    private fun dispatch(type: String, property: String, value: dynamic) {
        val event = Event(type)
        event.asDynamic()[property] = value
        page.dispatchEvent(event)
    }

    private companion object {
        const val FRAME = "\n    at open (https://…/app.js:1:2)"
        const val FRAME_IN_FULL = "\n    at open (https://app.example.org/app.js:1:2)"
    }
}
