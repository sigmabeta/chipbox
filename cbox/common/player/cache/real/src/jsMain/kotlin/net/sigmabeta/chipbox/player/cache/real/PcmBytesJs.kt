package net.sigmabeta.chipbox.player.cache.real

// A Kotlin/JS ShortArray is an Int16Array and a ByteArray an Int8Array, so on a little-endian
// host (every browser in practice; checked once) the cache's byte layout is the samples' own
// memory: encoding is a view and decoding one typed-array copy, instead of a loop per sample.

private val littleEndianHost: Boolean =
    js("new Int8Array(new Int16Array([1]).buffer)[0] === 1").unsafeCast<Boolean>()

internal actual fun littleEndianBytesOf(shorts: ShortArray, shortCount: Int): ByteArray {
    if (!littleEndianHost) return encodeLittleEndianPortable(shorts, shortCount)
    val samples = shorts.asDynamic()
    val byteCount = shortCount * BYTES_PER_SAMPLE
    return js("new Int8Array(samples.buffer, samples.byteOffset, byteCount)").unsafeCast<ByteArray>()
}

internal actual fun decodeLittleEndianShorts(bytes: ByteArray, shortCount: Int, into: ShortArray) {
    val source = bytes.asDynamic()
    // An Int16Array view needs an even byte offset; a fresh ByteArray always has offset 0.
    if (!littleEndianHost || (source.byteOffset as Int) % BYTES_PER_SAMPLE != 0) {
        decodeLittleEndianPortable(bytes, shortCount, into)
        return
    }
    val target = into.asDynamic()
    js("target.set(new Int16Array(source.buffer, source.byteOffset, shortCount))")
}
