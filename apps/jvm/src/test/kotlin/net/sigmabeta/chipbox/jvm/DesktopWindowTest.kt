package net.sigmabeta.chipbox.jvm

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.sigmabeta.sage.testing.FakeStorage
import net.sigmabeta.sage.testing.KeySharing
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins how the desktop window remembers its size. The keys are stored data: changing them would
 * reset every saved window.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopWindowTest {

    @Test
    fun `the size is stored under the keys earlier versions used`() {
        assertEquals("window.width", ChipboxWindowKeys.width)
        assertEquals("window.height", ChipboxWindowKeys.height)
        assertEquals(DpSize(800.dp, 600.dp), ChipboxDefaultWindowSize)
    }

    @Test
    fun `a first launch opens at the default size`() {
        assertEquals(ChipboxDefaultWindowSize, restoredChipboxWindowState(storageWith()).size)
    }

    @Test
    fun `a size stored by an earlier version is restored`() {
        val storage = storageWith(width = 1200, height = 900)

        assertEquals(DpSize(1200.dp, 900.dp), restoredChipboxWindowState(storage).size)
    }

    @Test
    fun `a size the user chose is saved once it holds still`() = runComposeUiTest {
        val storage = storageWith()
        lateinit var state: WindowState
        setContent { state = rememberChipboxWindowState(storage) }
        mainClock.autoAdvance = false

        state.size = DpSize(1100.dp, 700.dp)
        mainClock.advanceTimeBy(SETTLE_MS)

        assertEquals(mapOf("window.width" to 1100, "window.height" to 700), storage.windowInts())
    }

    @Test
    fun `a maximized window is not saved, so the next launch is not screen-sized`() = runComposeUiTest {
        // Regression: the maximized window reports the screen's size, which was saved and then
        // restored as a floating window that large.
        val storage = storageWith(width = 1000, height = 700)
        lateinit var state: WindowState
        setContent { state = rememberChipboxWindowState(storage) }
        mainClock.autoAdvance = false

        state.placement = WindowPlacement.Maximized
        state.size = DpSize(2560.dp, 1440.dp)
        mainClock.advanceTimeBy(SETTLE_MS)

        assertEquals(mapOf("window.width" to 1000, "window.height" to 700), storage.windowInts())
        assertEquals(DpSize(1000.dp, 700.dp), restoredChipboxWindowState(storage).size)
    }

    /** The desktop file backend's key sharing: ints and strings are separate slots, saves land at once. */
    private fun storageWith(width: Int? = null, height: Int? = null) =
        FakeStorage(keySharing = KeySharing.SEPARATE).apply {
            width?.let { saveInt("window.width", it) }
            height?.let { saveInt("window.height", it) }
        }

    /** The two window ints the storage holds now. */
    private fun FakeStorage.windowInts(): Map<String, Int> = runBlocking {
        listOf("window.width", "window.height")
            .mapNotNull { key -> savedIntFlow(key).first()?.let { key to it } }
            .toMap()
    }

    private companion object {
        // Past the debounce, with room to spare.
        const val SETTLE_MS = 1_000L
    }
}
