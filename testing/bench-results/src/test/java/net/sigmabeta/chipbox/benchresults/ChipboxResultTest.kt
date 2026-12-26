package net.sigmabeta.chipbox.benchresults

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.sigmabeta.chipbox.benchresults.ChipboxRuns.audio
import net.sigmabeta.chipbox.benchresults.ChipboxRuns.cache
import net.sigmabeta.chipbox.benchresults.ChipboxRuns.run
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.PerfbenchJson

/**
 * The document a chipbox run writes in SAGE's schema: its keys are what a reader of
 * `results-<axis>.json` (a farm job, a dashboard import) sees, so they are pinned here.
 */
class ChipboxResultTest {
    @Test
    fun `a device document has SAGE's top-level keys with the corpus block under provenance`() {
        val json = documentOf(run(mapOf(audio("a.spc" to 1.0))))

        assertEquals(listOf("generated", "config", "machine", "axes", "fixture_hash", "provenance"), json.keys.toList())
        assertEquals(
            listOf("manufacturer", "model", "android_build", "abi", "thermal_status", "app_version"),
            json.getValue("machine").jsonObject.keys.toList(),
        )
        val provenance = json.getValue("provenance").jsonObject
        assertEquals(listOf("class", "chipbox_commit", "sage_commit", "corpus"), provenance.keys.toList())
        assertEquals("device", provenance.getValue("class").jsonPrimitive.content)
        assertEquals(
            listOf("root", "manifest", "snapshot_hash"),
            provenance.getValue("corpus").jsonObject.keys.toList(),
        )
    }

    @Test
    fun `the audio axis keeps its pre-SAGE keys and declares its primary metric`() {
        val axis = documentOf(run(mapOf(audio("a.spc" to 2.0, "broken.spc" to null))))
            .getValue("axes").jsonObject.getValue("audio").jsonObject

        assertEquals(listOf("class", "config", "results", "primary_metric"), axis.keys.toList())
        assertEquals("audio", axis.getValue("class").jsonPrimitive.content)
        assertEquals(listOf("sample_seconds", "repeats"), axis.getValue("config").jsonObject.keys.toList())
        val results = axis.getValue("results").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("path", "rtf", "cpu_s", "median", "min", "max", "samples", "error"),
            results.first().keys.toList(),
        )
        assertEquals("null", results.last().getValue("median").toString())
        assertEquals(
            """{"label":"render wall median (s)","field":"median","id_field":"path"}""",
            axis.getValue("primary_metric").toString(),
        )
    }

    @Test
    fun `the cache axis carries the probe's TSV columns as keys`() {
        val axis = documentOf(run(mapOf(cache("cold-warm-seek" to 0.02))))
            .getValue("axes").jsonObject.getValue("cache").jsonObject

        assertEquals(
            listOf(
                "scenario", "path", "opens", "cold_wall_s", "cold_ttff_s", "cold_loads", "cold_source",
                "warm_wall_median_s", "warm_ttff_median_s", "warm_loads_per_open", "warm_teardowns_per_open",
                "warm_source", "cached_frames", "sample_rate", "loudness_lufs", "seek_frames",
                "memory_growth_bytes", "error", "note",
            ),
            axis.getValue("results").jsonArray.single().jsonObject.keys.toList(),
        )
        assertEquals("scenario", axis.getValue("primary_metric").jsonObject.getValue("id_field").jsonPrimitive.content)
    }

    @Test
    fun `a document round-trips through SAGE's dialect and gives back chipbox's axes and provenance`() {
        val original = run(mapOf(audio("a.spc" to 2.0), cache("cold-warm-seek" to 0.02)))

        val json = PerfbenchJson.encodeToString(PerfResult.serializer(), original)
        val back = PerfbenchJson.decodeFromString(PerfResult.serializer(), json)

        assertEquals(original, back)
        assertEquals(original.axes.getValue(AUDIO_AXIS).audioResults(), back.axes.getValue(AUDIO_AXIS).audioResults())
        assertEquals(0.02, back.axes.getValue(CACHE_AXIS).cacheResults().single().warmWallMedianSeconds)
        assertEquals(ChipboxRuns.corpus, back.chipboxProvenance()?.corpus?.manifest)
    }

    @Test
    fun `a host document records the host facts in provenance and maps them onto the fingerprint`() {
        val result = run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST)

        assertEquals(ChipboxRuns.hostEnvironment, result.chipboxProvenance()?.host)
        assertEquals(HOST_MANUFACTURER, result.machine.manufacturer)
        assertEquals(ChipboxRuns.hostEnvironment.cpuModel, result.machine.model)
        assertEquals("abc1234", result.machine.appVersion)
        assertEquals(
            listOf("cpu_model", "cpu_cores", "os", "kernel", "jvm"),
            documentOf(result).getValue("provenance").jsonObject.getValue("host").jsonObject.keys.toList(),
        )
    }

    @Test
    fun `a device document has no host block`() {
        assertNull(run(mapOf(audio("a.spc" to 1.0))).chipboxProvenance()?.host)
        assertFalse("host" in documentOf(run(mapOf(audio("a.spc" to 1.0)))).getValue("provenance").jsonObject)
    }

    @Test
    fun `a device run's fixture hash is its library snapshot's hash, a host run's its manifest digest`() {
        assertEquals(ChipboxRuns.SNAPSHOT, run(mapOf(audio("a.spc" to 1.0))).fixtureHash)
        assertEquals(
            corpusFixtureHash(MachineClass.HOST, ChipboxRuns.corpus),
            run(mapOf(audio("a.spc" to 1.0)), machineClass = MachineClass.HOST).fixtureHash,
        )
    }

    @Test
    fun `the fixture hash is stable for one corpus and changes with the class or any manifest entry`() {
        val corpus = ChipboxRuns.corpus
        val device = corpusFixtureHash(MachineClass.DEVICE, corpus)

        assertEquals(device, corpusFixtureHash(MachineClass.DEVICE, corpus.map { it.copy() }))
        assertNotEquals(device, corpusFixtureHash(MachineClass.HOST, corpus))
        assertNotEquals(device, corpusFixtureHash(MachineClass.DEVICE, corpus.map { it.copy(bytes = it.bytes + 1) }))
        assertNotEquals(device, corpusFixtureHash(MachineClass.DEVICE, corpus.reversed()))
        assertEquals(64, device.length)
    }

    @Test
    fun `the host fixture hash matches the shell wrapper's literal digest for the same corpus`() {
        val root = Files.createTempDirectory("chipbox-fixture-hash").toFile()
        try {
            val files = listOf(
                ".hidden.spc" to "hidden",
                "Game/Z.spc" to "Z",
                "Game/a.spc" to "a",
                "Game/with space.spc" to "space",
                "Game/\u00f8.spc" to "nonascii",
            ).map { (relative, text) ->
                File(root, relative).also { file ->
                    file.parentFile.mkdirs()
                    file.writeText(text)
                }
            }

            assertEquals(
                "e2bae6352257f39b853385689db3c3baa2b778b8bd69d9c550cc44769dea11ec",
                corpusFixtureHash(MachineClass.HOST, corpusManifest(root, files)),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun documentOf(result: PerfResult): JsonObject =
        Json.parseToJsonElement(PerfbenchJson.encodeToString(PerfResult.serializer(), result)).jsonObject
}
