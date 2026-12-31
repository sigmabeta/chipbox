package net.sigmabeta.chipbox.common.appui.api

import cafe.adriel.voyager.core.screen.Screen
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.folderpicker.FolderPicker
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.library.Library
import net.sigmabeta.chipbox.features.managelibrary.ManageLibrary
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.rescanstatus.RescanStatus
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.library.screens.LibraryScreenEvent
import net.sigmabeta.sage.ui.tabshell.ShellNavigator
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Pins what a screen's event sink ([buildScreenSink]) does itself and what it passes up to the app,
 * and how a route maps back to the route key telemetry and the URL codec name it by.
 */
class ScreenSinkTest {
    private val navigator = RecordingNavigator()
    private val reached = mutableListOf<SageEvent>()
    private val observed = mutableListOf<Any>()
    private val miniPlayer = mutableListOf<Boolean>()

    private fun sink(capabilities: AppCapabilities = AppCapabilities()) = buildScreenSink(
        navigator = navigator,
        host = ChipboxShellHost(
            outerSink = reached::add,
            capabilities = capabilities,
            navigationObserver = observed::add,
            navigatorRef = ShellNavigatorRef(),
        ),
        onMiniPlayerVisibility = miniPlayer::add,
    )

    @Test
    fun `a feature route is pushed onto the active tab and observed`() {
        sink()(ChipboxEvent.NavigateTo(GameDetail(42)))

        assertEquals(listOf<Screen>(screenFor(GameDetail(42))), navigator.pushed)
        assertEquals(listOf<Any>(GameDetail(42)), observed)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `SAGE's library screens open Chipbox's own routes`() {
        val sink = sink()
        sink(LibraryScreenEvent.OpenFolderPicker)
        sink(LibraryScreenEvent.OpenScanStatus)
        sink(LibraryScreenEvent.OpenEntry(42L))

        val opened = listOf<Any>(FolderPicker, RescanStatus, GameDetail(42))
        assertEquals<List<Screen>>(opened.map(::screenFor), navigator.pushed)
        assertEquals(opened, observed)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `a tab root route selects its tab instead of pushing a copy`() {
        sink()(ChipboxEvent.NavigateTo(Library))

        assertEquals(listOf(ShellTarget(LIBRARY_TAB_KEY)), navigator.navigatedTo)
        assertEquals(emptyList(), navigator.pushed)
    }

    @Test
    fun `a route the host hides is neither opened nor observed`() {
        sink(AppCapabilities(canManageLibrary = false))(ChipboxEvent.NavigateTo(ManageLibrary))

        assertEquals(emptyList(), navigator.pushed)
        assertEquals(emptyList(), observed)
    }

    @Test
    fun `a back request runs the shell's Back policy`() {
        sink()(SageEvent.NavigateBack(source = "Test"))

        assertEquals(1, navigator.backs)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `a mini-player request applies to the screen and does not reach the app`() {
        sink()(ChipboxEvent.RequestMiniPlayerVisibility(visible = false))

        assertEquals(listOf(false), miniPlayer)
        assertEquals(emptyList(), reached)
    }

    @Test
    fun `anything else reaches the app`() {
        val snackbar = SageEvent.ShowSnackbar(message = "Scan finished", withDismissAction = true, source = "test")

        sink()(snackbar)

        assertEquals(listOf<SageEvent>(snackbar), reached)
    }

    @Test
    fun `a route names its tab root or pushed screen by route key`() {
        assertEquals(Library, ShellTarget(LIBRARY_TAB_KEY).destination())
        assertEquals(GameDetail(7), ShellTarget(HOME_TAB_KEY, screenFor(GameDetail(7))).destination())
        assertEquals(NowPlaying, ShellTarget(SEARCH_TAB_KEY, NowPlayingScreen).destination())
        assertNull(ShellTarget(HOME_TAB_KEY, HomeTabRoot).destination())
    }

    @Test
    fun `a route key carries the tab and, above its root, the screen`() {
        assertEquals("LibraryTab", ShellTarget(LIBRARY_TAB_KEY).routeKey())
        assertEquals("LibraryTab/GameDetail:42", ShellTarget(LIBRARY_TAB_KEY, screenFor(GameDetail(42))).routeKey())
    }

    private class RecordingNavigator : ShellNavigator {
        val pushed = mutableListOf<Screen>()
        val navigatedTo = mutableListOf<ShellTarget>()
        var backs = 0

        override fun push(screen: Screen) {
            pushed += screen
        }

        override fun pop(): Boolean = false

        override fun back() {
            backs++
        }

        override fun selectTab(key: String) = Unit

        override fun navigateTo(target: ShellTarget) {
            navigatedTo += target
        }

        override val route: ShellTarget = ShellTarget(HOME_TAB_KEY)

        override val canPop: Boolean = false
    }
}
