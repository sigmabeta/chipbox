// In-page instrumentation injected with Page.addScriptToEvaluateOnNewDocument. It only
// observes browser timing APIs (requestAnimationFrame + PerformanceObserver longtask); no
// application code is touched or monkey-patched.

/**
 * The long tasks (PerformanceObserver entries, page-clock ms) that count for the window from
 * start to end: every one that overlaps it, including one that began just before the window and
 * ran into it. Its source is injected into the page below, so this is the rule the page applies.
 */
export function longTasksInWindow(entries, start, end) {
  return entries.filter((entry) => entry.startTime <= end && entry.startTime + entry.duration > start);
}

export const INSTRUMENTATION_SOURCE = String.raw`
(() => {
  ${longTasksInWindow}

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
    wheelDelays: [],
    heartbeatGaps: [],
    // Diagnostic only: when each gap over 8.3 ms ended (ms after the window start) and its length.
    longGaps: [],
    lastPing: null,
    heartbeatSupported: false,
    heartbeatError: null,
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

  // Passive capture-phase wheel listener: measures how long each scroll input waits on the
  // page main thread (performance.now() at delivery minus the event's creation timestamp).
  window.addEventListener(
    'wheel',
    (event) => {
      if (!state.recording) return;
      const delay = performance.now() - event.timeStamp;
      state.wheelDelays.push(delay > 0 ? delay : 0);
    },
    { capture: true, passive: true },
  );

  // Main-thread heartbeat: a MessageChannel ping-pong runs as fast as the event loop
  // allows (no timer clamping). Consecutive callback gaps reveal main-thread blocks even
  // when the 60 Hz rAF cadence is unchanged. It fills every idle moment, so it is stopped
  // (stopHeartbeat) while the page's own still activity is measured: with it running, extra
  // work mostly displaces heartbeat time instead of adding to the page's task time.
  state.heartbeatOn = true;
  try {
    if (typeof MessageChannel !== 'undefined') {
      const channel = new MessageChannel();
      let pingInFlight = false;
      const postPing = () => {
        pingInFlight = true;
        channel.port2.postMessage(0);
      };
      state.stopHeartbeat = () => {
        state.heartbeatOn = false;
      };
      state.startHeartbeat = () => {
        state.heartbeatOn = true;
        state.lastPing = null;
        if (!pingInFlight) postPing();
      };
      channel.port1.onmessage = () => {
        pingInFlight = false;
        if (!state.heartbeatOn) return;
        const now = performance.now();
        if (state.recording && state.lastPing != null) {
          const gap = Math.max(0, now - state.lastPing);
          state.heartbeatGaps.push(gap);
          if (gap > 8.3) state.longGaps.push({ atMs: now - state.windowStart, ms: gap });
        }
        state.lastPing = now;
        postPing();
      };
      postPing();
      state.heartbeatSupported = true;
    } else {
      state.heartbeatError = 'MessageChannel unavailable';
    }
  } catch (error) {
    state.heartbeatError = String(error);
  }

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
      state.longtaskObserver = observer;
    }
  } catch (error) {
    state.longtaskError = String(error);
  }

  state.begin = () => {
    state.frames = [];
    state.wheelDelays = [];
    state.heartbeatGaps = [];
    state.longGaps = [];
    state.windowStart = performance.now();
    state.preFrame = state.lastFrame;
    state.recording = true;
    return state.windowStart;
  };

  state.end = () => {
    const windowEnd = performance.now();
    state.recording = false;
    // Entries the observer has queued but not yet delivered belong to this window too.
    if (state.longtaskObserver) {
      for (const entry of state.longtaskObserver.takeRecords()) {
        state.longtasks.push({ startTime: entry.startTime, duration: entry.duration, name: entry.name || 'longtask' });
      }
    }
    const frames = state.frames.slice();
    const wheelDelays = state.wheelDelays.slice();
    const longtasks = longTasksInWindow(state.longtasks, state.windowStart, windowEnd);
    const gaps = state.heartbeatGaps;
    const gapThresholds = [8.3, 16.7, 33.3, 50];
    const over = {};
    for (const threshold of gapThresholds) over[String(threshold)] = 0;
    let blockedOver8_3Ms = 0;
    let missedSlots = 0;
    const vsync120 = 1000 / 120;
    for (const gap of gaps) {
      if (gap > 8.3) blockedOver8_3Ms += gap - 8.3;
      missedSlots += Math.floor(gap / vsync120);
      for (const threshold of gapThresholds) {
        if (gap > threshold) over[String(threshold)]++;
      }
    }
    gaps.sort((a, b) => a - b);
    const percentile = (p) => {
      if (gaps.length === 0) return null;
      const index = ((gaps.length - 1) * p) / 100;
      const low = Math.floor(index);
      const high = Math.ceil(index);
      if (low === high) return gaps[low];
      return gaps[low] + (gaps[high] - gaps[low]) * (index - low);
    };
    const heartbeat = {
      supported: state.heartbeatSupported,
      error: state.heartbeatError,
      count: gaps.length,
      over,
      blockedOver8_3Ms,
      p50: percentile(50),
      p95: percentile(95),
      p99: percentile(99),
      max: gaps.length > 0 ? gaps[gaps.length - 1] : null,
      missedSlots,
      longGaps: state.longGaps.slice(),
    };
    return {
      startTime: state.windowStart,
      endTime: windowEnd,
      durationMs: windowEnd - state.windowStart,
      preFrame: state.preFrame,
      frameTimestamps: frames,
      wheelDelays,
      heartbeat,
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
export const GAP_THRESHOLDS_MS = [8.3, 16.7, 33.3, 50];
export const VSYNC_120HZ_MS = 1000 / 120;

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
  const wheelDelays = raw.wheelDelays ?? [];
  const sortedWheelDelays = [...wheelDelays].sort((a, b) => a - b);
  const heartbeat = raw.heartbeat ?? {};
  const gapCount = heartbeat.count ?? 0;
  const gapExceeds = {};
  for (const threshold of GAP_THRESHOLDS_MS) {
    const count = heartbeat.over?.[String(threshold)] ?? 0;
    gapExceeds[String(threshold)] = {
      count,
      share: gapCount > 0 ? round(count / gapCount, 4) : null,
    };
  }
  const missedSlots120 = heartbeat.missedSlots ?? 0;
  const totalSlots120 = raw.durationMs > 0 ? raw.durationMs / VSYNC_120HZ_MS : 0;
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
    inputDelayMs: {
      count: sortedWheelDelays.length,
      p50: round(percentile(sortedWheelDelays, 50)),
      p95: round(percentile(sortedWheelDelays, 95)),
      p99: round(percentile(sortedWheelDelays, 99)),
      max: sortedWheelDelays.length > 0 ? round(sortedWheelDelays[sortedWheelDelays.length - 1]) : null,
    },
    mainThreadGapMs: {
      supported: heartbeat.supported ?? false,
      error: heartbeat.error ?? null,
      count: gapCount,
      over: gapExceeds,
      blockedOver8_3Ms: round(heartbeat.blockedOver8_3Ms ?? 0),
      p50: round(heartbeat.p50),
      p95: round(heartbeat.p95),
      p99: round(heartbeat.p99),
      max: round(heartbeat.max),
      // Diagnostic only (no verdict reads it): each gap over 8.3 ms, by end time in the window.
      longGaps: (heartbeat.longGaps ?? []).map((gap) => ({ atMs: round(gap.atMs), ms: round(gap.ms) })),
    },
    derived120Hz: {
      derived: true,
      slotMs: round(VSYNC_120HZ_MS, 3),
      totalSlots: round(totalSlots120, 2),
      missedSlots: missedSlots120,
      missedShare: totalSlots120 > 0 ? round(missedSlots120 / totalSlots120, 4) : null,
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
    inputDelayCountMean: mean(rows.map((row) => row.metrics.inputDelayMs.count)),
    inputDelayP50Ms: mean(rows.map((row) => row.metrics.inputDelayMs.p50)),
    inputDelayP95Ms: mean(rows.map((row) => row.metrics.inputDelayMs.p95)),
    inputDelayP99Ms: mean(rows.map((row) => row.metrics.inputDelayMs.p99)),
    inputDelayMaxMs: Math.max(...rows.map((row) => row.metrics.inputDelayMs.max ?? 0)),
    gapOverShare: Object.fromEntries(
      GAP_THRESHOLDS_MS.map((threshold) => [
        String(threshold),
        mean(rows.map((row) => row.metrics.mainThreadGapMs.over[String(threshold)]?.share)),
      ]),
    ),
    gapOverCountMean: Object.fromEntries(
      GAP_THRESHOLDS_MS.map((threshold) => [
        String(threshold),
        mean(rows.map((row) => row.metrics.mainThreadGapMs.over[String(threshold)]?.count)),
      ]),
    ),
    gapBlockedOver8_3Ms: mean(rows.map((row) => row.metrics.mainThreadGapMs.blockedOver8_3Ms)),
    gapP50Ms: mean(rows.map((row) => row.metrics.mainThreadGapMs.p50)),
    gapP95Ms: mean(rows.map((row) => row.metrics.mainThreadGapMs.p95)),
    gapP99Ms: mean(rows.map((row) => row.metrics.mainThreadGapMs.p99)),
    gapMaxMs: Math.max(...rows.map((row) => row.metrics.mainThreadGapMs.max ?? 0)),
    missed120HzShare: mean(rows.map((row) => row.metrics.derived120Hz.missedShare)),
    missed120HzSlotsMean: mean(rows.map((row) => row.metrics.derived120Hz.missedSlots)),
  };
}
