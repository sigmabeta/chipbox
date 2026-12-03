package net.sigmabeta.chipbox.features.favorites

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun FavoritesRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: FavoritesViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
