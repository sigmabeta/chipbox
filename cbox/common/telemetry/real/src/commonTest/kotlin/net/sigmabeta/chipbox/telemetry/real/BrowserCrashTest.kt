package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.logging.HatchetError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BrowserCrashTest {
    @Test
    fun `an uncaught error becomes a redacted crash on the main thread`() {
        val crash = browserCrash(
            name = "TypeError",
            message = "Cannot read properties of undefined (reading 'play') at https://music.example.org/app/",
            stack = "TypeError: Cannot read properties of undefined\n" +
                "    at play (https://music.example.org/chipbox.js:12:345)",
            rejection = false,
            recentErrors = listOf(HatchetError(1L, "Chipbox", "js", "Failed to load /home/alice/a.spc")),
        )

        assertEquals(
            TelemetryCrash(
                exceptionClass = "TypeError",
                thread = "main",
                message = "Cannot read properties of undefined (reading 'play') at https://…/app",
                stack = "TypeError: Cannot read properties of undefined\n    at play (https://…/chipbox.js:12:345)",
                recentErrors = listOf("Chipbox: Failed to load a.spc"),
            ),
            crash,
        )
    }

    @Test
    fun `a rejection without an error name is an UnhandledRejection`() {
        val crash = browserCrash(
            name = null,
            message = null,
            stack = null,
            rejection = true,
            recentErrors = emptyList(),
        )

        assertEquals(TelemetryCrash("UnhandledRejection", "main", "", "", emptyList()), crash)
    }

    @Test
    fun `an error event without an error object is an Error`() {
        val crash = browserCrash(
            name = "",
            message = "Script error.",
            stack = null,
            rejection = false,
            recentErrors = emptyList(),
        )

        assertEquals("Error", crash.exceptionClass)
        assertEquals("Script error.", crash.message)
    }

    @Test
    fun `crashes before telemetry exists are replayed in order, at most five`() {
        val buffer = PendingCrashes()
        val telemetry = FakeChipboxTelemetry()

        repeat(7) { buffer.record(crash("early $it")) }
        buffer.attach(telemetry)
        buffer.record(crash("late"))

        assertEquals(
            listOf("early 0", "early 1", "early 2", "early 3", "early 4", "late"),
            telemetry.calls.map { (it as FakeChipboxTelemetry.Call.Crash).crash.message },
        )
    }

    @Test
    fun `with consent off no crash Event is recorded`() {
        val sink = RecordingSink()
        val buffer = PendingCrashes()

        buffer.record(crash("early"))
        buffer.attach(RealChipboxTelemetry(sink, FakeTelemetryConsent(initial = false)))
        buffer.record(crash("late"))

        assertTrue(sink.events.isEmpty())
    }

    private fun crash(message: String) = TelemetryCrash("Error", "main", message, "", emptyList())

    private class RecordingSink : TelemetrySink {
        val events = mutableListOf<TelemetryEvent>()

        override fun record(event: TelemetryEvent) {
            events += event
        }
    }
}
