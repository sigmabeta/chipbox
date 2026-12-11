package net.sigmabeta.chipbox.common.ui.list.api

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalTitleBarController
import net.sigmabeta.sage.ui.composables.Content
import net.sigmabeta.sage.ui.list.AdaptiveListScreen
import net.sigmabeta.sage.ui.list.fromDp
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.list.ListViewModel
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.ui.voyager.ScreenLifecycleEffect

@Composable
fun ChipboxListEntry(
    viewModel: ChipboxListViewModel<*>,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showDebug by viewModel.showDebug.collectAsState()
    ChipboxListEntry(viewModel as ListViewModel<*>, onEvent, modifier, showDebug)
}

/**
 * [ChipboxListEntry] for a ViewModel taken straight from SAGE's [ListViewModel], such as SAGE's
 * component-library one, which has no [ChipboxListViewModel.showDebug]: [showDebug] is passed in.
 */
@Composable
fun ChipboxListEntry(
    viewModel: ListViewModel<*>,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
    showDebug: Boolean = false,
) {
    LaunchedEffect(viewModel) {
        viewModel.uiEvents.collect(onEvent)
    }

    ScreenLifecycleEffect(viewModel)

    val state by viewModel.uiStateActual.collectAsState()

    val titleBarController = LocalTitleBarController.current
    LaunchedEffect(state.title) {
        titleBarController.set(state.title)
    }

    // chipbox sizes the layout from the content area it is given (inside the nav rail and insets),
    // not the window, so it measures that width and passes the class on.
    BoxWithConstraints(modifier = modifier) {
        AdaptiveListScreen(
            state = state,
            actionSink = viewModel,
            showDebug = showDebug,
            widthClass = WidthClass.fromDp(maxWidth),
            sideMargin = SIDE_MARGIN_DEFAULT,
            modifier = Modifier,
            itemContent = { model, sink, debug, mod, pad -> model.Content(sink, debug, mod, pad) },
        )
    }
}

private val SIDE_MARGIN_DEFAULT = 16.dp
