package net.sigmabeta.chipbox.utils

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RarTest {

    @Test
    fun `looping archive returns`() {
        // GHSA-h9h9-2rmf-rvhp: junrar 7.5.5 loops forever on this crafted archive.
        val failure = AtomicReference<Throwable?>()
        val worker = thread(isDaemon = true, name = "unrar-looping-archive") {
            try {
                unrar(hexToBytes(LOOPING_ARCHIVE_HEX))
            } catch (t: Throwable) {
                failure.set(t)
            }
        }

        worker.join(5_000)

        assertFalse(worker.isAlive, "unrar did not return within 5 s")
        assertNull(failure.get(), "unrar threw ${failure.get()}")
    }

    @Test
    fun `stored member claiming Int MAX unpacked size returns without throwing`() {
        val archive = rar4Archive(
            listOf(
                Rar4Member(
                    name = "bomb.spc",
                    data = byteArrayOf(0x41),
                    unpackedSize = Int.MAX_VALUE,
                    // Does not match the data byte, so junrar reports the CRC mismatch.
                    fileCrc = 0,
                ),
            ),
        )

        assertNull(unrar(archive), "a short member claiming a huge size must be rejected cleanly")
    }

    @Test
    fun `rar5 archive claiming a 1 GiB dictionary returns null`() {
        val archive = rar5HugeDictionaryArchive()

        assertNull(
            unrar(archive),
            "expected null for a 1 GiB RAR5 dictionary, got ${unrar(archive)?.map { it.name }}",
        )
    }

    @Test
    fun `archive with an unusable middle header returns null`() {
        val archive = rar4Archive(
            listOf(
                Rar4Member("01.spc", byteArrayOf(1, 2)),
                Rar4Member("02.spc", byteArrayOf(3, 4)),
                Rar4Member("03.spc", byteArrayOf(5, 6)),
            ),
            damagedMiddle = true,
        )

        val entries = unrar(archive)
        assertNull(entries, "expected null, got ${entries?.map { it.name }}")
    }

    @Test
    fun `stored members extract with the same names order and bytes`() {
        val members = listOf(
            Rar4Member("02 Second.spc", byteArrayOf(0x10, 0x20)),
            Rar4Member("01 First.spc", byteArrayOf(0x30)),
            Rar4Member("03 Third.spc", "third".encodeToByteArray()),
        )

        val entries = assertNotNull(unrar(rar4Archive(members)))

        assertEquals(listOf("02 Second.spc", "01 First.spc", "03 Third.spc"), entries.map { it.name })
        for ((member, entry) in members.zip(entries)) {
            assertTrue(member.data.contentEquals(entry.bytes), "bytes differ for ${member.name}")
        }
    }
}

private data class Rar4Member(
    val name: String,
    val data: ByteArray,
    val unpackedSize: Int = data.size,
    val fileCrc: Int = crc32(data),
)

/**
 * A minimal RAR4 archive of stored members with real header CRCs. [damagedMiddle] inserts an
 * unrecognised block before the second member: junrar skips it and records it as a header failure.
 */
private fun rar4Archive(entries: List<Rar4Member>, damagedMiddle: Boolean = false): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
    out.writeRar4Header(type = 0x73, flags = 0, body = ByteArray(6))

    entries.forEachIndexed { index, member ->
        if (damagedMiddle && index == 1) {
            out.writeRar4Header(type = 0x60, flags = 0, body = ByteArray(0))
        }
        out.writeRar4Header(type = 0x74, flags = 0x8000, body = member.headerBody())
        out.write(member.data)
    }

    out.writeRar4Header(type = 0x7B, flags = 0x4000, body = ByteArray(0))
    return out.toByteArray()
}

private fun Rar4Member.headerBody(): ByteArray {
    val nameBytes = name.encodeToByteArray()
    return ByteArrayOutputStream().apply {
        writeLe32(data.size) // packed size
        writeLe32(unpackedSize)
        write(0) // MS-DOS host
        writeLe32(fileCrc)
        writeLe32(0) // DOS timestamp
        write(20) // unpack version 2.0
        write(0x30) // stored, no compression
        writeLe16(nameBytes.size)
        writeLe32(0x20) // archive attribute
        write(nameBytes)
    }.toByteArray()
}

private fun ByteArrayOutputStream.writeRar4Header(type: Int, flags: Int, body: ByteArray) {
    val payload = ByteArrayOutputStream().apply {
        write(type)
        writeLe16(flags)
        writeLe16(7 + body.size)
        write(body)
    }.toByteArray()
    val crc = CRC32().apply { update(payload) }.value.toInt() and 0xFFFF
    writeLe16(crc)
    write(payload)
}

/** A RAR5 archive whose compressed member claims a 1 GiB dictionary and carries junk data. */
private fun rar5HugeDictionaryArchive(): ByteArray {
    val name = "packed.spc".encodeToByteArray()
    val junk = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
    val mainFields = ByteArrayOutputStream().apply {
        writeVint(0) // archive flags
    }.toByteArray()
    val main = rar5Block(type = 1, flags = 0, dataSize = null, fields = mainFields)
    val fileFields = ByteArrayOutputStream().apply {
        writeVint(0x0004) // FHFL_CRC32
        writeVint(16) // unpacked size
        writeVint(0x20) // file attributes
        writeLe32(0) // CRC32 of the empty output
        writeVint((13 shl 10) or (1 shl 7)) // RAR5: method 1, dictionary 0x20000 << 13 = 1 GiB
        writeVint(1) // Unix host
        writeVint(name.size)
        write(name)
    }.toByteArray()
    val file = rar5Block(type = 2, flags = 0x0002, dataSize = junk.size, fields = fileFields)
    val endFields = ByteArrayOutputStream().apply {
        writeVint(0) // end flags
    }.toByteArray()
    val end = rar5Block(type = 5, flags = 0, dataSize = null, fields = endFields)

    return ByteArrayOutputStream().apply {
        write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))
        write(main)
        write(file)
        write(junk)
        write(end)
    }.toByteArray()
}

private fun rar5Block(type: Int, flags: Int, dataSize: Int?, fields: ByteArray): ByteArray {
    val inner = ByteArrayOutputStream().apply {
        writeVint(type)
        writeVint(flags)
        if (dataSize != null) {
            writeVint(dataSize)
        }
        write(fields)
    }.toByteArray()
    val tail = ByteArrayOutputStream().apply {
        writeVint(inner.size)
        write(inner)
    }.toByteArray()
    val crc = CRC32().apply { update(tail) }.value.toInt()
    return ByteArrayOutputStream().apply {
        writeLe32(crc)
        write(tail)
    }.toByteArray()
}

private fun ByteArrayOutputStream.writeVint(value: Int) {
    var remaining = value
    while (remaining >= 0x80) {
        write((remaining and 0x7F) or 0x80)
        remaining = remaining ushr 7
    }
    write(remaining)
}

private fun ByteArrayOutputStream.writeLe16(value: Int) {
    write(value and 0xFF)
    write((value ushr 8) and 0xFF)
}

private fun ByteArrayOutputStream.writeLe32(value: Int) {
    write(value and 0xFF)
    write((value ushr 8) and 0xFF)
    write((value ushr 16) and 0xFF)
    write((value ushr 24) and 0xFF)
}

private fun crc32(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

private fun hexToBytes(hex: String): ByteArray =
    ByteArray(hex.length / 2) { index ->
        hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

private const val LOOPING_ARCHIVE_HEX =
    "526172211a0700cf907300000d00000000000000b5507420802b001b0000" +
        "000800000002000000006e03633d1d350b002000000041535f564d5f312e" +
        "42494e0800c00000000000000ca108ff7348ffb612004048080020010030" +
        "c43d7b00400700"
