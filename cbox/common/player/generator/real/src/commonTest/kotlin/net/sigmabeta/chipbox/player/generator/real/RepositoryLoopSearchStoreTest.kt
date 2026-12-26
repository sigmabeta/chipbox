package net.sigmabeta.chipbox.player.generator.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository

class RepositoryLoopSearchStoreTest {

    @Test
    fun `saves the answer for the file that was searched and passes on whether it was taken`() = runTest {
        for (isTaken in listOf(true, false)) {
            val library = RecordingLibrary(isTaken)
            val store = RepositoryLoopSearchStore(library)

            assertEquals(isTaken, store.save(TRACK, detectorVersion = 3, detectedLengthMs = 97_000L))
            assertEquals(isTaken, store.save(TRACK, detectorVersion = 3, detectedLengthMs = null))

            assertEquals(
                listOf(listOf<Any?>(7L, "10-20", 3, 97_000L), listOf(7L, "10-20", 3, null)),
                library.saves,
            )
        }
    }

    private class RecordingLibrary(private val isTaken: Boolean) : Repository by FakeRepository(emptyMap()) {
        val saves = mutableListOf<List<Any?>>()

        override suspend fun saveLoopSearch(
            trackId: Long,
            expectedFileStamp: String,
            detectorVersion: Int,
            detectedLengthMs: Long?,
        ): Boolean {
            saves += listOf(trackId, expectedFileStamp, detectorVersion, detectedLengthMs)
            return isTaken
        }
    }

    private companion object {
        val TRACK = Track(
            id = 7L,
            path = "/library/7.psf",
            source = "test",
            title = "Track 7",
            trackLengthMs = 150_000L,
            trackNumber = 0,
            fadeLengthMs = 6_000L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
            fileStamp = "10-20",
        )
    }
}
