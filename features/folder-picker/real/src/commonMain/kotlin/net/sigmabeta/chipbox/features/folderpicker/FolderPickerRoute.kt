package net.sigmabeta.chipbox.features.folderpicker

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListEntry
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.ui.library.StorageAccessGate

/**
 * The folder picker, once Chipbox may read the user's files. Until then Android shows the request for that access; a
 * browser has no folders to pick and shows nothing.
 */
@Composable
fun FolderPickerRoute(
    onEvent: (SageEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    StorageAccessGate(rationale = ChipboxStringId.FOLDER_PICKER_PERMISSION_RATIONALE, modifier = modifier) {
        // Created inside the gate: it lists its first folder at once.
        val viewModel: FolderPickerViewModel = metroViewModel()
        ChipboxListEntry(viewModel, onEvent, modifier)
    }
}
