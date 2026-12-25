package net.sigmabeta.chipbox.player.cache.real

import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * The cache file stores samples as little-endian 16-bit values. JS encodes and decodes through
 * typed-array views and the JVM through a loop; both must produce exactly this layout.
 */
class PcmBytesTest {

    private val samples = shortArrayOf(0x1234, -1, Short.MIN_VALUE, Short.MAX_VALUE, 0, 0x00FF, -0x100)
    private val bytes = byteArrayOf(
        0x34, 0x12,
        -1, -1,
        0x00, -0x80,
        -1, 0x7F,
        0x00, 0x00,
        -1, 0x00,
        0x00, -1,
    )

    @Test
    fun encodesLittleEndian() {
        assertContentEquals(bytes, littleEndianBytesOf(samples, samples.size).copyOf())
    }

    @Test
    fun encodesOnlyTheRequestedSamples() {
        assertContentEquals(bytes.copyOf(6), littleEndianBytesOf(samples, 3).copyOf())
    }

    @Test
    fun decodesLittleEndian() {
        val into = ShortArray(samples.size + 2) { 99 }
        decodeLittleEndianShorts(bytes, samples.size, into)
        assertContentEquals(samples + shortArrayOf(99, 99), into)
    }

    @Test
    fun roundTripsEveryValue() {
        val all = ShortArray(65_536) { (it - 32_768).toShort() }
        val back = ShortArray(all.size)
        decodeLittleEndianShorts(littleEndianBytesOf(all, all.size).copyOf(), all.size, back)
        assertContentEquals(all, back)
    }
}
