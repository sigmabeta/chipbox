package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.zacsweers.metrox.viewmodel.metroViewModel
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.sage.ui.composables.LocalSageStringProvider
import net.sigmabeta.chipbox.ui.theme.api.AppTheme
import net.sigmabeta.sage.ui.composables.subs.LocalForceFakeImages
import net.sigmabeta.sage.ui.tabshell.LocalShellBrowserNavigation
import net.sigmabeta.sage.ui.tabshell.LocalShellPlatformBack
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import net.sigmabeta.sage.ui.voyager.LocalScreenLifecycleOwner

/**
 * Cross-platform entry point for the Chipbox Compose UI: the theme around [ChipboxShell], SAGE's
 * tab shell with Chipbox's tabs, top bar and mini-player. Every screen, Now Playing and Settings
 * included, is pushed onto a tab's own stack inside the shell, so there is no navigator above it.
 *
 * Platform-specific event handling — opening URLs and copying to the clipboard — comes in
 * as callbacks from each host app. Android `MainActivity` passes
 * `Intent(ACTION_VIEW, …) + startActivity` for [onOpenUrl] and
 * `ClipboardManager.setPrimaryClip` for [onCopyToClipboard]; JVM `DesktopMain.kt` passes
 * `Desktop.browse(URI(url))` and `Toolkit.getDefaultToolkit().systemClipboard.setContents
 * (StringSelection(text), null)`. Keeping the chrome itself platform-free is what lets this
 * composable live in commonMain.
 */
@Suppress("LongMethod", "LongParameterList")
@Composable
fun ChipboxAppUi(
    onOpenUrl: (String) -> Unit,
    onCopyToClipboard: (label: String, text: String) -> Unit,
    modifier: Modifier = Modifier,
    // Platform window/activity-level back keys (Escape/Backspace), so they fire whenever the window
    // is focused. Each runs the shell's Back policy. Null for hosts (and previews) that don't wire keys.
    backKeyEvents: Flow<Unit>? = null,
    // Route-key destinations to open from outside a screen's composition — a UI test starting at a
    // deep screen, or a future deep-link. A tab root selects its tab; anything else is pushed onto
    // the active tab. Null for hosts that don't wire programmatic navigation (the apps today).
    activeTabDestinations: Flow<Any>? = null,
    // Observer called with each destination the shell opens from a route key (a screen's
    // `NavigateTo` and [activeTabDestinations]). Lets a UI test assert that an interaction triggered
    // the expected navigation. Null for hosts that aren't observing (the apps today).
    onNavigate: ((Any) -> Unit)? = null,
    // Non-fatal, app-level messages (e.g. a failed localStorage write on web) shown in the shared
    // snackbar host. Null for desktop/Android, which have no such producer yet; web passes the
    // browser-state event flow so a quota failure is visible without crashing the UI.
    messages: Flow<String>? = null,
    // Web-only bridge that mirrors shell navigation into browser history and drives the shell from
    // popstate/deep links. Null on desktop/Android (and in UI tests that don't assert URLs).
    browserNavigation: ChipboxBrowserNavigation? = null,
    // Which surfaces this host exposes. Defaults to the full desktop/Android surface; the browser
    // passes the graph's web capabilities (no library administration, no debug section).
    capabilities: AppCapabilities = AppCapabilities.Default,
) {
    // Materialized before the theme so its persisted theme choice picks the color scheme — and
    // so Metro multibinding misses surface at launch rather than at the first screen entry.
    val appUiViewModel = metroViewModel<ChipboxAppUiViewModel>()
    val themeMode by appUiViewModel.themeMode.collectAsState()
    val brand by appUiViewModel.brandFont.collectAsState()
    val plain by appUiViewModel.plainFont.collectAsState()
    val forceFakeImages by appUiViewModel.forceFakeImages.collectAsState()

    AppTheme(
        brand = brand,
        plain = plain,
        darkTheme = themeMode.darkOverride,
        // Debug builds swap primary/secondary so they're unmistakable next to a release build.
        swapPrimaryAndSecondary = appUiViewModel.isDebugBuild,
    ) {
        val snackbarHostState = remember { SnackbarHostState() }
        val snackbarScope = rememberCoroutineScope()
        val navigatorRef = remember { ShellNavigatorRef() }
        val uiChromeHidden = remember { mutableStateOf(false) }
        val currentOnNavigate by rememberUpdatedState(onNavigate)
        val navigationObserver: (Any) -> Unit = remember { { destination -> currentOnNavigate?.invoke(destination) } }

        // Screens emit events they don't handle themselves into this sink — which is just a method
        // call on the VM. The VM decides whether to forward (or alter) each event by re-emitting it
        // on [ChipboxAppUiViewModel.effects].
        val host = remember(appUiViewModel, capabilities, navigatorRef) {
            ChipboxShellHost(
                outerSink = appUiViewModel::handleEvent,
                capabilities = capabilities,
                navigationObserver = navigationObserver,
                navigatorRef = navigatorRef,
            )
        }

        // Single dispatcher for "do the side effect", invoked by a collector on the VM's [effects]
        // flow. Policy decisions (what to honour, what to drop) live in the VM; this layer just
        // executes whatever the VM forwards.
        val stringProvider = LocalSageStringProvider.current
        val applyEffect = remember(
            snackbarHostState,
            snackbarScope,
            onOpenUrl,
            onCopyToClipboard,
            capabilities,
            stringProvider,
            navigatorRef,
        ) {
            buildOuterSink(
                snackbarHostState = snackbarHostState,
                snackbarScope = snackbarScope,
                capabilities = capabilities,
                stringProvider = stringProvider,
                onNavigateTo = { destination ->
                    navigatorRef.current?.open(destination, capabilities, navigationObserver)
                },
                onNavigateBack = { navigatorRef.current?.back() },
                onOpenUrl = onOpenUrl,
                onCopyToClipboard = onCopyToClipboard,
                onShowUiChrome = { uiChromeHidden.value = false },
                onHideUiChrome = { uiChromeHidden.value = true },
                onUnhandled = appUiViewModel::logUnhandledEvent,
            )
        }
        LaunchedEffect(appUiViewModel, applyEffect) {
            appUiViewModel.effects.collect(applyEffect)
        }

        // Platform-level non-fatal messages (web localStorage quota/corruption) share the
        // same snackbar host as screen events. A null flow means "no producer" (desktop,
        // Android, previews) and costs one no-op effect.
        LaunchedEffect(messages) {
            messages?.collect { message ->
                snackbarHostState.showSnackbar(
                    message = message,
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
            }
        }

        // Programmatic navigation into the shell (UI tests / future deep-links). Collected from the
        // first frame; the navigator is recorded by the first screen to compose.
        LaunchedEffect(activeTabDestinations, navigatorRef, capabilities) {
            activeTabDestinations?.collect { destination ->
                navigatorRef.current?.open(destination, capabilities, navigationObserver)
            }
        }

        val onRouteChanged: (ShellTarget) -> Unit = remember(appUiViewModel, browserNavigation) {
            { route ->
                browserNavigation?.activeTabKey = route.tabKey
                appUiViewModel.setCurrentRoute(route.routeKey())
                // Telemetry's one screen_view observation point: every tab root and pushed screen.
                appUiViewModel.onScreenShown(route.destination())
            }
        }

        CompositionLocalProvider(
            LocalShellPlatformBack provides rememberPlatformShellBack(backKeyEvents),
            LocalShellBrowserNavigation provides browserNavigation,
            // The owner the screen entries observe for foreground/background. Sourced from the
            // platform LocalLifecycleOwner (the Activity / desktop Window provides it) so the
            // centralized ScreenLifecycleEffect has a real lifecycle to follow.
            LocalScreenLifecycleOwner provides LocalLifecycleOwner.current,
            // Debug "image loader = FAKE" → render generated gradient art instead of fetching.
            LocalForceFakeImages provides forceFakeImages,
            // Full-screen screens hide the shell chrome through ShowUiChrome/HideUiChrome.
            LocalUiChromeHidden provides uiChromeHidden.value,
        ) {
            ChipboxShell(
                host = host,
                snackbarHostState = snackbarHostState,
                onRouteChanged = onRouteChanged,
                modifier = modifier,
            )
        }
    }
}
