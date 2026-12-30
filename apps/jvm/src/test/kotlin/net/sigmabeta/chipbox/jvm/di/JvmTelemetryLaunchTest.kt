package net.sigmabeta.chipbox.jvm.di

import dev.zacsweers.metro.createGraphFactory
import net.sigmabeta.chipbox.telemetry.fake.CRASH_EVENT
import net.sigmabeta.chipbox.telemetry.fake.OldInstall
import net.sigmabeta.chipbox.telemetry.fake.bodiesAfterACrash
import net.sigmabeta.chipbox.telemetry.fake.bodiesOfOneLaunch
import net.sigmabeta.chipbox.telemetry.fake.bodiesOfTwoLaunches
import net.sigmabeta.sage.crash.CrashReportStore
import net.sigmabeta.sage.crash.FileCrashReportStore
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.crash.StoredCrashes
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.testing.TestCollector
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the desktop graph, started as `Main.kt` starts it, sends to a collector. */
class JvmTelemetryLaunchTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val workDir get() = temporaryFolder.root
    private val queue get() = File(workDir, "telemetry/queue.jsonl")
    private val collector = TestCollector()

    @AfterTest
    fun tearDown() = collector.close()

    @Test
    fun `a build with an endpoint sends app_open, a screen_view and an error`() {
        val sent = collector.bodiesOfTwoLaunches(
            first = graph(collector.endpoint),
            next = { graph(collector.endpoint) },
            queue = queue,
            expected = listOf("screen_view", "\"SomeScreen\"", "\"error\""),
        ) {
            telemetryReporter.telemetry.recordScreenView(SomeScreen)
            hatchet.e("$PRIVATE_TEXT is never sent")
        }

        assertFalse(PRIVATE_TEXT in sent, sent)
    }

    @Test
    fun `a build without an endpoint sends nothing and keeps no queue`() {
        val silent = graph(TelemetryEndpoint(url = "", token = ""))

        assertEquals(emptyList(), collector.bodiesOfOneLaunch(silent) { recordSomething() })
        assertFalse(File(workDir, "telemetry").exists())
    }

    @Test
    fun `a crash in one launch is sent once by the next, without its message`() {
        val crash = IOException("$PRIVATE_TEXT: not found")

        val sent = collector.bodiesAfterACrash(::graph, queue, ::savedCrashMarker, crash)

        assertEquals(1, listOf(sent).countOf(CRASH_EVENT), sent)
        assertFalse(PRIVATE_TEXT in sent, sent)
    }

    @Test
    fun `an update keeps the Install id, sends what was waiting, and a new crash once`() {
        writeOldInstall(OldInstall.settings)

        val sent = collector.bodiesOfTwoLaunches(
            first = graph(collector.endpoint),
            next = { graph(collector.endpoint) },
            queue = queue,
            expected = listOf(CRASH_EVENT, WAITING_PLAY),
        ) {
            assertEquals(
                listOf(NEW_CRASH_MS, OldInstall.CRASH_TIME_MS),
                crashReportStore.list().map { it.timestampMs },
                "the crash-log screen keeps the old reports",
            )
        }

        val installIds = INSTALL_ID.findAll(sent).map { it.groupValues[1] }.toSet()
        // The waiting Events are of another captured install, which had its own.
        assertEquals(setOf(OldInstall.INSTALL_ID, OldInstall.QUEUE_INSTALL_ID), installIds)
        assertEquals(1, listOf(sent).countOf(CRASH_EVENT), "only the crash that was not reported yet: $sent")
        assertEquals(1, listOf(sent).countOf(WAITING_PLAY), sent)
        OldInstall.crashTexts.forEach { assertFalse(it in sent, "$it in $sent") }
    }

    @Test
    fun `an update keeps an opt-out`() {
        writeOldInstall(OldInstall.optedOutSettings)

        val sent = collector.bodiesOfOneLaunch(graph(collector.endpoint)) { recordSomething() }

        assertEquals(emptyList(), sent)
        assertTrue("string.setting.telemetry.enabled=false" in File(workDir, "settings.properties").readText())
    }

    /** What the last version left: one crash it had reported and one it had not, and Events it could not send. */
    private fun writeOldInstall(settings: String) {
        File(workDir, "settings.properties").writeText(settings)
        val crashes = File(workDir, "crashes").apply { mkdir() }
        File(crashes, "crash-${OldInstall.CRASH_TIME_MS}.json").writeText(OldInstall.crash())
        File(crashes, "crash-$NEW_CRASH_MS.json").writeText(OldInstall.crashWithoutStructuralStack(NEW_CRASH_MS))
        queue.parentFile.mkdir()
        queue.writeText(OldInstall.queue)
    }

    private fun savedCrashMarker(): String? = Properties()
        .apply { File(workDir, "settings.properties").takeIf(File::exists)?.inputStream()?.use(::load) }
        .getProperty("string.${StoredCrashes.MARKER_KEY}")

    private fun JvmChipboxGraph.recordSomething() {
        telemetryReporter.telemetry.recordScreenView(SomeScreen)
        hatchet.e(PRIVATE_TEXT)
    }

    private val JvmChipboxGraph.crashReportStore: CrashReportStore
        get() = FileCrashReportStore(File(workDir, "crashes"), hatchet)

    private fun List<String>.countOf(text: String): Int = sumOf { it.split(text).size - 1 }

    private fun graph(endpoint: TelemetryEndpoint) = createGraphFactory<JvmChipboxGraph.Factory>().create(
        dbPath = File(workDir, "chipbox.db").path,
        workDir = workDir,
        appInfo = AppInfo(
            isDebug = false,
            versionName = "1.2.3",
            versionCode = 7,
            buildTimeMs = null,
            buildBranch = "main",
        ),
        telemetryEndpoint = endpoint,
    )

    private data object SomeScreen

    private companion object {
        const val PRIVATE_TEXT = "Private text"
        const val WAITING_PLAY = """"stringValue":"244f656de6b67aa7""""
        const val NEW_CRASH_MS = OldInstall.CRASH_TIME_MS + 1_000
        val INSTALL_ID = Regex(""""key":"service.instance.id","value":\{"stringValue":"([^"]*)"""")
    }
}
