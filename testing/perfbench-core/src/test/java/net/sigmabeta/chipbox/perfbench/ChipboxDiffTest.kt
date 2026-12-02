package net.sigmabeta.chipbox.perfbench

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.audio
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.cache
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.run
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.startup
import net.sigmabeta.chipbox.perfbench.ChipboxRuns.ui
import net.sigmabeta.sage.perfbench.DiffOutcome
import net.sigmabeta.sage.perfbench.DiffRefusal
import net.sigmabeta.sage.perfbench.DiffReport
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.compareRuns

/**
 * Chipbox's axes compared through SAGE's `compareRuns`: the cases chipbox's own diff covered before
 * it was replaced, so the move to SAGE's harness keeps every ratio and every refusal.
 */
class ChipboxDiffTest {
    @Test
    fun `compares the audio axis by render median keyed by path with a ratio above one for a faster current`() {
        val report = compared(
            run(mapOf(audio("a.spc" to 2.0, "b.spc" to 4.0))),
            run(mapOf(audio("a.spc" to 1.0, "b.spc" to 4.0))),
        )

        val axis = report.axes.single()
        assertEquals(AUDIO_AXIS, axis.axis)
        assertEquals("render wall median (s)", axis.metricLabel)
        assertEquals(listOf("a.spc" to 2.0, "b.spc" to 1.0), axis.scenarios.map { it.scenario to it.ratio })
    }

    @Test
    fun `pairs audio results by path and skips an errored entry`() {
        val report = compared(
            run(mapOf(audio("a.spc" to 2.0, "broken.spc" to null))),
            run(mapOf(audio("a.spc" to 2.0, "broken.spc" to null))),
        )

        assertEquals(listOf("a.spc"), report.axes.single().scenarios.map { it.scenario })
    }

    @Test
    fun `compares the ui axis by frame p50 and the startup axis by time to first content p50`() {
        val report = compared(
            run(mapOf(ui(UiScenario.HOME_SCROLL.id to 10.0), startup(StartupScenario.COLD.id to 600.0))),
            run(mapOf(ui(UiScenario.HOME_SCROLL.id to 5.0), startup(StartupScenario.COLD.id to 300.0))),
        )

        assertEquals(listOf("startup", "ui"), report.axes.map { it.axis })
        assertEquals(listOf(2.0, 2.0), report.axes.map { it.geometricMean })
        assertEquals(2.0, report.geometricMean, 1e-9)
    }

    @Test
    fun `compares the cache axis by warm open median and records the other scenarios uncompared`() {
        val report = compared(
            run(mapOf(cache("cold-warm-seek" to 0.02, "sustained-core" to null))),
            run(mapOf(cache("cold-warm-seek" to 0.04, "sustained-core" to null))),
        )

        val axis = report.axes.single()
        assertEquals("warm open wall median (s)", axis.metricLabel)
        assertEquals(listOf("cold-warm-seek" to 0.5), axis.scenarios.map { it.scenario to it.ratio })
        assertTrue(report.regressed)
    }

    @Test
    fun `refuses a host run against a device run over the same corpus`() {
        val refusal = refused(
            run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST),
            run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.DEVICE),
        )

        assertIs<DiffRefusal.FixtureHashMismatch>(refusal)
    }

    @Test
    fun `refuses device runs seeded from a different library snapshot`() {
        assertIs<DiffRefusal.FixtureHashMismatch>(
            refused(run(mapOf(audio("a.spc" to 1.0))), run(mapOf(audio("a.spc" to 1.0)), snapshotHash = "other")),
        )
    }

    @Test
    fun `refuses host runs measured over a different corpus manifest`() {
        val changed = ChipboxRuns.corpus.map { if (it.path.endsWith("b.spc")) it.copy(sha256 = "cc") else it }

        assertIs<DiffRefusal.FixtureHashMismatch>(
            refused(
                run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST),
                run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST, manifest = changed),
            ),
        )
    }

    @Test
    fun `refuses host runs whose manifest holds the same files in a different order`() {
        assertIs<DiffRefusal.FixtureHashMismatch>(
            refused(
                run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST),
                run(
                    mapOf(audio("a.spc" to 1.0)),
                    machineClass = MachineClass.HOST,
                    manifest = ChipboxRuns.corpus.reversed(),
                ),
            ),
        )
    }

    @Test
    fun `refuses an audio path-set difference, errored paths included`() {
        val refusal = refused(
            run(mapOf(audio("a.spc" to 1.0, "broken.spc" to null))),
            run(mapOf(audio("a.spc" to 1.0))),
        )

        assertEquals(DiffRefusal.ScenarioSetMismatch(listOf("audio:broken.spc"), emptyList()), refusal)
    }

    @Test
    fun `refuses when every audio file errored so there is nothing measurable`() {
        assertEquals(
            DiffRefusal.EmptyScenarioSet,
            refused(run(mapOf(audio("broken.spc" to null))), run(mapOf(audio("broken.spc" to null)))),
        )
    }

    @Test
    fun `a matching run compares even when the machines within the class differ`() {
        val other = ChipboxRuns.pixel.copy(model = "Pixel 6a", thermalStatus = "light", appVersion = "2.0.1")

        compared(run(mapOf(audio("a.spc" to 1.0))), run(mapOf(audio("a.spc" to 1.0)), machine = other))
    }

    private fun compared(baseline: PerfResult, current: PerfResult): DiffReport =
        assertIs<DiffOutcome.Compared>(compareRuns(baseline, current)).report

    private fun refused(baseline: PerfResult, current: PerfResult): DiffRefusal =
        assertIs<DiffOutcome.Refused>(compareRuns(baseline, current)).reason
}
