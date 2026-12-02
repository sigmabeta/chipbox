package net.sigmabeta.chipbox.features.gamedetail.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class GameDetailScreenshots : ScreenshotTest() {
    @Test
    fun gameDetailScreen() = snapshot {
        GameDetail(syntheticWidthClass = widthClass)
    }

    @Test
    fun gameDetailScreenLoading() = snapshot {
        GameDetailLoading(syntheticWidthClass = widthClass)
    }
}
