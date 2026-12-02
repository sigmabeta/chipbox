package net.sigmabeta.chipbox.ui.previews

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.strings.real.rememberChipboxStringProvider
import net.sigmabeta.chipbox.ui.theme.api.AppTheme
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.logging.BasicHatchet
import net.sigmabeta.sage.testing.screenshot.PreviewTheme
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.perf.LocalLogger
import net.sigmabeta.sage.testing.screenshot.ListScreenPreview as SageListScreenPreview
import net.sigmabeta.sage.testing.screenshot.ScreenPreview as SageScreenPreview

/**
 * Renders a screen's [ListState] through the real SAGE list pipeline, exactly as the app's
 * navigation entry would, but with no ViewModels/DI so it is Paparazzi- and `@Preview`-safe.
 *
 * Chipbox's full chrome ([net.sigmabeta.chipbox.common.appui.api.ChipboxAppUi]) is ViewModel-bound, so the
 * preview uses SAGE's VM-free top-bar chrome (driven by the rendered title).
 */
@Composable
fun ListScreenPreview(
    screenState: ListState,
    darkTheme: Boolean,
    syntheticWidthClass: WidthClass,
) {
    val stringProvider = rememberChipboxStringProvider()
    SageListScreenPreview(
        screenState = screenState,
        stringProvider = stringProvider,
        syntheticWidthClass = syntheticWidthClass,
        theme = chipboxPreviewTheme(darkTheme, stringProvider),
    )
}

/**
 * For screens that own their chrome and don't render through the generic list pipeline (e.g.
 * Search, with its in-screen search bar). Provides the same theme / `LocalInspectionMode` /
 * logger wrapper as [ListScreenPreview] but no top bar, and hands the [content] a
 * [StringProvider] so it can turn a screen state into list items itself.
 */
@Composable
fun ScreenPreview(
    darkTheme: Boolean,
    syntheticWidthClass: WidthClass,
    content: @Composable (StringProvider) -> Unit,
) {
    val stringProvider = rememberChipboxStringProvider()
    SageScreenPreview(
        stringProvider = stringProvider,
        theme = chipboxPreviewTheme(darkTheme, stringProvider),
        syntheticWidthClass = syntheticWidthClass,
        content = content,
    )
}

/** Chipbox's theme, text provider and logger around a preview. */
private fun chipboxPreviewTheme(darkTheme: Boolean, stringProvider: StringProvider): PreviewTheme = { content ->
    AppTheme(darkTheme = darkTheme) {
        ProvideChipboxText(stringProvider = stringProvider) {
            CompositionLocalProvider(LocalLogger provides BasicHatchet(), content = content)
        }
    }
}

/**
 * The width class of the device's screen width, used as the `@Preview` default so the IDE gutter
 * renders a sensible layout. `ChipboxListEntry` classes its measured content width the same way.
 */
@Composable
fun previewWidthClass(): WidthClass = WidthClass.fromDp(LocalConfiguration.current.screenWidthDp)
