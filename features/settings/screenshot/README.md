# `:features:settings:screenshot`

> Paparazzi visual-regression screenshots for the Settings screen.

The screenshot-test companion for `:features:settings:api`. As a `:screenshot`
module it's Android-only and never shipped: it wraps `SettingsState` in
`ListScreenPreview` and snapshots that preview across the `ScreenshotDevices.matrix`
matrix (phone/tablet sizes × light/dark). It renders the **state object**, not the
ViewModel, so it carries no runtime/DI dependencies.

The previews cover the Privacy section's Telemetry toggle in both states. Settings
is longer than any device's screen, so the test class overrides `devices()`: the
same twelve matrix rows (widths, densities and themes unchanged, so the same width
classes), each made 1400dp tall and portrait so the whole list, About included,
fits. Their labels read `<category> (Full List) <width>x<height>`, with the real
pixel height.

## Contents

| File | What it is |
| --- | --- |
| `preview/Settings.kt` | `@DevicePreviews` previews: `Settings` (Telemetry on, the default), `SettingsTelemetryOff`, and `SettingsBrowser(telemetryEnabled)`. A fixed `AppInfo` keeps the About rows stable. |
| `preview/SettingsScreenshots.kt` | `ScreenshotTest` subclass (Paparazzi): `settingsScreen`, `settingsScreenTelemetryOff`, `settingsScreenBrowserTelemetryOn`, `settingsScreenBrowserTelemetryOff`, each once per full-list-height copy of a `ScreenshotDevices.matrix` config. |

## Why depend on this module

Nothing depends on `:features:settings:screenshot`; it's a test-only leaf included
in `settings.gradle.kts` so its goldens run in CI. It depends on
`:features:settings:api` only to reach `SettingsState`.

## Using it

```sh
scripts/dev/paparazzi-diff.sh :features:settings:screenshot:recordPaparazziDebug   # render and review
```

Prefer `scripts/dev/paparazzi-diff.sh` over invoking the Gradle tasks directly.
Its goldens under `src/test/snapshots/images` (git-LFS) are recorded by a human
once the renders have been reviewed.

## Module facts

- **Plugin:** `sage.screenshot`
- **Targets:** Android only (Paparazzi runs on the JVM unit-test classpath)
- **Source set:** `src/main/java` (the previews) + `src/test/java` (the test); goldens under `src/test/snapshots/images` (git-LFS)
- **SAGE/module dependencies:** `:features:settings:api`, SAGE `:common:appinfo`
