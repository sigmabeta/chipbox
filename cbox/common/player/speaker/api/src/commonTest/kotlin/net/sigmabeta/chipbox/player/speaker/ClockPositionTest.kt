package net.sigmabeta.chipbox.player.speaker

import kotlin.test.Test
import kotlin.test.assertEquals

class ClockPositionTest {

    @Test
    fun `the position runs with the clock however far ahead buffers are queued`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.0)
        position.onBuffer(trackId = 1L, frameIndex = 48_000L, MINUTE, RATE, nowSeconds = 10.0)

        assertEquals(2_500L, position.positionMs(nowSeconds = 12.5))
    }

    @Test
    fun `another track starts from its own beginning`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.0)
        position.onBuffer(trackId = 2L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 70.0)

        assertEquals(1_000L, position.positionMs(nowSeconds = 71.0))
    }

    @Test
    fun `the same track starting over starts from its beginning`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.0)
        position.onBuffer(trackId = 1L, frameIndex = 2_048L, MINUTE - 2_048, RATE, nowSeconds = 10.1)
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 70.0)

        assertEquals(1_000L, position.positionMs(nowSeconds = 71.0))
    }

    @Test
    fun `after a flush the position is that of the next buffer`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.0)
        position.onFlush()
        position.onBuffer(trackId = 1L, frameIndex = RATE * 30L, MINUTE, RATE, nowSeconds = 20.0)

        assertEquals(31_000L, position.positionMs(nowSeconds = 21.0))
    }

    @Test
    fun `a track queued behind another starts once that one has played out`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, RATE, RATE, nowSeconds = 10.0)
        position.onBuffer(trackId = 2L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.2)

        assertEquals(0L, position.positionMs(nowSeconds = 10.5))
        assertEquals(0L, position.positionMs(nowSeconds = 11.0))
        assertEquals(1_000L, position.positionMs(nowSeconds = 12.0))
    }

    @Test
    fun `the time a queue was dry for is not counted`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, RATE, RATE, nowSeconds = 10.0)
        // The main thread was busy for 4 s, and then fills the queue at once.
        assertEquals(1_000L, position.positionMs(nowSeconds = 14.0))
        position.onBuffer(trackId = 1L, frameIndex = RATE.toLong(), RATE, RATE, nowSeconds = 14.0)
        position.onBuffer(trackId = 1L, frameIndex = 2L * RATE, RATE, RATE, nowSeconds = 14.0)

        assertEquals(1_000L, position.positionMs(nowSeconds = 14.0))
        assertEquals(2_500L, position.positionMs(nowSeconds = 15.5))
    }

    @Test
    fun `a replaced clock keeps the position until the next buffer`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 100.0)
        position.onClockReplaced(lastSeconds = 130.0)

        assertEquals(30_000L, position.positionMs(nowSeconds = 0.0))
        assertEquals(30_000L, position.positionMs(nowSeconds = 200.0))
        position.onBuffer(trackId = 1L, frameIndex = 31L * RATE, MINUTE, RATE, nowSeconds = 0.5)
        assertEquals(32_000L, position.positionMs(nowSeconds = 1.5))
    }

    @Test
    fun `the position stops at the end of what was queued`() {
        val position = ClockPosition()
        position.onBuffer(trackId = 1L, frameIndex = 0L, RATE, RATE, nowSeconds = 10.0)
        position.onBuffer(trackId = 1L, frameIndex = RATE.toLong(), RATE, RATE, nowSeconds = 10.0)

        assertEquals(1_500L, position.positionMs(nowSeconds = 11.5))
        assertEquals(2_000L, position.positionMs(nowSeconds = 13.0))
    }

    @Test
    fun `there is no position before the first buffer nor after a reset`() {
        val position = ClockPosition()
        assertEquals(0L, position.positionMs(nowSeconds = 5.0))
        position.onBuffer(trackId = 1L, frameIndex = 0L, MINUTE, RATE, nowSeconds = 10.0)
        position.reset()

        assertEquals(0L, position.positionMs(nowSeconds = 20.0))
    }

    private companion object {
        const val RATE = 44_100
        const val MINUTE = 60 * RATE
    }
}
