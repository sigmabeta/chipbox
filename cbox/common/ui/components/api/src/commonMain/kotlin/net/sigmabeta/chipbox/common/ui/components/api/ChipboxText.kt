package net.sigmabeta.chipbox.common.ui.components.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.composables.ProvideSageRenderers
import net.sigmabeta.sage.ui.composables.text

/**
 * Installs the string and renderer locals the shared renderer suite reads around [content]:
 * SAGE's `LocalSageStringProvider` and `LocalSageRenderers` (via [ProvideSageRenderers], wired to
 * [chipboxRenderers] with [showListItemDebugOverlay]).
 *
 * Every host (the app entry points, the Paparazzi `ScreenPreview`s, and the UI-test harnesses)
 * calls this instead of installing the locals itself, so the SAGE renderers resolve chipbox's
 * accessibility labels and the Chipbox rows plug in through one call.
 */
@Composable
fun ProvideChipboxText(
    stringProvider: StringProvider,
    showListItemDebugOverlay: Boolean = false,
    content: @Composable () -> Unit,
) {
    val renderers = remember(showListItemDebugOverlay) {
        chipboxRenderers(showListItemDebugOverlay)
    }
    ProvideSageRenderers(
        stringProvider = stringProvider,
        renderers = renderers,
        content = content,
    )
}

/**
 * The content description for a play/pause control, shared by the mini-player and Now Playing.
 * It names the control's action, not its icon: in the error state the icon is a warning but the
 * tap plays (recovers), and while buffering a spinner replaces the icon but the tap pauses.
 */
@Composable
@ReadOnlyComposable
fun playPauseContentDescription(isPlaying: Boolean): String =
    (if (isPlaying) ChipboxStringId.ACCY_CDESC_PAUSE else ChipboxStringId.ACCY_CDESC_PLAY).text()
