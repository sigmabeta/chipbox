package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.logging.HatchetError
import net.sigmabeta.sage.logging.RoutedHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No free text leaves the device: whatever an error or a crash says about the user's music, the
 * `error` and `crash` Events recorded through the real facade carry none of it.
 */
class TelemetryLeakTest {
    private val sink = RecordingSink()
    private val telemetry = RealChipboxTelemetry(sink, FakeTelemetryConsent(initial = true))

    @Test
    fun `an error Event carries none of the logged text`() {
        val platform = RoutedHatchet(tag = "Player", thread = "main") { _, _ -> }
        val forwarder = TelemetryErrorForwarder().apply { attach(telemetry) }

        TelemetryHatchet(platform, forwarder).e(SECRET_TEXT)

        assertEquals(listOf("error"), sink.events.map { it.name })
        assertNoSecret()
    }

    @Test
    fun `a browser crash Event carries none of the error's text`() {
        val crashes = PendingCrashes().apply { attach(telemetry) }

        crashes.record(
            browserCrash(
                name = "TypeError",
                stack = listOf(
                    "TypeError: $SECRET_TEXT",
                    "    at play (https://music.example.org/Secret%20Title/chipbox.js:12:345)",
                    "load@https://music.example.org/Secret/chipbox.js:1:2",
                    "Secret Title continues on its own line",
                ).joinToString("\n"),
                rejection = false,
                recentErrors = listOf(HatchetError(1L, "Player", "main", SECRET_TEXT)),
            ),
        )

        assertEquals(listOf("crash"), sink.events.map { it.name })
        assertNoSecret()
    }

    private fun assertNoSecret() {
        sink.events.forEach { event ->
            event.attributes.forEach { (name, value) ->
                assertTrue("Secret" !in value.toString(), "${event.name}.$name leaks: $value")
            }
        }
    }

    private class RecordingSink : TelemetrySink {
        val events = mutableListOf<TelemetryEvent>()

        override fun record(event: TelemetryEvent) {
            events += event
        }
    }

    private companion object {
        const val SECRET_TEXT = "Failed to load Secret Title from /music/Some Game/01 Secret Title.spc " +
            "(content://com.android.externalstorage.documents/tree/primary%3ASecret) for a@b.c"
    }
}
