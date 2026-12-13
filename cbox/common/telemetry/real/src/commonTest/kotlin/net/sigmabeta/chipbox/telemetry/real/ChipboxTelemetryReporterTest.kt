package net.sigmabeta.chipbox.telemetry.real

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.analytics.NoopAnalytics
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.RecordingHatchet
import net.sigmabeta.sage.testing.single
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class ChipboxTelemetryReporterTest {
    private val fileSystem = FakeFileSystem()
    private val storage = FakeStorage()
    private var clientsMade = 0
    private var engineCalls = 0
    private val received = CompletableDeferred<Pair<String?, String>>()

    private fun client(): HttpClient {
        clientsMade++
        return HttpClient(
            MockEngine { request ->
                engineCalls++
                val body = request.body.toByteArray().decodeToString()
                received.complete(request.headers[HttpHeaders.Authorization] to body)
                respond("", HttpStatusCode.OK)
            },
        )
    }

    private fun TestScope.reporter(
        endpoint: TelemetryEndpoint,
        consent: TelemetryConsent = FakeTelemetryConsent(initial = true),
    ) = ChipboxTelemetryReporter(
        endpoint = endpoint,
        device = TelemetryDevice(
            TelemetryPlatform.DESKTOP,
            osVersion = "Linux 6.8",
            modelIdentifier = "",
            abi = "aarch64",
        ),
        session = TelemetrySession(id = "session-under-test"),
        installIdStore = InstallIdStore(storage),
        consent = consent,
        appInfo = AppInfo(
            isDebug = false,
            versionName = "1.2.3",
            versionCode = 10203,
            buildTimeMs = null,
            buildBranch = "main",
        ),
        httpClient = ::client,
        fileSystem = fileSystem,
        queuePath = "/data/telemetry/queue.jsonl".toPath(),
        scope = backgroundScope,
        dispatchers = SageDispatchers.single(StandardTestDispatcher(testScheduler)),
        hatchet = RecordingHatchet(),
    )

    @Test
    fun `a blank endpoint binds the no-op and touches no file, client or network`() = runTest {
        val blanks = listOf(
            TelemetryEndpoint(url = "", token = ""),
            TelemetryEndpoint(url = "  ", token = "write-token"),
        )
        blanks.forEach { endpoint ->
            val reporter = reporter(endpoint)

            reporter.start()
            reporter.telemetry.recordScreenView(Screen)
            testScheduler.advanceTimeBy(5.minutes)

            assertIs<NoopAnalytics>(reporter.analytics)
            assertTrue(fileSystem.allPaths.isEmpty(), fileSystem.allPaths.toString())
        }
        assertEquals(0, clientsMade)
        assertEquals(0, engineCalls)
    }

    @Test
    fun `a configured build sends app_open under the chipbox service with the Install id and session`() = runTest {
        val reporter = reporter(TelemetryEndpoint(url = "https://collector.example.com/v1/logs", token = "write-token"))
        assertFalse(reporter.analytics is NoopAnalytics)

        reporter.start()
        val (authorization, body) = received.await()

        assertEquals("Bearer write-token", authorization)
        assertTrue("\"app_open\"" in body, body)
        assertTrue("\"chipbox\"" in body, body)
        assertTrue("\"session-under-test\"" in body, body)
        assertTrue("\"${storage.raw(InstallIdStore.KEY)}\"" in body, body)
    }

    @Test
    fun `a screen shown before the reporter is up is still sent`() = runTest {
        val reporter = reporter(TelemetryEndpoint(url = "https://collector.example.com/v1/logs", token = "write-token"))

        reporter.telemetry.recordScreenView(Screen)
        reporter.start()
        val (_, body) = received.await()

        assertTrue("\"screen_view\"" in body, body)
        assertTrue("\"Screen\"" in body, body)
    }

    @Test
    fun `with consent off nothing is recorded or sent`() = runTest {
        val reporter = reporter(
            TelemetryEndpoint(url = "https://collector.example.com/v1/logs", token = "write-token"),
            consent = FakeTelemetryConsent(initial = false),
        )

        reporter.telemetry.recordScreenView(Screen)
        reporter.start()
        testScheduler.advanceTimeBy(5.minutes)

        assertEquals(0, engineCalls)
        assertTrue(fileSystem.allPaths.none { it.name == "queue.jsonl" }, fileSystem.allPaths.toString())
    }

    @Test
    fun `the endpoint never prints its token`() {
        val text = TelemetryEndpoint(url = "https://collector.example.com/v1/logs", token = "write-token").toString()

        assertFalse("write-token" in text, text)
    }

    private data object Screen
}
