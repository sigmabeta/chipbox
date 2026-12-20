package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.core.screen.Screen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatus
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.webroutes.allowsNavigation
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.ui.Icon as SageIcon
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.composables.LocalSageStringProvider
import net.sigmabeta.sage.ui.composables.showSageSnackbar
import net.sigmabeta.sage.ui.list.currentWindowWidthClass
import net.sigmabeta.sage.ui.navscaffold.ShellNavItem
import net.sigmabeta.sage.ui.tabshell.LocalShellNavigator
import net.sigmabeta.sage.ui.tabshell.SageTabShell
import net.sigmabeta.sage.ui.tabshell.ShellNavigator
import net.sigmabeta.sage.ui.tabshell.ShellTab
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import net.sigmabeta.sage.ui.tabshell.ShellTopBarOptions
import net.sigmabeta.sage.ui.vector

internal const val HOME_TAB_KEY = "HomeTab"
internal const val LIBRARY_TAB_KEY = "LibraryTab"
internal const val SEARCH_TAB_KEY = "SearchTab"

/**
 * The tab shell's navigator, for callers outside its screens: the top bar's menu button, the
 * app-level effects and the programmatic-navigation seam. Every screen's scaffold records it, so it
 * is set from the shell's first frame.
 */
@Stable
internal class ShellNavigatorRef {
    var current: ShellNavigator? by mutableStateOf(null)
}

/**
 * What each screen's event sink needs from the app: the app-level sink for events the screen does
 * not handle itself, the host's [capabilities], the [navigationObserver] that hears every
 * destination opened, and the [navigatorRef] the screen records the shell's navigator in.
 */
internal class ChipboxShellHost(
    val outerSink: (SageEvent) -> Unit,
    val capabilities: AppCapabilities,
    val navigationObserver: (Any) -> Unit,
    val navigatorRef: ShellNavigatorRef,
)

internal val LocalChipboxShellHost = staticCompositionLocalOf<ChipboxShellHost> {
    error("LocalChipboxShellHost not provided")
}

/**
 * Whether a full-screen screen (the immersive Now Playing player) has hidden the app chrome through
 * `SageEvent.HideUiChrome`. Screens opt into hiding it; the shell's other routes ignore this state.
 */
internal val LocalUiChromeHidden = compositionLocalOf { false }

/** One of Chipbox's three tabs: its nav item and the root screen at the bottom of its stack. */
private class ChipboxTab(
    key: String,
    label: String,
    icon: SageIcon,
    root: Screen,
) : ShellTab(
    navItem = ShellNavItem(
        key = key,
        label = label,
        icon = { Icon(icon.vector(), contentDescription = null) },
    ),
    root = root,
)

/**
 * Chipbox's navigation shell: SAGE's tab shell with the Home, Library and Search tabs, a centred top
 * bar whose menu button opens Settings, and the mini-player ([PlayerStatus]) as the bottom overlay.
 *
 * The shell owns layout, insets and navigation: a rail from medium widths up and a bottom bar
 * below, each tab's own back stack, the Back policy, and chrome that resets to the screen's own on
 * every route change. With the keyboard open the content, mini-player and bottom bar all sit above
 * it while the rail stays put. Clicking the mini-player pushes Now Playing onto the active tab.
 */
@Composable
internal fun ChipboxShell(
    host: ChipboxShellHost,
    snackbarHostState: SnackbarHostState,
    onRouteChanged: (ShellTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalSageStringProvider.current
    val tabs = remember(strings) {
        listOf(
            ChipboxTab(HOME_TAB_KEY, strings.getString(ChipboxStringId.APPUI_TAB_HOME), SageIcon.Home, HomeTabRoot),
            ChipboxTab(
                LIBRARY_TAB_KEY,
                strings.getString(ChipboxStringId.APPUI_TAB_LIBRARY),
                SageIcon.Library,
                LibraryTabRoot,
            ),
            ChipboxTab(
                SEARCH_TAB_KEY,
                strings.getString(ChipboxStringId.APPUI_TAB_SEARCH),
                SageIcon.Search,
                SearchTabRoot,
            ),
        )
    }
    val topBar = remember(strings, host) {
        ShellTopBarOptions(
            menuDescription = strings.getString(ChipboxStringId.ACCY_CDESC_TOPBAR_MENU),
            backDescription = strings.getString(ChipboxStringId.ACCY_CDESC_TOPBAR_BACK),
            onMenu = { host.navigatorRef.current?.push(SettingsDeepScreen) },
            centered = true,
        )
    }

    // Held as a State object, not read here: only each screen's [PlayerStatusListInset] reads it, so
    // the mini player appearing or hiding recomposes those providers and their lists, not the shell.
    val playerStatusVisible = remember { mutableStateOf(false) }

    CompositionLocalProvider(
        LocalChipboxShellHost provides host,
        LocalPlayerStatusVisible provides playerStatusVisible,
    ) {
        SageTabShell(
            tabs = tabs,
            widthClass = currentWindowWidthClass(),
            topBar = topBar,
            modifier = modifier,
            snackbarHostState = snackbarHostState,
            bottomOverlay = { MiniPlayer(onVisibleChange = { playerStatusVisible.value = it }) },
            onRouteChanged = onRouteChanged,
        )
    }
}

@Composable
private fun MiniPlayer(onVisibleChange: (Boolean) -> Unit) {
    val navigator = LocalShellNavigator.current
    PlayerStatus(
        onVisibleChange = onVisibleChange,
        onClick = { navigator.push(NowPlayingScreen) },
    )
}

/** The route key behind [this] route: its tab's root, or the pushed screen's; null for neither. */
internal fun ShellTarget.destination(): Any? = when (val top = screen) {
    null -> rootDestinationFor(tabKey)
    is DestinationScreen -> top.destination
    else -> null
}

/** [this] route as `"<tab key>"` at a tab root, or `"<tab key>/<screen key>"` above it. */
internal fun ShellTarget.routeKey(): String = screen?.let { "$tabKey/${it.key}" } ?: tabKey

/**
 * Builds the outer (app-level) event sink: [ChipboxEvent]s plus SAGE's own
 * [SageEvent.NavigateBack] and [SageEvent.ShowSnackbar]. Platform-side effects come in as
 * callbacks ([onOpenUrl], [onCopyToClipboard]) so this lives in commonMain; each host app fills
 * in the Android (`Intent.ACTION_VIEW` / `ClipboardManager`) or JVM (`Desktop.browse` /
 * `Toolkit.getDefaultToolkit().systemClipboard`) implementation.
 *
 * Screens handle navigation and their own chrome requests in their own sink (`buildScreenSink`), so
 * those reach this sink only when something outside a screen sends them; navigation then goes to
 * the shell's active tab ([onNavigateTo], [onNavigateBack]).
 *
 * [SageEvent] is open, so the dispatch ends in an `else` that hands anything else to
 * [onUnhandled] (the host logs it). `OuterSinkTest` names every [ChipboxEvent] so one that falls
 * through to that `else` fails a test instead of vanishing.
 */
@Suppress("LongParameterList")
internal fun buildOuterSink(
    snackbarHostState: SnackbarHostState,
    snackbarScope: CoroutineScope,
    capabilities: AppCapabilities,
    stringProvider: StringProvider,
    onNavigateTo: (Any) -> Unit,
    onNavigateBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyToClipboard: (label: String, text: String) -> Unit,
    onShowUiChrome: () -> Unit,
    onHideUiChrome: () -> Unit,
    onUnhandled: (SageEvent) -> Unit,
): (SageEvent) -> Unit = { event ->
    when (event) {
        is ChipboxEvent.NavigateTo -> {
            if (capabilities.allowsNavigation(event.destination)) onNavigateTo(event.destination)
        }

        is SageEvent.NavigateBack -> onNavigateBack()

        SageEvent.ShowUiChrome -> onShowUiChrome()

        SageEvent.HideUiChrome -> onHideUiChrome()

        is ChipboxEvent.OpenUrl -> onOpenUrl(event.url)

        is SageEvent.ShowSnackbar -> snackbarScope.launch {
            snackbarHostState.showSageSnackbar(event)
        }

        is ChipboxEvent.CopyToClipboard -> {
            onCopyToClipboard(event.label, event.text)
            val snackbar = SageEvent.ShowSnackbar(
                message = stringProvider.getStringOneArg(
                    ChipboxStringId.APPUI_SNACKBAR_COPIED_TO_CLIPBOARD,
                    event.label,
                ),
                withDismissAction = true,
                source = "ChipboxShell",
            )
            snackbarScope.launch {
                snackbarHostState.showSageSnackbar(snackbar, SnackbarDuration.Short)
            }
        }

        // A mini-player request applies to the screen that made it, so its screen sink handles it.
        // One that reaches the app came from outside any screen and has nothing to apply to.
        is ChipboxEvent.RequestMiniPlayerVisibility -> onUnhandled(event)

        // Screen-local effects intercepted by their owning route (see SettingsRoute on Android —
        // SAF folder picker). On a host that does not manage its library there is nowhere for this
        // to go, so explain the server-side flow instead of silently dead-ending.
        ChipboxEvent.PickFolder -> if (!capabilities.canManageLibrary) {
            snackbarScope.launch {
                snackbarHostState.showSnackbar(
                    message = stringProvider.getString(ChipboxStringId.APPUI_SERVER_MANAGED_LIBRARY),
                    duration = SnackbarDuration.Short,
                )
            }
        }

        // SageEvent is open: a SAGE event chipbox does not act on is logged, not dropped silently.
        else -> onUnhandled(event)
    }
}
