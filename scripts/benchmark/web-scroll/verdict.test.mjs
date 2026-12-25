// node --test scripts/benchmark/web-scroll/verdict.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import {
  PAUSED_ACTIVITY_MARGIN_MS_PER_S,
  computeMatchedVerdict,
  exitCodeFor,
  formatMatchedVerdict,
  meanTest,
  playingProblems,
  windowProblems,
} from './verdict.mjs';

// Evidence that a playing window scrolled while the track played from its completed cache: the
// render completed 2 s before the window, the 1 s window ends 60 s into a 200 s track, and
// nothing interrupted playback.
const playingEvidence = () => ({
  playbackStartMs: 1_000,
  renderCompleteAtMs: 57_000,
  windowStartMs: 59_000,
  windowEndMs: 60_000,
  audioSec: 200,
  interruptions: [],
});

const windowOf = ({ gaps = 0, blocked = 0, raf = 0, longTasks = 0, valid = true }) => ({
  valid,
  load: { noisy: false },
  metrics: {
    mainThreadGapMs: { supported: true, over: { 8.3: { count: gaps } }, blockedOver8_3Ms: blocked },
    overMs: { 33.3: { count: raf } },
    longTasks: { supported: true, count: longTasks },
  },
  // Read for playing windows only: the evidence that the track played from the cache.
  playing: playingEvidence(),
  // Read for paused windows only: the paused page's and the fresh page's still activity.
  still: { pausedActivity: { taskMsPerSec: 3.3 }, freshActivity: { taskMsPerSec: 2.9 } },
});

const repeatsOf = (render, playing, extra = {}, paused = playing) => render.map((gaps, index) => ({
  repeat: index + 1,
  render: windowOf({ gaps, blocked: gaps * 2, ...extra }),
  playing: windowOf({ gaps: playing[index], blocked: playing[index] * 2 }),
  paused: windowOf({ gaps: paused[index], blocked: paused[index] * 2 }),
}));

test('fewer than five valid repeats is inconclusive', () => {
  const repeats = repeatsOf([3, 4, 5, 6, 7], [3, 4, 5, 6, 7]);
  repeats[2].playing.valid = false;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.verdict, 'INCONCLUSIVE');
  assert.equal(result.validRepeats, 4);
});

test('equal means pass', () => {
  assert.equal(computeMatchedVerdict(repeatsOf([5, 9, 7, 6, 8], [6, 8, 7, 5, 9]), 5).verdict, 'PASS');
});

test('a render mean within the 1-gap floor of the playing baseline passes; beyond it with no spread fails', () => {
  assert.equal(computeMatchedVerdict(repeatsOf([6, 6, 6, 6, 6], [5, 5, 5, 5, 5]), 5).verdict, 'PASS');
  const result = computeMatchedVerdict(repeatsOf([8, 8, 8, 8, 8], [5, 5, 5, 5, 5]), 5);
  assert.equal(result.verdict, 'FAIL');
  assert.equal(result.gaps.baselineMean, 5);
  assert.equal(result.gaps.standardError, 0);
  assert.equal(result.gaps.allowance, 1);
});

test('the render windows are compared with the playing windows, not the paused ones', () => {
  // Render 8 gaps; playing 5 (render worse beyond the 1-gap floor) and paused 8.
  const worse = computeMatchedVerdict(repeatsOf([8, 8, 8, 8, 8], [5, 5, 5, 5, 5], {}, [8, 8, 8, 8, 8]), 5);
  assert.equal(worse.verdict, 'FAIL');
  // Render 8 gaps; playing 8 and paused 0: the paused gap would fail, the playing baseline passes.
  const asPlaying = computeMatchedVerdict(repeatsOf([8, 8, 8, 8, 8], [8, 8, 8, 8, 8], {}, [0, 0, 0, 0, 0]), 5);
  assert.equal(asPlaying.verdict, 'PASS');
  assert.equal(asPlaying.paused.gaps.pass, false, 'the paused comparison is still reported');
});

test('the allowance grows to 2 x SE of the difference of the means', () => {
  // render 2..14 and baseline 0..12 in steps of 3: each sample variance is 90 / 4 = 22.5, so
  // SE = sqrt(22.5/5 + 22.5/5) = 3.
  const t = meanTest([2, 5, 8, 11, 14], [0, 3, 6, 9, 12], 1);
  assert.ok(Math.abs(t.standardError - Math.sqrt(22.5 / 5 + 22.5 / 5)) < 1e-9);
  assert.equal(t.allowance, 2 * t.standardError);
  assert.equal(t.pass, true);
});

test('the floor scales with the window: 2 gaps and 10 ms for 10 s, 0.2 gaps and 1 ms for 1 s', () => {
  const result = computeMatchedVerdict(repeatsOf([7, 7, 7, 7, 7], [5, 5, 5, 5, 5]), 10);
  assert.equal(result.gaps.floor, 2);
  assert.equal(result.blocked.floor, 10);
  assert.equal(result.verdict, 'PASS');
  const short = computeMatchedVerdict(repeatsOf([5, 5, 5, 5, 5], [5, 5, 5, 5, 5]), 1);
  assert.ok(Math.abs(short.gaps.floor - 0.2) < 1e-9);
  assert.ok(Math.abs(short.blocked.floor - 1) < 1e-9);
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

test('a noisy render or playing window does not count', () => {
  for (const kind of ['render', 'playing']) {
    const repeats = passingRepeats();
    repeats[1][kind].load.noisy = true;
    const result = computeMatchedVerdict(repeats, 5);
    assert.equal(result.verdict, 'INCONCLUSIVE', kind);
    assert.equal(result.validRepeats, 4, kind);
    assert.match(result.invalid[0].problems.join(), new RegExp(`${kind}: .*noisy`), kind);
  }
});

test('a window without long-task or heartbeat observation does not count', () => {
  for (const [kind, field] of [['render', 'longTasks'], ['playing', 'longTasks'], ['render', 'mainThreadGapMs'], ['playing', 'mainThreadGapMs']]) {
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
    strip(again[2].playing);
    assert.equal(computeMatchedVerdict(again, 5).validRepeats, 4);
  }
});

test('a missing playing window makes the repeat invalid', () => {
  const repeats = passingRepeats();
  delete repeats[0].playing;
  const result = computeMatchedVerdict(repeats, 5);
  assert.equal(result.validRepeats, 4);
  assert.match(result.invalid[0].problems.join(), /playing: no playing window/);
});

test('a playing window counts only while the track plays from its completed cache', () => {
  const cases = {
    'render not complete': (e) => { e.renderCompleteAtMs = null; },
    'render completed after the window started': (e) => { e.renderCompleteAtMs = e.windowStartMs + 1; },
    'track ended before the window did': (e) => { e.audioSec = 58; },
    'track length unknown': (e) => { e.audioSec = null; },
    'playback interrupted': (e) => { e.interruptions = ['PlayerStatusViewModel action: PlayPauseClicked']; },
    'evidence missing': (e) => { for (const key of Object.keys(e)) delete e[key]; },
  };
  for (const [name, spoil] of Object.entries(cases)) {
    const repeats = passingRepeats();
    spoil(repeats[2].playing.playing);
    const result = computeMatchedVerdict(repeats, 5);
    assert.equal(result.validRepeats, 4, name);
    assert.match(result.invalid[0].problems.join(), /playing: /, name);
  }
  assert.deepEqual(playingProblems(playingEvidence()), []);
  assert.match(playingProblems(undefined).join(), /not recorded/);
  // The track ending exactly as the window ends still counts.
  assert.deepEqual(playingProblems({ ...playingEvidence(), audioSec: 59 }), []);
});

test('the paused-activity rule reads paused windows only, never the playing baseline', () => {
  const repeats = passingRepeats();
  for (const repeat of repeats) {
    // A playing page does playback work: that must not invalidate the baseline.
    repeat.playing.still = { pausedActivity: { taskMsPerSec: 46.7 }, freshActivity: { taskMsPerSec: 2.9 } };
    delete repeat.render.still;
  }
  assert.equal(computeMatchedVerdict(repeats, 5).verdict, 'PASS');
  assert.deepEqual(windowProblems(repeats[0].playing, 'playing'), []);
  assert.match(windowProblems(repeats[0].playing, 'paused').join(), /paused page still did work/);
});

test('a paused window whose page still did playback work is flagged, but only as information', () => {
  const busy = passingRepeats();
  busy[3].paused.still.pausedActivity.taskMsPerSec = 2.9 + PAUSED_ACTIVITY_MARGIN_MS_PER_S + 1;
  const result = computeMatchedVerdict(busy, 5);
  assert.equal(result.validRepeats, 5);
  assert.equal(result.verdict, 'PASS');
  assert.equal(result.paused.repeats, 4);
  assert.match(result.paused.notCounted[0].problems.join(), /paused page still did work/);
  const within = passingRepeats();
  within[3].paused.still.pausedActivity.taskMsPerSec = 2.9 + PAUSED_ACTIVITY_MARGIN_MS_PER_S;
  assert.deepEqual(windowProblems(within[3].paused, 'paused'), []);
  const unmeasured = passingRepeats();
  delete unmeasured[3].paused.still;
  assert.match(windowProblems(unmeasured[3].paused, 'paused').join(), /still activity not measured/);
});

test('paused windows never change the verdict', () => {
  const baseline = computeMatchedVerdict(passingRepeats(), 5);
  for (const spoil of [
    (repeat) => { delete repeat.paused; },
    (repeat) => { repeat.paused.valid = false; },
    (repeat) => { repeat.paused.load.noisy = true; },
    (repeat) => { repeat.paused.metrics.mainThreadGapMs.over['8.3'].count = 1000; },
  ]) {
    const repeats = passingRepeats();
    for (const repeat of repeats) spoil(repeat);
    const result = computeMatchedVerdict(repeats, 5);
    assert.equal(result.verdict, baseline.verdict);
    assert.equal(result.validRepeats, baseline.validRepeats);
    assert.deepEqual(result.gaps, baseline.gaps);
    assert.deepEqual(result.blocked, baseline.blocked);
  }
  const lines = formatMatchedVerdict(computeMatchedVerdict(passingRepeats(), 5), true).join('\n');
  assert.match(lines, /paused .*information only/);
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
  assert.equal(exitCodeFor({ allValid: true, strict: false, verdict: 'FAIL' }), 0);
});

test('the paused check separates the measured fresh, paused and playing pages', () => {
  // A diagnostic run's still activity with the heartbeat stopped (task ms/s): fresh 2.9, paused
  // 3.3, playing 46.7. A paused page that read like the playing one must be rejected with margin.
  const asMeasured = (paused) => {
    const window = windowOf({});
    window.still = { pausedActivity: { taskMsPerSec: paused }, freshActivity: { taskMsPerSec: 2.9 } };
    return windowProblems(window, 'paused').length;
  };
  assert.equal(asMeasured(3.3), 0, 'the paused page counts');
  assert.equal(asMeasured(46.7), 1, 'a page still playing does not');
  assert.ok(46.7 - 2.9 > 2 * PAUSED_ACTIVITY_MARGIN_MS_PER_S, 'playing clears the margin at least twice over');
});
