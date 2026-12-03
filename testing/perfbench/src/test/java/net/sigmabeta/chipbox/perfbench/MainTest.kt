package net.sigmabeta.chipbox.perfbench

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.sigmabeta.sage.perfbench.DeviceFingerprint
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.PerfbenchJson

/**
 * `diff` and `baseline` now belong to SAGE's CLI; chipbox's `perfbench` passes them through, so a
 * command line written against `:testing:perfbench:run` keeps working over chipbox documents.
 */
class MainTest {
    private val dir: File = Files.createTempDirectory("perfbench-main").toFile().apply { deleteOnExit() }

    @Test
    fun `diff is passed to SAGE's CLI and compares two chipbox audio documents`() {
        val baseline = write("baseline.json", audioRun(median = 2.0))
        val current = write("current.json", audioRun(median = 1.0))
        val report = File(dir, "report.json")

        main(arrayOf("diff", "--a", baseline.path, "--b", current.path, "--json", "--out", report.path))

        val json = Json.parseToJsonElement(report.readText()).jsonObject
        assertEquals(2.0, json.getValue("geometric_mean").jsonPrimitive.double)
    }

    @Test
    fun `diff over a different corpus is refused through SAGE's fixture hash`() {
        val baseline = write("baseline.json", audioRun(median = 1.0))
        val current = write("current.json", audioRun(median = 1.0, sha = "changed"))
        val report = File(dir, "report.json")
        val refusal = File(dir, "refusal.txt")

        main(
            arrayOf(
                "diff", "--a", baseline.path, "--b", current.path,
                "--out", report.path, "--refusal-out", refusal.path,
            ),
        )

        assertFalse(report.exists())
        assertTrue(refusal.readText().contains("fixture hash differs"), refusal.readText())
    }

    @Test
    fun `baseline is passed to SAGE's CLI and keeps the median recording`() {
        val runs = listOf(3.0, 1.0, 2.0).mapIndexed { i, median -> write("run-$i.json", audioRun(median)) }
        val out = File(dir, "baseline.json")

        main(arrayOf("baseline", "--runs", runs.joinToString(",") { it.path }, "--out", out.path))

        val merged = PerfbenchJson.decodeFromString(PerfResult.serializer(), out.readText())
        assertEquals(2.0, merged.axes.getValue(AUDIO_AXIS).audioResults().single().median)
    }

    private fun write(name: String, result: PerfResult): File =
        File(dir, name).apply { writeText(PerfbenchJson.encodeToString(PerfResult.serializer(), result)) }

    private fun audioRun(median: Double, sha: String = "aa"): PerfResult = chipboxResult(
        generated = "2026-12-01T00:00:00Z",
        scenarios = listOf("Game/a.spc"),
        machine = DeviceFingerprint("Google", "Pixel 7", "fp", "arm64-v8a", "none", "2.0.0"),
        provenance = ChipboxProvenance(
            machineClass = MachineClass.DEVICE,
            chipboxCommit = "abc1234",
            sageCommit = "def5678",
            corpus = CorpusRef("/corpus", listOf(CorpusEntry("Game/a.spc", sha, 1L)), snapshotHash = "snapshot-$sha"),
        ),
        axes = mapOf(
            AUDIO_AXIS to audioAxis(
                AudioAxisConfig(sampleSeconds = 30, repeats = 3),
                listOf(
                    AudioResult(path = "Game/a.spc", rtf = 30.0 / median, median = median, samples = listOf(median)),
                ),
            ),
        ),
    )
}
