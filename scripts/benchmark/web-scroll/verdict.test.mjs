// node --test scripts/benchmark/web-scroll/verdict.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { computeMatchedVerdict, meanTest } from './verdict.mjs';

const windowOf = ({ gaps = 0, blocked = 0, raf = 0, longTasks = 0, valid = true }) => ({
  valid,
  metrics: {
    mainThreadGapMs: { over: { 8.3: { count: gaps } }, blockedOver8_3Ms: blocked },
    overMs: { 33.3: { count: raf } },
    longTasks: { count: longTasks },
  },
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
  // render 2..14 (var 25), control 0..12 (var 25): SE = sqrt(25/5 + 25/5) = sqrt(10).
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
