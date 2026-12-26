package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.persistence.fake.FakePlaybackSessionStore
import net.sigmabeta.chipbox.player.persistence.real.RealPlaybackSessionPersister
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.player.speaker.fake.FakeSpeaker
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.playlists.fake.FakePlaylistsRepository
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.assertEquals

/** A [RealDirector] over fakes whose library reads a test can script to fail or to hang. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class DirectorHarness(
    private val scope: TestScope,
    val library: ScriptedLibrary = ScriptedLibrary(),
    playlists: PlaylistsRepository = FakePlaylistsRepository(),
    skipShortTracks: Boolean = true,
    private val queueingDispatcher: CoroutineDispatcher? = null,
    wrapGenerator: (FakeGenerator) -> Generator = { it },
    wrapSpeaker: (FakeSpeaker) -> Speaker = { it },
) {
    val generator = FakeGenerator()
    val speaker = FakeSpeaker()
    val favorites = FakeFavoritesRepository()
    val errors = mutableListOf<PlayerErrorEvent>()
    val scheduler: TestCoroutineScheduler = scope.testScheduler

    val director = RealDirector(
        generator = wrapGenerator(generator),
        speaker = wrapSpeaker(speaker),
        repository = library,
        playlistsRepository = playlists,
        favoritesRepository = favorites,
        settingsManager = FakeChipboxSettingsManager(initialShuffleSkipsShortTracks = skipShortTracks),
        hatchet = BluntHatchet(),
        dispatcher = queueingDispatcher ?: UnconfinedTestDispatcher(scope.testScheduler),
        // The stall watchdog reads its deadline on the virtual clock its delays run on.
        stallClockMs = { scope.testScheduler.currentTime },
    )

    init {
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            director.errorEvents().collect { errors += it }
        }
    }

    fun request(request: SessionRequest) {
        director.request(request)
        checkQueue()
    }

    suspend fun emit(event: GeneratorEvent) {
        generator.emit(event)
        checkQueue()
    }

    suspend fun emit(event: SpeakerEvent) {
        speaker.emit(event)
        checkQueue()
    }

    /** The queue position differs from the highlighted slot only while the generator renders ahead of
     *  what is heard. When nothing plays they name the same slot, the one play would start. */
    private fun checkQueue() {
        val state = director.playbackState().replayCache.single().state
        val position = director.sessionState().replayCache.single()?.currentPosition
        // A queueing dispatcher publishes the three a step apart.
        if (queueingDispatcher != null || position == null || state.hasActiveAudio()) return
        assertEquals(position, director.setlistState().replayCache.single().indexOfFirst { it.active }, "in $state")
    }

    suspend fun playback() = director.playbackState().first()

    suspend fun state(): PlayerState = playback().state

    suspend fun setlist(): List<Long> = director.setlistState().first().map { it.trackId }

    suspend fun activeTrackIds(): List<Long> =
        director.setlistState().first().filter { it.active }.map { it.trackId }

    suspend fun currentPosition(): Int? = director.sessionState().first()?.currentPosition

    suspend fun metadataTrackId(): Long? = director.metadataState().first()?.id

    /** Start [ids] and walk the first track to PLAYING. */
    suspend fun startPlaying(vararg ids: Long, position: Int = 0) {
        request(SessionRequest.Start(setlistSession(ids.toList(), position)))
        emit(GeneratorEvent.Loading(ids[position]))
        emit(GeneratorEvent.Emitting(producedMs = 100L, trackId = ids[position]))
        emit(SpeakerEvent.Playing(0L))
    }

    /** [startPlaying] on a dispatcher that queues. */
    suspend fun startPlayingQueued(vararg ids: Long) {
        request(SessionRequest.Start(setlistSession(ids.toList())))
        scheduler.runCurrent()
        load(ids.first())
        scheduler.runCurrent()
        emit(SpeakerEvent.Playing(0L))
        scheduler.runCurrent()
    }

    /** The generator loads [trackId] and produces its first buffer. */
    suspend fun load(trackId: Long) {
        emit(GeneratorEvent.Loading(trackId))
        emit(GeneratorEvent.Emitting(producedMs = 200L, trackId = trackId))
    }

    /** The real persister, watching this director. */
    fun persister(store: FakePlaybackSessionStore): RealPlaybackSessionPersister = RealPlaybackSessionPersister(
        director = director,
        store = store,
        hatchet = BluntHatchet(),
        dispatcher = UnconfinedTestDispatcher(scheduler),
    ).also { it.observe() }

    /** The generator, the queue position and the highlighted slot all name [trackId]. */
    suspend fun assertOnTrack(trackId: Long) {
        assertEquals(trackId, generator.startTrackCalls.last(), "the track the generator was given")
        assertEquals(trackId, setlist()[currentPosition()!!], "the queue position")
        assertEquals(listOf(trackId), activeTrackIds(), "the highlighted slot")
    }

    fun release() = director.release()
}

/** Tracks 1 to 5, with each read replaceable. */
internal class ScriptedLibrary(
    val tracks: List<Track> = (1L..5L).map { trackOf(it) },
) : Repository by FakeRepository(emptyMap()) {
    var onGetTrack: suspend (Long) -> Track? = { id -> tracks.firstOrNull { it.id == id } }
    var onGetTracks: suspend () -> List<Track> = { tracks }
    var onGetTrackIds: (Long?) -> Flow<Data<List<Long>>> = { minLengthMs ->
        val ids = tracks.filter { it.trackLengthMs >= (minLengthMs ?: 0L) }.map { it.id }
        flowOf(Data.Loading, if (ids.isEmpty()) Data.Empty else Data.Succeeded(ids))
    }

    override suspend fun getTrack(id: Long, withGame: Boolean, withArtists: Boolean): Track? = onGetTrack(id)

    override suspend fun getTracksForGame(id: Long, withGame: Boolean, withArtists: Boolean) = onGetTracks()

    override suspend fun getTracksForArtist(id: Long, withGame: Boolean, withArtists: Boolean) = onGetTracks()

    override suspend fun getTracksForPlatform(platform: Platform, withGame: Boolean, withArtists: Boolean) =
        onGetTracks()

    override fun getAllTrackIds(minLengthMs: Long?): Flow<Data<List<Long>>> = onGetTrackIds(minLengthMs)
}

internal fun setlistSession(setlist: List<Long>, startingPosition: Int = 0): Session = Session(
    type = SessionType.SETLIST,
    contentId = 0L,
    explicitSetlist = setlist,
    startingPosition = startingPosition,
)

/** A session whose list has to be loaded, as the album, artist and playlist screens start one. */
internal fun listSession(type: SessionType, shuffled: Boolean = false): Session = Session(
    type = type,
    contentId = 1L,
    startingPosition = 0,
    shuffled = shuffled,
)

internal fun trackOf(id: Long, trackLengthMs: Long = 60_000L): Track = Track(
    id = id,
    path = "/library/$id.psf",
    source = "test",
    title = "Track $id",
    trackLengthMs = trackLengthMs,
    trackNumber = 0,
    fadeLengthMs = 0L,
    game = null,
    artists = null,
    platform = Platform.OTHER,
)
