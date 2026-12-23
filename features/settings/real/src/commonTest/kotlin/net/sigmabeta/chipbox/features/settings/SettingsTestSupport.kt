package net.sigmabeta.chipbox.features.settings

import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.ui.settings.SageSettingsState

internal val testAppInfo = AppInfo(
    isDebug = false,
    versionName = "test",
    versionCode = 1,
    buildTimeMs = null,
    buildBranch = "test",
)

/** A shared settings state over Chipbox's contribution, for pure state/contribution tests. */
internal fun testSettingsState(
    appState: SettingsState = SettingsState(),
    themeMode: ThemeMode = ThemeMode.DEFAULT,
    listItemOverlay: Boolean? = null,
    developerVisible: Boolean? = false,
    buildDateTaps: Int = 0,
    expandedDropdownId: String? = null,
    appInfo: AppInfo? = testAppInfo,
): SageSettingsState<SettingsState> = SageSettingsState(
    appState = appState,
    contributionOf = ::chipboxSettingsContribution,
    themeMode = themeMode,
    listItemOverlay = listItemOverlay,
    developerVisible = developerVisible,
    buildDateTaps = buildDateTaps,
    expandedDropdownId = expandedDropdownId,
    appInfo = appInfo,
    telemetryCaptionId = ChipboxStringId.SETTINGS_CAPTION_SHARE_TELEMETRY,
    telemetryEnabled = true,
)
