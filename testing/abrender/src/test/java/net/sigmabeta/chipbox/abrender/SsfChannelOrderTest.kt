package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.ssf.SsfEmulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/**
 * Pins the SSF core's render-priority comparator as a total order.
 *
 * The SCSP render loop sorts channels only when modulation links exist. `qsort` is not guaranteed
 * stable, so equal-priority channels used to come out in whatever order the platform's `qsort`
 * happened to produce (glibc's merge sort kept channel order, others did not), and channel order is
 * observable through the shared `randseed`. Ties must sort by ascending channel number instead.
 *
 * The test calls the comparator directly so it fails with a tie-returning comparator on every
 * platform, not only where `qsort` is unstable.
 */
class SsfChannelOrderTest {
    @Before
    fun setUp() {
        SsfEmulator().loadNativeLib()
    }

    @Test
    fun `equal-priority channels sort by ascending channel number`() {
        for (a in 0 until CHANNELS) {
            for (b in 0 until CHANNELS) {
                val result = compareRenderPriority(a, 0, b, 0)
                if (a == b) {
                    assertEquals("channel $a compared with itself", 0, result)
                } else {
                    assertNotEquals("channels $a and $b must not tie", 0, result)
                    assertEquals("expected channel $a before $b", expectedSign(a, b), signOf(result))
                    assertEquals(
                        "comparison of $b with $a must mirror $a with $b",
                        -signOf(result),
                        signOf(compareRenderPriority(b, 0, a, 0)),
                    )
                }
            }
        }
    }

    @Test
    fun `priority still sorts before channel number`() {
        for (aPriority in 0..MAX_PRIORITY) {
            for (bPriority in 0..MAX_PRIORITY) {
                assertPriorityOrdering(aPriority, bPriority)
            }
        }
    }

    private fun assertPriorityOrdering(aPriority: Int, bPriority: Int) {
        for (a in PROBE_CHANNELS) {
            for (b in PROBE_CHANNELS) {
                val result = compareRenderPriority(a, aPriority, b, bPriority)
                val expected = when {
                    aPriority > bPriority -> -1
                    aPriority < bPriority -> 1
                    else -> expectedSign(a, b)
                }
                assertEquals(
                    "channel $a at priority $aPriority vs $b at priority $bPriority",
                    expected,
                    signOf(result),
                )
            }
        }
    }

    /** Comparator result reduced to -1, 0 or 1. */
    private fun signOf(value: Int): Int = when {
        value < 0 -> -1
        value > 0 -> 1
        else -> 0
    }

    /** Negative when [a] should sort before [b], positive after, zero for a tie. */
    private fun expectedSign(a: Int, b: Int): Int = when {
        a < b -> -1
        a > b -> 1
        else -> 0
    }

    private external fun compareRenderPriority(
        aChannel: Int,
        aPriority: Int,
        bChannel: Int,
        bPriority: Int,
    ): Int

    private companion object {
        const val CHANNELS = 32
        const val MAX_PRIORITY = 3
        val PROBE_CHANNELS = listOf(0, 1, 15, 31)
    }
}
