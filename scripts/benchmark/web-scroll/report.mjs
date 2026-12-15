// Compact stdout summary comparing idle vs render windows.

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
    'wall s',
    'xRT',
    'overlap',
    'status',
  ];
  const matrix = rows.map((row) => {
    const metrics = row.window.metrics;
    const render = row.window.render ?? {};
    const status = row.window.valid === false ? 'INVALID' : row.window.valid === true ? 'ok' : '';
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
      render.renderWallSec != null ? fmt(render.renderWallSec, 2) : 'n/a',
      render.realtimeFactor != null ? fmt(render.realtimeFactor, 1) : 'n/a',
      render.overlapFraction != null ? pct(render.overlapFraction) : 'n/a',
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
    `corpus=${results.corpus ?? '(external)'} seconds=${results.options.seconds} repeat=${results.options.repeat} chrome=${results.chrome.browser} commit=${results.git.commit}`,
  );
  lines.push('');
  const rows = [];
  for (const repeat of results.repeats) {
    for (const window of repeat.windows) {
      rows.push({ label: `r${repeat.repeat}-${window.kind}`, window });
    }
  }
  lines.push(table(rows));

  if (results.summary) {
    lines.push('');
    const summaryRows = [];
    for (const kind of ['idle', 'render']) {
      const summary = results.summary[kind];
      if (!summary) continue;
      summaryRows.push(
        `${kind}: mean frames=${fmt(summary.frameCount.mean)} (min ${summary.frameCount.min}, max ${summary.frameCount.max}), mean interval=${fmt(summary.meanIntervalMs)} ms, p50=${fmt(summary.p50Ms)} p95=${fmt(summary.p95Ms)} p99=${fmt(summary.p99Ms)} max=${fmt(summary.maxMs)} ms, ` +
          `over 16.7=${pct(summary.overShare['16.7'])} 33.3=${pct(summary.overShare['33.3'])} 50=${pct(summary.overShare['50'])} 100=${pct(summary.overShare['100'])}, ` +
          `longtasks mean=${fmt(summary.longTaskCountMean, 2)}/${fmt(summary.longTaskTotalMsMean)}ms max=${fmt(summary.longTaskMaxMs)}ms`,
      );
    }
    lines.push(...summaryRows);
  }
  lines.push('');
  lines.push(results.allValid ? 'OVERALL: VALID' : 'OVERALL: INVALID');
  return lines.join('\n');
}
