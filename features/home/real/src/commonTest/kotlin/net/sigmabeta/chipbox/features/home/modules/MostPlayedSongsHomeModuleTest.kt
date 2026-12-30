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
import net.sigmabeta.chipbox.history.PlayCount
import net.sigmabeta.chipbox.history.PlaybackHistoryRepository
import net.sigmabeta.chipbox.history.fake.FakePlaybackHistoryRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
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
class MostPlayedSongsHomeModuleTest {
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
    fun `enough history with the repository loading first gives exactly Loading then Content`() = runTest {
        val history = FakePlaybackHistoryRepository().apply {
            mostPlayedSongs = (1L..3L).map { PlayCount(id = it, playCount = 3, lastPlayedMs = 0L) }
        }
        val tracks = (1L..3L).map(::trackOf)
        val repository = object : Repository by FakeRepository(emptyMap()) {
            override fun getTracksByIds(
                ids: List<Long>,
                withGame: Boolean,
                withArtists: Boolean,
            ): Flow<Data<List<Track>>> = flow {
                emit(Data.Loading)
                emit(Data.Succeeded(tracks.filter { it.id in ids }))
            }
        }
        val module = MostPlayedSongsHomeModule(
            repository = repository,
            historyRepository = history,
            scanner = idleScanner(),
            stringProvider = FakeStringProvider.ids(),
        )

        val states = collectStates(module)

        assertEquals(2, states.size)
        assertEquals(LCE.Loading("home.most_played_songs.load"), states.first())
        val content = states.last()
        assertTrue(content is LCE.Content)
        assertEquals(tracks.map { it.id + ID_OFFSET }, content.data.items.map { it.dataId })
    }

    @Test
    fun `a history flow that throws gives the module error`() = runTest {
        val failure = IllegalStateException("boom")
        val history = object : PlaybackHistoryRepository by FakePlaybackHistoryRepository() {
            override fun mostPlayedSongs(limit: Int): Flow<List<PlayCount>> = flow { throw failure }
        }

        val states = collectStates(module(history))

        assertEquals(1, states.size)
        val error = states.single() as LCE.Error
        assertEquals("home.most_played_songs.load", error.operationName)
        val cause = error.error
        assertTrue(cause is IllegalStateException)
        assertEquals(failure.message, cause.message)
    }

    private fun module(
        history: PlaybackHistoryRepository = FakePlaybackHistoryRepository(),
        scanner: CountingScanner = idleScanner(),
    ) = MostPlayedSongsHomeModule(
        repository = FakeRepository(emptyMap()),
        historyRepository = history,
        scanner = scanner,
        stringProvider = FakeStringProvider.ids(),
    )

    private fun TestScope.collectStates(module: MostPlayedSongsHomeModule): List<LCE<HomeModuleSection>> {
        val states = mutableListOf<LCE<HomeModuleSection>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { module.state().toList(states) }
        runCurrent()
        return states
    }

    private fun idleScanner() = CountingScanner(UnconfinedTestDispatcher())

    private fun trackOf(id: Long) = Track(
        id = id,
        path = "/p$id",
        source = "test",
        title = "t$id",
        trackLengthMs = 1_000L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private companion object {
        const val ID_OFFSET = 5_000_000_000L
    }
}
