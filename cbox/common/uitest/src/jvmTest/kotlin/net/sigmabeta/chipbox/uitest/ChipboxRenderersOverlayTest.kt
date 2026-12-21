package net.sigmabeta.chipbox.uitest

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.sage.logging.BasicHatchet
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.uitest.SageUiTest
import net.sigmabeta.sage.testing.uitest.UiTestConfig
import net.sigmabeta.sage.testing.uitest.runSageUiTest
import net.sigmabeta.sage.ui.composables.LocalSageRenderers
import kotlin.test.Test
import kotlin.test.assertTrue

/** The debug overlay flag passed to [ProvideChipboxText] reaches SAGE's renderer local. */
@OptIn(ExperimentalTestApi::class)
class ChipboxRenderersOverlayTest {
    @Test
    fun overlayFlagReachesLocalSageRenderers() = runSageUiTest(
        config = UiTestConfig.fromPlatform(propertyPrefix = "chipbox.uitest"),
        create = ::OverlayUiTest,
    ) {
        assertOverlayReached()
    }
}

@OptIn(ExperimentalTestApi::class)
private class OverlayUiTest(compose: ComposeUiTest) : SageUiTest(compose) {
    private var observed: Boolean? = null

    override val hatchet: Hatchet = BasicHatchet()

    @Composable
    override fun Content() {
        ProvideChipboxText(
            stringProvider = FakeStringProvider.ids(),
            showListItemDebugOverlay = true,
        ) {
            observed = LocalSageRenderers.current.showListItemDebugOverlay
            Text("Overlay")
        }
    }

    fun assertOverlayReached() {
        compose.waitForIdle()
        assertTrue(
            observed == true,
            "ProvideChipboxText did not forward showListItemDebugOverlay to LocalSageRenderers",
        )
    }
}
