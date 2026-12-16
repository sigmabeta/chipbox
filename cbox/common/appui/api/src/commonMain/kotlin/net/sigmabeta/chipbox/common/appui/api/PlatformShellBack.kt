package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.sage.ui.tabshell.LocalShellPlatformBack
import net.sigmabeta.sage.ui.tabshell.ShellPlatformBack

/**
 * The tab shell's Back input on this platform, given the host's back-key stream (Escape/Backspace
 * from the window or activity, null when the host wires none). Call it outside the shell's
 * [LocalShellPlatformBack] provider: it builds on the platform default it reads there.
 */
@Composable
internal expect fun rememberPlatformShellBack(backKeys: Flow<Unit>?): ShellPlatformBack

/**
 * The platform's own Back input ([platform]) plus the host's [backKeys]. Each key runs the shell's
 * Back policy at every level, as the top bar's arrow does; the platform input keeps its own gating.
 */
internal class BackKeysShellPlatformBack(
    private val platform: ShellPlatformBack,
    private val backKeys: Flow<Unit>,
) : ShellPlatformBack {
    @Composable
    override fun Handler(enabled: Boolean, onBack: () -> Unit) {
        platform.Handler(enabled, onBack)
        val currentOnBack by rememberUpdatedState(onBack)
        LaunchedEffect(backKeys) {
            backKeys.collect { currentOnBack() }
        }
    }

    override fun wrap(base: Modifier, onBack: () -> Unit): Modifier = platform.wrap(base, onBack)
}

/** [platform] with [backKeys] added; just [platform] when the host has no key stream. */
@Composable
internal fun rememberBackKeysShellPlatformBack(backKeys: Flow<Unit>?): ShellPlatformBack {
    val platform = LocalShellPlatformBack.current
    return remember(platform, backKeys) {
        if (backKeys == null) platform else BackKeysShellPlatformBack(platform, backKeys)
    }
}
