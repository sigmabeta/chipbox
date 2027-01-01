package net.sigmabeta.chipbox.features.nowplaying.real

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.NameCaptionValueListModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pressing the setlist pane's playlist row when it is partly scrolled off the top leaves the list
 * where it is, while keyboard focus still scrolls it fully into view.
 */
@OptIn(ExperimentalTestApi::class)
class NowPlayingSetlistPressedRowTest {

    @Test
    fun `pressing the partly hidden playlist row leaves the list still and tab shows it`() = runComposeUiTest {
        val listState = LazyListState()
        val model = NowPlayingModel.Empty.copy(
            setlistAddToPlaylistLabel = "Add to Playlist",
            canAddSetlistToPlaylist = true,
            setlist = List(6) { index ->
                NameCaptionValueListModel(
                    dataId = index.toLong(),
                    name = "Track $index",
                    caption = "Game",
                    value = "1:00",
                    clickAction = SageAction.Noop,
                )
            },
        )
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme {
                    Column {
                        Box(Modifier.size(24.dp).testTag(BEFORE_TAG).clickable {})
                        NowPlayingSetlist(
                            model = model,
                            actionSink = NoOpSink,
                            listState = listState,
                            modifier = Modifier.size(400.dp),
                        )
                    }
                }
            }
        }
        waitForIdle()
        val fullHeight = bounds(ROW_TAG).height

        onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
            val _ = scrollBy(0f, SCROLL_OFFSET)
        }
        waitForIdle()

        val list = onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        val row = bounds(ROW_TAG)
        assertTrue(
            row.top == list.top && row.height < fullHeight && row.bottom > list.top,
            "the playlist row is partly off the top: $row in $list (full height $fullHeight)",
        )
        val before = row

        onNodeWithTag(ROW_TAG).performMouseInput { click(Offset(20f, 20f)) }
        waitForIdle()

        onNodeWithTag(ROW_TAG).assertIsFocused()
        assertEquals(before, bounds(ROW_TAG), "a mouse press leaves the list still")

        key(Key.Tab, shift = true)
        onNodeWithTag(BEFORE_TAG).assertIsFocused()
        key(Key.Tab)

        onNodeWithTag(ROW_TAG).assertIsFocused()
        val shown = bounds(ROW_TAG)
        assertTrue(
            shown.top >= list.top && shown.bottom <= list.bottom,
            "tab scrolls the row into view: $shown in $list",
        )
    }

    private fun ComposeUiTest.bounds(tag: String): Rect =
        onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun ComposeUiTest.key(key: Key, shift: Boolean = false) {
        onRoot().performKeyInput {
            if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
        }
        waitForIdle()
    }

    private object NoOpSink : ActionSink {
        override fun sendAction(action: SageAction) = Unit
    }

    private companion object {
        const val BEFORE_TAG = "before-setlist"
        const val ROW_TAG = NOW_PLAYING_SETLIST_ADD_PLAYLIST_TAG
        const val SCROLL_OFFSET = 20f
    }
}
