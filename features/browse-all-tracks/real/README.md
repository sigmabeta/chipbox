# `:features:browse-all-tracks:real`

> The "Browse all tracks" screen — a windowed, paginated list of the whole track catalog.

> The screen's `State`/`Action` value types live in `:features:browse-all-tracks:api`; this module holds the ViewModel, Route and runtime helpers.

The implementation of the browse-all-tracks feature: a `ChipboxListViewModel`,
the Compose route. As the `:real` module
it's what the app actually includes to show the screen; the screen is a plain
(non-assisted) `ViewModel` contributed into the `AppScope` map and registered in
`ChipboxScreens.kt` as the parameterless `BrowseAllTracksScreen`.

## Contents

| File | What it is |
| --- | --- |
| `BrowseAllTracksViewModel.kt` | `@Inject @ContributesIntoMap(AppScope, binding<ViewModel>()) @ViewModelKey` plain `ChipboxListViewModel<BrowseAllTracksState>`. Windowed pagination via `repository.getAllTracks(withGame = true, limit, offset)` through SAGE's `PagedWindowController` (one request at a time, rows distinct by id, rows kept when a page fails, stops at a short or empty page, page numbers clamped to the `Int` range), mirrored into `state.window`; observes `director.metadataState()` for the playing track; `handleAction` starts an `ALL_TRACKS` session and handles `LoadMore`/`LoadPrevious`/`InitWithPageNumber`. No `@Assisted`/route args. |
| `BrowseAllTracksRoute.kt` | `@Composable BrowseAllTracksRoute(onEvent, modifier)` → `metroViewModel<BrowseAllTracksViewModel>()` → `ChipboxListEntry`. Plain `metroViewModel` since there are no route args. |
| `BrowseAllTracksViewModelTest.kt` | (commonTest) Drives the ViewModel over `FakeRepository`/`FakeDirector` — paging, playback, and the `InitWithPageNumber` prepend seam. |

## Why depend on this module

The app includes `:real` to register and show the screen. Other code that only
needs to navigate here should depend on `:api` for the `BrowseAllTracks` route
key instead — `:real` is wired into the app graph automatically via
`@ContributesIntoMap`, so you rarely reference its types directly.

## Using it

```kotlin
// Inside ChipboxScreens.kt, the parameterless BrowseAllTracksScreen renders:
BrowseAllTracksRoute(onEvent = onEvent)

// To reach the screen, push the route key from :api:
navigator.push(BrowseAllTracks)
```

## Module facts

- **Plugin:** `chipbox.plugins.feature.real` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (+ `commonTest`)
- **SAGE/module dependencies:** `api` → `:features:browse-all-tracks:api`;
  `implementation` → `:cbox:common:ui:list:api`, `:cbox:common:appcomm:api`,
  `:cbox:common:strings:api`, `:cbox:common:repository:api`,
  `:cbox:common:models:api`, `:cbox:common:player:common:api`,
  `:cbox:common:player:director:api`. Tests: `:cbox:common:repository:fake`,
  `:cbox:common:player:director:fake`.
