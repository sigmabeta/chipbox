package net.sigmabeta.chipbox.features.artistdetail.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class ArtistDetailScreenshots : ScreenshotTest() {
    @Test
    fun artistDetailScreen() = snapshot {
        ArtistDetail(syntheticWidthClass = widthClass)
    }

    @Test
    fun artistDetailScreenLoading() = snapshot {
        ArtistDetailLoading(syntheticWidthClass = widthClass)
    }
}
