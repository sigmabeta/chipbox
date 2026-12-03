package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.LocalChipboxStringProvider
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.ui.composables.rememberTopBarScroll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Pins the shell's top bar: its buttons are named for accessibility, and its title is centred. */
@OptIn(ExperimentalTestApi::class)
class ChipboxTopBarTest {

    @Test
    fun `the menu button is named and opens the menu`() = runComposeUiTest {
        var menus = 0
        setBar(shouldShowBack = false, onMenu = { menus++ })

        onNodeWithContentDescription(ChipboxStringId.ACCY_CDESC_TOPBAR_MENU.name).performClick()

        assertEquals(1, menus)
    }

    @Test
    fun `the back button is named and goes back`() = runComposeUiTest {
        var backs = 0
        setBar(shouldShowBack = true, onBack = { backs++ })

        onNodeWithContentDescription(ChipboxStringId.ACCY_CDESC_TOPBAR_BACK.name).performClick()

        assertEquals(1, backs)
    }

    @Test
    fun `the title is centred in the bar`() = runComposeUiTest {
        setBar(shouldShowBack = true)

        onNodeWithText(TITLE).assertIsDisplayed()
        val title = onNodeWithText(TITLE).getBoundsInRoot()
        val titleCentre = (title.left + title.right) / 2
        assertTrue(
            kotlin.math.abs((titleCentre - BAR_WIDTH / 2).value) < CENTRE_TOLERANCE_DP,
            "title centre $titleCentre should be at ${BAR_WIDTH / 2}",
        )
    }

    private fun androidx.compose.ui.test.ComposeUiTest.setBar(
        shouldShowBack: Boolean,
        onBack: () -> Unit = {},
        onMenu: () -> Unit = {},
    ) = setContent {
        CompositionLocalProvider(LocalChipboxStringProvider provides FakeStringProvider.ids()) {
            Box(Modifier.width(BAR_WIDTH)) {
                ChipboxTopBar(
                    title = TITLE,
                    shouldShowBack = shouldShowBack,
                    visible = true,
                    scroll = rememberTopBarScroll(),
                    onBack = onBack,
                    onMenu = onMenu,
                )
            }
        }
    }

    private companion object {
        const val TITLE = "Library"
        const val CENTRE_TOLERANCE_DP = 1f
        val BAR_WIDTH = 400.dp
    }
}
