package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.ui.Modifier
import net.sigmabeta.sage.ui.desktopwindow.backMouseButton as sageBackMouseButton

/**
 * JVM/desktop actual — SAGE's `backMouseButton`: a rising edge on the mouse "back" button fires
 * [onBack] once per physical press; button state is only read, never consumed.
 */
internal actual fun Modifier.backMouseButton(onBack: () -> Unit): Modifier = sageBackMouseButton(onBack)
