# `:features:rescan-status:real`

> The live scan status screen: SAGE's screen, over Chipbox's scanner.

SAGE's `:common:library-screens` has the screen itself: the scan's time and counts, the file it is
reading or why it failed, then what it changed
([README](../../../sage/common/library-screens/README.md)). It clears the changes when a new scan
starts. This module gives it what is Chipbox's own, and the app includes it to show the screen.
Everyone else navigates to it with the `:features:rescan-status:api` route key.

## Contents

| File | What it is |
| --- | --- |
| `RescanStatusViewModel.kt` | SAGE's `ScanStatusViewModel` over Chipbox's `Scanner`, contributed to the app's Metro graph. |
| `RescanStatusRoute.kt` | The Compose route. |
| `RescanStatusViewModelTest.kt` | What Chipbox adds: its counts, captions, icons and explanation of a wrong folder configuration. |

`Scanner.asLibraryScanner()` (`:cbox:common:scanner:api`) is the scanner as SAGE sees it, and
`chipboxScanPresentation` (`:api`) has the icons and captions. The Home scan card uses both too.

Tapping a changed game emits SAGE's `LibraryScreenEvent.OpenEntry`. The screen's event sink
(`buildScreenSink` in `:cbox:common:appui:api`) turns it into the `GameDetail` route.

## Why depend on this module

Only the app's navigation wiring (`ChipboxScreens.kt`) does, to map the `RescanStatus` route key to a
screen.

## Using it

```kotlin
// in ChipboxScreens.kt the route key maps to a screen that calls:
RescanStatusRoute(onEvent = LocalChipboxEventSink.current)
```

## Module facts

- **Plugin:** `chipbox.feature.real` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source sets:** `commonMain`, `commonTest`
- **SAGE/module dependencies:** `:features:rescan-status:api` (and through it SAGE `library-screens`),
  `:cbox:common:ui:list:api`, `:cbox:common:scanner:api`
