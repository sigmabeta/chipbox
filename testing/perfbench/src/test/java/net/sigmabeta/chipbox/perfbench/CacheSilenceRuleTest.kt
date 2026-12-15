package net.sigmabeta.chipbox.perfbench

import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.fake.FakePcmTrackSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The uncached drain must report what the cache writer would have sealed for the same PCM, so
 * `uncached.tsv` and `cache.tsv` agree. Both go through [measureUncachedOpen], the call
 * `measureUncachedTrack` makes for every open.
 */
class CacheSilenceRuleTest {

    @Test
    fun `an all-silent uncached source reports the same no-audio error as the cached run`() {
        val source = FakePcmTrackSource(sampleRate = SAMPLE_RATE).apply { enqueueSilent(frames = 8_000) }

        val error = assertFailsWith<IllegalStateException> { open(source) }
        assertEquals("Track produced no audio within the first 5 seconds.", error.message)
    }

    @Test
    fun `the uncached drain keeps leading silence and short gaps and cuts a trailing run like the writer`() {
        val source = FakePcmTrackSource(sampleRate = SAMPLE_RATE).apply {
            // Whole 4096-frame buffers throughout, as the writer reads them.
            enqueueSilent(frames = BUFFER_FRAMES)
            enqueueAudible(frames = BUFFER_FRAMES)
            enqueueSilent(frames = BUFFER_FRAMES)
            enqueueAudible(frames = BUFFER_FRAMES)
            enqueueSilent(frames = 2 * BUFFER_FRAMES)
            enqueueAudible(frames = BUFFER_FRAMES)
        }

        // The writer keeps the leading and mid-track silence (each under 5 s) and the audio, and
        // drops the 8 192-frame trailing run along with the audio after it.
        assertEquals(4L * BUFFER_FRAMES, open(source).frames)
    }

    private fun open(source: PcmTrackSource): PcmFingerprint = runBlocking {
        val factory = object : PcmTrackSource.Factory {
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = source
        }
        measureUncachedOpen(
            factory = factory,
            counting = CountingBackends(emptyList()),
            track = TRACK,
            bytes = ByteArray(0),
            buffer = ShortArray(BUFFER_FRAMES * 2),
        ).second
    }

    private companion object {
        // 1.5 kHz: a 4096-frame buffer is ~2.7 s, so one is a short gap and two pass the 5 s timeout.
        const val SAMPLE_RATE = 1_500
        const val BUFFER_FRAMES = 4_096

        val TRACK = Track(
            id = 1L,
            path = "/library/track.psf",
            source = "test",
            title = "Track",
            trackLengthMs = 60_000L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
