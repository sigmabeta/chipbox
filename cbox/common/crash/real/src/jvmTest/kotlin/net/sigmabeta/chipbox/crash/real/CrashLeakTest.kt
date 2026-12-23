@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package net.sigmabeta.chipbox.crash.real

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.telemetry.fake.FakeTelemetryConsent
import net.sigmabeta.chipbox.telemetry.real.ChipboxTelemetryReporter
import net.sigmabeta.chipbox.telemetry.real.InstallIdStore
import net.sigmabeta.chipbox.telemetry.real.TelemetryDevice
import net.sigmabeta.chipbox.telemetry.real.TelemetryEndpoint
import net.sigmabeta.chipbox.telemetry.real.TelemetryPlatform
import net.sigmabeta.chipbox.telemetry.real.TelemetrySession
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.single
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * From a thrown exception to the encoded request of the next launch: whatever an exception's text says
 * and however it is shaped, none of it is sent.
 */
class CrashLeakTest {
    private lateinit var crashDir: File
    private var originalHandler: Thread.UncaughtExceptionHandler? = null
    private val appInfo =
        AppInfo(isDebug = false, versionName = "1.2.3", versionCode = 7, buildTimeMs = null, buildBranch = "main")

    @BeforeTest
    fun setUp() {
        crashDir = Files.createTempDirectory("crash-leak-test").toFile()
        originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
    }

    @AfterTest
    fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(originalHandler)
        crashDir.deleteRecursively()
    }

    @Test
    fun `an exception that prints as its message`() = assertNothingLeaks(TextOnly("$CANARY: not found"))

    @Test
    fun `an exception that prints as one word`() = assertNothingLeaks(TextOnly(CANARY))

    @Test
    fun `a message line that looks like a cause`() = assertNothingLeaks(IOException("x\nCaused by: $CANARY"))

    @Test
    fun `a message line that looks like a suppressed exception`() =
        assertNothingLeaks(IOException("x\n\tSuppressed: $CANARY: not found"))

    @Test
    fun `a message line that looks a little like a frame`() =
        assertNothingLeaks(IOException("x\nat /home/alice/$CANARY(draft)"))

    @Test
    fun `a message line that is a perfect copy of a frame`() =
        assertNothingLeaks(IOException("x\n\tat com.example.$CANARY.secret($CANARY.kt:1)"))

    /** Crashes with [secret], then with it as a cause and as a suppressed exception. */
    private fun assertNothingLeaks(secret: Throwable) = runTest {
        secret.at("read")
        val crashes = listOf(
            secret,
            IllegalStateException(secret).at("run"),
            IllegalStateException("closing").at("run").apply { addSuppressed(secret) },
        )
        crashes.forEachIndexed { index, crash -> crash(crash, timestampMs = index + 1L) }
        crashDir.listFiles().orEmpty().forEach { assertTrue(CANARY in it.readText(), "the file keeps the message") }

        val sent = nextLaunch()

        assertFalse(CANARY in sent, sent)
        assertEquals(crashes.size, sent.split(""""eventName":"crash"""").size - 1, sent)
        // Each crash still has its frames, and the chained ones the secret exception's type and frame.
        val type = secret.javaClass.name
        assertTrue("""Caused by: $type\n\tat com.example.app.Main.read(Main.kt:42)""" in sent, sent)
        assertTrue("""Suppressed: $type\n\t\tat com.example.app.Main.read(Main.kt:42)""" in sent, sent)
    }

    private fun crash(throwable: Throwable, timestampMs: Long) {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        RealCrashReporter(crashDir, appInfo, BluntHatchet(), now = { timestampMs }).install()
        assertNotNull(Thread.getDefaultUncaughtExceptionHandler()).uncaughtException(Thread.currentThread(), throwable)
        Thread.setDefaultUncaughtExceptionHandler(before)
    }

    private suspend fun TestScope.nextLaunch(): String {
        val bodies = mutableListOf<String>()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val consent = FakeTelemetryConsent()
        val storage = FakeStorage(mapOf(CrashTelemetryDrain.MARKER_KEY to "0"))
        val reporter = ChipboxTelemetryReporter(
            endpoint = TelemetryEndpoint(url = "https://collector.example.com/v1/logs", token = ""),
            device = TelemetryDevice(TelemetryPlatform.DESKTOP, osVersion = "", modelIdentifier = "", abi = ""),
            session = TelemetrySession(id = "session"),
            installIdStore = InstallIdStore(storage),
            consent = consent,
            appInfo = appInfo,
            httpClient = {
                HttpClient(MockEngine) {
                    engine {
                        dispatcher = testDispatcher
                        addHandler { request ->
                            bodies += request.body.toByteArray().decodeToString()
                            respond("", HttpStatusCode.OK)
                        }
                    }
                }
            },
            fileSystem = FakeFileSystem(),
            queuePath = "/queue.jsonl".toPath(),
            scope = backgroundScope,
            dispatchers = SageDispatchers.single(testDispatcher),
            hatchet = BluntHatchet(),
        )
        reporter.start()
        runCurrent()
        val store = RealCrashReportStore(crashDir, BluntHatchet())
        CrashTelemetryDrain(store, storage, consent, reporter.telemetry).drain()
        advanceTimeBy(5.minutes)
        return bodies.joinToString("\n")
    }

    private fun <T : Throwable> T.at(method: String): T = apply {
        stackTrace = arrayOf(StackTraceElement("com.example.app.Main", method, "Main.kt", 42))
    }

    private class TextOnly(private val text: String) : Exception(text) {
        override fun toString(): String = text
    }

    private companion object {
        const val CANARY = "Zelda"
    }
}
