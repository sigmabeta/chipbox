package net.sigmabeta.chipbox.features.playlists.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class PlaylistsScreenshots : ScreenshotTest() {
    @Test
    fun playlistsScreen() = snapshot {
        Playlists(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistsScreenEmpty() = snapshot {
        PlaylistsEmpty(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistsScreenPicker() = snapshot {
        PlaylistsPicker(syntheticWidthClass = widthClass)
    }
}
