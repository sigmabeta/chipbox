package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

private const val PSF_HEADER_SIZE = 16

/** A PSF container, whose [version] says which console it is for, around an uncompressed [program]. */
internal fun psfFile(
    version: Int,
    reserved: ByteArray = ByteArray(0),
    program: ByteArray = ByteArray(0),
): ByteArray {
    val compressed = if (program.isEmpty()) program else deflate(program)
    return ByteBuffer.allocate(PSF_HEADER_SIZE + reserved.size + compressed.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("PSF".toByteArray(Charsets.US_ASCII)).put(version.toByte())
        .putInt(reserved.size)
        .putInt(compressed.size)
        .putInt(CRC32().apply { update(compressed) }.value.toInt())
        .put(reserved)
        .put(compressed)
        .array()
}

internal fun deflate(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
    DeflaterOutputStream(out).use { it.write(bytes) }
}.toByteArray()
