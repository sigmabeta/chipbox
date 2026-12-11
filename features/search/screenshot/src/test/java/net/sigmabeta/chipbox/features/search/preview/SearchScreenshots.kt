package net.sigmabeta.chipbox.features.search.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class SearchScreenshots : ScreenshotTest() {
    @Test
    fun searchResults() = snapshot {
        Search(syntheticWidthClass = widthClass)
    }

    @Test
    fun searchHistory() = snapshot {
        SearchHistoryAndPrompt(syntheticWidthClass = widthClass)
    }
}
