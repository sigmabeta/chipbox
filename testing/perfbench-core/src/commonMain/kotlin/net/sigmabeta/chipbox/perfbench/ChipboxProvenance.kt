package net.sigmabeta.chipbox.perfbench

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import net.sigmabeta.sage.perfbench.PerfResult
import net.sigmabeta.sage.perfbench.PerfbenchJson

/**
 * Which kind of machine measured a run. SAGE's schema has one fingerprint shape (a device), so a host
 * run says what it is here, and the class is part of the fixture hash: a host run and a device run
 * are never compared.
 */
@Serializable
enum class MachineClass(val label: String) {
    @SerialName("host")
    HOST("host"),

    @SerialName("device")
    DEVICE("device"),
}

/**
 * The corpus actually measured: a reference to its root plus the ordered manifest of
 * `{path, sha256, bytes}` for every file read. Two runs are only comparable when their manifests
 * match (the fixture hash is built from it); [snapshotHash] names the library snapshot a device run
 * was seeded from, when there is one.
 */
@Serializable
data class CorpusRef(
    val root: String,
    val manifest: List<CorpusEntry> = emptyList(),
    @SerialName("snapshot_hash") val snapshotHash: String? = null,
)

/** One corpus file: its path relative to the corpus root, its content hash, and its size. */
@Serializable
data class CorpusEntry(
    val path: String,
    val sha256: String,
    val bytes: Long,
)

/**
 * What chipbox records about a run in SAGE's free-form `provenance` object: the machine class, the
 * two source commits, the corpus block, and, for a host run, the host facts. SAGE never reads it; it
 * round-trips through SAGE's diff and baseline untouched.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ChipboxProvenance(
    @SerialName("class") val machineClass: MachineClass,
    @SerialName("chipbox_commit") val chipboxCommit: String,
    @SerialName("sage_commit") val sageCommit: String,
    val corpus: CorpusRef,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val host: HostEnvironment? = null,
) {
    /** This record as the JSON object SAGE stores under `provenance`. */
    fun toJson(): JsonObject = PerfbenchJson.encodeToJsonElement(serializer(), this).jsonObject
}

/** The chipbox record a [PerfResult] carries, or `null` when it has none (or one this can't read). */
fun PerfResult.chipboxProvenance(): ChipboxProvenance? = provenance?.let { json ->
    runCatching { PerfbenchJson.decodeFromJsonElement(ChipboxProvenance.serializer(), json) }.getOrNull()
}
