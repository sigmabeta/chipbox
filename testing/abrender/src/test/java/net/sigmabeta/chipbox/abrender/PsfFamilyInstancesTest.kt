package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import net.sigmabeta.chipbox.player.emulators.Emulator
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Several emulators of one PSF-family core at once, through the real host core.
 *
 * [songs] are different synthetic songs that play at [songRate].
 */
abstract class PsfFamilyInstancesTest(
    private val songs: Map<String, ByteArray>,
    private val songRate: Int = DEFAULT_RATE,
    private val check: InstanceCheck = InstanceCheck(seconds = 2, rounds = 4),
    private val create: () -> Emulator,
) {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("core", create)

    private val first get() = file(songs.keys.first())

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("psf-instances-").toFile()
        songs.forEach { (name, bytes) -> file(name).writeBytes(bytes) }
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `every two songs are independent`() {
        val names = songs.keys.toList()
        for (i in names.indices) {
            for (j in i + 1 until names.size) {
                assertEquals(emptyList<String>(), check.checkPair(song(names[i]), song(names[j])))
            }
        }
    }

    @Test
    fun `four emulators on four threads are independent`() {
        val names = songs.keys.toList()
        val four = List(FOUR) { song(names[it % names.size]) }
        assertEquals(emptyList<String>(), check.checkTogether(four))
    }

    @Test
    fun `loading any other song while one plays changes nothing`() {
        for (name in songs.keys) {
            val alone = loaded(name).run { play(LONG_FRAMES).also { teardownInternal() } }
            for (other in songs.keys - name) {
                assertArrayEquals("$name while $other loads", alone, playWhileLoading(name, other))
            }
        }
    }

    @Test
    fun `an emulator without a track answers safely`() {
        val emulator = newEmulator()

        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertNull(emulator.getLastError())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        emulator.teardownInternal()
    }

    @Test
    fun `a rejected file keeps its error and the default rate, and the emulator loads again`() {
        val garbage = file("garbage").apply { writeBytes(ByteArray(1024) { it.toByte() }) }
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(first.path)
        assertNull(emulator.getLastError())
        assertEquals(songRate, emulator.getSampleRateInternal())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val ended = loaded(songs.keys.first())
        val playing = loaded(songs.keys.last())
        assertPlays(ended)
        assertPlays(playing)

        ended.teardownInternal()

        assertEquals(0, ended.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals(DEFAULT_RATE, ended.getSampleRateInternal())
        assertEquals(songRate, playing.getSampleRateInternal())
        assertPlays(playing)
        playing.teardownInternal()
    }

    /** [name]'s PCM played on another thread, while this one loads and unloads [other] over and over. */
    private fun playWhileLoading(name: String, other: String): ShortArray {
        val playing = loaded(name)
        val loading = newEmulator()
        var pcm = ShortArray(0)
        val player = thread { pcm = playing.play(LONG_FRAMES) }
        do {
            loading.loadTrackInternal(file(other).path)
            loading.play(FRAMES)
            loading.teardownInternal()
        } while (player.isAlive)
        player.join()
        playing.teardownInternal()
        return pcm
    }

    private fun assertPlays(emulator: Emulator) =
        assertTrue("expected audio", emulator.play(FRAMES).any { it != 0.toShort() })

    /** The next [frames] frames, which must all be there. */
    protected fun Emulator.play(frames: Int): ShortArray {
        val pcm = ShortArray(frames * 2)
        val buffer = ShortArray(FRAMES * 2)
        for (start in 0 until frames step FRAMES) {
            assertEquals(getLastError(), FRAMES, generateBufferInternal(buffer, FRAMES))
            buffer.copyInto(pcm, start * 2)
        }
        return pcm
    }

    /** A new emulator that has loaded the song [name]. */
    protected fun loaded(name: String) = newEmulator().apply { loadTrackInternal(file(name).path) }

    private fun newEmulator() = create().apply { loadNativeLib() }

    protected fun song(name: String) = InstanceSong(factory, file(name).path, trackNumber = 0, name = name)

    protected fun file(name: String) = File(workDir, name)

    protected companion object {
        const val DEFAULT_RATE = 44_100
        const val FRAMES = 4096
        private const val LONG_FRAMES = FRAMES * 100
        private const val FOUR = 4
    }
}
