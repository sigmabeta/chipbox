# `:cbox:common:telemetry`

> Chipbox's own part of **Telemetry**: its Events and pseudonyms, its reporter, and the launch code.

Kotlin Multiplatform (Android, JVM, JS). SAGE's
[`:common:telemetry`](../../../sage/common/telemetry/README.md) and
[`:common:crash`](../../../sage/common/crash/README.md) do the work: consent, Install id, queue, sending, `app_open`,
`screen_view`, `search_performed`, `error` and `crash`. Only release and nightly builds send
Telemetry and crash reports; development builds never do. `PRIVACY.md` says what is sent, and
`docs/adr/0004-device-telemetry.md` why.

## Contents

| File | What it is |
| --- | --- |
| `ChipboxEvents.kt` | `Telemetry.recordPlay` and `Telemetry.recordRescanFinished`: the two Events SAGE has no call for. |
| `ChipboxAction.kt`, `FavoriteKind.kt` | The closed list of `action`s, and the favorite kinds and settings their details can name. An action that is not here can't be sent, and a detail is an enum or a boolean, never text. |
| `TelemetryPlay.kt` | What a **Recorded play** carries: pseudonyms, platform, extension and length. |
| `Pseudonyms.kt` | The Track / game / Artist pseudonyms: the first 16 hex characters of an unsalted SHA-256 over the normalised names, so the same text is the same value on every install and device. **Changing it cuts every play off from the ones already counted.** |
| `ChipboxTelemetryPlatform.kt` | What differs between the apps: endpoint, device facts, HTTP client, file system and queue path. Each app provides one. |
| `ChipboxTelemetryBindings.kt` | The one `TelemetryReporter`, as `chipbox`, over that. |
| `ErrorForwarderBindings.kt` (Android, desktop) | The one `TelemetryErrorForwarder` the logger and the launch code share. The browser makes its own before its graph exists. |
| `ChipboxTelemetryLaunch.kt` (Android, desktop) | The graph accessors for the launch, and `startTelemetry()`: crash handler, reporter, error forwarding, then the crashes of earlier launches. |

## Using it

A graph also lists SAGE's `TelemetryBindings` (which binds `Analytics` too), `StoredTelemetryConsentBindings` and, on
Android and the desktop, `CrashBindings`.

| App | Its own part | Queue | Started from |
| --- | --- | --- | --- |
| Android | `AndroidTelemetryBindings` | `noBackupFilesDir/telemetry/queue.jsonl` | `ChipboxApplication.onCreate` |
| Desktop | `JvmTelemetryBindings` | `<appDataDir>/telemetry/queue.jsonl` | `Main.kt` |
| Browser | `WebTelemetryBindings` | in memory | `JsMain.main` |

To add an action, add a `ChipboxAction` and update `PRIVACY.md`.

Who records what: the shell reports the screens (`ChipboxAppUiViewModel`), `:cbox:common:history:real` the plays,
`:cbox:common:scanner:real` the scans, `:features:search:real` the searches, and the view models their own actions once
the change is made.

## Module facts

- **Plugins:** `sage.kmp`, `sage.kmp.js`, `chipbox.kmp.test`, Metro
- **Dependencies:** `api` SAGE's `:common:telemetry` and, on Android and the desktop, `:common:crash`; SAGE's `:common:di`,
  coroutines, `okio` (the identical SHA-256 on every target)
- **Tests:** `commonTest`: `ChipboxEventsTest`, `ChipboxTelemetryReporterTest` (the request a collector gets, a silent
  build, consent off) and `PseudonymsTest`, pinned against an independent SHA-256. `jvmTest`: `OldRequestsTest` compares
  what is sent now with requests captured from the last version that had its own Telemetry code.
- The apps' `AndroidTelemetryLaunchTest` and `JvmTelemetryLaunchTest` run their real graphs against SAGE's
  `TestCollector`.
