package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.analytics.http.TelemetryValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RealChipboxTelemetryTest {
    private val sink = RecordingSink()

    @Test
    fun `app_open is recorded when consent is on`() {
        telemetry(consent = true).recordAppOpen()

        assertEquals(listOf("app_open"), sink.events.map { it.name })
        assertEquals(emptyMap(), sink.events.single().attributes)
    }

    @Test
    fun `app_open is not recorded when consent is off`() {
        telemetry(consent = false).recordAppOpen()

        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun `screen_view carries the route key's simple class name and nothing else`() {
        val telemetry = telemetry(consent = true)

        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(GameDetail(id = 4242))
        telemetry.recordScreenView(TracksForArtist(artistId = 7, artistName = "Secret Name"))

        assertEquals(listOf("screen_view", "screen_view", "screen_view"), sink.events.map { it.name })
        assertEquals(
            listOf(
                mapOf("screen" to TelemetryValue.Text("Settings")),
                mapOf("screen" to TelemetryValue.Text("GameDetail")),
                mapOf("screen" to TelemetryValue.Text("TracksForArtist")),
            ),
            sink.events.map { it.attributes },
        )
        val sent = sink.events.joinToString { it.toString() }
        listOf("4242", "Secret Name", "id=", "artistId").forEach { arg ->
            assertTrue(arg !in sent, "a route argument was sent: $arg in $sent")
        }
    }

    @Test
    fun `a screen equal to the previous one is not sent again`() {
        val telemetry = telemetry(consent = true)

        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(GameDetail(id = 1))
        telemetry.recordScreenView(GameDetail(id = 2))
        telemetry.recordScreenView(Settings)

        assertEquals(
            listOf("Settings", "GameDetail", "Settings"),
            sink.events.map { (it.attributes.getValue("screen") as TelemetryValue.Text).value },
        )
    }

    @Test
    fun `screen_view is not recorded when consent is off`() {
        val consent = FakeTelemetryConsent(initial = false)
        val telemetry = RealChipboxTelemetry(sink, consent)

        telemetry.recordScreenView(Settings)
        consent.setEnabled(true)
        telemetry.recordScreenView(Settings)

        assertEquals(1, sink.events.size)
    }

    private fun telemetry(consent: Boolean) = RealChipboxTelemetry(sink, FakeTelemetryConsent(initial = consent))

    private data object Settings

    private data class GameDetail(val id: Long)

    private data class TracksForArtist(val artistId: Long, val artistName: String)

    private class RecordingSink : TelemetrySink {
        val events = mutableListOf<TelemetryEvent>()

        override fun record(event: TelemetryEvent) {
            events += event
        }
    }
}
