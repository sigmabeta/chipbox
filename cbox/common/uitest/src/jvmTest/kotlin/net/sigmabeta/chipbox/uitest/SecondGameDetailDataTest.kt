package net.sigmabeta.chipbox.uitest

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performSemanticsAction
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.sage.components.WideItemListModel
import kotlin.test.Test

/**
 * A second GameDetail reached by in-app clicks from a first shows its own data, and going Back
 * through the stack restores the first screen's data. Both games share Jake Shimomura in the
 * deterministic seed-1234 library (Silent Saga → Jake Shimomura → Iron Quest).
 */
class SecondGameDetailDataTest {
    @Test
    fun secondGameDetailLoadsItsOwnDataAndBackRestoresTheFirst() = runChipboxUiTest {
        startAtScreen(GameDetail(gameId("Silent Saga")))
        assertTitle("Silent Saga")
        scrollToText("Cave 1")
        assertDisplayed("Cave 1")

        revealItem<WideItemListModel>("Jake Shimomura")
        // The Artists header is visible before the push and absent from ArtistDetail; waiting for
        // it to go ensures the game screen's exit transition (and its Jake rows) has finished.
        assertSectionHeader("Artists")
        clickWideItem("Jake Shimomura")
        waitForContentGone("Artists")
        waitForContent("Jake Shimomura")
        assertTitle("Jake Shimomura")

        revealItem<WideItemListModel>("Iron Quest")
        // Likewise Games is unique to ArtistDetail, so its exit proves the artist screen is gone
        // before we wait for Iron Quest's title (also a row on the leaving artist screen).
        assertSectionHeader("Games")
        clickWideItem("Iron Quest")
        waitForContentGone("Games")
        waitForContent("Iron Quest")
        assertTitle("Iron Quest")
        // World 38 belongs to Iron Quest and is not a Jake track, so it checks this game's own data
        // without matching anything on ArtistDetail.
        scrollToText("World 38")
        assertDisplayed("World 38")
        // Artists is unique to GameDetail, so its exit proves the game screen is gone after Back.
        assertSectionHeader("Artists")
        pressBack()
        waitForContentGone("Artists")
        waitForContent("Jake Shimomura")
        assertTitle("Jake Shimomura")
        assertSectionHeader("Games")
        pressBack()
        waitForContentGone("Games")
        waitForContent("Silent Saga")
        assertTitle("Silent Saga")
        scrollToText("Cave 1")
        assertDisplayed("Cave 1")
    }
}

/**
 * Presses the top bar's Back arrow through its click action, as a user invoking accessibility does,
 * rather than with a touch: on a phone the bar collapses while the content scrolls (these assertions
 * scroll to rows), which clips its buttons to nothing and makes a touch miss.
 */
private fun ChipboxUiTest.pressBack() {
    composeTest.onNode(hasContentDescription("Back") and hasClickAction())
        .performSemanticsAction(SemanticsActions.OnClick)
    // A semantics action pumps no frames, so move the clock on for the navigation to settle.
    composeTest.mainClock.advanceTimeBy(CLICK_SETTLE_MS)
    composeTest.waitForIdle()
}

private const val CLICK_SETTLE_MS = 2_000L
