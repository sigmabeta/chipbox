package net.sigmabeta.chipbox.features.browsebygame.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class BrowseByGameScreenshots : ScreenshotTest() {
    @Test
    fun browseByGameScreen() = snapshot {
        BrowseByGame(syntheticWidthClass = widthClass)
    }

    @Test
    fun browseByGameScreenLoading() = snapshot {
        BrowseByGameLoading(syntheticWidthClass = widthClass)
    }
}
