package net.sigmabeta.chipbox.features.settings.preview

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import net.sigmabeta.chipbox.features.settings.SettingsState
import net.sigmabeta.chipbox.features.settings.chipboxSettingsContribution
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.ui.previews.SettingsScreenPreview
import net.sigmabeta.chipbox.ui.previews.previewWidthClass
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.testing.screenshot.DevicePreviews
import net.sigmabeta.sage.ui.settings.SageSettingsState

/** Settings as a phone or desktop shows it, with Telemetry on (the default). */
@DevicePreviews
@Composable
internal fun Settings(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    SettingsScreenPreview(
        screenState = settingsState(telemetryEnabled = true),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

/** The same screen after the user switched Telemetry off in Privacy. */
@DevicePreviews
@Composable
internal fun SettingsTelemetryOff(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    SettingsScreenPreview(
        screenState = settingsState(telemetryEnabled = false),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

/**
 * The browser's Settings, which has no library administration or debug section, so the Privacy
 * section sits within the first screenful on a phone. Telemetry on and off.
 */
@DevicePreviews
@Composable
internal fun SettingsBrowser(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
    telemetryEnabled: Boolean = true,
) {
    SettingsScreenPreview(
        screenState = settingsState(telemetryEnabled = telemetryEnabled, browser = true),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

// Fixed identity, so the About rows render the same on every run.
private fun settingsState(telemetryEnabled: Boolean, browser: Boolean = false): SageSettingsState<SettingsState> {
    val appInfo = AppInfo(
        isDebug = false,
        versionName = "1.0.0.0",
        versionCode = 1_000_000,
        buildTimeMs = null,
        buildBranch = "main",
    )
    return SageSettingsState(
        appState = SettingsState(
            canManageLibrary = !browser,
            showDebugSection = !browser,
            appBranch = appInfo.buildBranch,
            versionCode = appInfo.versionCode,
        ),
        contributionOf = ::chipboxSettingsContribution,
        appInfo = appInfo,
        developerVisible = false,
        telemetryCaptionId = ChipboxStringId.SETTINGS_CAPTION_SHARE_TELEMETRY,
        telemetryEnabled = telemetryEnabled,
    )
}
