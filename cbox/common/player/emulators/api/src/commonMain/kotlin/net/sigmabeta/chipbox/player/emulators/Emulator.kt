package net.sigmabeta.chipbox.player.emulators

import kotlin.concurrent.Volatile
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.millisToFrames
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.logging.Hatchet

/**
 * Base class for every chiptune backend the player can drive — concrete subclasses wrap native
 * libraries (GME, GBA, PSF, SSF, 2SF, ...) or the in-process [fake.FakeEmulator] sine/square
 * synth.
 *
 * The contract is intentionally minimal: load a track, then repeatedly fill a PCM buffer until
 * the configured length is reached. The [Generator] supplies the buffers and the playback
 * scheduling on top.
 *
 * ### Track-length tracking
 * Most chiptune formats loop forever — there is no "end of file." This base class converts the
 * track's declared length to a frame budget ([remainingFramesTotal]) and short-circuits
 * [generateBuffer] once the budget is exhausted, which is what causes [trackOver] to flip.
 *
 * ### Instances and threading
 * One instance is driven by one thread at a time, so subclasses can assume single-threaded access.
 * Several instances of a multi-instance backend (a `NativeEmulator` on the JVM and Android) may run
 * at once, on one thread or on several; a backend that is still an `object` over global C state is
 * its library's only instance. Playback uses one instance per backend either way: each app graph
 * holds one, and every call to it runs on the emulator thread.
 *
 * ### Native library loading
 * [nativeLibLoaded] is the lazy-init flag callers check before calling [loadNativeLib]; subclasses
 * don't manage it themselves. Once loaded, the library stays loaded for the process lifetime.
 */
abstract class Emulator {
    /** Set true by [generateBuffer] when the per-track frame budget is exhausted. The
     *  generator polls this between buffers to know when to advance the setlist. */
    var trackOver: Boolean = false

    /** Lazy-init guard; managed by the generator, not the emulator subclass. */
    var nativeLibLoaded = false

    /** Per-track logger; injected by the generator so emulator log lines carry the right
     *  context. Defaults to a no-op so unit tests don't need to wire one up. */
    var hatchet: Hatchet = BluntHatchet()

    /** Load the native library backing this emulator. Called once per instance, so it is idempotent. */
    abstract fun loadNativeLib()

    /**
     * Suspend hook invoked from the [net.sigmabeta.chipbox.player.cache.PcmTrackSource.Factory]
     * just before the source is constructed (and therefore before [loadNativeLib]). Lets
     * platform impls do async-only work that must complete before [loadNativeLib]'s synchronous
     * contract holds — chiefly the JS WASM emulators, where the per-emulator wasm module is
     * fetched + instantiated on first use rather than at app startup. Default no-op.
     */
    open suspend fun ensureNativeLibReady() = Unit

    /** Hand the staged file path to the native side and prepare it for [generateBufferInternal]. */
    abstract fun loadTrackInternal(path: String)

    /** Fill [buffer] (interleaved L/R 16-bit PCM) with up to [framesPerBuffer] frames.
     *  Returns the number of frames actually produced. */
    abstract fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int

    /** Release per-track native resources. Called from [teardown]. */
    abstract fun teardownInternal()

    /** Most-recent error from the native side, or null. */
    abstract fun getLastError(): String?

    /** Non-fatal diagnostics accumulated during the most recent [generateBuffer] call (e.g.
     *  IOP HLE warnings from PSF2). Default null; subclasses opt in. */
    open fun getDiagnostics(): String? = null

    /** Native output sample rate for the loaded track, in Hz. */
    abstract fun getSampleRateInternal(): Int

    /**
     * Version of the PCM this backend renders. Anything that caches rendered audio keys it on
     * this, so bump it whenever a change makes the same input render different PCM: a new output
     * rate, an emulation fix, a different backend taking over an extension. Old cache entries then
     * stop matching instead of replaying stale audio.
     *
     * Needs no native load to read, which is what lets a warm cache hit skip loading the track.
     */
    open val renderVersion: Int get() = 1

    /** File extensions this emulator can decode (lowercase, without leading dot). */
    abstract val supportedFileExtensions: List<String>

    private var framesPlayedTotal = 0

    /** Frames left in the track's declared length budget. Sentinel [Int.MAX_VALUE] before a
     *  track is loaded; goes negative once exhausted. */
    protected var remainingFramesTotal = Int.MAX_VALUE

    /** True only between a successful [loadTrack] and the next [teardown]. Guards
     *  [generateBuffer] from crossing into native on an unloaded/torn-down core (see there).
     *  `@Volatile` because an app graph shares one instance per backend: a track handoff tears the
     *  core down on one coroutine while the outgoing track's render-ahead writer may still be
     *  calling [generateBuffer] on another. Subclasses that override [loadTrack] (e.g. the fake
     *  synth) must set this true once their load succeeds. */
    @Volatile
    protected var hasLoadedTrack = false

    open fun isFileExtensionSupported(extension: String) = supportedFileExtensions.contains(extension)

    /**
     * Suspend-aware counterpart to [isFileExtensionSupported], used by [EmulatorSelector].
     *
     * Defaults to the synchronous probe. A backend whose extension list only becomes readable
     * after an async setup — the browser's vgmstream WASM module — overrides this to finish that
     * setup first, so selection can stay ordered and lazy: vgmstream loads only when the lookup
     * reaches it, never for a track an earlier emulator already claimed.
     */
    open suspend fun supportsExtension(extension: String) = isFileExtensionSupported(extension)

    /** Selects a sub-track for multi-track formats (NSF, GBS, etc). No-op for single-track
     *  formats, which is the default. */
    open fun setTrackNumber(number: Int) = Unit

    /**
     * Load [track], computing the frame budget from its declared length so [generateBuffer]
     * knows when to stop. Tears down any previously-loaded track first.
     *
     * The budget extends by [Track.fadeLengthMs] past `trackLengthMs` so the fade ramp lands
     * beyond the music. Tracks with `fadeLengthMs = 0L` stop at `trackLengthMs` exactly.
     */
    open fun loadTrack(track: Track) {
        hatchet.d("Loading track: ${track.title} (#${track.trackNumber}) from ${track.path}")
        if (hasLoadedTrack) {
            teardown()
        }

        setTrackNumber(track.trackNumber)
        loadTrackInternal(track.path)
        // The native cores clear their error on entry to a load and set it on any failure path, so
        // a non-null error here means the load didn't take. Leave hasLoadedTrack false so
        // generateBuffer never runs the core — some cores (e.g. GBA) crash on a generate against a
        // half-initialised/NULL core rather than failing gracefully. The error stays readable via
        // getLastError() for the generator's failure handling.
        val loadError = getLastError()
        if (loadError != null) {
            hatchet.e("Failed to load ${track.title}: $loadError")
            hasLoadedTrack = false
            return
        }
        remainingFramesTotal =
            (track.trackLengthMs + track.fadeLengthMs).toDouble()
                .millisToFrames(getSampleRateInternal())
        hasLoadedTrack = true
    }

    /**
     * Generate one buffer of audio. Tracks the running frame count and decrements the budget;
     * once the budget hits zero, [trackOver] is set and `-1` is returned to signal end-of-track
     * to the generator.
     */
    fun generateBuffer(
        buffer: ShortArray
    ): Int {
        if (!hasLoadedTrack) {
            // No track is loaded: the load failed, or — because an app graph shares one instance
            // per backend — a track handoff tore the core down on another coroutine while this
            // render-ahead writer was still running. Running the native core now dereferences
            // freed/uninitialised state; GBA's generateBuffer faults on a NULL m_core (SIGSEGV in
            // GBACoreRunFrame). Bail before the JNI call. Returns 0 frames (not -1) so the caller
            // treats it as "nothing produced", not end-of-track.
            return 0
        }
        if (remainingFramesTotal < 0) {
            hatchet.d("Track is over.")
            trackOver = true
            return -1
        }

        val framesPerBuffer = buffer.size / SHORTS_PER_FRAME

        val framesPlayed = generateBufferInternal(buffer, framesPerBuffer)

        framesPlayedTotal += framesPlayed
        remainingFramesTotal -= framesPlayed

        return framesPlayed
    }

    fun teardown() {
        hatchet.d("Tearing down emulator.")
        teardownInternal()

        trackOver = false
        remainingFramesTotal = Int.MAX_VALUE
        framesPlayedTotal = 0
        hasLoadedTrack = false
    }
}
