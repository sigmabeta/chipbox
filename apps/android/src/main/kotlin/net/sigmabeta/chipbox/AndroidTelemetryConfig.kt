package net.sigmabeta.chipbox

import android.content.Context
import android.os.Build
import net.sigmabeta.chipbox.telemetry.real.TelemetryDevice
import net.sigmabeta.chipbox.telemetry.real.TelemetryEndpoint
import net.sigmabeta.chipbox.telemetry.real.TelemetryPlatform

/**
 * The Telemetry endpoint and write token from the `telemetry.properties` asset the build writes
 * (`apps/android/build.gradle.kts`), and this device's facts. A missing asset or blank values mean
 * Telemetry is not configured for this build.
 */
internal object AndroidTelemetryConfig {
    const val ASSET_NAME = "telemetry.properties"

    fun endpoint(context: Context): TelemetryEndpoint = endpoint(
        runCatching { context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() } }.getOrNull(),
    )

    /** The endpoint in the asset's text ([text], null when the asset is missing). */
    fun endpoint(text: String?): TelemetryEndpoint {
        val entries = text.orEmpty().lineSequence()
            .filter { '=' in it }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        return TelemetryEndpoint(url = entries["url"].orEmpty(), token = entries["token"].orEmpty())
    }

    /** The OS release, the model name and the primary ABI: coarse facts any app can read. */
    fun device(): TelemetryDevice = TelemetryDevice(
        platform = TelemetryPlatform.ANDROID,
        osVersion = Build.VERSION.RELEASE.orEmpty(),
        modelIdentifier = Build.MODEL.orEmpty(),
        abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
    )
}
