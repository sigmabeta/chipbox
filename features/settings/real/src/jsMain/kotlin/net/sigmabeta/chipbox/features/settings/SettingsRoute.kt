package net.sigmabeta.chipbox.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.sage.appcomm.SageEvent

// JS is an enforcement-only purity target with no folder picker (and no runtime DI graph), so the
// actual wires the view model + shared settings entry and forwards every other event unchanged.
@Composable
actual fun SettingsRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier,
) {
    val viewModel: SettingsViewModel = metroViewModel()
    val routedOnEvent: (SageEvent) -> Unit = { event ->
        routeSettingsEvent(event, onEvent)
    }
    SageSettingsEntry(viewModel, routedOnEvent, modifier)
}
