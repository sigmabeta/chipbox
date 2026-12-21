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
import net.sigmabeta.sage.components.DropdownSettingListModel
import net.sigmabeta.sage.components.EditTextListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingItemListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.NameCaptionCheckboxListModel
import net.sigmabeta.sage.components.NameCaptionListModel
import net.sigmabeta.sage.components.SingleTextListModel
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.settings.SageSettingsContribution
import net.sigmabeta.sage.ui.settings.SageSettingsContext
import net.sigmabeta.sage.ui.settings.SageSettingsSection

/**
 * Chipbox's contribution to SAGE's shared settings screen: the app's appearance rows, Audio,
 * Library, Privacy and optional Diagnostics sections, About licenses row and Developer rows.
 *
 * Top-level and pure so the screen can compare it by reference; app-owned rows use `context` for
 * the shared single-open-dropdown state.
 */
fun chipboxSettingsContribution(
    context: SageSettingsContext,
    state: SettingsState,
): SageSettingsContribution = SageSettingsContribution(
    appearanceRows = appearanceRows(context, state),
    sections = buildList {
        add(audioSection(context, state))
        add(librarySection(context, state))
        add(privacySection(context, state))
        diagnosticsSection(context, state)?.let(::add)
    },
    aboutRows = aboutRows(context),
    developerRows = developerRows(context, state),
    componentLibrary = true,
)

private fun appearanceRows(context: SageSettingsContext, state: SettingsState): List<ListModel> = listOf(
    fontDropdown(
        context = context,
        labelId = ChipboxStringId.SETTINGS_LABEL_BRAND_FONT,
        selectedFontName = state.brandFont,
        defaultFont = ChipboxFont.DEFAULT_BRAND,
    ) { SettingsAction.BrandFontSelected(it) },
    fontDropdown(
        context = context,
        labelId = ChipboxStringId.SETTINGS_LABEL_PLAIN_FONT,
        selectedFontName = state.plainFont,
        defaultFont = ChipboxFont.DEFAULT_PLAIN,
    ) { SettingsAction.PlainFontSelected(it) },
)

private fun audioSection(context: SageSettingsContext, state: SettingsState): SageSettingsSection =
    SageSettingsSection(
        title = context.string(ChipboxStringId.SETTINGS_SECTION_AUDIO),
        rows = listOf(
            resamplerDropdown(context, state),
            normalizeVolumeRow(context, state),
            muffleGlitchesRow(context, state),
            shuffleSkipShortRow(context, state),
        ),
    )

private fun librarySection(context: SageSettingsContext, state: SettingsState): SageSettingsSection =
    SageSettingsSection(
        title = context.string(ChipboxStringId.SETTINGS_SECTION_LIBRARY),
        rows = listOfNotNull(
            // The browser is a client of a self-hosted server: its library is managed by adding
            // files and restarting the server, so folder/rescan/clear-library controls are not
            // rendered.
            libraryFolderRow(context, state).takeIf { state.canManageLibrary },
            rescanRowOrNull(context, state)?.takeIf { state.canManageLibrary },
            rescanStatusRowOrNull(context, state)?.takeIf { state.canManageLibrary },
            clearLibraryRow(context, state).takeIf { state.canManageLibrary },
            // Playback history is browser-local state, so clearing it is always legitimate.
            clearPlaybackHistoryRow(context, state),
        ),
    )

private fun privacySection(context: SageSettingsContext, state: SettingsState): SageSettingsSection =
    SageSettingsSection(
        title = context.string(ChipboxStringId.SETTINGS_SECTION_PRIVACY),
        rows = listOf(
            NameCaptionCheckboxListModel(
                settingId = ChipboxStringId.SETTINGS_LABEL_SHARE_TELEMETRY.name,
                name = context.string(ChipboxStringId.SETTINGS_LABEL_SHARE_TELEMETRY),
                caption = context.string(ChipboxStringId.SETTINGS_CAPTION_SHARE_TELEMETRY),
                checked = state.telemetryEnabled,
                clickAction = SettingsAction.ShareTelemetryToggled,
            ),
        ),
    )

// The error log is browser-/session-local, so hosts that hide the debug section still expose it
// as a Diagnostics row. When the debug section is available the row lives there instead, so
// desktop/Android output is unchanged.
private fun diagnosticsSection(context: SageSettingsContext, state: SettingsState): SageSettingsSection? {
    if (state.showDebugSection || !state.showErrorLog) return null
    return SageSettingsSection(
        title = context.string(ChipboxStringId.SETTINGS_SECTION_DIAGNOSTICS),
        rows = listOf(errorLogRow(context)),
    )
}

private fun aboutRows(context: SageSettingsContext): List<ListModel> = listOf(
    SingleTextListModel(
        name = context.string(ChipboxStringId.SETTINGS_LABEL_LICENSES),
        clickAction = SettingsAction.LicensesClicked,
    ),
)

private fun developerRows(context: SageSettingsContext, state: SettingsState): List<ListModel> = listOfNotNull(
    snapshotImportRowOrField(context, state),
    repositorySourceDropdown(context, state),
    generatorSourceDropdown(context, state),
    speakerSourceDropdown(context, state),
    favoritesSourceDropdown(context, state),
    historySourceDropdown(context, state),
    playlistsSourceDropdown(context, state),
    imageLoaderSourceDropdown(context, state),
    playbackStatusRow(context),
    errorLogRow(context).takeIf { state.showErrorLog },
    crashLogRow(context),
    logTestErrorRow(),
    forceCrashRow(),
    appBranchRow(context, state),
    versionCodeRow(context, state),
)

// Debug-only snapshot ingest: a tappable row that flips to an inline path field in place.
// Submitting the field's path imports the snapshot through the repository (upsert-merge,
// idempotent); the action and status handling live in SettingsViewModel. Labels are literal —
// the whole debug section is unlocalized.
private fun snapshotImportRowOrField(context: SageSettingsContext, state: SettingsState): ListModel =
    if (state.snapshotImportVisible) {
        EditTextListModel(
            id = SettingsState.SNAPSHOT_IMPORT_EDIT_ID,
            header = "Import library snapshot",
            hint = "Path to library-snapshot.json",
            submitLabel = "Import",
            cancelLabel = "Cancel",
            allowEmpty = false,
            autoFocus = true,
        )
    } else {
        NameCaptionListModel(
            dataId = SettingsState.SNAPSHOT_IMPORT_SETTING_ID.hashCode().toLong(),
            name = "Import library snapshot",
            caption = "Upsert-merge games from a host-bench snapshot file.",
            clickAction = SettingsAction.ImportSnapshotClicked,
        )
    }

// The debug source switches (repository / generator / speaker). Debug-only, so labels are
// literal (no localized strings). Option order mirrors each enum's `entries`, so the picked
// index maps straight back. Each switch is applied on the next app launch (read once at DI
// graph build), not live.
private fun repositorySourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.repository_source",
        name = "Repository (applied on next launch)",
        selected = state.repositorySource,
        labels = persistentListOf("Real", "Memory", "Random"),
        onSelected = { SettingsAction.RepositorySourceSelected(it) },
    )

private fun generatorSourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.generator_source",
        name = "Generator (applied on next launch)",
        selected = state.generatorSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.GeneratorSourceSelected(it) },
    )

private fun speakerSourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.speaker_source",
        name = "Speaker (applied on next launch)",
        selected = state.speakerSource,
        labels = persistentListOf("Real", "File", "Text"),
        onSelected = { SettingsAction.SpeakerSourceSelected(it) },
    )

private fun favoritesSourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.favorites_source",
        name = "Favorites (applied on next launch)",
        selected = state.favoritesSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.FavoritesSourceSelected(it) },
    )

private fun historySourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.history_source",
        name = "History (applied on next launch)",
        selected = state.historySource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.HistorySourceSelected(it) },
    )

private fun playlistsSourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.playlists_source",
        name = "Playlists (applied on next launch)",
        selected = state.playlistsSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.PlaylistsSourceSelected(it) },
    )

// Unlike the source switches above, the image loader is a Compose-level toggle, so it applies
// immediately (no "next launch").
private fun imageLoaderSourceDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    debugDropdown(
        context = context,
        settingId = "debug.image_loader_source",
        name = "Image loader",
        selected = state.imageLoaderSource,
        labels = persistentListOf("Real", "Fake"),
        onSelected = { SettingsAction.ImageLoaderSourceSelected(it) },
    )

// [labels] are in the enum's declaration order, so each entry's label is the one at its ordinal.
private inline fun <reified E : Enum<E>> debugDropdown(
    context: SageSettingsContext,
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
    expanded = context.expandedDropdownId == settingId,
    onExpandClicked = context.expandAction(settingId),
)

// OS / Linear / Cubic. Option order mirrors `ResamplerMode.entries`, so the picked index maps
// straight back to a `ResamplerMode`. Routed through the action sink and persisted by the VM.
private fun resamplerDropdown(context: SageSettingsContext, state: SettingsState): ListModel =
    enumDropdown(
        context = context,
        labelId = ChipboxStringId.SETTINGS_LABEL_RESAMPLER,
        selected = state.resamplerMode,
        label = { context.string(it.labelId()) },
        onSelected = { SettingsAction.ResamplerModeSelected(it) },
    )

// Shared by the enum-backed rows: the row's id is its label's name, and whether it is open is
// read from the shared expandedDropdownId.
private inline fun <reified E : Enum<E>> enumDropdown(
    context: SageSettingsContext,
    labelId: ChipboxStringId,
    selected: E,
    noinline label: (E) -> String,
    noinline onSelected: (E) -> SettingsAction,
): ListModel {
    val settingId = labelId.name
    return DropdownSettingListModel.ofEnum(
        settingId = settingId,
        name = context.string(labelId),
        selected = selected,
        label = label,
        onSelected = onSelected,
        expanded = context.expandedDropdownId == settingId,
        onExpandClicked = context.expandAction(settingId),
    )
}

private fun ResamplerMode.labelId(): ChipboxStringId = when (this) {
    ResamplerMode.OS -> ChipboxStringId.SETTINGS_RESAMPLER_OS
    ResamplerMode.LINEAR -> ChipboxStringId.SETTINGS_RESAMPLER_LINEAR
    ResamplerMode.CUBIC -> ChipboxStringId.SETTINGS_RESAMPLER_CUBIC
}

// Renders the persisted font (falling back to [defaultFont] when unset, so the shown
// selection matches what ChipboxAppUi actually applies) and dispatches [onSelected] with
// the picked entry, which SettingsViewModel persists.
private fun fontDropdown(
    context: SageSettingsContext,
    labelId: ChipboxStringId,
    selectedFontName: String?,
    defaultFont: ChipboxFont,
    onSelected: (ChipboxFont) -> SettingsAction,
): ListModel {
    val settingId = labelId.name
    return DropdownSettingListModel.ofEntries(
        settingId = settingId,
        name = context.string(labelId),
        entries = ChipboxFont.entries,
        selected = ChipboxFont.fromStorageValue(selectedFontName, defaultFont),
        label = { it.fontName },
        onSelected = onSelected,
        expanded = context.expandedDropdownId == settingId,
        onExpandClicked = context.expandAction(settingId),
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

// Captioned checkbox row: the caption explains what the toggle does, the checkbox shows its
// on/off state. Tapping anywhere on the row flips the persisted flag.
private fun shuffleSkipShortRow(context: SageSettingsContext, state: SettingsState): ListModel =
    NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_SHUFFLE_SKIP_SHORT.name,
        name = context.string(ChipboxStringId.SETTINGS_LABEL_SHUFFLE_SKIP_SHORT),
        caption = context.string(ChipboxStringId.SETTINGS_CAPTION_SHUFFLE_SKIP_SHORT),
        checked = state.shuffleSkipsShortTracks,
        clickAction = SettingsAction.ShuffleSkipsShortTracksToggled,
    )

private fun normalizeVolumeRow(context: SageSettingsContext, state: SettingsState): ListModel =
    NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_NORMALIZE_VOLUME.name,
        name = context.string(ChipboxStringId.SETTINGS_LABEL_NORMALIZE_VOLUME),
        caption = context.string(ChipboxStringId.SETTINGS_CAPTION_NORMALIZE_VOLUME),
        checked = state.normalizeVolume,
        clickAction = SettingsAction.NormalizeVolumeToggled,
    )

private fun muffleGlitchesRow(context: SageSettingsContext, state: SettingsState): ListModel =
    NameCaptionCheckboxListModel(
        settingId = ChipboxStringId.SETTINGS_LABEL_MUFFLE_GLITCHES.name,
        name = context.string(ChipboxStringId.SETTINGS_LABEL_MUFFLE_GLITCHES),
        caption = context.string(ChipboxStringId.SETTINGS_CAPTION_MUFFLE_GLITCHES),
        checked = state.muffleGlitchesOnStart,
        clickAction = SettingsAction.MuffleGlitchesToggled,
    )

// Only present while a scan is running (rescanStatus is Loading) — taps open the live scan
// progress screen. The rescanRow above shows the inline spinner; this is the way in for detail.
private fun rescanStatusRowOrNull(context: SageSettingsContext, state: SettingsState): ListModel? {
    if (state.rescanStatus !is LCE.Loading) return null
    return NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_RESCAN_STATUS.hashCode().toLong(),
        name = context.string(ChipboxStringId.SETTINGS_LABEL_RESCAN_STATUS),
        caption = context.string(ChipboxStringId.SETTINGS_CAPTION_RESCAN_STATUS),
        clickAction = SettingsAction.RescanStatusClicked,
    )
}

// Once the library has at least one folder, the "Add folder to library" shortcut becomes a
// "Manage Library" row that opens the dedicated screen (add via its CTA, remove by tapping a
// folder). Empty library keeps the one-tap add shortcut.
private fun libraryFolderRow(context: SageSettingsContext, state: SettingsState): ListModel =
    if (state.hasLibraryFolders) manageLibraryRow(context) else addFolderRow(context)

private fun manageLibraryRow(context: SageSettingsContext) = NameCaptionListModel(
    dataId = ChipboxStringId.MANAGE_LIBRARY_TITLE.hashCode().toLong(),
    name = context.string(ChipboxStringId.MANAGE_LIBRARY_TITLE),
    caption = context.string(ChipboxStringId.MANAGE_LIBRARY_CAPTION),
    clickAction = SettingsAction.ManageLibraryClicked,
)

private fun addFolderRow(context: SageSettingsContext) = NameCaptionListModel(
    dataId = ChipboxStringId.SETTINGS_LABEL_ADD_FOLDER.hashCode().toLong(),
    name = context.string(ChipboxStringId.SETTINGS_LABEL_ADD_FOLDER),
    caption = context.string(ChipboxStringId.SETTINGS_CAPTION_ADD_FOLDER),
    clickAction = SettingsAction.AddFolderClicked,
)

// Tapping this starts a scan and opens the Rescan Status screen, which is where progress is
// shown. Hidden while a scan is already running (rescanStatus is Loading) — the
// rescanStatusRowOrNull entry takes its place — so there's no way to kick off a second scan.
private fun rescanRowOrNull(context: SageSettingsContext, state: SettingsState): ListModel? {
    if (state.rescanStatus is LCE.Loading) return null
    return NameCaptionListModel(
        dataId = ChipboxStringId.SETTINGS_LABEL_RESCAN_LIBRARY.hashCode().toLong(),
        name = context.string(ChipboxStringId.SETTINGS_LABEL_RESCAN_LIBRARY),
        caption = context.string(ChipboxStringId.SETTINGS_CAPTION_RESCAN_LIBRARY),
        clickAction = SettingsAction.RescanLibraryClicked,
    )
}

private fun clearLibraryRow(context: SageSettingsContext, state: SettingsState): ListModel =
    when (val status = state.clearLibraryStatus) {
        is LCE.Loading -> LoadingItemListModel(
            loadingType = LoadingType.TEXT_CAPTION,
            loadOperationName = status.operationName,
            loadPositionOffset = 0,
        )

        else -> NameCaptionListModel(
            dataId = ChipboxStringId.SETTINGS_LABEL_CLEAR_LIBRARY.hashCode().toLong(),
            name = context.string(ChipboxStringId.SETTINGS_LABEL_CLEAR_LIBRARY),
            caption = context.string(ChipboxStringId.SETTINGS_CAPTION_CLEAR_LIBRARY),
            clickAction = SettingsAction.ClearLibraryClicked,
        )
    }

private fun clearPlaybackHistoryRow(context: SageSettingsContext, state: SettingsState): ListModel =
    when (val status = state.clearPlaybackHistoryStatus) {
        is LCE.Loading -> LoadingItemListModel(
            loadingType = LoadingType.TEXT_CAPTION,
            loadOperationName = status.operationName,
            loadPositionOffset = 0,
        )

        else -> NameCaptionListModel(
            dataId = ChipboxStringId.SETTINGS_LABEL_CLEAR_HISTORY.hashCode().toLong(),
            name = context.string(ChipboxStringId.SETTINGS_LABEL_CLEAR_HISTORY),
            caption = context.string(ChipboxStringId.SETTINGS_CAPTION_CLEAR_HISTORY),
            clickAction = SettingsAction.ClearPlaybackHistoryClicked,
        )
    }

private fun playbackStatusRow(context: SageSettingsContext) = NameCaptionListModel(
    dataId = ChipboxStringId.SETTINGS_LABEL_PLAYBACK_STATUS.hashCode().toLong(),
    name = context.string(ChipboxStringId.SETTINGS_LABEL_PLAYBACK_STATUS),
    caption = context.string(ChipboxStringId.SETTINGS_CAPTION_PLAYBACK_STATUS),
    clickAction = SettingsAction.PlaybackStatusClicked,
)

private fun errorLogRow(context: SageSettingsContext) = NameCaptionListModel(
    dataId = ChipboxStringId.SETTINGS_LABEL_ERROR_LOG.hashCode().toLong(),
    name = context.string(ChipboxStringId.SETTINGS_LABEL_ERROR_LOG),
    caption = context.string(ChipboxStringId.SETTINGS_CAPTION_ERROR_LOG),
    clickAction = SettingsAction.ErrorLogClicked,
)

private fun crashLogRow(context: SageSettingsContext) = NameCaptionListModel(
    dataId = ChipboxStringId.SETTINGS_LABEL_CRASH_LOG.hashCode().toLong(),
    name = context.string(ChipboxStringId.SETTINGS_LABEL_CRASH_LOG),
    caption = context.string(ChipboxStringId.SETTINGS_CAPTION_CRASH_LOG),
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

private fun appBranchRow(context: SageSettingsContext, state: SettingsState) = LabelValueListModel(
    label = context.string(ChipboxStringId.SETTINGS_LABEL_APP_BRANCH),
    value = state.appBranch,
    clickAction = SageAction.Noop,
)

private fun versionCodeRow(context: SageSettingsContext, state: SettingsState) = LabelValueListModel(
    label = context.string(ChipboxStringId.SETTINGS_LABEL_VERSION_CODE),
    value = state.versionCode?.toString(),
    clickAction = SageAction.Noop,
)

private fun SageSettingsContext.string(id: ChipboxStringId): String = stringProvider.getString(id)

private const val LOG_TEST_ERROR_SETTING_ID = "debug.log_test_error"
private const val FORCE_CRASH_SETTING_ID = "debug.force_crash"
