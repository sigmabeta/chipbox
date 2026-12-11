package net.sigmabeta.chipbox.common.ui.list.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.ListViewModel
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider

/**
 * Base ViewModel for any Chipbox screen rendered through [ChipboxListEntry] (a SAGE [ListState]
 * driving [net.sigmabeta.sage.ui.list.ListScreen] or [net.sigmabeta.sage.ui.list.GridScreen]).
 *
 * A thin layer over SAGE's [ListViewModel], which owns the typed [state], its off-main rendering into
 * [uiStateActual], the event stream and the `Resume`/`Pause` coalescing. This class adds chipbox's
 * constructor shape (the opening state, [StringProvider] and [Hatchet] as arguments), a verbose log
 * line per action, [showDebug], and the names feature ViewModels and their tests use: [events] for
 * [uiEvents] and [emit] for [emitEvent].
 *
 * No scheduler is set, so [updateState] and [handleAction] run at once on the caller's thread. When
 * a screen needs async data, launch into `viewModelScope` and call [updateState] from the result.
 *
 * @param S the concrete [ListState] subtype this view model owns
 * @param initialState the state rendered before any action is handled
 * @param stringProvider resolves the [net.sigmabeta.sage.ui.SageStringId]s of every rendered state
 * @param hatchet logger; every action is logged at verbose level, including the `Resume`/`Pause`
 *   that the base then drops
 */
abstract class ChipboxListViewModel<S : ListState>(
    private val initialState: S,
    final override val stringProvider: StringProvider,
    private val hatchet: Hatchet,
) : ListViewModel<S>() {

    final override fun initialState(): S = initialState

    private val _showDebug = MutableStateFlow(false)

    /**
     * Whether to render diagnostic overlays in [net.sigmabeta.sage.components.ListModel] composables
     * (e.g. error stack traces in `ErrorStateListModel`). Always false today.
     */
    val showDebug: StateFlow<Boolean> = _showDebug.asStateFlow()

    /**
     * One-shot effects: [net.sigmabeta.chipbox.appcomm.ChipboxEvent]s and SAGE's own
     * ([SageEvent.NavigateBack], [SageEvent.ShowSnackbar]). The same stream as [uiEvents];
     * [ChipboxListEntry] forwards it to the host's `onEvent`.
     */
    val events: SharedFlow<SageEvent> get() = uiEvents

    /**
     * Emit a one-shot effect. Subclasses call this from [handleAction] instead of touching a
     * navigator or a `SnackbarHostState`, keeping the view model framework-free.
     */
    protected fun emit(event: SageEvent) = emitEvent(event)

    /**
     * Logs [action], then hands it to the base, which drops a `Resume` or `Pause` that does not
     * change whether the screen is in the foreground. Final so a subclass cannot skip the log line;
     * override [handleAction] instead.
     */
    final override fun sendAction(action: SageAction) {
        hatchet.v("${this::class.simpleName} action: $action")
        super.sendAction(action)
    }
}
