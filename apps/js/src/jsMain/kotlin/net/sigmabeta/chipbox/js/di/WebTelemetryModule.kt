package net.sigmabeta.chipbox.js.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.real.ChipboxTelemetryReporter
import net.sigmabeta.chipbox.telemetry.real.InstallIdStore
import net.sigmabeta.chipbox.telemetry.real.TelemetryDevice
import net.sigmabeta.chipbox.telemetry.real.TelemetryEndpoint
import net.sigmabeta.chipbox.telemetry.real.TelemetryPlatform
import net.sigmabeta.chipbox.telemetry.real.TelemetrySession
import net.sigmabeta.chipbox.telemetry.real.withoutTelemetry
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * The browser half of Telemetry (the rest is `TelemetryBindings`, listed on the graph): the
 * reporter over Ktor's JS (fetch) engine, with the endpoint and token from `telemetry-config.js`,
 * which the build writes into the distribution and `index.html` loads before `chipbox.js`. The
 * queue lives in the app's in-memory [FileSystem], so unsent Events do not outlive the tab; the
 * Install id and the consent setting persist in `localStorage` like every other setting. Started
 * from `JsMain`.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object WebTelemetryModule {
    @Provides
    @SingleIn(AppScope::class)
    @Suppress("LongParameterList")
    fun provideTelemetryReporter(
        fileSystem: FileSystem,
        session: TelemetrySession,
        installIdStore: InstallIdStore,
        consent: TelemetryConsent,
        appInfo: AppInfo,
        scope: CoroutineScope,
        dispatchers: SageDispatchers,
        hatchet: Hatchet,
    ): ChipboxTelemetryReporter = ChipboxTelemetryReporter(
        endpoint = webTelemetryEndpoint(),
        device = TelemetryDevice(
            platform = TelemetryPlatform.WEB,
            osVersion = window.navigator.platform,
            modelIdentifier = "",
            abi = "",
        ),
        session = session,
        installIdStore = installIdStore,
        consent = consent,
        appInfo = appInfo,
        httpClient = { HttpClient(Js) },
        fileSystem = fileSystem,
        queuePath = "/telemetry/queue.jsonl".toPath(),
        scope = scope,
        dispatchers = dispatchers,
        // Its own failures are logged but never become error Events.
        hatchet = hatchet.withoutTelemetry(),
    )
}

/** The endpoint `telemetry-config.js` set on `globalThis.chipboxTelemetry`; blank when the page did not load it. */
private fun webTelemetryEndpoint(): TelemetryEndpoint {
    val config: dynamic = js("globalThis.chipboxTelemetry")
    if (config == null || config == undefined) return TelemetryEndpoint(url = "", token = "")
    return TelemetryEndpoint(url = (config.url as? String).orEmpty(), token = (config.token as? String).orEmpty())
}
