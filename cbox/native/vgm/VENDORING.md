# Vendored VGM core — libvgm

`audio/`, `cmake/`, `emu/`, `libs/`, `player/`, `utils/` and the demo programs beside them are a
vendored copy of **libvgm** (Valley Bell's VGM player and its sound-chip cores). Upstream:

- https://github.com/ValleyBell/libvgm

The chipbox glue (`Vgm.cpp`, `Vgm.h`, `kotlin-jni.cpp`, `Vgm_Web.cpp`, `cpconv_stub.c`) and the
top-level `CMakeLists.txt` are ours. The upstream commit of the copy was not recorded.

## Local changes (do not let an upstream sync clobber these)

Several players run in one process, some rendering while another one starts its chips. A chip's
shared tables must therefore be built once and never rewritten, and everything a render writes must
belong to the chip.

- **`emu/ChipRand.h`** (new): random numbers from a state the chip owns, instead of libc's `rand()`,
  which is one sequence for the whole process. Used by:
  - `emu/cores/np_nes_dmc.c` — the noise and triangle start phases (`OPT_RANDOMIZE_NOISE`, `_TRI`);
  - `emu/cores/adlibemu_opl_inc.{c,h}` — the percussion noise bit (YM3812 and YMF262);
  - `emu/cores/scsp.c`, `scsplfo.c` — the noise source and the shared LFO noise table.

  A song renders the same PCM every time it is played, whatever played before it.
- **`emu/cores/adlibemu_opl_inc.c`**: the vibrato scratch buffers `vibval_var1`/`vibval_var2` are
  locals of `getsample`, not statics.
- **`emu/cores/scsp.c`**: `BypassDSP` is a field of the chip, not a static.
- **Tables built once**: `emu/cores/nes_apu.c` (`tablesInit` was set to 0, so it never took effect),
  `emu/cores/fmopn.c` (`jediTableInit`, the ADPCM-A table) and `emu/cores/ym2612.c` (`tablesInit`,
  the Gens core's tables).

`VgmInstancesTest` in `:testing:abrender` covers the changes to the NES, YM3812 and SCSP cores, and plays
the YM2610's ADPCM-A through `jedi_table`. What it doesn't prove:

- The `jedi_table` guard. Rebuilding the table writes the values it already holds, so without the guard
  the PCM is the same and the test still passes. The guard is there because that write is a data race.
- `nes_apu.c` and the Gens `ym2612.c`. They aren't the default cores for their chips, so no test runs them.

Every other table in `emu/cores/` is already built once, by the first chip of its kind. Chips start
only in `PlayerA::Start`, which `VgmInstance` calls under the library's load mutex.

## Undefined behaviour that 32-bit ARM exposes (keep on sync)

- **`player/vgmplayer.cpp`, `player/vgmplayer_cmdhandler.cpp`**: `ReadLE16`, `ReadBE16`, `ReadLE24` and
  `ReadLE32` copy their bytes with `memcpy`. Command operands sit at any byte of a VGM, and an ARMv7
  compiler may read a cast pointer with an instruction that faults on such an address.
- **Shift counts from the file are masked to 5 bits**, as x86_64 and arm64 do: `emu/cores/sn76489.c` and
  `sn76496.c` (the header's noise shift register width), `emu/cores/segapcm.c` (the header's bank shift) and
  `player/dblk_compr.c` (a compressed data block's bit widths). 32-bit ARM uses the low 8 bits instead.
