package net.sigmabeta.chipbox.benchresults

import net.sigmabeta.sage.perfbench.Axis
import net.sigmabeta.sage.perfbench.DeviceFingerprint
import net.sigmabeta.sage.perfbench.PerfConfig
import net.sigmabeta.sage.perfbench.PerfResult

/** Bumped only if the fixture-hash input below changes; it is part of what is hashed. */
private const val FIXTURE_HASH_VERSION = "chipbox-corpus-v1"

/**
 * The fixture hash of a run that has no library snapshot (a host run): the SHA-256 of the machine
 * class and the ordered corpus [manifest] (each entry's path, content hash and size). A different,
 * added, removed or reordered file changes it, and so does the class, so a host run is never compared
 * with a device run.
 */
fun corpusFixtureHash(machineClass: MachineClass, manifest: List<CorpusEntry>): String {
    val text = buildString {
        append(FIXTURE_HASH_VERSION).append('\n')
        append("class=").append(machineClass.label).append('\n')
        manifest.forEach { append(it.path).append('\t').append(it.sha256).append('\t').append(it.bytes).append('\n') }
    }
    return sha256Hex(text.encodeToByteArray())
}

/**
 * The fixture hash a chipbox run carries; SAGE's diff refuses two runs whose hashes differ.
 *
 * A device run is seeded from a library snapshot, and its fixture hash **is** that snapshot's SHA-256
 * ([CorpusRef.snapshotHash]): the value the device-farm dashboards have always tagged a device run's
 * corpus with, so their series continue across the move to SAGE's harness. A run without a snapshot
 * (the host audio axis) uses [corpusFixtureHash] instead. The two never coincide (one hashes a file,
 * the other a manifest digest), so a host run and a device run are never compared.
 */
fun fixtureHashOf(provenance: ChipboxProvenance): String =
    provenance.corpus.snapshotHash ?: corpusFixtureHash(provenance.machineClass, provenance.corpus.manifest)

/**
 * Assembles one chipbox run in SAGE's result schema: [machine] as the fingerprint, [fixtureHashOf]
 * as the fixture hash, and [provenance] (commits, corpus block, host facts) as SAGE's free-form
 * `provenance`. [scenarios] is what the run set out to measure, in report order.
 */
fun chipboxResult(
    generated: String,
    scenarios: List<String>,
    machine: DeviceFingerprint,
    provenance: ChipboxProvenance,
    axes: Map<String, Axis>,
): PerfResult = PerfResult(
    generated = generated,
    config = PerfConfig(scenarios = scenarios),
    machine = machine,
    axes = axes,
    fixtureHash = fixtureHashOf(provenance),
    provenance = provenance.toJson(),
)
