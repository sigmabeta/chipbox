# Anatomy of a feature screen

Every user-facing screen lives under `features/<name>/` and is a list-based
screen built on SAGE's `ListState`/`ListModel` system, a `ChipboxListViewModel`,
Metro DI, and Voyager navigation. Learn one feature and you know them all.

## Module split

- `features/<name>/api` (`chipbox.feature.api`, KMP) — exports the route key and
  the screen's `State`/`Action` value types (so other features can reference the
  route key, and so the desktop UI builds the same screen from the same types).
  - Route key: `@Serializable data object Settings` (or `data class GameDetail(val id: Long)`).
  - `<Name>State` (extends `ListState`) and `<Name>Action` (extends `ChipboxAction`).
  - Declare the public dependencies these types expose (SAGE list/components/
    strings, models, `ChipboxAction`, …) in the `:api` build file. Keep the
    ViewModel, Route and anything platform- or runtime-specific in `:real`.
- `features/<name>/real` (`chipbox.feature.real`, KMP) — the ViewModel and the
  Route composable (the impl).
- `features/<name>/screenshot` (`sage.screenshot`, Android) — Paparazzi tests.

## The ViewModel

Base class: `ChipboxListViewModel<S : ListState>`
(`cbox/common/ui/list/api/src/commonMain/kotlin/.../ChipboxListViewModel.kt`).
It extends SAGE's `ListViewModel` (itself an `androidx.lifecycle.ViewModel`) and
exposes:

- `state: StateFlow<S>` — raw typed state (used by tests).
- `uiStateActual: StateFlow<ListStateActual>` — rendered form, derived via
  `S.toActual(stringProvider)` (calls `title()` + `toListItems()`).
- `events: SharedFlow<SageEvent>` — one-shot effects: `ChipboxEvent`s (typed
  navigation, URLs, chrome requests…) plus SAGE's `SageEvent.NavigateBack` and
  `SageEvent.ShowSnackbar`.
- `protected updateState { it.copy(...) }`, `protected emit(event)`,
  `final sendAction(action)` → dispatches to your `abstract handleAction(SageAction)`.
  A `Resume` or `Pause` that doesn't change whether the screen is in the
  foreground is dropped, so resume side effects run once per foreground entry.

Constructor params are always `StringProvider` + `Hatchet` plus your
dependencies. Injection is Metro:

**Simple VM** (no route args):

```kotlin
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class SettingsViewModel @Inject constructor(
    private val settingsManager: ChipboxSettingsManager,
    private val repository: Repository,
    stringProvider: StringProvider,
    private val hatchet: Hatchet,
) : ChipboxListViewModel<SettingsState>(SettingsState(), stringProvider, hatchet) {

    override fun handleAction(action: SageAction) {
        when (action) {
            SettingsAction.AddFolderClicked -> emit(ChipboxEvent.PickFolder)
            SettingsAction.ManageLibraryClicked -> emit(ChipboxEvent.NavigateTo(ManageLibrary))
            else -> Unit
        }
    }
}
```

**Route-arg VM** (`@AssistedInject`) — args travel via the assisted factory, NOT
`SavedStateHandle` (AndroidX nav was removed; Voyager pushes typed `Screen`s):

```kotlin
@AssistedInject
class GameDetailViewModel(
    @Assisted private val gameId: Long,
    private val repository: Repository,
    private val director: Director,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<GameDetailState>(GameDetailState(), stringProvider, hatchet) {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey(Factory::class)
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ManualViewModelAssistedFactory {
        fun create(@Assisted gameId: Long): GameDetailViewModel
    }
}
```

Async data is wrapped in `LCE<T>` (Loading/Content/Error/Uninitialized), not
`T?`. `ListState` provides `LCE<T>.sectionWithStandardErrorAndLoading(...)` to
turn an `LCE` into list rows with standard loading skeletons + error rows.

## The State

`<Name>State : ListState` is an immutable data class implementing:

- `title(stringProvider): TitleBarModel`
- `toListItems(stringProvider): List<ListModel>`
- optional `override val columnType: ColumnType` (default `One`; also `Regular`,
  `Staggered` → grid).

`toListItems` builds rows from SAGE/chipbox `ListModel` types:
`SectionHeaderListModel`, `NameCaptionListModel`, `IconNameValueListModel`,
`DropdownSettingListModel`, `LabelValueListModel`, `CtaListModel`,
`HeroImageListModel`, `HorizontalScrollerListModel`, `LoadingItemListModel`,
`ErrorStateListModel`, `EmptyStateListModel`, `NoopListModel` (filtered out).
SAGE's are in `sage/common/ui/components`; chipbox-specific ones in
`cbox/common/ui/components/api`.

## The Route composable

`<Name>Route(onEvent: (SageEvent) -> Unit, modifier)` resolves the VM with
`metroViewModel<VM>()` and hands it to `ChipboxListEntry`, which collects
`uiStateActual`, measures width → column count, and renders via SAGE's
`ListScreen` (1 col) or `GridScreen` (>1):

```kotlin
@Composable
fun LibraryRoute(onEvent: (SageEvent) -> Unit, modifier: Modifier = Modifier) {
    val viewModel: LibraryViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
```

A Route may be `expect`/`actual` when it needs platform-specific behaviour.
`SettingsRoute` is the canonical example: it's `expect` in commonMain with
actuals per target that intercept `ChipboxEvent.PickFolder` locally — androidMain
and jvmMain push the in-app `FolderPicker` screen, jsMain is an enforcement-only
stub — and forward every other event to the host sink.

Three screens are SAGE's own (`sage/common/library-screens`): the folder picker,
Manage Library and the scan status screen. Their `:real` modules hold a ViewModel
that subclasses SAGE's and a Route, and their `:api` modules the route key. They
navigate with SAGE's `LibraryScreenEvent`, which `buildScreenSink` turns into
Chipbox's routes. A change to how they look or behave belongs in SAGE.

Rendering/action flow: `ListModel.Content(...)` calls `actionSink.sendAction(action)`
→ VM `sendAction` logs + dispatches to `handleAction` → `updateState`/`emit`.

## Navigation registration (Voyager)

All wiring is in
`cbox/common/appui/api/src/commonMain/kotlin/.../ChipboxScreens.kt`.

- `screenFor(destination: Any): DestinationScreen` maps each feature's route key to a
  Voyager `Screen`. Add a `when` arm here for a new screen; it `error()`s on
  unknown destinations (no silent drops). The tab-root keys (`Home`, `Library`,
  `Search`) select their tab instead (`tabKeyFor`).
- Each `Screen` wraps its `Route` in `ScreenScaffold { … }` (gives it its event sink and
  sends its title to the shell's top bar) and pulls `LocalChipboxEventSink.current` as the
  `onEvent` sink. A screen that hides chrome declares it as a SAGE `ShellChromeScreen`.
- The app runs in SAGE's tab shell (`SageTabShell`): three root tabs (`Home`, `Library`,
  `Search`) each own a Voyager `Navigator`, and the shell applies SAGE's
  `WithPerScreenViewModelStore` to every screen. VMs emit `ChipboxEvent.NavigateTo`/
  `SageEvent.NavigateBack` → the screen's sink pushes onto the active tab or runs the shell's
  Back policy; system events (snackbar, openUrl, clipboard, picker) bubble to the app-level sink.
- **Parameterized `Screen`s must give a distinct `key`** (e.g. `GameDetail:$id`) and be data
  classes (browser history matches screens by equality), and on JVM/JS SAGE's `WithPerScreenViewModelStore` gives each Screen its own
  `ViewModelStore` — otherwise `metroViewModel<VM>()` returns the same cached
  instance across different args (e.g. `GamesForPlatform(GENESIS)` reusing the
  Dreamcast VM).

## Screenshot module

`features/<name>/screenshot` holds:
- a `@DevicePreviews @Composable` that calls `ListScreenPreview(screenState = <Name>State)`
  (wraps the **state object**, not the VM, to avoid runtime/DI deps);
- a `ScreenshotTest` subclass (Paparazzi) snapshotting each
  `ScreenshotDevices.matrix` config.

Check with `./gradlew verifyPaparazziDebug`; re-record (overwrites LFS goldens)
with `testDebugUnitTest`.

## New-feature checklist

1. `:api` — `@Serializable` route key + `<Name>State`/`<Name>Action`.
2. `:real` — `<Name>ViewModel` (`@ContributesIntoMap`+`@ViewModelKey`+`@Inject`,
   or `@AssistedInject`+factory for args) and `<Name>Route` (`metroViewModel` →
   `ChipboxListEntry`).
3. Register the route key → `Screen` in `ChipboxScreens.kt`.
4. Add module paths to `settings.gradle.kts`; add `:real` to `apps/android` and
   `apps/jvm` deps.
5. `:screenshot` preview + Paparazzi test (optional but conventional).
