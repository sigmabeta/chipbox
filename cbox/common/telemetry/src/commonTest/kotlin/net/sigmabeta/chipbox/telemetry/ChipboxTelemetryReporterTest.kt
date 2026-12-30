@file:OptIn(ExperimentalCoroutinesApi::class)

package net.sigmabeta.chipbox.telemetry

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.storage.common.AreaStorage
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.storage.common.StorageArea
import net.sigmabeta.sage.telemetry.InstallIdStore
import net.sigmabeta.sage.telemetry.StorageTelemetryConsent
import net.sigmabeta.sage.telemetry.TelemetryConsent
import net.sigmabeta.sage.telemetry.TelemetryDetail
import net.sigmabeta.sage.telemetry.TelemetryDevice
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.telemetry.TelemetryPlatform
import net.sigmabeta.sage.telemetry.TelemetryReporter
import net.sigmabeta.sage.telemetry.TelemetrySession
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.FakeTelemetryConsent
import net.sigmabeta.sage.testing.single
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

/** What chipbox's reporter sends to a collector, on every platform. */
class ChipboxTelemetryReporterTest {
    private val bodies = mutableListOf<String>()
    private val tokens = mutableListOf<String?>()
    private var clientsMade = 0

    @Test
    fun `a reporting build sends chipbox's name, screens, plays and actions with the write token`() = runTest {
        val reporter = reporter(endpointUrl = "https://collector.example.com/v1/logs")
        reporter.telemetry.recordScreenView(Search)
        reporter.telemetry.recordSearch(resultCount = 7, destination = Search)
        reporter.telemetry.recordAction(
            ChipboxAction.FAVORITE_TOGGLED,
            TelemetryDetail.of(ChipboxDetailName.KIND, FavoriteKind.TRACK),
        )
        reporter.telemetry.recordPlay(TelemetryPlay("track-hash", "game-hash", emptyList(), "snes", "spc", 1))
        reporter.telemetry.recordRescanFinished(games = 1, tracks = 2, failures = 0, skipped = 0)

        reporter.start()
        advanceTimeBy(5.minutes)

        val sent = bodies.joinToString("\n")
        listOf(
            """"key":"service.name","value":{"stringValue":"chipbox"}""",
            "app_open",
            "screen_view",
            "search_performed",
            "\"Search\"",
            "\"kind=track\"",
            "\"track-hash\"",
            "rescan_finished",
        ).forEach { assertContains(sent, it) }
        assertEquals(setOf<String?>("Bearer test-token"), tokens.toSet())
    }

    @Test
    fun `a build without an endpoint makes no client`() = runTest {
        val reporter = reporter(endpointUrl = "")
        reporter.start()
        reporter.telemetry.recordPlay(TelemetryPlay("track-hash", null, emptyList(), "nes", "nsf", 1))
        advanceTimeBy(5.minutes)

        assertEquals(0, clientsMade)
        assertEquals(emptyList(), bodies)
    }

    @Test
    fun `nothing is sent with consent off`() = runTest {
        val reporter = reporter(
            endpointUrl = "https://collector.example.com/v1/logs",
            consent = FakeTelemetryConsent(initial = false),
        )
        reporter.start()
        reporter.telemetry.recordScreenView(Search)
        reporter.telemetry.recordPlay(TelemetryPlay("track-hash", null, emptyList(), "nes", "nsf", 1))
        reporter.telemetry.recordRescanFinished(games = 1, tracks = 2, failures = 0, skipped = 0)
        advanceTimeBy(5.minutes)

        assertEquals(emptyList(), bodies)
    }

    /**
     * Over the storage the browser uses, with a map for `window.localStorage`, which Node lacks. The keys are written
     * out: they are in users' browsers, and a renamed constant must fail here.
     */
    @Test
    fun `what an earlier version left in the browser keeps its Install id and opt-out`() = runTest {
        val area = MapStorageArea("telemetry.install_id" to "old-install-id", "setting.telemetry.enabled" to "false")
        val storage = AreaStorage(area)
        val consent = StorageTelemetryConsent(storage, backgroundScope, BluntHatchet())
        val reporter = reporter("https://collector.example.com/v1/logs", consent, storage)

        reporter.start()
        reporter.telemetry.recordScreenView(Search)
        advanceTimeBy(5.minutes)

        assertEquals(emptyList(), bodies)
        assertEquals("false", area.getItem("setting.telemetry.enabled"))

        consent.setEnabled(true)
        reporter.telemetry.recordScreenView(Search)
        advanceTimeBy(5.minutes)

        assertContains(bodies.single(), """"key":"service.instance.id","value":{"stringValue":"old-install-id"}""")
        assertEquals("old-install-id", area.getItem("telemetry.install_id"))
    }

    private data object Search

    private class MapStorageArea(vararg stored: Pair<String, String>) : StorageArea {
        private val items = mutableMapOf(*stored)

        override fun getItem(key: String): String? = items[key]

        override fun setItem(key: String, value: String) {
            items[key] = value
        }
    }

    private fun TestScope.reporter(
        endpointUrl: String,
        consent: TelemetryConsent = FakeTelemetryConsent(),
        storage: Storage = FakeStorage(),
    ): TelemetryReporter = ChipboxTelemetryBindings.provideTelemetryReporter(
        platform = ChipboxTelemetryPlatform(
            endpoint = TelemetryEndpoint(endpointUrl, "test-token"),
            device = TelemetryDevice(TelemetryPlatform.DESKTOP, osVersion = "", modelIdentifier = "", abi = ""),
            httpClient = {
                clientsMade++
                HttpClient(MockEngine) {
                    engine {
                        // Requests run on the test's virtual time too.
                        dispatcher = StandardTestDispatcher(testScheduler)
                        addHandler { request ->
                            bodies += request.body.toByteArray().decodeToString()
                            tokens += request.headers[HttpHeaders.Authorization]
                            respondOk()
                        }
                    }
                }
            },
            fileSystem = FakeFileSystem(),
            queuePath = "/telemetry/queue.jsonl".toPath(),
        ),
        session = TelemetrySession(),
        installIdStore = InstallIdStore(storage),
        consent = consent,
        appInfo = AppInfo(
            isDebug = false,
            versionName = "1.2.3",
            versionCode = 1,
            buildTimeMs = null,
            buildBranch = "main",
        ),
        scope = backgroundScope,
        dispatchers = SageDispatchers.single(StandardTestDispatcher(testScheduler)),
        hatchet = BluntHatchet(),
    )
}
