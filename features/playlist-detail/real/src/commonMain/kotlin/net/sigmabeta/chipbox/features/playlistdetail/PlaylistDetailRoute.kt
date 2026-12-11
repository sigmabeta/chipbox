package net.sigmabeta.chipbox.features.playlistdetail

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxReorderableEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun PlaylistDetailRoute(
    playlistId: Long,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = assistedMetroViewModel<PlaylistDetailViewModel, PlaylistDetailViewModel.Factory> {
        create(playlistId)
    }
    // Single-column reorderable list for both modes; edit mode marks its track rows draggable.
    ChipboxReorderableEntry(viewModel, onEvent, modifier)
}
