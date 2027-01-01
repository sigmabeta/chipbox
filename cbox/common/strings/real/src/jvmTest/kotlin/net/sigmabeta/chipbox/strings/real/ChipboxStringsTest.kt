package net.sigmabeta.chipbox.strings.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.chipboxStringIds
import net.sigmabeta.sage.testing.assertStringTableCovers
import net.sigmabeta.sage.ui.MapStringProvider
import net.sigmabeta.sage.ui.strings.loadStringTable

class ChipboxStringsTest {

    @Test
    fun `string table covers every chipbox and sage component id`() = runTest {
        val provider = MapStringProvider(loadStringTable(chipboxStringIds, Res.allStringResources))

        assertStringTableCovers(provider, chipboxStringIds)
    }

    @Test
    fun `the spoken names for dismiss and remove recent search are set`() = runTest {
        val provider = MapStringProvider(loadStringTable(chipboxStringIds, Res.allStringResources))

        assertEquals(
            "Dismiss",
            provider.getString(ChipboxStringId.ACCY_CDESC_DISMISS_NOTIFICATION),
        )
        assertEquals(
            "Remove “chrono” from recent searches",
            provider.getStringOneArg(ChipboxStringId.ACCY_CDESC_REMOVE_RECENT_SEARCH, "chrono"),
        )
    }
}
