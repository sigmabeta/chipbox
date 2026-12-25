package net.sigmabeta.chipbox

import net.sigmabeta.chipbox.telemetry.fake.OldInstall
import net.sigmabeta.sage.crash.FileCrashReportStore
import net.sigmabeta.sage.logging.BluntHatchet
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Crash reports and unsent Events leave the directory Android backs up, whatever state an update finds them in. */
class TelemetryFilesMoveTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val filesDir by lazy { temporaryFolder.newFolder("files") }
    private val noBackupFilesDir by lazy { temporaryFolder.newFolder("no_backup") }
    private val oldCrash get() = File(filesDir, "crashes/crash-${OldInstall.CRASH_TIME_MS}.json")
    private val newCrash get() = File(noBackupFilesDir, "crashes/crash-${OldInstall.CRASH_TIME_MS}.json")
    private val oldQueue get() = File(filesDir, "telemetry/queue.jsonl")
    private val newQueue get() = File(noBackupFilesDir, "telemetry/queue.jsonl")

    @Test
    fun `both directories move whole, and the crash log still shows the old reports`() {
        oldCrash.write(OldInstall.crash())
        oldQueue.write(OldInstall.queue)

        move()

        assertNothingLeft()
        assertEquals(OldInstall.queue, newQueue.readText())
        val reports = FileCrashReportStore(File(noBackupFilesDir, "crashes"), BluntHatchet()).list()
        assertEquals(listOf(OldInstall.CRASH_TIME_MS), reports.map { it.timestampMs })
    }

    @Test
    fun `a new install has nothing to move and gets no directories`() {
        move()

        assertEquals(emptyList(), noBackupFilesDir.list().orEmpty().toList())
    }

    @Test
    fun `a second launch leaves the moved files alone`() {
        oldCrash.write(OldInstall.crash())
        move()
        move()

        assertEquals(OldInstall.crash(), newCrash.readText())
    }

    @Test
    fun `a move that was cut short is finished, and what it had moved is kept`() {
        newCrash.write("already moved")
        oldCrash.write("the copy it came from")
        val second = File(filesDir, "crashes/crash-2.json").apply { write("not moved yet") }

        move()

        assertNothingLeft()
        assertEquals("already moved", newCrash.readText())
        assertEquals("not moved yet", File(noBackupFilesDir, "crashes/${second.name}").readText())
    }

    @Test
    fun `files that can't be moved are deleted`() {
        oldCrash.write(OldInstall.crash())
        oldQueue.write(OldInstall.queue)
        // A file where the directory should go.
        File(noBackupFilesDir, "crashes").writeText("")

        move()

        assertNothingLeft()
        assertEquals(OldInstall.queue, newQueue.readText(), "the other directory still moves")
    }

    @Test
    fun `other files stay where they are`() {
        val settings = File(filesDir, "datastore/settings.preferences_pb").apply { write("settings") }

        move()

        assertEquals("settings", settings.readText())
    }

    private fun move() = moveTelemetryFilesOutOfBackup(filesDir, noBackupFilesDir)

    private fun assertNothingLeft() {
        assertFalse(File(filesDir, "crashes").exists())
        assertFalse(File(filesDir, "telemetry").exists())
    }

    private fun File.write(text: String) {
        parentFile?.mkdirs()
        writeText(text)
    }
}
