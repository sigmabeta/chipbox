package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Uint8Array
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Every WASM core releases its shared PCM staging buffer when a track is loaded and when the core
 * is torn down, so a reload or a later track never reuses freed WASM heap memory. Driven through
 * the real `*WasmCore` classes over a fake Emscripten module that hands out a new address per
 * allocation and records every free.
 */
class WasmCoreReleaseTest {

    @Test
    fun everyCoreReleasesItsStagingBufferOnLoadTrackAndTeardown() {
        val cases: List<Pair<String, (FakeModule) -> CoreOps>> = listOf(
            "gme" to { module ->
                val core = GmeWasmCore(module.module.unsafeCast<ChipboxGmeModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack(ByteArray(4)) },
                    teardown = { core.teardown() },
                )
            },
            "vgm" to { module ->
                val core = VgmWasmCore(module.module.unsafeCast<ChipboxVgmModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack(ByteArray(4)) },
                    teardown = { core.teardown() },
                )
            },
            "ssf" to { module ->
                val core = SsfWasmCore(module.module.unsafeCast<ChipboxSsfModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.ssf") },
                    teardown = { core.teardown() },
                )
            },
            "usf" to { module ->
                val core = UsfWasmCore(module.module.unsafeCast<ChipboxUsfModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.usf") },
                    teardown = { core.teardown() },
                )
            },
            "psf" to { module ->
                val core = PsfWasmCore(module.module.unsafeCast<ChipboxPsfModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.psf") },
                    teardown = { core.teardown() },
                )
            },
            "ncsf" to { module ->
                val core = NcsfWasmCore(module.module.unsafeCast<ChipboxNcsfModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.ncsf") },
                    teardown = { core.teardown() },
                )
            },
            "2sf" to { module ->
                val core = TwosfWasmCore(module.module.unsafeCast<ChipboxTwosfModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.2sf") },
                    teardown = { core.teardown() },
                )
            },
            "vgmstream" to { module ->
                val core = VgmstreamWasmCore(module.module.unsafeCast<ChipboxVgmstreamModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.vgmstream", 0) },
                    teardown = { core.teardown() },
                )
            },
            "gba" to { module ->
                val core = GbaWasmCore(module.module.unsafeCast<ChipboxGbaModule>())
                CoreOps(
                    play = { frames, out -> core.play(frames, out) },
                    loadTrack = { core.loadTrack("track.gba") },
                    teardown = { core.teardown() },
                )
            },
        )

        for ((name, build) in cases) {
            val module = FakeModule()
            val core = build(module)
            val out = ShortArray(4)

            // A core with an instance per object plays nothing before its first load.
            core.loadTrack()
            module.forgetCalls()

            assertEquals(2, core.play(2, out), "$name: first play")
            val firstPcmPtr = module.allocated.single()
            assertEquals(0, module.teardownCalls, "$name: play does not tear down")
            assertEquals(emptyList<Int>(), module.freed, "$name: play frees nothing")

            core.loadTrack()
            assertEquals(2, module.allocated.size, "$name: loadTrack allocates its temporary buffer")
            val loadPtr = module.allocated[1]
            assertNotEquals(firstPcmPtr, loadPtr, "$name: every malloc returns a new address")
            assertEquals(
                listOf(firstPcmPtr, loadPtr),
                module.freed,
                "$name: loadTrack frees the staging buffer, then its temporary buffer",
            )

            assertEquals(2, core.play(2, out), "$name: second play")
            assertEquals(3, module.allocated.size, "$name: the released staging buffer is reallocated")
            val secondPcmPtr = module.allocated[2]
            assertNotEquals(firstPcmPtr, secondPcmPtr, "$name: reallocated staging pointer is fresh")
            assertNotEquals(loadPtr, secondPcmPtr, "$name: staging pointer differs from load pointer")
            assertEquals(listOf(firstPcmPtr, loadPtr), module.freed, "$name: second play frees nothing")

            module.teardownCalls = 0
            core.teardown()
            assertEquals(1, module.teardownCalls, "$name: teardown reaches the core")
            assertEquals(
                listOf(firstPcmPtr, loadPtr, secondPcmPtr),
                module.freed,
                "$name: teardown frees the staging buffer exactly once",
            )
        }
    }

    private class CoreOps(
        val play: (frames: Int, out: ShortArray) -> Int,
        val loadTrack: () -> Unit,
        val teardown: () -> Unit,
    )

    private class FakeModule {
        val heap = Int16Array(ArrayBuffer(256 * Short.SIZE_BYTES))
        val heapU8 = Uint8Array(ArrayBuffer(256))
        val allocated = mutableListOf<Int>()
        val freed = mutableListOf<Int>()
        var teardownCalls = 0
        private var nextPtr = 16

        val module: dynamic = js("({})")

        fun forgetCalls() {
            allocated.clear()
            freed.clear()
            teardownCalls = 0
        }

        init {
            val m = module
            m._malloc = { _: Int ->
                val ptr = nextPtr
                nextPtr += 32
                allocated += ptr
                ptr
            }
            m._free = { ptr: Int -> freed += ptr }
            m.stringToUTF8 = { _: String, _: Int, _: Int -> }
            m.lengthBytesUTF8 = { str: String -> str.length }
            m.UTF8ToString = { _: Int -> "" }
            m.HEAPU8 = heapU8
            m.HEAP16 = heap
            m.FS = js("({})")

            m._chipbox_gme_create = { 1 }
            m._chipbox_gme_load_data = { _: Int, _: Int, _: Int, _: Int -> 0 }
            m._chipbox_gme_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_gme_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_gme_last_error = { _: Int -> 0 }
            m._chipbox_gme_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_vgm_create = { 1 }
            m._chipbox_vgm_load_data = { _: Int, _: Int, _: Int -> 0 }
            m._chipbox_vgm_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_vgm_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_vgm_last_error = { _: Int -> 0 }
            m._chipbox_vgm_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_ssf_create = { 1 }
            m._chipbox_ssf_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_ssf_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_ssf_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_ssf_last_error = { _: Int -> 0 }
            m._chipbox_ssf_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_usf_create = { 1 }
            m._chipbox_usf_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_usf_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_usf_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_usf_last_error = { _: Int -> 0 }
            m._chipbox_usf_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_psf_create = { 1 }
            m._chipbox_psf_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_psf_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_psf_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_psf_last_error = { _: Int -> 0 }
            m._chipbox_psf_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_ncsf_create = { 1 }
            m._chipbox_ncsf_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_ncsf_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_ncsf_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_ncsf_last_error = { _: Int -> 0 }
            m._chipbox_ncsf_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_twosf_create = { 1 }
            m._chipbox_twosf_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_twosf_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_twosf_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_twosf_last_error = { _: Int -> 0 }
            m._chipbox_twosf_destroy = { _: Int -> teardownCalls += 1 }

            m._chipbox_vgmstream_create = { 1 }
            m._chipbox_vgmstream_load_file = { _: Int, _: Int, _: Int -> 0 }
            m._chipbox_vgmstream_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_vgmstream_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_vgmstream_last_error = { _: Int -> 0 }
            m._chipbox_vgmstream_destroy = { _: Int -> teardownCalls += 1 }
            m._chipbox_vgmstream_supported_extensions = { 0 }

            m._chipbox_gba_create = { 1 }
            m._chipbox_gba_load_file = { _: Int, _: Int -> 0 }
            m._chipbox_gba_play = { _: Int, _: Int, frames: Int -> frames }
            m._chipbox_gba_sample_rate = { _: Int -> SAMPLE_RATE }
            m._chipbox_gba_last_error = { _: Int -> 0 }
            m._chipbox_gba_destroy = { _: Int -> teardownCalls += 1 }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 44_100
    }
}
