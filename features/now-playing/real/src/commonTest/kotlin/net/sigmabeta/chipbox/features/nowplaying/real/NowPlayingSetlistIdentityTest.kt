package net.sigmabeta.chipbox.features.nowplaying.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.SetlistEntry
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.telemetry.fake.FakeChipboxTelemetry
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The setlist rows' lazy-list keys must stay stable across a shuffle. The director re-mints every
 * slot id when shuffle is toggled, so keying rows directly by the director's slot id tears the
 * whole list down and re-adds it; the reorderable list's item animation then fades the old rows
 * out underneath the new ones (visible overlap, since rows have no background).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingSetlistIdentityTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = UnconfinedTestDispatcher(scheduler)

    @BeforeTest fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `shuffle re-mint keeps each track's setlist row id`() = runTest(dispatcher) {
        val director = ReorderingDirector()
        val vm = newViewModel(director)

        director.emitEntries(
            listOf(
                SetlistEntry(slotId = 10L, trackId = 1L, active = true),
                SetlistEntry(slotId = 11L, trackId = 2L, active = false),
                SetlistEntry(slotId = 12L, trackId = 3L, active = false),
            ),
        )
        val before = vm.state.first { it.setlistSlots.size == 3 }
            .setlistSlots.associate { it.track.id to it.slotId }

        // Shuffle re-resolves the queue: new slot ids, reordered, with the same tracks.
        director.emitEntries(
            listOf(
                SetlistEntry(slotId = 20L, trackId = 3L, active = false),
                SetlistEntry(slotId = 21L, trackId = 1L, active = true),
                SetlistEntry(slotId = 22L, trackId = 2L, active = false),
            ),
        )
        val afterState = vm.state.first { it.setlistSlots.size == 3 && it.setlistSlots.first().track.id == 3L }
        val after = afterState.setlistSlots.associate { it.track.id to it.slotId }

        assertEquals(before, after)

        val renderedIds = afterState.toContent(FakeStringProvider.ids()).setlist.map { it.dataId }.toSet()
        assertEquals(before.values.toSet(), renderedIds)
    }

    @Test
    fun `setlist actions resolve positions after a shuffle re-mint`() = runTest(dispatcher) {
        val director = ReorderingDirector()
        val vm = newViewModel(director)

        director.emitEntries(
            listOf(
                SetlistEntry(slotId = 10L, trackId = 1L, active = true),
                SetlistEntry(slotId = 11L, trackId = 2L, active = false),
                SetlistEntry(slotId = 12L, trackId = 3L, active = false),
            ),
        )
        vm.state.first { it.setlistSlots.size == 3 }

        director.emitEntries(
            listOf(
                SetlistEntry(slotId = 20L, trackId = 3L, active = false),
                SetlistEntry(slotId = 21L, trackId = 1L, active = true),
                SetlistEntry(slotId = 22L, trackId = 2L, active = false),
            ),
        )
        val after = vm.state.first { it.setlistSlots.size == 3 && it.setlistSlots.first().track.id == 3L }

        vm.sendAction(NowPlayingAction.SetlistTrackClicked(after.setlistSlots.first { it.track.id == 3L }.slotId))
        vm.sendAction(NowPlayingAction.SetlistTrackRemoved(after.setlistSlots.first { it.track.id == 2L }.slotId))

        assertEquals(listOf(0), director.playPositionCalls)
        assertEquals(listOf(2), director.removeTrackCalls)
    }

    private fun newViewModel(director: ReorderingDirector): NowPlayingViewModel {
        val tracks = (1L..3L).associateWith { id ->
            Track(
                id = id,
                path = "/library/$id.psf",
                source = "test",
                title = "Track $id",
                trackLengthMs = 60_000L,
                trackNumber = 0,
                fadeLengthMs = 0L,
                game = null,
                artists = null,
                platform = Platform.OTHER,
            )
        }
        return NowPlayingViewModel(
            director = director,
            repository = FakeRepository(tracks),
            favorites = FakeFavoritesRepository(),
            telemetry = FakeChipboxTelemetry(),
            stringProvider = FakeStringProvider.ids(),
            hatchet = BluntHatchet(),
            dispatchers = SageDispatchers.allDefault(),
        )
    }

    /** [FakeDirector] with a setlist sink that can emit arbitrary (re-minted) slot ids. */
    private class ReorderingDirector : FakeDirector() {
        private val entries = MutableSharedFlow<List<SetlistEntry>>(
            replay = 1,
            extraBufferCapacity = 0,
            onBufferOverflow = BufferOverflow.SUSPEND,
        ).apply { tryEmit(emptyList()) }

        override fun setlistState(): SharedFlow<List<SetlistEntry>> = entries

        suspend fun emitEntries(entries: List<SetlistEntry>) = this.entries.emit(entries)
    }
}
