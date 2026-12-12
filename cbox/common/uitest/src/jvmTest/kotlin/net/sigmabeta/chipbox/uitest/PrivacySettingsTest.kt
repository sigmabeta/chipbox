package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.features.settings.Settings
import net.sigmabeta.sage.components.NameCaptionCheckboxListModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Settings → Privacy holds the one Telemetry switch. It starts on, and each tap is stored at once:
 * re-reading the consent store after a tap shows the new choice.
 */
class PrivacySettingsTest {
    @Test
    fun shareUsageDataStartsOnAndTogglesTheStoredChoice() = runChipboxUiTest {
        startAtScreen(Settings)

        assertSectionHeader("Privacy")
        assertCheckboxRow(SHARE_ROW, checked = true)
        assertTrue(storedTelemetryConsent())

        clickItem<NameCaptionCheckboxListModel>(SHARE_ROW)

        assertCheckboxRow(SHARE_ROW, checked = false)
        assertFalse(storedTelemetryConsent())

        clickItem<NameCaptionCheckboxListModel>(SHARE_ROW)

        assertCheckboxRow(SHARE_ROW, checked = true)
        assertTrue(storedTelemetryConsent())
    }

    @Test
    fun openingSettingsRecordsOneScreenView() = runChipboxUiTest {
        startAtScreen(Settings)

        assertSectionHeader("Privacy")
        assertEquals(Settings, recordedScreenViews().last())
    }

    private companion object {
        const val SHARE_ROW = "Share anonymous usage and crash data"
    }
}
