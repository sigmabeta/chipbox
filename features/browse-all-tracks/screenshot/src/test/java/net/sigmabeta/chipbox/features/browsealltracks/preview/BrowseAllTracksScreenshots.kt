package net.sigmabeta.chipbox.features.browsealltracks.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class BrowseAllTracksScreenshots : ScreenshotTest() {
    @Test
    fun browseAllTracksScreen() = snapshot {
        BrowseAllTracks(syntheticWidthClass = widthClass)
    }

    @Test
    fun browseAllTracksScreenLoading() = snapshot {
        BrowseAllTracksLoading(syntheticWidthClass = widthClass)
    }
}
