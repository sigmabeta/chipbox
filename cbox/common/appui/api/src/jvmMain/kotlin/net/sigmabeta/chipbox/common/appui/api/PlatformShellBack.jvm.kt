package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import net.sigmabeta.sage.ui.tabshell.DesktopShellPlatformBack
import net.sigmabeta.sage.ui.tabshell.ShellPlatformBack

/** Desktop: SAGE's window Back input, the host's Escape/Backspace keys plus the mouse back button. */
@Composable
internal actual fun rememberPlatformShellBack(backKeys: Flow<Unit>?): ShellPlatformBack =
    remember(backKeys) { DesktopShellPlatformBack(backKeys ?: emptyFlow()) }
