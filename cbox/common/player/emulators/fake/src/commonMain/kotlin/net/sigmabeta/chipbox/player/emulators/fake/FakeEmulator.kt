package net.sigmabeta.chipbox.player.emulators.fake

import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.framesToSamples
import net.sigmabeta.chipbox.player.common.millisToFrames
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.fake.models.GeneratedTrack
import net.sigmabeta.chipbox.player.emulators.fake.models.Note
import net.sigmabeta.sage.audio.synth.Envelope
import net.sigmabeta.sage.audio.synth.Synth
import net.sigmabeta.sage.audio.synth.Waveform

/**
 * An in-process [Emulator] that plays a procedurally generated melody ([TrackRandomizer]).
 *
 * Each note is rendered whole by SAGE's [Synth] (a sine with a time-based attack/decay/sustain/
 * release [Envelope]) into a mono float buffer when the note starts, then copied out frame by
 * frame as 16-bit PCM on both channels, so a note can span any number of [generateBuffer] calls.
 */
object FakeEmulator : Emulator() {
    override fun getSampleRateInternal() = 44100

    private var generatedTrack: GeneratedTrack? = null

    private var notes: ArrayDeque<Note>? = null

    private var currentNote: Note? = null

    private var framesPlayedForCurrentNote = 0

    private var remainingFramesForCurrentNote = 0

    /** The current note, pre-rendered as mono floats in `-1..1`; grown on demand and reused. */
    private var noteBuffer = FloatArray(0)

    override val supportedFileExtensions = emptyList<String>()

    override fun isFileExtensionSupported(extension: String) = true

    override fun loadNativeLib() = Unit

    override fun loadTrack(track: Track) {
        if (remainingFramesTotal >= 0) {
            hatchet.w("Previously loaded emulator not cleared. Clearing...")
            teardown()
        }

        remainingFramesTotal =
            track.trackLengthMs.toDouble().millisToFrames(getSampleRateInternal())

        val generatedTrack = TrackRandomizer.generate(track, hatchet)

        this.generatedTrack = generatedTrack
        notes = ArrayDeque<Note>().apply { addAll(generatedTrack.measures.flatMap { it.notes }) }
        hasLoadedTrack = true
    }

    override fun loadTrackInternal(path: String) = Unit

    override fun generateBufferInternal(
        buffer: ShortArray,
        framesPerBuffer: Int,
    ): Int {
        var framesPlayed = 0
        for (currentFrame in 0 until framesPerBuffer) {
            if (currentNote == null || remainingFramesForCurrentNote <= 0) {
                val note = notes?.removeFirstOrNull()
                if (note == null) {
                    trackOver = true
                    return framesPlayed
                }

                hatchet.d("Begin playback of $note")
                currentNote = note

                framesPlayedForCurrentNote = 0
                remainingFramesForCurrentNote = note
                    .duration
                    .toMsAtTempo(generatedTrack?.tempo ?: return -1)
                    .millisToFrames(getSampleRateInternal())
                renderNote(note, remainingFramesForCurrentNote)
            }

            val sample = (noteBuffer[framesPlayedForCurrentNote] * Short.MAX_VALUE).toInt().toShort()

            for (sampleOffset in 0 until SHORTS_PER_FRAME) {
                buffer[(currentFrame.framesToSamples() + sampleOffset)] = sample
            }

            framesPlayed++
            framesPlayedForCurrentNote++
            remainingFramesForCurrentNote--
        }

        return framesPlayed
    }

    /**
     * Render [note] into [noteBuffer]. A note too short to have a frame still plays one silent
     * frame, as before, so the note sequence keeps its timing.
     */
    private fun renderNote(note: Note, noteFrames: Int) {
        val frames = noteFrames.coerceAtLeast(1)
        if (noteBuffer.size < frames) noteBuffer = FloatArray(frames)
        noteBuffer.fill(0f, 0, frames)
        Synth.render(
            waveform = Waveform.Sine,
            frequencyHz = note.pitch.frequency,
            sampleRate = getSampleRateInternal(),
            envelope = NOTE_ENVELOPE,
            output = noteBuffer,
            frameCount = frames,
            gain = note.amplitude * PEAK_AMPLITUDE,
        )
    }

    override fun teardownInternal() {
        notes = null
        generatedTrack = null
        currentNote = null

        remainingFramesForCurrentNote = 0
        framesPlayedForCurrentNote = 0
    }

    override fun getLastError(): String? = null

    // The note's shape: a 20 ms attack to a 1.3× peak, a 20 ms decay to the note's amplitude, and
    // a 50 ms release to silence at the note's end. SAGE's envelope peaks at 1.0, so the peak goes
    // in the gain and the sustain level is the note's amplitude relative to it.
    private const val PEAK_AMPLITUDE = 1.3
    private const val ATTACK_SECONDS = 0.020
    private const val DECAY_SECONDS = 0.020
    private const val RELEASE_SECONDS = 0.050
    private val NOTE_ENVELOPE = Envelope(
        attackSeconds = ATTACK_SECONDS,
        decaySeconds = DECAY_SECONDS,
        sustainLevel = 1.0 / PEAK_AMPLITUDE,
        releaseSeconds = RELEASE_SECONDS,
    )
}
