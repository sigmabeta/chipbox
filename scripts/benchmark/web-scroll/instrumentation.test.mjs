// node --test scripts/benchmark/web-scroll/instrumentation.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { INSTRUMENTATION_SOURCE, longTasksInWindow } from './instrumentation.mjs';

const task = (startTime, duration) => ({ startTime, duration, name: 'self' });

test('a long task counts for every window it overlaps', () => {
  const window = [1_000, 6_000];
  const counted = (entry) => longTasksInWindow([entry], ...window).length === 1;
  assert.equal(counted(task(2_000, 80)), true, 'inside');
  assert.equal(counted(task(950, 120)), true, 'starts before the window and runs into it');
  assert.equal(counted(task(5_990, 60)), true, 'starts at the end and runs past it');
  assert.equal(counted(task(500, 6_000)), true, 'spans the whole window');
  assert.equal(counted(task(900, 100)), false, 'ends exactly as the window starts');
  assert.equal(counted(task(6_001, 60)), false, 'starts after the window');
});

test('the page script carries the same rule and parses', () => {
  assert.ok(INSTRUMENTATION_SOURCE.includes(longTasksInWindow.toString()));
  assert.doesNotThrow(() => new Function(INSTRUMENTATION_SOURCE));
});
