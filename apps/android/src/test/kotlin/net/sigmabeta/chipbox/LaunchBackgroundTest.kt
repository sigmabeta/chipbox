package net.sigmabeta.chipbox

import androidx.compose.ui.graphics.toArgb
import java.io.File
import kotlin.test.Test
import net.sigmabeta.chipbox.ui.theme.api.ChipboxDark
import net.sigmabeta.chipbox.ui.theme.api.ChipboxLight
import net.sigmabeta.sage.testing.assertLaunchBackgroundMatches

/** Pins the launch window's background to Chipbox's light and dark colour schemes. */
class LaunchBackgroundTest {
    @Test
    fun `the launch background is the theme's background`() = assertLaunchBackgroundMatches(
        resourceDirectory = File("src/main/res"),
        lightBackground = ChipboxLight.background.toArgb(),
        darkBackground = ChipboxDark.background.toArgb(),
    )
}
