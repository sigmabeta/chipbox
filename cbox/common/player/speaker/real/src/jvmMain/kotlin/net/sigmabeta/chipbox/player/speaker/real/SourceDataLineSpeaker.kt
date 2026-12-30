package net.sigmabeta.chipbox.player.speaker.real

import kotlinx.coroutines.CoroutineDispatcher
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.audio.output.real.DesktopAudioOutput
import net.sigmabeta.sage.logging.Hatchet

/**
 * The JVM/desktop [net.sigmabeta.chipbox.player.speaker.Speaker]: an [AudioOutputSpeaker] over
 * SAGE's [DesktopAudioOutput], which writes interleaved 16-bit PCM to a
 * `javax.sound.sampled.SourceDataLine`.
 *
 * Stereo, with SAGE's default 512-frame burst and four-burst line. The line plus the speaker's
 * queue hold about as much as the replaced speaker's single 16 KB line (4096 frames), so pause,
 * seek and track-change timing stay where they were. In OS mode (a null [resampler]) the line opens
 * at the track's native rate and `javax.sound`/the OS mixer resamples; otherwise it opens at
 * [outputSampleRateHz] and the speaker resamples in-app.
 *
 * The 16-bit → float → 16-bit trip through the output is exact for every sample but `-32768`,
 * which comes back as `-32767` (see [PcmRing.PCM_FULL_SCALE]).
 */
class SourceDataLineSpeaker(
    bufferManager: ConsumerBufferManager,
    hatchet: Hatchet,
    resampler: Resampler?,
    outputSampleRateHz: Int,
    dispatcher: CoroutineDispatcher,
    outputFactory: AudioOutputFactory = outputsWarning(hatchet),
) : AudioOutputSpeaker(
    bufferManager = bufferManager,
    hatchet = hatchet,
    resampler = resampler,
    outputSampleRateHz = outputSampleRateHz,
    outputOptions = OUTPUT_OPTIONS,
    outputFactory = outputFactory,
    dispatcher = dispatcher,
) {
    companion object {
        /** Stereo with the output's default line (four 512-frame bursts). */
        val OUTPUT_OPTIONS = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO)

        /** SAGE's desktop output, with its default 512-frame burst, and its warning about a renderer that
         *  falls behind going to [hatchet]. */
        fun outputsWarning(hatchet: Hatchet) = AudioOutputFactory { rate, options, renderer ->
            DesktopAudioOutput(rate, renderer, options = options, log = hatchet::w)
        }
    }
}
