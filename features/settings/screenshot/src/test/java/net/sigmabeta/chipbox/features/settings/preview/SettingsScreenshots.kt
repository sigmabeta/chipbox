package net.sigmabeta.chipbox.features.settings.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class SettingsScreenshots : ScreenshotTest() {
    @Test
    fun settingsScreen() = snapshot {
        Settings(syntheticWidthClass = widthClass)
    }

    @Test
    fun settingsScreenTelemetryOff() = snapshot {
        SettingsTelemetryOff(syntheticWidthClass = widthClass)
    }

    @Test
    fun settingsScreenBrowserTelemetryOn() = snapshot {
        SettingsBrowser(syntheticWidthClass = widthClass, telemetryEnabled = true)
    }

    @Test
    fun settingsScreenBrowserTelemetryOff() = snapshot {
        SettingsBrowser(syntheticWidthClass = widthClass, telemetryEnabled = false)
    }
}
