package net.sigmabeta.chipbox.uitest

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType

/** Dragging the seek bar while the length of the track changes, as it can while it plays. */
@OptIn(ExperimentalTestApi::class)
class NowPlayingSeekBarTest {

    @Test
    fun aLengthThatGrowsDuringADragDoesNotMoveItsTarget() = runChipboxUiTest {
        showTrack(LENGTH_MS)
        startAtScreen(NowPlaying)
        waitUntilShown(LENGTH_MS)

        dragTo(HALF)
        showTrack(LENGTH_MS * 2)
        waitUntilShown(LENGTH_MS * 2)
        release()

        val seek = directorSeeks().single()
        assertTrue(abs(seek - LENGTH_MS / 2) < LENGTH_MS / 20, "$seek")
    }

    @Test
    fun aDragBeyondAnEndThatCameMeanwhileDoesNotSeek() = runChipboxUiTest {
        showTrack(LENGTH_MS)
        startAtScreen(NowPlaying)
        waitUntilShown(LENGTH_MS)

        dragTo(HALF)
        showTrack(LENGTH_MS / 4)
        waitUntilShown(LENGTH_MS / 4)
        release()

        assertEquals(emptyList(), directorSeeks())
    }

    private fun ChipboxUiTest.showTrack(lengthMs: Long) {
        val track = libraryTracks().first()
        startFromSession(
            session = Session(type = SessionType.GAME, contentId = track.gameId),
            track = track.copy(title = titleOf(lengthMs), trackLengthMs = lengthMs),
        )
    }

    /** The track reaches the screen asynchronously, and the bar itself keeps its length during a drag. */
    private fun ChipboxUiTest.waitUntilShown(lengthMs: Long) = composeTest.waitUntil(timeoutMillis = 5_000L) {
        composeTest.onAllNodes(hasText(titleOf(lengthMs))).fetchSemanticsNodes().isNotEmpty()
    }

    private fun titleOf(lengthMs: Long) = "Lasts $lengthMs"

    private fun ChipboxUiTest.dragTo(fraction: Float) {
        seekBar().performTouchInput {
            down(Offset(width / 10f, centerY))
            repeat(DRAG_STEPS) { step ->
                moveTo(Offset(width * (0.1f + (fraction - 0.1f) * (step + 1) / DRAG_STEPS), centerY))
            }
        }
        composeTest.waitForIdle()
    }

    private fun ChipboxUiTest.release() {
        seekBar().performTouchInput { up() }
        composeTest.waitForIdle()
    }

    private fun ChipboxUiTest.seekBar() =
        composeTest.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))

    private companion object {
        const val LENGTH_MS = 150_000L
        const val HALF = 0.5f
        const val DRAG_STEPS = 10
    }
}
