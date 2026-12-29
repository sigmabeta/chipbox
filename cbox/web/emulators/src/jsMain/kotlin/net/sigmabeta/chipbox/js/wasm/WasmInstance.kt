package net.sigmabeta.chipbox.js.wasm

/**
 * One core's handle to its own emulator instance inside the shared WASM module (`_create` and
 * `_destroy` from `cbox/native/native-common/include/chipbox_instance_web.h`), with the lifetime the
 * JVM's `NativeEmulator` gives its handle: from a load to the next load or teardown, kept after a
 * failed load so the error can still be read.
 */
internal class WasmInstance(private val create: () -> Int, private val destroy: (handle: Int) -> Unit) {
    private var handle = 0

    /** A new instance for a load, replacing any from an earlier one. */
    fun renew(): Int {
        release()
        handle = create()
        if (handle == 0) error("WASM heap exhausted: failed to create an emulator")
        return handle
    }

    /** Destroys the instance, if there is one. */
    fun release() {
        val old = handle
        handle = 0
        if (old != 0) destroy(old)
    }

    /** [block]'s answer for the current handle, or [without] when there is none. */
    fun <T> use(without: T, block: (handle: Int) -> T): T = if (handle == 0) without else block(handle)
}
