package net.sigmabeta.chipbox.features.nowplaying.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class NowPlayingScreenshots : ScreenshotTest() {
    @Test
    fun nowPlayingPlaying() = snapshot {
        NowPlayingPlaying(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingPaused() = snapshot {
        NowPlayingPaused(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingBuffering() = snapshot {
        NowPlayingBuffering(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingError() = snapshot {
        NowPlayingError(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingLinks() = snapshot {
        NowPlayingLinks(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingTagDetail() = snapshot {
        NowPlayingTagDetail(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingArtists() = snapshot {
        NowPlayingArtists(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingControls() = snapshot {
        NowPlayingControls(syntheticWidthClass = widthClass)
    }

    @Test
    fun nowPlayingControlsFavorited() = snapshot {
        NowPlayingControlsFavorited(syntheticWidthClass = widthClass)
    }
}
