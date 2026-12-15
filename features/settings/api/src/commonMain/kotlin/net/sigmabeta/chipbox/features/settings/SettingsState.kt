package net.sigmabeta.chipbox.features.settings

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.components.DropdownSettingListModel
import net.sigmabeta.sage.components.EditTextListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingItemListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.NameCaptionCheckboxListModel
import net.sigmabeta.sage.components.NameCaptionListModel
import net.sigmabeta.sage.components.SectionHeaderListModel
import net.sigmabeta.sage.components.SingleTextListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.ui.StringProvider

data class SettingsState(
    val brandFont: String? = null,
    val plainFont: String? = null,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val rescanStatus: LCE<Unit> = LCE.Uninitialized,
    val clearLibraryStatus: LCE<Unit> = LCE.Uninitialized,
    val clearPlaybackHistoryStatus: LCE<Unit> = LCE.Uninitialized,
    // Host-policy switches, seeded from AppCapabilities. Defaults are the full desktop/Android
    // surface; the browser binds them off because the server owns the library.
    val canManageLibrary: Boolean = true,
    val showDebugSection: Boolean = true,
    val showErrorLog: Boolean = true,
    val appInfo: AppInfo? = null,
    val formattedBuildDate: String? = null,
    val debugClickCount: Int = 0,
    val shouldShowDebug: Boolean? = null,
    val hasLibraryFolders: Boolean = false,
    val resamplerMode: ResamplerMode = ResamplerMode.DEFAULT,
    val shuffleSkipsShortTracks: Boolean = true,
    val normalizeVolume: Boolean = true,
    val muffleGlitchesOnStart: Boolean = true,
    // Settings → Privacy: whether the app sends Telemetry. On by default, like the stored setting.
    val telemetryEnabled: Boolean = true,
    val repositorySource: RepositorySource = RepositorySource.DEFAULT,
    val generatorSource: GeneratorSource = GeneratorSource.DEFAULT,
    val speakerSource: SpeakerSource = SpeakerSource.DEFAULT,
    val imageLoaderSource: ImageLoaderSource = ImageLoaderSource.DEFAULT,
    val favoritesSource: FavoritesSource = FavoritesSource.DEFAULT,
    val historySource: HistorySource = HistorySource.DEFAULT,
    val playlistsSource: PlaylistsSource = PlaylistsSource.DEFAULT,
    // settingId of the single currently-expanded dropdown, or null if all are collapsed.
    val expandedDropdownId: String? = null,
    // Debug-only: while true, the "Import library snapshot" row is replaced in place by an inline
    // path field. Submitting it imports; cancelling closes it.
    val snapshotImportVisible: Boolean = false,
) : ListState() {
    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.SETTINGS_SCREEN_TITLE),
        shouldShowBack = true,
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> = appearanceSection(stringProvider) +
            audioSection(stringProvider) +
            librarySection(stringProvider) +
            privacySection(stringProvider) +
            aboutSection(stringProvider) +
            diagnosticsSection(stringProvider) +
            debugSection(stringProvider)

    private fun audioSection(stringProvider: StringProvider): List<ListModel> = listOf(
        sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_AUDIO),
        resamplerDropdown(stringProvider),
        normalizeVolumeRow(stringProvider),
        muffleGlitchesRow(stringProvider),
        shuffleSkipShortRow(stringProvider),
    )

    // Captioned checkbox row: the caption explains what the toggle does, the checkbox shows its
    // on/off state. Tapping anywhere on the row flips the persisted flag.
    private fun shuffleSkipShortRow(stringProvider: StringProvider): ListModel = NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_SHUFFLE_SKIP_SHORT.name,
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_SHUFFLE_SKIP_SHORT),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_SHUFFLE_SKIP_SHORT),
        checked = shuffleSkipsShortTracks,
        clickAction = SettingsAction.ShuffleSkipsShortTracksToggled,
    )

    private fun normalizeVolumeRow(stringProvider: StringProvider): ListModel = NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_NORMALIZE_VOLUME.name,
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_NORMALIZE_VOLUME),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_NORMALIZE_VOLUME),
        checked = normalizeVolume,
        clickAction = SettingsAction.NormalizeVolumeToggled,
    )

    private fun muffleGlitchesRow(stringProvider: StringProvider): ListModel = NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_MUFFLE_GLITCHES.name,
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_MUFFLE_GLITCHES),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_MUFFLE_GLITCHES),
        checked = muffleGlitchesOnStart,
        clickAction = SettingsAction.MuffleGlitchesToggled,
    )

    // OS / Linear / Cubic. Option order mirrors `ResamplerMode.entries`, so the picked index maps
    // straight back to a `ResamplerMode`. Routed through the action sink and persisted by the VM.
    // OS / Linear / Cubic, in `ResamplerMode.entries` order. Routed through the action sink and
    // persisted by the VM.
    private fun resamplerDropdown(stringProvider: StringProvider): ListModel = enumDropdown(
        labelId = ChipboxStringId.SETTINGS_LABEL_RESAMPLER,
        stringProvider = stringProvider,
        selected = resamplerMode,
        label = { stringProvider.getString(it.labelId()) },
        onSelected = { SettingsAction.ResamplerModeSelected(it) },
    )

    // Shared by the enum-backed rows: the row's id is its label's name, and whether it is open is
    // read from [expandedDropdownId].
    private inline fun <reified E : Enum<E>> enumDropdown(
        labelId: ChipboxStringId,
        stringProvider: StringProvider,
        selected: E,
        noinline label: (E) -> String,
        noinline onSelected: (E) -> SettingsAction,
    ): ListModel {
        val settingId = labelId.name
        return DropdownSettingListModel.ofEnum(
            settingId = settingId,
            name = stringProvider.getString(labelId),
            selected = selected,
            label = label,
            onSelected = onSelected,
            expanded = expandedDropdownId == settingId,
            onExpandClicked = SettingsAction.DropdownExpandClicked(settingId),
        )
    }

    private fun ResamplerMode.labelId(): ChipboxStringId = when (this) {
        ResamplerMode.OS -> ChipboxStringId.SETTINGS_RESAMPLER_OS
        ResamplerMode.LINEAR -> ChipboxStringId.SETTINGS_RESAMPLER_LINEAR
        ResamplerMode.CUBIC -> ChipboxStringId.SETTINGS_RESAMPLER_CUBIC
    }

    private fun appearanceSection(stringProvider: StringProvider): List<ListModel> = listOf(
        sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_APPEARANCE),
        themeDropdown(stringProvider),
        fontDropdown(
            stringProvider,
            ChipboxStringId.SETTINGS_LABEL_BRAND_FONT,
            brandFont,
            ChipboxFont.DEFAULT_BRAND,
        ) { SettingsAction.BrandFontSelected(it) },
        fontDropdown(
            stringProvider,
            ChipboxStringId.SETTINGS_LABEL_PLAIN_FONT,
            plainFont,
            ChipboxFont.DEFAULT_PLAIN,
        ) { SettingsAction.PlainFontSelected(it) },
    )

    private fun librarySection(stringProvider: StringProvider): List<ListModel> = listOfNotNull(
        sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_LIBRARY),
        // The browser is a client of a self-hosted server: its library is managed by adding files
        // and restarting the server, so folder/rescan/clear-library controls are not rendered.
        libraryFolderRow(stringProvider).takeIf { canManageLibrary },
        rescanRowOrNull(stringProvider)?.takeIf { canManageLibrary },
        rescanStatusRowOrNull(stringProvider)?.takeIf { canManageLibrary },
        clearLibraryRow(stringProvider).takeIf { canManageLibrary },
        // Playback history is browser-local state, so clearing it is always legitimate.
        clearPlaybackHistoryRow(stringProvider),
    )

    // Only present while a scan is running (rescanStatus is Loading) — taps open the live scan
    // progress screen. The rescanRow above shows the inline spinner; this is the way in for detail.
    private fun rescanStatusRowOrNull(stringProvider: StringProvider): ListModel? {
        if (rescanStatus !is LCE.Loading) return null
        return NameCaptionListModel(
            dataId = ChipboxStringId.SETTINGS_LABEL_RESCAN_STATUS.hashCode().toLong(),
            name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_RESCAN_STATUS),
            caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_RESCAN_STATUS),
            clickAction = SettingsAction.RescanStatusClicked,
        )
    }

    // Once the library has at least one folder, the "Add folder to library" shortcut becomes a
    // "Manage Library" row that opens the dedicated screen (add via its CTA, remove by tapping a
    // folder). Empty library keeps the one-tap add shortcut.
    private fun libraryFolderRow(stringProvider: StringProvider): ListModel =
        if (hasLibraryFolders) manageLibraryRow(stringProvider) else addFolderRow(stringProvider)

    private fun manageLibraryRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.MANAGE_LIBRARY_TITLE.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.MANAGE_LIBRARY_TITLE),
        caption = stringProvider.getString(ChipboxStringId.MANAGE_LIBRARY_CAPTION),
        clickAction = SettingsAction.ManageLibraryClicked,
    )

    // After the other toggles and before About's read-only rows. Shown on every host: the browser
    // sends Telemetry too, so it gets the same switch.
    private fun privacySection(stringProvider: StringProvider): List<ListModel> = listOf(
        sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_PRIVACY),
        NameCaptionCheckboxListModel(
            settingId = ChipboxStringId.SETTINGS_LABEL_SHARE_TELEMETRY.name,
            name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_SHARE_TELEMETRY),
            caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_SHARE_TELEMETRY),
            checked = telemetryEnabled,
            clickAction = SettingsAction.ShareTelemetryToggled,
        ),
    )

    private fun aboutSection(stringProvider: StringProvider): List<ListModel> = listOf(
        sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_ABOUT),
        appVersionRow(stringProvider),
        buildDateRow(stringProvider),
        licensesRow(stringProvider),
    )

    // The error log is browser-/session-local, so hosts that hide the debug section still expose it
    // as a Diagnostics row. When the debug section is available the row lives there instead (and is
    // still gated behind the five-tap toggle), so desktop/Android output is unchanged.
    private fun diagnosticsSection(stringProvider: StringProvider): List<ListModel> {
        if (showDebugSection || !showErrorLog) return emptyList()
        return listOf(
            sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_DIAGNOSTICS),
            errorLogRow(stringProvider),
        )
    }

    private fun debugSection(stringProvider: StringProvider): List<ListModel> {
        if (!showDebugSection || shouldShowDebug != true) return emptyList()
        return listOfNotNull(
            sectionHeader(stringProvider, ChipboxStringId.SETTINGS_SECTION_DEBUG),
            snapshotImportRowOrField(),
            repositorySourceDropdown(),
            generatorSourceDropdown(),
            speakerSourceDropdown(),
            favoritesSourceDropdown(),
            historySourceDropdown(),
            playlistsSourceDropdown(),
            imageLoaderSourceDropdown(),
            playbackStatusRow(stringProvider),
            errorLogRow(stringProvider).takeIf { showErrorLog },
            crashLogRow(stringProvider),
            logTestErrorRow(),
            forceCrashRow(),
            componentLibraryRow(stringProvider),
            appBranchRow(stringProvider),
            versionCodeRow(stringProvider),
        )
    }

    // Debug-only snapshot ingest: a tappable row that flips to an inline path field in place.
    // Submitting the field's path imports the snapshot through the repository (upsert-merge,
    // idempotent); the action and status handling live in SettingsViewModel. Labels are literal —
    // the whole debug section is unlocalized.
    private fun snapshotImportRowOrField(): ListModel = if (snapshotImportVisible) {
        EditTextListModel(
            id = SNAPSHOT_IMPORT_EDIT_ID,
            header = "Import library snapshot",
            hint = "Path to library-snapshot.json",
            submitLabel = "Import",
            cancelLabel = "Cancel",
            allowEmpty = false,
            autoFocus = true,
        )
    } else {
        NameCaptionListModel(
            dataId = SNAPSHOT_IMPORT_SETTING_ID.hashCode().toLong(),
            name = "Import library snapshot",
            caption = "Upsert-merge games from a host-bench snapshot file.",
            clickAction = SettingsAction.ImportSnapshotClicked,
        )
    }

    // The debug source switches (repository / generator / speaker). Debug-only, so labels are
    // literal (no localized strings). Option order mirrors each enum's `entries`, so the picked
    // index maps straight back. Each switch is applied on the next app launch (read once at DI
    // graph build), not live.
    private fun repositorySourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.repository_source",
        name = "Repository (applied on next launch)",
        selected = repositorySource,
        labels = persistentListOf("Real", "Memory", "Random"),
        onSelected = { SettingsAction.RepositorySourceSelected(it) },
    )

    private fun generatorSourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.generator_source",
        name = "Generator (applied on next launch)",
        selected = generatorSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.GeneratorSourceSelected(it) },
    )

    private fun speakerSourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.speaker_source",
        name = "Speaker (applied on next launch)",
        selected = speakerSource,
        labels = persistentListOf("Real", "File", "Text"),
        onSelected = { SettingsAction.SpeakerSourceSelected(it) },
    )

    private fun favoritesSourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.favorites_source",
        name = "Favorites (applied on next launch)",
        selected = favoritesSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.FavoritesSourceSelected(it) },
    )

    private fun historySourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.history_source",
        name = "History (applied on next launch)",
        selected = historySource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.HistorySourceSelected(it) },
    )

    private fun playlistsSourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.playlists_source",
        name = "Playlists (applied on next launch)",
        selected = playlistsSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.PlaylistsSourceSelected(it) },
    )

    // Unlike the source switches above, the image loader is a Compose-level toggle, so it applies
    // immediately (no "next launch").
    private fun imageLoaderSourceDropdown(): ListModel = debugDropdown(
        settingId = "debug.image_loader_source",
        name = "Image loader",
        selected = imageLoaderSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.ImageLoaderSourceSelected(it) },
    )

    // [labels] are in the enum's declaration order, so each entry's label is the one at its ordinal.
    private inline fun <reified E : Enum<E>> debugDropdown(
        settingId: String,
        name: String,
        selected: E,
        labels: ImmutableList<String>,
        noinline onSelected: (E) -> SettingsAction,
    ): ListModel = DropdownSettingListModel.ofEnum(
        settingId = settingId,
        name = name,
        selected = selected,
        label = { labels[it.ordinal] },
        onSelected = onSelected,
        expanded = expandedDropdownId == settingId,
        onExpandClicked = SettingsAction.DropdownExpandClicked(settingId),
    )

    private fun sectionHeader(stringProvider: StringProvider, id: ChipboxStringId) =
        SectionHeaderListModel(title = stringProvider.getString(id))

    // Light / Dark / Match system, in `ThemeMode.entries` order. Routed through the action sink
    // (unlike the font dropdowns) and persisted by SettingsViewModel.
    private fun themeDropdown(stringProvider: StringProvider): ListModel = enumDropdown(
        labelId = ChipboxStringId.SETTINGS_LABEL_THEME,
        stringProvider = stringProvider,
        selected = themeMode,
        label = { stringProvider.getString(it.labelId()) },
        onSelected = { SettingsAction.ThemeModeSelected(it) },
    )

    private fun ThemeMode.labelId(): ChipboxStringId = when (this) {
        ThemeMode.LIGHT -> ChipboxStringId.SETTINGS_THEME_LIGHT
        ThemeMode.DARK -> ChipboxStringId.SETTINGS_THEME_DARK
        ThemeMode.SYSTEM -> ChipboxStringId.SETTINGS_THEME_SYSTEM
    }

    // Renders the persisted font (falling back to [defaultFont] when unset, so the shown
    // selection matches what ChipboxAppUi actually applies) and dispatches [onSelected] with
    // the picked entry, which SettingsViewModel persists.
    private fun fontDropdown(
        stringProvider: StringProvider,
        labelId: ChipboxStringId,
        selectedFontName: String?,
        defaultFont: ChipboxFont,
        onSelected: (ChipboxFont) -> SettingsAction,
    ): ListModel {
        val settingId = labelId.name
        return DropdownSettingListModel.ofEntries(
            settingId = settingId,
            name = stringProvider.getString(labelId),
            entries = ChipboxFont.entries,
            selected = ChipboxFont.fromStorageValue(selectedFontName, defaultFont),
            label = { it.fontName },
            onSelected = onSelected,
            expanded = expandedDropdownId == settingId,
            onExpandClicked = SettingsAction.DropdownExpandClicked(settingId),
            // Fonts carry a description, so each option is a captioned row rather than a bare label.
            optionRow = { index, font, active, action ->
                NameCaptionListModel(
                    dataId = index.toLong(),
                    name = font.fontName,
                    caption = font.description,
                    clickAction = action,
                    active = active,
                )
            },
        )
    }

    private fun addFolderRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_ADD_FOLDER.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_ADD_FOLDER),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_ADD_FOLDER),
        clickAction = SettingsAction.AddFolderClicked,
    )

    // Tapping this starts a scan and opens the Rescan Status screen, which is where progress is
    // shown. Hidden while a scan is already running (rescanStatus is Loading) — the
    // rescanStatusRowOrNull entry takes its place — so there's no way to kick off a second scan.
    private fun rescanRowOrNull(stringProvider: StringProvider): ListModel? {
        if (rescanStatus is LCE.Loading) return null
        return NameCaptionListModel(
            dataId = ChipboxStringId.SETTINGS_LABEL_RESCAN_LIBRARY.hashCode().toLong(),
            name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_RESCAN_LIBRARY),
            caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_RESCAN_LIBRARY),
            clickAction = SettingsAction.RescanLibraryClicked,
        )
    }

    private fun clearLibraryRow(stringProvider: StringProvider): ListModel = when (clearLibraryStatus) {
        is LCE.Loading -> LoadingItemListModel(
            loadingType = LoadingType.TEXT_CAPTION,
            loadOperationName = clearLibraryStatus.operationName,
            loadPositionOffset = 0,
        )

        else -> NameCaptionListModel(
            dataId = ChipboxStringId.SETTINGS_LABEL_CLEAR_LIBRARY.hashCode().toLong(),
            name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_CLEAR_LIBRARY),
            caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_CLEAR_LIBRARY),
            clickAction = SettingsAction.ClearLibraryClicked,
        )
    }

    private fun clearPlaybackHistoryRow(stringProvider: StringProvider): ListModel =
        when (clearPlaybackHistoryStatus) {
            is LCE.Loading -> LoadingItemListModel(
                loadingType = LoadingType.TEXT_CAPTION,
                loadOperationName = clearPlaybackHistoryStatus.operationName,
                loadPositionOffset = 0,
            )

            else -> NameCaptionListModel(
                dataId = ChipboxStringId.SETTINGS_LABEL_CLEAR_HISTORY.hashCode().toLong(),
                name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_CLEAR_HISTORY),
                caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_CLEAR_HISTORY),
                clickAction = SettingsAction.ClearPlaybackHistoryClicked,
            )
        }

    private fun appVersionRow(stringProvider: StringProvider) = LabelValueListModel(
        label = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_APP_VERSION),
        value = appInfo?.versionName,
        clickAction = SageAction.Noop,
    )

    private fun buildDateRow(stringProvider: StringProvider) = LabelValueListModel(
        label = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_BUILD_DATE),
        value = formattedBuildDate,
        clickAction = SettingsAction.BuildDateClicked,
    )

    private fun licensesRow(stringProvider: StringProvider) = SingleTextListModel(
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_LICENSES),
        clickAction = SettingsAction.LicensesClicked,
    )

    private fun playbackStatusRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_PLAYBACK_STATUS.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_PLAYBACK_STATUS),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_PLAYBACK_STATUS),
        clickAction = SettingsAction.PlaybackStatusClicked,
    )

    private fun errorLogRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_ERROR_LOG.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_ERROR_LOG),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_ERROR_LOG),
        clickAction = SettingsAction.ErrorLogClicked,
    )

    private fun crashLogRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_CRASH_LOG.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_CRASH_LOG),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_CRASH_LOG),
        clickAction = SettingsAction.CrashLogClicked,
    )

    // Telemetry checks for an on-device smoke test. Debug-only, so the labels are literal.
    private fun logTestErrorRow() = NameCaptionListModel(
        dataId = LOG_TEST_ERROR_SETTING_ID.hashCode().toLong(),
        name = "Log a test error",
        caption = "Send one error Event.",
        clickAction = SettingsAction.LogTestErrorClicked,
    )

    private fun forceCrashRow() = NameCaptionListModel(
        dataId = FORCE_CRASH_SETTING_ID.hashCode().toLong(),
        name = "Force a crash",
        caption = "Kill the app; the crash is sent on the next launch.",
        clickAction = SettingsAction.ForceCrashClicked,
    )

    private fun componentLibraryRow(stringProvider: StringProvider) = NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_COMPONENT_LIBRARY.hashCode().toLong(),
        name = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_COMPONENT_LIBRARY),
        caption = stringProvider.getString(ChipboxStringId.SETTINGS_CAPTION_COMPONENT_LIBRARY),
        clickAction = SettingsAction.ComponentLibraryClicked,
    )

    private fun appBranchRow(stringProvider: StringProvider) = LabelValueListModel(
        label = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_APP_BRANCH),
        value = appInfo?.buildBranch,
        clickAction = SageAction.Noop,
    )

    private fun versionCodeRow(stringProvider: StringProvider) = LabelValueListModel(
        label = stringProvider.getString(ChipboxStringId.SETTINGS_LABEL_VERSION_CODE),
        value = appInfo?.versionCode?.toString(),
        clickAction = SageAction.Noop,
    )

    companion object {
        // dataId/settingId for the debug snapshot-import row and its inline path field.
        const val SNAPSHOT_IMPORT_SETTING_ID = "debug.import_snapshot"

        // The inline field's identifier, carried back in SageAction.EditTextSubmitted/Cancelled so
        // the VM knows the submitted text is a snapshot path. A sentinel below any real dataId.
        const val SNAPSHOT_IMPORT_EDIT_ID = Long.MIN_VALUE

        private const val LOG_TEST_ERROR_SETTING_ID = "debug.log_test_error"
        private const val FORCE_CRASH_SETTING_ID = "debug.force_crash"
    }
}
