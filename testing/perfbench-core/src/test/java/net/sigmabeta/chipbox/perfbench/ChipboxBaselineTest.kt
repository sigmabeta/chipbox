package net.sigmabeta.chipbox.perfbench

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.audio
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.run
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.ui
import net.sigmabeta.sage.perfbench.BaselineOutcome
import net.sigmabeta.sage.perfbench.DiffRefusal
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.medianBaseline

/** Chipbox's axes merged into a Baseline by SAGE's `medianBaseline`, as chipbox's own merge did. */
class ChipboxBaselineTest {
    @Test
    fun `takes each audio file's whole entry from the recording with the median render time`() {
        val merged = merged(
            run(mapOf(audio("a.spc" to 3.0, "b.spc" to 1.0))),
            run(mapOf(audio("a.spc" to 1.0, "b.spc" to 2.0))),
            run(mapOf(audio("a.spc" to 2.0, "b.spc" to 3.0))),
        )

        val results = merged.result.axes.getValue(AUDIO_AXIS).audioResults()
        assertEquals(listOf(2.0, 2.0), results.map { it.median })
        assertEquals(listOf(15.0, 15.0), results.map { it.rtf })
    }

    @Test
    fun `keeps an audio entry no recording could measure from the newest recording`() {
        val merged = merged(
            run(mapOf(audio("a.spc" to 1.0, "broken.spc" to null))),
            run(mapOf(audio("a.spc" to 1.0, "broken.spc" to null))),
        )

        assertEquals("no audio produced", merged.result.axes.getValue(AUDIO_AXIS).audioResults()[1].error)
    }

    @Test
    fun `keeps the newest recording's fingerprint, fixture hash and chipbox provenance`() {
        val newest = run(mapOf(ui(UiScenario.HOME_SCROLL.id to 5.0)), generated = "2026-12-02T00:00:00Z")
        val merged = merged(run(mapOf(ui(UiScenario.HOME_SCROLL.id to 6.0))), newest)

        assertEquals(newest.generated, merged.result.generated)
        assertEquals(newest.fixtureHash, merged.result.fixtureHash)
        assertEquals(newest.chipboxProvenance(), merged.result.chipboxProvenance())
    }

    @Test
    fun `refuses recordings seeded from different snapshots`() {
        val outcome = medianBaseline(
            listOf(
                run(mapOf(audio("a.spc" to 1.0))),
                run(mapOf(audio("a.spc" to 1.0)), snapshotHash = "other"),
            ),
        )

        assertIs<DiffRefusal.FixtureHashMismatch>(assertIs<BaselineOutcome.Refused>(outcome).reason)
    }

    private fun merged(vararg recordings: PerfResult): BaselineOutcome.Merged =
        assertIs<BaselineOutcome.Merged>(medianBaseline(recordings.toList()))
}
