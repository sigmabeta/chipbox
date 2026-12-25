package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatusReservedHeight
import net.sigmabeta.sage.ui.list.LocalListBottomInset
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins that the lists' bottom inset follows the mini player in one step. An animated inset relaid
 * out the list on every frame of the mini player's slide-in, right as playback starts.
 */
@OptIn(ExperimentalTestApi::class)
class PlayerStatusListInsetTest {

    @Test
    fun `the inset makes room for the mini player on the next frame after it appears`() = runComposeUiTest {
        val visible = mutableStateOf(false)
        val inset = showInset(visible, showPlayerStatus = true)
        runOnIdle { assertEquals(0.dp, inset.value) }

        flip(visible, to = true)

        runOnIdle { assertEquals(PlayerStatusReservedHeight, inset.value) }
    }

    @Test
    fun `the inset drops to nothing on the next frame after the mini player hides`() = runComposeUiTest {
        val visible = mutableStateOf(true)
        val inset = showInset(visible, showPlayerStatus = true)
        runOnIdle { assertEquals(PlayerStatusReservedHeight, inset.value) }

        flip(visible, to = false)

        runOnIdle { assertEquals(0.dp, inset.value) }
    }

    @Test
    fun `no inset while the chrome hides the mini player`() = runComposeUiTest {
        val visible = mutableStateOf(true)
        val inset = showInset(visible, showPlayerStatus = false)

        runOnIdle { assertEquals(0.dp, inset.value) }
    }

    private fun ComposeUiTest.showInset(visible: MutableState<Boolean>, showPlayerStatus: Boolean): MutableState<Dp> {
        val inset = mutableStateOf(UNSET)
        setContent {
            PlayerStatusListInset(playerStatusVisible = visible, showPlayerStatus = showPlayerStatus) {
                inset.value = LocalListBottomInset.current
            }
        }
        return inset
    }

    /** Changes [visible] with the clock held, then runs exactly one frame. */
    private fun ComposeUiTest.flip(visible: MutableState<Boolean>, to: Boolean) {
        mainClock.autoAdvance = false
        runOnIdle { visible.value = to }
        mainClock.advanceTimeByFrame()
    }

    private companion object {
        val UNSET = (-1).dp
    }
}
