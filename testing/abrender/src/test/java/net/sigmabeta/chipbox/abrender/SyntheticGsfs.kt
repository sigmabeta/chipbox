package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/** Tiny GSFs for the GBA core, built in memory from hand-assembled ARM code. */
internal object SyntheticGsfs {
    /** Restarts a square wave for ever, adding [step] to its frequency each time. */
    fun square(step: Int): ByteArray = gsf(
        0xE3A00301, // mov  r0, #0x04000000
        0xE3A01080, // mov  r1, #0x80
        0xE1C018B4, // strh r1, [r0, #0x84]: sound on
        0xE3A01C11, // mov  r1, #0x1100
        0xE3811077, // orr  r1, r1, #0x77
        0xE1C018B0, // strh r1, [r0, #0x80]: channel 1 to both sides
        0xE3A01002, // mov  r1, #2
        0xE1C018B2, // strh r1, [r0, #0x82]: full volume
        0xE3A01A0F, // mov  r1, #0xF000
        0xE3811080, // orr  r1, r1, #0x80
        0xE1C016B2, // strh r1, [r0, #0x62]: loudest envelope, 50% duty
        0xE3A02000, // mov  r2, #0
        0xE2822000 + step, // loop: add r2, r2, #step
        0xE20220FF, // and  r2, r2, #0xFF
        0xE3821C84, // orr  r1, r2, #0x8400
        0xE1C016B4, // strh r1, [r0, #0x64]: restart at this frequency
        0xE3A03901, // mov  r3, #0x4000
        0xE2533001, // wait: subs r3, r3, #1
        0x1AFFFFFD, // bne  wait
        0xEAFFFFF7, // b    loop
    )

    /** Does nothing for ever, so it is silent but healthy. */
    fun silent(): ByteArray = gsf(0xEAFFFFFE) // b .

    /** Runs into opcodes that are not instructions, like a GSF that has jumped into empty memory. */
    fun derailed(): ByteArray = gsf(
        0xE710B710, // an undefined instruction
        0xEAFFFFFD, // b back to it
    )

    /** A GSF whose ROM runs [code]. */
    private fun gsf(vararg code: Long): ByteArray {
        val rom = ByteBuffer.allocate(GSF_HEADER_SIZE + ROM_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(ROM_ADDRESS) // entry
            .putInt(ROM_ADDRESS) // load address
            .putInt(ROM_SIZE)
            .putInt(BRANCH_TO_CODE)
            .put(GSF_HEADER_SIZE + 0xB2, 0x96.toByte()) // marks a GBA cartridge
        rom.position(GSF_HEADER_SIZE + CODE_OFFSET)
        code.forEach { rom.putInt(it.toInt()) }

        val compressed = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(rom.array()) }
        }.toByteArray()
        return ByteBuffer.allocate(PSF_HEADER_SIZE + compressed.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("PSF".toByteArray(Charsets.US_ASCII)).put(GSF_VERSION)
            .putInt(0) // reserved area
            .putInt(compressed.size)
            .putInt(CRC32().apply { update(compressed) }.value.toInt())
            .put(compressed)
            .array()
    }

    private const val PSF_HEADER_SIZE = 16
    private const val GSF_HEADER_SIZE = 12
    private const val GSF_VERSION: Byte = 0x22
    private const val ROM_ADDRESS = 0x08000000
    private const val ROM_SIZE = 0x200
    private const val CODE_OFFSET = 0xC0
    private const val BRANCH_TO_CODE = 0xEA00002E.toInt()
}
