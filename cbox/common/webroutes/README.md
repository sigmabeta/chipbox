# `:cbox:common:webroutes`

> Pure route ↔ URL mapping for the browser client — the path table the web shell mirrors into
> `window.history`, plus the shared `allowsNavigation` capability policy.

`apps/js` is a browser client with path-based URLs (ADR-0003): `/game/42`, `/library/favorites`,
`/settings/errors`. This module owns the app's URL table over SAGE's `:common:route-url` codec
(`RouteUrlCodec`): `RouteUrl` is a thin facade whose rules map the feature route keys to paths and
back, with the URL syntax policy and capability filter explicit. `ChipboxDeepLink` exposes the same
codec to the native hosts as `chipbox://` links (and bare paths from desktop launch arguments).
It is pure `commonMain` — no Compose,
no Voyager, no `kotlinx.browser`, no DOM — so the same rules run as Node tests (`jsNodeTest`) and JVM
tests (`jvmTest`) without a browser.

It also hosts `AppCapabilities.allowsNavigation(destination)`, the single capability policy the
in-app event sinks **and** the URL decoder consult. The decoder must never publish a deep link to a
surface the shell refuses, so the policy lives beside the table instead of being duplicated.

## URL table

| URL | Target |
| --- | --- |
| `/` | `ChipboxTarget.Tab(HOME)` |
| `/library` | `ChipboxTarget.Tab(LIBRARY)` |
| `/search` | `ChipboxTarget.Tab(SEARCH)` |
| `/settings` | `Deep(Settings)` |
| `/settings/errors` | `Deep(ErrorLog)` — only when `showErrorLog` (web URL only; no native link) |
| `/library/favorites` | `Deep(Favorites)` |
| `/library/playlists` | `Deep(Playlists())` |
| `/library/playlists/:id` | `Deep(PlaylistDetail(id))` |
| `/library/games` | `Deep(BrowseByGame)` |
| `/library/artists` | `Deep(BrowseByArtist)` |
| `/library/platforms` | `Deep(BrowseByPlatform)` |
| `/library/tracks` | `Deep(BrowseAllTracks)` |
| `/game/:id` | `Deep(GameDetail(id))` |
| `/artist/:id` | `Deep(ArtistDetail(id))` |
| `/artist/:id/tracks?name=…` | `Deep(TracksForArtist(id, name))` |
| `/platform/:enum/games` | `Deep(GamesForPlatform(platform))` |
| `/now-playing` | `Deep(NowPlaying)` |

Rules:

- **Ids are positive decimal longs.** `0`, negative, non-numeric, and overflowing ids are unknown.
- **Platform names are case-insensitive enum names** (`snes`, `SNES`, `gameboy_advance`).
- **Artist names are UTF-8 percent-encoded.** A missing `name` decodes as an empty title; the
  detail screen refetches tracks by id, so the name is cosmetic.
- **Trailing slashes are canonicalised** (`/game/42/` → `GameDetail(42)`); a fragment is ignored.
- **`?api=` and unknown query parameters are ignored.** `?api=` remains the dev server's base-URL
  override (`RemoteRepository.resolveBaseUrl`); the history host re-appends it to every URL it
  writes so a refresh keeps the override.
- **Unknown paths have no target** (`decode` returns null); the host falls back to `/` and
  canonicalises the entry with `replaceState` (`RouteUrl.needsCanonicalization` reports when).
- **Admin and debug-only destinations have no URL.** Manage Library, Folder Picker, Rescan Status,
  Playback Status, Crash Log, and Component Library are hidden on web (ticket 05); `encode` returns
  null and no path decodes to them. The Error Log is the deliberate browser-only exception
  (reachable under Settings → Diagnostics) and its web URL is gated by `showErrorLog`; native links
  refuse it whatever the capabilities.
- **Picker-mode `Playlists` is never encoded.** Its `pendingTrackIds`/`suggestedName` are transient
  bulk-add arguments and its Voyager key is hashed on them; only the normal empty list is a URL.
- **Tab-root destinations canonicalise to their tab.** `Deep(Home)` encodes `/`, and decoding it
  yields `Tab(HOME)` — a tab root is a tab, not a pushed screen.
- **Absolute URLs are accepted** by `decode` (`https://host/game/42`), which is convenient for tests
  and for pasted links; the host itself passes `pathname + search`.

## Native links

`ChipboxDeepLink` decodes the native link text — Android's `ACTION_VIEW` URI or a desktop launch
argument — to a `ChipboxTarget?` with the host's `AppCapabilities` applied. The scheme is
`chipbox`, and its authority is the route's first segment, so a link mirrors the web path:

| Link | Target |
| --- | --- |
| `chipbox://` | `Tab(HOME)` |
| `chipbox://library`, `chipbox://search` | the tab |
| `chipbox://game/42` | `Deep(GameDetail(42))` |
| `chipbox://artist/4/tracks?name=Nobuo%20Uematsu` | `Deep(TracksForArtist(4, "Nobuo Uematsu"))` (`?name=` is optional; absent gives `""`) |
| `chipbox://library/playlists/7` | `Deep(PlaylistDetail(7))` |
| `chipbox://settings/errors` | none — the Error Log is a developer screen with no native link |
| `/game/42`, `game/42` | the same as `chipbox://game/42` (bare desktop argument) |

Query parameters the route declares are decoded as in the web URL (the artist `?name=` percent
decoded, UTF-8, `+` as space); unknown parameters such as `?api=` are ignored, and fragments are
ignored. The scheme is case-insensitive, surrounding whitespace is trimmed, and trailing slashes and
repeated separators are tolerated. Any other scheme, unknown path, admin or debug-only screen
(including the Error Log, whose web URL stays browser-only), picker-mode `Playlists`, or destination
the host's `AppCapabilities` withholds returns null; the host ignores it rather than showing an
error.

## Using it

```kotlin
val url = RouteUrl.encode(ChipboxTarget.Deep(GameDetail(42)))       // "/game/42"
val target = RouteUrl.decode("/game/42", capabilities)              // ChipboxTarget.Deep(GameDetail(42))
val fallback = RouteUrl.decode("/nope", capabilities) ?: ChipboxTarget.Tab(ChipboxTab.HOME)
val link = ChipboxDeepLink.targetFor("chipbox://game/42", capabilities) // ChipboxTarget.Deep(GameDetail(42))
```

`chipboxBrowserNavigation` (`:cbox:common:appui:api`) is the browser's production caller of
`RouteUrl`. The Android `MainActivity` and desktop `Main.kt` are the native hosts' callers of
`ChipboxDeepLink` (the UI-test harness uses it too). The browser bridge translates between these
targets and the shell's `BrowserNavigation` seam (`pushState` / `replaceState` / `popstate`).

**Two mapping layers, deliberately separate.** This module's `ChipboxTab`/`ChipboxTarget` is the
browser-facing vocabulary (pure, Compose-free, Node-testable). The shell's
`ShellTab`/`ShellTarget` in `:cbox:common:appui:api` is the navigation vocabulary it drives
(Voyager tabs). `chipboxBrowserNavigation` converts between them with two small exhaustive `when`s.
Keeping them separate means the URL table can be tested without the Compose/Voyager graph; merging
them would pull Compose into this pure module, so only do it if the layers genuinely need to merge.

## Contents

| File | What it is |
| --- | --- |
| `RouteUrl.kt` | `ChipboxTab`, `ChipboxTarget` (`Tab` / `Deep`), the SAGE `RouteUrlCodec` rule table, and the `RouteUrl.encode` / `RouteUrl.decode` facade. |
| `ChipboxDeepLink.kt` | `ChipboxDeepLink.targetFor(value, capabilities)` — the `chipbox://` scheme and bare-path parser over `RouteUrl`'s codec. |
| `NavigationPolicy.kt` | `AppCapabilities.allowsNavigation(destination)` — the shared shell/decoder policy. |

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (codec) / `commonTest` (Node + JVM tests)
- **Dependencies:** SAGE's `libs.sage.common.route.url` (`:common:route-url` codec),
  `:cbox:common:capabilities:api`, `:cbox:common:models:api`, and the feature `:api` modules whose
  route keys appear in the table (home, library, search, settings, error-log, favorites, playlists,
  playlist-detail, browse-by-*, game/artist-detail, games-for-platform, tracks-for-artist,
  now-playing). Admin/debug `:api` modules stay for the policy tests that assert their keys have no
  URL. `playlist-detail`, `component-library` and `settings` come in as `:route` (key only),
  because their `:api` reaches Coil.
- **Keep Coil off the graph:** `coil-core-js` initialises eagerly and imports Skiko's browser-only
  runtime, so a Node test fails with `Cannot find module './js-reexport-symbols.mjs'`.
- **Do not apply `sage.compose.kmp`:** Compose's JS distribution ships Skiko only for browsers/WASM,
  so a Node test would fail at import. That is why the codec is a standalone module instead of
  living in `cbox/common/appui/api` (whose JS tests are disabled).

## Tests

```sh
./gradlew :cbox:common:webroutes:jsNodeTest :cbox:common:webroutes:jvmTest \
  -Psage.js=true -Dorg.gradle.isolated-projects=false \
  -Dorg.gradle.configureondemand=false --no-parallel
```

Coverage: every encodable destination round-trips; tab roots; enum case-insensitivity; bad,
negative, zero, and overflowing ids; picker-mode Playlists and `PickFolder`/admin/debug refusals;
the `showErrorLog` gate on the web URL; unknown paths/trailing slashes/fragments/absolute URLs;
UTF-8 artist-name percent encoding (spaces, `+`, `%`, CJK, quotes, `/?&=`); and `?api=` being
ignored as a route argument. `ChipboxDeepLinkTest` covers the `chipbox://` scheme, bare paths,
decoded artist names (including percent-encoded and CJK) and ignored unknown queries/fragments, case
and whitespace, other schemes, the admin/debug and picker-mode refusals, the Error Log's native
refusal whatever the capabilities, and a round trip of every linkable destination.
