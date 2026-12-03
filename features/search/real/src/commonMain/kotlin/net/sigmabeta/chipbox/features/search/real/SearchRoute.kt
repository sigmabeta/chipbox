package net.sigmabeta.chipbox.features.search.real

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun SearchRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Hide the app top bar — the in-screen search bar replaces it. The next screen's
    // scaffold resets chrome to default, so no `true` is emitted on disposal here.
    LaunchedEffect(Unit) {
        onEvent(ChipboxEvent.RequestTopBarVisibility(visible = false))
    }

    val viewModel: SearchViewModel = metroViewModel()
    LaunchedEffect(viewModel) {
        viewModel.events.collect(onEvent)
    }

    val actual by viewModel.uiStateActual.collectAsState()
    val raw by viewModel.state.collectAsState()
    val showDebug by viewModel.showDebug.collectAsState()

    SearchContent(
        listItems = actual.listItems,
        query = raw.query,
        showDebug = showDebug,
        actionSink = viewModel,
        modifier = modifier,
    )
}
