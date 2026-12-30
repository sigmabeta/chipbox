package net.sigmabeta.chipbox.features.home.modules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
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
class RecentlyAddedGamesHomeModuleTest {
    @Test
    fun `shows Loading while the repository is loading`() = runTest {
        val module = moduleWith(flowOf(Data.Loading))

        assertEquals(
            listOf<LCE<HomeModuleSection>>(LCE.Loading("home.recently_added_games.load")),
            collectStates(module),
        )
    }

    @Test
    fun `starts Loading then hides when nothing falls inside the window`() = runTest {
        val module = moduleWith(flowOf(Data.Empty))

        assertEquals(
            listOf<LCE<HomeModuleSection>>(
                LCE.Loading("home.recently_added_games.load"),
                LCE.Uninitialized,
            ),
            collectStates(module),
        )
    }

    @Test
    fun `surfaces a single recently-added game without hiding it`() = runTest {
        val module = moduleWith(flowOf(Data.Succeeded(listOf(gameOf(1L)))))

        val states = collectStates(module)
        assertEquals(2, states.size)
        assertEquals(LCE.Loading("home.recently_added_games.load"), states.first())
        val lce = states.last()
        assertTrue(lce is LCE.Content)
        assertEquals(listOf(1L + ID_OFFSET), lce.data.items.map { it.dataId })
    }

    @Test
    fun `maps every game the repository returns into a card`() = runTest {
        val games = (1L..5L).map { gameOf(it) }
        val module = moduleWith(flowOf(Data.Succeeded(games)))

        val states = collectStates(module)
        assertEquals(2, states.size)
        assertEquals(LCE.Loading("home.recently_added_games.load"), states.first())
        val lce = states.last()
        assertTrue(lce is LCE.Content)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), lce.data.items.map { it.dataId - ID_OFFSET })
    }

    @Test
    fun `a stray failure becomes Loading then this module's error`() = runTest {
        val failure = IllegalStateException("boom")
        val module = moduleWith(flow { throw failure })

        assertEquals(
            listOf<LCE<HomeModuleSection>>(
                LCE.Loading("home.recently_added_games.load"),
                LCE.Error("home.recently_added_games.load", failure),
            ),
            collectStates(module),
        )
    }

    @Test
    fun `hidden while a scan is in flight`() = runTest {
        val scanner = CountingScanner(UnconfinedTestDispatcher(testScheduler))
        scanner.pushState(ScannerState.Scanning())
        val module = RecentlyAddedGamesHomeModule(
            repoWith(flowOf(Data.Succeeded(listOf(gameOf(1L))))),
            scanner,
            FakeStringProvider.ids(),
        )

        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized), collectStates(module))
    }

    private fun TestScope.moduleWith(flow: Flow<Data<List<Game>>>) =
        RecentlyAddedGamesHomeModule(
            repoWith(flow),
            CountingScanner(UnconfinedTestDispatcher(testScheduler)),
            FakeStringProvider.ids(),
        )

    private fun TestScope.collectStates(module: RecentlyAddedGamesHomeModule): List<LCE<HomeModuleSection>> {
        val states = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(states) }
        runCurrent()
        return states
    }

    private fun repoWith(flow: Flow<Data<List<Game>>>): Repository =
        object : Repository by FakeRepository(emptyMap()) {
            override fun getRecentlyAddedGames(limit: Int, withinMs: Long) = flow
        }

    private fun gameOf(id: Long) = Game(id = id, title = "g$id", photoUrl = null, artists = null, tracks = null)

    private companion object {
        const val ID_OFFSET = 8_000_000_000L
    }
}
