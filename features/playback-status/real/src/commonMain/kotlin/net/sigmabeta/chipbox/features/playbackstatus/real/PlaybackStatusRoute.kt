package net.sigmabeta.chipbox.features.playbackstatus.real

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun PlaybackStatusRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: PlaybackStatusViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
