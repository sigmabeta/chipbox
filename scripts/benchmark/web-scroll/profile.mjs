// CPU-profile summaries for `--profile` runs (diagnostic only: the profiler's own sampling
// perturbs the timings, so a profiled run's verdict is not comparable to an unprofiled one).
//
// A CDP `Profiler` profile of the page's main thread is a tree of call frames plus a sample list
// (node id per sample, time delta per sample). The summary finds the main thread's busy runs:
// consecutive samples that are not `(idle)`, which approximate tasks. For every run longer than
// the heartbeat's 8.3 ms gap threshold it lists the functions with the most self time in that run,
// and it lists the window's top self-time functions overall.

const IDLE = '(idle)';

function frameName(node) {
  const frame = node.callFrame;
  const name = frame.functionName || '(anonymous)';
  if (!frame.url) return name;
  const file = frame.url.split('/').pop().split('?')[0];
  return `${name} ${file}:${frame.lineNumber + 1}`;
}

function topSelf(selfMs, limit) {
  return [...selfMs.entries()]
    .sort((a, b) => b[1] - a[1])
    .slice(0, limit)
    .map(([name, ms]) => ({ name, ms: Number(ms.toFixed(2)) }));
}

/** Summarises [profile]; runs longer than [thresholdMs] are listed, longest first. */
export function summarizeProfile(profile, { thresholdMs = 8.3, runLimit = 10, functionLimit = 6 } = {}) {
  const nodes = new Map(profile.nodes.map((node) => [node.id, node]));
  const total = new Map();
  const runs = [];
  let run = null;
  let time = profile.startTime;
  for (let i = 0; i < profile.samples.length; i++) {
    time += profile.timeDeltas[i] ?? 0;
    // A sample's duration is the delta to the next sample.
    const durationMs = (profile.timeDeltas[i + 1] ?? 0) / 1000;
    const node = nodes.get(profile.samples[i]);
    const name = frameName(node);
    if (name === IDLE) {
      if (run) runs.push(run);
      run = null;
      continue;
    }
    total.set(name, (total.get(name) ?? 0) + durationMs);
    if (!run) run = { startMs: (time - profile.startTime) / 1000, durationMs: 0, self: new Map() };
    run.durationMs += durationMs;
    run.self.set(name, (run.self.get(name) ?? 0) + durationMs);
  }
  if (run) runs.push(run);
  const long = runs
    .filter((candidate) => candidate.durationMs > thresholdMs)
    .sort((a, b) => b.durationMs - a.durationMs);
  return {
    windowMs: Number(((profile.endTime - profile.startTime) / 1000).toFixed(1)),
    busyMs: Number([...total.values()].reduce((sum, ms) => sum + ms, 0).toFixed(1)),
    runsOverThreshold: long.length,
    thresholdMs,
    topSelf: topSelf(total, 15),
    longestRuns: long.slice(0, runLimit).map((candidate) => ({
      startMs: Number(candidate.startMs.toFixed(1)),
      durationMs: Number(candidate.durationMs.toFixed(2)),
      topSelf: topSelf(candidate.self, functionLimit),
    })),
  };
}

/** Human-readable lines for [summary], prefixed with [label]. */
export function formatProfileSummary(label, summary) {
  const lines = [
    `profile ${label}: window ${summary.windowMs} ms, busy ${summary.busyMs} ms, ` +
      `${summary.runsOverThreshold} busy run(s) over ${summary.thresholdMs} ms`,
    `  top self: ${summary.topSelf.slice(0, 8).map((entry) => `${entry.name} ${entry.ms}`).join('; ')}`,
  ];
  for (const run of summary.longestRuns) {
    lines.push(`  run at +${run.startMs} ms, ${run.durationMs} ms: ` +
      run.topSelf.map((entry) => `${entry.name} ${entry.ms}`).join('; '));
  }
  return lines;
}
