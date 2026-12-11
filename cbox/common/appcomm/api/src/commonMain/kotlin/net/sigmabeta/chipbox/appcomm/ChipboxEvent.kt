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
     * Ask the host to show or hide the bottom mini-player. A request, not a command — the
     * collector decides whether to honour it (e.g. a screen that already pinned the
     * mini-player in a particular state can ignore this).
     */
    data class RequestMiniPlayerVisibility(val visible: Boolean) : ChipboxEvent()

    /**
     * Ask the host to show or hide the app-level top bar. Same semantics as
     * [RequestMiniPlayerVisibility]: a request the collector decides whether to honour.
     * Screens that want to embed their own header (Search's in-screen search bar,
     * NowPlaying's swipe-down chevron) emit `visible = false` on entry; on screen change
     * the per-screen scaffold resets chrome to default, so screens don't have to emit a
     * `true` on exit.
     */
    data class RequestTopBarVisibility(val visible: Boolean) : ChipboxEvent()
}
