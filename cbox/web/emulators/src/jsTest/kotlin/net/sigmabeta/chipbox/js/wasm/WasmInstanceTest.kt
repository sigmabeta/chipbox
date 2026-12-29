package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Uint8Array
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The handle's lifetime in [WasmInstance], and two real cores sharing one (fake) module. */
class WasmInstanceTest {
    private val live = mutableSetOf<Int>()
    private var created = 0

    private fun create(): Int = (++created).also { live += it }

    private fun destroy(handle: Int) = check(live.remove(handle)) { "Handle $handle is not live" }

    @Test
    fun aLoadReplacesTheHandleAndReleaseDestroysItOnce() {
        val instance = WasmInstance(::create, ::destroy)
        assertEquals("none", instance.use("none") { "handle $it" })

        assertEquals(1, instance.renew())
        assertEquals(2, instance.renew())
        assertEquals(setOf(2), live)
        assertEquals("handle 2", instance.use("none") { "handle $it" })

        instance.release()
        instance.release()
        assertEquals(emptySet(), live)
        assertEquals("none", instance.use("none") { "handle $it" })
    }

    @Test
    fun runningOutOfMemoryFailsTheLoad() {
        assertFailsWith<IllegalStateException> { WasmInstance({ 0 }, ::destroy).renew() }
    }

    @Test
    fun twoGmeCoresOnOneModuleKeepToTheirOwnHandles() {
        val played = mutableListOf<Int>()
        val module = js("({})")
        var nextPtr = 16
        module._malloc = { _: Int -> nextPtr.also { nextPtr += 32 } }
        module._free = { _: Int -> }
        module.UTF8ToString = { _: Int -> "" }
        module.HEAPU8 = Uint8Array(ArrayBuffer(256))
        module.HEAP16 = Int16Array(ArrayBuffer(512))
        module._chipbox_gme_create = { create() }
        module._chipbox_gme_destroy = { handle: Int -> destroy(handle) }
        module._chipbox_gme_load_data = { _: Int, _: Int, _: Int, _: Int -> 0 }
        module._chipbox_gme_sample_rate = { _: Int -> 44_100 }
        module._chipbox_gme_last_error = { _: Int -> 0 }
        module._chipbox_gme_play = { handle: Int, _: Int, frames: Int ->
            played += handle
            frames
        }
        val a = GmeWasmCore(module.unsafeCast<ChipboxGmeModule>())
        val b = GmeWasmCore(module.unsafeCast<ChipboxGmeModule>())
        val out = ShortArray(4)

        assertEquals(0, a.play(2, out), "nothing is loaded")
        a.loadTrack(ByteArray(4))
        b.loadTrack(ByteArray(4))
        a.play(2, out)
        b.play(2, out)
        a.teardown()
        b.play(2, out)

        assertEquals(listOf(1, 2, 2), played)
        assertEquals(setOf(2), live)
    }
}
