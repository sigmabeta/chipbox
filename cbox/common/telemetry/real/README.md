# `:cbox:common:telemetry:real`

> Chipbox's side of the **Telemetry** pipeline over SAGE's `:common:analytics-http` reporter.

Kotlin Multiplatform, everything in `commonMain`. It owns the **Install id**, the
**Session** id, the consent setting, the Event facade and the per-launch reporter start-up.
Each app graph supplies only what differs per platform: the Ktor engine, the file system
and queue path, and the device facts. See `PRIVACY.md` for what is sent and
`docs/adr/0004-device-telemetry.md` for why.

## Contents

| File | What it is |
| --- | --- |
| `InstallIdStore.kt` | The Install id: a random UUID minted on first read and stored in SAGE `Storage` under `telemetry.install_id`. Clearing app or site data loses it. |
| `TelemetrySession.kt` | This launch's Session id: random, in memory, one per process or page load. |
| `StorageTelemetryConsent.kt` | `TelemetryConsent` over `Storage` (`setting.telemetry.enabled`, default true). |
| `RealChipboxTelemetry.kt` | `ChipboxTelemetry` over the reporter's `TelemetrySink`: `app_open`, `screen_view` (the route key's simple class name, consecutive repeats dropped), `crash`, `error`, `play` (artist pseudonyms sorted and comma-joined), `search_performed`, `action` and `rescan_finished`. |
| `TelemetryResourceAttributes.kt` | `TelemetryPlatform`, `TelemetryDevice` and `telemetryResourceAttributes()`: exactly `session.id`, `app.platform`, `os.version`, `device.model.identifier`, `device.abi`, `telemetry.schema_version` (1). A blank device fact is sent as `unknown`. |
| `TelemetryEndpoint.kt` | The build-time collector URL and write token; a blank URL turns reporting off. `toString()` hides the token. |
| `ChipboxTelemetryReporter.kt` | Builds `AnalyticsHttpReporter` with service `chipbox` and exposes the app's `analytics` and `telemetry`. `start()` reads the Install id and the stored consent, attaches the reporter, records `app_open` and starts sending. With a blank endpoint it binds SAGE's `NoopAnalytics` and an inert `telemetry`: no client, no file, no request. |
| `DeferredTelemetrySink.kt`, `DeferredAnalytics.kt` | Hold what is recorded before the reporter exists (the first screen usually shows before the Install id is read), then forward. |
| `TelemetryBindings.kt` | Opt-in Metro `@BindingContainer`: Session, `InstallIdStore`, `TelemetryConsent`, and `Analytics` / `ChipboxTelemetry` taken from the graph's `ChipboxTelemetryReporter`. |

## Using it

An app graph lists `TelemetryBindings` in `bindingContainers`, contributes one provider of
`ChipboxTelemetryReporter` with its platform's engine and paths, and calls
`telemetryReporter.start()` once at launch:

| App | Provider | Engine | Queue | Started from |
| --- | --- | --- | --- | --- |
| Android | `AndroidTelemetryModule` | OkHttp | `filesDir/telemetry/queue.jsonl` | `ChipboxApplication.onCreate` |
| Desktop | `JvmTelemetryModule` | OkHttp | `<appDataDir>/telemetry/queue.jsonl` | `Main.kt` |
| Browser | `WebTelemetryModule` | Ktor JS | in-memory `FakeFileSystem` | `JsMain.main` |

No app binds a `NetworkStatusProvider`, so the reporter relies on its own retry and backoff.

## Module facts

- **Plugins:** `sage.kmp`, `sage.kmp.js`, `chipbox.kmp.test`, Metro
- **Dependencies:** `api(:cbox:common:telemetry:api)`, `api(sage :common:analytics-http)`, `api(sage :common:storage:common)`, sage `:common:logging`, `:common:di`
- **Tests:** `commonTest` (run as `jvmTest`/`jsTest`) with Ktor's mock engine and okio's `FakeFileSystem`
