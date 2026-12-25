package net.sigmabeta.chipbox.ui.previews

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.ui.theme.api.AppTheme
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.logging.BasicHatchet
import net.sigmabeta.sage.testing.screenshot.PreviewTheme
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.perf.LocalLogger
import net.sigmabeta.sage.ui.settings.SageSettingsContent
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
    showListItemDebugOverlay: Boolean = false,
) {
    val stringProvider = rememberChipboxStringProvider()
    SageListScreenPreview(
        screenState = screenState,
        stringProvider = stringProvider,
        syntheticWidthClass = syntheticWidthClass,
        theme = chipboxPreviewTheme(darkTheme, stringProvider, showListItemDebugOverlay),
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
    showListItemDebugOverlay: Boolean = false,
    content: @Composable (StringProvider) -> Unit,
) {
    val stringProvider = rememberChipboxStringProvider()
    SageScreenPreview(
        stringProvider = stringProvider,
        theme = chipboxPreviewTheme(darkTheme, stringProvider, showListItemDebugOverlay),
        syntheticWidthClass = syntheticWidthClass,
        content = content,
    )
}

/**
 * Renders a settings screen through SAGE's shared settings host (with its 640 dp row cap) and
 * VM-free top bar, matching the real Settings route's layout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreenPreview(
    screenState: ListState,
    darkTheme: Boolean,
    syntheticWidthClass: WidthClass,
    showListItemDebugOverlay: Boolean = false,
) {
    val stringProvider = rememberChipboxStringProvider()
    val state = remember(screenState, stringProvider) { screenState.toActual(stringProvider) }
    val title = state.title
    SageScreenPreview(
        stringProvider = stringProvider,
        theme = chipboxPreviewTheme(darkTheme, stringProvider, showListItemDebugOverlay),
        syntheticWidthClass = syntheticWidthClass,
        chrome = { _, _, content ->
            Scaffold(topBar = { TopAppBar(title = { Text(text = title.title.orEmpty()) }) }) { inner ->
                content(inner, syntheticWidthClass)
            }
        },
    ) { _ ->
        SageSettingsContent(
            state = state,
            actionSink = ActionSink { },
            widthClass = syntheticWidthClass,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Chipbox's theme, text provider and logger around a preview. */
private fun chipboxPreviewTheme(
    darkTheme: Boolean,
    stringProvider: StringProvider,
    showListItemDebugOverlay: Boolean,
): PreviewTheme = { content ->
    AppTheme(darkTheme = darkTheme) {
        ProvideChipboxText(
            stringProvider = stringProvider,
            showListItemDebugOverlay = showListItemDebugOverlay,
        ) {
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
