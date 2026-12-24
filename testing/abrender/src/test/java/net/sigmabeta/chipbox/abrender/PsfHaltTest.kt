package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import net.sigmabeta.chipbox.player.emulators.psf.PsfEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pins the PSF core's clean-halt contract.
 *
 * A halted core must report zero frames on every later read and leave the caller's buffer alone,
 * instead of claiming a full buffer of whatever it still held. The read in which the core halts
 * must still return the frames it managed to render before the halt.
 *
 * The halting PSF1 program writes the HLE virtual-quit record (`type = 1`) to the emulator's
 * emucall register after a short delay loop. The looping PSF1 program jumps to itself forever.
 * The PSF2 has an empty filesystem archive, so its deferred boot cannot find `psf2.irx`; the PS2
 * pump renders one frame before the boot dispatch halts it. (The render layer reports a halt
 * before any audio as the shared no-audio failure; this test pins the core's stop contract.)
 */
class PsfHaltTest {
    private lateinit var workDir: File

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("psf-halt-").toFile()
        PsfEmulator.loadNativeLib()
    }

    @After
    fun tearDown() {
        PsfEmulator.teardownInternal()
        workDir.deleteRecursively()
    }

    @Test
    fun `a halted PSF1 core reports zero frames and leaves the buffer untouched`() {
        val track = File(workDir, "halt.psf").apply { writeBytes(psf1File(haltProgram())) }

        PsfEmulator.loadTrackInternal(track.absolutePath)
        assertNull("load error", PsfEmulator.getLastError())

        val buffer = ShortArray(FRAMES * 2) { MARKER }
        val haltingFrames = PsfEmulator.generateBufferInternal(buffer, FRAMES)
        assertTrue(
            "expected the core to halt part-way through the buffer, got $haltingFrames frames",
            haltingFrames in 1 until FRAMES
        )
        assertNull("a clean halt is not an error", PsfEmulator.getLastError())

        repeat(2) {
            buffer.fill(MARKER)
            val frames = PsfEmulator.generateBufferInternal(buffer, FRAMES)
            assertEquals("a halted core must report zero frames", 0, frames)
            assertTrue("a halted core must not touch the buffer", buffer.all { it == MARKER })
            assertNull("a clean halt is not an error", PsfEmulator.getLastError())
        }
    }

    @Test
    fun `a looping PSF1 core keeps producing full buffers`() {
        val track = File(workDir, "loop.psf").apply { writeBytes(psf1File(loopProgram())) }

        PsfEmulator.loadTrackInternal(track.absolutePath)
        assertNull("load error", PsfEmulator.getLastError())

        repeat(3) {
            val buffer = ShortArray(FRAMES * 2) { MARKER }
            val frames = PsfEmulator.generateBufferInternal(buffer, FRAMES)
            assertEquals(FRAMES, frames)
            assertNull("a looping core is not an error", PsfEmulator.getLastError())
        }
    }

    @Test
    fun `a PSF2 core that cannot boot halts cleanly`() {
        val track = File(workDir, "no-boot.psf2").apply { writeBytes(emptyPsf2File()) }

        PsfEmulator.loadTrackInternal(track.absolutePath)
        assertNull("load error", PsfEmulator.getLastError())

        val buffer = ShortArray(FRAMES * 2) { MARKER }
        val bootFrames = PsfEmulator.generateBufferInternal(buffer, FRAMES)
        assertTrue(
            "expected fewer than $FRAMES frames from a core that cannot boot, got $bootFrames",
            bootFrames in 0 until FRAMES
        )
        assertNull("a boot failure is a clean halt, not an error", PsfEmulator.getLastError())

        buffer.fill(MARKER)
        assertEquals(0, PsfEmulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("a halted core must not touch the buffer", buffer.all { it == MARKER })
        assertNull("a boot failure is a clean halt, not an error", PsfEmulator.getLastError())
    }

    /**
     * Delays for about 16 frames, then writes the HLE virtual-quit record to 0x1FC17120. The
     * record sits at 0x1000: type = 1, followed by four zero arguments.
     */
    private fun haltProgram(): List<Int> = listOf(
        ORI_T3_COUNT, // ori $t3, $zero, DELAY_ITERATIONS
        ADDIU_T3_MINUS_ONE, // loop: addiu $t3, $t3, -1
        BNE_T3_LOOP, // bne $t3, $zero, loop
        NOP, // delay slot
        LUI_T0_EMUCALL, // lui $t0, 0x1FC1
        ORI_T0_EMUCALL, // ori $t0, $t0, 0x7120
        ORI_T2_RECORD, // ori $t2, $zero, 0x1000
        ADDIU_T1_QUIT, // addiu $t1, $zero, 1
        SW_T1_0_T2, // sw $t1, 0($t2)  -- record.type = 1 (HEFILE_PSX_QUIT)
        SW_ZERO_4_T2, // sw $zero, 4($t2)
        SW_ZERO_8_T2, // sw $zero, 8($t2)
        SW_ZERO_12_T2, // sw $zero, 12($t2)
        SW_ZERO_16_T2, // sw $zero, 16($t2)
        SW_T2_0_T0, // sw $t2, 0($t0)  -- emucall
    )

    /** Jumps to the program's own first instruction forever. */
    private fun loopProgram(): List<Int> = listOf(J_SELF, NOP)

    /** A version-1 PSF wrapping a PS-X EXE that loads [program] at [LOAD_ADDRESS]. */
    private fun psf1File(program: List<Int>): ByteArray {
        val code = ByteArray(program.size * 4)
        val codeBuffer = ByteBuffer.wrap(code).order(ByteOrder.LITTLE_ENDIAN)
        program.forEach { codeBuffer.putInt(it) }

        val exe = ByteBuffer.allocate(EXE_HEADER_SIZE + code.size).order(ByteOrder.LITTLE_ENDIAN)
        exe.put("PS-X EXE".toByteArray(Charsets.US_ASCII))
        exe.putInt(0x10, LOAD_ADDRESS)
        exe.putInt(0x14, 0)
        exe.putInt(0x18, LOAD_ADDRESS)
        exe.putInt(0x1C, code.size)
        exe.putInt(0x30, STACK_TOP)
        "North America".toByteArray(Charsets.US_ASCII).copyInto(exe.array(), 0x71)
        code.copyInto(exe.array(), EXE_HEADER_SIZE)

        val compressed = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(exe.array()) }
        }.toByteArray()
        val crc = CRC32().apply { update(compressed) }.value.toInt()
        return ByteBuffer.allocate(16 + compressed.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte(), 1))
            .putInt(0)
            .putInt(compressed.size)
            .putInt(crc)
            .put(compressed)
            .array()
    }

    /** A version-2 PSF whose filesystem archive has no entries, so `psf2.irx` cannot be loaded. */
    private fun emptyPsf2File(): ByteArray {
        val reserved = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array()
        return ByteBuffer.allocate(16 + reserved.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte(), 2))
            .putInt(reserved.size)
            .putInt(0)
            .putInt(0)
            .put(reserved)
            .array()
    }

    private companion object {
        const val FRAMES = 1024
        const val MARKER: Short = 0x5A5A
        const val LOAD_ADDRESS = 0x10000
        const val STACK_TOP = 0x1F0000
        const val EXE_HEADER_SIZE = 0x800
        const val DELAY_ITERATIONS = 0x1000

        const val NOP = 0x00000000

        const val J_SELF = 0x08004000 // j LOAD_ADDRESS
        const val ORI_T3_COUNT = 0x340B1000 // ori $t3, $zero, 0x1000
        const val ADDIU_T3_MINUS_ONE = 0x256BFFFF // addiu $t3, $t3, -1
        const val BNE_T3_LOOP = 0x1560FFFE // bne $t3, $zero, -2
        const val LUI_T0_EMUCALL = 0x3C081FC1 // lui $t0, 0x1FC1
        const val ORI_T0_EMUCALL = 0x35087120 // ori $t0, $t0, 0x7120
        const val ORI_T2_RECORD = 0x340A1000 // ori $t2, $zero, 0x1000
        const val ADDIU_T1_QUIT = 0x24090001 // addiu $t1, $zero, 1

        // The sw encodings have bit 31 set, so convert them from the unsigned hex literal.
        val SW_T1_0_T2 = 0xAD490000.toInt() // sw $t1, 0($t2)
        val SW_ZERO_4_T2 = 0xAD400004.toInt() // sw $zero, 4($t2)
        val SW_ZERO_8_T2 = 0xAD400008.toInt() // sw $zero, 8($t2)
        val SW_ZERO_12_T2 = 0xAD40000C.toInt() // sw $zero, 12($t2)
        val SW_ZERO_16_T2 = 0xAD400010.toInt() // sw $zero, 16($t2)
        val SW_T2_0_T0 = 0xAD0A0000.toInt() // sw $t2, 0($t0)
    }
}
