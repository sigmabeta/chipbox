package net.sigmabeta.chipbox.common.appui.api

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.playbackErrorStringId
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.ui.fonts.ChipboxFont
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.appinfo.AppInfo
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.settings.GeneralSettingsManager
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.telemetry.ScreenViewRecorder
import net.sigmabeta.sage.ui.StringProvider

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class ChipboxAppUiViewModel(
    settingsManager: ChipboxSettingsManager,
    generalSettingsManager: GeneralSettingsManager,
    debugSettingsManager: DebugSettingsManager,
    appInfo: AppInfo,
    private val hatchet: Hatchet,
    screenViewRecorder: ScreenViewRecorder,
    private val director: Director,
    private val stringProvider: StringProvider,
) : ViewModel() {
    /**
     * Whether this is a debug build. Drives `ChipboxTheme`'s primary/secondary swap so debug
     * builds (Android debug + the always-debug desktop/web targets) are visually distinct from
     * release. Constant for the process, so a plain val rather than a flow.
     */
    val isDebugBuild: Boolean = appInfo.isDebug

    /** The user's persisted theme choice; drives `ChipboxTheme`'s light/dark scheme. */
    val themeMode: StateFlow<ThemeMode> = generalSettingsManager.getThemeMode()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.DEFAULT)

    /** The user's persisted brand/plain typefaces, applied by `ChipboxTheme`. */
    val brandFont: StateFlow<ChipboxFont> = settingsManager.getBrandFont()
        .map { ChipboxFont.fromStorageValue(it, ChipboxFont.DEFAULT_BRAND) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChipboxFont.DEFAULT_BRAND)

    val plainFont: StateFlow<ChipboxFont> = settingsManager.getPlainFont()
        .map { ChipboxFont.fromStorageValue(it, ChipboxFont.DEFAULT_PLAIN) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChipboxFont.DEFAULT_PLAIN)

    /**
     * Whether the UI should render generated gradient art instead of fetching real cover art —
     * driven by the debug "image loader" setting (FAKE). Unlike the audio/data source switches (DI
     * singletons read once at launch), this is a Compose-level toggle, so it applies live. Provided
     * as [net.sigmabeta.sage.ui.composables.subs.LocalForceFakeImages] by the shell.
     */
    val forceFakeImages: StateFlow<Boolean> = debugSettingsManager.getImageLoaderSource()
        .map { it == ImageLoaderSource.FAKE }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _currentRoute = MutableStateFlow<String?>(null)

    /**
     * The route the user is currently looking at — pushed in by the tab shell's route reports via
     * [setCurrentRoute]: `"<tab key>"` at a tab root (e.g. `"LibraryTab"`) or
     * `"<tab key>/<screen key>"` above it (e.g. `"LibraryTab/GameDetail:42"`). `null` until the
     * shell reports its first route.
     *
     * Lets cross-cutting policy in this VM consult what's actually on screen without having to know
     * about Voyager.
     */
    val currentRoute: StateFlow<String?> = _currentRoute.asStateFlow()

    /** Called from the shell whenever the visible route changes. */
    fun setCurrentRoute(key: String?) {
        // Skip the log on no-op updates — the shell's [LaunchedEffect] is keyed on the
        // composed route string, so this should already be deduped, but guarding here
        // keeps the log clean if a future caller pushes redundantly.
        if (_currentRoute.value == key) return
        hatchet.v("${this::class.simpleName} route: ${_currentRoute.value} -> $key")
        _currentRoute.value = key
    }

    private val shownScreen = MutableStateFlow<Any?>(null)

    init {
        viewModelScope.launch { screenViewRecorder.follow(shownScreen) }
    }

    /**
     * Tells Telemetry which screen the shell now shows, named by its route key: a tab root as its
     * tab's (`Home`, `Library`, `Search`), a pushed screen as the one that produced it, and null for a
     * screen without one. [ScreenViewRecorder] records a `screen_view` once the screen has stayed, so
     * the tabs a deep link or a restored route passes through don't count. Only the route key's class
     * name is sent, never its arguments.
     */
    fun onScreenShown(destination: Any?) {
        shownScreen.value = destination
    }

    private val _effects = MutableSharedFlow<SageEvent>(
        replay = 0,
        extraBufferCapacity = EFFECTS_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /**
     * Events the host (`ChipboxAppUi`) should apply — navigation, snackbars, clipboard,
     * etc. Populated by [handleEvent] after running any policy. A simple
     * pass-through today; the indirection means future cross-cutting decisions
     * (e.g. "drop snackbars while NowPlaying is on top") live
     * here, in one place, instead of in the host's event-application layer.
     */
    val effects: SharedFlow<SageEvent> = _effects.asSharedFlow()

    init {
        // A failed track or session must be visible whatever screen is open: Now Playing's error log
        // may not be on screen, and when the very first session fails there is no mini-player either.
        viewModelScope.launch {
            director.errorEvents().collect { handleEvent(it.toSnackbar()) }
        }
    }

    private fun PlayerErrorEvent.toSnackbar(): SageEvent.ShowSnackbar {
        val message = stringProvider.getString(playbackErrorStringId(error.reason))
        val title = track?.title?.takeIf { it.isNotBlank() }
        return SageEvent.ShowSnackbar(
            message = if (title == null) message else "$title: $message",
            withDismissAction = true,
            source = "Director",
        )
    }

    /**
     * Single entry point for every event that escapes a screen: a
     * [net.sigmabeta.chipbox.appcomm.ChipboxEvent] or one of SAGE's ([SageEvent.NavigateBack],
     * [SageEvent.ShowSnackbar]). Subclasses of policy go here; for now everything is forwarded
     * verbatim to [effects].
     */
    fun handleEvent(event: SageEvent) {
        hatchet.v("${this::class.simpleName} event: $event")
        // Future: filter / transform / drop based on `currentRoute` or other VM state.
        _effects.tryEmit(event)
    }

    /**
     * Logs an event the host has no handler for. [SageEvent] is open, so the host's dispatch over
     * it cannot be exhaustive; a SAGE event chipbox does not act on lands here instead of vanishing.
     */
    fun logUnhandledEvent(event: SageEvent) {
        hatchet.w("${this::class.simpleName} unhandled event: $event")
    }
}

private const val EFFECTS_BUFFER = 64
