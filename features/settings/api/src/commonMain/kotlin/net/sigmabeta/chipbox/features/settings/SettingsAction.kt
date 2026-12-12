package net.sigmabeta.chipbox.features.settings

import net.sigmabeta.chipbox.appcomm.ChipboxAction
import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.settings.ThemeMode

sealed class SettingsAction : ChipboxAction() {
    data class DropdownExpandClicked(val settingId: String) : SettingsAction()
    data class ThemeModeSelected(val mode: ThemeMode) : SettingsAction()
    data class ResamplerModeSelected(val mode: ResamplerMode) : SettingsAction()
    data object ShuffleSkipsShortTracksToggled : SettingsAction()
    data object NormalizeVolumeToggled : SettingsAction()
    data object MuffleGlitchesToggled : SettingsAction()
    data object ShareTelemetryToggled : SettingsAction()
    data class RepositorySourceSelected(val source: RepositorySource) : SettingsAction()
    data class GeneratorSourceSelected(val source: GeneratorSource) : SettingsAction()
    data class SpeakerSourceSelected(val source: SpeakerSource) : SettingsAction()
    data class ImageLoaderSourceSelected(val source: ImageLoaderSource) : SettingsAction()
    data class FavoritesSourceSelected(val source: FavoritesSource) : SettingsAction()
    data class HistorySourceSelected(val source: HistorySource) : SettingsAction()
    data class PlaylistsSourceSelected(val source: PlaylistsSource) : SettingsAction()
    data class BrandFontSelected(val font: ChipboxFont) : SettingsAction()
    data class PlainFontSelected(val font: ChipboxFont) : SettingsAction()
    data object AddFolderClicked : SettingsAction()
    data object ManageLibraryClicked : SettingsAction()
    data class FolderPicked(val uri: String) : SettingsAction()
    data object RescanLibraryClicked : SettingsAction()
    data object RescanStatusClicked : SettingsAction()
    data object ClearLibraryClicked : SettingsAction()
    data object ClearPlaybackHistoryClicked : SettingsAction()
    data object LicensesClicked : SettingsAction()
    data object GithubClicked : SettingsAction()
    data object BuildDateClicked : SettingsAction()
    data object PlaybackStatusClicked : SettingsAction()
    data object ErrorLogClicked : SettingsAction()
    data object CrashLogClicked : SettingsAction()
    data object ComponentLibraryClicked : SettingsAction()

    // Debug-only: reveals an inline path field; submitting it imports a library snapshot.
    data object ImportSnapshotClicked : SettingsAction()

    // Debug-only telemetry checks: log one error, or crash the process on a background thread.
    data object LogTestErrorClicked : SettingsAction()
    data object ForceCrashClicked : SettingsAction()
}
