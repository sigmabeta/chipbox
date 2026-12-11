package net.sigmabeta.chipbox.features.gamedetail

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun GameDetailRoute(
    gameId: Long,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = assistedMetroViewModel<GameDetailViewModel, GameDetailViewModel.Factory> {
        create(gameId)
    }
    ChipboxListEntry(viewModel, onEvent, modifier)
}
