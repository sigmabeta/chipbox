package net.sigmabeta.chipbox.features.artistdetail

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun ArtistDetailRoute(
    artistId: Long,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = assistedMetroViewModel<ArtistDetailViewModel, ArtistDetailViewModel.Factory> {
        create(artistId)
    }
    ChipboxListEntry(viewModel, onEvent, modifier)
}
