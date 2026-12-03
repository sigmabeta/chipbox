package net.sigmabeta.chipbox.features.playlistdetail.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class PlaylistDetailScreenshots : ScreenshotTest() {
    @Test
    fun playlistDetailScreen() = snapshot {
        PlaylistDetail(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistDetailScreenEmpty() = snapshot {
        PlaylistDetailEmpty(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistDetailScreenEditing() = snapshot {
        PlaylistDetailEditing(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistDetailScreenRenaming() = snapshot {
        PlaylistDetailRenaming(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistDetailScreenConfirmingDelete() = snapshot {
        PlaylistDetailConfirmingDelete(syntheticWidthClass = widthClass)
    }

    @Test
    fun playlistDetailScreenNotFound() = snapshot {
        PlaylistDetailNotFound(syntheticWidthClass = widthClass)
    }
}
