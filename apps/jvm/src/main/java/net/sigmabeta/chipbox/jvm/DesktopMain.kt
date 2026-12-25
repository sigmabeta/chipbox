package net.sigmabeta.chipbox.jvm

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dev.zacsweers.metrox.viewmodel.LocalMetroViewModelFactory
import java.awt.SplashScreen
import kotlinx.coroutines.flow.MutableSharedFlow
import net.sigmabeta.chipbox.common.appui.api.ChipboxAppUi
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.jvm.di.JvmChipboxGraph
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.desktopwindow.BackKeyHandler
import net.sigmabeta.sage.ui.desktopwindow.OpenUrlResult
import net.sigmabeta.sage.ui.desktopwindow.openUrl
import net.sigmabeta.sage.ui.perf.LocalLogger
import net.sigmabeta.sage.ui.tabshell.ShellDeepLinkSource
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * Compose Multiplatform entry point for the JVM/desktop target. Calls the same
 * [ChipboxAppUi] composable the Android `MainActivity` does so the chrome / tab navigator /
 * per-tab Navigators are identical across both platforms — the dividend of converting
 * `cbox/android/appui/api` to `sage.kmp` and lifting the system event sink's Intent /
 * Clipboard usage into platform callbacks.
 *
 * `onOpenUrl` is SAGE's `openUrl` (AWT's `Desktop.browse` underneath — `xdg-open` on Linux,
 * `open` on macOS, `cmd /c start` on Windows; http and https only, and it never throws, so a
 * failure is logged). `onCopyToClipboard` writes to
 * the system clipboard via AWT. The folder-picker callback isn't wired here — it's the
 * `expect`/`actual` `SettingsRoute`'s job, and the JVM actual lives in
 * `features/settings/real/src/jvmMain` (uses `javax.swing.JFileChooser`).
 */
fun runDesktop(graph: JvmChipboxGraph, deepLinks: ShellDeepLinkSource? = null) = application {
    // Window-level key handling so Escape/Backspace navigate back whenever the window is focused,
    // not only after a focusable child is clicked. SAGE's BackKeyHandler is the bubble-phase handler
    // (it sees only keys the focused composable didn't consume, so the Search text field keeps
    // Backspace for editing) with a rising-edge guard, so a held key fires a single back per physical
    // press; it forgets held keys when the window loses focus. The shell collects this flow (see
    // ChipboxAppUi's backKeyEvents) and routes each signal to its back handler.
    val backKeyEvents = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val backKeys = remember { BackKeyHandler { backKeyEvents.tryEmit(Unit) } }
    // The desktop target is always a debug build (AppInfo.isDebug == true), but read it through the
    // graph rather than hardcoding so the title/icon track AppInfo if a release desktop ever ships —
    // matching the primary/secondary palette swap ChipboxAppUi applies on the same flag.
    val isDebug = graph.appInfo.isDebug
    val windowState = rememberChipboxWindowState(graph.storage)
    // The launcher icon ships as a classpath resource; decode it directly, since the
    // painterResource(String) overload is deprecated in favour of the Compose resources library.
    val windowIcon = remember(isDebug) {
        val name = if (isDebug) "ic_launcher_debug.webp" else "ic_launcher.webp"
        val stream = Thread.currentThread().contextClassLoader?.getResourceAsStream(name)
            ?: ClassLoader.getSystemResourceAsStream(name)
            ?: return@remember null
        BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(stream.use { it.readBytes() }).toComposeImageBitmap())
    }

    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = if (isDebug) "Chipbox Debug" else "Chipbox",
        icon = windowIcon,
        onKeyEvent = backKeys::onKeyEvent,
    ) {
        backKeys.TrackWindowFocus()
        // Dismiss the launcher splash (-splash:, shown since before main()) once the window's
        // content first composes — the real UI is up. getSplashScreen() is null when no splash
        // was launched (IDE run without the flag, headless), so this is a safe, idempotent no-op.
        LaunchedEffect(Unit) { SplashScreen.getSplashScreen()?.close() }
        val showListItemOverlay by graph.listItemOverlayProvider.showListItemOverlayFlow.collectAsState()
        ProvideChipboxText(
            stringProvider = graph.stringProvider,
            showListItemDebugOverlay = showListItemOverlay,
        ) {
            CompositionLocalProvider(
                LocalMetroViewModelFactory provides graph.metroViewModelFactory,
                LocalLogger provides graph.hatchet,
            ) {
                // Arrow keys -> directional focus movement, the way Android's D-pad does it natively.
                // Compose Desktop only wires Tab/Shift-Tab to focus traversal out of the box, so without
                // this, focus never moves with the arrow keys. `onKeyEvent` is the bubble-phase handler:
                // the focused composable sees each key first (text fields keep Left/Right for the caret,
                // a focused list item ignores arrows), and only unconsumed keys reach here. `moveFocus`
                // returns whether focus actually moved — we return that so an at-the-edge press isn't
                // swallowed, and so LazyColumn's beyond-bounds composition kicks in when stepping past
                // the last visible row (the same foundation path Android exercises).
                val focusManager = LocalFocusManager.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            val direction = when (event.key) {
                                Key.DirectionUp -> FocusDirection.Up
                                Key.DirectionDown -> FocusDirection.Down
                                Key.DirectionLeft -> FocusDirection.Left
                                Key.DirectionRight -> FocusDirection.Right
                                else -> return@onKeyEvent false
                            }
                            focusManager.moveFocus(direction)
                        },
                ) {
                    ChipboxAppUi(
                        onOpenUrl = { url -> openLink(url, graph.hatchet) },
                        onCopyToClipboard = { _, text -> copyToClipboard(text) },
                        backKeyEvents = backKeyEvents,
                        deepLinks = deepLinks,
                    )
                }
            }
        }
    }
}

private fun openLink(url: String, hatchet: Hatchet) {
    when (val result = openUrl(url)) {
        OpenUrlResult.Opened -> Unit
        else -> hatchet.w("Could not open $url: $result")
    }
}

private fun copyToClipboard(text: String) {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    clipboard.setContents(StringSelection(text), null)
}
