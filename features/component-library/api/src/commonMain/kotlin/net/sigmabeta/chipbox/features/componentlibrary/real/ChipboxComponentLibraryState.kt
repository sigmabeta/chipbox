package net.sigmabeta.chipbox.features.componentlibrary.real

import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.componentlibrary.ComponentLibraryState

// SAGE's state compares these by reference, so they are held in properties, not rewritten per state.
private val chipboxTitle: (StringProvider) -> TitleBarModel = { strings ->
    TitleBarModel(
        title = strings.getString(ChipboxStringId.COMPONENT_LIBRARY_SCREEN_TITLE),
        shouldShowBack = true,
    )
}

private val chipboxExtraRows: (StringProvider) -> List<ListModel> = { chipboxSampleCards() }

/**
 * The component gallery Chipbox opens with: SAGE's catalog under Chipbox's title, followed by
 * Chipbox's own cards ([chipboxSampleCards]) under the catalog's "App rows" header.
 */
fun chipboxComponentLibraryState(): ComponentLibraryState =
    ComponentLibraryState(titleOf = chipboxTitle, extraRowsOf = chipboxExtraRows)
