package net.sigmabeta.chipbox.features.settings.preview

import app.cash.paparazzi.DeviceConfig
import com.android.resources.ScreenOrientation
import net.sigmabeta.sage.testing.screenshot.ScreenshotDevices
import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test
import org.junit.runners.Parameterized

/**
 * Settings is one long list, and a device-sized render stops near the Library actions, so the
 * Privacy toggle and About would never be in a golden. These tests run on the standard matrix's
 * twelve devices (same widths, densities and themes, so the same width classes) made
 * [FULL_LIST_HEIGHT_DP] tall and portrait, which fits the whole list on each.
 */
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

    companion object {
        /** Tall enough for every row of the desktop/Android Settings list, About included. */
        private const val FULL_LIST_HEIGHT_DP = 1400
        private const val BASELINE_DPI = 160

        /**
         * [ScreenshotDevices.matrix], each device [FULL_LIST_HEIGHT_DP] tall. The label carries the
         * real pixel height and a `(Full List)` tag, so these goldens never share a name with a
         * device-sized one.
         */
        @JvmStatic
        @Parameterized.Parameters(name = ScreenshotDevices.SUFFIX_TESTNAME)
        fun devices(): Iterable<Array<Any>> = ScreenshotDevices.matrix.map { row ->
            val config = row[0] as DeviceConfig
            val heightPx = FULL_LIST_HEIGHT_DP * config.density.dpiValue / BASELINE_DPI
            // The tablets are landscape configs, which layoutlib renders longer side across; the tall
            // copy is portrait so its width stays the device's, and with it the width class.
            val tall = config.copy(screenHeight = heightPx, orientation = ScreenOrientation.PORTRAIT)
            arrayOf(tall, "${row[1]} (Full List)", row[2], heightPx.toString())
        }
    }
}
