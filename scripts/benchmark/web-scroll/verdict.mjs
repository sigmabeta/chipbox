// The matched-baseline verdict: render windows against playing windows that scroll the same rows,
// the same way, for the same time, while the same track plays from its completed cache with nothing
// rendering. Paused windows (same rows, track paused) are reported as information only. See README
// "Verdict".

/** Repeats needed before the gap and blocked-time tests can give a verdict. */
export const MIN_REPEATS = 5;

/** Allowance floor per 5 s of window: one gap over 8.3 ms, and 5 ms blocked over 8.3 ms. */
export const GAP_FLOOR_PER_5S = 1;
export const BLOCKED_MS_FLOOR_PER_5S = 5;

/**
 * How much more main-thread task time per second the paused page may show than the freshly loaded
 * one before its paused window is flagged. Both are measured with the heartbeat stopped, so they
 * are the page's own work. A diagnostic run measured fresh 2.9, paused 3.3 and the same page
 * playing the cached track 46.7 task ms/s: playback adds about 44 ms/s, and a paused page differs
 * from a fresh one by well under 1. 15 ms/s sits far above that noise and well below playback.
 * It applies to paused windows only; a playing window is expected to do playback work.
 */
export const PAUSED_ACTIVITY_MARGIN_MS_PER_S = 15;

const finite = (value) => (typeof value === 'number' && Number.isFinite(value) ? value : null);

// Each figure is null when the window did not record it; a null figure makes the window invalid.
const gapsOf = (metrics) => finite(metrics?.mainThreadGapMs?.over?.['8.3']?.count);
const blockedOf = (metrics) => finite(metrics?.mainThreadGapMs?.blockedOver8_3Ms);
const rafOver333Of = (metrics) => finite(metrics?.overMs?.['33.3']?.count);
const longTasksOf = (metrics) => finite(metrics?.longTasks?.count);

/**
 * Why a playing window cannot show playback from the completed cache: an empty list when it can.
 * `evidence` is the window's `playing` record:
 * - `renderCompleteAtMs`: when the track's "Cache write complete" line arrived (null if it never
 *   did); it must be at or before `windowStartMs`, so nothing renders during the window;
 * - `playbackStartMs` and `audioSec`: the cache miss (playback cannot start before it) and the
 *   cached audio length; `windowEndMs` must be at or before their sum, so the track cannot have
 *   ended (and the app moved on) before the window did;
 * - `interruptions`: console lines between the track's cache miss and the window's end that stop
 *   or change playback (play/pause, another track clicked, another cache miss); must be empty.
 * Every input is a logged or wall-clock fact, so the check cannot flap on timing noise.
 */
export function playingProblems(evidence) {
  if (!evidence) return ['playback evidence not recorded'];
  const problems = [];
  const complete = finite(evidence.renderCompleteAtMs);
  const start = finite(evidence.windowStartMs);
  const end = finite(evidence.windowEndMs);
  const playbackStart = finite(evidence.playbackStartMs);
  const audioSec = finite(evidence.audioSec);
  if (start == null || end == null) problems.push('window start or end not recorded');
  if (complete == null) {
    problems.push('the track\'s render had not completed, so it was not playing from the cache');
  } else if (start != null && complete > start) {
    problems.push('the track\'s render completed after the window started, so it was still rendering');
  }
  if (playbackStart == null || audioSec == null) {
    problems.push('playback start or cached audio length not recorded');
  } else if (end != null && end > playbackStart + audioSec * 1000) {
    problems.push(
      `the track (${audioSec.toFixed(1)} s cached) may have ended before the window did ` +
        `(${((end - playbackStart) / 1000).toFixed(1)} s after its cache miss)`,
    );
  }
  if (!Array.isArray(evidence.interruptions)) {
    problems.push('playback interruptions not checked');
  } else if (evidence.interruptions.length > 0) {
    problems.push(`playback interrupted: ${evidence.interruptions.join(' | ')}`);
  }
  return problems;
}

/**
 * Why a measured window cannot be used, beyond its own scroll and render checks: an empty list
 * when it can. `kind` is 'render', 'playing' or 'paused'.
 * - a noisy machine (load average above half the cores at either end);
 * - long tasks or the main-thread heartbeat not observed;
 * - any figure the verdict reads missing;
 * - for a playing window, [playingProblems] of its `playing` evidence;
 * - for a paused window, its paused page's still activity missing or more than
 *   PAUSED_ACTIVITY_MARGIN_MS_PER_S above the fresh page's.
 */
export function windowProblems(window, kind) {
  if (!window) return [`no ${kind} window`];
  const problems = [];
  const metrics = window.metrics;
  if (window.load?.noisy) problems.push('load average above half the core count (noisy)');
  if (metrics?.longTasks?.supported !== true) problems.push('long tasks were not observed');
  if (metrics?.mainThreadGapMs?.supported !== true) problems.push('the main-thread heartbeat was not observed');
  const figures = { 'gaps>8.3ms': gapsOf(metrics), 'blocked>8.3ms': blockedOf(metrics), 'rAF>33.3ms': rafOver333Of(metrics), longtasks: longTasksOf(metrics) };
  const missing = Object.keys(figures).filter((name) => figures[name] == null);
  if (missing.length > 0) problems.push(`missing figure(s): ${missing.join(', ')}`);
  if (kind === 'playing') problems.push(...playingProblems(window.playing));
  if (kind === 'paused') {
    const paused = finite(window.still?.pausedActivity?.taskMsPerSec);
    const fresh = finite(window.still?.freshActivity?.taskMsPerSec);
    if (paused == null || fresh == null) {
      problems.push('paused or fresh page still activity not measured');
    } else if (paused - fresh > PAUSED_ACTIVITY_MARGIN_MS_PER_S) {
      problems.push(
        `paused page still did work: ${paused.toFixed(1)} task ms/s vs fresh ${fresh.toFixed(1)} ` +
          `(more than ${PAUSED_ACTIVITY_MARGIN_MS_PER_S} ms/s above)`,
      );
    }
  }
  return problems;
}

/** Every reason the window is unusable: its own validation failures plus [windowProblems]. */
export function allProblems(window, kind) {
  const own = window && window.valid !== true ? (window.validation?.length ? window.validation : [`${kind} window marked invalid`]) : [];
  return [...new Set([...own, ...windowProblems(window, kind)])];
}

function mean(values) {
  return values.reduce((sum, value) => sum + value, 0) / values.length;
}

/** Sample variance (n - 1); 0 for fewer than two values. */
function variance(values) {
  if (values.length < 2) return 0;
  const m = mean(values);
  return values.reduce((sum, value) => sum + (value - m) ** 2, 0) / (values.length - 1);
}

/**
 * Tests mean(render) <= mean(baseline) + max(floor, 2 x SE), where SE is the standard error of the
 * difference of the two means (unpaired: sqrt(var(render)/n + var(baseline)/n)).
 */
export function meanTest(render, baseline, floor) {
  const renderMean = mean(render);
  const baselineMean = mean(baseline);
  const standardError = Math.sqrt(variance(render) / render.length + variance(baseline) / baseline.length);
  const allowance = Math.max(floor, 2 * standardError);
  return {
    renderMean,
    baselineMean,
    difference: renderMean - baselineMean,
    standardError,
    floor,
    allowance,
    pass: renderMean <= baselineMean + allowance + 1e-9,
  };
}

/**
 * The verdict over every repeat whose render and playing windows are both valid and pass
 * [windowProblems]; the others are listed in `invalid` and do not count toward MIN_REPEATS.
 *
 * `repeats` is `[{ repeat, order, render, playing, paused }]`, each a window with `valid` and
 * `metrics`. Returns `{ verdict: 'PASS' | 'FAIL' | 'INCONCLUSIVE', ... }`:
 * - INCONCLUSIVE with fewer than MIN_REPEATS valid repeats (nothing else is judged);
 * - otherwise FAIL if any valid render window has an rAF interval over 33.3 ms or a long task,
 *   or if either mean test against the playing windows fails; PASS when all pass.
 * `paused` holds the same mean tests against the valid repeats' usable paused windows, as
 * information: nothing about a paused window changes the verdict or which repeats count.
 */
export function computeMatchedVerdict(repeats, seconds) {
  const valid = [];
  const invalid = [];
  for (const repeat of repeats) {
    const problems = [
      ...allProblems(repeat.render, 'render').map((problem) => `render: ${problem}`),
      ...allProblems(repeat.playing, 'playing').map((problem) => `playing: ${problem}`),
    ];
    if (problems.length === 0) valid.push(repeat);
    else invalid.push({ repeat: repeat.repeat, problems });
  }
  const pausedNotCounted = [];
  const perRepeat = valid.map((repeat) => {
    const pausedIssues = allProblems(repeat.paused, 'paused');
    if (pausedIssues.length > 0) pausedNotCounted.push({ repeat: repeat.repeat, problems: pausedIssues });
    const pausedUsable = pausedIssues.length === 0;
    return {
      repeat: repeat.repeat,
      order: repeat.order ?? null,
      renderGaps: gapsOf(repeat.render.metrics),
      playingGaps: gapsOf(repeat.playing.metrics),
      renderBlockedMs: blockedOf(repeat.render.metrics),
      playingBlockedMs: blockedOf(repeat.playing.metrics),
      renderRafOver33: rafOver333Of(repeat.render.metrics),
      renderLongTasks: longTasksOf(repeat.render.metrics),
      pausedGaps: pausedUsable ? gapsOf(repeat.paused.metrics) : null,
      pausedBlockedMs: pausedUsable ? blockedOf(repeat.paused.metrics) : null,
    };
  });
  const base = {
    baseline: 'playing',
    validRepeats: valid.length,
    totalRepeats: repeats.length,
    minRepeats: MIN_REPEATS,
    seconds,
    perRepeat,
    invalid,
  };
  const per5s = seconds / 5;
  const gapFloor = GAP_FLOOR_PER_5S * per5s;
  const blockedFloor = BLOCKED_MS_FLOOR_PER_5S * per5s;
  const pausedRows = perRepeat.filter((row) => row.pausedGaps != null && row.pausedBlockedMs != null);
  const paused = {
    information: true,
    repeats: pausedRows.length,
    notCounted: pausedNotCounted,
    gaps: pausedRows.length > 0
      ? meanTest(pausedRows.map((row) => row.renderGaps), pausedRows.map((row) => row.pausedGaps), gapFloor)
      : null,
    blocked: pausedRows.length > 0
      ? meanTest(pausedRows.map((row) => row.renderBlockedMs), pausedRows.map((row) => row.pausedBlockedMs), blockedFloor)
      : null,
  };
  if (valid.length < MIN_REPEATS) {
    return {
      ...base,
      verdict: 'INCONCLUSIVE',
      reason: `${valid.length} valid repeat(s); at least ${MIN_REPEATS} are needed`,
      paused,
    };
  }
  const hard = {
    rafOver33: perRepeat.reduce((sum, row) => sum + row.renderRafOver33, 0),
    longTasks: perRepeat.reduce((sum, row) => sum + row.renderLongTasks, 0),
  };
  hard.pass = hard.rafOver33 === 0 && hard.longTasks === 0;
  const gaps = meanTest(
    perRepeat.map((row) => row.renderGaps),
    perRepeat.map((row) => row.playingGaps),
    gapFloor,
  );
  const blocked = meanTest(
    perRepeat.map((row) => row.renderBlockedMs),
    perRepeat.map((row) => row.playingBlockedMs),
    blockedFloor,
  );
  return {
    ...base,
    verdict: hard.pass && gaps.pass && blocked.pass ? 'PASS' : 'FAIL',
    hard,
    gaps,
    blocked,
    paused,
  };
}

/**
 * The process exit code: non-zero when any window is invalid, or under --strict when the verdict
 * is not PASS (so INCONCLUSIVE, with fewer than MIN_REPEATS valid repeats, fails a strict run).
 */
export function exitCodeFor({ allValid, strict, verdict }) {
  return !allValid || (strict && verdict !== 'PASS') ? 1 : 0;
}

function fmt(value, digits = 1) {
  return value == null || !Number.isFinite(value) ? 'n/a' : Number(value).toFixed(digits);
}

/** Lines for the console: the verdict, both tests, the paused information and per-repeat numbers. */
export function formatMatchedVerdict(result, enforced) {
  const lines = [];
  const how = enforced ? 'enforced by --strict' : 'informational; use --strict to enforce';
  const test = (name, unit, t, against) =>
    `${name}: ${t.pass ? 'ok' : 'FAIL'} render mean ${fmt(t.renderMean, 2)}${unit} vs ${against} mean ` +
    `${fmt(t.baselineMean, 2)}${unit} (difference ${fmt(t.difference, 2)}${unit}); SE ${fmt(t.standardError, 2)}${unit}; ` +
    `allowance max(${fmt(t.floor, 2)}, 2xSE) = ${fmt(t.allowance, 2)}${unit}`;
  if (result.verdict === 'INCONCLUSIVE') {
    lines.push(`VERDICT: INCONCLUSIVE (${how}; baseline: playing from cache): ${result.reason}`);
  } else {
    lines.push(
      `VERDICT: ${result.verdict} (${how}; baseline: playing from cache; ${result.validRepeats} valid repeats of ${result.totalRepeats})`,
    );
    lines.push(`  hard checks (every render window): ${result.hard.pass ? 'ok' : 'FAIL'} ` +
      `rAF>33.3ms=${result.hard.rafOver33} longtasks=${result.hard.longTasks} (each must be 0)`);
    lines.push(`  ${test('gaps>8.3ms', '', result.gaps, 'playing')}`);
    lines.push(`  ${test('blocked>8.3ms', ' ms', result.blocked, 'playing')}`);
  }
  const paused = result.paused;
  if (paused?.gaps && paused?.blocked) {
    lines.push(`  paused comparison (information only, not part of the verdict; ${paused.repeats} repeat(s)):`);
    lines.push(`    ${test('gaps>8.3ms', '', paused.gaps, 'paused')}`);
    lines.push(`    ${test('blocked>8.3ms', ' ms', paused.blocked, 'paused')}`);
  } else {
    lines.push('  paused comparison (information only, not part of the verdict): no usable paused window');
  }
  for (const row of result.invalid ?? []) {
    lines.push(`  r${row.repeat}: not counted: ${row.problems.join('; ')}`);
  }
  for (const row of paused?.notCounted ?? []) {
    lines.push(`  r${row.repeat}: paused window not usable (information only): ${row.problems.join('; ')}`);
  }
  for (const row of result.perRepeat) {
    lines.push(
      `  r${row.repeat}${row.order ? ` (${row.order})` : ''}: gaps render=${row.renderGaps} playing=${row.playingGaps} ` +
        `(paused=${row.pausedGaps ?? 'n/a'}); blocked render=${fmt(row.renderBlockedMs)}ms playing=${fmt(row.playingBlockedMs)}ms ` +
        `(paused=${fmt(row.pausedBlockedMs)}ms); render rAF>33.3ms=${row.renderRafOver33} longtasks=${row.renderLongTasks}`,
    );
  }
  return lines;
}
