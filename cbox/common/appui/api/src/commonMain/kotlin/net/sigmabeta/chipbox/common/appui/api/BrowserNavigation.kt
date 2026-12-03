package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.staticCompositionLocalOf

/** The three top-level tabs of the shared shell. */
enum class ShellTab { HOME, LIBRARY, SEARCH }

/**
 * A location the shell can be driven to from outside its own event sinks — today only by the
 * browser's `popstate`/deep-link handling. [Tab] selects a tab (clearing the outgoing tab's deep
 * stack, exactly like tapping it); [Deep] pushes or pops a feature route in the active tab.
 */
sealed interface ShellTarget {
    data class Tab(val tab: ShellTab) : ShellTarget
    data class Deep(val destination: Any) : ShellTarget
}

/**
 * The shell's side of the browser bridge, over [ShellTarget]. The host holds this after `onShellReady`
 * and calls it when the browser changes the URL; `navigateTo` is the only way in, so the shell decides
 * whether a target is a tab switch, a pop within the active stack, or a push.
 */
typealias ShellNavigation = net.sigmabeta.sage.webshell.ShellNavigation<ShellTarget>

/**
 * Web-only browser-history seam, SAGE's `BrowserNavigation` over [ShellTarget]: the shell reports its
 * navigation to the host (`onRouteChanged`), and the host drives the shell when the browser's
 * Back/Forward buttons change the URL. Desktop and Android pass null (the default) and are unchanged.
 * The contract is documented on SAGE's interface; in short, `onShellReady` applies the initial URL,
 * `onRouteChanged(push = true)` is a forward navigation and `push = false` an in-app pop, and
 * `onBackRequested` returning true means the host owns Back through browser history.
 */
typealias BrowserNavigation = net.sigmabeta.sage.webshell.BrowserNavigation<ShellTarget>

internal val LocalBrowserNavigation = staticCompositionLocalOf<BrowserNavigation?> { null }
