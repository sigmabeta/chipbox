package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.home.Home
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.ui.MapStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins which handler of the app-level sink ([buildOuterSink]) each event reaches.
 *
 * The sink dispatches over [SageEvent], which is open, so its `when` cannot be exhaustive and has an
 * `else` that only logs. A [ChipboxEvent] the sink forgot would fall into that `else` silently.
 * [expectedHandler] is an exhaustive `when` over [ChipboxEvent], so a new subclass does not compile
 * here until someone names the handler it must reach. [everyChipboxEvent] is checked against
 * `ChipboxEvent`'s sealed subclasses, so the new subclass must also get an instance there, and the
 * dispatch test then proves that instance reaches its handler.
 *
 * JVM-only because that check uses kotlin-reflect.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OuterSinkTest {

    /** The handler every [ChipboxEvent] must reach. Exhaustive: a new subclass fails to compile. */
    private fun expectedHandler(event: ChipboxEvent): String = when (event) {
        is ChipboxEvent.NavigateTo -> "navigateTo"

        is ChipboxEvent.OpenUrl -> "openUrl"

        ChipboxEvent.PickFolder -> "snackbar"

        is ChipboxEvent.CopyToClipboard -> "copyToClipboard+snackbar"

        // Applies to the screen that asked (its own sink); from outside a screen it is only logged.
        is ChipboxEvent.RequestMiniPlayerVisibility -> "unhandled"
    }

    /** One instance of every [ChipboxEvent] subclass; [expectedHandler] names each one's handler. */
    private val everyChipboxEvent: List<ChipboxEvent> = listOf(
        ChipboxEvent.NavigateTo(Home),
        ChipboxEvent.OpenUrl("https://example.com"),
        ChipboxEvent.PickFolder,
        ChipboxEvent.CopyToClipboard(label = "Path", text = "/music"),
        ChipboxEvent.RequestMiniPlayerVisibility(visible = false),
    )

    @Test
    fun `the event table has an instance of every ChipboxEvent subclass`() {
        assertEquals(
            ChipboxEvent::class.sealedSubclasses.map { it.qualifiedName }.toSet(),
            everyChipboxEvent.map { it::class.qualifiedName }.toSet(),
        )
    }

    @Test
    fun `every chipbox event reaches the handler named for it`() {
        everyChipboxEvent.forEach { event ->
            assertEquals(listOf(expectedHandler(event)), dispatch(event), "for $event")
        }
    }

    @Test
    fun `SAGE's back event pops`() {
        assertEquals(listOf("navigateBack"), dispatch(SageEvent.NavigateBack(source = "Test")))
    }

    @Test
    fun `SAGE's snackbar event shows its message`() {
        val handled = dispatch(SageEvent.ShowSnackbar("Saved", withDismissAction = true, source = "Test"))

        assertEquals(listOf("snackbar"), handled)
        assertEquals("Saved", lastSnackbarMessage)
    }

    @Test
    fun `a clipboard copy shows the message resolved from the string table`() {
        dispatch(ChipboxEvent.CopyToClipboard(label = "Path", text = "/music"))

        assertEquals("Path copied to clipboard", lastSnackbarMessage)
    }

    @Test
    fun `SAGE's UI chrome events toggle the shell chrome state`() {
        assertEquals(listOf("showUiChrome"), dispatch(SageEvent.ShowUiChrome))
        assertEquals(listOf("hideUiChrome"), dispatch(SageEvent.HideUiChrome))
    }

    @Test
    fun `a SAGE event chipbox does not act on is logged as unhandled`() {
        assertEquals(listOf("unhandled"), dispatch(SageEvent.HideTopBar))
    }

    private var lastSnackbarMessage: String? = null

    /** Sends [event] through a sink whose callbacks record their names; returns what was hit. */
    private fun dispatch(event: SageEvent): List<String> {
        val hits = mutableListOf<String>()
        runTest(UnconfinedTestDispatcher()) {
            val snackbarHostState = SnackbarHostState()
            val sink = buildOuterSink(
                snackbarHostState = snackbarHostState,
                snackbarScope = backgroundScope,
                // A host that does not manage its library answers PickFolder with a snackbar.
                capabilities = AppCapabilities(canManageLibrary = false),
                stringProvider = MapStringProvider(
                    mapOf(
                        ChipboxStringId.APPUI_SERVER_MANAGED_LIBRARY to "Managed by the server",
                        ChipboxStringId.APPUI_SNACKBAR_COPIED_TO_CLIPBOARD to "%1\$s copied to clipboard",
                    ),
                ),
                onNavigateTo = { hits += "navigateTo" },
                onNavigateBack = { hits += "navigateBack" },
                onOpenUrl = { hits += "openUrl" },
                onCopyToClipboard = { _, _ -> hits += "copyToClipboard" },
                onShowUiChrome = { hits += "showUiChrome" },
                onHideUiChrome = { hits += "hideUiChrome" },
                onUnhandled = { hits += "unhandled" },
            )

            sink(event)

            snackbarHostState.currentSnackbarData?.let { data ->
                lastSnackbarMessage = data.visuals.message
                if (hits.isEmpty()) hits += "snackbar" else hits[hits.lastIndex] += "+snackbar"
            }
        }
        return hits
    }
}
