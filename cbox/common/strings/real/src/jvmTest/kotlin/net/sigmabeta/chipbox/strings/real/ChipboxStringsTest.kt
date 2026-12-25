package net.sigmabeta.chipbox.strings.real

import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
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
}
