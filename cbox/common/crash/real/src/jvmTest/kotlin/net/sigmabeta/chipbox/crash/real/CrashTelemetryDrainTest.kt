package net.sigmabeta.chipbox.crash.real

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import net.sigmabeta.chipbox.crash.CrashReport
import net.sigmabeta.chipbox.telemetry.TelemetryCrash
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStorage
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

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
        writeReport(timestampMs = 100L, message = "old")
        writeReport(timestampMs = 300L, message = "newest")
        writeReport(timestampMs = 200L, message = "newer")
        val storage = FakeStorage(mapOf(MARKER to "100"))

        drain(storage).drain()

        assertEquals(listOf("newer", "newest"), sentCrashes().map { it.message })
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
    fun `a sent crash is redacted`() = runTest {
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
                message = "cannot read track.spc",
                stack = "java.io.IOException: cannot read track.spc\n" +
                    "\tat net.sigmabeta.chipbox.Reader.read(Reader.kt:42)",
                recentErrors = listOf("Scanner: Skipped bad.vgm"),
            ),
            sentCrashes().single(),
        )
    }

    private fun drain(
        storage: FakeStorage,
        consent: FakeTelemetryConsent = FakeTelemetryConsent(),
    ) = CrashTelemetryDrain(
        store = RealCrashReportStore(crashDir, BluntHatchet()),
        storage = storage,
        consent = consent,
        telemetry = telemetry,
    )

    private fun sentCrashes(): List<TelemetryCrash> =
        telemetry.calls.filterIsInstance<FakeChipboxTelemetry.Call.Crash>().map { it.crash }

    private fun snapshot(): Map<String, String> =
        crashDir.listFiles().orEmpty().associate { it.name to it.readText() }

    private fun writeReport(
        timestampMs: Long,
        message: String = "boom",
        stackTrace: String = "java.io.IOException: boom",
        recentErrors: List<CrashReport.RecentError> = emptyList(),
    ) {
        val report = CrashReport(
            timestampMs = timestampMs,
            threadName = "main",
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
    }
}
