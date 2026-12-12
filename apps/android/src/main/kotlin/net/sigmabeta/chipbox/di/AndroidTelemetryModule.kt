package net.sigmabeta.chipbox.di

import android.content.Context
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.AndroidTelemetryConfig
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.real.ChipboxTelemetryReporter
import net.sigmabeta.chipbox.telemetry.real.InstallIdStore
import net.sigmabeta.chipbox.telemetry.real.TelemetrySession
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * The Android half of Telemetry (the rest is `TelemetryBindings`, listed on the graph): the
 * reporter over OkHttp, queueing in `filesDir/telemetry/queue.jsonl` (private, wiped with the
 * app's data). Started from `ChipboxApplication.onCreate`. No network-status provider is bound in
 * this app, so the reporter relies on its own retry and backoff.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object AndroidTelemetryModule {
    @Provides
    @SingleIn(AppScope::class)
    @Suppress("LongParameterList")
    fun provideTelemetryReporter(
        context: Context,
        session: TelemetrySession,
        installIdStore: InstallIdStore,
        consent: TelemetryConsent,
        appInfo: AppInfo,
        scope: CoroutineScope,
        dispatchers: SageDispatchers,
        hatchet: Hatchet,
    ): ChipboxTelemetryReporter = ChipboxTelemetryReporter(
        endpoint = AndroidTelemetryConfig.endpoint(context),
        device = AndroidTelemetryConfig.device(),
        session = session,
        installIdStore = installIdStore,
        consent = consent,
        appInfo = appInfo,
        httpClient = { HttpClient(OkHttp) },
        fileSystem = FileSystem.SYSTEM,
        queuePath = context.filesDir.resolve("telemetry").resolve("queue.jsonl").toOkioPath(),
        scope = scope,
        dispatchers = dispatchers,
        hatchet = hatchet,
    )
}
