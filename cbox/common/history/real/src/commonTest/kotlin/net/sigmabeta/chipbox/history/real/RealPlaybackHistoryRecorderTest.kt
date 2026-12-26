package net.sigmabeta.chipbox.history.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.telemetry.Pseudonyms
import net.sigmabeta.chipbox.telemetry.TelemetryPlay
import net.sigmabeta.sage.analytics.http.TelemetryValue
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeTelemetry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Unit tests for [RealPlaybackHistoryRecorder]. A [FakeDirector] feeds the metadata / playback /
 * session streams; a [FakePlaybackHistoryRepository] records which tracks got logged. The
 * unconfined dispatcher runs the observe collector synchronously so each emission's effect is
 * visible right after the emit.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealPlaybackHistoryRecorderTest {

    @Test
    fun `records once when position reaches ten seconds`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 5_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 15_000L))

        assertEquals(listOf(9L), repo.recordedPlays.map { it.id }, "exactly one record, at the 10s crossing")
        recorder.release()
    }

    @Test
    fun `does not record when skipped before ten seconds`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L, trackLengthMs = 60_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 3_000L))
        // Skip to the next track (new setlist index) at 3s — A never reached 10s nor its end.
        director.emitSession(session(currentPosition = 1))
        director.emitMetadata(trackOf(10L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 1_000L))

        assertEquals(emptyList(), repo.recordedPlays.map { it.id }, "an early skip records nothing")
        recorder.release()
    }

    @Test
    fun `records a short track when it plays to its end`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L, trackLengthMs = 4_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 4_000L))
        // Track drains to the end of the (single-track) setlist.
        director.emitPlayback(playback(PlayerState.STOPPED, positionMs = 4_000L))

        assertEquals(listOf(9L), repo.recordedPlays.map { it.id }, "a fully-played short track is recorded")
        recorder.release()
    }

    @Test
    fun `seeking back to the start does not re-record the same track`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 12_000L))
        // Seek back to the start (same track instance — no metadata/session change) and play past 10s again.
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 0L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))

        assertEquals(listOf(9L), repo.recordedPlays.map { it.id }, "a seek-to-start must not re-arm recording")
        recorder.release()
    }

    @Test
    fun `re-records when navigating to a different track`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))
        director.emitSession(session(currentPosition = 1))
        director.emitMetadata(trackOf(10L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))

        assertEquals(listOf(9L, 10L), repo.recordedPlays.map { it.id }, "each track-start records its own play")
        recorder.release()
    }

    @Test
    fun `a length that changes while the track plays is still one play`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L, trackLengthMs = 150_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))
        director.emitMetadata(trackOf(9L, trackLengthMs = 46_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 12_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 46_000L))
        director.emitPlayback(playback(PlayerState.STOPPED, positionMs = 46_000L))

        assertEquals(listOf(9L), repo.recordedPlays.map { it.id })
        assertEquals(1, telemetry.plays.size)
        recorder.release()
    }

    @Test
    fun `whether a track was played to its end goes by the length it has by then`() = runTest {
        // Shorter, longer: heard up to 4 s each time.
        for ((newLengthMs, plays) in listOf(4_000L to 1, 9_000L to 0)) {
            val director = FakeDirector()
            val repo = FakePlaybackHistoryRepository()
            val recorder = newRecorder(director, repo)
            recorder.observe()

            director.emitSession(session())
            director.emitMetadata(trackOf(9L, trackLengthMs = 5_000L))
            director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 2_000L))
            director.emitMetadata(trackOf(9L, trackLengthMs = newLengthMs))
            director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 4_000L))
            director.emitMetadata(trackOf(10L))

            assertEquals(plays, repo.recordedPlays.size, "at $newLengthMs ms")
            recorder.release()
        }
    }

    @Test
    fun `records the song, its game, and all artists via recordPlay`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val recorder = newRecorder(director, repo)
        recorder.observe()

        val track = trackOf(9L).copy(
            gameId = 3L,
            artists = listOf(artistOf(1L), artistOf(2L)),
        )
        director.emitSession(session())
        director.emitMetadata(track)
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))

        val recorded = repo.recordedPlays.single()
        assertEquals(9L, recorded.id)
        assertEquals(3L, recorded.gameId)
        assertEquals(listOf(1L, 2L), recorded.artists?.map { it.id })
        recorder.release()
    }

    // ---- Recorded play Events ----

    @Test
    fun `emits one play Event per recorded history row`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 5_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 15_000L))

        assertEquals(1, repo.recordedPlays.size, "one history row")
        assertEquals(1, telemetry.plays.size, "exactly one play Event for the one history row")
        recorder.release()
    }

    @Test
    fun `emits one play Event for each of two recorded tracks`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))
        director.emitSession(session(currentPosition = 1))
        director.emitMetadata(trackOf(10L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 11_000L))

        assertEquals(2, repo.recordedPlays.size, "two history rows")
        assertEquals(
            listOf(
                Pseudonyms.track("", "Track 9", "OTHER"),
                Pseudonyms.track("", "Track 10", "OTHER"),
            ),
            telemetry.plays.map { it.trackPseudonym },
            "one play Event per row, in the order the rows were written",
        )
        recorder.release()
    }

    @Test
    fun `emits no play Event when the play is skipped before ten seconds`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L, trackLengthMs = 60_000L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 3_000L))
        director.emitSession(session(currentPosition = 1))
        director.emitMetadata(trackOf(10L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 1_000L))

        assertEquals(emptyList(), telemetry.plays, "a play that never became a Recorded play is not sent")
        recorder.release()
    }

    @Test
    fun `emits no play Event when recording history fails`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository().apply { recordFailure = IllegalStateException("disk full") }
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(trackOf(9L))
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))

        assertEquals(emptyList(), repo.recordedPlays, "the history write failed")
        assertEquals(emptyList(), telemetry.plays, "only a recorded play is sent")
        recorder.release()
    }

    @Test
    fun `play Event carries the pseudonyms, platform, extension and length`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val recorder = newRecorder(director, repo, telemetry)
        recorder.observe()

        val track = trackOf(9L, trackLengthMs = 61_000L).copy(
            game = gameOf(3L, "Super Metroid"),
            gameId = 3L,
            artists = listOf(artistOf(1L, "Hiro Kazuo"), artistOf(2L, "Kenji Yamamoto")),
            platform = Platform.SNES,
            extension = "SPC",
        )
        director.emitSession(session())
        director.emitMetadata(track)
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))

        val play = telemetry.plays.single()
        assertEquals(Pseudonyms.track("Super Metroid", "Track 9", "SNES"), play.trackPseudonym)
        assertEquals(Pseudonyms.game("Super Metroid", "SNES"), play.gamePseudonym)
        assertEquals(
            setOf(Pseudonyms.artist("Hiro Kazuo"), Pseudonyms.artist("Kenji Yamamoto")),
            play.artistPseudonyms.toSet(),
        )
        assertEquals("snes", play.trackPlatform)
        assertEquals("spc", play.extension)
        assertEquals(61_000L, play.lengthMs)
        recorder.release()
    }

    @Test
    fun `resolves an unhydrated game and artists through the library repository`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val bare = trackOf(9L).copy(game = null, artists = null, gameId = 3L, platform = Platform.SNES)
        val hydrated = bare.copy(
            game = gameOf(3L, "Super Metroid"),
            artists = listOf(artistOf(1L, "Hiro Kazuo")),
        )
        val recorder = newRecorder(director, repo, telemetry, library = FakeRepository(mapOf(9L to hydrated)))
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(bare)
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))

        val play = telemetry.plays.single()
        assertEquals(Pseudonyms.game("Super Metroid", "SNES"), play.gamePseudonym)
        assertEquals(listOf(Pseudonyms.artist("Hiro Kazuo")), play.artistPseudonyms)
        recorder.release()
    }

    @Test
    fun `emits no game pseudonym and no artists when the game cannot be resolved`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val bare = trackOf(9L).copy(game = null, artists = null, gameId = 3L, platform = Platform.SNES)
        val recorder = newRecorder(director, repo, telemetry, library = FakeRepository(emptyMap()))
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(bare)
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))

        val play = telemetry.plays.single()
        assertNull(play.gamePseudonym)
        assertEquals(emptyList(), play.artistPseudonyms)
        recorder.release()
    }

    @Test
    fun `emits no play Event when cancelled while the library lookup is pending`() = runTest {
        val director = FakeDirector()
        val repo = FakePlaybackHistoryRepository()
        val telemetry = FakeTelemetry()
        val suspendingLibrary = object : Repository by FakeRepository(emptyMap()) {
            override suspend fun getTrack(id: Long, withGame: Boolean, withArtists: Boolean): Track? =
                awaitCancellation()
        }
        val bare = trackOf(9L).copy(game = null, artists = null, gameId = 3L, platform = Platform.SNES)
        val recorder = newRecorder(director, repo, telemetry, library = suspendingLibrary)
        recorder.observe()

        director.emitSession(session())
        director.emitMetadata(bare)
        director.emitPlayback(playback(PlayerState.PLAYING, positionMs = 10_000L))
        recorder.release()

        assertEquals(listOf(9L), repo.recordedPlays.map { it.id }, "the history row was written")
        assertEquals(emptyList(), telemetry.plays, "a cancelled recorder sends nothing")
    }

    // ---- helpers ----

    private fun TestScope.newRecorder(
        director: FakeDirector,
        repo: FakePlaybackHistoryRepository,
        telemetry: FakeTelemetry = FakeTelemetry(),
        library: Repository = FakeRepository(emptyMap()),
    ): RealPlaybackHistoryRecorder = RealPlaybackHistoryRecorder(
        director = director,
        repository = repo,
        hatchet = BluntHatchet(),
        telemetry = telemetry,
        library = library,
        dispatcher = UnconfinedTestDispatcher(testScheduler),
    )

    private fun session(currentPosition: Int? = null): Session = Session(
        type = SessionType.GAME,
        contentId = 3L,
        currentPosition = currentPosition,
        id = 1L,
    )

    private fun playback(state: PlayerState, positionMs: Long): ChipboxPlaybackState = ChipboxPlaybackState(
        state = state,
        position = positionMs,
        generatorProducedMs = 0L,
        playbackSpeed = 1.0f,
        skipForwardAllowed = false,
    )

    private fun trackOf(id: Long, trackLengthMs: Long = 60_000L): Track = Track(
        id = id,
        path = "/library/track$id.psf",
        source = "test",
        title = "Track $id",
        trackLengthMs = trackLengthMs,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private fun gameOf(id: Long, title: String): Game = Game(
        id = id,
        title = title,
        photoUrl = null,
        artists = null,
        tracks = null,
    )

    private fun artistOf(id: Long, name: String = "Artist $id"): Artist = Artist(
        id = id,
        name = name,
        photoUrl = null,
        tracks = null,
        games = null,
    )

    /** The play Events the fake recorded, in order. */
    private val FakeTelemetry.plays: List<TelemetryPlay>
        get() = calls.filterIsInstance<FakeTelemetry.Call.Recorded>().map { it.event }.map { event ->
            assertEquals("play", event.name)
            fun text(name: String) = (event.attributes[name] as TelemetryValue.Text?)?.value
            TelemetryPlay(
                trackPseudonym = checkNotNull(text("track_pseudonym")),
                gamePseudonym = text("game_pseudonym"),
                artistPseudonyms = text("artist_pseudonyms")?.split(",").orEmpty(),
                trackPlatform = checkNotNull(text("track_platform")),
                extension = checkNotNull(text("extension")),
                lengthMs = (event.attributes.getValue("length_ms") as TelemetryValue.Integer).value,
            )
        }
}
