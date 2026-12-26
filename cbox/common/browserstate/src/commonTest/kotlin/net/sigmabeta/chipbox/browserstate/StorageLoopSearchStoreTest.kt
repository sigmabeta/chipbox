package net.sigmabeta.chipbox.browserstate

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StorageLoopSearchStoreTest {

    @Test
    fun `a saved length survives a reload and has the fields the library database gives`() = runTest {
        val storage = FakeStorage()

        assertTrue(store(storage).save(found))

        val expected = track.copy(
            trackLengthMs = 97_000L,
            lengthSource = TrackLengthSource.DETECTED,
            loopDetectorVersion = 2,
        )
        assertEquals(expected, store(storage).applyTo(track))
        assertEquals(expected, store(storage).applyTo(track.copy(lengthSource = TrackLengthSource.UNKNOWN)))
    }

    @Test
    fun `no loop keeps a default length and withdraws a detected one`() = runTest {
        val store = store()
        store.save(found.copy(detectedLengthMs = null))

        val searched = track.copy(lengthSource = TrackLengthSource.DEFAULT, loopDetectorVersion = 2)
        assertEquals(searched, store.applyTo(track))
        assertEquals(searched, store.applyTo(track.copy(lengthSource = TrackLengthSource.UNKNOWN)))
        val detected = track.copy(
            trackLengthMs = 61_000L,
            lengthSource = TrackLengthSource.DETECTED,
            loopDetectorVersion = 1,
        )
        assertEquals(searched, store.applyTo(detected))
    }

    @Test
    fun `a newer save replaces the one before`() = runTest {
        val store = store()
        store.save(found)
        store.save(found.copy(detectorVersion = 3, detectedLengthMs = null))

        assertEquals(DEFAULT_LENGTH_MS, store.applyTo(track).trackLengthMs)
        assertEquals(3, store.applyTo(track).loopDetectorVersion)
    }

    @Test
    fun `a result for another file, another song or an older detector changes nothing`() = runTest {
        val store = store()
        store.save(found)

        val others = listOf(
            track.copy(id = 8L),
            track.copy(fileStamp = "10-21"),
            track.copy(fileStamp = ""),
            track.copy(trackNumber = 4),
            track.copy(loopDetectorVersion = 3),
            track.copy(lengthSource = TrackLengthSource.FILE),
            track.copy(lengthSource = TrackLengthSource.UNKNOWN, trackLengthMs = 60_000L),
        )
        for (other in others) assertSame(other, store.applyTo(other))

        val sameVersion = track.copy(
            trackLengthMs = 61_000L,
            lengthSource = TrackLengthSource.DETECTED,
            loopDetectorVersion = 2,
        )
        assertEquals(97_000L, store.applyTo(sameVersion).trackLengthMs)
    }

    @Test
    fun `two songs of one file are saved and applied on their own`() = runTest {
        val store = store()
        val other = track.copy(id = 8L, trackNumber = 4)

        assertTrue(store.save(track, detectorVersion = 2, detectedLengthMs = 97_000L))
        assertSame(other, store.applyTo(other), "not searched yet")
        assertTrue(store.save(other, detectorVersion = 2, detectedLengthMs = 50_000L))
        assertEquals(97_000L, store.applyTo(track).trackLengthMs)
        assertEquals(50_000L, store.applyTo(other).trackLengthMs)

        assertTrue(store.save(other, detectorVersion = 3, detectedLengthMs = null))
        assertEquals(97_000L, store.applyTo(track).trackLengthMs)
        assertEquals(DEFAULT_LENGTH_MS, store.applyTo(other).trackLengthMs)

        // A rebuilt library may give the two each other's id.
        for (swapped in listOf(track.copy(id = 8L), other.copy(id = 7L))) assertSame(swapped, store.applyTo(swapped))
    }

    @Test
    fun `a song with another title is not the one searched, though all else is equal`() = runTest {
        // Two single-song files can share a size, a time and a track number, and a rebuilt library an id.
        val store = store()
        val other = track.copy(title = "B")
        assertTrue(store.save(track, detectorVersion = 2, detectedLengthMs = 97_000L))

        assertSame(other, store.applyTo(other))
        assertEquals(0, store.applyTo(other).loopDetectorVersion, "still unsearched")
        assertEquals(97_000L, store.applyTo(track).trackLengthMs)
    }

    @Test
    fun `a track without a file stamp is refused`() = runTest {
        assertFalse(store().save(track.copy(fileStamp = ""), detectorVersion = 2, detectedLengthMs = 97_000L))
    }

    @Test
    fun `an entry that could match the wrong track or has no meaning is refused`() = runTest {
        val storage = FakeStorage()
        val refused = listOf(
            found.copy(fileStamp = ""),
            found.copy(fileStamp = " "),
            found.copy(detectorVersion = 0),
            found.copy(detectedLengthMs = 0L),
        )
        for (entry in refused) assertFalse(store(storage).save(entry))
        assertEquals(null, storage.raw(BrowserStateKeys.LOOP_SEARCHES))
    }

    @Test
    fun `only the newest entries are kept`() = runTest {
        val max = LoopSearchState.MAX_ENTRIES
        val full = LoopSearchState((1L..max).map { found.copy(trackId = it) })
        val codec = BrowserStateCodecs.loopSearches
        val storage = FakeStorage(mapOf(BrowserStateKeys.LOOP_SEARCHES to codec.encode(full)))
        val store = store(storage)

        store.save(found.copy(trackId = 1L, detectedLengthMs = 50_000L))
        store.save(found.copy(trackId = max + 1L))

        val second = track.copy(id = 2L)
        assertSame(second, store.applyTo(second), "the oldest is dropped")
        assertEquals(50_000L, store.applyTo(track.copy(id = 1L)).trackLengthMs, "a saved again one is not the oldest")
        assertEquals(97_000L, store.applyTo(track.copy(id = max + 1L)).trackLengthMs)
        val stored = codec.decode(storage.raw(BrowserStateKeys.LOOP_SEARCHES)) as DecodeOutcome.Success
        assertEquals(max, stored.value.entries.size)
    }

    @Test
    fun `the stored text is compact`() = runTest {
        val storage = FakeStorage()
        store(storage).save(found.copy(detectedLengthMs = null))
        store(storage).save(found.copy(trackId = 8L))

        assertEquals(
            """{"schemaVersion":1,"payload":{"entries":[{"i":7,"n":3,"t":597255810,"s":"10-20","v":2},""" +
                """{"i":8,"n":3,"t":597255810,"s":"10-20","v":2,"l":97000}]}}""",
            storage.raw(BrowserStateKeys.LOOP_SEARCHES),
        )
    }

    @Test
    fun `a corrupt blob means no results and the next save repairs it`() = runTest {
        val storage = FakeStorage(mapOf(BrowserStateKeys.LOOP_SEARCHES to "{corrupt"))
        val store = store(storage)
        assertSame(track, store.applyTo(track))

        assertTrue(store.save(found))

        assertEquals(97_000L, store(storage).applyTo(track).trackLengthMs)
    }

    @Test
    fun `a refused write reports false and keeps what was saved`() = runTest {
        val storage = FakeStorage()
        val store = store(storage)
        store.save(found)
        storage.failWrites = true

        assertFalse(store.save(found.copy(detectedLengthMs = 50_000L)))

        assertEquals(97_000L, store.applyTo(track).trackLengthMs)
    }

    @Test
    fun `readers share one parse until the stored text changes`() = runTest {
        val storage = FakeStorage()
        store(storage).save(found)
        val store = store(storage)

        val first = store.results().first()
        assertSame(first, store.results().first())

        val otherTab = LoopSearchState(listOf(found.copy(detectedLengthMs = 50_000L)))
        val other = BrowserStateCodecs.loopSearches.encode(otherTab)
        storage.writeExternally(BrowserStateKeys.LOOP_SEARCHES, other)
        assertEquals(50_000L, store.applyTo(track).trackLengthMs, "another tab's save is read")
    }

    private fun store(storage: FakeStorage = FakeStorage()) = StorageLoopSearchStore(storage, BrowserStateEvents())

    private suspend fun StorageLoopSearchStore.applyTo(track: Track): Track =
        assertNotNull(results().first()).applyTo(track)

    private val found = LoopSearchEntry(
        trackId = 7L,
        trackNumber = 3,
        titleHash = "Track 7".hashCode(),
        fileStamp = "10-20",
        detectorVersion = 2,
        detectedLengthMs = 97_000L,
    )

    private val track = Track(
        id = 7L,
        path = "/api/files/7",
        source = "file",
        title = "Track 7",
        trackLengthMs = DEFAULT_LENGTH_MS,
        trackNumber = 3,
        fadeLengthMs = 6_000L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
        lengthSource = TrackLengthSource.DEFAULT,
        fileStamp = "10-20",
    )
}
