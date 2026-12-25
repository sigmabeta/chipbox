package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.sage.ui.tabshell.ShellPlatformBack

@Composable
internal actual fun rememberPlatformShellBack(backKeys: Flow<Unit>?): ShellPlatformBack =
    rememberBackKeysShellPlatformBack(backKeys)
