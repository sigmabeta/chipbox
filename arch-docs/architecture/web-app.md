# Web app

The browser app is a client for a self-hosted `chipbox-server`. It is not a
hosted service and it is not a serverless player. The architecture decisions and
their rationale live in [ADR-0003](../../docs/adr/0003-web-app-self-hosted-browser-client.md);
this document is the working map and the v1 acceptance gate.

> **Status:** v1 implementation is complete. What remains is external
> verification — the Docker-host image gates and the three-browser manual matrix
> in the checklist below — plus one deferred feature (artist photos). An
> unchecked checklist item is still unverified, not shipped. Post-v1 follow-ups
> were tracked in the legacy `.scratch/web-app/issues/` files (12–18).

## Topology

```text
browser (apps/js)                         chipbox-server (apps/server)
┌─────────────────────────────┐           ┌──────────────────────────────┐
│ Compose UI + Voyager        │  JSON     │ Ktor/Netty                   │
│ RemoteRepository ───────────┼──────────▶│ library + file + SPA routes  │
│ HttpContentSource ──────────┼──────────▶│ LocalFileContentSource       │
│ WASM emulators + Web Audio  │  bytes    │ scanner + Room + work dir    │
│ localStorage state          │           │ startup scan                 │
└─────────────────────────────┘           └──────────────────────────────┘
```

The browser and the server share the Compose screens, the repository/model
types, the playback chain, and the emulator wrappers. Platform differences live
in `apps/js` (browser services, localStorage), `cbox/web/emulators` (the WASM
emulators, their bindings and loader) and `apps/server` (headless scan, HTTP
routes, static bundle).

## Library lifecycle

- The library root is `CHIPBOX_LIBRARY_DIR`; the work dir is
  `CHIPBOX_WORK_DIR` (default `./.chipbox-server`); the DB is
  `CHIPBOX_DB_PATH` (default `<work dir>/library.sqlite`).
- Library locations must be disjoint. The server configures a single root, but the
  shared scanner also serves desktop/Android, where the user can add several; the
  same folder twice, or one root inside another, is refused before the walk with a
  `failed` scan state (the log names both roots, the health body carries only a
  path-free explanation) and nothing is written or pruned. Two roots that only
  alias each other through a symlink are caught by canonicalizing the locations at
  scan start; bind mounts and case-folded aliases canonicalization cannot resolve
  may still yield duplicate entries (benign, not row corruption).
- The server scans on every start, in the background. It serves immediately;
  endpoints return the current DB contents while the scan runs.
- `GET /api/health` reports the live scan state
  (`unknown|idle|scanning|complete|failed`), elapsed time, found/failed counters,
  and a failed file's basename. `ok` is false only for a failed scan. The body
  never contains the host library path. The browser retries an empty first
  library read while the scan is running under a bounded policy, so a client
  opened during the scan shows the library when it finishes instead of staying
  empty; the wait always ends at the attempt cap.
- Unchanged folders are skipped by folder signature plus scanner/reader
  versions. New and changed files are picked up on restart. Removed tracks are
  reconciled and removed folders are pruned at the end of a successful scan.
- There is no rescan endpoint, file watcher, or periodic scan. Restarting the
  server is the supported way to refresh the library.
- Folder management and scan progress are not part of the web UI. They are
  admin tasks (`CHIPBOX_LIBRARY_DIR`, restart).

## RSN extraction

The scanner already decodes RSN archives once to read per-member SPC tags. In
the server graph, an injected `RsnExtractor` writes those members to:

```text
<CHIPBOX_WORK_DIR>/rsn/<content-hash>/<member>.spc
```

Rules:

- Extraction is injected only on the server (`ServerRsnExtractor`). Desktop,
  Android, and CLI keep the existing archive-path staging and are unaffected;
  the collaborator defaults to null at every other construction site.
- The output directory is content-addressed and deterministic; the same archive
  content maps to the same paths. Member names are sanitized (directory
  components stripped, unsafe characters replaced), and duplicate basenames
  within one archive get a zero-padded member-index prefix. A member whose
  existing bytes match is reused rather than rewritten.
- Rewrites are crash-safe without disturbing playback. A member that needs
  writing goes to `<member>.spc.tmp` in the same hash directory, is flushed and
  closed, and is then moved over the final name (atomically where the platform
  supports it, with a plain replace as the fallback). A client streaming the
  previous file keeps its open handle and its bytes, and a killed process can
  leave only a temporary file, never a short member under a final name. Temp
  names are never returned to the scanner or persisted; stale temporaries are
  removed by the next extraction or prune pass. If the move fails (for example a
  locked target on Windows) the previous member stays usable and the archive
  fails that scan (closing the prune gate); a later scan that re-reads the
  folder retries the write.
- Extraction happens at scan time, after the RSN m3u overlay and filename-title
  fallback, and before persistence. This ordering is load-bearing: the overlay
  matches on the original archive basename + 1-based member index. An extracted
  member then becomes an ordinary track: `path` is the extracted `.spc` path,
  `extension` is `spc`, and `trackNumber` is `0`.
- One archive owns a content hash, recorded in a `.source` marker file in the
  hash directory. A second archive with byte-identical bytes is refused
  (`DuplicateRsnContentException`): its tracks are dropped, it counts as one
  `tracksFailed`, and the log names both archive paths. The scan still completes
  and the rest of the library is indexed. Extracted tracks are identified by
  `(path, trackNumber)` under a unique index, so admitting the duplicate would
  fail the whole scan instead. Removing one copy is admin maintenance; while
  both exist the error repeats. If the owning archive is renamed/removed, the
  marker's path no longer exists and the survivor takes the hash over. If the
  surviving archive was the refused side, or the owning folder was renamed, the
  newly inserted game adopts the existing extracted track rows (keeping their
  ids, so favorites/queue references survive) before `pruneGames` removes the
  old game. This adoption is generic to `DatabaseRepository.insertNewGame`, so
  any content-addressed path can move between games without colliding.
- Orphaned extraction directories are removed only after a scan completes with
  `tracksFailed == 0`, and only after removed folders are pruned. A directory is
  kept when any surviving track path is under it (this includes unchanged
  folders the scan skipped). A failed or partial scan never deletes usable
  output; individual delete failures are tolerated and retried next time.
- The extracted absolute path stays server-internal: `PublicUrls` rewrites
  `Track.path` to `/api/files/{id}` before the model reaches the browser.
  Serving needs no new endpoint — `LocalFileContentSource` reads the extracted
  path through the same `/api/files/{id}` route.
- Track IDs re-key once on the first extraction. `CHIPBOX_WORK_DIR` is treated
  as installation-stable: moving it or deleting its contents invalidates
  browser-local track references (the DB's folder signature does not notice),
  and client hydration drops unknown IDs instead of failing.
- Scanner version 2 forces existing RSN rows to be re-read once on upgrade.
  Rows persisted after extraction are `spc` tracks, so future RSN fixes need
  another scanner bump (or a dedicated stored extraction version).

## Browser state

All durable browser state is in `localStorage`; the server stores none of it.

| State | Storage | Notes |
| --- | --- | --- |
| Settings / debug settings | SAGE's `LocalStorageStorage` | cross-tab via `storage` events |
| Favorites | `chipbox.favorites` | versioned JSON; ids + timestamps, newest first |
| Playlists | `chipbox.playlists` | versioned JSON; persisted next-id, ordered track ids |
| Play history | `chipbox.playback_history` | versioned JSON; newest 500 plays; legacy raw array read as v0 |
| Playback session | `playback.session.snapshot` | versioned JSON; queue, current track, position, shuffle, repeat; legacy raw snapshot read as v0 |
| Search history | `chipbox.search_history` | versioned JSON; newest 10 queries, de-duped; never sent to the server |
| Loop searches | `chipbox.loop_searches` | versioned JSON; newest 4,000 results: track id, number, title hash, file stamp, detector version, length found |

Every versioned store is one JSON object: `{ "schemaVersion": 1, "payload": … }`.
Favorites payloads hold `tracks` / `games` / `artists` lists of
`{id, favoritedAtMs}`; playlists hold `{nextId, playlists:[{id, name,
createdAtMs, trackIds}]}`. Missing data falls back to empty silently; corrupt,
older, or newer-schema data and quota/read failures fall back safely and surface
a non-fatal message (web shows it as a snackbar; the failure is also logged).

The implementation lives in `:cbox:common:browserstate` — a pure `commonMain`
codec plus `Storage`-backed stores, with Node tests under `jsNodeTest`. Reads
derive from `Storage.savedStringFlow`, so write-through goes through
`LocalStorageStorage` and other tabs receive `storage` events. Writes are
last-writer-wins across tabs; there is no merge. Within one tab, each store
serializes its read-modify-write with a `Mutex`, so concurrent screens cannot
lose an update, and a corrupt blob is rewritten by the next clear. Cancellation
propagates instead of surfacing as a read failure. Unknown track ids are dropped
by the UI at hydration time rather than stored as errors.

**Play history.** The log records only qualifying plays (10 seconds listened, or
played to the end) and is capped at 500 entries. Recording and loading both trim
the oldest entries by timestamp, so an oversized or out-of-order blob from an
older build is repaired on the next read/write. The pre-versioning web app stored
a bare JSON array at the same key; that array is read as schema version 0 and
rewritten inside the envelope on the next play. The Home recently-/most-played
rows are folds over this log (distinct tracks newest-first; counts above one,
ordered by count then recency), so they survive a reload unchanged.

**Loop searches.** A track whose length was made up is searched for its loop on
first play, as on Android and desktop (`arch-docs/architecture/playback-system.md`).
The server has no endpoint that takes the answer, so it stays in this browser and
another browser searches again. The player saves it to `StorageLoopSearchStore`, for
the track as it was opened. `LoopSearchedRepository` around `RemoteRepository`
applies the results to every read that returns tracks, and open lists follow a new
one without a request. A read of ids by minimum length leaves out those with a shorter
saved one. An entry counts only while the server's track has the same id,
track number, title and file stamp; a track without a stamp is searched on every play.

**Playback session.** On launch the web host starts the shared
`RealPlaybackSessionPersister` over the versioned store: queue, current track,
position, shuffle, and repeat come back **paused** at the saved offset. Before
`SessionRequest.Restore`, the snapshot's track ids are resolved through
`Repository.getTracksByIds`; unknown ids are dropped, the current track is
remapped to the nearest surviving queue position, and the snapshot is cleared if
nothing survives. A failed lookup leaves the snapshot untouched (a transient
server error must not erase a resumable session). Saving happens
whenever the session is `PAUSED` somewhere it wasn't last saved, and `snapshotNow()` also runs on `pagehide`,
`beforeunload`, and `visibilitychange=hidden`, so reopening a tab after playing
without pausing keeps the position. Every browser flush is the non-teardown form
(the page stays alive), so a later real stop still clears; `pageshow` explicitly
cancels any teardown guard (`resumeAfterTeardown()`) when the page is restored
from the back-forward cache. A real stop clears the snapshot, and a late flush
cannot resurrect it.

**Multi-tab.** History (and favorites/playlists) are cross-tab-live because their
reads derive from `savedStringFlow`. The playback session is not merged: writes
are last-writer-wins, and restore is launch-only. A second tab does not adopt a
session started after it loaded; whichever tab pauses or hides last owns the
saved snapshot, and reloading a tab restores that snapshot.

## Playback

- `RemoteRepository` returns library data; `HttpContentSource` fetches track
  bytes from `/api/files/{id}`.
- `WebAudioSpeaker` resamples to the `AudioContext` rate and feeds the
  `AudioWorklet` FIFO. The `AudioContext` must be created/resumed from the
  user's play gesture, not from the first audio buffer: `RealDirector.request`
  calls `Speaker.prepareForPlayback()` synchronously for Start/Play/PlayPosition,
  before any coroutine work, and the web sink creates + resumes the context
  there (required by Safari).
- Worklet initialization is the shared pure `AudioInitState` reducer
  (`Idle → Preparing → Ready`/`Failed`, 4 s per attempt, at most one retry).
  `BaseSpeaker.awaitSinkReady()` gates the consume loop before it dequeues a
  buffer: frames produced while the module loads are held by producer
  backpressure (not dropped). The loop reports the wait as `SpeakerEvent.Starting`,
  so that the director doesn't take the held-up generator for a stalled track and
  skip it. A terminal init failure exits the loop after
  emitting `SpeakerEvent.Error`. `teardown()` flushes the FIFO but keeps the
  node and context alive, so a play after end-of-setlist/stop is not mute; a
  failed init is reset on stop so the next gesture can rebuild it. A pause abandons
  an attempt that is still running, so it can't resume the context or report an error
  meanwhile, and the next play starts another. `pagehide` closes the
  context; the play after the page is restored makes a new one, and abandons an attempt
  still running for the old one.
- A worklet/node/context failure and a stalled or suspended context are visible:
  the speaker emits `SpeakerEvent.Error`; the director moves to `ERROR` (also
  for a failed last track, instead of looking like a normal stop); and the app
  shell shows `Director.errorEvents()` in its snackbar while NowPlaying
  keeps its error log. Tapping play in `ERROR` recovers: the director restarts
  the current track, from what was heard of it when it was a suspended context that
  stopped it, else from the top, so the mini-player and Now Playing transport
  are not dead ends (the message clears immediately; the warning icon clears
  when the restarted track reaches `BUFFERING`).
- The worklet queue holds about 1 s, so at the end of the setlist the consume loop
  waits until `consumed` has caught up with what was posted (`hasAudioToPlay`)
  before it reports `Buffering`, on which the director stops the sink and flushes it.
  If the context stops running meanwhile, the loop waits up to 3 s for it to
  resume, then plays out the rest, or reports it as blocked like anywhere else.
- A context can also be `"interrupted"`: the system took the audio away, as a phone call
  does in Safari. `resume()` may be rejected until that is over, and the context then goes
  on by itself. The speaker waits for it by its `state`, up to 3 s, and reports a longer
  one as blocked, so play goes on from what was heard. A context found closed (the page
  was in the back/forward cache) is an error at once, and play makes a new one.
- `suspend()` and `resume()` take effect in the order they are called, but `state` changes
  only later. A play right after a pause still reads `"running"`, so the speaker calls
  `resume()` whatever the state is.
- The 3 s capacity wait (`OUTPUT_WAIT_TIMEOUT_MS`, 2 s below the director's stall
  guard, which would blame the track and skip it) stays a **terminal**
  speaker error; there is deliberately no in-place retry. By the time it fires
  the queue is full and `consumed` has stopped advancing for 3 s, so the sink
  has already had the whole window to make progress — repeating the same wait
  would only keep the consume loop (and the track) hostage while the UI looks
  alive, and a browser-suspended context cannot be resumed without a gesture,
  which is the most common cause. Recovery is the user's play gesture instead:
  `ERROR` → Play re-issues the track, re-enters `awaitSinkCapacity` with a fresh
  budget, and the context is resumed synchronously from that click
  (`prepareForPlayback`). Worklet *initialization* keeps its own bounded retry
  (`AudioInitState`); the capacity wait is a playback-progress guard, not an
  init step.
- **Secure context only:** browsers expose `AudioWorklet` only on secure origins
  (`https://`, `localhost`, `127.0.0.1`). On a plain-HTTP LAN origin,
  `AudioContext.audioWorklet` is `undefined`, so no sink can initialize even
  though browsing and render-ahead caching work. `InsecureOriginNotifRecorder`
  checks `window.isSecureContext` at startup and posts a one-time `ERROR`
  notification on Home; LAN deployments must terminate TLS or use an SSH tunnel
  to localhost (see `docs/build.md`).
- The page's file system is in memory; a reload re-renders tracks. There is no
  persistent PCM cache on web. `PathRoutingFileSystem` sends the PCM cache
  directory to a `MemoryFileSystem` (64 KiB blocks, so a growing cache file is
  never copied) and everything else to the page's okio `FakeFileSystem`.
  Track-file staging happens in the emulator worker, which writes the files
  (transferred from the page) into its own in-memory `FakeFileSystem`; the page
  never stages a track file. Samples convert to and from the file's bytes
  through typed-array views (`PcmBytes`), not a per-sample loop.
- The Web Media Session exposes play/pause/next/previous/seek and metadata.
  Handler registration, metadata writes, and position writes are wrapped in
  `runCatching`: an unsupported action (Safari `NotSupportedError`) must not
  abort app startup or kill the playback collector.
- Emulation runs in a dedicated Web Worker, not on the page's main thread. On a
  cache miss, `WorkerRenderLauncher` (`cbox/web/emulators`) loads the core in the emulator
  worker, `chipbox-worker.js` (`apps/js-worker`), and opens a **worker render**:
  the worker stages the track's files (transferred from the page), runs the same
  `Wasm*Emulator` classes, puts each 4096-frame buffer through the shared
  `RenderCommitGate` (silence end + loudness, as the in-process writer does) and
  posts committed PCM back in transferred 65536-frame chunks. The page only
  appends chunks to the cache file. A credit window of 2 unacknowledged chunks
  bounds the worker's lead and memory. A loop search also runs in the worker, on
  the committed PCM; the page gets its answer as one message. Cache hits render nothing in the worker.
  The page never loads a core module itself: even emulator selection, which
  needs vgmstream's extension list (readable only from its native library), asks
  the worker (`list-extensions`) instead of loading vgmstream on the main thread,
  so the first track with a vgmstream-only extension starts the worker even when
  it is a cache hit.
- The app's own bundle cannot start in a worker (Skiko writes to `window` as it
  loads), so the worker has a bundle with no Compose, Skiko, Coil, Ktor or Metro.
  The shared loader runs in both scopes: a `<script>` on the page,
  `importScripts` plus a `locateFile` pointing at `/wasm/` in the worker.
- There is no main-thread fallback: a worker that cannot start or dies fails the
  playback with an error (`Writer crash: …`), and the next play restarts it.
  The page checks each render's chunks arrive in order (`seq`); a gap, or a
  message that names a render but does not decode, fails that render and aborts
  its cache file rather than keep a file with audio missing. While a render is
  open the page pings a quiet worker every second and replaces one that leaves a
  ping unanswered for 4 s; a request (core load, track load) is bounded by its
  own timeout instead, which also replaces the worker.
  `scripts/ci/web-worker-smoke.mjs` is a headless-Chrome check: CI's
  `scripts/ci/web-image-smoke.sh` full mode runs it with `--tone` against the
  built distribution to play the track through the app and assert the worker
  rendered it and the worklet's output carries each channel's tone, and then with
  `--contexts` to play through an interrupted, just-suspended and closed `AudioContext`
  (a stub over Chrome's own: headless Chrome gets into none of these by itself). CI's web job
  passes `--require-browser`, so a missing Node 22 (global WebSocket) or Chrome
  fails the smoke; local and release runs skip it only then, with a GitHub `::warning::` on
  Actions. It can also be run by hand with `--file`.
- Resampling, the speaker's sink writes and `playbackState` updates still run on
  the main thread.

## Navigation and UI surface

- Voyager routes are mirrored to path-based URLs with `pushState`; the server's
  SPA fallback serves `index.html` for app routes. Back/Forward/refresh/deep
  links work.
- The mapping is pure and lives in `:cbox:common:webroutes` (`RouteUrl.encode` /
  `RouteUrl.decode`, `ChipboxTarget.Tab` vs `.Deep`). It has no Compose/Voyager
  imports, so it is Node-tested. Its URL table is documented in that module's
  README. Only web-visible routes exist: admin destinations (Manage Library,
  Folder Picker, Rescan Status) and debug-only destinations (Playback Status,
  Crash Log, Component Library) do not encode, and their paths decode as unknown.
  Picker-mode `Playlists` is never encoded; it maps to `/library/playlists`.
  `/settings/errors` is the Error Log and is gated by `showErrorLog`.
- `chipboxBrowserNavigation` (`:cbox:common:appui:api`, SAGE's `BrowserHistoryBridge` over
  `WindowHistory` in `apps/js`) owns the `window.history` side. Every
  in-app deep push and tab switch pushes an entry; an in-app pop that the browser
  did not drive (no app entry behind the current one — a fresh deep link or
  refresh) replaces the current entry. `popstate` decodes the new URL and either
  selects the tab or pops/pushes the active tab's Navigator. Initial load applies
  the URL once the navigators exist and canonicalises it with `replaceState`
  (unknown path → `/`).
- Browser Back/Forward are the source of truth for history. Escape, the up arrow,
  and device back run through the same back handler: when the entry has an app
  entry behind it, the host calls `history.back()` and `popstate` applies the pop;
  at the first app entry the shell pops natively and replaces the URL.
- Refresh/deep links reconstruct detail screens from their typed arguments
  (assisted VMs refetch by id), so the copied URL lands on the same screen.
  Now Playing depends on the restored playback session (ticket 07).
- The SPA fallback never answers an API request. Any unmatched `/api/...` path
  returns HTTP 404 with the standard `{"error": …}` JSON body (every method), so
  the client can show the server's message instead of failing to decode
  `index.html`. The rule matches the `/api` path segment exactly, not a string
  prefix: bare `/api` (no trailing segment) is the same JSON 404, while `/apiary`
  is an app-shaped route and still gets the SPA shell. Paged list endpoints
  (`games`, `artists`, `tracks`) clamp
  `limit` into `1..500`, default `offset` to 0, and order by their display key
  plus `id`, so pages partition the catalog under ties.
- The fallback serves `index.html` only for app-shaped routes. A missing asset
  (anything under `/wasm/` or with a filename extension) is a real 404, so the
  injected WASM `<script>` fires its `error` listener instead of parsing HTML as
  JavaScript. Unknown `/api/*` paths are the API routes' JSON 404 and must stay
  ahead of this fallback.
- The bundled `index.html` declares `<base href="/">`; without it a refresh on
  `/game/42` resolves `chipbox.js` as `/game/chipbox.js` and loads a blank page.
  Existing static assets are served as themselves, not through the SPA default.
- The web UI hides Manage Library, Folder Picker, Rescan Status, and Clear
  Library. Settings and Home do not emit `PickFolder` on web.
- Host policy is an explicit DI value, not `expect`/`actual`: every app graph
  binds `AppCapabilities(canManageLibrary, showDebugSection, showErrorLog)`
  (defaults `true`). The web graph binds the first two false and keeps
  `showErrorLog` true. Screens seed those flags into their list state, and the
  shell's event sinks refuse blocked destinations as a final guard (a stale row,
  synthetic event, or deep link cannot open the blank picker; a stray
  `PickFolder` shows a "managed on the server" snackbar). The persisted five-tap
  debug toggle cannot reveal the debug section when `showDebugSection` is false.
- The Error Log stays reachable on web as a **Diagnostics** row in Settings
  (outside the debug section) because it is browser/session-local. Playback
  Status, Crash Log, and Component Library are debug-only and therefore hidden.
- `AppInfo` uses the real build version (generated from git at build time) and
  reports `isDebug = false`; the browser title and splash are fixed, with no debug
  variant.

## Build and release

- `apps/js` is gated behind `-Psage.js=true`. Every web invocation also needs
  `-Dorg.gradle.isolated-projects=false -Dorg.gradle.configureondemand=false
  --no-parallel` (Isolated Projects cannot be combined with the Kotlin/JS npm
  model, and `--no-configuration-cache` is impossible with Isolated Projects
  off). The configuration cache stays enabled.
- Toolchain is pinned in `docker/`: Node `22.23.5` (`node-version`), Yarn
  `1.22.22` (`yarn-version`), emsdk `4.0.7` (`emsdk-version`); CI and the image
  read the same files. A system Node/Yarn is mandatory (Kotlin's downloads are
  disabled). `gradle/wrapper` is the Gradle version. Base images are pinned by
  **manifest-list digest** in the `Dockerfile` (`image:tag@sha256:…`, one index
  digest covering `linux/amd64` + `linux/arm64`), so reproducibility means
  digest-pinned bases + the pinned toolchain + caches, not bit-identical images.
  The recorded index/per-platform digests and the bump procedure live in
  `docs/build.md` ("Pinned base images"); `scripts/ci/verify-docker-release.sh`
  rejects a tag-only `FROM`.
- The distributions carry the emulator worker bundle, `chipbox-worker.js`, next to
  `chipbox.js`: `apps/js` resolves it as a variant of `apps/js-worker` (production
  or development to match) and adds it at the distribution `Sync` and to the dev
  server, because `sage.server.web` serves one browser app's distribution.
  `verifyWebBundle`, `scripts/ci/verify-web-bundle.sh` and
  `scripts/ci/web-image-smoke.sh` require it.
- The bundle build includes all nine WASM emulator outputs; they are not
  committed. `jsProcessResources` depends on `copyEmulatorWasm`, so every bundle
  path (production bundle, dev server, `installDist`) ships them. `checkEmsdk`
  fails at execution when `$EMSDK`/`-Psage.js.emsdk` is missing or not activated,
  instead of silently producing an emulator-less bundle. The list lives in
  `apps/js/wasm-emulators.txt`.
- Build and verify locally:
  ```sh
  export EMSDK="$HOME/emsdk"   # or -Psage.js.emsdk=/path
  ./gradlew :apps:js:verifyWebBundle :apps:server:installDist \
    -Psage.js=true -Dorg.gradle.isolated-projects=false \
    -Dorg.gradle.configureondemand=false --no-parallel
  scripts/ci/verify-web-bundle.sh   # standalone: 9 pairs + index.html + chipbox.js
  ```
- `apps/server` bundles the production JS for `installDist`/`distZip`/`distTar`
  (requires `-Psage.js=true`). It ships no native library: scanning parses
  file headers in pure Kotlin, and the server does not play audio.
- The Docker image (`/Dockerfile`, `/.dockerignore`) is multi-stage, with two
  targets on a shared base (SAGE's build-once convention):
  - `build` (BUILDPLATFORM, release path only): JDK 25, Node 22 + Yarn, pinned
    emsdk, CMake → WASM, bundle, bundle assertion, and the server distribution
    (`-Pchipbox.skipNative -Psage.android.skipNative=true`, which skip chipbox's
    `:native` modules and SAGE's native Android modules, so no Android SDK is
    needed; `scripts/ci/verify-no-android-sdk.sh` dry-runs the Dockerfile's
    Gradle command against a copy of the tracked files with no SDK variables or
    `local.properties` to catch a regression).
  - `runtime-base` (TARGETPLATFORM): JRE 25 on Ubuntu/glibc, non-root uid 10001,
    `/music` (read-only library) and `/data` (DB + work dir, persistent), `curl`
    healthcheck. No distribution.
  - `smoke`: `runtime-base` + the `dist` build context (an `installDist` built
    outside Docker). CI only; never starts `build`.
  - `runtime` (last, the default target): `runtime-base` + the `build` stage's
    distribution.
  `scripts/ci/web-image-smoke.sh` asserts that the packaged server jar carries
  `index.html` and all nine WASM loader/WASM pairs (the list is
  `apps/js/wasm-emulators.txt`); CI runs it on the smoke image and the release job
  on the amd64 and arm64 images.
  ```sh
  git submodule update --init --recursive   # sage is a build input
  docker build -t chipbox-server:dev .
  docker run --rm -p 127.0.0.1:8080:8080 \
    -v /path/to/music:/music:ro -v chipbox-data:/data chipbox-server:dev
  ```
  A bind-mounted `/data` must be writable by uid 10001. Browser playback needs a
  secure context: bind/publish the port on loopback and use an SSH tunnel, or
  put a TLS reverse proxy in front of the container for LAN access. Builds for
  `linux/amd64` on every PR and both architectures on release; images are **not
  pushed** to a registry yet. A two-arch build needs QEMU/binfmt on an amd64
  host and an OCI archive output (`--load` is single-platform):
  ```sh
  docker run --privileged --rm tonistiigi/binfmt --install arm64
  mkdir -p build
  docker buildx build --platform linux/amd64,linux/arm64 \
    --output type=oci,dest=build/chipbox-server-multiarch.tar \
    --cache-from type=local,src=.docker-cache \
    --cache-to type=local,dest=.docker-cache,mode=max .
  scripts/ci/verify-oci-index.py build/chipbox-server-multiarch.tar linux/amd64 linux/arm64
  ```
  For the v1 deployment artifact, two explicit tags built separately
  (`chipbox-server:amd64`, `chipbox-server:arm64`) are equivalent; an arm64 host
  builds its image natively, avoiding QEMU. The OCI index remains the CI form.

  The release job mirrors this with `type=gha` caching, verifies the OCI archive
  on the runner (no registry, no credentials, no uploaded artifact), smokes the
  loaded amd64 image, and inspects the cross-loaded arm64 image's contents
  without QEMU. `publish` needs `web-image`, so a failed image blocks a release.
  `.dockerignore` excludes `.git`, so in the `build` stage `generateWebBuildInfo`
  takes deterministic `CHIPBOX_BUILD_*` build args (resolved from the checkout by
  the release job) before falling
  back to git locally; the image therefore reports the real version, commit,
  branch, and build time.
  `scripts/ci/verify-docker-release.sh` statically pins the platform stages,
  both-arch release wiring, no-push/no-artifact rule, build-identity args,
  digest-pinned base images, and native-lib architecture check.
- CI: the `js-lint` job lints the JS-only modules (`:apps:js`, `:apps:js-worker`,
  `:cbox:web:emulators`) with `-Psage.js=true`, which `static-analysis` never enables, and
  uploads its reports. The `web` job (after `static-analysis`) calls SAGE's reusable `web.yml`.
  It sets up JDK 25, Node + Yarn from `docker/`, a cached pinned emsdk
  (`~/emsdk`, installed by `scripts/ci/install-emsdk.sh`), and the Gradle cache;
  one Gradle run builds WASM + the bundle + the server distribution; on pushes to
  `main` and `workflow_dispatch` it also runs `jsNodeTest`. The server tests are
  plain JVM and run in the `unit-test` job and `scripts/ci/verify.sh`'s
  `unit-test` task. Pull requests run `jsNodeTest` only for the two modules
  with JS-only tests (`:cbox:web:emulators` and `:cbox:common:player:cache:real`): every other one re-runs `commonTest` that the unit-test job's `jvmTest`
  already covers, and linking the 32 JS test executables takes about two
  thirds of a cold web build; the main-push run right after merge keeps the
  Kotlin/JS-platform coverage. Both daemons stay at the 4 GB cap from
  `gradle.properties` in CI too; instead the job's extra Gradle args cap
  concurrent JS test-executable links at two through SAGE's link service
  (`-Psage.js.testLinkParallelism=2`; two links hold ~1.5-2 GB of live heap,
  about half the ~3-3.5 GB peak with four) and turn off Kotlin/JS IR incremental linking
  (`-Pkotlin.incremental.js.ir=false`; a fresh runner never reuses
  per-executable caches). Locally `gradle.properties` stays at 4 GB with
  incremental linking on. Then `scripts/ci/verify-web-bundle.sh` (which also rejects a
  `chipbox-worker.js` containing Skiko, keeping Compose/Skiko out of the worker bundle),
  `scripts/abrender/web-instances.mjs` (two emulators of each core in one WASM module must not disturb
  each other, checked on the bundle's modules under Node),
  an upload of the distribution, the Dockerfile's `smoke` target built from that
  distribution for amd64 **without pushing**, and `scripts/ci/web-image-smoke.sh`
  (`/api/health`, `/`, `/chipbox.js`, all nine `/wasm` loader/WASM pairs, the jar
  contents, and the headless-Chrome worker/audio smoke, which `--require-browser`
  turns into a failure if Node 22 or Chrome is missing). `static-analysis` also runs
  `scripts/ci/verify-docker-release.sh` (platform stages, release wiring, no push,
  native-lib arch, pinned toolchain, digest-pinned base images) and
  `scripts/ci/verify-no-android-sdk.sh` (the Dockerfile's Gradle command configures
  without an Android SDK). Locally,
  `scripts/ci/verify.sh --web` mirrors the main-push job (including
  `jsNodeTest`) and `--web-image` adds the image build + smoke; both are opt-in
  and SKIP (not fail) when the toolchain/daemon is missing.

## Testing

- Shared pure logic (localStorage JSON codec/envelopes, URL ↔ route mapping) is
  Node-testable and runs in `jsNodeTest`. Modules that apply `sage.compose.kmp`
  disable their Node tests centrally in `settings.gradle.kts`: Compose's JS
  distribution ships Skiko only for browsers/WASM, so a Node import fails before
  a test can run. Pure modules (models, feature route keys, browser state, the
  `:cbox:common:webroutes` codec) keep their `jsNodeTest`. Coil on such a module's
  graph breaks it the same way (its eager initialiser imports Skiko), which is why
  some features split their key into a `:route` module.
- The `/api/health` contract (`HealthStatus`, `ScanRetryPolicy`,
  `readListAwaitingScan`) lives in `cbox/common/models/api` with `commonTest`
  coverage, so the browser's retry behaviour is tested without a browser or a
  running server. Partial list data is emitted immediately and re-read once the
  scan ends; an initial `unknown` also retries.
- Ktor server tests cover scan + RSN extraction, file serving, paging,
  unknown-route handling (JSON `/api` 404s, deep app paths serving the SPA shell,
  and the static-asset 404 policy: a missing `/wasm/*` is never SPA HTML while
  app routes still fall back), and the shipped `index.html`'s `<base href="/">`.
  `apps/server`'s JVM tests cover the
  `ScannerState` → `HealthStatus` mapping (including the no-path-leak rule) and
  the loopback-bind predicate. Overlapping-library-root scenarios (nested,
  duplicate, disjoint, single) run end-to-end through the real okio source and a
  write-counting repository in `OverlappingRootsTest`.
- No Playwright or other browser automation suite. UI acceptance is still verified manually;
  the headless-Chrome `web-worker-smoke.mjs` checks worker renders, the AudioWorklet's stereo
  output and playback over a stubbed `AudioContext` that is interrupted, suspended or closed (required in CI's web job by `--require-browser`; local/release runs skip it, with a
  warning on Actions, only when Node 22 or Chrome is missing), and `scripts/benchmark/web-scroll.sh` is a
  headless-Chrome scroll measurement that
  compares an emulator render window against a matched playing-from-cache baseline window over
  the same rows (paused and idle windows are information only) — a measurement tool, not a gate.
- `scripts/ci/verify.sh --web` mirrors the main-push CI web job (including
  `jsNodeTest` and the emulator instance check) and SKIPs cleanly when emsdk/node/yarn are unavailable; it is
  opt-in because the Kotlin/JS test compile is slow and only reliable in CI.
  `--web-image` adds the `smoke`-target image build from that distribution + the
  smoke. A default `scripts/ci/verify.sh` run does neither — CI's `web` job is
  the gate for web changes.
- `scripts/ci/verify.sh` and the `web` job must pass before a push.

## v1 acceptance checklist

Run through this on a clean Docker build and in current desktop Chrome, Firefox,
and Safari. A failure blocks "usable".

**Install and scan**

- [ ] Image builds and starts with `-v /path/to/music:/music:ro` and a persistent
      `/data` volume.
- [ ] On first start the scan populates the library; `/api/health` reports the
      scan state.
- [ ] Adding files and restarting picks them up; removing files and restarting
      removes them.
- [ ] A server restart does not re-scan unchanged folders unnecessarily.

**Browse and search**

- [ ] Home, games, artists, platforms, all tracks, and search return results.
- [ ] Game/artist paging returns distinct pages, with no duplicates or skipped
      entries.
- [ ] Game covers load. Artist photos are **deferred to a later version**: no
      photo source exists on any platform (`Artist.photoUrl` is always null), so
      v1 is expected to pass this line on covers alone. The existing
      `/api/artists/{id}/photo` route serves a photo once a source exists.
- [ ] Unknown `/api/*` paths return a JSON 404, not the SPA HTML.

**Playback**

- [ ] One track from each emulator family plays: gme, vgm, psf, ssf, usf, ncsf,
      2sf, gba, vgmstream.
- [ ] RSN members extracted at scan time play without a browser unrar step.
- [ ] Play/pause, seek, next/previous, shuffle, and repeat work.
- [ ] The queue advances correctly across formats.
- [ ] Media Session metadata and controls work where the browser exposes them.
- [ ] No console errors; a missing WASM module fails visibly.

**Persistence**

- [ ] Reload preserves favorites, playlists, play history, queue, position,
      shuffle/repeat, theme, and volume/resampler settings.
- [ ] Two tabs see each other's favorites/playlists/history changes.
- [ ] Clearing site data resets state without breaking the app.
- [ ] A missing/unknown track ID is dropped from favorites/history silently.
- [ ] A localStorage quota failure shows a non-fatal message.

**Navigation**

- [ ] In-app Back, browser Back/Forward, refresh, and a copied deep link all
      land on the same screen.
- [ ] Escape goes back.
- [ ] Unknown app paths fall back to the root screen.

**Web-only surface**

- [ ] Manage Library, Folder Picker, Rescan Status, and Clear Library are not
      reachable.
- [ ] App info shows the real version and is not marked debug.
- [ ] Browsing works without any auth environment configured on a trusted LAN.
- [ ] Playback works on a secure origin (HTTPS or localhost); a plain-HTTP LAN
      page shows the "Audio playback needs a secure connection" notification
      instead of stalling.

## Out of scope for v1

- Authentication and authorization (a **hard gate before distribution**).
- Multi-user hosting, uploads, per-user libraries.
- Server-side rendering/transcoding.
- File watcher or periodic rescans.
- PWA, service worker, offline playback.
- Mobile browser gating.
- Playwright or other browser automation for UI acceptance (the headless-Chrome smoke covers
  worker renders and audio output; the scroll measurement script is not a gate).
