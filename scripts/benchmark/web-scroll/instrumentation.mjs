// In-page instrumentation injected with Page.addScriptToEvaluateOnNewDocument. It only
// observes browser timing APIs (requestAnimationFrame + PerformanceObserver longtask); no
// application code is touched or monkey-patched.

export const INSTRUMENTATION_SOURCE = String.raw`
(() => {
  // Start every load from a clean browser state. The web app flushes its playback
  // session on pagehide/beforeunload, so clearing localStorage only before navigating
  // would be overwritten by the outgoing page; clearing at document start (before
  // chipbox.js runs) keeps the idle window free of restored playback and render-ahead.
  try {
    window.localStorage.clear();
  } catch (_) {
    // about:blank / opaque origins have no localStorage.
  }
  const state = {
    recording: false,
    windowStart: 0,
    frames: [],
    preFrame: null,
    lastFrame: null,
    longtasks: [],
    longtaskSupported: false,
    longtaskError: null,
  };
  window.__webScrollMetrics = state;

  const onFrame = (time) => {
    if (state.recording) state.frames.push(time);
    state.lastFrame = time;
    requestAnimationFrame(onFrame);
  };
  requestAnimationFrame(onFrame);

  try {
    state.longtaskSupported =
      typeof PerformanceObserver !== 'undefined' &&
      Array.isArray(PerformanceObserver.supportedEntryTypes) &&
      PerformanceObserver.supportedEntryTypes.includes('longtask');
    if (state.longtaskSupported) {
      const observer = new PerformanceObserver((list) => {
        for (const entry of list.getEntries()) {
          state.longtasks.push({
            startTime: entry.startTime,
            duration: entry.duration,
            name: entry.name || 'longtask',
          });
        }
      });
      observer.observe({ type: 'longtask', buffered: true });
    }
  } catch (error) {
    state.longtaskError = String(error);
  }

  state.begin = () => {
    state.frames = [];
    state.windowStart = performance.now();
    state.preFrame = state.lastFrame;
    state.recording = true;
    return state.windowStart;
  };

  state.end = () => {
    const windowEnd = performance.now();
    state.recording = false;
    const frames = state.frames.slice();
    const longtasks = state.longtasks.filter(
      (entry) => entry.startTime >= state.windowStart && entry.startTime <= windowEnd,
    );
    return {
      startTime: state.windowStart,
      endTime: windowEnd,
      durationMs: windowEnd - state.windowStart,
      preFrame: state.preFrame,
      frameTimestamps: frames,
      longtasks,
      longtaskSupported: state.longtaskSupported,
      longtaskError: state.longtaskError,
      performanceNow: performance.now(),
      timeOrigin: performance.timeOrigin,
    };
  };
})();
`;

export const THRESHOLDS_MS = [16.7, 33.3, 50, 100];

function round(value, digits = 3) {
  if (value == null || !Number.isFinite(value)) return value;
  const factor = 10 ** digits;
  return Math.round(value * factor) / factor;
}

function percentile(sorted, p) {
  if (sorted.length === 0) return null;
  const index = ((sorted.length - 1) * p) / 100;
  const low = Math.floor(index);
  const high = Math.ceil(index);
  if (low === high) return sorted[low];
  const fraction = index - low;
  return sorted[low] + (sorted[high] - sorted[low]) * fraction;
}

/** Turn the raw begin/end payload into the per-window frame + long-task metrics. */
export function computeWindowMetrics(raw) {
  const frames = raw.frameTimestamps ?? [];
  const intervals = [];
  let previous = raw.preFrame;
  for (const timestamp of frames) {
    if (previous != null) intervals.push(timestamp - previous);
    previous = timestamp;
  }
  const sorted = [...intervals].sort((a, b) => a - b);
  const sum = intervals.reduce((acc, value) => acc + value, 0);
  const durationSec = raw.durationMs > 0 ? raw.durationMs / 1000 : 0;
  const exceeds = {};
  for (const threshold of THRESHOLDS_MS) {
    const count = intervals.filter((value) => value > threshold).length;
    exceeds[String(threshold)] = {
      count,
      share: intervals.length > 0 ? round(count / intervals.length, 4) : null,
    };
  }
  const longtasks = raw.longtasks ?? [];
  const longtaskDurations = longtasks.map((entry) => entry.duration);
  return {
    durationMs: round(raw.durationMs, 1),
    frameCount: frames.length,
    intervalCount: intervals.length,
    fps: durationSec > 0 ? round(frames.length / durationSec, 2) : null,
    frameIntervalsMs: {
      mean: intervals.length > 0 ? round(sum / intervals.length) : null,
      p50: round(percentile(sorted, 50)),
      p95: round(percentile(sorted, 95)),
      p99: round(percentile(sorted, 99)),
      max: intervals.length > 0 ? round(sorted[sorted.length - 1]) : null,
    },
    overMs: exceeds,
    longTasks: {
      supported: raw.longtaskSupported ?? false,
      error: raw.longtaskError ?? null,
      count: longtasks.length,
      totalMs: round(longtaskDurations.reduce((acc, value) => acc + value, 0)),
      maxMs: longtaskDurations.length > 0 ? round(Math.max(...longtaskDurations)) : 0,
    },
  };
}

/** Aggregate one metric group across repeats (mean of per-repeat percentages when present). */
export function aggregateWindows(windows, kind) {
  const rows = windows.filter((window) => window.kind === kind);
  if (rows.length === 0) return null;
  const mean = (values) => {
    const finite = values.filter((value) => typeof value === 'number' && Number.isFinite(value));
    if (finite.length === 0) return null;
    return round(finite.reduce((acc, value) => acc + value, 0) / finite.length);
  };
  return {
    repeats: rows.length,
    frameCount: {
      mean: mean(rows.map((row) => row.metrics.frameCount)),
      min: Math.min(...rows.map((row) => row.metrics.frameCount)),
      max: Math.max(...rows.map((row) => row.metrics.frameCount)),
    },
    meanIntervalMs: mean(rows.map((row) => row.metrics.frameIntervalsMs.mean)),
    p50Ms: mean(rows.map((row) => row.metrics.frameIntervalsMs.p50)),
    p95Ms: mean(rows.map((row) => row.metrics.frameIntervalsMs.p95)),
    p99Ms: mean(rows.map((row) => row.metrics.frameIntervalsMs.p99)),
    maxMs: Math.max(...rows.map((row) => row.metrics.frameIntervalsMs.max ?? 0)),
    overShare: Object.fromEntries(
      THRESHOLDS_MS.map((threshold) => [
        String(threshold),
        mean(rows.map((row) => row.metrics.overMs[String(threshold)]?.share)),
      ]),
    ),
    longTaskCountMean: mean(rows.map((row) => row.metrics.longTasks.count)),
    longTaskTotalMsMean: mean(rows.map((row) => row.metrics.longTasks.totalMs)),
    longTaskMaxMs: Math.max(...rows.map((row) => row.metrics.longTasks.maxMs ?? 0)),
  };
}
