package net.sigmabeta.chipbox.features.nowplaying.real

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.freeform.api.ChipboxFreeformEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun NowPlayingRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: NowPlayingViewModel = metroViewModel()
    ChipboxFreeformEntry(viewModel, onEvent, modifier) { model, actionSink, _, m ->
        NowPlayingContent(model, actionSink, m)
    }
}
