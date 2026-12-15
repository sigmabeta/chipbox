package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.Navigator
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.sage.appcomm.SageEvent
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins what a tab's event sink ([buildTabSink]) passes up to the app.
 *
 * A tab switch clears the tab being left while it is still on screen for the exit animation, so a
 * root that was under a deep screen composes again there. The Search root then asks to hide the
 * top bar, and that request reaches the app after the arriving tab has reset the chrome, which left
 * Home with no top bar. Chrome belongs to the screen on show, so a tab that is no longer the active
 * one must not change it.
 */
@OptIn(ExperimentalTestApi::class)
class TabSinkTest {

    @Test
    fun `a top bar request from a tab that is no longer active does not reach the app`() = runComposeUiTest {
        val (leaving, arriving) = twoTabNavigators()
        val active = ActiveTabNavigator().apply { navigator = arriving }
        val reached = mutableListOf<SageEvent>()

        sinkFor(leaving, active, reached::add)(ChipboxEvent.RequestTopBarVisibility(visible = false))

        assertEquals(emptyList(), reached)
    }

    @Test
    fun `a top bar request from the active tab reaches the app`() = runComposeUiTest {
        val (tab, _) = twoTabNavigators()
        val active = ActiveTabNavigator().apply { navigator = tab }
        val reached = mutableListOf<SageEvent>()
        val hide = ChipboxEvent.RequestTopBarVisibility(visible = false)

        sinkFor(tab, active, reached::add)(hide)

        assertEquals(listOf<SageEvent>(hide), reached)
    }

    @Test
    fun `a snackbar from a tab that is no longer active still reaches the app`() = runComposeUiTest {
        val (leaving, arriving) = twoTabNavigators()
        val active = ActiveTabNavigator().apply { navigator = arriving }
        val reached = mutableListOf<SageEvent>()
        val snackbar = SageEvent.ShowSnackbar(message = "Scan finished", withDismissAction = true, source = "test")

        sinkFor(leaving, active, reached::add)(snackbar)

        assertEquals(listOf<SageEvent>(snackbar), reached)
    }

    private fun sinkFor(
        navigator: Navigator,
        active: ActiveTabNavigator,
        outerSink: (SageEvent) -> Unit,
    ): (SageEvent) -> Unit = buildTabSink(
        navigator = navigator,
        activeTabNavigator = active,
        outerSink = outerSink,
        appActionSink = { },
        navigationObserver = null,
        browserNavigation = null,
        notifyPopped = { },
        capabilities = AppCapabilities(),
    )

    /** Two real Voyager Navigators, as two tabs' `TabNavigatorContent` would hold. */
    private fun ComposeUiTest.twoTabNavigators(): Pair<Navigator, Navigator> {
        lateinit var first: Navigator
        lateinit var second: Navigator
        setContent {
            Navigator(RootScreen("first")) { first = it }
            Navigator(RootScreen("second")) { second = it }
        }
        waitForIdle()
        return first to second
    }

    private class RootScreen(private val name: String) : Screen {
        override val key: ScreenKey = name

        @Composable
        override fun Content() = Text(name)
    }
}
