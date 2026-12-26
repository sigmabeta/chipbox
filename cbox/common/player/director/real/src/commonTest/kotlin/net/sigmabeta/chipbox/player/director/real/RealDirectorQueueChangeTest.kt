package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent

/**
 * What the queue shows is what plays: changes to the queue, and skips, while the start of the next track is
 * rendered already and the end of the one before it is still heard. Runs the real consume loop.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorQueueChangeTest {

    // ---- the track rendered ahead isn't the next one any more ----

    @Test
    fun `a track dragged to the end while it plays out ends the queue`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L)), next = 2L)

        player.request(SessionRequest.Reorder(fromIndex = 0, toIndex = 2))

        assertFalse(player.harness.playback().skipForwardAllowed)
        assertEquals(listOf(1L), player.harness.activeTrackIds())
        player.assertPlaysOutInto(null)
        player.release()
    }

    @Test
    fun `a track dragged in after the one playing out is what follows`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L)), next = 2L)

        player.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 1))

        player.assertPlaysOutInto(3L)
        player.release()
    }

    @Test
    fun `a next track removed while it is rendered ahead isn't played`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L)), next = 2L)

        player.request(SessionRequest.RemoveTrack(1))

        assertEquals(listOf(1L, 3L), player.harness.setlist())
        player.assertPlaysOutInto(3L)
        player.release()
    }

    @Test
    fun `repeat-all turned off after it wrapped ends the queue`() = runTest {
        val session = setlistSession(listOf(2L, 1L), startingPosition = 1).copy(repeatMode = RepeatMode.ALL)
        val player = playerAhead(session, next = 2L)

        player.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))

        assertFalse(player.harness.playback().skipForwardAllowed)
        player.assertPlaysOutInto(null)
        player.release()
    }

    @Test
    fun `repeat-all turned off after the only track started over ends the queue`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L)).copy(repeatMode = RepeatMode.ALL), next = 1L)

        player.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))

        player.assertPlaysOutInto(null)
        player.release()
    }

    @Test
    fun `repeat-one turned on repeats the track that plays out`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L)), next = 2L)

        player.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))

        player.assertPlaysOutInto(1L)
        player.release()
    }

    @Test
    fun `repeat-one turned off after the track started over goes on to the next`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L)).copy(repeatMode = RepeatMode.ONE), next = 1L)

        player.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))

        player.assertPlaysOutInto(2L)
        player.release()
    }

    @Test
    fun `shuffle keeps the short track that plays out and goes on with the one shown after it`() = runTest {
        // Enough rounds for the short track to land last, and before the one rendered ahead.
        repeat(20) {
            val library = ScriptedLibrary(listOf(trackOf(1L, 5_000L), trackOf(2L), trackOf(3L)))
            val player = playerAhead(listSession(SessionType.GAME), next = 2L, library = library)

            player.request(SessionRequest.SetShuffled(true))

            val setlist = player.harness.setlist()
            assertEquals(listOf(1L, 2L, 3L), setlist.sorted())
            assertEquals(listOf(1L), player.harness.activeTrackIds())
            val next = setlist.getOrNull(setlist.indexOf(1L) + 1)
            assertEquals(next != null, player.harness.playback().skipForwardAllowed)
            if (next != 2L) player.assertPlaysOutInto(next)
            player.release()
        }
    }

    @Test
    fun `a queue changed while paused stays paused and goes on with what it shows`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L)), next = 2L)
        player.request(SessionRequest.Pause)
        player.playOut()

        player.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 1))
        assertEquals(PlayerState.PAUSED, player.harness.state())
        assertEquals(listOf(1L), player.harness.activeTrackIds())
        player.request(SessionRequest.Play)

        player.assertPlaysOutInto(3L)
        player.release()
    }

    @Test
    fun `a change to what comes after two short tracks rendered ahead leaves both alone`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L, 4L, 5L)), next = 2L)
        player.renderAhead(3L)

        player.request(SessionRequest.Reorder(fromIndex = 4, toIndex = 3))
        player.playOut()

        assertEquals(listOf(1L, 1L, 2L, 2L, 3L, 3L), player.speaker.played.map { it.first })
        assertEquals(listOf(1L, 2L, 3L), player.harness.generator.startTrackCalls)
        player.harness.assertOnTrack(3L)
        player.release()
    }

    @Test
    fun `a change between two short tracks rendered ahead goes on with what it shows`() = runTest {
        val changes = mapOf(
            SessionRequest.Reorder(fromIndex = 2, toIndex = 1) to 3L,
            SessionRequest.RemoveTrack(2) to 2L,
            SessionRequest.RemoveTrack(1) to 3L,
        )
        for ((change, next) in changes) {
            val player = playerAhead(setlistSession(listOf(1L, 2L, 3L, 4L)), next = 2L)
            player.renderAhead(3L)

            player.request(change)

            player.assertPlaysOutInto(next)
            player.release()
        }
    }

    // ---- the speaker crosses into the track rendered ahead just as the queue changes ----

    @Test
    fun `a crossing the director has yet to hear of plays one buffer of the dropped track`() = runTest {
        val off = SessionRequest.SetRepeatMode(RepeatMode.OFF)
        assertEquals(
            listOf(1L, 1L, 2L) to 3L,
            crossingDuring(SessionRequest.Reorder(2, 1), setlistSession(listOf(1L, 2L, 3L)), next = 2L),
        )
        assertEquals(
            listOf(1L, 1L, 1L) to 2L,
            crossingDuring(off, setlistSession(listOf(1L, 2L)).copy(repeatMode = RepeatMode.ONE), next = 1L),
        )
        assertEquals(
            listOf(1L, 1L, 1L) to 3L,
            crossingDuring(SessionRequest.Reorder(2, 1), setlistSession(listOf(1L, 1L, 3L)), next = 1L),
        )
    }

    /** The tracks of the buffers that are played, and the track loaded after that, when the speaker takes the
     *  first buffer of [next] just before the director gets to [change]. */
    private suspend fun TestScope.crossingDuring(
        change: SessionRequest,
        session: Session,
        next: Long,
    ): Pair<List<Long>, Long> {
        // The speaker has a thread of its own: here, it runs before the director does.
        val player = playerAhead(session, next, speakerDispatcher = UnconfinedTestDispatcher(testScheduler))
        player.playNextBuffer()
        runCurrent()
        player.harness.request(change)
        player.playNextBuffer()
        runCurrent()
        player.playOut()
        val result = player.speaker.played.map { it.first } to player.harness.generator.startTrackCalls.last()
        assertEquals(3, player.harness.generator.startTrackCalls.size)
        player.release()
        return result
    }

    // ---- the track rendered ahead still is the next one ----

    @Test
    fun `a change further down the queue leaves the next track alone`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L, 4L)), next = 2L)

        player.request(SessionRequest.Reorder(fromIndex = 3, toIndex = 2))
        player.playOut()

        assertEquals(listOf(1L to 4_096L, 1L to 6_144L, 2L to 0L, 2L to 2_048L), player.speaker.played)
        assertEquals(listOf(1L, 2L), player.harness.generator.startTrackCalls)
        player.harness.assertOnTrack(2L)
        player.release()
    }

    @Test
    fun `another copy of the next track dragged into its place is the one that plays`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L, 3L, 2L)), next = 2L)

        player.request(SessionRequest.Reorder(fromIndex = 3, toIndex = 1))
        player.playOut()

        assertEquals(listOf(1L, 2L), player.harness.generator.startTrackCalls, "it is the same audio")
        val active = player.harness.director.setlistState().first().map { it.active }
        assertEquals(listOf(false, true, false, false), active)
        assertEquals(1, player.harness.currentPosition())
        player.release()
    }

    // ---- skips ----

    @Test
    fun `going to the next track just before the end plays its start once`() = runTest {
        val newSession = SessionRequest.Start(setlistSession(listOf(2L, 3L)))
        for (skip in listOf(SessionRequest.SkipForward, SessionRequest.PlayPosition(1), newSession)) {
            val closing = CompletableDeferred<Unit>()
            val player = playerAhead(setlistSession(listOf(1L, 2L)), next = 2L, closing = closing)

            player.request(skip)
            player.playOut()
            assertEquals(listOf(1L to 4_096L, 1L to 6_144L), player.speaker.played, "while the source closes")

            closing.complete(Unit)
            runCurrent()
            player.buffers.queue(trackId = 2L, frameIndex = 0L)
            player.buffers.queue(trackId = 2L, frameIndex = 2_048L)
            runCurrent()
            assertEquals(listOf(2L to 0L, 2L to 2_048L), player.speaker.played.drop(2))
            player.release()
        }
    }

    @Test
    fun `a session that finds nothing to play leaves the track before it playable`() = runTest {
        val player = playerAhead(setlistSession(listOf(1L, 2L)), next = 2L)
        player.request(SessionRequest.Start(setlistSession(emptyList())))
        player.playOut()
        assertEquals(PlayerState.ERROR, player.harness.state())
        player.speaker.played.clear()

        player.buffers.drain() // as the generator does when it starts afresh
        player.request(SessionRequest.Play)
        player.harness.load(1L)
        runCurrent()
        player.buffers.queue(trackId = 1L, frameIndex = 0L)
        player.buffers.queue(trackId = 2L, frameIndex = 0L)
        runCurrent()

        assertEquals(listOf(1L to 0L, 2L to 0L), player.speaker.played)
        player.release()
    }

    // ---- helpers ----

    /** Track 1 of [session] is being written to the output and has one more buffer queued, and after that
     *  is the start of [next], which the generator has moved on to. */
    private suspend fun TestScope.playerAhead(
        session: Session,
        next: Long,
        library: ScriptedLibrary = ScriptedLibrary(),
        closing: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        speakerDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
    ): Player {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val buffers = QueuedBuffers()
        val speaker = PlayingSpeaker(buffers, speakerDispatcher, positionMs = 0L)
        val harness = DirectorHarness(
            scope = this,
            library = library,
            queueingDispatcher = dispatcher,
            wrapSpeaker = { speaker },
            wrapGenerator = { fake ->
                object : Generator by fake {
                    override suspend fun stop() {
                        fake.stop()
                        closing.await()
                    }
                }
            },
        )
        runCurrent()
        val player = Player(this, harness, buffers, speaker)
        player.request(SessionRequest.Start(session))
        harness.load(1L)
        runCurrent()
        buffers.queue(trackId = 1L, frameIndex = 0L)
        runCurrent()
        speaker.played.clear()
        buffers.writing = CompletableDeferred()
        buffers.queue(trackId = 1L, frameIndex = 4_096L)
        buffers.queue(trackId = 1L, frameIndex = 6_144L)
        runCurrent()
        player.renderAhead(next)
        assertEquals(listOf(1L, next), harness.generator.startTrackCalls)
        return player
    }

    private class Player(
        private val scope: TestScope,
        val harness: DirectorHarness,
        val buffers: QueuedBuffers,
        val speaker: PlayingSpeaker,
    ) {
        /** How many tracks were started up to the last one rendered ahead. */
        private var startedAhead = 0

        fun request(request: SessionRequest) {
            harness.request(request)
            scope.runCurrent()
        }

        /** The output has taken the buffer it was given, and is given the next one. */
        fun playNextBuffer() {
            val written = buffers.writing
            buffers.writing = CompletableDeferred()
            written?.complete(Unit)
        }

        /** The output takes everything from here on. */
        fun playOut() {
            val written = buffers.writing
            buffers.writing = null
            written?.complete(Unit)
            scope.runCurrent()
        }

        /** The generator goes on to [trackId], after the one it had moved on to. */
        suspend fun renderAhead(trackId: Long) {
            harness.emit(GeneratorEvent.TrackChange)
            scope.runCurrent()
            harness.load(trackId)
            buffers.queue(trackId, frameIndex = 0L)
            buffers.queue(trackId, frameIndex = 2_048L)
            scope.runCurrent()
            startedAhead = harness.generator.startTrackCalls.size
        }

        /** All of track 1 is heard and nothing of what was rendered after it; then [next] is loaded, or the
         *  session ends. */
        suspend fun assertPlaysOutInto(next: Long?) {
            val alreadyStarted = startedAhead
            playOut()
            assertEquals(listOf(1L to 4_096L, 1L to 6_144L), speaker.played)
            assertEquals(listOfNotNull(next), harness.generator.startTrackCalls.drop(alreadyStarted))
            assertEquals(if (next == null) PlayerState.STOPPED else PlayerState.BUFFERING, harness.state())
            assertEquals(listOf(next ?: 1L), harness.activeTrackIds())
        }

        fun release() {
            harness.release()
            speaker.release()
        }
    }
}
