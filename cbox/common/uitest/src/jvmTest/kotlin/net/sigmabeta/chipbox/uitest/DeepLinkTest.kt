package net.sigmabeta.chipbox.uitest

import kotlin.test.Test

/**
 * Native launch links (`chipbox://`) given before the shell opens: a tab link selects that tab, a
 * detail link opens the screen with Back returning to the tab root, and a link to an unlinkable
 * screen leaves Home showing.
 */
class DeepLinkTest {

    @Test
    fun tabLinkOpensThatTab() = runChipboxUiTest(deepLink = "chipbox://library") {
        assertTabSelected("Library")
        assertIconNameItemDisplayed("Browse by Game")
        assertIconNameItemDisplayed("Browse by Artist")
    }

    // 53 is "Iron Quest" in the deterministic seed-1234 library the harness populates.
    @Test
    fun detailLinkOpensTheScreenAndBackReturnsHome() = runChipboxUiTest(deepLink = "chipbox://game/53") {
        waitForContent("Iron Quest")
        assertTitle("Iron Quest")

        clickContentDescription("Back")

        assertTitle("Chipbox")
        assertSectionHeader("Game of the day")
    }

    @Test
    fun unlinkableLinkLeavesHomeShown() = runChipboxUiTest(deepLink = "chipbox://manage-library") {
        assertTitle("Chipbox")
        assertSectionHeader("Game of the day")
    }
}
