package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.File
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.crash.CrashReportStore
import net.sigmabeta.chipbox.crash.real.CrashTelemetryDrain
import net.sigmabeta.chipbox.jvm.TelemetryBuildConfig
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.real.ChipboxTelemetryReporter
import net.sigmabeta.chipbox.telemetry.real.InstallIdStore
import net.sigmabeta.chipbox.telemetry.real.TelemetryDevice
import net.sigmabeta.chipbox.telemetry.real.TelemetryEndpoint
import net.sigmabeta.chipbox.telemetry.real.TelemetryErrorForwarder
import net.sigmabeta.chipbox.telemetry.real.TelemetryPlatform
import net.sigmabeta.chipbox.telemetry.real.TelemetrySession
import net.sigmabeta.chipbox.telemetry.real.withoutTelemetry
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.storage.common.Storage
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * The desktop half of Telemetry (the rest is `TelemetryBindings`, listed on the graph): the
 * reporter over OkHttp, queueing in `<appDataDir>/telemetry/queue.jsonl`, with the endpoint and
 * token from the generated `TelemetryBuildConfig`. Started from `Main.kt`. No network-status
 * provider is bound in this app, so the reporter relies on its own retry and backoff.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object JvmTelemetryModule {
    @Provides
    @SingleIn(AppScope::class)
    @Suppress("LongParameterList")
    fun provideTelemetryReporter(
        @Named("workDir") workDir: File,
        session: TelemetrySession,
        installIdStore: InstallIdStore,
        consent: TelemetryConsent,
        appInfo: AppInfo,
        scope: CoroutineScope,
        dispatchers: SageDispatchers,
        hatchet: Hatchet,
    ): ChipboxTelemetryReporter = ChipboxTelemetryReporter(
        endpoint = TelemetryEndpoint(url = TelemetryBuildConfig.URL, token = TelemetryBuildConfig.TOKEN),
        device = desktopTelemetryDevice(),
        session = session,
        installIdStore = installIdStore,
        consent = consent,
        appInfo = appInfo,
        httpClient = { HttpClient(OkHttp) },
        fileSystem = FileSystem.SYSTEM,
        queuePath = File(File(workDir, "telemetry"), "queue.jsonl").toOkioPath(),
        scope = scope,
        dispatchers = dispatchers,
        // Its own failures are logged but never become error Events.
        hatchet = hatchet.withoutTelemetry(),
    )

    @Provides
    @SingleIn(AppScope::class)
    fun provideCrashTelemetryDrain(
        crashReportStore: CrashReportStore,
        storage: Storage,
        consent: TelemetryConsent,
        telemetry: ChipboxTelemetry,
    ): CrashTelemetryDrain = CrashTelemetryDrain(crashReportStore, storage, consent, telemetry)
}

/**
 * What `Main.kt` needs to finish starting Telemetry: the forwarder that turns logged errors into
 * `error` Events, the drain that sends the previous runs' crashes, and the scope the launch code
 * runs on. Contributed to the app graph, so launch code reads it with `asContribution` — the same
 * shape as Android's launch contribution, so both platforms launch the drain one way.
 */
@ContributesTo(AppScope::class)
interface JvmTelemetryLaunch {
    val telemetryErrorForwarder: TelemetryErrorForwarder
    val crashTelemetryDrain: CrashTelemetryDrain
    val telemetryScope: CoroutineScope
    val telemetryDispatchers: SageDispatchers
}

/**
 * The OS name and version (`Linux 6.8.0`, `Windows 11 10.0`, `Mac OS X 15.1`) and the JVM's
 * `os.arch` as the ABI. A desktop has no cheap, non-identifying model name, so it is `unknown`.
 */
internal fun desktopTelemetryDevice(): TelemetryDevice = TelemetryDevice(
    platform = TelemetryPlatform.DESKTOP,
    osVersion = listOfNotNull(System.getProperty("os.name"), System.getProperty("os.version")).joinToString(" "),
    modelIdentifier = "",
    abi = System.getProperty("os.arch").orEmpty(),
)
