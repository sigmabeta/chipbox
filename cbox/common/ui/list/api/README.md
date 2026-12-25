# `:cbox:common:ui:list:api`

> The list-screen integration layer: the base `ChipboxListViewModel` every feature extends, plus the Compose entry points that bind it to SAGE's list/grid screens.

The `:api` module at the heart of Chipbox's feature-screen pattern. It supplies
the abstract `ChipboxListViewModel` that every list-based feature subclasses and
the shared Compose scaffolding (`ChipboxListEntry`, `ChipboxReorderableEntry`)
that wires a VM's rendered state into SAGE's `ListScreen`/`GridScreen`/
`ReorderableScreen`. Being `:api`, it is the public contract feature `:api`/`:real`
modules build against; there is no `:real` impl — the building blocks live here.

Read `arch-docs/architecture/feature-screens.md` for the end-to-end anatomy of a
feature screen; this module provides the VM base and the Route's rendering half.

## Contents

| File | What it is |
| --- | --- |
| `ChipboxListViewModel.kt` | The base VM class every list feature extends. `abstract class ChipboxListViewModel<S : ListState>(initialState, stringProvider, hatchet) : ListViewModel<S>()`, a thin layer over SAGE's `ListViewModel`. The base owns typed `state: StateFlow<S>`, derives `uiStateActual: StateFlow<ListStateActual>` off the main thread, carries the `SageEvent` stream, and drops a `Resume`/`Pause` that doesn't change foreground state (so resume side effects run once per foreground entry). This class adds the constructor shape, `events` (= `uiEvents`, typed `SageEvent`), `showDebug`, `protected emit(event)`, and a `final sendAction()` that logs each action before the base dispatches it to `abstract handleAction(SageAction)`. |
| `ChipboxListEntry.kt` | `@Composable ChipboxListEntry(viewModel, onEvent, modifier)` — the rendering half of a Route. Forwards `events` to `onEvent`, runs SAGE's `ScreenLifecycleEffect` (`:common:ui:voyager`; Resume/Pause from `LocalScreenLifecycleOwner`), sets the title bar, then `BoxWithConstraints` measures the content width (not the window: chipbox sits inside the nav rail and insets) → `WidthClass.fromDp(maxWidth)` (COMPACT/MEDIUM/EXPANDED at 600/840 dp) and hands it to SAGE's `AdaptiveListScreen`, which renders a `GridScreen` for more than one column (honoring `ColumnType.Staggered`) and a `ListScreen` otherwise, including a column wider than the screen (zero columns). Passes the VM itself as the `ActionSink`. A second overload takes any SAGE `ListViewModel` (plus `showDebug`, default false) for screens whose ViewModel comes straight from SAGE, such as the component gallery. |
| `ChipboxReorderableEntry.kt` | Drag-reorder sibling of `ChipboxListEntry` (single column, no grid). Same event/lifecycle/title plumbing, but renders SAGE's `ReorderableScreen`. Its `itemContent` peels wrappers outside-in: `DismissibleListModel` → `SwipeToRemoveBox`, `DraggableListModel` → `DraggableListItem` with a drag handle, else a plain row. Reorder needs no wiring here — `ReorderableScreen` emits `SageAction.Reorder` to the VM's `handleAction` on drop. |

## Why depend on this module

Every `features/*/real` module depends on this to write its ViewModel and Route:
extend `ChipboxListViewModel<MyState>` and hand it to `ChipboxListEntry` (or
`ChipboxReorderableEntry` for drag-to-reorder screens). Feature `:api` modules
that only declare `State`/`Action`/route keys typically don't need it — they
depend on SAGE's `:list` for `ListState` directly. The app host
(`ChipboxAppUi`) provides `LocalScreenLifecycleOwner` so foreground/background
reaches the active screen's VM.

## Using it

```kotlin
// :real — the ViewModel
class LibraryViewModel @Inject constructor(
    private val repository: Repository,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<LibraryState>(LibraryState(), stringProvider, hatchet) {

    override fun handleAction(action: SageAction) {
        when (action) {
            SageAction.Resume -> viewModelScope.launch { /* refresh */ }
            is LibraryAction.ItemClicked ->
                emit(ChipboxEvent.NavigateTo(GameDetail(action.id)))
            else -> Unit
        }
    }

    private fun onLoaded(games: List<Game>) = updateState { it.copy(games = games) }
}

// :real — the Route
@Composable
fun LibraryRoute(onEvent: (SageEvent) -> Unit, modifier: Modifier = Modifier) {
    val viewModel: LibraryViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** SAGE `common.list`, `common.appcomm`, `common.ui.strings`, `common.ui.components`, `common.logging`, `common.ui.listScreens`, `common.ui.navScaffold` (impl, `SCREEN_SIDE_MARGIN`); `common.ui.voyager` (impl, `ScreenLifecycleEffect`); `androidx.lifecycle.viewmodel`. Project: `:cbox:common:appcomm:api` (api), `:cbox:common:ui:chrome:api`, `:cbox:common:ui:components:api` (impl).
