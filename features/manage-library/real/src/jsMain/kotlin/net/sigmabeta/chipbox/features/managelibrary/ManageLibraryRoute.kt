package net.sigmabeta.chipbox.features.managelibrary

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

// JS is an enforcement-only purity target with no folder picker (and no runtime DI graph), so the
// actual just wires the view model + list entry and forwards every event unchanged.
@Composable
actual fun ManageLibraryRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier,
) {
    val viewModel: ManageLibraryViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
