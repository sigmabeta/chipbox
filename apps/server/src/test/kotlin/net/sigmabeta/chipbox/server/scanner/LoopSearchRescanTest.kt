package net.sigmabeta.chipbox.server.scanner

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.server.testing.RarEntry
import net.sigmabeta.chipbox.server.testing.RealRepository
import net.sigmabeta.chipbox.server.testing.allTracks
import net.sigmabeta.chipbox.server.testing.rar4
import net.sigmabeta.chipbox.server.testing.scanCorpus
import net.sigmabeta.chipbox.server.testing.spcFile
import net.sigmabeta.chipbox.server.testing.tempDir
import net.sigmabeta.sage.logging.BluntHatchet

/** Loop searches saved to a real database: the SQL guard, and rescans by the real scanner. */
class LoopSearchRescanTest {

    @Test
    fun `an extracted RSN member keeps its search across a folder rename but not an archive change`() {
        val corpus = tempDir("loop-corpus")
        val workDir = tempDir("loop-work")
        val archive = File(File(corpus, "Game").apply { mkdirs() }, "tiny.rsn")
        archive.writeBytes(rar4(RarEntry("01 First.spc", spcFile(title = "First", lengthSeconds = 0))))
        RealRepository().use { database ->
            val repository = database.repository
            fun scan() {
                val result = scanCorpus(corpus, workDir, ServerRsnExtractor(workDir, BluntHatchet()), repository)
                assertEquals(0, assertIs<ScannerState.Complete>(result.state).tracksFailed)
            }
            scan()
            val scanned = repository.allTracks().single()
            assertEquals(TrackLengthSource.DEFAULT, scanned.lengthSource)
            assertEquals(DEFAULT_LENGTH_MS, scanned.trackLengthMs)
            assertTrue(runBlocking { repository.saveLoopSearch(scanned.id, 1, 97_000L) })

            val renamed = File(corpus, "Renamed Game")
            assertTrue(archive.parentFile.renameTo(renamed))
            scan()

            val adopted = repository.allTracks().single()
            assertEquals(scanned.id, adopted.id)
            assertEquals(97_000L, adopted.trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, adopted.lengthSource)
            assertEquals(1, adopted.loopDetectorVersion)

            assertTrue(File(renamed, "tiny.rsn").setLastModified(1_000_000L))
            scan()

            val rescanned = repository.allTracks().single()
            assertEquals(scanned.id, rescanned.id)
            assertEquals(DEFAULT_LENGTH_MS, rescanned.trackLengthMs)
            assertEquals(TrackLengthSource.DEFAULT, rescanned.lengthSource)
            assertEquals(0, rescanned.loopDetectorVersion)
        }
    }

    @Test
    fun `the stored source decides whether a search may change a track`() {
        val corpus = tempDir("loop-corpus")
        File(corpus, "real.spc").writeBytes(spcFile(title = "Real", lengthSeconds = 10))
        File(corpus, "made-up.spc").writeBytes(spcFile(title = "Made up", lengthSeconds = 0))
        RealRepository().use { database ->
            val repository = database.repository
            scanCorpus(corpus, tempDir("loop-work"), repository = repository)
            fun track(title: String) = repository.allTracks().single { it.title == title }
            val real = track("Real")
            val madeUp = track("Made up")

            runBlocking {
                assertFalse(repository.saveLoopSearch(real.id, 1, 97_000L))
                assertFalse(repository.saveLoopSearch(real.id, 1, null))
                assertTrue(repository.saveLoopSearch(madeUp.id, 1, 97_000L))
            }
            assertEquals(TrackLengthSource.FILE, real.lengthSource)
            assertEquals(real, track("Real"))
            assertEquals(97_000L, track("Made up").trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, track("Made up").lengthSource)

            assertTrue(runBlocking { repository.saveLoopSearch(madeUp.id, 2, null) })
            assertEquals(madeUp.copy(loopDetectorVersion = 2), track("Made up"))
        }
    }
}
