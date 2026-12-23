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
                message = "$SECRET_TEXT\nSecret Title continues on its own line",
                stack = listOf(
                    "TypeError: $SECRET_TEXT",
                    "Secret Title continues on its own line",
                    "    at play (https://music.example.org/Secret%20Title/chipbox.js:12:345)",
                    "    at https://music.example.org/search/Secret:1:2",
                ).joinToString("\n"),
                rejection = false,
                recentErrors = listOf(HatchetError(1L, "Player", "main", SECRET_TEXT)),
            ),
        )

        assertEquals(listOf("crash"), sink.events.map { it.name })
        assertNoSecret()
    }

    @Test
    fun `a browser crash Event carries no message, whatever its shape`() {
        val crashes = PendingCrashes().apply { attach(telemetry) }
        val frame = "    at play (https://music.example.org/chipbox.js:12:345)"
        val messages = listOf(
            "Secret: not found",
            "x\nCaused by: Secret",
            "x\nat /home/alice/Secret(draft)",
            "Secret@https://nas.example.org:1",
            "x\nSecret@https://nas.example.org:1",
            "x\nSecret@https://nas.example.org/Secret.js:1:2",
            "x\n    at Secret (https://nas.example.org/Secret.js:1:2)",
            "x\n\tat com.example.Secret.title(Secret.kt:1)",
        )

        messages.forEach { message ->
            // V8's three headers: with a name, with one set after the stack was made, and without one.
            listOf("TypeError" to "TypeError: ", "TypeError" to "Error: ", "" to "").forEach { (name, printed) ->
                crashes.record(browserCrash(name, message, "$printed$message\n$frame", rejection = false, emptyList()))
            }
            // A message that is not what the stack was printed with.
            crashes.record(browserCrash("TypeError", "changed", "$message\n$frame", rejection = true, emptyList()))
        }

        assertEquals(messages.size * 4, sink.events.size)
        assertNoSecret()
        val kept = sink.events.count { "    at play (https://…/chipbox.js:12:345)" in it.attributes.toString() }
        assertEquals(messages.size * 3, kept, "a known message costs no frames")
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
