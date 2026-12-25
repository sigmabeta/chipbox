package net.sigmabeta.chipbox.player.common

import kotlin.test.Test
import kotlin.test.assertEquals

class LoopLengthTest {

    @Test
    fun `two repeats is the minimum`() {
        assertEquals(50_000, loopPlayLengthMs(10.0, 20.0))
    }

    @Test
    fun `more repeats are added until the total reaches 45 seconds`() {
        assertEquals(52_000, loopPlayLengthMs(2.0, 10.0))
    }

    @Test
    fun `a total landing exactly on 45 seconds keeps that repeat count`() {
        assertEquals(45_000, loopPlayLengthMs(5.0, 10.0))
    }

    @Test
    fun `a zero intro repeats the loop to 45 seconds`() {
        assertEquals(50_000, loopPlayLengthMs(0.0, 10.0))
    }

    @Test
    fun `a fractional loop length rounds only the final total`() {
        assertEquals(57_236, loopPlayLengthMs(1.2345, 14.0003))
    }
}
