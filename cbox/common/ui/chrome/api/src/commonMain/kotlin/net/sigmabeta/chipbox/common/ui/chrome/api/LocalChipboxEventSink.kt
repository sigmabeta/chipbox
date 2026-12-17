package net.sigmabeta.chipbox.common.ui.chrome.api

import androidx.compose.runtime.staticCompositionLocalOf
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.sage.appcomm.SageEvent

/**
 * Per-screen sink for [ChipboxEvent]s emitted by feature ViewModels. The app shell provides one
 * around every screen: `NavigateTo`/`NavigateBack` drive the navigation shell, chrome requests apply
 * to that screen, and system events (snackbar/clipboard/openUrl/picker) bubble to the app-level
 * handler. Consumed inside the Voyager `Screen` wrappers that adapt each feature's
 * `XxxRoute(onEvent)` to the parameter-free `Screen.Content()` contract.
 */
val LocalChipboxEventSink = staticCompositionLocalOf<(SageEvent) -> Unit> {
    error("LocalChipboxEventSink not provided")
}
