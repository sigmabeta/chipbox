# Vendored SSF core — `Core/`

`Core/` is a vendored copy of the **Highly Theoretical** Sega Saturn/Dreamcast
sound emulator (`Core/sega.c`, `satsound.c`, `dcsound.c`, `yam.c`, `arm.c`, the
`m68k/`, `c68k/` and `Starscream/` CPU cores). Upstream:

- https://bitbucket.org/losnoco/highly_theoretical.git (`Core/` subtree)

The chipbox JNI glue around it (`Ssf.cpp`, `Ssf.h`, `kotlin-jni.cpp`,
`Ssf_Web.cpp`, `CMakeLists.txt`) is ours and has no upstream counterpart.

## Shared data

Several instances run at once, so nothing may write shared data after the first load.
The core's writable statics are tables that `sega_init`, `arm_init` and `m68k_init`
fill once, during the first load that needs them, behind a built-already check:
`condtable`, `m68ki_instruction_jump_table` and `m68ki_cycles`. Keep those checks.

## Sync status — checked 2026-06-01 against upstream `2ddfa0e` (2025-10-10)

**We intentionally do not track upstream HEAD.** The vendored copy was taken
from upstream *before* the Oct 2025 `afb889e "Sync with Cog"` commit, and it has
since diverged in our favour. Re-syncing to current upstream would be a net
regression, so it is deliberately skipped.

### Local changes kept (do not let an upstream sync clobber these)

- **Low-pass filter fixes in `yam.c`** — the filter is moved before attenuation,
  clamped to ±0x8000, and given a zero-cutoff guard (`if(!f) s=0`). These are the
  2020 upstream commits `4bad9bd` / `2e73bc5` / `4209287`, which
  `afb889e "Sync with Cog"` later *dropped*. Removing them reintroduces audible
  filter clipping.
- **SCSP-only ring-pointer upkeep in `yam.c`** — the modulation ring and its rotation
  index are SCSP-only state (AICA has no `0x600` ring-buffer registers and no
  ring-based modulation read). `generate_samples` keeps the index in a local rather
  than in `state->bufptr`, and `render` seeds/advances the shared pointer only for
  `version == 1`. Output is bit-identical; an upstream sync would reintroduce the
  unconditional per-sample read/write of the shared pointer.
- **SCSP skips the AICA filter-envelope advance in `yam.c`** — `generate_samples`
  gates the low-pass filter-envelope block (`env_adjustrate` / `env_needstep`,
  `flv[]` / `lpflevel` / `lpfstate`) on `version != 1`. The envelope is AICA-only
  observable: PlayStatus exposes `lpfstate` / `lpflevel`, and AICA can set
  `LPOFF=1` while still surfacing them, so the gate is the format, not `lpoff`.
  SCSP never applies the filter, so its per-sample advance was dead work. Output is
  bit-identical; an upstream sync would reintroduce the advance on the SSF path.
- **SSF sorts channels only when modulation links exist, with a total-order comparator in
  `yam.c`** — the existing `version == 1` priority scan sets `sort_needed` when any
  channel's `mdxsl` or `mdysl` is nonzero. With no link, `qsort` and
  `render_priority_compare` are skipped and the render loop uses identity order.
  `render_priority_compare` orders by `priority_level` descending and breaks ties by
  ascending `channel_number`, so the result does not depend on the platform `qsort`'s
  stability: channel order is observable through the shared `randseed` (noise sampler /
  LFO modes), and an unstable `qsort` reorders equal-priority channels. A resync must
  keep the tie-break, or renders change on platforms whose `qsort` is unstable.
  `yam_render_priority_compare_for_test` exposes the comparator to
  `SsfChannelOrderTest` in `:testing:abrender`; both are chipbox test-seam additions,
  not upstream code.
- **Portable DSP microprogram predecode in `yam.c`** — `struct DSP_OP dsp_ops[128]`
  plus `dsp_build_ops()` cache each microprogram step (resolved operand indices,
  constants, addresses, flags, and merged empty-instruction runs) as plain data;
  `dsp_invalidate()` now runs unconditionally from every decode-affecting write
  (`coef` / `madrs` / microprogram words, SCSP `0x402` and AICA `0x2804` ring
  base/size, `yam_setram`, enable/clear). No executable memory and no JIT —
  `ENABLE_DYNAREC` / `dynacompile` stay dead. An upstream sync must keep the table
  *and* every invalidation site, or renders go stale.
- **Flag-derived DSP operands in `yam.c`** — `dsp_build_ops()` also stores each
  step's NEGB mask, B-select masks (`bacc` / `btemp`), saturation bounds
  (`sat_lo` / `sat_hi`, the full `sint32` range when SAT is off), shift amount and
  `mem_in_data` slots, so `dsp_sample_interpret` does mask/clamp arithmetic instead
  of testing flag bits per step. Bit-identical on SSF and DSF; about 7% fewer
  instructions per SSF render. Lives on top of the predecode table above.
- **Ring conditions hoisted in `generate_samples` (`yam.c`)** — `ringmod` and
  `ringwrite` (each gates a whole block in the sample loop) plus `env_adjustrate()`
  of all four `ar[]` rates (`env_effrate`, indexed by `envstate`) are read once per
  call. Only register stores change them and every store flushes first, so they are
  constant for the call; `readnextsample()` writing through `chan` had otherwise
  forced a reload every sample. `env_effrate` is worth ~4-5% of SSF render time.
  The other register-derived scalars (`lpoff`, `voff`, `tl`, `alfos`, `alfows`,
  `plfos`, `plfows`) are deliberately **re-read from `chan`** in the loop: caching
  them as well (PR #76 did) pushed the AICA path — the one that keeps the filter
  block live — past the arm64 register budget, spilling seven values to the stack
  and costing ~3% of DSF render time, while SCSP gained nothing from them. The
  host (x86_64) does not spill, so this only shows up on a device.
- **ARM7 shifts by 32 or more and rotate by 0 in `arm.c`** — data-processing
  register and immediate shifts and single-data-transfer offsets now use
  `arm_lsl` / `arm_lsr` / `arm_asr` / `arm_ror` static inline helpers, so LSL
  and LSR by 32 or more give 0, ASR by 32 or more replicates bit 31, and a
  rotate by 0 returns the value without shifting by 32 (undefined in C).
  `arm_execute_for_test` in `arm.c`/`arm.h` and its JNI seam expose one encoded
  instruction to `SsfArmShiftTest` in `:testing:abrender`; both are chipbox
  test-seam additions, not upstream code.
- **ARM7 immediate-operand carry in `arm.c`** — a logical data-processing
  instruction (`AND`, `EOR`, `TST`, `TEQ`, `ORR`, `MOV`, `BIC`, `MVN`) with the
  `S` bit and a non-zero immediate rotate sets `C` to bit 31 of the rotated
  constant. A zero rotate leaves `C` unchanged, non-`S` forms leave the CPSR
  unchanged, and arithmetic instructions still use the old `C`. Pinned by
  `SsfArmShiftTest` in `:testing:abrender`.
- **DSF ARM fetch-region retention across local branches in `arm.c`** —
  `renew_fetch_region` records `fetchstart` / `fetchvalid`; `branch_pc_changed()`
  keeps a pointer-mapped region across a same-region `B` / `BL` instead of clearing
  `maxpc`, and never retains a callback-mapped region. Cross-region branches,
  exception entry, block entry, non-branch PC writes (`LDR`/`LDM`/`MUL`/data-proc)
  and `hw_sync` still invalidate exactly as before.
- **SCSP interrupt level handed to Musashi as one line in `satsound.c`** — Musashi's
  `m68k_set_irq` keeps one virtual line per level and takes the highest asserted, but the
  SCSP drives a single level. The `USE_M68K` path now releases the previous level before
  asserting the new one. Before, a drop from one nonzero level to a lower one (Timer A at
  level 3 acknowledged while Timer B waits at level 2) left level 3 held, the CPU re-entered
  the level-3 handler forever, and drivers like Lunar: Silver Star Story's rendered silence.
  Pinned by `SsfInterruptLevelTest` in `:testing:abrender`.
- **Portability adaptations** (needed to build for Android/JVM, non-x86):
  - `yam.c`, `c68k/core.h`: x86 `regparm(3)` / `__fastcall` FASTCALL paths
    disabled.
  - `yam.c`: `(unsigned long)` casts on `&YAMSTATE->dynacode` (pointer→int).
  - `sega.c`: `HAVE_SATSOUND` macro replaced with explicit
    `offset_to_satsound != 0` checks.
- **Formatting** — the tree was formatted once at vendoring time, which is why a
  raw `diff` against upstream looks enormous (~99% reformatting). `Core/` is
  deliberately **not** reformatted now: `Core/.clang-format` sets
  `DisableFormat: true`. New or edited code should match the surrounding style and
  the root limit of 120 columns.

### Upstream-only changes we deliberately skipped

All originate from `afb889e "Sync with Cog"` and are cosmetic — no functional
gain:

- `m68k/m68kops.c`: `(unsigned int)` warning-silencing casts (26 sites).
- `yam.c`: 2 `(sint32)` casts.
- `arm.c`, `m68k/m68kcpu.c`, `m68k/m68kcpu.h`: `#if 0` guards around dead/unused
  functions, `#undef` macro-redefinition guards, `__aarch64__` fastcall handling
  (we already solve the fastcall problem our own way, above).

### If you do re-sync in the future

Do **not** copy `Core/` over wholesale. Diff with `diff -w` (ignore whitespace)
to see real content changes, port only genuine functional fixes, then re-apply
the six "kept" items above. Do not re-run clang-format over `Core/`
(`DisableFormat: true`); match the surrounding style and the 120-column limit
instead. The filter clamp/move in `yam.c` is the easiest thing to lose — verify it
survives.
