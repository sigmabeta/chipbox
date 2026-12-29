package net.sigmabeta.chipbox.abrender

import java.io.File
import net.sigmabeta.chipbox.player.emulators.Emulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [InstanceCheck] must catch emulators that share state, and must not pass on songs that prove nothing. */
class InstanceCheckTest {
    private val check = InstanceCheck(seconds = 1, rounds = 2)

    @get:Rule
    val corpus = TemporaryFolder()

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

    /**
     * The core belongs to whichever thread loaded last. On one thread that is never wrong; on two, both
     * have loaded before either goes past its first buffer, so one of them must be.
     */
    @Test
    fun `state shared between threads fails the concurrent pass only`() {
        val owner = Owner()
        val factory = EmulatorFactory("per-thread") { CounterEmulator(Counter(), owner = owner) }
        val songs = listOf(factory.song("3"), factory.song("5"))

        val problems = check.checkPair(songs[0], songs[1])
        assertTrue("$problems", problems.isNotEmpty() && problems.all { "concurrent" in it && "PCM differs" in it })
        assertEquals("one a round: $problems", 2, problems.size)
        assertEquals(2, check.checkTogether(songs).count { "PCM differs" in it })
    }

    @Test
    fun `a song that ends after one buffer proves nothing`() {
        val factory = EmulatorFactory("own") { CounterEmulator(Counter()) }
        val short = EmulatorFactory("short") { CounterEmulator(Counter(), buffers = 1) }.song("5")

        val problems = check.checkPair(factory.song("3"), short)
        assertEquals("$problems", 4, problems.size)
        assertTrue("$problems", problems.all { "step 5" in it && "proves nothing" in it })
        assertTrue(check.checkTogether(listOf(factory.song("3"), short)).all { "proves nothing" in it })
        assertEquals(2, check.checkTogether(listOf(factory.song("3"), short)).size)
    }

    @Test
    fun `a song that fails only next to another does not hang the check`() {
        var created = 0
        val factory = EmulatorFactory("fragile") {
            if (++created > SOLO_RENDERS) error("no more emulators")
            CounterEmulator(Counter())
        }
        val own = EmulatorFactory("own") { CounterEmulator(Counter()) }
        val problems = check.checkTogether(listOf(own.song("3"), factory.song("5")))
        assertTrue("$problems", problems.isNotEmpty() && problems.all { "no more emulators" in it })
    }

    @Test
    fun `no rounds or no seconds is refused`() {
        assertThrows(IllegalArgumentException::class.java) { InstanceCheck(seconds = 1, rounds = 0) }
        assertThrows(IllegalArgumentException::class.java) { InstanceCheck(seconds = 0, rounds = 1) }
    }

    @Test
    fun `one song under two names is caught even when buffer sizes change the PCM`() {
        val factory = EmulatorFactory("sized") { CounterEmulator(Counter(), countsBuffers = true) }
        val twin = InstanceSong(factory, "3", trackNumber = 1, name = "twin")
        assertTrue(check.checkPair(factory.song("3"), twin).single().contains("same PCM"))
    }

    @Test
    fun `cores that were not compared are reported, and fail only under require-all`() {
        listOf("3.xyz", "5.xyz", "7.one").forEach { corpus.newFile(it) }
        val single = CounterEmulator(Counter(), extension = "one")
        val factories = listOf(
            EmulatorFactory("multi") { CounterEmulator(Counter()) },
            EmulatorFactory("absent") { CounterEmulator(Counter(), extension = "none") },
            EmulatorFactory("lone") { single },
        )

        val lines = mutableListOf<String>()
        assertTrue(runInstances(instancesArgs(requireAll = false), factories) { lines += it })
        assertTrue("$lines", lines.any { it.startsWith("multi") && "PASS" in it })
        assertTrue("$lines", lines.any { it.startsWith("absent") && "SKIP  no songs" in it })
        assertTrue("$lines", lines.any { it.startsWith("lone") && "SKIP  single instance" in it })
        assertTrue("$lines", lines.any { it.startsWith("all cores") && "SKIP" in it })

        for (missing in listOf(factories.take(2), factories - factories[1], factories.take(1))) {
            assertFalse(runInstances(instancesArgs(requireAll = true), missing) {})
        }
        val complete = listOf(factories[0], EmulatorFactory("other") { CounterEmulator(Counter(), extension = "one") })
        assertTrue(runInstances(instancesArgs(requireAll = true), complete) {})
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

    private fun instancesArgs(requireAll: Boolean) = Args(
        command = "instances",
        label = "",
        seconds = 1,
        outDir = corpus.root,
        corpusDir = corpus.root,
        extensions = null,
        gameFilter = null,
        everySong = true,
        subsong = 0,
        limit = null,
        overwrite = false,
        maxWallMillis = 0,
        shards = 1,
        shard = 0,
        runA = null,
        runB = null,
        topN = 0,
        tolerance = null,
        check = false,
        rounds = 1,
        requireAll = requireAll,
    )

    private class Counter {
        var value = 0
        var step = 0
    }

    /** The thread that last loaded a song. */
    private class Owner {
        @Volatile var thread: Thread? = null
    }

    /**
     * Plays a ramp whose slope is the "path"'s file name; its state is in [counter]. It ends after
     * [buffers] buffers, renders wrongly on a thread other than [owner]'s, and with [countsBuffers]
     * renders PCM that depends on the buffer sizes.
     */
    private class CounterEmulator(
        private val counter: Counter,
        private val resets: Boolean = true,
        private val owner: Owner? = null,
        private val buffers: Int = Int.MAX_VALUE,
        private val countsBuffers: Boolean = false,
        extension: String = "xyz",
    ) : Emulator() {
        private var error: String? = null
        private var rendered = 0

        override val supportedFileExtensions = listOf(extension)
        override fun loadNativeLib() = Unit
        override fun getLastError() = error
        override fun getSampleRateInternal() = 8000
        override fun teardownInternal() = Unit

        override fun loadTrackInternal(path: String) {
            if (path == "bad") error = "cannot load"
            if (resets) counter.value = 0
            counter.step = File(path).nameWithoutExtension.toIntOrNull() ?: 0
            owner?.thread = Thread.currentThread()
        }

        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
            if (rendered++ == buffers) return 0
            val foreign = owner != null && owner.thread != Thread.currentThread()
            val offset = if (foreign) 1 else 0
            for (i in 0 until framesPerBuffer * 2) {
                counter.value += counter.step
                buffer[i] = (counter.value + offset).toShort()
            }
            if (countsBuffers) counter.value++
            return framesPerBuffer
        }
    }

    private companion object {
        /** Renders per song before anything runs side by side. */
        const val SOLO_RENDERS = 2
    }
}
