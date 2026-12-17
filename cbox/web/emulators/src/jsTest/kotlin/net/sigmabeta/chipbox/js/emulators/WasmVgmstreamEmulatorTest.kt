package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Selection through an extension source never loads the vgmstream module (Node has none to load). */
class WasmVgmstreamEmulatorTest {
    // Never touched: the module is not loaded and no track is staged.
    private val unusedFileSystem = js("({})").unsafeCast<FileSystem>()

    @Test
    fun anExtensionSourceAnswersSelectionAndIsAskedOnce() = runTest {
        var asked = 0
        val emulator = WasmVgmstreamEmulator(unusedFileSystem, Dispatchers.Default) {
            asked++
            listOf("adx", "hca")
        }
        assertTrue(emulator.supportsExtension("adx"))
        assertFalse(emulator.supportsExtension("spc"))
        assertTrue(emulator.isFileExtensionSupported("hca"))
        assertEquals(1, asked)
    }

    @Test
    fun aFailedFetchIsNotKeptSoTheNextSelectionRetries() = runTest {
        var asked = 0
        val emulator = WasmVgmstreamEmulator(unusedFileSystem, Dispatchers.Default) {
            asked++
            if (asked == 1) error("worker gone")
            listOf("adx")
        }
        assertFailsWith<IllegalStateException> { emulator.supportsExtension("adx") }
        assertTrue(emulator.supportsExtension("adx"))
        assertEquals(2, asked)
    }
}
