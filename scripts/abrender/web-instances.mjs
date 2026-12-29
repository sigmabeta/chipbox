#!/usr/bin/env node
//
// web-instances.mjs — check that emulator instances in one WASM module are independent, under Node.
//
// The web counterpart of `instances.sh`: per core, two songs are rendered alone, then interleaved on
// the module's one thread with uneven buffer sizes, and must give the same PCM. In each interleaved
// round one song loads while the other is playing and is destroyed before it ends; a song that ends
// before both are playing proves nothing and fails.
//
// Usage (build the modules first: `./gradlew :apps:js:copyEmulatorWasm -Psage.js=true ...`):
//   node scripts/abrender/web-instances.mjs [--wasm-dir DIR] [--core NAME]... [--seconds N] [--rounds N]
//
// To add a core, give it an entry in CORES. Exit codes: 0 = pass, 1 = a check failed, 2 = bad usage or
// a missing module.

import { existsSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { dsf, ncsf, ssf, twosf, usf } from './psf-songs.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const BUFFER_SIZES = [4096, 1021, 2055, 333, 3001];
const LEAD_BUFFERS = 3;

// Per core: its module file, and two different synthetic songs, each a name and a function that loads
// it into an instance and returns the load export's result code.
const CORES = {
  gme: { module: 'chipbox_gme', songs: [gmeSong('nsf', nsf()), gmeSong('spc', spc())] },
  ncsf: psfCore('ncsf', { sampled: ncsf(true, 6), chip: ncsf(false, 5) }),
  ssf: psfCore('ssf', { ssf: ssf(3), dsf: dsf(11) }),
  usf: psfCore('usf', { dark: usf(3), bright: usf(7) }),
  twosf: psfCore('twosf', { slow: twosf(3), fast: twosf(11) }),
};

const options = parseOptions(process.argv.slice(2));
let failed = false;
for (const name of options.cores) {
  const problems = await checkCore(name);
  console.log(`${name.padEnd(10)} ${problems.length ? 'FAIL' : 'PASS'}`);
  for (const problem of problems) console.log(`    ${problem}`);
  failed ||= problems.length > 0;
}
process.exit(failed ? 1 : 0);

async function checkCore(name) {
  const core = CORES[name];
  const module = await loadModule(core.module);
  const players = core.songs.map((song, slot) => () => startRun(module, name, song, slot));
  const alone = (start) => {
    const run = start();
    while (!run.done) run.step();
    return run.finish();
  };

  const solo = players.map(alone);
  const problems = [];
  solo.forEach((render, i) => {
    if (render.frames === 0) problems.push(`${core.songs[i].name} alone: no audio produced`);
    else if (render.peak === 0) problems.push(`${core.songs[i].name} alone: silent`);
  });
  // Rendered with the first song's buffer sizes, since the sizes alone can change the PCM.
  if (alone(() => startRun(module, name, core.songs[1], 0)).hash === solo[0].hash) {
    problems.push('both songs render the same PCM');
  }
  if (problems.length) return problems;

  const compare = (how, renders) => renders.forEach((render, i) => {
    if (render.frames !== solo[i].frames || render.hash !== solo[i].hash) {
      problems.push(`${core.songs[i].name} ${how}: the PCM differs from the solo render`);
    } else if (!render.overlapped) {
      problems.push(`${core.songs[i].name} ${how}: ended before both songs were playing, so proves nothing`);
    }
  });
  compare('alone, second time', players.map(alone));
  for (let round = 1; round <= options.rounds; round++) {
    const outer = (round + 1) % 2;
    const renders = [];
    const outerRun = players[outer]();
    for (let i = 0; i < LEAD_BUFFERS; i++) outerRun.step();
    const innerRun = players[1 - outer]();
    innerRun.step();
    outerRun.markOverlap();
    innerRun.markOverlap();
    while (!innerRun.done) {
      outerRun.step();
      innerRun.step();
      innerRun.step();
    }
    renders[1 - outer] = innerRun.finish();
    while (!outerRun.done) outerRun.step();
    renders[outer] = outerRun.finish();
    compare(`interleaved, round ${round}`, renders);
  }
  return problems;
}

/** A render in progress on an instance of its own, through chipbox_instance_web.h's exports. */
function startRun(module, core, song, slot) {
  const call = (name, ...args) => module[`_chipbox_${core}_${name}`](...args);
  const handle = call('create');
  if (song.load(module, handle) !== 0) {
    throw new Error(`${song.name}: ${module.UTF8ToString(call('last_error', handle))}`);
  }
  const target = module._malloc(Math.max(...BUFFER_SIZES) * 4);
  const wanted = options.seconds * call('sample_rate', handle);
  const run = { done: false, step, markOverlap, finish };
  let frames = 0;
  let framesBeforeOverlap = 0;
  let peak = 0;
  let hash = 0x811c9dc5;
  let size = slot;

  function step() {
    if (run.done) return;
    const produced = call('play', handle, target, Math.min(BUFFER_SIZES[size++ % BUFFER_SIZES.length], wanted - frames));
    // The heap view is read after the render, because a render may grow the heap.
    for (const sample of module.HEAP16.subarray(target >> 1, (target >> 1) + produced * 2)) {
      peak = Math.max(peak, Math.abs(sample));
      hash = Math.imul(hash ^ (sample & 0xffff), 0x01000193) >>> 0;
    }
    frames += produced;
    run.done = produced <= 0 || frames >= wanted;
  }

  // Only audio produced after this counts as overlapping the other song.
  function markOverlap() {
    framesBeforeOverlap = frames;
  }

  function finish() {
    module._free(target);
    call('destroy', handle);
    return { frames, peak, hash, overlapped: frames > framesBeforeOverlap };
  }

  return run;
}

/** The modules are built for browsers, so under Node they need their .wasm handed over. */
async function loadModule(file) {
  const loader = join(options.wasmDir, `${file}.js`);
  const binary = join(options.wasmDir, `${file}.wasm`);
  if (!existsSync(loader) || !existsSync(binary)) fail(`no ${file}.js and .wasm in ${options.wasmDir}`);
  const factory = createRequire(import.meta.url)(loader);
  return factory({ wasmBinary: readFileSync(binary) });
}

function gmeSong(name, bytes) {
  return {
    name,
    load(module, handle) {
      const ptr = module._malloc(bytes.length);
      module.HEAPU8.set(bytes, ptr);
      const result = module._chipbox_gme_load_data(handle, ptr, bytes.length, 0);
      module._free(ptr);
      return result;
    },
  };
}

/** A core that loads PSF files by path, so its songs go through the module's in-memory file system. */
function psfCore(core, songs) {
  return {
    module: `chipbox_${core}`,
    songs: Object.entries(songs).map(([name, bytes]) => ({
      name,
      load(module, handle) {
        const path = `/${name}.${core}`;
        module.FS.writeFile(path, bytes);
        const size = module.lengthBytesUTF8(path) + 1;
        const ptr = module._malloc(size);
        module.stringToUTF8(path, ptr, size);
        const result = module[`_chipbox_${core}_load_file`](handle, ptr);
        module._free(ptr);
        return result;
      },
    })),
  };
}

/** The songs of SyntheticGmeSongs.kt, which explains the bytes. */
function nsf() {
  const init = [0xa9, 0x01, 0x8d, 0x15, 0x40, 0xa9, 0xbf, 0x8d, 0x00, 0x40, 0xa9, 0x08, 0x8d, 0x01, 0x40,
    0xa9, 0x01, 0x8d, 0x03, 0x40, 0xa9, 0x00, 0x85, 0x10, 0x60];
  const play = [0x18, 0xa5, 0x10, 0x69, 0x01, 0x85, 0x10, 0x8d, 0x02, 0x40, 0x60];
  const file = new Uint8Array(0x80 + init.length + play.length);
  file.set([0x4e, 0x45, 0x53, 0x4d, 0x1a, 1, 1, 1, 0x00, 0x80, 0x00, 0x80, init.length, 0x80]);
  file.set([0xff, 0x40], 0x6e);
  file.set([0x1d, 0x4e], 0x78);
  file.set([...init, ...play], 0x80);
  return file;
}

function spc() {
  const file = new Uint8Array(0x10200);
  file.set(Buffer.from('SNES-SPC700 Sound File Data v0.30\x1a\x1a\x1b\x1e', 'latin1'));
  file.set([0x00, 0x04], 0x25);
  file[0x2b] = 0xef;
  const ram = (address, bytes) => file.set(bytes, 0x100 + address);
  ram(0x200, [0x00, 0x03, 0x00, 0x03]);
  ram(0x300, [0xb3, 0x77, 0x77, 0x77, 0x77, 0x88, 0x88, 0x88, 0x88]);
  ram(0x400, [0x8f, 0x4c, 0xf2, 0x8f, 0x01, 0xf3, 0x8f, 0x02, 0xf2, 0x3d, 0xd8, 0xf3, 0x8d, 0x00, 0xfe, 0xfe,
    0x2f, 0xf7]);
  const dsp = { 0x00: 0x60, 0x01: 0x60, 0x03: 0x08, 0x05: 0x8f, 0x06: 0xe0, 0x0c: 0x7f, 0x1c: 0x7f, 0x5d: 0x02,
    0x6c: 0x20 };
  for (const [register, value] of Object.entries(dsp)) file[0x10100 + Number(register)] = value;
  return file;
}

function parseOptions(args) {
  const parsed = { wasmDir: join(ROOT, 'apps/js/src/jsMain/resources/wasm'), cores: [], seconds: 5, rounds: 4 };
  for (let i = 0; i < args.length; i += 2) {
    const value = args[i + 1];
    if (value === undefined) fail(`${args[i]} needs a value`);
    if (args[i] === '--wasm-dir') parsed.wasmDir = resolve(value);
    else if (args[i] === '--core' && CORES[value]) parsed.cores.push(value);
    else if (args[i] === '--core') fail(`no check for core '${value}'; have ${Object.keys(CORES).join(', ')}`);
    else if (args[i] === '--seconds' && isPositiveInteger(value)) parsed.seconds = Number(value);
    else if (args[i] === '--rounds' && isPositiveInteger(value)) parsed.rounds = Number(value);
    else fail(`bad option ${args[i]} ${value}`);
  }
  if (!parsed.cores.length) parsed.cores = Object.keys(CORES);
  return parsed;
}

function isPositiveInteger(text) {
  return /^[1-9]\d*$/.test(text);
}

function fail(message) {
  console.error(`error: ${message}`);
  process.exit(2);
}
