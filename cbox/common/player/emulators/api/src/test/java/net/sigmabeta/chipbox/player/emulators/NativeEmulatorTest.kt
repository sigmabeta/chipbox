package net.sigmabeta.chipbox.player.emulators

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The handle's lifetime in [NativeEmulator], over a fake native side that tracks live handles. */
class NativeEmulatorTest {
    private val emulator = FakeNativeEmulator()

    @Test
    fun `without a handle every call has a safe answer`() {
        assertEquals(0, emulator.generateBufferInternal(ShortArray(4), 2))
        assertNull(emulator.getLastError())
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        emulator.teardownInternal()
        assertEquals(emptyList(), emulator.destroyed)
    }

    @Test
    fun `a load creates the handle and teardown destroys it once`() {
        emulator.loadTrackInternal("good")
        assertEquals(setOf(1L), emulator.live)
        assertEquals(2, emulator.generateBufferInternal(ShortArray(4), 2))
        assertEquals(LOADED_RATE, emulator.getSampleRateInternal())

        emulator.teardownInternal()
        emulator.teardownInternal()
        assertEquals(listOf(1L), emulator.destroyed)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
    }

    @Test
    fun `a second load replaces the handle`() {
        emulator.loadTrackInternal("good")
        emulator.loadTrackInternal("good")
        assertEquals(setOf(2L), emulator.live)
    }

    @Test
    fun `a failed load keeps its error until the next load or teardown`() {
        emulator.loadTrackInternal("bad")
        assertEquals("bad file", emulator.getLastError())

        emulator.loadTrackInternal("good")
        assertNull(emulator.getLastError())
        assertEquals(setOf(2L), emulator.live)

        emulator.loadTrackInternal("bad")
        emulator.teardownInternal()
        assertNull(emulator.getLastError())
        assertEquals(emptySet(), emulator.live)
    }

    private class FakeNativeEmulator : NativeEmulator() {
        val live = mutableSetOf<Long>()
        val destroyed = mutableListOf<Long>()
        private val errors = mutableMapOf<Long, String>()
        private var created = 0L

        override val supportedFileExtensions = listOf("xyz")
        override val defaultSampleRate = DEFAULT_RATE

        override fun loadNativeLib() = Unit

        override fun createInstance(): Long = (++created).also { live += it }

        override fun destroyInstance(instance: Long) {
            check(live.remove(instance)) { "Handle $instance is not live" }
            destroyed += instance
        }

        override fun loadInstance(instance: Long, path: String) {
            if (path == "bad") errors[instance] = "bad file"
        }

        override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int = frames

        override fun instanceLastError(instance: Long): String? = errors[instance]

        override fun instanceSampleRate(instance: Long): Int = LOADED_RATE
    }

    private companion object {
        const val DEFAULT_RATE = 44_100
        const val LOADED_RATE = 32_000
    }
}
