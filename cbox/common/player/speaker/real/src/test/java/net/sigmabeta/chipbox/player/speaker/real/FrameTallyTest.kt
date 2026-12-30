package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals

internal class FrameTallyTest {

    @Test
    fun `frames add up until they are taken`() {
        val tally = FrameTally()
        tally.add(100, tally.mark())
        tally.add(20, tally.mark())
        assertEquals(120L, tally.take())
        assertEquals(0L, tally.take())
    }

    @Test
    fun `frames of a render that was held up across a take don't go to the next count`() {
        val tally = FrameTally()
        val mark = tally.mark()
        assertEquals(0L, tally.take())
        tally.add(100, mark)
        tally.add(7, tally.mark())
        assertEquals(7L, tally.take())
    }

    @Test
    fun `it goes on after the takes have used up their bits`() {
        val tally = FrameTally()
        repeat((1 shl 24) + 1) { tally.take() }
        tally.add(5, tally.mark())
        assertEquals(5L, tally.take())
    }
}
