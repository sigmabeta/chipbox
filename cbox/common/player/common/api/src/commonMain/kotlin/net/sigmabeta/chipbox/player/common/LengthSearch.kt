package net.sigmabeta.chipbox.player.common

import kotlin.math.abs
import kotlin.math.roundToLong

/** How much audio a song with a loop gets to end by itself before [LengthSearch] answers with the loop. */
const val ENDING_CHECK_SECONDS: Int = 210

/**
 * Finds how long a song without a length is, from its rendered audio: where it loops, or where it ends by
 * itself. In-process renders and the web app's worker both use it, so that they give the same answer.
 *
 * Feed it what a [RenderCommitGate] commits, as [LoopDetector] is fed: the frames of a held silent gap to
 * [onSilentFrames], then the buffer to [onBuffer]. Then tell it how the render went: [onFinished] or
 * [onFailed]. Each returns the answer, or [LoopDetection.Searching] while there is none. The first
 * answer is final, and doesn't depend on how the audio is cut into buffers.
 *
 * - A loop is held back until [ENDING_CHECK_SECONDS] of audio, since a song can repeat itself for a while
 *   and still end. One that is found later is answered at once.
 * - The song has ended where its level stopped moving for as long as the shared silence timeout
 *   ([STALL_TIMEOUT_MS]). Some chips hold their last level for good, so that it never counts as
 *   digital silence. A shorter hold is ordinary audio.
 * - That takes at least 100 ms of moving audio before it, in total: neither silent nor part of a level held
 *   for longer than a tone could. What comes before a song, a chip being switched on, isn't its end.
 * - Such an unmoving stretch that is still open when an answer is due is followed until it is decided. One
 *   that can't be an ending holds nothing back.
 * - A song also ends where its render does, however short it is, without the silence, or the held level,
 *   that it ends in. If nothing ever moved there is no song, and the answer is no loop.
 * - No loop after [LOOP_SEARCH_LIMIT_SECONDS] is an answer too.
 *
 * Silence that follows a held level belongs to the same stretch, which so ends the song where the level
 * began to be held. Two different held levels are two stretches: the step between them is audible.
 *
 * Not thread-safe; one instance per render. It holds over 3 MB until the detector has answered.
 */
class LengthSearch(private val sampleRate: Int) {
    private var detector: LoopDetector? = LoopDetector(sampleRate)
    private val stillness = Stillness()
    private val endingCheckFrame = ENDING_CHECK_SECONDS.toLong() * sampleRate
    private val limitFrame = LOOP_SEARCH_LIMIT_SECONDS.toLong() * sampleRate

    /** What the detector said, while the song may still end by itself. */
    private var held: LoopDetection = LoopDetection.Searching

    private var answer: LoopDetection = LoopDetection.Searching

    /** The first [frameCount] interleaved stereo frames of [buffer] come next. */
    fun onBuffer(buffer: ShortArray, frameCount: Int): LoopDetection {
        if (answer != LoopDetection.Searching) return answer
        detect { it.onBuffer(buffer, frameCount) }
        var i = 0
        while (i < frameCount && answer == LoopDetection.Searching) {
            onFrame(buffer[i * SHORTS_PER_FRAME].toInt(), buffer[i * SHORTS_PER_FRAME + 1].toInt())
            i++
        }
        return answer
    }

    /** [frameCount] silent frames come next. */
    fun onSilentFrames(frameCount: Int): LoopDetection {
        if (answer != LoopDetection.Searching) return answer
        detect { it.onSilentFrames(frameCount) }
        var i = 0
        while (i < frameCount && answer == LoopDetection.Searching) {
            onFrame(0, 0)
            i++
        }
        return answer
    }

    /** The render ended without an error, or its trailing silence was cut off. Always gives an answer. */
    fun onFinished(): LoopDetection {
        if (answer == LoopDetection.Searching) {
            answer = if (stillness.hasHeardSong) LoopDetection.Ended(stillness.songEnd) else LoopDetection.NoLoop
        }
        return answer
    }

    /** The render failed: whether the song would have ended by itself can't be told any more. */
    fun onFailed(): LoopDetection {
        if (answer == LoopDetection.Searching) answer = held
        return answer
    }

    private inline fun detect(feed: (LoopDetector) -> LoopDetection) {
        val searching = detector ?: return
        held = feed(searching)
        if (held != LoopDetection.Searching) detector = null
    }

    private fun onFrame(left: Int, right: Int) {
        stillness.onFrame(left, right)
        if (stillness.hasEndedSong) {
            answer = LoopDetection.Ended(stillness.start)
        } else if (held != LoopDetection.Searching && isDue(held)) {
            answer = held
        }
    }

    /** Whether nothing that began in time for the song to end by itself is still open. */
    private fun isDue(detection: LoopDetection): Boolean {
        val confirmFrame = (detection as? LoopDetection.Found)?.let { (it.confirmSec * sampleRate).roundToLong() }
        return when {
            confirmFrame == null -> stillness.isDecidedAt(limitFrame)

            confirmFrame < endingCheckFrame -> stillness.isDecidedAt(endingCheckFrame)

            // The detector takes whole buffers, so it may have heard more than has been checked here.
            else -> stillness.frames >= confirmFrame
        }
    }

    /**
     * Follows the stretch at the end of the audio in which nothing moves. The latest frame alone is one
     * too, so there always is one.
     */
    private inner class Stillness {
        private val timeoutFrames = STALL_TIMEOUT_MS * sampleRate / MILLIS_PER_SECOND
        private val audibleHoldFrames = LONGEST_AUDIBLE_HOLD_MS * sampleRate / MILLIS_PER_SECOND
        private val songFrames = SHORTEST_SONG_MS * sampleRate / MILLIS_PER_SECOND

        private var left = 0
        private var right = 0
        private var isSilent = false

        /** Where the run of silence, or of one level, began that the latest frame is in. */
        private var runStart = 0L

        /** Frames of moving audio before that run, and so before the stretch. */
        private var movingFrames = 0L

        /** Frames so far. */
        var frames = 0L
            private set

        /** The first frame of the stretch. */
        var start = 0L
            private set

        private val isHeld: Boolean get() = frames - runStart > audibleHoldFrames

        /** Whether the stretch is the end of the song if it lasts. */
        private val canEndSong: Boolean get() = movingFrames >= songFrames

        val hasEndedSong: Boolean get() = canEndSong && frames - runStart >= timeoutFrames

        /** Whether any audio moved. The latest run does, unless it is silent or held. */
        val hasHeardSong: Boolean get() = movingFrames > 0L || (frames > 0L && !isSilent && !isHeld)

        /** Where the song ended if no more audio comes. */
        val songEnd: Long get() = if (isSilent || isHeld) start else frames

        /** Whether [frame] has been heard, and no stretch that began before it can still end the song. */
        fun isDecidedAt(frame: Long): Boolean = frames > frame && (start >= frame || !canEndSong)

        fun onFrame(newLeft: Int, newRight: Int) {
            val wasSilent = isSilent
            isSilent = abs(newLeft) <= SILENCE_THRESHOLD_AMPLITUDE && abs(newRight) <= SILENCE_THRESHOLD_AMPLITUDE
            val goesOn = frames > 0L &&
                if (isSilent) wasSilent else !wasSilent && newLeft == left && newRight == right
            if (!goesOn) {
                val followsHeldLevel = isSilent && isHeld
                if (!wasSilent && !isHeld) movingFrames += frames - runStart
                runStart = frames
                if (!followsHeldLevel) start = frames
            }
            left = newLeft
            right = newRight
            frames++
        }
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L

        /** Half a period at 20 Hz: a level that is held for longer isn't part of a tone. */
        const val LONGEST_AUDIBLE_HOLD_MS = 25L

        /** Less moving audio than this before a stretch is the chip being switched on, not a song. */
        const val SHORTEST_SONG_MS = 100L
    }
}
