package net.sigmabeta.chipbox.features.home.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class HomeScreenshots : ScreenshotTest() {
    @Test
    fun homeScreen() = snapshot {
        Home(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenLoading() = snapshot {
        HomeLoading(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenEmptyNoFolders() = snapshot {
        HomeEmptyNoFolders(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenEmptyFoldersPresent() = snapshot {
        HomeEmptyFoldersPresent(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenScanStatusScanning() = snapshot {
        HomeScanStatusScanning(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenScanStatusComplete() = snapshot {
        HomeScanStatusComplete(syntheticWidthClass = widthClass)
    }

    @Test
    fun homeScreenScanStatusFailed() = snapshot {
        HomeScanStatusFailed(syntheticWidthClass = widthClass)
    }
}
