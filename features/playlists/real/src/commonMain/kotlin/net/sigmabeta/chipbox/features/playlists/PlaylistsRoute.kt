package net.sigmabeta.chipbox.features.playlists

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun PlaylistsRoute(
    pendingTrackIds: List<Long>,
    suggestedName: String?,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = assistedMetroViewModel<PlaylistsViewModel, PlaylistsViewModel.Factory> {
        create(pendingTrackIds, suggestedName)
    }
    ChipboxListEntry(viewModel, onEvent, modifier)
}
