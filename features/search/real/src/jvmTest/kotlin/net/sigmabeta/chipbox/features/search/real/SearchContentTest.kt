package net.sigmabeta.chipbox.features.search.real

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.collections.immutable.persistentListOf
import net.sigmabeta.chipbox.strings.api.LocalChipboxStringProvider
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pins what the search field does with the query it is given, through the real screen. */
@OptIn(ExperimentalTestApi::class)
class SearchContentTest {

    @Test
    fun `typing into a query set from outside lands at its end`() = runComposeUiTest {
        // Regression: coming back to search with a query already in the box put the cursor at
        // the start, so the next keystroke was inserted before the existing text.
        val received = mutableListOf<SearchAction>()

        setContent {
            CompositionLocalProvider(LocalChipboxStringProvider provides FakeStringProvider.ids()) {
                SearchContent(
                    listItems = persistentListOf(),
                    query = "chrono",
                    showDebug = false,
                    actionSink = ActionSink { received += it as SearchAction },
                )
            }
        }

        onNode(hasSetTextAction()).performTextInput("x")

        assertEquals(listOf<SearchAction>(SearchAction.QueryChanged("chronox")), received)
    }
}
