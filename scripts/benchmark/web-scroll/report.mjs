// Compact stdout summary: every window, the old per-repeat line (information only) and the
// matched-baseline verdict (render against playing from the cache; paused as information).
import { formatMatchedVerdict } from './verdict.mjs';

function fmt(value, digits = 1) {
  if (value == null || !Number.isFinite(value)) return 'n/a';
  return Number(value).toFixed(digits);
}

function pct(value) {
  if (value == null || !Number.isFinite(value)) return 'n/a';
  return `${(value * 100).toFixed(1)}%`;
}

function table(rows) {
  const headers = [
    'window',
    'frames',
    'mean',
    'p50',
    'p95',
    'p99',
    'max',
    '>16.7',
    '>33.3',
    '>50',
    '>100',
    'LT n',
    'LT ms',
    'LT max',
    'ID n',
    'ID p50',
    'ID p95',
    'ID p99',
    'ID max',
    'g>8.3',
    'g>16.7',
    'g>33.3',
    'g>50',
    'blk ms',
    'gap p50',
    'gap p95',
    'gap p99',
    'gap max',
    '120Hz n',
    '120Hz %',
    'wall s',
    'xRT',
    'overlap',
    'load1 s/e',
    'old chk',
    'status',
  ];
  const matrix = rows.map((row) => {
    const metrics = row.window.metrics;
    const render = row.window.render ?? {};
    const load = row.window.load ?? {};
    const input = metrics.inputDelayMs ?? {};
    const gap = metrics.mainThreadGapMs ?? {};
    const gapOver = gap.over ?? {};
    const derived = metrics.derived120Hz ?? {};
    let status = row.window.valid === false ? 'INVALID' : row.window.valid === true ? 'ok' : '';
    // Paused windows are information only: "not usable" never makes the run invalid.
    if (row.window.kind === 'paused') status = row.window.valid === true ? 'ok (info)' : 'not usable (info)';
    if (load.noisy) status = status ? `${status} NOISY` : 'NOISY';
    const loadCell =
      load.oneMinuteStart != null && load.oneMinuteEnd != null
        ? `${fmt(load.oneMinuteStart, 2)}/${fmt(load.oneMinuteEnd, 2)}`
        : 'n/a';
    const strictCell = render.strict?.verdict ? `(${render.strict.verdict})` : 'n/a';
    return [
      row.label,
      String(metrics.frameCount),
      fmt(metrics.frameIntervalsMs.mean),
      fmt(metrics.frameIntervalsMs.p50),
      fmt(metrics.frameIntervalsMs.p95),
      fmt(metrics.frameIntervalsMs.p99),
      fmt(metrics.frameIntervalsMs.max),
      pct(metrics.overMs['16.7']?.share),
      pct(metrics.overMs['33.3']?.share),
      pct(metrics.overMs['50']?.share),
      pct(metrics.overMs['100']?.share),
      String(metrics.longTasks.count),
      fmt(metrics.longTasks.totalMs),
      fmt(metrics.longTasks.maxMs),
      String(input.count ?? 'n/a'),
      fmt(input.p50),
      fmt(input.p95),
      fmt(input.p99),
      fmt(input.max),
      String(gapOver['8.3']?.count ?? 'n/a'),
      String(gapOver['16.7']?.count ?? 'n/a'),
      String(gapOver['33.3']?.count ?? 'n/a'),
      String(gapOver['50']?.count ?? 'n/a'),
      fmt(gap.blockedOver8_3Ms),
      fmt(gap.p50),
      fmt(gap.p95),
      fmt(gap.p99),
      fmt(gap.max),
      String(derived.missedSlots ?? 'n/a'),
      pct(derived.missedShare),
      render.renderWallSec != null ? fmt(render.renderWallSec, 2) : 'n/a',
      render.realtimeFactor != null ? fmt(render.realtimeFactor, 1) : 'n/a',
      render.overlapFraction != null ? pct(render.overlapFraction) : 'n/a',
      loadCell,
      strictCell,
      status,
    ];
  });
  const widths = headers.map((header, column) =>
    Math.max(header.length, ...matrix.map((row) => row[column].length), 1),
  );
  const line = (cells) => cells.map((cell, index) => cell.padEnd(widths[index])).join('  ').trimEnd();
  return [line(headers), line(widths.map((width) => '-'.repeat(width))), ...matrix.map(line)].join('\n');
}

export function formatReport(results) {
  const lines = [];
  lines.push(
    `web-scroll ${results.label}: track "${results.track.title}" (id=${results.track.id}, ext=${results.track.extension}, ${(results.track.trackLengthMs / 1000).toFixed(1)}s) index=${results.track.index}`,
  );
  lines.push(
    `corpus=${results.corpus ?? '(external)'} seconds=${results.options.seconds} repeat=${results.options.repeat} cpu-throttle=${results.options.cpuThrottle ?? 1} strict=${results.options.strict ? 'on' : 'off'} chrome=${results.chrome.browser} commit=${results.git.commit}`,
  );
  lines.push('');
  const rows = [];
  for (const repeat of results.repeats) {
    for (const window of repeat.windows) {
      rows.push({ label: `r${repeat.repeat}-${window.kind}`, window });
    }
  }
  lines.push(table(rows));
  for (const row of rows) {
    const strict = row.window.render?.strict;
    if (!strict) continue;
    const parts = strict.checks.map((check) => {
      if (check.name === 'rAF intervals over 33.3 ms') {
        return `${check.pass ? 'ok' : 'FAIL'} rAF>33.3ms=${check.actual} (max ${check.expected})`;
      }
      if (check.name === 'long tasks') {
        return `${check.pass ? 'ok' : 'FAIL'} longtasks=${check.actual} (max ${check.expected})`;
      }
      return `${check.pass ? 'ok' : 'FAIL'} gaps>8.3ms render=${check.actual} idle=${check.idle} allowed=${fmt(check.allowed, 2)} (tolerance ${fmt(check.toleranceGaps, 2)})`;
    });
    lines.push(
      `old per-repeat check, information only, ${row.label}: ${strict.verdict} vs the top-of-list idle window (tolerance ${strict.toleranceGapsPer5s} gap per 5 s = ${fmt(strict.toleranceGaps, 2)} gaps for ${results.options.seconds}s; ${parts.join('; ')})`,
    );
  }
  const noisyRows = rows.filter((row) => row.window.load?.noisy);
  if (noisyRows.length > 0) {
    const sample = noisyRows[0].window.load;
    lines.push(
      `NOISY: ${noisyRows.map((row) => row.label).join(', ')} had 1-minute load average above half the core count (${sample.halfCoreCount} of ${sample.cores} cores)`,
    );
  }

  if (results.summary) {
    lines.push('');
    const summaryRows = [];
    for (const kind of ['idle', 'render', 'playing', 'paused']) {
      const summary = results.summary[kind];
      if (!summary) continue;
      summaryRows.push(
        `${kind === 'playing' ? 'playing (baseline)' : kind === 'paused' ? 'paused (information)' : kind}: mean frames=${fmt(summary.frameCount.mean)} (min ${summary.frameCount.min}, max ${summary.frameCount.max}), mean interval=${fmt(summary.meanIntervalMs)} ms, p50=${fmt(summary.p50Ms)} p95=${fmt(summary.p95Ms)} p99=${fmt(summary.p99Ms)} max=${fmt(summary.maxMs)} ms, ` +
          `over 16.7=${pct(summary.overShare['16.7'])} 33.3=${pct(summary.overShare['33.3'])} 50=${pct(summary.overShare['50'])} 100=${pct(summary.overShare['100'])}, ` +
          `longtasks mean=${fmt(summary.longTaskCountMean, 2)}/${fmt(summary.longTaskTotalMsMean)}ms max=${fmt(summary.longTaskMaxMs)}ms, ` +
          `input delay n=${fmt(summary.inputDelayCountMean, 1)} p50=${fmt(summary.inputDelayP50Ms)} p95=${fmt(summary.inputDelayP95Ms)} p99=${fmt(summary.inputDelayP99Ms)} max=${fmt(summary.inputDelayMaxMs)} ms, ` +
          `gaps>8.3=${fmt(summary.gapOverCountMean?.['8.3'], 1)} blocked=${fmt(summary.gapBlockedOver8_3Ms)}ms gap p50=${fmt(summary.gapP50Ms)} p95=${fmt(summary.gapP95Ms)} p99=${fmt(summary.gapP99Ms)} max=${fmt(summary.gapMaxMs)}ms, ` +
          `120Hz missed (derived)=${fmt(summary.missed120HzSlotsMean, 1)} (${pct(summary.missed120HzShare)})`,
      );
    }
    lines.push(...summaryRows);
  }
  if (results.strict) {
    const old = results.strict.oldPerRepeat;
    if (old) {
      lines.push(
        `old per-repeat check (information only): ${old.allPass ? 'PASS' : 'FAIL'} in every repeat vs the top-of-list idle window (tolerance ${old.toleranceGapsPer5s} gap per 5 s)`,
      );
    }
    if (results.strict.matched) {
      lines.push('');
      lines.push(...formatMatchedVerdict(results.strict.matched, results.strict.enabled));
    }
  }
  lines.push('');
  lines.push(results.allValid ? 'OVERALL: VALID' : 'OVERALL: INVALID');
  return lines.join('\n');
}
