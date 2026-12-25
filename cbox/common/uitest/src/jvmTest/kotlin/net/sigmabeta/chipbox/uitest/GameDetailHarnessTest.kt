package net.sigmabeta.chipbox.uitest

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalScreenTitleReporter
import net.sigmabeta.chipbox.common.ui.chrome.api.ScreenTitleReporter
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.features.gamedetail.GameDetailRoute
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.ui.theme.api.ChipboxTheme
import net.sigmabeta.chipbox.uitest.harness.createTestAppGraph
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.testing.uitest.SageUiTest
import net.sigmabeta.sage.testing.uitest.UiTestConfig
import net.sigmabeta.sage.testing.uitest.runSageUiTest
import kotlin.test.Test

/**
 * Phase 1, step 1: prove the hard machinery on a single real screen — Metro builds the real
 * [GameDetailViewModel] (assisted, resolved through the ViewModelGraph factory) over the
 * pre-populated [MemoryRepository], rendered in SAGE's UI-test scene, and the entity data surfaces
 * in the semantics tree. The full tabs shell + Voyager `startAtScreen`/`assertNavigationEvent`
 * wrap is the next step. See arch-docs/architecture/ui-test-dsl.md.
 */
@OptIn(ExperimentalTestApi::class)
class GameDetailHarnessTest {
    @Test
    fun libraryGameRendersTitleAndContent() = runSageUiTest(
        config = UiTestConfig.fromPlatform(propertyPrefix = "chipbox.uitest"),
        create = ::GameDetailHarnessUiTest,
    ) {
        assertGameDetail()
    }
}

@OptIn(ExperimentalTestApi::class)
private class GameDetailHarnessUiTest(compose: ComposeUiTest) : SageUiTest(compose) {
    private val graph = createTestAppGraph()
    private val titleReporter = RecordingTitleReporter()

    // "Iron Quest" — a known game in the deterministic library (seed 1234).
    private val gameId = runBlocking {
        val games = graph.memoryRepository.getAllGames(withTracks = false, withArtists = false)
            .first { it is Data.Succeeded }
        @Suppress("UNCHECKED_CAST")
        (games as Data.Succeeded<List<Game>>).data.first { it.title == "Iron Quest" }.id
    }

    override val hatchet: Hatchet get() = graph.hatchet

    override val viewModelFactory = graph.metroViewModelFactory

    @Composable
    override fun Content() {
        ChipboxTheme {
            val showListItemOverlay by graph.listItemOverlayProvider.showListItemOverlayFlow.collectAsState()
            ProvideChipboxText(
                stringProvider = graph.stringProvider,
                showListItemDebugOverlay = showListItemOverlay,
            ) {
                CompositionLocalProvider(LocalScreenTitleReporter provides titleReporter) {
                    Column {
                        // The screen reports its title (no top bar here), so render it as a node the
                        // assertion can find.
                        Text(titleReporter.title.orEmpty())
                        GameDetailRoute(gameId = gameId, onEvent = {})
                    }
                }
            }
        }
    }

    fun assertGameDetail() {
        compose.waitForIdle()
        compose.onNodeWithText("Iron Quest").assertIsDisplayed()
        // On a phone the songs are below the fold.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Castle 36"))
        compose.onNodeWithText("Castle 36").assertIsDisplayed()
    }
}

/** Keeps the last title a screen reported, as the shell's top bar would show it. */
private class RecordingTitleReporter : ScreenTitleReporter {
    var title: String? by mutableStateOf(null)
        private set

    @Composable
    override fun Report(model: TitleBarModel) {
        SideEffect { title = model.title }
    }
}
