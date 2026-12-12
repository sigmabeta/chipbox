package net.sigmabeta.chipbox

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The endpoint the build's `telemetry.properties` asset supplies, and the blank (no-op) cases. */
class AndroidTelemetryConfigTest {

    @Test
    fun `the asset supplies the url and the token`() {
        val endpoint = AndroidTelemetryConfig.endpoint("token=abc\nurl=https://collector.example.com/v1/logs\n")

        assertEquals("https://collector.example.com/v1/logs", endpoint.url)
        assertEquals("abc", endpoint.token)
    }

    @Test
    fun `a missing asset means Telemetry is not configured`() {
        assertTrue(AndroidTelemetryConfig.endpoint(null as String?).isBlank)
    }

    @Test
    fun `blank values mean Telemetry is not configured`() {
        assertTrue(AndroidTelemetryConfig.endpoint("token=\nurl=\n").isBlank)
    }
}
