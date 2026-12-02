package net.sigmabeta.chipbox.features.favorites.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class FavoritesScreenshots : ScreenshotTest() {
    @Test
    fun favoritesScreen() = snapshot {
        Favorites(syntheticWidthClass = widthClass)
    }

    @Test
    fun favoritesScreenLoading() = snapshot {
        FavoritesLoading(syntheticWidthClass = widthClass)
    }

    @Test
    fun favoritesScreenEmpty() = snapshot {
        FavoritesEmpty(syntheticWidthClass = widthClass)
    }
}
