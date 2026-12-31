package net.sigmabeta.chipbox.features.managelibrary.preview

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import net.sigmabeta.chipbox.ui.previews.ListScreenPreview
import net.sigmabeta.chipbox.ui.previews.previewWidthClass
import net.sigmabeta.sage.library.LibraryLocationInfo
import net.sigmabeta.sage.library.screens.ManageLibraryState
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.testing.screenshot.DevicePreviews
import net.sigmabeta.sage.ui.Icon

@DevicePreviews
@Composable
internal fun ManageLibrary(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    ListScreenPreview(
        screenState = manageLibraryState(),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

@DevicePreviews
@Composable
internal fun ManageLibraryEmpty(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    ListScreenPreview(
        screenState = ManageLibraryState(emptyIcon = Icon.MusicNote),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

private fun manageLibraryState() = ManageLibraryState(
    folders = listOf(
        LibraryLocationInfo("/storage/emulated/0/Music/NSF", "NSF"),
        LibraryLocationInfo("/storage/emulated/0/Music/SPC", "SPC"),
        LibraryLocationInfo("/storage/emulated/0/Music/PSF", "PSF"),
    ),
)
