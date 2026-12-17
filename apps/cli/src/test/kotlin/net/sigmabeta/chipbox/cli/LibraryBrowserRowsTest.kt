package net.sigmabeta.chipbox.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.MapStringProvider
import net.sigmabeta.sage.ui.SageStringId

class LibraryBrowserRowsTest {

    private val strings = MapStringProvider(
        mapOf<SageStringId, String>(
            ChipboxStringId.CLI_LIBRARY_MORE_ITEMS to "… %1\$d more not shown",
        ),
    )

    @Test
    fun `shows the first page after the exit row and notes the overflow`() {
        assertEquals(
            listOf("Quit", "Alpha", "Beta", "… 2 more not shown"),
            libraryRows("Quit", listOf("Alpha", "Beta", "Gamma", "Delta"), maxItems = 2, strings = strings),
        )
    }

    @Test
    fun `omits the overflow note when every label fits`() {
        assertEquals(
            listOf("Quit", "Alpha", "Beta"),
            libraryRows("Quit", listOf("Alpha", "Beta"), maxItems = 2, strings = strings),
        )
    }

    @Test
    fun `empty screen contains only the exit row`() {
        assertEquals(
            listOf("Quit"),
            libraryRows("Quit", emptyList(), maxItems = 5, strings = strings),
        )
    }
}
