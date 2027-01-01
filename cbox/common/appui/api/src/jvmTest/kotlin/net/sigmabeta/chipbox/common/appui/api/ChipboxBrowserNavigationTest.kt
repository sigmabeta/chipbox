package net.sigmabeta.chipbox.common.appui.api

import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import net.sigmabeta.sage.webshell.BrowserHistory
import net.sigmabeta.sage.webshell.ShellNavigation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pins Chipbox's use of SAGE's history bridge: its URLs, the `?api=` override and its history entries. */
class ChipboxBrowserNavigationTest {

    @Test
    fun `a deep link opens its screen and its URL is kept`() {
        val history = FakeHistory("/game/7")
        val shell = RecordingShell()

        chipboxBrowserNavigation(history, AppCapabilities.Default).onShellReady(shell)

        assertEquals(listOf<ShellTarget>(ShellTarget(HOME_TAB_KEY, screenFor(GameDetail(7)))), shell.visited)
        assertEquals("/game/7", history.location)
    }

    @Test
    fun `a screen's URL opens on the tab the shell is showing`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        val shell = RecordingShell()
        bridge.onShellReady(shell)
        bridge.activeTabKey = LIBRARY_TAB_KEY
        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY, screenFor(NowPlaying)), push = true)
        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY), push = true)
        shell.visited.clear()

        history.pop()

        assertEquals(listOf(ShellTarget(LIBRARY_TAB_KEY, NowPlayingScreen)), shell.visited)
    }

    @Test
    fun `an unknown path opens Home and the address bar is rewritten to the root`() {
        val history = FakeHistory("/nowhere")
        val shell = RecordingShell()

        chipboxBrowserNavigation(history, AppCapabilities.Default).onShellReady(shell)

        assertEquals(listOf<ShellTarget>(ShellTarget(HOME_TAB_KEY)), shell.visited)
        assertEquals("/", history.location)
    }

    @Test
    fun `a path the host hides is treated as unknown`() {
        val history = FakeHistory("/settings/errors")
        val shell = RecordingShell()

        chipboxBrowserNavigation(history, AppCapabilities(showErrorLog = false)).onShellReady(shell)

        assertEquals(listOf<ShellTarget>(ShellTarget(HOME_TAB_KEY)), shell.visited)
        assertEquals("/", history.location)
    }

    @Test
    fun `the api override is kept on every URL that is written`() {
        val history = FakeHistory("/library?api=http%3A%2F%2Fdev%3A8080")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        bridge.onShellReady(RecordingShell())

        bridge.onRouteChanged(ShellTarget(SEARCH_TAB_KEY), push = true)

        assertEquals("/search?api=http%3A%2F%2Fdev%3A8080", history.location)
        assertEquals(2, history.entries.size)
    }

    @Test
    fun `a URL without the override is written as is`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        bridge.onShellReady(RecordingShell())

        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY, screenFor(GameDetail(3))), push = true)

        assertEquals("/game/3", history.location)
    }

    @Test
    fun `entries are tagged as Chipbox's, with the number of app entries behind them`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        bridge.onShellReady(RecordingShell())

        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY), push = true)

        assertEquals(
            mapOf<String, Any?>("chipbox" to true, "depth" to 1, "behind" to "/"),
            history.entries.last().state,
        )
    }

    @Test
    fun `a screen with no URL writes no history entry`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        bridge.onShellReady(RecordingShell())

        bridge.onRouteChanged(ShellTarget(HOME_TAB_KEY, HomeTabRoot), push = true)

        assertEquals(1, history.entries.size)
        assertEquals("/", history.location)
    }

    @Test
    fun `Back is the browser's only when an app entry is behind this one`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        bridge.onShellReady(RecordingShell())
        assertFalse(bridge.onBackRequested())

        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY), push = true)

        assertTrue(bridge.onBackRequested())
        assertEquals(1, history.backCalls)
    }

    @Test
    fun `the browser's Back applies the earlier screen without writing a new entry`() {
        val history = FakeHistory("/")
        val bridge = chipboxBrowserNavigation(history, AppCapabilities.Default)
        val shell = RecordingShell()
        bridge.onShellReady(shell)
        bridge.onRouteChanged(ShellTarget(LIBRARY_TAB_KEY), push = true)
        shell.visited.clear()

        history.pop()

        assertEquals(listOf<ShellTarget>(ShellTarget(HOME_TAB_KEY)), shell.visited)
        assertEquals(2, history.entries.size)
        assertNull(history.entries.getOrNull(2))
    }

    private class RecordingShell : ShellNavigation<ShellTarget> {
        val visited = mutableListOf<ShellTarget>()

        override fun navigateTo(route: ShellTarget) {
            visited += route
        }
    }

    /** A session history just detailed enough for the bridge: a stack of entries and a pop-state hook. */
    private class FakeHistory(initialUrl: String) : BrowserHistory {
        data class Entry(val url: String, val state: Map<String, Any?>?)

        val entries = mutableListOf(Entry(initialUrl, null))
        var backCalls = 0
            private set
        private var index = 0
        private val listeners = mutableListOf<() -> Unit>()

        override val initialSearch: String = initialUrl.substringAfter('?', "").let { if (it.isEmpty()) "" else "?$it" }
        override val location: String get() = entries[index].url

        override fun readState(): Map<String, Any?>? = entries[index].state

        override fun push(state: Map<String, Any?>, url: String) {
            while (entries.size > index + 1) entries.removeAt(entries.size - 1)
            entries += Entry(url, state)
            index++
        }

        override fun replace(state: Map<String, Any?>, url: String) {
            entries[index] = Entry(url, state)
        }

        override fun back() {
            backCalls++
        }

        override fun onPopState(listener: () -> Unit) {
            listeners += listener
        }

        /** The browser completing a Back: the previous entry becomes current and `popstate` fires. */
        fun pop() {
            index--
            listeners.forEach { it() }
        }
    }
}
