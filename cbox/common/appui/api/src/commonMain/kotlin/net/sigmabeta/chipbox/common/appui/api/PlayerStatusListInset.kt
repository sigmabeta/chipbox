package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatus
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatusReservedHeight
import net.sigmabeta.sage.ui.list.LocalListBottomInset

/**
 * Whether the mini player ([PlayerStatus]) is currently shown, as reported by its
 * `onVisibleChange`. Provided by [ChipboxShell] as a State object, not a value, so the shell never
 * reads it: only [PlayerStatusListInset] does.
 */
internal val LocalPlayerStatusVisible = staticCompositionLocalOf<State<Boolean>> { mutableStateOf(false) }

/**
 * Provides [LocalListBottomInset] for [content]: room for the mini player while it is visible and
 * [showPlayerStatus] allows it, otherwise none. The navigation bar under it is added by the list
 * screens themselves, net of what the shell already consumed.
 *
 * The inset changes in one step, not in an animation. The tab shell reserves the overlay's height
 * as it animates, which relaid out every list on each frame of the mini player's slide-in, at the
 * moment playback starts; each screen overrides that inset with this one. The visibility is read
 * here, from [playerStatusVisible], so a change recomposes this provider and the lists that read
 * the inset rather than the screen around it.
 */
@Composable
internal fun PlayerStatusListInset(
    playerStatusVisible: State<Boolean>,
    showPlayerStatus: Boolean,
    content: @Composable () -> Unit,
) {
    val bottomInset = if (playerStatusVisible.value && showPlayerStatus) {
        PlayerStatusReservedHeight
    } else {
        0.dp
    }
    CompositionLocalProvider(LocalListBottomInset provides bottomInset, content = content)
}
