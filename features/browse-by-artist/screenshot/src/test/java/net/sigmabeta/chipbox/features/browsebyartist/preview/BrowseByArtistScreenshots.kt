package net.sigmabeta.chipbox.features.browsebyartist.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class BrowseByArtistScreenshots : ScreenshotTest() {
    @Test
    fun browseByArtistScreen() = snapshot {
        BrowseByArtist(syntheticWidthClass = widthClass)
    }

    @Test
    fun browseByArtistScreenLoading() = snapshot {
        BrowseByArtistLoading(syntheticWidthClass = widthClass)
    }
}
