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
 * The speaker's ring holds [RING_CAPACITY_FRAMES] frames: SAGE's output renders at most 2,048 frames
 * at a time, and a stream whose burst is larger (up to 4,096 here) sometimes needs two renders back
 * to back; a smaller ring is empty for the second, which plays as silence and slows the music.
 * Larger isn't free: track changes and the position are reported when a buffer enters this ring.
 */
class RealSpeaker(
    bufferManager: ConsumerBufferManager,
    hatchet: Hatchet,
    resampler: Resampler?,
    outputSampleRateHz: Int,
    private val dispatcher: CoroutineDispatcher = newSinkDispatcher(),
    outputFactory: AudioOutputFactory = OUTPUT_FACTORY,
) : AudioOutputSpeaker(
    bufferManager = bufferManager,
    hatchet = hatchet,
    resampler = resampler,
    outputSampleRateHz = outputSampleRateHz,
    outputOptions = OUTPUT_OPTIONS,
    outputFactory = outputFactory,
    dispatcher = dispatcher,
    ringCapacityFrames = RING_CAPACITY_FRAMES,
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
         * Room for two 2,048-frame renders back to back from SAGE's Android output; see the class
         * doc.
         */
        internal const val RING_CAPACITY_FRAMES = 4_096

        /** The stream options matching the replaced `AudioTrack`; see the class doc. */
        val OUTPUT_OPTIONS = AudioStreamOptions(
            channelCount = AudioStreamOptions.STEREO,
            performanceMode = AudioPerformanceMode.None,
            sharingMode = AudioSharingMode.Shared,
            usage = AudioUsage.Media,
            contentType = AudioContentType.Music,
            sampleRateConversion = false,
        )

        /** SAGE's Oboe output. */
        val OUTPUT_FACTORY = AudioOutputFactory { rate, options, renderer ->
            AndroidAudioOutput(rate, options, renderer)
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
