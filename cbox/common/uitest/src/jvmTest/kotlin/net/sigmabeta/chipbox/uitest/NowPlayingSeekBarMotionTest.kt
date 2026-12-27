package net.sigmabeta.chipbox.uitest

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerState

/** The Now Playing seek bar's animated played fraction, stepped frame by frame on the test clock. */
@OptIn(ExperimentalTestApi::class)
class NowPlayingSeekBarMotionTest {

    @Test
    fun ordinaryProgressGlidesBetweenSecondsAndArrivesAtTheNewOne() = runChipboxUiTest {
        showTrack(title = "Glide", lengthMs = LENGTH_MS)
        startAtScreen(NowPlaying)
        waitUntilShown("Glide")
        holdClock()

        emitPlayback(playbackAt(1_000L))
        advanceMs(SETTLE_MS)
        assertNearMs(1_000f, barPositionMs())

        emitPlayback(playbackAt(2_000L))
        frame()
        advanceMs(500L)
        val partWay = barPositionMs()
        assertTrue(
            partWay > 1_100L && partWay < 1_900L,
            "part-way through the second the bar should be between 1s and 2s, was $partWay",
        )

        advanceMs(1_000L)
        assertNearMs(2_000f, barPositionMs())
    }

    @Test
    fun trackChangeStartsNearTheOldFractionThenReachesTheNewTarget() = runChipboxUiTest {
        val track = showTrack(title = "Old Track", lengthMs = 150_000L)
        startAtScreen(NowPlaying)
        waitUntilShown("Old Track")
        holdClock()

        emitPlayback(playbackAt(60_000L))
        advanceMs(SETTLE_MS)
        val oldFraction = barFraction()
        assertNearFraction(0.4f, oldFraction)

        emitMetadata(track.copy(title = "New Track", trackLengthMs = 100_000L))
        emitPlayback(playbackAt(0L))
        frame()
        val firstFrame = barFraction()
        assertTrue(
            abs(firstFrame - oldFraction) < 0.05f && firstFrame > 0.2f,
            "first frame should stay near the old fraction $oldFraction, not the target, was $firstFrame",
        )

        advanceMs(500L)
        assertNearFraction(0f, barFraction())
    }

    @Test
    fun aSeekInterruptedByTheNextSecondTickArrivesWellUnderASecond() = runChipboxUiTest {
        showTrack(title = "Seek", lengthMs = LENGTH_MS)
        startAtScreen(NowPlaying)
        waitUntilShown("Seek")
        holdClock()

        emitPlayback(playbackAt(1_000L))
        advanceMs(SETTLE_MS)

        emitPlayback(playbackAt(5_950L))
        frame()
        advanceMs(50L)
        emitPlayback(playbackAt(6_000L))
        frame()

        advanceMs(450L)
        val arrived = barPositionMs()
        assertTrue(
            abs(arrived - 6_000L) < 50L,
            "after the next tick the interrupted seek should finish in well under a second, was $arrived",
        )
    }

    private fun ChipboxUiTest.showTrack(title: String, lengthMs: Long) =
        libraryTracks().first().copy(title = title, trackLengthMs = lengthMs).also { track ->
            startFromSession(
                session = Session(type = SessionType.GAME, contentId = track.gameId),
                track = track,
                playbackState = PlayerState.PLAYING,
            )
        }

    private fun ChipboxUiTest.waitUntilShown(title: String) = composeTest.waitUntil(timeoutMillis = 5_000L) {
        composeTest.onAllNodes(hasText(title)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun ChipboxUiTest.holdClock() {
        composeTest.mainClock.autoAdvance = false
    }

    private fun ChipboxUiTest.frame() = composeTest.mainClock.advanceTimeByFrame()

    private fun ChipboxUiTest.advanceMs(ms: Long) = composeTest.mainClock.advanceTimeBy(ms)

    private fun ChipboxUiTest.barFraction(): Float {
        val node = composeTest
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .fetchSemanticsNode()
        val info = node.config[SemanticsProperties.ProgressBarRangeInfo]
        return (info.current - info.range.start) / (info.range.endInclusive - info.range.start)
    }

    private fun ChipboxUiTest.barPositionMs(): Float = barFraction() * LENGTH_MS

    private fun playbackAt(positionMs: Long) = ChipboxPlaybackState(
        state = PlayerState.PLAYING,
        position = positionMs,
        generatorProducedMs = positionMs,
        playbackSpeed = 1.0f,
        skipForwardAllowed = false,
        error = null,
    )

    private fun assertNearMs(expectedMs: Float, actualMs: Float, tolerance: Float = 2f) = assertTrue(
        abs(actualMs - expectedMs) <= tolerance,
        "expected about $expectedMs ms, was $actualMs ms",
    )

    private fun assertNearFraction(expected: Float, actual: Float, tolerance: Float = 0.01f) = assertTrue(
        abs(actual - expected) <= tolerance,
        "expected about $expected, was $actual",
    )

    private companion object {
        const val LENGTH_MS = 150_000L
        const val SETTLE_MS = 1_500L
    }
}
