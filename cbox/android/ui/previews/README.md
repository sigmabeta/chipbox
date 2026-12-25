# `:cbox:android:ui:previews`

> Paparazzi/`@Preview` scaffolding — VM-free screen rendering on SAGE's screenshot harness, and a deterministic fake-model generator.

Android UI support module: shared helpers that let feature `:screenshot` modules and Compose
`@Preview`s render a screen's `ListState` through the real SAGE list pipeline without ViewModels
or DI, so Paparazzi snapshots are stable. Not an `:api`/`:di` module — it's a test/preview support
library consumed only by leaf `:features:*:screenshot` modules (so the Paparazzi runtime never
reaches the shipped app).

## Contents

| File | What it is |
| --- | --- |
| `ScreenPreview.kt` | `ListScreenPreview` (renders a `ListState` through SAGE's `ListScreenPreview` with chipbox's theme, text provider and strings) and `ScreenPreview` (for screens that own their chrome, e.g. Search), both wrapping `:testing:screenshot-harness`; and `previewWidthClass()` (`WidthClass.fromDp` of the device's screen width). |
| `ChipboxPreviewStrings.kt` | `rememberChipboxStringProvider()` — the `@Preview` / Paparazzi string provider over `ChipboxStringId` + `SageComponentStringId`, built on SAGE's `rememberPreviewStringProvider` (classpath `LocalResourceReader` under Paparazzi, id-name fallback under Layoutlib). |
| `fake/FakeModelGenerator.kt` | Deterministic `Game`/`Track`/`Artist` generator seeded for stable goldens; owns its `Random`/`StringGenerator`. |

The device matrix (`ScreenshotDevices`), the `ScreenshotTest` base class every screenshot test extends, and
`@DevicePreviews` come from SAGE's screenshot harness, which this module exposes as `api`.

## Why depend on this module

A feature's `:screenshot` (Paparazzi) module depends on this to render its screens deterministically
and to fabricate stable fake models. Only those leaf modules consume it, so the dependency is a
plain `implementation` and the Paparazzi runtime has no path into the app.

## Using it

```kotlin
class GamesScreenshots : ScreenshotTest() {
    @Test
    fun gamesScreen() = snapshot {
        ListScreenPreview(
            screenState = FakeModelGenerator().randomGames().toListState(),
            darkTheme = false,
            syntheticWidthClass = widthClass,
        )
    }
}
```

## Module facts

- **Plugin:** `sage.android` + `sage.compose.android`
- **Targets:** Android only
- **Source set:** `src/main/java`
- **SAGE/module dependencies:** `:cbox:android:ui:theme:api`, `:cbox:common:ui:components:api`, `:cbox:common:strings:real`/`:api`, `:cbox:common:models:api`, several `sage.common.*` list/ui/perf modules, Compose, `sage.testing.screenshotHarness` (api)
