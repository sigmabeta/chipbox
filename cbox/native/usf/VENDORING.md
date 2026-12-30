# Vendored USF core — lazyusf2

This tree is a vendored copy of the **lazyusf2** Nintendo 64 RSP/RCP emulator
(the `r4300/`, `rsp_hle/`, `rsp_lle/`, `ai/`, `pi/`, `rdp/`, `ri/`, `si/`,
`vi/`, `main/`, `memory/`, `usf/` directories). Upstream:

- https://github.com/kode54/lazyusf2

The chipbox JNI glue around it (`Usf.cpp`, `Usf.h`, `kotlin-jni.cpp`,
`Usf_Web.cpp`, `CMakeLists.txt`, `Emscripten.Makefile`) is ours and has no
upstream counterpart.

## Sync status — synced 2026-06-01 to upstream `f771b33` (2026-03-09)

The vendored core originated as **Juergen Wothke's 2018 lazyusf fork**
(`_wothke/n64plug.cpp`, *"Based on kode54's lazyusf2, patched to not rely on
foobar2000"*), branched from `kode54/lazyusf2` at roughly `311b9a3~1` (just
before the 2022-02 *"Update lazyusf2 from Cog and mupen64plus"*). On 2026-06-01
it was synced forward to upstream HEAD `f771b33` via a phased, corpus-validated
3-way merge (see history below), **keeping the Wothke interrupt model**.

### Build surface

`CMakeLists.txt` builds the **cached-interpreter + RSP-HLE** configuration
(`r4300/empty_dynarec.c`; no `r4300/x86`, `r4300/x86_64`, or `new_dynarec`).
Every recompiler directory is **dead code in the shipped binary** and was left
untouched by the sync — it can never be the cause of a runtime difference. The
merge surface was the `usf_SRCS` list (Android `.so`, JVM, and WASM share it).

### Local changes kept (do not let an upstream sync clobber these)

The deliberate divergence is the **interrupt model**: this fork uses the older
mupen64plus model and **lacks kode54's `cycle_count` interrupt-accuracy rework**.
This was preserved (see "deliberately skipped" below). The files that differ
from upstream HEAD because of it:

- **`usf/usf_internal.h`** — no `int cycle_count;` field in `usf_state_t`
  (upstream HEAD has it; the Wothke fork removed it).
- **`r4300/interupt.c`** — the Wothke `SPECIAL_INT` / `SPECIAL_done` scheduling
  and the *"hack-fix for freezing in Perfect Dark"*. (Cog's only change to this
  region was trailing whitespace; the merge kept ours.)
- **`r4300/exception.c`, `r4300/r4300.c`, `r4300/cached_interp.c`** — Wothke's
  no-`cycle_count` bodies, with Cog's harmless `#ifdef DYNAREC` dead-code guards
  and the `asm volatile`→`__asm __volatile` portability rename merged in.
- **`main/savestates.c`** — Wothke savestate shape (no `cycle_count`).
- **`ai/ai_controller.c`** — Wothke's early `CP0_COUNT_REG` return and the
  `& ~7` mask on `remaining_dma_duration` (kept on top of Cog's `dcb966f`
  register-mirroring change).
- **`r4300/cp0.c`, `r4300/mi_controller.c`, `r4300/pure_interp.c`** — local-only
  changes; upstream did not touch these in `311b9a3..f771b33`, so they were left
  exactly as the fork had them.

### Local change for several instances (preserve on sync)

- **`rsp_hle/hvqm.c`**: the HVQM2 decoder's arguments are a local of `hvqm2_decode`,
  passed to `process_info`, instead of a file-level static, which songs playing at once
  would overwrite while decoding. Pinned by `UsfInstancesTest` in `:testing:abrender`.

It was the only writable static in the build surface: everything else is in the
`usf_state_t` that each instance allocates.

The interpreter also changes state outside it: `set_rounding` in `r4300/fpu.h` sets the
host thread's rounding mode. `Usf.cpp` puts the thread's mode back after every render and
gives the song its own again before the next, so call the core only through
`UsfInstance::render`.

### Local performance changes (preserve on sync; output-preserving)

The RSP-perf work edits vendored `rsp_lle/` files to cut per-instruction overhead
in the LLE audio interpreter. An upstream sync must keep these (or re-derive the
equivalent); each was A/B-validated bit-identical on arm64 and x86_64:

- **`rsp_lle/execute.h`** — `run_task` hoists the loop-invariant state pointers
  (`IMEM`, `DMEM`, `SR`, `g_sp.regs`, `g_sp.regs2`) into locals, and dispatches
  vector ops via a direct `switch (opcode)` instead of the `COP2_C2[opcode]`
  function-pointer table.
- **`rsp_lle/vu/vu.h`** — the `COP2_C2[64]` table was removed (the switch replaces
  it); opcodes without a dedicated case still behave like `res_V`.
- **`rsp_lle/vu/shuffle.h`** — `SHUFFLE_VECTOR` early-returns when `e <= 1` (the
  shuffle is then the identity), and on AArch64 does the NEON shuffle with one
  `vqtbl1q_s8` (full 16-byte table lookup) instead of two `vtbl2_s8` halves.

**Verified on the device (arm64).** The four cuts are output-preserving on
arm64, not just on the host: an on-device `abrender` render on a Pixel 6a
(`arm64-v8a`, Android 13) is **10/10 bit-identical** to the pre-change arm64
render over the fixed 10-track USF corpus (`*.miniusf`, 30 s each), and the
x86-64 host render is **10/10 identical** to the x86-64 baseline. The perfbench
audio axis (same corpus, 30 s × 3 repeats, Pixel 6a) attributes the gain
cumulatively — one cut added per build, five runs per stage, ratio > 1 = faster
than the pre-change baseline:

| cumulative stage | geomean | marginal |
| --- | --- | --- |
| ticket-01 NEON only (control) | 1.145x | — |
| + pointer hoisting | 1.155x | **+0.88%** |
| + identity-shuffle skip | 1.152x | −0.31% |
| + inlined dispatch | 1.147x | −0.37% |
| + AArch64 `vqtbl1q_s8` | 1.152x | +0.42% |

Pointer hoisting is the only cut with a clear net win; the other three are each
≈±0.4% and, in this cumulative order, partly cancel — the full ticket-02 build
is **1.152x**, only ~+0.6% over ticket-01's 1.145x. The per-cut differences are
near the edge of what five device runs resolve (per-run spread ≈0.1–0.3%), so
treat cuts 2–4 as small, not zero.

### Undefined behaviour that 32-bit ARM exposes (preserve on sync)

- **`rsp_lle/su.h`**: `MASK_SA` always masks the shift count. It used to do so only on Android and
  leave the rest to the CPU, but 32-bit ARM shifts by the low 8 bits, not the low 5.
- **`rsp_lle/su.h`, `rsp_lle/execute.h`**: halfwords in `DMEM` and in the vector registers go through `unaligned_short`,
  as a microcode can address them at odd bytes.

### Local fixes to the NEON opcodes (preserve on sync)

The scalar branches in `rsp_lle/vu/` are the reference, and the NEON ones must give the same register,
accumulator and flags. Upstream's didn't, for these:

- **`clamp.h`** (`UNSIGNED_CLAMP`, used by VMACU): it read its temporary before filling it.
- **`vmulf.h`, `vmulu.h`, `vmacf.h`, `vmacu.h`, `vmadh.h`**: -32768 × -32768 saturated in the accumulator.
  VMULU also gave 0x8001 for that product instead of 65535.
- **`vabs.h`, `vch.h`, `veq.h`, `vnor.h`, `vsaw.h`**: wrong results for some operands, `vce` or `clip` not
  written, the destination not written, and a read past a table for an illegal element.

`UsfVectorTest` in `:testing:abrender` runs every opcode through both branches. For that, host builds
compile the interpreter a second time without NEON (`rsp_lle/vector_test.c`). It can only fail on an arm64
host; elsewhere both sides are the scalar code. Two things it leaves alone:

- The scalar VMULF and VSUBC read their first source again after writing the destination, so they give a
  wrong result when both are the same register. The NEON code doesn't.
- On every CPU, VABS gives VT + 1 when VS is 0 and (VT ^ 1) + 1 when VS is positive, where the comment
  above it expects 0 and VT.

### Local additions to the build

- **`rsp_hle/hvqm.c` + `rsp_hle/re2.c`** were vendored and added to `usf_SRCS`
  (and the `Emscripten.Makefile` OBJS). Cog's `rsp_hle/hle.c` references
  `hvqm2_decode_sp1_task` / `hvqm2_decode_sp2_task` / `decode_video_frame_task`
  unconditionally in its ucode dispatch table, so without these two files the
  library fails to load (undefined symbols). The original sync plan proposed
  skipping them "until a track needs them" — that was wrong; they are mandatory
  at this revision.

### Upstream-only changes we deliberately skipped

- **The kode54 `cycle_count` interrupt-accuracy model** (the "Option B" rework).
  The A/B corpus (below) showed the Wothke model leaving no track measurably
  wrong, so adopting `cycle_count` — which would also mean dropping the Perfect
  Dark hack-fix — was not worth the regression risk.
- **The dead-code recompilers** (`r4300/x86`, `r4300/x86_64`, `new_dynarec`).
  Not compiled in this configuration, so not synced.

## Corpus validation (A/B, 244-track USF corpus)

Each phase was rendered over a 244-game USF corpus and diffed against the prior
build with `testing/abrender` (12-way parallel; see its README). Cumulative result,
pre-sync vs fully-synced:

- **215 bit-identical**, **23 changed**, **6 pre-existing failures unchanged**,
  **0 regressions** (no track went silent or newly errored).
- ~15 of the 23 are below ~−50 dBFS diff-RMS (numerically negligible/inaudible);
  ~8 are subtly audible (`ΔRMS ≈ 0`, waveform differences) on big-name titles —
  Zelda OoT & Majora's Mask, Super Mario 64, Star Fox 64, Mario Kart 64, Doshin.
  All of the audible ones were bisected to a single upstream commit — see
  "What the audible changes are" below.
- The 6 failures are pre-existing and unrelated to the sync: 5 tracks
  crash/hang in an uninterruptible native call, 1 is an invalid rip. They fail
  identically before and after.
- **Conker's Bad Fur Day** renders **silent** both before and after. Cog's
  *"fixes a major crash with Conker"* is moot here (the Wothke fork never
  crashed on it — it rendered silent, and still does); the silence is a separate,
  pre-existing issue.

## What the audible changes are (bisected & verified)

**USF audio is rendered by the low-level RSP interpreter (LLE), not HLE.**
`Usf.cpp` calls `usf_set_hle_audio(state_, 0)`, so in `rsp_lle/rsp.c`'s
`real_run_rsp`, audio tasks (`OSTask.type == M_AUDTASK`) fall through to
`run_task()` (the cycle-accurate-ish LLE in `rsp_lle/execute.h`). Only graphics
DLists use the HLE engine. **Consequence:** the Cog RSP-HLE alist rewrite
(`alist*.c`, `audio.c`, `musyx.c`, …) does **not** affect USF audio output here —
it is on a path chipbox doesn't take for audio.

The audible changes are confined to **re-ripped sets** and trace to a single
upstream commit, **`421f00b` "Fix playback for several USFs."** Bisection
(revert one file, rebuild, compare PCM hashes to the pre-sync render) ties them
to two things the Wothke fork had disabled and this sync restores:

- **`rsp_lle/execute.h`** — two `check_interupt(state)` calls in the LLE RSP
  execution loop the fork had commented out.
- **`main/main.c`** — the AI FIFO-full interrupt setup and the SI/AI/PI/DP
  `g_delay_*` timing block (the latter gated on `_enablecompare && _enablefifofull`).

**Why only re-rips change: they opt into hardware-accurate interrupt timing; the
originals don't.** Reading the USF tags directly, original rips carry no accuracy
tags, while `[fixed]`/`[rr]`/`[rerip]` rips set one or both of (chipbox reads
both in `Usf.cpp` → `usf_set_compare`/`usf_set_fifo_full`):

- **`_enablecompare`** → enables the R4300 Count/Compare **timer interrupt**
  (`interupt.c` `compare_int_handler` → `raise_maskable_interrupt`).
- **`_enablefifofull`** → enables the AI (audio) **FIFO-full** interrupt + status,
  and with `_enablecompare` the delay-slot timing above.

A music driver that waits on those interrupts only plays right when the emulator
services them; the fork's disabled servicing ignored the re-rips' request, and
`421f00b` restores it. Over all 1022 tracks of the affected games the split is
sharp: **≈100% of `[fixed]`/`[rr]`/`[rerip]` tracks change** (Majora's Mask
[fixed] 117/118, OoT [fixed] 109/109, Star Fox 64 [fixed] 45/45) and **≈0% of the
original rips do** (Majora's 0/118, Mario Kart original 0/58, SM64 1996 0/38).
The differences are timing/phase-level — coherent music shifted slightly, not
tonal — i.e. the intended accurate-timing playback, not a regression.

This is the strongest claim the corpus supports; it is *not* a measurement
against real N64 hardware (the in-tree LLE can't serve as an oracle — forcing it
for all tasks deadlocks, as it's wired only as a fallback for unknown ucodes).
The exact path is entangled — a `_enablecompare` IRQ is *raised* in `interupt.c`
but only matters once `execute.h` *services* it — so we don't claim a clean
one-file-per-game mapping, only that all of it is `421f00b`'s restored interrupt
handling acting on the re-rips' accuracy flags.

**Per-architecture note:** the vendored NEON vector path
(`ARCH_MIN_ARM_NEON` in `rsp_lle/vu/*.h`) is compiled for **ARM** targets —
Android `arm64-v8a` and `armeabi-v7a`, and native `aarch64`/`arm64` hosts, selected by arch in
`CMakeLists.txt`. x86_64 (the JVM host and the `x86_64` Android ABI) still
compiles the scalar fallbacks; `ARCH_MIN_SSE2` stays deliberately unset. The
corpus numbers above are from a scalar (x86-64) render, which is what arm64
produced before NEON was enabled.

**Verified on arm64 (device).** Enabling NEON is output-preserving and faster on
arm64: an on-device `abrender` render over the 10-track USF corpus (Pixel 6a,
`arm64-v8a`, Android 13) is **10/10 bit-identical** to the pre-change arm64
render, the x86-64 host render is unchanged (10/10), and the perfbench audio
axis (same corpus) records a **1.15x** geometric mean over the pre-change scalar
build. This is the base the ticket-02 cuts build on.

**Verified on armeabi-v7a (device).** On a Galaxy A13 with a 32-bit system, 20 seconds
of each of 10 songs render bit-identically with NEON and with the scalar code, and match an arm64
render. NEON plays them at 4.1x real time overall (slowest song 2.2x), the scalar code at
3.7x (2.0x).

`ac47dbe`'s VNE fix in `rsp_lle/vu/vne.h` lives inside `#ifdef ARCH_MIN_ARM_NEON`,
so it was **inert** while the NEON path was never compiled (every target used the
scalar branch, which had the correct behaviour all along). Now that arm64
compiles the NEON path, that fix becomes live there: the NEON not-equal opcode
produces the same `0`/`1` comparison mask as the scalar loop, so output is
unchanged.

## If you re-sync in the future

Do **not** copy the tree over wholesale. Add the upstream repo as a remote,
fetch it, and `git apply --3way` upstream commits onto this tree in phases,
A/B-testing the corpus between phases. The one merge conflict to expect is the
`interupt.c` `SPECIAL_INT` block (resolve "ours"); everything else 3-way-merges
clean. Preserve the interrupt-model divergence (Option A) above unless the corpus
proves a specific track needs `cycle_count`, and keep `hvqm.c`/`re2.c` in the
build.
