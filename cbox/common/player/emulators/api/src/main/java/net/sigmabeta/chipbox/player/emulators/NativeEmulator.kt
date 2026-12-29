package net.sigmabeta.chipbox.player.emulators

/**
 * An [Emulator] over one native instance (`ChipboxEmulator` in
 * `cbox/native/native-common/include/chipbox_emulator.h`), so any number of them can exist at once.
 *
 * The instance is a handle that lives from a load to the next load or teardown. A failed load keeps
 * it, so [getLastError] still has the error. Without a handle a render produces no frames, there is no
 * error and the sample rate is [defaultSampleRate].
 *
 * The native functions are the subclass's own `external` declarations: a JNI symbol carries the name of
 * the class that declares it, and every core library is loaded into one process, so functions
 * declared here would all bind to whichever library was loaded first. They are never called with a zero
 * handle.
 *
 * Drive one emulator from one thread at a time. Different emulators may run at once.
 */
abstract class NativeEmulator : Emulator() {
    private var instance = NO_INSTANCE

    /** What [getSampleRateInternal] answers when nothing was loaded, in Hz. */
    protected abstract val defaultSampleRate: Int

    /** A new native instance, or 0 when out of memory. */
    protected abstract fun createInstance(): Long

    protected abstract fun destroyInstance(instance: Long)

    /** Loads [path] into a new [instance]. A failure shows in [instanceLastError]. */
    protected abstract fun loadInstance(instance: Long, path: String)

    /** Fills [buffer] with up to [frames] stereo frames and returns how many were produced. */
    protected abstract fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int

    protected abstract fun instanceLastError(instance: Long): String?

    protected abstract fun instanceSampleRate(instance: Long): Int

    final override fun loadTrackInternal(path: String) {
        teardownInternal()
        instance = createInstance()
        check(instance != NO_INSTANCE) { "Out of memory creating a native emulator" }
        loadInstance(instance, path)
    }

    final override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int =
        withInstance(0) { renderInstance(it, buffer, framesPerBuffer) }

    final override fun teardownInternal() {
        val old = instance
        instance = NO_INSTANCE
        if (old != NO_INSTANCE) destroyInstance(old)
    }

    final override fun getLastError(): String? = withInstance(null, ::instanceLastError)

    final override fun getSampleRateInternal(): Int = withInstance(defaultSampleRate, ::instanceSampleRate)

    /** [block]'s answer for the current handle, or [without] when there is none. */
    protected fun <T> withInstance(without: T, block: (Long) -> T): T =
        if (instance == NO_INSTANCE) without else block(instance)

    private companion object {
        const val NO_INSTANCE = 0L
    }
}
