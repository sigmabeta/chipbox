package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetryPlatform
import net.sigmabeta.sage.crash.CrashDirectory
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.telemetry.TelemetryPlatform
import net.sigmabeta.sage.telemetry.jvmTelemetryDevice
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * The desktop's own parts of Telemetry; `:cbox:common:telemetry` has the rest. Its files are under the same per-OS
 * app-data directory as the library and the settings (see `Main.kt`), where earlier versions already keep them.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object JvmTelemetryBindings {
    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetryPlatform(
        @Named("workDir") workDir: File,
        endpoint: TelemetryEndpoint,
    ): ChipboxTelemetryPlatform = ChipboxTelemetryPlatform(
        endpoint = endpoint,
        device = jvmTelemetryDevice(TelemetryPlatform.DESKTOP),
        httpClient = { HttpClient(OkHttp) },
        fileSystem = FileSystem.SYSTEM,
        queuePath = File(workDir, "telemetry/queue.jsonl").toOkioPath(),
    )

    @Provides
    @SingleIn(AppScope::class)
    fun provideCrashDirectory(@Named("workDir") workDir: File): CrashDirectory =
        CrashDirectory(File(workDir, "crashes"))
}
