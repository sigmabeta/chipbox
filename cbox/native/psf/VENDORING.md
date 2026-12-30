# Vendored PSF core — `slop/`

`slop/` ("slopsf") is Neill Corlett's **PSXCore0008** (the Highly Experimental core: R3000, IOP
timers, SPU/SPU2, PSF2 filesystem) with its real-BIOS path replaced by a high-level emulation of the
PS1 BIOS and the PS2 IOP kernel (`hle.c`, `hle_ps2.c`), ported from AOPSF.

The chipbox glue around it (`Psf.cpp`, `Psf.h`, `kotlin-jni.cpp`, `Psf_Web.cpp`, `CMakeLists.txt`) is
ours and has no upstream counterpart.

**We do not track an upstream.** The core has been changed throughout, so treat it as our own code and
port single fixes by hand. What a port must not undo:

## Local changes kept

- **Every machine is self-contained.** All mutable state is inside the block that
  `psx_get_state_size` sizes, so any number of machines can run at once, each on one thread at a time.
  - `HLE_STATE` (`hle.c`) and the PS2 kernel's `PSX_STATE` (`hle_ps2.c`) are substates of the IOP
    state, like the timers and the SPU. Functions reach them from the `iop` pointer they are given;
    there is no "current machine".
  - `iop_clear_state` clears both substates before it sets the default refresh rate, and
    `hle_init_ps1` reads that rate (`ps1_refresh`), so it must not clear the state again.
  - The BIOS `rand`/`srand` calls use the machine's own `rand_seed` and the BIOS's generator, not
    libc's, which has one state per process.
  - The ELF loader's pending `R_MIPS_HI16` relocation and the PSF2 pump's sample clock are fields too.
  - `psx_release_state` frees what the PS2 kernel allocated while running (module scratch memory and
    open files' names). Call it before freeing the block.
- **`psx_init` is the only writer of shared data.** It builds `ratelogtable` and resolves every debug
  switch. `Psf.cpp` calls it once per process, under the load mutex, before the first machine exists;
  rendering only reads what it wrote. A new debug switch must be resolved in its file's `_init`
  function. The counters behind the switches are shared and unsynchronised: with a switch on, run one
  machine at a time.
- **Every substate starts on an 8-byte boundary.** Each `_get_state_size` and each offset is rounded
  by `EMU_STATE_SIZE` (`emuconfig.h`), and `HLE_STATE.root_cnts` is an array of `uint64`. The timers
  hold 64-bit counters, and an ARMv7 compiler may use an instruction that faults when they are
  misaligned. Round the size of any substate you add.
- **`render_noise` (`spucore.c`) masks its shift count.** `noiseclock << 6` is 64 or more for every clock
  but 0, and 32-bit ARM shifts by the low 8 bits of a count, not the low 5. The mask gives what x86_64 and
  arm64 always gave, which is the same noise pitch for every clock.
