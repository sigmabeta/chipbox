package net.sigmabeta.chipbox.features.home.modules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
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
class UnplayedGamesHomeModuleTest {
    @Test
    fun `shows Loading while the repository is loading`() = runTest {
        val module = moduleWith(flowOf(Data.Loading))

        assertEquals(
            listOf<LCE<HomeModuleSection>>(LCE.Loading("home.unplayed_games.load")),
            collectStates(module),
        )
    }

    @Test
    fun `hidden when every game has been played`() = runTest {
        val module = moduleWith(flowOf(Data.Empty))

        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized), collectStates(module))
    }

    @Test
    fun `a Failed repository result becomes the module error with its message`() = runTest {
        val module = moduleWith(flowOf(Data.Failed("disk exploded")))

        val states = collectStates(module)

        assertEquals(1, states.size)
        val error = states.single() as LCE.Error
        assertEquals("home.unplayed_games.load", error.operationName)
        val cause = error.error
        assertTrue(cause is IllegalStateException)
        assertEquals("disk exploded", cause.message)
    }

    @Test
    fun `maps every unplayed game the repository returns into a card`() = runTest {
        val games = (1L..3L).map { gameOf(it) }
        val module = moduleWith(flowOf(Data.Succeeded(games)))

        val states = collectStates(module)
        assertEquals(1, states.size)
        val lce = states.single()
        assertTrue(lce is LCE.Content)
        assertEquals(listOf(1L, 2L, 3L), lce.data.items.map { it.dataId - ID_OFFSET })
    }

    @Test
    fun `forwards the played game ids to the repository as the exclusion set`() = runTest {
        var captured: List<Long>? = null
        val repo = object : Repository by FakeRepository(emptyMap()) {
            override fun getUnplayedGames(playedGameIds: List<Long>, limit: Int): Flow<Data<List<Game>>> {
                captured = playedGameIds
                return flowOf(Data.Succeeded(listOf(gameOf(7L))))
            }
        }
        val history = FakePlaybackHistoryRepository().apply { playedGameIds = listOf(1L, 2L) }
        val module = UnplayedGamesHomeModule(
            repository = repo,
            historyRepository = history,
            scanner = idleScanner(),
            stringProvider = FakeStringProvider.ids(),
        )

        val states = collectStates(module)

        assertEquals(1, states.size)
        assertTrue(states.single() is LCE.Content)
        assertEquals(listOf(1L, 2L), captured)
    }

    @Test
    fun `hidden while a scan is in flight`() = runTest {
        val scanner = CountingScanner(UnconfinedTestDispatcher(testScheduler))
        scanner.pushState(ScannerState.Scanning())
        val module = UnplayedGamesHomeModule(
            repository = repoWith(flowOf(Data.Succeeded(listOf(gameOf(1L))))),
            historyRepository = FakePlaybackHistoryRepository(),
            scanner = scanner,
            stringProvider = FakeStringProvider.ids(),
        )

        assertEquals(listOf<LCE<HomeModuleSection>>(LCE.Uninitialized), collectStates(module))
    }

    private fun TestScope.moduleWith(flow: Flow<Data<List<Game>>>) =
        UnplayedGamesHomeModule(
            repository = repoWith(flow),
            historyRepository = FakePlaybackHistoryRepository(),
            scanner = idleScanner(),
            stringProvider = FakeStringProvider.ids(),
        )

    private fun TestScope.collectStates(module: UnplayedGamesHomeModule): List<LCE<HomeModuleSection>> {
        val states = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(states) }
        runCurrent()
        return states
    }

    private fun repoWith(flow: Flow<Data<List<Game>>>): Repository =
        object : Repository by FakeRepository(emptyMap()) {
            override fun getUnplayedGames(playedGameIds: List<Long>, limit: Int) = flow
        }

    private fun idleScanner() = CountingScanner(UnconfinedTestDispatcher())

    private fun gameOf(id: Long) = Game(id = id, title = "g$id", photoUrl = null, artists = null, tracks = null)

    private companion object {
        const val ID_OFFSET = 9_000_000_000L
    }
}
