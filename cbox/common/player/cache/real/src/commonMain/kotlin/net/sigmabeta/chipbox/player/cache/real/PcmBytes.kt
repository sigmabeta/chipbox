package net.sigmabeta.chipbox.player.cache.real

/**
 * The first [shortCount] samples of [shorts] as the cache file's little-endian bytes.
 *
 * On JS the result is a view of [shorts]' own memory, not a copy (a Kotlin/JS `ShortArray` is an
 * `Int16Array`, already little-endian on every browser), so use it before [shorts] changes. Other
 * platforms return a new array.
 */
internal expect fun littleEndianBytesOf(shorts: ShortArray, shortCount: Int): ByteArray

/** Decodes [shortCount] little-endian samples from the start of [bytes] into [into]. */
internal expect fun decodeLittleEndianShorts(bytes: ByteArray, shortCount: Int, into: ShortArray)

/** The portable encoding: what every platform falls back to. */
internal fun encodeLittleEndianPortable(shorts: ShortArray, shortCount: Int): ByteArray {
    val bytes = ByteArray(shortCount * BYTES_PER_SAMPLE)
    for (i in 0 until shortCount) {
        val sample = shorts[i].toInt()
        bytes[i * BYTES_PER_SAMPLE] = (sample and BYTE_MASK).toByte()
        bytes[i * BYTES_PER_SAMPLE + 1] = ((sample shr BITS_PER_BYTE) and BYTE_MASK).toByte()
    }
    return bytes
}

/** The portable decoding: what every platform falls back to. */
internal fun decodeLittleEndianPortable(bytes: ByteArray, shortCount: Int, into: ShortArray) {
    for (i in 0 until shortCount) {
        val lo = bytes[i * BYTES_PER_SAMPLE].toInt() and BYTE_MASK
        val hi = bytes[i * BYTES_PER_SAMPLE + 1].toInt() and BYTE_MASK
        into[i] = ((hi shl BITS_PER_BYTE) or lo).toShort()
    }
}

internal const val BYTES_PER_SAMPLE = 2
private const val BYTE_MASK = 0xFF
private const val BITS_PER_BYTE = 8
