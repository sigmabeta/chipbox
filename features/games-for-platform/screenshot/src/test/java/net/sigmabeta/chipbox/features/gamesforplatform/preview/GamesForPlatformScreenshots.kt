package net.sigmabeta.chipbox.features.gamesforplatform.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class GamesForPlatformScreenshots : ScreenshotTest() {
    @Test
    fun gamesForPlatformScreen() = snapshot {
        GamesForPlatform(syntheticWidthClass = widthClass)
    }

    @Test
    fun gamesForPlatformScreenLoading() = snapshot {
        GamesForPlatformLoading(syntheticWidthClass = widthClass)
    }
}
