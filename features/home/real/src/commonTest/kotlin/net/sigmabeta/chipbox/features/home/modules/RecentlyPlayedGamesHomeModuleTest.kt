package net.sigmabeta.chipbox.features.home.modules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.history.PlaybackHistoryRepository
import net.sigmabeta.chipbox.history.RecentPlay
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.home.HomeModuleSection
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RecentlyPlayedGamesHomeModuleTest {
    @Test
    fun `empty history gives exactly Uninitialized`() = runTest {
        val states = collectStates(module())

        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized), states)
    }

    @Test
    fun `a scan going from Scanning to Complete with empty history never emits Loading`() = runTest {
        val scanner = CountingScanner(UnconfinedTestDispatcher(testScheduler))
        scanner.pushState(ScannerState.Scanning())
        val module = module(scanner = scanner)
        val states = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(states) }
        runCurrent()

        scanner.pushState(ScannerState.Complete(timeInSeconds = 1, gamesFound = 0, tracksFound = 0, tracksFailed = 0))
        runCurrent()

        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized, LCE.Uninitialized), states)
        assertTrue(states.none { it is LCE.Loading })
    }

    @Test
    fun `a history flow that throws gives the module error`() = runTest {
        val failure = IllegalStateException("boom")
        val history = object : PlaybackHistoryRepository by FakePlaybackHistoryRepository() {
            override fun recentlyPlayed(limit: Int): Flow<List<RecentPlay>> = flow { throw failure }
        }

        val states = collectStates(module(history))

        assertEquals(1, states.size)
        val error = states.single() as LCE.Error
        assertEquals("home.recently_played_games.load", error.operationName)
        val cause = error.error
        assertTrue(cause is IllegalStateException)
        assertEquals(failure.message, cause.message)
    }

    private fun module(
        history: PlaybackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner: CountingScanner = idleScanner(),
    ) = RecentlyPlayedGamesHomeModule(
        repository = FakeRepository(emptyMap()),
        historyRepository = history,
        scanner = scanner,
        stringProvider = FakeStringProvider.ids(),
    )

    private fun TestScope.collectStates(module: RecentlyPlayedGamesHomeModule): List<LCE<HomeModuleSection>> {
        val states = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(states) }
        runCurrent()
        return states
    }

    private fun idleScanner() = CountingScanner(UnconfinedTestDispatcher())
}
