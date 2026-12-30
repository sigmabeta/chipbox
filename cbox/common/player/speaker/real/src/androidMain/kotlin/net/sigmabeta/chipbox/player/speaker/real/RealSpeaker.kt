package net.sigmabeta.chipbox.player.speaker.real

import android.os.Process
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.sage.audio.output.AudioContentType
import net.sigmabeta.sage.audio.output.AudioPerformanceMode
import net.sigmabeta.sage.audio.output.AudioSharingMode
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.audio.output.AudioUsage
import net.sigmabeta.sage.audio.output.real.AndroidAudioOutput
import net.sigmabeta.sage.logging.Hatchet

/**
 * The Android [net.sigmabeta.chipbox.player.speaker.Speaker]: an [AudioOutputSpeaker] over SAGE's
 * Oboe-backed [AndroidAudioOutput].
 *
 * The stream is opened to match the `AudioTrack` this replaced ([OUTPUT_OPTIONS]): stereo, the
 * shared mixer path (performance mode `None`, sharing `Shared`) rather than Oboe's low-latency
 * exclusive default, media usage with music content, and no Oboe resampler, so in OS mode (a null
 * [resampler]) the stream opens at the track's native rate and the platform resamples, as
 * AudioFlinger did for the `AudioTrack`. With an in-app [resampler] the stream opens at the device
 * rate ([outputSampleRateHz]) and needs no conversion.
 *
 * The consume loop runs on a single dedicated thread ([newSinkDispatcher]) held at
 * [Process.THREAD_PRIORITY_URGENT_AUDIO], not on `Dispatchers.Default`, so the volume processing and
 * the queue writes that keep the output fed never land on a pooled worker. The output renders on its
 * own urgent-priority thread.
 *
 * The speaker's ring holds [RING_CAPACITY_FRAMES] frames so it covers every frame SAGE renders
 * between two refills. SAGE renders at most 2,048 frames at a time, so a burst above 2,048 (up to
 * 4,096 here) can need two renders back to back, and a phone that takes two smaller bursts at once
 * (1,922 × 2) needs two renders per refill too; a smaller ring is empty for the second, which plays
 * as silence and slows the music. Larger isn't free: track changes and the position are reported
 * when a buffer enters this ring, and a change of volume is heard only after what is in it.
 *
 * Before an output starts, up to [MAX_START_FILL_FRAMES] are queued ([OutputFill]), for bursts of 50 ms. It takes six
 * bursts as it starts, which leaves 756 frames with bursts of 1,922, and 3,060 with the smallest seen on a phone,
 * 1,538. Below 1,365 more than [RING_CAPACITY_FRAMES] are left: with 192 at 48 kHz, 11,136 frames, so that those
 * delays are up to 147 ms longer until the excess has played, in as many ms. Once a stream had bursts of 25 ms or less,
 * later starts queue only what those take, until a stop or a disconnect. After a seek in a pause the device still has
 * two bursts, and so many more frames are left: 4,600 with bursts of 1,922.
 */
class RealSpeaker(
    bufferManager: ConsumerBufferManager,
    hatchet: Hatchet,
    resampler: Resampler?,
    outputSampleRateHz: Int,
    private val dispatcher: CoroutineDispatcher = newSinkDispatcher(),
    outputFactory: AudioOutputFactory = outputsWarning(hatchet),
) : AudioOutputSpeaker(
    bufferManager = bufferManager,
    hatchet = hatchet,
    resampler = resampler,
    outputSampleRateHz = outputSampleRateHz,
    outputOptions = OUTPUT_OPTIONS,
    outputFactory = outputFactory,
    dispatcher = dispatcher,
    ringCapacityFrames = RING_CAPACITY_FRAMES,
    maxStartFillFrames = MAX_START_FILL_FRAMES,
) {
    override fun release() {
        super.release()
        // Shut down the dedicated audio thread we created in the default constructor. A
        // caller-supplied dispatcher (e.g. a test's) isn't ours to close, so only an
        // ExecutorCoroutineDispatcher — what newSinkDispatcher() returns — is closed.
        (dispatcher as? ExecutorCoroutineDispatcher)?.close()
    }

    companion object {
        /**
         * Covers every frame SAGE's Android output renders between two refills: two 2,048-frame
         * renders for a burst above 2,048, or two smaller bursts at once (1,922 × 2); see the class
         * doc.
         */
        internal const val RING_CAPACITY_FRAMES = 4_096

        /** What SAGE's Android output renders at most until it has started: its whole ring of 8,192 frames, and
         *  two renders of 2,048 for what the device takes. */
        internal const val MAX_START_FILL_FRAMES = 12_288

        /** The stream options matching the replaced `AudioTrack`; see the class doc. */
        val OUTPUT_OPTIONS = AudioStreamOptions(
            channelCount = AudioStreamOptions.STEREO,
            performanceMode = AudioPerformanceMode.None,
            sharingMode = AudioSharingMode.Shared,
            usage = AudioUsage.Media,
            contentType = AudioContentType.Music,
            sampleRateConversion = false,
        )

        /** SAGE's Oboe output, with its warning about a renderer that falls behind going to [hatchet]. */
        fun outputsWarning(hatchet: Hatchet) = AudioOutputFactory { rate, options, renderer ->
            AndroidAudioOutput(rate, options, log = hatchet::w, renderer = renderer)
        }

        private const val AUDIO_THREAD_NAME = "ChipboxAudioSink"

        /**
         * One dedicated daemon thread for the consume loop, pinned at
         * [Process.THREAD_PRIORITY_URGENT_AUDIO] from creation. The priority is set inside the thread
         * factory so a replacement thread — if the worker ever dies — is pinned too; [release] shuts
         * it down.
         */
        private fun newSinkDispatcher(): ExecutorCoroutineDispatcher =
            Executors.newSingleThreadExecutor { runnable ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    runnable.run()
                }, AUDIO_THREAD_NAME).apply { isDaemon = true }
            }.asCoroutineDispatcher()
    }
}
