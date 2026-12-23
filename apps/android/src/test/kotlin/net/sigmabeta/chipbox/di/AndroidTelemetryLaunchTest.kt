package net.sigmabeta.chipbox.di

import android.app.Application
import android.content.Context
import dev.zacsweers.metro.createGraphFactory
import net.sigmabeta.chipbox.moveTelemetryFilesOutOfBackup
import net.sigmabeta.chipbox.telemetry.fake.OldInstall
import net.sigmabeta.chipbox.telemetry.fake.bodiesOfOneLaunch
import net.sigmabeta.chipbox.telemetry.fake.bodiesOfTwoLaunches
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.telemetry.TelemetryEndpoint
import net.sigmabeta.sage.testing.TestCollector
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What the Android graph, started as `ChipboxApplication` starts it, sends to a collector. */
class AndroidTelemetryLaunchTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val filesDir by lazy { temporaryFolder.newFolder("files") }
    private val noBackupFilesDir by lazy { temporaryFolder.newFolder("no_backup") }
    private val queue get() = File(noBackupFilesDir, "telemetry/queue.jsonl")
    private val collector = TestCollector()

    @AfterTest
    fun tearDown() = collector.close()

    @Test
    fun `a build with an endpoint sends app_open, a screen_view and an error`() {
        val sent = collector.bodiesOfTwoLaunches(
            first = graph(collector.endpoint, consent = true),
            next = { graph(collector.endpoint, consent = true) },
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
        val silent = graph(TelemetryEndpoint(url = "", token = ""), consent = true)

        assertEquals(emptyList(), collector.bodiesOfOneLaunch(silent) { recordSomething() })
        assertFalse(File(noBackupFilesDir, "telemetry").exists())
    }

    @Test
    fun `nothing is sent once the user has turned Telemetry off`() {
        val sent = collector.bodiesOfOneLaunch(graph(collector.endpoint, consent = false)) { recordSomething() }

        assertEquals(emptyList(), sent)
    }

    @Test
    fun `Events an earlier version could not send are sent from their new place`() {
        File(filesDir, "telemetry").mkdir()
        File(filesDir, "telemetry/queue.jsonl").writeText(OldInstall.queue)
        moveTelemetryFilesOutOfBackup(filesDir, noBackupFilesDir)

        val sent = collector.bodiesOfTwoLaunches(
            first = graph(collector.endpoint, consent = true),
            next = { graph(collector.endpoint, consent = true) },
            queue = queue,
            expected = listOf(OldInstall.QUEUE_INSTALL_ID),
        ) { }

        assertContains(sent, OldInstall.QUEUE_INSTALL_ID)
        assertFalse(File(filesDir, "telemetry").exists())
    }

    @Test
    fun `unsent Events and crash files are kept out of backups`() {
        val application = FakeApplication(filesDir, noBackupFilesDir)

        val queuePath = AndroidTelemetryBindings.provideTelemetryPlatform(application, collector.endpoint).queuePath

        assertEquals(queue, queuePath.toFile())
        assertEquals(
            File(noBackupFilesDir, "crashes"),
            AndroidTelemetryBindings.provideCrashDirectory(application).file,
        )
    }

    private fun ChipboxAppGraph.recordSomething() {
        telemetryReporter.telemetry.recordScreenView(SomeScreen)
        hatchet.e(PRIVATE_TEXT)
    }

    /** The settings store is one per process, so each test sets the [consent] it needs. */
    private fun graph(endpoint: TelemetryEndpoint, consent: Boolean) = createGraphFactory<ChipboxAppGraph.Factory>()
        .create(FakeApplication(filesDir, noBackupFilesDir), APP_INFO, endpoint)
        .apply { telemetryConsent.setEnabled(consent) }

    private data object SomeScreen

    private class FakeApplication(private val files: File, private val noBackupFiles: File) : Application() {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = files

        override fun getNoBackupFilesDir(): File = noBackupFiles
    }

    private companion object {
        const val PRIVATE_TEXT = "Private text"
        val APP_INFO = AppInfo(
            isDebug = false,
            versionName = "test",
            versionCode = 1,
            buildTimeMs = null,
            buildBranch = "test",
        )
    }
}
