package net.sigmabeta.chipbox.strings.real

import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.testing.assertStringTableCovers
import net.sigmabeta.sage.ui.MapStringProvider
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.SageStringId
import net.sigmabeta.sage.ui.strings.loadStringTable

class ChipboxStringsTest {

    @Test
    fun `string table covers every chipbox and sage component id`() = runTest {
        val ids: List<SageStringId> =
            ChipboxStringId.entries + SageComponentStringId.entries + SageSettingsStringId.entries
        val provider = MapStringProvider(loadStringTable(ids, Res.allStringResources))

        assertStringTableCovers(provider, ids)
    }
}
