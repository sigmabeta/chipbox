package net.sigmabeta.chipbox.features.managelibrary.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class ManageLibraryScreenshots : ScreenshotTest() {
    @Test
    fun manageLibraryScreen() = snapshot {
        ManageLibrary(syntheticWidthClass = widthClass)
    }

    @Test
    fun manageLibraryScreenEmpty() = snapshot {
        ManageLibraryEmpty(syntheticWidthClass = widthClass)
    }
}
