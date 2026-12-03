package net.sigmabeta.chipbox.features.rescanstatus

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun RescanStatusRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: RescanStatusViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
