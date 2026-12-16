package net.sigmabeta.chipbox.uitest

import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import kotlin.test.Test
import net.sigmabeta.chipbox.common.playerstatus.api.PLAYER_STATUS_TAG
import net.sigmabeta.chipbox.features.search.Search
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.uitest.harness.ImeState
import net.sigmabeta.chipbox.uitest.harness.imeState
import net.sigmabeta.chipbox.uitest.harness.testWindowHasFocus
import net.sigmabeta.sage.components.GridImageListModel
import net.sigmabeta.sage.components.SectionHeaderListModel
import net.sigmabeta.sage.list.WidthClass
import org.junit.Assume.assumeTrue

/**
 * Device-only proof that the shell lays the mini-player and bottom navigation above the real soft
 * keyboard, leaving the content visible above them. Desktop's JVM UI tests cannot see IME insets,
 * so this lives in `androidDeviceTest` and runs against the real IME.
 */
@OptIn(ExperimentalTestApi::class)
class KeyboardOverlayTest {
    @Test
    fun keyboardSitsBelowMiniPlayerAndTabs() = runChipboxUiTest {
        assumeTrue(
            "Needs the compact phone layout (bottom bar); this run is $layoutWidthDp.dp wide",
            layoutWidthClass == WidthClass.COMPACT,
        )
        openSearchWithKeyboardAndResults()
        assertKeyboardClearance(imeState())
    }

    private fun ChipboxUiTest.openSearchWithKeyboardAndResults() {
        startAtScreen(Search)
        val track = libraryTracks().first()
        startFromSession(
            session = Session(type = SessionType.ALL_TRACKS, contentId = 0L),
            track = track,
            playbackState = PlayerState.PLAYING,
        )
        waitForContent(track.title)
        waitForContent(EMPTY_PROMPT)

        awaitWindowFocus()
        composeTest.onNode(hasSetTextAction()).performTouchInput { click() }
        awaitImeSettled("tapping the search field")

        typeSearch(RESULT_QUERY)
        waitForContent(RESULT_TITLE)
        awaitImeSettled("typing a search query")
        composeTest.waitForIdle()
    }

    private fun ChipboxUiTest.assertKeyboardClearance(ime: ImeState) {
        check(ime.imeVisible && ime.imeBottom > 0) {
            "Expected the soft keyboard to be visible below the content, but got $ime"
        }

        val miniRect = boundsOf(hasTestTag(PLAYER_STATUS_TAG), "mini-player")
        val fieldRect = boundsOf(hasSetTextAction(), "search field")
        val headerRect = boundsOf(
            hasTestTag(SectionHeaderListModel::class.simpleName!!) and hasAnyDescendant(hasText(RESULT_HEADER)),
            "search result section header",
        )
        val resultRect = boundsOf(
            hasTestTag(GridImageListModel::class.simpleName!!) and
                (hasText(RESULT_TITLE) or hasAnyDescendant(hasText(RESULT_TITLE))),
            "search result '$RESULT_TITLE'",
        )

        checkOnScreen("mini-player", miniRect, ime)
        checkAboveIme("mini-player", miniRect, ime)
        checkOnScreen("search field", fieldRect, ime)
        checkAboveIme("search field", fieldRect, ime)
        checkOnScreen("search result section header '$RESULT_HEADER'", headerRect, ime)
        checkAboveIme("search result section header '$RESULT_HEADER'", headerRect, ime)
        checkOnScreen("search result '$RESULT_TITLE'", resultRect, ime)
        check(resultRect.top < miniRect.top) {
            "Expected the search result '$RESULT_TITLE' ($resultRect) to start above the mini-player " +
                "($miniRect); $ime"
        }
        check(fieldRect.bottom <= miniRect.top + TOLERANCE_PX) {
            "Expected the search field ($fieldRect) to sit above the mini-player ($miniRect); $ime"
        }
        check(headerRect.bottom <= miniRect.top + TOLERANCE_PX) {
            "Expected the search result section header '$RESULT_HEADER' ($headerRect) to sit above the " +
                "mini-player ($miniRect); $ime"
        }

        for (label in TAB_LABELS) {
            val tabRect = boundsOf(
                hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab),
                "$label tab",
            )
            checkOnScreen("$label tab", tabRect, ime)
            checkAboveIme("$label tab", tabRect, ime)
        }
    }

    private fun ChipboxUiTest.awaitWindowFocus() {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (testWindowHasFocus()) return
            SystemClock.sleep(POLL_MS)
        }
        error("The Compose test activity had no window focus within ${TIMEOUT_MS}ms")
    }

    /**
     * Waits until the real IME is visible and its height has stopped changing, so the shell has
     * finished applying the keyboard inset before anything is measured.
     */
    private fun ChipboxUiTest.awaitImeSettled(action: String): ImeState {
        val deadline = SystemClock.uptimeMillis() + IME_TIMEOUT_MS
        var previousBottom = -1
        var stableSamples = 0
        var last: ImeState? = null
        while (SystemClock.uptimeMillis() < deadline) {
            composeTest.waitForIdle()
            val state = imeState()
            last = state
            val bottom = state.imeBottom.takeIf { state.imeVisible && it > 0 } ?: -1
            stableSamples = when {
                bottom < 0 -> 0
                bottom == previousBottom -> stableSamples + 1
                else -> 1
            }
            previousBottom = bottom
            if (bottom >= 0 && stableSamples >= STABLE_SAMPLES) return state
            SystemClock.sleep(POLL_MS)
        }
        error(
            "The soft keyboard did not appear (IME visible with bottom inset > 0) within " +
                "${IME_TIMEOUT_MS}ms after $action; last observed: $last",
        )
    }

    private fun ChipboxUiTest.boundsOf(matcher: SemanticsMatcher, label: String): Rect {
        val nodes = composeTest.onAllNodes(matcher).fetchSemanticsNodes()
        check(nodes.size == 1) {
            "Expected exactly one $label, but found ${nodes.size} matching semantics nodes"
        }
        return nodes.single().boundsInWindow
    }

    private fun checkOnScreen(label: String, rect: Rect, ime: ImeState) {
        check(
            rect.width > 0f && rect.height > 0f &&
                rect.left >= -TOLERANCE_PX && rect.top >= -TOLERANCE_PX &&
                rect.right <= ime.windowWidth + TOLERANCE_PX && rect.bottom <= ime.windowHeight + TOLERANCE_PX,
        ) {
            "Expected $label ($rect) to be on screen inside window ${ime.windowWidth}x${ime.windowHeight}; $ime"
        }
    }

    private fun checkAboveIme(label: String, rect: Rect, ime: ImeState) {
        val imeTop = ime.imeTop.toFloat()
        check(rect.bottom <= imeTop + TOLERANCE_PX) {
            "Expected $label ($rect) to sit at or above the keyboard top (${ime.imeTop}px), " +
                "but its bottom ${rect.bottom}px overlaps the keyboard by " +
                "${rect.bottom - imeTop}px; $ime"
        }
    }

    private companion object {
        const val EMPTY_PROMPT = "Search your library"
        const val RESULT_QUERY = "mega"
        const val RESULT_HEADER = "Games"
        const val RESULT_TITLE = "Mega Dungeon"
        const val TIMEOUT_MS = 10_000L
        const val IME_TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L
        const val STABLE_SAMPLES = 3
        const val TOLERANCE_PX = 1.5f

        /** The tab labels (strings-appui.xml), the same set the shared harness asserts. */
        val TAB_LABELS = listOf("Home", "Library", "Search")
    }
}
