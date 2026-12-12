# `:cbox:common:telemetry:api`

> The two interfaces the app talks to **Telemetry** through: the consent setting and the Event facade.

Kotlin Multiplatform (Android, JVM, JS), `commonMain` only. Feature and shell code depend on
this module, never on `:real`, so they can record Events and read the Settings → Privacy
choice without seeing the reporter, Ktor or storage.

## Contents

| File | What it is |
| --- | --- |
| `TelemetryConsent.kt` | The Settings → Privacy choice: `enabled` (a `Flow<Boolean>` that emits once the stored value is read), `isEnabled()` (synchronous, false until then; the reporter's consent check) and `setEnabled()`. On by default. |
| `ChipboxTelemetry.kt` | Chipbox's own Events: `recordAppOpen()` (`app_open`) and `recordScreenView(destination)` (`screen_view`, the route key's class name only, consecutive repeats dropped). Non-blocking, never throws, records nothing while consent is off. |

## Why depend on this module

- To record an Event from a view model or the shell (`ChipboxAppUiViewModel` records `screen_view`).
- To show or change the consent setting (`SettingsViewModel`).

## Module facts

- **Plugins:** `sage.kmp`, `sage.kmp.js`
- **Dependencies:** `kotlinx-coroutines-core` (for `Flow`)
- **Implementations:** `:cbox:common:telemetry:real` (production), `:cbox:common:telemetry:fake` (tests)
