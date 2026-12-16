// node --test scripts/benchmark/web-scroll/verdict.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { PAUSED_ACTIVITY_MARGIN_MS_PER_S, computeMatchedVerdict, exitCodeFor, meanTest } from './verdict.mjs';

const windowOf = ({ gaps = 0, blocked = 0, raf = 0, longTasks = 0, valid = true }) => ({
  valid,
  load: { noisy: false },
  metrics: {
    mainThreadGapMs: { supported: true, over: { 8.3: { count: gaps } }, blockedOver8_3Ms: blocked },
    overMs: { 33.3: { count: raf } },
    longTasks: { supported: true, count: longTasks },
  },
  // Read for control windows only: the paused page's and the fresh page's still activity.
  control: { pausedActivity: { taskMsPerSec: 3.3 }, freshActivity: { taskMsPerSec: 2.9 } },
});

const repeatsOf = (render, control, extra = {}) => render.map((gaps, index) => ({
  repeat: index + 1,
  render: windowOf({ gaps, blocked: gaps * 2, ...extra }),
  control: windowOf({ gaps: control[index], blocked: control[index] * 2 }),
}));

test('fewer than five valid repeats is inconclusive', () => {
  const repeats = repeatsOf([3, 4, 5, 6, 7], [3, 4, 5, 6, 7]);
  repeats[2].control.valid = false;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.verdict, 'INCONCLUSIVE');
  assert.equal(result.validRepeats, 4);
});

test('equal means pass', () => {
  assert.equal(computeMatchedVerdict(repeatsOf([5, 9, 7, 6, 8], [6, 8, 7, 5, 9]), 5).verdict, 'PASS');
});

test('a render mean within the 1-gap floor passes; beyond it with no spread fails', () => {
  assert.equal(computeMatchedVerdict(repeatsOf([6, 6, 6, 6, 6], [5, 5, 5, 5, 5]), 5).verdict, 'PASS');
  const result = computeMatchedVerdict(repeatsOf([8, 8, 8, 8, 8], [5, 5, 5, 5, 5]), 5);
  assert.equal(result.verdict, 'FAIL');
  assert.equal(result.gaps.standardError, 0);
  assert.equal(result.gaps.allowance, 1);
});

test('the allowance grows to 2 x SE of the difference of the means', () => {
  // render 2..14 and control 0..12 in steps of 3: each sample variance is 90 / 4 = 22.5, so
  // SE = sqrt(22.5/5 + 22.5/5) = 3.
  const t = meanTest([2, 5, 8, 11, 14], [0, 3, 6, 9, 12], 1);
  assert.ok(Math.abs(t.standardError - Math.sqrt(22.5 / 5 + 22.5 / 5)) < 1e-9);
  assert.equal(t.allowance, 2 * t.standardError);
  assert.equal(t.pass, true);
});

test('the floor scales with the window: 2 gaps and 10 ms for 10 s', () => {
  const result = computeMatchedVerdict(repeatsOf([7, 7, 7, 7, 7], [5, 5, 5, 5, 5]), 10);
  assert.equal(result.gaps.floor, 2);
  assert.equal(result.blocked.floor, 10);
  assert.equal(result.verdict, 'PASS');
});

test('one long task or one rAF interval over 33.3 ms in any render window fails', () => {
  const repeats = repeatsOf([5, 5, 5, 5, 5], [5, 5, 5, 5, 5]);
  repeats[3].render = windowOf({ gaps: 5, blocked: 10, longTasks: 1 });
  assert.equal(computeMatchedVerdict(repeats, 5).verdict, 'FAIL');
  const again = repeatsOf([5, 5, 5, 5, 5], [5, 5, 5, 5, 5]);
  again[0].render = windowOf({ gaps: 5, blocked: 10, raf: 1 });
  assert.equal(computeMatchedVerdict(again, 5).verdict, 'FAIL');
});

test('blocked time is tested on its own', () => {
  const repeats = repeatsOf([5, 5, 5, 5, 5], [5, 5, 5, 5, 5]);
  for (const repeat of repeats) repeat.render.metrics.mainThreadGapMs.blockedOver8_3Ms = 40;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.gaps.pass, true);
  assert.equal(result.blocked.pass, false);
  assert.equal(result.verdict, 'FAIL');
});

// Five equal repeats, which pass, plus whatever a case makes invalid: a sixth repeat lets one
// invalid repeat drop out while five valid ones still give a verdict.
const passingRepeats = (count = 5) => repeatsOf(Array(count).fill(5), Array(count).fill(5));

test('a noisy render or control window does not count', () => {
  for (const kind of ['render', 'control']) {
    const repeats = passingRepeats();
    repeats[1][kind].load.noisy = true;
    const result = computeMatchedVerdict(repeats, 5);
    assert.equal(result.verdict, 'INCONCLUSIVE', kind);
    assert.equal(result.validRepeats, 4, kind);
    assert.match(result.invalid[0].problems.join(), new RegExp(`${kind}: .*noisy`), kind);
  }
});

test('a window without long-task or heartbeat observation does not count', () => {
  for (const [kind, field] of [['render', 'longTasks'], ['control', 'longTasks'], ['render', 'mainThreadGapMs'], ['control', 'mainThreadGapMs']]) {
    const repeats = passingRepeats();
    repeats[0][kind].metrics[field].supported = false;
    const result = computeMatchedVerdict(repeats, 5);
    assert.equal(result.verdict, 'INCONCLUSIVE', `${kind} ${field}`);
    assert.equal(result.validRepeats, 4, `${kind} ${field}`);
  }
});

test('a missing figure makes the repeat invalid instead of reading as 0', () => {
  // Render blocked 40 ms in four repeats fails the blocked test; read as 0, a fifth repeat with no
  // blocked figure would pull the mean down. It must drop out, leaving four: inconclusive.
  const repeats = passingRepeats();
  for (const repeat of repeats) repeat.render.metrics.mainThreadGapMs.blockedOver8_3Ms = 40;
  delete repeats[4].render.metrics.mainThreadGapMs.blockedOver8_3Ms;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.verdict, 'INCONCLUSIVE');
  assert.match(result.invalid[0].problems.join(), /render: missing figure\(s\): blocked>8\.3ms/);
  for (const strip of [
    (w) => delete w.metrics.mainThreadGapMs.over,
    (w) => delete w.metrics.overMs,
    (w) => delete w.metrics.longTasks.count,
    (w) => delete w.metrics,
  ]) {
    const again = passingRepeats();
    strip(again[2].control);
    assert.equal(computeMatchedVerdict(again, 5).validRepeats, 4);
  }
});

test('a control whose paused page still did playback work does not count', () => {
  const busy = passingRepeats();
  busy[3].control.control.pausedActivity.taskMsPerSec = 2.9 + PAUSED_ACTIVITY_MARGIN_MS_PER_S + 1;
  const result = computeMatchedVerdict(busy, 5);
  assert.equal(result.validRepeats, 4);
  assert.match(result.invalid[0].problems.join(), /control: paused page still did work/);
  const within = passingRepeats();
  within[3].control.control.pausedActivity.taskMsPerSec = 2.9 + PAUSED_ACTIVITY_MARGIN_MS_PER_S;
  assert.equal(computeMatchedVerdict(within, 5).validRepeats, 5);
  const unmeasured = passingRepeats();
  delete unmeasured[3].control.control;
  assert.equal(computeMatchedVerdict(unmeasured, 5).validRepeats, 4);
});

test('the paused-activity check reads control windows only', () => {
  const repeats = passingRepeats();
  for (const repeat of repeats) delete repeat.render.control;
  assert.equal(computeMatchedVerdict(repeats, 5).verdict, 'PASS');
});

test('invalid repeats do not count toward the five, but valid ones beyond them do', () => {
  const repeats = passingRepeats(6);
  repeats[0].render.load.noisy = true;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.verdict, 'PASS');
  assert.equal(result.validRepeats, 5);
  assert.equal(result.totalRepeats, 6);
  assert.deepEqual(result.perRepeat.map((row) => row.repeat), [2, 3, 4, 5, 6]);
});

test('a strict run exits non-zero unless the verdict is PASS; any invalid window always does', () => {
  assert.equal(exitCodeFor({ allValid: true, strict: true, verdict: 'INCONCLUSIVE' }), 1);
  assert.equal(exitCodeFor({ allValid: true, strict: true, verdict: 'FAIL' }), 1);
  assert.equal(exitCodeFor({ allValid: true, strict: true, verdict: 'PASS' }), 0);
  assert.equal(exitCodeFor({ allValid: false, strict: false, verdict: 'PASS' }), 1);
  assert.equal(exitCodeFor({ allValid: true, strict: false, verdict: 'INCONCLUSIVE' }), 0);
});

test('the paused check separates the measured fresh, paused and playing pages', () => {
  // A diagnostic run's still activity with the heartbeat stopped (task ms/s): fresh 2.9, paused
  // 3.3, playing 46.7. A paused page that read like the playing one must be rejected with margin.
  const asMeasured = (paused) => {
    const repeats = passingRepeats();
    repeats[0].control.control = { pausedActivity: { taskMsPerSec: paused }, freshActivity: { taskMsPerSec: 2.9 } };
    return computeMatchedVerdict(repeats, 5).validRepeats;
  };
  assert.equal(asMeasured(3.3), 5, 'the paused page counts');
  assert.equal(asMeasured(46.7), 4, 'a page still playing does not');
  assert.ok(46.7 - 2.9 > 2 * PAUSED_ACTIVITY_MARGIN_MS_PER_S, 'playing clears the margin at least twice over');
});
