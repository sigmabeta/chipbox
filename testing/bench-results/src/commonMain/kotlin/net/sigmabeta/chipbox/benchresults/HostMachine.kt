package net.sigmabeta.chipbox.benchresults

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.sigmabeta.sage.perfbench.DeviceFingerprint

/** What a host run puts in the fingerprint's `manufacturer`, so it never reads as a phone. */
const val HOST_MANUFACTURER = "host"

/** What a host run puts in the fingerprint's `abi` and `thermal_status`: the JVM reports neither. */
const val HOST_UNKNOWN = "unknown"

/**
 * The raw host facts a host run records, decoupled from how they were probed. Kept whole in the
 * run's provenance (`host`), under the key names the host fingerprint used before SAGE's schema.
 */
@Serializable
data class HostEnvironment(
    @SerialName("cpu_model") val cpuModel: String,
    @SerialName("cpu_cores") val cpuCores: Int,
    val os: String,
    val kernel: String,
    val jvm: String,
)

/**
 * The fingerprint a host run writes. SAGE's result schema has only a device fingerprint, so the host
 * facts are mapped onto it: `manufacturer` is [HOST_MANUFACTURER], `model` the CPU, `android_build`
 * the OS and kernel, and `app_version` the chipbox commit. The whole [environment] is also kept in
 * the provenance, and the machine class is part of the fixture hash, so a host run is never compared
 * with a device run.
 */
fun hostMachine(environment: HostEnvironment, chipboxCommit: String): DeviceFingerprint = DeviceFingerprint(
    manufacturer = HOST_MANUFACTURER,
    model = environment.cpuModel,
    androidBuild = "${environment.os} ${environment.kernel}",
    abi = HOST_UNKNOWN,
    thermalStatus = HOST_UNKNOWN,
    appVersion = chipboxCommit,
)
