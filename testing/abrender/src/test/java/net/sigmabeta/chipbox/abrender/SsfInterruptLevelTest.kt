package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import net.sigmabeta.chipbox.player.emulators.ssf.SsfEmulator
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pins the SSF core's 68000 interrupt delivery when the SCSP's interrupt level drops from one
 * nonzero level to a lower one.
 *
 * The SCSP drives a single 3-bit level, but the Musashi core keeps one virtual line per level and
 * takes the highest one asserted. If the old line is not released, acknowledging the higher
 * interrupt while a lower one is still pending leaves the CPU re-entering the higher handler
 * forever, so the lower handler never runs. Sound drivers that run Timer A and Timer B at different
 * levels (Lunar: Silver Star Story) then render pure silence.
 *
 * The program below sets Timer A (level 3) and Timer B (level 2) to expire together while
 * interrupts are masked, then unmasks them. The level-3 handler only acknowledges Timer A; the
 * level-2 handler keys on a looping square wave. Audio therefore proves the level-2 handler ran.
 */
class SsfInterruptLevelTest {
    private lateinit var workDir: File
    private val emulator = SsfEmulator()

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("ssf-irq-level-").toFile()
        emulator.loadNativeLib()
    }

    @After
    fun tearDown() {
        emulator.teardownInternal()
        workDir.deleteRecursively()
    }

    @Test
    fun `a lower-level interrupt pending behind a higher one is still serviced`() {
        val track = File(workDir, "irq-level-drop.ssf").apply { writeBytes(ssfFile(program())) }

        emulator.loadTrackInternal(track.absolutePath)
        assertNull("load error", emulator.getLastError())

        val buffer = ShortArray(FRAMES * 2)
        val frames = emulator.generateBufferInternal(buffer, FRAMES)
        val peak = buffer.take(frames * 2).maxOf { kotlin.math.abs(it.toInt()) }

        assertTrue("expected the level-2 handler to key on a note, but the render was silent", peak > 0)
    }

    /** The 68000 program image, loaded at address 0. Words are big-endian, as in sound RAM. */
    private fun program(): ByteArray {
        val image = ByteBuffer.allocate(IMAGE_SIZE).order(ByteOrder.BIG_ENDIAN)
        image.putInt(0, STACK_TOP)
        image.putInt(4, MAIN)
        for (vector in 2 until 64) image.putInt(vector * 4, BARE_RTE)
        image.putInt(AUTOVECTOR_LEVEL_2 * 4, HANDLER_LEVEL_2)
        image.putInt(AUTOVECTOR_LEVEL_3 * 4, HANDLER_LEVEL_3)

        val main = buildList {
            addAll(listOf(LEA_ABS_L_A5, 0x0010, 0x0000)) // lea $100000,a5 (SCSP registers)
            addAll(setReg(0x400, 0x000F)) // master volume
            // Slot 0: 16-bit looping sample at SAMPLE, loop 0..SAMPLE_WORDS, fastest attack/release,
            // full direct-send level. Keyed on only by the level-2 handler.
            addAll(setReg(0x002, SAMPLE))
            addAll(setReg(0x004, 0x0000))
            addAll(setReg(0x006, SAMPLE_WORDS))
            addAll(setReg(0x008, 0x001F))
            addAll(setReg(0x00A, 0x001F))
            addAll(setReg(0x00C, 0x0000))
            addAll(setReg(0x010, 0x0000))
            addAll(setReg(0x016, 0xE000))
            addAll(setReg(0x000, SLOT_LOOP))
            // Timer A and Timer B both 16 samples out; A at level 3, B at level 2.
            addAll(setReg(0x418, 0x00F0))
            addAll(setReg(0x41A, 0x00F0))
            addAll(setReg(0x424, 0x0040)) // SCILV0: bit 6 (Timer A)
            addAll(setReg(0x426, 0x00C0)) // SCILV1: bits 6 and 7 (Timers A and B)
            addAll(setReg(0x428, 0x0000)) // SCILV2
            addAll(setReg(0x422, 0x07FF)) // clear anything pending
            addAll(setReg(0x41E, 0x00C0)) // enable Timer A and Timer B interrupts
            // Interrupts are still masked (SR = $2700 after reset): wait well past both timers so
            // they are pending together, then unmask.
            addAll(listOf(MOVE_W_IMM_D0, 0x2000, DBRA_D0, 0xFFFE))
            addAll(listOf(MOVE_IMM_SR, 0x2000, BRA_SELF))
        }
        val level3 = setReg(0x422, 0x0040) + RTE // acknowledge Timer A only
        val level2 = setReg(0x000, SLOT_LOOP or SLOT_KEY_ON) + setReg(0x422, 0x0080) + RTE

        image.putWords(MAIN, main)
        image.putWords(BARE_RTE, listOf(RTE))
        image.putWords(HANDLER_LEVEL_3, level3)
        image.putWords(HANDLER_LEVEL_2, level2)
        for (i in 0 until SAMPLE_WORDS) {
            image.putShort(SAMPLE + i * 2, (if (i < SAMPLE_WORDS / 2) SQUARE else -SQUARE).toShort())
        }
        return image.array()
    }

    /** `move.w #value,reg(a5)`. */
    private fun setReg(reg: Int, value: Int) = listOf(MOVE_W_IMM_D16_A5, value, reg)

    private fun ByteBuffer.putWords(address: Int, words: List<Int>) {
        words.forEachIndexed { i, word -> putShort(address + i * 2, word.toShort()) }
    }

    /** A version-0x11 (SSF) PSF: no reserved section, exe = little-endian load address + image. */
    private fun ssfFile(image: ByteArray): ByteArray {
        val exe = ByteBuffer.allocate(4 + image.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).put(image).array()
        val compressed = ByteArrayOutputStream().also { out ->
            DeflaterOutputStream(out).use { it.write(exe) }
        }.toByteArray()
        val crc = CRC32().apply { update(compressed) }.value.toInt()
        return ByteBuffer.allocate(16 + compressed.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte(), 0x11))
            .putInt(0).putInt(compressed.size).putInt(crc).put(compressed).array()
    }

    private companion object {
        const val FRAMES = 4410
        const val IMAGE_SIZE = 0x1100
        const val STACK_TOP = 0x7000
        const val MAIN = 0x100
        const val BARE_RTE = 0x200
        const val HANDLER_LEVEL_3 = 0x210
        const val HANDLER_LEVEL_2 = 0x220
        const val SAMPLE = 0x1000
        const val SAMPLE_WORDS = 64
        const val SQUARE = 0x4000
        const val AUTOVECTOR_LEVEL_2 = 26
        const val AUTOVECTOR_LEVEL_3 = 27

        const val SLOT_LOOP = 0x0020 // LPCTL = normal loop
        const val SLOT_KEY_ON = 0x1800 // KYONEX | KYONB

        const val LEA_ABS_L_A5 = 0x4BF9
        const val MOVE_W_IMM_D16_A5 = 0x3B7C
        const val MOVE_W_IMM_D0 = 0x303C
        const val DBRA_D0 = 0x51C8
        const val MOVE_IMM_SR = 0x46FC
        const val BRA_SELF = 0x60FE
        const val RTE = 0x4E73
    }
}
