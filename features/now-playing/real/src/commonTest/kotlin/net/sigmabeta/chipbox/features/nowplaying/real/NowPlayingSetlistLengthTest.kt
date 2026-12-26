package net.sigmabeta.chipbox.features.nowplaying.real

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry

/** The setlist row of the track being played has the length that the seek bar shows. */
@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingSetlistLengthTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val director = FakeDirector()
    private val reads = mutableListOf<Long>()
    private var beforeRead: suspend () -> Unit = {}
    private val viewModel by lazy { newViewModel() }

    @BeforeTest fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a length that changes while the track plays reaches its row without another read`() = runTest(dispatcher) {
        viewModel.state.value
        director.emitMetadata(trackOf(1L))
        director.emitSetlist(listOf(1L, 2L, 1L), activeIndex = 0)
        assertEquals(listOf(60_000L, 60_000L, 60_000L), rowLengths(3))

        director.emitMetadata(trackOf(1L, 46_000L))
        assertEquals(listOf(46_000L, 60_000L, 46_000L), rowLengths(3))

        // Also when the queue is sent again, and once the next track plays.
        director.emitMetadata(trackOf(2L))
        director.emitSetlist(listOf(2L, 1L), activeIndex = 0)
        assertEquals(listOf(60_000L, 46_000L), rowLengths(2))
        assertEquals(listOf(1L, 2L), reads)
    }

    @Test
    fun `a row read after the length changed has that length`() = runTest(dispatcher) {
        viewModel.state.value
        director.emitMetadata(trackOf(1L, 46_000L))
        director.emitSetlist(listOf(1L), activeIndex = 0)

        assertEquals(listOf(46_000L), rowLengths(1))
    }

    @Test
    fun `a length that changes while other rows are read isn't lost`() = runTest(dispatcher) {
        val answer = CompletableDeferred<Unit>()
        viewModel.state.value
        director.emitMetadata(trackOf(1L))
        beforeRead = { if (reads.last() == 2L) answer.await() }
        director.emitSetlist(listOf(1L, 2L), activeIndex = 0)

        director.emitMetadata(trackOf(1L, 46_000L))
        answer.complete(Unit)

        assertEquals(listOf(46_000L, 60_000L), rowLengths(2))
    }

    private suspend fun rowLengths(count: Int): List<Long> =
        viewModel.state.first { it.setlistSlots.size == count }.setlistSlots.map { it.track.trackLengthMs }

    private fun newViewModel() = NowPlayingViewModel(
        director = director,
        repository = object : Repository by FakeRepository(emptyMap()) {
            override suspend fun getTrack(id: Long, withGame: Boolean, withArtists: Boolean): Track {
                reads += id
                beforeRead()
                return trackOf(id)
            }
        },
        favorites = FakeFavoritesRepository(),
        telemetry = FakeTelemetry(),
        stringProvider = FakeStringProvider.ids(),
        hatchet = BluntHatchet(),
        dispatchers = SageDispatchers.allDefault(),
    )

    private fun trackOf(id: Long, trackLengthMs: Long = 60_000L): Track = Track(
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
}
