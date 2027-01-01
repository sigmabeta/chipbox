package net.sigmabeta.chipbox.common.appui.api

import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.webroutes.ChipboxTab
import net.sigmabeta.chipbox.webroutes.ChipboxTarget
import net.sigmabeta.chipbox.webroutes.RouteUrl
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import net.sigmabeta.sage.webshell.BrowserHistory
import net.sigmabeta.sage.webshell.BrowserHistoryBridge
import net.sigmabeta.sage.webshell.BrowserNavigation
import net.sigmabeta.sage.webshell.ShellNavigation
import net.sigmabeta.sage.webshell.preserveQueryParameter

/** Marks the history entries Chipbox wrote. **Stored in browser history:** a rename orphans open tabs' entries. */
internal const val HISTORY_STATE_TAG = "chipbox"

/** The dev server base-URL override (`RemoteRepository.resolveBaseUrl` reads it); kept on every URL written. */
internal const val API_OVERRIDE_PARAMETER = "api"

/**
 * The browser-history bridge for the web shell (ADR-0003: Voyager routes are mirrored into browser
 * URLs): SAGE's [BrowserHistoryBridge] over the tab shell's [ShellTarget], with Chipbox's route codec
 * ([RouteUrl], which applies the host's capabilities).
 *
 * - A path the codec does not know, or the host hides, falls back to the Home tab and the address bar
 *   is rewritten to `/`.
 * - A screen's URL names no tab, so a decoded screen opens on the tab the shell is showing (Home at
 *   startup). [ChipboxAppUi] keeps [activeTabKey] current from the shell's route reports.
 * - `?api=` is not a route argument, [RouteUrl.decode] ignores it, and it is kept on every URL the
 *   bridge writes, so a refresh keeps pointing at the same API origin.
 * - Entries are tagged `{chipbox: true, depth: n, behind: ...}`; `behind` is the address behind the entry.
 */
class ChipboxBrowserNavigation internal constructor(
    history: BrowserHistory,
    capabilities: AppCapabilities,
) : BrowserNavigation<ShellTarget> {
    /** The tab the shell is showing; decoded screens open there. */
    internal var activeTabKey: String = HOME_TAB_KEY

    private val bridge = BrowserHistoryBridge(
        history = history,
        stateTag = HISTORY_STATE_TAG,
        encode = ::encodeTarget,
        decode = { path -> decodeTarget(path, capabilities, activeTabKey) },
        fallback = ShellTarget(HOME_TAB_KEY),
        decorate = preserveQueryParameter(API_OVERRIDE_PARAMETER, history.initialSearch),
    )

    override fun onShellReady(shell: ShellNavigation<ShellTarget>) = bridge.onShellReady(shell)

    override fun onRouteChanged(route: ShellTarget, push: Boolean) = bridge.onRouteChanged(route, push)

    override fun onBackRequested(): Boolean = bridge.onBackRequested()

    override fun onShellDisposed() = bridge.onShellDisposed()
}

/**
 * The web host's [ChipboxBrowserNavigation] over [history] (`WindowHistory` on the web), for a host
 * exposing [capabilities].
 */
fun chipboxBrowserNavigation(history: BrowserHistory, capabilities: AppCapabilities): ChipboxBrowserNavigation =
    ChipboxBrowserNavigation(history, capabilities)

internal fun encodeTarget(target: ShellTarget): String? = when (val screen = target.screen) {
    null -> RouteUrl.encode(ChipboxTarget.Tab(chipboxTabFor(target.tabKey)))
    is DestinationScreen -> RouteUrl.encode(ChipboxTarget.Deep(screen.destination))
    else -> null
}

internal fun decodeTarget(path: String, capabilities: AppCapabilities, activeTabKey: String): ShellTarget? =
    RouteUrl.decode(path, capabilities)?.toShellTarget(activeTabKey)

/**
 * The shell target for a decoded [ChipboxTarget]: a tab selects its tab, and a pushed screen opens
 * on [activeTabKey] (the tab the shell is showing; Home at startup). The browser history bridge
 * passes the active tab; the native hosts' launch links use the default, so they always open a
 * pushed screen on Home, even when another tab is showing. Shared so both land on the same screen.
 */
fun ChipboxTarget.toShellTarget(activeTabKey: String = HOME_TAB_KEY): ShellTarget = when (this) {
    is ChipboxTarget.Tab -> ShellTarget(tabKeyFor(tab))

    is ChipboxTarget.Deep -> {
        val tabKey = tabKeyFor(destination)
        if (tabKey != null) ShellTarget(tabKey) else ShellTarget(activeTabKey, screenFor(destination))
    }
}

private fun chipboxTabFor(tabKey: String): ChipboxTab = when (tabKey) {
    LIBRARY_TAB_KEY -> ChipboxTab.LIBRARY
    SEARCH_TAB_KEY -> ChipboxTab.SEARCH
    else -> ChipboxTab.HOME
}

private fun tabKeyFor(tab: ChipboxTab): String = when (tab) {
    ChipboxTab.HOME -> HOME_TAB_KEY
    ChipboxTab.LIBRARY -> LIBRARY_TAB_KEY
    ChipboxTab.SEARCH -> SEARCH_TAB_KEY
}
