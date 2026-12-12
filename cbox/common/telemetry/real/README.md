# `:cbox:common:telemetry:real`

> Chipbox's side of the **Telemetry** pipeline over SAGE's `:common:analytics-http` reporter.

Kotlin Multiplatform: the pipeline is `commonMain`, with one logger subclass per platform that
needs caller-derived tags. It owns the **Install id**, the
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
| `Pseudonyms.kt` | The Track / game / Artist pseudonyms: the first 16 hex characters of an unsalted SHA-256 over the normalised names (trimmed, whitespace collapsed, lowercased) behind a per-kind namespace, so the same text is the same value on every install and device. |
| `TelemetryRedaction.kt` | Redacts `crash` and `error` text before it is recorded: SAGE's `redactPaths` (paths, URLs, IP and MAC addresses) plus chipbox's Windows network paths and emails, each capped to a bounded length. |
| `TelemetryErrorForwarder.kt` | Turns the errors a `Hatchet` logs at `Severity.ERROR` or above into `error` Events — redacted, once per distinct message and Session, up to a session cap, never recursively from Telemetry's own logging. |
| `TelemetryHatchet.kt` | `TelemetryHatchet`, the `TelemetryForwardingHatchet` interface and `withoutTelemetry()`: a logger that decorates another and forwards its errors, plus the unforwarded view the reporter logs through. |
| `TelemetryJvmHatchet.kt` | `jvmSharedMain` (`src/main/java`): the desktop logger, SAGE's `JvmHatchet` subclassed so its caller-derived tags stay put while its errors are forwarded. |
| `TelemetryAndroidHatchet.kt` | `androidMain`: the Android logger, SAGE's `StackTagHatchet` (logcat, chunked lines) subclassed so its errors are forwarded. |
| `BrowserCrash.kt` | `browserCrash()`, which maps a browser `error` / `unhandledrejection` to a `crash` Event, and `PendingCrashes`, which holds the crashes seen before Telemetry exists and hands them over on `attach`. |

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
- **Dependencies:** `api(:cbox:common:telemetry:api)`, `api(sage :common:analytics-http)`, `api(sage :common:storage:common)`, sage `:common:logging`, `:common:di`, `okio` (the identical SHA-256 the pseudonyms need on every target)
- **Tests:** `commonTest` (run as `jvmTest`/`jsTest`) with Ktor's mock engine and okio's `FakeFileSystem`
