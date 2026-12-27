package net.sigmabeta.chipbox.player.common

import kotlin.test.Test
import kotlin.test.assertEquals

class LoopLengthTest {

    @Test
    fun `two loops are the minimum`() {
        assertEquals(50_000, loopPlayLengthMs(10.0, 20.0))
        assertEquals(162_000, loopPlayLengthMs(2.0, 80.0))
    }

    @Test
    fun `a third loop is added when two don't reach 45 seconds`() {
        assertEquals(47_000, loopPlayLengthMs(2.0, 15.0))
        assertEquals(62_997, loopPlayLengthMs(0.0, 20.999))
    }

    @Test
    fun `there are never more than three loops however short the total is`() {
        assertEquals(14_450, loopPlayLengthMs(3.2, 3.75))
        assertEquals(3_000, loopPlayLengthMs(0.0, 1.0))
    }

    @Test
    fun `a total of exactly 45 seconds is enough`() {
        assertEquals(45_000, loopPlayLengthMs(5.0, 20.0))
        assertEquals(45_000, loopPlayLengthMs(0.0, 22.5))
        assertEquals(45_000, loopPlayLengthMs(0.0, 15.0))
    }

    @Test
    fun `a fractional loop length rounds only the final total`() {
        assertEquals(43_235, loopPlayLengthMs(1.2345, 14.0003))
    }

    @Test
    fun `the next loop end is the first at or after a position`() {
        assertEquals(24_000, nextLoopEndMs(2.0, 22.0, positionMs = 0))
        assertEquals(68_000, nextLoopEndMs(2.0, 22.0, positionMs = 46_001))
        assertEquals(68_000, nextLoopEndMs(2.0, 22.0, positionMs = 68_000))
        assertEquals(90_000, nextLoopEndMs(2.0, 22.0, positionMs = 68_001))
        assertEquals(14_450, nextLoopEndMs(3.2, 3.75, positionMs = 14_450))
    }
}
