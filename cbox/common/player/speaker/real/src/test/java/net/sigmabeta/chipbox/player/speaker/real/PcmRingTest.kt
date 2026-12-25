package net.sigmabeta.chipbox.player.speaker.real

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal class PcmRingTest {

    @Test
    fun `offer copies what fits and read returns frames in order as floats`() {
        val ring = PcmRing(capacityFrames = 4, channels = 2)
        val source = shortArrayOf(1, -1, 2, -2, 3, -3, 4, -4, 5, -5, 6, -6)

        assertEquals(4, ring.offer(source, offsetFrames = 0, frames = 6), "only four frames fit")
        assertEquals(0, ring.offer(source, offsetFrames = 4, frames = 2), "a full ring takes nothing")

        val target = FloatArray(6)
        assertEquals(3, ring.read(target, frames = 3))
        assertEquals(
            listOf(1, -1, 2, -2, 3, -3).map { PcmRing.toFloat(it.toShort()) },
            target.toList(),
        )
    }

    @Test
    fun `writes and reads wrap around the end of the storage`() {
        val ring = PcmRing(capacityFrames = 3, channels = 2)
        val read = FloatArray(6)
        val written = mutableListOf<Short>()
        val readBack = mutableListOf<Float>()
        var next: Short = 1
        repeat(5) {
            val chunk = ShortArray(4) { next++ }
            written += chunk.toList()
            assertEquals(2, ring.offer(chunk, 0, 2))
            val count = ring.read(read, 2)
            readBack += read.take(count * 2)
        }
        assertEquals(written.map { PcmRing.toFloat(it) }, readBack)
    }

    @Test
    fun `a short read returns only the frames queued`() {
        val ring = PcmRing(capacityFrames = 8, channels = 2)
        ring.offer(shortArrayOf(7, 8), 0, 1)
        assertEquals(1, ring.read(FloatArray(16), 8))
        assertEquals(0, ring.read(FloatArray(16), 8))
    }

    @Test
    fun `clear drops queued frames and makes room`() {
        val ring = PcmRing(capacityFrames = 2, channels = 2)
        ring.offer(ShortArray(4) { 9 }, 0, 2)
        assertFalse(ring.awaitSpace(timeoutNanos = 1_000_000L), "a full ring has no room")
        ring.clear()
        assertEquals(0, ring.bufferedFrames)
        assertTrue(ring.awaitSpace(timeoutNanos = 1_000_000L))
    }

    @Test
    fun `the float scale round-trips through the desktop output's 16-bit conversion`() {
        // DesktopAudioOutput encodes with round(clamp(f) * 32767). Every 16-bit value but -32768
        // must come back unchanged, so the desktop path stays bit-exact.
        for (value in Short.MIN_VALUE + 1..Short.MAX_VALUE) {
            val float = PcmRing.toFloat(value.toShort())
            val back = (float.coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt()
            assertEquals(value, back, "sample $value")
        }
        val min = (PcmRing.toFloat(Short.MIN_VALUE).coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt()
        assertEquals(-Short.MAX_VALUE.toInt(), min)
    }
}
