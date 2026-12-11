package net.sigmabeta.chipbox.features.browsebyplatform.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class BrowseByPlatformScreenshots : ScreenshotTest() {
    @Test
    fun browseByPlatformScreen() = snapshot {
        BrowseByPlatform(syntheticWidthClass = widthClass)
    }

    @Test
    fun browseByPlatformScreenLoading() = snapshot {
        BrowseByPlatformLoading(syntheticWidthClass = widthClass)
    }
}
