package net.sigmabeta.chipbox.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.chipboxStringIds
import net.sigmabeta.sage.tui.TuiStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.stringResourceKey

class CliStringsTest {

    @Test
    fun `assembly resolves every app id and merges the SAGE terminal vocabulary`() {
        val strings = assembleCliStrings(cvrFixture())

        assertEquals("chipbox:CLI_MAIN_TITLE", strings[ChipboxStringId.CLI_MAIN_TITLE])
        assertEquals("sage:ACCY_OCL_CHECKBOX", strings[SageComponentStringId.ACCY_OCL_CHECKBOX])
        assertEquals("← Back", strings[TuiStringId.BACK])
        assertEquals("← Cancel", strings[TuiStringId.CANCEL])
        assertEquals("Exit", strings[TuiStringId.EXIT])
        assertEquals(chipboxStringIds.size + TuiStringId.entries.size, strings.size)
    }

    @Test
    fun `packaged strings provide the CLI labels and shared terminal chrome`() {
        val provider = cliStringProvider

        assertEquals("Chipbox", provider.getString(ChipboxStringId.CLI_MAIN_TITLE))
        assertEquals("← Cancel", provider.getString(TuiStringId.CANCEL))
        assertEquals("Exit", provider.getString(TuiStringId.EXIT))
        assertEquals("… 3 more not shown", provider.getStringOneInt(ChipboxStringId.CLI_LIBRARY_MORE_ITEMS, 3))
        assertEquals(
            "Added /music to the library.",
            provider.getStringOneArg(ChipboxStringId.CLI_MAIN_LOCATION_ADDED, "/music"),
        )
        assertEquals(
            "Move 2 folder(s) now? Back up your library first — this can't be undone.",
            provider.getStringOneInt(ChipboxStringId.CLI_ORGANIZE_CONFIRM_TITLE, 2),
        )
    }

    private fun cvrFixture(): Map<String, String> = buildMap {
        for (id in chipboxStringIds) {
            val prefix = if (id is ChipboxStringId) "chipbox" else "sage"
            put(id.stringResourceKey(), "$prefix:${(id as Enum<*>).name}")
        }
    }
}
