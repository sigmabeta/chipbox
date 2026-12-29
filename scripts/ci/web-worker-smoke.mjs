#!/usr/bin/env node
//
// web-worker-smoke.mjs — prove the emulator worker bundle runs in a real browser.
//
// Starts a built chipbox-server distribution on a loopback port over a temporary one-file library,
// opens the app's track list in headless Chrome and checks the page loads with no console errors.
// It then plays the track through the app, by clicking its row, and asserts from the app's console
// that the emulator worker rendered it: the worker started, the cache missed, a worker render
// delivered chunks, the cache write completed, and the page never loaded a core module on its main
// thread. Then, from the page, it creates its own `new Worker("/chipbox-worker.js")` and asserts (a
// console error or uncaught exception at any point, during load, playback or the probes, fails the
// run):
//
//   ping          -> pong from chipbox-worker.js
//   load-core gme -> core-loaded
//   render-probe  -> non-silent PCM at a plausible sample rate, for the file given
//
// and that the app's render matches the probe: before the app starts, the page's `Worker` is wrapped
// so every `render-chunk` the app's worker sends is copied as the page receives it. The chunks must
// arrive in `seq` order with no gap, and the stream the page appends to the cache file (each chunk's
// zero frames, then its PCM) must equal the probe's PCM sample for sample over the probe's frames.
// (That the page's append turns those chunks into the same cache file as an in-process render is
// `WorkerRenderParityTest`'s job.) Pick a file whose audio starts at once: a held near-silent
// opening is written as exact zeros, which the raw probe does not do.
//
// With `--tone` the library is a generated two-second GENH (PCM16LE, interleave 2) whose left channel
// is 440 Hz and right channel is 1760 Hz. The page's AudioWorkletNode is wrapped before the app
// loads, and the worklet's actual output (after chipbox-audio-worklet.js) is tapped through a
// ScriptProcessorNode. The smoke asserts each side carries its expected tone: dropping the worklet
// node's two-channel output or swapping the channels fails it.
//
// With `--contexts` it checks something else instead: that playback survives what a browser does to an
// AudioContext. It plays a ten-second tone, each time in a new page whose `AudioContext` is a STUB over
// Chrome's own (stubAudioContexts), because headless Chrome does none of this by itself:
//
//   interrupted   the state a phone call gives a context in Safari: a short one is waited out, and
//                 after a long one, also in the last second of the queue, play goes on from there
//   pause, play   suspend() still under way when play comes, with the state still reading "running"
//   start-up      a pause while the worklet loads, with and without an interruption
//   page restored `pagehide` closes the context: during the wait for the worklet, with a play that
//                 replaces it, and in the last second of the queue
//
// It shows what the app does in those states, not that a given browser gets into them.
//
// It also reports, without asserting, whether the GBA core loads in the worker and on the main
// thread (its loader is a pthreads build with a shared WebAssembly.Memory), and the page's
// cross-origin isolation. For a GBA file (`--file x.minigsf --sibling y.gsflib`) it also renders
// it on the main thread, through the module's own exports, as the app's loader would load it.
//
// Usage:
//   CHROME_BIN=/path/to/chrome node scripts/ci/web-worker-smoke.mjs \
//     --dist apps/server/build/install/chipbox-server (--file <track.spc|.nsf|...> | --tone | --contexts) \
//     [--sibling <lib file>]... [--core gme] [--track 0] [--frames 88200] [--timeout-ms 90000] \
//     [--play-timeout-ms 120000] [--total-timeout-ms 600000]
//
// A browser that hangs fails the run, with a message naming the step: every DevTools call has to be
// answered within PAGE_ANSWER_MS (the worker probe within PROBE_ANSWER_MS), and the whole run has to end
// within --total-timeout-ms.
//
// Zero npm dependencies: Node's own fetch and WebSocket drive the Chrome DevTools Protocol. The
// server and Chrome run in their own process groups and are killed on every exit path; the
// temporary library, work and profile directories are removed.
//
// Exit codes: 0 = every assertion passed, 1 = an assertion failed, 2 = bad usage or setup.

import { spawn } from 'node:child_process';
import { copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, extname, join, resolve } from 'node:path';

const CORE_BY_EXTENSION = {
  spc: 'gme', nsf: 'gme', nsfe: 'gme', gbs: 'gme', vgm: 'vgm', vgz: 'vgm', gsf: 'gba', minigsf: 'gba',
  genh: 'vgmstream',
};
const MIN_PEAK = 64; // A 16-bit render whose loudest sample is below this is treated as silence.
// The generated --tone GENH: a different sine in each channel, through the real worklet output.
const TONE_LEFT_HZ = 440;
const TONE_RIGHT_HZ = 1760;
const TONE_SAMPLE_RATE = 44100;
const TONE_SECONDS = 2;
const TONE_AMPLITUDE = 8000;
// --contexts: long enough to be interrupted partway through, and again in the last second.
const CONTEXTS_TONE_SECONDS = 10;
const LAST_SECOND_LEFT = 0.7;
const PAGE_ANSWER_MS = 20000;
const PROBE_ANSWER_MS = 200000; // Longer than all the waits in pageProbe, which say more when they run out.
const AUDIO_MIN_FRAMES = 22050; // ~0.5 s at the AudioContext rate: enough to tell the tones apart.
const AUDIO_CAPTURE_FRAMES = 96000; // Bounded tap (2 s at 48 kHz), from the first sound on.
const AUDIBLE_SAMPLE = 0.005;
// The app's track list at the fixed 1280x800 viewport: the first row's centre (see
// scripts/benchmark/web-scroll/main.mjs for the same geometry).
const VIEWPORT = { width: 1280, height: 800 };
const FIRST_ROW = { x: 640, y: 132 + 56 / 2 };
// The page-side factory globals the app's main-thread module loader would define.
const CORE_FACTORY_GLOBALS = ['chipboxGme', 'chipboxVgm', 'chipboxSsf', 'chipboxUsf', 'chipboxPsf', 'chipboxNcsf',
  'chipboxTwosf', 'chipboxVgmstream', 'chipboxGba'];

/** A GENH of [seconds] over PCM16LE, interleave 2 (one 16-bit sample per channel in turn). */
function makeGenhTestTone(seconds) {
  const frames = TONE_SAMPLE_RATE * seconds;
  const headerSize = 0x100;
  const dataSize = frames * 2 * 2;
  const bytes = Buffer.alloc(headerSize + dataSize);
  bytes.write('GENH', 0, 'ascii');
  bytes.writeUInt32LE(2, 0x04); // channels
  bytes.writeUInt32LE(2, 0x08); // interleave bytes (one sample per channel)
  bytes.writeUInt32LE(TONE_SAMPLE_RATE, 0x0c);
  bytes.writeInt32LE(-1, 0x10); // loop start: -1 means no loop
  bytes.writeUInt32LE(0, 0x14); // loop end
  bytes.writeUInt32LE(4, 0x18); // codec: PCM16LE
  bytes.writeUInt32LE(headerSize, 0x1c); // start offset
  bytes.writeUInt32LE(headerSize, 0x20); // header size (extended)
  bytes.writeUInt32LE(frames, 0x40); // num samples
  bytes.writeUInt32LE(dataSize, 0x50); // data size
  let offset = headerSize;
  for (let i = 0; i < frames; i += 1) {
    const left = Math.round(TONE_AMPLITUDE * Math.sin(2 * Math.PI * TONE_LEFT_HZ * i / TONE_SAMPLE_RATE));
    const right = Math.round(TONE_AMPLITUDE * Math.sin(2 * Math.PI * TONE_RIGHT_HZ * i / TONE_SAMPLE_RATE));
    bytes.writeInt16LE(left, offset);
    bytes.writeInt16LE(right, offset + 2);
    offset += 4;
  }
  return bytes;
}

function usage(message) {
  if (message) console.error(`error: ${message}`);
  console.error('usage: CHROME_BIN=<chrome> web-worker-smoke.mjs --dist <server install dir> ' +
    '(--file <track> | --tone | --contexts) [--sibling <file>]... [--core <name>] [--track N] [--frames N] ' +
    '[--timeout-ms N] [--play-timeout-ms N] [--total-timeout-ms N]');
  process.exit(2);
}

function parseArgs(argv) {
  const options = { track: 0, frames: 88200, timeoutMs: 90000, playTimeoutMs: 120000, totalTimeoutMs: 600000,
    siblings: [], tone: false, contexts: false };
  for (let i = 0; i < argv.length; i += 1) {
    const flag = argv[i];
    if (flag === '--tone') {
      options.tone = true;
      continue;
    }
    if (flag === '--contexts') {
      options.contexts = true;
      continue;
    }
    const value = argv[i + 1];
    if (value === undefined) usage(`${flag} needs a value`);
    i += 1;
    switch (flag) {
      case '--dist': options.dist = resolve(value); break;
      case '--file': options.file = resolve(value); break;
      case '--sibling': options.siblings.push(resolve(value)); break;
      case '--core': options.core = value; break;
      case '--track': options.track = Number(value); break;
      case '--frames': options.frames = Number(value); break;
      case '--timeout-ms': options.timeoutMs = Number(value); break;
      case '--play-timeout-ms': options.playTimeoutMs = Number(value); break;
      case '--total-timeout-ms': options.totalTimeoutMs = Number(value); break;
      default: usage(`unknown flag ${flag}`);
    }
  }
  if (!options.dist) usage('--dist is required');
  if ([options.file, options.tone, options.contexts].filter(Boolean).length !== 1) {
    usage('pass one of --file, --tone and --contexts');
  }
  if (!existsSync(join(options.dist, 'bin', 'chipbox-server'))) usage(`no bin/chipbox-server under ${options.dist}`);
  if (options.file && !existsSync(options.file)) usage(`no such file: ${options.file}`);
  for (const file of options.siblings) if (!existsSync(file)) usage(`no such file: ${file}`);
  if (options.file) {
    options.extension = extname(options.file).slice(1).toLowerCase();
    options.core = options.core ?? CORE_BY_EXTENSION[options.extension];
    if (!options.core) usage(`no default core for .${options.extension}; pass --core`);
  }
  options.chrome = process.env.CHROME_BIN;
  if (!options.chrome || !existsSync(options.chrome)) usage('CHROME_BIN must name a Chrome executable');
  return options;
}

const sleep = (ms) => new Promise((done) => setTimeout(done, ms));

/** What the run is doing, for the message of a failure that ends it. */
let step = 'starting';

/** The browser did not answer: unlike an error it answers with, no reason to ask again. */
class NoAnswer extends Error {}

/** [answer], but one that doesn't come within [limitMs] is an error. */
const inTime = (answer, what, limitMs = PAGE_ANSWER_MS) => Promise.race([
  answer,
  sleep(limitMs).then(() => { throw new NoAnswer(`no answer to ${what} within ${limitMs} ms`); }),
]);

/** For a poll of a page that may not be ready yet: an error it answers with is a no. */
const noUnlessHung = (error) => {
  if (error instanceof NoAnswer) throw error;
  return false;
};

function freePort() {
  return new Promise((done, fail) => {
    const server = createServer();
    server.once('error', fail);
    server.listen(0, '127.0.0.1', () => {
      const { port } = server.address();
      server.close(() => done(port));
    });
  });
}

/** Processes and directories to clean up on every exit path. */
const children = [];
const directories = [];
let cleanedUp = false;

function cleanup() {
  if (cleanedUp) return;
  cleanedUp = true;
  for (const child of children) {
    if (child.exitCode !== null || child.signalCode !== null) continue;
    try { process.kill(-child.pid, 'SIGKILL'); } catch { /* already gone */ }
  }
  for (const directory of directories) rmSync(directory, { recursive: true, force: true });
}
process.on('exit', cleanup);
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => { cleanup(); process.exit(130); });

function start(command, args, env) {
  const child = spawn(command, args, { env, detached: true, stdio: ['ignore', 'pipe', 'pipe'] });
  children.push(child);
  return child;
}

async function startServer(options, port) {
  const library = mkdtempSync(join(tmpdir(), 'chipbox-worker-smoke-library-'));
  const work = mkdtempSync(join(tmpdir(), 'chipbox-worker-smoke-work-'));
  directories.push(library, work);
  for (const file of [options.file, ...options.siblings]) copyFileSync(file, join(library, basename(file)));
  const server = start(join(options.dist, 'bin', 'chipbox-server'), [], {
    ...process.env,
    CHIPBOX_LIBRARY_DIR: library,
    CHIPBOX_WORK_DIR: work,
    CHIPBOX_PORT: String(port),
    CHIPBOX_BIND_HOST: '127.0.0.1',
  });
  let log = '';
  server.stdout.on('data', (chunk) => { log += chunk; });
  server.stderr.on('data', (chunk) => { log += chunk; });
  const deadline = Date.now() + 60000;
  while (Date.now() < deadline) {
    if (server.exitCode !== null) throw new Error(`server exited with ${server.exitCode}:\n${log}`);
    try {
      const response = await fetch(`http://127.0.0.1:${port}/api/health`);
      if (response.ok && (await response.text()).includes('"ok":true')) return;
    } catch { /* not listening yet */ }
    await sleep(250);
  }
  throw new Error(`server never became healthy:\n${log}`);
}

async function startChrome(options) {
  const profile = mkdtempSync(join(tmpdir(), 'chipbox-worker-smoke-chrome-'));
  directories.push(profile);
  const chrome = start(options.chrome, [
    '--headless',
    '--remote-debugging-port=0',
    `--user-data-dir=${profile}`,
    '--no-first-run',
    '--no-default-browser-check',
    '--use-angle=swiftshader',
    '--enable-unsafe-swiftshader',
    'about:blank',
  ], process.env);
  return new Promise((done, fail) => {
    let output = '';
    const timer = setTimeout(() => fail(new Error(`Chrome printed no DevTools URL:\n${output}`)), 30000);
    chrome.stderr.on('data', (chunk) => {
      output += chunk;
      const match = output.match(/DevTools listening on (ws:\/\/\S+)/);
      if (match) { clearTimeout(timer); done(match[1]); }
    });
    chrome.once('exit', (code) => fail(new Error(`Chrome exited with ${code}:\n${output}`)));
  });
}

/** A minimal Chrome DevTools Protocol client over one browser WebSocket, with flat sessions. */
class Cdp {
  constructor(url) {
    this.socket = new WebSocket(url);
    this.nextId = 1;
    this.pending = new Map();
    this.listeners = [];
    this.socket.addEventListener('message', (event) => {
      const message = JSON.parse(event.data);
      if (message.id && this.pending.has(message.id)) {
        const { done, fail } = this.pending.get(message.id);
        this.pending.delete(message.id);
        if (message.error) fail(new Error(`${message.error.message} (${message.error.code})`));
        else done(message.result);
      } else if (message.method) {
        for (const listener of this.listeners) listener(message);
      }
    });
  }

  open() {
    return new Promise((done, fail) => {
      this.socket.addEventListener('open', done, { once: true });
      this.socket.addEventListener('error', () => fail(new Error('DevTools WebSocket failed')), { once: true });
    });
  }

  send(method, params = {}, sessionId = undefined) {
    const id = this.nextId++;
    this.socket.send(JSON.stringify({ id, method, params, sessionId }));
    return new Promise((done, fail) => this.pending.set(id, { done, fail }));
  }

  on(listener) { this.listeners.push(listener); }

  close() { this.socket.close(); }
}

/**
 * Installed before the app's scripts: wraps `Worker` so each `render-chunk` the app's worker sends
 * is copied (its PCM is transferred to, and then owned by, the app) into `self.__smokeChunks`.
 */
function tapWorkerChunks() {
  const Native = self.Worker;
  const chunks = [];
  self.__smokeChunks = chunks;
  self.Worker = class extends Native {
    constructor(url, options) {
      super(url, options);
      this.addEventListener('message', (event) => {
        const data = event.data;
        if (data && data.type === 'render-chunk') {
          chunks.push({ render: data.render, seq: data.seq, zeros: data.zeroFramesBefore, frames: data.frames,
            pcm: new Int16Array(data.pcm).slice() });
        }
      });
    }
  };
}

/**
 * Installed before the app's scripts: wraps `AudioNode.connect` so the app's AudioWorkletNode output
 * is also fed to a two-channel ScriptProcessorNode (muted to the destination) whose blocks are kept
 * in `self.__smokeAudio`, capturing the worklet's rounded output rather than its input message. The
 * context runs from the click on, and the first sound can take any time, so nothing is kept before it.
 */
function tapAudioOutput(maxFrames, audibleSample) {
  const capture = {
    blocks: 0,
    frames: 0,
    sampleRate: 0,
    inputChannels: 0,
    inputBufferChannels: 0,
    left: new Float32Array(maxFrames),
    right: new Float32Array(maxFrames),
    error: null,
  };
  self.__smokeAudio = capture;
  if (typeof AudioNode === 'undefined' || typeof AudioWorkletNode === 'undefined') {
    capture.error = 'AudioNode or AudioWorkletNode is unavailable';
    return;
  }
  const originalConnect = AudioNode.prototype.connect;
  AudioNode.prototype.connect = function (destination, ...rest) {
    const isDestination = destination === this.context.destination ||
      (typeof AudioDestinationNode !== 'undefined' && destination instanceof AudioDestinationNode);
    if (this instanceof AudioWorkletNode && isDestination && !this.__smokeAudioTapped) {
      this.__smokeAudioTapped = true;
      try {
        const context = this.context;
        capture.sampleRate = context.sampleRate;
        const tap = context.createScriptProcessor(4096, 2, 1);
        capture.inputChannels = tap.channelCount;
        tap.onaudioprocess = (event) => {
          const input = event.inputBuffer;
          capture.blocks += 1;
          if (capture.blocks === 1) capture.inputBufferChannels = input.numberOfChannels;
          const take = Math.min(input.length, maxFrames - capture.frames);
          if (take <= 0) return;
          const left = input.getChannelData(0);
          const right = input.numberOfChannels > 1 ? input.getChannelData(1) : left;
          const isAudible = (sample) => Math.abs(sample) > audibleSample;
          if (capture.frames === 0 && !left.some(isAudible) && !right.some(isAudible)) return;
          capture.left.set(left.subarray(0, take), capture.frames);
          capture.right.set(right.subarray(0, take), capture.frames);
          capture.frames += take;
        };
        const mute = context.createGain();
        mute.gain.value = 0;
        originalConnect.call(this, tap);
        originalConnect.call(tap, mute);
        originalConnect.call(mute, context.destination);
      } catch (error) {
        capture.error = String(error && (error.message || error));
      }
    }
    return originalConnect.call(this, destination, ...rest);
  };
}

/** Runs in the page: measures which expected tone each captured worklet output channel carries. */
function summarizeCapturedAudio(capture, expected) {
  const frames = capture?.frames ?? 0;
  const sampleRate = capture?.sampleRate ?? 0;
  const left = capture?.left;
  const right = capture?.right;
  let leftPeak = 0;
  let rightPeak = 0;
  let leftSquares = 0;
  let rightSquares = 0;
  for (let i = 0; i < frames; i += 1) {
    const l = left[i];
    const r = right[i];
    leftPeak = Math.max(leftPeak, Math.abs(l));
    rightPeak = Math.max(rightPeak, Math.abs(r));
    leftSquares += l * l;
    rightSquares += r * r;
  }
  const power = (samples, hz) => {
    if (!sampleRate || frames === 0) return 0;
    const w = 2 * Math.PI * hz / sampleRate;
    const coeff = 2 * Math.cos(w);
    let s1 = 0;
    let s2 = 0;
    for (let i = 0; i < frames; i += 1) {
      const s0 = samples[i] + coeff * s1 - s2;
      s2 = s1;
      s1 = s0;
    }
    const re = s1 - s2 * Math.cos(w);
    const im = s2 * Math.sin(w);
    return (re * re + im * im) / (frames * frames);
  };
  const leftOwn = power(left, expected.leftHz);
  const leftOther = power(left, expected.rightHz);
  const rightOwn = power(right, expected.rightHz);
  const rightOther = power(right, expected.leftHz);
  const leftMatches = leftOwn > leftOther * 4;
  const rightMatches = rightOwn > rightOther * 4;
  let reason = capture?.error ?? null;
  if (!reason && frames === 0) reason = `no sound reached the worklet output (${capture?.blocks ?? 0} silent block(s))`;
  else if (!reason && frames < expected.minFrames) reason = `captured only ${frames} frames (need ${expected.minFrames})`;
  else if (!reason && leftPeak <= expected.audibleSample) reason = 'the worklet output left channel is silent';
  else if (!reason && rightPeak <= expected.audibleSample) reason = 'the worklet output right channel is silent';
  else if (!reason && !leftMatches) {
    reason = `the left output channel does not carry ${expected.leftHz} Hz (it carries ${expected.rightHz} Hz instead?)`;
  } else if (!reason && !rightMatches) {
    reason = `the right output channel does not carry ${expected.rightHz} Hz (it carries ${expected.leftHz} Hz instead?)`;
  }
  return {
    ok: reason === null && leftMatches && rightMatches,
    frames,
    sampleRate,
    blocks: capture?.blocks ?? 0,
    inputChannels: capture?.inputChannels ?? 0,
    inputBufferChannels: capture?.inputBufferChannels ?? 0,
    leftPeak,
    rightPeak,
    leftRms: frames ? Math.sqrt(leftSquares / frames) : 0,
    rightRms: frames ? Math.sqrt(rightSquares / frames) : 0,
    leftOwnPower: leftOwn,
    leftOtherPower: leftOther,
    rightOwnPower: rightOwn,
    rightOtherPower: rightOther,
    leftMatches,
    rightMatches,
    reason,
  };
}

/** Runs in the page: creates the worker and drives the protocol. Returns a plain report. */
async function pageProbe({ fileBase64, siblingFiles, core, extension, track, frames }) {
  const report = { crossOriginIsolated: self.crossOriginIsolated, sharedArrayBuffer: typeof SharedArrayBuffer };
  const decode = (base64) => Uint8Array.from(atob(base64), (c) => c.charCodeAt(0)).buffer;
  const bytes = decode(fileBase64);
  const siblings = siblingFiles.map(({ name, base64 }) => ({ name, bytes: decode(base64) }));
  const started = performance.now();
  const worker = new Worker('/chipbox-worker.js');
  let workerError = null;
  worker.addEventListener('error', (event) => { workerError = event.message || 'worker error event'; });
  const waiting = new Map();
  worker.addEventListener('message', (event) => {
    const reply = waiting.get(event.data.id);
    if (reply) { waiting.delete(event.data.id); reply(event.data); }
  });
  let nextId = 1;
  const ask = (message, transfer = [], timeoutMs = 30000) => new Promise((done) => {
    const id = nextId++;
    const timer = setTimeout(() => {
      waiting.delete(id);
      done({ type: 'timeout', request: message.type, message: workerError ?? `no reply in ${timeoutMs} ms` });
    }, timeoutMs);
    waiting.set(id, (data) => { clearTimeout(timer); done(data); });
    worker.postMessage({ ...message, id }, transfer);
  });

  report.pong = await ask({ type: 'ping' });
  report.msToPong = performance.now() - started;
  report.loadCore = await ask({ type: 'load-core', core });
  report.msToLoadCore = performance.now() - started;

  const pcmStats = (pcm) => {
    let peak = 0;
    let sumSquares = 0;
    for (const sample of pcm) {
      peak = Math.max(peak, Math.abs(sample));
      sumSquares += sample * sample;
    }
    return { peak, rms: pcm.length ? Math.sqrt(sumSquares / pcm.length) : 0 };
  };
  const renderStarted = performance.now();
  const rendered = await ask(
    { type: 'render-probe', core, extension, track, bytes, frames, siblings },
    [bytes, ...siblings.map((sibling) => sibling.bytes)],
    60000,
  );
  report.renderMs = performance.now() - renderStarted;
  report.bytesTransferred = bytes.byteLength === 0;
  if (rendered.type === 'rendered') {
    const probePcm = new Int16Array(rendered.pcm);
    report.render = {
      type: rendered.type,
      sampleRate: rendered.sampleRate,
      frames: rendered.frames,
      pcmBytes: rendered.pcm.byteLength,
      ...pcmStats(probePcm),
    };
    report.appVsProbe = compareAppRender(self.__smokeChunks ?? [], probePcm);
  } else {
    report.render = rendered;
  }

  const gbaStarted = performance.now();
  report.workerGba = await ask({ type: 'load-core', core: 'gba' }, [], 20000);
  report.workerGbaMs = performance.now() - gbaStarted;
  report.workerError = workerError;
  worker.terminate();

  // The main thread loads modules the way the app's loader does: a <script>, then the factory.
  try {
    await new Promise((done, fail) => {
      const script = document.createElement('script');
      script.src = '/wasm/chipbox_gba.js';
      script.onload = done;
      script.onerror = () => fail(new Error('script error event'));
      document.head.appendChild(script);
    });
    const module = await Promise.race([
      self.chipboxGba(),
      new Promise((_, fail) => setTimeout(() => fail(new Error('no module in 20000 ms')), 20000)),
    ]);
    report.mainThreadGba = { ok: true, hasCoreExports: typeof module._malloc === 'function' };
    if (core === 'gba') {
      // Render the same files on the main thread the way GbaWasmCore does: stage them in MEMFS,
      // load the main file, play frames.
      const dir = '/probe-main';
      module.FS.mkdirTree(dir);
      module.FS.writeFile(`${dir}/main.${extension}`, new Uint8Array(decode(fileBase64)));
      for (const { name, base64 } of siblingFiles) module.FS.writeFile(`${dir}/${name}`, new Uint8Array(decode(base64)));
      const path = `${dir}/main.${extension}`;
      const pathBytes = module.lengthBytesUTF8(path) + 1;
      const pathPtr = module._malloc(pathBytes);
      module.stringToUTF8(path, pathPtr, pathBytes);
      const handle = module._chipbox_gba_create();
      const rc = module._chipbox_gba_load_file(handle, pathPtr);
      module._free(pathPtr);
      if (rc !== 0) {
        report.mainThreadGba.render = { ok: false, error: module.UTF8ToString(module._chipbox_gba_last_error(handle)) };
      } else {
        const chunk = 4096;
        const out = module._malloc(chunk * 4);
        const pcm = new Int16Array(frames * 2);
        let produced = 0;
        while (produced < frames) {
          const got = module._chipbox_gba_play(handle, out, Math.min(chunk, frames - produced));
          if (got <= 0) break;
          pcm.set(new Int16Array(module.HEAP16.buffer, out, got * 2), produced * 2);
          produced += got;
        }
        module._free(out);
        report.mainThreadGba.render = {
          ok: produced > 0,
          frames: produced,
          sampleRate: module._chipbox_gba_sample_rate(handle),
          ...pcmStats(pcm.subarray(0, produced * 2)),
        };
      }
      module._chipbox_gba_destroy(handle);
    }
  } catch (error) {
    report.mainThreadGba = { ok: false, error: String(error && (error.message || error)) };
  }
  return report;
}

/** Runs in the page: the app's first worker render, as appended, against the probe's PCM. */
function compareAppRender(allChunks, probePcm) {
  if (!allChunks.length) return { ok: false, reason: 'the app sent no render-chunk' };
  const render = Math.min(...allChunks.map((chunk) => chunk.render));
  const chunks = allChunks.filter((chunk) => chunk.render === render);
  const seqs = chunks.map((chunk) => chunk.seq);
  if (seqs.some((seq, index) => seq !== index)) return { ok: false, reason: `chunk seqs out of order: ${seqs.join(',')}` };
  const appFrames = chunks.reduce((sum, chunk) => sum + chunk.zeros + chunk.frames, 0);
  const compared = Math.min(appFrames, probePcm.length / 2);
  // The appended stream, as far as the probe goes: each chunk's zero frames, then its PCM.
  const app = new Int16Array(compared * 2);
  let at = 0;
  for (const chunk of chunks) {
    if (at >= app.length) break;
    at += Math.min(chunk.zeros * 2, app.length - at);
    const take = Math.min(chunk.pcm.length, app.length - at);
    app.set(chunk.pcm.subarray(0, take), at);
    at += take;
  }
  let firstMismatch = -1;
  let mismatches = 0;
  for (let i = 0; i < app.length; i++) {
    if (app[i] !== probePcm[i]) {
      if (firstMismatch < 0) firstMismatch = i;
      mismatches++;
    }
  }
  return {
    ok: compared > 0 && compared === probePcm.length / 2 && mismatches === 0,
    render,
    chunks: chunks.length,
    appFrames,
    comparedFrames: compared,
    mismatchedSamples: mismatches,
    firstMismatchFrame: firstMismatch < 0 ? null : Math.floor(firstMismatch / 2),
  };
}

/**
 * Installed before the app's scripts, for --contexts. Replaces `AudioContext` with a stub over the real
 * one, and collects the app's media session handlers, which drive it like the lock screen's buttons do.
 * `self.__smokeContexts` controls the stub:
 *
 * - suspend() and resume() take effect in turn, [stateDelayMs] later, and `state` reads as before until
 *   then. The spec and Safari change it asynchronously.
 * - interrupt() stops the audio and makes `state` "interrupted". resume() is rejected until
 *   endInterruption(), which starts the audio again unless the app has suspended it meanwhile.
 * - [moduleDelaysMs] holds back the worklet of the first, second, ... context; null does so for good.
 */
function stubAudioContexts({ stateDelayMs, moduleDelaysMs }) {
  const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
  const control = { contexts: [], suspends: 0, handlers: {}, position: 0 };
  self.__smokeContexts = control;

  self.AudioContext = class extends self.AudioContext {
    #operations = Promise.resolve();
    #pending = 0;
    #shownState = null;
    #isInterrupted = false;
    #isWanted = true;

    constructor(...args) {
      super(...args);
      const delayMs = moduleDelaysMs[control.contexts.length];
      if (delayMs !== undefined) {
        const worklet = this.audioWorklet;
        const addModule = worklet.addModule.bind(worklet);
        const held = delayMs === null ? new Promise(() => {}) : sleep(delayMs);
        worklet.addModule = (url) => held.then(() => addModule(url));
      }
      control.contexts.push(this);
    }

    get state() {
      if (super.state === 'closed') return 'closed';
      if (this.#isInterrupted) return 'interrupted';
      return this.#pending > 0 ? this.#shownState : super.state;
    }

    /** Whether it plays, whatever `state` says. */
    get isAudible() { return super.state === 'running'; }

    #inTurn(operation) {
      if (this.#pending === 0) this.#shownState = super.state;
      this.#pending += 1;
      const result = this.#operations.then(() => sleep(stateDelayMs)).then(operation);
      this.#operations = result.catch(() => {}).then(() => {
        this.#shownState = super.state;
        this.#pending -= 1;
      });
      return result;
    }

    suspend() {
      control.suspends += 1;
      this.#isWanted = false;
      return this.#inTurn(() => super.suspend());
    }

    resume() {
      this.#isWanted = true;
      if (this.#isInterrupted) {
        return Promise.reject(new DOMException('Cannot resume an interrupted AudioContext.', 'InvalidStateError'));
      }
      return this.#inTurn(() => super.resume());
    }

    interrupt() {
      this.#isInterrupted = true;
      void super.suspend();
    }

    endInterruption() {
      this.#isInterrupted = false;
      if (this.#isWanted) void super.resume();
    }
  };

  const session = navigator.mediaSession;
  const setActionHandler = session.setActionHandler.bind(session);
  session.setActionHandler = (action, handler) => {
    control.handlers[action] = handler;
    setActionHandler(action, handler);
  };
  const setPositionState = session.setPositionState.bind(session);
  session.setPositionState = (state) => {
    control.position = state.position;
    setPositionState(state);
  };
}

/** cdp.send(), but an answer that doesn't come is an error. */
const askInTime = (cdp, method, params, sessionId, limitMs) => inTime(
  cdp.send(method, params, sessionId), `${method} ${(params.expression ?? '').slice(0, 120)}`.trim(), limitMs);

/** A new page in [browserContextId] with the stub, playing the tone. Its methods are what the --contexts
 *  checks are made of. */
async function openContextPage(cdp, browserContextId, origin, timeoutMs, stub) {
  const { targetId } = await askInTime(cdp, 'Target.createTarget', { url: 'about:blank', browserContextId });
  const { sessionId } = await askInTime(cdp, 'Target.attachToTarget', { targetId, flatten: true });
  const send = (method, params = {}) => askInTime(cdp, method, params, sessionId);
  const lines = [];
  cdp.on((message) => {
    if (message.sessionId !== sessionId) return;
    if (message.method === 'Runtime.consoleAPICalled') {
      lines.push(message.params.args.map((arg) => arg.value ?? arg.description).join(' '));
    } else if (message.method === 'Runtime.exceptionThrown') {
      const { exceptionDetails } = message.params;
      lines.push(`exception: ${exceptionDetails.exception?.description ?? exceptionDetails.text}`);
    }
  });
  await send('Runtime.enable');
  await send('Page.enable');
  await send('Page.addScriptToEvaluateOnNewDocument',
    { source: `(${stubAudioContexts.toString()})(${JSON.stringify(stub)})` });
  await send('Emulation.setDeviceMetricsOverride', { ...VIEWPORT, deviceScaleFactor: 1, mobile: false });

  const evaluate = async (expression) => {
    const { result, exceptionDetails } = await send(
      'Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  };
  /** Polls [condition] and says whether it came true in time. */
  const until = async (condition, limitMs) => {
    const deadline = Date.now() + limitMs;
    while (Date.now() < deadline) {
      if (await condition()) return true;
      await sleep(50);
    }
    return false;
  };
  const must = async (what, condition, limitMs) => {
    if (!await until(condition, limitMs)) throw new Error(`${what}: not within ${limitMs} ms`);
  };
  const page = {
    evaluate,
    until,
    must,
    /** The director's steps since line [from] that changed the player's state, as "ENDING -> STOPPED". */
    steps: (from = 0) => lines.slice(from).flatMap((line) => {
      const step = line.match(/reduce\(.*\): (\w+) -> (\w+); effects=/);
      return step && step[1] !== step[2] ? [`${step[1]} -> ${step[2]}`] : [];
    }),
    /** What went wrong since line [from], in the app's words. */
    problems: (from = 0) => lines.slice(from).flatMap((line) => {
      const problem = line.match(/exception: .*|reduce\(Error\((message=.*)\)\): /);
      return problem ? [problem[1] ?? problem[0]] : [];
    }),
    mark: () => lines.length,
    position: () => evaluate('__smokeContexts.position'),
    press: (action) => evaluate(`void __smokeContexts.handlers.${action}({ action: '${action}' })`),
    /** The newest context's [expression]. */
    context: (expression) => evaluate(`__smokeContexts.contexts.at(-1).${expression}`),
    /** What a page going into the back/forward cache is told. The app closes its context on it. */
    hide: async () => {
      await evaluate("void window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }))");
      await must('the context closes', async () => await page.context('state') === 'closed', 2000);
    },
    /** Until there is less than a second left, all of it in the worklet's queue. The app says the position
     *  once a second, and nothing more once the queue has the last of it, so the rest goes by the clock. */
    lastSecond: async () => {
      let seen;
      await must('the last two seconds', async () => {
        seen = await evaluate('({ position: __smokeContexts.position, clock: __smokeContexts.contexts.at(-1)?.currentTime })');
        return seen.position >= CONTEXTS_TONE_SECONDS - 2;
      }, 20000);
      const until = seen.clock + CONTEXTS_TONE_SECONDS - LAST_SECOND_LEFT - seen.position;
      await must('the last second', async () => await page.context('currentTime') >= until, 5000);
    },
  };

  await send('Page.navigate', { url: `${origin}/library/tracks` });
  await must('the app mounts', () => evaluate(
    "document.readyState === 'complete' && !document.getElementById('splash')").catch(noUnlessHung), timeoutMs);
  await sleep(2000);
  for (const type of ['mousePressed', 'mouseReleased']) {
    await send('Input.dispatchMouseEvent', { type, x: FIRST_ROW.x, y: FIRST_ROW.y, button: 'left', clickCount: 1 });
  }
  return page;
}

/** --contexts: each check returns what it saw, and why that is wrong, if it is. */
const CONTEXT_CHECKS = [
  {
    name: 'a short interruption is waited out',
    run: async (page) => {
      await page.must('it plays', async () => await page.position() >= 2, 15000);
      await page.context('interrupt()');
      await sleep(1200);
      await page.context('endInterruption()');
      const goesOn = await page.until(async () => await page.position() >= 4, 6000);
      return { saw: `position ${await page.position()} s`, wrong: !goesOn && 'it did not play on' };
    },
  },
  {
    name: 'after a long interruption, play goes on from there',
    run: async (page) => {
      await page.must('it plays', async () => await page.position() >= 4, 15000);
      return interruptAndPlay(page, 3);
    },
  },
  {
    name: 'after an interruption in the last second, play goes on from there',
    run: async (page) => {
      await page.lastSecond();
      return interruptAndPlay(page, CONTEXTS_TONE_SECONDS - 2);
    },
  },
  {
    name: 'play right after pause is heard at once',
    run: async (page) => {
      await page.must('it plays', async () => await page.position() >= 2, 15000);
      const silentMs = await page.evaluate(`(async () => {
        const control = __smokeContexts;
        const tick = () => new Promise((done) => setTimeout(done, 10));
        const suspends = control.suspends;
        control.handlers.pause({ action: 'pause' });
        while (control.suspends === suspends) await tick();
        const pressed = performance.now();
        control.handlers.play({ action: 'play' });
        let silentUntil = pressed;
        while (performance.now() - pressed < 4000) {
          await tick();
          if (!control.contexts.at(-1).isAudible) silentUntil = performance.now();
        }
        return silentUntil - pressed;
      })()`);
      // The stub takes 200 ms for each of the two changes of state.
      return { saw: `silent until ${silentMs.toFixed(0)} ms after play`, wrong: silentMs > 1000 && 'too long' };
    },
  },
  {
    name: 'a pause during start-up keeps the context silent, and play starts it',
    moduleDelaysMs: [3000],
    run: (page) => pauseDuringStart(page, 5000),
  },
  {
    name: 'a pause during start-up outlasts an interruption, and play starts it',
    moduleDelaysMs: [3000],
    run: async (page) => {
      await page.must('the context is made', () => page.evaluate('__smokeContexts.contexts.length > 0'), 5000);
      await page.context('interrupt()');
      // Longer than both attempts to start take.
      return pauseDuringStart(page, 9000);
    },
  },
  {
    name: 'a play that replaces a closed context gets its own time to start',
    // The first context never starts. The second one does 6.8 s after it is made, on its second attempt,
    // which is past the 12 s the first wait began with.
    moduleDelaysMs: [null, 6800],
    run: async (page) => {
      await sleep(6000);
      await page.hide();
      const from = page.mark();
      await page.press('play');
      await page.until(async () => page.problems(from).length > 0 || await page.position() >= 1, 15000);
      const position = await page.position();
      return { saw: `position ${position} s; ${page.problems(from).join('; ')}`, wrong: position < 1 && 'it did not play' };
    },
  },
  {
    name: 'a context closed in the last second is reported, and play starts again',
    run: async (page) => {
      await page.lastSecond();
      const from = page.mark();
      await page.hide();
      await page.until(async () => page.steps(from).some((step) => /-> (STOPPED|ERROR)/.test(step)), 8000);
      const steps = page.steps(from);
      if (!steps.some((step) => step.endsWith('-> ERROR'))) return { saw: steps.join(', '), wrong: 'no error' };
      const again = page.mark();
      await page.press('play');
      const plays = await page.until(async () => page.steps(again).some((step) => step.endsWith('-> PLAYING')), 8000);
      return { saw: [...steps, ...page.steps(again)].join(', '), wrong: !plays && 'play did not start it again' };
    },
  },
];

/** Pauses while the worklet is still loading, for [pauseMs], ends any interruption, then plays. */
async function pauseDuringStart(page, pauseMs) {
  const shown = () => page.evaluate('navigator.mediaSession.playbackState');
  await page.must('it starts', async () => await shown() === 'playing', 5000);
  await page.press('pause');
  await page.must('it pauses', async () => await shown() === 'paused', 3000);
  await sleep(pauseMs);
  const paused = await shown();
  const problems = page.problems();
  await page.context('endInterruption()');
  await sleep(500);
  const isAudible = await page.context('isAudible');
  await page.press('play');
  const plays = await page.until(async () => await page.position() >= 1, 8000);
  let wrong = false;
  if (paused !== 'paused' || problems.length) wrong = 'the pause ended in an error';
  else if (isAudible) wrong = 'the context ran during the pause';
  else if (!plays) wrong = 'play did not start it';
  const saw = `${paused}, context ${isAudible ? 'running' : 'silent'}; position ${await page.position()} s; ${problems.join('; ')}`;
  return { saw, wrong };
}

/** Interrupts it for longer than the app waits, then plays. That must go on from [minPosition] s or later. */
async function interruptAndPlay(page, minPosition) {
  const from = page.mark();
  await page.context('interrupt()');
  await page.until(async () => page.steps(from).some((step) => /-> (STOPPED|ERROR)/.test(step)), 8000);
  const steps = page.steps(from);
  await page.context('endInterruption()');
  const again = page.mark();
  await page.press('play');
  const plays = await page.until(async () => page.steps(again).some((step) => step.endsWith('-> PLAYING')), 8000);
  const position = await page.position();
  let wrong = false;
  if (!plays) wrong = 'play did not go on';
  else if (position < minPosition) wrong = `expected ${minPosition} s or later`;
  return { saw: `${[...steps, ...page.steps(again)].join(', ')}; position ${position} s; ${page.problems(from).join('; ')}`, wrong };
}

async function checkContexts(cdp, origin, timeoutMs) {
  let failed = 0;
  for (const check of CONTEXT_CHECKS) {
    step = `checking "${check.name}"`;
    let result;
    let browserContextId;
    try {
      // Its own storage: the app would bring back the session of the check before.
      ({ browserContextId } = await askInTime(cdp, 'Target.createBrowserContext', {}));
      const stub = { stateDelayMs: 200, moduleDelaysMs: check.moduleDelaysMs ?? [] };
      const page = await openContextPage(cdp, browserContextId, origin, timeoutMs, stub);
      result = await check.run(page);
    } catch (error) {
      result = { saw: error.message, wrong: 'the check could not finish' };
    } finally {
      // Also after a failure: a page left open would play on beside the next check.
      if (browserContextId) {
        await askInTime(cdp, 'Target.disposeBrowserContext', { browserContextId })
          .catch((error) => console.log(`could not close the page: ${error.message}`));
      }
    }
    if (result.wrong) failed += 1;
    console.log(`${result.wrong ? `FAILED (${result.wrong})` : 'ok'}: ${check.name}\n    ${result.saw}`);
  }
  cdp.close();
  console.log(`\nAudioContext checks (stubbed context): ${CONTEXT_CHECKS.length - failed} of ${CONTEXT_CHECKS.length} passed`);
  return failed ? 1 : 0;
}

async function main() {
  const options = parseArgs(process.argv.slice(2));
  setTimeout(() => {
    console.error(`\nFAILED while ${step}: the run did not end within ${options.totalTimeoutMs} ms`);
    cleanup();
    process.exit(1);
  }, options.totalTimeoutMs);
  if (options.tone || options.contexts) {
    const toneDir = mkdtempSync(join(tmpdir(), 'chipbox-worker-smoke-tone-'));
    directories.push(toneDir);
    options.file = join(toneDir, 'tone.genh');
    writeFileSync(options.file, makeGenhTestTone(options.contexts ? CONTEXTS_TONE_SECONDS : TONE_SECONDS));
    options.extension = 'genh';
    options.core = options.core ?? CORE_BY_EXTENSION.genh;
  }
  const port = await freePort();
  const origin = `http://127.0.0.1:${port}`;
  console.log(`server: ${options.dist} on ${origin}`);
  step = 'starting the server';
  await startServer(options, port);

  step = 'starting Chrome';
  const browserUrl = await startChrome(options);
  const cdp = new Cdp(browserUrl);
  await inTime(cdp.open(), 'the DevTools connection');
  if (options.contexts) return checkContexts(cdp, origin, options.timeoutMs);
  step = 'opening the page';
  const { targetId } = await askInTime(cdp, 'Target.createTarget', { url: 'about:blank' });
  const { sessionId } = await askInTime(cdp, 'Target.attachToTarget', { targetId, flatten: true });

  const pageErrors = [];
  const consoleLines = [];
  cdp.on((message) => {
    if (message.sessionId !== sessionId) return;
    if (message.method === 'Runtime.consoleAPICalled') {
      consoleLines.push(message.params.args.map((arg) => arg.value ?? arg.description).join(' '));
    }
    if (message.method === 'Runtime.exceptionThrown') {
      const details = message.params.exceptionDetails;
      pageErrors.push(`exception: ${details.exception?.description ?? details.text}`);
    } else if (message.method === 'Runtime.consoleAPICalled' && message.params.type === 'error') {
      pageErrors.push(`console.error: ${message.params.args.map((arg) => arg.value ?? arg.description).join(' ')}`);
    } else if (message.method === 'Log.entryAdded' && message.params.entry.level === 'error') {
      pageErrors.push(`log: ${message.params.entry.text} ${message.params.entry.url ?? ''}`.trim());
    }
  });
  await askInTime(cdp, 'Runtime.enable', {}, sessionId);
  await askInTime(cdp, 'Log.enable', {}, sessionId);
  await askInTime(cdp, 'Page.enable', {}, sessionId);
  await askInTime(cdp, 'Page.addScriptToEvaluateOnNewDocument', { source: `(${tapWorkerChunks.toString()})()` }, sessionId);
  if (options.tone) {
    await askInTime(cdp, 'Page.addScriptToEvaluateOnNewDocument',
      { source: `(${tapAudioOutput.toString()})(${AUDIO_CAPTURE_FRAMES}, ${AUDIBLE_SAMPLE})` }, sessionId);
  }
  await askInTime(cdp, 'Emulation.setDeviceMetricsOverride',
    { ...VIEWPORT, deviceScaleFactor: 1, mobile: false }, sessionId);

  const evaluate = async (expression, awaitPromise = false, limitMs = PAGE_ANSWER_MS) => {
    const { result, exceptionDetails } = await askInTime(
      cdp, 'Runtime.evaluate', { expression, awaitPromise, returnByValue: true }, sessionId, limitMs);
    if (exceptionDetails) throw new Error(exceptionDetails.exception?.description ?? exceptionDetails.text);
    return result.value;
  };

  step = 'loading the app';
  const navigated = performance.now();
  await askInTime(cdp, 'Page.navigate', { url: `${origin}/library/tracks` }, sessionId);
  const deadline = Date.now() + options.timeoutMs;
  let mounted = false;
  while (Date.now() < deadline) {
    mounted = await evaluate("document.readyState === 'complete' && !document.getElementById('splash')")
      .catch(noUnlessHung);
    if (mounted) break;
    await sleep(250);
  }
  const msToMount = performance.now() - navigated;
  // Let the first frames and the startup requests settle before reading the console.
  await sleep(3000);
  const pageErrorsAtLoad = [...pageErrors];

  // Play the track through the app: click its row, then follow the app's own log lines.
  const play = { clicked: false };
  if (mounted) {
    step = 'playing the track';
    const playStarted = Date.now();
    for (const type of ['mousePressed', 'mouseReleased']) {
      await askInTime(cdp, 'Input.dispatchMouseEvent',
        { type, x: FIRST_ROW.x, y: FIRST_ROW.y, button: 'left', clickCount: 1 }, sessionId);
    }
    play.clicked = true;
    const find = (pattern) => consoleLines.find((line) => pattern.test(line));
    while (Date.now() - playStarted < options.playTimeoutMs) {
      if (find(/Cache write complete for /) && find(/Worker render \d+ \(/)) break;
      if (find(/Worker render \d+ .*failed|emulator worker (failed|stopped|did not)/i)) break;
      if (pageErrors.length > pageErrorsAtLoad.length) break;
      await sleep(250);
    }
    play.ms = Date.now() - playStarted;
    play.workerStarted = find(/Emulator worker started/);
    play.cacheMiss = find(/Cache miss for /);
    play.workerRender = find(/Worker render \d+ \(/);
    play.writeComplete = find(/Cache write complete for /);
    play.chunks = Number(play.workerRender?.match(/: (\d+) chunk\(s\)/)?.[1] ?? 0);
    play.pageCoreGlobals = await evaluate(
      `${JSON.stringify(CORE_FACTORY_GLOBALS)}.filter((name) => typeof self[name] !== 'undefined')`);
  }

  let audio = null;
  if (options.tone) {
    step = 'capturing the audio output';
    const audioStarted = Date.now();
    while (Date.now() - audioStarted < 15000) {
      const ready = await evaluate(`self.__smokeAudio?.frames >= ${AUDIO_MIN_FRAMES}`).catch(noUnlessHung);
      if (ready) break;
      await sleep(100);
    }
    audio = await evaluate(`(${summarizeCapturedAudio.toString()})(self.__smokeAudio, ${JSON.stringify({
      leftHz: TONE_LEFT_HZ,
      rightHz: TONE_RIGHT_HZ,
      minFrames: AUDIO_MIN_FRAMES,
      audibleSample: AUDIBLE_SAMPLE,
    })})`);
  }

  step = 'probing the worker';
  const report = await evaluate(`${compareAppRender.toString()}; (${pageProbe.toString()})(${JSON.stringify({
    fileBase64: readFileSync(options.file).toString('base64'),
    siblingFiles: options.siblings.map((file) => ({ name: basename(file), base64: readFileSync(file).toString('base64') })),
    core: options.core,
    extension: options.extension,
    track: options.track,
    frames: options.frames,
  })})`, true, PROBE_ANSWER_MS);
  cdp.close();
  if (audio) report.audio = audio;

  console.log(`page mounted: ${mounted} in ${msToMount.toFixed(0)} ms`);
  console.log(JSON.stringify(report, null, 2));

  const failures = [];
  if (!mounted) failures.push('the app never removed its splash (did not mount)');
  if (mounted) {
    if (!play.workerStarted) failures.push('playing the track never started the emulator worker');
    if (!play.cacheMiss) failures.push('playing the track never reached a cache miss (did the click start playback?)');
    if (!play.workerRender || play.chunks <= 0) {
      failures.push(`no worker render delivered chunks: ${play.workerRender ?? 'no "Worker render" line'}`);
    }
    if (!play.writeComplete) failures.push(`the cache write did not complete within ${options.playTimeoutMs} ms`);
    if (play.pageCoreGlobals?.length) {
      failures.push(`the page loaded core modules on its main thread: ${play.pageCoreGlobals.join(', ')}`);
    }
  }
  if (pageErrorsAtLoad.length) failures.push(`page console errors at load:\n    ${pageErrorsAtLoad.join('\n    ')}`);
  if (report.pong?.type !== 'pong' || report.pong.bundle !== 'chipbox-worker.js') {
    failures.push(`ping: expected pong from chipbox-worker.js, got ${JSON.stringify(report.pong)}`);
  }
  if (report.loadCore?.type !== 'core-loaded') {
    failures.push(`load-core ${options.core}: ${JSON.stringify(report.loadCore)}`);
  }
  const render = report.render ?? {};
  if (render.type !== 'rendered') {
    failures.push(`render-probe: ${JSON.stringify(render)}`);
  } else {
    if (render.sampleRate < 8000 || render.sampleRate > 192000) failures.push(`implausible sample rate ${render.sampleRate}`);
    if (render.frames <= 0) failures.push('render-probe returned no frames');
    if (render.peak < MIN_PEAK) failures.push(`render-probe PCM is silent (peak ${render.peak})`);
  }
  if (!report.bytesTransferred) failures.push('the request bytes were copied, not transferred');
  if (mounted && render.type === 'rendered' && !report.appVsProbe?.ok) {
    failures.push(`the app's worker render does not match render-probe: ${JSON.stringify(report.appVsProbe)}`);
  }
  if (options.tone && !report.audio?.ok) {
    failures.push(`audio output: ${report.audio?.reason ?? 'the worklet output was not captured'}`);
  }

  console.log('');
  console.log(`app playback: worker ${play.workerStarted ? 'started' : 'NOT started'}; ` +
    `${play.cacheMiss ?? 'no cache miss'}; ${play.workerRender ?? 'no worker render'}; ` +
    `${play.writeComplete ?? 'no completed cache write'}; main-thread core modules: ` +
    `${play.pageCoreGlobals?.length ? play.pageCoreGlobals.join(', ') : 'none'} (${play.ms} ms)`);
  console.log(`pong: ${report.pong?.type === 'pong' ? 'ok' : 'FAILED'} (${report.msToPong.toFixed(1)} ms after new Worker)`);
  console.log(`load-core ${options.core}: ${report.loadCore?.type === 'core-loaded' ? 'ok' : 'FAILED'} ` +
    `(${report.msToLoadCore.toFixed(1)} ms after new Worker)`);
  if (render.type === 'rendered') {
    console.log(`render-probe: ${render.frames} frames at ${render.sampleRate} Hz, peak ${render.peak}, ` +
      `rms ${render.rms.toFixed(1)} in ${report.renderMs.toFixed(1)} ms`);
    const match = report.appVsProbe ?? {};
    console.log(`app render vs render-probe: ${match.ok ? 'identical' : 'DIFFERENT'} over ${match.comparedFrames} ` +
      `frames (render ${match.render}, ${match.chunks} chunk(s), ${match.appFrames} frames appended` +
      `${match.mismatchedSamples ? `, ${match.mismatchedSamples} samples differ from frame ${match.firstMismatchFrame}` : ''}` +
      `${match.reason ? `: ${match.reason}` : ''})`);
  }
  if (options.tone && report.audio) {
    const captured = report.audio;
    console.log(`audio output: ${captured.ok ? 'ok' : 'FAILED'} — ${captured.frames} frames at ${captured.sampleRate} Hz ` +
      `(${captured.blocks} block(s), ${captured.inputBufferChannels} input channel(s)); left peak ` +
      `${captured.leftPeak.toFixed(3)} rms ${captured.leftRms.toFixed(3)} (${TONE_LEFT_HZ}/${TONE_RIGHT_HZ} Hz power ` +
      `${captured.leftOwnPower.toExponential(2)}/${captured.leftOtherPower.toExponential(2)}), right peak ` +
      `${captured.rightPeak.toFixed(3)} rms ${captured.rightRms.toFixed(3)} (${TONE_RIGHT_HZ}/${TONE_LEFT_HZ} Hz power ` +
      `${captured.rightOwnPower.toExponential(2)}/${captured.rightOtherPower.toExponential(2)})` +
      `${captured.reason ? `: ${captured.reason}` : ''}`);
  }
  console.log(`gba in worker: ${report.workerGba?.type === 'core-loaded' ? 'loads' : 'does not load'} ` +
    `(${JSON.stringify(report.workerGba)})`);
  console.log(`gba on main thread: ${report.mainThreadGba.ok ? 'loads' : 'does not load'} ` +
    `(${JSON.stringify(report.mainThreadGba)})`);
  const pageErrorsAfterLoad = pageErrors.slice(pageErrorsAtLoad.length);
  console.log(`page console errors after load: ${pageErrorsAfterLoad.length}`);
  for (const error of pageErrorsAfterLoad) console.log(`    ${error}`);
  if (pageErrorsAfterLoad.length) {
    failures.push(`page console errors after load:\n    ${pageErrorsAfterLoad.join('\n    ')}`);
  }

  if (failures.length) {
    console.error(`\nFAILED:\n  ${failures.join('\n  ')}`);
    return 1;
  }
  console.log('\nOK: the page loads cleanly, the app renders the track in the emulator worker, its render matches ' +
    'render-probe, and the worker answers ping, load-core and render-probe.');
  return 0;
}

main()
  .then((code) => { cleanup(); process.exit(code); })
  .catch((error) => {
    console.error(`\nFAILED while ${step}: ${error instanceof NoAnswer ? error.message : error.stack ?? error}`);
    cleanup();
    process.exit(1);
  });
