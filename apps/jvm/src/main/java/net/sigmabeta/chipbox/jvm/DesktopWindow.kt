package net.sigmabeta.chipbox.jvm

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.ui.desktopwindow.WindowSizeKeys
import net.sigmabeta.sage.ui.desktopwindow.rememberPersistedWindowState
import net.sigmabeta.sage.ui.desktopwindow.restoredWindowState

/**
 * Where the window's size is stored. **These are stored data**: earlier versions wrote the size
 * under these names, and changing them would reset every saved window.
 */
internal val ChipboxWindowKeys = WindowSizeKeys(width = "window.width", height = "window.height")

/** Compose's own default window size, used on first launch, before anything is stored. */
internal val ChipboxDefaultWindowSize = DpSize(800.dp, 600.dp)

/** The window state a fresh launch starts from: the size last saved, or the default. */
internal fun restoredChipboxWindowState(storage: Storage): WindowState =
    restoredWindowState(storage, ChipboxDefaultWindowSize, ChipboxWindowKeys)

/**
 * The window's state, opening at the size it was last closed at and saving the size the user
 * gives it. Only a floating window's size is saved (see SAGE's `rememberPersistedWindowState`), so
 * a maximized session does not make the next launch screen-sized.
 */
@Composable
internal fun rememberChipboxWindowState(storage: Storage): WindowState =
    rememberPersistedWindowState(storage, ChipboxDefaultWindowSize, ChipboxWindowKeys)
