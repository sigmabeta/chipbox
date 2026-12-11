package net.sigmabeta.chipbox.features.browsebyplatform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun BrowseByPlatformRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: BrowseByPlatformViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
