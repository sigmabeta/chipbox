// CPU-profile summaries for `--profile` runs (diagnostic only: the profiler's own sampling
// perturbs the timings, so a profiled run's verdict is not comparable to an unprofiled one).
//
// A CDP `Profiler` profile of the page's main thread is a tree of call frames plus a sample list
// (node id per sample, time delta per sample). The heartbeat's MessageChannel ping-pong keeps the
// thread busy whenever nothing else runs, so "busy" says nothing; instead the summary finds
// stalls: stretches with no heartbeat sample (a frame named in HEARTBEAT_FRAMES on the stack)
// longer than the heartbeat's 8.3 ms gap threshold, and lists the functions with the most self
// time in each. It also lists the window's top non-heartbeat self-time functions overall.

const HEARTBEAT_FRAMES = new Set(['channel.port1.onmessage', 'postPing']);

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

/** Summarises [profile]; stalls longer than [thresholdMs] are listed, longest first. */
export function summarizeProfile(profile, { thresholdMs = 8.3, runLimit = 10, functionLimit = 6 } = {}) {
  const nodes = new Map(profile.nodes.map((node) => [node.id, node]));
  const parents = new Map();
  for (const node of profile.nodes) for (const child of node.children ?? []) parents.set(child, node.id);
  const heartbeatCache = new Map();
  const isHeartbeat = (id) => {
    if (heartbeatCache.has(id)) return heartbeatCache.get(id);
    let result = false;
    for (let at = id; at !== undefined; at = parents.get(at)) {
      if (HEARTBEAT_FRAMES.has(nodes.get(at).callFrame.functionName)) {
        result = true;
        break;
      }
    }
    heartbeatCache.set(id, result);
    return result;
  };
  const total = new Map();
  const stalls = [];
  let stall = null;
  let time = profile.startTime;
  for (let i = 0; i < profile.samples.length; i++) {
    time += profile.timeDeltas[i] ?? 0;
    // A sample's duration is the delta to the next sample.
    const durationMs = (profile.timeDeltas[i + 1] ?? 0) / 1000;
    const id = profile.samples[i];
    if (isHeartbeat(id)) {
      if (stall) stalls.push(stall);
      stall = null;
      continue;
    }
    const name = frameName(nodes.get(id));
    total.set(name, (total.get(name) ?? 0) + durationMs);
    if (!stall) stall = { startMs: (time - profile.startTime) / 1000, durationMs: 0, self: new Map() };
    stall.durationMs += durationMs;
    stall.self.set(name, (stall.self.get(name) ?? 0) + durationMs);
  }
  if (stall) stalls.push(stall);
  const long = stalls
    .filter((candidate) => candidate.durationMs > thresholdMs)
    .sort((a, b) => b.durationMs - a.durationMs);
  return {
    windowMs: Number(((profile.endTime - profile.startTime) / 1000).toFixed(1)),
    nonHeartbeatMs: Number([...total.values()].reduce((sum, ms) => sum + ms, 0).toFixed(1)),
    stallsOverThreshold: long.length,
    thresholdMs,
    topSelf: topSelf(total, 15),
    longestStalls: long.slice(0, runLimit).map((candidate) => ({
      startMs: Number(candidate.startMs.toFixed(1)),
      durationMs: Number(candidate.durationMs.toFixed(2)),
      topSelf: topSelf(candidate.self, functionLimit),
    })),
  };
}

/** Human-readable lines for [summary], prefixed with [label]. */
export function formatProfileSummary(label, summary) {
  const lines = [
    `profile ${label}: window ${summary.windowMs} ms, outside the heartbeat ${summary.nonHeartbeatMs} ms, ` +
      `${summary.stallsOverThreshold} heartbeat stall(s) over ${summary.thresholdMs} ms`,
    `  top self: ${summary.topSelf.slice(0, 8).map((entry) => `${entry.name} ${entry.ms}`).join('; ')}`,
  ];
  for (const run of summary.longestStalls) {
    lines.push(`  stall at +${run.startMs} ms, ${run.durationMs} ms: ` +
      run.topSelf.map((entry) => `${entry.name} ${entry.ms}`).join('; '));
  }
  return lines;
}
