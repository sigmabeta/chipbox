package net.sigmabeta.chipbox.features.rescanstatus.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class RescanStatusScreenshots : ScreenshotTest() {
    @Test
    fun rescanStatusScreen() = snapshot {
        RescanStatus(syntheticWidthClass = widthClass)
    }

    @Test
    fun rescanStatusScreenIdle() = snapshot {
        RescanStatusIdle(syntheticWidthClass = widthClass)
    }
}
