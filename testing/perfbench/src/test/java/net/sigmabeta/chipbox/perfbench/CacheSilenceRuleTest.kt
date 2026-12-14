package net.sigmabeta.chipbox.perfbench

import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.player.cache.fake.FakePcmTrackSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CacheSilenceRuleTest {

    @Test
    fun `an all-silent uncached source reports the same no-audio error as the cached run`() = runBlocking {
        val source = FakePcmTrackSource(sampleRate = 1_000).apply {
            enqueueSilent(frames = 6_000)
        }
        val buffer = ShortArray(4_096 * 2)

        val error = assertFailsWith<IllegalStateException> {
            readToEnd(source, buffer, applySilenceRule = true)
        }
        assertEquals(
            "Track produced no audio within the first 5 seconds.",
            error.message,
            "the uncached drain must apply the same leading-silence rule as the cache writer",
        )
    }
}
