package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.text
import net.sigmabeta.sage.ui.composables.SageTopBar
import net.sigmabeta.sage.ui.composables.TopBarLeading
import net.sigmabeta.sage.ui.composables.TopBarScroll

/**
 * The shell's top bar: SAGE's [SageTopBar] with a centred title and, at the start, a back arrow
 * when there is something to go back to, the menu (Settings) button otherwise. Both buttons carry
 * Chipbox's accessibility text.
 */
@Composable
internal fun ChipboxTopBar(
    title: String,
    shouldShowBack: Boolean,
    visible: Boolean,
    scroll: TopBarScroll,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SageTopBar(
        title = title,
        scroll = scroll,
        leading = if (shouldShowBack) {
            TopBarLeading.Back(description = ChipboxStringId.ACCY_CDESC_TOPBAR_BACK.text(), onClick = onBack)
        } else {
            TopBarLeading.Menu(description = ChipboxStringId.ACCY_CDESC_TOPBAR_MENU.text(), onClick = onMenu)
        },
        modifier = modifier,
        visible = visible,
        centered = true,
    )
}
