# `:features:search:real`

> The search screen: a ViewModel on SAGE's search pipeline plus SAGE's search screen (in-screen field over a results grid) fed with Chipbox's strings.

> The screen's `State`/`Action` value types live in `:features:search:api`; this module holds the ViewModel, Route and runtime helpers.

The `:real` half of the search feature — the implementation the app includes to
actually show the screen. It holds `SearchViewModel`
(`@ContributesIntoMap(AppScope)` + `@ViewModelKey` + `@Inject`), the
the Compose UI. Unlike a stock
list-screen feature, search **does not** route through `ChipboxListEntry` /
`ListScreen` — it renders SAGE's `SearchScreen` (`:common:ui:search-screen`: a
`LazyVerticalGrid` of SAGE `ListModel`s with the search field and a status-bar scrim
overlaid on top) through `SearchContent`, so the usual `*Route → ChipboxListEntry`
quartet is replaced by `SearchRoute` + `SearchContent`.

## Contents

| File | What it is |
| --- | --- |
| `SearchViewModel.kt` | `ChipboxListViewModel<SearchState>`. Feeds the typed text to SAGE's `SearchPipeline` (`:common:search`: 300ms debounce, min length 3, superseded-search cancellation), runs `searchGames/Songs/Artists` together as one result, and records history through the pipeline's gate: 3s after submission and once every section has settled with something in it, so a slow search is still recorded. Handles navigation (game/artist detail), plays song results as a `director` setlist, and removes history entries. Reports one `search_performed` (`Telemetry.recordSearch`) per submitted query once all three sections have settled — a zero-result search counts too, and the query text is never sent. `SearchTelemetryReporter` owns the once-per-query rule: it remembers the reported query rather than arming itself on the pipeline's null-results emission, which a `StateFlow` may conflate away, and a null submission re-arms it. |
| `SearchRoute.kt` | `SearchRoute(onEvent, modifier)` — resolves the VM via `metroViewModel()`, collects `events`, and feeds `uiStateActual.listItems` + raw `query` + `showDebug` into `SearchContent`. |
| `SearchContent.kt` | `SearchContent(...)`: SAGE's `SearchScreen` with Chipbox's hint and content-description strings, wired to `SearchAction.QueryChanged`/`BackClicked`. Grid, field, side insets, auto-focus (skipped under `LocalInspectionMode`), cursor-at-end and the scrim all come from SAGE. |
| `SearchTelemetryReporterTest.kt` | `commonTest` coverage of the `search_performed` rule in isolation: two queries whose settled submissions arrive back to back (no null-results emission between them, as a conflated flow delivers them) are both counted, a re-emission of the same query is not, a still-loading section holds the count back, and a query searched again after the pipeline cleared counts again. |
| `SearchViewModelTest.kt` | `commonTest` coverage of the debounce/submit pipeline, `Data → LCE` mapping, the history-record gate (3s linger, cancel on a new query, a slow search recorded once it settles), every action handler, and the `search_performed` count (the sum once per settled submission, zero results included, none while a section still loads, no query text in any recorded value, each of two successive queries counted once). Layers minimal overrides on `FakeRepository`/`FakeDirector`. |
| `SearchStateTest.kt` | `commonTest` coverage of the recent-search rows: each row names the search in its remove button for screen readers. |
| `SearchContentTest.kt` | `jvmTest`: renders `SearchContent` on the desktop host and pins that typing into a query set from outside lands at its end. |

## Why depend on this module

The app (`apps/android`, `apps/jvm`) depends on `:features:search:real` so the
search route can actually be shown; `SearchViewModel` contributes itself into the
`AppScope` ViewModel map via Metro, and `SearchRoute` is invoked from
`ChipboxScreens.kt`. Navigation-only callers should depend on
`:features:search:api` (the route key) instead — this module `api`-exposes that
module transitively. The `:screenshot` companion depends on this module for its
`SearchContent`/`SearchState` previews.

## Using it

```kotlin
// In ChipboxScreens.kt, the Search route key maps to a Screen that renders:
@Composable
fun SearchRoute(onEvent: (SageEvent) -> Unit, modifier: Modifier = Modifier)

// The screen drives everything through SearchAction, e.g. the search box:
actionSink.sendAction(SearchAction.QueryChanged(newText))
// ...which the VM hands to SAGE's SearchPipeline: debounced (300ms, min 3 chars) into
// submittedQuery, then game/song/artist searches, history recorded 3s later once settled.
```

## Module facts

- **Plugin:** `chipbox.feature.real` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js` (the `feature.real` plugin transitively applies `sage.kmp.js`).
- **Source set:** `commonMain` (impl), `commonTest` (`SearchViewModelTest`, `SearchTelemetryReporterTest`), `jvmTest` (`SearchContentTest`, Compose UI)
- **SAGE/module dependencies:** `api`-exposes `:features:search:api`; `implementation` of `:cbox:common:ui:list:api`, `:cbox:common:ui:components:api`, `:cbox:common:appcomm:api`, `:cbox:common:strings:api`, `:cbox:common:repository:api`, `:cbox:common:models:api`, `:cbox:common:player:common:api`, `:cbox:common:player:director:api`, `:features:game-detail:api`, `:features:artist-detail:api`, `:cbox:common:telemetry` (the `search_performed` Event), plus SAGE `appcomm`/`images`/`ui-components`/`ui-strings`/`search`/`search-screen`. Tests use `:cbox:common:repository:fake`, `:cbox:common:player:director:fake` and SAGE's `FakeTelemetry` (`testing:test-support`).
