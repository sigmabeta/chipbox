# `:cbox:common:ui:components:api`

> Chipbox's plug-in into SAGE's shared renderer suite, plus the Chipbox-owned `ListModel` row.

The built-in `ListModel` renderer suite now lives in SAGE
([`:common:ui:composables`](../../../../../sage/common/ui/composables/README.md), package
`net.sigmabeta.sage.ui.composables`). This module no longer holds a copy of it; it keeps only the
Chipbox-specific row and the glue that plugs it into SAGE's `ListModel.Content` entry point.

## Contents

- **Chipbox-owned row** — `NowPlayingHomeCardListModel` / `NowPlayingHomeCard` (the Home-row
  variant of the mini-player). It lives here rather than in SAGE because it's Chipbox-domain.
- **`chipboxRenderers(showListItemDebugOverlay)`** — builds a `SageRenderers` whose `contentFor`
  maps the Chipbox row to its card and asks SAGE's `libraryContentFor` for the scan card (tagged with
  their model `simpleName`, the way the old `ComposableMapping` did), whose `previewImage` plugs Chipbox's Android `BitmapGenerator` art
  back into SAGE's inspection-mode stand-in, and whose `showListItemDebugOverlay` enables SAGE's
  built-in list-item debug overlay. SAGE's `ListModel.Content` consults it before its built-in
  renderers; every other model falls through to SAGE.
- **`ProvideChipboxText(stringProvider, showListItemDebugOverlay) { }`** — remembers
  `chipboxRenderers(showListItemDebugOverlay)` and calls SAGE's
  `ProvideSageRenderers(stringProvider, renderers)` (in `ChipboxText.kt`), installing
  `LocalSageStringProvider` + `LocalSageRenderers`. Every composition root (Android, desktop, web,
  the Paparazzi `ScreenPreview`s, the UI-test harnesses) collects the effective
  `ListItemOverlayProvider.showListItemOverlayFlow` and passes it here. The same file holds
  `playPauseContentDescription(isPlaying)`, the one play/pause description the mini-player, Now
  Playing transport and Home card all use (it names the action, not the icon), built on SAGE's
  `.text()` helper. `NowPlayingHomeCard`'s play/pause button carries
  `NOW_PLAYING_HOME_CARD_PLAY_PAUSE_TAG` and that description.
- **`chipboxPreviewImage`** — an `expect val` of type `(@Composable (SourceInfo, Modifier) -> Unit)?`
  with an Android `actual` that reuses `BitmapGenerator` (keeps the recorded Paparazzi goldens
  byte-identical) and JVM/JS `actual`s that are `null` (SAGE's default gradient).

## Why depend on this module

Depend on `:cbox:common:ui:components:api` from any module that needs the Chipbox `ListModel` row
(`NowPlayingHomeCardListModel`) or the shared
`ProvideChipboxText`/`chipboxRenderers` wiring. It re-exports `libs.sage.common.ui.composables`
and `libs.sage.common.ui.libraryComposables` (`api(...)`), so consumers get SAGE's `ListModel` vocabulary, the shared renderer entry points
(`ListModel.Content`, `SageRenderers`, `CrossfadeText`, `CrossfadeImage`, …), and this module's
Chipbox-only surface from one dependency.

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source sets:** `commonMain` (rows + renderers + provider helper), `androidMain`/`jvmMain`/`jsMain`
  (the `chipboxPreviewImage` actuals)
- **SAGE/module dependencies:** `libs.sage.common.ui.composables` and
  `libs.sage.common.ui.libraryComposables` (`api`),
  `libs.sage.common.ui.iconsReal`; project dep `:cbox:common:strings:api` (for `ChipboxStringId` in
  `playPauseContentDescription`);
  `androidMain` adds `:cbox:android:images:api` (`BitmapGenerator`).
