package net.sigmabeta.chipbox.features.folderpicker

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.asLibraryScanner
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.library.screens.OkioFolderLister
import net.sigmabeta.sage.library.screens.StorageVolumeProvider
import net.sigmabeta.sage.telemetry.Telemetry
import net.sigmabeta.sage.ui.StringProvider
import okio.FileSystem
import net.sigmabeta.sage.library.screens.FolderPickerViewModel as SageFolderPickerViewModel

/** SAGE's folder picker, over the folders of Chipbox's [LibrarySource] and its [Scanner]. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class FolderPickerViewModel(
    librarySource: LibrarySource,
    scanner: Scanner,
    fileSystem: FileSystem,
    dispatchers: SageDispatchers,
    storageVolumeProvider: StorageVolumeProvider,
    private val telemetry: Telemetry,
    stringProvider: StringProvider,
) : SageFolderPickerViewModel(
    stringProvider = stringProvider,
    folderSource = librarySource,
    scanner = scanner.asLibraryScanner(),
    folderLister = OkioFolderLister(fileSystem),
    dispatchers = dispatchers,
    storageVolumes = storageVolumeProvider,
) {
    override fun onFolderAdded(path: String) {
        telemetry.recordAction(ChipboxAction.FOLDER_ADDED)
    }
}
