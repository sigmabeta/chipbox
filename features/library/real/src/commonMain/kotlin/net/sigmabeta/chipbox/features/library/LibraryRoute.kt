package net.sigmabeta.chipbox.features.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun LibraryRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: LibraryViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
