package net.sigmabeta.chipbox.player.emulators.fake

import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [FakeEmulator] renders its generated melody through SAGE's synth. This pins what the pipeline
 * relies on: the same track renders the same PCM, both channels carry the same mono note, the
 * output is audible but never full scale, and it starts from silence (the attack begins at zero).
 */
class FakeEmulatorTest {

    @AfterTest
    fun tearDown() {
        FakeEmulator.teardown()
    }

    @Test
    fun `the same track renders identical PCM`() {
        assertContentEquals(render(id = 7L), render(id = 7L))
    }

    @Test
    fun `both channels carry the same sample`() {
        val pcm = render(id = 3L)
        for (frame in 0 until pcm.size / 2) {
            assertEquals(pcm[frame * 2], pcm[frame * 2 + 1], "frame $frame")
        }
    }

    @Test
    fun `output starts silent, is audible and stays below full scale`() {
        val pcm = render(id = 11L)
        assertEquals(0, pcm[0].toInt(), "a note's attack starts at zero")
        val peak = pcm.maxOf { abs(it.toInt()) }
        // Note amplitudes are 0.4..0.7, peaking at 1.3x in the attack: at most ~0.91 of full scale.
        assertTrue(peak > Short.MAX_VALUE / 4, "expected audible output, peak was $peak")
        assertTrue(peak < Short.MAX_VALUE, "expected headroom, peak was $peak")
    }

    private fun render(id: Long): ShortArray {
        FakeEmulator.teardown()
        FakeEmulator.hatchet = BluntHatchet()
        FakeEmulator.loadTrack(track(id))
        val frames = FRAMES
        val buffer = ShortArray(frames * 2)
        val written = FakeEmulator.generateBuffer(buffer)
        assertEquals(frames, written, "expected a full buffer")
        FakeEmulator.teardown()
        return buffer
    }

    private fun track(id: Long): Track = Track(
        id = id,
        path = "test.fake",
        source = "test",
        title = "Test $id",
        trackLengthMs = 5_000L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private companion object {
        // One second at 44.1 kHz: several notes, so note boundaries are crossed.
        const val FRAMES = 44_100
    }
}
