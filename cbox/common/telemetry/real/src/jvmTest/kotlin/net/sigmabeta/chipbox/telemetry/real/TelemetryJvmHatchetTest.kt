package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TelemetryJvmHatchetTest {
    private val telemetry = FakeChipboxTelemetry()
    private val hatchet = TelemetryJvmHatchet(
        fallbackTag = "Chipbox",
        forwarder = TelemetryErrorForwarder().apply { attach(telemetry) },
        enabled = false,
    )

    @Test
    fun `an error keeps the calling class as its tag and becomes an error Event under it`() {
        hatchet.e("Failed to read /home/alice/track.spc")

        assertEquals("TelemetryJvmHatchetTest", hatchet.recentErrors.single().tag)
        assertEquals(
            listOf<FakeChipboxTelemetry.Call>(
                FakeChipboxTelemetry.Call.Error("TelemetryJvmHatchetTest", "Failed to read track.spc"),
            ),
            telemetry.calls,
        )
    }

    @Test
    fun `below error level nothing is sent`() {
        hatchet.w("Slow read")
        hatchet.i("Started")

        assertTrue(telemetry.calls.isEmpty())
    }

    @Test
    fun `the unforwarded view keeps the tag and the error ring but sends nothing`() {
        hatchet.withoutTelemetry().e("Telemetry send failed: 503")

        assertEquals("TelemetryJvmHatchetTest", hatchet.recentErrors.single().tag)
        assertTrue(telemetry.calls.isEmpty())
    }
}
