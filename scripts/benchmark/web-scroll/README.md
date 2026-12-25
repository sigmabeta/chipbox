# Web scroll benchmark

A repeatable, scripted measurement of **scroll smoothness in the web app while an emulator
core renders a track into the in-memory PCM cache**. It drives the real app in headless
Chrome over the DevTools Protocol (CDP) with zero npm dependencies, and records the browser
console alongside the metrics. It is a **measurement, not a CI gate**: use it to compare
changes (such as the emulator worker's render path) on the same machine.

## What it measures

The app draws to a Skia canvas, so there is no DOM to query. The driver:

1. Loads `/library/tracks` and preloads enough pages for a long list (at least 500 rows,
   or more when the chosen track is deeper in the catalog).
2. Runs an **idle window**: scrolls from the top of the list for `--seconds` with nothing
   playing. It is kept for information (it feeds the old per-repeat line); the verdict does not
   use it, because it scrolls different rows with no mini player on screen.
3. **Render window**: starts playback of an **uncached** track by clicking its row (the list
   scrolled to put the row mid-screen), waits for the app's `Cache miss for <title>; starting
   render-ahead.` console line, then scrolls for `--seconds` from that position while the
   emulator renders the track.
4. **Playing window**, the verdict's baseline: once that track's render is complete, with the
   track **still playing from the cache** and nothing rendering, scrolls the **same rows, from
   the same position, with the same pattern and duration** as the render window. The mini
   player is on screen as in the render window, and the track's playback cost is the same in
   both, so the difference between them is the cost of rendering. Before scrolling it records
   the page's main-thread task and script time per second while still and playing (information).
5. **Paused window**, information only: pauses the track with the mini player's play/pause
   button, waits 2 s for the generator to back up, records the paused page's still activity,
   then scrolls the same rows the same way again. It shows what playback itself costs (render
   against paused charges ordinary playback to rendering, so it is not the verdict's
   reference); it never changes the verdict or the exit code.
6. Alternates the order across repeats so drift over a run favours neither render nor playing:
   odd repeats (`render-first`) run render, then playing, then paused on the same page; even
   repeats (`playing-first`) play and cache the track unmeasured (start it, wait for `Cache write
   complete`), run playing then paused, then reload and run the render window. The render window
   always runs on a freshly loaded page (the cache lives in page memory, so only a fresh page
   misses); the playing window always follows a completed render of the track on its page,
   with the same playback still running; the paused window always follows the playing one.
7. Reloads the page between repeats (clearing `localStorage`), so the in-memory PCM cache
   is fresh every repeat.

Injected in-page instrumentation (`Page.addScriptToEvaluateOnNewDocument`; no app code
changes) records per window:

- **`requestAnimationFrame` intervals**: frame count, mean, p50, p95, p99, max, and the
  share of inter-frame intervals over 16.7, 33.3, 50 and 100 ms.
- **Long tasks** (`PerformanceObserver` `longtask`): count, total ms, max ms.
- **Wheel input delay**: a passive capture-phase `wheel` listener on `window` records
  `performance.now() - event.timeStamp` for each scroll event (count, p50, p95, p99, max).
- **Main-thread gaps**: a `MessageChannel` ping-pong heartbeat reposts itself as fast as the
  event loop allows (no timer clamping) and records the gap between consecutive callbacks.
  Per window: gaps over 8.3 / 16.7 / 33.3 / 50 ms, total blocked time over 8.3 ms
  (`sum(gap - 8.3)`), p50/p95/p99/max gap, and a **derived** 120 Hz missed-slot count/share
  (`floor(gap / 8.333 ms)` summed over gaps; this is derived from the heartbeat, not
  observed frames).
- From the console: time from the play input to `Cache miss`, plus the render's wall time,
  frame count and `x realtime` when `Cache write complete …` arrives. The listener keeps
  running after the window ends, up to `--render-timeout`.
- **Load average**: `os.loadavg()` at the start and end of each window. A window is marked
  `NOISY` in the table when its 1-minute load average is above half the core count, and is
  then invalid (render and playing alike); the script does not wait for or interfere with other
  builds.
- **Verdict** (always printed; `--strict` makes it set the exit code), over the repeats whose
  render and playing windows are both valid. Invalid repeats are listed as `not counted` with
  their reasons and do not count toward the 5:
  - every valid render window has **zero** rAF intervals over 33.3 ms and **zero** long tasks;
  - with fewer than **5** valid repeats the verdict is `INCONCLUSIVE` (a non-zero exit under
    `--strict`);
  - otherwise `PASS` only when mean(render gaps over 8.3 ms) <= mean(playing gaps over 8.3 ms)
    + max(1 gap per 5 s of window, 2 x SE), and mean(render blocked ms over 8.3 ms) <=
    mean(playing blocked ms) + max(5 ms per 5 s of window, 2 x SE). SE is the standard error
    of the difference of the two means, unpaired: `sqrt(var(render)/n + var(playing)/n)` with
    sample variances. For a 1 s window the floors are 0.2 gaps and 1 ms.
  The `VERDICT` block prints both means, the SE, the allowance and every repeat's numbers
  (`verdict.mjs`; `node --test scripts/benchmark/web-scroll/verdict.test.mjs`). Below it, the
  same two tests against the paused windows are printed as **information only** (`paused
  comparison`, over the counted repeats whose paused window is usable); they never change the
  verdict, which repeats count, or the exit code.
- **Old per-repeat line** (information only): each render window against the same repeat's
  top-of-list idle window, allowing 1 extra gap per 5 s. It is printed as before, labelled as
  information, and does not affect the exit code.

Actual list displacement (how far the list moved versus the dispatched wheel deltas) is not
reliably observable without app changes: the list is a Compose canvas, not a scrolling DOM
element, and comparing screenshots at known offsets is too coarse. The script records the
dispatched delta (`scroll.deltaSent`) and screenshot hashes proving the list changed, and
marks `scroll.scrollProgressAvailable` / `actualListMovement` as unavailable.

Every window must show that the list visibly scrolled (before/after screenshots differ).
A render window is **`INVALID`** unless the render was in progress for the whole window: if
`Cache write complete` arrives before the window ends, `results.json` records the overlap
fraction, the table shows `INVALID`, and the script exits non-zero.

A playing window is **`INVALID`** unless the track was playing from its completed cache for the
whole window (`playingProblems` in `verdict.mjs`; every input is a logged line or a wall-clock
time, so the check cannot flap):

- the track's `Cache write complete` line arrived at or before the window started (nothing
  renders during it);
- the window ended no later than the track's cache miss plus its cached audio length (playback
  cannot start before the miss, so the track cannot have ended and the app moved on); the
  harness picks the longest track of the family, so this has minutes of headroom;
- no play/pause click, other track click or further `Cache miss` was logged between the track's
  cache miss and the window's end.

A paused window is `not usable (info)` unless the render it follows completed and the app logged
the mini player's play/pause click, plus the rules below; that only drops it from the paused
information.

Any window is also `INVALID` (for a paused window: not usable) when (`windowProblems` in
`verdict.mjs`):

- it is `NOISY`;
- the page could not observe long tasks or run the main-thread heartbeat
  (`longTasks.supported` / `mainThreadGapMs.supported` false);
- a figure the verdict reads (gaps and blocked time over 8.3 ms, rAF intervals over 33.3 ms,
  long tasks) is missing. A missing figure is never read as 0;
- for a paused window only: the paused page's still activity, measured just before the window,
  is missing or more than **15 task ms/s** above the freshly loaded page's. Still activity is
  Chrome's `TaskDuration` over 2 s with the heartbeat stopped (the heartbeat fills every idle
  moment, so with it running a page reads ~890 ms/s whatever it does). A diagnostic run measured
  fresh 2.9, paused 3.3 and playing 46.7 task ms/s; 15 is far above the paused page's noise and
  well below playback. The rule does not apply to the playing window, which is expected to do
  playback work. The fresh page's figure is recorded every repeat, and the playing page's on
  both the playing (`playing.playingActivity`) and paused (`still.playingActivity`) windows, as
  information.

The run is `OVERALL: INVALID` (non-zero exit) when any idle, render or playing window is
invalid; a paused window that is not usable is reported but does not make the run invalid.

A long task counts for every window it overlaps, including one that began just before the
window and ran into it (`longTasksInWindow`, tested by
`node --test scripts/benchmark/web-scroll/instrumentation.test.mjs`). Long tasks the browser has
queued but not yet delivered when a window ends are collected (`takeRecords()`) and counted in
that window.

## Requirements

- **Node 22+** (uses global `fetch` and `WebSocket`; no `package.json`, no installed
  packages).
- **`CHROME_BIN`**: a headless Chrome binary. The script has no hard-coded browser path;
  point it at the headless shell, for example:

  ```sh
  export CHROME_BIN="$HOME/Library/Caches/ms-playwright/chromium_headless_shell-<build>/chrome-headless-shell-mac-arm64/chrome-headless-shell"
  ```

  The script enables SwiftShader software WebGL (`--use-angle=swiftshader
  --enable-unsafe-swiftshader`), because Skiko's Compose canvas needs a WebGL context and
  the headless shell has no GPU.
- A library corpus (`$CHIPBOX_CORPUS` or `--corpus <dir>`). It is required whenever the script
  starts the server (the default build or `--dist`) and is not needed with `--url`; the script
  fails with exit 2 if neither is set. The corpus is read-only.
- For the default build step: the Emscripten SDK at `$EMSDK`/`$HOME/emsdk`. The build runs
  `./gradlew :apps:js:verifyWebBundle :apps:server:installDist -Psage.js=true …` (override the
  Gradle command with `GRADLE_CMD`).

## Running

```sh
# Build the bundle + server distribution, then measure with the defaults:
scripts/benchmark/web-scroll.sh --corpus /path/to/library --label baseline-main

# Reuse an already-built server installDist (no Gradle invocation):
scripts/benchmark/web-scroll.sh --corpus /path/to/library \
  --dist apps/server/build/install/chipbox-server \
  --label baseline-dist --repeat 3 --track-ext miniusf

# Measure an already-running app (no build, no server started; no corpus needed):
scripts/benchmark/web-scroll.sh --url http://127.0.0.1:8080 --label against-dev \
  --seconds 5 --repeat 1

# Heavy core vs light core, 3 repeats:
scripts/benchmark/web-scroll.sh --corpus /path/to/library --label baseline-main --repeat 3 --track-ext miniusf
scripts/benchmark/web-scroll.sh --corpus /path/to/library --label baseline-main-light --repeat 3 --track-ext spc --seconds 1

# Exact track, 4x CPU throttle, strict exit code:
scripts/benchmark/web-scroll.sh --corpus /path/to/library \
  --dist apps/server/build/install/chipbox-server \
  --label survey-miniusf-t4 --track-id 359 --cpu-throttle 4 --seconds 5 --strict
```

Options:

| Option | Default | Meaning |
| --- | --- | --- |
| `--corpus <dir>` | `$CHIPBOX_CORPUS` | Library root for the server the script starts; required when the script starts a server (not with `--url`). |
| `--dist <dir>` | — | Server `installDist` dir; skips the Gradle build and starts that server. Accepts either the distribution dir or its parent. |
| `--url <base url>` | — | Use an already-running app; skips build and server. |
| `--label <name>` | `default` | Run name, also the default output folder name. |
| `--out <dir>` | `ab-runs/web-scroll/<label>` | Output directory. |
| `--track-ext <ext>` | `miniusf` | Emulator family for the rendered track. Picks the longest matching track in the catalog; families such as `gsf` (`minigsf`) and `usf` (`miniusf`) also match by suffix. |
| `--track-id <id>` | — | Exact track id to render; overrides `--track-ext`. |
| `--cpu-throttle <n>` | `1` | CDP `Emulation.setCPUThrottlingRate` rate (`>= 1`) for the page, applied for the whole run including idle and render windows. |
| `--seconds <n>` | `5` | Scroll window length in seconds. |
| `--repeat <n>` | `1` | Repeats (reload + fresh in-memory cache between each). The verdict needs at least 5 valid repeats. |
| `--render-timeout <s>` | `120` | Cap on waiting for `Cache write complete` after the window ends. |
| `--strict` | off | Exit non-zero unless the verdict is `PASS` (`FAIL` and `INCONCLUSIVE` both fail). The verdict is always printed; without `--strict` it is informational only. |
| `--profile` | off | Diagnostic: record a CDP CPU profile of the page's main thread for each window (`repeat-N-<kind>.cpuprofile`, loadable in Chrome DevTools) and print the window's top self-time functions and its heartbeat stalls over 8.3 ms, stretches with no heartbeat sample, with what ran in each (`profile.mjs`). The 200 µs sampler perturbs timings, so a profiled run's verdict is not comparable to an unprofiled one. |
| `--playing-control` | — | Accepted for compatibility and ignored: the playing-from-cache window is now measured in every repeat as the verdict's baseline. |
| `--help` | — | Usage. |

The script always stops the server and Chrome it started on exit (shell trap plus a Chrome
PID-file backstop), including on failure. `ab-runs/` is gitignored; baseline results live
there locally.

## Output

Written under `--out`:

- **`results.json`** — schema version, date, label, Chrome version/user agent, viewport,
  corpus, chosen track (id, title, extension, length, catalog index), git commit/branch,
  options, catalog/preload counts, every repeat's order (`render-first` / `playing-first`) and
  its `idle`, `render`, `playing` (`role: "baseline"`) and `paused` (`role: "information"`)
  windows with all metrics and scroll details (the playing window's cache evidence and still
  activity under `playing`; the paused window's paused, fresh and playing still activity under
  `still`), per-window screenshot hashes, the render timing/overlap details, aggregates, and
  `strict.matched` (the verdict against the playing windows with its means, SE, allowance and
  per-repeat numbers, and the paused comparison under `paused`) next to `strict.oldPerRepeat`.
  Schema version 2; version 1 called the paused window `control` and used it as the baseline.
- **`console.log`** — every captured browser console line (timestamped), including the
  app's `Cache miss` / `Cache write complete` lines and any exceptions.
- **`repeat-<n>-{list-ready,idle-before,idle-after,track-row,render-before,render-after,playing-before,playing-after,paused-before,paused-after}.png`**
  — screenshots proving the list rendered and scrolled.
- **`server.log`** (when the script started a server), **`build.log`** (when it ran Gradle),
  **`chrome.log`**.

The stdout table lists every window (`rN-idle`, `rN-render`, `rN-playing`, `rN-paused`; a
paused window's status is `ok (info)` or `not usable (info)`):

```text
window     frames  mean  p50   p95   p99   max   >16.7  >33.3  >50  >100  LT n  LT ms  LT max  wall s  xRT    overlap  status
r1-idle    300     16.7  16.7  16.7  16.8  16.8  26.3%  0.0%   ...   0     0.0    0.0     n/a     n/a    n/a      ok
r1-render  274     18.5  16.7  33.3  33.4  33.4  34.7%  8.4%   ...   0     0.0    0.0     45.35   6.2    100.0%   ok
```

- `mean`/`p50`/`p95`/`p99`/`max` are `requestAnimationFrame` inter-frame intervals in ms.
- `>16.7` / `>33.3` / `>50` / `>100` are the share of intervals above that many ms. At a
  nominal 60 fps cadence (16.67 ms), `>16.7` includes sub-millisecond timestamp jitter;
  dropped frames show up at `>33.3` and above.
- `LT n` / `LT ms` / `LT max` are long-task count, total duration and longest duration.
- `ID n` / `ID p50` / `ID p95` / `ID p99` / `ID max` are wheel input-delay count and
  percentiles in ms.
- `g>8.3` … `g>50` are counts of main-thread heartbeat gaps over that many ms;
  `blk ms` is total blocked time over 8.3 ms; `gap p50` … `gap max` are gap percentiles in
  ms. `120Hz n` / `120Hz %` are the **derived** missed 120 Hz vsync slots (count and share).
- `load1 s/e` is the 1-minute load average at window start/end; `NOISY` is appended to the
  status (with a note line) when either exceeds half the core count.
- `old chk` is the old per-repeat check, in parentheses because it is information only; its
  detail line prints the tolerance and each check.
- `wall s` / `xRT` are the render's console-reported wall time and realtime factor;
  `overlap` is the fraction of the window during which the render was in progress. The
  process exits 0 when every window is valid and, if `--strict` is passed, the verdict is
  `PASS`.

## Baseline

Measured on a machine with the headless shell above; the baseline lives under
`ab-runs/web-scroll/` (gitignored, local-only). Re-run on the same machine when comparing
commits — absolute numbers include the host's CPU and software WebGL renderer.

## How the app is driven (why it is robust)

- **Navigation** uses the app's path URL deep link `/library/tracks`; no DOM selectors.
- **Scrolling** uses CDP `Input.dispatchMouseEvent` `mouseWheel` events at a steady cadence
  (`scrollTickMs`/`scrollStepPx` in `results.json`), reversing direction before the
  estimated list ends so the list keeps moving for the whole window. The tracked offset
  uses the fixed list geometry (56 px row pitch, first row top at y=132 at the fixed
  1280x800 viewport) and keeps a margin from the loaded-page ends so paging cannot fire
  during a measured window.
- **Playback** clicks the chosen track row at the computed list coordinate (after
  scrolling it to y=400), confirmed by the app's `BrowseAllTracksViewModel action:
  TrackClicked(position=…, trackId=…)` console line and the `Cache miss for <title>` line.
  A wrong-row click or title mismatch reloads and retries the repeat, up to three attempts.
- **Fresh cache** comes from clearing `localStorage` and reloading before each repeat
  (the web PCM cache is in memory; clearing storage also prevents a restored playback
  session from rendering during the idle window).

## Headless caveats

- The headless shell needs the SwiftShader WebGL flags above; without them Skiko cannot get
  a WebGL context and the canvas never mounts.
- With the flags in `cdp.mjs`, headless rAF is not throttled: idle windows run at a steady
  60 fps (mean interval ≈ 16.7 ms). Verify the idle row still shows that cadence before
  trusting a run. The MessageChannel heartbeat does not change the idle cadence: before it
  was added (heavy baseline) idle was 300 frames, mean 16.7 ms, p50 16.7, p95 16.8, p99
  16.8, max 16.8 ms, 0 intervals over 33.3 ms; with it on, idle is 302 frames, mean 16.7,
  p50 16.7, p95 16.7, p99 16.8, max 16.8 ms, 0 over 33.3 ms.
- `Emulation.setCPUThrottlingRate` throttles the page **main thread** (a fixed 200M-iteration
  loop took ~102 ms at rate 1 and ~390 ms at rate 4). Dedicated `Worker` and `AudioWorklet`
  threads were not throttled in the same test (fixed work took the same wall time at rates
  1 and 4). Cache misses render in the emulator worker (`chipbox-worker.js`), a dedicated
  `Worker`, so page-throttled runs slow canvas/main-thread work but not the worker's
  emulation; keep that in mind when comparing throttled runs.
- The forced 60 Hz compositor rAF can hide main-thread work between 8.3 and 16.7 ms that a
  120 Hz display would miss; the heartbeat and derived 120 Hz columns expose that work.
- Skia renders through software WebGL in the headless shell, so frame times are those of
  this headless renderer, not a hardware-accelerated retail browser. Compare runs recorded
  the same way, on the same machine.
