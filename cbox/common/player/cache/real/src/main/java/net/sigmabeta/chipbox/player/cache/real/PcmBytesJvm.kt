package net.sigmabeta.chipbox.player.cache.real

internal actual fun littleEndianBytesOf(shorts: ShortArray, shortCount: Int): ByteArray =
    encodeLittleEndianPortable(shorts, shortCount)

internal actual fun decodeLittleEndianShorts(bytes: ByteArray, shortCount: Int, into: ShortArray) =
    decodeLittleEndianPortable(bytes, shortCount, into)
