package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.Emulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [InstanceCheck] must catch emulators that share state, and must not pass on songs that prove nothing. */
class InstanceCheckTest {
    private val check = InstanceCheck(seconds = 1, rounds = 2)

    @Test
    fun `independent emulators pass`() {
        val factory = EmulatorFactory("own") { CounterEmulator(Counter()) }
        assertEquals(emptyList<String>(), check.checkPair(factory.song("3"), factory.song("5")))
        assertEquals(emptyList<String>(), check.checkTogether(listOf(factory.song("3"), factory.song("5"))))
    }

    @Test
    fun `emulators sharing state fail, though each plays right alone`() {
        val shared = Counter()
        val factory = EmulatorFactory("shared") { CounterEmulator(shared) }
        val problems = check.checkPair(factory.song("3"), factory.song("5"))
        assertTrue("$problems", problems.any { "interleaved, round 1" in it })
    }

    @Test
    fun `state left over from an earlier song fails`() {
        val shared = Counter()
        val factory = EmulatorFactory("leaky") { CounterEmulator(shared, resets = false) }
        val problems = check.checkPair(factory.song("3"), factory.song("5"))
        assertTrue("$problems", problems.any { "second time" in it })
    }

    @Test
    fun `silent, failing and identical songs fail`() {
        val factory = EmulatorFactory("own") { CounterEmulator(Counter()) }
        val good = factory.song("3")
        assertTrue(check.checkPair(good, factory.song("0")).single().contains("silent"))
        assertTrue(check.checkPair(good, factory.song("bad")).single().contains("cannot load"))
        val twin = InstanceSong(factory, "3", trackNumber = 1, name = "twin")
        assertTrue(check.checkPair(good, twin).single().contains("same PCM"))
    }

    @Test
    fun `every song is paired`() {
        assertEquals(listOf(1 to 1), pairUp(listOf(1)))
        assertEquals(listOf(1 to 2), pairUp(listOf(1, 2)))
        assertEquals(listOf(1 to 3, 2 to 1), pairUp(listOf(1, 2, 3)))
        assertEquals(listOf(1 to 3, 2 to 4), pairUp(listOf(1, 2, 3, 4)))
    }

    private fun EmulatorFactory.song(step: String) = InstanceSong(this, step, trackNumber = 0, name = "step $step")

    private class Counter {
        var value = 0
        var step = 0
    }

    /** Plays a ramp whose slope is the "path"; all its state is in [counter]. */
    private class CounterEmulator(private val counter: Counter, private val resets: Boolean = true) : Emulator() {
        private var error: String? = null

        override val supportedFileExtensions = listOf("xyz")
        override fun loadNativeLib() = Unit
        override fun getLastError() = error
        override fun getSampleRateInternal() = 8000
        override fun teardownInternal() = Unit

        override fun loadTrackInternal(path: String) {
            if (path == "bad") error = "cannot load"
            if (resets) counter.value = 0
            counter.step = path.toIntOrNull() ?: 0
        }

        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
            for (i in 0 until framesPerBuffer * 2) {
                counter.value += counter.step
                buffer[i] = counter.value.toShort()
            }
            return framesPerBuffer
        }
    }
}
