package net.sigmabeta.chipbox.common.appui.api

import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.webroutes.ChipboxTab
import net.sigmabeta.chipbox.webroutes.ChipboxTarget
import net.sigmabeta.chipbox.webroutes.RouteUrl
import net.sigmabeta.sage.webshell.BrowserHistory
import net.sigmabeta.sage.webshell.BrowserHistoryBridge
import net.sigmabeta.sage.webshell.preserveQueryParameter

/** Marks the history entries Chipbox wrote. **Stored in browser history:** a rename orphans open tabs' entries. */
internal const val HISTORY_STATE_TAG = "chipbox"

/** The dev server base-URL override (`RemoteRepository.resolveBaseUrl` reads it); kept on every URL written. */
internal const val API_OVERRIDE_PARAMETER = "api"

/**
 * The browser-history bridge for the web shell (ADR-0003: Voyager routes are mirrored into browser
 * URLs): SAGE's [BrowserHistoryBridge] with Chipbox's route codec ([RouteUrl], which applies the
 * host's [capabilities]).
 *
 * - A path the codec does not know, or the host hides, falls back to the Home tab and the address bar
 *   is rewritten to `/`.
 * - `?api=` is not a route argument, [RouteUrl.decode] ignores it, and it is kept on every URL the
 *   bridge writes, so a refresh keeps pointing at the same API origin.
 * - Entries are tagged `{chipbox: true, depth: n}`, as earlier versions wrote them.
 *
 * @param history the browser's history; `WindowHistory` on the web.
 */
fun chipboxBrowserNavigation(history: BrowserHistory, capabilities: AppCapabilities): BrowserNavigation =
    BrowserHistoryBridge(
        history = history,
        stateTag = HISTORY_STATE_TAG,
        encode = ::encodeTarget,
        decode = { path -> decodeTarget(path, capabilities) },
        fallback = ShellTarget.Tab(ShellTab.HOME),
        decorate = preserveQueryParameter(API_OVERRIDE_PARAMETER, history.initialSearch),
    )

internal fun encodeTarget(target: ShellTarget): String? = when (target) {
    is ShellTarget.Tab -> RouteUrl.encode(ChipboxTarget.Tab(target.tab.toChipboxTab()))
    is ShellTarget.Deep -> RouteUrl.encode(ChipboxTarget.Deep(target.destination))
}

internal fun decodeTarget(path: String, capabilities: AppCapabilities): ShellTarget? =
    when (val decoded = RouteUrl.decode(path, capabilities)) {
        is ChipboxTarget.Tab -> ShellTarget.Tab(decoded.tab.toShellTab())
        is ChipboxTarget.Deep -> ShellTarget.Deep(decoded.destination)
        null -> null
    }

private fun ShellTab.toChipboxTab(): ChipboxTab = when (this) {
    ShellTab.HOME -> ChipboxTab.HOME
    ShellTab.LIBRARY -> ChipboxTab.LIBRARY
    ShellTab.SEARCH -> ChipboxTab.SEARCH
}

private fun ChipboxTab.toShellTab(): ShellTab = when (this) {
    ChipboxTab.HOME -> ShellTab.HOME
    ChipboxTab.LIBRARY -> ShellTab.LIBRARY
    ChipboxTab.SEARCH -> ShellTab.SEARCH
}
