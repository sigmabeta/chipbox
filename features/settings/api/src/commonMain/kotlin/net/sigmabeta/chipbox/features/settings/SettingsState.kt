package net.sigmabeta.chipbox.features.settings

import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.sage.appcomm.LCE

/**
 * Chipbox's own settings state, contributed as the app state of SAGE's shared settings screen.
 *
 * The shared screen owns the theme, version/build date, developer visibility, dropdown expansion and
 * app info. These fields back Chipbox's audio, library, privacy and developer-source rows.
 */
data class SettingsState(
    val brandFont: String? = null,
    val plainFont: String? = null,
    val rescanStatus: LCE<Unit> = LCE.Uninitialized,
    val clearLibraryStatus: LCE<Unit> = LCE.Uninitialized,
    val clearPlaybackHistoryStatus: LCE<Unit> = LCE.Uninitialized,
    // Host-policy switches, seeded from AppCapabilities. Defaults are the full desktop/Android
    // surface; the browser binds them off because the server owns the library.
    val canManageLibrary: Boolean = true,
    val showDebugSection: Boolean = true,
    val showErrorLog: Boolean = true,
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
    // Developer-only read-only identity rows, seeded from AppInfo.
    val appBranch: String? = null,
    val versionCode: Int? = null,
    // Debug-only: while true, the "Import library snapshot" row is replaced in place by an inline
    // path field. Submitting it imports; cancelling closes it.
    val snapshotImportVisible: Boolean = false,
) {
    companion object {
        // dataId/settingId for the debug snapshot-import row and its inline path field.
        const val SNAPSHOT_IMPORT_SETTING_ID = "debug.import_snapshot"

        // The inline field's identifier, carried back in SageAction.EditTextSubmitted/Cancelled so
        // the VM knows the submitted text is a snapshot path. A sentinel below any real dataId.
        const val SNAPSHOT_IMPORT_EDIT_ID = Long.MIN_VALUE
    }
}
