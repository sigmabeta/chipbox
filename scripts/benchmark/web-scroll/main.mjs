// Headless-Chrome scroll benchmark for the Chipbox web app.
//
// The app draws its UI to a Skia canvas, so there are no DOM rows: the driver navigates
// by deep link (/library/tracks), scrolls with CDP mouseWheel events, and starts playback
// by clicking a track row at a known list coordinate. Metrics come from in-page
// requestAnimationFrame + PerformanceObserver instrumentation and from the app's own
// console logs ("Cache miss ...", "Cache write complete ...").
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  CdpConnection,
  fetchJson,
  launchChrome,
  openPage,
  sleep,
} from './cdp.mjs';
import {
  INSTRUMENTATION_SOURCE,
  aggregateWindows,
  computeWindowMetrics,
} from './instrumentation.mjs';
import { formatReport } from './report.mjs';
import { formatProfileSummary, summarizeProfile } from './profile.mjs';

// Layout constants derived from the fixed viewport (1280x800, deviceScaleFactor 1) and
// the Material list geometry: row pitch 56 CSS px, first track row top at y=132
// (top bar + list padding + the shuffle-all CTA).
const PAGE_SIZE = 100;
const ROW_PITCH_PX = 56;
const ROW_TOP0_PX = 132;
const ROW_CENTER0_PX = ROW_TOP0_PX + ROW_PITCH_PX / 2;
const CLICK_X = 640;
const WHEEL_X = 640;
const WHEEL_Y = 400;
const SCROLL_TICK_MS = 40;
// `--profile`: CPU sampling interval for the page's main thread, in microseconds.
const PROFILE_SAMPLING_US = 200;
const SCROLL_STEP_PX = 100;
const MIN_LIST_TOP_PX = 132;
const LIST_BOTTOM_PADDING_PX = 16;
const MAX_ATTEMPTS_PER_REPEAT = 3;

const TRACK_CLICKED_RE = /TrackClicked\(position=(\d+), trackId=(\d+)\)/;
const CACHE_MISS_RE = /Cache miss for (.*); starting render-ahead\./;
const CACHE_COMPLETE_RE = /Cache write complete for (.*): (\d+) frames \(([\d.]+)s audio\) in ([\d.]+)s \(([\d.]+)x realtime\)\./;

class RetryableError extends Error {}

function parseArgs(argv) {
  const opts = {
    url: '',
    out: '',
    corpus: '',
    trackExt: 'miniusf',
    trackId: null,
    cpuThrottle: 1,
    seconds: 5,
    strict: false,
    profile: false,
    playingControl: false,
    repeat: 1,
    label: 'default',
    chromeBin: process.env.CHROME_BIN || '',
    tmpDir: '',
    gitCommit: '',
    gitBranch: '',
    renderTimeoutSec: 120,
    waitHealth: false,
    serverPid: 0,
    viewportWidth: 1280,
    viewportHeight: 800,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    const next = () => {
      if (i + 1 >= argv.length) throw new Error(`missing value for ${arg}`);
      return argv[++i];
    };
    switch (arg) {
      case '--url':
        opts.url = next();
        break;
      case '--out':
        opts.out = next();
        break;
      case '--corpus':
        opts.corpus = next();
        break;
      case '--track-ext':
        opts.trackExt = next();
        break;
      case '--track-id': {
        const value = next();
        if (!/^\d+$/.test(value) || Number.parseInt(value, 10) < 1) {
          throw new Error(`--track-id must be a positive integer (got "${value}")`);
        }
        opts.trackId = Number.parseInt(value, 10);
        break;
      }
      case '--cpu-throttle':
        opts.cpuThrottle = Number(next());
        break;
      case '--strict':
        opts.strict = true;
        break;
      case '--profile':
        opts.profile = true;
        break;
      case '--playing-control':
        opts.playingControl = true;
        break;
      case '--seconds':
        opts.seconds = Number(next());
        break;
      case '--repeat':
        opts.repeat = Number.parseInt(next(), 10);
        break;
      case '--label':
        opts.label = next();
        break;
      case '--chrome-bin':
        opts.chromeBin = next();
        break;
      case '--tmp-dir':
        opts.tmpDir = next();
        break;
      case '--git-commit':
        opts.gitCommit = next();
        break;
      case '--git-branch':
        opts.gitBranch = next();
        break;
      case '--render-timeout':
        opts.renderTimeoutSec = Number(next());
        break;
      case '--wait-health':
        opts.waitHealth = true;
        break;
      case '--server-pid':
        opts.serverPid = Number.parseInt(next(), 10);
        break;
      case '--viewport': {
        const value = next();
        const [width, height] = value.split('x').map((part) => Number.parseInt(part, 10));
        opts.viewportWidth = width;
        opts.viewportHeight = height;
        break;
      }
      default:
        throw new Error(`unknown argument: ${arg}`);
    }
  }
  if (!opts.out) throw new Error('--out is required');
  if (!opts.url) throw new Error('--url is required');
  if (!opts.tmpDir) throw new Error('--tmp-dir is required');
  if (!Number.isFinite(opts.cpuThrottle) || opts.cpuThrottle < 1) {
    throw new Error('--cpu-throttle must be a number >= 1');
  }
  if (!Number.isFinite(opts.seconds) || opts.seconds <= 0) throw new Error('--seconds must be positive');
  if (!Number.isInteger(opts.repeat) || opts.repeat < 1) throw new Error('--repeat must be a positive integer');
  if (!Number.isFinite(opts.renderTimeoutSec) || opts.renderTimeoutSec <= 0) {
    throw new Error('--render-timeout must be positive');
  }
  if (!opts.chromeBin) throw new Error('CHROME_BIN is not set');
  if (!fs.existsSync(opts.chromeBin)) throw new Error(`CHROME_BIN not found: ${opts.chromeBin}`);
  return opts;
}

function clamp(value, min, max) {
  return Math.max(min, Math.min(max, value));
}

function computeStrictVerdict(idleMetrics, renderMetrics, seconds) {
  const tolerancePer5s = 1;
  const toleranceGaps = (seconds / 5) * tolerancePer5s;
  const renderRafOver333 = renderMetrics.overMs['33.3']?.count ?? 0;
  const renderLongTasks = renderMetrics.longTasks.count ?? 0;
  const idleGapsOver83 = idleMetrics.mainThreadGapMs.over['8.3']?.count ?? 0;
  const renderGapsOver83 = renderMetrics.mainThreadGapMs.over['8.3']?.count ?? 0;
  const allowedRenderGaps = idleGapsOver83 + toleranceGaps;
  const checks = [
    {
      name: 'rAF intervals over 33.3 ms',
      pass: renderRafOver333 === 0,
      actual: renderRafOver333,
      expected: 0,
    },
    {
      name: 'long tasks',
      pass: renderLongTasks === 0,
      actual: renderLongTasks,
      expected: 0,
    },
    {
      name: 'main-thread gaps over 8.3 ms',
      pass: renderGapsOver83 <= allowedRenderGaps + 1e-9,
      actual: renderGapsOver83,
      idle: idleGapsOver83,
      toleranceGaps,
      allowed: allowedRenderGaps,
    },
  ];
  return {
    verdict: checks.every((check) => check.pass) ? 'PASS' : 'FAIL',
    toleranceGapsPer5s: tolerancePer5s,
    toleranceGaps,
    checks,
  };
}

function formatConsoleArgs(args) {
  return (args || [])
    .map((arg) => {
      if (arg.value !== undefined) {
        return typeof arg.value === 'string' ? arg.value : JSON.stringify(arg.value);
      }
      if (arg.unserializableValue !== undefined) return String(arg.unserializableValue);
      if (arg.description !== undefined) return String(arg.description);
      return String(arg.type ?? '');
    })
    .join(' ');
}

function registerForExt(track, wanted) {
  const ext = String(track.extension || '').toLowerCase();
  const target = wanted.toLowerCase().replace(/^\./, '');
  return ext === target || ext.endsWith(target);
}

function pickTargetTrackById(tracks, trackId) {
  const index = tracks.findIndex((track) => Number(track.id) === trackId);
  if (index < 0) {
    throw new Error(`no track with id ${trackId} in the catalog`);
  }
  return { track: tracks[index], index };
}

function pickTargetTrack(tracks, wantedExt) {
  const target = wantedExt.toLowerCase().replace(/^\./, '');
  const exts = new Set(tracks.map((track) => track.extension));
  let matches = tracks
    .map((track, index) => ({ track, index }))
    .filter(({ track }) => String(track.extension || '').toLowerCase() === target);
  if (matches.length === 0) {
    // Family aliases such as "gsf" -> minigsf / "usf" -> miniusf when there is no exact match.
    matches = tracks
      .map((track, index) => ({ track, index }))
      .filter(({ track }) => registerForExt(track, target));
  }
  if (matches.length === 0) {
    throw new Error(
      `no track with extension "${wantedExt}" in the catalog; available: ${[...exts].sort().join(', ')}`,
    );
  }
  matches.sort((a, b) => {
    const byLength = (b.track.trackLengthMs || 0) - (a.track.trackLengthMs || 0);
    if (byLength !== 0) return byLength;
    return String(a.track.title).localeCompare(String(b.track.title));
  });
  return matches[0];
}

async function evaluateJson(session, expression) {
  const response = await session.send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true,
  });
  if (response.exceptionDetails) {
    const details = response.exceptionDetails;
    throw new Error(`page evaluate failed: ${details.exception?.description ?? details.text ?? expression}`);
  }
  const value = response.result?.value;
  if (value === undefined) return undefined;
  if (typeof value === 'string') {
    try {
      return JSON.parse(value);
    } catch {
      return value;
    }
  }
  return value;
}

async function evaluateValue(session, expression) {
  const response = await session.send('Runtime.evaluate', {
    expression,
    returnByValue: true,
    awaitPromise: true,
  });
  if (response.exceptionDetails) {
    const details = response.exceptionDetails;
    throw new Error(`page evaluate failed: ${details.exception?.description ?? details.text ?? expression}`);
  }
  return response.result?.value;
}

async function screenshot(session, filePath) {
  const { data } = await session.send('Page.captureScreenshot', { format: 'png' });
  const buffer = Buffer.from(data, 'base64');
  if (filePath) fs.writeFileSync(filePath, buffer);
  return {
    file: filePath ? path.basename(filePath) : null,
    bytes: buffer.length,
    sha256: crypto.createHash('sha256').update(buffer).digest('hex'),
  };
}

async function dispatchWheel(session, deltaY) {
  await session.send('Input.dispatchMouseEvent', {
    type: 'mouseWheel',
    x: WHEEL_X,
    y: WHEEL_Y,
    deltaX: 0,
    deltaY,
  });
}

async function wheelScrollBy(session, totalDelta, { chunk = 120, intervalMs = 10 } = {}) {
  if (totalDelta === 0) return;
  const sign = Math.sign(totalDelta);
  let remaining = Math.abs(totalDelta);
  while (remaining > 0) {
    const step = Math.min(chunk, remaining);
    await dispatchWheel(session, sign * step);
    remaining -= step;
    if (remaining > 0 && intervalMs > 0) await sleep(intervalMs);
  }
}

async function clickAt(session, x, y) {
  await session.send('Input.dispatchMouseEvent', {
    type: 'mousePressed',
    x,
    y,
    button: 'left',
    clickCount: 1,
  });
  await session.send('Input.dispatchMouseEvent', {
    type: 'mouseReleased',
    x,
    y,
    button: 'left',
    clickCount: 1,
  });
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const baseUrl = opts.url.replace(/\/+$/, '');
  const origin = new URL(baseUrl).origin;
  fs.mkdirSync(opts.out, { recursive: true });

  const runStartMs = Date.now();
  const consoleEvents = [];
  const networkEvents = [];
  const consoleLogPath = path.join(opts.out, 'console.log');
  const consoleFd = fs.openSync(consoleLogPath, 'w');
  let consoleClosed = false;
  const writeConsoleLine = (kind, text) => {
    if (consoleClosed) return;
    const elapsed = Date.now() - runStartMs;
    try {
      fs.writeSync(consoleFd, `[+${String(elapsed).padStart(7, ' ')}ms] ${kind}: ${text}\n`);
    } catch {
      // Best-effort log.
    }
  };
  const recordConsole = (kind, text) => {
    const event = { time: Date.now(), kind, text };
    consoleEvents.push(event);
    writeConsoleLine(kind, text);
  };

  function findConsole(predicate, fromIndex) {
    for (let i = fromIndex; i < consoleEvents.length; i++) {
      if (predicate(consoleEvents[i])) return { event: consoleEvents[i], index: i };
    }
    return null;
  }

  function recentConsoleErrors(fromIndex = 0, limit = 20) {
    return consoleEvents
      .slice(fromIndex)
      .filter(
        (event) =>
          event.kind === 'exception' ||
          event.kind === 'browser-error' ||
          event.kind === 'error' ||
          /\b(error|exception|unsupported|failed to)\b/i.test(event.text),
      )
      .filter((event) => !/WebGL: INVALID_ENUM|GL Driver Message|Telemetry is not configured/.test(event.text))
      .slice(-limit)
      .map((event) => ({ time: new Date(event.time).toISOString(), kind: event.kind, text: event.text }));
  }

  async function waitForConsole(predicate, fromIndex, timeoutMs, label, { failOnError = false } = {}) {
    const deadline = Date.now() + timeoutMs;
    while (true) {
      const found = findConsole(predicate, fromIndex);
      if (found) return found;
      if (failOnError) {
        const errorEvent = findConsole(
          (event) => event.kind === 'exception' || event.kind === 'browser-error' || event.kind === 'error',
          fromIndex,
        );
        if (errorEvent) {
          const errors = recentConsoleErrors(fromIndex, 5);
          throw new Error(
            `console error waiting for ${label}: ${errors.map((entry) => `${entry.kind}: ${entry.text}`).join(' | ').slice(0, 1000)}`,
          );
        }
      }
      if (Date.now() >= deadline) {
        const errors = recentConsoleErrors(fromIndex, 5);
        const suffix =
          errors.length > 0
            ? `; recent console errors: ${errors.map((entry) => `${entry.kind}: ${entry.text}`).join(' | ').slice(0, 1000)}`
            : '';
        throw new Error(`timed out waiting for console: ${label}${suffix}`);
      }
      await sleep(25);
    }
  }

  async function waitFor(fn, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    while (Date.now() < deadline) {
      try {
        const value = await fn();
        if (value) return value;
      } catch (err) {
        lastError = err;
      }
      await sleep(75);
    }
    const suffix = lastError ? ` (${lastError.message})` : '';
    throw new Error(`timed out waiting for ${label}${suffix}`);
  }

  async function waitForHealth() {
    const deadline = Date.now() + 180000;
    let lastError = null;
    while (true) {
      if (opts.serverPid) {
        try {
          process.kill(opts.serverPid, 0);
        } catch {
          throw new Error(
            `server process ${opts.serverPid} exited before /api/health became ready${lastError ? ` (${lastError.message})` : ''}`,
          );
        }
      }
      try {
        const body = await fetchJson(`${baseUrl}/api/health`, 3000);
        if (body.state?.status === 'complete') return body;
        if (body.state?.status === 'failed') {
          throw new Error(`server scan failed: ${JSON.stringify(body.state)}`);
        }
      } catch (err) {
        if (String(err.message).includes('server scan failed')) throw err;
        lastError = err;
      }
      if (Date.now() >= deadline) {
        throw new Error(
          `timed out waiting for server scan to complete${lastError ? ` (${lastError.message})` : ''}`,
        );
      }
      await sleep(200);
    }
  }

  const results = {
    schemaVersion: 1,
    tool: 'scripts/benchmark/web-scroll.sh',
    label: opts.label,
    generatedAt: new Date().toISOString(),
    chrome: null,
    viewport: { width: opts.viewportWidth, height: opts.viewportHeight, deviceScaleFactor: 1 },
    corpus: opts.corpus || null,
    track: null,
    options: {
      trackExt: opts.trackId != null ? null : opts.trackExt,
      trackId: opts.trackId,
      cpuThrottle: opts.cpuThrottle,
      strict: opts.strict,
      seconds: opts.seconds,
      repeat: opts.repeat,
      url: baseUrl,
      renderTimeoutSeconds: opts.renderTimeoutSec,
      scrollTickMs: SCROLL_TICK_MS,
      scrollStepPx: SCROLL_STEP_PX,
      listRowPitchPx: ROW_PITCH_PX,
    },
    git: { commit: opts.gitCommit || null, branch: opts.gitBranch || null },
    windows: [],
    repeats: [],
    summary: null,
    allValid: false,
  };

  let chrome = null;
  let cdp = null;
  let session = null;
  let cleanedUp = false;
  let resultsWritten = false;

  const writeResults = (extra = {}) => {
    results.allValid = extra.allValid ?? results.allValid;
    if (extra.error) results.error = extra.error;
    const target = path.join(opts.out, 'results.json');
    fs.writeFileSync(target, `${JSON.stringify(results, null, 2)}\n`);
    resultsWritten = true;
  };

  const cleanup = async () => {
    if (cleanedUp) return;
    cleanedUp = true;
    try {
      cdp?.close();
    } catch {
      // ignore
    }
    try {
      await chrome?.stop();
    } catch (err) {
      console.error(`chrome cleanup: ${err.message}`);
    }
    try {
      fs.rmSync(path.join(opts.tmpDir, 'chrome.pid'), { force: true });
    } catch {
      // ignore
    }
    try {
      if (!consoleClosed) {
        fs.closeSync(consoleFd);
        consoleClosed = true;
      }
    } catch {
      // ignore
    }
  };

  process.once('SIGINT', async () => {
    console.error('web-scroll: interrupted');
    try {
      writeResults({ error: 'interrupted', allValid: false });
    } catch {
      // ignore
    }
    await cleanup();
    process.exit(130);
  });
  process.once('SIGTERM', async () => {
    console.error('web-scroll: terminated');
    try {
      writeResults({ error: 'terminated', allValid: false });
    } catch {
      // ignore
    }
    await cleanup();
    process.exit(143);
  });

  try {
    if (opts.waitHealth) {
      const health = await waitForHealth();
      results.serverHealth = health;
      console.log(
        `server ready: games=${health.games} tracks=${health.tracks} scan=${health.state.status}`,
      );
    }

    const catalogResponse = await fetch(`${baseUrl}/api/tracks`);
    if (!catalogResponse.ok) {
      throw new Error(`GET /api/tracks failed: HTTP ${catalogResponse.status}`);
    }
    const tracks = await catalogResponse.json();
    if (!Array.isArray(tracks) || tracks.length === 0) {
      throw new Error('catalog has no tracks; check --corpus');
    }
    const picked =
      opts.trackId != null ? pickTargetTrackById(tracks, opts.trackId) : pickTargetTrack(tracks, opts.trackExt);
    const target = picked.track;
    results.track = {
      id: target.id,
      title: target.title,
      extension: target.extension,
      trackLengthMs: target.trackLengthMs ?? null,
      trackNumber: target.trackNumber ?? 0,
      gameId: target.gameId ?? null,
      index: picked.index,
    };
    const totalPages = Math.ceil(tracks.length / PAGE_SIZE);
    // Preload enough pages to cover the target row plus a long scrollable list (at least
    // 500 rows / five pages when the catalog has them), without loading the whole catalog.
    const preloadPages = Math.min(
      totalPages,
      Math.max(5, Math.ceil((picked.index + 1) / PAGE_SIZE)),
    );
    const preloadedRows = Math.min(tracks.length, preloadPages * PAGE_SIZE);
    const maxScroll = Math.max(
      0,
      ROW_TOP0_PX + preloadedRows * ROW_PITCH_PX + LIST_BOTTOM_PADDING_PX - opts.viewportHeight,
    );
    const bounceMargin = Math.min(1200, Math.floor(maxScroll * 0.15));
    results.catalog = {
      tracks: tracks.length,
      pages: totalPages,
      preloadedPages: preloadPages,
      preloadedRows,
    };
    console.log(
      `target track: ${target.title} (id=${target.id}, ext=${target.extension}, ${((target.trackLengthMs || 0) / 1000).toFixed(1)}s) at catalog index ${picked.index} of ${tracks.length}`,
    );

    chrome = await launchChrome({
      chromeBin: opts.chromeBin,
      profileDir: path.join(opts.tmpDir, 'chrome-profile'),
      logPath: path.join(opts.out, 'chrome.log'),
      pidFile: path.join(opts.tmpDir, 'chrome.pid'),
      viewportWidth: opts.viewportWidth,
      viewportHeight: opts.viewportHeight,
    });
    results.chrome = {
      browser: chrome.version.Browser,
      protocolVersion: chrome.version['Protocol-Version'],
      userAgent: chrome.version['User-Agent'],
    };

    cdp = new CdpConnection(chrome.version.webSocketDebuggerUrl);
    await cdp.connect();
    session = await openPage(cdp, {
      viewportWidth: opts.viewportWidth,
      viewportHeight: opts.viewportHeight,
    });
    await session.send('Emulation.setCPUThrottlingRate', { rate: opts.cpuThrottle });
    const pageSessionId = session.sessionId;
    cdp.onEvent((message) => {
      if (message.sessionId && message.sessionId !== pageSessionId) return;
      switch (message.method) {
        case 'Runtime.consoleAPICalled': {
          recordConsole(message.params.type || 'log', formatConsoleArgs(message.params.args));
          break;
        }
        case 'Runtime.exceptionThrown': {
          const details = message.params.exceptionDetails || {};
          const text =
            details.exception?.description || details.text || JSON.stringify(details).slice(0, 500);
          recordConsole('exception', text);
          break;
        }
        case 'Log.entryAdded': {
          const entry = message.params.entry || {};
          recordConsole(`browser-${entry.level || 'log'}`, entry.text || '');
          break;
        }
        case 'Network.responseReceived': {
          const response = message.params.response;
          if (response?.url?.includes('/api/')) {
            networkEvents.push({
              time: Date.now(),
              url: response.url,
              status: response.status,
            });
          }
          break;
        }
        default:
          break;
      }
    });
    await session.send('Page.addScriptToEvaluateOnNewDocument', {
      source: INSTRUMENTATION_SOURCE,
    });

    function trackPageOffsets(sinceIndex) {
      const offsets = new Set();
      for (let i = sinceIndex; i < networkEvents.length; i++) {
        const event = networkEvents[i];
        if (event.status !== 200) continue;
        let url;
        try {
          url = new URL(event.url);
        } catch {
          continue;
        }
        if (
          url.pathname === '/api/tracks' &&
          url.searchParams.get('withGame') === 'true' &&
          url.searchParams.get('limit') === String(PAGE_SIZE) &&
          !url.searchParams.has('ids')
        ) {
          const offset = Number.parseInt(url.searchParams.get('offset') || '0', 10);
          if (Number.isFinite(offset)) offsets.add(offset);
        }
      }
      return offsets;
    }

    async function loadApp(repeatNo) {
      await session.send('Storage.clearDataForOrigin', {
        origin,
        storageTypes: 'local_storage',
      });
      const sinceConsole = consoleEvents.length;
      const sinceNetwork = networkEvents.length;
      await session.send('Page.navigate', { url: `${baseUrl}/library/tracks` });
      await waitFor(
        async () => {
          const started = consoleEvents
            .slice(sinceConsole)
            .some((event) => /Chipbox web /.test(event.text));
          const tracksResponse = networkEvents
            .slice(sinceNetwork)
            .some((event) => {
              if (event.status !== 200) return false;
              let url;
              try {
                url = new URL(event.url);
              } catch {
                return false;
              }
              return (
                url.pathname === '/api/tracks' &&
                url.searchParams.get('withGame') === 'true' &&
                url.searchParams.get('limit') === String(PAGE_SIZE) &&
                (url.searchParams.get('offset') === null ||
                  url.searchParams.get('offset') === '0') &&
                !url.searchParams.has('ids')
              );
            });
          if (!started || !tracksResponse) return false;
          const splashGone = await evaluateValue(
            session,
            "!document.getElementById('splash') && document.body && document.body.children.length > 0",
          );
          return splashGone === true;
        },
        45000,
        `app ready (repeat ${repeatNo})`,
      );
      await sleep(1200);
      return { sinceConsole, sinceNetwork };
    }

    function hasPreloadedPages(sinceNetwork) {
      const offsets = trackPageOffsets(sinceNetwork);
      for (let page = 0; page < preloadPages; page++) {
        if (!offsets.has(page * PAGE_SIZE)) return false;
      }
      return true;
    }

    async function preloadPagesForList(sinceNetwork, repeatNo) {
      if (preloadPages <= 1) {
        await sleep(300);
        return;
      }
      const deadline = Date.now() + 60000;
      let rounds = 0;
      let stalled = 0;
      let previousCount = trackPageOffsets(sinceNetwork).size;
      while (!hasPreloadedPages(sinceNetwork)) {
        if (Date.now() > deadline) break;
        if (rounds > preloadPages * 4 + 8) break;
        rounds++;
        await wheelScrollBy(session, 6000, { chunk: 120, intervalMs: 4 });
        await sleep(450);
        const count = trackPageOffsets(sinceNetwork).size;
        stalled = count === previousCount ? stalled + 1 : 0;
        previousCount = count;
        if (stalled > 0) await sleep(250 * Math.min(stalled, 4));
      }
      const got = trackPageOffsets(sinceNetwork).size;
      if (!hasPreloadedPages(sinceNetwork)) {
        throw new Error(
          `list preload loaded ${got}/${preloadPages} needed pages (repeat ${repeatNo}); aborting so paging cannot pollute a measured window`,
        );
      }
      await sleep(600);
      await scrollToTop();
    }

    async function scrollToTop() {
      await wheelScrollBy(session, -(maxScroll + 6000), { chunk: 600, intervalMs: 3 });
      await sleep(1300);
    }

    async function positionRows(index) {
      const center = ROW_CENTER0_PX + ROW_PITCH_PX * index;
      const desiredScroll = clamp(center - 400, 0, maxScroll);
      if (desiredScroll > 0) {
        await wheelScrollBy(session, desiredScroll, { chunk: 120, intervalMs: 25 });
        await sleep(1100);
      }
      const clickY = Math.round(center - desiredScroll);
      if (clickY < 0 || clickY > opts.viewportHeight - 1) {
        throw new Error(`computed click y=${clickY} outside viewport for row ${index}`);
      }
      return { desiredScroll, clickY };
    }

    async function runScrollWindow({ seconds, startOffset, kind, repeatNo }) {
      const beforeShot = await screenshot(
        session,
        path.join(opts.out, `repeat-${repeatNo}-${kind}-before.png`),
      );
      const cores = typeof os.availableParallelism === 'function' ? os.availableParallelism() : os.cpus().length;
      const loadStart = os.loadavg();
      const wallStart = Date.now();
      if (opts.profile) {
        await session.send('Profiler.enable');
        await session.send('Profiler.setSamplingInterval', { interval: PROFILE_SAMPLING_US });
        await session.send('Profiler.start');
      }
      await session.send('Runtime.evaluate', {
        expression: 'window.__webScrollMetrics.begin()',
        returnByValue: true,
      });
      const startPerf = performance.now();
      const endPerf = startPerf + seconds * 1000;
      let offset = clamp(startOffset, 0, maxScroll);
      let direction = 1;
      if (offset > maxScroll - bounceMargin) direction = -1;
      else if (offset <= bounceMargin && offset > 0) direction = -1;
      // Starting at the very top always begins downward.
      if (offset === 0) direction = 1;
      let nextAt = startPerf;
      let wheelEvents = 0;
      let deltaSent = 0;
      let reversals = 0;
      while (true) {
        const now = performance.now();
        if (now >= endPerf) break;
        if (now < nextAt) await sleep(Math.min(nextAt - now, endPerf - now));
        if (performance.now() >= endPerf) break;
        let delta = direction * SCROLL_STEP_PX;
        const next = offset + delta;
        if (direction > 0 && next > maxScroll - bounceMargin) {
          direction = -1;
          reversals++;
          delta = direction * SCROLL_STEP_PX;
        } else if (direction < 0 && next < bounceMargin) {
          direction = 1;
          reversals++;
          delta = direction * SCROLL_STEP_PX;
        }
        offset = clamp(offset + delta, 0, maxScroll);
        await dispatchWheel(session, delta);
        wheelEvents++;
        deltaSent += delta;
        await sleep(0);
        nextAt += SCROLL_TICK_MS;
        if (nextAt < performance.now()) nextAt = performance.now();
      }
      const wallEnd = Date.now();
      const remaining = endPerf - performance.now();
      if (remaining > 0) await sleep(remaining);
      const loadEnd = os.loadavg();
      const raw = await evaluateJson(session, 'JSON.stringify(window.__webScrollMetrics.end())');
      let profileSummary = null;
      if (opts.profile) {
        const { profile } = await session.send('Profiler.stop');
        fs.writeFileSync(
          path.join(opts.out, `repeat-${repeatNo}-${kind}.cpuprofile`),
          JSON.stringify(profile),
        );
        profileSummary = summarizeProfile(profile);
        for (const line of formatProfileSummary(`r${repeatNo}-${kind}`, profileSummary)) console.log(line);
      }
      const afterShot = await screenshot(
        session,
        path.join(opts.out, `repeat-${repeatNo}-${kind}-after.png`),
      );
      const metrics = computeWindowMetrics(raw);
      const noiseThreshold = cores / 2;
      return {
        wallStart,
        wallEnd,
        metrics,
        profile: profileSummary,
        load: {
          oneMinuteStart: loadStart[0],
          oneMinuteEnd: loadEnd[0],
          fiveMinuteStart: loadStart[1],
          fiveMinuteEnd: loadEnd[1],
          fifteenMinuteStart: loadStart[2],
          fifteenMinuteEnd: loadEnd[2],
          cores,
          halfCoreCount: noiseThreshold,
          start: loadStart,
          end: loadEnd,
          noisy: loadStart[0] > noiseThreshold || loadEnd[0] > noiseThreshold,
        },
        scroll: {
          seconds,
          wheelEvents,
          deltaSent,
          directionReversals: reversals,
          startOffset,
          endOffset: offset,
          actualListMovement: null,
          scrollProgressAvailable: false,
          beforeScreenshot: beforeShot,
          afterScreenshot: afterShot,
          scrolled: beforeShot.sha256 !== afterShot.sha256,
        },
      };
    }

    for (let repeatNo = 1; repeatNo <= opts.repeat; repeatNo++) {
      let completed = false;
      let lastAttemptError = null;
      for (let attempt = 1; attempt <= MAX_ATTEMPTS_PER_REPEAT && !completed; attempt++) {
        try {
          console.log(`repeat ${repeatNo}/${opts.repeat} attempt ${attempt}: loading app`);
          const { sinceNetwork } = await loadApp(repeatNo);
          await preloadPagesForList(sinceNetwork, repeatNo);
          await screenshot(session, path.join(opts.out, `repeat-${repeatNo}-list-ready.png`));
          console.log(`repeat ${repeatNo}: list loaded (${preloadPages}/${totalPages} pages, ${preloadedRows} rows)`);

          // --- idle window: nothing rendering, steady scroll from the top ---
          await scrollToTop();
          const idleRun = await runScrollWindow({
            seconds: opts.seconds,
            startOffset: 0,
            kind: 'idle',
            repeatNo,
          });
          const idleMetrics = idleRun.metrics;
          const idleValid =
            idleRun.scroll.scrolled &&
            idleRun.scroll.wheelEvents > 0 &&
            idleMetrics.frameCount > 0;
          const idleWindow = {
            kind: 'idle',
            repeat: repeatNo,
            valid: idleValid,
            validation: idleValid ? [] : ['list did not visibly scroll or no animation frames recorded'],
            metrics: idleMetrics,
            load: idleRun.load,
            scroll: idleRun.scroll,
          };
          console.log(
            `repeat ${repeatNo} idle: frames=${idleMetrics.frameCount} p50=${idleMetrics.frameIntervalsMs.p50}ms p95=${idleMetrics.frameIntervalsMs.p95}ms input-p95=${idleMetrics.inputDelayMs.p95}ms load1=${idleRun.load.oneMinuteStart.toFixed(2)}/${idleRun.load.oneMinuteEnd.toFixed(2)} scrolled=${idleRun.scroll.scrolled}`,
          );

          // --- render window: click the chosen row, wait for Cache miss, then scroll ---
          console.log(`repeat ${repeatNo}: positioning row ${picked.index} for playback`);
          await scrollToTop();
          const position = await positionRows(picked.index);
          await screenshot(session, path.join(opts.out, `repeat-${repeatNo}-track-row.png`));
          const clickSearchIndex = consoleEvents.length;
          const playInputMs = Date.now();
          await clickAt(session, CLICK_X, position.clickY);
          const clicked = await waitForConsole(
            (event) => TRACK_CLICKED_RE.test(event.text),
            clickSearchIndex,
            10000,
            'BrowseAllTracks TrackClicked action',
            { failOnError: true },
          );
          const clickMatch = clicked.event.text.match(TRACK_CLICKED_RE);
          const clickedPosition = Number.parseInt(clickMatch[1], 10);
          const clickedTrackId = Number.parseInt(clickMatch[2], 10);
          if (clickedPosition !== picked.index || clickedTrackId !== target.id) {
            throw new RetryableError(
              `clicked wrong row (position=${clickedPosition}, trackId=${clickedTrackId}); wanted position=${picked.index}, trackId=${target.id}`,
            );
          }

          let miss;
          try {
            miss = await waitForConsole(
              (event) => CACHE_MISS_RE.test(event.text),
              clickSearchIndex,
              45000,
              `Cache miss for "${target.title}"`,
              { failOnError: true },
            );
          } catch (err) {
            const errors = recentConsoleErrors(clickSearchIndex);
            const context = consoleEvents
              .slice(clickSearchIndex)
              .slice(-8)
              .map((event) => `${event.kind}: ${event.text}`)
              .join(' | ');
            throw new Error(
              `playback failed to start for "${target.title}": ${err.message}` +
                (errors.length > 0 ? ` [${errors.map((entry) => entry.text).join(' | ').slice(0, 800)}]` : '') +
                (context ? ` [console: ${context.slice(0, 800)}]` : ''),
            );
          }
          const missMatch = miss.event.text.match(CACHE_MISS_RE);
          const missTitle = missMatch[1];
          if (missTitle !== target.title) {
            throw new RetryableError(
              `Cache miss title mismatch: got "${missTitle}", wanted "${target.title}"`,
            );
          }
          const missTime = miss.event.time;
          const playInputToCacheMissMs = missTime - playInputMs;
          console.log(
            `repeat ${repeatNo}: playback started, Cache miss after ${playInputToCacheMissMs}ms; scrolling ${opts.seconds}s`,
          );

          const renderRun = await runScrollWindow({
            seconds: opts.seconds,
            startOffset: position.desiredScroll,
            kind: 'render',
            repeatNo,
          });
          const renderMetrics = renderRun.metrics;
          const strictVerdict = computeStrictVerdict(idleMetrics, renderMetrics, opts.seconds);

          // Keep listening for the completion line after the window ends (bounded by cap).
          let complete = findConsole(
            (event) => {
              const match = event.text.match(CACHE_COMPLETE_RE);
              return match && match[1] === target.title;
            },
            miss.index,
          );
          let renderTimedOut = false;
          if (!complete) {
            try {
              complete = await waitForConsole(
                (event) => {
                  const match = event.text.match(CACHE_COMPLETE_RE);
                  return match && match[1] === target.title;
                },
                miss.index,
                opts.renderTimeoutSec * 1000,
                `Cache write complete for "${target.title}"`,
              );
            } catch {
              renderTimedOut = true;
            }
          }
          let renderCompleteInfo = null;
          if (complete) {
            const completeMatch = complete.event.text.match(CACHE_COMPLETE_RE);
            renderCompleteInfo = {
              frames: Number.parseInt(completeMatch[2], 10),
              audioSec: Number.parseFloat(completeMatch[3]),
              wallSec: Number.parseFloat(completeMatch[4]),
              realtimeFactor: Number.parseFloat(completeMatch[5]),
              consoleTimeMs: complete.event.time,
              wallFromConsoleMs: complete.event.time - missTime,
              title: completeMatch[1],
            };
          }

          const windowStart = renderRun.wallStart;
          const windowEnd = renderRun.wallEnd;
          const activeStart = missTime;
          const activeEnd = renderCompleteInfo ? renderCompleteInfo.consoleTimeMs : Infinity;
          const windowDuration = windowEnd - windowStart;
          const overlapMs = Math.max(
            0,
            Math.min(windowEnd, activeEnd) - Math.max(windowStart, activeStart),
          );
          const overlapFraction = windowDuration > 0 ? clamp(overlapMs / windowDuration, 0, 1) : 0;
          const renderStarted = true;
          const overlapValid = overlapFraction >= 1 - 1e-9;
          const renderValid =
            overlapValid &&
            renderStarted &&
            renderRun.scroll.scrolled &&
            renderRun.scroll.wheelEvents > 0 &&
            renderMetrics.frameCount > 0;
          const validationFailures = [];
          if (!overlapValid) {
            validationFailures.push(
              `Cache write complete arrived before the ${opts.seconds}s window ended (overlap ${(overlapFraction * 100).toFixed(1)}%)`,
            );
          }
          if (!renderRun.scroll.scrolled) validationFailures.push('list did not visibly scroll');
          if (renderMetrics.frameCount === 0) validationFailures.push('no animation frames recorded');

          const renderWindow = {
            kind: 'render',
            repeat: repeatNo,
            valid: renderValid,
            validation: validationFailures,
            metrics: renderMetrics,
            load: renderRun.load,
            scroll: renderRun.scroll,
            render: {
              clickPosition: clickedPosition,
              clickTrackId: clickedTrackId,
              playInputToCacheMissMs,
              cacheMissTitle: missTitle,
              cacheMissAt: new Date(missTime).toISOString(),
              windowStartAt: new Date(windowStart).toISOString(),
              windowEndAt: new Date(windowEnd).toISOString(),
              windowDurationMs: windowDuration,
              overlapFraction,
              renderStarted,
              renderComplete: Boolean(renderCompleteInfo),
              renderTimedOut,
              renderWallSec: renderCompleteInfo?.wallSec ?? null,
              realtimeFactor: renderCompleteInfo?.realtimeFactor ?? null,
              audioSec: renderCompleteInfo?.audioSec ?? null,
              frames: renderCompleteInfo?.frames ?? null,
              wallFromConsoleMs: renderCompleteInfo?.wallFromConsoleMs ?? null,
              strict: strictVerdict,
            },
          };
          console.log(
            `repeat ${repeatNo} render: frames=${renderMetrics.frameCount} p50=${renderMetrics.frameIntervalsMs.p50}ms p95=${renderMetrics.frameIntervalsMs.p95}ms input-p95=${renderMetrics.inputDelayMs.p95}ms load1=${renderRun.load.oneMinuteStart.toFixed(2)}/${renderRun.load.oneMinuteEnd.toFixed(2)} overlap=${(overlapFraction * 100).toFixed(1)}% ` +
              (renderCompleteInfo
                ? `render=${renderCompleteInfo.wallSec}s (${renderCompleteInfo.realtimeFactor}x RT)`
                : `render=timed out after ${opts.renderTimeoutSec}s`),
          );

          // --- optional control window: the same track still playing, now from the cache ---
          // Diagnostic only: it is not one of results.windows, so no validity or strict check
          // reads it. It separates the cost of playing (sink, playback state, the mini player)
          // from the cost of rendering.
          let playingWindow = null;
          if (opts.playingControl && renderCompleteInfo) {
            await scrollToTop();
            const controlPosition = await positionRows(picked.index);
            const playingRun = await runScrollWindow({
              seconds: opts.seconds,
              startOffset: controlPosition.desiredScroll,
              kind: 'playing',
              repeatNo,
            });
            playingWindow = {
              kind: 'playing',
              repeat: repeatNo,
              diagnostic: true,
              metrics: playingRun.metrics,
              load: playingRun.load,
              scroll: playingRun.scroll,
            };
            const gapsOver = (metrics) => metrics.mainThreadGapMs.over['8.3']?.count ?? 0;
            console.log(
              `repeat ${repeatNo} playing control (cache hit, no render): gaps>8.3ms=${gapsOver(playingRun.metrics)} ` +
                `(idle ${gapsOver(idleMetrics)}, render ${gapsOver(renderMetrics)}) ` +
                `blocked=${playingRun.metrics.mainThreadGapMs.blockedOver8_3Ms}ms ` +
                `rAF>33.3ms=${playingRun.metrics.overMs?.['33.3']?.count ?? 'n/a'} longtasks=${playingRun.metrics.longTasks.count} ` +
                `load1=${playingRun.load.oneMinuteStart.toFixed(2)}/${playingRun.load.oneMinuteEnd.toFixed(2)}`,
            );
          }

          results.repeats.push({
            repeat: repeatNo,
            attempt,
            windows: [idleWindow, renderWindow],
            ...(playingWindow ? { playingControl: playingWindow } : {}),
          });
          results.windows.push(
            { ...idleWindow, repeat: repeatNo },
            { ...renderWindow, repeat: repeatNo },
          );
          completed = true;
        } catch (err) {
          lastAttemptError = err;
          if (err instanceof RetryableError && attempt < MAX_ATTEMPTS_PER_REPEAT) {
            console.error(`repeat ${repeatNo} attempt ${attempt}: ${err.message}; reloading and retrying`);
            continue;
          }
          throw err;
        }
      }
      if (!completed) {
        throw lastAttemptError ?? new Error(`repeat ${repeatNo} did not complete`);
      }
    }

    results.summary = {
      idle: aggregateWindows(results.windows, 'idle'),
      render: aggregateWindows(results.windows, 'render'),
    };
    const allWindowsValid = results.windows.every((window) => window.valid === true);
    const allRepeatsDone = results.repeats.length === opts.repeat;
    results.allValid = allWindowsValid && allRepeatsDone;
    const renderWindows = results.windows.filter((window) => window.kind === 'render');
    const strictAllPass =
      renderWindows.length > 0 && renderWindows.every((window) => window.render?.strict?.verdict === 'PASS');
    results.strict = {
      enabled: opts.strict,
      toleranceGapsPer5s: 1,
      toleranceGaps: opts.seconds / 5,
      allPass: strictAllPass,
    };
    writeResults({ allValid: results.allValid });
    console.log('');
    console.log(formatReport(results));
    if (!results.allValid || (opts.strict && !strictAllPass)) {
      process.exitCode = 1;
    }
  } catch (err) {
    console.error(`web-scroll failed: ${err.message}`);
    const consoleErrors = recentConsoleErrors(0, 20);
    try {
      if (consoleErrors.length > 0) results.consoleErrors = consoleErrors;
      writeResults({ error: err.message, allValid: false });
    } catch {
      // ignore
    }
    if (results.repeats.length > 0 && results.summary) {
      console.log('');
      console.log(formatReport(results));
    }
    process.exitCode = 1;
  } finally {
    await cleanup();
  }
}

main().catch(async (err) => {
  console.error(`web-scroll fatal: ${err.stack ?? err.message}`);
  process.exitCode = 1;
});
