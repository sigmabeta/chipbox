# `:cbox:common:telemetry:api`

> The two interfaces the app talks to **Telemetry** through: the consent setting and the Event facade.

Kotlin Multiplatform (Android, JVM, JS), `commonMain` only. Feature and shell code depend on
this module, never on `:real`, so they can record Events and read the Settings → Privacy
choice without seeing the reporter, Ktor or storage.

## Contents

| File | What it is |
| --- | --- |
| `TelemetryConsent.kt` | The Settings → Privacy choice: `enabled` (a `Flow<Boolean>` that emits once the stored value is read), `isEnabled()` (synchronous, false until then; the reporter's consent check) and `setEnabled()`. On by default. |
| `ChipboxTelemetry.kt` | Chipbox's own Events: `app_open`, `screen_view` (the route key's class name only, consecutive repeats dropped), `crash`, `error` (its `operation` only, never the error text), `play`, `search_performed`, `action` and `rescan_finished`. Non-blocking, never throws, records nothing while consent is off. |
| `TelemetryCrash.kt`, `TelemetryPlay.kt` | What a crash and a **Recorded play** carry. A crash has no message: its type, thread, a stack reduced to frames and exception types, the logger tags of the recent errors, and the crash's time (null when it is sent at that time). Play names arrive as **Track** / **Artist pseudonym**s; the game pseudonym is null when the game is unknown. |
| `Pseudonyms.kt` | The Track / game / Artist pseudonyms: the first 16 hex characters of an unsalted SHA-256 over the normalised names (trimmed, whitespace collapsed, lowercased) behind a per-kind namespace, so the same text is the same value on every install and device. Here, not in `:real`, so the history recorder needs only this module. |
| `TelemetryAction.kt`, `FavoriteKind.kt`, `SettingName.kt`, `TelemetryDetail.kt` | The default-deny action list, the favorite kinds and Settings entries it may name, and `TelemetryDetail`: a closed, enum-only string, so an action's detail can never carry free text. |

## Why depend on this module

- To record an Event from a view model or the shell (`ChipboxAppUiViewModel` records `screen_view`).
- To show or change the consent setting (`SettingsViewModel`).

## Module facts

- **Plugins:** `sage.kmp`, `sage.kmp.js`, `chipbox.kmp.test`
- **Dependencies:** `kotlinx-coroutines-core` (for `Flow`), `okio` (the identical SHA-256 the pseudonyms need on every target)
- **Tests:** `commonTest` (run as `jvmTest`): `PseudonymsTest`, pinned against an independent SHA-256
- **Implementations:** `:cbox:common:telemetry:real` (production), `:cbox:common:telemetry:fake` (tests)
