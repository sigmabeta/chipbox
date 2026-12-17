# `:cbox:common:ui:theme:api`

> The shared Chipbox Compose theme — color schemes, typography, and the multiplatform `ChipboxTheme()` / `AppTheme()` entry points.

The `:api` module holding Chipbox's Material3 theme: the light/dark color
schemes, the `Typography` builder (on SAGE's shared type scale), and the
composable theme wrappers used by both the shared `ChipboxAppUi` (Android +
desktop) and Compose previews. Pure Compose, no Android-platform dependencies in
`commonMain`. Being `:api`, it is the public theme surface other UI modules
consume directly.

## Contents

**Theme entry points** — `AppTheme.kt` and `ChipboxTheme.kt`.
`AppTheme(brand, plain, fontScale, darkTheme, swapPrimaryAndSecondary, content)`
is the `ChipboxFont`-typed convenience: it converts the picked `ChipboxFont`s to
`FontFamily`s via `ChipboxFont.toFontFamily()` (hence the dep on `:fonts:real`,
not `:api`) and delegates to `ChipboxTheme`. `ChipboxTheme(brand, plain, scale,
darkTheme, swapPrimaryAndSecondary, content)` builds typography via
`buildChipboxTypography`, then delegates scheme selection and the Material3
wrapper to SAGE's `SageTheme`: `darkTheme` is `true`/`false`/`null` (follow OS);
the chosen Chipbox scheme (with the primary/secondary swap applied when requested)
is passed as `lightColors`/`darkColors`, and the content lambda recolors the
ripple state-layer to `MaterialTheme.colorScheme.primary`. **`swapPrimaryAndSecondary`**
is a debug-build marker — `ChipboxAppUi` sets it to `AppInfo.isDebug` so debug
(and the always-debug desktop/web) builds are instantly distinguishable.

**Color palette** — `Colors.kt`. The full Material3 token set as `Color` `val`s
across light/dark × default/medium-contrast/high-contrast, assembled into the
`ChipboxLight` (`lightColorScheme`) and `ChipboxDark` (`darkColorScheme`)
schemes. Also `ColorScheme.withPrimarySecondarySwapped()` — exchanges the
primary ↔ secondary *roles* (with on-colors and containers, so text stays
legible), driving `swapPrimaryAndSecondary`.

**Typography** — `Typography.kt`. `buildChipboxTypography(brand, plain, scale)` is SAGE's
`sageTypography` (`:common:ui:typography`): the shared Material3 type scale (sizes, weights,
line heights, tracking, and the Android no-font-padding base style), with `brand` on
display/headline/title-large and `plain` on the rest, and `scale` multiplying sizes and line
heights uniformly. Chipbox contributes only the fonts and the scale. `ChipboxTypographyTest`
pins every slot, so a change to the shared scale shows up here before it shows up in goldens.

**Font defaults** — `tokens/ChipboxFontDefaults.kt`: `Brand = ChipboxFont.DEFAULT_BRAND`,
`Plain = ChipboxFont.DEFAULT_PLAIN`, public so `apps/jvm` can reach them.

## Why depend on this module

Depend on `:cbox:common:ui:theme:api` to wrap your Compose UI in the Chipbox
theme or to reach the schemes/tokens directly. The app shells call `AppTheme {}`
(or `ChipboxTheme {}` on JVM with `FontFamily.Default`); previews and screenshot
tests use the same entry points so goldens match production styling.

## Using it

```kotlin
AppTheme(darkTheme = userPickedDark, swapPrimaryAndSecondary = AppInfo.isDebug) {
    // ...your app content; MaterialTheme.colorScheme / .typography are now Chipbox's...
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (theme, colors, typography, font defaults); `jvmTest` (`ChipboxTypographyTest`).
- **SAGE/module dependencies:** `:cbox:common:ui:fonts:real` (api — for `ChipboxFont` + `toFontFamily()`); SAGE `:common:ui:theme` (the `SageTheme` wrapper) and `:common:ui:typography` (for `buildChipboxTypography`).
