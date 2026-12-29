// psf-songs.mjs — tiny endless songs for the PSF-family cores, for web-instances.mjs.
//
// They are the songs of SyntheticPsfSongs.kt, which explains the bytes.

import { crc32, deflateSync } from 'node:zlib';

const SAMPLE = 0x1000;
const SAMPLE_COUNT = 64;

export function ncsf(sampled, noteLength) {
  const file = memory(0x400);
  const header = (at, type, blocks) => {
    file.text(at, type);
    file.ints(at + 4, 0x0100feff, 0x100);
    file.shorts(at + 12, 0x10, blocks);
  };
  header(0, 'SDAT', 3);
  file.ints(0x10, 0, 0, 0x40, 0x60, 0xa0, 0x40);

  file.text(0x40, 'INFO');
  file.ints(0x44, 0x60, 0x28, 0, 0x3c, 0x50);
  file.ints(0x68, 1, 0x30);
  file.bytes(0x76, 127);
  file.ints(0x7c, 1, 0x44);
  file.shorts(0x84, 1, 0, 0, 0xffff, 0xffff, 0xffff);
  file.ints(0x90, 1, 0x58);
  file.shorts(0x98, 2);

  file.text(0xa0, 'FAT ');
  file.ints(0xa4, 0x3c, 3);
  [0x100, 0x200, 0x300].forEach((offset, i) => file.ints(0xac + i * 16, offset, 0x100));

  const sequence = [0xc7, 1, 0x81, 0, 0xa0, 0xc4, 0x9c, 0xff, 100, 0, 60, 127, noteLength, 0x94, 4, 0, 0];
  header(0x100, 'SSEQ', 1);
  file.text(0x110, 'DATA');
  file.ints(0x114, 12 + sequence.length, 0x1c);
  file.bytes(0x11c, ...sequence);

  header(0x200, 'SBNK', 1);
  file.text(0x210, 'DATA');
  file.ints(0x238, 1, (sampled ? 1 : 2) | (0x40 << 8));
  file.shorts(0x240, sampled ? 0 : 3, 0);
  file.bytes(0x244, 60, 127, 127, 127, 127, 64);

  header(0x300, 'SWAR', 1);
  file.text(0x310, 'DATA');
  file.ints(0x338, 1, 0x40);
  file.shorts(0x340, 0x0101, 16000, 1047, 0);
  file.ints(0x348, 16);
  file.square(0x34c, 32);
  return psf(0x25, file.data, new Uint8Array(4));
}

export function ssf(step) {
  const image = memory(0x1100, false);
  image.ints(0, 0x7000, 0x100);
  image.shorts(0x100, 0x4bf9, 0x0010, 0x0000, 0x3b7c, 0x000f, 0x400, 0x3b7c, SAMPLE, 0x002, 0x3b7c, 0, 0x004,
    0x3b7c, SAMPLE_COUNT, 0x006, 0x3b7c, 0x001f, 0x008, 0x3b7c, 0x001f, 0x00a, 0x3b7c, 0, 0x00c,
    0x3b7c, 0xe000, 0x016, 0x3b7c, 0x1820, 0x000, 0x323c, 0, 0x3b41, 0x0010, 0x0641, step, 0x0241, 0x03ff,
    0x303c, 0x0400, 0x51c8, 0xfffe, 0x6000, 0xffea);
  image.square(SAMPLE, SAMPLE_COUNT);
  return psf(0x11, join(new Uint8Array(4), image.data));
}

export function dsf(step) {
  const image = memory(0x1100);
  image.ints(0, 0xe3a00502, 0xe2801b0a, 0xe3a0200f, 0xe5812000, 0xe28f1030, 0xe8b1000c, 0xe7803002, 0xe3520000,
    0x1afffffb, 0xe2844000 | step, 0xe20440ff, 0xe5804018, 0xe3a05b01, 0xe2555001, 0x1afffffd, 0xeafffff8);
  image.ints(0x48, 0x04, SAMPLE, 0x08, 0, 0x0c, SAMPLE_COUNT, 0x10, 0x1f, 0x14, 0x1f, 0x24, 0xf00, 0x28, 0x20,
    0x00, 0xc200);
  image.square(SAMPLE, SAMPLE_COUNT);
  return psf(0x12, join(new Uint8Array(4), image.data));
}

export function twosf(step) {
  const rom = memory(0x400);
  rom.ints(0x20, 0x200, 0x02000000, 0x02000000, 0x10);
  rom.ints(0x30, 0x240, 0x02380000, 0x02380000, 0x100);
  rom.ints(0x200, 0xeafffffe);
  rom.ints(0x240, 0xe3a00301, 0xe2800b01, 0xe28f1040, 0xe891017c, 0xe5802100, 0xe5803004, 0xe580500c, 0xe5804008,
    0xe5806000, 0xe5804088, 0xe5808080, 0xe2844000 | step, 0xe3844a0f, 0xe3c44b02, 0xe1c040b8, 0xe1c048b8,
    0xe3a07a01, 0xe2577001, 0x1afffffd, 0xeafffff6);
  rom.ints(0x290, 0x807f, 0x02380080, 0x0001f000, 15, 0xc840007f, 0xe3400040);
  rom.ints(0x2c0, 40 << 16);
  for (let i = 0; i < 60; i++) rom.bytes(0x2c4 + i, i % 8 < 4 ? 0x35 : 0xbd);
  const map = memory(8);
  map.ints(0, 0, 0x400);
  return psf(0x24, join(map.data, rom.data));
}

export function usf(step) {
  const ram = 0x75c;
  const registers = memory(ram);
  registers.ints(0, 0x23d8a6c8, 0x400000);
  registers.ints(0x48, 500000, 0x80001000);
  registers.ints(0x250 + 11 * 4, 0x70000000, 0x34000000);
  registers.ints(0x3e8 + 6 * 4, 525);

  const program = memory(0x100);
  program.ints(0, 0x3c08a404, 0x3c09a450, 0x240b05f1, 0xad2b0010, 0x240b0001, 0xad2b0008, 0x240b0005, 0x3c0c0020,
    0x340d4000, 0x240f0002, 0x44cff800, 0xad0b0010, 0x46800020, 0xad2c0000, 0xad2d0004, 0x1000fffb, 0);
  const decoder = new Uint8Array(1488).fill(69).fill(70, 0, 901);
  const args = memory(20, false);
  args.ints(0, 0x10000, 0x200000);
  args.shorts(8, 256, 0x0201, 32, 8, 0x0100);
  const blocks = new Uint8Array(32 * 8 * 4 * 8);
  for (let block = 0; block < 32 * 8 * 4; block++) {
    blocks.fill(block % 4 < 2 ? 16 + (block * step) % 224 : 128, block * 8 + 1, block * 8 + 6);
  }
  const task = memory(0x40);
  task.ints(0, 1, 0, 0, 0x100, 0x2000, 0);
  task.ints(0x30, 0x3000, 0x20);

  const start = memory(8);
  start.ints(0, 0, 0x34365253);
  const section = (address, bytes) => {
    const header = memory(8);
    header.ints(0, bytes.length, address);
    return join(header.data, bytes);
  };
  const swapWords = (bytes) => bytes.map((_, i) => bytes[i ^ 3]);
  return psf(0x21, new Uint8Array(0), join(
    start.data,
    section(0, registers.data),
    section(ram + 0x1000, program.data),
    section(ram + 0x2000, swapWords(decoder)),
    section(ram + 0x3000, swapWords(args.data)),
    section(ram + 0x10000, swapWords(blocks)),
    section(ram + 0x400000 + 0xfc0, task.data),
    new Uint8Array(4),
  ));
}

/** A PSF container, whose version says which console it is for, around an uncompressed program. */
export function psf(version, exe, reserved = new Uint8Array(0)) {
  const compressed = exe.length ? deflateSync(exe) : exe;
  const header = memory(16);
  header.text(0, 'PSF');
  header.bytes(3, version);
  header.ints(4, reserved.length, compressed.length, crc32(compressed));
  return join(header.data, reserved, compressed);
}

function join(...parts) {
  return new Uint8Array(Buffer.concat(parts));
}

/** Zeroed bytes with writers for text, bytes, 16 and 32 bit values, and one period of a square wave. */
function memory(size, littleEndian = true) {
  const data = new Uint8Array(size);
  const view = new DataView(data.buffer);
  const shorts = (at, ...values) => values.forEach((value, i) => view.setUint16(at + i * 2, value, littleEndian));
  return {
    data,
    shorts,
    text: (at, text) => data.set(Buffer.from(text, 'latin1'), at),
    bytes: (at, ...values) => data.set(values, at),
    ints: (at, ...values) => values.forEach((value, i) => view.setUint32(at + i * 4, value, littleEndian)),
    square: (at, samples) => {
      for (let i = 0; i < samples; i++) shorts(at + i * 2, i < samples / 2 ? 0x4000 : 0xc000);
    },
  };
}
