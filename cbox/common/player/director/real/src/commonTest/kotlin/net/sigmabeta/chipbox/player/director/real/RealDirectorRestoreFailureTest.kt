package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.persistence.SessionSnapshot
import net.sigmabeta.chipbox.player.persistence.fake.FakePlaybackSessionStore
import net.sigmabeta.chipbox.player.persistence.real.RealPlaybackSessionPersister
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.sage.logging.BluntHatchet

/**
 * A restored session the user hasn't played is theirs to come back to: failing to load its track must
 * neither move it on nor cost the snapshot it came from. Runs the real persister over the real director.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorRestoreFailureTest {

    @Test
    fun `failing tracks leave a restored session and its snapshot where they were`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore(SNAPSHOT)
        val persister = harness.persister(store)
        persister.restore()

        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))
        harness.emit(GeneratorEvent.Loading(3L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(2L), harness.errors.map { it.track?.id })
        assertEquals(listOf(2L), harness.activeTrackIds())
        assertEquals(OFFSET_MS, harness.playback().position)
        assertEquals(listOf(2L), harness.generator.startTrackCalls)
        assertEquals(SNAPSHOT, store.stored)
        persister.release()
        harness.release()
    }

    @Test
    fun `play after a failed restore retries that track at that offset`() = runTest {
        val harness = DirectorHarness(this)
        val persister = harness.persister(FakePlaybackSessionStore(SNAPSHOT))
        persister.restore()
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        harness.request(SessionRequest.Play)
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(OFFSET_MS))

        assertEquals(listOf(2L, 2L), harness.generator.startTrackCalls)
        assertEquals(listOf(OFFSET_MS), harness.generator.seekCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        persister.release()
        harness.release()
    }

    @Test
    fun `a restored track whose details can't be read keeps its offset too`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore(SNAPSHOT)
        val persister = harness.persister(store)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { throw IllegalStateException("Failed to fetch") }
        persister.restore()
        harness.emit(GeneratorEvent.Loading(2L))
        assertEquals(listOf(PlaybackErrorReason.METADATA_UNAVAILABLE), harness.errors.map { it.error.reason })
        assertEquals(SNAPSHOT, store.stored)

        harness.library.onGetTrack = read
        harness.request(SessionRequest.Play)
        harness.load(2L)

        assertEquals(listOf(OFFSET_MS), harness.generator.seekCalls)
        persister.release()
        harness.release()
    }

    @Test
    fun `the next track failing ahead of a restored one doesn't move it on`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore(SNAPSHOT)
        val persister = harness.persister(store)
        persister.restore()
        harness.load(2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(3L))

        harness.emit(GeneratorEvent.Error("drive is asleep"))

        assertEquals(listOf(2L), harness.activeTrackIds())
        assertEquals(SNAPSHOT, store.stored)
        harness.request(SessionRequest.Play)
        assertEquals(2L, harness.generator.startTrackCalls.last())
        persister.release()
        harness.release()
    }

    @Test
    fun `restoring in a process that stopped playback survives a failed load`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore()
        val persister = harness.persister(store)
        harness.startPlaying(1L, 2L)
        persister.snapshotNow(teardown = true)
        harness.request(SessionRequest.Stop)
        val saved = assertNotNull(store.stored)

        persister.restore()
        assertEquals(saved.currentTrackId, store.stored?.currentTrackId, "restoring isn't stopping")
        harness.emit(GeneratorEvent.Loading(1L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(saved, store.stored)
        persister.release()
        harness.release()
    }

    @Test
    fun `a skip in a restored session that then fails to load stays on the track skipped to`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore(SNAPSHOT)
        val persister = harness.persister(store)
        persister.restore()
        harness.load(2L)
        harness.request(SessionRequest.SkipForward)

        harness.emit(GeneratorEvent.Loading(3L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        assertEquals(listOf(3L), harness.activeTrackIds())
        assertEquals(3L, store.stored?.currentTrackId)
        assertEquals(PlayerState.ERROR, harness.state())
        persister.release()
        harness.release()
    }

    @Test
    fun `a seek after a failed restore moves the offset the next play uses`() = runTest {
        val harness = DirectorHarness(this)
        val persister = harness.persister(FakePlaybackSessionStore(SNAPSHOT))
        persister.restore()
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        harness.request(SessionRequest.Seek(40_000L))
        assertEquals(40_000L, harness.playback().position)
        harness.request(SessionRequest.Play)
        harness.load(2L)

        assertEquals(listOf(40_000L), harness.generator.seekCalls)
        persister.release()
        harness.release()
    }

    @Test
    fun `a restored track that fails once played moves on as any other`() = runTest {
        val harness = DirectorHarness(this)
        val persister = harness.persister(FakePlaybackSessionStore(SNAPSHOT))
        persister.restore()
        harness.load(2L)
        harness.request(SessionRequest.Play)

        harness.emit(GeneratorEvent.Error("emulator crashed"))

        assertEquals(listOf(3L), harness.activeTrackIds())
        persister.release()
        harness.release()
    }

    private fun DirectorHarness.persister(store: FakePlaybackSessionStore): RealPlaybackSessionPersister =
        RealPlaybackSessionPersister(
            director = director,
            store = store,
            hatchet = BluntHatchet(),
            dispatcher = UnconfinedTestDispatcher(scheduler),
        ).also { it.observe() }

    private companion object {
        const val OFFSET_MS = 22_000L

        // As the persister wrote it when a list session was paused.
        val SNAPSHOT = SessionSnapshot(
            type = SessionType.GAME,
            contentId = 7L,
            currentTrackId = 2L,
            positionMs = OFFSET_MS,
            resolvedSetlist = listOf(1L, 2L, 3L, 4L),
        )
    }
}
