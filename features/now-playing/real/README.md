# `:features:now-playing:real`

> The full-screen player: artwork, transport, seek bar, inline setlist, context menus, and error log.

> The screen's `State`/`Action` value types live in `:features:now-playing:api`; this module holds the ViewModel, Route and runtime helpers.

The screen implementation behind the `NowPlaying` route. This is the feature's
`:real` module: it provides a `ChipboxFreeformViewModel` (`@ContributesIntoMap` +
`@ViewModelKey` + `@Inject`) that drives the player off the `Director`, plus the
Compose UI it renders. The app includes this module; `ChipboxScreens.kt` maps
the `NowPlaying` key to `NowPlayingRoute`.

## Contents

**State types (in `:features:now-playing:api`)** — `NowPlayingState.kt` (`NowPlayingState`, the `FreeformState`
that maps `Director`/`Repository`/`FavoritesRepository` data to a
`NowPlayingModel`, plus `SetlistRowData`); `NowPlayingModel.kt` (the immutable UI
model the composables read, plus `NowPlayingError`, `ContextMenuMode`,
`NowPlayingArtist`, `NowPlayingTag`/`NowPlayingTagKind`); `NowPlayingAction.kt`
(the `ChipboxAction` sealed hierarchy — transport taps, seek, context-menu and
setlist actions).

**ViewModel** — `NowPlayingViewModel.kt`: collects `Director` metadata/playback/
session/setlist/error flows and favorite state, translates `NowPlayingAction`s
into `SessionRequest`s, owns the error-log / context-menu auto-dismiss timers,
resolves setlist slot ids to `Track` metadata, and suggests a playlist name when
capturing the current setlist. Navigates away when playback goes `IDLE`/`STOPPED`.
Toggling the track's favorite reports `favorite_toggled` with `kind=track` once the
write succeeded. The playback flow goes through `PlaybackProgressLimit.kt`
(`limitPlaybackProgress()`), which throttles ordinary progress ticks to one per
second while passing state changes, seeks and track changes through immediately,
and flushes the latest withheld tick one second later in non-advancing states.

**Progress throttle** — `PlaybackProgressLimit.kt`: the `Flow<ChipboxPlaybackState>`
operator applied to `Director.playbackState()`; emits a tick at once when anything
other than progress changes or the whole-second position bucket changes, drops
ordinary advancing ticks, and emits the latest withheld tick after one second when
paused/buffering/idle/stopped/error.

**Composables** — `NowPlayingRoute.kt` (the `@Composable` entry point registered
in `ChipboxScreens.kt`; hides the host top bar + mini-player); `NowPlayingContent.kt`
(the responsive root — narrow/wide/compact layouts with shared-element
transitions between the info and setlist panes); `NowPlayingInfoPane.kt`,
`NowPlayingTransport.kt` (artwork/title, seek `ProgressSection`, transport row;
the played and cache fractions animate with `Animatable`s — a 1000 ms linear tween
for ordinary progress and growing cache, 300 ms for jumps/seeks/track changes and a
shrinking cache — following a drag directly and holding the release point until the
model catches up; the cache fill is read in the layout phase and elapsed stays
unanimated; the play/pause control carries `NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG`; the
icon-only transport controls announce their actions — Back, Previous track, Next track,
Show/Hide setlist, More options, and Add to/Remove from Favorites — all from the app
string table; the hidden disabled overflow button is cleared from accessibility),
`SeekDrag.kt` (a drag of the seek bar, which keeps the length it began with when the track's changes),
`NowPlayingContextMenu.kt` (the in-place LINKS/ARTISTS/CONTROLS/TAG menus),
`NowPlayingSetlistPane.kt` (the reorderable, swipe-to-remove inline queue),
`ErrorSection.kt` (the rolling error log; each error's dismiss control announces
"Dismiss error"), `NowPlayingDimens.kt` (shared panel sizing + test tags).

## Why depend on this module

Only the app graph depends on `:real`, to bind the `NowPlayingViewModel` into the
ViewModel map and register `NowPlayingRoute`. Features that merely want to open
the player depend on `:api` for the `NowPlaying` route key instead — `:real`
pulls in the player, repository, favorites, and sage UI stack and should not be a
dependency of other feature screens. (`:real` itself depends on the `:api`
modules of `game-detail`, `games-for-platform`, `artist-detail`, and `playlists`
for its context-menu navigation targets.)

## Using it

```kotlin
// Registered in cbox/common/appui/api/.../ChipboxScreens.kt:
NowPlaying -> NowPlayingScreen   // a TablessScreen whose content() calls:

@Composable
fun NowPlayingRoute(onEvent: (SageEvent) -> Unit, modifier: Modifier = Modifier)
```

The ViewModel is resolved with `metroViewModel<NowPlayingViewModel>()` inside the
route and wrapped by `ChipboxFreeformEntry`, which renders `NowPlayingContent`
from the emitted `NowPlayingModel` and forwards UI `NowPlayingAction`s back to it.

## Module facts

- **Plugin:** `chipbox.plugins.feature.real` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (Compose UI + ViewModel); tests in `commonTest`
- **SAGE/module dependencies:** `:features:now-playing:api` (`api`); the `:api`
  modules of `game-detail`, `games-for-platform`, `artist-detail`, `playlists`;
  `cbox/common` `ui.freeform.api`, `ui.components.api`, `appcomm.api`,
  `strings.api`, `models.api`, `player.common.api`, `player.director.api`,
  `repository.api`, `favorites.api`, `telemetry` (the `favorite_toggled`
  Event); sage `appcomm`, `freeform`, `images`, `ui.components`, `ui.strings`,
  `ui.iconsReal`, and the `reorderable` library.
  Tests use the `player.director`, `repository` and `favorites` `:fake`s, and SAGE's `FakeTelemetry`.
