# Vendored NCSF core — `Core/sseqplayer/`

`Core/sseqplayer/` is a vendored copy of the **SSEQ Player** by Naram Qashat
(CyberBotX, WTFPL), a software Nitro Composer SDAT/SSEQ synthesizer adapted from
fincs' FeOS Sound System (https://github.com/fincs/FSS).

The chipbox glue around it (`ncsf.cpp`, `ncsf.h`, `kotlin-jni.cpp`, `Ncsf_Web.cpp`,
`CMakeLists.txt`) is ours and has no upstream counterpart.

### Local changes (do not let an upstream sync clobber these)

- **Standard `<codecvt>` only** (`convert.h`, `Player.cpp`): the bundled `codecvt.h`
  and `wstring_convert.h`, and the facet ids for standard libraries without them, are
  gone. libc++ and libstdc++ both provide them, so they would be redefinitions.
- **Random numbers per player** (`Player.h`, `Player.cpp`, `Track.cpp`): the random
  sequence commands (`0xA0` and `0xB6`) use `Player::Random()`, a small generator with a
  fixed seed, instead of `std::rand()`. The process has one `rand()` sequence, so songs
  playing at once would take each other's numbers, and a song's PCM would depend on what
  played before it. Pinned by `NcsfInstancesTest` in `:testing:abrender`.

- **Shift counts are masked** (`Track.cpp` `varFuncShift`, `Channel.cpp` `Timer_Adjust`): a song can ask for
  a count as wide as the number or wider, which is undefined, and 32-bit ARM then gives another answer than
  x86_64 and arm64. The masks give theirs.

### Shared data

The interpolation tables in `Channel` (`sinc_lut`, `window_lut`) are the only writable
statics. The first `Player` builds them, under the load mutex, and nothing changes them
afterwards. Every other table is constant, and all playing state is in the `Player`.
