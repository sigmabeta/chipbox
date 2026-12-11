package net.sigmabeta.chipbox.features.tracksforartist

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun TracksForArtistRoute(
    artistId: Long,
    artistName: String,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel =
        assistedMetroViewModel<TracksForArtistViewModel, TracksForArtistViewModel.Factory> {
            create(artistId, artistName)
        }
    ChipboxListEntry(viewModel, onEvent, modifier)
}
