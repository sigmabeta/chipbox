package net.sigmabeta.chipbox.common.ui.chrome.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import net.sigmabeta.sage.components.TitleBarModel

/**
 * Where a screen reports its title-bar state. The app shell provides one around every screen that
 * hands the model to its top bar; screens rendered outside the shell (previews, single-screen
 * tests) get [None], which drops it.
 *
 * Screen entries ([TitleBarModel] from their view model's state) call [Report] while they compose,
 * so the report follows the screen's lifetime rather than outliving it.
 */
interface ScreenTitleReporter {
    @Composable
    fun Report(model: TitleBarModel)

    /** Drops every report. */
    object None : ScreenTitleReporter {
        @Composable
        override fun Report(model: TitleBarModel) = Unit
    }
}

val LocalScreenTitleReporter = staticCompositionLocalOf<ScreenTitleReporter> { ScreenTitleReporter.None }
