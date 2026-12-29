package net.sigmabeta.chipbox.abrender

import kotlin.concurrent.thread
import net.sigmabeta.chipbox.player.emulators.Emulator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Several emulators of one PSF-family core at once, through the real host core.
 *
 * [songs] are different synthetic songs that play at [songRate].
 */
abstract class PsfFamilyInstancesTest(
    private val songs: Map<String, ByteArray>,
    songRate: Int = DEFAULT_RATE,
    private val check: InstanceCheck = InstanceCheck(seconds = 2, rounds = 4),
    create: () -> Emulator,
) : EmulatorInstancesTest(
    ended = songs.entries.first().let { (name, bytes) -> SyntheticSong(name, songRate, bytes) },
    playing = songs.entries.last().let { (name, bytes) -> SyntheticSong(name, songRate, bytes) },
    garbageName = "garbage",
    create = create,
) {
    @Before
    fun writeSongs() = songs.forEach { (name, bytes) -> file(name).writeBytes(bytes) }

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

    protected fun song(name: String) = song(name, songs.getValue(name))

    private companion object {
        const val LONG_FRAMES = FRAMES * 100
        const val FOUR = 4
    }
}
