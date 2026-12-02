package net.sigmabeta.chipbox.features.tracksforartist.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class TracksForArtistScreenshots : ScreenshotTest() {
    @Test
    fun tracksForArtistScreen() = snapshot {
        TracksForArtist(syntheticWidthClass = widthClass)
    }

    @Test
    fun tracksForArtistScreenLoading() = snapshot {
        TracksForArtistLoading(syntheticWidthClass = widthClass)
    }
}
