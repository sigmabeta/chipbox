package net.sigmabeta.chipbox.common.ui.freeform.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalTitleBarController
import net.sigmabeta.sage.ui.voyager.ScreenLifecycleEffect
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.appcomm.SageEvent

@Composable
fun <Model> ChipboxFreeformEntry(
    viewModel: ChipboxFreeformViewModel<*, Model>,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (model: Model, actionSink: ActionSink, showDebug: Boolean, modifier: Modifier) -> Unit,
) {
    LaunchedEffect(viewModel) {
        viewModel.events.collect(onEvent)
    }

    ScreenLifecycleEffect(viewModel)

    val state by viewModel.uiStateActual.collectAsState()
    val showDebug by viewModel.showDebug.collectAsState()

    val titleBarController = LocalTitleBarController.current
    LaunchedEffect(state.title) {
        titleBarController.set(state.title)
    }

    content(state.content, viewModel, showDebug, modifier)
}
