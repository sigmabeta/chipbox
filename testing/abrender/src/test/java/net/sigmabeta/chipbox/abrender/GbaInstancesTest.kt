package net.sigmabeta.chipbox.abrender

import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import net.sigmabeta.chipbox.player.emulators.gba.GbaEmulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several GBA emulators at once, through the real host core. */
class GbaInstancesTest :
    EmulatorInstancesTest(
        ended = SyntheticSong("slow.gsf", rate = 32_768, SyntheticGsfs.square(1)),
        playing = SyntheticSong("fast.gsf", rate = 32_768, SyntheticGsfs.square(7)),
        garbageName = "garbage.gsf",
        defaultRate = 32_768,
        create = { GbaEmulator() },
    ) {
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Test
    fun `two GSFs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(square(1), square(7)))
    }

    @Test
    fun `three emulators on three threads are independent`() {
        assertEquals(emptyList<String>(), check.checkTogether(listOf(square(1), square(3), square(7))))
    }

    /**
     * The derailed GSF is loaded again and again until the silent one has rendered whole buffers during
     * a single load, so the two are sure to have run at once.
     */
    @Test
    fun `a derailed GSF fails alone`() {
        val silent = newEmulator().apply { loadTrackInternal(silent().path) }
        assertNull(silent.getLastError())
        val derailed = newEmulator()
        val path = derailed().path
        val rendered = AtomicInteger()
        val errors = mutableListOf<String?>()
        var renderedInOneLoad = 0
        val derailing = thread {
            while (renderedInOneLoad < OVERLAP_BUFFERS && errors.size < MAX_DERAILED_LOADS) {
                val before = rendered.get()
                derailed.loadTrackInternal(path)
                renderedInOneLoad = rendered.get() - before
                errors += derailed.getLastError()
            }
            derailed.teardownInternal()
        }

        val buffer = ShortArray(FRAMES * 2)
        while (derailing.isAlive) {
            assertEquals(FRAMES, silent.generateBufferInternal(buffer, FRAMES))
            assertNull(silent.getLastError())
            rendered.incrementAndGet()
        }
        derailing.join()
        silent.teardownInternal()

        assertTrue("$renderedInOneLoad buffers during a load", renderedInOneLoad >= OVERLAP_BUFFERS)
        assertTrue("$errors", errors.all { it.orEmpty().contains("illegal opcode") })
    }

    private fun square(step: Int) = song("square-$step.gsf", SyntheticGsfs.square(step))

    private fun silent() = song("silent.gsf", SyntheticGsfs.silent())

    private fun derailed() = song("derailed.gsf", SyntheticGsfs.derailed())

    private companion object {
        /** One of these may have begun before the load did; the others lie wholly within it. */
        const val OVERLAP_BUFFERS = 3
        const val MAX_DERAILED_LOADS = 500
    }
}
