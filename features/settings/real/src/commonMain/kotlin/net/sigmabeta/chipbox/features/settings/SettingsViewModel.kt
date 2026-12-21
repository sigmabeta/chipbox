package net.sigmabeta.chipbox.features.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.debug.DebugSettingsManager as ChipboxDebugSettingsManager
import net.sigmabeta.chipbox.features.crashlog.CrashLog
import net.sigmabeta.chipbox.features.errorlog.ErrorLog
import net.sigmabeta.chipbox.features.managelibrary.ManageLibrary
import net.sigmabeta.chipbox.features.playbackstatus.PlaybackStatus
import net.sigmabeta.chipbox.features.rescanstatus.RescanStatus
import net.sigmabeta.chipbox.history.PlaybackHistoryRepository
import net.sigmabeta.chipbox.repository.LibrarySnapshot
import net.sigmabeta.chipbox.repository.LibrarySnapshotJson
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.importLibrarySnapshot
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.telemetry.SettingName
import net.sigmabeta.chipbox.telemetry.TelemetryAction
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.settings.SageSettingsAction
import net.sigmabeta.sage.ui.settings.SageSettingsViewModel

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class SettingsViewModel(
    private val capabilities: AppCapabilities,
    private val settingsManager: ChipboxSettingsManager,
    private val debugSettingsManager: ChipboxDebugSettingsManager,
    private val repository: Repository,
    private val playbackHistoryRepository: PlaybackHistoryRepository,
    private val scanner: Scanner,
    private val librarySource: LibrarySource,
    private val telemetryConsent: TelemetryConsent,
    private val telemetry: ChipboxTelemetry,
    private val hatchet: Hatchet,
    stringProvider: StringProvider,
    dispatchers: SageDispatchers,
    generalSettingsManager: GeneralSettingsManager,
    sageDebugSettingsManager: SageDebugSettingsManager,
    appInfo: AppInfo,
    private val crashTrigger: CrashTrigger = BackgroundCrashTrigger,
) : SageSettingsViewModel<SettingsState>(
    stringProvider = stringProvider,
    dispatchers = dispatchers,
    generalSettingsManager = generalSettingsManager,
    debugSettingsManager = sageDebugSettingsManager,
    appInfo = appInfo,
    contributionOf = ::chipboxSettingsContribution,
    initialAppState = SettingsState(
        canManageLibrary = capabilities.canManageLibrary,
        showDebugSection = capabilities.showDebugSection,
        showErrorLog = capabilities.showErrorLog,
        appBranch = appInfo.buildBranch,
        versionCode = appInfo.versionCode,
    ),
) {
    init {
        viewModelScope.launch {
            settingsManager.getBrandFont().collect { name ->
                updateAppState { it.copy(brandFont = name) }
            }
        }
        viewModelScope.launch {
            settingsManager.getPlainFont().collect { name ->
                updateAppState { it.copy(plainFont = name) }
            }
        }
        viewModelScope.launch {
            settingsManager.getResamplerMode().collect { mode ->
                updateAppState { it.copy(resamplerMode = mode) }
            }
        }
        viewModelScope.launch {
            settingsManager.getShuffleSkipsShortTracks().collect { value ->
                updateAppState { it.copy(shuffleSkipsShortTracks = value) }
            }
        }
        viewModelScope.launch {
            settingsManager.getVolumeNormalizationEnabled().collect { value ->
                updateAppState { it.copy(normalizeVolume = value) }
            }
        }
        viewModelScope.launch {
            settingsManager.getFadeInEnabled().collect { value ->
                updateAppState { it.copy(muffleGlitchesOnStart = value) }
            }
        }
        viewModelScope.launch {
            telemetryConsent.enabled.collect { value ->
                updateAppState { it.copy(telemetryEnabled = value) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getRepositorySource().collect { source ->
                updateAppState { it.copy(repositorySource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getGeneratorSource().collect { source ->
                updateAppState { it.copy(generatorSource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getSpeakerSource().collect { source ->
                updateAppState { it.copy(speakerSource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getImageLoaderSource().collect { source ->
                updateAppState { it.copy(imageLoaderSource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getFavoritesSource().collect { source ->
                updateAppState { it.copy(favoritesSource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getHistorySource().collect { source ->
                updateAppState { it.copy(historySource = source) }
            }
        }
        viewModelScope.launch {
            debugSettingsManager.getPlaylistsSource().collect { source ->
                updateAppState { it.copy(playlistsSource = source) }
            }
        }
        viewModelScope.launch {
            librarySource.locations.collect { locations ->
                updateAppState { it.copy(hasLibraryFolders = locations.isNotEmpty()) }
            }
        }
        viewModelScope.launch {
            scanner.state().collect { scannerState ->
                val isScanning = scannerState is ScannerState.Scanning
                updateAppState { current ->
                    val nextStatus = when {
                        isScanning -> LCE.Loading(LOAD_OP_RESCAN)
                        current.rescanStatus is LCE.Loading -> LCE.Uninitialized
                        else -> current.rescanStatus
                    }
                    current.copy(rescanStatus = nextStatus)
                }
            }
        }
    }

    /**
     * Keeps Chipbox's action logging and host-policy guard at the same seam as the old screen, and
     * reports theme changes to Telemetry (the shared base handles the write itself).
     */
    override fun sendAction(action: SageAction) {
        hatchet.v("${this::class.simpleName} action: $action")
        if (!isAllowed(action)) return
        if (action is SageSettingsAction.ThemeSelected) {
            reportSetting(SettingName.THEME, action.mode)
        }
        super.sendAction(action)
    }

    override fun handleAppAction(action: SageAction) {
        when (action) {
            is SettingsAction.ResamplerModeSelected,
            SettingsAction.ShareTelemetryToggled,
            SettingsAction.ShuffleSkipsShortTracksToggled,
            SettingsAction.NormalizeVolumeToggled,
            SettingsAction.MuffleGlitchesToggled,
            -> handleAudioOrPrivacyAction(action)

            is SettingsAction.RepositorySourceSelected,
            is SettingsAction.GeneratorSourceSelected,
            is SettingsAction.SpeakerSourceSelected,
            is SettingsAction.ImageLoaderSourceSelected,
            is SettingsAction.FavoritesSourceSelected,
            is SettingsAction.HistorySourceSelected,
            is SettingsAction.PlaylistsSourceSelected,
            -> handleDebugSourceAction(action)

            is SettingsAction.BrandFontSelected,
            is SettingsAction.PlainFontSelected,
            -> handleFontAction(action)

            else -> handleAppCommandAction(action)
        }
    }

    private fun handleAudioOrPrivacyAction(action: SageAction) {
        when (action) {
            is SettingsAction.ResamplerModeSelected -> {
                settingsManager.setResamplerMode(action.mode)
                reportSetting(SettingName.RESAMPLER, action.mode)
                collapseExpandedDropdown()
            }

            // Stores at once; the reporter stops recording and drops its queue on its next flush.
            SettingsAction.ShareTelemetryToggled -> {
                val enabled = !state.value.appState.telemetryEnabled
                telemetryConsent.setEnabled(enabled)
                reportSetting(SettingName.TELEMETRY, enabled)
            }

            SettingsAction.ShuffleSkipsShortTracksToggled -> {
                val enabled = !state.value.appState.shuffleSkipsShortTracks
                settingsManager.setShuffleSkipsShortTracks(enabled)
                reportSetting(SettingName.SHUFFLE_SKIPS_SHORT_TRACKS, enabled)
            }

            SettingsAction.NormalizeVolumeToggled -> {
                val enabled = !state.value.appState.normalizeVolume
                settingsManager.setVolumeNormalizationEnabled(enabled)
                reportSetting(SettingName.NORMALIZE_VOLUME, enabled)
            }

            SettingsAction.MuffleGlitchesToggled -> {
                val enabled = !state.value.appState.muffleGlitchesOnStart
                settingsManager.setFadeInEnabled(enabled)
                reportSetting(SettingName.MUFFLE_GLITCHES, enabled)
            }

            else -> Unit
        }
    }

    private fun handleDebugSourceAction(action: SageAction) {
        when (action) {
            is SettingsAction.RepositorySourceSelected -> debugSettingsManager.setRepositorySource(action.source)
            is SettingsAction.GeneratorSourceSelected -> debugSettingsManager.setGeneratorSource(action.source)
            is SettingsAction.SpeakerSourceSelected -> debugSettingsManager.setSpeakerSource(action.source)
            is SettingsAction.ImageLoaderSourceSelected -> debugSettingsManager.setImageLoaderSource(action.source)
            is SettingsAction.FavoritesSourceSelected -> debugSettingsManager.setFavoritesSource(action.source)
            is SettingsAction.HistorySourceSelected -> debugSettingsManager.setHistorySource(action.source)
            is SettingsAction.PlaylistsSourceSelected -> debugSettingsManager.setPlaylistsSource(action.source)
            else -> Unit
        }
        collapseExpandedDropdown()
    }

    private fun handleFontAction(action: SageAction) {
        when (action) {
            is SettingsAction.BrandFontSelected -> {
                settingsManager.setBrandFont(action.font.name)
                reportSetting(SettingName.LARGE_FONT, action.font)
            }

            is SettingsAction.PlainFontSelected -> {
                settingsManager.setPlainFont(action.font.name)
                reportSetting(SettingName.SMALL_FONT, action.font)
            }

            else -> Unit
        }
        collapseExpandedDropdown()
    }

    private fun handleAppCommandAction(action: SageAction) {
        when (action) {
            SettingsAction.AddFolderClicked -> emitEvent(ChipboxEvent.PickFolder)

            SettingsAction.ManageLibraryClicked -> emitEvent(ChipboxEvent.NavigateTo(ManageLibrary))

            is SettingsAction.FolderPicked -> onFolderPicked(action.uri)

            SettingsAction.RescanLibraryClicked -> onRescanClicked()

            SettingsAction.RescanStatusClicked -> emitEvent(ChipboxEvent.NavigateTo(RescanStatus))

            SettingsAction.ClearLibraryClicked -> onClearLibraryClicked()

            SettingsAction.ClearPlaybackHistoryClicked -> onClearPlaybackHistoryClicked()

            SettingsAction.LicensesClicked -> emitEvent(
                SageEvent.ShowSnackbar(
                    stringProvider.getString(ChipboxStringId.SETTINGS_SNACKBAR_LICENSES_COMING_SOON),
                    withDismissAction = true,
                    source = "Settings",
                )
            )

            SettingsAction.GithubClicked -> emitEvent(ChipboxEvent.OpenUrl(GITHUB_URL))

            SettingsAction.PlaybackStatusClicked -> emitEvent(ChipboxEvent.NavigateTo(PlaybackStatus))

            SettingsAction.ErrorLogClicked -> emitEvent(ChipboxEvent.NavigateTo(ErrorLog))

            SettingsAction.CrashLogClicked -> emitEvent(ChipboxEvent.NavigateTo(CrashLog))

            SettingsAction.ImportSnapshotClicked -> updateAppState {
                it.copy(snapshotImportVisible = !it.snapshotImportVisible)
            }

            // Telemetry check: the error forwarder turns this into an `error` Event whose operation
            // is this class.
            SettingsAction.LogTestErrorClicked -> hatchet.e(TEST_ERROR_MESSAGE)

            // Telemetry check: the process dies; the next launch sends the recorded crash.
            SettingsAction.ForceCrashClicked -> crashTrigger.crash()

            is SageAction.EditTextSubmitted -> if (action.id == SettingsState.SNAPSHOT_IMPORT_EDIT_ID) {
                onSnapshotImportSubmitted(action.text)
            }

            is SageAction.EditTextCancelled -> if (action.id == SettingsState.SNAPSHOT_IMPORT_EDIT_ID) {
                updateAppState { it.copy(snapshotImportVisible = false) }
            }

            else -> Unit
        }
    }

    /** One `setting_changed` for a Settings entry whose value is an enum (a theme, a font, …). */
    private fun reportSetting(name: SettingName, value: Enum<*>) =
        telemetry.recordAction(TelemetryAction.SETTING_CHANGED, TelemetryDetail.setting(name, value))

    /** One `setting_changed` for a toggle, reported as `on` / `off`. */
    private fun reportSetting(name: SettingName, value: Boolean) = telemetry.recordAction(
        TelemetryAction.SETTING_CHANGED,
        TelemetryDetail.setting(name, TelemetryDetail.on(value)),
    )

    private fun onFolderPicked(uri: String) {
        librarySource.addLibraryLocation(uri)
        telemetry.recordAction(TelemetryAction.FOLDER_ADDED)
        // Adding a folder kicks off a scan and opens the live status screen (via onRescanClicked).
        onRescanClicked()
    }

    private fun onRescanClicked() {
        updateAppState { it.copy(rescanStatus = LCE.Loading(LOAD_OP_RESCAN)) }
        scanner.startScan()
        emitEvent(ChipboxEvent.NavigateTo(RescanStatus))
    }

    @Suppress("TooGenericExceptionCaught")
    private fun onClearLibraryClicked() {
        updateAppState { it.copy(clearLibraryStatus = LCE.Loading(LOAD_OP_CLEAR)) }
        viewModelScope.launch {
            try {
                repository.clearLibrary()
                updateAppState { it.copy(clearLibraryStatus = LCE.Content(Unit)) }
                emitEvent(
                    SageEvent.ShowSnackbar(
                        stringProvider.getString(ChipboxStringId.SETTINGS_SNACKBAR_LIBRARY_CLEARED),
                        withDismissAction = true,
                        source = "Settings",
                    )
                )
            } catch (ex: Throwable) {
                hatchet.e("Clear library failed: ${ex.message}")
                updateAppState { it.copy(clearLibraryStatus = LCE.Error(LOAD_OP_CLEAR, ex)) }
                emitEvent(
                    SageEvent.ShowSnackbar(
                        stringProvider.getString(ChipboxStringId.SETTINGS_SNACKBAR_LIBRARY_CLEAR_FAILED),
                        withDismissAction = true,
                        source = "Settings",
                    )
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun onClearPlaybackHistoryClicked() {
        updateAppState { it.copy(clearPlaybackHistoryStatus = LCE.Loading(LOAD_OP_CLEAR_HISTORY)) }
        viewModelScope.launch {
            try {
                playbackHistoryRepository.clearHistory()
                updateAppState { it.copy(clearPlaybackHistoryStatus = LCE.Content(Unit)) }
                emitEvent(
                    SageEvent.ShowSnackbar(
                        stringProvider.getString(ChipboxStringId.SETTINGS_SNACKBAR_HISTORY_CLEARED),
                        withDismissAction = true,
                        source = "Settings",
                    )
                )
            } catch (ex: Throwable) {
                hatchet.e("Clear playback history failed: ${ex.message}")
                updateAppState { it.copy(clearPlaybackHistoryStatus = LCE.Error(LOAD_OP_CLEAR_HISTORY, ex)) }
                emitEvent(
                    SageEvent.ShowSnackbar(
                        stringProvider.getString(ChipboxStringId.SETTINGS_SNACKBAR_HISTORY_CLEAR_FAILED),
                        withDismissAction = true,
                        source = "Settings",
                    )
                )
            }
        }
    }

    // Debug-only: read the snapshot file at [path] (raw filesystem path, same shape the scanner
    // uses for library folders), decode it, and upsert-merge it into the library. Import does not
    // require the corpus audio to be present — playback resolves paths lazily — so this surfaces
    // the same capability the benchmark build seeds itself with.
    @Suppress("TooGenericExceptionCaught")
    private fun onSnapshotImportSubmitted(path: String) {
        updateAppState { it.copy(snapshotImportVisible = false) }
        viewModelScope.launch {
            try {
                val bytes = librarySource.openBytes(path)
                if (bytes == null) {
                    emitEvent(
                        SageEvent.ShowSnackbar(
                            stringProvider.getStringOneArg(
                                ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_NOT_FOUND,
                                path,
                            ),
                            withDismissAction = true,
                            source = "Settings",
                        )
                    )
                    return@launch
                }
                val snapshot = LibrarySnapshotJson.decodeFromString<LibrarySnapshot>(bytes.decodeToString())
                // A by-hand import has no separate corpus location to rebase onto, so use the root
                // the snapshot was generated from (correct when importing on the same host). The
                // benchmark build's startup seed passes its own fixed device root instead.
                val result = repository.importLibrarySnapshot(snapshot, root = snapshot.root)
                // Two templates because StringProvider has at most two arguments: total first,
                // then the added/updated breakdown.
                val summary = stringProvider.getStringOneArg(
                    ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_IMPORTED,
                    result.total.toString(),
                ) + stringProvider.getStringTwoArgs(
                    ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_IMPORT_COUNTS,
                    result.added.toString(),
                    result.updated.toString(),
                )
                emitEvent(SageEvent.ShowSnackbar(summary, withDismissAction = true, source = "Settings"))
            } catch (ex: Throwable) {
                hatchet.e("Snapshot import failed: ${ex.message}")
                emitEvent(
                    SageEvent.ShowSnackbar(
                        stringProvider.getStringOneArg(
                            ChipboxStringId.SETTINGS_SNACKBAR_SNAPSHOT_IMPORT_FAILED,
                            ex.message.toString(),
                        ),
                        withDismissAction = true,
                        source = "Settings",
                    )
                )
            }
        }
    }

    /**
     * Host policy, enforced at the action seam as well as in the rendered list: a stale row or a
     * synthetic event must not reach server-owned library state or hidden debug surfaces. The
     * telemetry checks log errors and kill the process, so they also need the five-tap toggle on:
     * a stale row must not fire them once the section is hidden again.
     */
    private fun isAllowed(action: SageAction): Boolean = when {
        !capabilities.canManageLibrary && action.requiresLibraryAdmin() -> false
        !capabilities.showDebugSection && action.requiresDebugSection() -> false
        action.isTelemetryCheck() && state.value.developerVisible != true -> false
        else -> true
    }

    /** Actions that mutate or navigate through server-owned library administration. */
    private fun SageAction.requiresLibraryAdmin(): Boolean = when (this) {
        SettingsAction.AddFolderClicked,
        SettingsAction.ManageLibraryClicked,
        SettingsAction.RescanLibraryClicked,
        SettingsAction.RescanStatusClicked,
        SettingsAction.ClearLibraryClicked,
        is SettingsAction.FolderPicked,
        -> true

        else -> false
    }

    /**
     * Actions reachable only through the debug section. Error Log is deliberately absent: on a
     * host that hides debug it stays reachable from the Diagnostics row.
     */
    private fun SageAction.requiresDebugSection(): Boolean = when (this) {
        SageSettingsAction.BuildDateClicked,
        SageSettingsAction.ComponentLibraryClicked,
        SageSettingsAction.ListItemOverlayToggled,
        SettingsAction.PlaybackStatusClicked,
        SettingsAction.CrashLogClicked,
        SettingsAction.ImportSnapshotClicked,
        SettingsAction.LogTestErrorClicked,
        SettingsAction.ForceCrashClicked,
        is SettingsAction.RepositorySourceSelected,
        is SettingsAction.GeneratorSourceSelected,
        is SettingsAction.SpeakerSourceSelected,
        is SettingsAction.ImageLoaderSourceSelected,
        is SettingsAction.FavoritesSourceSelected,
        is SettingsAction.HistorySourceSelected,
        is SettingsAction.PlaylistsSourceSelected,
        -> true

        is SageAction.EditTextSubmitted -> id == SettingsState.SNAPSHOT_IMPORT_EDIT_ID

        is SageAction.EditTextCancelled -> id == SettingsState.SNAPSHOT_IMPORT_EDIT_ID

        else -> false
    }

    private fun SageAction.isTelemetryCheck(): Boolean =
        this == SettingsAction.LogTestErrorClicked || this == SettingsAction.ForceCrashClicked

    private companion object {
        private const val LOAD_OP_RESCAN = "settings.rescan"
        private const val LOAD_OP_CLEAR = "settings.clear_library"
        private const val LOAD_OP_CLEAR_HISTORY = "settings.clear_history"
        private const val TEST_ERROR_MESSAGE = "Test error from the debug section"
        private const val GITHUB_URL = "https://github.com/sigmabeta/chipbox"
    }
}
