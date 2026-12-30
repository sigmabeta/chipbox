package net.sigmabeta.chipbox.abrender

import java.nio.ByteBuffer
import java.nio.ByteOrder
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.twosf.TwosfEmulator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The songs read all the tables that every emulator shares: the ADPCM ones and the resampler's. */
class TwosfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "slow.2sf" to SyntheticPsfSongs.twosf(step = 3),
            "fast.2sf" to SyntheticPsfSongs.twosf(step = 11),
        ),
        create = { TwosfEmulator() },
    ) {
    /** Without the resampler's tables the wave is a constant. */
    @Test
    fun `the sound chip's square wave swings both ways`() {
        file("chip.2sf").writeBytes(SyntheticPsfSongs.twosf(step = 3, sampled = false))
        val emulator = loaded("chip.2sf")
        val pcm = emulator.play(FRAMES)
        emulator.teardownInternal()

        assertTrue("from ${pcm.min()} to ${pcm.max()}", pcm.min() < -QUIET && pcm.max() > QUIET)
    }

    /** The size and the header before it add up to 0 in 32 bits, so the loader never moved on. */
    @Test(timeout = LOAD_TIMEOUT_MS)
    fun `an unknown section bigger than the file is ignored`() {
        val plain = loadedWith("plain.2sf", ByteArray(0))
        val oversized = loadedWith("oversized.2sf", section("JUNK", size = -HEADER_SIZE))

        assertNull(oversized.getLastError())
        assertArrayEquals(plain.play(FRAMES), oversized.play(FRAMES))
        plain.teardownInternal()
        oversized.teardownInternal()
    }

    @Test(timeout = LOAD_TIMEOUT_MS)
    fun `a saved state bigger than the file is rejected`() {
        for (size in listOf(-HEADER_SIZE, Int.MAX_VALUE, PADDING + 1)) {
            val emulator = loadedWith("save.2sf", section("SAVE", size))
            assertNotNull("size $size", emulator.getLastError())
            emulator.teardownInternal()
        }
    }

    /** The offset and size add up to 16 in 32 bits. */
    @Test(timeout = LOAD_TIMEOUT_MS)
    fun `a program outside any cartridge is rejected`() {
        val program = ByteBuffer.allocate(8 + 32).order(ByteOrder.LITTLE_ENDIAN).putInt(-16).putInt(32).array()
        file("outside.2sf").writeBytes(psfFile(0x24, program = program))
        val emulator = loaded("outside.2sf")
        assertNotNull(emulator.getLastError())
        emulator.teardownInternal()
    }

    private fun loadedWith(name: String, reserved: ByteArray): Emulator {
        file(name).writeBytes(SyntheticPsfSongs.twosf(step = 3, reserved = reserved))
        return loaded(name)
    }

    /** A reserved area with one section that says it is [size] bytes long, and [PADDING] bytes after its header. */
    private fun section(name: String, size: Int): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE + PADDING).order(ByteOrder.LITTLE_ENDIAN)
            .put(name.toByteArray(Charsets.US_ASCII))
            .putInt(size)
            .array()

    private companion object {
        const val HEADER_SIZE = 12
        const val PADDING = 8
        const val LOAD_TIMEOUT_MS = 30_000L
        const val QUIET = 1000
    }
}
