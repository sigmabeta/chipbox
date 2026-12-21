package net.sigmabeta.chipbox.features.settings

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalScreenTitleReporter
import net.sigmabeta.chipbox.features.componentlibrary.ComponentLibrary
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.ui.list.fromDp
import net.sigmabeta.sage.ui.settings.SageSettingsContent
import net.sigmabeta.sage.ui.settings.SageSettingsEvent
import net.sigmabeta.sage.ui.voyager.ScreenLifecycleEffect

/**
 * Shared entry for the settings route: reports the screen title, wires the screen lifecycle,
 * collects the ViewModel's one-shot events and renders SAGE's shared settings host. The list
 * width is measured from the content area the shell gives it (inside the nav rail and insets),
 * matching how Chipbox lays out every other list screen.
 */
@Composable
internal fun SageSettingsEntry(
    viewModel: SettingsViewModel,
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(viewModel) {
        viewModel.uiEvents.collect(onEvent)
    }

    ScreenLifecycleEffect(viewModel)

    val state by viewModel.uiStateActual.collectAsState()
    LocalScreenTitleReporter.current.Report(state.title)

    BoxWithConstraints(modifier = modifier) {
        SageSettingsContent(
            state = state,
            actionSink = viewModel,
            widthClass = WidthClass.fromDp(maxWidth),
            modifier = Modifier,
        )
    }
}

/** Maps the shared settings screen's one-shot events to Chipbox destinations. */
internal fun routeSettingsEvent(
    event: SageEvent,
    onEvent: (SageEvent) -> Unit,
    pickFolderDestination: Any? = null,
) {
    when (event) {
        ChipboxEvent.PickFolder -> if (pickFolderDestination != null) {
            onEvent(ChipboxEvent.NavigateTo(pickFolderDestination))
        } else {
            onEvent(event)
        }

        SageSettingsEvent.OpenComponentLibrary -> onEvent(ChipboxEvent.NavigateTo(ComponentLibrary))

        else -> onEvent(event)
    }
}
