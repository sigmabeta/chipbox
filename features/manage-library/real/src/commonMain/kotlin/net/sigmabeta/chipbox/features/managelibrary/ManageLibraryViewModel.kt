package net.sigmabeta.chipbox.features.managelibrary

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.telemetry.Telemetry
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.library.screens.ManageLibraryViewModel as SageManageLibraryViewModel

/** SAGE's Manage Library screen, over the folders of Chipbox's [LibrarySource]. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class ManageLibraryViewModel(
    librarySource: LibrarySource,
    private val telemetry: Telemetry,
    stringProvider: StringProvider,
) : SageManageLibraryViewModel(stringProvider, librarySource, emptyIcon = Icon.MusicNote) {
    override fun onFolderRemoved(identifier: String) {
        telemetry.recordAction(ChipboxAction.FOLDER_REMOVED)
    }
}
