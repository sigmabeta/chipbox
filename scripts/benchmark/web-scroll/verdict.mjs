// The matched-control verdict: render windows against control windows that scroll the same rows,
// the same way, for the same time, with nothing playing or rendering. See README "Verdict".

/** Repeats needed before the gap and blocked-time tests can give a verdict. */
export const MIN_REPEATS = 5;

/** Allowance floor per 5 s of window: one gap over 8.3 ms, and 5 ms blocked over 8.3 ms. */
export const GAP_FLOOR_PER_5S = 1;
export const BLOCKED_MS_FLOOR_PER_5S = 5;

const gapsOf = (metrics) => metrics?.mainThreadGapMs?.over?.['8.3']?.count ?? 0;
const blockedOf = (metrics) => metrics?.mainThreadGapMs?.blockedOver8_3Ms ?? 0;
const rafOver333Of = (metrics) => metrics?.overMs?.['33.3']?.count ?? 0;
const longTasksOf = (metrics) => metrics?.longTasks?.count ?? 0;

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
 * Tests mean(render) <= mean(control) + max(floor, 2 x SE), where SE is the standard error of the
 * difference of the two means (unpaired: sqrt(var(render)/n + var(control)/n)).
 */
export function meanTest(render, control, floor) {
  const renderMean = mean(render);
  const controlMean = mean(control);
  const standardError = Math.sqrt(variance(render) / render.length + variance(control) / control.length);
  const allowance = Math.max(floor, 2 * standardError);
  return {
    renderMean,
    controlMean,
    difference: renderMean - controlMean,
    standardError,
    floor,
    allowance,
    pass: renderMean <= controlMean + allowance + 1e-9,
  };
}

/**
 * The verdict over every repeat whose render and control windows are both valid.
 *
 * `repeats` is `[{ repeat, render: window, control: window }]`, each window with `valid` and
 * `metrics`. Returns `{ verdict: 'PASS' | 'FAIL' | 'INCONCLUSIVE', ... }`:
 * - INCONCLUSIVE with fewer than MIN_REPEATS valid repeats (nothing else is judged);
 * - otherwise FAIL if any valid render window has an rAF interval over 33.3 ms or a long task,
 *   or if either mean test fails; PASS when all pass.
 */
export function computeMatchedVerdict(repeats, seconds) {
  const valid = repeats.filter((repeat) => repeat.render?.valid === true && repeat.control?.valid === true);
  const perRepeat = valid.map((repeat) => ({
    repeat: repeat.repeat,
    order: repeat.order ?? null,
    renderGaps: gapsOf(repeat.render.metrics),
    controlGaps: gapsOf(repeat.control.metrics),
    renderBlockedMs: blockedOf(repeat.render.metrics),
    controlBlockedMs: blockedOf(repeat.control.metrics),
    renderRafOver33: rafOver333Of(repeat.render.metrics),
    renderLongTasks: longTasksOf(repeat.render.metrics),
  }));
  const base = {
    validRepeats: valid.length,
    totalRepeats: repeats.length,
    minRepeats: MIN_REPEATS,
    seconds,
    perRepeat,
  };
  if (valid.length < MIN_REPEATS) {
    return {
      ...base,
      verdict: 'INCONCLUSIVE',
      reason: `${valid.length} valid repeat(s); at least ${MIN_REPEATS} are needed`,
    };
  }
  const hard = {
    rafOver33: perRepeat.reduce((sum, row) => sum + row.renderRafOver33, 0),
    longTasks: perRepeat.reduce((sum, row) => sum + row.renderLongTasks, 0),
  };
  hard.pass = hard.rafOver33 === 0 && hard.longTasks === 0;
  const per5s = seconds / 5;
  const gaps = meanTest(
    perRepeat.map((row) => row.renderGaps),
    perRepeat.map((row) => row.controlGaps),
    GAP_FLOOR_PER_5S * per5s,
  );
  const blocked = meanTest(
    perRepeat.map((row) => row.renderBlockedMs),
    perRepeat.map((row) => row.controlBlockedMs),
    BLOCKED_MS_FLOOR_PER_5S * per5s,
  );
  return {
    ...base,
    verdict: hard.pass && gaps.pass && blocked.pass ? 'PASS' : 'FAIL',
    hard,
    gaps,
    blocked,
  };
}

function fmt(value, digits = 1) {
  return value == null || !Number.isFinite(value) ? 'n/a' : Number(value).toFixed(digits);
}

/** Lines for the console: the verdict, both tests and the per-repeat numbers. */
export function formatMatchedVerdict(result, enforced) {
  const lines = [];
  const how = enforced ? 'enforced by --strict' : 'informational; use --strict to enforce';
  if (result.verdict === 'INCONCLUSIVE') {
    lines.push(`VERDICT: INCONCLUSIVE (${how}): ${result.reason}`);
  } else {
    const test = (name, unit, t) =>
      `${name}: ${t.pass ? 'ok' : 'FAIL'} render mean ${fmt(t.renderMean, 2)}${unit} vs control mean ` +
      `${fmt(t.controlMean, 2)}${unit} (difference ${fmt(t.difference, 2)}${unit}); SE ${fmt(t.standardError, 2)}${unit}; ` +
      `allowance max(${fmt(t.floor, 2)}, 2xSE) = ${fmt(t.allowance, 2)}${unit}`;
    lines.push(`VERDICT: ${result.verdict} (${how}; ${result.validRepeats} valid repeats of ${result.totalRepeats})`);
    lines.push(`  hard checks (every render window): ${result.hard.pass ? 'ok' : 'FAIL'} ` +
      `rAF>33.3ms=${result.hard.rafOver33} longtasks=${result.hard.longTasks} (each must be 0)`);
    lines.push(`  ${test('gaps>8.3ms', '', result.gaps)}`);
    lines.push(`  ${test('blocked>8.3ms', ' ms', result.blocked)}`);
  }
  for (const row of result.perRepeat) {
    lines.push(
      `  r${row.repeat}${row.order ? ` (${row.order})` : ''}: gaps render=${row.renderGaps} control=${row.controlGaps}; ` +
        `blocked render=${fmt(row.renderBlockedMs)}ms control=${fmt(row.controlBlockedMs)}ms; ` +
        `render rAF>33.3ms=${row.renderRafOver33} longtasks=${row.renderLongTasks}`,
    );
  }
  return lines;
}
