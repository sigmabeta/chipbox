package net.sigmabeta.chipbox.features.nowplaying.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry.Call
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [NowPlayingViewModel] mirrors four Director flows into one state, dispatches user actions back
 * through the Director, and runs its own auto-clearing 3-error rolling log on top of the error
 * stream. The tests below pin each of those paths.
 *
 * Shared [TestCoroutineScheduler] between `Dispatchers.Main` and the runTest body so
 * `advanceTimeBy(ERROR_AUTO_CLEAR_MS)` actually advances the auto-clear job that lives on
 * viewModelScope (Main-confined).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = UnconfinedTestDispatcher(scheduler)

    @BeforeTest fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    // ---- init-time wire-up ----

    @Test
    fun `metadata flow lands in state track`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(7L, "Aria"))
        val state = vm.state.first { it.track?.id == 7L }
        assertEquals("Aria", state.track?.title)
    }

    @Test
    fun `playback flow lands in state playback`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitPlayback(playbackOf(PlayerState.PLAYING, position = 5_000L))
        val state = vm.state.first { it.playback?.state == PlayerState.PLAYING }
        assertEquals(5_000L, state.playback?.position)
    }

    @Test
    fun `null metadata emits NavigateBack`() = runTest(dispatcher) {
        // The screen is dead-on-arrival without metadata — the Director seeds a null track before
        // anything plays (typically because Android killed the process and recreated this screen
        // against a fresh, sessionless Director). Navigation gates on metadata, not playback state,
        // so the null seed is what bounces back rather than render a blank player.
        val director = FakeDirector()
        val vm = newViewModel(director)
        val event = async(start = CoroutineStart.UNDISPATCHED) { vm.events.first() }
        assertTrue(event.await() is SageEvent.NavigateBack)
    }

    @Test
    fun `STOPPED with a track stays on screen while null metadata navigates back`() = runTest(dispatcher) {
        // Navigation gates on metadata now, not playback state: a STOPPED track still has a title/
        // artist, so the screen holds rather than bouncing the way it does for the sessionless
        // seed. Only losing the track — null metadata — navigates back.
        val director = FakeDirector()
        val vm = newViewModel(director)
        // Drain the NavigateBack the VM fires for the FakeDirector's null-metadata seed at construction.
        assertTrue(vm.events.first() is SageEvent.NavigateBack)

        // A real track, then STOPPED: still on screen, no bounce.
        director.emitMetadata(trackOf(1L, "Corridors of Time"))
        director.emitPlayback(PlayerState.STOPPED)
        val stopped = vm.state.first { it.track?.title == "Corridors of Time" }
        assertEquals(PlayerState.STOPPED, stopped.playback?.state)

        // Losing the track (null metadata) is what navigates back now.
        val event = async(start = CoroutineStart.UNDISPATCHED) { vm.events.first() }
        director.emitMetadata(null)
        assertTrue(event.await() is SageEvent.NavigateBack)
    }

    @Test
    fun `idle at construction still navigates back when events is collected afterward`() = runTest(dispatcher) {
        // Regression for the cold-restart race: the FakeDirector seeds IDLE, so the VM's init
        // collector fires NavigateBack while the VM is being constructed — before anything
        // subscribes to events. The channel-backed events flow must buffer and deliver it rather
        // than drop it (a replay=0 SharedFlow lost it, leaving the screen stuck on a dead player).
        val director = FakeDirector()
        val vm = newViewModel(director)
        assertTrue(vm.events.first() is SageEvent.NavigateBack)
    }

    @Test
    fun `title reports the session source with the session type as its subtitle`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(7L, "Aria", gameTitle = "Iron Quest"))
        director.emitSession(Session(type = SessionType.GAME, contentId = 1L))

        val state = vm.state.first { it.track?.id == 7L && it.session?.type == SessionType.GAME }
        val title = state.title(FakeStringProvider.ids())

        assertEquals("Iron Quest", title.title)
        assertEquals("NOW_PLAYING_SESSION_TYPE_GAME_PLAYING", title.subtitle)
        assertTrue(title.shouldShowBack)
    }

    @Test
    fun `title falls back to the session type when the session has no source name`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(7L, "Aria"))
        director.emitSession(Session(type = SessionType.ALL_TRACKS, contentId = 0L))

        val state = vm.state.first { it.track?.id == 7L && it.session?.type == SessionType.ALL_TRACKS }
        val title = state.title(FakeStringProvider.ids())

        assertEquals("NOW_PLAYING_SESSION_TYPE_ALL_TRACKS_PLAYING", title.title)
        assertNull(title.subtitle)
        assertTrue(title.shouldShowBack)
    }

    @Test
    fun `artistsCaption shows only the primary artist`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        val primary = Artist(id = 1L, name = "Primary Artist", photoUrl = null, tracks = null, games = null)
        val featured = Artist(id = 2L, name = "Featured Artist", photoUrl = null, tracks = null, games = null)
        val track = Track(
            id = 7L,
            path = "/library/aria.psf",
            source = "test",
            title = "Aria",
            trackLengthMs = 60_000L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = listOf(primary, featured),
            platform = Platform.OTHER,
        )
        director.emitMetadata(track)

        val model = vm.state.first { it.track?.id == 7L }.toContent(FakeStringProvider.ids())
        assertEquals("Primary Artist", model.artistsCaption)
        assertFalse("Featured Artist" in model.artistsCaption, "caption must not join artists")
        assertFalse("," in model.artistsCaption)
    }

    // ---- transport actions ----

    @Test
    fun `PlayPauseClicked while PLAYING calls director pause`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitPlayback(PlayerState.PLAYING)
        vm.state.first { it.playback?.state == PlayerState.PLAYING }
        vm.sendAction(NowPlayingAction.PlayPauseClicked)
        assertEquals(1, director.pauseCalls)
        assertEquals(0, director.playCalls)
    }

    @Test
    fun `PlayPauseClicked while PAUSED calls director play`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitPlayback(PlayerState.PAUSED)
        vm.state.first { it.playback?.state == PlayerState.PAUSED }
        vm.sendAction(NowPlayingAction.PlayPauseClicked)
        assertEquals(1, director.playCalls)
        assertEquals(0, director.pauseCalls)
    }

    @Test
    fun `PlayPauseClicked while BUFFERING is treated as playing and calls pause`() = runTest(dispatcher) {
        // BUFFERING is "we'd be playing if we had bytes" — the UI shows pause, so a tap should
        // pause. Locks in the isPlaying() classification.
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitPlayback(PlayerState.BUFFERING)
        vm.state.first { it.playback?.state == PlayerState.BUFFERING }
        vm.sendAction(NowPlayingAction.PlayPauseClicked)
        assertEquals(1, director.pauseCalls)
    }

    @Test
    fun `SkipForwardClicked SkipBackClicked SeekRequested forward through to the director`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        vm.sendAction(NowPlayingAction.SkipForwardClicked)
        vm.sendAction(NowPlayingAction.SkipBackClicked)
        vm.sendAction(NowPlayingAction.SeekRequested(positionMs = 12_345L))
        assertEquals(1, director.skipForwardCalls)
        assertEquals(1, director.skipBackCalls)
        assertEquals(listOf(12_345L), director.seekCalls)
    }

    @Test
    fun `ShuffleClicked toggles director setShuffled based on the current session shuffle flag`() = runTest(dispatcher) {
        // The VM looks at session.shuffled and asks the director to flip it. Without a session
        // (the seed null), the toggle defaults to true.
        val director = FakeDirector()
        val vm = newViewModel(director)
        vm.sendAction(NowPlayingAction.ShuffleClicked)
        assertEquals(listOf(true), director.setShuffledCalls)
    }

    @Test
    fun `RepeatClicked asks the director to advance to the next repeat mode`() = runTest(dispatcher) {
        // The VM reads the session's current repeatMode and asks the director to cycle it
        // (OFF -> ALL -> ONE -> OFF). Without a session it defaults to OFF, so the first tap
        // requests ALL.
        val director = FakeDirector()
        val vm = newViewModel(director)
        vm.sendAction(NowPlayingAction.RepeatClicked)
        assertEquals(listOf(RepeatMode.ALL), director.setRepeatModeCalls)
    }

    @Test
    fun `RepeatClicked cycles from the session's current mode`() = runTest(dispatcher) {
        // With ALL already live on the session, the next tap should request ONE.
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitSession(sessionWith(RepeatMode.ALL))
        vm.state.first { it.session?.repeatMode == RepeatMode.ALL }
        vm.sendAction(NowPlayingAction.RepeatClicked)
        assertEquals(listOf(RepeatMode.ONE), director.setRepeatModeCalls)
    }

    @Test
    fun `the session's repeatMode surfaces in the rendered model`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitSession(sessionWith(RepeatMode.ONE))
        val state = vm.state.first { it.session?.repeatMode == RepeatMode.ONE }
        assertEquals(RepeatMode.ONE, state.toContent(FakeStringProvider.ids()).repeatMode)
    }

    // ---- navigation / placeholder actions ----

    @Test
    fun `AddToFavoritesClicked toggles the track favorite and reports it once`() = runTest(dispatcher) {
        val director = FakeDirector()
        val favorites = FakeFavoritesRepository()
        val telemetry = FakeChipboxTelemetry()
        val vm = newViewModel(director, favorites = favorites, telemetry = telemetry)
        director.emitMetadata(trackOf(7L, "Aria"))
        vm.state.first { it.track?.id == 7L }

        vm.sendAction(NowPlayingAction.AddToFavoritesClicked)
        vm.state.first { it.trackFavorite }

        assertTrue(favorites.trackIds.value.contains(7L), "the track is favorited")
        assertEquals(
            listOf<Call>(
                Call.Action(
                    TelemetryAction.FAVORITE_TOGGLED,
                    TelemetryDetail.kind(FavoriteKind.TRACK),
                ),
            ),
            telemetry.calls,
        )
    }

    @Test
    fun `ContentTapped brings the shell chrome back`() = runTest(dispatcher) {
        val vm = newViewModel(FakeDirector())
        val event = collectAndDispatch(vm, NowPlayingAction.ContentTapped)
        assertEquals(SageEvent.ShowUiChrome, event)
    }

    @Test
    fun `AddToPlaylistClicked opens the playlist picker with the current track id`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(5L, "Aria"))
        vm.state.first { it.track?.id == 5L }

        val event = collectAndDispatch(vm, NowPlayingAction.AddToPlaylistClicked)

        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(Playlists(listOf(5L)), event.destination)
    }

    @Test
    fun `AddSetlistToPlaylistClicked opens the picker with the whole setlist`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        // The VM records the raw setlist ids as they arrive; hydration to tracks isn't needed here.
        director.emitSetlist(listOf(3L, 1L, 2L))

        val event = collectAndDispatch(vm, NowPlayingAction.AddSetlistToPlaylistClicked)

        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(Playlists(listOf(3L, 1L, 2L)), event.destination)
    }

    // ---- metadata tag context menu ----

    @Test
    fun `ContextMenuTagClicked opens the TAG view resolving that kind's value`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(1L, "Aria", comment = "a ripper's note about this track"))
        vm.state.first { it.track?.id == 1L }

        vm.sendAction(NowPlayingAction.ContextMenuTagClicked(NowPlayingTagKind.COMMENT))

        val state = vm.state.first { it.contextMenuMode == ContextMenuMode.TAG }
        assertEquals(NowPlayingTagKind.COMMENT, state.selectedTagKind)
        val tag = state.toContent(FakeStringProvider.ids()).selectedTag
        assertEquals(NowPlayingTagKind.COMMENT, tag?.kind)
        assertEquals("a ripper's note about this track", tag?.value)
    }

    @Test
    fun `ContextMenuBackClicked from the TAG view returns to track info and clears the selection`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitMetadata(trackOf(1L, "Aria", comment = "x"))
        vm.state.first { it.track?.id == 1L }
        vm.sendAction(NowPlayingAction.ContextMenuTagClicked(NowPlayingTagKind.COMMENT))
        vm.state.first { it.contextMenuMode == ContextMenuMode.TAG }

        vm.sendAction(NowPlayingAction.ContextMenuBackClicked)

        val state = vm.state.first { it.contextMenuMode == ContextMenuMode.NONE }
        assertNull(state.selectedTagKind)
    }

    @Test
    fun `isExpandableTag flags only multi-line or over-20-char values`() {
        assertFalse(isExpandableTag("Datschge"))
        assertFalse(isExpandableTag("a".repeat(20)), "20 chars still fits the inline row")
        assertTrue(isExpandableTag("a".repeat(21)))
        assertTrue(isExpandableTag("line one\nline two"))
    }

    // ---- error log ----

    @Test
    fun `errorEvents append a NowPlayingError with the track-prefixed message`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(
            director,
            reason = PlaybackErrorReason.TRACK_FAILED,
            track = trackOf(1L, "Schala", gameTitle = "Chrono Trigger"),
        )
        val state = vm.state.first { it.errors.isNotEmpty() }
        assertEquals(1, state.errors.size)
        // Game + title both ellipsized to 10 chars: "Chrono Tri…" + " - " + "Schala" + ": " + message
        assertEquals("Chrono Tri… - Schala: PLAYBACK_ERROR_TRACK_FAILED", state.errors.single().message)
    }

    @Test
    fun `the error log shows the reason's string, never the diagnostic detail`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        director.emitErrorSink(
            PlayerErrorEvent(
                error = PlaybackError(PlaybackErrorReason.NO_AUDIO, "java.io.IOException: decoder blew up"),
                track = null,
            ),
        )
        val state = vm.state.first { it.errors.isNotEmpty() }
        assertEquals("PLAYBACK_ERROR_NO_AUDIO", state.errors.single().message)
    }

    @Test
    fun `a fatal error resolves the model's error message through the string resources`() {
        val state = NowPlayingState(
            playback = playbackOf(PlayerState.ERROR).copy(
                error = PlaybackError(PlaybackErrorReason.STALLED, "no audio for 5 seconds"),
            ),
        )
        assertEquals("PLAYBACK_ERROR_STALLED", state.toContent(FakeStringProvider.ids()).errorMessage)
    }

    @Test
    fun `errorEvents without a track skip the prefix entirely`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(director, reason = PlaybackErrorReason.INVALID_SESSION, track = null)
        val state = vm.state.first { it.errors.isNotEmpty() }
        assertEquals("PLAYBACK_ERROR_INVALID_SESSION", state.errors.single().message)
    }

    @Test
    fun `error log caps at MAX_VISIBLE_ERRORS keeping only the newest 3`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        val reasons = PlaybackErrorReason.entries.take(5)
        reasons.forEach { emitError(director, reason = it, track = null) }
        val state = vm.state.first { it.errors.size == 3 }
        assertEquals(reasons.takeLast(3).map { "PLAYBACK_ERROR_${it.name}" }, state.errors.map { it.message })
    }

    @Test
    fun `each error gets a monotonic id so individual rows are stably keyed`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(director, reason = PlaybackErrorReason.TRACK_FAILED, track = null)
        emitError(director, reason = PlaybackErrorReason.NO_AUDIO, track = null)
        val ids = vm.state.first { it.errors.size == 2 }.errors.map { it.id }
        assertEquals(2, ids.distinct().size)
        assertTrue(ids[1] > ids[0])
    }

    @Test
    fun `DismissErrorClicked removes only the targeted id`() = runTest(dispatcher) {
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(director, reason = PlaybackErrorReason.TRACK_FAILED, track = null)
        emitError(director, reason = PlaybackErrorReason.NO_AUDIO, track = null)
        val errs = vm.state.first { it.errors.size == 2 }.errors
        vm.sendAction(NowPlayingAction.DismissErrorClicked(id = errs.first().id))
        val after = vm.state.first { it.errors.size == 1 }
        assertEquals("PLAYBACK_ERROR_NO_AUDIO", after.errors.single().message)
    }

    @Test
    fun `the error log auto-clears the whole section after the 10s window`() = runTest(dispatcher) {
        // The VM (re)starts a sliding 10s timer on each new error and wipes the list when it
        // fires. Verify the wipe by advancing past the window.
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(director, reason = PlaybackErrorReason.TRACK_FAILED, track = null)
        vm.state.first { it.errors.isNotEmpty() }
        advanceTimeBy(ERROR_AUTO_CLEAR_MS + 1)
        assertTrue(vm.state.first { it.errors.isEmpty() }.errors.isEmpty())
    }

    @Test
    fun `a fresh error within the window restarts the auto-clear timer`() = runTest(dispatcher) {
        // A burst of errors should NOT auto-clear at the original 10s mark — the timer slides
        // with each new error. Verify by advancing 9s, firing again, then advancing 5s more
        // (well past the original 10s but only 5s into the new window).
        val director = FakeDirector()
        val vm = newViewModel(director)
        emitError(director, reason = PlaybackErrorReason.TRACK_FAILED, track = null)
        vm.state.first { it.errors.isNotEmpty() }
        advanceTimeBy(9_000L)
        emitError(director, reason = PlaybackErrorReason.STALLED, track = null)
        advanceTimeBy(5_000L)
        assertEquals(2, vm.state.value.errors.size, "Second error reset the timer; log is still up")
    }

    // ---- helpers ----

    private fun newViewModel(
        director: FakeDirector,
        favorites: FakeFavoritesRepository = FakeFavoritesRepository(),
        telemetry: FakeChipboxTelemetry = FakeChipboxTelemetry(),
    ) = NowPlayingViewModel(
        director = director,
        repository = FakeRepository(emptyMap()),
        favorites = favorites,
        stringProvider = FakeStringProvider.ids(),
        hatchet = BluntHatchet(),
        telemetry = telemetry,
        dispatchers = SageDispatchers.allDefault(),
    )

    private suspend fun emitError(director: FakeDirector, reason: PlaybackErrorReason, track: Track?) {
        director.emitErrorSink(PlayerErrorEvent(error = PlaybackError(reason, "detail"), track = track))
    }

    private fun trackOf(
        id: Long,
        title: String,
        gameTitle: String? = null,
        artistName: String? = null,
        comment: String? = null,
    ): Track = Track(
        id = id,
        path = "/library/$title.psf",
        source = "test",
        title = title,
        trackLengthMs = 60_000L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = gameTitle?.let { Game(id = 1, title = it, photoUrl = null, artists = null, tracks = null) },
        artists = artistName?.let { listOf(Artist(id = 1, name = it, photoUrl = null, tracks = null, games = null)) },
        platform = Platform.OTHER,
        comment = comment,
    )

    private fun sessionWith(repeatMode: RepeatMode): Session = Session(
        type = SessionType.ALL_TRACKS,
        contentId = 0L,
        repeatMode = repeatMode,
    )

    private fun playbackOf(state: PlayerState, position: Long = 0L): ChipboxPlaybackState = ChipboxPlaybackState(
        state = state,
        position = position,
        generatorProducedMs = 0L,
        playbackSpeed = 1.0f,
        skipForwardAllowed = false,
        error = null,
    )

    private suspend fun CoroutineScope.collectAndDispatch(
        vm: NowPlayingViewModel,
        action: NowPlayingAction,
    ): SageEvent {
        // The VM emits a NavigateBack at construction (the FakeDirector seeds an IDLE player);
        // drain that buffered event so we observe the one the dispatched action produces.
        vm.events.first()
        return async(start = CoroutineStart.UNDISPATCHED) { vm.events.first() }
            .also { vm.sendAction(action) }
            .await()
    }

    private companion object {
        const val ERROR_AUTO_CLEAR_MS = 10_000L
    }
}
