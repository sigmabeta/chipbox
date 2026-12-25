package net.sigmabeta.chipbox.uitest

import kotlin.test.Test

/**
 * The shell's top bar names its leading button for accessibility: the root's Menu button pushes
 * Settings, and the pushed screen's Back button is named too.
 */
class TopBarTest {
    @Test
    fun menuOpensSettingsAndPushedScreenShowsBack() = runChipboxUiTest {
        assertContentDescriptionShown("Menu")

        clickContentDescription("Menu")

        assertTitle("Settings")
        assertSectionHeader("Appearance")
        assertContentDescriptionShown("Back")
    }
}
