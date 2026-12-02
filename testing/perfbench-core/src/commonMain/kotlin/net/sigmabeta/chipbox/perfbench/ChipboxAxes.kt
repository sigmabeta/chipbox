package net.sigmabeta.chipbox.perfbench

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import net.sigmabeta.sage.perfbench.Axis
import net.sigmabeta.sage.perfbench.GenericAxis
import net.sigmabeta.sage.perfbench.PerfbenchJson

/** The `class` (and `PerfResult.axes` key) of chipbox's audio axis. */
const val AUDIO_AXIS = "audio"

/** The `class` (and `PerfResult.axes` key) of chipbox's production-cache axis. */
const val CACHE_AXIS = "cache"

/**
 * How SAGE compares and baselines an app-defined axis: each `results` entry is keyed by its
 * [idField] string and costed by its numeric [field] (lower is better). Written into the axis object
 * as `primary_metric`; see SAGE's `GenericAxis`.
 */
@Serializable
data class PrimaryMetricSpec(
    val label: String,
    val field: String,
    @SerialName("id_field") val idField: String,
)

/**
 * The audio axis's cost: the render wall median, keyed by the corpus-relative path. Not `rtf`: the
 * diff contract is lower-is-better, and RTF is higher-is-better. An errored file has no `median`,
 * so it stays in the scenario set without being compared.
 */
val AUDIO_PRIMARY_METRIC = PrimaryMetricSpec(label = "render wall median (s)", field = "median", idField = "path")

/**
 * The cache axis's cost: the median wall time of a warm (complete-cache) open, keyed by scenario.
 * Only the cold/warm scenarios carry it; the memory and error scenarios are recorded but not compared.
 */
val CACHE_PRIMARY_METRIC =
    PrimaryMetricSpec(label = "warm open wall median (s)", field = "warm_wall_median_s", idField = "scenario")

/** The fixed sample wall and repeat count an audio axis was measured with. */
@Serializable
data class AudioAxisConfig(
    @SerialName("sample_seconds") val sampleSeconds: Int,
    val repeats: Int,
)

/**
 * One corpus file's audio measurement, keyed by [path] (relative to the corpus root, `/`-separated).
 *
 * [rtf] is the machine-independent headline: the rendered audio duration divided by the median
 * wall-clock render time. [median]/[min]/[max] and [samples] describe the wall-clock seconds
 * across the timed repeats; [cpuSeconds] is the median thread CPU time, a secondary metric that
 * shows how much of the wall time was actual compute (`null` when the JVM can't report CPU time).
 *
 * A file that fails to render is recorded rather than dropped: [error] carries the failure and the
 * numeric fields are `null` (a special float would not encode), so a run never silently shrinks.
 */
@Serializable
data class AudioResult(
    val path: String,
    val rtf: Double? = null,
    @SerialName("cpu_s") val cpuSeconds: Double? = null,
    val median: Double? = null,
    val min: Double? = null,
    val max: Double? = null,
    val samples: List<Double> = emptyList(),
    val error: String? = null,
)

/**
 * One production-cache probe scenario on a device. The fields are the columns of the probe's
 * `cache-device.tsv`; each scenario fills only the ones it measures and leaves the rest `null`
 * (a non-finite reading, such as the loudness of silence, is recorded as `null` too, since JSON has
 * no special floats).
 */
@Serializable
data class CacheResult(
    val scenario: String,
    val path: String,
    val opens: Int? = null,
    @SerialName("cold_wall_s") val coldWallSeconds: Double? = null,
    @SerialName("cold_ttff_s") val coldFirstFrameSeconds: Double? = null,
    @SerialName("cold_loads") val coldLoads: Int? = null,
    @SerialName("cold_source") val coldSource: String? = null,
    @SerialName("warm_wall_median_s") val warmWallMedianSeconds: Double? = null,
    @SerialName("warm_ttff_median_s") val warmFirstFrameMedianSeconds: Double? = null,
    @SerialName("warm_loads_per_open") val warmLoadsPerOpen: Double? = null,
    @SerialName("warm_teardowns_per_open") val warmTeardownsPerOpen: Double? = null,
    @SerialName("warm_source") val warmSource: String? = null,
    @SerialName("cached_frames") val cachedFrames: Long? = null,
    @SerialName("sample_rate") val sampleRate: Int? = null,
    @SerialName("loudness_lufs") val loudnessLufs: Double? = null,
    @SerialName("seek_frames") val seekFrames: Int? = null,
    @SerialName("memory_growth_bytes") val memoryGrowthBytes: Long? = null,
    val error: String? = null,
    val note: String = "",
)

/** The axis object an app-defined axis is written as, minus its `class` key (SAGE writes that). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class AudioAxisBody(
    val config: AudioAxisConfig,
    val results: List<AudioResult>,
    @SerialName("primary_metric") @EncodeDefault val primaryMetric: PrimaryMetricSpec = AUDIO_PRIMARY_METRIC,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class CacheAxisBody(
    val results: List<CacheResult>,
    @SerialName("primary_metric") @EncodeDefault val primaryMetric: PrimaryMetricSpec = CACHE_PRIMARY_METRIC,
)

/**
 * The audio axis as a SAGE app-defined axis: `config` and `results` exactly as before the move to
 * SAGE's harness, plus the `primary_metric` that tells SAGE's diff and baseline how to compare it.
 */
fun audioAxis(config: AudioAxisConfig, results: List<AudioResult>): GenericAxis =
    GenericAxis(AUDIO_AXIS, encodeBody(AudioAxisBody.serializer(), AudioAxisBody(config, results)))

/** The production-cache probe's scenarios as a SAGE app-defined axis, compared by [CACHE_PRIMARY_METRIC]. */
fun cacheAxis(results: List<CacheResult>): GenericAxis =
    GenericAxis(CACHE_AXIS, encodeBody(CacheAxisBody.serializer(), CacheAxisBody(results)))

/** The audio results an [audioAxis] carries; empty when this is not an audio axis. */
fun Axis.audioResults(): List<AudioResult> = genericResults(AUDIO_AXIS, AudioResult.serializer())

/** The cache results a [cacheAxis] carries; empty when this is not a cache axis. */
fun Axis.cacheResults(): List<CacheResult> = genericResults(CACHE_AXIS, CacheResult.serializer())

private fun <T> encodeBody(serializer: KSerializer<T>, body: T): JsonObject =
    PerfbenchJson.encodeToJsonElement(serializer, body).jsonObject

private fun <T> Axis.genericResults(type: String, serializer: KSerializer<T>): List<T> {
    val results = (this as? GenericAxis)?.takeIf { it.type == type }?.body?.get("results")
    return results?.let { PerfbenchJson.decodeFromJsonElement(ListSerializer(serializer), it) }.orEmpty()
}
