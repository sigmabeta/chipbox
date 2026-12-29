# `:cbox:common:player:buffer:real`

> `RealBufferManager` — a bounded buffer queue with a pool of arrays that is replaced when the sample rate changes.

The `:real` implementation of `:cbox:common:player:buffer:api`. A single
`RealBufferManager` implements `ProducerBufferManager`, `ConsumerBufferManager`
and `BufferDebugSource` over two bounded coroutine `Channel`s. Depend on `:api`
for the interfaces; this module is the production binding, injected via
`:cbox:common:player:buffer:di`.

## Contents

| File | What it is |
| --- | --- |
| `RealBufferManager.kt` | The buffer manager. Holds one queue, `full: Channel<AudioBuffer>` (the consumer takes envelopes), and a `Pool` for the current sample rate with `empty: Channel<ShortArray>` (the producer borrows zeroed arrays). `setSampleRate` replaces the pool with one sized to `BUFFER_LENGTH_MILLIS` (500 ms) of audio in `BUFFER_SIZE_BYTES_DEFAULT` (8192-byte) chunks. |

Implementation notes worth knowing before touching it:

- **One queue for every rate.** Only the empty arrays belong to a sample rate. What was queued
  before a `setSampleRate` is the end of the previous track, and is played before anything of
  the new rate. A consumer parked in `waitForNextAudioBuffer` stays parked through a `reset()`
  or a rate change, until the next buffer comes.
- **The queue is bounded too** (`MAX_QUEUED_BUFFERS`), since tracks shorter than a pool whose
  rates alternate never run out of empty arrays.
- **A cancelled hand-over loses no array.** A pause can cancel the consumer when it has been
  handed a buffer but hasn't run yet. The queue then gives the array back to its pool
  (`onUndeliveredElement`); the same goes for a producer cancelled while it waits to send.
- **`reset()`** discards the pool and everything queued, so the next `setSampleRate` rebuilds
  unconditionally — needed because the manager is a process singleton and a
  surviving-process cold start can otherwise leave a stale, drained pool.
- **A pool takes back only its own arrays**, and never suspends to do it. An array of an
  earlier rate falls to GC: in the new pool it would be one too many, and the last array to
  come back would then park the consume loop.
- **`drain()`** must never suspend (it runs in the seek path). It discards what is queued at
  any rate, also while `setSampleRate` runs.
- **`discardBefore(seek)`** discards nothing itself: a stale buffer is dropped when its turn comes,
  so one that is sent only after the seek is caught as well. `reset()` forgets the number.
- `RealBufferManagerTest.kt` (`commonTest`) covers the pooling, rate changes, drain, reset and stale buffers,
  and `RealBufferManagerThreadsTest.kt` (`jvmTest`) a producer and a consumer on their own threads.

## Why depend on this module

Only `:cbox:common:player:buffer:di` depends on `:real` directly, to bind the single
`RealBufferManager` instance to all three `:api` interfaces in the `AppScope` graph.
Pipeline code depends on `:api`, not here. Tests that need a real (not faked) buffer
queue may depend on `:real`.

## Using it

```kotlin
// Constructed with a Hatchet logger; one instance serves all three roles.
val manager = RealBufferManager(hatchet)
val producer: ProducerBufferManager = manager
val consumer: ConsumerBufferManager = manager
val debug: BufferDebugSource = manager
```

In production this construction and the multi-interface binding happen in
`BufferModule` (`:di`), all `@SingleIn(AppScope::class)`.

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (+ `commonTest`, `jvmTest`)
- **SAGE/module dependencies:** `:cbox:common:player:buffer:api` (`api`), `:cbox:common:player:common:api`, `sage.common.logging`
