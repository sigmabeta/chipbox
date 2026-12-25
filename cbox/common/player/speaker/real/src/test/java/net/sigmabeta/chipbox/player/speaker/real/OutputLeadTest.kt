package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.fake.FakeAudioOutput

internal class OutputLeadTest {
    private val lead = OutputLead()

    @Test
    fun `frames that a flush counted as played do not end the measurement before the output was full`() {
        val output = CountingOutput(countsFlushed = true)
        lead.restart(0L)
        // Flushed twice while a desktop line of 2,560 frames is still being filled.
        output.render(1_000)
        lead.flush(output)
        output.render(512)
        lead.flush(output)

        output.render(2_560)
        lead.measure(output)
        assertTrue(lead.frames >= 2_560L, "measured ${lead.frames}")
    }

    @Test
    fun `a flush after the output has played what it was filled with ends the measurement`() {
        val output = CountingOutput(countsFlushed = false)
        lead.restart(0L)
        output.render(600)
        lead.measure(output)
        output.play(600)
        output.render(600)
        lead.flush(output)

        output.render(400)
        lead.measure(output)
        assertEquals(600L, lead.frames)
    }

    private inner class CountingOutput(
        private val countsFlushed: Boolean,
    ) : AudioOutput by FakeAudioOutput({ _, frames -> frames }) {
        override var framesPlayed = 0L
        private var queued = 0L

        fun render(frames: Int) {
            lead.onRender(frames)
            queued += frames
        }

        fun play(frames: Int) {
            queued -= frames
            framesPlayed += frames
        }

        override fun flush() {
            if (countsFlushed) framesPlayed += queued
            queued = 0L
        }
    }
}
