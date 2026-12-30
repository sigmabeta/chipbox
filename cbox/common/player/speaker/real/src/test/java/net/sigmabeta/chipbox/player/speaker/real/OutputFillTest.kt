package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TestTimeSource
import net.sigmabeta.sage.audio.output.fake.FakeAudioOutput

internal class OutputFillTest {
    private val fill = OutputFill(ringFrames = 4_096, maxStartFrames = 12_288, TestTimeSource())

    @Test
    fun `the largest bursts are assumed until a stream is open`() {
        assertEquals(12_288, fill.framesToStart(48_000))
        assertEquals(6 * 1_604, fill.framesToStart(32_000), "a burst lasts as long at any rate")
    }

    @Test
    fun `an empty output gets four bursts and two for the device`() {
        fill.opened(outputWith(burst = 1_922, rate = 48_000))
        assertEquals(6 * 1_922, fill.framesToStart(48_000))
        assertEquals(6 * 1_922, fill.framesToRefill(48_000))
        assertEquals(6 * 961, fill.framesToStart(24_000))
    }

    @Test
    fun `an output that kept its audio gets less but always a full ring`() {
        fill.opened(outputWith(burst = 1_922, rate = 48_000))
        assertEquals(4 * 1_922, fill.framesToResume(48_000))
        fill.opened(outputWith(burst = 192, rate = 48_000))
        assertEquals(4_096, fill.framesToResume(48_000))
    }

    @Test
    fun `small bursts still get the 10 ms that the output keeps at least`() {
        fill.opened(outputWith(burst = 96, rate = 48_000))
        assertEquals(480 + 2 * 96, fill.framesToStart(48_000))
    }

    @Test
    fun `without a fill for the start any audio will do and a refill stays within the ring`() {
        val desktop = OutputFill(ringFrames = 2_048, maxStartFrames = 0, TestTimeSource())
        assertEquals(0, desktop.framesToStart(48_000))
        assertEquals(2_048, desktop.framesToRefill(48_000))
        assertEquals(2_048, desktop.framesToResume(48_000))
        assertEquals(2_048, desktop.capacityFrames)
    }

    private fun outputWith(burst: Int, rate: Int) =
        FakeAudioOutput(renderer = { _, frames -> frames }, sampleRate = rate, framesPerBurst = burst)
}
