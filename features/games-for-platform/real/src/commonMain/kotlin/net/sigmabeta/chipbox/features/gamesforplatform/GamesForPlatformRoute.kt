package net.sigmabeta.chipbox.features.gamesforplatform

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun GamesForPlatformRoute(
    platform: Platform,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel =
        assistedMetroViewModel<GamesForPlatformViewModel, GamesForPlatformViewModel.Factory> {
            create(platform)
        }
    ChipboxListEntry(viewModel, onEvent, modifier)
}
