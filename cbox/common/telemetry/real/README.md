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
| `RealChipboxTelemetry.kt` | `ChipboxTelemetry` over the reporter's `TelemetrySink`: `app_open`, `screen_view` (the route key's simple class name, consecutive repeats dropped), `crash` (`exception_class`, `thread`, `stack`, `recent_errors`, with the Event time taken from the crash's timestamp when it has one), `error` (`operation` only), `play` (artist pseudonyms sorted and comma-joined, `game_pseudonym` left out when null), `search_performed`, `action` and `rescan_finished`. |
| `TelemetryResourceAttributes.kt` | `TelemetryPlatform`, `TelemetryDevice` and `telemetryResourceAttributes()`: exactly `session.id`, `app.platform`, `os.version`, `device.model.identifier`, `device.abi`, `telemetry.schema_version` (1). A blank device fact is sent as `unknown`. |
| `TelemetryEndpoint.kt` | The build-time collector URL and write token; a blank URL turns reporting off. `toString()` hides the token. |
| `ChipboxTelemetryReporter.kt` | Builds `AnalyticsHttpReporter` with service `chipbox` and exposes the app's `analytics` and `telemetry`. `start()` reads the Install id and the stored consent, attaches the reporter, records `app_open` and starts sending. With a blank endpoint it binds SAGE's `NoopAnalytics` and an inert `telemetry`: no client, no file, no request. |
| `DeferredTelemetrySink.kt`, `DeferredAnalytics.kt` | Hold what is recorded before the reporter exists (the first screen usually shows before the Install id is read), then forward. |
| `TelemetryBindings.kt` | Opt-in Metro `@BindingContainer`: Session, `InstallIdStore`, `TelemetryConsent`, and `Analytics` / `ChipboxTelemetry` taken from the graph's `ChipboxTelemetryReporter`. |
| `TelemetryCrashFields.kt` | Reduces a crash to the structural fields a `crash` Event may carry, leaving message text out; its KDoc lists the rare lines that can't be told from a frame. `stack()` joins lines already built from types and frames, cut at a line boundary within 8 KiB. `printedStack()` is for a JVM exception of which only the printed text is left: its type and the lines shaped like a frame, no chained types. `browserStack()` takes the known `name: message` off a V8 stack (or a type alone, if the message was set later; it keeps no stack if neither is there), then keeps the frames (`fn@url:1:2`, `at fn (url:1:2)`) with a script's URL reduced to `scheme://…/script` and any other to `scheme://…`. `recentErrors()` keeps the newest 16 logger tags; `exceptionClass()` keeps a name that is a valid type and sends anything else as `unknown`; `name()` caps a thread name. |
| `TelemetryErrorForwarder.kt` | Turns the errors a `Hatchet` logs at `Severity.ERROR` or above into `error` Events carrying only the logger's tag (`operation`) — once per distinct operation per Session (the message is only looked up to resolve its tag, never kept), up to a session cap, never recursively from Telemetry's own logging. |
| `TelemetryHatchet.kt` | `TelemetryHatchet`, the `TelemetryForwardingHatchet` interface and `withoutTelemetry()`: a logger that decorates another and forwards its errors, plus the unforwarded view the reporter logs through. |
| `TelemetryJvmHatchet.kt` | `jvmSharedMain` (`src/main/java`): the desktop logger, SAGE's `JvmHatchet` subclassed so its caller-derived tags stay put while its errors are forwarded. |
| `TelemetryAndroidHatchet.kt` | `androidMain`: the Android logger, SAGE's `StackTagHatchet` (logcat, chunked lines) subclassed so its errors are forwarded. |
| `BrowserCrash.kt` | `browserCrash()`, which maps a browser `error` / `unhandledrejection` to a `crash` Event (the error's name, its stack's frames and the recent errors' tags; its message is only used to find where it ends in the stack), and `PendingCrashes`, which holds the crashes seen before Telemetry exists and hands them over on `attach`. |
| `BrowserCrashListeners.kt` | `jsMain`: `installBrowserCrashListeners()` records the page's uncaught errors and unhandled rejections in a `PendingCrashes`. It reads nothing from a thrown value that is not an `Error`. |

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
- **Dependencies:** `api(:cbox:common:telemetry:api)`, `api(sage :common:analytics-http)`, `api(sage :common:storage:common)`, sage `:common:logging`, `:common:di`, `okio` (the queue's `FileSystem` and `Path`), `kotlinx-browser` (`jsMain`)
- **Tests:** `commonTest` (run as `jvmTest`/`jsTest`), and `jsTest` for the browser listeners, with Ktor's mock engine and okio's `FakeFileSystem`. `TelemetryLeakTest` logs and crashes with a track title, a path, a `content://` URI and an email through the real facade and checks that none of it reaches an Event.
