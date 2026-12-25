@file:OptIn(ExperimentalCoroutinesApi::class)

package net.sigmabeta.chipbox.telemetry

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.mock.toByteArray
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.sigmabeta.chipbox.telemetry.fake.OldInstall
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.crash.CrashTelemetryDrain
import net.sigmabeta.sage.crash.FileCrashReportStore
import net.sigmabeta.sage.crash.StoredCrashes
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.telemetry.InstallIdStore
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
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

/**
 * The requests of a launch, field by field against those the code before SAGE's shared Telemetry sent for the same
 * launch ([OldInstall.requests]). The collector's history and dashboards depend on them.
 */
class OldRequestsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val bodies = mutableListOf<JsonObject>()

    @Test
    fun `every Event has the same fields as before, except the sage Events and a crash's thread`() = runTest {
        launchAsTheOldCodeDid()

        val old = OldInstall.requests.map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(old.first().resource(), bodies.first().resource())
        assertEquals(setOf(bodies.first().resource()), bodies.map { it.resource() }.toSet())

        // logError's Event said more than its operation, and SAGE's automatic refreshes were sent.
        val oldEvents = old.flatMap { it.events() }
        val error = oldEvents.single { it.name == "error" }
        val expected = oldEvents.mapNotNull { event ->
            when (event.name) {
                "sage.error" -> error.copy(attributes = mapOf("event.name" to "error", "operation" to "load_games"))

                "sage.auto_refresh" -> null

                // SAGE takes anything shaped like a server's name out of a thread name.
                "crash" -> event.copy(attributes = event.attributes + ("thread" to "Test worker @… runner#2"))

                else -> event
            }
        }
        val sent = bodies.flatMap { it.events() }
        assertEquals(emptyList(), expected - sent.toSet(), "Events that are missing or changed")
        assertEquals(emptyList(), sent - expected.toSet(), "Events that are new or changed")
        assertEquals(expected.size, sent.size)
    }

    /** The calls of the launch that was captured, in the same order. */
    private suspend fun TestScope.launchAsTheOldCodeDid() {
        temporaryFolder.root.resolve("crash-${OldInstall.CRASH_TIME_MS}.json").writeText(OldInstall.crash())
        val storage = FakeStorage(
            mapOf(
                "telemetry.install_id" to OldInstall.INSTALL_ID,
                "telemetry.crash.reported_through_ms" to "0",
            )
        )
        val consent = FakeTelemetryConsent()
        val reporter = reporter(storage, consent)
        reporter.start()
        val telemetry = reporter.telemetry
        telemetry.recordScreenView(Settings)
        telemetry.recordScreenView(GameDetail(4242))
        telemetry.recordError("BaselineCaptureTest")
        telemetry.recordPlay(
            TelemetryPlay(
                Pseudonyms.track("Chrono Trigger", "Corridors of Time", "SNES"),
                Pseudonyms.game("Chrono Trigger", "SNES"),
                listOf(Pseudonyms.artist("Yasunori Mitsuda"), Pseudonyms.artist("Nobuo Uematsu")),
                "snes",
                "spc",
                180_000,
            ),
        )
        telemetry.recordPlay(TelemetryPlay(Pseudonyms.track("", "Untitled", "NES"), null, emptyList(), "nes", "nsf", 1))
        telemetry.recordSearch(7, Search)
        FavoriteKind.entries.forEach {
            telemetry.recordAction(
                ChipboxAction.FAVORITE_TOGGLED,
                TelemetryDetail.of(ChipboxDetailName.KIND, it),
            )
        }
        (ChipboxAction.entries - ChipboxAction.FAVORITE_TOGGLED - ChipboxAction.SETTING_CHANGED)
            .forEach { telemetry.recordAction(it) }
        ChipboxSetting.entries.forEach {
            telemetry.recordAction(ChipboxAction.SETTING_CHANGED, TelemetryDetail.of(it, true))
        }
        telemetry.recordAction(
            ChipboxAction.SETTING_CHANGED,
            TelemetryDetail.of(ChipboxSetting.THEME, FavoriteKind.GAME),
        )
        telemetry.recordRescanFinished(3, 40, 1, 2)
        reporter.analytics.logError("load_games", "Secret error", IOException("Secret"))
        reporter.analytics.logAutoRefresh()
        val crashes = StoredCrashes(FileCrashReportStore(temporaryFolder.root, BluntHatchet()))
        val drain = CrashTelemetryDrain(setOf(crashes), storage, consent, telemetry, BluntHatchet())
        backgroundScope.launch { drain.run() }
        advanceTimeBy(5.minutes)
    }

    private fun TestScope.reporter(storage: FakeStorage, consent: FakeTelemetryConsent): TelemetryReporter {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        return ChipboxTelemetryBindings.provideTelemetryReporter(
            platform = ChipboxTelemetryPlatform(
                endpoint = TelemetryEndpoint("https://collector.example.com/v1/logs", "write-token"),
                device = TelemetryDevice(TelemetryPlatform.DESKTOP, "Linux 6.8", "", "aarch64"),
                httpClient = {
                    HttpClient(MockEngine) {
                        engine {
                            dispatcher = testDispatcher
                            addHandler { request ->
                                val body = request.body.toByteArray().decodeToString()
                                bodies += Json.parseToJsonElement(body).jsonObject
                                respondOk()
                            }
                        }
                    }
                },
                fileSystem = FakeFileSystem(),
                queuePath = "/telemetry/queue.jsonl".toPath(),
            ),
            session = TelemetrySession(id = "session-under-test"),
            installIdStore = InstallIdStore(storage),
            consent = consent,
            appInfo = AppInfo(
                isDebug = false,
                versionName = "1.2.3",
                versionCode = 7,
                buildTimeMs = null,
                buildBranch = "main",
            ),
            scope = backgroundScope,
            dispatchers = SageDispatchers.single(testDispatcher),
            hatchet = BluntHatchet(),
        )
    }

    /** One log record: its name, everything else but its attributes and time, and its attributes. */
    private data class Event(val name: String, val look: String, val attributes: Map<String, String>)

    private fun JsonObject.resource(): Map<String, String> =
        getValue("resourceLogs").jsonArray.single().jsonObject.getValue("resource").jsonObject.attributes()

    private fun JsonObject.events(): List<Event> {
        val scope = getValue("resourceLogs").jsonArray.single().jsonObject.getValue("scopeLogs").jsonArray.single()
        return scope.jsonObject.getValue("logRecords").jsonArray.map { it.jsonObject }.map { record ->
            val name = record.getValue("eventName").jsonPrimitive.content
            val rest = record - "attributes" - "timeUnixNano" + ("scope" to scope.jsonObject.getValue("scope"))
            val crashTime = record.getValue("timeUnixNano").jsonPrimitive.content.takeIf { name == "crash" }
            Event(name, "$rest $crashTime", record.attributes())
        }
    }

    /** Each attribute with its typed value, such as `length_ms` to `{"intValue":"1"}`; a text without its wrapper. */
    private fun JsonObject.attributes(): Map<String, String> = getValue("attributes").jsonArray.associate {
        it.jsonObject.getValue("key").jsonPrimitive.content to it.jsonObject.getValue("value").text()
    }

    private fun JsonElement.text(): String =
        (jsonObject["stringValue"] as? JsonPrimitive)?.content ?: jsonObject.toString()

    private data object Settings

    private data object Search

    private data class GameDetail(val id: Long)
}
