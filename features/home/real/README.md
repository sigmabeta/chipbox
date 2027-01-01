# `:features:home:real`

> The Home screen implementation — a modular, card-stacked landing tab assembled from independent SAGE `HomeModule`s.

> The screen's `State`/`Action` value types live in `:features:home:api`; this module holds the ViewModel, Route and runtime helpers.

The `:real` half of the Home feature: the `ChipboxListViewModel`, the Compose
`Route`, the concrete card modules, and the Metro DI bindings that wire them in.
The `State`/`Action` types live in `:features:home:api`, and each module
implements SAGE's shared home-module contract (`:common:home-modules`, package
`net.sigmabeta.sage.home`: `HomeModule`, `HomeModuleSection` and
`HomeSectionState`). The
app includes this module to actually render Home; it is the only module that
depends on the content/playback/scanner repositories. The screen is a list of
sections, each owned by a `HomeModule` that emits its own `LCE<HomeModuleSection>`
flow — the ViewModel seeds the slots with `toSections()` and patches each one
independently with `withReport()` as data arrives, so a new
row is a single-file change plus one DI `@Binds @IntoSet`.

## Contents

This is a large module; files are grouped by role.

- **Screen scaffolding** — `HomeViewModel.kt`
  (`@ContributesIntoMap(AppScope)` + `@ViewModelKey`, injects `Set<HomeModule>` +
  `Repository`/`Director`/`LibrarySource`/`Scanner`; collects every module's flow,
  drives the first-run empty state off `repository.getAllTracks(limit = 1)`, and
  routes clicks/random picks/playback toggles/scan-card opens in `handleAction`), `HomeState.kt` (in `:api`)
  (`HomeState : ListState` holding SAGE's `HomeSectionState` slots; renders each
  slot through the shared `toListItems()`, which supplies the header, single-item
  and scroller rules, and renders the empty-state CTAs). Host policy:
  `AppCapabilities.canManageLibrary = false` (web) swaps the empty-state copy to
  "managed on the server" and renders no folder/rescan CTAs; the ViewModel also
  ignores those two actions so a stale event cannot start a browser scan.
  `HomeAction.kt` (in `:api`; `sealed class HomeAction : ChipboxAction()` — game/artist/song clicks, the
  random "RNG" actions, folder/rescan CTAs, and now-playing card events),
  `HomeRoute.kt` (`HomeRoute(onEvent, modifier)` → `metroViewModel()` →
  `ChipboxListEntry`). `HomeViewModel` also handles SAGE's
  `SageAction.NotifClearClicked` by removing the notification from `NotifManager`.
- **Module abstraction** (SAGE `:common:home-modules`, re-exposed by `:api`) — the `HomeModule`
  interface (`id`, `priority`, `showHeader`, the optional section settings, `state():
  Flow<LCE<HomeModuleSection>>`, and `onAction(action)`, which `HomeViewModel` calls with every
  action it handles) and the `HomeModuleSection` row type (title + pre-built `ListModel`s).
- **Card modules** — `modules/*HomeModule.kt`, one `HomeModule` per Home row,
  ordered by `priority`: `NotifHomeModule` (-100, the in-app notification /
  error-message row backed by `NotifManager`; hidden when empty, and each
  notification card names its dismiss button for screen readers),
  `NowPlayingHomeModule` (0, headerless hero card; takes every playback tick only
  while the card is on screen, from its appear/disappear actions, and otherwise
  rebuilds only on a track or play-state change),
  `ScanStatusHomeModule` (50, SAGE's live scan card over `Scanner.asLibraryScanner()`,
  throttled to the injected `module/ScanRefreshInterval` — app graphs pass the
  production cadence, the UI-test graph passes `0` to disable the `sample` throttle
  and keep the card in lockstep with the driven scan verbs; tapping the card of a
  running scan opens the scan status screen),
  `GameOfTheDayHomeModule` (100), `RecentlyAddedGamesHomeModule` (150, a random
  sample of games added in the last week via `Repository.getRecentlyAddedGames`),
  `RecentlyPlayedGamesHomeModule` (200),
  `MostPlayedSongsHomeModule` (300), `MostPlayedGamesHomeModule`,
  `MostPlayedArtistsHomeModule` (500), and `RngTakeTheWheelHomeModule` (1000,
  the random-pick tiles). Each module that shows loading or error rows builds its
  `content()` with SAGE's `asSectionStates(id)`, which owns `home.<id>.load` and
  turns a failure into that module's error; it stays inside `content()`, after
  `hideSectionWhileScanning`, so a running scan still hides the row. Modules that
  can have nothing to show (most-played, recently-played, unplayed) pass
  `loadingFirst = false`, so they add no `Loading` of their own and stay hidden
  until the repository itself starts loading; with empty history the history rows
  never show placeholders, including after a scan. Game-of-the-day and
  recently-added always start with `Loading`.
- **DI bindings** — `di/HomeModuleBindings.kt`:
  `@ContributesTo(AppScope)` interface that `@Multibinds` the `Set<HomeModule>`
  and `@Binds @IntoSet` each concrete module into it.
- **Tests** (`commonTest`) — `HomeViewModelTest.kt`, `HomeCapabilitiesTest.kt`
  (server-managed empty state + ignored CTAs), `HomeSectionRenderingTest.kt`
  (inline error and empty-section rendering through the shared contract),
  `modules/GameOfTheDayHomeModuleTest.kt`,
  `modules/MostPlayedArtistsHomeModuleTest.kt`,
  `modules/MostPlayedGamesHomeModuleTest.kt`,
  `modules/MostPlayedSongsHomeModuleTest.kt`, `modules/NotifHomeModuleTest.kt`,
  `modules/NowPlayingHomeModuleTest.kt`,
  `modules/RecentlyAddedGamesHomeModuleTest.kt`,
  `modules/RecentlyPlayedGamesHomeModuleTest.kt`,
  `modules/RngTakeTheWheelHomeModuleTest.kt`,
  `modules/ScanStatusHomeModuleTest.kt`, `modules/UnplayedGamesHomeModuleTest.kt`,
  driven over the repository/history/scanner/director/notif fakes.

## Why depend on this module

The app (`apps/android`, `apps/jvm`) depends on `:features:home:real` so the Home
screen and its ViewModel get contributed into the `AppScope` graph and are rendered
by the shell's Home tab, which Home selects through `tabKeyFor` (Home is a tab root,
not a screen: `ChipboxScreens.screenFor(Home)` throws). To merely *navigate* to Home,
depend on `:features:home:api` instead — `:real` `api`-exposes `:api`, so it pulls
the route key along transitively. Adding a new Home card means adding a
`HomeModule` here and binding it in `HomeModuleBindings`; nothing else needs to
change.

## Using it

```kotlin
// A new Home row: implement SAGE's HomeModule, then bind it into the set.
class FavoritesHomeModule @Inject constructor(
    private val repository: Repository,
    private val stringProvider: StringProvider,
) : HomeModule {
    override val id = "favorites"
    override val priority = 250 // renders between recently-played (200) and most-played-songs (300)

    override fun state(): Flow<LCE<HomeModuleSection>> =
        repository.getFavorites()
            .map { /* … */ LCE.Content(HomeModuleSection(title, items)) }
            .asSectionStates(id)
}

// In HomeModuleBindings:
@Binds @IntoSet
fun bindFavoritesModule(impl: FavoritesHomeModule): HomeModule
```

**Keep `state()` cheap — fast loading is a hard requirement.** Home collects every
module's flow on open, so a row must render quickly. Never load the whole catalog
and filter/shuffle in memory (e.g. `getAllGames()` then `.filter`/`.shuffled`); push
the filter, limit, and any random pick into a bounded, indexed repository query. If
the surgical query you need doesn't exist, add it to `Repository` (and all its impls)
rather than post-filtering a list-everything call — see `RecentlyAddedGamesHomeModule`
over `Repository.getRecentlyAddedGames` for the pattern.

```kotlin
// Rendering the screen (done by ChipboxScreens):
@Composable
fun HomeRoute(onEvent: (SageEvent) -> Unit, modifier: Modifier = Modifier) {
    val viewModel: HomeViewModel = metroViewModel()
    ChipboxListEntry(viewModel, onEvent, modifier)
}
```

## Module facts

- **Plugin:** `chipbox.feature.real` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js` (the
  `feature.real` plugin transitively applies `sage.kmp.js`).
- **Source set:** `commonMain` (impl) + `commonTest` (tests).
- **SAGE/module dependencies:** `api`-exposes `:features:home:api` (and through it SAGE's
  `:common:home-modules`); implements
  against `cbox/common` `ui.components.api`, `ui.list.api`, `appcomm.api`,
  `capabilities.api`, `notif.api`, `strings.api`, `repository.api`, `history.api`, `models.api`,
  `scanner.api`,
  `contentsource.api`, `player.common.api`, `player.director.api`; and the
  `:api`s of the `artist-detail`, `folder-picker`, `game-detail`, `now-playing`,
  and `rescan-status` features (navigation targets, and from the last the scan's icons and captions). Tests use the
  repository/history/contentsource/scanner/director `:fake`s.
