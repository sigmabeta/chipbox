# Web scroll benchmark

A repeatable, scripted measurement of **scroll smoothness in the web app while an emulator
core renders a track into the in-memory PCM cache**. It drives the real app in headless
Chrome over the DevTools Protocol (CDP) with zero npm dependencies, and records the browser
console alongside the metrics. It is a **measurement, not a CI gate**: use it to compare
changes (for example moving emulation into a Web Worker) on the same machine.

## What it measures

The app draws to a Skia canvas, so there is no DOM to query. The driver:

1. Loads `/library/tracks` and preloads enough pages for a long list (at least 500 rows,
   or more when the chosen track is deeper in the catalog).
2. Runs an **idle window**: scrolls the list for `--seconds` with nothing rendering.
3. Starts playback of an **uncached** track by clicking its row, waits for the app's
   `Cache miss for <title>; starting render-ahead.` console line, then scrolls for
   `--seconds` while the emulator renders that track.
4. Reloads the page between repeats (clearing `localStorage`), so the in-memory PCM cache
   is fresh every repeat.

Injected in-page instrumentation (`Page.addScriptToEvaluateOnNewDocument`; no app code
changes) records per window:

- **`requestAnimationFrame` intervals**: frame count, mean, p50, p95, p99, max, and the
  share of inter-frame intervals over 16.7, 33.3, 50 and 100 ms.
- **Long tasks** (`PerformanceObserver` `longtask`): count, total ms, max ms.
- From the console: time from the play input to `Cache miss`, plus the render's wall time,
  frame count and `x realtime` when `Cache write complete …` arrives. The listener keeps
  running after the window ends, up to `--render-timeout`.

Every window must show that the list visibly scrolled (before/after screenshots differ).
A render window is **`INVALID`** unless the render was in progress for the whole window: if
`Cache write complete` arrives before the window ends, `results.json` records the overlap
fraction, the table shows `INVALID`, and the script exits non-zero.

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
- A library corpus (default `$CHIPBOX_CORPUS` or `~/projects/chipbox-tools/corpus`; pass
  `--corpus <dir>`). The corpus is read-only.
- For the default build step: the Emscripten SDK at `$EMSDK`/`$HOME/emsdk` and
  `gradle-lane` (the build runs `gradle-lane chipbox ./gradlew :apps:js:verifyWebBundle
  :apps:server:installDist -Psage.js=true …`).

## Running

```sh
# Build the bundle + server distribution, then measure with the defaults:
scripts/benchmark/web-scroll.sh --label baseline-main

# Reuse an already-built server installDist (no Gradle invocation):
scripts/benchmark/web-scroll.sh --dist apps/server/build/install/chipbox-server \
  --label baseline-dist --repeat 3 --track-ext miniusf

# Measure an already-running app (no build, no server started):
scripts/benchmark/web-scroll.sh --url http://127.0.0.1:8080 --label against-dev \
  --seconds 5 --repeat 1

# Heavy core vs light core, 3 repeats:
scripts/benchmark/web-scroll.sh --label baseline-main --repeat 3 --track-ext miniusf
scripts/benchmark/web-scroll.sh --label baseline-main-light --repeat 3 --track-ext spc --seconds 1
```

Options:

| Option | Default | Meaning |
| --- | --- | --- |
| `--corpus <dir>` | `$CHIPBOX_CORPUS` or `~/projects/chipbox-tools/corpus` | Library root for the server the script starts. |
| `--dist <dir>` | — | Server `installDist` dir; skips the Gradle build and starts that server. Accepts either the distribution dir or its parent. |
| `--url <base url>` | — | Use an already-running app; skips build and server. |
| `--label <name>` | `default` | Run name, also the default output folder name. |
| `--out <dir>` | `ab-runs/web-scroll/<label>` | Output directory. |
| `--track-ext <ext>` | `miniusf` | Emulator family for the rendered track. Picks the longest matching track in the catalog; families such as `gsf` (`minigsf`) and `usf` (`miniusf`) also match by suffix. |
| `--seconds <n>` | `5` | Scroll window length in seconds. |
| `--repeat <n>` | `1` | Repeats (reload + fresh in-memory cache between each). |
| `--render-timeout <s>` | `120` | Cap on waiting for `Cache write complete` after the window ends. |
| `--help` | — | Usage. |

The script always stops the server and Chrome it started on exit (shell trap plus a Chrome
PID-file backstop), including on failure. `ab-runs/` is gitignored; baseline results live
there locally.

## Output

Written under `--out`:

- **`results.json`** — schema version, date, label, Chrome version/user agent, viewport,
  corpus, chosen track (id, title, extension, length, catalog index), git commit/branch,
  options, catalog/preload counts, every repeat's idle and render windows with all metrics
  and scroll details, per-window screenshot hashes, the render timing/overlap details, and
  aggregates.
- **`console.log`** — every captured browser console line (timestamped), including the
  app's `Cache miss` / `Cache write complete` lines and any exceptions.
- **`repeat-<n>-{list-ready,idle-before,idle-after,track-row,render-before,render-after}.png`**
  — screenshots proving the list rendered and scrolled.
- **`server.log`** (when the script started a server), **`build.log`** (when it ran Gradle),
  **`chrome.log`**.

The stdout table compares idle vs render windows:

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
- `wall s` / `xRT` are the render's console-reported wall time and realtime factor;
  `overlap` is the fraction of the window during which the render was in progress. The
  process exits 0 only when every window is valid.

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
  trusting a run.
- Skia renders through software WebGL in the headless shell, so frame times are those of
  this headless renderer, not a hardware-accelerated retail browser. Compare runs recorded
  the same way, on the same machine.
