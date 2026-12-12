package net.sigmabeta.chipbox.telemetry.real

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.TelemetryPlay
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.sage.analytics.Analytics
import net.sigmabeta.sage.analytics.NoopAnalytics
import net.sigmabeta.sage.analytics.http.AnalyticsHttpConfig
import net.sigmabeta.sage.analytics.http.AnalyticsHttpReporter
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.connectivity.NetworkStatusProvider
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path

/**
 * Chipbox's **Telemetry** for one launch: SAGE's [AnalyticsHttpReporter] under the `chipbox`
 * service, with the stored Install id, this [session] and [device] as resource attributes, and
 * [consent] as its consent check. Each app graph builds one and binds [analytics] and [telemetry].
 *
 * A blank [endpoint] binds SAGE's [NoopAnalytics] and a [telemetry] that records nothing: no
 * client is made, no file is touched and nothing is sent, so dev builds and forks stay silent.
 *
 * [start] reads the Install id and the stored consent on [scope], builds the reporter, hands it
 * whatever was recorded meanwhile, records `app_open` and starts sending. The platform supplies the
 * Ktor engine ([httpClient], called once and only when configured), the [fileSystem] and the
 * [queuePath] of the reporter's on-disk queue.
 */
@Suppress("LongParameterList")
class ChipboxTelemetryReporter(
    private val endpoint: TelemetryEndpoint,
    private val device: TelemetryDevice,
    private val session: TelemetrySession,
    private val installIdStore: InstallIdStore,
    private val consent: TelemetryConsent,
    private val appInfo: AppInfo,
    private val httpClient: () -> HttpClient,
    private val fileSystem: FileSystem,
    private val queuePath: Path,
    private val scope: CoroutineScope,
    private val dispatchers: SageDispatchers,
    private val hatchet: Hatchet,
    private val networkStatusProvider: NetworkStatusProvider? = null,
) {
    private val noop = NoopAnalytics(hatchet)
    private val deferredAnalytics = DeferredAnalytics(noop)
    private val deferredSink = DeferredTelemetrySink()

    /** The app's [Analytics]: SAGE's no-op when unconfigured, else the reporter's once started. */
    val analytics: Analytics = if (endpoint.isBlank) noop else deferredAnalytics

    /** Records chipbox's own Events; inert when unconfigured. */
    val telemetry: ChipboxTelemetry =
        if (endpoint.isBlank) InertTelemetry else RealChipboxTelemetry(deferredSink, consent)

    /** Starts reporting. Does nothing when unconfigured; call once per launch. */
    fun start() {
        if (endpoint.isBlank) {
            hatchet.d("Telemetry is not configured for this build; nothing is sent.")
            return
        }
        scope.launch {
            val installId = installIdStore.installId()
            // Wait for the stored choice so a user who turned Telemetry off gets no app_open.
            consent.enabled.first()
            val reporter = AnalyticsHttpReporter.create(
                config = AnalyticsHttpConfig(
                    endpoint = endpoint.url,
                    token = endpoint.token,
                    installId = installId,
                    serviceName = SERVICE_NAME,
                    appInfo = appInfo,
                    consent = consent::isEnabled,
                    resourceAttributes = telemetryResourceAttributes(session, device),
                ),
                httpClient = httpClient(),
                fileSystem = fileSystem,
                queuePath = queuePath,
                scope = scope,
                dispatchers = dispatchers,
                hatchet = hatchet,
                networkStatusProvider = networkStatusProvider,
            )
            deferredAnalytics.attach(reporter.analytics)
            deferredSink.attach(reporter.sink)
            telemetry.recordAppOpen()
            reporter.start()
        }
    }

    private object InertTelemetry : ChipboxTelemetry {
        override fun recordAppOpen() = Unit

        override fun recordScreenView(destination: Any) = Unit

        override fun recordCrash(crash: TelemetryCrash) = Unit

        override fun recordError(operation: String, message: String) = Unit

        override fun recordPlay(play: TelemetryPlay) = Unit

        override fun recordSearch(resultCount: Int, screen: String) = Unit

        override fun recordAction(action: TelemetryAction, detail: TelemetryDetail?) = Unit

        override fun recordRescanFinished(games: Int, tracks: Int, failures: Int, skipped: Int) = Unit
    }

    companion object {
        /** The OTLP `service.name` every chipbox Event is sent under. */
        const val SERVICE_NAME = "chipbox"
    }
}
