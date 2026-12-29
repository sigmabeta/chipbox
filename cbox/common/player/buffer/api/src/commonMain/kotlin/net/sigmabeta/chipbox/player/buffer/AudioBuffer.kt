package net.sigmabeta.chipbox.player.buffer

/**
 * One chunk of stereo 16-bit PCM travelling from a [ProducerBufferManager] to a
 * [ConsumerBufferManager]. The [data] array is owned by the buffer manager and recycled — the
 * speaker must finish reading from it before returning the buffer.
 *
 * @property trackId Track this audio belongs to. The speaker compares against the previous
 *           buffer's id to detect track-boundary crossings.
 * @property sampleRate Frame rate in Hz for [data]; may differ from the previous buffer's rate
 *           when the setlist crosses emulator boundaries.
 * @property frameIndex Index of [data]'s first frame within its track (0 at the track's first
 *           sound, advancing by frames-generated per buffer). Combined with [sampleRate] this
 *           is a timestamp the speaker can use to report actual played position.
 * @property data Interleaved L/R 16-bit PCM samples. Length is fixed by the buffer pool.
 * @property fadeStartMs Position within the track where the speaker should begin the fade-out
 *           ramp. Computed by the producer from the track's length, less the silence it opens with:
 *           that isn't played, but the length includes it. Negative if it is longer than the length.
 * @property fadeLengthMs Duration of the fade-out ramp, in ms. After
 *           [fadeStartMs] + [fadeLengthMs] the speaker should output silence.
 * @property loudnessLufs Integrated BS.1770 loudness across this buffer's track, in LUFS, or
 *           [Double.NaN] if not yet measured. Climbs over the first 400 ms of a fresh render
 *           and settles thereafter; constant for every buffer of a cached replay.
 * @property truePeakDbtp Inter-sample true peak across this buffer's track, in dBTP, or
 *           [Double.NEGATIVE_INFINITY] if no audible peak. Paired with [loudnessLufs] to
 *           compute the speaker's loudness-normalization gain.
 * @property trackLengthMs The length this play of the track has, without the fade, as the library
 *           counts it: with the silence at the start.
 * @property seek The number of the last seek before this was rendered. A later one makes it stale; see
 *           [ProducerBufferManager.discardBefore].
 */
data class AudioBuffer(
    val trackId: Long,
    val sampleRate: Int,
    val frameIndex: Long,
    val data: ShortArray,
    val fadeStartMs: Long,
    val fadeLengthMs: Long,
    val loudnessLufs: Double = Double.NaN,
    val truePeakDbtp: Double = Double.NEGATIVE_INFINITY,
    val trackLengthMs: Long = fadeStartMs,
    val seek: Int = 0,
)
