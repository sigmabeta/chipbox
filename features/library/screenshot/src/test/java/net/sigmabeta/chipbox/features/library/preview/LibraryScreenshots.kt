package net.sigmabeta.chipbox.features.library.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class LibraryScreenshots : ScreenshotTest() {
    @Test
    fun libraryScreen() = snapshot {
        Library(syntheticWidthClass = widthClass)
    }
}
