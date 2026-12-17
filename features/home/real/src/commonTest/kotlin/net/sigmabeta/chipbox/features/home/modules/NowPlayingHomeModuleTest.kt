package net.sigmabeta.chipbox.features.home.modules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.common.ui.components.api.NowPlayingHomeCardListModel
import net.sigmabeta.chipbox.features.home.HomeAction
import net.sigmabeta.chipbox.features.home.module.HomeModuleSection
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NowPlayingHomeModuleTest {

    @Test
    fun `hidden with no current track`() = runTest {
        val (_, emissions) = collecting(FakeDirector())
        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized), emissions)
    }

    @Test
    fun `playback ticks do not rebuild the section while the card is off screen`() = runTest {
        val director = FakeDirector()
        val (_, emissions) = collecting(director)
        director.emitMetadata(TRACK)
        director.emitPlayback(playing(positionMs = 0L))
        val before = emissions.size

        director.emitPlayback(playing(positionMs = 100L))
        director.emitPlayback(playing(positionMs = 200L))
        director.emitPlayback(playing(positionMs = 300L))

        assertEquals(before, emissions.size, "no rebuild per tick while the card is not on screen")
    }

    @Test
    fun `a play state change still updates the section while the card is off screen`() = runTest {
        val director = FakeDirector()
        val (_, emissions) = collecting(director)
        director.emitMetadata(TRACK)
        director.emitPlayback(playing(positionMs = 100L))

        director.emitPlayback(playing(positionMs = 200L).copy(state = PlayerState.PAUSED))

        assertEquals(false, emissions.last().card().isPlaying)
    }

    @Test
    fun `every tick moves the progress while the card is on screen`() = runTest {
        val director = FakeDirector()
        val (module, emissions) = collecting(director)
        director.emitMetadata(TRACK)
        director.emitPlayback(playing(positionMs = 0L))
        module.onAction(HomeAction.NowPlayingCardAppeared)

        director.emitPlayback(playing(positionMs = 100L))
        assertEquals(0.1f, emissions.last().card().progressFraction)
        director.emitPlayback(playing(positionMs = 200L))
        assertEquals(0.2f, emissions.last().card().progressFraction)
    }

    @Test
    fun `the card shows the latest progress as soon as it comes back on screen`() = runTest {
        val director = FakeDirector()
        val (module, emissions) = collecting(director)
        director.emitMetadata(TRACK)
        director.emitPlayback(playing(positionMs = 0L))
        module.onAction(HomeAction.NowPlayingCardAppeared)
        module.onAction(HomeAction.NowPlayingCardDisappeared)
        director.emitPlayback(playing(positionMs = 300L))
        director.emitPlayback(playing(positionMs = 400L))

        module.onAction(HomeAction.NowPlayingCardAppeared)

        assertEquals(0.4f, emissions.last().card().progressFraction)
    }

    @Test
    fun `ticks stop rebuilding the section once the card leaves the screen`() = runTest {
        val director = FakeDirector()
        val (module, emissions) = collecting(director)
        director.emitMetadata(TRACK)
        director.emitPlayback(playing(positionMs = 0L))
        module.onAction(HomeAction.NowPlayingCardAppeared)
        module.onAction(HomeAction.NowPlayingCardDisappeared)
        val before = emissions.size

        director.emitPlayback(playing(positionMs = 100L))
        director.emitPlayback(playing(positionMs = 200L))

        assertEquals(before, emissions.size)
    }

    private fun TestScope.collecting(
        director: FakeDirector,
    ): Pair<NowPlayingHomeModule, List<LCE<HomeModuleSection>>> {
        val module = NowPlayingHomeModule(director, FakeStringProvider.ids())
        val emissions = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(emissions) }
        return module to emissions
    }

    private fun LCE<HomeModuleSection>.card(): NowPlayingHomeCardListModel {
        assertTrue(this is LCE.Content, "expected a section, got $this")
        return data.items.single() as NowPlayingHomeCardListModel
    }

    private fun playing(positionMs: Long) = ChipboxPlaybackState(
        state = PlayerState.PLAYING,
        position = positionMs,
        generatorProducedMs = positionMs,
        playbackSpeed = 1.0f,
        skipForwardAllowed = false,
    )

    private companion object {
        val TRACK = Track(
            id = 1L,
            path = "/t1",
            source = "test",
            title = "t1",
            trackLengthMs = 1_000L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
