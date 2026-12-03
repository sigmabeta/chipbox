# `:features:playlist-detail:screenshot`

> Paparazzi visual-regression goldens for the playlist-detail screen.

The Android-only `:screenshot` companion to `:features:playlist-detail:api`: a set
of `@DevicePreviews` composables driving `PlaylistDetailState` through
`ListScreenPreview`, plus a parameterized Paparazzi test that snapshots each across
the interesting devices and themes.

## Contents

| File | What it is |
| --- | --- |
| `preview/PlaylistDetail.kt` | `@DevicePreviews` composables for each state — content, empty, editing, renaming, confirming-delete, and not-found — each calling `ListScreenPreview(screenState = ...)`. |
| `preview/PlaylistDetailScreenshots.kt` | `ScreenshotTest` subclass (Paparazzi); one `@Test` per preview, parameterized over `ScreenshotDevices.matrix`. |

## Why depend on this module

Nothing depends on this module — it is a leaf test companion. It exists only to
host the Paparazzi goldens (under `src/test/snapshots/`) and guard the
playlist-detail UI against unintended visual changes. It depends on
`:features:playlist-detail:api` to render the screen against its state.

## Using it

```kotlin
// Verify the goldens (does NOT re-record). Prefer scripts/dev/paparazzi-diff.sh.
./gradlew verifyPaparazziDebug
```

## Module facts

- **Plugin:** `sage.screenshot`
- **Targets:** Android only
- **Source set:** `src/main/java` (previews), `src/test/java` (Paparazzi test)
- **SAGE/module dependencies:** `:features:playlist-detail:api`
