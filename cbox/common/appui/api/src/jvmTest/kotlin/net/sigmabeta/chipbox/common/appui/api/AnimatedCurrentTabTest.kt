package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import cafe.adriel.voyager.navigator.tab.Tab
import cafe.adriel.voyager.navigator.tab.TabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import net.sigmabeta.sage.ui.composables.BASE_TAB_SWITCH_MILLIS
import net.sigmabeta.sage.ui.composables.LocalAnimationScale
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pins that a tab switch runs on SAGE's tab-switch spec, stretched by the host's animation scale. */
@OptIn(ExperimentalTestApi::class)
class AnimatedCurrentTabTest {

    @Test
    fun `a tab switch with animations off leaves the old tab at once`() = runComposeUiTest {
        switchTabsAt(scale = 0f)

        mainClock.advanceTimeBy(FRAME_MS)

        assertEquals(0, onAllNodesWithText("First").fetchSemanticsNodes().size)
        onNodeWithText("Second").assertExists()
    }

    @Test
    fun `a tab switch at the authored speed is still running part-way through`() = runComposeUiTest {
        switchTabsAt(scale = 1f)

        mainClock.advanceTimeBy(TAB_MS / 2)

        assertEquals(1, onAllNodesWithText("First").fetchSemanticsNodes().size)
        mainClock.advanceTimeBy(TAB_MS)
        assertEquals(0, onAllNodesWithText("First").fetchSemanticsNodes().size)
    }

    @Test
    fun `a slower animation scale stretches the tab switch`() = runComposeUiTest {
        switchTabsAt(scale = 4f)

        // Past the authored duration, well inside four times it.
        mainClock.advanceTimeBy(TAB_MS * 2)

        assertEquals(1, onAllNodesWithText("First").fetchSemanticsNodes().size)
        mainClock.advanceTimeBy(TAB_MS * 3)
        assertEquals(0, onAllNodesWithText("First").fetchSemanticsNodes().size)
    }

    private fun ComposeUiTest.switchTabsAt(scale: Float) {
        setContent {
            CompositionLocalProvider(LocalAnimationScale provides scale) {
                TabNavigator(FirstTab) { tabNavigator ->
                    Column(Modifier.fillMaxSize()) {
                        Text("Switch", modifier = Modifier.clickable { tabNavigator.current = SecondTab })
                        AnimatedCurrentTab(tabNavigator)
                    }
                }
            }
        }
        mainClock.autoAdvance = false
        onNodeWithText("Switch").performClick()
    }

    private object FirstTab : Tab {
        override val options: TabOptions
            @Composable get() = TabOptions(index = 0u, title = "First", icon = null as Painter?)

        @Composable
        override fun Content() = Text("First")
    }

    private object SecondTab : Tab {
        override val options: TabOptions
            @Composable get() = TabOptions(index = 1u, title = "Second", icon = null as Painter?)

        @Composable
        override fun Content() = Text("Second")
    }

    private companion object {
        const val FRAME_MS = 50L
        const val TAB_MS = BASE_TAB_SWITCH_MILLIS.toLong()
    }
}
