package net.sigmabeta.chipbox.appcomm

import net.sigmabeta.sage.appcomm.SageEvent

/**
 * The one-shot effects only chipbox has. Back navigation and snackbars are SAGE's
 * ([SageEvent.NavigateBack], [SageEvent.ShowSnackbar]); a screen's event stream carries both kinds,
 * typed as [SageEvent].
 */
sealed class ChipboxEvent : SageEvent() {
    /** Push the screen for [destination], a route key from a feature's `:api` (see `screenFor`). */
    data class NavigateTo(val destination: Any) : ChipboxEvent()
    data class OpenUrl(val url: String) : ChipboxEvent()
    data object PickFolder : ChipboxEvent()
    data class CopyToClipboard(
        val label: String,
        val text: String,
    ) : ChipboxEvent()

    /**
     * Ask the host to show or hide the bottom mini-player while the emitting screen is on top
     * (Home hides it while its own now-playing card is in view). The shell applies it to that
     * screen only, so leaving the screen restores the default without a `true` on exit.
     */
    data class RequestMiniPlayerVisibility(val visible: Boolean) : ChipboxEvent()
}
