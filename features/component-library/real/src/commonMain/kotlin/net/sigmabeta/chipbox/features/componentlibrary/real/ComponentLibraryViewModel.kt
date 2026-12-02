package net.sigmabeta.chipbox.features.componentlibrary.real

import androidx.lifecycle.ViewModel
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.componentlibrary.ComponentLibraryViewModel as SageComponentLibraryViewModel

/**
 * SAGE's component-library ViewModel, opened on Chipbox's gallery state and registered in the
 * ViewModel map. It adds only the verbose log line per action that every Chipbox list ViewModel has.
 */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class ComponentLibraryViewModel @Inject constructor(
    stringProvider: StringProvider,
    private val hatchet: Hatchet,
) : SageComponentLibraryViewModel(stringProvider, chipboxComponentLibraryState()) {
    override fun sendAction(action: SageAction) {
        hatchet.v("${this::class.simpleName} action: $action")
        super.sendAction(action)
    }
}
