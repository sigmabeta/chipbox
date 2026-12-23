package net.sigmabeta.chipbox.crash.real

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import net.sigmabeta.chipbox.crash.CrashReport
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.chipbox.telemetry.real.RealChipboxTelemetry
import net.sigmabeta.sage.analytics.http.TelemetryEvent
import net.sigmabeta.sage.analytics.http.TelemetrySink
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStorage
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class CrashTelemetryDrainTest {
    private lateinit var crashDir: File
    private val telemetry = FakeChipboxTelemetry()

    @BeforeTest
    fun setUp() {
        crashDir = Files.createTempDirectory("crash-drain-test").toFile()
    }

    @AfterTest
    fun tearDown() {
        crashDir.deleteRecursively()
    }

    @Test
    fun `crashes from before the first drain stay on the device`() = runTest {
        writeReport(timestampMs = 100L)
        writeReport(timestampMs = 200L)
        val storage = FakeStorage()

        drain(storage).drain()

        assertTrue(telemetry.calls.isEmpty())
        assertEquals("200", storage.raw(MARKER))
    }

    @Test
    fun `crashes newer than the marker are sent oldest first and the marker advances`() = runTest {
        writeReport(timestampMs = 100L, threadName = "old")
        writeReport(timestampMs = 300L, threadName = "newest")
        writeReport(timestampMs = 200L, threadName = "newer")
        val storage = FakeStorage(mapOf(MARKER to "100"))

        drain(storage).drain()

        assertEquals(listOf("newer", "newest"), sentCrashes().map { it.thread })
        assertEquals("300", storage.raw(MARKER))
    }

    @Test
    fun `a crash already sent is not sent again on the next launch`() = runTest {
        writeReport(timestampMs = 200L)
        val storage = FakeStorage(mapOf(MARKER to "100"))
        drain(storage).drain()

        drain(storage).drain()

        assertEquals(1, sentCrashes().size)
    }

    @Test
    fun `with consent off nothing is sent but the marker still advances`() = runTest {
        writeReport(timestampMs = 200L)
        val storage = FakeStorage(mapOf(MARKER to "100"))

        drain(storage, consent = FakeTelemetryConsent(initial = false)).drain()
        drain(storage, consent = FakeTelemetryConsent(initial = true)).drain()

        assertTrue(telemetry.calls.isEmpty())
        assertEquals("200", storage.raw(MARKER))
    }

    @Test
    fun `the crash files are left exactly as they were`() = runTest {
        writeReport(timestampMs = 200L)
        writeReport(timestampMs = 300L)
        val before = snapshot()

        drain(FakeStorage(mapOf(MARKER to "100"))).drain()

        assertEquals(before, snapshot())
    }

    @Test
    fun `a sent crash carries the type, thread, frames and recent error tags only`() = runTest {
        writeReport(
            timestampMs = 200L,
            message = "cannot read /storage/emulated/0/Music/alice/track.spc",
            stackTrace = "java.io.IOException: cannot read /storage/emulated/0/Music/alice/track.spc\n" +
                "\tat net.sigmabeta.chipbox.Reader.read(Reader.kt:42)",
            recentErrors = listOf(
                CrashReport.RecentError(150L, "Scanner", "scan-1", """Skipped C:\Users\alice\bad.vgm"""),
            ),
        )

        drain(FakeStorage(mapOf(MARKER to "100"))).drain()

        assertEquals(
            TelemetryCrash(
                exceptionClass = "java.io.IOException",
                thread = "main",
                stack = "java.io.IOException\n" +
                    "\tat net.sigmabeta.chipbox.Reader.read(Reader.kt:42)",
                recentErrors = listOf("Scanner"),
                timestamp = Instant.fromEpochMilliseconds(200L),
            ),
            sentCrashes().single(),
        )
    }

    @Test
    fun `a file without a structural stack is sent with its type and frames, and no chained type`() = runTest {
        File(crashDir, "crash-12345.json").writeText(CRASH_12345_JSON)

        drain(FakeStorage(mapOf(MARKER to "100"))).drain()

        assertEquals(
            """
            java.lang.IllegalStateException
            	at net.sigmabeta.chipbox.Reader.read(Reader.kt:42)
            	at java.io.FileInputStream.open0(Native Method)
            """.trimIndent(),
            sentCrashes().single().stack,
        )
    }

    @Test
    fun `a report whose stack could not be built is sent without one`() = runTest {
        val report = CRASH_12345_JSON.replaceFirst("{", """{"structuralStack": "",""")
        File(crashDir, "crash-12345.json").writeText(report)

        drain(FakeStorage(mapOf(MARKER to "100"))).drain()

        assertEquals("java.lang.IllegalStateException", sentCrashes().single().exceptionClass)
        assertEquals("", sentCrashes().single().stack)
    }

    @Test
    fun `a sent crash Event carries the crash's own time`() = runTest {
        writeReport(timestampMs = 150L, threadName = "first")
        writeReport(timestampMs = 250L, threadName = "second")
        val sink = RecordingSink()
        val consent = FakeTelemetryConsent()

        drain(FakeStorage(mapOf(MARKER to "100")), consent, RealChipboxTelemetry(sink, consent)).drain()

        assertEquals(
            listOf(Instant.fromEpochMilliseconds(150L), Instant.fromEpochMilliseconds(250L)),
            sink.events.map { it.timestamp },
        )
    }

    @Test
    fun `a sent crash Event carries none of the crash's text`() = runTest {
        val secret = "Failed to load Secret Title from /music/Some Game/01 Secret Title.spc " +
            "(content://com.android.externalstorage.documents/tree/primary%3ASecret) for a@b.c"
        writeReport(
            timestampMs = 200L,
            message = secret,
            stackTrace = listOf(
                "java.lang.IllegalStateException: $secret",
                "\tat net.sigmabeta.chipbox.Reader.read(Reader.kt:42)",
                "Caused by: java.io.IOException: Secret Title",
                "\tat java.io.FileInputStream.open0(Native Method)",
                "\t... 3 more",
                "Secret Title continues on its own line",
            ).joinToString("\n"),
            recentErrors = listOf(CrashReport.RecentError(150L, "Scanner", "scan-1", secret)),
        )
        val sink = RecordingSink()
        val consent = FakeTelemetryConsent()

        drain(FakeStorage(mapOf(MARKER to "100")), consent, RealChipboxTelemetry(sink, consent)).drain()

        assertEquals(listOf("crash"), sink.events.map { it.name })
        sink.events.single().attributes.forEach { (name, value) ->
            assertTrue("Secret" !in value.toString(), "crash.$name leaks: $value")
        }
    }

    private fun drain(
        storage: FakeStorage,
        consent: FakeTelemetryConsent = FakeTelemetryConsent(),
        telemetry: ChipboxTelemetry = this.telemetry,
    ) = CrashTelemetryDrain(
        store = RealCrashReportStore(crashDir, BluntHatchet()),
        storage = storage,
        consent = consent,
        telemetry = telemetry,
    )

    private class RecordingSink : TelemetrySink {
        val events = mutableListOf<TelemetryEvent>()

        override fun record(event: TelemetryEvent) {
            events += event
        }
    }

    private fun sentCrashes(): List<TelemetryCrash> =
        telemetry.calls.filterIsInstance<FakeChipboxTelemetry.Call.Crash>().map { it.crash }

    private fun snapshot(): Map<String, String> =
        crashDir.listFiles().orEmpty().associate { it.name to it.readText() }

    private fun writeReport(
        timestampMs: Long,
        threadName: String = "main",
        message: String = "boom",
        stackTrace: String = "java.io.IOException: boom",
        recentErrors: List<CrashReport.RecentError> = emptyList(),
    ) {
        val report = CrashReport(
            timestampMs = timestampMs,
            threadName = threadName,
            exceptionClass = "java.io.IOException",
            message = message,
            stackTrace = stackTrace,
            appVersionName = "1.0",
            appVersionCode = 1,
            appBuildBranch = "main",
            isDebugBuild = false,
            recentErrors = recentErrors,
        )
        File(crashDir, "crash-$timestampMs.json").writeText(Json.encodeToString(CrashReport.serializer(), report))
    }

    private companion object {
        const val MARKER = "telemetry.crash.reported_through_ms"

        /** A report as installed apps have it on disk. Never edit it to make a test pass. */
        val CRASH_12345_JSON = """
            {
                "timestampMs": 12345,
                "threadName": "scan-1",
                "exceptionClass": "java.lang.IllegalStateException",
                "message": "Zelda",
                "stackTrace": "Zelda: not found\nCaused by: Zelda\nat /home/alice/Zelda(draft)\n\tat /home/alice/Zelda(draft)\n\tat net.sigmabeta.chipbox.Reader.read(Reader.kt:42)\nCaused by: java.io.IOException: Zelda\n\tat java.io.FileInputStream.open0(Native Method)\n\t... 1 more\n",
                "appVersionName": "1.2.3",
                "appVersionCode": 7,
                "appBuildBranch": "main",
                "isDebugBuild": false,
                "recentErrors": []
            }
        """.trimIndent()
    }
}
